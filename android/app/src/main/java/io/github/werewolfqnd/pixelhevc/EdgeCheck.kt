package io.github.werewolfqnd.pixelhevc

import android.content.Context
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Compares the outermost 2 pixel columns (left and right) of source and output at a few moments.
 * The "green line" defect shows up there as a jump of 80–120 (10-bit) in brightness/colour;
 * normal compression changes these averages by only a few units.
 */
object EdgeCheck {
    private const val LIMIT = 16.0

    /** Returns a problem description, or null when both edges match the source. */
    fun compare(ctx: Context, src: Uri, out: Uri, durationUs: Long): String? {
        val times = listOf(0.1, 0.5, 0.9).map { (durationUs * it).toLong() }
        val a = sample(ctx, src, times)
        val b = sample(ctx, out, times)
        var worst = 0.0
        var side = ""
        for (i in times.indices) {
            val sa = a.getOrNull(i) ?: continue
            val sb = b.getOrNull(i) ?: continue
            for (k in sa.indices) {
                val d = abs(sa[k] - sb[k])
                if (d > worst) { worst = d; side = if (k < 3) "left" else "right" }
            }
        }
        Log.i("PixelHevc", "edge check: worst difference ${"%.1f".format(worst)} ($side)")
        return if (worst > LIMIT) "stripe on the $side edge (difference ${"%.0f".format(worst)})" else null
    }

    /** For each time: [leftY, leftU, leftV, rightY, rightU, rightV] averaged over the outer 2 columns. */
    private fun sample(ctx: Context, uri: Uri, times: List<Long>): List<DoubleArray> {
        val ex = MediaExtractor()
        ex.setDataSource(ctx, uri, null)
        var track = -1
        for (i in 0 until ex.trackCount) if (ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) { track = i; break }
        require(track >= 0)
        ex.selectTrack(track)
        val fmt = ex.getTrackFormat(track)
        fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, CodecCapabilities.COLOR_FormatYUVP010)
        val dec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        val res = mutableListOf<DoubleArray>()
        try {
            dec.configure(fmt, null, null, 0)
            dec.start()
            val bi = MediaCodec.BufferInfo()
            for (t in times) {
                ex.seekTo(t, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                dec.flush()
                var inputDone = false
                var got: DoubleArray? = null
                val deadline = System.currentTimeMillis() + 15_000
                while (got == null && System.currentTimeMillis() < deadline) {
                    if (!inputDone) {
                        val i = dec.dequeueInputBuffer(5_000)
                        if (i >= 0) {
                            val n = ex.readSampleData(dec.getInputBuffer(i)!!, 0)
                            if (n < 0) { dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                            else { dec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                        }
                    }
                    val o = dec.dequeueOutputBuffer(bi, 5_000)
                    if (o >= 0) {
                        if (bi.size > 0 && bi.presentationTimeUs >= t) dec.getOutputImage(o)?.use { got = edges(it) }
                        val eos = bi.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        dec.releaseOutputBuffer(o, false)
                        if (eos) break
                    }
                }
                got?.let { res += it }
            }
        } finally {
            try { dec.stop() } catch (_: Exception) {}
            dec.release()
            ex.release()
        }
        return res
    }

    private fun edges(img: Image): DoubleArray {
        val crop = img.cropRect
        val w = crop.width(); val h = crop.height()
        fun mean(plane: Int, cols: IntRange, rows: Int, sub: Int): Double {
            val p = img.planes[plane]
            val buf = p.buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            var sum = 0.0; var n = 0
            for (y in 0 until rows) for (x in cols) {
                val off = (crop.top / sub + y) * p.rowStride + (crop.left / sub + x) * p.pixelStride
                sum += (buf.getShort(off).toInt() and 0xffff) shr 6
                n++
            }
            return sum / n
        }
        val cw = w / 2; val ch = h / 2
        return doubleArrayOf(
            mean(0, 0..1, h, 1), mean(1, 0..0, ch, 2), mean(2, 0..0, ch, 2),
            mean(0, (w - 2) until w, h, 1), mean(1, (cw - 1) until cw, ch, 2), mean(2, (cw - 1) until cw, ch, 2),
        )
    }
}
