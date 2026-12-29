package com.duedash.app.background

import android.content.Context
import com.duedash.app.widget.DueDashWidget
import androidx.glance.appwidget.updateAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Keeps alarms, reminder notifications and all home-screen widgets in sync with SQLite. */
object RefreshCoordinator {
    suspend fun refreshAll(context: Context) {
        val appContext = context.applicationContext
        withContext(Dispatchers.IO) {
            try {
                ReminderScheduler.reschedule(appContext)
            } catch (_: Throwable) {
                // A missing alarm service must not block widget/notification refresh.
            }
            try {
                NotificationPublisher.syncReminders(appContext, defaultBackgroundActions(appContext))
            } catch (_: Throwable) {
                // Best-effort cleanup of stale notifications.
            }
        }
        try {
            DueDashWidget().updateAll(appContext)
        } catch (_: Throwable) {
            // No widget host or no widgets placed is fine.
        }
    }
}
