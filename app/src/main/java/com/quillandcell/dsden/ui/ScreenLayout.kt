package com.quillandcell.dsden.ui

import android.graphics.Rect
import kotlin.math.min

enum class LayoutMode(val title: String, val description: String) {
    STACKED("Stacked", "One screen above the other"),
    SIDE_BY_SIDE("Side by side", "Fits between the buttons, nothing covered"),
    BALANCED("Side by side, bigger", "A middle ground: buttons overlap the edges a little"),
    WIDE("Side by side, full", "As big as possible; buttons sit over the screens"),
    FOCUS("One big, one small", "The first screen large, the other as a preview"),
    SINGLE("One at a time", "Fills the space; ⇅ switches screens");

    /** For simple pickers. */
    val label get() = "$title — $description"
}

/** Where the top and bottom DS screens go. Null = not shown. */
data class ScreenRects(val top: Rect?, val bottom: Rect?) {
    /** Lowest edge of either screen (for placing controls below them in portrait). */
    val bottomEdge get() = maxOf(top?.bottom ?: 0, bottom?.bottom ?: 0)
}

/** Where the two DS screens go for a given view size, shared by the surface and the controls. */
object ScreenLayout {
    private const val SW = 256f
    private const val SH = 192f

    /** Share of the height kept for the screens in portrait; the rest is for the controls. */
    const val PORTRAIT_SHARE = 0.6f


    /**
     * "First" is the top DS screen and "second" the bottom one; [swap] trades them. In FOCUS
     * mode the first screen is the big one; in SINGLE mode only the first is shown.
     * In landscape, [sideReserve] pixels on each side are kept clear for the controls.
     */
    fun compute(viewW: Int, viewH: Int, mode: LayoutMode, swap: Boolean, topInset: Int, sideReserve: Int = 0): ScreenRects {
        if (viewW <= 0 || viewH <= 0) return ScreenRects(null, null)
        val w = viewW.toFloat()
        val h = viewH.toFloat()
        val portrait = h >= w
        // Width between the left and right control columns in landscape.
        val uw = maxOf(w - 2f * sideReserve, w * 0.5f)
        val m = mode

        var first: Rect? = null
        var second: Rect? = null

        if (portrait) {
            val y0 = topInset.toFloat()
            val areaH = h * PORTRAIT_SHARE - y0
            when (m) {
                LayoutMode.SIDE_BY_SIDE, LayoutMode.BALANCED, LayoutMode.WIDE -> {
                    val s = min(w / (SW * 2), areaH / SH)
                    val x = (w - SW * 2 * s) / 2f
                    val y = y0 + (areaH - SH * s) / 2f
                    first = r(x, y, SW * s, SH * s)
                    second = r(x + SW * s, y, SW * s, SH * s)
                }
                LayoutMode.FOCUS -> {
                    val big = min(w / SW, areaH * 0.7f / SH)
                    val small = big * 0.42f
                    first = r((w - SW * big) / 2f, y0, SW * big, SH * big)
                    second = r((w - SW * small) / 2f, y0 + SH * big + 6f, SW * small, SH * small)
                }
                LayoutMode.SINGLE -> {
                    val s = min(w / SW, areaH / SH)
                    first = r((w - SW * s) / 2f, y0 + (areaH - SH * s) / 2f, SW * s, SH * s)
                }
                else -> { // STACKED
                    val s = min(w / SW, areaH / (SH * 2))
                    val x = (w - SW * s) / 2f
                    first = r(x, y0, SW * s, SH * s)
                    second = r(x, y0 + SH * s, SW * s, SH * s)
                }
            }
        } else {
            when (m) {
                LayoutMode.STACKED -> {
                    val s = min(uw / SW, h / (SH * 2))
                    val x = (w - SW * s) / 2f
                    val y = (h - SH * 2 * s) / 2f
                    first = r(x, y, SW * s, SH * s)
                    second = r(x, y + SH * s, SW * s, SH * s)
                }
                LayoutMode.FOCUS -> {
                    val big = min(uw * 0.72f / SW, h / SH)
                    val small = min(uw * 0.28f / SW, big * 0.5f)
                    val total = SW * (big + small)
                    val x = (w - total) / 2f
                    val y = (h - SH * big) / 2f
                    first = r(x, y, SW * big, SH * big)
                    second = r(x + SW * big, y, SW * small, SH * small)
                }
                LayoutMode.SINGLE -> {
                    val s = min(uw / SW, h / SH)
                    first = r((w - SW * s) / 2f, (h - SH * s) / 2f, SW * s, SH * s)
                }
                LayoutMode.WIDE -> { // as big as possible; the buttons float over the screens
                    val s = min(w / (SW * 2), h / SH)
                    val x = (w - SW * 2 * s) / 2f
                    val y = (h - SH * s) / 2f
                    first = r(x, y, SW * s, SH * s)
                    second = r(x + SW * s, y, SW * s, SH * s)
                }
                LayoutMode.BALANCED -> { // halfway between "between the buttons" and "full width"
                    val fit = min(uw / (SW * 2), h / SH)
                    val full = min(w / (SW * 2), h / SH)
                    val s = (fit + full) / 2f
                    val x = (w - SW * 2 * s) / 2f
                    val y = (h - SH * s) / 2f
                    first = r(x, y, SW * s, SH * s)
                    second = r(x + SW * s, y, SW * s, SH * s)
                }
                else -> { // SIDE_BY_SIDE, between the control columns
                    val s = min(uw / (SW * 2), h / SH)
                    val x = (w - SW * 2 * s) / 2f
                    val y = (h - SH * s) / 2f
                    first = r(x, y, SW * s, SH * s)
                    second = r(x + SW * s, y, SW * s, SH * s)
                }
            }
        }

        if (m == LayoutMode.SINGLE) {
            return if (swap) ScreenRects(top = null, bottom = first) else ScreenRects(top = first, bottom = null)
        }
        return if (swap) ScreenRects(top = second, bottom = first) else ScreenRects(top = first, bottom = second)
    }

    private fun r(x: Float, y: Float, w: Float, h: Float) =
        Rect(x.toInt(), y.toInt(), (x + w).toInt(), (y + h).toInt())
}
