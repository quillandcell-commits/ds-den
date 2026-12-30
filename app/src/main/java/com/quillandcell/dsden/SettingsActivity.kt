package com.quillandcell.dsden

import android.app.Activity
import android.app.AlertDialog
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import com.quillandcell.dsden.Ui.dp

class SettingsActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (LiteMigration.blockIfBusy(this)) return
        prefs = Prefs(this)
        window.statusBarColor = Ui.BG
        window.navigationBarColor = Ui.BG

        val scroll = ScrollView(this).apply { setBackgroundColor(Ui.BG) }
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(32))
        }
        scroll.addView(list)
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(b.left, b.top, b.right, b.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
            }
            insets
        }
        setContentView(scroll)
        build()
    }

    private fun build() {
        list.removeAllViews()
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(Ui.text(this, "←", 24f).apply {
            gravity = Gravity.CENTER
            Ui.ripple(this, android.graphics.Color.TRANSPARENT, dp(22).toFloat())
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        header.addView(Ui.text(this, "Settings", 24f, Ui.TEXT, bold = true).apply { setPadding(dp(8), 0, 0, 0) })
        list.addView(header)

        val locked = Upgrade.locked(this)
        if (Edition.isLite) {
            section(if (locked) "DS Den Lite" else "DS Den Lite: everything unlocked")
            if (locked) row("Get the full DS Den", "Fast-forward, rewind, 20 save slots, cheats and more. Your saves come with you.") {
                Upgrade.show(this, null)
            } else row("Unlocked by DS Den", "Thanks for buying DS Den! Every feature works here too.") {}
        }
        if (LiteMigration.canOffer(this)) {
            section("DS Den Lite")
            row("Bring over from DS Den Lite", "Your library, in-game saves, save states, covers and settings") { LiteMigration.offer(this) }
        }

        section("Gameplay")
        toggle("Sound", "Play game audio", prefs.sound) { prefs.sound = it }
        if (locked) {
            lockedRow("Rewind button", Upgrade.Feature.REWIND)
            lockedRow("Instant replay length", Upgrade.Feature.REWIND)
        } else {
        toggle("Rewind button", "Tap ⟲ to jump back, or hold it to rewind smoothly (up to about a minute). Applies the next time a game starts.", prefs.rewind) {
            prefs.rewind = it
        }
        val tapValues = listOf(10, 15, 20, 30, 45, 60)
        choice("Tap ⟲ jumps back", tapValues.map { "$it seconds" },
            tapValues.indexOf(prefs.rewindTapSeconds).let { if (it < 0) 0 else it }
        ) { prefs.rewindTapSeconds = tapValues[it] }
        val replayValues = listOf(10, 20, 30, 45, 60)
        choice("Instant replay length", replayValues.map { "Last $it seconds" },
            replayValues.indexOf(prefs.replaySeconds).let { if (it < 0) 2 else it }
        ) { prefs.replaySeconds = replayValues[it] }
        }
        toggle("Resume where you left off", "Save your exact spot when you leave a game", prefs.autoResume) {
            prefs.autoResume = it
        }
        val ffValues = listOf(0.5f, 1.5f, 2f, 3f, 4f, 6f, 8f, 0f)
        val ffLabels = listOf("0.5× (slow motion)", "1.5×", "2×", "3×", "4×", "6×", "8×", "Max")
        if (locked) lockedRow("Fast-forward speed", Upgrade.Feature.FAST_FORWARD) else choice(
            "Fast-forward speed", ffLabels,
            ffValues.indexOf(prefs.fastForwardSpeed).let { if (it < 0) 3 else it }
        ) { prefs.fastForwardSpeed = ffValues[it] }
        choice("Screen orientation", listOf("Auto-rotate", "Portrait", "Landscape"), prefs.orientation) {
            prefs.orientation = it
        }

        section("Screens")
        layoutChoice(portrait = true)
        layoutChoice(portrait = false)
        toggle("Swap screens", "Show the bottom screen where the top one goes. In game, tap ⇅ to swap and hold it to change the layout.", prefs.swapScreens) {
            prefs.swapScreens = it
        }
        if (locked) lockedRow("Smooth scaling", Upgrade.Feature.SMOOTH_SCALING)
        else toggle("Smooth scaling", "Soften pixels instead of keeping them sharp", prefs.smoothScaling) {
            prefs.smoothScaling = it
        }

        section("Controls")
        if (locked) lockedRow("Controller theme", Upgrade.Feature.CONTROLS) else choice(
            "Controller theme",
            com.quillandcell.dsden.ui.ControlSkins.ALL.map { skinSwatch(it) },
            prefs.controlSkin
        ) { prefs.controlSkin = it }
        row("Reset button layout", "Put every on-screen button back where it started. To move buttons, use Customize controls in the in-game menu.") {
            AlertDialog.Builder(this)
                .setTitle("Reset button layout?")
                .setMessage("Moves every button back to its original spot and size, in both portrait and landscape.")
                .setPositiveButton("Reset") { _, _ ->
                    prefs.layoutPortrait = null
                    prefs.layoutLandscape = null
                    android.widget.Toast.makeText(this, "Button layout reset", android.widget.Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        toggle("Vibrate on button press", null, prefs.haptics) { prefs.haptics = it }
        toggle("Microphone button", "Shows MIC in game. Hold it to blow into the mic, for the few games that ask you to.", prefs.showMicButton) {
            prefs.showMicButton = it
        }
        toggle("Hide touch controls with a controller", "Tap the screen to bring them back", prefs.hideControlsWithGamepad) {
            prefs.hideControlsWithGamepad = it
        }
        slider("Touch controls opacity", prefs.controlsOpacity) { prefs.controlsOpacity = it }
        row("Controller & keyboard buttons", "Face buttons match by position, like a real DS: right = A, bottom = B, top = X, left = Y. Left stick click opens the menu, right stick click toggles fast-forward. The bottom screen always works by touch. Keyboard: arrows, X = A, Z = B, S = X, A = Y, Q/W = L/R, Enter = Start, Backspace = Select.") {}

        section("Library")
        toggle("Download cover art", "Fetches box art for your games from the libretro-thumbnails collection on GitHub. Only game names are sent, to fetch images. No accounts or tracking.", prefs.coverDownloads) {
            prefs.coverDownloads = it
            prefs.coverPromptShown = true
            if (it) com.quillandcell.dsden.data.CoverArt.update(this,
                com.quillandcell.dsden.data.GameLibrary.get(this).snapshot(), force = false)
        }
        row("Clear cover cache", coverCacheLabel()) {
            AlertDialog.Builder(this)
                .setTitle("Clear cover cache?")
                .setMessage("Deletes downloaded covers and copied cover images. Covers you set yourself are kept. Downloaded covers come back next time the library looks for them (on Wi-Fi), unless downloads are off.")
                .setPositiveButton("Clear") { _, _ ->
                    com.quillandcell.dsden.data.CoverArt.clearCache(this)
                    android.widget.Toast.makeText(this, "Cover cache cleared", android.widget.Toast.LENGTH_SHORT).show()
                    build()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        val denRows = com.quillandcell.dsden.den.DenFamily.settingsRows(this, Ui.denStyle)
        if (denRows.isNotEmpty()) {
            section("More from the Den")
            denRows.forEach { list.addView(it) }
        }

        section("About")
        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName
        } catch (e: Exception) {
            "?"
        }
        row("${Ui.APP_NAME} $version", "No commercial games are included. Only play games you own.") {}
        row("Add the demo games", "Berry Basket and Firefly Garden: two small free games made for ${Ui.APP_NAME}") {
            Thread {
                val n = LiteMigration.work { com.quillandcell.dsden.data.GameLibrary.get(this).addDemos() } ?: -1
                runOnUiThread {
                    android.widget.Toast.makeText(this,
                        if (n < 0) "DS Den is busy right now. Try again in a moment." else if (n > 0) "Added $n demo game${if (n == 1) "" else "s"} to your library" else "The demo games are already in your library",
                        android.widget.Toast.LENGTH_SHORT).show()
                }
            }.start()
        }
        row("Contact support", AppInfo.SUPPORT_EMAIL) {
            val body = "\n\n---\n${Ui.APP_NAME} $version · Android ${android.os.Build.VERSION.RELEASE} · " +
                "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"
            val intent = android.content.Intent(android.content.Intent.ACTION_SENDTO, android.net.Uri.parse("mailto:"))
                .putExtra(android.content.Intent.EXTRA_EMAIL, arrayOf(AppInfo.SUPPORT_EMAIL))
                .putExtra(android.content.Intent.EXTRA_SUBJECT, "${Ui.APP_NAME} support")
                .putExtra(android.content.Intent.EXTRA_TEXT, body)
            try {
                startActivity(intent)
            } catch (_: Exception) {
                showText("Contact support", "Email us at ${AppInfo.SUPPORT_EMAIL}")
            }
        }
        row("Privacy policy", "${Ui.APP_NAME} collects no personal data. Cover art downloads send only game names. Tap to read the policy.") {
            try {
                startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(AppInfo.PRIVACY_URL)))
            } catch (_: Exception) {
                showText("Privacy policy", AppInfo.PRIVACY_URL)
            }
        }
        row("Source code", "${Ui.APP_NAME} is free software under the GNU GPL v3. Tap to get the source code.") {
            try {
                startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(AppInfo.SOURCE_URL_THIS_VERSION)))
            } catch (_: Exception) {
                showText("Source code", AppInfo.SOURCE_URL_THIS_VERSION)
            }
        }
        row("Open-source licenses", "melonDS (GPL v3) and its components") { showLicenses() }
        row("Full license text", "GNU General Public License, version 3") { showGpl() }
        row("Legal", "Trademarks and disclaimer") { showLegal() }
    }

    private fun coverCacheLabel(): String {
        val bytes = com.quillandcell.dsden.data.CoverArt.cacheBytes(this)
        val size = if (bytes < 1024 * 1024) "${(bytes + 1023) / 1024} KB" else String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)
        return "Downloaded and copied covers use $size. Covers you set yourself are kept."
    }

    // ---------------- rows ----------------

    private fun section(title: String) {
        list.addView(Ui.text(this, title.uppercase(), 12f, Ui.ACCENT, bold = true).apply {
            setPadding(dp(8), dp(24), 0, dp(8))
            letterSpacing = 0.08f
        })
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(14))
        Ui.ripple(this, Ui.SURFACE, dp(14).toFloat())
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
    }

    private fun labels(title: String, subtitle: String?): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(Ui.text(context, title, 16f, Ui.TEXT))
        if (subtitle != null) addView(Ui.text(context, subtitle, 13f, Ui.TEXT_DIM).apply { setPadding(0, dp(2), 0, 0) })
    }

    private fun toggle(title: String, subtitle: String?, value: Boolean, onChange: (Boolean) -> Unit) {
        val c = card()
        c.addView(labels(title, subtitle), LinearLayout.LayoutParams(0, -2, 1f))
        @Suppress("DEPRECATION")
        val sw = Switch(this).apply { isChecked = value; isClickable = false }
        c.addView(sw)
        c.setOnClickListener {
            sw.isChecked = !sw.isChecked
            onChange(sw.isChecked)
        }
        list.addView(c)
    }

    private fun choice(title: String, options: List<CharSequence>, selected: Int, onChange: (Int) -> Unit) {
        val c = card()
        val value = Ui.text(this, options[selected.coerceIn(0, options.lastIndex)], 15f, Ui.ACCENT_2, bold = true)
        c.addView(labels(title, null), LinearLayout.LayoutParams(0, -2, 1f))
        c.addView(value)
        var current = selected
        c.setOnClickListener {
            com.quillandcell.dsden.ui.Menus.list(this, title, items = options.mapIndexed { i, o ->
                com.quillandcell.dsden.ui.MenuItem("", o, selected = i == current) {
                    current = i
                    value.text = options[i]
                    onChange(i)
                }
            })
        }
        list.addView(c)
    }

    /** Screen layout picker with a little drawing of each layout. */
    private fun layoutChoice(portrait: Boolean) {
        val modes = com.quillandcell.dsden.ui.LayoutMode.values()
        val title = if (portrait) "Layout when held upright" else "Layout when held sideways"
        val c = card()
        val value = Ui.text(this, prefs.screensFor(portrait).title, 15f, Ui.ACCENT_2, bold = true)
        c.addView(labels(title, null), LinearLayout.LayoutParams(0, -2, 1f))
        c.addView(value)
        c.setOnClickListener {
            val current = prefs.screensFor(portrait)
            com.quillandcell.dsden.ui.Menus.show(this, title, "Tap ⇅ in game to swap the screens",
                listOf(com.quillandcell.dsden.ui.MenuSection(null, modes.map { m ->
                    com.quillandcell.dsden.ui.MenuItem("", m.title, m.description, selected = m == current,
                        iconView = { ctx -> com.quillandcell.dsden.ui.LayoutPreview(ctx, m, portrait) }) {
                        prefs.setScreensFor(portrait, m)
                        value.text = m.title
                    }
                })))
        }
        list.addView(c)
    }

    private fun slider(title: String, value: Int, onChange: (Int) -> Unit) {
        val c = card().apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.START }
        val label = Ui.text(this, "$title: $value%", 16f, Ui.TEXT)
        c.addView(label)
        c.addView(SeekBar(this).apply {
            max = 80
            progress = value - 20
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    label.text = "$title: ${p + 20}%"
                    if (fromUser) onChange(p + 20)
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        list.addView(c)
    }

    /** A DS Den Lite setting that's part of the full DS Den: tapping it opens the upgrade sheet. */
    private fun lockedRow(title: String, f: Upgrade.Feature) =
        row("$title  ${Upgrade.LOCK}", "Part of the full DS Den") { Upgrade.show(this, f) }

    private fun row(title: String, subtitle: String?, onClick: () -> Unit) {
        val c = card()
        c.addView(labels(title, subtitle), LinearLayout.LayoutParams(0, -2, 1f))
        c.setOnClickListener { onClick() }
        list.addView(c)
    }

    /** Controller theme preview: button, A/B and pressed colors, then the name. */
    private fun skinSwatch(k: com.quillandcell.dsden.ui.ControlSkin): CharSequence {
        val sb = android.text.SpannableStringBuilder()
        for (c in listOf(if (k.outlineOnly) k.stroke else k.fill, if (k.outlineOnly) k.stroke else k.accentFill, k.pressed)) {
            val start = sb.length
            sb.append(if (k.outlineOnly) "□" else "●")
            sb.setSpan(android.text.style.ForegroundColorSpan(c or 0xFF000000.toInt()), start, sb.length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        sb.append("  ").append(k.name)
        return sb
    }

    // ---------------- dialogs ----------------

    private fun showText(title: String, body: String) {
        val tv = TextView(this).apply {
            text = body
            setTextColor(Ui.TEXT)
            textSize = 13f
            setPadding(dp(20), dp(12), dp(20), dp(12))
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(this).apply { addView(tv) }
        AlertDialog.Builder(this).setTitle(title).setView(scroll).setPositiveButton("Close", null).show()
    }

    private fun showLicenses() = showText("Open-source licenses", LICENSES)

    private fun showGpl() {
        val text = try {
            assets.open("LICENSE.txt").bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            "See https://www.gnu.org/licenses/gpl-3.0.html"
        }
        showText("GNU GPL v3", text)
    }

    private fun showLegal() = showText(
        "Legal",
        "${Ui.APP_NAME} is an emulator: it runs game files that you provide. It does not include, sell or " +
            "download any games, BIOS files, firmware or ROM hacks. It uses melonDS's own free BIOS replacement, " +
            "so no Nintendo files are needed.\n\nOnly use games and patches you have the right to use.\n\n" +
            "Nintendo DS is a trademark of Nintendo. ${Ui.APP_NAME} is not affiliated with, endorsed or " +
            "sponsored by Nintendo."
    )

    companion object {
        private val LICENSES = """
            ${Ui.APP_NAME}
            Copyright © 2026 Quill and Cell LLC. Free software under the GNU General Public License, version 3. Source code: ${AppInfo.SOURCE_URL}

            melonDS
            Copyright © 2016–2026 melonDS team and contributors
            Licensed under the GNU General Public License, version 3 or later. ${Ui.APP_NAME} uses melonDS's unmodified source code, available at https://github.com/melonDS-emu/melonDS

            Components included in melonDS
            teakra (MIT License) · FatFs (BSD 1-Clause) · xxHash (BSD 2-Clause) · tiny-AES-c (Unlicense) · SHA-1 (public domain) · blip_buf (GNU LGPL 2.1 or later) · parts of Dolphin (GNU GPL 2 or later) · melonDS FreeBIOS
            Each is © its respective authors; see the melonDS source for full notices.

            zlib (rewind compression, part of Android)
            Copyright © Jean-loup Gailly and Mark Adler. zlib License.

            Apache Commons Compress, Commons IO, Commons Lang (7z support)
            Copyright © The Apache Software Foundation. Licensed under the Apache License 2.0. The license text and NOTICE files are included in the app package (META-INF/LICENSE.txt and META-INF/NOTICE.txt) and at https://www.apache.org/licenses/LICENSE-2.0

            libretro-database (game names for cover matching)
            Nintendo DS name list from the libretro-database project (https://github.com/libretro/libretro-database), based on No-Intro data. Licensed under Creative Commons Attribution-ShareAlike 4.0 (https://creativecommons.org/licenses/by-sa/4.0/). Included as assets/covers/nds-names.tsv, reformatted to serial code, CRC32 and name; that file is under the same license.

            Cover art
            Downloaded box art comes from the libretro-thumbnails project (https://github.com/libretro-thumbnails) and is fetched on your phone only. No cover art is included in ${Ui.APP_NAME}. Box art belongs to its respective owners.

            XZ for Java (7z support)
            By Lasse Collin and Igor Pavlov. Released under the BSD Zero Clause License (0BSD).

            THIS SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED.
        """.trimIndent()
    }
}
