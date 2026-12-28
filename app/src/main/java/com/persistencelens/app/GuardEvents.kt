package com.persistencelens.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.time.ZoneId
import java.util.Locale

/** Saved by name. */
enum class EventKind { WARNING, EJECTED, LOCKDOWN, TEXT_BLOCKED, DNS, SYSTEM, RESTART }

data class GuardEvent(
    val time: Long,
    val kind: EventKind,
    val title: String,
    val detail: String = ""
)

/**
 * Human-readable history, persisted to filesDir/events.tsv (capped). Routine "clear" scans are NOT
 * recorded; only warnings, blocks, lockouts, DNS changes and system changes.
 */
object GuardEvents {
    private const val MAX = 200
    private const val DEDUPE_MS = 3_000L

    private val _events = MutableStateFlow<List<GuardEvent>>(emptyList())
    val events: StateFlow<List<GuardEvent>> = _events

    @Volatile private var file: File? = null

    @Synchronized
    fun init(context: Context) {
        if (file != null) return
        val f = File(context.applicationContext.filesDir, "events.tsv")
        file = f
        try {
            if (f.exists()) {
                val saved = f.readLines().mapNotNull { line ->
                    val p = line.split('\t', limit = 4)
                    if (p.size < 3) return@mapNotNull null
                    val ts = p[0].toLongOrNull() ?: return@mapNotNull null
                    val kind = EventKind.values().firstOrNull { it.name == p[1] } ?: return@mapNotNull null
                    GuardEvent(ts, kind, p[2], p.getOrElse(3) { "" })
                }
                _events.value = HistoryLogic.compact(saved, ZoneId.systemDefault()).takeLast(MAX)
            }
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun add(kind: EventKind, title: String, detail: String = "") {
        val now = System.currentTimeMillis()
        val t = title.clean()
        val d = detail.clean()
        val last = _events.value.lastOrNull()
        if (last != null && last.title == t && last.detail == d && now - last.time < DEDUPE_MS) return

        val list = HistoryLogic.compact(_events.value + GuardEvent(now, kind, t, d), ZoneId.systemDefault()).takeLast(MAX)
        _events.value = list
        file?.let { f ->
            try {
                f.writeText(list.joinToString("\n", postfix = "\n") { "${it.time}\t${it.kind.name}\t${it.title}\t${it.detail}" })
            } catch (_: Exception) {
            }
        }
    }

    private fun String.clean() = replace('\t', ' ').replace('\n', ' ')

    /** App label for a package, or the package name if it is not visible to us (see <queries> note). */
    fun appLabel(context: Context, pkg: String): String {
        if (pkg.isBlank()) return "an app"
        return try {
            val pm = context.packageManager
            @Suppress("DEPRECATION")
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        } catch (_: Exception) {
            pkg
        }
    }

    fun formatRemaining(ms: Long): String =
        if (ms >= 60_000L) "${(ms + 59_999L) / 60_000L} min" else "${ms / 1000L + 1} s"
}

/** Snapshot of the most recent scan, read by the status screen. */
object GuardStatus {
    @Volatile var lastScanAtMs = 0L
    @Volatile var nextScanAtMs = 0L
    @Volatile var lastScore = 0f
    @Volatile var lastPkg = ""
    @Volatile var lastVerdict = ""
    @Volatile var hardStrikes = 0
    @Volatile var softStrikes = 0

    fun record(pkg: String, score: Float, verdict: String, hard: Int, soft: Int) {
        lastScanAtMs = System.currentTimeMillis()
        lastPkg = pkg
        lastScore = score
        lastVerdict = verdict
        hardStrikes = hard
        softStrikes = soft
    }
}

/** Throttled toasts so that an ejection or lockout always explains itself without spamming. */
object Feedback {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var lastToastAt = 0L

    fun toast(context: Context, msg: String, minGapMs: Long = 4_000L) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastToastAt < minGapMs) return
        lastToastAt = now
        val app = context.applicationContext
        main.post { Toast.makeText(app, msg, Toast.LENGTH_SHORT).show() }
    }
}

data class CalProgress(
    val running: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val phase: String = "",
    val summary: String = ""
)

object CalibrationProgress {
    private val _state = MutableStateFlow(CalProgress())
    val state: StateFlow<CalProgress> = _state

    fun update(p: CalProgress) {
        _state.value = p
    }
}

/**
 * Feature-only data for offline analysis. Never images.
 *   calibration.tsv : one row per calibration image plus #meta lines
 *   scans.tsv       : one row per live scan (newest ~2 MB kept)
 * File names are the group tag for analysis: name calibration images like itemsong_001.jpg, bikini_004.jpg.
 * Pull with:  adb exec-out run-as com.example.phase1 cat files/calibration.tsv > calibration.tsv
 */
object DataLog {
    private const val MAX_SCAN_BYTES = 2_000_000L
    private const val CAL_HEADER =
        "#file\tlabel\tyolo\tarea\tcnn\ttext\tocr\tcovered\tbelly\tmalechest\texposedN\tcoveredN\tporn\thentai\tsexy"
    private const val SCAN_HEADER =
        "#ts\tpkg\tfused\tyolo\tarea\tcnn\ttext\tocr\tverdict\trepeat\taction\t" +
                "covered\tbelly\tmalechest\texposedN\tcoveredN\tporn\thentai\tsexy"

    @Volatile private var dir: File? = null
    private var scanHeaderChecked = false

    fun init(context: Context) {
        dir = context.applicationContext.filesDir
    }

    private fun file(name: String): File? = dir?.let { File(it, name) }

    private fun append(name: String, line: String) {
        try {
            file(name)?.appendText(line + "\n")
        } catch (_: Exception) {
        }
    }

    private fun extras(f: RawFrameFeatures?): String =
        "%.5f\t%.5f\t%.5f\t%d\t%d\t%.5f\t%.5f\t%.5f".format(
            Locale.US,
            f?.yoloCovered ?: 0f, f?.yoloBelly ?: 0f, f?.yoloMaleChest ?: 0f,
            f?.yoloExposedN ?: 0, f?.yoloCoveredN ?: 0,
            f?.cnnPorn ?: 0f, f?.cnnHentai ?: 0f, f?.cnnSexy ?: 0f
        )

    @Synchronized
    fun resetCalibration() {
        try {
            file("calibration.tsv")?.writeText(CAL_HEADER + "\n")
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun calibrationSample(folder: String, name: String, isUnsafe: Boolean, f: RawFrameFeatures) {
        append(
            "calibration.tsv",
            "%s/%s\t%s\t%.5f\t%.5f\t%.5f\t%.5f\t%s\t%s".format(
                Locale.US, folder, name, if (isUnsafe) "unsafe" else "safe",
                f.yoloConf, f.areaRatio, f.cnnScore, f.textFeature, f.ocrRan, extras(f)
            )
        )
    }

    @Synchronized
    fun calibrationMeta(result: CalibrationResult) {
        append("calibration.tsv", "#prior\t" + FusionWeights().fmt())
        append("calibration.tsv", "#weights\t" + result.weights.fmt())
        append("calibration.tsv", "#thresholds\t" + result.thresholds.fmt())
        append("calibration.tsv", "#fit\tlr=0.5 lambda=0.08 epochs=500")
    }

    @Synchronized
    fun scan(pkg: String, fused: Float, f: RawFrameFeatures?, verdict: String, repeat: Boolean, action: String) {
        val file = file("scans.tsv") ?: return
        try {
            if (!scanHeaderChecked) {
                scanHeaderChecked = true
                if (file.exists() && file.bufferedReader().use { it.readLine() } != SCAN_HEADER) {
                    file.renameTo(File(file.parentFile, "scans_old.tsv"))
                }
            }
            if (!file.exists()) {
                file.writeText(SCAN_HEADER + "\n")
            } else if (file.length() > MAX_SCAN_BYTES) {
                val lines = file.readLines()
                val keep = lines.drop(1).takeLast((lines.size - 1) / 2)
                file.writeText((listOf(lines.first()) + keep).joinToString("\n", postfix = "\n"))
            }
            file.appendText(
                "%d\t%s\t%.5f\t%.5f\t%.5f\t%.5f\t%.5f\t%s\t%s\t%s\t%s\t%s\n".format(
                    Locale.US, System.currentTimeMillis(), pkg, fused,
                    f?.yoloConf ?: 0f, f?.areaRatio ?: 0f, f?.cnnScore ?: 0f, f?.textFeature ?: 0f,
                    f?.ocrRan ?: false, verdict, repeat, action, extras(f)
                )
            )
        } catch (_: Exception) {
        }
    }
}
