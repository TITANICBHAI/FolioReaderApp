package com.tbtechs.folioreader

import android.app.Application
import android.content.Context
import com.tbtechs.folioreader.data.Housekeeping
import com.tbtechs.folioreader.data.Library
import com.tbtechs.folioreader.data.SettingsStore

class FolioApp : Application() {
    val library by lazy { Library(this) }
    val settings by lazy { SettingsStore(this) }

    override fun onCreate() {
        super.onCreate()
        Thread { Housekeeping.run(this, library) }.start()
    }
}

val Context.folio: FolioApp get() = applicationContext as FolioApp
