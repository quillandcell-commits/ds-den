package com.quillandcell.dsden

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.TextView

/** Shared colors and tiny view helpers. The whole UI is built in code (no XML layouts). */
object Ui {
    val APP_NAME get() = Edition.appName

    val BG = Color.parseColor("#1C1714")
    val SURFACE = Color.parseColor("#2A221D")
    val SURFACE_2 = Color.parseColor("#3A2F27")
    val ACCENT = Color.parseColor("#F28C38")
    val ACCENT_2 = Color.parseColor("#FFC98B")
    val PATCH = Color.parseColor("#3FA39A")
    val TEXT = Color.parseColor("#FFF3E0")
    val TEXT_DIM = Color.parseColor("#B9A796")
    val DANGER = Color.parseColor("#F87171")

    /** Dark text reads better than white on the orange accent. */
    val ON_ACCENT = Color.parseColor("#2A1405")

    /** Colors for the shared "More from the Den" section (den/DenFamily.kt). */
    val denStyle get() = com.quillandcell.dsden.den.DenFamily.Style(
        surface = SURFACE, text = TEXT, textDim = TEXT_DIM, accent = ACCENT, onAccent = ON_ACCENT
    )

    fun Context.dp(v: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()

    fun Context.dp(v: Int): Int = dp(v.toFloat())

    fun rounded(color: Int, radiusPx: Float, strokeColor: Int = 0, strokePx: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radiusPx
            if (strokePx > 0) setStroke(strokePx, strokeColor)
        }

    fun ripple(view: View, color: Int, radiusPx: Float) {
        view.background = RippleDrawable(
            ColorStateList.valueOf(Color.argb(60, 255, 255, 255)),
            rounded(color, radiusPx),
            null
        )
        view.isClickable = true
        view.isFocusable = true
    }

    fun text(context: Context, value: CharSequence, sizeSp: Float, color: Int = TEXT, bold: Boolean = false): TextView =
        TextView(context).apply {
            text = value
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            if (bold) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

    /** A pill-shaped button. */
    fun pillButton(context: Context, label: String, fill: Int = ACCENT, textColor: Int = ON_ACCENT): TextView =
        with(context) {
            text(this, label, 15f, textColor, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(20), dp(12), dp(20), dp(12))
                ripple(this, fill, dp(24).toFloat())
            }
        }
}
