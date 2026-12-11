package com.easydownloader.app

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File

object Files {
    const val FOLDER = "geTin"

    fun tempDir(ctx: Context): File {
        val d = File(ctx.getExternalFilesDir(null), FOLDER)
        if (!d.exists()) d.mkdirs()
        return d
    }

    fun isVideo(f: File) = f.extension.lowercase() in listOf("mp4", "webm", "mkv", "3gp", "m4v", "mov")

    fun mimeOf(f: File) = when (f.extension.lowercase()) {
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "opus", "ogg" -> "audio/ogg"
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        else -> "application/octet-stream"
    }

    /** Naye files ko gallery/music library me daalta hai. */
    fun export(ctx: Context, since: Long): Int {
        val fresh = tempDir(ctx).listFiles()?.filter { it.isFile && it.lastModified() >= since - 5000 } ?: return 0
        var n = 0
        for (f in fresh) if (exportOne(ctx, f)) n++
        return n
    }

    private fun exportOne(ctx: Context, f: File): Boolean {
        val video = isVideo(f)
        val mime = mimeOf(f)
        val now = System.currentTimeMillis()

        if (Build.VERSION.SDK_INT >= 29) {
            val col = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            val places = if (video)
                listOf(FOLDER, "Movies/$FOLDER", "Download/$FOLDER", "DCIM/$FOLDER")
            else listOf(FOLDER, "Music/$FOLDER", "Download/$FOLDER")

            for (rel in places) {
                var uri: Uri? = null
                try {
                    val v = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
                        put(MediaStore.MediaColumns.MIME_TYPE, mime)
                        put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
                        put(MediaStore.MediaColumns.DATE_ADDED, now / 1000)
                        put(MediaStore.MediaColumns.DATE_MODIFIED, now / 1000)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                    uri = ctx.contentResolver.insert(col, v) ?: continue
                    val out = ctx.contentResolver.openOutputStream(uri)
                    if (out == null) { ctx.contentResolver.delete(uri, null, null); continue }
                    out.use { o -> f.inputStream().use { it.copyTo(o, 64 * 1024) } }
                    val d = ContentValues(); d.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    ctx.contentResolver.update(uri, d, null, null)
                    f.delete()
                    return true
                } catch (e: Throwable) {
                    try { uri?.let { ctx.contentResolver.delete(it, null, null) } } catch (x: Throwable) { }
                }
            }
            return false
        }

        return try {
            val dest = File(Environment.getExternalStorageDirectory(), FOLDER)
            if (!dest.exists()) dest.mkdirs()
            val out = File(dest, f.name)
            f.copyTo(out, overwrite = true)
            f.delete()
            MediaScannerConnection.scanFile(ctx, arrayOf(out.absolutePath), arrayOf(mime), null)
            true
        } catch (e: Throwable) { false }
    }
}
