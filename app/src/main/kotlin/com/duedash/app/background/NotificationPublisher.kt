package com.duedash.app.background

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.duedash.app.MainActivity
import com.duedash.app.R
import com.duedash.core.AgendaEntry
import com.duedash.core.ReminderEvent
import java.util.UUID

/** Builds and posts due reminders and their paid/undo follow-up. */
object NotificationPublisher {
    const val CHANNEL_ID = "due_reminders"
    const val REMINDER_TAG = "duedash-reminder"
    const val PAID_TAG = "duedash-paid"

    const val ACTION_MARK_PAID = "com.duedash.app.action.MARK_PAID"
    const val ACTION_UNDO_PAYMENT = "com.duedash.app.action.UNDO_PAYMENT"

    const val EXTRA_ITEM_ID = "item_id"
    const val EXTRA_COMMAND_ID = "command_id"
    const val EXTRA_PAYMENT_ID = "payment_id"
    const val EXTRA_DUE_DATE = "due_date"
    const val EXTRA_REVISION = "revision"

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Due reminders",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Reminders 3 days before and on the due day at 09:00"
            enableVibration(true)
        }
        manager.createNotificationChannel(channel)
    }

    fun notificationId(itemId: String): Int {
        val hash = itemId.hashCode() and 0x7fffffff
        return if (hash == 0) 1 else hash
    }

    private fun openAppIntent(context: Context, itemId: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            notificationId(itemId),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun markPaidIntent(context: Context, itemId: String, commandId: String): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = ACTION_MARK_PAID
            putExtra(EXTRA_ITEM_ID, itemId)
            putExtra(EXTRA_COMMAND_ID, commandId)
        }
        return PendingIntent.getBroadcast(
            context,
            notificationId(itemId) * 31 + 1,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun undoIntent(context: Context, itemId: String, paymentId: String): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = ACTION_UNDO_PAYMENT
            putExtra(EXTRA_ITEM_ID, itemId)
            putExtra(EXTRA_PAYMENT_ID, paymentId)
        }
        return PendingIntent.getBroadcast(
            context,
            notificationId(itemId) * 31 + 2,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    fun showReminder(
        context: Context,
        event: ReminderEvent,
        hideAmounts: Boolean,
        commandId: String = UUID.randomUUID().toString(),
    ) {
        val appContext = context.applicationContext
        ensureChannel(appContext)
        if (!NotificationPermission.isGranted(appContext)) return
        val body = if (hideAmounts) event.bodyHidden else event.bodyWithAmount
        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(event.title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(openAppIntent(appContext, event.itemId))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .addAction(0, "Mark paid", markPaidIntent(appContext, event.itemId, commandId))
            .build()
        val extras = notification.extras
        extras.putString(EXTRA_ITEM_ID, event.itemId)
        extras.putString(EXTRA_DUE_DATE, "${event.dueDate.year}-${event.dueDate.month}-${event.dueDate.day}")
        extras.putLong(EXTRA_REVISION, event.revision)
        post(appContext, REMINDER_TAG, notificationId(event.itemId), notification)
    }

    fun showPaid(
        context: Context,
        itemId: String,
        itemName: String,
        amountText: String?,
        paymentId: String,
        hideAmounts: Boolean,
    ) {
        val appContext = context.applicationContext
        ensureChannel(appContext)
        cancelReminder(appContext, itemId)
        if (!NotificationPermission.isGranted(appContext)) return
        val detail = when {
            hideAmounts -> "Payment recorded"
            !amountText.isNullOrBlank() -> "Payment recorded · $amountText"
            else -> "Payment recorded"
        }
        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("$itemName marked paid")
            .setContentText(detail)
            .setContentIntent(openAppIntent(appContext, itemId))
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .addAction(0, "Undo", undoIntent(appContext, itemId, paymentId))
            .build()
        post(appContext, PAID_TAG, notificationId(itemId), notification)
    }

    fun cancelReminder(context: Context, itemId: String) {
        NotificationManagerCompat.from(context.applicationContext)
            .cancel(REMINDER_TAG, notificationId(itemId))
    }

    fun cancelPaid(context: Context, itemId: String) {
        NotificationManagerCompat.from(context.applicationContext)
            .cancel(PAID_TAG, notificationId(itemId))
    }

    /** Removes every reminder notification, e.g. when restarting them after a privacy change. */
    fun cancelAllReminders(context: Context) {
        val appContext = context.applicationContext
        val manager = NotificationManagerCompat.from(appContext)
        val posted = runCatching { manager.activeNotifications }.getOrNull() ?: return
        posted.filter { it.tag == REMINDER_TAG }.forEach { manager.cancel(REMINDER_TAG, it.id) }
    }

    fun cancelForItem(context: Context, itemId: String) {
        cancelReminder(context, itemId)
        cancelPaid(context, itemId)
    }

    private fun post(context: Context, tag: String, id: Int, notification: android.app.Notification) {
        try {
            NotificationManagerCompat.from(context).notify(tag, id, notification)
        } catch (_: SecurityException) {
            // Permission was revoked between the check and the post; nothing to show.
        }
    }

    /** Posts every reminder whose trigger date is [today]. */
    fun deliverTodayReminders(
        context: Context,
        actions: BackgroundActions,
        today: java.time.LocalDate,
        hideAmounts: Boolean,
    ) {
        val appContext = context.applicationContext
        val events = actions.reminderEvents(today).filter { event ->
            event.triggerDate.year == today.year &&
                event.triggerDate.month == today.monthValue &&
                event.triggerDate.day == today.dayOfMonth
        }
        events.forEach { event ->
            showReminder(appContext, event, hideAmounts)
        }
    }

    /**
     * Drops reminder notifications whose item was paid/deleted/edited so the notification
     * never refers to a stale due.
     */
    fun syncReminders(context: Context, actions: BackgroundActions) {
        val appContext = context.applicationContext
        val active = runCatching { actions.agenda(null) }.getOrNull() ?: return
        val validKeys = active.map { agendaKey(it) }.toSet()
        val manager = NotificationManagerCompat.from(appContext)
        val posted = runCatching { manager.activeNotifications }.getOrNull() ?: return
        for (notification in posted) {
            if (notification.tag != REMINDER_TAG) continue
            val extras = notification.notification.extras
            val itemId = extras.getString(EXTRA_ITEM_ID) ?: continue
            val dueDate = extras.getString(EXTRA_DUE_DATE).orEmpty()
            val revision = if (extras.containsKey(EXTRA_REVISION)) extras.getLong(EXTRA_REVISION) else -1L
            if ("$itemId|$dueDate|$revision" !in validKeys) {
                manager.cancel(REMINDER_TAG, notification.id)
            }
        }
    }

    private fun agendaKey(entry: AgendaEntry): String =
        "${entry.itemId}|${entry.dueDate.year}-${entry.dueDate.month}-${entry.dueDate.day}|${entry.revision}"
}
