package com.quillandcell.dsden

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import com.quillandcell.dsden.Ui.dp
import com.quillandcell.dsden.data.Game
import com.quillandcell.dsden.data.GameLibrary
import java.io.File

/** The front door: continue playing, jump into the library, add games. */
class HomeActivity : Activity() {

    private lateinit var library: GameLibrary
    private lateinit var content: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        library = GameLibrary.get(this)
        window.statusBarColor = Ui.BG
        window.navigationBarColor = Ui.BG
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Ui.BG)
            isFillViewport = true
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(32))
        }
        // Keep a phone-like column in landscape and on tablets instead of stretching edge to edge.
        val holder = FrameLayout(this)
        val maxW = dp(560)
        holder.addView(content, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL))
        holder.addOnLayoutChangeListener { v, l, _, r, _, _, _, _, _ ->
            val want = minOf(r - l, maxW)
            val lp = content.layoutParams as FrameLayout.LayoutParams
            if (lp.width != want) { lp.width = want; v.post { content.layoutParams = lp } }
        }
        scroll.addView(holder)
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(b.left, b.top, b.right, b.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }
        setContentView(scroll)

        // The demo games go straight into the library on first launch, so there's something
        // to play right away. (If the player removes one later, it stays removed.)
        Thread {
            LiteMigration.work {
                val prefs = Prefs(this)
                if (!prefs.demosAdded) {
                    library.addDemos()
                    prefs.demosAdded = true
                } else {
                    library.repairDemos()
                }
            }
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    library.load()
                    build()
                }
            }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        library.load()
        build()
        // DS Den, first launch with DS Den Lite installed: offer to bring Lite's games and saves over.
        if (!Edition.isLite) LiteMigration.maybeOffer(this)
        com.quillandcell.dsden.data.ReviewPrompt.maybeAsk(this)
    }

    private fun build() {
        content.removeAllViews()
        thumbs.clear()
        header()
        continueCard()
        actionGrid()
        recentRow()
        // "Add your games" help until the player has games of their own (demos don't count).
        if (library.snapshot().all { library.isDemo(it) }) welcomeSection()
        demoSection()
        denSection()
        content.addView(Ui.text(this, "${Ui.APP_NAME} doesn't include or download any commercial games. Only play games you own.", 12f, Ui.TEXT_DIM).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(28), dp(12), 0)
        })
    }

    // ---------------------------------------------------------------- header

    private fun header() {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(18))
        }
        val logo = FrameLayout(this).apply {
            background = Ui.rounded(Color.parseColor("#F28C38"), dp(16).toFloat(), Ui.SURFACE_2, dp(1))
            clipToOutline = true
        }
        val fg = resources.getIdentifier("ic_launcher_foreground", "drawable", packageName)
        if (fg != 0) logo.addView(ImageView(this).apply {
            setImageResource(fg)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }, FrameLayout.LayoutParams(-1, -1))
        row.addView(logo, LinearLayout.LayoutParams(dp(56), dp(56)))

        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, 0, 0)
        }
        titles.addView(Ui.text(this, Ui.APP_NAME, 26f, Ui.TEXT, bold = true))
        titles.addView(Ui.text(this, greeting(), 13f, Ui.TEXT_DIM))
        row.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(Ui.text(this, "⚙", 22f, Ui.TEXT).apply {
            gravity = Gravity.CENTER
            contentDescription = "Settings"
            Ui.ripple(this, Color.TRANSPARENT, dp(22).toFloat())
            setOnClickListener { startActivity(Intent(this@HomeActivity, SettingsActivity::class.java)) }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        content.addView(row)
    }

    private fun greeting(): String {
        val h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        return when (h) {
            in 5..11 -> "Good morning! Ready to play?"
            in 12..16 -> "Good afternoon! Ready to play?"
            in 17..21 -> "Good evening! Ready to play?"
            else -> "Up late? One more level."
        }
    }

    // ---------------------------------------------------------------- continue

    private fun continueCard() {
        val last = library.snapshot().filter { it.lastPlayed > 0 }.maxByOrNull { it.lastPlayed } ?: return
        sectionTitle("Continue playing")
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.rounded(Ui.SURFACE, dp(18).toFloat())
            clipToOutline = true
            setOnClickListener { EmulatorActivity.start(this@HomeActivity, last) }
        }
        val shot = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(Ui.SURFACE_2)
            thumb(last)?.let { setImageBitmap(it) }
        }
        card.addView(shot, LinearLayout.LayoutParams(-1, dp(150)))
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(12), dp(12))
        }
        val words = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        words.addView(Ui.text(this, last.name, 17f, Ui.TEXT, bold = true).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        })
        words.addView(Ui.text(this, "${last.platform} · ${ago(last.lastPlayed)}${playTime(last)}", 12f, Ui.TEXT_DIM).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        })
        info.addView(words, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(10) })
        info.addView(Ui.pillButton(this, "▶  Resume").apply {
            setOnClickListener { EmulatorActivity.start(this@HomeActivity, last) }
        })
        card.addView(info)
        content.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(20) })
    }

    private fun ago(t: Long): String {
        val min = (System.currentTimeMillis() - t) / 60000
        return when {
            min < 2 -> "just now"
            min < 60 -> "$min min ago"
            min < 60 * 24 -> "${min / 60} hr ago"
            min < 60 * 24 * 2 -> "yesterday"
            else -> "${min / (60 * 24)} days ago"
        }
    }

    private fun playTime(g: Game): String {
        val m = g.playSeconds / 60
        return when {
            m < 1 -> ""
            m < 60 -> " · ${m}m played"
            else -> " · ${m / 60}h ${m % 60}m played"
        }
    }

    // ---------------------------------------------------------------- actions

    private fun actionGrid() {
        val count = library.snapshot().size
        val tiles = listOf(
            Tile("🎮", "My library", if (count == 1) "1 game" else "$count games", Ui.ACCENT) {
                openLibrary(null)
            },
            Tile("📂", "Add games", "Pick a folder", Ui.ACCENT_2) {
                openLibrary(LibraryActivity.ACTION_SCAN)
            },
            Tile("🎬", "Recordings", "Videos & replays", Color.parseColor("#C98BDB")) {
                startActivity(Intent(this, RecordingsActivity::class.java))
            },
            Tile("🧩", "ROM hacks", if (Upgrade.locked(this)) "${Upgrade.LOCK} Full DS Den" else library.snapshot().count { it.isPatched }.let { if (it == 0) "Apply a patch" else "$it patched" }, Color.parseColor("#F08A5D")) {
                if (Upgrade.locked(this)) Upgrade.show(this, Upgrade.Feature.ROM_HACKS)
                else {
                    openLibrary(null)
                    if (library.snapshot().none { it.isPatched }) Toast.makeText(
                        this, "Long-press any game in your library and choose “Apply ROM-hack patch”.", Toast.LENGTH_LONG
                    ).show()
                }
            },
        )
        for (r in 0 until 2) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in 0 until 2) {
                val t = tiles[r * 2 + c]
                row.addView(tileView(t), LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (c == 0) rightMargin = dp(6) else leftMargin = dp(6)
                })
            }
            content.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        }
    }

    private class Tile(val icon: String, val title: String, val sub: String, val color: Int, val onClick: () -> Unit)

    private fun tileView(t: Tile): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(72)
        setPadding(dp(12), dp(12), dp(10), dp(12))
        Ui.ripple(this, Ui.SURFACE, dp(18).toFloat())
        setOnClickListener { t.onClick() }
        val badge = Ui.text(context, t.icon, 18f).apply {
            gravity = Gravity.CENTER
            background = Ui.rounded(Color.argb(60, Color.red(t.color), Color.green(t.color), Color.blue(t.color)), dp(12).toFloat())
        }
        addView(badge, LinearLayout.LayoutParams(dp(40), dp(40)))
        val words = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, 0, 0)
        }
        words.addView(Ui.text(context, t.title, 15f, Ui.TEXT, bold = true).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        })
        words.addView(Ui.text(context, t.sub, 12f, Ui.TEXT_DIM).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        })
        addView(words, LinearLayout.LayoutParams(0, -2, 1f))
    }

    // ---------------------------------------------------------------- recently played

    private fun recentRow() {
        val recent = library.snapshot().filter { it.lastPlayed > 0 }.sortedByDescending { it.lastPlayed }.drop(1).take(10)
        if (recent.isEmpty()) return
        sectionTitle("Recently played")
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (g in recent) {
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setOnClickListener { EmulatorActivity.start(this@HomeActivity, g) }
            }
            val img = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = Ui.rounded(Ui.SURFACE_2, dp(12).toFloat())
                clipToOutline = true
                val b = thumb(g)
                if (b != null) setImageBitmap(b)
            }
            val frame = FrameLayout(this)
            frame.addView(img, FrameLayout.LayoutParams(-1, -1))
            if (thumb(g) == null) frame.addView(Ui.text(this, g.platform, 14f, Ui.TEXT_DIM, bold = true).apply { gravity = Gravity.CENTER },
                FrameLayout.LayoutParams(-1, -1))
            item.addView(frame, LinearLayout.LayoutParams(dp(132), dp(88)))
            item.addView(Ui.text(this, g.name, 12f, Ui.TEXT).apply {
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dp(2), dp(6), dp(2), 0)
            }, LinearLayout.LayoutParams(dp(132), -2))
            row.addView(item, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(12) })
        }
        content.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(20) })
    }

    // ---------------------------------------------------------------- first run

    private fun welcomeSection() {
        sectionTitle("Get started")
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(18))
            background = Ui.rounded(Ui.SURFACE, dp(18).toFloat())
        }
        card.addView(Ui.text(this, "Add the DS games you own (.nds, or .zip / .7z). " +
            "The easiest way: make a folder like Download/ROMs, put your games in it, and pick it here. " +
            "New games you drop in later show up on their own.", 14f, Ui.TEXT_DIM))
        card.addView(Ui.pillButton(this, "Scan a folder for games").apply {
            setOnClickListener { openLibrary(LibraryActivity.ACTION_SCAN) }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
        card.addView(Ui.pillButton(this, "Or pick individual files", Ui.SURFACE_2, Ui.TEXT).apply {
            setOnClickListener { openLibrary(LibraryActivity.ACTION_PICK) }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        content.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
    }

    // ---------------------------------------------------------------- demos

    /** Two small original games that ship with the app, so there's something to try right away. */
    private fun demoSection() {
        // Show the demos the player hasn't tried yet. A demo they removed from the library stays gone.
        val seeded = Prefs(this).demosAdded
        val missing = GameLibrary.DEMOS.filter { d ->
            val g = library.demoGame(d)
            if (g != null) g.lastPlayed == 0L else !seeded
        }
        if (missing.isEmpty()) return
        sectionTitle("Free demo games")
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((i, d) in missing.withIndex()) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = Ui.rounded(Ui.SURFACE, dp(16).toFloat())
                clipToOutline = true
                setOnClickListener { playDemo(d) }
            }
            val img = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(Ui.SURFACE_2)
                try {
                    assets.open("demos/${d.preview}").use { s -> setImageBitmap(BitmapFactory.decodeStream(s)) }
                } catch (_: Exception) {
                }
            }
            card.addView(img, LinearLayout.LayoutParams(-1, dp(96)))
            val words = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(12))
            }
            words.addView(Ui.text(this, d.name, 14f, Ui.TEXT, bold = true).apply {
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            })
            words.addView(Ui.text(this, d.blurb, 12f, Ui.TEXT_DIM).apply { maxLines = 2 })
            card.addView(words)
            row.addView(card, LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (i == 0 && missing.size > 1) rightMargin = dp(6) else if (i > 0) leftMargin = dp(6)
            })
        }
        content.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        content.addView(Ui.text(this, "Made just for ${Ui.APP_NAME}, and already in your library. Tap one to play.", 12f, Ui.TEXT_DIM).apply {
            setPadding(dp(2), 0, 0, dp(16))
        })
    }

    private fun playDemo(d: com.quillandcell.dsden.data.Demo) {
        Thread {
            val g = LiteMigration.work { library.addDemo(d) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (g == null) Toast.makeText(this, "Couldn't add ${d.name}", Toast.LENGTH_SHORT).show()
                else EmulatorActivity.start(this, g)
            }
        }.start()
    }

    private fun openLibrary(action: String?) {
        val i = Intent(this, LibraryActivity::class.java)
        if (action != null) i.putExtra(LibraryActivity.EXTRA_ACTION, action)
        startActivity(i)
    }

    // ---------------------------------------------------------------- more from the den

    /** The shared "More from the Den" row of sister apps (hidden in release builds until one is listed). */
    private fun denSection() {
        val section = com.quillandcell.dsden.den.DenFamily.homeSection(this, Ui.denStyle) ?: return
        content.addView(section, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })
    }

    // ---------------------------------------------------------------- helpers

    private fun sectionTitle(t: String) {
        content.addView(Ui.text(this, t, 16f, Ui.TEXT, bold = true).apply { setPadding(dp(2), 0, 0, dp(10)) })
    }

    private val thumbs = HashMap<String, Bitmap?>()

    /** The top screen from the latest screenshot (they hold both screens stacked), or the game's icon. */
    private fun thumb(g: Game): Bitmap? = thumbs.getOrPut(g.id) {
        val f: File? = library.tileThumb(g)
        val full = f?.let { BitmapFactory.decodeFile(it.path) }
        when {
            full == null -> library.iconPath(g).takeIf { it.exists() }?.let { icon ->
                BitmapFactory.decodeFile(icon.path)?.let { Bitmap.createScaledBitmap(it, 128, 128, false) }
            }
            full.height > full.width -> Bitmap.createBitmap(full, 0, 0, full.width, full.height / 2)
            else -> full
        }
    }

}
