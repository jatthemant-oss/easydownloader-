package com.easydownloader.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File

/**
 * Queue ko background me chalata hai. App band ho jaye tab bhi chalta rehta hai,
 * kyunki ye foreground service hai (notification dikhti hai).
 */
class DownloadService : Service() {

    private var worker: Thread? = null

    companion object {
        const val CH = "getin_dl"
        const val ID = 77
        @Volatile var currentJobId: Long = 0L
        @Volatile var currentProc: String? = null
        fun start(ctx: Context) {
            val i = Intent(ctx, DownloadService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CH) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CH, "Downloads", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(ID, buildNotification("Preparing…", 0, 0))
        Queue.load(this)
        if (worker == null || worker?.isAlive != true) {
            worker = Thread { loop() }.also { it.start() }
        }
        return START_STICKY
    }

    private fun loop() {
        try {
            Engine.init(applicationContext)
            while (true) {
                val job = Queue.takeNext(this) ?: break
                runJob(job)
            }
        } catch (e: Throwable) {
            // kuch bhi ho, service band
        } finally {
            stopForeground(true)
            stopSelf()
        }
    }

    private fun runJob(job: Queue.Job) {
        currentJobId = job.id
        val started = System.currentTimeMillis()
        val dir = Files.tempDir(this)
        var lastErr: Throwable? = null

        val cb: (Float, Long, String) -> Unit = { p, _, line ->
            if (p >= 0f) {
                val v = p.toInt().coerceIn(0, 100)
                Queue.update(this, job.id) { it.progress = v }
                notifyProgress(job.title, v, Queue.activeCount())
            } else if (line.isNotBlank()) {
                Queue.update(this, job.id) { it.note = line.take(80) }
            }
        }

        var lastErr = runPlan(job, dir, cb)

        // purani yt-dlp se fail hua -> engine update karke ek baar retry
        if (lastErr != null) {
            try {
                Engine.update(applicationContext, true)
                lastErr = runPlan(job, dir, cb)
            } catch (e: Throwable) { }
        }

        val cancelled = Queue.snapshot().firstOrNull { it.id == job.id }?.state == "cancelled"
        if (cancelled) {
            currentJobId = 0L; currentProc = null
            Queue.remove(this, job.id)
            return
        }

        if (lastErr == null) {
            val n = Files.export(this, started)
            Queue.update(this, job.id) {
                it.state = if (n > 0) "done" else "error"
                it.progress = 100
                if (n == 0) it.note = "Could not save"
            }
        } else {
            Queue.update(this, job.id) {
                it.state = "error"
                it.note = friendly(lastErr.message ?: "Failed")
            }
        }
        notifyProgress(job.title, 100, Queue.activeCount())
        currentJobId = 0L; currentProc = null
    }

    private fun runPlan(
        job: Queue.Job,
        dir: File,
        cb: (Float, Long, String) -> Unit
    ): Throwable? {
        val plan = listOf<Pair<String?, Boolean>>(
            Pair(null, job.mode == "audio"),
            Pair(null, false),
            Pair("tv", false),
            Pair("web_safari", false),
            Pair("android", false)
        )
        var err: Throwable? = null
        for ((i, p) in plan.withIndex()) {
            try {
                val req = build(job, dir, p.first, p.second)
                currentProc = "j${job.id}-$i"
                YoutubeDL.getInstance().execute(req, currentProc, cb)
                return null
            } catch (e: Throwable) {
                err = e
            }
        }
        return err
    }

    private fun build(job: Queue.Job, dir: File, client: String?, embeds: Boolean): YoutubeDLRequest {
        val req = YoutubeDLRequest(job.url)
        if (client != null) req.addOption("--extractor-args", "youtube:player_client=$client")
        req.addOption("-o", File(dir, "%(title).80s.%(ext)s").absolutePath)
        req.addOption("--no-mtime")
        req.addOption("--no-playlist")
        val yt = job.url.contains("youtu")
        if (yt) {
            req.addOption("-N", "8")
            req.addOption("--http-chunk-size", "10M")
        }
        req.addOption("--socket-timeout", "15")
        req.addOption("--retries", "3")
        if (job.mode == "audio") {
            if (job.audioKind == "mp3") {
                req.addOption("-x")
                req.addOption("--audio-format", "mp3")
                req.addOption("--audio-quality", "192K")
                if (embeds) {
                    req.addOption("--embed-thumbnail")
                    req.addOption("--convert-thumbnails", "jpg")
                    req.addOption("--embed-metadata")
                }
            } else {
                req.addOption("-f", "ba/b")
            }
        } else {
            req.addOption("-f", "bv*[height<=${job.vq}]+ba/b[height<=${job.vq}]/b")
            req.addOption("--merge-output-format", "mp4")
        }
        return req
    }

    private fun friendly(m: String) = when {
        m.contains("Sign in to confirm", true) ->
            "YouTube blocked this network. Turn off VPN or try later."
        m.contains("Video unavailable", true) -> "Video unavailable"
        m.contains("Private video", true) -> "Private video"
        else -> m.take(120)
    }

    private fun notifyProgress(title: String, pct: Int, left: Int) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(ID, buildNotification(title.ifBlank { "Downloading" }, pct, left))
    }

    private fun buildNotification(title: String, pct: Int, left: Int): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val sub = if (left > 0) "$pct% · $left queued" else "$pct%"
        return NotificationCompat.Builder(this, CH)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(sub)
            .setProgress(100, pct, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .build()
    }
}
