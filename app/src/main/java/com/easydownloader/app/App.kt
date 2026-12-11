package com.easydownloader.app

import android.app.Application
import android.content.Context
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL

object Engine {
    @Volatile var ready = false; private set
    @Volatile var error: String? = null; private set
    @Volatile var note: String = "Engine starting…"

    fun init(ctx: Context) {
        if (ready) return
        try {
            YoutubeDL.getInstance().init(ctx)
            FFmpeg.getInstance().init(ctx)
            ready = true
            note = "Engine ready"
        } catch (e: Throwable) {
            error = e.message ?: "Engine failed"
            note = "Engine failed"
        }
    }

    fun update(ctx: Context, force: Boolean = false) {
        try {
            val p = ctx.getSharedPreferences("getin", Context.MODE_PRIVATE)
            val last = p.getLong("upd", 0L)
            if (!force && System.currentTimeMillis() - last < 24L * 60 * 60 * 1000) return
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
        Thread { Engine.init(this) }.start()
    }
}
