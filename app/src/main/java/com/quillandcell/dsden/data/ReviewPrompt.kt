package com.quillandcell.dsden.data

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.quillandcell.dsden.Ui
import com.quillandcell.dsden.ui.MenuItem
import com.quillandcell.dsden.ui.MenuSection
import com.quillandcell.dsden.ui.Menus

/**
 * One-time "rate the app" question (same rule as the rest of the Den family): asked once, after
 * the player has had 3 play sessions of at least 5 minutes, and only on the home or library
 * screen, never during play. It never asks again, whatever the answer.
 *
 * DS Den is GPL v3, so instead of Google's closed-source in-app review library it uses its own
 * small question and opens the app's Google Play page. Nothing is sent anywhere.
 */
object ReviewPrompt {
    private const val PREFS = "review_prompt"
    private const val KEY_SESSIONS = "long_sessions"
    private const val KEY_ASKED = "asked"
    const val MIN_SESSION_SECS = 5 * 60L
    const val SESSIONS_NEEDED = 3

    /** Counts a finished play session; only ones of 5+ minutes count. */
    fun recordSession(ctx: Context, secs: Long) {
        if (secs < MIN_SESSION_SECS) return
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.edit().putInt(KEY_SESSIONS, p.getInt(KEY_SESSIONS, 0) + 1).apply()
    }

    fun shouldAsk(ctx: Context): Boolean {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return isDue(p.getBoolean(KEY_ASKED, false), p.getInt(KEY_SESSIONS, 0))
    }

    /** Pure rule. */
    fun isDue(asked: Boolean, sessions: Int) = !asked && sessions >= SESSIONS_NEEDED

    /** Shows the question if it's due. Marks it asked first, so it can never repeat. */
    fun maybeAsk(activity: Activity) {
        if (activity.isFinishing || !shouldAsk(activity)) return
        activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ASKED, true).apply()
        Menus.show(
            activity, "Rate ${Ui.APP_NAME}?",
            "A quick rating on Google Play helps other players find it. We'll only ask once.",
            listOf(MenuSection(null, listOf(
                MenuItem("★", "Rate on Google Play", null, Ui.ACCENT) { openStore(activity) },
                MenuItem("✕", "Not now", null, Ui.TEXT_DIM) {}
            ))),
            columns = 1
        )
    }

    private fun openStore(activity: Activity) {
        val id = activity.packageName
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$id")))
        } catch (_: ActivityNotFoundException) {
            runCatching {
                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$id")))
            }
        }
    }
}
