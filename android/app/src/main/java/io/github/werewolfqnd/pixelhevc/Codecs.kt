package io.github.werewolfqnd.pixelhevc

import android.media.MediaCodecInfo
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import java.io.File

object Codecs {
    const val AV1 = MediaFormat.MIMETYPE_VIDEO_AV1
    const val HEVC = MediaFormat.MIMETYPE_VIDEO_HEVC

    private val all get() = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.toList()

    /** Hardware codec first, then any. */
    fun pick(mime: String, encoder: Boolean, needMain10: Boolean = false): MediaCodecInfo? {
        val c = all.filter { it.isEncoder == encoder && it.supportedTypes.any { t -> t.equals(mime, true) } }
            .filter {
                !needMain10 || it.getCapabilitiesForType(mime).profileLevels.any { p -> p.profile == CodecProfileLevel.HEVCProfileMain10 }
            }
        return c.firstOrNull { it.isHardwareAccelerated && !it.isSoftwareOnly } ?: c.firstOrNull()
    }

    fun dump(log: Log) {
        for (info in all) {
            val types = info.supportedTypes.filter { it.equals(AV1, true) || it.equals(HEVC, true) }
            for (t in types) {
                val caps = info.getCapabilitiesForType(t)
                val v = caps.videoCapabilities
                log.i("${if (info.isEncoder) "ENC" else "DEC"} ${info.name} $t hw=${info.isHardwareAccelerated} " +
                        "sw=${info.isSoftwareOnly} vendor=${info.isVendor}")
                log.i("   colorFormats=${caps.colorFormats.joinToString()}")
                log.i("   profiles=${caps.profileLevels.joinToString { "${it.profile}/${it.level}" }}")
                if (v != null) log.i("   align=${v.widthAlignment}x${v.heightAlignment} w=${v.supportedWidths} h=${v.supportedHeights} " +
                        "2160x3840=${v.isSizeSupported(2160, 3840)} 3840x2160=${v.isSizeSupported(3840, 2160)}")
                if (info.isEncoder) {
                    val e = caps.encoderCapabilities
                    log.i("   bitrateModes CQ=${e.isBitrateModeSupported(0)} VBR=${e.isBitrateModeSupported(1)} " +
                            "CBR=${e.isBitrateModeSupported(2)} q=${e.qualityRange}")
                }
            }
        }
    }
}

class SourceInfo(
    val videoTrack: Int, val audioTrack: Int, val videoFormat: MediaFormat, val audioFormat: MediaFormat?,
    val width: Int, val height: Int, val rotation: Int, val durationUs: Long, val videoBitrate: Int,
    val frameRate: Int, val lat: Float?, val lon: Float?
) {
    companion object {
        fun read(f: File, log: Log): SourceInfo {
            val ex = MediaExtractor().apply { setDataSource(f.path) }
            var vt = -1; var at = -1
            for (i in 0 until ex.trackCount) {
                val m = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                log.i("track $i: ${ex.getTrackFormat(i)}")
                if (vt < 0 && m.startsWith("video/")) vt = i
                if (at < 0 && m.startsWith("audio/")) at = i
            }
            require(vt >= 0) { "no video track" }
            val vf = ex.getTrackFormat(vt)
            val af = if (at >= 0) ex.getTrackFormat(at) else null
            ex.release()
            val mmr = MediaMetadataRetriever().apply { setDataSource(f.path) }
            val loc = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION) ?: Mp4Meta.location(f)
            val bitrateTotal = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull()
            val date = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)
            mmr.release()
            val dur = vf.getLong(MediaFormat.KEY_DURATION)
            val vbr = vf.getNumber(MediaFormat.KEY_BIT_RATE)?.toInt()
                      ?: ((f.length() * 8) / (dur / 1e6)).toInt() - 192_000
            val m = loc?.let { Regex("([+-]\\d+\\.\\d+)([+-]\\d+\\.\\d+)").find(it) }
            log.i("source: location=$loc date=$date bitrate(total)=$bitrateTotal video=$vbr")
            val fps = vf.getNumber(MediaFormat.KEY_FRAME_RATE)?.toInt() ?: 30
            return SourceInfo(
                vt, at, vf, af,
                vf.getInteger(MediaFormat.KEY_WIDTH), vf.getInteger(MediaFormat.KEY_HEIGHT),
                if (vf.containsKey(MediaFormat.KEY_ROTATION)) vf.getInteger(MediaFormat.KEY_ROTATION) else 0,
                dur, vbr, fps,
                m?.groupValues?.get(1)?.toFloat(), m?.groupValues?.get(2)?.toFloat()
            )
        }
    }
}
