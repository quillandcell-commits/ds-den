package com.quillandcell.dsden

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.util.Log
import android.widget.Toast
import com.quillandcell.dsden.data.GameLibrary
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.OutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Moving from DS Den Lite to DS Den, with nothing to pick and nothing lost.
 *
 * Lite (only Lite declares the provider) hands DS Den one zip: its library, in-game saves, save
 * states, covers, icons, cheats, patches and its portable settings. Nothing else in Lite's storage
 * is included, and never a half-written temporary file. Only the genuine DS Den can read it (Android
 * reports the caller; [Edition.isFullInstalled] checks its signing certificate). Games Lite played
 * from single picked files are copied into the zip, because DS Den can't open files the user gave to
 * Lite; games from game folders stay where they are and DS Den asks for the folder once.
 *
 * DS Den checks that the provider really belongs to the genuine Lite, that the export finished, and
 * every entry; then it adds Lite's games and files next to its own without ever replacing one.
 * The library index and settings it does change are backed up completely first. Every step is
 * journaled, a "commit" line marks success, and an import that fails or is killed part-way is undone
 * before DS Den loads anything (see [recoverAtStartup]). While it runs, nothing else in DS Den can
 * write: games, the library and settings stay closed. Plain Android APIs only, so it stays GPL-clean.
 */
class MigrationProvider : ContentProvider() {

    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val ctx = context ?: throw SecurityException("No context")
        if (mode != "r" || uri.authority != LiteMigration.AUTHORITY || uri.path != "/" + LiteMigration.EXPORT_NAME) {
            throw SecurityException("Not available")
        }
        if (callingPackage != Edition.FULL_PACKAGE || !Edition.isFullInstalled(ctx)) {
            throw SecurityException("Only DS Den can read this")
        }
        // One export at a time: a second request waits for DS Den to ask again.
        if (!LiteMigration.exporting.compareAndSet(false, true)) throw SecurityException("Busy")
        val pipe = try { ParcelFileDescriptor.createReliablePipe() } catch (e: Exception) { LiteMigration.exporting.set(false); throw e }
        Thread {
            val out = pipe[1]
            try {
                val stream = FileOutputStream(out.fileDescriptor)
                LiteMigration.writeExport(ctx, stream)
                stream.flush()
                out.close() // a clean close: DS Den's checkError() passes only now
            } catch (e: Exception) {
                android.util.Log.w("DsDenLite", "Export failed", e)
                // The descriptor is still open here, so DS Den is told the export failed
                // instead of reading a cut-off file as if it were complete.
                runCatching { out.closeWithError(e.message ?: "Export failed") }
            } finally {
                LiteMigration.exporting.set(false)
            }
        }.start()
        return pipe[0]
    }

    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri) = "application/zip"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}

object LiteMigration {
    const val AUTHORITY = "com.quillandcell.dsden.lite.migrate"
    const val EXPORT_NAME = "dsden-lite-export.zip"
    private const val VERSION = 3
    private const val SETTINGS = "dsden_settings"
    private const val STATE = "lite_import" // DS Den's own record of the move (not part of the import)
    private const val PREFS_ENTRY = "prefs/settings.json"

    /** The parts of Lite's storage that move. Each holds files named after a game id, or a game's own files. */
    private val PROGRESS_DIRS = setOf("saves", "save-backups", "states")
    private val DIRS = listOf("roms", "patches", "saves", "save-backups", "states", "icons", "covers", "cheats")
    private val ID = Regex("^[0-9a-f]{12}$")
    private val SAFE_NAME = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,120}$")
    private const val MAX_ENTRIES = 100_000
    private const val SPACE_MARGIN = 256L * 1024 * 1024
    private const val MAX_SMALL = 1L * 1024 * 1024     // manifest and settings
    private const val MAX_INDEX = 32L * 1024 * 1024    // library.json
    private const val MAX_PLAY_SECONDS = 100L * 365 * 24 * 3600 // sanity cap on imported play time
    private const val MAX_ENTRY = 1L shl 30                 // any one file (a DS game is at most 512 MB)
    private const val MAX_TAIL = 64L * 1024 * 1024         // the zip's directory after the last entry
    private const val LEDGER = "lite-import-ledger.json"    // play time already brought over, per Lite game

    /** Lite: an export is being written (one at a time). */
    internal val exporting = AtomicBoolean(false)

    /** Settings that mean the same on any device. Anything else stays where it is. */
    private val PORTABLE_PREFS = setOf(
        "orientation", "screensPortrait", "screensLandscape", "swap", "smooth", "ffSpeedX", "skin", "opacity",
        "autoResume", "sound", "showMic", "haptics", "hidePad", "romFolders", "tab", "rewind", "rewindTap",
        "replaySecs", "layoutP", "layoutL", "sort", "libView", "coverDl", "coverAsked"
    )

    // ---------------- Lite side ----------------

    /** A finished file with a stable name: never a .tmp/.part file that's being written. */
    private fun stableName(dir: String, name: String): Boolean {
        if (!SAFE_NAME.matches(name) || name.endsWith(".tmp") || name.endsWith(".part")) return false
        if (dir == "roms" || dir == "patches") return true
        return name.length > 13 && ID.matches(name.take(12)) && (name[12] == '.' || name[12] == '_')
    }

    /** Writes the export to [out] and leaves it open: the caller closes it cleanly or with an error. */
    fun writeExport(ctx: Context, out: OutputStream) {
        val prefs = Prefs(ctx)
        val folders = prefs.romFolders.map { Uri.parse(it) }
        // One snapshot of Lite's library is both the index that's sent and the list of files carried with it.
        val games = GameLibrary.get(ctx).apply { load() }.snapshot()
        val carried = JSONArray()
        val skipped = JSONArray()
        var count = 0
        val keepOpen = object : FilterOutputStream(out) {
            override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
            override fun close() = flush()
        }
        val zip = ZipOutputStream(keepOpen.buffered())
        fun put(name: String, f: File) {
            zip.putNextEntry(ZipEntry(name)); f.inputStream().use { it.copyTo(zip) }; zip.closeEntry(); count++
        }
        zip.putNextEntry(ZipEntry("files/library.json"))
        zip.write(JSONArray().apply { games.forEach { put(it.toJson()) } }.toString().toByteArray())
        zip.closeEntry(); count++
        for (dir in DIRS) {
            File(ctx.filesDir, dir).listFiles()?.filter { it.isFile && stableName(dir, it.name) }?.forEach { put("files/$dir/${it.name}", it) }
        }
        // Settings as typed values, and only the portable ones.
        val all = ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).all
        val p = JSONObject()
        for ((k, v) in all) {
            if (k !in PORTABLE_PREFS) continue
            val t = when (v) { is Boolean -> "b"; is Int -> "i"; is Long -> "l"; is Float -> "f"; is String -> "s"; else -> null } ?: continue
            p.put(k, JSONObject().put("t", t).put("v", if (v is Float) v.toDouble() else v))
        }
        zip.putNextEntry(ZipEntry(PREFS_ENTRY)); zip.write(p.toString().toByteArray()); zip.closeEntry(); count++
        // Games picked one by one can't be reopened by DS Den, so their files come along.
        for (g in games) {
            val uri = g.romUri?.let { Uri.parse(it) } ?: continue
            if (g.isPatched || folders.any { underTree(uri, it) }) continue
            val ok = runCatching {
                ctx.contentResolver.openInputStream(uri)!!.use { input ->
                    zip.putNextEntry(ZipEntry("carried/${g.id}.nds")); input.copyTo(zip); zip.closeEntry(); count++
                }
            }.isSuccess
            if (ok) carried.put(g.id) else skipped.put(g.name)
        }
        // Written last, with the number of entries before it: DS Den refuses an export without it or with a different count.
        zip.putNextEntry(ZipEntry("manifest.json"))
        zip.write(JSONObject().put("version", VERSION).put("files", count).put("carried", carried).put("skipped", skipped).toString().toByteArray())
        zip.closeEntry()
        zip.finish()
        zip.flush()
    }

    private fun underTree(doc: Uri, tree: Uri): Boolean = try {
        doc.authority == tree.authority &&
            DocumentsContract.isTreeUri(doc) &&
            DocumentsContract.getTreeDocumentId(doc) == DocumentsContract.getTreeDocumentId(tree)
    } catch (_: Exception) {
        false
    }

    // ---------------- DS Den side ----------------

    private fun state(ctx: Context) = ctx.getSharedPreferences(STATE, Context.MODE_PRIVATE)
    private fun journalFile(ctx: Context) = File(ctx.filesDir, ".lite-import-journal")
    private fun backupDir(ctx: Context) = File(ctx.filesDir, ".lite-import-backup")

    /** Lite is on this device (genuine) and this is DS Den. */
    fun canOffer(ctx: Context) = !Edition.isLite && Edition.isLiteInstalled(ctx)

    /** True while an import runs: games, the library and settings stay closed so nothing else writes. */
    @Volatile var busy = false
        private set

    /** True while an interrupted import is being undone at startup (on a worker thread). */
    @Volatile var recovering = false
        private set

    /** Set when an interrupted import couldn't be undone: DS Den stays in recovery-only mode. */
    @Volatile private var recoveryFailed = false

    /** Nothing may write games, saves, the library or settings: an import or a recovery is running or unfinished. */
    val writesBlocked: Boolean get() = busy || recovering || recoveryFailed

    /** Every write of the library index happens inside this lock, and the import holds it from reading to committing. */
    val LOCK = Any()

    /** Guards [jobs], [games] and the start of an import, so one can never begin while the other runs. */
    private val gate = Any()
    private var jobs = 0
    private var games = 0

    /**
     * Runs a background job that may write games or the library (a folder scan, adding games), including the
     * library save at its end. It doesn't start while writes are blocked (null), and an import can't start while
     * any job runs.
     */
    fun <T> work(block: () -> T): T? {
        synchronized(gate) { if (writesBlocked) return null; jobs++ }
        try {
            return block()
        } finally {
            synchronized(gate) { jobs-- }
        }
    }

    /**
     * An executor whose jobs count from the moment they're queued (not when they start), so an import can't begin
     * between queueing and running and leave a screen waiting for a job that never runs.
     */
    class TrackedExecutor(private val inner: ExecutorService) : java.util.concurrent.Executor {
        override fun execute(command: Runnable) {
            if (!reserve()) return // only while a move or recovery runs; DS Den restarts or stays closed afterwards
            try {
                inner.execute { try { command.run() } finally { release() } }
            } catch (e: java.util.concurrent.RejectedExecutionException) {
                release()
            }
        }
        fun shutdown() = inner.shutdown()
    }

    private fun reserve(): Boolean = synchronized(gate) { if (writesBlocked) false else { jobs++; true } }
    private fun release() { synchronized(gate) { jobs-- } }

    /** A game screen opens (it writes saves while it lives). False while writes are blocked: the screen must close. */
    fun gameOpened(): Boolean = synchronized(gate) { if (writesBlocked) false else { games++; true } }

    /** Called only after the game's emulation thread has stopped writing. */
    fun gameClosed() { synchronized(gate) { games-- } }

    /** Starts an import only if no game is open and no library job runs; nothing new can start after this. */
    private fun tryBegin(): Boolean = synchronized(gate) {
        if (writesBlocked || jobs > 0 || games > 0) false else { busy = true; true }
    }

    // ---- a watchdog for reading from Lite: only while nothing in DS Den has been touched yet ----
    private val phaseLock = Any()
    @Volatile private var readingPhase = false
    @Volatile private var progressAt = 0L
    private fun tick() { progressAt = android.os.SystemClock.elapsedRealtime() }
    private const val STALL_MS = 90_000L

    /** Ends the read phase. After this the import only works on local files, and the watchdog never interrupts it. */
    private fun endReading() { synchronized(phaseLock) { readingPhase = false } }

    private fun startWatchdog(app: Context) {
        tick()
        Thread {
            while (busy) {
                Thread.sleep(5_000)
                synchronized(phaseLock) {
                    if (busy && readingPhase && android.os.SystemClock.elapsedRealtime() - progressAt > STALL_MS) {
                        // Lite (or a game folder) stopped answering while DS Den only read and staged files:
                        // nothing of DS Den's was changed, so restarting (which ends the stuck read) is safe.
                        state(app).edit().putBoolean("asked", true).putString("failMessage",
                            "DS Den Lite stopped responding, so nothing was brought over and nothing in DS Den was changed. " +
                                "Open DS Den Lite once, then try again from Settings.").commit()
                        restart(app)
                    }
                }
            }
        }.start()
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    private fun restart(app: Context) {
        val i = app.packageManager.getLaunchIntentForPackage(app.packageName)!!
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        runCatching { app.startActivity(i) }
        Runtime.getRuntime().exit(0)
    }

    /**
     * Called by [DsDenApp] before any screen loads the library: undoes an import that was killed
     * part-way, or finishes one that had committed. If undoing fails, everything is left as it is
     * (backups included) and DS Den says so instead of carrying on with half-restored data.
     */
    fun recoverAtStartup(ctx: Context) {
        if (Edition.isLite) return
        val app = ctx.applicationContext
        if (!journalFile(app).exists() && !setAsideMarker(app).exists()) {
            Thread { runCatching { File(app.cacheDir, "lite-import").deleteRecursively() } }.start()
            return
        }
        // Undone on a worker thread, never on the launch screen; until it finishes nothing can play or write.
        recovering = true
        Thread {
            val ok = runCatching {
                File(app.cacheDir, "lite-import").deleteRecursively()
                synchronized(LOCK) {} // a library save already under way finishes; later ones see the block and skip
                // A set-aside that was interrupted is finished, never replayed.
                if (setAsideMarker(app).exists()) setAside(app) else rollback(app)
            }.onFailure { Log.w("DsDenLite", "Recovery failed", it) }.isSuccess
            if (ok) {
                // Screens may already have read settings or the library while this ran: start fresh.
                state(app).edit().remove("recoveryFailures").commit()
                restart(app)
            } else {
                state(app).edit().putInt("recoveryFailures", state(app).getInt("recoveryFailures", 0) + 1).commit()
                recoveryFailed = true
                recovering = false
            }
        }.start()
    }

    /**
     * After repeated failures, the player can keep everything exactly as it is now: the unfinished move's
     * journal and backups are moved aside (kept, never replayed), so nothing can undo later play.
     */
    private fun setAsideMarker(app: Context) = File(app.filesDir, ".lite-import-set-aside")

    /**
     * The marker names the folder and is written before anything moves. While it exists, startup finishes the
     * set-aside instead of replaying the journal, so the journal and backups can't end up apart.
     */
    private fun setAside(app: Context) {
        val marker = setAsideMarker(app)
        val q = marker.takeIf { it.exists() }?.readText()?.trim()?.let { File(it) }
            ?.takeIf { it.parentFile?.canonicalPath == app.filesDir.canonicalPath && it.name.startsWith(".lite-import-set-aside-") }
            ?: File(app.filesDir, ".lite-import-set-aside-${System.currentTimeMillis()}").also { dir ->
                val tmpMarker = File(app.filesDir, ".lite-import-set-aside.tmp")
                FileOutputStream(tmpMarker).use { it.write(dir.path.toByteArray()); it.fd.sync() }
                if (!tmpMarker.renameTo(marker)) throw IllegalStateException("Couldn't set aside")
                syncDir(app.filesDir) // the marker is on disk before anything moves
            }
        if (!q.exists() && !q.mkdirs()) throw IllegalStateException("Couldn't set aside")
        val bd = backupDir(app)
        val movedBackup = File(q, "backup")
        if (bd.exists() && !bd.renameTo(movedBackup)) throw IllegalStateException("Couldn't set aside")
        // If this stops part-way, the marker makes the next start finish it (both renames are skipped once done).
        val jf = journalFile(app)
        if (jf.exists() && !jf.renameTo(File(q, "journal"))) throw IllegalStateException("Couldn't set aside")
        syncDir(q); syncDir(app.filesDir) // both moves are on disk before the marker goes
        if (!marker.delete()) throw IllegalStateException("Couldn't set aside")
        syncDir(app.filesDir)
    }

    /** For screens that write games, the library or settings: true (and the screen closes) while an import runs. */
    fun blockIfBusy(activity: Activity): Boolean {
        if (!writesBlocked) return false
        Toast.makeText(activity,
            if (busy) "One moment: DS Den is bringing over your games from DS Den Lite."
            else "One moment: DS Den is finishing an earlier move from DS Den Lite.", Toast.LENGTH_LONG).show()
        activity.finish()
        return true
    }

    /** The dialog currently up and the screen it belongs to, so a rotation can show it again. */
    private var dialogUp: AlertDialog? = null
    private var dialogOn: java.lang.ref.WeakReference<Activity>? = null

    private fun dialogStillUp(activity: Activity): Boolean {
        val owner = dialogOn?.get()
        return dialogUp?.isShowing == true && owner === activity && !owner.isDestroyed
    }

    private fun track(activity: Activity, d: AlertDialog): AlertDialog {
        dialogUp = d; dialogOn = java.lang.ref.WeakReference(activity); return d
    }

    /**
     * DS Den's home screen: shows the import while it runs, its result, or the offer, until the
     * user answers. Nothing is marked as seen until the user taps a button.
     */
    fun maybeOffer(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed || dialogStillUp(activity)) return
        if (busy || recovering) { showWaiting(activity); return }
        if (recoveryFailed) { showRecoveryFailed(activity); return }
        val st = state(activity)
        st.getString("doneMessage", null)?.let { msg ->
            showDone(activity, msg)
            return
        }
        st.getString("failMessage", null)?.let { msg ->
            showFailed(activity, msg)
            return
        }
        if (st.getBoolean("asked", false) || !canOffer(activity)) return
        offer(activity)
    }

    fun offer(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed || dialogStillUp(activity) || busy) return
        track(activity, AlertDialog.Builder(activity)
            .setTitle("Bring over DS Den Lite?")
            .setMessage("Thanks for getting DS Den! Bring your library, in-game saves, save states, covers and settings over from DS Den Lite. " +
                "Nothing already in DS Den is changed or removed. Games you added to Lite one file at a time are copied into DS Den, so they use extra space.")
            .setCancelable(false)
            .setPositiveButton("Bring them over") { _, _ -> import(activity) }
            .setNegativeButton("Not now") { _, _ ->
                state(activity).edit().putBoolean("asked", true).commit()
                Toast.makeText(activity, "You can do this later in Settings.", Toast.LENGTH_LONG).show()
            }
            .show())
    }

    private fun showWaiting(activity: Activity) {
        val d = track(activity, AlertDialog.Builder(activity)
            .setTitle(if (busy) "Bringing over your games…" else "Finishing an earlier move…")
            .setMessage("This takes a moment for big libraries. DS Den restarts by itself when it's done.")
            .setCancelable(false).show())
        // A recovery that fails doesn't restart: switch to its message as soon as it's known.
        fun check() {
            if (!d.isShowing || activity.isDestroyed) return
            if (busy || recovering) { main.postDelayed({ check() }, 500); return }
            d.dismiss(); maybeOffer(activity)
        }
        main.postDelayed({ check() }, 500)
    }

    /** Recovery-only mode: nothing can be played or changed until the unfinished move is undone or set aside. */
    private fun showRecoveryFailed(activity: Activity) {
        val app = activity.applicationContext
        val tries = state(app).getInt("recoveryFailures", 0)
        val b = AlertDialog.Builder(activity).setTitle("DS Den needs a restart")
            .setMessage("Moving your games from DS Den Lite was interrupted, and DS Den couldn't finish undoing it yet. " +
                "To keep your saves safe, games stay closed until it does. Close DS Den and open it again." +
                (if (tries >= 2) "\n\nIf this keeps happening, choose \u201cKeep things as they are\u201d: DS Den stops undoing the move and " +
                    "keeps your games and saves exactly as they are now. Or write to support@quillandcell.com." else ""))
            .setCancelable(false)
            .setPositiveButton("Close DS Den") { _, _ -> activity.finishAndRemoveTask(); Runtime.getRuntime().exit(0) }
        if (tries >= 2) b.setNeutralButton("Keep things as they are") { _, _ ->
            if (runCatching { setAside(app) }.isSuccess) {
                recoveryFailed = false
                state(app).edit().remove("recoveryFailures").commit()
                restart(app)
            } else {
                Toast.makeText(activity, "That didn't work either. Please write to support@quillandcell.com.", Toast.LENGTH_LONG).show()
                activity.finishAndRemoveTask(); Runtime.getRuntime().exit(0)
            }
        }
        track(activity, b.show())
    }

    private class Result(
        val newGames: Int, val sameGames: Int, val progress: Int, val kept: Int,
        val skipped: List<String>, val relink: List<String>
    )

    private fun import(activity: Activity, triesLeft: Int = 30) {
        if (busy || activity.isFinishing || activity.isDestroyed) return
        val app = activity.applicationContext
        if (!tryBegin()) {
            // A short job (adding the demo games, a quick scan) usually finishes in a moment: wait up to 3 seconds.
            if (triesLeft > 0) { main.postDelayed({ import(activity, triesLeft - 1) }, 100); return }
            // Never closes anything the player has open: they finish it first.
            track(activity, AlertDialog.Builder(activity).setTitle("One thing first")
                .setMessage("A game is still open, or your library is still checking your game folders. " +
                    "Exit the game (pause menu \u2192 Exit game) and let the library finish, then try again from Settings.")
                .setPositiveButton("OK", null).show())
            return
        }
        showWaiting(activity)
        startWatchdog(app)
        Thread {
            // No game is open and no library job runs, and none can start now. A library save that began just
            // before finishes first; every later one sees the block and skips (DS Den restarts afterwards).
            synchronized(LOCK) {}
            val result = runCatching { importNow(app) }
            val msg = result.fold(onSuccess = { r -> doneText(r) }, onFailure = {
                Log.w("DsDenLite", "Import from DS Den Lite failed", it)
                val restored = runCatching { rollback(app) }.isSuccess
                if (restored) "Nothing in DS Den was changed. Make sure DS Den Lite is updated and there's free space, then try again from Settings."
                else "Moving your games was interrupted. DS Den will finish undoing it the next time it opens; your own games and saves are kept. Then try again from Settings."
            })
            // Saved first, so the result shows on whichever screen opens next, whatever happened to this one.
            state(app).edit().putBoolean("asked", true)
                .putString(if (result.isSuccess) "doneMessage" else "failMessage", msg).commit()
            // Settings and the library are read once per process, so always start fresh: after a success
            // to load the new games, after a failure so nothing keeps a stale copy of what was put back.
            restart(app)
        }.start()
    }

    private fun doneText(r: Result) = buildString {
        fun n(c: Int, one: String, many: String) = if (c == 1) "1 $one" else "$c $many"
        val parts = mutableListOf<String>()
        if (r.newGames > 0) parts += n(r.newGames, "game", "games")
        if (r.progress > 0) parts += n(r.progress, "save or save state", "saves and save states")
        parts += "your settings"
        append("Brought over from DS Den Lite: ")
        append(if (parts.size == 1) parts[0] else parts.dropLast(1).joinToString(", ") + " and " + parts.last())
        append(".")
        if (r.sameGames > 0) append(" " + (if (r.sameGames == 1) "1 game was" else "${r.sameGames} games were") +
            (if (r.sameGames == 1) " already in DS Den, so its saves and play time were added to DS Den's copy." else " already in DS Den, so their saves and play time were added to DS Den's copies."))
        if (r.kept > 0) append(" Where DS Den already had a save in the same slot, it kept its own (" + n(r.kept, "file", "files") + ").")
        if (r.skipped.isNotEmpty()) append("\n\nCouldn't copy: ${r.skipped.joinToString(", ")}. Add them again from where you keep them.")
        if (r.relink.isNotEmpty()) append("\n\nPick the game file again for: ${r.relink.joinToString(", ")}. Long-press the game in your library.")
    }

    private fun showFailed(activity: Activity, message: String) {
        track(activity, AlertDialog.Builder(activity).setTitle("Couldn't bring them over")
            .setMessage(message)
            .setCancelable(false)
            .setPositiveButton("OK") { _, _ -> state(activity).edit().remove("failMessage").commit() }
            .show())
    }

    // ---- journal: what was added, what was replaced (after a complete backup), and "commit" at the end ----

    private fun journal(ctx: Context, line: String) {
        FileOutputStream(journalFile(ctx), true).use { out ->
            out.write("$line\n".toByteArray()); out.fd.sync()
        }
    }

    private fun syncFile(f: File) = FileOutputStream(f, true).use { it.fd.sync() }

    /**
     * Makes a rename in [dir] durable (survives a power loss). A failure stops the caller, except on storage
     * that doesn't support syncing a folder at all (EINVAL), where there's nothing more to do.
     */
    private fun syncDir(dir: File) {
        try {
            val fd = android.system.Os.open(dir.path, android.system.OsConstants.O_RDONLY, 0)
            try { android.system.Os.fsync(fd) } finally { android.system.Os.close(fd) }
        } catch (e: android.system.ErrnoException) {
            if (e.errno == android.system.OsConstants.EINVAL) { Log.w("DsDenLite", "Folder sync not supported: ${dir.name}"); return }
            Log.w("DsDenLite", "Folder sync failed: ${dir.name}", e)
            throw IllegalStateException("Couldn't sync ${dir.name}", e)
        }
    }

    /** Undo an unfinished import, or tidy up one that committed. Throws, and keeps the backups, if anything can't be put back. */
    private fun rollback(ctx: Context) {
        val jf = journalFile(ctx)
        if (!jf.exists()) return
        val all = jf.readLines()
        if (all.any { it == "commit" }) {
            // It finished: the new files are DS Den's now. Only the leftovers go.
            backupDir(ctx).deleteRecursively()
            if (!jf.delete()) throw IllegalStateException("Couldn't clear the journal")
            return
        }
        val roots = listOf(ctx.filesDir.canonicalPath + File.separator, ctx.dataDir.canonicalPath + File.separator)
        var ok = true
        val entries = all.filter { it.contains('\t') }.map { it.split('\t', limit = 2) }
        val addedPaths = entries.filter { it[0] == "added" }.map { it[1] }.toSet()
        for ((kind, path) in entries.reversed()) {
            val f = File(path)
            if (roots.none { f.canonicalPath.startsWith(it) }) continue
            when (kind) {
                "added" -> if (f.exists() && !f.delete()) ok = false
                // Our copy under its temporary name, not yet published.
                "temp" -> if (f.exists() && !f.delete()) ok = false
                // The destination was free when this was written, and nothing else writes during an import:
                // an empty file here without an "added" record is the placeholder this import created.
                "claim" -> if (path !in addedPaths && f.exists() && f.length() == 0L && !f.delete()) ok = false
                "replaced" -> {
                    // Journaled only after the backup was complete, so it's safe to put back.
                    val saved = File(backupDir(ctx), f.name)
                    if (saved.exists() && !saved.renameTo(f)) {
                        ok = runCatching {
                            val tmp = File(f.parentFile, f.name + ".lite-restore")
                            saved.copyTo(tmp, overwrite = true); syncFile(tmp)
                            check(tmp.renameTo(f))
                        }.isSuccess && ok
                    }
                }
            }
        }
        if (!ok) throw IllegalStateException("Rollback incomplete")
        backupDir(ctx).deleteRecursively()
        if (!jf.delete()) throw IllegalStateException("Couldn't clear the journal")
    }

    /**
     * Adds [src] as [dest] only if [dest] doesn't exist: creating the file is atomic and fails if DS Den
     * already has one, so nothing of DS Den's is ever replaced. The new file is DS Den's from that moment
     * and is journaled before its contents go in, so an interrupted copy is removed again.
     */
    private fun moveIn(ctx: Context, src: File, dest: File): Boolean {
        val dir = dest.parentFile ?: return false
        dir.mkdirs()
        if (dest.exists()) return false // DS Den's own file: never replaced
        // 1. The complete file goes in under this import's own temporary name first (recorded, so it's removed if we stop).
        val tmpFile = File(dir, ".lite-$txId-${dest.name}")
        journal(ctx, "temp\t${tmpFile.path}")
        val len = src.length()
        if (!src.renameTo(tmpFile)) {
            FileOutputStream(tmpFile).use { out -> src.inputStream().use { it.copyTo(out) }; out.fd.sync() }
            src.delete()
        } else syncFile(tmpFile)
        if (tmpFile.length() != len) throw IllegalStateException("Copy failed: ${dest.name}")
        // 2. Claim the name (recorded first), create it only if it's still free, record it as ours,
        //    then publish the finished file over our own empty placeholder in one rename.
        journal(ctx, "claim\t${dest.path}")
        if (!dest.createNewFile()) { tmpFile.delete(); return false }
        journal(ctx, "added\t${dest.path}")
        if (!tmpFile.renameTo(dest)) throw IllegalStateException("Couldn't publish ${dest.name}")
        return true
    }

    /** Names this import's temporary files, so they can't be confused with anyone else's. */
    private var txId = "0"


    /** Backs [target] up completely (copy, sync, then publish), and only then records that it will be replaced. */
    private fun backUp(ctx: Context, target: File) {
        val dir = backupDir(ctx).apply { mkdirs() }
        val part = File(dir, target.name + ".part")
        target.copyTo(part, overwrite = true); syncFile(part)
        if (part.length() != target.length() || !part.renameTo(File(dir, target.name))) throw IllegalStateException("Backup failed: ${target.name}")
        journal(ctx, "replaced\t${target.path}")
    }

    private fun replaceWith(ctx: Context, target: File, newContent: File) {
        if (target.exists()) backUp(ctx, target) else journal(ctx, "added\t${target.path}")
        syncFile(newContent)
        if (!newContent.renameTo(target)) {
            val part = File(target.parentFile, target.name + ".lite-part")
            newContent.copyTo(part, overwrite = true); syncFile(part)
            if (part.length() != newContent.length() || !part.renameTo(target)) throw IllegalStateException("Write failed: ${target.name}")
        }
    }

    private fun importNow(ctx: Context): Result {
        // 1. The provider must belong to the genuine Lite.
        val provider = ctx.packageManager.resolveContentProvider(AUTHORITY, 0)
        if (provider?.packageName != Edition.LITE_PACKAGE || !Edition.isLiteInstalled(ctx)) throw SecurityException("Not DS Den Lite")
        if (journalFile(ctx).exists()) rollback(ctx)
        txId = java.lang.Long.toHexString(System.nanoTime())
        synchronized(phaseLock) { readingPhase = true }
        tick()

        // 2. Unpack into a staging folder: only the expected entries, each within its own limit, never more than the free space,
        //    and only if Lite finished the export (the reliable pipe reports a failed export as an error).
        val uri = Uri.parse("content://$AUTHORITY/$EXPORT_NAME")
        val tmp = File(ctx.cacheDir, "lite-import").apply { deleteRecursively(); mkdirs() }
        val tmpRoot = tmp.canonicalPath + File.separator
        val budget = ctx.filesDir.usableSpace - SPACE_MARGIN
        try {
            var entries = 0
            var total = 0L
            val pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: throw IllegalStateException("No export")
            pfd.use {
                val raw = java.io.FileInputStream(pfd.fileDescriptor).buffered()
                ZipInputStream(raw).let { zip ->
                    var e = zip.nextEntry
                    while (e != null) {
                        if (++entries > MAX_ENTRIES) throw IllegalStateException("Too many files")
                        // Lite never writes folder entries; anything that isn't an expected file is refused.
                        if (e.isDirectory) throw SecurityException("Unexpected entry")
                        run {
                            if (!allowedEntry(e.name)) throw SecurityException("Unexpected entry")
                            val limit = when (e.name) {
                                "manifest.json", PREFS_ENTRY -> MAX_SMALL
                                "files/library.json" -> MAX_INDEX
                                else -> MAX_ENTRY
                            }
                            val dest = File(tmp, e.name).canonicalFile
                            if (!dest.path.startsWith(tmpRoot)) throw SecurityException("Bad entry")
                            if (dest.exists()) throw SecurityException("Duplicate entry")
                            dest.parentFile?.mkdirs()
                            var size = 0L
                            FileOutputStream(dest).use { out ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    val n = zip.read(buf)
                                    if (n < 0) break
                                    total += n; size += n; tick()
                                    if (size > limit) throw IllegalStateException("Entry too large")
                                    if (total > budget) throw IllegalStateException("Not enough space")
                                    out.write(buf, 0, n)
                                }
                            }
                        }
                        e = zip.nextEntry
                    }
                }
                // Read to the very end (the zip's directory follows the last entry), then ask the pipe
                // whether Lite closed it cleanly: it throws if Lite closed it with an error.
                val buf = ByteArray(64 * 1024)
                var tail = 0L
                while (true) {
                    val n = raw.read(buf)
                    if (n < 0) break
                    tail += n; tick()
                    if (tail > MAX_TAIL) throw IllegalStateException("Export too large")
                }
                pfd.checkError()
            }

            // 3. Validate.
            val manifest = JSONObject(File(tmp, "manifest.json").readText())
            if (manifest.optInt("version") != VERSION) throw IllegalStateException("Unknown export")
            if (manifest.optInt("files", -1) != entries - 1) throw IllegalStateException("Incomplete export")
            val staged = File(tmp, "files")
            val liteGames = JSONArray(File(staged, "library.json").takeIf { it.exists() }?.readText() ?: "[]")
            val liteIds = mutableSetOf<String>()
            for (i in 0 until liteGames.length()) {
                val o = liteGames.getJSONObject(i)
                val id = o.optString("id")
                if (!ID.matches(id)) throw SecurityException("Bad game id")
                for (k in listOf("romFile", "patchFile")) {
                    if (!o.isNull(k) && o.has(k) && !SAFE_NAME.matches(o.optString(k))) throw SecurityException("Bad file name")
                }
                liteIds += id
            }
            val carried = manifest.optJSONArray("carried") ?: JSONArray()
            val carriedIds = (0 until carried.length()).map { carried.getString(it) }
            if (carriedIds.any { !ID.matches(it) || it !in liteIds }) throw SecurityException("Bad carried id")
            val skipped = manifest.optJSONArray("skipped")?.let { a -> (0 until a.length()).map { a.optString(it).take(80) } } ?: emptyList()

            // 4. Match Lite's games with DS Den's: the same game (same dump and patch) keeps DS Den's entry.
            val libFile = File(ctx.filesDir, "library.json")
            val mine = if (libFile.exists()) JSONArray(libFile.readText()) else JSONArray()
            val myIds = mutableSetOf<String>()
            val myKeys = mutableMapOf<String, MutableList<JSONObject>>()
            for (i in 0 until mine.length()) {
                val o = mine.getJSONObject(i)
                myIds += o.optString("id")
                myKeys.getOrPut(gameKey(o)) { mutableListOf() } += o
            }
            // Play time already brought over from Lite (per Lite game), so moving again adds only what's new.
            val ledgerFile = File(ctx.filesDir, LEDGER)
            val hadLedger = ledgerFile.exists()
            val ledger = runCatching { JSONObject(ledgerFile.readText()) }.getOrDefault(JSONObject())
            val crcs = mutableMapOf<String, Long?>()
            val idMap = mutableMapOf<String, String>() // Lite id -> id in DS Den
            val added = JSONArray()
            var sameGames = 0
            for (i in 0 until liteGames.length()) {
                val o = liteGames.getJSONObject(i)
                val id = o.getString("id")
                val liteSecs = o.optLong("playSeconds", 0).coerceIn(0, MAX_PLAY_SECONDS)
                // The same game only if the game file's contents match too (a patched dump can share the header
                // and size). If that can't be confirmed, Lite's copy comes over as a game of its own instead.
                val existing = myKeys[gameKey(o)]?.firstOrNull { sameContent(ctx, it, o, staged, tmp, crcs) }
                when {
                    existing != null -> {
                        val myId = existing.optString("id")
                        idMap[id] = myId; sameGames++
                        // Time played in Lite counts too (only the part not brought over before), and the latest "last played".
                        // A game DS Den already has under Lite's own id came over before the ledger existed (1.2.4):
                        // its Lite time is already counted.
                        val before = if (!hadLedger && myId == id) liteSecs else ledger.optLong(id, 0).coerceIn(0, MAX_PLAY_SECONDS)
                        val delta = (liteSecs - before).coerceAtLeast(0)
                        existing.put("playSeconds", (existing.optLong("playSeconds", 0) + delta).coerceAtMost(MAX_PLAY_SECONDS))
                        existing.put("lastPlayed", maxOf(existing.optLong("lastPlayed", 0), o.optLong("lastPlayed", 0).coerceAtMost(System.currentTimeMillis())))
                        ledger.put(id, maxOf(before, liteSecs))
                    }
                    id in myIds -> continue // id clash with a different game: leave it out
                    else -> { idMap[id] = id; added.put(o); ledger.put(id, liteSecs) }
                }
            }

            // Everything above only read and staged. From here on DS Den's files change, so the watchdog stands down.
            endReading()

            // 5. Add files. Files named after a game follow its id in DS Den; DS Den's own files are never replaced.
            var kept = 0
            var progress = 0
            val romNames = mutableMapOf<String, String>()
            // Game files (roms/, patches/) come over only when a game that's being added uses them.
            val referenced = mutableSetOf<String>()
            for (j in 0 until added.length()) {
                val o = added.getJSONObject(j)
                if (!o.isNull("romFile") && o.has("romFile")) referenced += "roms/" + o.optString("romFile")
                if (!o.isNull("patchFile") && o.has("patchFile")) referenced += "patches/" + o.optString("patchFile")
            }
            for (dir in DIRS) {
                val src = File(staged, dir)
                val files = src.listFiles()?.filter { it.isFile } ?: continue
                for (f in files) {
                    val owner = f.name.take(12)
                    val mapped = idMap[owner]
                    val gameFile = dir == "roms" || dir == "patches"
                    val name = when {
                        gameFile -> if ("$dir/${f.name}" in referenced) f.name else continue
                        mapped != null && ID.matches(owner) -> mapped + f.name.substring(12)
                        else -> continue // belongs to a game that isn't coming over
                    }
                    val root = File(ctx.filesDir, dir)
                    var dest = File(root, name)
                    if (!dest.canonicalPath.startsWith(root.canonicalPath + File.separator)) throw SecurityException("Bad path")
                    if (gameFile && dest.exists()) {
                        // A different file with the same name: give Lite's a unique one.
                        dest = File(root, "lite-$name")
                        romNames["$dir/$name"] = dest.name
                    }
                    if (moveIn(ctx, f, dest)) {
                        if (dir in PROGRESS_DIRS && !f.name.endsWith(".png")) progress++
                    } else if (!gameFile && dir in PROGRESS_DIRS && !f.name.endsWith(".png")) kept++
                }
            }
            // Games carried as files now play from DS Den's own storage.
            val carriedFrom = mutableMapOf<String, String>() // the file Lite opened -> the copy in DS Den's roms/
            for (id in carriedIds) {
                val newId = idMap[id] ?: continue
                if (newId != id) continue // DS Den already has this game
                val src = File(tmp, "carried/$id.nds")
                if (!src.exists()) continue
                val dest = File(File(ctx.filesDir, "roms"), "$id.nds")
                if (!moveIn(ctx, src, dest)) continue
                for (j in 0 until added.length()) {
                    val o = added.getJSONObject(j)
                    if (o.optString("id") == id) {
                        if (!o.isNull("romUri")) carriedFrom[o.getString("romUri")] = dest.name
                        o.put("romUri", JSONObject.NULL); o.put("romFile", dest.name)
                    }
                }
            }
            for (j in 0 until added.length()) {
                val o = added.getJSONObject(j)
                for ((key, dir) in listOf("romFile" to "roms", "patchFile" to "patches")) {
                    if (o.isNull(key) || !o.has(key)) continue
                    romNames["$dir/${o.optString(key)}"]?.let { o.put(key, it) }
                }
            }
            // ROM hacks play on their base game's file. Point each one at the copy DS Den has now.
            val bases = mutableMapOf<String, JSONObject>() // fingerprint -> an unpatched game DS Den can open
            for ((list, ours) in listOf(mine to true, added to false)) for (i in 0 until list.length()) {
                val o = list.getJSONObject(i)
                val unpatched = o.isNull("patchFile") || !o.has("patchFile")
                // DS Den can open its own games' files, and Lite's only if they're in DS Den's storage or a game folder.
                val opens = ours || !o.isNull("romFile") || isTree(o.optString("romUri"))
                if (unpatched && opens) bases.putIfAbsent(o.optString("fp"), o)
            }
            val relink = mutableListOf<String>()
            for (j in 0 until added.length()) {
                val o = added.getJSONObject(j)
                if (o.isNull("patchFile") || !o.has("patchFile") || !o.isNull("romFile")) continue
                val from = if (o.isNull("romUri")) null else o.getString("romUri")
                when {
                    from != null && from in carriedFrom -> { o.put("romUri", JSONObject.NULL); o.put("romFile", carriedFrom[from]) }
                    from != null && isTree(from) -> Unit // in a game folder: DS Den asks for the folder once
                    else -> bases[o.optString("fp")]?.let { b ->
                        o.put("romUri", if (b.isNull("romUri")) JSONObject.NULL else b.getString("romUri"))
                        o.put("romFile", if (b.isNull("romFile")) JSONObject.NULL else b.getString("romFile"))
                    } ?: relink.add(o.optString("name").take(80))
                }
            }

            // 6. The library: DS Den's games, then Lite's new ones.
            for (j in 0 until added.length()) mine.put(added.getJSONObject(j))
            val newLib = File(tmp, "library.merged.json").apply { writeText(mine.toString()) }
            replaceWith(ctx, libFile, newLib)
            File(ctx.filesDir, "library.json.bak").takeIf { it.exists() }?.let { replaceWith(ctx, it, File(tmp, "bak").apply { writeText(mine.toString()) }) }
            replaceWith(ctx, ledgerFile, File(tmp, "ledger.json").apply { writeText(ledger.toString()) })

            // 7. Settings: DS Den keeps its own; Lite adds the portable ones DS Den hasn't set, and its game folders.
            File(tmp, PREFS_ENTRY).takeIf { it.exists() }?.let { mergeSettings(ctx, JSONObject(it.readText())) }

            // Done. "commit" goes in first, so nothing can undo a finished import, then the leftovers go.
            journal(ctx, "commit")
            backupDir(ctx).deleteRecursively()
            journalFile(ctx).delete()
            return Result(added.length(), sameGames, progress, kept, skipped, relink)
        } finally {
            tmp.deleteRecursively()
        }
    }

    /**
     * DS Den's [mine] and Lite's [lite] (same fingerprint and patch) play the very same game file: the same
     * file in a shared game folder, or files with the same contents. False when it can't be confirmed.
     */
    private fun sameContent(ctx: Context, mine: JSONObject, lite: JSONObject, staged: File, tmp: File, crcs: MutableMap<String, Long?>): Boolean {
        val mu = mine.optString("romUri").takeIf { !mine.isNull("romUri") && it.isNotEmpty() }
        val lu = lite.optString("romUri").takeIf { !lite.isNull("romUri") && it.isNotEmpty() }
        if (mu != null && mu == lu) return true
        val a = crcOf(crcs, "mine:" + mine.optString("id")) {
            if (!mine.isNull("romFile") && mine.has("romFile")) File(File(ctx.filesDir, "roms"), mine.optString("romFile")).inputStream()
            else mu?.let { ctx.contentResolver.openInputStream(Uri.parse(it)) }
        } ?: return false
        val b = crcOf(crcs, "lite:" + lite.optString("id")) {
            val carriedFile = File(tmp, "carried/${lite.optString("id")}.nds")
            when {
                !lite.isNull("romFile") && lite.has("romFile") -> File(File(staged, "roms"), lite.optString("romFile")).takeIf { it.isFile }?.inputStream()
                carriedFile.isFile -> carriedFile.inputStream()
                else -> lu?.let { ctx.contentResolver.openInputStream(Uri.parse(it)) }
            }
        } ?: return false
        return a == b
    }

    /** CRC-32 and length of a game file, or null if it can't be read. */
    private fun crcOf(cache: MutableMap<String, Long?>, key: String, open: () -> java.io.InputStream?): Long? =
        cache.getOrPut(key) {
            runCatching {
                open()?.use { input ->
                    val crc = CRC32()
                    val buf = ByteArray(256 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n; tick()
                        crc.update(buf, 0, n)
                    }
                    crc.value xor (total shl 32)
                }
            }.getOrNull()
        }

    private fun isTree(uri: String?): Boolean = uri != null && uri.isNotEmpty() && runCatching { DocumentsContract.isTreeUri(Uri.parse(uri)) }.getOrDefault(false)

    private fun allowedEntry(name: String): Boolean {
        if (name == "manifest.json" || name == "files/library.json" || name == PREFS_ENTRY) return true
        val parts = name.split('/')
        if (parts.size == 2 && parts[0] == "carried") return Regex("^[0-9a-f]{12}\\.nds$").matches(parts[1])
        return parts.size == 3 && parts[0] == "files" && parts[1] in DIRS && stableName(parts[1], parts[2])
    }

    /** Same game: same dump fingerprint and same patch (0 when unpatched). */
    private fun gameKey(o: JSONObject) = o.optString("fp") + "|" + o.optLong("pcrc", 0) + "|" + (!o.isNull("patchFile") && o.has("patchFile"))

    private fun mergeSettings(ctx: Context, lite: JSONObject) {
        val mineFile = File(File(ctx.dataDir, "shared_prefs"), "$SETTINGS.xml")
        // Backed up completely first, so a failure afterwards puts DS Den's settings back exactly.
        if (mineFile.exists()) backUp(ctx, mineFile) else journal(ctx, "added\t${mineFile.path}")
        val mine = ctx.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE)
        val have = mine.all
        val ed = mine.edit()
        for (k in lite.keys()) {
            if (k !in PORTABLE_PREFS) continue
            val e = lite.optJSONObject(k) ?: continue
            if (k == "romFolders") {
                val merged = ((have[k] as? String).orEmpty().lines() + e.optString("v").lines())
                    .map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                ed.putString(k, merged.joinToString("\n"))
                continue
            }
            if (k in have) continue
            when (e.optString("t")) {
                "b" -> ed.putBoolean(k, e.optBoolean("v"))
                "i" -> ed.putInt(k, e.optInt("v"))
                "l" -> ed.putLong(k, e.optLong("v"))
                "f" -> ed.putFloat(k, e.optDouble("v").toFloat())
                "s" -> ed.putString(k, e.optString("v"))
            }
        }
        if (!ed.commit()) throw IllegalStateException("Couldn't save settings")
    }

    private fun showDone(activity: Activity, message: String) {
        fun seen() { state(activity).edit().remove("doneMessage").commit() }
        val folders = Prefs(activity).romFolders
        val b = AlertDialog.Builder(activity).setTitle("Welcome to DS Den")
        if (folders.isEmpty()) {
            b.setMessage(message).setPositiveButton("Let's play") { _, _ -> seen() }
        } else {
            b.setMessage("$message\n\nOne last step: pick your game folder again, so DS Den is allowed to open the games in it.")
                .setPositiveButton("Pick game folder") { _, _ ->
                    seen()
                    activity.startActivity(Intent(activity, LibraryActivity::class.java)
                        .putExtra(LibraryActivity.EXTRA_ACTION, LibraryActivity.ACTION_SCAN))
                }
                .setNegativeButton("Later") { _, _ -> seen() }
        }
        b.setCancelable(false)
        track(activity, b.show())
    }
}
