package com.quillandcell.dsden

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest

/**
 * Which edition this build is, and whether its "power" features are unlocked.
 *
 * DS Den Lite is the same app as DS Den, built from the same code (Gradle flavor "lite").
 * DS Den is GPL v3, so Lite can't use Google's closed-source billing library. Instead, Lite
 * unlocks everything when the paid DS Den is installed on the same device.
 *
 * "Genuine" is decided only by signing certificates, which Android verifies when an app is
 * installed and which can't be faked by another app: the other app must share a signing
 * certificate with this one (both editions use the same Play app signing key, and the same
 * debug key in test builds), or carry one of the certificates pinned below. The installer
 * name is never trusted, because it can be set by whoever installs an app.
 * The check runs each time it matters, so buying DS Den unlocks Lite at once.
 */
object Edition {
    const val FULL_PACKAGE = "com.quillandcell.dsden"
    const val LITE_PACKAGE = "com.quillandcell.dsden.lite"

    /** SHA-256 of DS Den's known signing certificates (Play app signing key, upload key). */
    private val FULL_CERTS = setOf(
        "a00d70dfc25aa072f572145623317119cb818982896d354395937a81983b11e7", // Play app signing, current (classical part)
        "c67df146a607e694a1831a824dfa92c9fa1a025a0487d7af58c9eabfffaf3a63", // Play app signing, previous
        "18da9df98e3928836852155395f1687f0db2f6d9316f141dd626e14bf3c40d51"  // upload key
    )

    /** SHA-256 of DS Den Lite's own certificates, if it ever gets a key of its own (normally it shares DS Den's). */
    private val LITE_CERTS = setOf(
        "059f63ab4471b4e5dee88e1e12f9481b9be9cf23aaaaba2733b6073f34c0b1e9", // Play app signing, current (classical part)
        "0e4fb2cc0f9886c4df9abb80c38aa83a7a7b45c2bd08c2013e07e40a945fd746", // Play app signing, previous
        "14dc342951cbf95817749b8304f3417b4ebb6c3643f197cdd58abe98db6d8b93"  // upload key (D:\\Keys\\dsdenlite.jks)
    )

    val isLite: Boolean get() = BuildConfig.FLAVOR == "lite"

    /** Name shown in the app ("DS Den" or "DS Den Lite"). */
    val appName: String get() = if (isLite) "DS Den Lite" else "DS Den"

    @Volatile private var lockedAt = 0L
    @Volatile private var lockedValue = true

    /**
     * True when this is Lite and DS Den isn't installed: power features show the upgrade sheet.
     * Checked fresh at most once a second, so installing or removing DS Den takes effect right away.
     */
    /** Forgets the remembered answer: the next check looks again (DS Den was just installed or removed). */
    fun refresh() { lockedAt = 0L }

    fun isLocked(context: Context): Boolean {
        if (!isLite) return false
        val now = android.os.SystemClock.elapsedRealtime()
        if (lockedAt != 0L && now - lockedAt < 1000) return lockedValue
        val v = !isFullInstalled(context)
        lockedValue = v; lockedAt = now
        return v
    }

    /** The genuine paid DS Den is on this device. */
    fun isFullInstalled(context: Context): Boolean = isGenuine(context, FULL_PACKAGE, FULL_CERTS)

    /** A genuine DS Den Lite is on this device (used by DS Den to offer bringing Lite's data over). */
    fun isLiteInstalled(context: Context): Boolean = isGenuine(context, LITE_PACKAGE, LITE_CERTS)

    /**
     * [pkg] is installed and signed by us: it shares a verified signing certificate (current or
     * from its rotation history) with this app, or carries one of [pinned].
     */
    fun isGenuine(context: Context, pkg: String, pinned: Set<String>): Boolean {
        val pm = context.packageManager
        val theirs = try { signers(pm, pkg) } catch (_: Exception) { null } ?: return false
        if (theirs.certs.isEmpty()) return false
        // Several signers: every one of them must be ours. One signer: it, or one in its verified rotation history.
        val pinnedOk = if (theirs.multiple) theirs.certs.all { it in pinned } else theirs.certs.any { it in pinned }
        if (pinnedOk) return true
        // Test builds only: both editions signed with the same debug key.
        if (!BuildConfig.DEBUG) return false
        val mine = try { signers(pm, context.packageName) } catch (_: Exception) { null } ?: return false
        return !theirs.multiple && !mine.multiple && theirs.certs.any { it in mine.certs }
    }

    private class Signers(val certs: Set<String>, val multiple: Boolean)

    /** Verified signing certificates of [pkg]: all current signers if it has several, else its signer and rotation history. */
    private fun signers(pm: PackageManager, pkg: String): Signers? {
        val (sigs, multiple) = if (Build.VERSION.SDK_INT >= 28) {
            val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo ?: return null
            if (info.hasMultipleSigners()) (info.apkContentsSigners ?: return null) to true
            else (info.signingCertificateHistory ?: return null) to false
        } else {
            @Suppress("DEPRECATION")
            val s = pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures ?: return null
            s to (s.size > 1)
        }
        val md = MessageDigest.getInstance("SHA-256")
        return Signers(sigs.map { s -> md.digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet(), multiple)
    }
}
