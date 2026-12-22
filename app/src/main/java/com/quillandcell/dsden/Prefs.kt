package com.quillandcell.dsden

import android.content.Context
import android.content.SharedPreferences
import com.quillandcell.dsden.ui.LayoutMode

/** All user settings in one place. */
class Prefs(context: Context) {
    private val sp: SharedPreferences =
        context.getSharedPreferences("dsden_settings", Context.MODE_PRIVATE)

    var sound: Boolean
        get() = sp.getBoolean("sound", true)
        set(v) = sp.edit().putBoolean("sound", v).apply()

    /** The in-game MIC button (only a few games use the microphone). */
    var showMicButton: Boolean
        get() = sp.getBoolean("showMic", true)
        set(v) = sp.edit().putBoolean("showMic", v).apply()

    /** The two demo games are put in the library once, on first launch. */
    var demosAdded: Boolean
        get() = sp.getBoolean("demosAdded", false)
        set(v) = sp.edit().putBoolean("demosAdded", v).apply()

    var haptics: Boolean
        get() = sp.getBoolean("haptics", true)
        set(v) = sp.edit().putBoolean("haptics", v).apply()

    var smoothScaling: Boolean
        get() = sp.getBoolean("smooth", false)
        set(v) = sp.edit().putBoolean("smooth", v).apply()

    /** 20..100 */
    var controlsOpacity: Int
        get() = sp.getInt("opacity", 70)
        set(v) = sp.edit().putInt("opacity", v.coerceIn(20, 100)).apply()

    /** Speed used when the fast-forward button is on: e.g. 0.5, 2, 3, 8, or 0 for unlimited. */
    var fastForwardSpeed: Float
        get() = sp.getFloat("ffSpeedX", 3f)
        set(v) = sp.edit().putFloat("ffSpeedX", v).apply()

    var autoResume: Boolean
        get() = sp.getBoolean("autoResume", true)
        set(v) = sp.edit().putBoolean("autoResume", v).apply()

    var hideControlsWithGamepad: Boolean
        get() = sp.getBoolean("hidePad", true)
        set(v) = sp.edit().putBoolean("hidePad", v).apply()

    /** 0 = auto-rotate, 1 = portrait, 2 = landscape */
    var orientation: Int
        get() = sp.getInt("orientation", 0)
        set(v) = sp.edit().putInt("orientation", v).apply()

    /** How the two DS screens are arranged, chosen separately for portrait and landscape. */
    fun screensFor(portrait: Boolean): LayoutMode {
        val default = if (portrait) LayoutMode.STACKED else LayoutMode.SIDE_BY_SIDE
        return runCatching { LayoutMode.valueOf(sp.getString(screensKey(portrait), default.name)!!) }.getOrDefault(default)
    }

    fun setScreensFor(portrait: Boolean, mode: LayoutMode) =
        sp.edit().putString(screensKey(portrait), mode.name).apply()

    private fun screensKey(portrait: Boolean) = if (portrait) "screensPortrait" else "screensLandscape"

    /** Show the bottom screen where the top one normally goes (and vice versa). */
    var swapScreens: Boolean
        get() = sp.getBoolean("swap", false)
        set(v) = sp.edit().putBoolean("swap", v).apply()

    /** Persisted tree URIs of the auto-scanned game folders. */
    var romFolders: List<String>
        get() = (sp.getString("romFolders", null) ?: "").split("\n").filter { it.isNotBlank() }
        set(v) = sp.edit().putString("romFolders", v.distinct().joinToString("\n")).apply()

    /** Library tab: "All" or "Hacks". */
    var libraryTab: String
        get() = sp.getString("tab", "All") ?: "All"
        set(v) = sp.edit().putString("tab", v).apply()

    /** Hold-to-rewind button and history recording. */
    var rewind: Boolean
        get() = sp.getBoolean("rewind", true)
        set(v) = sp.edit().putBoolean("rewind", v).apply()

    /** How far a quick tap on the rewind button jumps back, in seconds (10-60). */
    var rewindTapSeconds: Int
        get() = sp.getInt("rewindTap", 10)
        set(v) = sp.edit().putInt("rewindTap", v.coerceIn(10, 60)).apply()

    /** Length of an instant replay in seconds (history holds about 65). */
    var replaySeconds: Int
        get() = sp.getInt("replaySecs", 30)
        set(v) = sp.edit().putInt("replaySecs", v).apply()

    /** Index into ControlSkins.ALL. */
    var controlSkin: Int
        get() = sp.getInt("skin", 0)
        set(v) = sp.edit().putInt("skin", v).apply()

    /** Custom button positions/sizes (JSON), one per orientation. */
    var layoutPortrait: String?
        get() = sp.getString("layoutP", null)
        set(v) = sp.edit().putString("layoutP", v).apply()

    var layoutLandscape: String?
        get() = sp.getString("layoutL", null)
        set(v) = sp.edit().putString("layoutL", v).apply()

    /** 0 = recently played, 1 = A–Z, 2 = most played, 3 = recently added */
    var librarySort: Int
        get() = sp.getInt("sort", 0).coerceIn(0, 3)
        set(v) = sp.edit().putInt("sort", v).apply()

    /** Library layout: 0 = grid of cover tiles, 1 = list. */
    var libraryView: Int
        get() = sp.getInt("libView", 0)
        set(v) = sp.edit().putInt("libView", v).apply()

    /** Download box art for games (the only thing the app uses the network for). */
    var coverDownloads: Boolean
        get() = sp.getBoolean("coverDl", true)
        set(v) = sp.edit().putBoolean("coverDl", v).apply()

    /** The one-time "Download cover art?" question has been answered. */
    var coverPromptShown: Boolean
        get() = sp.getBoolean("coverAsked", false)
        set(v) = sp.edit().putBoolean("coverAsked", v).apply()
}
