package com.quillandcell.dsden.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import com.quillandcell.dsden.Ui
import org.json.JSONObject
import java.io.File

data class Recording(
    val uri: Uri,
    var title: String,
    val dateMs: Long,
    var durationMs: Long,
    val gameId: String?,
    val gameName: String?,
    val isReplay: Boolean,
    /** Plain file path on Android 8-9, where videos live in the app's own folder. */
    val path: String? = null
)

/**
 * The app's video library. Videos live in the gallery under Movies/DS Den (one copy,
 * shareable, visible in Photos); this class lists the ones this app made and remembers which
 * game each came from.
 */
class RecordingStore(private val context: Context) {
    private val indexFile = File(context.filesDir, "recordings.json")
    private val index: JSONObject = try {
        if (indexFile.exists()) JSONObject(indexFile.readText()) else JSONObject()
    } catch (e: Exception) {
        JSONObject()
    }

    private val folder get() = "Movies/${Ui.APP_NAME}"

    /** Copies a finished MP4 into the gallery and records which game it belongs to. */
    fun add(file: File, game: Game, isReplay: Boolean, dateLabel: String): Uri? {
        val title = "${game.name}${if (isReplay) " replay" else ""} $dateLabel"
        val safe = title.replace(Regex("[\\\\/:*?\"<>|]"), "")
        val uri: Uri = try {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, "$safe.mp4")
                    put(MediaStore.Video.Media.TITLE, title)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, folder)
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                val u = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
                try {
                    val out = context.contentResolver.openOutputStream(u) ?: throw java.io.IOException("no output")
                    out.use { o -> file.inputStream().use { it.copyTo(o) } }
                    values.clear()
                    values.put(MediaStore.Video.Media.IS_PENDING, 0)
                    context.contentResolver.update(u, values, null, null)
                } catch (e: Exception) {
                    // Don't leave a half-written, hidden entry in the gallery.
                    try { context.contentResolver.delete(u, null, null) } catch (_: Exception) {}
                    throw e
                }
                u
            } else {
                val dir = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: return null
                val dest = File(dir, "$safe.mp4")
                file.copyTo(dest, overwrite = true)
                Uri.fromFile(dest)
            }
        } catch (e: Exception) {
            return null
        }
        synchronized(LOCK) {
            index.put(uri.toString(), JSONObject()
                .put("gameId", game.id).put("gameName", game.name).put("replay", isReplay).put("title", title))
            save()
        }
        return uri
    }

    /** Call while holding LOCK. Written to a temp file first so a crash can't leave half a file. */
    private fun save() {
        try {
            val tmp = File(indexFile.path + ".tmp")
            tmp.writeText(index.toString())
            if (!tmp.renameTo(indexFile)) {
                indexFile.writeText(index.toString())
                tmp.delete()
            }
        } catch (_: Exception) {
        }
    }

    /** All of this app's videos, newest first. Safe on a background thread. */
    fun list(): List<Recording> {
        val out = ArrayList<Recording>()
        var listed = false // only prune the index when we actually got a list back
        if (Build.VERSION.SDK_INT >= 29) {
            val projection = arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.DATE_ADDED,
                MediaStore.Video.Media.DURATION
            )
            try {
                context.contentResolver.query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI, projection,
                    "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?", arrayOf("$folder%"),
                    "${MediaStore.Video.Media.DATE_ADDED} DESC"
                )?.use { c ->
                    while (c.moveToNext()) {
                        val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, c.getLong(0))
                        out.add(build(uri, c.getString(1) ?: "Recording", c.getLong(2) * 1000, c.getLong(3), null))
                    }
                    listed = true
                }
            } catch (_: Exception) {
            }
        } else {
            val dir = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)
            val files = dir?.listFiles { f -> f.name.endsWith(".mp4") }
            files?.sortedByDescending { it.lastModified() }?.forEach { f ->
                out.add(build(Uri.fromFile(f), f.name, f.lastModified(), 0, f.absolutePath))
            }
            listed = files != null
        }
        // Forget entries whose videos were deleted elsewhere (e.g. in the gallery). Skipped if
        // the gallery couldn't be read, so a hiccup doesn't wipe every title.
        if (listed) {
            val live = out.map { it.uri.toString() }.toSet()
            synchronized(LOCK) {
                val stale = index.keys().asSequence().filter { it !in live }.toList()
                if (stale.isNotEmpty()) {
                    stale.forEach { index.remove(it) }
                    save()
                }
            }
        }
        return out
    }

    private fun build(uri: Uri, fileName: String, date: Long, duration: Long, path: String?): Recording {
        val meta = synchronized(LOCK) { index.optJSONObject(uri.toString()) }
        return Recording(
            uri = uri,
            title = meta?.optString("title")?.ifEmpty { null } ?: fileName.removeSuffix(".mp4"),
            dateMs = date,
            durationMs = duration,
            gameId = meta?.optString("gameId")?.ifEmpty { null },
            gameName = meta?.optString("gameName")?.ifEmpty { null },
            isReplay = meta?.optBoolean("replay", false) ?: false,
            path = path
        )
    }

    /** Small preview image. Slow; call on a background thread. */
    fun thumbnail(r: Recording): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= 29) {
            context.contentResolver.loadThumbnail(r.uri, Size(480, 320), null)
        } else {
            @Suppress("DEPRECATION")
            r.path?.let { ThumbnailUtils.createVideoThumbnail(it, MediaStore.Images.Thumbnails.MINI_KIND) }
        }
    } catch (e: Exception) {
        null
    }

    /** Fills in the length when the gallery hasn't measured it yet. Background thread. */
    fun measure(r: Recording): Long {
        if (r.durationMs > 0) return r.durationMs
        return try {
            val mmr = MediaMetadataRetriever()
            try {
                if (r.path != null) mmr.setDataSource(r.path) else mmr.setDataSource(context, r.uri)
                mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } finally {
                try { mmr.release() } catch (_: Exception) {}
            }
        } catch (e: Exception) {
            0L
        }.also { r.durationMs = it }
    }

    fun rename(r: Recording, newTitle: String): Boolean {
        synchronized(LOCK) {
            val meta = index.optJSONObject(r.uri.toString()) ?: JSONObject().also { index.put(r.uri.toString(), it) }
            meta.put("title", newTitle)
            save()
        }
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                val safe = newTitle.replace(Regex("[\\\\/:*?\"<>|]"), "")
                val v = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, "$safe.mp4")
                    put(MediaStore.Video.Media.TITLE, newTitle)
                }
                context.contentResolver.update(r.uri, v, null, null)
            } catch (_: Exception) {
            }
        }
        r.title = newTitle
        return true
    }

    fun delete(r: Recording): Boolean {
        val ok = try {
            if (r.path != null) File(r.path).delete() else context.contentResolver.delete(r.uri, null, null) > 0
        } catch (e: Exception) {
            false
        }
        if (ok) synchronized(LOCK) {
            index.remove(r.uri.toString())
            save()
        }
        return ok
    }

    companion object {
        /** One lock for the index across every RecordingStore (the game screen and the
         *  Recordings screen can both use it at once). */
        private val LOCK = Any()

        fun formatDuration(ms: Long): String {
            val s = (ms + 500) / 1000
            return "%d:%02d".format(s / 60, s % 60)
        }
    }
}
