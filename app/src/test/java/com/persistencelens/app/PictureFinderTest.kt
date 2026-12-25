package com.persistencelens.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PictureFinderTest {
    /** A screen on which the given rows have something in them. */
    private fun screen(vararg busy: IntRange) = IntArray(PictureFinder.ROWS * PictureFinder.COLS) { i ->
        if (busy.any { i / PictureFinder.COLS in it } && i % 2 == 0) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
    }

    @Test
    fun findsAWidePictureBetweenBlackBars() = assertEquals(90..160, PictureFinder.band(screen(3..8, 90..160, 240..250)))

    @Test
    fun aThinDarkLineDoesNotCutThePicture() = assertEquals(90..160, PictureFinder.band(screen(90..120, 123..160)))

    @Test
    fun ignoresFullScreensEmptyScreensAndSmallThings() {
        assertNull(PictureFinder.band(screen(0..255)))
        assertNull(PictureFinder.band(screen()))
        assertNull(PictureFinder.band(screen(10..20, 100..110)))
    }

    @Test
    fun findsAPictureAtTheBottom() = assertEquals(150..255, PictureFinder.band(screen(20..60, 150..255)))
}
