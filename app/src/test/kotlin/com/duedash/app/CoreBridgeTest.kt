package com.duedash.app

import com.duedash.core.CivilDate
import com.duedash.core.Command
import com.duedash.core.CoreException
import com.duedash.core.DueDash
import com.duedash.core.HomeQuery
import com.duedash.core.ItemDraft
import com.duedash.core.ItemType
import com.duedash.core.RepeatRule
import com.duedash.core.SectionKind
import com.duedash.core.TypeFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.file.Files

/** Verifies the generated UniFFI/JNA bridge works on the host against the Rust core. */
class CoreBridgeTest {
    @Test
    fun coreRunsThroughUniffiOnTheHost() {
        val dbFile = Files.createTempFile("duedash-bridge", ".db").toFile()
        dbFile.deleteOnExit()
        DueDash(dbFile.absolutePath).use { core ->
            val today = CivilDate(2027, 1, 20)
            val empty = core.setQuery(HomeQuery(today, TypeFilter.ALL))
            assertTrue(empty.sections.flatMap { it.rows }.isEmpty())

            val pending = core.submit(
                Command.AddItem(
                    ItemDraft(
                        name = "Rent",
                        amountInput = "15000",
                        dueDate = CivilDate(2027, 1, 6),
                        itemType = ItemType.BILL,
                        repeatRule = RepeatRule.MONTHLY,
                        installments = null,
                        amountMode = null,
                    ),
                ),
            )
            assertEquals(1, pending.view.sections.flatMap { it.rows }.size)
            // The optimistic projection includes pending overlays, but nothing is written yet.
            assertEquals(1, core.refresh().sections.flatMap { it.rows }.size)
            assertEquals(0L, core.history(null).totalCount)

            val added = core.commit(pending.token)
            assertNull(added.failure)
            val row = added.view.sections.flatMap { it.rows }.single()
            assertEquals("Rent", row.item.name)
            assertEquals("₱15,000.00", row.amountText)
            assertEquals(SectionKind.OVERDUE, row.section)

            val paid = core.submit(
                Command.MarkPaid(row.item.id, null, null),
            )
            val paidOutcome = core.commit(paid.token)
            assertNull(paidOutcome.failure)
            assertNotNull(paidOutcome.undo)
            val moved = paidOutcome.view.sections.flatMap { it.rows }.single()
            assertEquals(CivilDate(2027, 2, 6), moved.item.dueDate)
            assertEquals(1L, core.history(null).totalCount)

            try {
                core.submit(
                    Command.AddItem(
                        ItemDraft(
                            name = " ",
                            amountInput = "10",
                            dueDate = today,
                            itemType = ItemType.BILL,
                            repeatRule = RepeatRule.MONTHLY,
                            installments = null,
                            amountMode = null,
                        ),
                    ),
                )
                fail("Expected validation failure")
            } catch (error: CoreException.Validation) {
                assertEquals("name", error.field)
                assertTrue(error.detail.contains("Enter a name"))
            }

            assertEquals("₱1,234.56", com.duedash.core.formatPhp(123456))
            assertTrue(core.exportCsv().contains("Rent,15000.00,2/6/2027,Bill"))
            assertTrue(core.exportBackup().contains("duedash-backup"))
        }
    }
}
