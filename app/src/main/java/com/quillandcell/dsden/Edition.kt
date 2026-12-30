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

    /** True when this is Lite and DS Den isn't installed: power features show the upgrade sheet. */
    fun isLocked(context: Context): Boolean = isLite && !isFullInstalled(context)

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
        val theirs = try { certHashes(pm, pkg) } catch (_: PackageManager.NameNotFoundException) { return false }
        if (theirs.isEmpty()) return false
        if (theirs.any { it in pinned }) return true
        val mine = try { certHashes(pm, context.packageName) } catch (_: Exception) { emptySet() }
        return theirs.any { it in mine }
    }

    /** Verified signing certificates of [pkg], including past ones from key rotation. */
    private fun certHashes(pm: PackageManager, pkg: String): Set<String> {
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
            when {
                info == null -> emptyArray()
                info.hasMultipleSigners() -> info.apkContentsSigners
                else -> info.signingCertificateHistory
            }
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures
        } ?: emptyArray()
        val md = MessageDigest.getInstance("SHA-256")
        return sigs.map { s -> md.digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet()
    }
}
