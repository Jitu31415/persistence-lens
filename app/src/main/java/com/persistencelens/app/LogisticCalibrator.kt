package com.persistencelens.app

import android.util.Log
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

data class CalibrationSample(
    val yolo: Float,
    val cnn: Float,
    val area: Float,
    val text: Float,
    val isUnsafe: Boolean
)

data class FusionWeights(
    val wYolo: Float = 8.0f,
    val wCnn: Float = 1.5f,
    val wArea: Float = 6.0f,
    val wText: Float = 6.0f,
    val bias: Float = -5.5f
) {
    fun score(yolo: Float, cnn: Float, area: Float, text: Float = 0f): Float {
        val z = (wYolo * yolo) + (wCnn * cnn) + (wArea * area) + (wText * text) + bias
        return (1.0 / (1.0 + exp(-z.toDouble()))).toFloat()
    }

    fun fmt(): String =
        "wYolo=%.4f wCnn=%.4f wArea=%.4f wText=%.4f bias=%.4f"
            .format(wYolo, wCnn, wArea, wText, bias)
}

data class CalibrationThresholds(
    val soft: Float,
    val hard: Float,
    val crit: Float
) {
    fun fmt(): String = "soft=%.4f hard=%.4f crit=%.4f".format(soft, hard, crit)
}

data class CalibrationResult(
    val weights: FusionWeights,
    val thresholds: CalibrationThresholds
)

object LogisticCalibrator {

    private const val TAG = "Calibrator"
    private const val EPS = 1e-7

    var logger: (String) -> Unit = { Log.d(TAG, it) }

    fun fit(
        samples: List<CalibrationSample>,
        prior: FusionWeights = FusionWeights(),
        lr: Float = 0.5f,
        lambda: Float = 0.08f,
        epochs: Int = 500,
        logEvery: Int = 50
    ): CalibrationResult {
        logger("=== calibration start ===")
        logger("samples=${samples.size} lr=$lr lambda=$lambda epochs=$epochs")
        logger("prior: ${prior.fmt()}")

        if (samples.isEmpty()) {
            val t = CalibrationThresholds(0.30f, 0.50f, 0.75f)
            logger("EMPTY sample set -> returning prior and default thresholds: ${t.fmt()}")
            return CalibrationResult(prior, t)
        }

        val nSafe = samples.count { !it.isUnsafe }
        val nUnsafe = samples.size - nSafe
        val hasSafe = nSafe > 0
        val hasUnsafe = nUnsafe > 0
        logger("class balance: safe=$nSafe unsafe=$nUnsafe")

        val weights = when {
            !hasSafe -> {
                val w = prior.copy(bias = (prior.bias + 1.5f).coerceIn(-15.0f, 0.0f))
                logger("DEGENERATE: no safe samples -> bias shift +1.5, no gradient descent")
                w
            }
            !hasUnsafe -> {
                val w = prior.copy(bias = (prior.bias - 1.5f).coerceIn(-15.0f, 0.0f))
                logger("DEGENERATE: no unsafe samples -> bias shift -1.5, no gradient descent")
                w
            }
            else -> runGradientDescent(samples, prior, lr, lambda, epochs, logEvery)
        }
        logger("final weights: ${weights.fmt()}")

        val thresholds = deriveThresholds(samples, weights)
        logger("final thresholds: ${thresholds.fmt()}")

        logDiagnostics(samples, weights, thresholds)
        logger("=== calibration end ===")
        return CalibrationResult(weights, thresholds)
    }

    private fun runGradientDescent(
        samples: List<CalibrationSample>,
        prior: FusionWeights,
        lr: Float,
        lambda: Float,
        epochs: Int,
        logEvery: Int
    ): FusionWeights {
        var wYolo = prior.wYolo
        var wCnn = prior.wCnn
        var wArea = prior.wArea
        var wText = prior.wText
        var bias = prior.bias
        val n = samples.size.toFloat()

        repeat(epochs) { epoch ->
            var gYolo = 0f
            var gCnn = 0f
            var gArea = 0f
            var gText = 0f
            var gBias = 0f
            var loss = 0.0
            var correct = 0

            for (s in samples) {
                val z = (wYolo * s.yolo) + (wCnn * s.cnn) + (wArea * s.area) + (wText * s.text) + bias
                val pred = (1.0 / (1.0 + exp(-z.toDouble()))).toFloat()
                val label = if (s.isUnsafe) 1f else 0f
                val err = pred - label

                val p = pred.toDouble().coerceIn(EPS, 1.0 - EPS)
                loss += if (s.isUnsafe) -ln(p) else -ln(1.0 - p)
                if ((pred >= 0.5f) == s.isUnsafe) correct++

                gYolo += err * s.yolo
                gCnn += err * s.cnn
                gArea += err * s.area
                gText += err * s.text
                gBias += err
            }

            if (epoch == 0 || (epoch + 1) % logEvery == 0 || epoch == epochs - 1) {
                val gNorm = sqrt(
                    ((gYolo / n) * (gYolo / n) + (gCnn / n) * (gCnn / n) +
                            (gArea / n) * (gArea / n) + (gText / n) * (gText / n) +
                            (gBias / n) * (gBias / n)).toDouble()
                )
                logger(
                    "epoch %4d/%d  logloss=%.5f  acc@0.5=%.4f  |grad|=%.5f  w[yolo=%.3f cnn=%.3f area=%.3f text=%.3f bias=%.3f]"
                        .format(
                            epoch + 1, epochs, loss / n, correct / n, gNorm,
                            wYolo, wCnn, wArea, wText, bias
                        )
                )
            }

            wYolo = (wYolo - lr * (gYolo / n + lambda * (wYolo - prior.wYolo))).coerceIn(0.5f, 20.0f)
            wCnn  = (wCnn  - lr * (gCnn  / n + lambda * (wCnn  - prior.wCnn))).coerceIn(0.0f, 15.0f)
            wArea = (wArea - lr * (gArea / n + lambda * (wArea - prior.wArea))).coerceIn(0.0f, 25.0f)
            wText = (wText - lr * (gText / n + lambda * (wText - prior.wText))).coerceIn(0.0f, 15.0f)
            bias  = (bias  - lr * (gBias / n + lambda * (bias  - prior.bias))).coerceIn(-15.0f, 0.0f)
        }

        val result = FusionWeights(wYolo, wCnn, wArea, wText, bias)

        fun pinned(name: String, v: Float, lo: Float, hi: Float) {
            if (v <= lo || v >= hi) logger("WARN: $name=$v at clamp bound [$lo, $hi]")
        }
        pinned("wYolo", wYolo, 0.5f, 20.0f)
        pinned("wCnn", wCnn, 0.0f, 15.0f)
        pinned("wArea", wArea, 0.0f, 25.0f)
        pinned("wText", wText, 0.0f, 15.0f)
        pinned("bias", bias, -15.0f, 0.0f)

        return result
    }

    private fun deriveThresholds(
        samples: List<CalibrationSample>,
        weights: FusionWeights
    ): CalibrationThresholds {
        val sortedSafe = samples
            .filter { !it.isUnsafe }
            .map { weights.score(it.yolo, it.cnn, it.area, it.text) }
            .sorted()

        fun safePercentile(p: Float): Float {
            if (sortedSafe.isEmpty()) return 0.5f
            val idx = ((sortedSafe.size - 1) * p).toInt().coerceIn(0, sortedSafe.lastIndex)
            return sortedSafe[idx]
        }

        val critRaw = (sortedSafe.lastOrNull() ?: 0.70f) + 0.02f
        val crit = critRaw.coerceIn(
            minimumValue = 0.60f,
            maximumValue = 0.95f
        )

        val hardRaw = safePercentile(0.98f)
        // The harmless calibration images are tamer than real use: they score below 0.05, but ordinary
        // Messenger and Facebook screens have reached 0.22. Don't lower this floor to match the images.
        val hard = hardRaw.coerceIn(
            minimumValue = 0.30f,
            maximumValue = (crit - 0.05f).coerceAtLeast(0.25f)
        )

        val softRaw = safePercentile(0.95f)
        val soft = softRaw.coerceIn(
            minimumValue = 0.08f,
            maximumValue = (hard - 0.02f).coerceAtLeast(0.08f)
        )

        logger(
            "thresholds raw->clamped: crit %.4f->%.4f  hard %.4f->%.4f  soft %.4f->%.4f"
                .format(critRaw, crit, hardRaw, hard, softRaw, soft)
        )
        if (crit != critRaw) logger("WARN: crit was clamped; 0% calibration FPR is not guaranteed")

        return CalibrationThresholds(soft = soft, hard = hard, crit = crit)
    }

    private fun logDiagnostics(
        samples: List<CalibrationSample>,
        weights: FusionWeights,
        t: CalibrationThresholds
    ) {
        val safe = samples.filter { !it.isUnsafe }
            .map { weights.score(it.yolo, it.cnn, it.area, it.text) }.sorted()
        val unsafe = samples.filter { it.isUnsafe }
            .map { weights.score(it.yolo, it.cnn, it.area, it.text) }.sorted()

        fun dist(name: String, v: List<Float>) {
            if (v.isEmpty()) { logger("$name scores: (none)"); return }
            fun q(p: Float) = v[((v.size - 1) * p).toInt().coerceIn(0, v.lastIndex)]
            logger(
                "%s scores: n=%d min=%.4f p25=%.4f p50=%.4f p75=%.4f p95=%.4f max=%.4f"
                    .format(name, v.size, v.first(), q(0.25f), q(0.5f), q(0.75f), q(0.95f), v.last())
            )
        }
        dist("safe  ", safe)
        dist("unsafe", unsafe)

        fun rate(v: List<Float>, th: Float) =
            if (v.isEmpty()) Float.NaN else v.count { it >= th }.toFloat() / v.size

        fun wilsonUpper(k: Int, n: Int): Double {
            if (n == 0) return Double.NaN
            val z = 1.96
            val p = k.toDouble() / n
            val z2 = z * z
            val centre = (p + z2 / (2.0 * n)) / (1.0 + z2 / n)
            val half = z * sqrt(p * (1.0 - p) / n + z2 / (4.0 * n * n)) / (1.0 + z2 / n)
            return centre + half
        }

        for ((name, th) in listOf("soft" to t.soft, "hard" to t.hard, "crit" to t.crit)) {
            val k = safe.count { it >= th }
            logger(
                "%s=%.4f  FPR=%.4f (95%% upper ~%.4f, %d of %d)  TPR=%.4f"
                    .format(name, th, rate(safe, th), wilsonUpper(k, safe.size), k, safe.size, rate(unsafe, th))
            )
        }
    }
}