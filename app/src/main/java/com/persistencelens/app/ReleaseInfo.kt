package com.persistencelens.app

import org.json.JSONObject

/** The newest GitHub release, as far as the updater needs it. */
data class ReleaseInfo(val version: String, val apkUrl: String, val sizeBytes: Long, val sha256: String?) {
    companion object {
        /** Null when the release has no APK. Expects the answer of `releases/latest`. */
        fun parse(json: String): ReleaseInfo? {
            val o = JSONObject(json)
            val assets = o.optJSONArray("assets") ?: return null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (!a.optString("name").endsWith(".apk", ignoreCase = true)) continue
                val url = a.optString("browser_download_url")
                if (!url.startsWith("https://github.com/")) continue
                return ReleaseInfo(
                    version = o.optString("tag_name").trim().trimStart('v', 'V'),
                    apkUrl = url,
                    sizeBytes = a.optLong("size"),
                    sha256 = a.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")
                )
            }
            return null
        }

        /** Compares versions number by number, so 3.10 is newer than 3.9. A tag without numbers is never newer. */
        fun isNewer(candidate: String, current: String): Boolean {
            val a = numbers(candidate)
            val b = numbers(current)
            if (a.isEmpty()) return false
            for (i in 0 until maxOf(a.size, b.size)) {
                val d = a.getOrElse(i) { 0 }.compareTo(b.getOrElse(i) { 0 })
                if (d != 0) return d > 0
            }
            return false
        }

        private fun numbers(v: String): List<Int> =
            v.trim().trimStart('v', 'V').substringBefore('-').split('.').map { it.toIntOrNull() ?: return emptyList() }
    }
}
