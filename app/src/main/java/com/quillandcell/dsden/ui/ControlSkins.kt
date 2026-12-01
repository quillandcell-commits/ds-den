package com.quillandcell.dsden.ui

import android.graphics.Color

/**
 * Color themes for the on-screen controls ("skins"). Deliberately generic: colors and styles
 * only, never a replica of a real console's design.
 */
class ControlSkin(
    val name: String,
    /** Normal button fill (alpha is applied on top by the opacity setting). */
    val fill: Int,
    /** A/B/X/Y button fill. */
    val accentFill: Int,
    val stroke: Int,
    val label: Int,
    val pressed: Int,
    /** Screen background behind the game and controls. */
    val background: Int,
    /** True to draw only outlines (fill is ignored). */
    val outlineOnly: Boolean = false
)

object ControlSkins {
    val ALL = listOf(
        ControlSkin("Den", c("#3C3446"), c("#4A3F57"), c("#FFF3E0"), c("#FFF3E0"), c("#F28C38"), Color.BLACK),
        ControlSkin("Midnight", c("#1E1E22"), c("#2A2A30"), c("#5A5A66"), c("#D8D8E0"), c("#8A8A99"), Color.BLACK),
        ControlSkin("Daylight", c("#E6E6EE"), c("#D4D4E2"), c("#9A9AB0"), c("#33334A"), c("#8B5CF6"), c("#F2F2F6")),
        ControlSkin("Neon", c("#0A0A14"), c("#140A1A"), c("#22D3EE"), c("#22D3EE"), c("#F472B6"), c("#05050A")),
        ControlSkin("Outline", 0, 0, c("#CCFFFFFF"), Color.WHITE, c("#66FFFFFF"), Color.BLACK, outlineOnly = true),
        ControlSkin("Pearl", c("#D9D6CF"), c("#BDB8AE"), c("#8D877C"), c("#2B2B33"), c("#F28C38"), c("#CFCBC3")),
        ControlSkin("Ocean", c("#1F3A5C"), c("#2B5C8A"), c("#7FB3E0"), Color.WHITE, c("#FFC98B"), c("#0B1626")),
        ControlSkin("Sunset", c("#3B1E54"), c("#FF7A59"), c("#FFB38A"), Color.WHITE, c("#FFB38A"), c("#1A0E29")),
        ControlSkin("Forest", c("#24412F"), c("#3F7D4E"), c("#8FC79A"), c("#E8F5EA"), c("#B7E07A"), c("#0D1A12"))
    )

    fun get(index: Int): ControlSkin = ALL[index.coerceIn(0, ALL.lastIndex)]

    private fun c(hex: String) = Color.parseColor(hex)
}
