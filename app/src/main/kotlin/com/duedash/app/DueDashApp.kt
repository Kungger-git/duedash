package com.duedash.app

import android.app.Application
import android.content.Context
import com.duedash.app.data.DueDashRepository
import com.duedash.app.data.SettingsRepository
import java.io.Closeable
import java.io.File

/** App-scoped singletons: one SQLite-backed core session and device-local settings. */
class AppContainer(context: Context) : Closeable {
    private val appContext = context.applicationContext

    val settings = SettingsRepository(appContext)

    val repository = DueDashRepository(
        dbPath = File(appContext.filesDir, "duedash.db").absolutePath,
    )

    override fun close() {
        repository.close()
    }
}

class DueDashApp : Application() {
    val container: AppContainer by lazy { AppContainer(this) }
}
