package com.easydownloader.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

object Queue {

    data class Job(
        val id: Long,
        var url: String,
        var title: String,
        var mode: String,        // video | audio
        var vq: Int,
        var audioKind: String,   // orig | mp3
        var state: String = "queued", // queued | running | done | error
        var progress: Int = 0,
        var note: String = ""
    )

    private val jobs = mutableListOf<Job>()
    private val lock = Any()
    private var listener: (() -> Unit)? = null
    private var loaded = false

    fun setListener(l: (() -> Unit)?) { listener = l }
    private fun ping() { listener?.invoke() }

    fun snapshot(): List<Job> = synchronized(lock) { jobs.toList() }

    fun activeCount(): Int = synchronized(lock) { jobs.count { it.state == "queued" || it.state == "running" } }

    fun add(ctx: Context, j: Job) {
        synchronized(lock) { jobs.add(j) }
        save(ctx); ping()
    }

    fun update(ctx: Context, id: Long, block: (Job) -> Unit) {
        synchronized(lock) { jobs.firstOrNull { it.id == id }?.let(block) }
        save(ctx); ping()
    }

    fun remove(ctx: Context, id: Long) {
        synchronized(lock) { jobs.removeAll { it.id == id } }
        save(ctx); ping()
    }

    fun clearDone(ctx: Context) {
        synchronized(lock) { jobs.removeAll { it.state == "done" } }
        save(ctx); ping()
    }

    /** Agla queued job uthata hai aur running mark karta hai. */
    fun takeNext(ctx: Context): Job? {
        val j = synchronized(lock) {
            jobs.firstOrNull { it.state == "queued" }?.also { it.state = "running"; it.progress = 0 }
        }
        if (j != null) { save(ctx); ping() }
        return j
    }

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        try {
            val s = ctx.getSharedPreferences("getin", Context.MODE_PRIVATE).getString("queue", "[]") ?: "[]"
            val arr = JSONArray(s)
            synchronized(lock) {
                jobs.clear()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    jobs.add(
                        Job(
                            o.optLong("id"),
                            o.optString("url"),
                            o.optString("title"),
                            o.optString("mode", "video"),
                            o.optInt("vq", 1080),
                            o.optString("audioKind", "orig"),
                            o.optString("state", "queued"),
                            o.optInt("progress", 0),
                            o.optString("note", "")
                        )
                    )
                }
            }
        } catch (e: Throwable) { }
    }

    fun save(ctx: Context) {
        try {
            val arr = JSONArray()
            synchronized(lock) {
                for (j in jobs) {
                    arr.put(JSONObject().apply {
                        put("id", j.id); put("url", j.url); put("title", j.title)
                        put("mode", j.mode); put("vq", j.vq); put("audioKind", j.audioKind)
                        put("state", j.state); put("progress", j.progress); put("note", j.note)
                    })
                }
            }
            ctx.getSharedPreferences("getin", Context.MODE_PRIVATE)
                .edit().putString("queue", arr.toString()).apply()
        } catch (e: Throwable) { }
    }
}
