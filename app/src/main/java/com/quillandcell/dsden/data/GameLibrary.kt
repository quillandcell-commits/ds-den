package com.quillandcell.dsden.data

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream

data class Game(
    val id: String,
    var name: String,
    /** Where the game file is: a content:// URI the user gave access to (played in place)... */
    val romUri: String?,
    /** ...or a file name inside roms/ (games that came out of an archive). */
    val romFile: String?,
    /** File name inside patches/, or null for an unpatched game. */
    val patchFile: String?,
    /** For patched entries: display name of the original game. */
    val baseName: String?,
    /** "DS" (or "DSi" for DSi-enhanced games). */
    val platform: String,
    val fingerprint: String,
    val gameCode: String,
    val addedAt: Long,
    var lastPlayed: Long = 0,
    var playSeconds: Long = 0,
    /** For patched entries: CRC32 of the patch file, used to reconnect it after a phone move. */
    val patchCrc: Long = 0
) {
    val isPatched get() = patchFile != null

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("name", name)
        put("romUri", romUri ?: JSONObject.NULL)
        put("romFile", romFile ?: JSONObject.NULL)
        put("patchFile", patchFile ?: JSONObject.NULL)
        put("baseName", baseName ?: JSONObject.NULL)
        put("platform", platform); put("fp", fingerprint); put("code", gameCode); put("addedAt", addedAt)
        put("lastPlayed", lastPlayed); put("playSeconds", playSeconds)
        if (patchCrc != 0L) put("pcrc", patchCrc)
    }

    companion object {
        private fun JSONObject.str(key: String) = if (isNull(key)) null else optString(key, "").ifEmpty { null }

        fun fromJson(o: JSONObject) = Game(
            id = o.getString("id"),
            name = o.getString("name"),
            romUri = o.str("romUri"),
            romFile = o.str("romFile"),
            patchFile = o.str("patchFile"),
            baseName = o.str("baseName"),
            platform = o.optString("platform", "DS"),
            fingerprint = o.optString("fp", ""),
            gameCode = o.optString("code", ""),
            addedAt = o.optLong("addedAt", 0),
            lastPlayed = o.optLong("lastPlayed", 0),
            playSeconds = o.optLong("playSeconds", 0),
            patchCrc = o.optLong("pcrc", 0)
        )
    }
}

/** A free demo game bundled in assets/demos (original homebrew, made for DS Den, GPLv3). */
data class Demo(val file: String, val name: String, val blurb: String, val preview: String)

/** Result of importing files picked by the user. */
data class ImportResult(
    val added: Int,
    val duplicates: Int,
    val patchesSkipped: Int,
    val failed: Int,
    /** .rar archives, which DS Den can't open; the user has to extract them first. */
    val needsExtracting: Int = 0,
    /** DSi-only games, which need a real DSi system dump to run. */
    val dsiOnly: Int = 0,
    /** Files that couldn't be read or copied right now (storage full, a read error): tried again next time. */
    val retry: Int = 0
)

/**
 * Stores the game list as JSON, plus patches, battery saves, save states and icons in the app's
 * private storage. DS games are big (often 64-512 MB), so they're played straight from where
 * the user keeps them; only games that came inside an archive are copied in. Only touch this
 * from the main thread, except the import helpers, which are safe on a background thread as long
 * as you call save() afterwards on the main thread.
 */
class GameLibrary private constructor(private val context: Context) {
    private val root = context.filesDir
    val romsDir = File(root, "roms").apply { mkdirs() }
    val patchesDir = File(root, "patches").apply { mkdirs() }
    val savesDir = File(root, "saves").apply { mkdirs() }
    /** The save that was replaced by a save import (not in cloud backup, to stay under its size limit). */
    val saveBackupsDir = File(root, "save-backups").apply { mkdirs() }
    val statesDir = File(root, "states").apply { mkdirs() }
    val iconsDir = File(root, "icons").apply { mkdirs() }
    private val indexFile = File(root, "library.json")
    private val backupFile = File(root, "library.json.bak")
    /** True if the index couldn't be read: then we never overwrite it (no silent data loss). */
    @Volatile private var indexBroken = false

    val games = mutableListOf<Game>()

    init {
        readFromDisk()
    }

    /**
     * There's one library per app (see [get]) and only it writes the index, so what's in memory is always the
     * newest state: a screen reopening doesn't reload it. Only a library whose index couldn't be read tries again.
     */
    fun load() {
        if (indexBroken) readFromDisk()
    }

    /** Background imports change [games] while holding its lock; everything else does too. */
    private fun readFromDisk() {
        if (!indexFile.exists() && !backupFile.exists()) {
            synchronized(games) { games.clear() }
            return
        }
        val loaded = readIndex(indexFile) ?: readIndex(backupFile)?.also {
            // The main index was damaged; the previous good copy is used and becomes current.
            try { indexFile.copyTo(File(root, "library.corrupt.json"), overwrite = true) } catch (_: Exception) {}
            // Promoted under the same lock and gate as every index write, only if the main index is still
            // unreadable now, and only the exact backup bytes that were checked, through a temporary file.
            if (!com.quillandcell.dsden.LiteMigration.writesBlocked) synchronized(com.quillandcell.dsden.LiteMigration.LOCK) {
                if (!com.quillandcell.dsden.LiteMigration.writesBlocked && readIndex(indexFile) == null) try {
                    val bytes = backupFile.readText()
                    JSONArray(bytes) // must parse
                    writeIndexLocked(bytes, keepBackup = false)
                } catch (_: Exception) {}
            }
        }
        if (loaded == null) {
            // Neither copy can be read. Keep them untouched rather than replace them with nothing.
            try { indexFile.copyTo(File(root, "library.corrupt.json"), overwrite = true) } catch (_: Exception) {}
            indexBroken = true
            synchronized(games) { games.clear() }
            return
        }
        indexBroken = false
        synchronized(games) {
            games.clear()
            games.addAll(loaded)
        }
    }

    private fun readIndex(f: File): List<Game>? = try {
        if (!f.exists()) null else {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).map { Game.fromJson(arr.getJSONObject(it)) }
        }
    } catch (e: Exception) {
        null
    }

    @Synchronized
    /** Writes the index safely: temp file, keep the previous copy as a backup, then swap. */
    fun save(): Boolean {
        val arr = JSONArray()
        synchronized(games) {
            // If the index couldn't be read and the library is still empty, writing now would
            // replace the player's library with nothing. Once they add games, start fresh.
            if (indexBroken && games.isEmpty()) return false
            games.forEach { arr.put(it.toJson()) }
        }
        // While a move from DS Den Lite (or the undoing of an interrupted one) runs, nothing else may write the
        // index: DS Den restarts afterwards anyway. Checked before and inside the lock the move uses as its barrier.
        if (com.quillandcell.dsden.LiteMigration.writesBlocked) return false
        return synchronized(com.quillandcell.dsden.LiteMigration.LOCK) {
            if (com.quillandcell.dsden.LiteMigration.writesBlocked) return false
            // Storage full or unavailable: false, and the next save tries again (the games stay in memory, so a
            // retry writes them too). Callers that must know see it.
            writeIndexLocked(arr.toString(), keepBackup = true)
        }
    }

    /**
     * Writes [text] as the index (temp file, then rename). With [keepBackup], the current index becomes the
     * backup first, but only if it's readable, so a damaged index never replaces the last good backup.
     * Call only while holding LiteMigration.LOCK.
     */
    private fun writeIndexLocked(text: String, keepBackup: Boolean): Boolean = try {
        val tmp = File(root, "library.json.tmp")
        tmp.writeText(text)
        if (keepBackup && indexFile.exists() && readIndex(indexFile) != null) indexFile.copyTo(backupFile, overwrite = true)
        if (!tmp.renameTo(indexFile)) {
            indexFile.writeText(text)
            tmp.delete()
        }
        indexBroken = false
        true
    } catch (e: Exception) {
        false
    }

    /** A copy of the game list, taken under its lock: safe to read while a background job adds games. */
    fun snapshot(): List<Game> = synchronized(games) { games.toList() }

    /** Saves games just added or relinked (by a scan or adding files). True when they're in the saved index. */
    fun commitPending(): Boolean = save()

    /** True if the game's file can still be opened (it may have been moved, or this is a new phone). */
    fun canOpen(g: Game): Boolean {
        val fd = openRomFd(g) ?: return false
        try { ParcelFileDescriptor.adoptFd(fd).close() } catch (_: Exception) {}
        return true
    }

    fun find(id: String): Game? = synchronized(games) { games.firstOrNull { it.id == id } }

    // ---------- paths ----------

    fun patchPath(g: Game) = g.patchFile?.let { File(patchesDir, it) }
    fun savePath(g: Game) = File(savesDir, "${g.id}.sav")
    fun statePath(g: Game, slot: String) = File(statesDir, "${g.id}_$slot.ss")
    fun thumbPath(g: Game, slot: String) = File(statesDir, "${g.id}_$slot.png")
    fun iconPath(g: Game) = File(iconsDir, "${g.id}.png")

    /** Opens the game file for the emulator. The caller owns the returned descriptor. */
    fun openRomFd(g: Game): Int? = try {
        when {
            g.romFile != null -> {
                val f = File(romsDir, g.romFile)
                if (f.exists()) ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).detachFd() else null
            }
            g.romUri != null -> context.contentResolver.openFileDescriptor(Uri.parse(g.romUri), "r")?.detachFd()
            else -> null
        }
    } catch (e: Exception) {
        null
    }

    /** Best screenshot to show on the library tile (both screens, stacked). */
    fun tileThumb(g: Game): File? {
        val auto = thumbPath(g, AUTO_SLOT)
        if (auto.exists()) return auto
        return (1..STATE_SLOTS).map { thumbPath(g, it.toString()) }
            .filter { it.exists() }
            .maxByOrNull { it.lastModified() }
    }

    // ---------- free demo games ----------

    /** The demo's library entry, if it has been added. */
    fun demoGame(d: Demo): Game? = synchronized(games) { games.firstOrNull { it.romFile == "demo-${d.file}" } }
        ?.takeIf { File(romsDir, it.romFile!!).exists() }

    /** Copies a bundled demo into roms/ and adds it, or returns it if it's already there. Safe off the main thread. */
    @Synchronized
    fun addDemo(d: Demo): Game? {
        demoGame(d)?.let { return it }
        val dest = File(romsDir, "demo-${d.file}")
        // Listed but its file is missing (restored from a backup): just put the file back.
        synchronized(games) { games.firstOrNull { it.romFile == dest.name } }?.let { listed ->
            return try {
                context.assets.open("demos/${d.file}").use { input -> FileOutputStream(dest).use { input.copyTo(it) } }
                listed
            } catch (e: Exception) {
                null
            }
        }
        try {
            context.assets.open("demos/${d.file}").use { input -> FileOutputStream(dest).use { input.copyTo(it) } }
            val header = FileInputStream(dest).use { NdsHeader.read(it) }
            if (header == null) {
                dest.delete(); return null
            }
            synchronized(games) {
                // Already added by hand from a file? Use that copy.
                games.firstOrNull { !it.isPatched && it.fingerprint == header.fingerprint }?.let {
                    dest.delete(); return it
                }
            }
            if (register(header, d.file, romUri = null, romFile = dest.name) != AddOutcome.ADDED) {
                dest.delete(); return null
            }
        } catch (e: Exception) {
            dest.delete()
            return null
        }
        sortStable()
        save()
        return demoGame(d)
    }

    /** True for the bundled demo games. */
    fun isDemo(g: Game) = g.romFile?.startsWith("demo-") == true

    /** Demo entries still in the library whose file went missing (e.g. after restoring a
     *  backup on a new phone) get their file copied back. Removed demos stay removed. */
    @Synchronized
    fun repairDemos() {
        for (d in DEMOS) {
            val listed = synchronized(games) { games.any { it.romFile == "demo-${d.file}" } }
            if (listed && demoGame(d) == null) addDemo(d)
        }
    }

    /** Adds every demo that isn't in the library yet. Returns how many were added. */
    fun addDemos(): Int = DEMOS.count { demoGame(it) == null && addDemo(it) != null }

    fun missingDemos(): List<Demo> = DEMOS.filter { demoGame(it) == null }

    // ---------- importing games ----------

    /** RETRY: a file that couldn't be read or copied right now (storage full, a hiccup): try again next scan. */
    private enum class AddOutcome { ADDED, DUPLICATE, FAILED, DSI_ONLY, RETRY }

    /** [uris]: files the user picked (access already granted) or found in a game folder. */
    fun importUris(uris: List<Uri>): ImportResult {
        var added = 0; var dup = 0; var patches = 0; var failed = 0; var rar5 = 0; var dsi = 0; var retry = 0
        fun count(o: AddOutcome) {
            when (o) {
                AddOutcome.ADDED -> added++
                AddOutcome.DUPLICATE -> dup++
                AddOutcome.FAILED -> failed++
                AddOutcome.DSI_ONLY -> dsi++
                AddOutcome.RETRY -> retry++
            }
        }
        for (uri in uris) {
            val name = displayName(uri) ?: "game"
            val ext = extensionOf(name)
            try {
                when {
                    ext in ROM_EXTENSIONS -> count(addInPlace(uri, name))
                    ext == "zip" -> {
                        var foundAny = false
                        ZipInputStream(context.contentResolver.openInputStream(uri)!!).use { zip ->
                            while (true) {
                                val entry = zip.nextEntry ?: break
                                val entryName = entry.name.substringAfterLast('/')
                                if (!entry.isDirectory && extensionOf(entryName) in ROM_EXTENSIONS) {
                                    foundAny = true
                                    count(addExtracted(zip, entryName))
                                }
                            }
                        }
                        if (!foundAny) failed++
                    }
                    // RAR isn't supported in DS Den: the only RAR library's license (UnRAR) can't be
                    // combined with the GPL that melonDS uses. The player is asked to extract it.
                    ext == "rar" -> rar5++
                    ext == "7z" -> {
                        val r = importFrom7z(uri)
                        if (r.isEmpty()) failed++ else r.forEach { count(it) }
                    }
                    ext in PATCH_EXTENSIONS -> patches++
                    else -> failed++
                }
            } catch (e: Exception) {
                retry++ // couldn't read or unpack it right now
            }
        }
        if (added > 0) sortStable()
        return ImportResult(added, dup, patches, failed, rar5, dsi, retry)
    }

    /** A .nds file the user can already read: keep a reference to it rather than copying it. */
    private fun addInPlace(uri: Uri, fileName: String): AddOutcome {
        // No descriptor or a read error: the provider is unavailable right now, so try again later. Only a file
        // that was read and isn't a DS game is final.
        val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return AddOutcome.RETRY
        val header = try {
            ParcelFileDescriptor.AutoCloseInputStream(pfd).use { NdsHeader.read(it) }
        } catch (e: java.io.IOException) {
            return AddOutcome.RETRY
        } ?: return AddOutcome.FAILED
        return register(header, fileName, romUri = uri.toString(), romFile = null)
    }

    /** A game inside an archive has to be extracted into the app's storage to be played. */
    private fun addExtracted(input: InputStream, fileName: String): AddOutcome {
        val id = newId()
        val dest = File(romsDir, "$id.nds")
        var size = 0L
        try {
            FileOutputStream(dest).use { out ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    size += n
                    if (size > MAX_ROM_BYTES) throw IllegalStateException("too big")
                    out.write(buf, 0, n)
                }
            }
        } catch (e: Exception) {
            dest.delete()
            // Too big to be a DS game is final; anything else (storage full, a read error) is worth another try.
            return if (size > MAX_ROM_BYTES) AddOutcome.FAILED else AddOutcome.RETRY
        }
        val header = try {
            FileInputStream(dest).use { NdsHeader.read(it) }
        } catch (e: Exception) {
            dest.delete(); return AddOutcome.RETRY // couldn't read our own copy back: try again later
        }
        if (header == null) {
            dest.delete(); return AddOutcome.FAILED
        }
        val outcome = register(header, fileName, romUri = null, romFile = dest.name, id = id)
        if (outcome != AddOutcome.ADDED) dest.delete()
        return outcome
    }

    private fun register(h: NdsHeader, fileName: String, romUri: String?, romFile: String?, id: String = newId()): AddOutcome {
        if (h.dsiOnly) return AddOutcome.DSI_ONLY
        // The list's lock is never held while a game file is opened: a slow or offline document provider would
        // otherwise freeze every screen that reads the library. So: note the matches under the lock, check their
        // files without it, then apply a relink only if the entry still points where it did.
        val matches = synchronized(games) {
            if (games.none { !it.isPatched && it.fingerprint == h.fingerprint }) null
            else games.filter { it.fingerprint == h.fingerprint }
        }
        if (matches != null) {
            // Already in the library. If its file can no longer be opened (moved, or the library came back from a
            // backup on a new phone), point it, and its ROM hacks, at this file so saves and play time carry on.
            val broken = matches.filter { !canOpen(it) }
            if (broken.isEmpty()) return AddOutcome.DUPLICATE
            var relinked = false
            synchronized(games) {
                for (b in broken) {
                    val i = games.indexOfFirst { it.id == b.id }
                    if (i >= 0 && games[i].romUri == b.romUri && games[i].romFile == b.romFile) {
                        games[i] = games[i].copy(romUri = romUri, romFile = romFile)
                        relinked = true
                    }
                }
            }
            return if (relinked) AddOutcome.ADDED else AddOutcome.DUPLICATE
        }
        synchronized(games) {
            // Checked again: another job may have added the same game meanwhile.
            if (games.any { !it.isPatched && it.fingerprint == h.fingerprint }) return AddOutcome.DUPLICATE
            val game = Game(
                id = id,
                name = h.title?.takeIf { it.isNotBlank() } ?: cleanName(fileName),
                romUri = romUri,
                romFile = romFile,
                patchFile = null,
                baseName = null,
                platform = if (h.unitCode == 2) "DSi" else "DS",
                fingerprint = h.fingerprint,
                gameCode = h.gameCode,
                addedAt = System.currentTimeMillis()
            )
            h.icon?.let { saveIcon(it, iconPath(game)) }
            games.add(game)
        }
        return AddOutcome.ADDED
    }

    private fun saveIcon(icon: Bitmap, file: File) {
        try {
            FileOutputStream(file).use { icon.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } catch (_: Exception) {
        }
    }

    /**
     * 7z needs random access, so the archive is copied to a temporary file first (up to
     * [MAX_ARCHIVE] bytes, and only if there's room). Returns the outcome for each game found.
     */
    private fun importFrom7z(uri: Uri): List<AddOutcome> {
        val tmp = File.createTempFile("import", ".7z", context.cacheDir)
        try {
            context.contentResolver.openInputStream(uri)!!.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_ARCHIVE || context.cacheDir.usableSpace < 64L * 1024 * 1024) {
                            throw java.io.IOException("Archive too big to unpack here")
                        }
                        out.write(buf, 0, n)
                    }
                }
            }
            val outcomes = ArrayList<AddOutcome>()
            org.apache.commons.compress.archivers.sevenz.SevenZFile.builder().setFile(tmp).get().use { sz ->
                while (true) {
                    val entry = sz.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val entryName = entry.name.replace('\\', '/').substringAfterLast('/')
                    if (extensionOf(entryName) !in ROM_EXTENSIONS) continue
                    sz.getInputStream(entry).use { outcomes.add(addExtracted(it, entryName)) }
                }
            }
            return outcomes
        } finally {
            tmp.delete()
        }
    }

    /** Keeps read access to a picked file across restarts (needed to play it in place). */
    fun keepAccess(uri: Uri) {
        try {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {
        }
    }

    // ---------- game folder auto-scan ----------

    private val scannedFile = File(root, "scanned.txt")

    /** The library index couldn't be written (storage full or unavailable): nothing was marked as seen. */
    class LibrarySaveException : IllegalStateException("Couldn't save the library")

    /**
     * Walks the chosen game folder (and its subfolders) and adds any game files not seen
     * before. Each file is remembered by id + size + date, so it is only read once, and a game
     * the user removed from the library is not added back. Safe on a background thread.
     */
    /** One scan at a time, so two scans never read and write the seen list over each other. */
    fun scanFolder(treeUri: Uri): ImportResult = synchronized(scanLock) { scanFolderLocked(treeUri) }

    private fun scanFolderLocked(treeUri: Uri): ImportResult {
        // Access to a folder doesn't carry over to a new phone (the folder list does, via backup).
        // Say so, instead of quietly finding nothing, so the player knows to add it again.
        val held = context.contentResolver.persistedUriPermissions.any { it.uri == treeUri && it.isReadPermission }
        if (!held) throw SecurityException("No longer allowed to read $treeUri")
        val seen = HashSet<String>()
        if (scannedFile.exists()) seen.addAll(scannedFile.readLines())
        val found = ArrayList<Pair<String, Uri>>()
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        walk(treeUri, rootId, 0, seen, found)
        if (found.isEmpty()) {
            if (!save()) throw LibrarySaveException() // an earlier attempt's games still need saving
            return ImportResult(0, 0, 0, 0)
        }

        var added = 0; var dup = 0; var failed = 0; var rar5 = 0; var dsi = 0; var retry = 0
        val settled = ArrayList<String>()
        for ((key, uri) in found) {
            val r = importUris(listOf(uri))
            added += r.added; dup += r.duplicates; failed += r.failed; rar5 += r.needsExtracting; dsi += r.dsiOnly; retry += r.retry
            // A file that couldn't be read or copied right now stays unseen, so the next scan tries it again.
            if (r.retry == 0) settled += key
        }
        // The new games go into the index first. Only then are their files marked as seen, so a save that fails
        // or is interrupted leaves them to be found again by the next scan.
        if (!save()) throw LibrarySaveException()
        seen.addAll(settled)
        val tmpSeen = File(root, "scanned.txt.tmp")
        tmpSeen.writeText(seen.joinToString("\n"))
        if (!tmpSeen.renameTo(scannedFile)) { scannedFile.writeText(seen.joinToString("\n")); tmpSeen.delete() }
        return ImportResult(added, dup, 0, failed, rar5, dsi, retry)
    }

    private val scanLock = Any()

    private fun walk(treeUri: Uri, parentId: String, depth: Int, seen: Set<String>, out: MutableList<Pair<String, Uri>>) {
        if (depth > 6 || out.size > 2000) return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )
        val dirs = ArrayList<String>()
        try {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0) ?: continue
                    val name = c.getString(1) ?: ""
                    val mime = c.getString(2) ?: ""
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (!name.startsWith(".")) dirs.add(id)
                        continue
                    }
                    val ext = extensionOf(name)
                    if (ext !in ROM_EXTENSIONS && ext !in ARCHIVE_EXTENSIONS) continue
                    val key = "$id|${c.getLong(3)}|${c.getLong(4)}"
                    if (key in seen) continue
                    out.add(key to DocumentsContract.buildDocumentUriUsingTree(treeUri, id))
                }
            }
        } catch (e: Exception) {
            if (depth == 0) throw e // the folder itself can't be read: report it
            return                  // one unreadable subfolder: skip it, keep the rest
        }
        for (d in dirs) walk(treeUri, d, depth + 1, seen, out)
    }

    /** Forget which folder files were already added (used when the folder changes). */
    fun resetScanMemory() {
        synchronized(scanLock) { scannedFile.delete() }
    }

    /**
     * Removing a game folder: waits for a scan that's running to finish (call it off the main thread), then forgets
     * which files were seen and, with [alsoGames], removes the games that come from the folder, including any that
     * scan just added. Returns how many of the library's games come from the folder.
     */
    fun removeFolder(folder: String, alsoGames: Boolean): Int = synchronized(scanLock) {
        val prefix = "$folder/document/"
        scannedFile.delete()
        val inFolder = snapshot().filter { it.romUri?.startsWith(prefix) == true }
        if (alsoGames) inFolder.forEach { remove(it) }
        inFolder.size
    }

    // ---------- ROM-hack patches ----------

    /** Copies a patch file and creates a new library entry that plays [base] with it applied. */
    fun addPatchedGame(base: Game, uri: Uri): Game {
        val name = displayName(uri) ?: "patch.xdelta"
        val ext = extensionOf(name)
        require(ext in PATCH_EXTENSIONS) { "Choose an .xdelta, .bps, .ups or .ips patch file." }
        val header = ByteArray(5)
        context.contentResolver.openInputStream(uri)!!.use { it.read(header) }
        val magic = String(header, Charsets.ISO_8859_1)
        val valid = magic.startsWith("PATCH") || magic.startsWith("UPS1") || magic.startsWith("BPS1") ||
            (header[0] == 0xD6.toByte() && header[1] == 0xC3.toByte() && header[2] == 0xC4.toByte())
        require(valid) { "That file doesn't look like a valid patch." }
        val crc = java.util.zip.CRC32().also { c ->
            context.contentResolver.openInputStream(uri)!!.use { input ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    c.update(buf, 0, n)
                }
            }
        }.value

        // Same hack re-applied after its patch file went missing (e.g. restored from a backup on
        // a new phone): put the patch back into the existing entry so its save and play time return.
        // Matched by the patch file's contents first, so a hack the user renamed still reconnects;
        // falls back to the name for entries made before the CRC was stored.
        val orphan = synchronized(games) {
            val missing = games.filter {
                it.isPatched && it.fingerprint == base.fingerprint && patchPath(it)?.exists() != true
            }
            missing.firstOrNull { it.patchCrc != 0L && it.patchCrc == crc }
                ?: missing.firstOrNull { it.patchCrc == 0L && it.name == cleanName(name) }
        }
        if (orphan != null) {
            val restored = File(patchesDir, "${orphan.id}.$ext")
            context.contentResolver.openInputStream(uri)!!.use { input -> restored.outputStream().use { input.copyTo(it) } }
            val fixed = orphan.copy(patchFile = restored.name, romUri = base.romUri, romFile = base.romFile, patchCrc = crc)
            synchronized(games) {
                val i = games.indexOf(orphan)
                if (i >= 0) games[i] = fixed
            }
            save()
            return fixed
        }

        val id = newId()
        val dest = File(patchesDir, "$id.$ext")
        context.contentResolver.openInputStream(uri)!!.use { input ->
            dest.outputStream().use { input.copyTo(it) }
        }
        val game = Game(
            id = id,
            name = cleanName(name),
            romUri = base.romUri,
            romFile = base.romFile,
            patchFile = dest.name,
            baseName = base.baseName ?: base.name,
            platform = base.platform,
            fingerprint = base.fingerprint,
            gameCode = base.gameCode,
            addedAt = System.currentTimeMillis(),
            patchCrc = crc
        )
        iconPath(base).takeIf { it.exists() }?.copyTo(iconPath(game), overwrite = true)
        synchronized(games) { games.add(game) }
        save()
        return game
    }

    // ---------- battery saves ----------

    /**
     * Replaces the game's battery save with the chosen file (a .sav from melonDS, DraStic or
     * most other emulators, or a DeSmuME .dsv). Keeps a backup of the old one.
     */
    /** Replaces the game's save with [uri]'s contents. Slow; call off the main thread. */
    fun importSave(g: Game, uri: Uri) {
        val bytes = context.contentResolver.openInputStream(uri)!!.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                require(out.size() <= MAX_SAVE) { "That file is far too big to be a DS save." }
            }
            out.toByteArray()
        }
        require(bytes.isNotEmpty()) { "That file is empty." }
        val data = stripDesmumeFooter(bytes)
        val target = savePath(g)
        if (target.exists()) target.copyTo(File(saveBackupsDir, "${g.id}.sav"), overwrite = true)
        target.writeBytes(data)
        // The quick-resume state holds the old in-game memory; drop it so the game boots from the new save.
        statePath(g, AUTO_SLOT).delete()
        thumbPath(g, AUTO_SLOT).delete()
    }

    /** DeSmuME's .dsv adds a 122-byte footer ending in "|-DESMUME SAVE-|" after the save data. */
    private fun stripDesmumeFooter(b: ByteArray): ByteArray {
        val tag = "|-DESMUME SAVE-|".toByteArray(Charsets.ISO_8859_1)
        if (b.size <= 122 + tag.size) return b
        for (i in tag.indices) if (b[b.size - tag.size + i] != tag[i]) return b
        return b.copyOf(b.size - 122)
    }

    fun exportSave(g: Game, uri: Uri) {
        context.contentResolver.openOutputStream(uri, "w")!!.use { out ->
            savePath(g).inputStream().use { it.copyTo(out) }
        }
    }

    fun hasSave(g: Game) = savePath(g).let { it.exists() && it.length() > 0 }

    // ---------- removal ----------

    private fun sameRom(a: Game, b: Game) =
        (a.romFile != null && a.romFile == b.romFile) || (a.romUri != null && a.romUri == b.romUri)

    fun patchedChildren(g: Game) = synchronized(games) { games.filter { it.isPatched && it.id != g.id && sameRom(it, g) } }

    fun deleteStates(g: Game) {
        statesDir.listFiles()?.filter { it.name.startsWith("${g.id}_") }?.forEach { it.delete() }
    }

    /** Removes the entry and its saves. A copied-in game file is deleted only when nothing else uses it. */
    fun remove(g: Game) {
        synchronized(games) { games.remove(g) }
        CheatStore.deleteFor(context, g.id)
        com.quillandcell.dsden.Prefs(context).forgetGame(g.id)
        deleteStates(g)
        savePath(g).delete()
        File(saveBackupsDir, "${g.id}.sav").delete()
        File(savesDir, "${g.id}.sav.bak").delete() // older versions kept it here
        patchPath(g)?.delete()
        iconPath(g).delete()
        CoverArt.forget(context, g)
        if (g.romFile != null && synchronized(games) { games.none { sameRom(it, g) } }) File(romsDir, g.romFile).delete()
        save()
    }

    fun sortStable() {
        synchronized(games) { games.sortBy { it.addedAt } }
    }

    // ---------- helpers ----------

    fun displayName(uri: Uri): String? {
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return c.getString(idx)
                }
            }
        } catch (_: Exception) {
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    companion object {
        val DEMOS = listOf(
            Demo("berry-basket.nds", "Berry Basket", "Catch falling berries with the stylus", "berry-basket.png"),
            Demo("firefly-garden.nds", "Firefly Garden", "Plant glowing flowers under the stars", "firefly-garden.png"),
        )
        const val AUTO_SLOT = "auto"
        const val STATE_SLOTS = 20
        val ROM_EXTENSIONS = setOf("nds")
        val PATCH_EXTENSIONS = setOf("xdelta", "vcdiff", "delta", "bps", "ups", "ips")
        val ARCHIVE_EXTENSIONS = setOf("zip", "rar", "7z") // .rar is recognized only to explain it
        /** Biggest 7z we'll unpack (the largest DS game is 512 MB; leave room for compression). */
        const val MAX_ARCHIVE = 1_500_000_000L
        /** Biggest save file we'll import (real DS saves are at most a few MB). */
        const val MAX_SAVE = 16L * 1024 * 1024
        private const val MAX_ROM_BYTES = 512L * 1024 * 1024

        fun newId(): String = UUID.randomUUID().toString().replace("-", "").take(12)

        @Volatile private var shared: GameLibrary? = null

        /**
         * The app's one library. Every screen and background job works on the same game list, so none of them
         * can save an older copy over newer changes (a rotated screen, a scan that outlived its screen), and two
         * scans can't add the same game twice.
         */
        fun get(context: Context): GameLibrary =
            shared ?: synchronized(GameLibrary::class.java) { shared ?: GameLibrary(context.applicationContext).also { shared = it } }

        fun extensionOf(name: String) = name.substringAfterLast('.', "").lowercase(Locale.US)

        /** "Game (USA) (En,Fr).nds" -> "Game". */
        fun cleanName(fileName: String): String {
            var n = fileName.substringBeforeLast('.')
            n = n.replace(Regex("""\s*[\(\[][^\)\]]*[\)\]]"""), "")
            n = n.replace(Regex("""^\d{4}\s*-\s*"""), "") // "1234 - Game"
            n = n.replace('_', ' ').replace(Regex("""\s+"""), " ").trim()
            return n.ifEmpty { fileName }
        }
    }
}
