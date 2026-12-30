package com.quillandcell.dsden

import android.app.Application

/** Runs before any screen: finishes or undoes an interrupted move from DS Den Lite before the library is read. */
class DsDenApp : Application() {
    override fun onCreate() {
        super.onCreate()
        LiteMigration.recoverAtStartup(this)
    }
}
