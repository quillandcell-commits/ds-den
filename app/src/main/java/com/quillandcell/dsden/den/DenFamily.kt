package com.quillandcell.dsden.den

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.content.res.ColorStateList
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * "More from the Den": cross-links between Quill and Cell's emulator apps.
 *
 * This file is identical in every Den app except the `package` line, so update it in one app
 * and copy it to the others. Each app also needs:
 *  - drawables den_icon_<key>_bg and den_icon_<key>_fg for every app below (copies of each app's
 *    launcher icon layers) and a keep rule for "@drawable/den_icon_*" in res/raw/keep.xml;
 *  - a <queries> block in AndroidManifest.xml listing the other apps' package names, so
 *    "Open" works when a sister app is installed.
 *
 * TO PUBLISH A NEW APP: set its `listed` to true here, in every Den app, in their next update.
 * Unlisted apps are hidden in release builds (no dead Play links) but shown as a preview in
 * debug builds so the layout can be checked.
 */
object DenFamily {

    data class DenApp(
        val key: String,
        val packageName: String,
        val name: String,
        val tagline: String,
        val listed: Boolean
    )

    val APPS = listOf(
        DenApp("cartden", "com.quillandcell.cartridgeden", "Cartridge Den", "Plays your .gba, .gbc and .gb games", listed = true),
        DenApp("dsden", "com.quillandcell.dsden", "DS Den", "Plays your .nds dual-screen games", listed = true),
        DenApp("dsdenlite", "com.quillandcell.dsden.lite", "DS Den Lite", "Plays every .nds game at no cost", listed = false),
        DenApp("eightbitden", "com.quillandcell.eightbitden", "8-Bit Den", "Plays your .nes, .fds and .unf games", listed = true),
        DenApp("bitden", "com.quillandcell.bitden", "16-Bit Den", "Plays your .sfc and .smc games", listed = true),
        DenApp("megaden", "com.quillandcell.megaden", "Mega Den", "Plays your .md, .gen and .smd games", listed = true),
        DenApp("den64", "com.quillandcell.den64", "Den64", "Plays your .z64, .n64 and .v64 games", listed = true),
        DenApp("discden", "com.quillandcell.discden", "Disc Den", "Plays your .cue, .chd and .pbp disc games", listed = true),
        DenApp("portableden", "com.quillandcell.portableden", "Portable Den", "Plays your .iso, .cso and .chd handheld games", listed = true)
    )

    /** Colors so each app can match its own theme. */
    data class Style(
        val surface: Int,
        val text: Int,
        val textDim: Int,
        val accent: Int,
        val onAccent: Int
    )

    /** The other Den apps to show: listed ones, plus unlisted previews in debug builds. */
    fun visible(context: Context): List<DenApp> {
        val debug = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        // An app never lists itself or its own Lite edition.
        val apps = APPS.filter { it.packageName != context.packageName && it.packageName != context.packageName + ".lite" && (it.listed || debug) }
        // In a Lite edition, its own full app comes first.
        val full = context.packageName.removeSuffix(".lite")
        if (full == context.packageName) return apps
        return apps.sortedBy { if (it.packageName == full) 0 else 1 }
    }

    fun isInstalled(context: Context, app: DenApp): Boolean = try {
        context.packageManager.getPackageInfo(app.packageName, 0)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    /** Opens the sister app if it's installed, otherwise its Google Play page. */
    fun launch(context: Context, app: DenApp) {
        if (!app.listed && !isInstalled(context, app)) {
            Toast.makeText(context, "${app.name} isn't on Google Play yet (preview).", Toast.LENGTH_SHORT).show()
            return
        }
        context.packageManager.getLaunchIntentForPackage(app.packageName)?.let {
            try {
                context.startActivity(it); return
            } catch (_: Exception) {
            }
        }
        val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${app.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(market)
        } catch (e: ActivityNotFoundException) {
            try {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=${app.packageName}"))
                )
            } catch (_: Exception) {
                Toast.makeText(context, "Search for ${app.name} on Google Play.", Toast.LENGTH_LONG).show()
            }
        }
    }

    /** The app's launcher icon (background + foreground), cropped like a home-screen icon. */
    fun icon(context: Context, app: DenApp): Drawable? {
        val res = context.resources
        val bg = res.getIdentifier("den_icon_${app.key}_bg", "drawable", context.packageName)
        val fg = res.getIdentifier("den_icon_${app.key}_fg", "drawable", context.packageName)
        if (bg == 0 || fg == 0) return null
        val layers = LayerDrawable(arrayOf(context.getDrawable(bg)!!, context.getDrawable(fg)!!))
        // Adaptive icons are drawn on a 108dp canvas with the art in the middle 72dp: zoom in a bit.
        return InsetDrawable(layers, -0.17f)
    }

    private fun actionLabel(context: Context, app: DenApp) = when {
        isInstalled(context, app) -> "Open"
        !app.listed -> "Soon"
        else -> "Get it"
    }

    // ------------------------------------------------------------------ views

    /** Home-screen section: title, one line of text and a sideways row of app cards. Null if none. */
    fun homeSection(context: Context, style: Style): View? {
        val apps = visible(context)
        if (apps.isEmpty()) return null
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text(context, "More from the Den", 16f, style.text, bold = true).apply {
            setPadding(dp(context, 2), 0, 0, dp(context, 2))
        })
        col.addView(text(context, "Our other emulators. Same cozy design, no ads.", 13f, style.textDim).apply {
            setPadding(dp(context, 2), 0, 0, dp(context, 10))
        })
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        apps.forEachIndexed { i, app ->
            row.addView(card(context, app, style), LinearLayout.LayoutParams(dp(context, 148), -2).apply {
                if (i > 0) leftMargin = dp(context, 10)
            })
        }
        col.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            addView(row)
        })
        return col
    }

    private fun card(context: Context, app: DenApp, style: Style): View {
        val c = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(context, 12), dp(context, 14), dp(context, 12), dp(context, 12))
            background = ripple(style.surface, dp(context, 18).toFloat())
            isClickable = true
            setOnClickListener { launch(context, app) }
            contentDescription = "${app.name}. ${app.tagline}"
        }
        c.addView(iconView(context, app, 56), LinearLayout.LayoutParams(dp(context, 56), dp(context, 56)).apply {
            bottomMargin = dp(context, 10)
        })
        c.addView(text(context, app.name, 15f, style.text, bold = true).apply { gravity = Gravity.CENTER; maxLines = 1 })
        c.addView(text(context, app.tagline, 12f, style.textDim).apply {
            gravity = Gravity.CENTER
            setLines(2)
        })
        c.addView(text(context, actionLabel(context, app), 13f, style.onAccent, bold = true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { setColor(style.accent); cornerRadius = dp(context, 14).toFloat() }
            setPadding(dp(context, 14), dp(context, 5), dp(context, 14), dp(context, 5))
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(context, 10) })
        return c
    }

    /** One full-width row per app, for a Settings / About screen. */
    fun settingsRows(context: Context, style: Style): List<View> = visible(context).map { app ->
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(context, 16), dp(context, 12), dp(context, 16), dp(context, 12))
            background = ripple(style.surface, dp(context, 14).toFloat())
            isClickable = true
            setOnClickListener { launch(context, app) }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(context, 8) }
            addView(iconView(context, app, 44), LinearLayout.LayoutParams(dp(context, 44), dp(context, 44)))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(context, 14), 0, dp(context, 8), 0)
                addView(text(context, app.name, 16f, style.text, bold = true))
                addView(text(context, app.tagline, 13f, style.textDim))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(text(context, actionLabel(context, app), 13f, style.accent, bold = true))
        }
    }

    private fun iconView(context: Context, app: DenApp, sizeDp: Int) = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        background = GradientDrawable().apply { setColor(Color.TRANSPARENT); cornerRadius = dp(context, sizeDp * 22 / 100).toFloat() }
        clipToOutline = true
        icon(context, app)?.let { setImageDrawable(it) }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun ripple(color: Int, radius: Float): Drawable {
        val shape = GradientDrawable().apply { setColor(color); cornerRadius = radius }
        val mask = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = radius }
        return RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), shape, mask)
    }

    private fun text(context: Context, value: String, sp: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        text = value
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun dp(context: Context, v: Int) = (v * context.resources.displayMetrics.density + 0.5f).toInt()
}
