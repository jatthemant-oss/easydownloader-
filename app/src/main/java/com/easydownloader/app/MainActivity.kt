package com.easydownloader.app

import android.Manifest
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.easydownloader.app.databinding.ActivityMainBinding
import com.easydownloader.app.databinding.ItemDownloadBinding
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.util.concurrent.Executors

private const val FOLDER = "EasyDownloader"

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private val io = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())

    private var audioMode = true
    private var kbps = 192
    private var height = 720
    private var busy = false
    private var lastAuto = ""

    private val askWrite =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        if (Build.VERSION.SDK_INT <= 28 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            askWrite.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }

        b.btnPaste.setOnClickListener { pasteNow() }
        b.btnClear.setOnClickListener {
            b.linkInput.setText("")
            lastAuto = ""
            detect()
        }
        b.modeAudio.setOnClickListener { setMode(true) }
        b.modeVideo.setOnClickListener { setMode(false) }
        b.chip1.setOnClickListener { pick(0) }
        b.chip2.setOnClickListener { pick(1) }
        b.chip3.setOnClickListener { pick(2) }
        b.btnDownload.setOnClickListener { start() }

        b.btnRescan.setOnClickListener { rescanAll() }
        b.btnUpdate.setOnClickListener {
            b.engineInfo.text = "Updating engine…"
            io.execute {
                Engine.update(applicationContext, true)
                ui.post { b.engineInfo.text = Engine.note }
            }
        }

        b.linkInput.setOnFocusChangeListener { _, _ -> detect() }

        setMode(true)
        pick(1)
        refreshList()

        ui.postDelayed({ b.engineInfo.text = Engine.note }, 1200)
        ui.postDelayed({ autoFill() }, 250)
    }

    override fun onResume() {
        super.onResume()
        refreshList()
        autoFill()
        b.engineInfo.text = Engine.note
    }

    // ---------------- link handling ----------------

    private fun clipText(): String {
        return try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.primaryClip?.getItemAt(0)?.text?.toString()?.trim().orEmpty()
        } catch (e: Throwable) {
            ""
        }
    }

    private fun looksLikeLink(t: String): Boolean =
        t.length > 12 && (t.startsWith("http://") || t.startsWith("https://"))

    /** Clipboard ka link khud link box me daal deta hai — user ko sirf Download dabana hai. */
    private fun autoFill() {
        val t = clipText()
        if (!looksLikeLink(t)) return
        val cur = b.linkInput.text.toString().trim()
        if (cur.isEmpty() || cur == lastAuto) {
            b.linkInput.setText(t)
            lastAuto = t
            detect()
        }
    }

    private fun pasteNow() {
        val t = clipText()
        if (!looksLikeLink(t)) {
            toast("Clipboard has no link")
            return
        }
        b.linkInput.setText(t)
        lastAuto = t
        detect()
    }

    private fun platformOf(u: String): String = when {
        u.contains("youtu") -> "YOUTUBE"
        u.contains("instagram") -> "INSTAGRAM"
        u.contains("facebook") || u.contains("fb.watch") -> "FACEBOOK"
        u.isEmpty() -> "NO LINK YET"
        else -> "OTHER"
    }

    private fun detect() {
        val u = b.linkInput.text.toString().trim()

        // Instagram reel = hamesha video, chahe pehle MP3 chuna ho
        if (u.contains("instagram") && audioMode) {
            audioMode = false
            b.modeAudio.isSelected = false
            b.modeVideo.isSelected = true
            b.chip1.text = "360p"
            b.chip2.text = "720p"
            b.chip3.text = "1080p"
            pick(if (height == 360) 0 else if (height == 720) 1 else 2)
        }

        b.tagPlatform.text = platformOf(u)
        b.hint.text = when {
            u.isEmpty() -> "Copy a link, open the app — it fills in by itself"
            u.contains("instagram") -> "Reel will be saved as a video"
            u.contains("youtu") && audioMode -> "Will be saved as MP3 · $kbps kbps"
            u.contains("youtu") -> "Will be saved as MP4 · ${height}p"
            else -> "Will try — this site may not be supported"
        }
    }

    private fun setMode(audio: Boolean) {
        audioMode = audio
        b.modeAudio.isSelected = audio
        b.modeVideo.isSelected = !audio
        if (audio) {
            b.chip1.text = "128 kbps"
            b.chip2.text = "192 kbps"
            b.chip3.text = "320 kbps"
            pick(if (kbps == 128) 0 else if (kbps == 192) 1 else 2)
        } else {
            b.chip1.text = "360p"
            b.chip2.text = "720p"
            b.chip3.text = "1080p"
            pick(if (height == 360) 0 else if (height == 720) 1 else 2)
        }
        detect()
    }

    private fun pick(i: Int) {
        b.chip1.isSelected = i == 0
        b.chip2.isSelected = i == 1
        b.chip3.isSelected = i == 2
        if (audioMode) {
            kbps = when (i) { 0 -> 128; 2 -> 320; else -> 192 }
        } else {
            height = when (i) { 0 -> 360; 2 -> 1080; else -> 720 }
        }
        if (b.linkInput.text.toString().trim().isNotEmpty()) detect()
    }

    // ---------------- download ----------------

    private fun tempDir(): File {
        val d = File(getExternalFilesDir(null), FOLDER)
        if (!d.exists()) d.mkdirs()
        return d
    }

    private fun isVideoFile(f: File): Boolean =
        f.extension.lowercase() in listOf("mp4", "webm", "mkv", "3gp", "m4v", "mov")

    private fun mimeOf(f: File): String = when (f.extension.lowercase()) {
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "aac" -> "audio/aac"
        "opus", "ogg" -> "audio/ogg"
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        else -> "application/octet-stream"
    }

    private fun start() {
        if (busy) return
        val url = b.linkInput.text.toString().trim()
        if (url.isEmpty()) {
            toast("No link yet")
            return
        }
        if (!Engine.ready) {
            toast(Engine.error ?: "Engine is still starting, one moment…")
            return
        }

        val dir = tempDir()
        val startedAt = System.currentTimeMillis()
        busy = true
        b.btnDownload.text = "Downloading…"
        b.btnDownload.setBackgroundResource(R.drawable.bg_btn_off)
        b.progressBox.visibility = View.VISIBLE
        b.progressBar.progress = 0
        b.percent.text = "0%"
        b.status.text = "Starting…"

        val cb: (Float, Long, String) -> Unit = { p, _eta, line ->
            ui.post {
                if (p >= 0f) {
                    val v = p.toInt().coerceIn(0, 100)
                    b.progressBar.progress = v
                    b.percent.text = "$v%"
                }
                val t = line.trim()
                if (t.isNotEmpty()) b.status.text = t.take(110)
            }
        }

        io.execute {
            val plan = listOf(
                Triple<String?, Boolean, String>(null, true, "normal"),
                Triple<String?, Boolean, String>(null, false, "without thumbnail"),
                Triple<String?, Boolean, String>("tv", false, "tv client"),
                Triple<String?, Boolean, String>("web_safari", false, "web_safari"),
                Triple<String?, Boolean, String>("android", false, "android client"),
                Triple<String?, Boolean, String>("ios", false, "ios client"),
                Triple<String?, Boolean, String>("mweb", false, "mweb client")
            )
            var lastErr: Throwable? = null
            for ((i, a) in plan.withIndex()) {
                val (client, embeds, label) = a
                if (i > 0) ui.post { b.status.text = "Retry $i: $label…" }
                try {
                    val rq = buildRequest(url, dir, audioMode, embeds, client)
                    YoutubeDL.getInstance().execute(rq, "e$i-" + System.currentTimeMillis(), cb)
                    lastErr = null
                    break
                } catch (e: Throwable) {
                    lastErr = e
                }
            }

            val msg = lastErr?.message
            ui.post {
                if (msg == null) {
                    val (moved, saveErr) = export(startedAt)
                    finish(null, moved, saveErr)
                } else {
                    finish(friendly(msg), 0, null)
                }
            }
        }
    }

    private fun buildRequest(
        url: String,
        dir: File,
        audio: Boolean,
        embeds: Boolean,
        client: String? = null
    ): YoutubeDLRequest {
        val req = YoutubeDLRequest(url)
        if (client != null) req.addOption("--extractor-args", "youtube:player_client=$client")
        req.addOption("-o", File(dir, "%(title).80s.%(ext)s").absolutePath)
        req.addOption("--no-mtime")
        req.addOption("--no-playlist")
        if (audio) {
            req.addOption("-x")
            req.addOption("--audio-format", "mp3")
            req.addOption("--audio-quality", "${kbps}K")
            if (embeds) {
                req.addOption("--embed-thumbnail")
                req.addOption("--convert-thumbnails", "jpg")
                req.addOption("--embed-metadata")
            }
        } else {
            req.addOption("-f", "bv*[height<=$height]+ba/b[height<=$height]/b")
            req.addOption("--merge-output-format", "mp4")
        }
        return req
    }

    private fun friendly(m: String): String = when {
        m.contains("Sign in to confirm", true) ->
            "YouTube blocked this network (bot check). Turn off VPN or try again later."
        m.contains("Video unavailable", true) || m.contains("Private video", true) ->
            "This video is private or unavailable."
        m.contains("age", true) && m.contains("restrict", true) ->
            "This video is age-restricted and cannot be downloaded."
        else -> m
    }

    private fun export(since: Long): Pair<Int, String?> {
        val fresh = tempDir().listFiles()?.filter {
            it.isFile && it.lastModified() >= since - 5000
        } ?: emptyList()
        var n = 0
        var lastErr: String? = null
        for (f in fresh) {
            val e = exportOne(f)
            if (e == null) n++ else lastErr = e
        }
        return Pair(n, lastErr)
    }

    private fun exportOne(f: File): String? {
        val video = isVideoFile(f)
        val mime = mimeOf(f)
        val now = System.currentTimeMillis()

        if (Build.VERSION.SDK_INT >= 29) {
            val collection =
                if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            val places =
                if (video) listOf(FOLDER, "Movies/$FOLDER", "Download/$FOLDER", "DCIM/$FOLDER")
                else listOf(FOLDER, "Music/$FOLDER", "Download/$FOLDER")
            var err: String? = null
            for (rel in places) {
                var uri: Uri? = null
                try {
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
                        put(MediaStore.MediaColumns.MIME_TYPE, mime)
                        put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
                        put(MediaStore.MediaColumns.DATE_ADDED, now / 1000L)
                        put(MediaStore.MediaColumns.DATE_MODIFIED, now / 1000L)
                        put(MediaStore.MediaColumns.DATE_TAKEN, now)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                    uri = contentResolver.insert(collection, values)
                    if (uri == null) {
                        err = "insert failed ($rel)"
                        continue
                    }
                    val stream = contentResolver.openOutputStream(uri)
                    if (stream == null) {
                        err = "stream failed ($rel)"
                        contentResolver.delete(uri, null, null)
                        continue
                    }
                    stream.use { out ->
                        f.inputStream().use { it.copyTo(out, 64 * 1024) }
                    }
                    val done = ContentValues()
                    done.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    contentResolver.update(uri, done, null, null)

                    val shown = File(Environment.getExternalStorageDirectory(), rel + "/" + f.name)
                    MediaScannerConnection.scanFile(
                        this, arrayOf(shown.absolutePath), arrayOf(mime), null
                    )
                    f.delete()
                    return null
                } catch (e: Throwable) {
                    err = (e.message ?: e.javaClass.simpleName) + " ($rel)"
                    try {
                        uri?.let { contentResolver.delete(it, null, null) }
                    } catch (ignored: Throwable) {
                    }
                }
            }
            return err ?: "save failed"
        }

        return try {
            val dest = File(Environment.getExternalStorageDirectory(), FOLDER)
            if (!dest.exists()) dest.mkdirs()
            val out = File(dest, f.name)
            f.copyTo(out, overwrite = true)
            f.delete()
            MediaScannerConnection.scanFile(this, arrayOf(out.absolutePath), arrayOf(mime), null)
            null
        } catch (e: Throwable) {
            e.message ?: "save failed"
        }
    }

    private fun finish(err: String?, moved: Int, saveErr: String? = null) {
        busy = false
        b.btnDownload.text = "Download"
        b.btnDownload.setBackgroundResource(R.drawable.bg_btn)
        if (err == null) {
            b.progressBar.progress = 100
            b.percent.text = "100%"
            b.status.text = when {
                moved > 0 -> "Done — saved to EasyDownloader"
                saveErr != null -> "Save failed: " + saveErr.take(200)
                else -> "Done, but the file could not be saved"
            }
            toast(if (moved > 0) "Download complete" else "Could not save the file")
            ui.postDelayed({ b.progressBox.visibility = View.GONE }, 2600)
        } else {
            b.progressBar.progress = 0
            b.percent.text = "0%"
            b.status.text = "Failed: " + err.take(400)
            toast("Download failed")
        }
        refreshList()
    }

    // ---------------- gallery rescan ----------------

    private fun rescanAll() {
        try {
            var count = 0
            if (Build.VERSION.SDK_INT >= 29) {
                val collections = listOf(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                )
                for (collection in collections) {
                    val sel = "(" + MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ? OR " +
                        MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?)"
                    val args = arrayOf(FOLDER + "%", "%/" + FOLDER + "%")
                    contentResolver.query(
                        collection,
                        arrayOf(
                            MediaStore.MediaColumns.DISPLAY_NAME,
                            MediaStore.MediaColumns.MIME_TYPE,
                            MediaStore.MediaColumns.RELATIVE_PATH
                        ),
                        sel, args, null
                    )?.use { c ->
                        val iName = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                        val iMime = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                        val iRel = c.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
                        while (c.moveToNext()) {
                            val name = c.getString(iName) ?: continue
                            val rel = c.getString(iRel) ?: FOLDER
                            val p = File(
                                File(Environment.getExternalStorageDirectory(), rel),
                                name
                            )
                            MediaScannerConnection.scanFile(
                                this, arrayOf(p.absolutePath),
                                arrayOf(c.getString(iMime) ?: "*/*"), null
                            )
                            count++
                        }
                    }
                }
            }
            toast(if (count > 0) "Rescanned $count files" else "Nothing to rescan")
            refreshList()
        } catch (e: Throwable) {
            toast("Rescan failed: " + (e.message ?: ""))
        }
    }

    // ---------------- downloads list ----------------

    private class Item(val name: String, val size: Long, val uri: Uri, val mime: String, val added: Long)

    private fun loadItems(): List<Item> {
        val out = mutableListOf<Item>()
        if (Build.VERSION.SDK_INT >= 29) {
            out += query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            out += query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI)
        } else {
            val dirs = listOf(
                File(Environment.getExternalStorageDirectory(), FOLDER),
                File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM), FOLDER),
                File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), FOLDER)
            )
            for (d in dirs) {
                d.listFiles()?.filter { it.isFile }?.forEach {
                    out.add(
                        Item(
                            it.name, it.length(),
                            FileProvider.getUriForFile(this, packageName + ".fileprovider", it),
                            mimeOf(it), it.lastModified()
                        )
                    )
                }
            }
        }
        return out.sortedByDescending { it.added }
    }

    private fun query(collection: Uri): List<Item> {
        val res = mutableListOf<Item>()
        try {
            val proj = arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.DATE_ADDED
            )
            val sel = "(" + MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ? OR " +
                MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ? OR " +
                MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ? OR " +
                MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?)"
            val args = arrayOf(
                FOLDER + "%", "DCIM/" + FOLDER + "%",
                "Music/" + FOLDER + "%", "Movies/" + FOLDER + "%"
            )
            contentResolver.query(
                collection, proj, sel, args,
                MediaStore.MediaColumns.DATE_ADDED + " DESC"
            )?.use { c ->
                val iId = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val iName = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val iSize = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val iMime = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                val iDate = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
                while (c.moveToNext()) {
                    val id = c.getLong(iId)
                    res.add(
                        Item(
                            c.getString(iName) ?: "file",
                            c.getLong(iSize),
                            ContentUris.withAppendedId(collection, id),
                            c.getString(iMime) ?: "*/*",
                            c.getLong(iDate) * 1000L
                        )
                    )
                }
            }
        } catch (e: Throwable) {
        }
        return res
    }

    private fun refreshList() {
        val items = loadItems()
        b.listBox.removeAllViews()
        b.emptyText.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        val inf = LayoutInflater.from(this)
        for (item in items.take(25)) {
            val row: ItemDownloadBinding = ItemDownloadBinding.inflate(inf, b.listBox, false)
            row.rowName.text = item.name
            row.rowMeta.text = size(item.size) + "  ·  " +
                item.name.substringAfterLast('.', "").uppercase()
            row.rowOpen.setOnClickListener { openUri(item) }
            row.rowShare.setOnClickListener { shareUri(item) }
            b.listBox.addView(row.root)
        }
    }

    private fun size(n: Long): String = when {
        n >= 1024L * 1024L -> String.format("%.1f MB", n / 1024.0 / 1024.0)
        n >= 1024L -> String.format("%.0f KB", n / 1024.0)
        else -> "$n B"
    }

    private fun openUri(i: Item) {
        try {
            val intent = Intent(Intent.ACTION_VIEW)
            intent.setDataAndType(i.uri, i.mime)
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(intent)
        } catch (e: Exception) {
            toast("No app can open this file")
        }
    }

    private fun shareUri(i: Item) {
        try {
            val intent = Intent(Intent.ACTION_SEND)
            intent.type = i.mime
            intent.putExtra(Intent.EXTRA_STREAM, i.uri)
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(intent, "Share"))
        } catch (e: Exception) {
            toast("Could not share")
        }
    }

    private fun toast(m: String) {
        Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
    }
}
