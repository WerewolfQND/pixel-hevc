package io.github.werewolfqnd.pixelhevc

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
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
    private lateinit var scroll: ScrollView
    private var shown = ""
    private var scrollToList = false
    private var scrollToHeading: View? = null
    private val refresh = { render() }
    private var banner: Bitmap? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        preset = runCatching { Preset.valueOf(getPreferences(MODE_PRIVATE).getString("preset", "BALANCED")!!) }.getOrDefault(Preset.BALANCED)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        banner = BitmapFactory.decodeResource(resources, R.drawable.banner, BitmapFactory.Options().apply { inScaled = false })
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS   // no jump to a focused view on re-render
        scroll = ScrollView(this).apply { addView(root); setBackgroundColor(C.bg) }
        // Android 15 draws apps edge to edge: keep the content clear of the status and navigation bars
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            v.setPadding(0, b.top, 0, 0)          // content scrolls under nothing: clipped below the status bar
            root.setPadding(dp(16) + b.left, dp(8), dp(16) + b.right, dp(24) + b.bottom)
            insets
        }
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (!night) window.insetsController?.setSystemBarsAppearance(
            android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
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
        preset = Preset.BALANCED   // the recommended step is the default for every new pick
        probing = true
        render()
        thread {
            val s = uris.distinct().map { Source.probe(applicationContext, it) }
            runOnUiThread { picked = s; probing = false; scrollToList = true; render() }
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
        for (s in picked) Jobs.list += Jobs.Job(s, preset).also { if (!s.isAv1 || s.error != null) it.status = Jobs.St.SKIPPED }
        picked = emptyList()
        startForegroundService(Intent(this, ConvertService::class.java))
        render()
    }

    private fun play(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: Exception) {
            Toast.makeText(this, "No app to play the video", Toast.LENGTH_SHORT).show()
        }
    }

    // ------------------------------------------------------------------ screens

    private fun render() {
        val screen = when {
            Jobs.list.isNotEmpty() -> if (Jobs.running) "jobs" else "done"
            probing -> "probing"
            picked.isNotEmpty() -> "picked"
            else -> "empty"
        }
        val y = scroll.scrollY
        root.removeAllViews()
        root.addView(header())
        // a new screen starts at the top; a refresh of the same screen keeps its place
        val newScreen = screen != shown
        shown = screen
        if (!newScreen) scroll.post { scroll.scrollTo(0, y) }
        else if (screen != "picked") scroll.post { scroll.scrollTo(0, 0) }
        when {
            Jobs.list.isNotEmpty() -> renderJobs()
            probing -> root.addView(card { pad(it, 20); it.gravity = Gravity.CENTER_HORIZONTAL
                it.addView(android.widget.ProgressBar(this).apply { indeterminateTintList = ColorStateList.valueOf(C.accent) })
                it.addView(text("Reading the videos…", 15f, C.fg2).also { v -> top(v, 8) })
            }.also { top(it, 12) })
            picked.isNotEmpty() -> renderPicked()
            else -> renderEmpty()
        }
    }

    /** The transparent pixel-art banner. */
    private fun header(): View {
        val b = banner ?: return text("Pixel HEVC", 26f, C.fg, bold = true)
        val img = ImageView(this).apply {
            setImageDrawable(BitmapDrawable(resources, b).apply { isFilterBitmap = false })   // keep the pixels sharp
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        return FrameLayout(this).apply {
            setPadding(dp(4), dp(6), dp(4), dp(2))
            addView(img, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(160)))
        }
    }

    private fun renderEmpty() {
        root.addView(pill("Choose videos", primary = true) { pick() }.also { top(it, 20) })
        root.addView(text("or in Google Photos: open a video → Share → Pixel HEVC", 13f, C.fg2).apply {
            gravity = Gravity.CENTER; top(this, 10)
        })
        root.addView(section("What it does"))
        root.addView(card {
            pad(it, 16)
            it.addView(feature("▦", "No green line", "Decodes and encodes on the phone's own hardware, without the GPU step that puts a stripe on Google Photos' export."))
            it.addView(feature("◐", "HDR stays HDR", "HEVC 10-bit HLG, every frame and the original timing. Audio is copied untouched."))
            it.addView(feature("⌖", "Date, place, camera info", "Recording time, GPS and Pixel metadata are copied. Saved as HEVC_<name>.mp4 next to the original."))
            it.addView(feature("⏱", "Fast", "About 50 frames per second for 4K: a 1-minute video takes a bit over a minute."))
        })
        root.addView(text("Only AV1 videos (Pixel Video Boost and Night Sight Video) are converted. Originals are never changed.", 12f, C.fg2).apply { top(this, 12); gravity = Gravity.CENTER })
    }

    private fun renderPicked() {
        val av1 = picked.filter { it.isAv1 && it.error == null }
        val heading = section(if (picked.size == 1) "1 video" else "${picked.size} videos")
        root.addView(heading)
        // a fresh pick opens with the video list at the top, the banner scrolled away
        if (scrollToList) { scrollToList = false; scrollToHeading = heading }
        for (s in picked) root.addView(videoCard(s).also { top(it, 8) })

        if (av1.isEmpty()) {
            root.addView(text("Nothing to convert: only AV1 videos are supported.", 15f, C.fg).also { top(it, 16) })
            root.addView(pill("Choose other videos", primary = false) { pick() }.also { top(it, 16) })
            scrollToHeading?.let { h -> scrollToHeading = null; scrollTo(h) }
            return
        }
        val inBytes = av1.sumOf { it.sizeBytes }
        root.addView(section("Quality"))
        val name = text("", 20f, C.fg, bold = true)
        val rec = chip("Recommended", C.accent)
        val ratio = text("", 13f, C.fg2)
        val vmafLine = text("", 14f, C.fg, bold = true)
        val vmafRange = text("", 12f, C.fg2)
        val range = RangeBar(this)
        val info = text(INFO, 13f, C.fg2).apply { visibility = View.GONE; background = round(C.accentSoft, 16f); pad(this, 12) }
        val outV = text("", 17f, C.fg, bold = true)
        val timeV = text("", 17f, C.fg, bold = true)
        val secs = av1.sumOf { it.durationUs / 1e6 * it.fps } / 50.0
        fun show() {
            val out = av1.sumOf { it.predictedBytes(preset.mult) }
            name.text = "${preset.label} ≈ ${Fmt.size(out)}"
            rec.visibility = if (preset == Preset.BALANCED) View.VISIBLE else View.GONE
            ratio.text = "%.1f× the original size · %s bitrate".format(out.toDouble() / inBytes, preset.multLabel)
            vmafLine.text = "VMAF ${fmt(preset.vmafTypical)} typical"
            vmafRange.text = "Range ${fmt(preset.vmafLow)}–${fmt(preset.vmafHigh)} on 14 Pixel videos"
            range.set(preset)
            outV.text = "≈ ${Fmt.size(out)}"
            timeV.text = "≈ ${duration(secs)}"
        }
        root.addView(card {
            pad(it, 16)
            it.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                addView(name)
                addView(rec.also { r -> (r.layoutParams as LinearLayout.LayoutParams).marginStart = dp(8) })
                addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
                addView(text("i", 15f, C.accent, bold = true).apply {
                    gravity = Gravity.CENTER
                    background = ripple(round(Color.TRANSPARENT, 16f, C.accent, 2)); isClickable = true
                    contentDescription = "What the numbers mean"
                    setOnClickListener { info.visibility = if (info.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
                }, LinearLayout.LayoutParams(dp(32), dp(32)))
            })
            it.addView(ratio)
            it.addView(info.also { v -> top(v, 10) })
            it.addView(Slider(this, Preset.values().map { p -> p.multLabel }, Preset.values().indexOf(Preset.BALANCED), preset.ordinal) { i ->
                preset = Preset.values()[i]; show()
            }.also { v -> top(v, 12); v.layoutParams.height = dp(64) })
            it.addView(vmafLine.also { v -> top(v, 8) })
            it.addView(range.also { v -> top(v, 8); v.layoutParams.height = dp(18) })
            it.addView(vmafRange.also { v -> top(v, 6) })
        }.also { top(it, 8) })

        // summary of the choice
        root.addView(card {
            pad(it, 16)
            it.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                for ((label, v) in listOf("Original" to text(Fmt.size(inBytes), 17f, C.fg, bold = true), "HEVC copy" to outV, "Time" to timeV))
                    addView(LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                        addView(v.apply { gravity = Gravity.CENTER })
                        addView(text(label, 12f, C.fg2).apply { gravity = Gravity.CENTER })
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            })
        }.also { top(it, 14) })
        show()
        root.addView(pill(if (av1.size == 1) "Convert" else "Convert ${av1.size} videos", primary = true) { start() }.also { top(it, 14) })
        root.addView(pill("Choose other videos", primary = false) { pick() }.also { top(it, 8) })
        scrollToHeading?.let { h -> scrollToHeading = null; scrollTo(h) }
    }

    /** Smooth-scrolls [h] to the top of the screen, adding room at the bottom when the page is too short for that. */
    private fun scrollTo(h: View) {
        val spacer = View(this)
        root.addView(spacer, LinearLayout.LayoutParams(1, 0))
        root.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                if (h.parent == null) { root.viewTreeObserver.removeOnGlobalLayoutListener(this); return }
                val view = scroll.height - scroll.paddingTop
                if (view <= 0) return
                val extra = (h.top + view - (root.height - spacer.height)).coerceAtLeast(0)
                if (spacer.layoutParams.height != extra) { spacer.layoutParams.height = extra; spacer.requestLayout(); return }
                root.viewTreeObserver.removeOnGlobalLayoutListener(this)
                scroll.smoothScrollTo(0, h.top)
            }
        })
    }

    private fun renderJobs() {
        val active = Jobs.running
        val p = Jobs.list.first().preset
        if (active) {
            val cur = Jobs.list.firstOrNull { it.status == Jobs.St.RUNNING }
            val doneCount = Jobs.list.count { it.status != Jobs.St.WAITING && it.status != Jobs.St.RUNNING }
            root.addView(section("Converting · ${p.label} ${p.multLabel}"))
            if (cur != null) root.addView(card {
                pad(it, 16)
                it.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    addView(thumb(cur.src, 64))
                    addView(LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, 0, 0)
                        addView(text(cur.src.name, 14f, C.fg, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE })
                        addView(text("Video ${doneCount + 1} of ${Jobs.list.size}", 13f, C.fg2))
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(text("${(cur.progress * 100).toInt()}%", 30f, C.accent, bold = true))
                })
                it.addView(bar(cur.progress, 10).also { v -> top(v, 14) })
                val speed = if (cur.src.fps > 0) cur.fps / cur.src.fps else 0.0
                it.addView(statsRow(listOf(
                    "Speed" to if (cur.fps > 0) "${cur.fps.toInt()} fps" else "…",
                    "Realtime" to if (speed > 0) "%.1f×".format(speed) else "…",
                    "Left" to if (cur.fps > 0 && cur.progress > 0.01) duration(eta(cur)) else "…",
                )).also { v -> top(v, 14) })
            }.also { top(it, 10) })
            val others = Jobs.list.filter { it !== cur }
            if (others.isNotEmpty()) {
                root.addView(section("Queue"))
                root.addView(card { pad(it, 8); for (j in others) it.addView(jobRow(j)) }.also { top(it, 8) })
            }
            root.addView(text("You can leave the app: conversion continues in the background and shows in the notification.", 12f, C.fg2).apply {
                top(this, 12); gravity = Gravity.CENTER })
            root.addView(pill(if (Jobs.cancelRequested) "Cancelling…" else "Cancel", primary = false, danger = true) {
                Jobs.cancelRequested = true; render()
            }.also { top(it, 12) })
        } else {
            val by = Jobs.list.groupBy { it.status }
            val ok = by[Jobs.St.DONE].orEmpty()
            val done = ok + by[Jobs.St.CHECK].orEmpty()
            val inBytes = done.sumOf { it.src.sizeBytes }
            val outBytes = done.sumOf { it.result?.outBytes ?: 0 }
            val allOk = ok.size == Jobs.list.size
            root.addView(card {
                pad(it, 18); it.gravity = Gravity.CENTER_HORIZONTAL
                it.addView(text(if (allOk) "✓" else "!", 34f, if (allOk) C.good else C.warn, bold = true).apply { gravity = Gravity.CENTER })
                it.addView(text(if (allOk) "All done" else "Finished", 22f, C.fg, bold = true).apply { gravity = Gravity.CENTER })
                it.addView(text("Converted ${ok.size} of ${Jobs.list.size} · ${p.label} ${p.multLabel}", 14f, C.fg2).apply { gravity = Gravity.CENTER })
                if (done.isNotEmpty()) {
                    it.addView(statsRow(listOf(
                        "Before" to Fmt.size(inBytes),
                        "After" to Fmt.size(outBytes),
                        "Time" to duration(done.sumOf { j -> j.result?.secs ?: 0.0 }),
                    )).also { v -> top(v, 16) })
                    val folders = done.mapNotNull { j -> j.result?.folder }.distinct().joinToString(", ")
                    it.addView(text("Saved to $folders", 13f, C.fg2).apply { gravity = Gravity.CENTER; top(this, 12) })
                }
            }.also { top(it, 14) })
            root.addView(section("Videos"))
            root.addView(card { pad(it, 8); for (j in Jobs.list) it.addView(jobRow(j)) }.also { top(it, 8) })
            root.addView(pill("Convert more videos", primary = true) { Jobs.list.clear(); pick() }.also { top(it, 16) })
        }
    }

    // ------------------------------------------------------------------ pieces

    private fun videoCard(s: Source): View = card {
        pad(it, 12)
        it.orientation = LinearLayout.HORIZONTAL
        it.gravity = Gravity.CENTER_VERTICAL
        it.addView(thumb(s, 72))
        it.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, 0, 0)
            addView(text(s.name, 14f, C.fg, bold = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.MIDDLE })
            // one row when they fit, wrapping only on narrow screens
            val chips = Flow(this@MainActivity, dp(5), dp(5))
            if (s.error != null) chips.addView(chip("can't read", C.bad))
            else {
                chips.addView(chip(codecName(s), if (s.isAv1) C.accent else C.bad))
                hdr(s)?.let { h -> chips.addView(chip(h, C.accent)) }
                chips.addView(chip(res(s), C.fg2))
                chips.addView(chip(s.fpsLabel, C.fg2))
            }
            addView(chips.also { c -> top(c, 6) })
            val info = if (s.error != null) s.error!! else
                "${Fmt.hms(s.durationUs / 1e6).removePrefix("00:")} · ${Fmt.size(s.sizeBytes)} · ${"%.0f".format(s.videoBitrate / 1e6)} Mb/s" +
                    if (!s.isAv1) " · not AV1, will be skipped" else ""
            addView(text(info, 12f, if (s.isAv1 && s.error == null) C.fg2 else C.bad).also { v -> top(v, 6) })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    /** Step slider: a track with a tick and a label per step, the chosen step filled, one marked as recommended. */
    private inner class Slider(ctx: android.content.Context, val labels: List<String>, val recommended: Int, var pos: Int,
                               val onChange: (Int) -> Unit) : View(ctx) {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private val r = dp(14).toFloat()
        private fun xAt(i: Int) = r + (width - 2 * r) * i / (labels.size - 1)
        override fun onDraw(c: android.graphics.Canvas) {
            val y = dp(18).toFloat()
            paint.strokeCap = android.graphics.Paint.Cap.ROUND
            paint.strokeWidth = dp(6).toFloat()
            paint.color = C.line; c.drawLine(xAt(0), y, xAt(labels.size - 1), y, paint)
            paint.color = C.accent; c.drawLine(xAt(0), y, xAt(pos), y, paint)
            paint.textAlign = android.graphics.Paint.Align.CENTER
            paint.textSize = dp(13).toFloat()
            for (i in labels.indices) {
                paint.style = android.graphics.Paint.Style.FILL
                paint.color = if (i <= pos) C.onAccentSoft else C.fg2
                c.drawCircle(xAt(i), y, dp(2).toFloat(), paint)
                paint.color = if (i == pos) C.accent else C.fg2
                paint.typeface = if (i == pos || i == recommended) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.DEFAULT
                c.drawText(labels[i], xAt(i), y + dp(32), paint)
                if (i == recommended) { paint.textSize = dp(10).toFloat(); c.drawText("★", xAt(i), y + dp(46), paint); paint.textSize = dp(13).toFloat() }
            }
            paint.color = C.accent; c.drawCircle(xAt(pos), y, r - dp(2), paint)
            paint.color = C.surface; c.drawCircle(xAt(pos), y, dp(5).toFloat(), paint)
        }
        override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
            parent.requestDisallowInterceptTouchEvent(true)
            val i = (((e.x - r) / (width - 2 * r)) * (labels.size - 1)).let { Math.round(it) }.coerceIn(0, labels.size - 1)
            if (i != pos) { pos = i; performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK); invalidate(); onChange(i) }
            if (e.action == android.view.MotionEvent.ACTION_UP) performClick()
            return true
        }
        override fun performClick() = super.performClick()
    }

    /** VMAF range bar on a 92–100 scale: the measured range, with a dot at the typical value. */
    private inner class RangeBar(ctx: android.content.Context) : View(ctx) {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private var p = Preset.BALANCED
        fun set(v: Preset) { p = v; invalidate() }
        override fun onDraw(c: android.graphics.Canvas) {
            val lo = 92.0; val hi = 100.0; val d = dp(9).toFloat(); val y = height / 2f
            fun x(v: Double) = (d + (width - 2 * d) * ((v - lo) / (hi - lo)).coerceIn(0.0, 1.0)).toFloat()
            paint.strokeCap = android.graphics.Paint.Cap.ROUND; paint.strokeWidth = dp(6).toFloat()
            paint.color = C.line; c.drawLine(x(lo), y, x(hi), y, paint)
            paint.color = C.accent; paint.alpha = 140; c.drawLine(x(p.vmafLow), y, x(p.vmafHigh), y, paint)
            paint.alpha = 255; c.drawCircle(x(p.vmafTypical), y, d - dp(1), paint)
            paint.color = C.surface; c.drawCircle(x(p.vmafTypical), y, dp(3).toFloat(), paint)
        }
    }

    private fun jobRow(j: Jobs.Job): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8), dp(8), dp(8), dp(8))
        addView(thumb(j.src, 44))
        val (icon, color, line) = when (j.status) {
            Jobs.St.WAITING -> Triple("…", C.fg2, "waiting · ≈ ${Fmt.size(j.src.predictedBytes(j.preset.mult))}")
            Jobs.St.RUNNING -> Triple("↻", C.accent, "${(j.progress * 100).toInt()}%")
            Jobs.St.DONE -> Triple("✓", C.good, "${Fmt.size(j.src.sizeBytes)} → ${Fmt.size(j.result?.outBytes ?: 0)} · ${duration(j.result?.secs ?: 0.0)}")
            Jobs.St.CHECK -> Triple("!", C.warn, "saved as ${j.src.checkName}: ${j.result?.msg}")
            Jobs.St.FAILED -> Triple("✕", C.bad, j.result?.msg ?: "failed")
            Jobs.St.CANCELLED -> Triple("–", C.fg2, "cancelled")
            Jobs.St.SKIPPED -> Triple("–", C.fg2, "skipped: ${j.src.error ?: "not AV1"}")
        }
        addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(8), 0)
            addView(text(if (j.status == Jobs.St.DONE) j.src.outName else j.src.name, 13f, C.fg, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE })
            addView(text(line, 12f, if (j.status == Jobs.St.DONE || j.status == Jobs.St.WAITING) C.fg2 else color).apply { maxLines = 2 })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val out = j.result?.uri
        if (out != null && (j.status == Jobs.St.DONE || j.status == Jobs.St.CHECK)) {
            addView(text("▶", 18f, C.accent, bold = true).apply {
                gravity = Gravity.CENTER
                background = ripple(round(C.accentSoft, 20f)); isClickable = true
                setOnClickListener { play(out) }
                contentDescription = "Play the HEVC copy"
            }, LinearLayout.LayoutParams(dp(40), dp(40)))
        } else addView(text(icon, 18f, color, bold = true).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(dp(40), dp(40)))
    }

    private fun feature(icon: String, title: String, body: String): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, dp(6), 0, dp(6))
        addView(text(icon, 18f, C.accent).apply {
            gravity = Gravity.CENTER; background = round(C.accentSoft, 18f)
        }, LinearLayout.LayoutParams(dp(36), dp(36)))
        addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, 0, 0)
            addView(text(title, 15f, C.fg, bold = true))
            addView(text(body, 13f, C.fg2))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun statsRow(items: List<Pair<String, String>>): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        for ((label, value) in items) addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            addView(text(value, 17f, C.fg, bold = true).apply { gravity = Gravity.CENTER })
            addView(text(label, 12f, C.fg2).apply { gravity = Gravity.CENTER })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun bar(frac: Double, h: Int): View = FrameLayout(this).apply {
        background = round(C.line, h / 2f + 1)
        val fill = View(context).apply { background = round(C.accent, h / 2f + 1) }
        addView(fill, FrameLayout.LayoutParams(0, dp(h)))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(h))
        addOnLayoutChangeListener { _, l, _, r, _, _, _, _, _ ->
            val w = ((r - l) * frac.coerceIn(0.0, 1.0)).toInt().coerceAtLeast(dp(h))
            if (fill.layoutParams.width != w) post { fill.layoutParams = FrameLayout.LayoutParams(w, dp(h)) }
        }
    }

    private fun thumb(s: Source, size: Int): View = FrameLayout(this).apply {
        background = round(C.line, 14f)
        clipToOutline = true
        val b = s.thumb
        if (b != null) addView(ImageView(context).apply { setImageBitmap(b); scaleType = ImageView.ScaleType.CENTER_CROP },
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        else addView(text("▶", 18f, C.fg2).apply { gravity = Gravity.CENTER },
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    private fun chip(s: String, color: Int): View = text(s, 11f, color, bold = true).apply {
        setPadding(dp(6), dp(2), dp(6), dp(2))
        maxLines = 1
        background = round(Color.argb(if (night) 60 else 32, Color.red(color), Color.green(color), Color.blue(color)), 10f)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    /** Lays children out left to right, wrapping to a new line when the next one doesn't fit. */
    private class Flow(ctx: android.content.Context, val gapX: Int, val gapY: Int) : ViewGroup(ctx) {
        override fun generateDefaultLayoutParams() = ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        override fun generateLayoutParams(p: ViewGroup.LayoutParams?) = ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        override fun checkLayoutParams(p: ViewGroup.LayoutParams?) = true
        override fun onMeasure(wSpec: Int, hSpec: Int) {
            val maxW = MeasureSpec.getSize(wSpec)
            var x = 0; var y = 0; var lineH = 0; var usedW = 0
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                c.measure(MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED)
                if (x > 0 && x + c.measuredWidth > maxW) { x = 0; y += lineH + gapY; lineH = 0 }
                x += c.measuredWidth + gapX; usedW = maxOf(usedW, x - gapX); lineH = maxOf(lineH, c.measuredHeight)
            }
            setMeasuredDimension(if (MeasureSpec.getMode(wSpec) == MeasureSpec.EXACTLY) maxW else usedW, y + lineH)
        }
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val maxW = r - l
            var x = 0; var y = 0; var lineH = 0
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                if (x > 0 && x + c.measuredWidth > maxW) { x = 0; y += lineH + gapY; lineH = 0 }
                c.layout(x, y, x + c.measuredWidth, y + c.measuredHeight)
                x += c.measuredWidth + gapX; lineH = maxOf(lineH, c.measuredHeight)
            }
        }
    }

    private fun pill(s: String, primary: Boolean, danger: Boolean = false, onClick: () -> Unit): View = TextView(this).apply {
        text = s; textSize = 16f; gravity = Gravity.CENTER
        setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
        setTextColor(if (primary) C.onAccent else if (danger) C.bad else C.accent)
        background = ripple(if (primary) round(C.accent, 28f) else round(Color.TRANSPARENT, 28f, if (danger) C.bad else C.line, 1))
        isClickable = true
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54))
    }

    private fun section(s: String): View = text(s, 14f, C.accent, bold = true).apply {
        setPadding(dp(4), dp(22), 0, 0)
    }

    private fun card(fill: (LinearLayout) -> Unit): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = round(C.surface, 24f)
        fill(this)
    }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color)
        if (bold) setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
    }

    // ------------------------------------------------------------------ helpers

    private fun codecName(s: Source) = when (s.codecMime) {
        android.media.MediaFormat.MIMETYPE_VIDEO_AV1 -> "AV1"
        android.media.MediaFormat.MIMETYPE_VIDEO_HEVC -> "HEVC"
        android.media.MediaFormat.MIMETYPE_VIDEO_AVC -> "H.264"
        else -> s.codecMime?.substringAfter('/')?.uppercase() ?: "?"
    }

    private fun hdr(s: Source) = when (s.transfer) {
        android.media.MediaFormat.COLOR_TRANSFER_HLG -> "HDR HLG"
        android.media.MediaFormat.COLOR_TRANSFER_ST2084 -> "HDR10"
        else -> null
    }

    /** Full resolution as shown (portrait videos are stored landscape with a rotation). */
    private fun res(s: Source) = if (s.rotation == 90 || s.rotation == 270) "${s.height}×${s.width}" else "${s.width}×${s.height}"

    private fun duration(sec: Double): String {
        val t = sec.toLong().coerceAtLeast(0)
        return when {
            t >= 3600 -> "${t / 3600} h ${t / 60 % 60} min"
            t >= 60 -> "${t / 60} min ${t % 60} s"
            else -> "$t s"
        }
    }

    private fun eta(j: Jobs.Job): Double {
        val framesLeft = (1 - j.progress) * j.src.durationUs / 1e6 * j.src.fps
        return framesLeft / j.fps
    }

    private val INFO = "Bitrate: the copy gets this many times the original video's bitrate. HEVC needs more bits than AV1 for the same picture, so the copy is bigger than the original.\n\n" +
        "Size: predicted from the bitrate, exact to about ±2\u00a0%.\n\n" +
        "VMAF: how close the copy looks to the original, scored by Netflix's video quality metric. 100\u00a0= identical, 95+ hard to tell apart, 98+ practically identical.\n\n" +
        "Typical and range: the middle and the spread measured on 14 Pixel 9 Pro XL videos. Dark, noisy night scenes land at the low end.\n\n" +
        "Recommended: Balanced (2×) keeps the copy practically identical at a moderate size."

    private fun fmt(v: Double) = if (v >= 99.95) "100" else "%.1f".format(v)
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun pad(v: View, p: Int) = v.setPadding(dp(p), dp(p), dp(p), dp(p))
    private fun top(v: View, m: Int) {
        val lp = (v.layoutParams as? LinearLayout.LayoutParams)
            ?: LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(m); v.layoutParams = lp
    }

    private fun round(color: Int, radiusDp: Float, stroke: Int = 0, strokeDp: Int = 0) = GradientDrawable().apply {
        setColor(color); cornerRadius = radiusDp * resources.displayMetrics.density
        if (strokeDp > 0) setStroke(dp(strokeDp), stroke)
    }

    private fun ripple(d: android.graphics.drawable.Drawable) = RippleDrawable(ColorStateList.valueOf(Color.argb(40, 128, 128, 128)), d, null)

    private val night get() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    /** Colours from the phone's Material You palette (wallpaper based), light or dark. */
    private val C by lazy { Palette(this, night) }

    class Palette(private val a: Activity, night: Boolean) {
        private fun c(id: Int) = a.getColor(id)
        val bg = if (night) c(android.R.color.system_neutral1_900) else c(android.R.color.system_neutral1_10)
        val surface = if (night) c(android.R.color.system_neutral1_800) else Color.WHITE
        val line = if (night) c(android.R.color.system_neutral2_700) else c(android.R.color.system_neutral2_100)
        val fg = if (night) c(android.R.color.system_neutral1_50) else c(android.R.color.system_neutral1_900)
        val fg2 = if (night) c(android.R.color.system_neutral2_200) else c(android.R.color.system_neutral2_600)
        val accent = if (night) c(android.R.color.system_accent1_200) else c(android.R.color.system_accent1_600)
        val onAccent = if (night) c(android.R.color.system_accent1_800) else Color.WHITE
        val onAccentSoft = if (night) c(android.R.color.system_accent1_800) else Color.WHITE
        val accentSoft = if (night) c(android.R.color.system_accent1_700) else c(android.R.color.system_accent1_50)
        val good = if (night) 0xFF8BD88F.toInt() else 0xFF1E8E3E.toInt()
        val warn = if (night) 0xFFFFC46B.toInt() else 0xFFB06000.toInt()
        val bad = if (night) 0xFFFF8A80.toInt() else 0xFFC5221F.toInt()
    }
}
