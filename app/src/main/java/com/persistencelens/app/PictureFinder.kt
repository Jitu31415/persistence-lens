package com.persistencelens.app

import android.graphics.Bitmap

/**
 * Finds the picture on a screen that shows it small, such as a wide video on an upright phone. The models see
 * the whole screen squeezed into a small square, where such a picture is easily missed.
 */
object PictureFinder {
    const val ROWS = 256
    const val COLS = 48
    private const val MIN_CONTRAST = 24
    private const val MAX_GAP = 2

    /** The part of [bitmap] with the picture, or null when it fills the screen or there is none. */
    fun find(bitmap: Bitmap): Bitmap? {
        val scaled = Bitmap.createScaledBitmap(bitmap, COLS, ROWS, true)
        val pixels = IntArray(ROWS * COLS)
        scaled.getPixels(pixels, 0, COLS, 0, 0, COLS, ROWS)
        if (scaled !== bitmap) scaled.recycle()
        val band = band(pixels) ?: return null
        val top = band.first * bitmap.height / ROWS
        val bottom = (band.last + 1) * bitmap.height / ROWS
        return Bitmap.createBitmap(bitmap, 0, top, bitmap.width, bottom - top)
    }

    /** The longest run of rows that aren't one plain colour. [pixels] is [ROWS] x [COLS], row by row. */
    fun band(pixels: IntArray): IntRange? {
        var best = IntRange.EMPTY
        var start = -1
        var end = -1
        for (y in 0 until ROWS) {
            if (isBusy(pixels, y)) {
                if (start < 0) start = y
                end = y
            } else if (start >= 0 && y - end > MAX_GAP) {
                if (best.isEmpty() || end - start > best.last - best.first) best = start..end
                start = -1
            }
        }
        if (start >= 0 && (best.isEmpty() || end - start > best.last - best.first)) best = start..end
        val height = if (best.isEmpty()) 0 else best.last - best.first + 1
        return best.takeIf { height >= ROWS * 0.12f && height <= ROWS * 0.8f }
    }

    private fun isBusy(pixels: IntArray, y: Int): Boolean {
        var min = 255
        var max = 0
        for (x in 0 until COLS) {
            val p = pixels[y * COLS + x]
            val luma = (((p shr 16) and 0xFF) * 299 + ((p shr 8) and 0xFF) * 587 + (p and 0xFF) * 114) / 1000
            if (luma < min) min = luma
            if (luma > max) max = luma
        }
        return max - min >= MIN_CONTRAST
    }
}
