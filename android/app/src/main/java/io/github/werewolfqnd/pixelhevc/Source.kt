package io.github.werewolfqnd.pixelhevc

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import java.nio.ByteBuffer

/** One input video: what the app knows about it before converting. */
class Source(val uri: Uri) {
    /** What we read from: the original bytes when Android allows it (location not blanked out). */
    var readUri: Uri = uri
    var name = "video.mp4"
    var sizeBytes = 0L
    var relativePath: String? = null
    var codecMime: String? = null
    var error: String? = null
    /** Small preview frame for the screen (null when none could be made). */
    var thumb: android.graphics.Bitmap? = null

    var width = 0; var height = 0; var rotation = 0
    var durationUs = 0L
    var frameRate = 30
    var frames = 0
    /** Average frame rate (frames / duration); Pixel videos are variable-rate, e.g. 29.99. */
    var avgFps = 0.0
    val fps get() = if (avgFps > 0) avgFps else frameRate.toDouble()
    val fpsLabel get() = "%.2f".format(java.util.Locale.ROOT, fps).trimEnd('0').trimEnd('.') + " fps"
    var videoTrack = -1; var audioTrack = -1
    var videoFormat: MediaFormat? = null
    var audioFormat: MediaFormat? = null
    var audioBytes = 0L
    var videoBytes = 0L
    var transfer = 0
    var location: String? = null
    var capture1904: Long? = null
    var times: Mp4Meta.Times? = null
    var metaTrack = -1
    var metaFormat: MediaFormat? = null

    val isAv1 get() = codecMime == MediaFormat.MIMETYPE_VIDEO_AV1
    val baseName get() = name.substringBeforeLast('.')
    /** HEVC_<name>.mp4: Google Photos shows it as its own item, not stacked with the PXL_ original. */
    val outName get() = "HEVC_$baseName.mp4"
    val checkName get() = "HEVC_$baseName.CHECK.mp4"
    val videoBitrate: Long get() = if (durationUs > 0) videoBytes * 8_000_000L / durationUs else 0L

    /** Output size: the encoder lands within ±1.5 % of the requested bitrate (measured on 84 encodes). */
    fun predictedBytes(mult: Double): Long = (videoBytes * mult).toLong() + audioBytes + 100_000L

    fun describe(): String {
        if (error != null) return error!!
        val codec = when (codecMime) {
            MediaFormat.MIMETYPE_VIDEO_AV1 -> "AV1"
            MediaFormat.MIMETYPE_VIDEO_HEVC -> "HEVC"
            MediaFormat.MIMETYPE_VIDEO_AVC -> "H.264"
            else -> codecMime?.substringAfter('/') ?: "?"
        }
        val hdr = when (transfer) { MediaFormat.COLOR_TRANSFER_HLG -> " HLG"; MediaFormat.COLOR_TRANSFER_ST2084 -> " HDR10"; else -> "" }
        return "$codec$hdr · ${width}x$height · ${Fmt.hms(durationUs / 1e6)} · ${Fmt.size(sizeBytes)}"
    }

    companion object {
        /**
         * Android blanks out the GPS bytes of a shared/picked video unless the app holds
         * ACCESS_MEDIA_LOCATION and asks for the original. Blanking the Pixel's iTunes-style
         * ©xyz box also leaves the file unreadable for MediaExtractor (0 tracks).
         */
        fun original(ctx: Context, uri: Uri): Uri {
            if (ctx.checkSelfPermission(android.Manifest.permission.ACCESS_MEDIA_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) return uri
            return try {
                val media = if (uri.authority == MediaStore.AUTHORITY) uri else MediaStore.getMediaUri(ctx, uri) ?: return uri
                val orig = MediaStore.setRequireOriginal(media)
                ctx.contentResolver.openFileDescriptor(orig, "r")?.close() ?: return uri
                orig
            } catch (e: Exception) {
                Log.w("PixelHevc", "no original for $uri: $e")
                uri
            }
        }

        fun probe(ctx: Context, uri: Uri): Source {
            val s = Source(uri)
            try {
                try { ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { c.getString(it)?.let { n -> s.name = n } }
                        c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 }?.let { s.sizeBytes = c.getLong(it) }
                        c.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH).takeIf { it >= 0 }?.let { s.relativePath = c.getString(it) }
                    }
                } } catch (_: Exception) { }
                if (s.relativePath == null) try {
                    // shared from Google Photos: its URI embeds the MediaStore URI of the local file
                    Regex("content%3A%2F%2Fmedia%2F[^/]+").find(uri.toString())?.let { m ->
                        val media = Uri.parse(Uri.decode(m.value))
                        ctx.contentResolver.query(media, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH), null, null, null)?.use { c ->
                            if (c.moveToFirst()) s.relativePath = c.getString(0)
                        }
                    }
                } catch (e: Exception) { Log.i("PixelHevc", "folder of shared item unknown: $e") }
                if (s.relativePath == null) try {
                    // picked through the system picker: find the same file in MediaStore to learn its folder
                    val media = MediaStore.getMediaUri(ctx, uri)
                    if (media != null) ctx.contentResolver.query(media, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH), null, null, null)?.use { c ->
                        if (c.moveToFirst()) s.relativePath = c.getString(0)
                    }
                } catch (_: Exception) { }
                // Pixel camera videos live in DCIM/Camera; put the copy next to them
                if (s.relativePath == null && s.name.startsWith("PXL_")) s.relativePath = "DCIM/Camera/"
                s.readUri = original(ctx, uri)
                var ex = MediaExtractor()
                ex.setDataSource(ctx, s.readUri, null)
                if (ex.trackCount == 0) {
                    ex.release()
                    ex = MediaExtractor()
                    ctx.contentResolver.openFileDescriptor(s.readUri, "r")!!.use { ex.setDataSource(it.fileDescriptor) }
                }
                Log.i("PixelHevc", "probe $uri: ${ex.trackCount} tracks " +
                    (0 until ex.trackCount).joinToString { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME) ?: "?" })
                for (i in 0 until ex.trackCount) {
                    val m = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                    if (s.videoTrack < 0 && m.startsWith("video/")) s.videoTrack = i
                    if (s.audioTrack < 0 && m.startsWith("audio/")) s.audioTrack = i
                    if (s.metaTrack < 0 && m.startsWith("application/")) s.metaTrack = i
                }
                if (s.videoTrack < 0) {
                    s.error = if (ex.trackCount == 0 && s.readUri == uri) "cannot read: allow Pixel HEVC access to media location (App info → Permissions)" else "not a video"
                    ex.release(); return s
                }
                val vf = ex.getTrackFormat(s.videoTrack)
                s.videoFormat = vf
                s.codecMime = vf.getString(MediaFormat.KEY_MIME)
                s.width = vf.getInteger(MediaFormat.KEY_WIDTH)
                s.height = vf.getInteger(MediaFormat.KEY_HEIGHT)
                s.rotation = vf.getNumber(MediaFormat.KEY_ROTATION)?.toInt() ?: 0
                s.durationUs = vf.getNumber(MediaFormat.KEY_DURATION)?.toLong() ?: 0L
                s.frameRate = vf.getNumber(MediaFormat.KEY_FRAME_RATE)?.toInt()?.takeIf { it > 0 } ?: 30
                s.transfer = vf.getNumber(MediaFormat.KEY_COLOR_TRANSFER)?.toInt() ?: 0
                if (s.metaTrack >= 0) s.metaFormat = ex.getTrackFormat(s.metaTrack)
                if (s.audioTrack >= 0) s.audioFormat = ex.getTrackFormat(s.audioTrack)
                // one pass over the sample table (no data read): exact audio size and the video frame count
                ex.selectTrack(s.videoTrack)
                if (s.audioTrack >= 0) ex.selectTrack(s.audioTrack)
                var frames = 0
                while (true) {
                    val t = ex.sampleTrackIndex
                    if (t < 0) break
                    if (t == s.audioTrack) s.audioBytes += ex.sampleSize.coerceAtLeast(0)
                    else if (t == s.videoTrack) frames++
                    ex.advance()
                }
                s.frames = frames
                if (frames > 0 && s.durationUs > 0) s.avgFps = frames * 1e6 / s.durationUs
                ex.release()
                if (s.sizeBytes <= 0) ctx.contentResolver.openFileDescriptor(uri, "r")?.use { s.sizeBytes = it.statSize }
                s.videoBytes = (s.sizeBytes - s.audioBytes).coerceAtLeast(0)
                ctx.contentResolver.openFileDescriptor(s.readUri, "r")?.use { pfd ->
                    s.capture1904 = Mp4Meta.creationTime(pfd.fileDescriptor)
                    s.times = Mp4Meta.times(pfd.fileDescriptor)
                    s.location = Mp4Meta.location(pfd.fileDescriptor)
                }
            } catch (e: Exception) {
                s.error = "cannot read: ${e.message ?: e.javaClass.simpleName}"
            }
            s.thumb = thumbnail(ctx, s)
            return s
        }

        private fun thumbnail(ctx: Context, s: Source): android.graphics.Bitmap? {
            try {
                val r = android.media.MediaMetadataRetriever()
                r.setDataSource(ctx, s.readUri)
                val b = r.getScaledFrameAtTime(s.durationUs / 3, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 360, 360)
                r.release()
                if (b != null) return b
            } catch (_: Exception) { }
            return try { ctx.contentResolver.loadThumbnail(s.uri, android.util.Size(360, 360), null) } catch (_: Exception) { null }
        }
    }
}

object Fmt {
    fun hms(sec: Double): String {
        val t = sec.toLong().coerceAtLeast(0)
        return "%02d:%02d:%02d".format(t / 3600, t / 60 % 60, t % 60)
    }

    fun size(b: Long): String = when {
        b >= 1_000_000_000 -> "%.2f GB".format(b / 1e9)
        b >= 1_000_000 -> "%.0f MB".format(b / 1e6)
        else -> "%.0f KB".format(b / 1e3)
    }
}
