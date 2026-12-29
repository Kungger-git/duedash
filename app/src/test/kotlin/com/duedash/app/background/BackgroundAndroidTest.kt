package com.duedash.app.background

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.duedash.app.data.SettingsRepository
import com.duedash.app.data.coreDatabasePath
import com.duedash.app.widget.WidgetActions
import com.duedash.core.CivilDate
import com.duedash.core.Command
import com.duedash.core.DueDash
import com.duedash.core.HomeQuery
import com.duedash.core.ItemDraft
import com.duedash.core.ItemType
import com.duedash.core.RepeatRule
import com.duedash.core.TypeFilter
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BackgroundAndroidTest {
    private lateinit var context: Context
    private lateinit var notificationManager: NotificationManager
    private val today = LocalDate.of(2027, 1, 20)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        notificationManager = context.getSystemService(NotificationManager::class.java)
        val app = context as Application
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(notificationManager).setNotificationsEnabled(true)
        deleteDatabaseFiles()
        runBlocking { SettingsRepository(context).setAppLockEnabled(false) }
        NotificationPublisher.ensureChannel(context)
    }

    @After
    fun tearDown() {
        runBlocking { SettingsRepository(context).setAppLockEnabled(false) }
        deleteDatabaseFiles()
    }

    private fun deleteDatabaseFiles() {
        val db = File(context.filesDir, "duedash.db")
        listOf(db, File(db.path + "-wal"), File(db.path + "-shm")).forEach { it.delete() }
    }

    private fun seedItem(
        name: String,
        amount: String,
        due: CivilDate,
        type: ItemType = ItemType.BILL,
        repeat: RepeatRule = RepeatRule.MONTHLY,
    ): String {
        DueDash(coreDatabasePath(context)).use { core ->
            core.setQuery(HomeQuery(CivilDate(2027, 1, 20), TypeFilter.ALL))
            val pending = core.submit(
                Command.AddItem(
                    ItemDraft(
                        name = name,
                        amountInput = amount,
                        dueDate = due,
                        itemType = type,
                        repeatRule = repeat,
                        installments = null,
                        amountMode = null,
                    ),
                ),
            )
            val outcome = core.commit(pending.token)
            assertNull(outcome.failure)
            return outcome.view.sections.flatMap { it.rows }.first { it.item.name == name }.item.id
        }
    }

    private fun waitUntil(timeoutMs: Long = 5_000, predicate: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(10)
        }
        assertTrue("Condition was not met before timeout", predicate())
    }

    private fun sortedAlarms(): List<Long> =
        shadowOf(context.getSystemService(AlarmManager::class.java)).scheduledAlarms.map { it.triggerAtMs }

    @Test
    fun permissionsAreDeclaredWithoutInternet() {
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS,
        )
        val requested = info.requestedPermissions?.toSet().orEmpty()
        assertTrue(Manifest.permission.POST_NOTIFICATIONS in requested)
        assertTrue(Manifest.permission.RECEIVE_BOOT_COMPLETED in requested)
        assertFalse(Manifest.permission.INTERNET in requested)
        assertTrue(NotificationPermission.isGranted(context))

        val boot = context.packageManager.queryBroadcastReceivers(
            Intent(Intent.ACTION_BOOT_COMPLETED).setPackage(context.packageName),
            0,
        )
        assertTrue(boot.any { it.activityInfo.name.endsWith("ReminderBootReceiver") })
        val widget = context.packageManager.queryBroadcastReceivers(
            Intent(android.appwidget.AppWidgetManager.ACTION_APPWIDGET_UPDATE).setPackage(context.packageName),
            0,
        )
        assertTrue(widget.any { it.activityInfo.name.endsWith("DueDashWidgetReceiver") })
    }

    @Test
    fun schedulerSetsTheNextNineAmAlarmAndBootReceiverReschedules() {
        seedItem("Rent", "1000", CivilDate(2027, 1, 23))
        val actions = BackgroundActions(coreDatabasePath(context), clock = { today })
        val now = LocalDateTime.of(2027, 1, 20, 8, 0)
        ReminderScheduler.reschedule(context, actions, now)
        val alarms = shadowOf(context.getSystemService(AlarmManager::class.java)).scheduledAlarms
        assertEquals(1, alarms.size)
        val expected = LocalDateTime.of(2027, 1, 20, 9, 0)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        assertEquals(AlarmManager.RTC_WAKEUP, alarms.single().getType())
        assertEquals(expected, alarms.single().triggerAtMs)
        assertTrue(alarms.single().isAllowWhileIdle)

        // A boot broadcast rebuilds the alarm and refreshes the widget.
        ReminderBootReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        waitUntil { sortedAlarms().isNotEmpty() }
    }

    @Test
    fun reminderNotificationMarksPaidAndUndoRestoresWithHiddenAmounts() {
        val itemId = seedItem("Rent", "1000", CivilDate(2027, 1, 20), type = ItemType.BILL)
        runBlocking { NotificationActions.deliverReminders(context, today) }
        waitUntil {
            shadowOf(notificationManager).getNotification(
                NotificationPublisher.REMINDER_TAG,
                NotificationPublisher.notificationId(itemId),
            ) != null
        }
        val shadow = shadowOf(notificationManager)
        val reminder = shadow.getNotification(
            NotificationPublisher.REMINDER_TAG,
            NotificationPublisher.notificationId(itemId),
        )
        assertNotNull(reminder)
        assertEquals("Rent due today", reminder.extras.getCharSequence("android.title").toString())
        assertEquals("₱1,000.00 · Bill", reminder.extras.getCharSequence("android.text").toString())
        assertEquals("Mark paid", reminder.actions.single().title.toString())
        assertEquals(
            itemId,
            reminder.extras.getString(NotificationPublisher.EXTRA_ITEM_ID),
        )
        val channels = shadow.notificationChannels.map { it.id }
        assertTrue(NotificationPublisher.CHANNEL_ID in channels)

        runBlocking { NotificationActions.markPaid(context, itemId, "cmd-1") }
        waitUntil {
            shadow.getNotification(
                NotificationPublisher.PAID_TAG,
                NotificationPublisher.notificationId(itemId),
            ) != null
        }
        assertNull(
            shadow.getNotification(
                NotificationPublisher.REMINDER_TAG,
                NotificationPublisher.notificationId(itemId),
            ),
        )
        val paid = shadow.getNotification(
            NotificationPublisher.PAID_TAG,
            NotificationPublisher.notificationId(itemId),
        )
        assertNotNull(paid)
        assertEquals("Rent marked paid", paid.extras.getCharSequence("android.title").toString())
        assertTrue(paid.extras.getCharSequence("android.text").toString().contains("₱1,000.00"))
        assertEquals("Undo", paid.actions.single().title.toString())

        // Extract the payment ID from the Undo action and undo it.
        val undoIntent = shadowOf(paid.actions.single().actionIntent).savedIntent
        val paymentId = undoIntent.getStringExtra(NotificationPublisher.EXTRA_PAYMENT_ID)
        assertNotNull(paymentId)
        runBlocking { NotificationActions.undoPayment(context, paymentId!!, itemId) }
        waitUntil {
            shadow.getNotification(
                NotificationPublisher.PAID_TAG,
                NotificationPublisher.notificationId(itemId),
            ) == null
        }
        DueDash(coreDatabasePath(context)).use { core ->
            val row = core.setQuery(HomeQuery(CivilDate(2027, 1, 20), TypeFilter.ALL))
                .sections.flatMap { it.rows }.single()
            assertEquals(CivilDate(2027, 1, 20), row.item.dueDate)
            val history = core.history(null)
            assertEquals(1L, history.totalCount)
            assertTrue(history.payments.single().undone)
        }

        // With app lock enabled the reminder hides the peso amount.
        runBlocking { SettingsRepository(context).setAppLockEnabled(true) }
        NotificationPublisher.showReminder(
            context,
            BackgroundActions(coreDatabasePath(context), clock = { today })
                .reminderEvents()
                .first { it.itemId == itemId },
            hideAmounts = true,
            commandId = "cmd-2",
        )
        val hidden = shadow.getNotification(
            NotificationPublisher.REMINDER_TAG,
            NotificationPublisher.notificationId(itemId),
        )
        assertNotNull(hidden)
        assertEquals("Bill · due today", hidden.extras.getCharSequence("android.text").toString())
        assertFalse(hidden.extras.getCharSequence("android.text").toString().contains("₱"))
    }

    @Test
    fun togglingAppLockScrubsAndRepostsReminderBodies() {
        val itemId = seedItem("Rent", "1000", CivilDate(2027, 1, 20))
        val actions = BackgroundActions(coreDatabasePath(context), clock = { today })
        val shadow = shadowOf(notificationManager)
        runBlocking { NotificationActions.deliverReminders(context, today) }
        waitUntil {
            shadow.getNotification(
                NotificationPublisher.REMINDER_TAG,
                NotificationPublisher.notificationId(itemId),
            ) != null
        }
        val visible = shadow.getNotification(
            NotificationPublisher.REMINDER_TAG,
            NotificationPublisher.notificationId(itemId),
        )!!
        assertTrue(visible.extras.getCharSequence("android.text").toString().contains("₱1,000.00"))

        // Enabling the lock cancels every reminder and re-posts it without amounts.
        runBlocking { SettingsRepository(context).setAppLockEnabled(true) }
        NotificationPublisher.cancelAllReminders(context)
        assertNull(
            shadow.getNotification(
                NotificationPublisher.REMINDER_TAG,
                NotificationPublisher.notificationId(itemId),
            ),
        )
        runBlocking { NotificationActions.deliverReminders(context, today) }
        waitUntil {
            shadow.getNotification(
                NotificationPublisher.REMINDER_TAG,
                NotificationPublisher.notificationId(itemId),
            ) != null
        }
        val hidden = shadow.getNotification(
            NotificationPublisher.REMINDER_TAG,
            NotificationPublisher.notificationId(itemId),
        )!!
        assertFalse(hidden.extras.getCharSequence("android.text").toString().contains("₱"))
        assertTrue(hidden.extras.getCharSequence("android.text").toString().contains("Bill · due today"))

        // Turning it off again restores the amount-bearing reminder.
        runBlocking { SettingsRepository(context).setAppLockEnabled(false) }
        NotificationPublisher.cancelAllReminders(context)
        runBlocking { NotificationActions.deliverReminders(context, today) }
        waitUntil {
            shadow.getNotification(
                NotificationPublisher.REMINDER_TAG,
                NotificationPublisher.notificationId(itemId),
            )?.extras?.getCharSequence("android.text")?.toString()?.contains("₱1,000.00") == true
        }
        assertEquals(1, shadow.getAllNotifications().count {
            it.extras.getCharSequence("android.title").toString() == "Rent due today"
        })
    }

    @Test
    fun widgetPayUsesRevisionForIdempotencyAndCancelsReminder() {
        val itemId = seedItem("Internet", "50", CivilDate(2027, 1, 20))
        val actions = BackgroundActions(coreDatabasePath(context), clock = { today })
        val entry = actions.agenda(limit = 3).single()
        runBlocking { NotificationActions.deliverReminders(context, today) }
        waitUntil {
            shadowOf(notificationManager).getNotification(
                NotificationPublisher.REMINDER_TAG,
                NotificationPublisher.notificationId(itemId),
            ) != null
        }

        runBlocking { WidgetActions.pay(context, itemId, entry.revision) }
        waitUntil {
            shadowOf(notificationManager).getNotification(
                NotificationPublisher.REMINDER_TAG,
                NotificationPublisher.notificationId(itemId),
            ) == null
        }
        // A second tap from the same rendered widget row (same revision) is a no-op.
        runBlocking { WidgetActions.pay(context, itemId, entry.revision) }
        DueDash(coreDatabasePath(context)).use { core ->
            val history = core.history(null)
            assertEquals(1L, history.totalCount)
            assertFalse(history.payments.single().undone)
        }
        assertEquals(CivilDate(2027, 2, 20), actions.agenda(limit = 3).first().dueDate)
    }
}
