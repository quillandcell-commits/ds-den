package com.quillandcell.dsden

object AppInfo {
    /**
     * GPLv3 requires the source code to be available. Change this to your public
     * GitHub repo BEFORE publishing to Google Play.
     */
    const val PRIVACY_URL = "https://quillandcell.com/ds-den/privacy/"
    const val SUPPORT_EMAIL = "support@quillandcell.com"
    const val SOURCE_URL = "https://github.com/quillandcell-commits/ds-den"

    /** The exact source of this version (each release is tagged v<versionName> on GitHub). */
    val SOURCE_URL_THIS_VERSION: String get() = "$SOURCE_URL/tree/v${BuildConfig.VERSION_NAME}"
}
