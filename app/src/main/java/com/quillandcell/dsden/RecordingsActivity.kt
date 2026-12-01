package com.quillandcell.dsden

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import com.quillandcell.dsden.ui.MenuItem
import com.quillandcell.dsden.ui.Menus
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.quillandcell.dsden.Ui.dp
import com.quillandcell.dsden.data.Recording
import com.quillandcell.dsden.data.RecordingStore
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors

/** Grid of the app's recordings and instant replays, filterable by game. */
class RecordingsActivity : Activity() {
    private lateinit var store: RecordingStore
    private lateinit var grid: GridView
    private lateinit var emptyView: TextView
    private lateinit var tabsRow: LinearLayout
    private lateinit var tabsScroll: HorizontalScrollView
    private val io = Executors.newFixedThreadPool(2)
    private var all: List<Recording> = emptyList()
    private var visible: List<Recording> = emptyList()
    /** Game id to show, or null for all. */
    private var filter: String? = null
    private val adapter = Adapter()
    private val df = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)

    private val thumbs = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val loading = HashSet<String>()
    /** Videos whose preview couldn't be made: don't keep retrying them. */
    private val noThumb = HashSet<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = RecordingStore(this)
        filter = intent.getStringExtra(EXTRA_GAME_ID)
        @Suppress("DEPRECATION")
        window.statusBarColor = Ui.BG
        @Suppress("DEPRECATION")
        window.navigationBarColor = Ui.BG
        setContentView(buildUi())
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdownNow()
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(12), dp(16), dp(8))
        }
        header.addView(Ui.text(this, "←", 24f).apply {
            gravity = Gravity.CENTER
            Ui.ripple(this, Color.TRANSPARENT, dp(22).toFloat())
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), 0, 0, 0) }
        titles.addView(Ui.text(this, "Recordings", 24f, Ui.TEXT, bold = true))
        titles.addView(Ui.text(this, "Also in your gallery under Movies/${Ui.APP_NAME}", 12f, Ui.TEXT_DIM))
        header.addView(titles)
        root.addView(header)

        tabsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(16), 0, dp(16), 0) }
        tabsScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(tabsRow) }
        root.addView(tabsScroll, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })

        val body = FrameLayout(this)
        grid = GridView(this).apply {
            numColumns = GridView.AUTO_FIT
            columnWidth = dp(170)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            horizontalSpacing = dp(12)
            verticalSpacing = dp(12)
            setPadding(dp(16), dp(4), dp(16), dp(24))
            clipToPadding = false
            selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            adapter = this@RecordingsActivity.adapter
            setOnItemClickListener { _, _, pos, _ -> play(visible[pos]) }
            setOnItemLongClickListener { _, _, pos, _ -> showMenu(visible[pos]); true }
        }
        body.addView(grid, FrameLayout.LayoutParams(-1, -1))
        emptyView = Ui.text(this,
            "No recordings yet.\n\nIn a game, open ☰ and choose “Record video”, or “Save instant replay” to keep the last moments you just played.",
            15f, Ui.TEXT_DIM).apply {
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(32), dp(32), dp(80))
            visibility = View.GONE
        }
        body.addView(emptyView, FrameLayout.LayoutParams(-1, -1))
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))

        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(b.left, b.top, b.right, b.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
            }
            insets
        }
        return root
    }

    private fun reload() {
        io.execute {
            val list = store.list()
            runOnUiThread {
                all = list
                refresh()
            }
        }
    }

    private fun refresh() {
        // Tabs: All + one per game that has recordings.
        val games = all.mapNotNull { r -> r.gameId?.let { it to (r.gameName ?: "Game") } }.distinct()
        if (filter != null && games.none { it.first == filter }) filter = null
        tabsRow.removeAllViews()
        fun tab(label: String, id: String?, count: Int) {
            val selected = filter == id
            tabsRow.addView(Ui.text(this, "$label  $count", 14f, if (selected) Ui.ON_ACCENT else Ui.TEXT_DIM, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(8), dp(16), dp(8))
                setSingleLine(true)
                Ui.ripple(this, if (selected) Ui.ACCENT else Ui.SURFACE, dp(18).toFloat())
                setOnClickListener { filter = id; refresh() }
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        }
        tab("All", null, all.size)
        for ((id, name) in games) tab(name, id, all.count { it.gameId == id })
        tabsScroll.visibility = if (games.size >= 1) View.VISIBLE else View.GONE

        visible = if (filter == null) all else all.filter { it.gameId == filter }
        adapter.notifyDataSetChanged()
        emptyView.visibility = if (visible.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun play(r: Recording) {
        startActivity(Intent(this, PlayerActivity::class.java)
            .putExtra(PlayerActivity.EXTRA_URI, r.uri.toString())
            .putExtra(PlayerActivity.EXTRA_TITLE, r.title))
    }

    private fun showMenu(r: Recording) {
        val items = mutableListOf(MenuItem("▶", "Play") { play(r) })
        if (Build.VERSION.SDK_INT >= 29) items.add(MenuItem("↗", "Share", null, Ui.PATCH) { share(r) })
        items.add(MenuItem("✎", "Rename", null, Ui.ACCENT_2) { rename(r) })
        items.add(MenuItem("✕", "Delete", danger = true) { confirmDelete(r) })
        Menus.list(this, r.title, null, items)
    }

    private fun share(r: Recording) {
        startActivity(Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, r.uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            "Share video"
        ))
    }

    private fun rename(r: Recording) {
        val input = EditText(this).apply {
            setText(r.title)
            setSelection(r.title.length)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        AlertDialog.Builder(this)
            .setTitle("Rename")
            .setView(FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(input) })
            .setPositiveButton("Save") { _, _ ->
                val t = input.text.toString().trim()
                if (t.isNotEmpty()) {
                    io.execute {
                        store.rename(r, t)
                        runOnUiThread { adapter.notifyDataSetChanged() }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmDelete(r: Recording) {
        AlertDialog.Builder(this)
            .setTitle("Delete this video?")
            .setMessage("It's also removed from your gallery.")
            .setPositiveButton("Delete") { _, _ ->
                io.execute {
                    val ok = store.delete(r)
                    runOnUiThread {
                        if (!ok) Toast.makeText(this, "Couldn't delete it. Try from your gallery app.", Toast.LENGTH_LONG).show()
                        reload()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------------- grid ----------------

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = visible.size
        override fun getItem(position: Int) = visible[position]
        override fun getItemId(position: Int) = visible[position].uri.hashCode().toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val h = (convertView?.tag as? Tile) ?: Tile(this@RecordingsActivity)
            h.bind(visible[position])
            return h.root
        }
    }

    private inner class Tile(context: Context) {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.rounded(Ui.SURFACE, dp(16).toFloat())
            setPadding(dp(8), dp(8), dp(8), dp(10))
            layoutParams = AbsListView.LayoutParams(-1, -2)
        }
        private val frame = object : FrameLayout(context) {
            override fun onMeasure(w: Int, h: Int) {
                val width = MeasureSpec.getSize(w)
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(width * 2 / 3, MeasureSpec.EXACTLY))
            }
        }
        private val image = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.BLACK)
        }
        private val badge = Ui.text(context, "", 11f, Color.WHITE, bold = true).apply {
            background = Ui.rounded(Color.argb(200, 0, 0, 0), dp(6).toFloat())
            setPadding(dp(6), dp(2), dp(6), dp(2))
        }
        private val kind = Ui.text(context, "REPLAY", 10f, Ui.ON_ACCENT, bold = true).apply {
            background = Ui.rounded(Ui.ACCENT, dp(6).toFloat())
            setPadding(dp(6), dp(2), dp(6), dp(2))
        }
        private val play = Ui.text(context, "▶", 26f, Color.WHITE).apply {
            gravity = Gravity.CENTER
            setShadowLayer(8f, 0f, 0f, Color.BLACK)
        }
        private val title = Ui.text(context, "", 14f, Ui.TEXT, bold = true).apply {
            setLines(1); ellipsize = TextUtils.TruncateAt.END; setPadding(dp(4), dp(8), dp(4), 0)
        }
        private val sub = Ui.text(context, "", 12f, Ui.TEXT_DIM).apply {
            setLines(1); ellipsize = TextUtils.TruncateAt.END; setPadding(dp(4), dp(2), dp(4), 0)
        }
        private var boundKey: String? = null

        init {
            frame.clipToOutline = true
            frame.background = Ui.rounded(Color.BLACK, dp(10).toFloat())
            frame.addView(image, FrameLayout.LayoutParams(-1, -1))
            frame.addView(play, FrameLayout.LayoutParams(-1, -1))
            frame.addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.BOTTOM).apply { setMargins(0, 0, dp(6), dp(6)) })
            frame.addView(kind, FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.TOP).apply { setMargins(dp(6), dp(6), 0, 0) })
            root.addView(frame, LinearLayout.LayoutParams(-1, -2))
            root.addView(title)
            root.addView(sub)
            root.tag = this
        }

        fun bind(r: Recording) {
            val key = r.uri.toString()
            boundKey = key
            title.text = r.title
            sub.text = df.format(Date(r.dateMs))
            kind.visibility = if (r.isReplay) View.VISIBLE else View.GONE
            badge.text = if (r.durationMs > 0) RecordingStore.formatDuration(r.durationMs) else ""
            badge.visibility = if (r.durationMs > 0) View.VISIBLE else View.GONE
            val cached = thumbs.get(key)
            if (cached != null) {
                image.setImageDrawable(BitmapDrawable(resources, cached).apply { isFilterBitmap = false })
            } else {
                image.setImageDrawable(null)
                if (key !in noThumb && loading.add(key)) {
                    io.execute {
                        val bmp = store.thumbnail(r)
                        store.measure(r)
                        runOnUiThread {
                            loading.remove(key)
                            if (bmp != null) thumbs.put(key, bmp) else noThumb.add(key)
                            if (!isDestroyed) adapter.notifyDataSetChanged()
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val EXTRA_GAME_ID = "gameId"
    }
}
