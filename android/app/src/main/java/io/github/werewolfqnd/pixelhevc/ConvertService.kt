package io.github.werewolfqnd.pixelhevc

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager

/** Runs the queue in the foreground, so conversion continues with the screen off or the app in the background. */
class ConvertService : Service() {
    private val CH = "convert"
    private val ID = 1
    private var thread: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "Conversion", NotificationManager.IMPORTANCE_LOW))
        startForeground(ID, note("Starting…", 0), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
        if (thread?.isAlive != true) thread = Thread(::work, "convert").also { it.start() }
        return START_NOT_STICKY
    }

    private fun note(text: String, pct: Int, ongoing: Boolean = true): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CH)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(if (ongoing) "Converting to HEVC" else "Conversion finished")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(ongoing)
            .apply { if (ongoing) setProgress(100, pct, false) }
            .build()
    }

    private fun work() {
        val wl = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pixelhevc:convert")
        wl.acquire(6 * 3600_000L)
        val nm = getSystemService(NotificationManager::class.java)
        try {
            while (true) {
                val job = synchronized(Jobs.list) { Jobs.list.firstOrNull { it.status == Jobs.St.WAITING } } ?: break
                if (Jobs.cancelRequested) { job.status = Jobs.St.CANCELLED; continue }
                val idx = Jobs.list.indexOf(job) + 1
                val total = Jobs.list.size
                job.status = Jobs.St.RUNNING
                Jobs.update()
                var lastNote = 0L
                val r = Converter(this, job.src, job.preset.mult, { Jobs.cancelRequested }) { frac, fps ->
                    job.progress = frac; job.fps = fps
                    Jobs.update()
                    val now = System.currentTimeMillis()
                    if (now - lastNote > 1000) {
                        lastNote = now
                        nm.notify(ID, note("$idx of $total · ${(frac * 100).toInt()}% · ${fps.toInt()} fps", (frac * 100).toInt()))
                    }
                }.run()
                job.result = r
                job.status = r.status
                job.progress = 1.0
                Jobs.update()
            }
        } finally {
            wl.release()
            stopForeground(STOP_FOREGROUND_REMOVE)
            val by = Jobs.list.groupBy { it.status }
            val ok = (by[Jobs.St.DONE]?.size ?: 0)
            nm.notify(ID + 1, note("$ok of ${Jobs.list.size} converted", 0, ongoing = false))
            Jobs.update()
            stopSelf()
        }
    }
}
