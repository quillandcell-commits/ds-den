package com.quillandcell.dsden

import android.content.Context
import android.content.SharedPreferences
import com.quillandcell.dsden.ui.LayoutMode

/**
 * All user settings in one place.
 *
 * With a [gameId], the settings in [PER_GAME] are read from that game's own choice when it has one
 * ("Game settings…"), and otherwise from the global setting. Writing one of them changes the game's
 * own choice if it has one, else the global setting. Everything else is always global.
 */
class Prefs(context: Context, val gameId: String? = null) {
    private val sp: SharedPreferences =
        context.getSharedPreferences("dsden_settings", Context.MODE_PRIVATE)

    private val appContext = context.applicationContext

    /** DS Den Lite without the unlock: locked features keep their default values. Read fresh each time. */
    private val locked: Boolean get() = Edition.isLocked(appContext)

    companion object {
        const val K_ORIENTATION = "orientation"
        const val K_SCREENS_P = "screensPortrait"
        const val K_SCREENS_L = "screensLandscape"
        const val K_SWAP = "swap"
        const val K_SMOOTH = "smooth"
        const val K_FF = "ffSpeedX"
        const val K_SKIN = "skin"
        const val K_OPACITY = "opacity"
        const val K_RESUME = "autoResume"
        /** The settings a game can have its own value for. */
        val PER_GAME = listOf(K_ORIENTATION, K_SCREENS_P, K_SCREENS_L, K_SWAP, K_SMOOTH, K_FF, K_SKIN, K_OPACITY, K_RESUME)
    }

    private fun gameKey(id: String, key: String) = "g:$id:$key"
    /** The key to read and write: the game's own if it has one, else the global one. */
    private fun rk(key: String): String =
        if (gameId != null && !locked && key in PER_GAME && sp.contains(gameKey(gameId, key))) gameKey(gameId, key) else key

    /** True if this game has its own value for [key]. */
    fun hasOwn(key: String) = gameId != null && !locked && sp.contains(gameKey(gameId, key))

    /** Number of settings this game has its own value for. */
    fun ownCount() = if (gameId == null || locked) 0 else PER_GAME.count { sp.contains(gameKey(gameId, it)) }

    /** Gives this game its own value for [key] (Boolean, Int, Float or String), or removes it with null. */
    fun setOwn(key: String, value: Any?) {
        val id = gameId ?: return
        val e = sp.edit()
        when (value) {
            null -> e.remove(gameKey(id, key))
            is Boolean -> e.putBoolean(gameKey(id, key), value)
            is Int -> e.putInt(gameKey(id, key), value)
            is Float -> e.putFloat(gameKey(id, key), value)
            is String -> e.putString(gameKey(id, key), value)
        }
        e.apply()
    }

    /** Back to the global settings for this game. */
    fun clearOwn() {
        val id = gameId ?: return
        val e = sp.edit()
        PER_GAME.forEach { e.remove(gameKey(id, it)) }
        e.apply()
    }

    /** Forgets a removed game's own settings. */
    fun forgetGame(id: String) {
        val e = sp.edit()
        PER_GAME.forEach { e.remove(gameKey(id, it)) }
        e.apply()
    }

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
        get() = !locked && sp.getBoolean(rk(K_SMOOTH), false)
        set(v) = sp.edit().putBoolean(rk(K_SMOOTH), v).apply()

    /** 20..100 */
    var controlsOpacity: Int
        get() = sp.getInt(rk(K_OPACITY), 70)
        set(v) = sp.edit().putInt(rk(K_OPACITY), v.coerceIn(20, 100)).apply()

    /** Speed used when the fast-forward button is on: e.g. 0.5, 2, 3, 8, or 0 for unlimited. */
    var fastForwardSpeed: Float
        get() = sp.getFloat(rk(K_FF), 3f)
        set(v) = sp.edit().putFloat(rk(K_FF), v).apply()

    var autoResume: Boolean
        get() = sp.getBoolean(rk(K_RESUME), true)
        set(v) = sp.edit().putBoolean(rk(K_RESUME), v).apply()

    var hideControlsWithGamepad: Boolean
        get() = sp.getBoolean("hidePad", true)
        set(v) = sp.edit().putBoolean("hidePad", v).apply()

    /** 0 = auto-rotate, 1 = portrait, 2 = landscape */
    var orientation: Int
        get() = sp.getInt(rk(K_ORIENTATION), 0)
        set(v) = sp.edit().putInt(rk(K_ORIENTATION), v).apply()

    /** How the two DS screens are arranged, chosen separately for portrait and landscape. */
    fun screensFor(portrait: Boolean): LayoutMode {
        val default = if (portrait) LayoutMode.STACKED else LayoutMode.SIDE_BY_SIDE
        return runCatching { LayoutMode.valueOf(sp.getString(rk(screensKey(portrait)), default.name)!!) }.getOrDefault(default)
    }

    fun setScreensFor(portrait: Boolean, mode: LayoutMode) =
        sp.edit().putString(rk(screensKey(portrait)), mode.name).apply()

    fun screensKey(portrait: Boolean) = if (portrait) K_SCREENS_P else K_SCREENS_L

    /** Show the bottom screen where the top one normally goes (and vice versa). */
    var swapScreens: Boolean
        get() = sp.getBoolean(rk(K_SWAP), false)
        set(v) = sp.edit().putBoolean(rk(K_SWAP), v).apply()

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
        get() = !locked && sp.getBoolean("rewind", true)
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
        get() = if (locked) 0 else sp.getInt(rk(K_SKIN), 0)
        set(v) = sp.edit().putInt(rk(K_SKIN), v).apply()

    /** Custom button positions/sizes (JSON), one per orientation. */
    var layoutPortrait: String?
        get() = if (locked) null else sp.getString("layoutP", null)
        set(v) = sp.edit().putString("layoutP", v).apply()

    var layoutLandscape: String?
        get() = if (locked) null else sp.getString("layoutL", null)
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
