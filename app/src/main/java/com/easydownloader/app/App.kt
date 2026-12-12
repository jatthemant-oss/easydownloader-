package com.easydownloader.app

import android.app.Application
import android.content.Context
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL

object Engine {
    @Volatile var ready = false; private set
    @Volatile var error: String? = null; private set
    @Volatile var note: String = "Engine starting…"

    @Synchronized
    fun init(ctx: Context) {
        if (ready) return
        note = "Engine starting…"
        try {
            YoutubeDL.getInstance().init(ctx)
        } catch (e: Throwable) {
            val m = (e.message ?: "").lowercase()
            if (!m.contains("already")) error = e.message
        }
        try {
            FFmpeg.getInstance().init(ctx)
        } catch (e: Throwable) { }
        ready = true
        error = null
        note = "Engine ready"
    }

    /** Pehli baar app khulte hi yt-dlp update — isliye pehla download fail nahi hota. */
    fun ensureUpdated(ctx: Context) {
        try {
            val p = ctx.getSharedPreferences("getin", Context.MODE_PRIVATE)
            if (p.getBoolean("upd_ok", false)) return
            note = "Updating engine…"
            YoutubeDL.getInstance().updateYoutubeDL(ctx, YoutubeDL.UpdateChannel._STABLE)
            p.edit().putBoolean("upd_ok", true)
                .putLong("upd", System.currentTimeMillis()).apply()
            note = "Engine ready"
        } catch (e: Throwable) {
            note = "Engine ready"
        }
    }

    fun update(ctx: Context, force: Boolean = false) {
        try {
            val p = ctx.getSharedPreferences("getin", Context.MODE_PRIVATE)
            val last = p.getLong("upd", 0L)
            if (!force && System.currentTimeMillis() - last < 12L * 60 * 60 * 1000) return
            note = "Updating engine…"
            YoutubeDL.getInstance().updateYoutubeDL(ctx, YoutubeDL.UpdateChannel._STABLE)
            p.edit().putLong("upd", System.currentTimeMillis()).apply()
            note = "Engine ready"
        } catch (e: Throwable) {
            note = "Engine ready"
        }
    }
}

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Thread {
            Engine.init(this)
            try { Engine.update(this, false) } catch (e: Throwable) { }
        }.start()
    }
}
