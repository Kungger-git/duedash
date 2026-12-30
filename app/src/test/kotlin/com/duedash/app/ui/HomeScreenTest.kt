package com.duedash.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.test.SemanticsNodeInteraction
import com.duedash.app.data.DueDashRepository
import com.duedash.app.data.ThemeMode
import com.duedash.app.ui.theme.DueDashTheme
import com.duedash.core.Command
import com.duedash.core.CivilDate
import com.duedash.core.InstallmentInput
import com.duedash.core.ItemDraft
import com.duedash.core.ItemType
import com.duedash.core.RepeatRule
import com.duedash.core.TypeFilter
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class HomeScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val today = LocalDate.of(2027, 1, 20)
    private lateinit var tempDir: File
    private lateinit var repository: DueDashRepository
    private lateinit var viewModel: HomeViewModel

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("duedash-ui").toFile()
        repository = DueDashRepository(
            dbPath = File(tempDir, "duedash.db").absolutePath,
            clock = { today },
        )
    }

    @After
    fun tearDown() {
        if (::viewModel.isInitialized) {
            // ViewModel uses viewModelScope; repository is closed below.
        }
        repository.close()
        tempDir.deleteRecursively()
    }

    private fun seed(vararg commands: Command) {
        runBlocking {
            commands.forEach { command ->
                val pending = repository.submit(command)
                val outcome = repository.commit(pending.token)
                assertNull(outcome.failure)
            }
        }
    }

    private fun addItem(
        name: String,
        amount: String,
        due: CivilDate,
        type: ItemType = ItemType.BILL,
        repeat: RepeatRule = RepeatRule.MONTHLY,
        installments: InstallmentInput? = null,
    ): Command = Command.AddItem(
        ItemDraft(
            name = name,
            amountInput = amount,
            dueDate = due,
            itemType = type,
            repeatRule = repeat,
            installments = installments,
            amountMode = null,
        ),
    )

    private fun idleMainLooper() {
        // Robolectric pauses the main looper; resume coroutines posted back to Main.
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    /** Dialog-window touch injection is unreliable under Robolectric; invoke OnClick directly. */
    private fun clickInSheet(tag: String) {
        compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    private fun waitForState(predicate: (HomeUiState) -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline) {
            idleMainLooper()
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
            idleMainLooper()
            compose.waitForIdle()
            if (compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()) {
                return
            }
            Thread.sleep(10)
        }
        throw AssertionError("Text not shown: $text")
    }

    private fun showHome() {
        viewModel = HomeViewModel(repository)
        compose.setContent {
            DueDashTheme(ThemeMode.DARK) {
                HomeScreen(
                    viewModel = viewModel,
                    isDark = true,
                    onToggleTheme = {},
                    onOpenHistory = {},
                    onOpenSettings = {},
                )
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun firstRunShowsEmptyStateAndZeroTotals() {
        showHome()

        compose.onNodeWithTag("empty-first-run").assertIsDisplayed()
        compose.onNodeWithText("Add first item").assertIsDisplayed()
        compose.onNodeWithText("Import from sheet").assertIsDisplayed()
        compose.onNodeWithTag("total-outstanding").assertTextContains("₱0.00")
        compose.onNodeWithTag("total-overdue").assertTextContains("₱0.00")
        compose.onNodeWithTag("total-due7").assertTextContains("₱0.00")
    }

    @Test
    fun homeShowsSectionsTotalsAndPaysWithSingleTapAndUndo() {
        seed(
            addItem("Rent", "15000", CivilDate(2027, 1, 6)),
            addItem("Internet", "1299.50", CivilDate(2027, 1, 22), type = ItemType.BILL),
            addItem("Card", "2500", CivilDate(2027, 2, 10), type = ItemType.CREDIT),
        )
        showHome()

        compose.onNodeWithTag("total-outstanding").assertTextContains("₱18,799.50")
        compose.onNodeWithTag("total-overdue").assertTextContains("₱15,000.00")
        compose.onNodeWithTag("total-due7").assertTextContains("₱1,299.50")
        compose.onNodeWithText("Rent").assertIsDisplayed()
        compose.onNodeWithText("Overdue by 14 days").assertIsDisplayed()
        compose.onNodeWithText("Due in 2 days").assertIsDisplayed()

        // One tap on Pay settles Rent and moves it one month ahead.
        compose.onNodeWithContentDescription("Mark Rent paid").performClick()
        waitForText("Marked Rent paid")
        compose.onNodeWithTag("total-overdue").assertTextContains("₱0.00")
        // Rent is still owed next month, so outstanding stays the same while overdue clears.
        compose.onNodeWithTag("total-outstanding").assertTextContains("₱18,799.50")
        compose.onNodeWithText("Marked Rent paid").assertIsDisplayed()

        // One tap on Undo in the snackbar restores the payment.
        compose.onNodeWithText("Undo").performClick()
        waitForState { it.view?.totals?.overdueCents == 1_500_000L && it.view.totals.outstandingCents == 1_879_950L }
        compose.onNodeWithTag("total-overdue").assertTextContains("₱15,000.00")
        compose.onNodeWithTag("total-outstanding").assertTextContains("₱18,799.50")
    }

    @Test
    fun undoToastShowsCountdownThenRestoredCheckAndHighlight() {
        seed(addItem("Rent", "15000", CivilDate(2027, 1, 6)))
        showHome()

        compose.onNodeWithContentDescription("Mark Rent paid").performClick()
        waitForText("Marked Rent paid")
        compose.onNodeWithTag("undo-toast").assertIsDisplayed()
        compose.onNodeWithTag("undo-button").assertIsDisplayed()

        compose.onNodeWithTag("undo-button").performClick()
        waitForState { it.highlight != null && it.view?.totals?.overdueCents == 1_500_000L }
        waitForText("Restored")
        compose.onNodeWithTag("restored-toast").assertIsDisplayed()
        compose.onNodeWithContentDescription("Restored, check mark").assertIsDisplayed()
        compose.onNodeWithText("✓").assertIsDisplayed()
        compose.onNodeWithTag("total-overdue").assertTextContains("₱15,000.00")

        // Highlight lasts about a second, then clears.
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
            .idleFor(java.time.Duration.ofMillis(1_100))
        waitForState { it.highlight == null }
    }

    @Test
    fun addItemThroughSheetSavesAndShowsRow() {
        showHome()
        compose.onNodeWithText("Add first item").performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("form-name").performTextInput("Rent")
        compose.onNodeWithTag("form-amount").performTextInput("15000")
        // Typing "Rent" suggests Bill; installments stay hidden until asked for.
        compose.onNodeWithTag("form-type-BILL").assertIsDisplayed()
        compose.onNodeWithTag("add-installments").assertIsDisplayed()
        compose.onNodeWithText("Jan 20, 2027").assertExists()
        clickInSheet("form-save")
        waitForState { it.activeSheet == null && it.view?.hasAnyItems == true }

        compose.onNodeWithText("Rent").assertIsDisplayed()
        compose.onNodeWithTag("total-outstanding").assertTextContains("₱15,000.00")
        compose.onNodeWithTag("total-due7").assertTextContains("₱15,000.00")
    }

    @Test
    fun addValidationErrorShowsInsideOpenSheetAndKeepsDraft() {
        showHome()
        compose.onNodeWithText("Add first item").performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("form-name").performTextInput("Rent")
        compose.waitForIdle()
        clickInSheet("form-save")
        waitForState { it.formError != null }

        compose.onNodeWithTag("form-error").assertExists()
        // Sheet is still open with the draft intact.
        compose.onNodeWithTag("form-name").assertTextContains("Rent")
    }

    @Test
    fun quickDateChipsAdvanceTheDraftDate() {
        showHome()
        compose.onNodeWithText("Add first item").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Jan 20, 2027").assertExists()
        clickInSheet("date-plus-month")
        waitForText("Feb 20, 2027")
        compose.onNodeWithText("Jan 20, 2027").assertDoesNotExist()
        clickInSheet("date-plus-month")
        waitForText("Mar 20, 2027")
        clickInSheet("date-plus-week")
        waitForText("Mar 27, 2027")
    }

    @Test
    fun editAmountOpensWithOldAmountSelectedAndSaves() {
        seed(addItem("Internet", "1299.50", CivilDate(2027, 1, 22)))
        showHome()

        compose.onNodeWithText("Internet").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Edit").performClick()
        compose.waitForIdle()

        val amountField = compose.onNodeWithTag("form-amount")
        amountField.assertTextContains("1299.50")
        val selection = amountField.fetchSemanticsNode()
            .config[SemanticsProperties.TextSelectionRange]
        org.junit.Assert.assertEquals(TextRange(0, "1299.50".length), selection)

        amountField.performTextReplacement("1500")
        clickInSheet("form-save")
        waitForState { it.activeSheet == null && it.view?.totals?.due7Cents == 150_000L }

        compose.onNodeWithTag("total-due7").assertTextContains("₱1,500.00")
        compose.onNodeWithText("Jan 22, 2027", substring = true).assertExists()
    }

    @Test
    fun longPressPayRecordsPartialAndKeepsDueDate() {
        seed(addItem("Rent", "15000", CivilDate(2027, 1, 6)))
        showHome()

        compose.onNodeWithContentDescription("Mark Rent paid")
            .performTouchInput { longClick() }
        compose.waitForIdle()

        val amountField = compose.onNodeWithTag("partial-amount")
        amountField.assertTextContains("15000.00")
        amountField.performTextReplacement("5000")
        clickInSheet("partial-save")
        waitForState { it.activeSheet == null && it.view?.totals?.overdueCents == 1_000_000L }

        compose.onNodeWithTag("total-overdue").assertTextContains("₱10,000.00")
        compose.onNodeWithTag("total-outstanding").assertTextContains("₱10,000.00")
        compose.onNodeWithText("Jan 6, 2027", substring = true).assertExists()
        compose.onNodeWithText("Overdue by 14 days").assertIsDisplayed()
    }

    @Test
    fun disclosureDeleteSoftDeletesWithUndoSnackbar() {
        seed(addItem("Internet", "1299.50", CivilDate(2027, 1, 22)))
        showHome()

        compose.onNodeWithText("Internet").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Delete").performClick()
        waitForState { it.view?.hasAnyItems == false }

        compose.onNodeWithTag("empty-first-run").assertIsDisplayed()
        compose.onNodeWithTag("total-outstanding").assertTextContains("₱0.00")
        compose.onNodeWithText("Deleted Internet").assertIsDisplayed()

        compose.onNodeWithText("Undo").performClick()
        waitForState { it.view?.hasAnyItems == true }
        compose.onNodeWithText("Internet").assertIsDisplayed()
        compose.onNodeWithTag("total-outstanding").assertTextContains("₱1,299.50")
    }

    @Test
    fun filterUpdatesListAndTotals() {
        seed(
            addItem("Card", "2500", CivilDate(2027, 2, 10), type = ItemType.CREDIT),
            addItem("Internet", "1299.50", CivilDate(2027, 1, 22), type = ItemType.BILL),
        )
        showHome()

        compose.onNodeWithTag("filter-CREDIT").performClick()
        waitForState { it.filter == TypeFilter.CREDIT && it.view?.totals?.outstandingCents == 250_000L }
        compose.onNodeWithText("Card").assertIsDisplayed()
        compose.onNodeWithText("Internet").assertDoesNotExist()
        compose.onNodeWithTag("total-outstanding").assertTextContains("₱2,500.00")

        compose.onNodeWithTag("filter-BILL").performClick()
        waitForState { it.filter == TypeFilter.BILL && it.view?.totals?.outstandingCents == 129_950L }
        compose.onNodeWithText("Internet").assertIsDisplayed()
        compose.onNodeWithTag("total-outstanding").assertTextContains("₱1,299.50")

        compose.onNodeWithTag("filter-LOAN").performClick()
        waitForState { it.filter == TypeFilter.LOAN && it.view?.sections?.all { section -> section.rows.isEmpty() } == true }
        compose.onNodeWithTag("empty-filter").assertIsDisplayed()
    }

    @Test
    fun addSheetSuggestsTypeAndRepeatThenInstallmentsDefaultToFixed() {
        showHome()
        compose.onNodeWithTag("add-item").performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("form-name").performTextInput("Credit card weekly")
        waitForState {
            val draft = it.addForm?.draft
            draft?.itemType == ItemType.CREDIT && draft.repeatRule == RepeatRule.WEEKLY
        }
        compose.onNodeWithTag("form-type-CREDIT").assertIsSelected()
        compose.onNodeWithTag("form-repeat-WEEKLY").assertIsSelected()

        // Installment fields stay hidden until asked for.
        compose.onNodeWithTag("form-installments-paid").assertDoesNotExist()
        clickInSheet("add-installments")
        waitForState { it.addForm?.draft?.installmentsEnabled == true }
        compose.onNodeWithTag("form-installments-paid").assertExists()
        compose.onNodeWithTag("form-installments-total").assertExists()
        // Installments switch the default amount mode from Statement to Fixed.
        compose.onNodeWithTag("form-mode-FIXED").assertIsSelected()
    }
}
