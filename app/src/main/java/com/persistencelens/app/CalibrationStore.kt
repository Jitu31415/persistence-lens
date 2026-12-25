package com.persistencelens.app

import android.content.Context
import android.content.SharedPreferences

object CalibrationStore {

    private const val PREFS_NAME = "SecurityMatrix"

    private const val KEY_W_YOLO = "fusion_w_yolo"
    private const val KEY_W_CNN = "fusion_w_cnn"
    private const val KEY_W_AREA = "fusion_w_area"
    private const val KEY_W_TEXT = "fusion_w_text"
    private const val KEY_BIAS = "fusion_bias"

    private const val KEY_SOFT = "cal_ejection"
    private const val KEY_HARD = "cal_hard"
    private const val KEY_CRIT = "cal_critical"
    private const val KEY_IS_CALIBRATED = "cal_is_calibrated"
    private const val KEY_CAL_VERSION = "cal_version"

    // Bump whenever the feature set of FusionWeights changes; forces recalibration on next start.
    // 1 = (yolo, cnn, area)   2 = (yolo, cnn, area, text)
    // 3 = same features; calibration OCR gating now matches inference (forceOcr=false, no label leak)
    // 4 = YOLO also looks at three overlapping squares, which changes the yolo and area values
    private const val CAL_VERSION = 4

    /** The calibration images. They are only in debug builds; the public app uses [SHIPPED]. */
    const val IMAGES = "calibration.zip"

    fun hasImages(context: Context): Boolean = context.assets.list("")?.contains(IMAGES) == true

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isCalibrated(context: Context): Boolean = !hasImages(context) || hasOwnCalibration(context)

    private fun hasOwnCalibration(context: Context): Boolean {
        val p = prefs(context)
        return p.getBoolean(KEY_IS_CALIBRATED, false) && p.getInt(KEY_CAL_VERSION, 1) == CAL_VERSION
    }

    fun saveCalibration(context: Context, result: CalibrationResult) {
        prefs(context).edit()
            .putFloat(KEY_W_YOLO, result.weights.wYolo)
            .putFloat(KEY_W_CNN, result.weights.wCnn)
            .putFloat(KEY_W_AREA, result.weights.wArea)
            .putFloat(KEY_W_TEXT, result.weights.wText)
            .putFloat(KEY_BIAS, result.weights.bias)
            .putFloat(KEY_SOFT, result.thresholds.soft)
            .putFloat(KEY_HARD, result.thresholds.hard)
            .putFloat(KEY_CRIT, result.thresholds.crit)
            .putBoolean(KEY_IS_CALIBRATED, true)
            .putInt(KEY_CAL_VERSION, CAL_VERSION)
            .apply()
    }

    fun loadFusionWeights(context: Context): FusionWeights {
        if (!hasOwnCalibration(context)) return SHIPPED.weights
        val p = prefs(context)
        val d = SHIPPED.weights
        return FusionWeights(
            wYolo = p.getFloat(KEY_W_YOLO, d.wYolo),
            wCnn  = p.getFloat(KEY_W_CNN, d.wCnn),
            wArea = p.getFloat(KEY_W_AREA, d.wArea),
            wText = p.getFloat(KEY_W_TEXT, d.wText),
            bias  = p.getFloat(KEY_BIAS, d.bias)
        )
    }

    private fun limit(context: Context, key: String, shipped: Float): Float =
        if (hasOwnCalibration(context)) prefs(context).getFloat(key, shipped) else shipped

    fun getSoftThreshold(context: Context): Float = limit(context, KEY_SOFT, SHIPPED.thresholds.soft)
    fun getHardThreshold(context: Context): Float = limit(context, KEY_HARD, SHIPPED.thresholds.hard)
    fun getCriticalThreshold(context: Context): Float = limit(context, KEY_CRIT, SHIPPED.thresholds.crit)

    /**
     * Measured with a debug build on 289 images: 92% of explicit and none of 134 harmless images reached
     * the limit in cross-validation. Measure again whenever [CAL_VERSION] changes.
     */
    private val SHIPPED = CalibrationResult(
        FusionWeights(wYolo = 8.0722f, wCnn = 1.7693f, wArea = 6.0007f, wText = 6.1040f, bias = -4.8752f),
        CalibrationThresholds(soft = 0.08f, hard = 0.30f, crit = 0.60f)
    )
}
