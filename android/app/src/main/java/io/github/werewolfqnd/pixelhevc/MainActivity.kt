package io.github.werewolfqnd.pixelhevc

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private val PICK = 1

    /** Picked but not yet started. */
    private var picked = listOf<Source>()
    private var probing = false
    private var preset = Preset.BALANCED

    private lateinit var root: LinearLayout
    private val refresh = { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        preset = runCatching { Preset.valueOf(getPreferences(MODE_PRIVATE).getString("preset", "BALANCED")!!) }.getOrDefault(Preset.BALANCED)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(root) }
        // Android 15 draws apps edge to edge: keep the content clear of the status and navigation bars
        scroll.setOnApplyWindowInsetsListener { _, insets ->
            val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            root.setPadding(dp(20) + b.left, dp(16) + b.top, dp(20) + b.right, dp(24) + b.bottom)
            insets
        }
        setContentView(scroll)
        // needed to read videos with their GPS intact (and to read Pixel videos at all, see Source.original)
        if (checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.ACCESS_MEDIA_LOCATION), 3)
        handle(intent)
        render()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onResume() { super.onResume(); Jobs.listen(refresh); render() }
    override fun onPause() { super.onPause(); Jobs.unlisten(refresh) }

    private fun handle(i: Intent?) {
        val uris = when (i?.action) {
            Intent.ACTION_SEND -> listOfNotNull(i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> return
        }
        load(uris)
    }

    private fun load(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (Jobs.running) { Toast.makeText(this, "Wait for the current batch to finish", Toast.LENGTH_LONG).show(); return }
        Jobs.list.clear()
        picked = emptyList()
        probing = true
        render()
        thread {
            val s = uris.distinct().map { Source.probe(applicationContext, it) }
            runOnUiThread { picked = s; probing = false; render() }
        }
    }

    @Deprecated("Activity API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK || resultCode != RESULT_OK || data == null) return
        val uris = mutableListOf<Uri>()
        data.clipData?.let { c -> for (k in 0 until c.itemCount) uris += c.getItemAt(k).uri }
        if (uris.isEmpty()) data.data?.let { uris += it }
        load(uris)
    }

    private fun pick() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "video/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }, PICK)
    }

    private fun start() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        getPreferences(MODE_PRIVATE).edit().putString("preset", preset.name).apply()
        Jobs.list.clear()
        Jobs.cancelRequested = false
        Jobs.batchStartMs = System.currentTimeMillis()
        for (s in picked) Jobs.list += Jobs.Job(s, preset).also { if (!s.isAv1) it.status = Jobs.St.SKIPPED }
        picked = emptyList()
        startForegroundService(Intent(this, ConvertService::class.java))
        render()
    }

    // ---------- UI ----------

    private fun render() {
        root.removeAllViews()
        root.addView(text("Pixel HEVC", 26f, bold = true))
        root.addView(text("AV1 → HEVC 10-bit HDR, on the phone's hardware encoder. No green line.", 14f, dim = true).also { gap(it, 16) })
        when {
            Jobs.list.isNotEmpty() -> renderJobs()
            probing -> root.addView(text("Reading the videos…", 16f))
            picked.isNotEmpty() -> renderPicked()
            else -> renderEmpty()
        }
    }

    private fun renderEmpty() {
        root.addView(button("Choose videos") { pick() })
        root.addView(text("Or open a video in Google Photos → Share → Pixel HEVC.", 14f, dim = true).also { gap(it, 12) })
    }

    private fun renderPicked() {
        val av1 = picked.filter { it.isAv1 && it.error == null }
        root.addView(text(if (picked.size == 1) "1 video" else "${picked.size} videos", 18f, bold = true))
        for (s in picked) {
            root.addView(text(s.name, 15f).also { gap(it, 8) })
            val note = when {
                s.error != null -> " — will be skipped"
                !s.isAv1 -> " — not AV1, will be skipped"
                else -> ""
            }
            root.addView(text(s.describe() + note, 13f, dim = true))
        }

        if (av1.isNotEmpty()) {
            val inBytes = av1.sumOf { it.sizeBytes }
            root.addView(text("Quality", 18f, bold = true).also { gap(it, 24) })
            val group = RadioGroup(this)
            for (p in Preset.values()) {
                val out = av1.sumOf { it.predictedBytes(p.mult) }
                val rb = RadioButton(this).apply {
                    id = View.generateViewId()
                    text = "${p.label} · ${p.multLabel} bitrate\n" +
                        "≈ ${Fmt.size(out)} (${"%.1f".format(out.toDouble() / inBytes)}× the original) · " +
                        "VMAF typically ${fmt(p.vmafTypical)}, ${fmt(p.vmafLow)}–${fmt(p.vmafHigh)}"
                    textSize = 15f
                    setPadding(dp(8), dp(10), 0, dp(10))
                    isChecked = p == preset
                    setOnClickListener { preset = p }
                }
                group.addView(rb)
            }
            root.addView(group)
            root.addView(text(
                "Size is exact to about ±2 %. VMAF: 100 = identical to the original, 95+ hard to tell apart, " +
                    "98+ practically transparent. Dark, noisy night scenes land at the low end.",
                12f, dim = true,
            ))
            root.addView(button("Convert ${av1.size}") { start() }.also { gap(it, 16) })
        } else {
            root.addView(text("Nothing to convert: only AV1 videos are supported.", 15f).also { gap(it, 16) })
        }
        root.addView(button("Choose other videos") { pick() })
    }

    private fun renderJobs() {
        val active = Jobs.running
        root.addView(text(if (active) "Converting · ${Jobs.list.first().preset.label} ${Jobs.list.first().preset.multLabel}" else "Done", 18f, bold = true))
        for (j in Jobs.list) {
            root.addView(text(j.src.name, 15f).also { gap(it, 10) })
            val line = when (j.status) {
                Jobs.St.WAITING -> "waiting · ≈ ${Fmt.size(j.src.predictedBytes(j.preset.mult))}"
                Jobs.St.RUNNING -> "${(j.progress * 100).toInt()}% · ${j.fps.toInt()} fps" +
                    if (j.fps > 0 && j.progress > 0.01) " · ${Fmt.hms(eta(j))} left" else ""
                Jobs.St.DONE -> "✓ ${Fmt.size(j.src.sizeBytes)} → ${Fmt.size(j.result!!.outBytes)} · ${j.src.outName}"
                Jobs.St.CHECK -> "⚠ saved as ${j.src.checkName}: ${j.result?.msg}"
                Jobs.St.FAILED -> "✗ ${j.result?.msg}"
                Jobs.St.CANCELLED -> "cancelled"
                Jobs.St.SKIPPED -> "skipped: ${j.src.error ?: "not AV1"}"
            }
            root.addView(text(line, 13f, dim = j.status == Jobs.St.WAITING))
            if (j.status == Jobs.St.RUNNING) root.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000; progress = (j.progress * 1000).toInt()
            })
        }
        if (active) {
            root.addView(text("You can leave the app; conversion continues in the background.", 12f, dim = true).also { gap(it, 16) })
            root.addView(button(if (Jobs.cancelRequested) "Cancelling…" else "Cancel") {
                Jobs.cancelRequested = true; render()
            })
        } else {
            root.addView(text(Jobs.summary(), 15f).also { gap(it, 20) })
            root.addView(button("Convert more videos") { Jobs.list.clear(); pick() }.also { gap(it, 16) })
        }
    }

    private fun eta(j: Jobs.Job): Double {
        val framesLeft = (1 - j.progress) * j.src.durationUs / 1e6 * j.src.frameRate
        return framesLeft / j.fps
    }

    private fun fmt(v: Double) = if (v >= 99.95) "100" else "%.1f".format(v)
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun gap(v: View, top: Int) {
        v.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) }
    }

    private fun text(s: String, size: Float, bold: Boolean = false, dim: Boolean = false) = TextView(this).apply {
        text = s; textSize = size
        if (bold) setTypeface(typeface, Typeface.BOLD)
        if (dim) alpha = 0.7f
    }

    private fun button(s: String, onClick: () -> Unit) = Button(this).apply {
        text = s; isAllCaps = false; gravity = Gravity.CENTER
        setOnClickListener { onClick() }
    }
}
