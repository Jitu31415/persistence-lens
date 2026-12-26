package com.persistencelens.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseInfoTest {
    @Test
    fun comparesVersionsByNumber() {
        assertTrue(ReleaseInfo.isNewer("3.10", "3.9"))
        assertTrue(ReleaseInfo.isNewer("v4", "3.9.9"))
        assertTrue(ReleaseInfo.isNewer("3.1.1", "3.1"))
        assertFalse(ReleaseInfo.isNewer("3.1.0", "3.1"))
        assertFalse(ReleaseInfo.isNewer("3.0", "3.1"))
        assertFalse(ReleaseInfo.isNewer("nightly", "3.1"))
    }

    @Test
    fun readsTheApkFromARelease() {
        val r = ReleaseInfo.parse(
            """{"tag_name":"v3.2","assets":[{"name":"notes.txt","browser_download_url":"https://github.com/a/b/notes.txt"},
               {"name":"app.apk","size":42,"digest":"sha256:ab12","browser_download_url":"https://github.com/a/b/releases/download/v3.2/app.apk"}]}"""
        )!!
        assertEquals("3.2", r.version)
        assertEquals(42L, r.sizeBytes)
        assertEquals("ab12", r.sha256)
    }

    @Test
    fun ignoresReleasesWithoutAnApkFromGitHub() {
        assertNull(ReleaseInfo.parse("""{"tag_name":"v1","assets":[]}"""))
        assertNull(ReleaseInfo.parse("""{"tag_name":"v1","assets":[{"name":"x.apk","browser_download_url":"http://evil.example/x.apk"}]}"""))
    }

    @Test
    fun readsTheVersionFromTheReleasePage() {
        val r = ReleaseInfo.fromTagUrl("https://github.com/a/b/releases/tag/v4.1", "a/b")!!
        assertEquals("4.1", r.version)
        assertEquals("https://github.com/a/b/releases/download/v4.1/persistence-lens.apk", r.apkUrl)
        assertNull(ReleaseInfo.fromTagUrl("https://github.com/a/b/releases", "a/b"))
        assertNull(ReleaseInfo.fromTagUrl("https://evil.example/releases/tag/v9", "a/b"))
    }

    @Test
    fun showsPercentOrMegabytes() {
        assertEquals("0%", Updater.progress(0L, 157_007_586L))
        assertEquals("50%", Updater.progress(78_600_000L, 157_007_586L))
        assertEquals("100%", Updater.progress(157_007_586L, 157_007_586L))
        assertEquals("78 MB", Updater.progress(78_600_000L, 0L))
    }
}
