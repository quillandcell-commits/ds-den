package com.quillandcell.dsden

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import com.quillandcell.dsden.Ui.dp

/**
 * DS Den Lite's locked features and the one-screen upgrade sheet.
 *
 * Locked features stay visible with a small lock. Tapping one opens the sheet; nothing else
 * ever interrupts play. In DS Den (the full edition) every check here passes at once.
 */
object Upgrade {

    enum class Feature(val title: String) {
        SAVE_SLOTS("20 save-state slots, plus undo last load"),
        FAST_FORWARD("Fast-forward up to 8x and slow motion"),
        REWIND("Rewind and instant replay"),
        RECORDING("Video recording with sound"),
        CHEATS("Action Replay DS cheats"),
        GAME_SETTINGS("Settings for each game"),
        SMOOTH_SCALING("Smooth scaling"),
        CONTROLS("9 button themes and the button editor"),
        ROM_HACKS("ROM-hack patches (.xdelta, .bps, .ups, .ips)"),
        SAVE_FILES("Import and export .sav and .dsv saves")
    }

    const val LOCK = "🔒"

    fun locked(context: Context) = Edition.isLocked(context)

    /** [label] with a lock after it while the feature is locked. */
    fun tag(context: Context, label: String) = if (locked(context)) "$label  $LOCK" else label

    /**
     * Runs [action] if the feature is unlocked; otherwise shows the upgrade sheet.
     * [onClosed] runs when the sheet closes without unlocking (for example to resume a game).
     */
    fun run(activity: Activity, feature: Feature, onClosed: (() -> Unit)? = null, action: () -> Unit) {
        if (!locked(activity)) action() else show(activity, feature, onClosed)
    }

    private var showing: AlertDialog? = null
    private var showingOn: java.lang.ref.WeakReference<Activity>? = null

    fun show(activity: Activity, feature: Feature?, onClosed: (() -> Unit)? = null) {
        if (activity.isFinishing || activity.isDestroyed) return
        // A sheet left behind by a rotated or closed screen never fires its dismiss listener,
        // so only a sheet that is really up on this same screen blocks a new one.
        val owner = showingOn?.get()
        if (showing?.isShowing == true && owner === activity && !owner.isDestroyed) return
        showing = null; showingOn = null
        val full = Edition.isFullInstalled(activity)
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(22), activity.dp(20), activity.dp(22), activity.dp(16))
        }
        box.addView(Ui.text(activity, "Get everything with DS Den", 20f, Ui.TEXT, bold = true))
        box.addView(Ui.text(activity,
            (if (feature != null) "${feature.title} is part of the full DS Den. " else "") +
                "DS Den Lite plays your Nintendo DS games. The full DS Den adds:", 14f, Ui.TEXT_DIM
        ).apply { setPadding(0, activity.dp(6), 0, activity.dp(10)) })
        for (f in Feature.values()) {
            box.addView(Ui.text(activity, "✓  ${f.title}", 15f, if (f == feature) Ui.ACCENT_2 else Ui.TEXT, bold = f == feature)
                .apply { setPadding(0, activity.dp(3), 0, activity.dp(3)) })
        }
        box.addView(Ui.text(activity,
            "One-time purchase on Google Play. No ads, no subscription. Your saves come with you: " +
                "DS Den brings over your games, saves and settings from Lite the first time you open it. " +
                "Games from a game folder may need that folder picked once more in DS Den.",
            13f, Ui.TEXT_DIM
        ).apply { setPadding(0, activity.dp(12), 0, activity.dp(14)) })

        var dialog: AlertDialog? = null
        fun button(text: String, primary: Boolean, onClick: () -> Unit) {
            box.addView(Ui.text(activity, text, 16f, if (primary) Ui.ON_ACCENT else Ui.TEXT, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(activity.dp(12), activity.dp(13), activity.dp(12), activity.dp(13))
                Ui.ripple(this, if (primary) Ui.ACCENT else Ui.SURFACE_2, activity.dp(14).toFloat())
                setOnClickListener { onClick() }
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = activity.dp(8) })
        }
        if (full) {
            button("Open DS Den", true) {
                dialog?.dismiss()
                activity.packageManager.getLaunchIntentForPackage(Edition.FULL_PACKAGE)?.let {
                    runCatching { activity.startActivity(it) }
                }
            }
        } else {
            button("Get DS Den on Google Play", true) { openStore(activity) }
        }
        button("I already bought DS Den", false) {
            if (!locked(activity)) {
                dialog?.dismiss()
                Toast.makeText(activity, "Everything is unlocked. Enjoy!", Toast.LENGTH_LONG).show()
            } else {
                // Purchases stay in the Google Play account: installing DS Den again is free.
                Toast.makeText(activity, "Install DS Den from your Google Play library, then come back. Lite unlocks by itself.", Toast.LENGTH_LONG).show()
                openStore(activity)
            }
        }
        button("Not now", false) { dialog?.dismiss() }

        dialog = AlertDialog.Builder(activity)
            .setView(ScrollView(activity).apply { addView(box) })
            .create()
        dialog.setOnDismissListener {
            if (showing === dialog) { showing = null; showingOn = null }
            onClosed?.invoke()
        }
        showing = dialog
        showingOn = java.lang.ref.WeakReference(activity)
        dialog.show()
        dialog.window?.setBackgroundDrawable(Ui.rounded(Ui.BG, activity.dp(20).toFloat()))
    }

    fun openStore(context: Context) {
        val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${Edition.FULL_PACKAGE}"))
            .setPackage("com.android.vending") // Google Play only, never another store
        try {
            context.startActivity(market)
        } catch (_: ActivityNotFoundException) {
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/apps/details?id=${Edition.FULL_PACKAGE}")))
            }
        }
    }

}
