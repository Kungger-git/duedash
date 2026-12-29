package com.duedash.app.background

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.duedash.core.ReminderEvent
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * One alarm for the next 09:00 reminder slot. When it fires, [ReminderReceiver] posts all
 * reminders for that day and calls this again for the following slot.
 */
object ReminderScheduler {
    const val ACTION_REMINDER = "com.duedash.app.action.REMINDER"
    const val TRIGGER_HOUR = 9
    private const val REQUEST_CODE = 4100

    fun nextTrigger(events: List<ReminderEvent>, now: LocalDateTime): LocalDateTime? =
        events.asSequence()
            .map { event ->
                LocalDateTime.of(event.triggerDate.year, event.triggerDate.month, event.triggerDate.day, TRIGGER_HOUR, 0)
            }
            .filter { it.isAfter(now) }
            .minOrNull()

    private fun pendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java).apply { action = ACTION_REMINDER }
        return PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    fun reschedule(
        context: Context,
        actions: BackgroundActions = defaultBackgroundActions(context),
        now: LocalDateTime = LocalDateTime.now(),
    ) {
        val appContext = context.applicationContext
        val alarmManager = appContext.getSystemService(AlarmManager::class.java) ?: return
        val pending = pendingIntent(appContext)
        alarmManager.cancel(pending)
        val events = runCatching { actions.reminderEvents(now.toLocalDate()) }.getOrElse { emptyList() }
        val next = nextTrigger(events, now) ?: return
        val triggerAtMillis = next.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        if (Build.VERSION.SDK_INT >= 31 && alarmManager.canScheduleExactAlarms()) {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pending)
        } else {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pending)
        }
    }
}
