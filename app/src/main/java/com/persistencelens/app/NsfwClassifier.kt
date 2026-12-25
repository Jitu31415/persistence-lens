package com.persistencelens.app

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import java.nio.FloatBuffer
import java.util.zip.ZipInputStream
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs

data class RawFrameFeatures(
    val yoloConf: Float,
    val cnnScore: Float,
    val areaRatio: Float,
    val textFeature: Float,
    val uiExplicitCount: Int,
    val matchedExplicitWords: List<String>,
    val ocrRan: Boolean,
    val ocrReused: Boolean = false,
    /** 32x64 luma signature of this frame; compare with [NsfwClassifier.sameFrame]. Null if not computed. */
    val sig: ByteArray? = null,
    /** Underwear, swimwear or a bare belly. Used by strict mode only. */
    val yoloRevealing: Float = 0f,
    /** Filled in strict mode only, by [StyleClassifier]. */
    val styleSexy: Float = 0f,
    val styleHentai: Float = 0f,
    /** The main model's score for the picture alone, when the screen shows one small. Strict mode only. */
    val pictureScore: Float = 0f,
    // Shadow features: logged for offline analysis, not used in scoring.
    val yoloCovered: Float = 0f,
    val yoloBelly: Float = 0f,
    val yoloMaleChest: Float = 0f,
    val yoloExposedN: Int = 0,
    val yoloCoveredN: Int = 0,
    val cnnPorn: Float = 0f,
    val cnnHentai: Float = 0f,
    val cnnSexy: Float = 0f
)

class NsfwClassifier(private val context: Context) {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val cnnSession: OrtSession
    private val yoloDetector = YoloNsfwDetector(context)
    private val textOcr = TextOcr()

    /** Loaded with the first strict scan, closed with the first normal one. */
    private var style: StyleClassifier? = null
    private val keywords = KeywordScorer.fromAssets(context)

    // OCR change-gate state: signature of the last frame OCR actually ran on, and its result.
    private var lastOcrSig: ByteArray? = null
    private var lastOcrScore = 0f
    private var lastOcrWords: List<String> = emptyList()
    private var lastOcrAtMs = 0L

    // Per-class CNN probabilities from the most recent runFullFrameCnn (single-threaded per instance).
    @Volatile
    private var lastCnnProbs: FloatArray? = null

    private companion object {
        /** Fraction of the 32x64 luma grid that must differ before OCR is re-run. */
        const val CHANGE_FRACTION = 0.03f

        /** Cached OCR is never reused longer than this, even if the signature looks unchanged. */
        const val OCR_MAX_REUSE_MS = 120_000L
    }

    /** True when two frame signatures are close enough to count as the same, unchanged screen. */
    fun sameFrame(a: ByteArray?, b: ByteArray?): Boolean =
        a != null && b != null && a.size == b.size && changedFraction(a, b) < CHANGE_FRACTION

    private fun frameSignature(bitmap: Bitmap): ByteArray {
        val w = 32
        val h = 64
        val s = Bitmap.createScaledBitmap(bitmap, w, h, true)
        val px = IntArray(w * h)
        s.getPixels(px, 0, w, 0, 0, w, h)
        if (s !== bitmap && !s.isRecycled) s.recycle()
        return ByteArray(w * h) { i ->
            val p = px[i]
            ((((p shr 16) and 0xFF) * 299 + ((p shr 8) and 0xFF) * 587 + (p and 0xFF) * 114) / 1000).toByte()
        }
    }

    private fun changedFraction(a: ByteArray, b: ByteArray): Float {
        var n = 0
        for (i in a.indices) {
            if (abs((a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)) > 24) n++
        }
        return n.toFloat() / a.size
    }

    @Volatile
    private var weights: FusionWeights = CalibrationStore.loadFusionWeights(context)

    init {
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(4)
            addConfigEntry("session.intra_op.allow_spinning", "0")
        }
        val modelBytes = context.assets.open("model.onnx").use { it.readBytes() }
        cnnSession = env.createSession(modelBytes, opts)
    }

    fun reloadWeights() {
        weights = CalibrationStore.loadFusionWeights(context)
    }

    /** Fast UI-only evaluation before heavy visual/OCR work. */
    fun evaluateUiText(uiText: String): KeywordEvaluation = keywords.evaluate(uiText)

    /**
     * Heuristic for B&W comics / manga / speech-bubble pages / text-heavy readers where
     * visual NSFW detectors may under-fire despite explicit dialogue in images.
     */
    fun looksLikeComicOrTextPage(bitmap: Bitmap, uiText: String): Boolean {
        if (uiText.length >= 250) return true
        if (bitmap.isRecycled || bitmap.width < 32 || bitmap.height < 32) return false

        val sampleW = 64
        val sampleH = 128
        val scaled = Bitmap.createScaledBitmap(bitmap, sampleW, sampleH, false)
        val pixels = IntArray(sampleW * sampleH)
        scaled.getPixels(pixels, 0, sampleW, 0, 0, sampleW, sampleH)
        if (scaled !== bitmap && !scaled.isRecycled) scaled.recycle()

        var lowSatCount = 0
        var highContrastTransitions = 0
        var prevLuma = 0

        for (i in pixels.indices) {
            val px = pixels[i]
            val r = (px shr 16) and 0xFF
            val g = (px shr 8) and 0xFF
            val b = px and 0xFF
            val maxC = maxOf(r, g, b)
            val minC = minOf(r, g, b)
            if (maxC - minC <= 22) lowSatCount++

            val luma = (r * 299 + g * 587 + b * 114) / 1000
            if (i > 0 && abs(luma - prevLuma) >= 95) {
                highContrastTransitions++
            }
            prevLuma = luma
        }

        val total = pixels.size.toFloat()
        val lowSatRatio = lowSatCount / total
        val transitionRatio = highContrastTransitions / total
        return lowSatRatio >= 0.72f && transitionRatio >= 0.14f
    }

    fun extractFeatures(
        bitmap: Bitmap,
        uiText: String = "",
        forceOcr: Boolean = false,
        ocrChangeGate: Boolean = true,
        strict: Boolean = false
    ): RawFrameFeatures {
        val uiEval = keywords.evaluate(uiText)

        // YOLO and the CNN run on every call, unconditionally.
        val yolo = yoloDetector.detectTopExposed(bitmap)
        val cnn = runFullFrameCnn(bitmap)
        val sig = if (ocrChangeGate) frameSignature(bitmap) else null
        val probs = lastCnnProbs
        if (!strict) {
            style?.close()
            style = null
        }
        var look: StyleClassifier.Result? = null
        var pictureScore = 0f
        if (strict) {
            val model = style ?: StyleClassifier(context).also { style = it }
            look = model.classify(bitmap)
            PictureFinder.find(bitmap)?.let { picture ->
                try {
                    pictureScore = runFullFrameCnn(picture)
                    look = look?.max(model.classifyOnce(picture))
                } finally {
                    picture.recycle()
                }
            }
        }

        // OCR trigger conditions (unchanged). The change gate below only removes redundant runs.
        val shouldRunOcr = forceOcr ||
                uiEval.ambiguousCount > 0 ||
                uiEval.weightedScore > 0f ||
                yolo.confidence >= 0.12f ||
                cnn >= 0.25f ||
                looksLikeComicOrTextPage(bitmap, uiText)

        var combinedScore = uiEval.weightedScore
        var matchedExplicit = uiEval.matchedExplicitWords
        var ocrExecuted = false
        var ocrReused = false

        if (shouldRunOcr) {
            val t0 = SystemClock.elapsedRealtime()
            val prev = lastOcrSig
            val reuse = !forceOcr && sig != null && prev != null &&
                    t0 - lastOcrAtMs < OCR_MAX_REUSE_MS &&
                    changedFraction(sig, prev) < CHANGE_FRACTION

            val ocrScore: Float
            val ocrWords: List<String>
            if (reuse) {
                ocrScore = lastOcrScore
                ocrWords = lastOcrWords
                ocrReused = true
                OcrStats.reused++
            } else {
                val ocrEval = keywords.evaluate(textOcr.recognize(bitmap))
                OcrStats.totalMs += SystemClock.elapsedRealtime() - t0
                OcrStats.executed++
                ocrScore = ocrEval.weightedScore
                ocrWords = ocrEval.matchedExplicitWords
                ocrExecuted = true
                if (sig != null) {
                    lastOcrSig = sig
                    lastOcrScore = ocrScore
                    lastOcrWords = ocrWords
                    lastOcrAtMs = t0
                }
            }
            combinedScore = maxOf(uiEval.weightedScore, ocrScore)
            matchedExplicit = (uiEval.matchedExplicitWords + ocrWords).distinct()
        }

        return RawFrameFeatures(
            yoloConf = yolo.confidence,
            cnnScore = cnn,
            areaRatio = yolo.areaRatio,
            textFeature = KeywordScorer.toFeature(combinedScore),
            uiExplicitCount = uiEval.explicitCount,
            matchedExplicitWords = matchedExplicit,
            ocrRan = ocrExecuted,
            ocrReused = ocrReused,
            sig = sig,
            yoloRevealing = yolo.revealingConf,
            styleSexy = look?.sexy ?: 0f,
            styleHentai = look?.hentai ?: 0f,
            pictureScore = pictureScore,
            yoloCovered = yolo.coveredConf,
            yoloBelly = yolo.bellyConf,
            yoloMaleChest = yolo.maleChestConf,
            yoloExposedN = yolo.exposedCount,
            yoloCoveredN = yolo.coveredCount,
            cnnPorn = if (probs != null && probs.size >= 5) probs[3] else 0f,
            cnnHentai = if (probs != null && probs.size >= 5) probs[1] else 0f,
            cnnSexy = if (probs != null && probs.size >= 5) probs[4] else 0f
        )
    }

    fun classifyScreen(
        bitmap: Bitmap,
        uiText: String = "",
        forceOcr: Boolean = false,
        strict: Boolean = false
    ): Pair<Float, RawFrameFeatures> {
        val f = extractFeatures(bitmap, uiText, forceOcr = forceOcr, strict = strict)
        val fused = weights.score(f.yoloConf, f.cnnScore, f.areaRatio, f.textFeature)
        Log.d(
            "InferenceMatrix",
            "yolo=%.3f area=%.4f cnn=%.3f text=%.3f ocr=%s reused=%s -> fused=%.3f"
                .format(f.yoloConf, f.areaRatio, f.cnnScore, f.textFeature, f.ocrRan, f.ocrReused, fused)
        )
        return fused to f
    }

    /** [shouldStop] is asked before every image, so stopping protection doesn't have to wait for all of them. */
    fun runAssetCalibration(shouldStop: () -> Boolean = { false }): CalibrationResult {
        val samples = mutableListOf<CalibrationSample>()
        // safe/... and unsafe/... images. Only debug builds contain this file.
        fun <T> images(block: (Sequence<Pair<String, ZipInputStream>>) -> T): T =
            ZipInputStream(context.assets.open(CalibrationStore.IMAGES).buffered()).use { zip ->
                block(generateSequence { zip.nextEntry }.filter { !it.isDirectory }.map { it.name to zip })
            }
        val total = images { it.count() }
        var done = 0
        val phaseImages = "Analysing calibration images…"
        DataLog.resetCalibration()
        CalibrationProgress.update(CalProgress(running = true, done = 0, total = total, phase = phaseImages))

        fun processAll(entries: Sequence<Pair<String, ZipInputStream>>) {
            for ((path, zip) in entries) {
                val folder = path.substringBefore('/')
                val name = path.substringAfter('/')
                val isUnsafe = folder == "unsafe"
                if (shouldStop()) throw CancellationException("Calibration stopped")
                done++
                val bytes = zip.readBytes()
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    ?: run {
                        Diag.log("CAL", "decode failed: $folder/$name")
                        null
                    }
                    ?: continue
                // forceOcr=false and no change gate: calibration must see the same OCR gating as inference
                // (forceOcr = isUnsafe leaked the label into the text feature), and unrelated images must
                // not reuse each other's cached OCR result.
                val f = extractFeatures(bmp, forceOcr = false, ocrChangeGate = false, strict = true)
                bmp.recycle()
                samples.add(CalibrationSample(f.yoloConf, f.cnnScore, f.areaRatio, f.textFeature, isUnsafe))
                Diag.log(
                    "CAL",
                    "%s/%s yolo=%.3f area=%.4f cnn=%.3f text=%.3f ocr=%s revealing=%.3f sexy=%.3f hentai=%.3f picture=%.3f"
                        .format(folder, name, f.yoloConf, f.areaRatio, f.cnnScore, f.textFeature, f.ocrRan, f.yoloRevealing, f.styleSexy, f.styleHentai, f.pictureScore)
                )
                DataLog.calibrationSample(folder, name, isUnsafe, f)
                CalibrationProgress.update(CalProgress(running = true, done = done, total = total, phase = phaseImages))
            }
        }

        try {
            Log.i("CalibrationMatrix", "=== Calibration Started ===")
            images { processAll(it) }

            CalibrationProgress.update(CalProgress(running = true, done = total, total = total, phase = "Fitting weights…"))
            val result = LogisticCalibrator.fit(samples)
            CalibrationStore.saveCalibration(context, result)
            weights = result.weights
            DataLog.calibrationMeta(result)

            val t = result.thresholds
            val summary = "borderline from %.2f · flagged from %.2f · immediate lock from %.2f"
                .format(t.soft, t.hard, t.crit)
            CalibrationProgress.update(
                CalProgress(running = false, done = total, total = total, phase = "Calibration complete", summary = summary)
            )
            GuardEvents.add(EventKind.SYSTEM, "Calibration finished", summary)
            return result
        } catch (e: Exception) {
            CalibrationProgress.update(
                CalProgress(
                    running = false,
                    done = done,
                    total = total,
                    phase = "Calibration failed",
                    summary = e.message ?: (e::class.simpleName ?: "unknown error")
                )
            )
            throw e
        }
    }

    private fun runFullFrameCnn(bitmap: Bitmap): Float {
        val inputName = cnnSession.inputNames.first()
        val expected = (cnnSession.inputInfo[inputName]?.info as? TensorInfo)?.shape
        val isNchw = !(expected != null && expected.size == 4 && expected[3] == 3L)
        val inputH = if (isNchw) {
            if (expected != null && expected.size == 4 && expected[2] > 0) expected[2].toInt() else 384
        } else {
            if (expected != null && expected.size == 4 && expected[1] > 0) expected[1].toInt() else 224
        }
        val inputW = if (isNchw) {
            if (expected != null && expected.size == 4 && expected[3] > 0) expected[3].toInt() else 384
        } else {
            if (expected != null && expected[2] > 0) expected[2].toInt() else 224
        }

        val resized = if (bitmap.width == inputW && bitmap.height == inputH) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, inputW, inputH, true)
        }
        val pixels = IntArray(inputW * inputH)
        resized.getPixels(pixels, 0, inputW, 0, 0, inputW, inputH)
        if (resized !== bitmap && !resized.isRecycled) resized.recycle()

        val planeSize = inputW * inputH
        val buffer = FloatBuffer.allocate(3 * planeSize)
        val arr = buffer.array()

        if (isNchw) {
            for (i in 0 until planeSize) {
                val px = pixels[i]
                arr[i]                 = ((px shr 16) and 0xFF) / 127.5f - 1.0f
                arr[planeSize + i]     = ((px shr 8)  and 0xFF) / 127.5f - 1.0f
                arr[2 * planeSize + i] = (px          and 0xFF) / 127.5f - 1.0f
            }
        } else {
            var idx = 0
            for (px in pixels) {
                arr[idx++] = ((px shr 16) and 0xFF) / 255.0f
                arr[idx++] = ((px shr 8)  and 0xFF) / 255.0f
                arr[idx++] = (px          and 0xFF) / 255.0f
            }
        }

        val shape = if (isNchw) {
            longArrayOf(1, 3, inputH.toLong(), inputW.toLong())
        } else {
            longArrayOf(1, inputH.toLong(), inputW.toLong(), 3)
        }

        OnnxTensor.createTensor(env, buffer, shape).use { tensor ->
            cnnSession.run(mapOf(inputName to tensor)).use { result ->
                val logits = (result[0].value as Array<FloatArray>)[0]
                val probs = softmax(logits)
                lastCnnProbs = probs
                return when {
                    probs.size >= 5 -> probs[1] + probs[3]
                    probs.size == 2 -> probs[1]
                    else -> probs.last()
                }
            }
        }
    }

    private fun softmax(logits: FloatArray): FloatArray {
        val maxLogit = logits.maxOrNull() ?: 0f
        val exps = FloatArray(logits.size) { kotlin.math.exp((logits[it] - maxLogit).toDouble()).toFloat() }
        val sum = exps.sum()
        return FloatArray(logits.size) { exps[it] / sum }
    }

    fun close() {
        try { cnnSession.close() } catch (_: Exception) {}
        yoloDetector.close()
        style?.close()
        style = null
        textOcr.close()
    }
}