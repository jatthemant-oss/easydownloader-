package com.easydownloader.app

import android.Manifest
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.easydownloader.app.databinding.ActivityMainBinding
import com.easydownloader.app.databinding.ItemProgressBinding
import com.easydownloader.app.databinding.ItemRowBinding
import androidx.core.app.NotificationManagerCompat
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

private const val FOLDER = "geTin"

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private val io = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())

    private var mode = "video"          // video | audio
    private var vq = 1080               // chuna hua height
    private var audioKind = "orig"      // orig | mp3
    private var qualities = mutableListOf(1080, 720, 480)
    private var sizeByHeight = HashMap<Int, Long>()
    private var audioSize = 0L
    private var mp3Size = 0L
    private var link = ""
    private var title = ""
    private var busy = false
    private var prog = 0
    private var showAll = false
    private var fetching = false
    private var lastAuto = ""

    private val askWrite =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private val askNotif =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        if (Build.VERSION.SDK_INT <= 28 &&
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED
        ) askWrite.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)

        b.pasteBox.setOnClickListener { pasteFromClipboard() }
        b.btnChange.setOnClickListener { clearLink() }
        b.modeVideo.setOnClickListener { mode = "video"; renderFormat(); renderButton() }
        b.modeAudio.setOnClickListener { mode = "audio"; renderFormat(); renderButton() }
        b.btnDownload.setOnClickListener { start() }
        b.btnAll.setOnClickListener { showAll = !showAll; renderList() }
        b.btnSettings.setOnClickListener { openSettings() }

        Queue.load(this)
        Queue.setListener { ui.post { renderList(); renderButton() } }

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, "android.permission.POST_NOTIFICATIONS")
            != PackageManager.PERMISSION_GRANTED
        ) askNotif.launch("android.permission.POST_NOTIFICATIONS")

        renderFormat()
        renderLink()
        renderButton()
        renderList()
        ui.postDelayed({ autoFill() }, 350)
    }

    override fun onResume() {
        super.onResume()
        renderList()
        ui.postDelayed({ autoFill() }, 400)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) ui.postDelayed({ autoFill() }, 250)
    }

    // ---------- clipboard ----------

    private fun clipText(): String = try {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.primaryClip?.getItemAt(0)?.text?.toString()?.trim().orEmpty()
    } catch (e: Throwable) { "" }

    private fun looksLikeLink(t: String) = t.length > 12 && (t.startsWith("http://") || t.startsWith("https://"))

    private fun autoFill() {
        val t = clipText()
        if (!looksLikeLink(t)) return
        if (link.isEmpty() || link == lastAuto) setLink(t, fromClip = true)
    }

    private fun pasteFromClipboard() {
        val t = clipText()
        if (!looksLikeLink(t)) { toast("Clipboard has no link"); return }
        setLink(t, fromClip = true)
    }

    private fun setLink(url: String, fromClip: Boolean) {
        link = url
        fetching = true
        qualities = mutableListOf()
        sizeByHeight = HashMap()
        audioSize = 0L
        mp3Size = 0L
        renderFormat()
        lastAuto = if (fromClip) url else ""
        if (url.contains("instagram")) mode = "video"

        // YouTube: thumbnail ka URL pehle se pata hai -> turant laga do
        val vid = youTubeId(url)
        if (vid != null) {
            title = ""
            b.titleText.text = "Loading…"
            loadThumb("https://i.ytimg.com/vi/$vid/hqdefault.jpg")
        }
        renderLink()
        fetchInfo(url)
    }

    private fun clearLink() {
        link = ""; title = ""; lastAuto = ""
        fetching = false
        qualities = mutableListOf(1080, 720, 480)
        vq = 1080
        renderLink(); renderFormat(); renderButton()
    }

    // ---------- yt-dlp info ----------

    private fun fetchInfo(url: String) {
        io.execute {
            try { Engine.init(applicationContext) } catch (e: Throwable) { }
            var t = ""
            var desc = ""
            var thumbUrl = ""
            val hs = sortedSetOf<Int>()
            try {
                val req = YoutubeDLRequest(url)
                req.addOption("-J")
                req.addOption("--no-warnings")
                req.addOption("--no-playlist")
                req.addOption("--socket-timeout", "10")
                req.addOption("--retries", "2")
                val res = YoutubeDL.getInstance().execute(req, "info-" + System.currentTimeMillis())
                val json = (res.out ?: "").trim()
                if (json.startsWith("{")) {
                    val o = JSONObject(json)
                    t = o.optString("title", "")
                    desc = o.optString("description", "")
                    thumbUrl = o.optString("thumbnail", "")
                    val dur = o.optDouble("duration", 0.0)
                    val arr = o.optJSONArray("formats")
                    val byH = HashMap<Int, Long>()
                    var bestAudio = 0L
                    if (arr != null) for (i in 0 until arr.length()) {
                        val f = arr.getJSONObject(i)
                        val vcodec = f.optString("vcodec", "none")
                        val acodec = f.optString("acodec", "none")
                        val w = f.optInt("width", 0)
                        val hh = f.optInt("height", 0)
                        val h = if (w > 0 && hh > 0) Math.min(w, hh) else hh
                        val tbr = f.optDouble("tbr", 0.0)
                        var sz = f.optLong("filesize", 0L)
                        if (sz <= 0L) sz = f.optLong("filesize_approx", 0L)
                        if (sz <= 0L && tbr > 0.0 && dur > 0.0) sz = (tbr * 1000.0 / 8.0 * dur).toLong()

                        if (vcodec != "none" && h > 0) {
                            hs.add(h)
                            if (sz > (byH[h] ?: 0L)) byH[h] = sz
                        }
                        if (vcodec == "none" && acodec != "none" && sz > bestAudio) bestAudio = sz
                    }
                    if (dur > 0.0) mp3Size = (dur * 192000.0 / 8.0).toLong()
                    audioSize = bestAudio
                    sizeByHeight = byH
                }
            } catch (e: Throwable) { }

            if (t.isBlank()) {
                try {
                    val r2 = YoutubeDLRequest(url)
                    r2.addOption("--get-title")
                    r2.addOption("--no-warnings")
                    r2.addOption("--no-playlist")
                    r2.addOption("--socket-timeout", "10")
                    val res2 = YoutubeDL.getInstance().execute(r2, "t-" + System.currentTimeMillis())
                    t = (res2.out ?: "").lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
                } catch (e: Throwable) { }
            }

            val name = when {
                t.isNotBlank() -> t
                desc.isNotBlank() -> desc.lineSequence().firstOrNull { it.isNotBlank() }?.take(80).orEmpty()
                else -> ""
            }

            val top = hs.sortedDescending()
            ui.post {
                if (link != url) return@post
                if (name.isNotBlank()) {
                    title = name
                    b.titleText.text = name
                } else {
                    title = ""
                    b.titleText.text = "Link added"
                }
                renderFormat()
                if (thumbUrl.isNotBlank()) loadThumb(thumbUrl)
                if (top.isNotEmpty()) {
                    qualities = top.toMutableList()
                    vq = top.first()
                } else if (qualities.isEmpty()) {
                    qualities = mutableListOf(1080, 720, 480)
                    vq = 1080
                }
                fetching = false
                renderFormat()
                renderButton(); renderButton()
            }
        }
    }

    // ---------- ui ----------

    private fun pill(text: String, on: Boolean, w: Int, onClick: () -> Unit): TextView {
        val t = TextView(this)
        t.text = text
        t.gravity = Gravity.CENTER
        t.setTextColor(ContextCompat.getColorStateList(this, R.color.pill_text))
        t.textSize = 9.5f
        t.typeface = Typeface.create("sans-serif", if (on) Typeface.BOLD else Typeface.NORMAL)
        t.isSelected = on
        t.setBackgroundResource(if (on) R.drawable.bg_pill_on else R.drawable.bg_pill_off)
        val lp = LinearLayout.LayoutParams(dp(w), dp(26))
        lp.marginStart = dp(6)
        t.layoutParams = lp
        t.setOnClickListener { onClick() }
        return t
    }

    private fun pillW(label: String, on: Boolean, onClick: () -> Unit): TextView {
        val t = TextView(this)
        t.text = label
        t.gravity = Gravity.CENTER
        t.setTextColor(ContextCompat.getColorStateList(this, R.color.pill_text))
        t.textSize = 9.5f
        t.typeface = Typeface.create("sans-serif", if (on) Typeface.BOLD else Typeface.NORMAL)
        t.isSelected = on
        t.setBackgroundResource(if (on) R.drawable.bg_pill_on else R.drawable.bg_pill_off)
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, dp(28)
        )
        lp.marginStart = dp(6)
        lp.bottomMargin = dp(6)
        t.setPadding(dp(12), 0, dp(12), 0)
        t.layoutParams = lp
        t.setOnClickListener { onClick() }
        return t
    }

    private fun addRow(items: List<View>) {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.END
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        row.layoutParams = lp
        for (v in items) row.addView(v)
        b.rowQuality.addView(row)
    }

    private fun renderFormat() {
        val ready = link.isNotEmpty() && !fetching
        b.formatBlock.visibility = if (ready) View.VISIBLE else View.GONE
        if (!ready) return

        val vOn = mode == "video"
        b.modeVideo.setBackgroundResource(if (vOn) R.drawable.bg_btn else R.drawable.bg_btn_off)
        b.modeVideo.setTextColor(if (vOn) 0xFF08080A.toInt() else 0xFF8E8E96.toInt())
        b.modeAudio.setBackgroundResource(if (vOn) R.drawable.bg_btn_off else R.drawable.bg_btn)
        b.modeAudio.setTextColor(if (vOn) 0xFF8E8E96.toInt() else 0xFF08080A.toInt())

        b.rowQuality.removeAllViews()

        if (mode == "video") {
            val vs = if (qualities.isEmpty()) listOf(1080, 720, 480) else qualities
            val views = vs.map { h ->
                val total = (sizeByHeight[h] ?: 0L) + audioSize
                val label = if (total > 0) "${h}p · ~" + size(total) else "${h}p"
                pillW(label, vq == h) { vq = h; renderFormat(); renderButton() }
            }
            views.chunked(2).forEach { addRow(it) }
        } else {
            val a1 = pillW(
                if (audioSize > 0) "Original · ~" + size(audioSize) else "Original",
                audioKind == "orig"
            ) { audioKind = "orig"; renderFormat(); renderButton() }
            val a2 = pillW(
                if (mp3Size > 0) "192k · ~" + size(mp3Size) else "192k",
                audioKind == "mp3"
            ) { audioKind = "mp3"; renderFormat(); renderButton() }
            addRow(listOf(a1, a2))
        }

        val sz = when {
            mode == "audio" && audioKind == "orig" -> audioSize
            mode == "audio" -> mp3Size
            else -> (sizeByHeight[vq] ?: 0L) + audioSize
        }
        val fmt = if (mode == "video") "MP4 · ${vq}p"
        else if (audioKind == "orig") "M4A · Original" else "MP3 · 192 kbps"
        b.formatInfo.text = if (sz > 0) "$fmt  ·  ~" + size(sz) else fmt
    }

    private fun renderLink() {
        val empty = link.isEmpty()
        b.pasteBox.visibility = if (empty) View.VISIBLE else View.GONE
        b.linkCard.visibility = if (empty) View.GONE else View.VISIBLE
        if (!empty) {
            b.linkText.text = link
            b.titleText.text = if (title.isBlank()) "Fetching details…" else title
        }
        renderFormat()
    }

    private fun youTubeId(u: String): String? {
        return try {
            if (u.contains("youtu.be/")) u.substringAfter("youtu.be/").takeWhile { it != '?' && it != '&' && it != '/' }
            else if (u.contains("v=")) u.substringAfter("v=").takeWhile { it != '&' }
            else if (u.contains("/shorts/")) u.substringAfter("/shorts/").takeWhile { it != '?' && it != '&' && it != '/' }
            else null
        } catch (e: Throwable) { null }
    }

    private fun loadThumb(url: String) {
        io.execute {
            try {
                val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 8000
                c.readTimeout = 8000
                c.setRequestProperty("User-Agent", "Mozilla/5.0")
                val bmp = c.inputStream.use { android.graphics.BitmapFactory.decodeStream(it) }
                if (bmp != null) ui.post { b.thumb.setImageBitmap(bmp) }
            } catch (e: Throwable) { }
        }
    }

    private fun renderButton() {
        val empty = link.isEmpty()
        b.btnDownload.setBackgroundResource(if (empty) R.drawable.bg_btn_off else R.drawable.bg_btn)
        b.downloadLabel.text = "Download"
        b.downloadLabel.setTextColor(
            when {

                empty -> 0xFF3C3C44.toInt()
                else -> 0xFF08080A.toInt()
            }
        )
        b.downloadDivider.setBackgroundColor(if (empty) 0xFF2A2A31.toInt() else 0x2608080A)
        val base = if (mode == "audio") (if (audioKind == "orig") "ORIGINAL" else "MP3 192k")
        else "VIDEO ${vq}p"
        val sz = when {
            mode == "audio" && audioKind == "orig" -> audioSize
            mode == "audio" -> mp3Size
            else -> (sizeByHeight[vq] ?: 0L) + audioSize
        }
        b.downloadType.text = if (sz > 0) "$base  ·  ~" + size(sz) else base
        b.downloadType.setTextColor(if (empty) 0xFF31313A.toInt() else 0x9908080A.toInt())
    }

    // ---------- download ----------

    private fun start() {
        if (link.isEmpty()) { toast("Paste a link first"); return }
        val job = Queue.Job(
            id = System.currentTimeMillis(),
            url = link,
            title = title.ifBlank { "Download" },
            mode = mode,
            vq = vq,
            audioKind = audioKind
        )
        Queue.add(this, job)
        DownloadService.start(this)
        toast("Added to queue")
        renderList()
    }

    private fun buildRequest(url: String, dir: File, client: String?, embeds: Boolean): YoutubeDLRequest {
        val req = YoutubeDLRequest(url)
        if (client != null) req.addOption("--extractor-args", "youtube:player_client=$client")
        req.addOption("-o", File(dir, "%(title).80s.%(ext)s").absolutePath)
        req.addOption("--no-mtime")
        req.addOption("--no-playlist")
        if (mode == "audio") {
            if (audioKind == "mp3") {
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
            req.addOption("-f", "bv*[height<=$vq]+ba/b[height<=$vq]/b")
            req.addOption("--merge-output-format", "mp4")
        }
        return req
    }

    private fun friendly(m: String): String = when {
        m.contains("Sign in to confirm", true) ->
            "YouTube blocked this network (bot check). Turn off VPN or try later."
        m.contains("Video unavailable", true) -> "This video is unavailable."
        m.contains("Private video", true) -> "This video is private."
        else -> m
    }

    private fun done(moved: Int) {
        busy = false; prog = 100
        renderButton(); renderList()
        toast(if (moved > 0) "Saved to $FOLDER" else "Could not save the file")
    }

    private fun fail(msg: String) {
        busy = false; prog = 0
        renderButton(); renderList()
        AlertDialog.Builder(this)
            .setTitle("Download failed")
            .setMessage(msg.take(400))
            .setPositiveButton("OK", null)
            .show()
    }

    // ---------- files ----------

    private fun tempDir(): File {
        val d = File(getExternalFilesDir(null), FOLDER)
        if (!d.exists()) d.mkdirs()
        return d
    }

    private fun isVideoFile(f: File) =
        f.extension.lowercase() in listOf("mp4", "webm", "mkv", "3gp", "m4v", "mov")

    private fun mimeOf(f: File) = when (f.extension.lowercase()) {
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "opus", "ogg" -> "audio/ogg"
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        else -> "application/octet-stream"
    }

    private fun export(since: Long): Int {
        val fresh = tempDir().listFiles()?.filter { it.isFile && it.lastModified() >= since - 5000 } ?: emptyList()
        var n = 0
        for (f in fresh) if (exportOne(f)) n++
        return n
    }

    private fun exportOne(f: File): Boolean {
        val video = isVideoFile(f)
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
                    uri = contentResolver.insert(col, v) ?: continue
                    val out = contentResolver.openOutputStream(uri) ?: continue
                    out.use { o -> f.inputStream().use { it.copyTo(o, 64 * 1024) } }
                    val d = ContentValues(); d.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    contentResolver.update(uri, d, null, null)
                    f.delete()
                    return true
                } catch (e: Throwable) {
                    try { uri?.let { contentResolver.delete(it, null, null) } } catch (x: Throwable) {}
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
            MediaScannerConnection.scanFile(this, arrayOf(out.absolutePath), arrayOf(mime), null)
            true
        } catch (e: Throwable) { false }
    }

    // ---------- list ----------

    private class Item(val name: String, val size: Long, val uri: Uri, val mime: String, val added: Long)

    private fun loadItems(): List<Item> {
        val out = mutableListOf<Item>()
        if (Build.VERSION.SDK_INT >= 29) {
            out += query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            out += query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI)
        }
        return out.sortedByDescending { it.added }
    }

    private fun query(col: Uri): List<Item> {
        val res = mutableListOf<Item>()
        try {
            val proj = arrayOf(
                MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.DATE_ADDED
            )
            val sel = "(" + MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ? OR " +
                MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?)"
            val args = arrayOf(FOLDER + "%", "%/" + FOLDER + "%")
            contentResolver.query(col, proj, sel, args, MediaStore.MediaColumns.DATE_ADDED + " DESC")?.use { c ->
                val iId = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val iName = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val iSize = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val iMime = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                val iDate = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
                while (c.moveToNext()) {
                    res.add(
                        Item(
                            c.getString(iName) ?: "file",
                            c.getLong(iSize),
                            ContentUris.withAppendedId(col, c.getLong(iId)),
                            c.getString(iMime) ?: "*/*",
                            c.getLong(iDate) * 1000
                        )
                    )
                }
            }
        } catch (e: Throwable) { }
        return res
    }

    private fun renderList() {
        val items = loadItems()
        val jobs = Queue.snapshot().filter { it.state == "queued" || it.state == "running" || it.state == "error" }
        b.listBox.removeAllViews()
        val inf = LayoutInflater.from(this)

        // 1) queue rows
        for (j in jobs) {
            val p: ItemProgressBinding = ItemProgressBinding.inflate(inf, b.listBox, false)
            p.progName.text = j.title.ifBlank { "Download" }
            p.progBar.progress = j.progress
            p.progPct.text = when (j.state) {
                "queued" -> "Queued"
                "running" -> "${j.progress}%"
                else -> "Failed"
            }
            p.progType.text = if (j.mode == "audio") (if (j.audioKind == "orig") "M4A" else "MP3") else "MP4"
            if (j.state == "error") p.progPct.setTextColor(0xFFB25B5B.toInt())
            p.progCancel.visibility = if (j.state == "error") View.GONE else View.VISIBLE
            p.progCancel.setOnClickListener { cancelJob(j) }
            p.root.setOnLongClickListener { Queue.remove(this, j.id); renderList(); true }
            b.listBox.addView(p.root)
        }

        // 2) files
        val show = if (showAll) items else items.take(3)
        for (item in show) {
            val r: ItemRowBinding = ItemRowBinding.inflate(inf, b.listBox, false)
            r.rowName.text = item.name
            r.rowMeta.text = size(item.size) + "  \u00B7  " + item.name.substringAfterLast('.', "").uppercase()
            r.rowType.text = if (item.mime.startsWith("audio")) "AUDIO" else "VIDEO"
            r.row.setOnClickListener { openUri(item) }
            r.rowOpen.setOnClickListener { openUri(item) }
            r.rowRemove.setOnClickListener { askRemove(item) }
            b.listBox.addView(r.root)
        }

        b.emptyList.visibility = if (items.isEmpty() && jobs.isEmpty()) View.VISIBLE else View.GONE
        b.btnAll.text = if (showAll) "Less" else "All"
        b.btnAll.visibility = if (items.size > 3) View.VISIBLE else View.GONE
    }

    private fun cancelJob(j: Queue.Job) {
        Queue.update(this, j.id) { it.state = "cancelled" }
        if (DownloadService.currentJobId == j.id) {
            try { DownloadService.currentProc?.let { YoutubeDL.getInstance().destroyProcessById(it) } } catch (e: Throwable) { }
        }
        ui.postDelayed({
            Queue.remove(this, j.id)
            renderList()
            toast("Cancelled")
        }, 400)
    }

    private fun askRemove(item: Item) {
        AlertDialog.Builder(this)
            .setTitle("Remove file?")
            .setMessage(item.name)
            .setPositiveButton("Remove") { _, _ ->
                try {
                    contentResolver.delete(item.uri, null, null)
                    toast("Removed")
                } catch (e: Throwable) { toast("Could not remove") }
                renderList()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun size(n: Long) = when {
        n >= 1024 * 1024 -> String.format("%.1f MB", n / 1024.0 / 1024.0)
        n >= 1024 -> String.format("%.0f KB", n / 1024.0)
        else -> "$n B"
    }

    private fun openUri(i: Item) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(i.uri, i.mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        } catch (e: Exception) { toast("No app can open this file") }
    }

    private fun shareUri(i: Item) {
        try {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = i.mime
                putExtra(Intent.EXTRA_STREAM, i.uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }, "Share"))
        } catch (e: Exception) { toast("Could not share") }
    }

    // ---------- misc ----------

    private fun openSettings() {
        val msg = "Save location: /$FOLDER\nEngine: yt-dlp\nVersion: 3.0.0"
        AlertDialog.Builder(this)
            .setTitle("Settings")
            .setMessage(msg)
            .setPositiveButton("Rescan gallery") { _, _ -> rescan() }
            .setNeutralButton("Update engine") { _, _ ->
                toast("Updating…")
                io.execute { Engine.update(applicationContext, true) }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun rescan() {
        try {
            var n = 0
            if (Build.VERSION.SDK_INT >= 29) {
                for (col in listOf(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI)) {
                    contentResolver.query(
                        col,
                        arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.RELATIVE_PATH),
                        "(" + MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ? OR " + MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?)",
                        arrayOf(FOLDER + "%", "%/" + FOLDER + "%"), null
                    )?.use { c ->
                        while (c.moveToNext()) {
                            val name = c.getString(0) ?: continue
                            val rel = c.getString(2) ?: FOLDER
                            val p = File(File(Environment.getExternalStorageDirectory(), rel), name)
                            MediaScannerConnection.scanFile(this, arrayOf(p.absolutePath), arrayOf(c.getString(1) ?: "*/*"), null)
                            n++
                        }
                    }
                }
            }
            toast("Rescanned $n files")
        } catch (e: Throwable) { toast("Rescan failed") }
    }

    private fun hideKeyboard(v: View) {
        val im = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        im.hideSoftInputFromWindow(v.windowToken, 0)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
}
