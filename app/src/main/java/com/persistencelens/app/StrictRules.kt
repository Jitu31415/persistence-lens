package com.persistencelens.app

/**
 * What strict mode flags on top of normal mode. Measured on the calibration images, by picture alone and without
 * the text on them: 151 of 155 explicit images against 101 at the normal limit, 19 of 27 dance frames in
 * revealing clothes against none, and 1 of 106 ordinary screens against none. Wide pictures on an upright phone
 * are harder: 24 of 32 against 11. Covered breasts are left out on
 * purpose: the detector reports those for ordinary clothes too.
 */
object StrictRules {
    const val SCORE = 0.10f
    const val PICTURE = 0.30f
    const val REVEALING = 0.45f
    const val SEXY = 0.30f
    const val HENTAI = 0.50f

    /** For the picture on its own, see [PictureFinder]. From 0.55 down it was wrong on more ordinary screens. */
    const val SMALL_PICTURE = 0.60f

    /** More than this many explicit words send an app home at once. */
    const val WORD_LIMIT = 2
    const val FLAGS_IN_WINDOW = 2
    const val SCAN_INTERVAL_MS = 15_000L
    const val VIDEO_SCAN_INTERVAL_MS = 8_000L
    const val NEW_APP_GAP_MS = 4_000L

    /** [picture] is the main model, [revealing] the body detector, [sexy] and [hentai] come from [StyleClassifier]. */
    fun isFlagged(score: Float, picture: Float, revealing: Float, sexy: Float, hentai: Float, smallPicture: Float): Boolean =
        score >= SCORE || picture >= PICTURE || revealing >= REVEALING || sexy >= SEXY || hentai >= HENTAI ||
                smallPicture >= SMALL_PICTURE
}
