package com.quillandcell.dsden.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import com.quillandcell.dsden.Prefs
import com.quillandcell.dsden.Ui
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.Executors
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream
import javax.net.ssl.HttpsURLConnection
import kotlin.math.abs
import kotlin.math.min

/**
 * Cover art for the library, from (in order):
 *  1. a cover the player set themselves ("Set cover…"),
 *  2. an image next to the game file or in a "covers" folder with the same name
 *     (.png / .jpg / .jpeg / .webp; games found by scanning a game folder),
 *  3. box art downloaded once from the libretro-thumbnails collection on GitHub
 *     (matched by the game's serial code and CRC32 against the No-Intro list from
 *     libretro-database, then by a cleaned-up name), cached on the phone,
 *  4. otherwise a drawn tile with the game's own built-in DS icon and its title.
 *
 * Network rule: this is the ONLY code in the app that uses the network. It sends nothing but
 * an HTTPS GET for one image whose path is the game's name. No accounts, analytics or IDs, and a
 * plain user agent (no device model). Downloads can be turned off in Settings.
 */
object CoverArt {

    private const val THUMBS_BASE =
        "https://raw.githubusercontent.com/libretro-thumbnails/Nintendo_-_Nintendo_DS/master/Named_Boxarts/"
    private const val NAMES_ASSET = "covers/nds-names.tsv"
    private const val MAX_SIDE = 512
    private const val MAX_DOWNLOAD = 6L * 1024 * 1024
    /** A game with no box art online is asked about again after this long (or on Refresh). */
    private const val MISS_RETRY_MS = 14L * 24 * 3600 * 1000

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<() -> Unit>()
    @Volatile private var running = false
    @Volatile private var rerun = false
    @Volatile private var rerunForce = false

    // ---------------- where covers live ----------------

    private fun dir(ctx: Context, name: String) = File(ctx.filesDir, "covers/$name").apply { mkdirs() }
    private fun userFile(ctx: Context, g: Game) = File(dir(ctx, "user"), "${g.id}.png")
    private fun localFile(ctx: Context, g: Game) = File(dir(ctx, "local"), "${g.id}.png")
    /** Online box art is shared by a game and its ROM hacks (same original game file). */
    private fun onlineFile(ctx: Context, g: Game) = File(dir(ctx, "online"), "${key(g)}.png")
    private fun missFile(ctx: Context, g: Game) = File(dir(ctx, "miss"), key(g))
    private fun key(g: Game) = g.fingerprint.ifEmpty { g.id }.replace(Regex("[^A-Za-z0-9_-]"), "_")

    enum class Source { USER, LOCAL, ONLINE, NONE }

    /** The bundled demo games ship with their own original box art (assets/demos/<name>-cover.png),
     *  copied out once. Nothing is ever looked up online for them. */
    private fun demoCover(ctx: Context, g: Game): File? {
        val rom = g.romFile ?: return null
        if (!rom.startsWith("demo-")) return null
        val name = rom.removePrefix("demo-").substringBeforeLast('.')
        val f = File(dir(ctx, "demo"), "$name.png")
        if (f.exists()) return f
        return try {
            ctx.assets.open("demos/$name-cover.png").use { input -> f.outputStream().use { input.copyTo(it) } }
            f
        } catch (_: Exception) { f.delete(); null }
    }

    /** The best cover image file for [g], or null (then draw [placeholder]). Cheap: file checks only. */
    fun coverFile(ctx: Context, g: Game): Pair<File, Source>? {
        userFile(ctx, g).takeIf { it.exists() }?.let { return it to Source.USER }
        demoCover(ctx, g)?.let { return it to Source.LOCAL }
        localFile(ctx, g).takeIf { it.exists() }?.let { return it to Source.LOCAL }
        onlineFile(ctx, g).takeIf { it.exists() }?.let { return it to Source.ONLINE }
        return null
    }

    fun hasUserCover(ctx: Context, g: Game) = userFile(ctx, g).exists()

    /** "Set cover…": copies (and shrinks) the picked image. Call off the main thread. */
    fun setUserCover(ctx: Context, g: Game, uri: Uri): Boolean {
        val bmp = ctx.contentResolver.openInputStream(uri)?.use { decodeScaled(it.readBounded(32L * 1024 * 1024)) } ?: return false
        return writePng(bmp, userFile(ctx, g))
    }

    /** "Reset cover": forgets the player's own cover and looks for one again. */
    fun resetCover(ctx: Context, g: Game) {
        userFile(ctx, g).delete()
        localFile(ctx, g).delete()
        missFile(ctx, g).delete()
        update(ctx, listOf(g), force = true)
    }

    /** Called when a game is removed from the library. */
    fun forget(ctx: Context, g: Game) {
        userFile(ctx, g).delete()
        localFile(ctx, g).delete()
    }

    /** Settings → "Clear cover cache": downloaded and copied covers (the player's own stay). */
    fun clearCache(ctx: Context) {
        for (d in listOf("online", "local", "miss")) dir(ctx, d).deleteRecursively()
        notifyChanged()
    }

    fun cacheBytes(ctx: Context): Long =
        listOf("online", "local").sumOf { d -> dir(ctx, d).listFiles()?.sumOf { it.length() } ?: 0L }

    // ---------------- listeners ----------------

    fun addListener(l: () -> Unit) = synchronized(listeners) { listeners.add(l) }
    fun removeListener(l: () -> Unit) = synchronized(listeners) { listeners.remove(l) }
    private fun notifyChanged() {
        val ls = synchronized(listeners) { listeners.toList() }
        main.post { ls.forEach { it() } }
    }

    // ---------------- finding covers ----------------

    /** True when the phone is on Wi-Fi or another unmetered network. */
    fun onUnmetered(ctx: Context): Boolean = try {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm.activeNetwork != null && !cm.isActiveNetworkMetered
    } catch (e: Exception) {
        false
    }

    /**
     * Looks for covers for [games] in the background. Local images are always checked.
     * Downloads happen only if "Download cover art" is on, and (unless [force], i.e. the player
     * tapped Refresh covers) only on Wi-Fi or another unmetered network.
     */
    fun update(ctx: Context, games: List<Game>, force: Boolean = false) {
        val app = ctx.applicationContext
        val list = games.toList()
        synchronized(this) {
            if (running) {
                rerun = true; rerunForce = rerunForce || force
                pending = list
                return
            }
            running = true
        }
        io.execute {
            var todo = list
            var forced = force
            while (true) {
                try {
                    pass(app, todo, forced)
                } catch (_: Throwable) {
                }
                synchronized(this) {
                    if (rerun) {
                        rerun = false
                        forced = rerunForce; rerunForce = false
                        todo = pending ?: emptyList(); pending = null
                    } else {
                        running = false
                        return@execute
                    }
                }
            }
        }
    }

    @Volatile private var pending: List<Game>? = null

    private fun pass(ctx: Context, games: List<Game>, force: Boolean) {
        val prefs = Prefs(ctx)
        // Nothing is downloaded until the player has answered the one-time question
        // (or switched downloads on in Settings).
        val download = prefs.coverDownloads && prefs.coverPromptShown && (force || onUnmetered(ctx))
        val now = System.currentTimeMillis()
        for (g in games) {
            if (userFile(ctx, g).exists()) continue
            if (demoCover(ctx, g) != null) continue
            // 2. An image next to the game file (re-checked on Refresh).
            val local = localFile(ctx, g)
            if (force || !local.exists()) {
                val found = findLocalImage(ctx, g)
                if (found != null) {
                    if (writePng(found, local)) notifyChanged()
                    continue
                } else if (local.exists() && force) {
                    local.delete(); notifyChanged()
                }
            }
            if (local.exists()) continue
            // 3. Box art from libretro-thumbnails.
            if (!download) continue
            val online = onlineFile(ctx, g)
            if (online.exists()) continue // downloaded once; Refresh only retries the missing ones
            val miss = missFile(ctx, g)
            if (!force && miss.exists() && now - miss.lastModified() < MISS_RETRY_MS) continue
            val bmp = fetchBoxArt(ctx, g)
            if (bmp != null) {
                if (writePng(bmp, online)) { miss.delete(); notifyChanged() }
            } else if (!online.exists()) {
                try { miss.writeText(now.toString()) } catch (_: Exception) {}
            }
        }
    }

    // ---------- 2. local images ----------

    private val IMAGE_EXTS = listOf("png", "jpg", "jpeg", "webp")

    /** Games found by scanning a game folder can see their neighbors; picked single files can't. */
    private fun findLocalImage(ctx: Context, g: Game): Bitmap? {
        val raw = g.romUri ?: return null
        val uri = Uri.parse(raw)
        if (!raw.contains("/tree/")) return null
        return try {
            val docId = DocumentsContract.getDocumentId(uri)
            val treeId = DocumentsContract.getTreeDocumentId(uri)
            val tree = DocumentsContract.buildTreeDocumentUri(uri.authority ?: return null, treeId)
            // "primary:ROMs/Game.nds" -> parent "primary:ROMs"; "primary:Game.nds" -> "primary:"
            val parent = if (docId.contains('/')) docId.substringBeforeLast('/') else docId.substringBefore(':', "") + ":"
            val base = docId.substringAfterLast('/').substringAfterLast(':').substringBeforeLast('.')
            if (parent.isEmpty() || base.isEmpty()) return null
            val sep = if (parent.endsWith(":")) "" else "/"
            for (folder in listOf(parent + sep, "$parent${sep}covers/")) {
                for (ext in IMAGE_EXTS) {
                    val candidate = DocumentsContract.buildDocumentUriUsingTree(tree, "$folder$base.$ext")
                    val bmp = try {
                        ctx.contentResolver.openInputStream(candidate)?.use { decodeScaled(it.readBounded(32L * 1024 * 1024)) }
                    } catch (_: Exception) {
                        null
                    }
                    if (bmp != null) return bmp
                }
            }
            null
        } catch (e: Exception) {
            null
        }
    }

    // ---------- 3. online box art ----------

    private class Entry(val serial: String, val crc: String, val name: String)

    @Volatile private var db: List<Entry>? = null

    private fun names(ctx: Context): List<Entry> {
        db?.let { return it }
        val list = ArrayList<Entry>(8000)
        try {
            ctx.assets.open(NAMES_ASSET).bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    val p = line.split('\t')
                    if (p.size == 3) list.add(Entry(p[0], p[1], p[2]))
                }
            }
        } catch (_: Exception) {
        }
        db = list
        return list
    }

    /** "Game Name (USA) (En,Fr) (Rev 1)" -> "game name" for loose matching. */
    fun looseTitle(s: String): String = s
        .replace(Regex("""\s*[\(\[][^\)\]]*[\)\]]"""), "")
        .lowercase(Locale.US)
        .replace("&", "and")
        .replace(Regex("""[^a-z0-9]+"""), " ")
        .replace(Regex("""^(the )"""), "")
        .trim()

    private fun regionRank(name: String): Int = when {
        name.contains("(USA") -> 0
        name.contains("(World") -> 1
        name.contains("(Europe") -> 2
        name.contains("(Japan") -> 4
        else -> 3
    } + (if (name.contains("(Proto") || name.contains("(Beta") || name.contains("(Demo")) 10 else 0)

    /** The No-Intro names to try for [g], best first (at most four). */
    private fun candidateNames(ctx: Context, g: Game): List<String> {
        val all = names(ctx)
        if (all.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>()
        // Serial code from the game's own header (e.g. "ADME"): exact edition and region.
        val bySerial = if (g.gameCode.length == 4) all.filter { it.serial.equals(g.gameCode, true) } else emptyList()
        val distinct = bySerial.map { it.name }.distinct()
        when {
            distinct.size == 1 -> out.add(distinct[0])
            else -> {
                // Several editions share the code (or none has it): the file's checksum decides.
                val crc = romCrc(ctx, g)
                if (crc != null) all.filter { it.crc == crc }.forEach { out.add(it.name) }
                distinct.sortedBy { regionRank(it) }.forEach { out.add(it) }
            }
        }
        // The same game under another region name, in case the box art only exists for that one.
        val titles = (out.map { looseTitle(it) } + listOfNotNull(
            looseTitle(g.baseName ?: g.name).takeIf { out.isEmpty() }
        )).filter { it.isNotEmpty() }.distinct()
        for (t in titles) {
            all.asSequence().filter { looseTitle(it.name) == t }.map { it.name }.distinct()
                .sortedBy { regionRank(it) }.forEach { out.add(it) }
        }
        return out.take(4)
    }

    /** CRC32 of the whole game file, to tell editions apart. Patched games use the original. */
    private fun romCrc(ctx: Context, g: Game): String? {
        try {
            val fd = GameLibrary.get(ctx).openRomFd(g) ?: return null
            android.os.ParcelFileDescriptor.AutoCloseInputStream(android.os.ParcelFileDescriptor.adoptFd(fd)).use { input ->
                val c = CRC32()
                val buf = ByteArray(1 shl 16)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    c.update(buf, 0, n)
                    total += n
                    if (total > (1L shl 30)) return null
                }
                return String.format(Locale.US, "%08X", c.value)
            }
        } catch (e: Exception) {
            return null
        }
    }

    /** libretro-thumbnails replaces these characters in file names with "_". */
    private fun thumbFileName(name: String) = name.replace(Regex("""[&*/:`<>?\\|"]"""), "_")

    private fun fetchBoxArt(ctx: Context, g: Game): Bitmap? {
        for (name in candidateNames(ctx, g)) {
            val path = URLEncoder.encode(thumbFileName(name), "UTF-8").replace("+", "%20")
            val bmp = httpsImage("$THUMBS_BASE$path.png")
            if (bmp != null) return bmp
        }
        return null
    }

    private fun httpsImage(url: String): Bitmap? {
        if (!url.startsWith(THUMBS_BASE)) return null // nowhere else, ever
        var conn: HttpsURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpsURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 20_000
                instanceFollowRedirects = false
                useCaches = false
                // A plain agent, so the request doesn't carry the phone model or Android version.
                setRequestProperty("User-Agent", "DSDen")
                setRequestProperty("Accept", "image/png")
            }
            if (conn.responseCode != 200) return null
            conn.inputStream.use { decodeScaled(it.readBounded(MAX_DOWNLOAD)) }
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    // ---------------- images ----------------

    private fun InputStream.readBounded(max: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(1 shl 15)
        while (true) {
            val n = read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > max) throw java.io.IOException("too big")
        }
        return out.toByteArray()
    }

    private fun decodeScaled(bytes: ByteArray): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        var sample = 1
        while (o.outWidth / (sample * 2) >= MAX_SIDE && o.outHeight / (sample * 2) >= MAX_SIDE) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        val scale = MAX_SIDE.toFloat() / maxOf(bmp.width, bmp.height)
        return if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1),
            (bmp.height * scale).toInt().coerceAtLeast(1), true) else bmp
    }

    private fun writePng(bmp: Bitmap, f: File): Boolean = try {
        val tmp = File(f.parentFile, f.name + ".tmp")
        FileOutputStream(tmp).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        tmp.renameTo(f) || run { tmp.copyTo(f, overwrite = true); tmp.delete(); true }
    } catch (e: Exception) {
        false
    }

    // ---------------- drawn tile ----------------

    /**
     * Shown when there's no cover: the game's title on a warm Den-colored tile, with the game's
     * own built-in DS icon (if it has one) above it, pixel-sharp.
     */
    class Placeholder(private val title: String, private val label: String, private val icon: Bitmap?, private val density: Float) : Drawable() {
        private val palette = intArrayOf(Ui.ACCENT, Ui.PATCH, Color.parseColor("#C98BDB"), Color.parseColor("#E0B04A"), Color.parseColor("#6FA8DC"))
        private val tint = palette[abs(title.hashCode()) % palette.size]
        private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
        private val iconPaint = Paint().apply { isFilterBitmap = false }
        private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.argb(60, 255, 255, 255) }
        private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Ui.TEXT; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(170, 255, 243, 224); typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD); letterSpacing = 0.12f
        }

        private fun mix(a: Int, b: Int, t: Float) = Color.rgb(
            (Color.red(a) * (1 - t) + Color.red(b) * t).toInt(),
            (Color.green(a) * (1 - t) + Color.green(b) * t).toInt(),
            (Color.blue(a) * (1 - t) + Color.blue(b) * t).toInt()
        )

        override fun draw(canvas: Canvas) {
            val r = bounds
            val w = r.width().toFloat(); val h = r.height().toFloat()
            if (w <= 0 || h <= 0) return
            bg.shader = LinearGradient(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(),
                mix(Ui.SURFACE_2, tint, 0.55f), mix(Ui.BG, tint, 0.18f), Shader.TileMode.CLAMP)
            canvas.drawRect(RectF(r), bg)
            val small = min(w, h) < 120 * density
            // A soft "shelf" stripe like the spine of a game case.
            bg.shader = null; bg.color = Color.argb(40, 0, 0, 0)
            canvas.drawRect(r.left.toFloat(), r.top.toFloat(), r.left + w * 0.06f, r.bottom.toFloat(), bg)
            border.strokeWidth = density
            canvas.drawRect(r.left + density / 2, r.top + density / 2, r.right - density / 2, r.bottom - density / 2, border)

            var textTop = r.top + h * 0.12f
            if (icon != null) {
                val side = (min(w, h) * if (small) 0.62f else 0.40f).toInt()
                val left = (r.left + (w - side) / 2).toInt()
                val top = (r.top + if (small) (h - side) / 2 else h * 0.12f).toInt()
                canvas.drawBitmap(icon, null, Rect(left, top, left + side, top + side), iconPaint)
                textTop = top + side + h * 0.06f
                if (small) return
            }
            if (small) {
                // Tiny list-row cover: initials only.
                textPaint.textSize = h * 0.34f
                val initials = title.split(" ").filter { it.isNotEmpty() }.take(2).joinToString("") { it.first().uppercase() }
                val tw = textPaint.measureText(initials)
                canvas.drawText(initials, r.left + (w - tw) / 2, r.top + h / 2 - (textPaint.ascent() + textPaint.descent()) / 2, textPaint)
                return
            }
            textPaint.textSize = (w * 0.105f).coerceIn(11 * density, 22 * density)
            val pad = (w * 0.12f).toInt()
            val availH = r.bottom - textTop - h * 0.16f
            val maxLines = (availH / (textPaint.textSize * 1.25f)).toInt().coerceIn(1, 4)
            val layout = StaticLayout.Builder.obtain(title, 0, title.length, textPaint, (w - pad * 2).toInt().coerceAtLeast(1))
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setMaxLines(maxLines)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build()
            canvas.save()
            val blockTop = if (icon != null) textTop else r.top + (h - layout.height) / 2f - h * 0.04f
            canvas.translate(r.left + pad.toFloat(), blockTop)
            layout.draw(canvas)
            canvas.restore()
            labelPaint.textSize = (w * 0.07f).coerceIn(9 * density, 13 * density)
            val lw = labelPaint.measureText(label)
            canvas.drawText(label, r.left + (w - lw) / 2, r.bottom - h * 0.07f, labelPaint)
        }

        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.OPAQUE
    }
}
