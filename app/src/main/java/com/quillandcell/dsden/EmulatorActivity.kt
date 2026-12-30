package com.quillandcell.dsden

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.quillandcell.dsden.Ui.dp
import com.quillandcell.dsden.data.Game
import com.quillandcell.dsden.data.GameLibrary
import com.quillandcell.dsden.data.Cheat
import com.quillandcell.dsden.data.CheatStore
import com.quillandcell.dsden.emu.EmulatorThread
import com.quillandcell.dsden.emu.GameRecorder
import com.quillandcell.dsden.emu.NativeCore
import com.quillandcell.dsden.ui.ControllerView
import com.quillandcell.dsden.ui.GameSurfaceView
import com.quillandcell.dsden.ui.LayoutMode
import com.quillandcell.dsden.ui.LayoutPreview
import com.quillandcell.dsden.ui.MenuItem
import com.quillandcell.dsden.ui.MenuSection
import com.quillandcell.dsden.ui.Menus
import com.quillandcell.dsden.ui.ScreenLayout
import java.text.DateFormat
import java.util.Date

class EmulatorActivity : Activity(), EmulatorThread.Listener {

    private lateinit var library: GameLibrary
    private lateinit var prefs: Prefs
    private lateinit var game: Game
    private lateinit var surface: GameSurfaceView
    private lateinit var controls: ControllerView
    private lateinit var toastView: TextView
    private var emu: EmulatorThread? = null

    private var loaded = false
    private var menuOpen = false
    private var startingRecording = false
    private var touchKeys = 0
    private var padKeys = 0
    private var axisKeys = 0
    /** Physical keys held right now, so two keys mapped to one DS button release properly. */
    private val heldKeyCodes = HashSet<Int>()
    /** True between onResume and onPause. */
    private var activityResumed = false
    private var resumedAt = 0L
    /** Seconds played since this game was opened, for the one-time rating question. */
    private var sessionSecs = 0L
    private var backCallback: Any? = null
    private lateinit var speedPanel: LinearLayout
    private lateinit var speedLabel: TextView
    private lateinit var speedBar: android.widget.SeekBar
    private lateinit var recBadge: TextView
    private var recording: GameRecorder? = null
    private lateinit var cheats: CheatStore
    private lateinit var editBar: LinearLayout
    private lateinit var editLabel: TextView
    private lateinit var root: FrameLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (LiteMigration.blockIfBusy(this)) return
        if (!LiteMigration.gameOpened()) { if (!LiteMigration.blockIfBusy(this)) finish(); return }
        countedOpen = true
        library = GameLibrary.get(this)
        val found = intent.getStringExtra(EXTRA_GAME_ID)?.let { library.find(it) }
        if (found == null) {
            finish(); return
        }
        game = found
        // This game's own settings ("Game settings…") win over the global ones.
        prefs = Prefs(this, game.id)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        applyOrientation()

        cheats = CheatStore(this, game.id)
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        surface = GameSurfaceView(this).apply { smooth = prefs.smoothScaling }
        controls = ControllerView(this).apply {
            haptics = prefs.haptics
            opacity = prefs.controlsOpacity / 100f
            onKeysChanged = { mask -> touchKeys = mask; pushKeys() }
            onStylus = { x, y, down -> emu?.stylus = if (down) NativeCore.stylus(x, y) else 0 }
            onSwapScreens = { swapScreens() }
            onSwapLongPress = {
                if (!menuOpen && loaded) {
                    menuOpen = true
                    releaseAllInput()
                    emu?.setPaused(true)
                    pickScreenLayout()
                }
            }
            onMenu = { openMenu() }
            onFastForward = { if (Upgrade.locked(this@EmulatorActivity)) lockedFromPlay(Upgrade.Feature.FAST_FORWARD) else toggleFastForward() }
            onFastForwardLongPress = { if (Upgrade.locked(this@EmulatorActivity)) lockedFromPlay(Upgrade.Feature.FAST_FORWARD) else showSpeedPanel() }
            onRewind = { held ->
                if (!Upgrade.locked(this@EmulatorActivity)) emu?.rewinding = held
                else if (held) lockedFromPlay(Upgrade.Feature.REWIND)
            }
            onRewindTap = { if (Upgrade.locked(this@EmulatorActivity)) lockedFromPlay(Upgrade.Feature.REWIND) else rewindJump() }
            onMic = { held -> emu?.micBlowing = held }
            onEditSelection = { name -> editLabel.text = name ?: "Drag any button · tap one to resize it" }
            importLayout(true, prefs.layoutPortrait)
            importLayout(false, prefs.layoutLandscape)
        }
        toastView = Ui.text(this, "", 14f, Color.WHITE, bold = true).apply {
            background = Ui.rounded(Color.argb(200, 20, 20, 30), dp(16).toFloat())
            setPadding(dp(14), dp(8), dp(14), dp(8))
            visibility = View.GONE
        }
        root.addView(surface, FrameLayout.LayoutParams(-1, -1))
        root.addView(controls, FrameLayout.LayoutParams(-1, -1))
        root.addView(toastView, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply {
            topMargin = dp(56)
        })
        speedPanel = buildSpeedPanel()
        root.addView(speedPanel, FrameLayout.LayoutParams(dp(320), -2, Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply {
            topMargin = dp(70)
        })
        recBadge = Ui.text(this, "● REC 0:00", 13f, Color.WHITE, bold = true).apply {
            background = Ui.rounded(Color.argb(220, 200, 30, 40), dp(14).toFloat())
            setPadding(dp(12), dp(6), dp(12), dp(6))
            visibility = View.GONE
            setOnClickListener { stopRecording() }
        }
        root.addView(recBadge, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
            topMargin = dp(16); marginStart = dp(16)
        })
        editBar = buildEditBar()
        root.addView(editBar, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { topMargin = dp(72) })
        applySkin()
        setContentView(root)
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> relayout() }
        hideSystemBars()
        registerBack()

        NativeCore.nativeInit(filesDir.absolutePath)
        if (game.isPatched && library.patchPath(game)?.exists() != true) {
            showFatal("This ROM hack's patch file is missing (this happens after moving to a new phone). " +
                "In your library, long-press the original game, choose \u201cApply ROM-hack patch\u201d and pick the same " +
                "patch file: this hack and its save will come back.")
            return
        }
        if (game.isPatched && Upgrade.locked(this)) {
            // ROM hacks are part of the full DS Den. The hack and its own save stay as they are.
            AlertDialog.Builder(this)
                .setTitle("ROM hacks need DS Den")
                .setMessage("${game.name} is a ROM hack. ROM-hack patches are part of the full DS Den. " +
                    "This hack and its save are kept: it plays again as soon as DS Den is on this device.")
                .setCancelable(false)
                .setPositiveButton("See DS Den") { _, _ -> Upgrade.show(this, Upgrade.Feature.ROM_HACKS) { finish() } }
                .setNegativeButton("OK") { _, _ -> finish() }
                .show()
            return
        }
        val fd = library.openRomFd(game)
        if (fd == null) {
            showFatal("The game file couldn't be opened. It may have been moved, renamed or deleted. " +
                "Put it back, or remove this game and add it again.")
            return
        }
        emu = EmulatorThread(
            romFd = fd,
            romName = game.name,
            patchPath = library.patchPath(game)?.absolutePath,
            savePath = library.savePath(game).absolutePath,
            sampleRate = EmulatorThread.outputSampleRate(),
            listener = this
        ).apply {
            soundEnabled = prefs.sound
            onRecorderFailed = { runOnUiThread { recordingFailed() } }
            rewindEnabled = prefs.rewind
            onRewindEmpty = { runOnUiThread { flash("That's as far back as rewind goes") } }
            start()
        }
    }

    // ---------- EmulatorThread.Listener (emulation thread) ----------

    override fun onLoaded() {
        val thread = emu ?: return
        // The cheat list was loaded before the game started, so reading it here is safe.
        if (!Upgrade.locked(this)) applyCheatsNow(thread, cheatSnapshot())
        if (prefs.autoResume) {
            val auto = library.statePath(game, GameLibrary.AUTO_SLOT)
            if (auto.exists() && thread.loadStateNow(auto)) {
                runOnUiThread { flash("Resumed where you left off") }
            }
        }
        runOnUiThread {
            loaded = true
            relayout()
            game.lastPlayed = System.currentTimeMillis()
            library.save()
        }
    }

    override fun onLoadFailed(code: Int) {
        runOnUiThread { showFatal(NativeCore.describeError(code)) }
    }

    override fun onFrame(frame: Bitmap) {
        surface.drawFrame(frame)
    }

    // ---------- layout ----------

    private fun relayout() {
        val w = surface.width
        val h = surface.height
        if (w == 0 || h == 0) return
        val portrait = h >= w
        val topInset = if (portrait) dp(8) + statusInset() else 0
        val reserve = if (portrait) 0 else ControllerView.landscapeSideReserve(w, h, resources.displayMetrics.density)
        val screens = ScreenLayout.compute(w, h, prefs.screensFor(portrait), prefs.swapScreens, topInset, reserve)
        surface.screens = screens
        controls.screens = screens
    }

    private fun swapScreens() {
        prefs.swapScreens = !prefs.swapScreens
        relayout()
        flash(if (prefs.swapScreens) "Screens swapped" else "Screens back to normal")
    }

    private fun pickScreenLayout() {
        val portrait = surface.height >= surface.width
        val current = prefs.screensFor(portrait)
        Menus.show(
            this,
            if (portrait) "Layout when held upright" else "Layout when held sideways",
            "Tap ⇅ to swap the screens · hold ⇅ to open this",
            listOf(MenuSection(null, LayoutMode.values().map { m ->
                MenuItem("", m.title, m.description, selected = m == current,
                    iconView = { ctx -> LayoutPreview(ctx, m, portrait) }) {
                    chooseScope(prefs.screensKey(portrait), m.name, m.title) { prefs.setScreensFor(portrait, m) }
                }
            })),
            onCancel = { closeMenu() }
        )
    }

    private fun applyOrientation() {
        requestedOrientation = when (prefs.orientation) {
            1 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            2 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        }
    }

    private fun statusInset(): Int {
        val insets = window.decorView.rootWindowInsets ?: return 0
        return if (Build.VERSION.SDK_INT >= 30) {
            insets.getInsets(WindowInsets.Type.displayCutout()).top
        } else if (Build.VERSION.SDK_INT >= 28) {
            insets.displayCutout?.safeInsetTop ?: 0
        } else {
            0
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        hideSystemBars()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
        }
    }

    // ---------- lifecycle ----------

    override fun onResume() {
        super.onResume()
        if (Edition.isLite && packageWatch == null) {
            // Installing or removing DS Den while this game is open changes what Lite allows at once.
            val r = object : android.content.BroadcastReceiver() {
                override fun onReceive(c: android.content.Context?, i: Intent?) {
                    if (i?.data?.schemeSpecificPart == Edition.FULL_PACKAGE && !isFinishing && !isDestroyed && ::controls.isInitialized) {
                        Edition.refresh() // never reuse the answer from before the change
                        applySettings()
                    }
                }
            }
            val f = android.content.IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED); addAction(Intent.ACTION_PACKAGE_REPLACED)
                addDataScheme("package")
            }
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(r, f, android.content.Context.RECEIVER_EXPORTED) else registerReceiver(r, f)
            packageWatch = r
        }
        activityResumed = true
        resumedAt = System.currentTimeMillis()
        Edition.refresh() // DS Den may have been installed or removed while we were away
        applySettings()
        if (!menuOpen) resumeCore()
    }

    /** Applies every setting again (after Settings or Game settings changed something). */
    private fun applySettings() {
        // "Reset button layout" in Settings may have cleared the saved layouts.
        if (!controls.editMode) {
            controls.importLayout(true, prefs.layoutPortrait)
            controls.importLayout(false, prefs.layoutLandscape)
        }
        // Settings may have changed while we were away.
        controls.haptics = prefs.haptics
        controls.opacity = prefs.controlsOpacity / 100f
        surface.smooth = prefs.smoothScaling
        applyOrientation()
        emu?.soundEnabled = prefs.sound
        emu?.let { if (it.speed != 1f) it.speed = prefs.fastForwardSpeed }
        updateSpeedUi()
        applySkin()
        val locked = Upgrade.locked(this)
        enforceEdition(locked)
        // DS Den Lite shows the fast-forward and rewind buttons with a lock (they open the upgrade sheet).
        controls.showRewind = locked || (prefs.rewind && (emu?.rewindEnabled ?: false))
        controls.lockFastForward = locked
        controls.lockRewind = locked
        controls.showMic = prefs.showMicButton
        relayout()
    }

    override fun onPause() {
        super.onPause()
        activityResumed = false
        releaseAllInput()
        if (recording != null) stopRecording()
        emu?.setPaused(true)
        recordPlayTime()
        autoSave()
    }

    /** Whether the game was last set up as locked (null before the first check). */
    private var wasLocked: Boolean? = null
    private var countedOpen = false
    private var packageWatch: android.content.BroadcastReceiver? = null

    /**
     * Makes the running game match the edition right now: in DS Den Lite without DS Den, cheats, rewind,
     * fast-forward and recording stop; once DS Den is installed they come back. Runs on every resume and when
     * DS Den is installed or removed while the game is open.
     */
    private fun enforceEdition(locked: Boolean) {
        val thread = emu
        if (locked) {
            thread?.rewinding = false
            if (thread != null && thread.speed != 1f) thread.speed = 1f
            if (recording != null) stopRecording()
            if (::speedPanel.isInitialized && speedPanel.visibility == View.VISIBLE) speedPanel.visibility = View.GONE
        }
        thread?.rewindEnabled = prefs.rewind // false while locked
        val before = wasLocked
        wasLocked = locked
        if (locked && game.isPatched && thread != null && !hackStopped && !isFinishing) {
            // A ROM hack can't keep running in DS Den Lite once DS Den is gone. It stays paused for good (every
            // unpause checks hackStopped) and leaves through the normal exit, which keeps its own save.
            hackStopped = true
            thread.setPaused(true)
            AlertDialog.Builder(this)
                .setTitle("ROM hacks need DS Den")
                .setMessage("DS Den was removed, so this ROM hack can't keep running in DS Den Lite. Its save is kept: " +
                    "it plays again as soon as DS Den is back on this device.")
                .setCancelable(false)
                .setPositiveButton("OK") { _, _ -> exitGame() }
                .show()
            return
        }
        if (before == null || before == locked || thread == null || !loaded) return
        if (locked) {
            thread.post { thread.setCheatsNow(emptyList()) }
            if (menuOpen) closeMenu()
        } else {
            reapplyCheats()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        packageWatch?.let { runCatching { unregisterReceiver(it) } }
        packageWatch = null
        if (isFinishing) com.quillandcell.dsden.data.ReviewPrompt.recordSession(this, sessionSecs)
        if (Build.VERSION.SDK_INT >= 33) {
            (backCallback as? OnBackInvokedCallback)?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
            backCallback = null
        }
        val thread = emu
        emu?.shutdown()
        try {
            emu?.join(3000)
        } catch (_: InterruptedException) {
        }
        emu = null
        // The game counts as open until its emulation thread has really stopped writing.
        if (countedOpen) {
            countedOpen = false
            if (thread != null && thread.isAlive) Thread { runCatching { thread.join() }; LiteMigration.gameClosed() }.start()
            else LiteMigration.gameClosed()
        }
    }

    private fun recordPlayTime() {
        if (resumedAt == 0L || !loaded) return
        val secs = (System.currentTimeMillis() - resumedAt) / 1000
        resumedAt = 0L
        sessionSecs += secs
        val g = library.find(game.id) ?: return
        g.playSeconds += secs
        g.lastPlayed = System.currentTimeMillis()
        library.save()
    }

    private fun autoSave() {
        val thread = emu ?: return
        if (!loaded || !prefs.autoResume) return
        // Runs on the emulation thread without making the screen wait. Commands still queued
        // when the game closes are always run before the game unloads, so it's never skipped.
        thread.post {
            thread.saveStateNow(
                library.statePath(game, GameLibrary.AUTO_SLOT),
                library.thumbPath(game, GameLibrary.AUTO_SLOT)
            )
        }
    }

    private fun showFatal(message: String) {
        if (isFinishing) return
        AlertDialog.Builder(this)
            .setTitle("Can't start ${game.name}")
            .setMessage(message)
            .setCancelable(false)
            .setPositiveButton("OK") { _, _ -> finish() }
            .show()
    }

    // ---------- back / menu ----------

    private fun registerBack() {
        if (Build.VERSION.SDK_INT >= 33) {
            val cb = OnBackInvokedCallback { openMenu() }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
            backCallback = cb
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        openMenu()
    }

    private fun openMenu() {
        if (controls.editMode) {
            finishEditingControls()
            return
        }
        if (menuOpen || !loaded || isFinishing) return
        menuOpen = true
        releaseAllInput()
        emu?.setPaused(true)
        val ff = (emu?.speed ?: 1f) != 1f
        val undo = library.statePath(game, "undo")
        val portrait = surface.height >= surface.width
        val quick = listOf(
            MenuItem("▶", "Resume") { closeMenu() },
            MenuItem("💾", "Save") { showSlots(save = true) },
            MenuItem("📂", "Load") { showSlots(save = false) },
        )
        val play = mutableListOf<MenuItem>()
        // DS Den Lite: one small way to see what the full DS Den adds. Only appears while paused.
        if (Upgrade.locked(this)) play.add(MenuItem("⭐", "Unlock everything", "See what the full DS Den adds", Ui.ACCENT) {
            Upgrade.show(this, null) { closeMenu() }
        })
        if (undo.exists()) play.add(MenuItem("↶", Upgrade.tag(this, "Undo last load"), "Loaded ${ago(undo.lastModified())}", Ui.ACCENT_2) {
            gate(Upgrade.Feature.SAVE_SLOTS) { undoLoad() }
        })
        play.add(MenuItem("⏩", Upgrade.tag(this, if (ff) "Speed: ${speedText(emu?.speed ?: 1f)}" else "Speed: normal"),
            if (ff) "Tap for normal speed" else "Tap for ${speedText(prefs.fastForwardSpeed)}") {
            gate(Upgrade.Feature.FAST_FORWARD) { toggleFastForward(); closeMenu() }
        })
        play.add(MenuItem(if (prefs.sound) "🔊" else "🔇", if (prefs.sound) "Sound on" else "Sound off", "Tap to turn ${if (prefs.sound) "off" else "on"}") {
            prefs.sound = !prefs.sound
            emu?.soundEnabled = prefs.sound
            flash(if (prefs.sound) "Sound on" else "Sound off")
            closeMenu()
        })
        play.add(MenuItem("✨", Upgrade.tag(this, "Cheats"),
            if (cheats.enabledCheats.isNotEmpty() && !Upgrade.locked(this)) "${cheats.enabledCheats.size} turned on" else "Action Replay codes",
            Color.parseColor("#C98BDB")) { gate(Upgrade.Feature.CHEATS) { showCheats() } })
        play.add(MenuItem(if (recording != null) "■" else "●", if (recording != null) "Stop recording" else Upgrade.tag(this, "Record video"),
            if (recording != null) "Saves to Movies/${Ui.APP_NAME}" else "Video with sound", Ui.DANGER) {
            if (recording != null) { stopRecording(); closeMenu() }
            else gate(Upgrade.Feature.RECORDING) { startRecording(); closeMenu() }
        })
        if (emu?.rewindEnabled == true) {
            play.add(MenuItem("🎞", "Instant replay", "Save the last ${prefs.replaySeconds}s as a video", Color.parseColor("#C98BDB")) { saveInstantReplay() })
        } else if (Upgrade.locked(this)) {
            play.add(MenuItem("🎞", Upgrade.tag(this, "Instant replay"), "Save the last moments as a video", Color.parseColor("#C98BDB")) {
                gate(Upgrade.Feature.REWIND) {}
            })
        }
        val view = listOf(
            MenuItem("", "Screen layout", prefs.screensFor(portrait).title,
                iconView = { ctx -> LayoutPreview(ctx, prefs.screensFor(portrait), portrait) }) { pickScreenLayout() },
            MenuItem("⇅", "Swap screens", if (prefs.swapScreens) "Swapped" else "Top screen first", Ui.PATCH) { swapScreens(); closeMenu() },
            MenuItem("🎮", Upgrade.tag(this, "Customize controls"), "Move and resize buttons", Ui.PATCH) {
                gate(Upgrade.Feature.CONTROLS) { startEditingControls() }
            },
            MenuItem("⚙", Upgrade.tag(this, "Game settings"), prefs.ownCount().let { n ->
                if (n > 0) "$n setting${if (n == 1) "" else "s"} just for this game" else "Orientation, layout and more, just for this game"
            }, Ui.PATCH) {
                // The game stays paused while the settings are open, and resumes when they close.
                gate(Upgrade.Feature.GAME_SETTINGS) {
                    GameSettings.show(this, game, onChanged = { applySettings() }, onClose = { closeMenu() })
                }
            },
            MenuItem("⚙", "Settings", null, Ui.TEXT_DIM) {
                menuOpen = false
                startActivity(Intent(this, SettingsActivity::class.java))
            },
        )
        val endItems = listOf(
            MenuItem("↺", "Reset game", "Restart from the beginning", danger = true) { confirmReset() },
            MenuItem("✕", "Exit game", "Progress is saved automatically", danger = true) { exitGame() },
        )
        Menus.show(
            this, game.name, "Paused",
            listOf(MenuSection("Play", play), MenuSection("Screens & controls", view), MenuSection(null, endItems)),
            quick = quick,
            onCancel = { closeMenu() }
        )
    }

    /** A locked DS Den Lite feature picked from the paused menu: the sheet, then back to the game. */
    private fun gate(f: Upgrade.Feature, action: () -> Unit) = Upgrade.run(this, f, onClosed = { closeMenu() }, action = action)

    /** A locked button tapped during play (fast-forward, rewind): pause, show the sheet, resume. */
    private fun lockedFromPlay(f: Upgrade.Feature) {
        if (menuOpen || isFinishing) return
        menuOpen = true
        releaseAllInput()
        emu?.setPaused(true)
        Upgrade.show(this, f) { closeMenu() }
    }

    private fun closeMenu() {
        menuOpen = false
        hideSystemBars()
        resumeCore()
    }

    /** Set once a ROM hack is stopped because DS Den was removed: nothing may unpause it again. */
    private var hackStopped = false

    /** Every unpause goes through here. */
    private fun resumeCore() {
        if (!hackStopped) emu?.setPaused(false)
    }

    private fun confirmReset() {
        AlertDialog.Builder(this)
            .setTitle("Reset game?")
            .setMessage("Anything since your last in-game save or save state will be lost.")
            .setPositiveButton("Reset") { _, _ ->
                emu?.post { emu?.resetNow() }
                closeMenu()
            }
            .setNegativeButton("Cancel") { _, _ -> closeMenu() }
            .setOnCancelListener { closeMenu() }
            .show()
    }

    private fun exitGame() {
        menuOpen = false
        finish() // onPause handles the auto-save
    }

    private fun toggleFastForward() {
        val thread = emu ?: return
        thread.speed = if (thread.speed != 1f) 1f else prefs.fastForwardSpeed
        updateSpeedUi()
        flash(if (thread.speed == 1f) "Normal speed" else "Speed ${speedText(thread.speed)}")
    }

    // ---------- speed slider ----------

    private val speedSteps = floatArrayOf(0.25f, 0.5f, 0.75f, 1f, 1.5f, 2f, 3f, 4f, 6f, 8f, 0f)

    private fun speedText(v: Float): String = when {
        v == 0f -> "Max"
        v == v.toInt().toFloat() -> "${v.toInt()}×"
        else -> "${v}×"
    }

    private fun updateSpeedUi() {
        val sp = emu?.speed ?: 1f
        controls.fastForwardActive = sp != 1f
        controls.fastForwardLabel = if (sp == 0f) "MAX" else speedText(sp)
    }

    private val hideSpeedPanel = Runnable { speedPanel.visibility = View.GONE }

    private fun buildSpeedPanel(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = Ui.rounded(Color.argb(235, 22, 27, 61), dp(18).toFloat())
        setPadding(dp(18), dp(14), dp(18), dp(10))
        visibility = View.GONE
        elevation = dp(8).toFloat()
        isClickable = true // keep taps from reaching the game controls underneath

        speedLabel = Ui.text(context, "Speed", 16f, Ui.TEXT, bold = true).apply { gravity = Gravity.CENTER }
        addView(speedLabel, LinearLayout.LayoutParams(-1, -2))
        val ends = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        ends.addView(Ui.text(context, "🐢 Slower", 12f, Ui.TEXT_DIM), LinearLayout.LayoutParams(0, -2, 1f))
        ends.addView(Ui.text(context, "Faster 🐇", 12f, Ui.TEXT_DIM))
        speedBar = android.widget.SeekBar(context).apply {
            max = speedSteps.size - 1
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar?, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    if (Upgrade.locked(context)) { speedPanel.visibility = View.GONE; return }
                    val v = speedSteps[p]
                    emu?.speed = v
                    if (v != 1f) prefs.fastForwardSpeed = v
                    speedLabel.text = if (v == 1f) "Speed: normal" else "Speed: ${speedText(v)}"
                    updateSpeedUi()
                    scheduleSpeedHide()
                }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar?) { removeCallbacks(hideSpeedPanel) }
                override fun onStopTrackingTouch(sb: android.widget.SeekBar?) { scheduleSpeedHide() }
            })
        }
        addView(speedBar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        addView(ends, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
        val buttons = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        buttons.addView(Ui.text(context, "Normal speed", 14f, Ui.ACCENT_2, bold = true).apply {
            setPadding(dp(12), dp(10), dp(12), dp(6))
            setOnClickListener {
                emu?.speed = 1f
                speedBar.progress = speedSteps.indexOfFirst { it == 1f }
                speedLabel.text = "Speed: normal"
                updateSpeedUi()
                scheduleSpeedHide()
            }
        })
        buttons.addView(Ui.text(context, "Done", 14f, Ui.ACCENT, bold = true).apply {
            setPadding(dp(12), dp(10), dp(4), dp(6))
            setOnClickListener { speedPanel.visibility = View.GONE }
        })
        addView(buttons, LinearLayout.LayoutParams(-1, -2))
        val note = Ui.text(context, "Sound plays at normal speed only.", 11f, Ui.TEXT_DIM).apply { gravity = Gravity.CENTER }
        addView(note, LinearLayout.LayoutParams(-1, -2))
    }

    private fun scheduleSpeedHide() {
        speedPanel.removeCallbacks(hideSpeedPanel)
        speedPanel.postDelayed(hideSpeedPanel, 3500)
    }

    private fun showSpeedPanel() {
        val sp = emu?.speed ?: 1f
        val current = if (sp != 1f) sp else prefs.fastForwardSpeed
        var idx = speedSteps.indexOfFirst { it == current }
        if (idx < 0) idx = speedSteps.indexOfFirst { it == 3f }
        // Opening the slider jumps straight to the chosen speed.
        emu?.speed = speedSteps[idx]
        speedBar.progress = idx
        speedLabel.text = if (speedSteps[idx] == 1f) "Speed: normal" else "Speed: ${speedText(speedSteps[idx])}"
        updateSpeedUi()
        speedPanel.visibility = View.VISIBLE
        scheduleSpeedHide()
    }

    // ---------- screen recording ----------

    private val recTicker = object : Runnable {
        override fun run() {
            val rec = recording ?: return
            val s = rec.seconds
            recBadge.text = "● REC %d:%02d".format(s / 60, s % 60)
            recBadge.postDelayed(this, 500)
        }
    }

    private fun startRecording() {
        val thread = emu ?: return
        if (recording != null) return
        if (startingRecording) return
        startingRecording = true
        val file = java.io.File(cacheDir, "recording-${System.currentTimeMillis()}.mp4")
        // Setting up the hardware encoder can take a moment; do it off the main thread.
        Thread {
            val rec = try {
                GameRecorder(NativeCore.FRAME_W, NativeCore.FRAME_H, thread.outputRate, thread.fps, file)
            } catch (e: Exception) {
                null
            }
            runOnUiThread {
                startingRecording = false
                if (rec == null) {
                    if (!isDestroyed) flash("This phone's video encoder isn't available")
                    return@runOnUiThread
                }
                if (isFinishing || isDestroyed || !activityResumed || emu !== thread) {
                    rec.abandon()
                    return@runOnUiThread
                }
                recording = rec
                thread.post { thread.recorder = rec }
                recBadge.visibility = View.VISIBLE
                recBadge.post(recTicker)
                flash("Recording. Tap the red badge to stop.")
            }
        }.start()
    }

    private fun stopRecording() {
        val thread = emu
        val rec = recording ?: return
        recording = null
        recBadge.removeCallbacks(recTicker)
        recBadge.visibility = View.GONE
        if (thread == null) {
            rec.abandon(); return
        }
        // Detach and finish the file on the emulation thread (the encoders belong to it).
        thread.post {
            thread.recorder = null
            val ok = rec.finish()
            Thread {
                val uri = if (ok) saveToGallery(rec.outFile, isReplay = false) else null
                rec.outFile.delete()
                runOnUiThread { onRecordingSaved(uri) }
            }.start()
        }
    }

    private fun recordingFailed() {
        recording = null
        recBadge.removeCallbacks(recTicker)
        recBadge.visibility = View.GONE
        flash("Recording stopped: the video encoder hit an error")
    }

    /** Copies the finished MP4 into the gallery (Movies/DS Den) and the in-app library. */
    private fun saveToGallery(file: java.io.File, isReplay: Boolean): android.net.Uri? {
        val label = java.text.SimpleDateFormat("yyyy-MM-dd HH.mm.ss", java.util.Locale.US).format(Date())
        return com.quillandcell.dsden.data.RecordingStore(applicationContext).add(file, game, isReplay, label)
    }

    private fun onRecordingSaved(uri: android.net.Uri?, isReplay: Boolean = false) {
        if (isFinishing || isDestroyed || !activityResumed) {
            // Saved while the app was in the background: just say so; no pop-up, no unpausing.
            Toast.makeText(applicationContext,
                if (uri != null) "Saved to Recordings" else "Couldn't save the recording", Toast.LENGTH_LONG).show()
            return
        }
        if (uri == null) {
            flash(if (isReplay) "Couldn't save the replay" else "Couldn't save the recording")
            // The replay paused the game; don't leave it frozen.
            if (!menuOpen) resumeCore()
            return
        }
        val wasMenu = menuOpen
        if (!wasMenu) {
            menuOpen = true
            emu?.setPaused(true)
        }
        val b = AlertDialog.Builder(this)
            .setTitle(if (isReplay) "Replay saved" else "Recording saved")
            .setMessage("Watch it any time from 🎬 Recordings in your library. It's also in your gallery under Movies/${Ui.APP_NAME}.")
            .setPositiveButton("Watch") { _, _ ->
                menuOpen = false
                startActivity(Intent(this, PlayerActivity::class.java)
                    .putExtra(PlayerActivity.EXTRA_URI, uri.toString())
                    .putExtra(PlayerActivity.EXTRA_TITLE, game.name + if (isReplay) " replay" else ""))
            }
            .setNegativeButton("Keep playing") { _, _ -> closeMenu() }
            .setOnCancelListener { closeMenu() }
        if (Build.VERSION.SDK_INT >= 29) {
            b.setNeutralButton("Share") { _, _ ->
                closeMenu()
                startActivity(Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                    "Share video"
                ))
            }
        }
        b.show()
    }

    // ---------- rewind ----------

    private fun rewindJump() {
        val thread = emu ?: return
        val want = prefs.rewindTapSeconds
        thread.post {
            val got = thread.jumpBackNow(want)
            runOnUiThread {
                flash(when {
                    got <= 0.0 -> "Nothing to rewind yet"
                    got < want - 1 -> "⟲ Back ${got.toInt()}s (that's all the history so far)"
                    else -> "⟲ Back ${want}s"
                })
            }
        }
    }

    // ---------- instant replay ----------

    private fun saveInstantReplay() {
        val thread = emu ?: return
        val available = thread.replaySecondsAvailable
        if (available < 1.0) {
            flash("Play a little longer first: nothing to replay yet")
            closeMenu()
            return
        }
        val seconds = prefs.replaySeconds
        val bar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            setPadding(dp(24), dp(16), dp(24), dp(16))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Saving instant replay…")
            .setMessage("The last ${minOf(seconds.toDouble(), available).toInt()} seconds")
            .setView(bar)
            .setCancelable(false)
            .show()
        val out = java.io.File(cacheDir, "replay-${System.currentTimeMillis()}.mp4")
        val scratch = java.io.File(cacheDir, "replay-scratch.ss")
        thread.post {
            val ok = thread.saveReplayNow(seconds, out, scratch) { f ->
                runOnUiThread { bar.progress = (f * 100).toInt() }
            }
            Thread {
                val uri = if (ok) saveToGallery(out, isReplay = true) else null
                out.delete()
                runOnUiThread {
                    if (!isDestroyed) dialog.dismiss()
                    menuOpen = false
                    onRecordingSaved(uri, isReplay = true)
                }
            }.start()
        }
    }

    private fun ago(time: Long): String {
        val mins = (System.currentTimeMillis() - time) / 60_000
        return when {
            mins < 1 -> "just now"
            mins < 60 -> "$mins min ago"
            mins < 60 * 24 -> "${mins / 60} hr ago"
            else -> "${mins / (60 * 24)} days ago"
        }
    }

    private fun undoLoad() {
        val thread = emu ?: return
        val undo = library.statePath(game, "undo")
        thread.post {
            val ok = thread.undoLoadNow(undo)
            runOnUiThread { flash(if (ok) "Undone: back where you were" else "Nothing to undo") }
        }
        closeMenu()
    }

    // ---------- cheats ----------

    /**
     * Must run on the emulation thread. The cheat list belongs to the main thread (the player
     * edits it there), so we work from a copy of the codes and report results back to it.
     */
    private fun applyCheatsNow(thread: EmulatorThread, codes: List<Pair<Cheat, String>>, after: (() -> Unit)? = null) {
        val valid = thread.setCheatsNow(codes.map { it.second })
        runOnUiThread {
            var changed = false
            codes.forEachIndexed { i, (c, _) ->
                val v = valid.getOrElse(i) { false }
                if (c.valid != v) { c.valid = v; changed = true }
            }
            if (changed) cheats.save()
            after?.invoke()
        }
    }

    /** Main thread: snapshot of the enabled cheats and their codes. */
    private fun cheatSnapshot() = cheats.enabledCheats.map { it to it.code }

    private fun reapplyCheats(after: (() -> Unit)? = null) {
        val thread = emu ?: return
        val codes = if (Upgrade.locked(this)) emptyList() else cheatSnapshot()
        thread.post { applyCheatsNow(thread, codes, after) }
    }

    private fun showCheats() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), dp(8))
        }
        var dialog: AlertDialog? = null
        if (cheats.cheats.isEmpty()) {
            box.addView(Ui.text(this,
                "No cheats yet. Tap “Add cheat” and paste an Action Replay DS code.",
                14f, Ui.TEXT_DIM).apply { setPadding(0, dp(8), 0, dp(8)) })
        }
        for (c in cheats.cheats) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(8), dp(8), dp(8))
                background = Ui.rounded(Ui.SURFACE_2, dp(10).toFloat())
            }
            val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(Ui.text(this, c.name, 15f, Ui.TEXT, bold = true))
            val firstLine = c.code.lineSequence().firstOrNull { it.isNotBlank() } ?: ""
            texts.addView(Ui.text(this,
                if (!c.valid && c.enabled) "⚠ Code not recognized" else firstLine + if (c.code.lines().count { it.isNotBlank() } > 1) " …" else "",
                12f, if (!c.valid && c.enabled) Ui.DANGER else Ui.TEXT_DIM).apply {
                typeface = android.graphics.Typeface.MONOSPACE; setSingleLine(true)
            })
            row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            @Suppress("DEPRECATION")
            val sw = android.widget.Switch(this).apply { isChecked = c.enabled }
            sw.setOnCheckedChangeListener { _, on ->
                c.enabled = on
                cheats.save()
                reapplyCheats()
            }
            row.addView(sw)
            row.setOnClickListener { dialog?.dismiss(); editCheat(c) }
            box.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        box.addView(Ui.text(this, "Tap a cheat to edit it. Some codes only take effect after Reset game.", 12f, Ui.TEXT_DIM)
            .apply { setPadding(0, dp(14), 0, 0) })
        dialog = AlertDialog.Builder(this)
            .setTitle("Cheats")
            .setView(android.widget.ScrollView(this).apply { addView(box) })
            .setPositiveButton("Add cheat") { _, _ -> editCheat(null) }
            .setNegativeButton("Close") { _, _ -> closeMenu() }
            .setOnCancelListener { closeMenu() }
            .show()
    }

    private fun editCheat(existing: com.quillandcell.dsden.data.Cheat?) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val name = android.widget.EditText(this).apply {
            hint = "Name (e.g. Infinite money)"
            setSingleLine(true)
            setText(existing?.name ?: "")
        }
        val code = android.widget.EditText(this).apply {
            hint = "Code, one line per pair\ne.g. 02123456 000003E7"
            typeface = android.graphics.Typeface.MONOSPACE
            minLines = 3
            maxLines = 8
            gravity = Gravity.TOP
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setText(existing?.code ?: "")
        }
        box.addView(name)
        box.addView(code)
        val b = AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Add cheat" else "Edit cheat")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val n = name.text.toString().trim().ifEmpty { "Cheat ${cheats.cheats.size + 1}" }
                val cd = code.text.toString().trim()
                if (cd.isEmpty()) { showCheats(); return@setPositiveButton }
                val c = existing ?: com.quillandcell.dsden.data.Cheat(n, cd).also { cheats.cheats.add(it) }
                c.name = n; c.code = cd; c.enabled = true
                cheats.save()
                reapplyCheats {
                    if (!c.valid) flash("That code wasn't recognized. Check it for typos.")
                    else flash("Cheat on: ${c.name}")
                    showCheats()
                }
            }
            .setNegativeButton("Cancel") { _, _ -> showCheats() }
            .setOnCancelListener { showCheats() }
        if (existing != null) {
            b.setNeutralButton("Delete") { _, _ ->
                cheats.cheats.remove(existing)
                cheats.save()
                reapplyCheats { showCheats() }
            }
        }
        b.show()
    }

    // ---------- control layout editor & themes ----------

    private fun applySkin() {
        val skin = com.quillandcell.dsden.ui.ControlSkins.get(prefs.controlSkin)
        controls.skin = skin
        surface.fillColor = skin.background
        root.setBackgroundColor(skin.background)
    }

    private fun buildEditBar(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        background = Ui.rounded(Color.argb(240, 22, 27, 61), dp(18).toFloat())
        setPadding(dp(14), dp(12), dp(14), dp(10))
        elevation = dp(10).toFloat()
        visibility = View.GONE
        isClickable = true
        addView(Ui.text(context, "Customize controls", 16f, Ui.TEXT, bold = true))
        editLabel = Ui.text(context, "Drag any button · tap one to resize it", 13f, Ui.TEXT_DIM).apply {
            setPadding(0, dp(4), 0, dp(8))
        }
        addView(editLabel)
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        fun chip(text: String, color: Int = Ui.SURFACE_2, textColor: Int = Ui.TEXT, onClick: () -> Unit) =
            Ui.text(context, text, 15f, textColor, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(14), dp(8), dp(14), dp(8))
                Ui.ripple(this, color, dp(16).toFloat())
                setOnClickListener { onClick() }
                row.addView(this, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
            }
        chip("−") { controls.adjustSize(0.9f) }
        chip("+") { controls.adjustSize(1.1f) }
        chip("Theme") {
            prefs.controlSkin = (prefs.controlSkin + 1) % com.quillandcell.dsden.ui.ControlSkins.ALL.size
            applySkin()
            flash("Theme: ${com.quillandcell.dsden.ui.ControlSkins.get(prefs.controlSkin).name}")
        }
        chip("Reset") { controls.resetLayout() }
        chip("Done", Ui.ACCENT, Ui.ON_ACCENT) { finishEditingControls() }
        addView(row)
        addView(Ui.text(context, "Tip: with nothing selected, − and + resize every button.", 11f, Ui.TEXT_DIM).apply {
            setPadding(0, dp(8), 0, 0)
        })
    }

    private fun startEditingControls() {
        menuOpen = true // keep the game paused
        emu?.setPaused(true)
        controls.editMode = true
        editBar.visibility = View.VISIBLE
    }

    private fun finishEditingControls() {
        controls.editMode = false
        editBar.visibility = View.GONE
        prefs.layoutPortrait = controls.exportLayout(true)
        prefs.layoutLandscape = controls.exportLayout(false)
        flash("Controls saved")
        closeMenu()
    }

    /** Save/load slot picker: a scrolling grid of all slots with screenshots and times. */
    private fun showSlots(save: Boolean) {
        val df = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        val slots = (1..GameLibrary.STATE_SLOTS).map { it.toString() }
        val newest = slots.filter { library.statePath(game, it).exists() }
            .maxByOrNull { library.statePath(game, it).lastModified() }
        val thumbs = HashMap<String, Bitmap?>()
        val loadingThumbs = HashSet<String>()
        // One background thread decodes the slot pictures in turn (not one thread per slot).
        val decoder = java.util.concurrent.Executors.newSingleThreadExecutor()
        var dialog: AlertDialog? = null

        val grid = GridView(this).apply {
            // 2 slots per row on a phone held upright, 3 when sideways or on tablets.
            numColumns = if (resources.configuration.screenWidthDp < 600) 2 else 3
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            horizontalSpacing = dp(10)
            verticalSpacing = dp(10)
            setPadding(dp(20), dp(8), dp(20), dp(8))
            clipToPadding = false
            isVerticalScrollBarEnabled = true
            isFastScrollEnabled = true
        }
        grid.adapter = object : BaseAdapter() {
            override fun getCount() = slots.size
            override fun getItem(position: Int) = slots[position]
            override fun getItemId(position: Int) = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val slot = slots[position]
                val state = library.statePath(game, slot)
                val exists = state.exists()
                val cell = LinearLayout(this@EmulatorActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                    background = Ui.rounded(
                        Ui.SURFACE_2, dp(12).toFloat(),
                        if (slot == newest) Ui.ACCENT else 0, if (slot == newest) dp(2) else 0
                    )
                    alpha = if (!save && !exists) 0.4f else 1f
                }
                // One DS screen (4:3): the slot picture shows the top screen, with no black bars.
                val image = object : ImageView(this@EmulatorActivity) {
                    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                        val w = MeasureSpec.getSize(widthMeasureSpec)
                        setMeasuredDimension(w, w * 3 / 4)
                    }
                }.apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = Ui.rounded(Ui.BG, dp(8).toFloat())
                    clipToOutline = true
                }
                if (exists) {
                    if (thumbs.containsKey(slot)) {
                        thumbs[slot]?.let { image.setImageDrawable(BitmapDrawable(resources, it).apply { isFilterBitmap = false }) }
                    } else if (loadingThumbs.add(slot)) {
                        // Decode the screenshot off the main thread, then redraw the grid.
                        if (!decoder.isShutdown) decoder.execute {
                            val bmp = library.thumbPath(game, slot).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.absolutePath) }
                                ?.let { full -> if (full.height > full.width) Bitmap.createBitmap(full, 0, 0, full.width, full.height / 2) else full }
                            runOnUiThread {
                                thumbs[slot] = bmp
                                loadingThumbs.remove(slot)
                                if (dialog?.isShowing == true) (grid.adapter as? BaseAdapter)?.notifyDataSetChanged()
                            }
                        }
                    }
                }
                if (!exists) image.setImageDrawable(null)
                cell.addView(image, LinearLayout.LayoutParams(-1, -2))
                val slotLocked = slot != "1" && Upgrade.locked(this@EmulatorActivity)
                if (slotLocked) cell.alpha = 0.55f
                cell.addView(Ui.text(this@EmulatorActivity, "Slot $slot" + (if (slotLocked) "  ${Upgrade.LOCK}" else "") + if (slot == newest) "  •  latest" else "", 14f,
                    if (slot == newest) Ui.ACCENT else Ui.TEXT, bold = true).apply { setPadding(0, dp(6), 0, 0); setSingleLine(true) })
                cell.addView(Ui.text(this@EmulatorActivity,
                    if (exists) df.format(Date(state.lastModified())) else "Empty", 12f, Ui.TEXT_DIM).apply { setSingleLine(true) })
                return cell
            }
        }
        grid.setOnItemClickListener { _, _, position, _ ->
            val slot = slots[position]
            val state = library.statePath(game, slot)
            val thumb = library.thumbPath(game, slot)
            if (slot != "1" && Upgrade.locked(this)) {
                // DS Den Lite: one save-state slot; the others open the upgrade sheet.
                dialog?.dismiss()
                Upgrade.show(this, Upgrade.Feature.SAVE_SLOTS) { closeMenu() }
                return@setOnItemClickListener
            }
            if (!save && !state.exists()) return@setOnItemClickListener
            val thread = emu ?: return@setOnItemClickListener
            dialog?.dismiss()
            if (save) {
                val doSave = {
                    thread.post {
                        val ok = thread.saveStateNow(state, thumb)
                        runOnUiThread { flash(if (ok) "Saved to slot $slot" else "Save failed") }
                    }
                    closeMenu()
                }
                if (state.exists()) {
                    AlertDialog.Builder(this)
                        .setTitle("Overwrite slot $slot?")
                        .setMessage("It was saved ${ago(state.lastModified())}.")
                        .setPositiveButton("Overwrite") { _, _ ->
                            // Checked again: DS Den may have been removed while this was open.
                            if (slot != "1" && Upgrade.locked(this)) Upgrade.show(this, Upgrade.Feature.SAVE_SLOTS) { closeMenu() }
                            else doSave()
                        }
                        .setNegativeButton("Cancel") { _, _ -> closeMenu() }
                        .setOnCancelListener { closeMenu() }
                        .show()
                } else {
                    doSave()
                }
            } else {
                // The moment before loading is kept, so a mistaken load can be undone.
                val undo = library.statePath(game, "undo")
                thread.post {
                    val ok = thread.loadStateNow(state, undo)
                    runOnUiThread { flash(if (ok) "Loaded slot $slot · Undo is in the menu" else "Couldn't load slot $slot") }
                }
                closeMenu()
            }
        }
        // Open scrolled to the most recent save so it's one tap away.
        newest?.let { n -> grid.post { grid.setSelection((n.toInt() - 1).coerceAtLeast(0)) } }

        dialog = AlertDialog.Builder(this)
            .setTitle(if (save) "Save state" else "Load state")
            .setView(grid)
            .setNegativeButton("Cancel") { _, _ -> closeMenu() }
            .setOnCancelListener { closeMenu() }
            .setOnDismissListener { decoder.shutdownNow() }
            .show()
    }

    private val hideFlash = Runnable { toastView.visibility = View.GONE }

    /**
     * An in-game change to a setting a game can have its own value for: if this game already has
     * its own, change that; otherwise ask whether it's for this game only or for all games.
     */
    private fun chooseScope(key: String, value: Any, label: String, setForAll: () -> Unit) {
        fun done() { relayout(); flash(label); closeMenu() }
        if (prefs.hasOwn(key)) { prefs.setOwn(key, value); done(); return }
        if (Upgrade.locked(this)) { setForAll(); done(); return } // no per-game settings in Lite
        Menus.list(this, label, "Use this for…", listOf(
            MenuItem("🎮", "This game only", game.name, Ui.ACCENT) { prefs.setOwn(key, value); done() },
            MenuItem("🌐", "All games", "Changes it in Settings too", Ui.PATCH) { setForAll(); done() }
        ), onCancel = { closeMenu() })
    }

    private fun flash(message: String) {
        toastView.text = message
        toastView.visibility = View.VISIBLE
        toastView.removeCallbacks(hideFlash)
        toastView.postDelayed(hideFlash, 1600)
    }

    // ---------- physical controllers & keyboards ----------

    private fun pushKeys() {
        emu?.keys = touchKeys or padKeys or axisKeys
    }

    /** Lets go of every button, touch and gamepad alike (menu opening, app going to the background). */
    private fun releaseAllInput() {
        controls.releaseAll()
        heldKeyCodes.clear()
        touchKeys = 0
        padKeys = 0
        axisKeys = 0
        emu?.micBlowing = false
        pushKeys()
    }

    private fun keyFor(keyCode: Int): Int = when (keyCode) {
        // Buttons match by position, like a real DS: right = A, bottom = B, top = X, left = Y.
        KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_X -> NativeCore.KEY_A
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_Z -> NativeCore.KEY_B
        KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_S -> NativeCore.KEY_X
        KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_A -> NativeCore.KEY_Y
        KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_Q -> NativeCore.KEY_L
        KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_W -> NativeCore.KEY_R
        KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_ENTER -> NativeCore.KEY_START
        KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_SHIFT_RIGHT -> NativeCore.KEY_SELECT
        KeyEvent.KEYCODE_DPAD_UP -> NativeCore.KEY_UP
        KeyEvent.KEYCODE_DPAD_DOWN -> NativeCore.KEY_DOWN
        KeyEvent.KEYCODE_DPAD_LEFT -> NativeCore.KEY_LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> NativeCore.KEY_RIGHT
        else -> 0
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (menuOpen) return super.dispatchKeyEvent(event)
        val code = event.keyCode
        if (code == KeyEvent.KEYCODE_BUTTON_MODE || code == KeyEvent.KEYCODE_ESCAPE ||
            code == KeyEvent.KEYCODE_BUTTON_THUMBL
        ) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) openMenu()
            return true
        }
        if (code == KeyEvent.KEYCODE_BUTTON_THUMBR || code == KeyEvent.KEYCODE_TAB) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (Upgrade.locked(this)) lockedFromPlay(Upgrade.Feature.FAST_FORWARD) else toggleFastForward()
            }
            return true
        }
        val bit = keyFor(code)
        if (bit == 0) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN) heldKeyCodes.add(code) else heldKeyCodes.remove(code)
        // Rebuild from every held key: releasing L1 mustn't let go of L while L2 is still held.
        padKeys = heldKeyCodes.fold(0) { m, c -> m or keyFor(c) }
        pushKeys()
        noteGamepad(event.source)
        return true
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        val src = event.source
        if (!menuOpen && (src and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK) &&
            event.action == MotionEvent.ACTION_MOVE
        ) {
            val x = pick(event.getAxisValue(MotionEvent.AXIS_X), event.getAxisValue(MotionEvent.AXIS_HAT_X))
            val y = pick(event.getAxisValue(MotionEvent.AXIS_Y), event.getAxisValue(MotionEvent.AXIS_HAT_Y))
            var mask = 0
            if (x < -0.5f) mask = mask or NativeCore.KEY_LEFT
            if (x > 0.5f) mask = mask or NativeCore.KEY_RIGHT
            if (y < -0.5f) mask = mask or NativeCore.KEY_UP
            if (y > 0.5f) mask = mask or NativeCore.KEY_DOWN
            if (event.getAxisValue(MotionEvent.AXIS_LTRIGGER) > 0.5f) mask = mask or NativeCore.KEY_L
            if (event.getAxisValue(MotionEvent.AXIS_RTRIGGER) > 0.5f) mask = mask or NativeCore.KEY_R
            axisKeys = mask
            pushKeys()
            noteGamepad(src)
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    private fun pick(stick: Float, hat: Float) = if (kotlin.math.abs(hat) > kotlin.math.abs(stick)) hat else stick

    private fun noteGamepad(source: Int) {
        val isPad = (source and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD) ||
            (source and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK)
        if (isPad && prefs.hideControlsWithGamepad && controls.buttonsActive) {
            controls.buttonsActive = false
            flash("Controller detected. The bottom screen still works by touch; tap elsewhere to show the buttons.")
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!controls.buttonsActive && !controls.editMode && ev.actionMasked == MotionEvent.ACTION_DOWN) {
            // The stylus keeps working with the buttons hidden; a tap anywhere else brings them back.
            val bottom = controls.screens.bottom
            if (bottom == null || !bottom.contains(ev.x.toInt(), ev.y.toInt())) {
                controls.buttonsActive = true
                return true
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    companion object {
        const val EXTRA_GAME_ID = "gameId"

        fun start(context: Context, game: Game) {
            context.startActivity(Intent(context, EmulatorActivity::class.java).putExtra(EXTRA_GAME_ID, game.id))
        }
    }
}
