package com.quillandcell.dsden

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.quillandcell.dsden.Ui.dp
import com.quillandcell.dsden.data.Game
import com.quillandcell.dsden.ui.MenuItem
import com.quillandcell.dsden.ui.Menus
import com.quillandcell.dsden.data.GameLibrary
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

class LibraryActivity : Activity() {

    private lateinit var library: GameLibrary
    private lateinit var prefs: Prefs
    private lateinit var grid: GridView
    private lateinit var emptyView: View
    private lateinit var searchBox: EditText
    private lateinit var sortButton: TextView
    private val adapter = GameAdapter()
    private val io = Executors.newSingleThreadExecutor()
    private var visible: List<Game> = emptyList()
    private var pendingGameId: String? = null
    private lateinit var tabsScroll: HorizontalScrollView
    private lateinit var tabsRow: LinearLayout
    private lateinit var subtitleView: TextView
    private var scanning = false
    private var lastScanAt = 0L

    private val thumbCache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        library = GameLibrary(this)
        prefs = Prefs(this)
        pendingGameId = savedInstanceState?.getString("pendingGameId")
        window.statusBarColor = Ui.BG
        window.navigationBarColor = Ui.BG
        setContentView(buildUi())
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        // Only on first open: a rotation recreates this screen and mustn't open the picker again.
        if (savedInstanceState == null) {
            when (intent.getStringExtra(EXTRA_ACTION)) {
                ACTION_SCAN -> pickFolder()
                ACTION_PICK -> pickGames()
            }
            intent.removeExtra(EXTRA_ACTION)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("pendingGameId", pendingGameId)
    }

    override fun onResume() {
        super.onResume()
        // The Library is never the first screen. If Android restored it on its own
        // (for example after an update), send the user to Home instead.
        if (isTaskRoot) { goHome(); return }
        if (!scanning) library.load()
        refresh()
        scanRomFolders(force = false)
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdown()
    }

    // ---------------- UI ----------------

    private fun buildUi(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(Ui.BG) }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // Take focus ourselves so the search box (and keyboard) don't pop up on open.
            isFocusable = true
            isFocusableInTouchMode = true
            descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        }

        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(16), dp(12), dp(8))
        }
        header.addView(iconButton("‹") { goHome() }.apply {
            contentDescription = "Home"
            textSize = 30f
        })
        val titleBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleBox.addView(Ui.text(this, "My library", 24f, Ui.TEXT, bold = true).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        })
        subtitleView = Ui.text(this, "Your games and ROM hacks", 13f, Ui.TEXT_DIM).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }
        titleBox.addView(subtitleView)
        header.addView(titleBox, LinearLayout.LayoutParams(0, -2, 1f))
        sortButton = iconButton("⇅") { toggleSort() }
        header.addView(iconButton("🎬") { startActivity(Intent(this, RecordingsActivity::class.java)) }
            .apply { contentDescription = "Recordings" })
        header.addView(iconButton("📂") { showFolderDialog() }.apply { contentDescription = "Game folders" })
        header.addView(sortButton)
        header.addView(iconButton("⚙") { startActivity(Intent(this, SettingsActivity::class.java)) })
        column.addView(header)

        tabsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), 0, dp(16), 0)
        }
        tabsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(tabsRow)
        }
        column.addView(tabsScroll, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })

        searchBox = EditText(this).apply {
            hint = "Search your library"
            setHintTextColor(Ui.TEXT_DIM)
            setTextColor(Ui.TEXT)
            textSize = 15f
            isSingleLine = true
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { v, _, _ ->
                (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .hideSoftInputFromWindow(v.windowToken, 0)
                v.clearFocus(); true
            }
            background = Ui.rounded(Ui.SURFACE, dp(14).toFloat())
            setPadding(dp(16), dp(10), dp(16), dp(10))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) = refresh()
            })
        }
        column.addView(searchBox, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(16), dp(4), dp(16), dp(8))
        })

        val body = FrameLayout(this)
        grid = GridView(this).apply {
            numColumns = GridView.AUTO_FIT
            columnWidth = dp(158)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            horizontalSpacing = dp(12)
            verticalSpacing = dp(12)
            setPadding(dp(16), dp(4), dp(16), dp(96))
            clipToPadding = false
            selector = GradientDrawable().apply { setColor(Color.TRANSPARENT) }
            adapter = this@LibraryActivity.adapter
            setOnItemClickListener { _, _, pos, _ -> EmulatorActivity.start(this@LibraryActivity, visible[pos]) }
            setOnItemLongClickListener { _, _, pos, _ -> showGameMenu(visible[pos]); true }
        }
        body.addView(grid, FrameLayout.LayoutParams(-1, -1))
        emptyView = buildEmptyView()
        body.addView(emptyView, FrameLayout.LayoutParams(-1, -1))
        column.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(column, FrameLayout.LayoutParams(-1, -1))

        val fab = Ui.text(this, "+", 32f, Ui.ON_ACCENT, bold = true).apply {
            gravity = Gravity.CENTER
            Ui.ripple(this, Ui.ACCENT, dp(32).toFloat())
            elevation = dp(6).toFloat()
            contentDescription = "Add games"
            setOnClickListener { pickGames() }
        }
        root.addView(fab, FrameLayout.LayoutParams(dp(64), dp(64), Gravity.END or Gravity.BOTTOM).apply {
            setMargins(0, 0, dp(20), dp(24))
        })

        // Edge-to-edge: keep content clear of the status and navigation bars.
        root.setOnApplyWindowInsetsListener { v, insets ->
            val top: Int
            val bottom: Int
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                top = bars.top; bottom = bars.bottom
                v.setPadding(bars.left, 0, bars.right, 0)
            } else {
                @Suppress("DEPRECATION")
                top = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                bottom = insets.systemWindowInsetBottom
            }
            column.setPadding(0, top, 0, 0)
            (fab.layoutParams as FrameLayout.LayoutParams).bottomMargin = dp(24) + bottom
            fab.requestLayout()
            grid.setPadding(dp(16), dp(4), dp(16), dp(96) + bottom)
            insets
        }
        return root
    }

    private fun goHome() {
        if (isTaskRoot) startActivity(Intent(this, HomeActivity::class.java))
        finish()
    }

    private fun iconButton(symbol: String, onClick: () -> Unit) =
        Ui.text(this, symbol, 22f, Ui.TEXT).apply {
            gravity = Gravity.CENTER
            Ui.ripple(this, Color.TRANSPARENT, dp(22).toFloat())
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(44))
            setOnClickListener { onClick() }
        }

    private fun buildEmptyView(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(32), dp(24), dp(32), dp(120))
        addView(Ui.text(context, "🎮", 54f).apply { gravity = Gravity.CENTER })
        addView(Ui.text(context, "Add your first game", 22f, Ui.TEXT, bold = true).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(12), 0, dp(8))
        })
        addView(Ui.text(
            context,
            "Pick .nds files (or .zip and .7z archives) that you own. ${Ui.APP_NAME} doesn't include or download any commercial games. Games are played right where you keep them, so they don't use extra space.",
            15f, Ui.TEXT_DIM
        ).apply { gravity = Gravity.CENTER })
        addView(Ui.pillButton(context, "Scan a folder for games").apply { setOnClickListener { pickFolder() } },
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(20); gravity = Gravity.CENTER })
        addView(Ui.text(context, "Tip: make a folder like Download/ROMs and pick it. New games you put there show up automatically.", 13f, Ui.TEXT_DIM).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0)
        })
        addView(Ui.pillButton(context, "Or pick individual files", Ui.SURFACE_2).apply { setOnClickListener { pickGames() } },
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(14); gravity = Gravity.CENTER })
        addView(Ui.pillButton(context, "Try a free demo game", Ui.SURFACE_2).apply { setOnClickListener { addDemoGames() } },
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(10); gravity = Gravity.CENTER })
        addView(Ui.text(
            context,
            "Have a ROM hack (.xdelta / .bps / .ups / .ips)? Add the original game, then long-press it and choose “Apply ROM-hack patch”.",
            13f, Ui.TEXT_DIM
        ).apply { gravity = Gravity.CENTER; setPadding(0, dp(28), 0, 0) })
    }

    /** Adds the two small original games that ship with the app. */
    private fun addDemoGames() {
        io.execute {
            val n = library.addDemos()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                library.load()
                refresh()
                Toast.makeText(this, if (n > 0) "Added $n demo game${if (n == 1) "" else "s"}" else "The demo games are already in your library",
                    Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun inTab(g: Game, tab: String) = when (tab) {
        "Games" -> !g.isPatched
        "Hacks" -> g.isPatched
        else -> true
    }

    private fun rebuildTabs(all: List<Game>) {
        val tabs = listOf("All", "Games", "Hacks")
        val counts = tabs.associateWith { t -> all.count { inTab(it, t) } }
        var current = prefs.libraryTab
        if (current != "All" && (counts[current] ?: 0) == 0) {
            current = "All"
            prefs.libraryTab = current
        }
        tabsRow.removeAllViews()
        for (t in tabs) {
            val n = counts[t] ?: 0
            if (t != "All" && n == 0) continue
            val selected = t == current
            val chip = Ui.text(this, "$t  $n", 14f, if (selected) Ui.ON_ACCENT else Ui.TEXT_DIM, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(8), dp(16), dp(8))
                Ui.ripple(this, if (selected) (if (t == "Hacks") Ui.PATCH else Ui.ACCENT) else Ui.SURFACE, dp(18).toFloat())
                setOnClickListener {
                    prefs.libraryTab = t
                    refresh()
                    grid.setSelection(0)
                }
            }
            tabsRow.addView(chip, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        }
        // Tabs only help once there are ROM hacks next to the regular games.
        tabsScroll.visibility = if ((counts["Hacks"] ?: 0) > 0) View.VISIBLE else View.GONE
    }

    private fun refresh() {
        val q = searchBox.text.toString().trim().lowercase(Locale.getDefault())
        val all = synchronized(library.games) { library.games.toList() }
        rebuildTabs(all)
        val tab = prefs.libraryTab
        var list = all.filter { inTab(it, tab) }
        if (q.isNotEmpty()) {
            list = list.filter {
                it.name.lowercase(Locale.getDefault()).contains(q) ||
                    (it.baseName?.lowercase(Locale.getDefault())?.contains(q) ?: false)
            }
        }
        list = if (prefs.librarySort == 1) {
            list.sortedBy { it.name.lowercase(Locale.getDefault()) }
        } else {
            list.sortedWith(compareByDescending<Game> { maxOf(it.lastPlayed, it.addedAt) })
        }
        visible = list
        adapter.notifyDataSetChanged()
        val empty = all.isEmpty()
        emptyView.visibility = if (empty) View.VISIBLE else View.GONE
        grid.visibility = if (empty) View.GONE else View.VISIBLE
        searchBox.visibility = if (all.size >= 6) View.VISIBLE else View.GONE
        sortButton.contentDescription = if (prefs.librarySort == 1) "Sorted by name" else "Sorted by recently played"
    }

    private fun toggleSort() {
        prefs.librarySort = if (prefs.librarySort == 1) 0 else 1
        Toast.makeText(this, if (prefs.librarySort == 1) "Sorted A–Z" else "Sorted by recently played", Toast.LENGTH_SHORT).show()
        refresh()
    }

    // ---------------- game actions ----------------

    private fun showGameMenu(g: Game) {
        val hasSave = library.hasSave(g)
        val items = listOf(
            MenuItem("▶", "Play") { EmulatorActivity.start(this, g) },
            MenuItem("🧩", "Apply ROM-hack patch", ".xdelta, .bps, .ups or .ips", Ui.PATCH) { pendingGameId = g.id; pickFile(REQ_PATCH) },
            MenuItem("✎", "Rename", null, Ui.ACCENT_2) { rename(g) },
            MenuItem("🎬", "Recordings", "Videos and instant replays", Color.parseColor("#C98BDB")) {
                startActivity(Intent(this, RecordingsActivity::class.java).putExtra(RecordingsActivity.EXTRA_GAME_ID, g.id))
            },
            MenuItem("⬇", "Import save file", ".sav or .dsv from another emulator", Ui.ACCENT_2) { confirmImportSave(g) },
            MenuItem("⬆", "Export save file", if (hasSave) "Back up your in-game save" else "No in-game save yet", Ui.ACCENT_2) { exportSave(g) },
            MenuItem("🗂", "Delete save states", "Keeps your in-game save", danger = true) { confirmDeleteStates(g) },
            MenuItem("✕", "Remove from library", if (g.romUri != null) "Your game file stays where it is" else null, danger = true) { confirmRemove(g) },
        )
        Menus.list(this, g.name, if (g.isPatched) "ROM hack of ${g.baseName ?: "a game"}" else g.platform, items)
    }

    private fun rename(g: Game) {
        val input = EditText(this).apply {
            setText(g.name)
            setSelection(g.name.length)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        val box = FrameLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle("Rename")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    library.find(g.id)?.name = name
                    library.save()
                    refresh()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmImportSave(g: Game) {
        val msg = if (library.hasSave(g))
            "This replaces the game's current save (a backup copy is kept). Use a .sav from melonDS, DraStic or another emulator, or a DeSmuME .dsv."
        else
            "Bring progress over from another emulator. Pick its .sav (or DeSmuME .dsv) file for this game."
        AlertDialog.Builder(this)
            .setTitle("Import save file")
            .setMessage(msg)
            .setPositiveButton("Choose file") { _, _ -> pendingGameId = g.id; pickFile(REQ_SAVE_IMPORT) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun exportSave(g: Game) {
        if (!library.hasSave(g)) {
            Toast.makeText(this, "No in-game save yet. Save inside the game first.", Toast.LENGTH_LONG).show()
            return
        }
        pendingGameId = g.id
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_TITLE, "${g.name.replace(Regex("""[\\/:*?"<>|]"""), "")}.sav")
        }
        startActivityForResult(intent, REQ_SAVE_EXPORT)
    }

    private fun confirmDeleteStates(g: Game) {
        AlertDialog.Builder(this)
            .setTitle("Delete save states?")
            .setMessage("Removes all save-state slots and the quick-resume point for ${g.name}. In-game saves are kept.")
            .setPositiveButton("Delete") { _, _ ->
                library.deleteStates(g)
                thumbCache.evictAll()
                refresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmRemove(g: Game) {
        val children = if (g.isPatched) emptyList() else library.patchedChildren(g)
        val extra = if (children.isNotEmpty())
            "\n\nThis also removes ${children.size} patched version${if (children.size > 1) "s" else ""} that use it."
        else ""
        AlertDialog.Builder(this)
            .setTitle("Remove ${g.name}?")
            .setMessage("Removes the game and its saves from ${Ui.APP_NAME}. Your game file itself isn't deleted. Export your save first if you want to keep it.$extra")
            .setPositiveButton("Remove") { _, _ ->
                children.forEach { library.remove(it) }
                library.remove(g)
                refresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------------- ROM folders ----------------

    private fun pickFolder() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_FOLDER)
    }

    private fun folderLabel(raw: String): String = try {
        val id = android.provider.DocumentsContract.getTreeDocumentId(Uri.parse(raw))
        // "primary:Download/ROMs" -> "Download/ROMs"; SD cards show their volume id
        val volume = id.substringBefore(':')
        val path = id.substringAfter(':').ifEmpty { "(top level)" }
        if (volume == "primary") path else "SD card: $path"
    } catch (e: Exception) {
        "Selected folder"
    }

    private fun showFolderDialog() {
        val folders = prefs.romFolders
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        box.addView(Ui.text(
            this,
            "${Ui.APP_NAME} adds every game in these folders and the folders inside them, and checks them for new games each time you open the app.",
            14f, Ui.TEXT_DIM
        ))
        var dialog: AlertDialog? = null
        if (folders.isEmpty()) {
            box.addView(Ui.text(this, "No folders yet.", 15f, Ui.TEXT, bold = true).apply { setPadding(0, dp(16), 0, 0) })
        }
        for (f in folders) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(4), dp(10))
                background = Ui.rounded(Ui.SURFACE_2, dp(10).toFloat())
            }
            row.addView(Ui.text(this, "📁  " + folderLabel(f), 15f, Ui.TEXT), LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(Ui.text(this, "Remove", 14f, Ui.DANGER, bold = true).apply {
                setPadding(dp(12), dp(6), dp(12), dp(6))
                Ui.ripple(this, Color.TRANSPARENT, dp(12).toFloat())
                setOnClickListener {
                    dialog?.dismiss()
                    confirmRemoveFolder(f)
                }
            })
            box.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        }
        box.addView(Ui.text(
            this,
            "Tip: Android doesn't let apps scan all of Download or your whole phone. Make a folder like Download/ROMs and pick that.",
            13f, Ui.TEXT_DIM
        ).apply { setPadding(0, dp(16), 0, 0) })

        val b = AlertDialog.Builder(this)
            .setTitle("Game folders")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Add folder") { _, _ -> pickFolder() }
            .setNegativeButton("Close", null)
        if (folders.isNotEmpty()) b.setNeutralButton("Scan now") { _, _ -> scanRomFolders(force = true) }
        dialog = b.show()
    }

    /** Background scan of every game folder. Automatic scans run at most once a minute. */
    private fun scanRomFolders(force: Boolean) {
        val folders = prefs.romFolders
        if (folders.isEmpty() || scanning) return
        val now = System.currentTimeMillis()
        if (!force && now - lastScanAt < 60_000) return
        lastScanAt = now
        scanning = true
        subtitleView.text = "Checking your game folders…"
        io.execute {
            var added = 0; var rar5 = 0; var dsi = 0
            val unreadable = ArrayList<String>()
            for (f in folders) {
                try {
                    val r = library.scanFolder(Uri.parse(f))
                    added += r.added; rar5 += r.needsExtracting; dsi += r.dsiOnly
                } catch (e: Exception) {
                    unreadable.add(folderLabel(f))
                }
            }
            runOnUiThread {
                scanning = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                subtitleView.text = "Your games and ROM hacks"
                if (added > 0) library.save()
                refresh()
                if (unreadable.isNotEmpty()) {
                    Toast.makeText(this, "Couldn't read ${unreadable.joinToString()}. Remove it and add it again from the 📂 button.", Toast.LENGTH_LONG).show()
                }
                if (rar5 > 0) Toast.makeText(this, rar5Message(rar5), Toast.LENGTH_LONG).show()
                if (dsi > 0) Toast.makeText(this, dsiMessage(dsi), Toast.LENGTH_LONG).show()
                if (added > 0) {
                    Toast.makeText(this, "Added $added new game${if (added > 1) "s" else ""} from your folders", Toast.LENGTH_LONG).show()
                } else if (force && unreadable.isEmpty()) {
                    Toast.makeText(this, "No new games found", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun dsiMessage(n: Int) =
        "$n DSi-only game${if (n > 1) "s" else ""} skipped: those need a real DSi system to run."

    private fun rar5Message(n: Int) =
        "${Ui.APP_NAME} can't open .rar files ($n skipped). " +
            "Extract ${if (n > 1) "them" else "it"} with a file manager, or use .zip or .7z, then add the game file."

    // ---------------- file pickers ----------------

    private fun pickGames() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        startActivityForResult(intent, REQ_IMPORT)
    }

    private fun pickFile(request: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        startActivityForResult(intent, request)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        when (requestCode) {
            REQ_FOLDER -> {
                val uri = data.data ?: return
                try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Exception) {
                }
                if (uri.toString() in prefs.romFolders) {
                    Toast.makeText(this, "That folder is already in your list.", Toast.LENGTH_SHORT).show()
                } else {
                    prefs.romFolders = prefs.romFolders + uri.toString()
                }
                scanRomFolders(force = true)
            }
            REQ_IMPORT -> {
                val uris = mutableListOf<Uri>()
                data.clipData?.let { clip -> for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri) }
                if (uris.isEmpty()) data.data?.let { uris.add(it) }
                uris.forEach { library.keepAccess(it) } // games are played in place, so keep access
                if (uris.isNotEmpty()) importGames(uris)
            }
            REQ_PATCH -> {
                val base = pendingGameId?.let { library.find(it) } ?: return
                val uri = data.data ?: return
                // Copying files can take a moment, so it runs off the main thread.
                io.execute {
                    val result = runCatching { library.addPatchedGame(base, uri) }
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        result.onSuccess { g ->
                            refresh()
                            AlertDialog.Builder(this)
                                .setTitle("Patch added")
                                .setMessage("“${g.name}” is in your library as its own game with separate saves. The original stays untouched.")
                                .setPositiveButton("Play now") { _, _ -> EmulatorActivity.start(this, g) }
                                .setNegativeButton("Later", null)
                                .show()
                        }.onFailure { e ->
                            Toast.makeText(this, e.message ?: "Couldn't add that patch.", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            REQ_SAVE_IMPORT -> {
                val g = pendingGameId?.let { library.find(it) } ?: return
                val uri = data.data ?: return
                io.execute {
                    val result = runCatching { library.importSave(g, uri) }
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        if (result.isSuccess) {
                            thumbCache.evictAll()
                            refresh()
                            Toast.makeText(this, "Save imported. The game will start from it next time.", Toast.LENGTH_LONG).show()
                        } else {
                            val msg = result.exceptionOrNull()?.message?.takeIf { it.startsWith("That file") }
                            Toast.makeText(this, msg ?: "Couldn't import that save file.", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            REQ_SAVE_EXPORT -> {
                val g = pendingGameId?.let { library.find(it) } ?: return
                val uri = data.data ?: return
                io.execute {
                    val ok = runCatching { library.exportSave(g, uri) }.isSuccess
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        Toast.makeText(this, if (ok) "Save exported" else "Couldn't export the save.",
                            if (ok) Toast.LENGTH_SHORT else Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    /**
     * Games found by scanning a folder are opened through that folder's permission. Removing
     * the folder either keeps them (the permission stays, only scanning stops) or removes them
     * along with it (then the permission is given back).
     */
    private fun confirmRemoveFolder(folder: String) {
        val prefix = "$folder/document/"
        val inFolder = synchronized(library.games) { library.games.filter { it.romUri?.startsWith(prefix) == true } }
        fun drop(alsoGames: Boolean) {
            prefs.romFolders = prefs.romFolders - folder
            // Folder scans skip files they've seen before (so a game you removed doesn't keep
            // coming back). Removing the folder starts fresh: adding it again finds every game.
            library.resetScanMemory()
            if (alsoGames || inFolder.isEmpty()) {
                inFolder.forEach { library.remove(it) }
                try {
                    contentResolver.releasePersistableUriPermission(Uri.parse(folder), Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Exception) {
                }
            }
            thumbCache.evictAll()
            refresh()
            Toast.makeText(this,
                when {
                    inFolder.isEmpty() -> "Folder removed"
                    alsoGames -> "Folder and its ${inFolder.size} game${if (inFolder.size == 1) "" else "s"} removed"
                    else -> "Folder removed. Its games stay in your library and keep working."
                }, Toast.LENGTH_LONG).show()
            showFolderDialog()
        }
        if (inFolder.isEmpty()) { drop(false); return }
        AlertDialog.Builder(this)
            .setTitle("Remove this folder?")
            .setMessage("${inFolder.size} game${if (inFolder.size == 1) " in your library comes" else "s in your library come"} from it. " +
                "Keep them, or remove them too? (The files themselves are never touched.)")
            .setPositiveButton("Keep the games") { _, _ -> drop(false) }
            .setNegativeButton("Remove them too") { _, _ -> drop(true) }
            .setNeutralButton("Cancel") { _, _ -> showFolderDialog() }
            .show()
    }

    private fun importGames(uris: List<Uri>) {
        val progress = AlertDialog.Builder(this)
            .setTitle("Adding games…")
            .setView(ProgressBar(this).apply { isIndeterminate = true; setPadding(0, dp(16), 0, dp(16)) })
            .setCancelable(false)
            .show()
        scanning = true // keeps onResume from reloading the list mid-import
        io.execute {
            val result = library.importUris(uris)
            runOnUiThread {
                scanning = false
                library.save()
                if (!isFinishing && !isDestroyed && progress.isShowing) progress.dismiss()
                refresh()
                val parts = mutableListOf<String>()
                if (result.added > 0) parts.add("Added ${result.added} game${if (result.added > 1) "s" else ""}")
                if (result.duplicates > 0) parts.add("${result.duplicates} already in your library")
                if (result.failed > 0) parts.add("${result.failed} not a supported game file")
                if (result.patchesSkipped > 0) parts.add("patch files go on a game: long-press it → Apply ROM-hack patch")
                if (result.needsExtracting > 0) parts.add(rar5Message(result.needsExtracting))
                if (result.dsiOnly > 0) parts.add(dsiMessage(result.dsiOnly))
                Toast.makeText(this, parts.joinToString(". ").ifEmpty { "Nothing added" }, Toast.LENGTH_LONG).show()
            }
        }
    }

    // ---------------- grid adapter ----------------

    /** Save-state screenshots hold both screens stacked; tiles show the top one. */
    private fun loadThumb(file: File): Bitmap? {
        val key = "${file.path}:${file.lastModified()}"
        thumbCache.get(key)?.let { return it }
        val full = BitmapFactory.decodeFile(file.path) ?: return null
        val bmp = if (full.height > full.width) Bitmap.createBitmap(full, 0, 0, full.width, full.height / 2) else full
        thumbCache.put(key, bmp)
        return bmp
    }

    private fun loadIcon(file: File): Bitmap? {
        val key = "icon:${file.path}:${file.lastModified()}"
        thumbCache.get(key)?.let { return it }
        val bmp = BitmapFactory.decodeFile(file.path) ?: return null
        thumbCache.put(key, bmp)
        return bmp
    }

    private inner class GameAdapter : BaseAdapter() {
        override fun getCount() = visible.size
        override fun getItem(position: Int) = visible[position]
        override fun getItemId(position: Int) = visible[position].id.hashCode().toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val holder = (convertView?.tag as? TileHolder) ?: TileHolder(this@LibraryActivity)
            holder.bind(visible[position])
            return holder.root
        }
    }

    private inner class TileHolder(context: Context) {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.rounded(Ui.SURFACE, dp(16).toFloat())
            setPadding(dp(8), dp(8), dp(8), dp(10))
            layoutParams = AbsListView.LayoutParams(-1, -2)
        }
        private val frame = AspectFrame(context)
        private val image = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        private val initials = Ui.text(context, "", 28f, Color.WHITE, bold = true).apply { gravity = Gravity.CENTER }
        private val badges = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        private val title = Ui.text(context, "", 15f, Ui.TEXT, bold = true).apply {
            // Always two lines tall: equal-height tiles keep the grid from scrolling into blank space.
            setLines(2); ellipsize = TextUtils.TruncateAt.END; setPadding(dp(4), dp(8), dp(4), 0)
        }
        private val subtitle = Ui.text(context, "", 12f, Ui.TEXT_DIM).apply {
            setLines(1); ellipsize = TextUtils.TruncateAt.END; setPadding(dp(4), dp(2), dp(4), 0)
        }

        init {
            frame.clipToOutline = true
            frame.background = Ui.rounded(Ui.SURFACE_2, dp(10).toFloat())
            frame.addView(initials, FrameLayout.LayoutParams(-1, -1))
            frame.addView(image, FrameLayout.LayoutParams(-1, -1))
            frame.addView(badges, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
                setMargins(dp(6), dp(6), 0, 0)
            })
            root.addView(frame, LinearLayout.LayoutParams(-1, -2))
            root.addView(title)
            root.addView(subtitle)
            root.tag = this
        }

        fun bind(g: Game) {
            title.text = g.name
            subtitle.text = when {
                g.isPatched -> "Hack of ${g.baseName}"
                g.playSeconds >= 60 -> formatPlayTime(g.playSeconds)
                g.lastPlayed > 0 -> "Played recently"
                else -> "Not played yet"
            }
            val thumb = library.tileThumb(g)?.let { loadThumb(it) }
            val icon = if (thumb == null) library.iconPath(g).takeIf { it.exists() }?.let { loadIcon(it) } else null
            if (thumb != null) {
                image.scaleType = ImageView.ScaleType.CENTER_CROP
                image.setBackgroundColor(Color.TRANSPARENT)
                image.setImageDrawable(BitmapDrawable(resources, thumb).apply { isFilterBitmap = false })
                image.visibility = View.VISIBLE
                initials.visibility = View.GONE
                image.setPadding(0, 0, 0, 0)
            } else {
                initials.visibility = View.VISIBLE
                val hue = (abs(g.name.hashCode()) % 360).toFloat()
                initials.background = GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(Color.HSVToColor(floatArrayOf(hue, 0.55f, 0.55f)), Color.HSVToColor(floatArrayOf((hue + 40) % 360, 0.6f, 0.3f)))
                )
                if (icon != null) {
                    // The game's own 32x32 icon, big and sharp, on a colored background.
                    initials.text = ""
                    image.scaleType = ImageView.ScaleType.FIT_CENTER
                    image.setBackgroundColor(Color.TRANSPARENT)
                    image.setPadding(dp(28), dp(18), dp(28), dp(18))
                    image.setImageDrawable(BitmapDrawable(resources, icon).apply { isFilterBitmap = false })
                    image.visibility = View.VISIBLE
                } else {
                    image.setImageDrawable(null)
                    image.visibility = View.GONE
                    initials.text = g.name.split(" ").filter { it.isNotEmpty() }.take(2)
                        .joinToString("") { it.first().uppercase() }
                }
            }
            badges.removeAllViews()
            badges.addView(badge(g.platform, Color.argb(200, 0, 0, 0)))
            if (g.isPatched) badges.addView(badge("HACK", Ui.PATCH))
        }

        private fun badge(text: String, color: Int) = Ui.text(this@LibraryActivity, text, 10f, Color.WHITE, bold = true).apply {
            background = Ui.rounded(color, dp(6).toFloat())
            setPadding(dp(6), dp(2), dp(6), dp(2))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(4) }
        }
    }

    /** Keeps a 4:3 box (one DS screen). */
    private class AspectFrame(context: Context) : FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(w * 3 / 4, MeasureSpec.EXACTLY))
        }
    }

    companion object {
        const val EXTRA_ACTION = "action"
        const val ACTION_SCAN = "scan"
        const val ACTION_PICK = "pick"
        private const val REQ_IMPORT = 1
        private const val REQ_PATCH = 2
        private const val REQ_SAVE_IMPORT = 3
        private const val REQ_SAVE_EXPORT = 4
        private const val REQ_FOLDER = 5

        fun formatPlayTime(seconds: Long): String {
            val h = seconds / 3600
            val m = (seconds % 3600) / 60
            return if (h > 0) "${h}h ${m}m played" else "${m}m played"
        }
    }
}
