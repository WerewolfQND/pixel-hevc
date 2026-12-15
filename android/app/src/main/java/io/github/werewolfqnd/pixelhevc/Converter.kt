package io.github.werewolfqnd.pixelhevc

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import java.nio.ByteBuffer

class CancelledException : Exception("cancelled")

/**
 * One video: AV1 hardware decoder renders straight into the HEVC Main10 hardware encoder's
 * input Surface. No OpenGL/GPU step: that step is what puts the green stripe on the right edge
 * in Google Photos' export (and in Media3). Audio is copied untouched, frame timestamps are kept.
 */
class Converter(
    private val ctx: Context,
    private val src: Source,
    private val mult: Double,
    private val cancelled: () -> Boolean,
    private val onProgress: (frac: Double, fps: Double) -> Unit,
) {
    class Result {
        var status = Jobs.St.FAILED
        var msg = ""
        var outBytes = 0L
        var frames = 0
        var fps = 0.0
        var secs = 0.0
        var folder = ""
        var uri: Uri? = null
    }

    private val TAG = "PixelHevc"
    private val FALLBACK = "Movies/Pixel HEVC/"
    private val TIMEOUT = 10_000L

    fun run(): Result {
        val r = Result()
        val t0 = System.currentTimeMillis()
        var outUri: Uri? = null
        try {
            val (uri, folder) = createOutput(src.outName)
            outUri = uri
            r.folder = folder
            r.uri = uri
            val enc = transcode(uri, r)
            r.secs = (System.currentTimeMillis() - t0) / 1000.0
            r.fps = if (r.secs > 0) r.frames / r.secs else 0.0

            // metadata MediaMuxer can't write: original capture time
            src.times?.let { t ->
                ctx.contentResolver.openFileDescriptor(uri, "rw")?.use { Mp4Meta.setTimes(it.fileDescriptor, t) }
            }

            // checks
            val problems = mutableListOf<String>()
            if (enc.rendered != enc.encoded) problems += "frames ${enc.encoded} vs ${enc.rendered}"
            val of = enc.outputFormat
            val srcTransfer = src.transfer
            if (srcTransfer != 0 && of?.getNumber(MediaFormat.KEY_COLOR_TRANSFER)?.toInt() != srcTransfer) problems += "HDR transfer changed"
            if (of?.getNumber(MediaFormat.KEY_PROFILE)?.toInt() != CodecProfileLevel.HEVCProfileMain10) problems += "not 10-bit"
            try {
                EdgeCheck.compare(ctx, src.readUri, uri, src.durationUs)?.let { problems += it }
            } catch (e: Exception) {
                Log.w(TAG, "edge check failed", e)
                problems += "edge check could not run"
            }

            val values = ContentValues()
            if (problems.isNotEmpty()) {
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, src.checkName)
                r.status = Jobs.St.CHECK
                r.msg = problems.joinToString("; ")
            } else {
                r.status = Jobs.St.DONE
            }
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            ctx.contentResolver.update(uri, values, null, null)
            ctx.contentResolver.openFileDescriptor(uri, "r")?.use { r.outBytes = it.statSize }
            // file date = recording time (apps that read the file date, e.g. after copying to a PC)
            src.capture1904?.let { t ->
                try {
                    ctx.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
                        if (c.moveToFirst()) java.io.File(c.getString(0)).setLastModified((t - Mp4Meta.EPOCH_1904) * 1000L)
                    }
                } catch (e: Exception) { Log.w(TAG, "file date not set: $e") }
            }
            return r
        } catch (e: CancelledException) {
            outUri?.let { ctx.contentResolver.delete(it, null, null) }
            r.status = Jobs.St.CANCELLED
            r.msg = "cancelled, partial file removed"
        } catch (e: Exception) {
            Log.e(TAG, "conversion failed", e)
            outUri?.let { try { ctx.contentResolver.delete(it, null, null) } catch (_: Exception) {} }
            r.status = Jobs.St.FAILED
            r.msg = e.message ?: e.javaClass.simpleName
        }
        r.secs = (System.currentTimeMillis() - t0) / 1000.0
        return r
    }

    /** New pending MediaStore item next to the source when its folder is known, else in Movies/Pixel HEVC. */
    private fun createOutput(name: String): Pair<Uri, String> {
        var rel = src.relativePath?.takeIf { it.isNotBlank() } ?: FALLBACK
        if (!rel.endsWith("/")) rel += "/"
        val top = rel.substringBefore('/')
        val collection = when (top) {
            "DCIM", "Movies", "Pictures" -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            "Download" -> MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else -> { rel = FALLBACK; MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) }
        }
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            src.capture1904?.let { put(MediaStore.MediaColumns.DATE_TAKEN, (it - Mp4Meta.EPOCH_1904) * 1000L) }
        }
        val uri = ctx.contentResolver.insert(collection, v) ?: error("cannot create the output file")
        return uri to rel.trimEnd('/')
    }

    private class EncInfo(var rendered: Int = 0, var encoded: Int = 0, var outputFormat: MediaFormat? = null)

    private fun pickCodec(mime: String, encoder: Boolean, main10: Boolean): MediaCodecInfo? {
        val c = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter {
            it.isEncoder == encoder && it.supportedTypes.any { t -> t.equals(mime, true) } &&
                (!main10 || it.getCapabilitiesForType(mime).profileLevels.any { p -> p.profile == CodecProfileLevel.HEVCProfileMain10 })
        }
        return c.firstOrNull { it.isHardwareAccelerated && !it.isSoftwareOnly } ?: c.firstOrNull()
    }

    private fun transcode(outUri: Uri, r: Result): EncInfo {
        val vf = src.videoFormat ?: error("no video track")
        val decInfo = pickCodec(Codecs.AV1, encoder = false, main10 = false) ?: error("this phone has no AV1 decoder")
        val encInfo = pickCodec(Codecs.HEVC, encoder = true, main10 = true) ?: error("this phone has no 10-bit HEVC encoder")
        val bitrate = (src.videoBitrate * mult).toLong().coerceIn(2_000_000L, 200_000_000L).toInt()
        Log.i(TAG, "${src.name}: ${decInfo.name} -> ${encInfo.name} @ ${bitrate / 1e6} Mb/s")

        val encFormat = MediaFormat.createVideoFormat(Codecs.HEVC, src.width, src.height).apply {
            setInteger(MediaFormat.KEY_PROFILE, CodecProfileLevel.HEVCProfileMain10)
            setInteger(MediaFormat.KEY_COLOR_FORMAT, CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
            setInteger(MediaFormat.KEY_FRAME_RATE, src.frameRate)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            for (k in listOf(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.KEY_COLOR_RANGE)) {
                vf.getNumber(k)?.let { setInteger(k, it.toInt()) }
            }
        }
        val enc = MediaCodec.createByCodecName(encInfo.name)
        val dec = MediaCodec.createByCodecName(decInfo.name)
        val ex = MediaExtractor()
        var muxer: MediaMuxer? = null
        val pfd = ctx.contentResolver.openFileDescriptor(outUri, "rw") ?: error("cannot open the output file")
        val info = EncInfo()
        try {
            enc.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = enc.createInputSurface()
            enc.start()
            ex.setDataSource(ctx, src.readUri, null)
            ex.selectTrack(src.videoTrack)
            dec.configure(vf, surface, null, 0)
            dec.start()

            val mux = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mux
            if (src.rotation != 0) mux.setOrientationHint(src.rotation)
            Mp4Meta.parseIso6709(src.location)?.let { (lat, lon) -> mux.setLocation(lat, lon) }
            var videoOut = -1
            var muxing = false

            val bi = MediaCodec.BufferInfo()
            var inputDone = false; var decDone = false; var encDone = false
            var lastProgress = 0L
            var lastActivity = System.currentTimeMillis()
            val t0 = System.currentTimeMillis()

            while (!encDone) {
                if (cancelled()) throw CancelledException()
                if (!inputDone) {
                    val i = dec.dequeueInputBuffer(TIMEOUT)
                    if (i >= 0) {
                        val n = ex.readSampleData(dec.getInputBuffer(i)!!, 0)
                        if (n < 0) { dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                        else { dec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                    }
                }
                if (!decDone) {
                    val o = dec.dequeueOutputBuffer(bi, TIMEOUT)
                    if (o >= 0) {
                        val eos = bi.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        // frames before 0 are pre-roll hidden by the edit list: not shown, not encoded
                        val show = bi.size > 0 && bi.presentationTimeUs >= 0
                        if (show) { dec.releaseOutputBuffer(o, bi.presentationTimeUs * 1000); info.rendered++; lastActivity = System.currentTimeMillis() }
                        else dec.releaseOutputBuffer(o, false)
                        if (eos) { decDone = true; enc.signalEndOfInputStream() }
                    }
                }
                while (true) {
                    val o = enc.dequeueOutputBuffer(bi, if (decDone) TIMEOUT else 0)
                    if (o == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        info.outputFormat = enc.outputFormat
                        videoOut = mux.addTrack(enc.outputFormat)
                        val audioOut = src.audioFormat?.let { mux.addTrack(it) }
                        // Pixel's per-video processing metadata track (application/p11-output-meta)
                        val metaOut = src.metaFormat?.let { f -> try { mux.addTrack(f) } catch (e: Exception) { Log.w(TAG, "meta track not copied: $e"); null } }
                        mux.start(); muxing = true
                        if (audioOut != null) copySamples(mux, src.audioTrack, audioOut)
                        if (metaOut != null) copySamples(mux, src.metaTrack, metaOut)
                        continue
                    }
                    if (o < 0) continue
                    if (bi.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) bi.size = 0
                    if (bi.size > 0 && muxing) {
                        mux.writeSampleData(videoOut, enc.getOutputBuffer(o)!!, bi)
                        info.encoded++
                        lastActivity = System.currentTimeMillis()
                        val now = System.currentTimeMillis()
                        if (now - lastProgress > 250 && src.durationUs > 0) {
                            lastProgress = now
                            val el = (now - t0) / 1000.0
                            onProgress((bi.presentationTimeUs.toDouble() / src.durationUs).coerceIn(0.0, 1.0), info.encoded / el)
                        }
                    }
                    enc.releaseOutputBuffer(o, false)
                    if (bi.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) { encDone = true; break }
                }
                if (System.currentTimeMillis() - lastActivity > 30_000) error("the encoder stopped responding")
            }
            r.frames = info.encoded
            mux.stop()
            surface.release()
        } finally {
            try { muxer?.release() } catch (_: Exception) {}
            try { dec.stop() } catch (_: Exception) {}; dec.release()
            try { enc.stop() } catch (_: Exception) {}; enc.release()
            ex.release()
            pfd.close()
        }
        return info
    }

    private fun copySamples(mux: MediaMuxer, srcTrack: Int, track: Int) {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(ctx, src.readUri, null)
            ex.selectTrack(srcTrack)
            val buf = ByteBuffer.allocate(1 shl 20)
            val bi = MediaCodec.BufferInfo()
            while (true) {
                val n = ex.readSampleData(buf, 0)
                if (n < 0) break
                if (ex.sampleTime >= 0) {
                    val flags = if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    bi.set(0, n, ex.sampleTime, flags)
                    mux.writeSampleData(track, buf, bi)
                }
                ex.advance()
            }
        } finally {
            ex.release()
        }
    }
}

object Codecs {
    const val AV1 = MediaFormat.MIMETYPE_VIDEO_AV1
    const val HEVC = MediaFormat.MIMETYPE_VIDEO_HEVC
}
