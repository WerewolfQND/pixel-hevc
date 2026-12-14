package io.github.werewolfqnd.pixelhevc

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import java.io.File

/** Google's Media3 Transformer, HDR kept (renders frames through its OpenGL pipeline). */
@OptIn(UnstableApi::class)
object Media3Runner {
    fun start(ctx: Context, input: File, output: File, bitrate: Int, log: Log, done: (Boolean, String) -> Unit) {
        val encoders = DefaultEncoderFactory.Builder(ctx)
            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build())
            .setEnableFallback(true)
            .build()
        val transformer = Transformer.Builder(ctx)
            .setVideoMimeType(MimeTypes.VIDEO_H265)
            .setEncoderFactory(encoders)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, r: ExportResult) {
                    log.i("media3 result: videoEncoder=${r.videoEncoderName} " +
                            "audioEncoder=${r.audioEncoderName} frames=${r.videoFrameCount} avgBitrate=${r.averageVideoBitrate} " +
                            "colorInfo=${r.colorInfo} size=${r.fileSizeBytes}")
                    done(true, "media3")
                }

                override fun onError(composition: Composition, r: ExportResult, e: ExportException) {
                    log.i("media3 error ${e.errorCodeName}: ${e.message} cause=${e.cause}")
                    log.i("media3 partial result: videoEncoder=${r.videoEncoderName}")
                    done(false, "media3")
                }
            })
            .build()
        val item = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(input))).build()
        val composition = Composition.Builder(EditedMediaItemSequence(item))
            .setHdrMode(Composition.HDR_MODE_KEEP_HDR)
            .build()
        transformer.start(composition, output.path)

        val h = Handler(Looper.getMainLooper())
        val holder = ProgressHolder()
        h.post(object : Runnable {
            override fun run() {
                val state = transformer.getProgress(holder)
                if (state == Transformer.PROGRESS_STATE_AVAILABLE) log.i("media3 progress ${holder.progress}%")
                if (state != Transformer.PROGRESS_STATE_NOT_STARTED) h.postDelayed(this, 5000)
            }
        })
    }
}
