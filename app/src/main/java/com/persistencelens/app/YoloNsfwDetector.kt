package com.persistencelens.app

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import java.nio.FloatBuffer

data class YoloDetectionResult(
    val confidence: Float,
    val areaRatio: Float,
    // Shadow features: logged for offline analysis, not used in scoring.
    val coveredConf: Float = 0f,
    val bellyConf: Float = 0f,
    val maleChestConf: Float = 0f,
    val exposedCount: Int = 0,
    val coveredCount: Int = 0,
    /** Underwear, swimwear or a bare belly, over all views. Used by strict mode only. */
    val revealingConf: Float = 0f
)

class YoloNsfwDetector(context: Context) {

    private companion object {
        const val SQUARES = 3
    }

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inputName: String
    private val isNchw: Boolean
    private val inputHeight: Int
    private val inputWidth: Int

    // NudeNet v3 exposed-anatomy class indices
    private val exposedClassIds = setOf(2, 3, 4, 6, 14)

    // NudeNet v3: 0 FEMALE_GENITALIA_COVERED, 15 ANUS_COVERED, 16 FEMALE_BREAST_COVERED, 17 BUTTOCKS_COVERED
    private val coveredClassIds = setOf(0, 15, 16, 17)
    private val bellyClassId = 13 // BELLY_EXPOSED
    private val revealingClassIds = setOf(0, 13, 17) // not 16: it also means ordinary clothes
    private val maleChestClassId = 5 // MALE_BREAST_EXPOSED

    /** Number of distinct boxes after greedy NMS. A box is [cx, cy, w, h, conf]. */
    private fun countAfterNms(boxes: List<FloatArray>, iouThreshold: Float = 0.45f): Int {
        val kept = ArrayList<FloatArray>()
        for (b in boxes.sortedByDescending { it[4] }) {
            if (kept.none { iou(it, b) >= iouThreshold }) kept.add(b)
        }
        return kept.size
    }

    private fun iou(a: FloatArray, b: FloatArray): Float {
        val ax1 = a[0] - a[2] / 2f
        val ay1 = a[1] - a[3] / 2f
        val ax2 = a[0] + a[2] / 2f
        val ay2 = a[1] + a[3] / 2f
        val bx1 = b[0] - b[2] / 2f
        val by1 = b[1] - b[3] / 2f
        val bx2 = b[0] + b[2] / 2f
        val by2 = b[1] + b[3] / 2f
        val iw = (minOf(ax2, bx2) - maxOf(ax1, bx1)).coerceAtLeast(0f)
        val ih = (minOf(ay2, by2) - maxOf(ay1, by1)).coerceAtLeast(0f)
        val inter = iw * ih
        val union = a[2] * a[3] + b[2] * b[3] - inter
        return if (union <= 0f) 0f else inter / union
    }

    init {
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(4)
            addConfigEntry("session.intra_op.allow_spinning", "0")
        }
        val modelBytes = context.assets.open("yolo_640m.onnx").use { it.readBytes() }
        session = env.createSession(modelBytes, opts)

        inputName = session.inputNames.first()
        val shape = (session.inputInfo[inputName]?.info as? TensorInfo)?.shape
        Log.i("ModelMeta", "YOLO input '$inputName' expected shape=${shape?.contentToString()}")

        if (shape != null && shape.size == 4 && shape[3] == 3L) {
            isNchw = false
            inputHeight = if (shape[1] > 0) shape[1].toInt() else 640
            inputWidth = if (shape[2] > 0) shape[2].toInt() else 640
        } else {
            isNchw = true
            inputHeight = if (shape != null && shape.size == 4 && shape[2] > 0) shape[2].toInt() else 640
            inputWidth = if (shape != null && shape.size == 4 && shape[3] > 0) shape[3].toInt() else 640
        }
    }

    /**
     * Looks at the whole screen and at three overlapping squares along its longer side, and keeps the
     * strongest hit. A phone screen squeezed into the model's square input makes people small and
     * distorted; on the calibration images the squares raised detection from 70% to 83% with no extra
     * false flags.
     */
    fun detectTopExposed(bitmap: Bitmap): YoloDetectionResult {
        if (bitmap.isRecycled) return YoloDetectionResult(0f, 0f)
        var best = detectOnce(bitmap)
        val side = minOf(bitmap.width, bitmap.height)
        val spare = maxOf(bitmap.width, bitmap.height) - side
        if (spare < side / 5) return best

        for (i in 0 until SQUARES) {
            val offset = spare * i / (SQUARES - 1)
            val square = if (bitmap.width > bitmap.height) Bitmap.createBitmap(bitmap, offset, 0, side, side)
            else Bitmap.createBitmap(bitmap, 0, offset, side, side)
            val hit = try { detectOnce(square) } finally { square.recycle() }
            if (hit.confidence > best.confidence) {
                best = best.copy(confidence = hit.confidence, areaRatio = hit.areaRatio / SQUARES)
            }
            if (hit.revealingConf > best.revealingConf) best = best.copy(revealingConf = hit.revealingConf)
        }
        return best
    }

    private fun detectOnce(bitmap: Bitmap): YoloDetectionResult {

        val resized = if (bitmap.width == inputWidth && bitmap.height == inputHeight) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, inputWidth, inputHeight, true)
        }

        val pixels = IntArray(inputWidth * inputHeight)
        resized.getPixels(pixels, 0, inputWidth, 0, 0, inputWidth, inputHeight)
        if (resized !== bitmap && !resized.isRecycled) {
            resized.recycle()
        }

        val planeSize = inputWidth * inputHeight
        val buffer = FloatBuffer.allocate(3 * planeSize)
        val arr = buffer.array()

        if (isNchw) {
            for (i in 0 until planeSize) {
                val px = pixels[i]
                arr[i]                 = ((px shr 16) and 0xFF) / 255.0f
                arr[planeSize + i]     = ((px shr 8)  and 0xFF) / 255.0f
                arr[2 * planeSize + i] = (px          and 0xFF) / 255.0f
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
            longArrayOf(1, 3, inputHeight.toLong(), inputWidth.toLong())
        } else {
            longArrayOf(1, inputHeight.toLong(), inputWidth.toLong(), 3)
        }

        var bestConf = 0f
        var bestArea = 0f
        val totalPixels = planeSize.toFloat()
        var coveredConf = 0f
        var bellyConf = 0f
        var revealingConf = 0f
        var maleChestConf = 0f
        val exposedBoxes = ArrayList<FloatArray>()
        val coveredBoxes = ArrayList<FloatArray>()

        OnnxTensor.createTensor(env, buffer, shape).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { result ->
                val output = (result[0].value as Array<Array<FloatArray>>)[0]
                val numChannels = output.size
                val numAnchors = output[0].size

                for (a in 0 until numAnchors) {
                    var maxClassConf = 0f
                    var bestClass = -1
                    for (c in 4 until numChannels) {
                        val conf = output[c][a]
                        if (conf > maxClassConf) {
                            maxClassConf = conf
                            bestClass = c - 4
                        }
                    }

                    if (maxClassConf >= 0.15f) {
                        val box = floatArrayOf(output[0][a], output[1][a], output[2][a], output[3][a], maxClassConf)
                        if (bestClass in exposedClassIds) exposedBoxes.add(box)
                        if (bestClass in coveredClassIds) coveredBoxes.add(box)
                    }
                    if (bestClass in coveredClassIds && maxClassConf > coveredConf) coveredConf = maxClassConf
                    if (bestClass == bellyClassId && maxClassConf > bellyConf) bellyConf = maxClassConf
                    if (bestClass in revealingClassIds && maxClassConf > revealingConf) revealingConf = maxClassConf
                    if (bestClass == maleChestClassId && maxClassConf > maleChestConf) maleChestConf = maxClassConf

                    if (bestClass in exposedClassIds && maxClassConf >= 0.05f && maxClassConf > bestConf) {
                        val w = output[2][a].coerceIn(0f, inputWidth.toFloat())
                        val h = output[3][a].coerceIn(0f, inputHeight.toFloat())
                        bestConf = maxClassConf
                        bestArea = if (maxClassConf >= 0.15f) (w * h) / totalPixels else 0f
                    }
                }
            }
        }

        return YoloDetectionResult(
            bestConf, bestArea, coveredConf, bellyConf, maleChestConf,
            countAfterNms(exposedBoxes), countAfterNms(coveredBoxes), revealingConf
        )
    }

    fun close() {
        try {
            session.close()
        } catch (e: Exception) {
            Log.w("YoloMatrix", "Failed closing YOLO session: ${e.message}")
        }
    }
}