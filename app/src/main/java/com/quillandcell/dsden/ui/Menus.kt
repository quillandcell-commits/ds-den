package com.quillandcell.dsden.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import com.quillandcell.dsden.Ui
import com.quillandcell.dsden.Ui.dp

/** One choice in a [Menus] sheet. [icon] is an emoji/symbol, or pass [iconView] for a drawn picture. */
class MenuItem(
    val icon: String,
    val label: CharSequence,
    val sub: String? = null,
    val tint: Int = Ui.ACCENT,
    val selected: Boolean = false,
    val danger: Boolean = false,
    val iconView: ((Context) -> View)? = null,
    val onClick: () -> Unit
)

class MenuSection(val title: String?, val items: List<MenuItem>)

/**
 * Pop-up menus in the app's own style: a warm dark card with a header, big rounded rows with
 * colored icon badges, and optional quick buttons on top. Replaces plain Android list dialogs.
 */
object Menus {

    /**
     * [quick]: up to 4 big buttons in a row at the top (the first one is filled orange).
     * [columns]: rows per line; pass 0 to pick automatically (1 upright, 2 sideways or on tablets).
     */
    fun show(
        activity: Activity,
        title: String,
        subtitle: String? = null,
        sections: List<MenuSection>,
        quick: List<MenuItem> = emptyList(),
        columns: Int = 0,
        onCancel: (() -> Unit)? = null
    ): AlertDialog {
        val ctx = activity
        val conf = ctx.resources.configuration
        val wide = conf.screenWidthDp >= 600 || conf.screenWidthDp > conf.screenHeightDp
        val cols = if (columns > 0) columns else if (wide) 2 else 1
        var dialog: AlertDialog? = null
        fun pick(item: MenuItem) {
            dialog?.dismiss()
            item.onClick()
        }

        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(18), ctx.dp(18), ctx.dp(18), ctx.dp(14))
        }

        // header
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(4), 0, 0, ctx.dp(12))
        }
        val words = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        words.addView(Ui.text(ctx, title, 19f, Ui.TEXT, bold = true).apply {
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        })
        if (subtitle != null) words.addView(Ui.text(ctx, subtitle, 12f, Ui.TEXT_DIM))
        head.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(Ui.text(ctx, "✕", 16f, Ui.TEXT_DIM).apply {
            gravity = Gravity.CENTER
            contentDescription = "Close"
            Ui.ripple(this, Color.TRANSPARENT, ctx.dp(18).toFloat())
            setOnClickListener { dialog?.cancel() }
        }, LinearLayout.LayoutParams(ctx.dp(36), ctx.dp(36)))
        body.addView(head)

        // quick buttons
        if (quick.isNotEmpty()) {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            quick.forEachIndexed { i, item ->
                val primary = i == 0
                val b = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(ctx.dp(6), ctx.dp(10), ctx.dp(6), ctx.dp(10))
                    Ui.ripple(this, if (primary) Ui.ACCENT else Ui.SURFACE_2, ctx.dp(16).toFloat())
                    setOnClickListener { pick(item) }
                    contentDescription = item.label
                }
                b.addView(Ui.text(ctx, item.icon, 20f, if (primary) Ui.ON_ACCENT else item.tint).apply { gravity = Gravity.CENTER })
                b.addView(Ui.text(ctx, item.label, 13f, if (primary) Ui.ON_ACCENT else Ui.TEXT, bold = true).apply {
                    gravity = Gravity.CENTER; setSingleLine(true); ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, ctx.dp(4), 0, 0)
                })
                row.addView(b, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (i > 0) leftMargin = ctx.dp(5)
                    if (i < quick.size - 1) rightMargin = ctx.dp(5)
                })
            }
            body.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ctx.dp(8) })
        }

        // sections
        for (section in sections) {
            if (section.items.isEmpty()) continue
            if (section.title != null) {
                body.addView(Ui.text(ctx, section.title.uppercase(), 11f, Ui.ACCENT_2, bold = true).apply {
                    letterSpacing = 0.08f
                    setPadding(ctx.dp(6), ctx.dp(12), 0, ctx.dp(6))
                })
            } else {
                body.addView(View(ctx), LinearLayout.LayoutParams(-1, ctx.dp(6)))
            }
            section.items.chunked(cols).forEach { line ->
                val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                for (c in 0 until cols) {
                    val item = line.getOrNull(c)
                    val lp = LinearLayout.LayoutParams(0, -1, 1f).apply {
                        if (c > 0) leftMargin = ctx.dp(4)
                        if (c < cols - 1) rightMargin = ctx.dp(4)
                    }
                    row.addView(if (item != null) rowView(ctx, item) { pick(item) } else View(ctx), lp)
                }
                body.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ctx.dp(8) })
            }
        }

        val scroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            addView(body)
        }
        val d = AlertDialog.Builder(ctx)
            .setView(scroll)
            .setOnCancelListener { onCancel?.invoke() }
            .create()
        dialog = d
        d.show()
        // Wider card when the phone is sideways, so the two columns breathe.
        if (wide) {
            val dm = ctx.resources.displayMetrics
            val w = minOf((dm.widthPixels * 0.78f).toInt(), ctx.dp(720))
            d.window?.setLayout(w, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        return d
    }

    /** A simple one-column menu (long-press menus and the like). */
    fun list(activity: Activity, title: String, subtitle: String? = null, items: List<MenuItem>, onCancel: (() -> Unit)? = null) =
        show(activity, title, subtitle, listOf(MenuSection(null, items)), columns = 1, onCancel = onCancel)

    private fun rowView(ctx: Context, item: MenuItem, onClick: () -> Unit): View {
        val tint = if (item.danger) Ui.DANGER else item.tint
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ctx.dp(56)
            setPadding(ctx.dp(10), ctx.dp(8), ctx.dp(12), ctx.dp(8))
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(Color.argb(60, 255, 255, 255)),
                Ui.rounded(Ui.SURFACE_2, ctx.dp(14).toFloat(), if (item.selected) Ui.ACCENT else 0, if (item.selected) ctx.dp(2) else 0),
                null
            )
            isClickable = true
            isFocusable = true
            contentDescription = item.label
            setOnClickListener { onClick() }

            val custom = item.iconView?.invoke(ctx)
            if (custom != null || item.icon.isNotEmpty()) {
                val badge = FrameLayout(ctx).apply {
                    background = Ui.rounded(Color.argb(56, Color.red(tint), Color.green(tint), Color.blue(tint)), ctx.dp(11).toFloat())
                }
                if (custom != null) {
                    badge.addView(custom, FrameLayout.LayoutParams(-1, -1).apply {
                        val m = ctx.dp(5); setMargins(m, m, m, m)
                    })
                } else {
                    badge.addView(Ui.text(ctx, item.icon, 17f, tint).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(-1, -1))
                }
                addView(badge, LinearLayout.LayoutParams(ctx.dp(if (custom != null) 52 else 38), ctx.dp(38)))
            }

            val words = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(ctx.dp(if (custom == null && item.icon.isEmpty()) 6 else 12), 0, 0, 0)
            }
            words.addView(Ui.text(ctx, item.label, 15f, if (item.danger) Ui.DANGER else Ui.TEXT, bold = true).apply {
                maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            })
            if (item.sub != null) words.addView(Ui.text(ctx, item.sub, 12f, Ui.TEXT_DIM).apply {
                maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            })
            addView(words, LinearLayout.LayoutParams(0, -2, 1f))
            if (item.selected) addView(Ui.text(ctx, "✓", 18f, Ui.ACCENT, bold = true).apply { setPadding(ctx.dp(8), 0, 0, 0) })
        }
    }
}

/** A tiny drawing of a screen layout: the phone's outline with the two DS screens inside it. */
class LayoutPreview(context: Context, private val mode: LayoutMode, private val portrait: Boolean) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        val vw = width.toFloat()
        val vh = height.toFloat()
        // The phone, scaled to fit this little box.
        val (pw, ph) = if (portrait) 9f to 19.5f else 19.5f to 9f
        val s = minOf(vw / pw, vh / ph)
        val ox = (vw - pw * s) / 2f
        val oy = (vh - ph * s) / 2f
        rect.set(ox, oy, ox + pw * s, oy + ph * s)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = s * 0.45f
        paint.color = Ui.TEXT_DIM
        canvas.drawRoundRect(rect, s * 1.4f, s * 1.4f, paint)

        // Run the real layout math on a pretend phone (1000 px on the long side).
        val fw = if (portrait) 462 else 1000
        val fh = if (portrait) 1000 else 462
        val reserve = if (portrait) 0 else (fw * 0.2f).toInt()
        val r = ScreenLayout.compute(fw, fh, mode, false, if (portrait) 20 else 0, reserve)
        val k = (pw * s) / fw
        paint.style = Paint.Style.FILL
        r.top?.let { paint.color = Ui.ACCENT; draw(canvas, it, ox, oy, k) }
        r.bottom?.let { paint.color = Ui.ACCENT_2; draw(canvas, it, ox, oy, k) }
    }

    private fun draw(c: Canvas, r: android.graphics.Rect, ox: Float, oy: Float, k: Float) {
        val inset = 0.6f
        rect.set(ox + r.left * k + inset, oy + r.top * k + inset, ox + r.right * k - inset, oy + r.bottom * k - inset)
        c.drawRoundRect(rect, 2f, 2f, paint)
    }
}
