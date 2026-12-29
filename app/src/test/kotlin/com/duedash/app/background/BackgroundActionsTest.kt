package com.duedash.app.background

import com.duedash.app.widget.buildWidgetRows
import com.duedash.core.CivilDate
import com.duedash.core.Command
import com.duedash.core.DueDash
import com.duedash.core.HomeQuery
import com.duedash.core.InstallmentInput
import com.duedash.core.ItemDraft
import com.duedash.core.ItemType
import com.duedash.core.ReminderKind
import com.duedash.core.RepeatRule
import com.duedash.core.TypeFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import java.time.LocalDateTime

/** Exercises the Rust-backed agenda, reminder triggers and notification/widget mutations. */
class BackgroundActionsTest {
    private val today = LocalDate.of(2027, 1, 20)
    private lateinit var tempDir: File
    private lateinit var dbPath: String
    private val ids = mutableMapOf<String, String>()
    private lateinit var actions: BackgroundActions

    private fun date(y: Int, m: Int, d: Int) = CivilDate(y, m, d)

    private fun addItem(
        core: DueDash,
        name: String,
        amount: String,
        due: CivilDate,
        type: ItemType = ItemType.BILL,
        repeat: RepeatRule = RepeatRule.MONTHLY,
        installments: InstallmentInput? = null,
    ) {
        val pending = core.submit(
            Command.AddItem(
                ItemDraft(
                    name = name,
                    amountInput = amount,
                    dueDate = due,
                    itemType = type,
                    repeatRule = repeat,
                    installments = installments,
                    amountMode = null,
                ),
            ),
        )
        val outcome = core.commit(pending.token)
        assertNull(outcome.failure)
        val row = outcome.view.sections.flatMap { it.rows }.first { it.item.name == name }
        ids[name] = row.item.id
    }

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("duedash-background").toFile()
        dbPath = File(tempDir, "duedash.db").absolutePath
        DueDash(dbPath).use { core ->
            core.setQuery(HomeQuery(date(2027, 1, 20), TypeFilter.ALL))
            addItem(core, "Overdue Rent", "1000", date(2027, 1, 15))
            addItem(core, "Internet", "50", date(2027, 1, 20))
            addItem(core, "Phone", "25", date(2027, 1, 21))
            addItem(
                core,
                "Car",
                "500",
                date(2027, 1, 23),
                type = ItemType.LOAN,
                installments = InstallmentInput(1, 36),
            )
            addItem(core, "Later", "20", date(2027, 2, 10), type = ItemType.CREDIT)
            addItem(core, "Zero", "0", date(2027, 1, 21), type = ItemType.CREDIT)
        }
        actions = BackgroundActions(dbPath, clock = { today })
    }

    @Test
    fun agendaAndReminderEventsComeFromRustRules() {
        val agenda = actions.agenda(limit = 3)
        assertEquals(listOf("Overdue Rent", "Internet", "Phone"), agenda.map { it.name })
        assertEquals("Overdue by 5 days", agenda[0].statusText)
        assertEquals("₱1,000.00", agenda[0].amountText)
        assertEquals("Due today", agenda[1].statusText)
        assertEquals(5, actions.agenda(null).size)

        val events = actions.reminderEvents()
        assertEquals(6, events.size)
        val todayTriggers = events.filter { it.triggerDate == date(2027, 1, 20) }
        assertEquals(listOf("Internet", "Car"), todayTriggers.map { it.name })
        assertEquals(listOf(ReminderKind.DUE_TODAY, ReminderKind.DUE_IN3_DAYS), todayTriggers.map { it.kind })
        assertEquals("Car due in 3 days", todayTriggers[1].title)
        assertEquals("₱500.00 · Loan", todayTriggers[1].bodyWithAmount)
        assertEquals("Loan · due Jan 23, 2027", todayTriggers[1].bodyHidden)
        assertTrue(events.none { it.name == "Zero" || it.name == "Overdue Rent" })

        assertEquals(
            LocalDateTime.of(2027, 1, 20, 9, 0),
            ReminderScheduler.nextTrigger(events, LocalDateTime.of(2027, 1, 20, 8, 30)),
        )
        assertEquals(
            LocalDateTime.of(2027, 1, 21, 9, 0),
            ReminderScheduler.nextTrigger(events, LocalDateTime.of(2027, 1, 20, 9, 0)),
        )
        assertEquals(
            LocalDateTime.of(2027, 2, 7, 9, 0),
            ReminderScheduler.nextTrigger(events, LocalDateTime.of(2027, 1, 25, 12, 0)),
        )
        assertNull(ReminderScheduler.nextTrigger(events, LocalDateTime.of(2027, 2, 11, 0, 0)))
    }

    @Test
    fun markPaidIsIdempotentAndUndoRestoresTheCycle() {
        val internetId = ids.getValue("Internet")
        val first = actions.markPaid(internetId, "notif-1")
        assertTrue(first.succeeded)
        assertEquals("Internet", first.itemName)
        assertEquals("₱50.00", first.amountText)
        assertNotNull(first.paymentId)
        assertNull(first.error)

        // Same command ID (double tap on the same notification action) is a no-op.
        val replay = actions.markPaid(internetId, "notif-1")
        assertEquals(first.paymentId, replay.paymentId)
        DueDash(dbPath).use { core ->
            val history = core.history(null)
            assertEquals(1L, history.totalCount)
            assertFalse(history.payments.single().undone)
        }

        val agendaAfter = actions.agenda(null)
        val internetAfter = agendaAfter.first { it.name == "Internet" }
        assertEquals(date(2027, 2, 20), internetAfter.dueDate)

        val undo = actions.undoPayment(first.paymentId!!)
        assertNull(undo.error)
        assertEquals(internetId, undo.itemId)
        val internetRestored = actions.agenda(null).first { it.name == "Internet" }
        assertEquals(date(2027, 1, 20), internetRestored.dueDate)
        DueDash(dbPath).use { core ->
            val history = core.history(null)
            assertEquals(1L, history.totalCount)
            assertTrue(history.payments.single().undone)
        }

        val missing = actions.markPaid("does-not-exist", "notif-missing")
        assertFalse(missing.succeeded)
        assertNotNull(missing.error)
    }

    @Test
    fun widgetRowsHideAmountsWhenLockIsEnabled() {
        val entries = actions.agenda(limit = 3)
        val shown = buildWidgetRows(entries, hideAmounts = false)
        assertEquals(listOf("Overdue Rent", "Internet", "Phone"), shown.map { it.name })
        assertEquals("₱1,000.00", shown[0].amount)
        assertTrue(shown[0].overdue)
        assertFalse(shown[1].overdue)
        assertTrue(shown[1].revision >= 1)

        val hidden = buildWidgetRows(entries, hideAmounts = true)
        assertTrue(hidden.all { it.amount == null })
        assertEquals("Due today", hidden[1].status)
    }
}
