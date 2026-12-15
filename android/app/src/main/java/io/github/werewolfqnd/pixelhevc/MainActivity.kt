package io.github.werewolfqnd.pixelhevc

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.TextView
import java.io.File

/**
 * Prototype test harness, driven from adb:
 *
 *   adb shell am start -n io.github.werewolfqnd.pixelhevc/.MainActivity \
 *       --es pipe surface|buffer|media3|info --es in /sdcard/Download/ForClaude/x.mp4 --ef mult 2.0
 *
 * Writes <out>/<name>.<pipe>.<mult>x.mp4 and appends to <out>/log.txt (out = <input dir>/out).
 */
class MainActivity : Activity() {
    private lateinit var view: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view = TextView(this).apply { textSize = 12f; setPadding(24, 48, 24, 24) }
        setContentView(ScrollView(this).apply { addView(view) })
        handle(intent)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: android.content.Intent) {
        val pipe = intent.getStringExtra("pipe") ?: "info"
        val input = File(intent.getStringExtra("in") ?: "/storage/emulated/0/Download/ForClaude/input.mp4")
        val mult = intent.getFloatExtra("mult", 2.0f)
        val outDir = File(input.parentFile, "out").apply { mkdirs() }
        val log = Log(File(outDir, "log.txt")) { line -> runOnUiThread { view.append(line + "\n") } }
        val out = File(outDir, input.nameWithoutExtension + ".$pipe.${"%.1f".format(mult)}x.mp4")

        log.i("=== pipe=$pipe in=${input.name} mult=$mult")
        if (pipe == "info") {
            Thread { Codecs.dump(log); log.i("=== DONE info") }.start()
            return
        }
        if (!input.canRead()) {
            log.i("ERROR cannot read input (grant MANAGE_EXTERNAL_STORAGE via appops)"); log.i("=== FAILED")
            return
        }
        val src = SourceInfo.read(input, log)
        val bitrate = (src.videoBitrate * mult).toInt()
        log.i("target bitrate ${bitrate / 1_000_000.0} Mb/s")
        out.delete()
        val t0 = System.currentTimeMillis()
        fun done(ok: Boolean, msg: String) {
            val s = (System.currentTimeMillis() - t0) / 1000.0
            if (ok) try {
                val t = Mp4Meta.creationTime(input)
                if (t != null) log.i("capture time copied into ${Mp4Meta.setCreationTime(out, t)} boxes")
                log.i("output location: ${Mp4Meta.location(out)}")
            } catch (e: Exception) { log.i("metadata patch failed: $e") }
            log.i("${if (ok) "=== DONE" else "=== FAILED"} $msg in ${"%.1f".format(s)} s -> ${out.name} ${out.length() / 1_000_000} MB")
        }
        when (pipe) {
            "surface", "buffer" -> Thread {
                try {
                    DirectTranscoder(input, out, src, bitrate, pipe == "surface", log, intent.getBooleanExtra("retime", false), intent.getStringExtra("dec")).run()
                    done(true, pipe)
                } catch (e: Throwable) {
                    log.i("EXCEPTION ${e.javaClass.simpleName}: ${e.message}")
                    e.stackTrace.take(8).forEach { log.i("   at $it") }
                    done(false, pipe)
                }
            }.start()
            "media3" -> Handler(Looper.getMainLooper()).post {
                Media3Runner.start(this, input, out, bitrate, log) { ok, msg -> done(ok, msg) }
            }
            else -> log.i("unknown pipe $pipe")
        }
    }
}

class Log(private val file: File, private val ui: (String) -> Unit) {
    fun i(msg: String) {
        android.util.Log.i("PixelHevc", msg)
        synchronized(Log::class.java) { try { file.appendText(msg + "\n") } catch (_: Exception) {} }
        ui(msg)
    }
}
