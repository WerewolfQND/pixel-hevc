package io.github.werewolfqnd.pixelhevc

import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/**
 * AV1 hardware decoder -> HEVC Main10 hardware encoder, no OpenGL / GPU step.
 *  surface = true : decoder renders straight into the encoder's input Surface.
 *  surface = false: decoder outputs P010 buffers that are copied into the encoder's P010 input buffers.
 * Audio is copied untouched; frame timestamps are kept (VFR).
 */
class DirectTranscoder(
    private val input: File, private val output: File, private val src: SourceInfo,
    private val bitrate: Int, private val surface: Boolean, private val log: Log,
    private val retime: Boolean = false, private val decoderName: String? = null
) {
    private val TIMEOUT = 10_000L

    fun run() {
        val decInfo = Codecs.pick(Codecs.AV1, encoder = false) ?: error("no AV1 decoder")
        val encInfo = Codecs.pick(Codecs.HEVC, encoder = true, needMain10 = true) ?: error("no HEVC Main10 encoder")
        log.i("decoder ${decInfo.name} hw=${decInfo.isHardwareAccelerated}; encoder ${encInfo.name} hw=${encInfo.isHardwareAccelerated}")

        val encFormat = MediaFormat.createVideoFormat(Codecs.HEVC, src.width, src.height).apply {
            setInteger(MediaFormat.KEY_PROFILE, CodecProfileLevel.HEVCProfileMain10)
            setInteger(MediaFormat.KEY_COLOR_FORMAT,
                if (surface) CodecCapabilities.COLOR_FormatSurface else CodecCapabilities.COLOR_FormatYUVP010)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_BITRATE_MODE, 1 /* VBR */)
            setInteger(MediaFormat.KEY_FRAME_RATE, src.frameRate)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020)
            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_HLG)
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
        }
        log.i("encoder format: $encFormat")
        val enc = MediaCodec.createByCodecName(encInfo.name)
        enc.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val encSurface = if (surface) enc.createInputSurface() else null
        log.i("encoder input format: ${enc.inputFormat}")
        enc.start()

        val ex = MediaExtractor().apply { setDataSource(input.path); selectTrack(src.videoTrack) }
        val decFormat = MediaFormat(src.videoFormat).apply {
            if (!surface) setInteger(MediaFormat.KEY_COLOR_FORMAT, CodecCapabilities.COLOR_FormatYUVP010)
        }
        val dec = MediaCodec.createByCodecName(decoderName ?: decInfo.name)
        log.i("using decoder ${dec.name}")
        dec.configure(decFormat, encSurface, null, 0)
        dec.start()
        log.i("decoder output format: ${dec.outputFormat}")

        val muxer = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        if (src.rotation != 0) muxer.setOrientationHint(src.rotation)
        if (src.lat != null && src.lon != null) muxer.setLocation(src.lat, src.lon)
        var videoOut = -1
        var muxing = false

        val info = MediaCodec.BufferInfo()
        var inputDone = false; var decDone = false; var encDone = false
        var decoded = 0; var encoded = 0; var lastLog = 0L
        val t0 = System.currentTimeMillis()

        while (!encDone) {
            // 1. feed compressed AV1 samples to the decoder
            if (!inputDone) {
                val i = dec.dequeueInputBuffer(TIMEOUT)
                if (i >= 0) {
                    val buf = dec.getInputBuffer(i)!!
                    val n = ex.readSampleData(buf, 0)
                    if (n < 0) {
                        dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true
                    } else {
                        inTimes.add(ex.sampleTime); dec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance()
                    }
                }
            }
            // 2. move decoded frames to the encoder
            if (!decDone) {
                val o = dec.dequeueOutputBuffer(info, TIMEOUT)
                when {
                    o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> log.i("decoder output format changed: ${dec.outputFormat}")
                    o >= 0 -> {
                        val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        if (info.size > 0 || (surface && !eos)) {
                            val expected = inTimes.pollFirst()
                            if (expected != null && expected != info.presentationTimeUs) {
                                ptsMismatch++
                                if (ptsMismatch <= 20) log.i("pts mismatch #$ptsMismatch: decoder=${info.presentationTimeUs} expected=$expected (frame $decoded)")
                            }
                            if (retime && expected != null) info.presentationTimeUs = expected
                        }
                        if (info.size > 0 || surface) {
                            if (surface) {
                                if (!eos || info.size > 0) { dec.releaseOutputBuffer(o, info.presentationTimeUs * 1000); decoded++ }
                                else dec.releaseOutputBuffer(o, false)
                            } else {
                                copyToEncoder(dec, o, enc, info.presentationTimeUs)
                                dec.releaseOutputBuffer(o, false); decoded++
                            }
                        } else dec.releaseOutputBuffer(o, false)
                        if (eos) {
                            decDone = true
                            if (surface) enc.signalEndOfInputStream()
                            else {
                                var j: Int
                                do { j = enc.dequeueInputBuffer(TIMEOUT) } while (j < 0)
                                enc.queueInputBuffer(j, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            }
                        }
                    }
                }
            }
            // 3. drain the encoder into the muxer
            while (true) {
                val o = enc.dequeueOutputBuffer(info, if (decDone) TIMEOUT else 0)
                if (o == MediaCodec.INFO_TRY_AGAIN_LATER) break
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    log.i("encoder output format: ${enc.outputFormat}")
                    videoOut = muxer.addTrack(enc.outputFormat)
                    val audioOut = src.audioFormat?.let { muxer.addTrack(it) }
                    muxer.start(); muxing = true
                    if (audioOut != null) copyAudio(muxer, audioOut)
                    continue
                }
                if (o < 0) continue
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                if (info.size > 0 && muxing) {
                    muxer.writeSampleData(videoOut, enc.getOutputBuffer(o)!!, info); encoded++
                }
                enc.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) { encDone = true; break }
            }
            val now = System.currentTimeMillis()
            if (now - lastLog > 5000) {
                lastLog = now
                val el = (now - t0) / 1000.0
                log.i("progress decoded=$decoded encoded=$encoded ${"%.1f".format(encoded / el)} fps")
            }
        }
        log.i("decoder pts mismatches: $ptsMismatch (retime=$retime)")
        val el = (System.currentTimeMillis() - t0) / 1000.0
        log.i("frames decoded=$decoded encoded=$encoded in ${"%.1f".format(el)} s (${"%.1f".format(encoded / el)} fps)")
        ex.release(); dec.stop(); dec.release(); enc.stop(); enc.release(); encSurface?.release()
        muxer.stop(); muxer.release()
    }

    private val inTimes = java.util.ArrayDeque<Long>()
    private var ptsMismatch = 0
    private var layoutLogged = false

    private fun copyToEncoder(dec: MediaCodec, o: Int, enc: MediaCodec, ptsUs: Long) {
        var j: Int
        do { j = enc.dequeueInputBuffer(TIMEOUT) } while (j < 0)
        val capacity = enc.getInputBuffer(j)!!.capacity()
        val srcImg = dec.getOutputImage(o) ?: error("decoder gave no Image (format ${dec.outputFormat})")
        val dstImg = enc.getInputImage(j) ?: error("encoder gave no Image")
        if (!layoutLogged) {
            layoutLogged = true
            fun d(img: Image) = "fmt=${img.format} ${img.width}x${img.height} crop=${img.cropRect} " +
                    img.planes.joinToString { "[row=${it.rowStride} px=${it.pixelStride} cap=${it.buffer.capacity()}]" }
            log.i("decoder image ${d(srcImg)}")
            log.i("encoder image ${d(dstImg)} capacity=$capacity")
        }
        copyImage(srcImg, dstImg, src.width, src.height)
        srcImg.close()
        enc.queueInputBuffer(j, 0, capacity, ptsUs, 0)
    }

    /** Copies a P010 (16-bit samples) image plane by plane, row by row. */
    private fun copyImage(s: Image, d: Image, w: Int, h: Int) {
        for (p in 0 until 3) {
            val sp = s.planes[p]; val dp = d.planes[p]
            val pw = if (p == 0) w else w / 2
            val ph = if (p == 0) h else h / 2
            val sb = sp.buffer; val db = dp.buffer
            if (sp.pixelStride == dp.pixelStride) {
                val rowBytes = (pw - 1) * sp.pixelStride + 2
                val tmp = ByteArray(rowBytes)
                for (y in 0 until ph) {
                    sb.position(y * sp.rowStride); sb.get(tmp, 0, rowBytes)
                    db.position(y * dp.rowStride); db.put(tmp, 0, rowBytes)
                }
            } else {
                for (y in 0 until ph) for (x in 0 until pw) {
                    db.putShort(y * dp.rowStride + x * dp.pixelStride, sb.getShort(y * sp.rowStride + x * sp.pixelStride))
                }
            }
        }
    }

    private fun copyAudio(muxer: MediaMuxer, track: Int) {
        val ex = MediaExtractor().apply { setDataSource(input.path); selectTrack(src.audioTrack) }
        val buf = ByteBuffer.allocate(1 shl 20)
        val info = MediaCodec.BufferInfo()
        var n = 0
        while (true) {
            val size = ex.readSampleData(buf, 0)
            if (size < 0) break
            info.set(0, size, ex.sampleTime, if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            muxer.writeSampleData(track, buf, info); n++
            ex.advance()
        }
        ex.release()
        log.i("audio copied: $n samples")
    }
}
