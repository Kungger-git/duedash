package com.duedash.app.background

import android.content.Context
import com.duedash.app.data.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.time.LocalDate

/** Pay/undo logic behind notification actions, shared with tests. */
object NotificationActions {
    suspend fun markPaid(context: Context, itemId: String, commandId: String) {
        val appContext = context.applicationContext
        val actions = defaultBackgroundActions(appContext)
        val result = withContext(Dispatchers.IO) { actions.markPaid(itemId, commandId) }
        NotificationPublisher.cancelReminder(appContext, itemId)
        if (result.paymentId != null) {
            val hide = hideAmounts(appContext)
            NotificationPublisher.showPaid(
                context = appContext,
                itemId = itemId,
                itemName = result.itemName ?: "Item",
                amountText = result.amountText,
                paymentId = result.paymentId,
                hideAmounts = hide,
            )
        }
        RefreshCoordinator.refreshAll(appContext)
    }

    suspend fun undoPayment(context: Context, paymentId: String, itemIdHint: String? = null) {
        val appContext = context.applicationContext
        val actions = defaultBackgroundActions(appContext)
        val result = withContext(Dispatchers.IO) { actions.undoPayment(paymentId) }
        val itemId = result.itemId ?: itemIdHint
        if (itemId != null) NotificationPublisher.cancelPaid(appContext, itemId)
        RefreshCoordinator.refreshAll(appContext)
    }

    suspend fun deliverReminders(context: Context, today: LocalDate = LocalDate.now()) {
        val appContext = context.applicationContext
        val actions = defaultBackgroundActions(appContext)
        val hide = hideAmounts(appContext)
        withContext(Dispatchers.IO) {
            NotificationPublisher.deliverTodayReminders(appContext, actions, today, hide)
        }
        RefreshCoordinator.refreshAll(appContext)
    }

    suspend fun hideAmounts(context: Context): Boolean =
        runCatching { SettingsRepository(context.applicationContext).appLockEnabled.first() }
            .getOrDefault(false)
}
