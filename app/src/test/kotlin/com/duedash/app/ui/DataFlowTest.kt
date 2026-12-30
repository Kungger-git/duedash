package com.duedash.app.ui

import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import com.duedash.app.data.DueDashRepository
import com.duedash.app.data.SettingsRepository
import com.duedash.app.data.ThemeMode
import com.duedash.core.CivilDate
import com.duedash.core.Command
import com.duedash.core.ItemDraft
import com.duedash.core.ItemType
import com.duedash.core.RepeatRule
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class DataFlowTest {
    @get:Rule
    val compose = createComposeRule()

    private val today = LocalDate.of(2027, 1, 20)
    private lateinit var tempDir: File
    private lateinit var repository: DueDashRepository
    private lateinit var settings: SettingsRepository
    private lateinit var viewModel: HomeViewModel

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("duedash-data").toFile()
        repository = DueDashRepository(File(tempDir, "duedash.db").absolutePath, clock = { today })
        settings = SettingsRepository(ApplicationProvider.getApplicationContext())
        runBlocking { settings.setThemeMode(ThemeMode.DARK) }
    }

    @After
    fun tearDown() {
        repository.close()
        tempDir.deleteRecursively()
    }

    private fun idleMain() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private fun waitForState(predicate: (HomeUiState) -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline) {
            idleMain()
            if (predicate(viewModel.state.value)) {
                compose.waitForIdle()
                return
            }
            Thread.sleep(10)
        }
        throw AssertionError("State condition not met: ${viewModel.state.value}")
    }

    private fun waitForText(text: String) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline) {
            idleMain()
            compose.waitForIdle()
            if (compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()) {
                return
            }
            Thread.sleep(10)
        }
        throw AssertionError("Text not shown: $text")
    }

    private fun seed(command: Command) {
        runBlocking {
            val pending = repository.submit(command)
            val outcome = repository.commit(pending.token)
            assertNull(outcome.failure)
        }
    }

    private fun addItem(name: String, amount: String, due: CivilDate, type: ItemType = ItemType.BILL): Command =
        Command.AddItem(
            ItemDraft(
                name = name,
                amountInput = amount,
                dueDate = due,
                itemType = type,
                repeatRule = RepeatRule.MONTHLY,
                installments = null,
                amountMode = null,
            ),
        )

    private fun showRoot() {
        viewModel = HomeViewModel(repository)
        compose.setContent {
            DueDashRoot(viewModel = viewModel, settings = settings)
        }
        waitForState { !it.loading }
    }

    private fun clickInSheet(tag: String) {
        compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    @Test
    fun importPreviewReportsMalformedRowsThenCommitsValidOnes() {
        showRoot()

        val csv = listOf(
            "Name,Amount,Due Date,Type",
            "Rent,\"₱15,000.00\",1/6/2027,Bill",
            "Broken,abc,1/6/2027,Bill",
            "Car Loan (31/36),\"₱20,000\",1/25/2027,Loan",
            "Card 4111 1111 1111 9876,500,2/1/2027,Credit",
        ).joinToString("\n")
        viewModel.previewImport(csv)
        waitForState { it.importPreview != null && !it.importLoading }

        val preview = viewModel.state.value.importPreview!!
        assertEquals(3L, preview.validCount)
        assertEquals(1L, preview.invalidCount)

        // Preview lists every row and masks the card number before anything is stored.
        waitForText("3 rows ready to import · 1 row needs fixing")
        waitForText("Card ••9876")
        compose.onNodeWithTag("import-row-2").assertExists()
        compose.onNodeWithTag("import-row-3").assertExists()
        compose.onAllNodesWithText("Skipped", substring = true).fetchSemanticsNodes().isNotEmpty()
        // Nothing has been written yet.
        assertEquals(false, viewModel.state.value.view?.hasAnyItems)

        clickInSheet("import-confirm")
        waitForState { it.importCsv == null && it.view?.hasAnyItems == true }
        // Append only: the three valid rows exist, malformed row skipped and announced.
        assertEquals(3L, viewModel.state.value.view?.totals?.activeCount)
        waitForText("Imported 3 items · skipped 1 row")

        compose.onNodeWithText("Rent").assertIsDisplayed()
        compose.onNodeWithText("Car Loan").assertIsDisplayed()
        compose.onNodeWithText("Card ••9876").assertIsDisplayed()
        compose.onAllNodesWithText("Installments 31/36", substring = true).fetchSemanticsNodes().isNotEmpty()
        compose.onNodeWithTag("total-outstanding").assertExists()
        assertEquals(3_550_000L, viewModel.state.value.view?.totals?.outstandingCents)
    }

    @Test
    fun importWithOnlyMalformedRowsCannotBeCommitted() {
        showRoot()
        viewModel.previewImport("Name,Amount,Due Date,Type\nBad,abc,nope,Bill\n")
        waitForState { it.importPreview != null && !it.importLoading }

        waitForText("0 rows ready to import · 1 row needs fixing")
        compose.onNodeWithTag("import-confirm").assertExists()
        val confirm = compose.onNodeWithTag("import-confirm").fetchSemanticsNode()
        // The confirm button is disabled when nothing is valid.
        assertEquals(true, confirm.config.any { it.key == SemanticsProperties.Disabled })
        clickInSheet("import-cancel")
        waitForState { it.importCsv == null }
        assertEquals(false, viewModel.state.value.view?.hasAnyItems)
    }

    @Test
    fun restorePreviewConfirmsBeforeReplacingAndRejectsInvalidFiles() {
        seed(addItem("Rent", "15000", CivilDate(2027, 1, 6)))
        // One payment so the backup carries history too.
        runBlocking {
            val pending = repository.submit(Command.MarkPaid(viewModelItemId(), null, null))
            val outcome = repository.commit(pending.token)
            assertNull(outcome.failure)
        }
        val backup = runBlocking { repository.exportBackup() }
        seed(addItem("Temp", "500", CivilDate(2027, 1, 22)))

        showRoot()
        compose.onNodeWithText("Temp").assertIsDisplayed()
        compose.onNodeWithTag("total-overdue").assertTextContains("₱0.00")

        // An invalid file never opens the confirmation sheet.
        viewModel.previewRestore("{\"format\":\"not-a-backup\"}")
        waitForState { it.dataNotice != null }
        assertNull(viewModel.state.value.restoreSummary)
        viewModel.clearDataNotice(viewModel.state.value.dataNotice!!.id)

        viewModel.previewRestore(backup)
        waitForState { it.restoreSummary != null }
        waitForText("1 item · 1 payment · 0 completed")
        // Still nothing changed until the user confirms.
        compose.onNodeWithText("Temp").assertExists()

        clickInSheet("restore-confirm")
        waitForState { it.restoreJson == null && it.view?.totals?.activeCount == 1L }
        waitForText("Backup restored")
        assertEquals(listOf("Rent"), viewModel.state.value.view?.sections.orEmpty().flatMap { section -> section.rows.map { it.item.name } })
        compose.onAllNodesWithText("Temp").fetchSemanticsNodes().let { nodes ->
            assertEquals(0, nodes.size)
        }
        // Paying Rent moved it to Feb 6, which the backup restores exactly.
        assertEquals("Feb 6, 2027", viewModel.state.value.view?.sections?.flatMap { it.rows }?.first()?.dueText)
    }

    private fun viewModelItemId(): String = runBlocking {
        // The seed helper ran synchronously above; read the item through a fresh view query.
        repository.refresh().sections.flatMap { it.rows }.first { it.item.name == "Rent" }.item.id
    }

    @Test
    fun deletedItemStaysInRecentlyDeletedAndRestoresToHome() {
        seed(addItem("Internet", "1299.50", CivilDate(2027, 1, 22)))
        showRoot()
        val id = viewModel.state.value.view!!.sections.flatMap { it.rows }.first().item.id

        viewModel.delete(id)
        waitForState { it.view?.hasAnyItems == false }
        waitForText("Deleted Internet")

        compose.onNodeWithTag("open-history").performClick()
        waitForState { it.historyOpen && it.history != null && it.recentlyDeleted != null }
        compose.onNodeWithTag("history-tab-deleted").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("deleted-item-$id").assertIsDisplayed()
        waitForText("30 days left")

        compose.onNodeWithTag("restore-deleted-$id").performClick()
        waitForState {
            it.view?.hasAnyItems == true &&
                it.view?.totals?.outstandingCents == 129_950L &&
                it.recentlyDeleted?.rows?.isEmpty() == true
        }

        compose.onNodeWithTag("history-back").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Internet").assertIsDisplayed()
        compose.onNodeWithTag("total-outstanding").assertTextContains("₱1,299.50")
    }

    @Test
    fun settingsDataRowsInvokeTheirActions() {
        var importClicks = 0
        var exportClicks = 0
        var backupClicks = 0
        var restoreClicks = 0
        compose.setContent {
            com.duedash.app.ui.theme.DueDashTheme(ThemeMode.DARK) {
                SettingsScreen(
                    themeMode = ThemeMode.DARK,
                    onThemeMode = {},
                    onBack = {},
                    onImportFromSheet = { importClicks++ },
                    onExportCsv = { exportClicks++ },
                    onBackup = { backupClicks++ },
                    onRestoreBackup = { restoreClicks++ },
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("settings-import").performScrollTo().performClick()
        compose.onNodeWithTag("settings-export-csv").performScrollTo().performClick()
        compose.onNodeWithTag("settings-backup").performScrollTo().performClick()
        compose.onNodeWithTag("settings-restore").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(1, importClicks)
        assertEquals(1, exportClicks)
        assertEquals(1, backupClicks)
        assertEquals(1, restoreClicks)
        // Buttons are below the fold only on very small screens; scroll target into view first if needed.
        compose.onNodeWithTag("settings-import").assertExists()
        assertNotNull(compose.onAllNodesWithTag("settings-restore").fetchSemanticsNodes().firstOrNull())
        compose.onNodeWithTag("settings-restore").assertExists()
    }
}
