package com.quillandcell.dsden

import android.app.Activity
import com.quillandcell.dsden.data.Game
import com.quillandcell.dsden.ui.ControlSkins
import com.quillandcell.dsden.ui.LayoutMode
import com.quillandcell.dsden.ui.LayoutPreview
import com.quillandcell.dsden.ui.MenuItem
import com.quillandcell.dsden.ui.MenuSection
import com.quillandcell.dsden.ui.Menus

/**
 * "Game settings…": one game's own screen, display and control choices. Each one starts as
 * "Same as all games" and only the ones the player changes override the global Settings.
 */
object GameSettings {

    private val ORIENTATIONS = listOf("Auto-rotate", "Upright (portrait)", "Sideways (landscape)")
    private val SPEEDS = listOf(0.5f, 0.75f, 1.5f, 2f, 3f, 4f, 6f, 8f, 0f)
    private val OPACITIES = listOf(30, 50, 70, 85, 100)

    fun speedText(v: Float): String = when {
        v == 0f -> "Max"
        v == v.toInt().toFloat() -> "${v.toInt()}×"
        else -> "${v}×"
    }

    private fun onOff(v: Boolean) = if (v) "On" else "Off"

    /**
     * [onChanged] runs after every change, so an open game can apply it straight away;
     * [onClose] runs when the player backs out of the settings.
     */
    fun show(a: Activity, g: Game, onChanged: () -> Unit = {}, onClose: (() -> Unit)? = null) {
        val mine = Prefs(a, g.id)
        val all = Prefs(a)
        fun reopen() { onChanged(); show(a, g, onChanged, onClose) }
        fun sub(key: String, value: String) =
            if (mine.hasOwn(key)) "This game: $value" else "Same as all games: $value"

        val screen = listOf(
            MenuItem("⟳", "Screen orientation", sub(Prefs.K_ORIENTATION, ORIENTATIONS[mine.orientation.coerceIn(0, 2)]), Ui.ACCENT) {
                choose(a, g, mine, Prefs.K_ORIENTATION, "Screen orientation",
                    ORIENTATIONS[all.orientation.coerceIn(0, 2)],
                    ORIENTATIONS.mapIndexed { i, s -> Choice(s, i) }, mine.orientation) { reopen() }
            },
            layoutItem(a, g, mine, all, portrait = true, sub = sub(Prefs.K_SCREENS_P, mine.screensFor(true).title)) { reopen() },
            layoutItem(a, g, mine, all, portrait = false, sub = sub(Prefs.K_SCREENS_L, mine.screensFor(false).title)) { reopen() },
            MenuItem("⇅", "Swap screens", sub(Prefs.K_SWAP, if (mine.swapScreens) "Swapped" else "Top screen first"), Ui.PATCH) {
                choose(a, g, mine, Prefs.K_SWAP, "Swap screens", if (all.swapScreens) "Swapped" else "Top screen first",
                    listOf(Choice("Top screen first", false), Choice("Swapped", true)), mine.swapScreens) { reopen() }
            },
            MenuItem("◐", "Smooth scaling", sub(Prefs.K_SMOOTH, onOff(mine.smoothScaling)), Ui.PATCH) {
                choose(a, g, mine, Prefs.K_SMOOTH, "Smooth scaling", onOff(all.smoothScaling),
                    listOf(Choice("Off (sharp pixels)", false), Choice("On (softer)", true)), mine.smoothScaling) { reopen() }
            },
        )
        val play = listOf(
            MenuItem("⏩", "Fast-forward speed", sub(Prefs.K_FF, speedText(mine.fastForwardSpeed)), Ui.ACCENT_2) {
                choose(a, g, mine, Prefs.K_FF, "Fast-forward speed", speedText(all.fastForwardSpeed),
                    SPEEDS.map { Choice(speedText(it), it) }, mine.fastForwardSpeed) { reopen() }
            },
            MenuItem("🎨", "Button theme", sub(Prefs.K_SKIN, ControlSkins.get(mine.controlSkin).name), Ui.ACCENT_2) {
                choose(a, g, mine, Prefs.K_SKIN, "Button theme", ControlSkins.get(all.controlSkin).name,
                    ControlSkins.ALL.mapIndexed { i, s -> Choice(s.name, i) }, mine.controlSkin) { reopen() }
            },
            MenuItem("◌", "Button opacity", sub(Prefs.K_OPACITY, "${mine.controlsOpacity}%"), Ui.ACCENT_2) {
                choose(a, g, mine, Prefs.K_OPACITY, "Button opacity", "${all.controlsOpacity}%",
                    OPACITIES.map { Choice("$it%", it) }, mine.controlsOpacity) { reopen() }
            },
            MenuItem("⏯", "Resume where you left off", sub(Prefs.K_RESUME, onOff(mine.autoResume)), Ui.ACCENT_2) {
                choose(a, g, mine, Prefs.K_RESUME, "Resume where you left off", onOff(all.autoResume),
                    listOf(Choice("On", true), Choice("Off", false)), mine.autoResume) { reopen() }
            },
        )
        val sections = mutableListOf(MenuSection("Screens", screen), MenuSection("Play", play))
        val own = mine.ownCount()
        if (own > 0) {
            sections.add(MenuSection(null, listOf(
                MenuItem("↺", "Use all-games settings", "Clears this game's $own own setting${if (own == 1) "" else "s"}", danger = true) {
                    mine.clearOwn()
                    reopen()
                }
            )))
        }
        Menus.show(a, "Game settings", "${g.name} · changes here apply to this game only", sections, onCancel = onClose)
    }

    private fun layoutItem(a: Activity, g: Game, mine: Prefs, all: Prefs, portrait: Boolean, sub: String, after: () -> Unit) =
        MenuItem("", if (portrait) "Layout when held upright" else "Layout when held sideways", sub,
            iconView = { ctx -> LayoutPreview(ctx, mine.screensFor(portrait), portrait) }) {
            val key = mine.screensKey(portrait)
            val items = mutableListOf(
                MenuItem("↩", "Same as all games", all.screensFor(portrait).title, Ui.TEXT_DIM, selected = !mine.hasOwn(key)) {
                    mine.setOwn(key, null); after()
                }
            )
            LayoutMode.values().forEach { m ->
                items.add(MenuItem("", m.title, m.description, selected = mine.hasOwn(key) && mine.screensFor(portrait) == m,
                    iconView = { ctx -> LayoutPreview(ctx, m, portrait) }) {
                    mine.setOwn(key, m.name); after()
                })
            }
            Menus.show(a, if (portrait) "Layout when held upright" else "Layout when held sideways", g.name,
                listOf(MenuSection(null, items)), onCancel = { after() })
        }

    private class Choice(val label: String, val value: Any)

    private fun choose(
        a: Activity, g: Game, mine: Prefs, key: String, title: String, globalLabel: String,
        choices: List<Choice>, current: Any, after: () -> Unit
    ) {
        val own = mine.hasOwn(key)
        val items = mutableListOf(
            MenuItem("↩", "Same as all games", globalLabel, Ui.TEXT_DIM, selected = !own) {
                mine.setOwn(key, null); after()
            }
        )
        choices.forEach { c ->
            items.add(MenuItem("•", c.label, null, selected = own && c.value == current) {
                mine.setOwn(key, c.value); after()
            })
        }
        Menus.show(a, title, g.name, listOf(MenuSection(null, items)), onCancel = { after() })
    }
}
