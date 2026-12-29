package com.duedash.app

import android.app.Application
import android.content.Context
import com.duedash.app.background.NotificationPublisher
import com.duedash.app.background.RefreshCoordinator
import com.duedash.app.data.DueDashRepository
import com.duedash.app.data.SettingsRepository
import com.duedash.app.data.coreDatabasePath
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.Closeable

/** App-scoped singletons: one SQLite-backed core session and device-local settings. */
class AppContainer(
    context: Context,
    scope: CoroutineScope,
) : Closeable {
    private val appContext = context.applicationContext

    val settings = SettingsRepository(appContext)

    val repository = DueDashRepository(
        dbPath = coreDatabasePath(appContext),
        onChanged = {
            scope.launch { RefreshCoordinator.refreshAll(appContext) }
        },
    )

    override fun close() {
        repository.close()
    }
}

class DueDashApp : Application() {
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val container: AppContainer by lazy { AppContainer(this, applicationScope) }

    override fun onCreate() {
        super.onCreate()
        NotificationPublisher.ensureChannel(this)
        applicationScope.launch { RefreshCoordinator.refreshAll(this@DueDashApp) }
    }
}
