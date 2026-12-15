package io.github.werewolfqnd.pixelhevc

import android.os.Handler
import android.os.Looper

/**
 * Quality presets. Bitrate = multiplier × the source's video bitrate.
 * VMAF ranges: 14 Pixel 9 Pro XL videos, 15 s each, phone encoder (android/research/).
 */
enum class Preset(val label: String, val mult: Double, val vmafLow: Double, val vmafTypical: Double, val vmafHigh: Double) {
    SMALLEST("Smallest", 1.0, 93.0, 95.5, 99.0),
    SMALLER("Smaller", 1.5, 95.2, 97.3, 99.7),
    BALANCED("Balanced", 2.0, 96.1, 98.1, 99.9),
    BETTER("Better", 2.5, 96.7, 98.7, 99.9),
    HIGH("High", 3.0, 97.1, 98.9, 100.0),
    MAX("Max", 4.0, 97.5, 99.2, 100.0);

    val multLabel get() = if (mult % 1.0 == 0.0) "${mult.toInt()}×" else "$mult×"
}

/** The conversion queue, shared by the screen and the service. Main-thread only, except [update]. */
object Jobs {
    enum class St { WAITING, RUNNING, DONE, CHECK, FAILED, CANCELLED, SKIPPED }

    class Job(val src: Source, val preset: Preset) {
        @Volatile var status = St.WAITING
        @Volatile var progress = 0.0
        @Volatile var fps = 0.0
        var result: Converter.Result? = null
    }

    val list = mutableListOf<Job>()
    @Volatile var cancelRequested = false
    var batchStartMs = 0L
    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableSetOf<() -> Unit>()

    val running get() = list.any { it.status == St.WAITING || it.status == St.RUNNING }

    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }
    fun update() = main.post { listeners.toList().forEach { it() } }

    /** Summary of the finished batch, desktop-style: counts and totals, no file list. */
    fun summary(): String {
        val by = list.groupBy { it.status }
        val done = (by[St.DONE].orEmpty() + by[St.CHECK].orEmpty())
        val inBytes = done.sumOf { it.src.sizeBytes }
        val outBytes = done.sumOf { it.result?.outBytes ?: 0 }
        val secs = (System.currentTimeMillis() - batchStartMs) / 1000.0
        val sb = StringBuilder()
        sb.append("Converted ${by[St.DONE]?.size ?: 0} of ${list.size}")
        by[St.CHECK]?.let { sb.append(" · ${it.size} need a look (saved as HEVC_….CHECK.mp4)") }
        by[St.FAILED]?.let { sb.append(" · ${it.size} failed") }
        by[St.SKIPPED]?.let { sb.append(" · ${it.size} skipped (not AV1)") }
        by[St.CANCELLED]?.let { sb.append(" · ${it.size} cancelled") }
        if (done.isNotEmpty()) {
            sb.append("\n${Fmt.size(inBytes)} → ${Fmt.size(outBytes)}")
            if (inBytes > 0) sb.append(" (${"%.1f".format(outBytes.toDouble() / inBytes)}×)")
            sb.append(" in ${Fmt.hms(secs)}")
            val folders = done.mapNotNull { it.result?.folder }.distinct()
            sb.append("\nSaved to: ${folders.joinToString(", ")}")
        }
        return sb.toString()
    }
}
