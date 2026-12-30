package com.duedash.app.ui

import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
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
import org.junit.Assert.assertEquals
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

    private fun showHome(
        theme: ThemeMode = ThemeMode.DARK,
        reducedMotion: Boolean = false,
        backDispatcher: NavigationEventDispatcher? = null,
    ) {
        viewModel = HomeViewModel(repository)
        compose.setContent {
            val dispatcher = remember(backDispatcher) {
                backDispatcher ?: NavigationEventDispatcher()
            }
            val backOwner = remember(dispatcher) {
                object : NavigationEventDispatcherOwner {
                    override val navigationEventDispatcher: NavigationEventDispatcher = dispatcher
                }
            }
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides backOwner) {
                DueDashTheme(theme) {
                    HomeScreen(
                        viewModel = viewModel,
                        isDark = theme == ThemeMode.DARK,
                        onToggleTheme = {},
                        onOpenHistory = {},
                        onOpenSettings = {},
                        reducedMotion = reducedMotion,
                    )
                }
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

    private fun rowFor(name: String) = viewModel.state.value.view!!
        .sections.flatMap { it.rows }
        .first { it.item.name == name }

    @Test
    fun rowLongPressAndMoreButtonOpenAdaptiveMenuAndChangeType() {
        seed(
            addItem("Rent", "15000", CivilDate(2027, 1, 6)),
            addItem("Internet", "1299.50", CivilDate(2027, 1, 22)),
        )
        showHome()
        val internetId = rowFor("Internet").item.id

        // Long-press the row itself opens the anchored menu with the full action list.
        compose.onNodeWithTag("row-$internetId").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithTag("row-menu-$internetId").assertIsDisplayed()
        compose.onNodeWithTag("menu-pay-part").assertIsDisplayed()
        compose.onNodeWithTag("menu-pay-part").assertIsDisplayed()
        compose.onNodeWithTag("menu-edit").assertIsDisplayed()
        compose.onNodeWithTag("menu-change-type").assertIsDisplayed()
        compose.onNodeWithTag("menu-history").assertIsDisplayed()
        compose.onNodeWithTag("menu-delete").assertIsDisplayed()
        compose.onNodeWithText("Delete").assertIsDisplayed()

        // Change type slides into a sub-panel and applies immediately.
        compose.onNodeWithTag("menu-change-type").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("menu-page-change-type").assertIsDisplayed()
        compose.onNodeWithTag("row-menu-back").assertIsDisplayed()
        compose.onNodeWithTag("menu-type-CREDIT").performClick()
        waitForState { state ->
            state.view!!.sections.flatMap { it.rows }
                .any { it.item.id == internetId && it.item.itemType == ItemType.CREDIT }
        }
        compose.onNodeWithTag("row-menu-$internetId").assertDoesNotExist()

        // The "…" button opens the same menu; History opens filtered history.
        compose.onNodeWithTag("more-$internetId").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("row-menu-$internetId").assertIsDisplayed()
        compose.onNodeWithTag("menu-history").performClick()
        waitForState { it.historyOpen && it.historyItemId == internetId }
        viewModel.closeHistory()

        // Delete is the separated red action.
        compose.onNodeWithTag("more-$internetId").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("menu-delete").performClick()
        waitForState { state ->
            state.view!!.sections.flatMap { it.rows }.none { it.item.id == internetId }
        }
        waitForText("Deleted Internet")
    }

    @Test
    fun rowMenuPayPartSlidesInRecordsPartialAndBackReturns() {
        seed(addItem("Rent", "15000", CivilDate(2027, 1, 6)))
        showHome()
        val rentId = rowFor("Rent").item.id

        compose.onNodeWithTag("more-$rentId").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("menu-pay-part").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("menu-page-pay-part").assertIsDisplayed()
        compose.onNodeWithTag("menu-pay-amount").assertTextContains("15000.00")

        // Back arrow returns to the main menu without changing anything.
        compose.onNodeWithTag("row-menu-back").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("menu-page-main").assertIsDisplayed()
        compose.onNodeWithTag("menu-pay-part").performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("menu-pay-amount").performTextReplacement("5000")
        compose.onNodeWithTag("menu-pay-save").performClick()
        waitForState { it.view?.totals?.overdueCents == 1_000_000L }
        compose.onNodeWithTag("row-menu-$rentId").assertDoesNotExist()
        compose.onNodeWithTag("total-overdue").assertTextContains("₱10,000.00")
        waitForText("Partial payment recorded for Rent")
    }

    @Test
    fun rowMenuHidesPayPartOnZeroAmountAndShowsRestoreOnCompleted() {
        seed(
            addItem("Zero bill", "0", CivilDate(2027, 1, 22)),
            addItem("Repair", "500", CivilDate(2027, 1, 20), repeat = RepeatRule.ONCE),
        )
        showHome()
        val zeroId = rowFor("Zero bill").item.id
        compose.onNodeWithTag("more-$zeroId").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("menu-pay-part").assertDoesNotExist()
        compose.onNodeWithTag("menu-edit").assertIsDisplayed()
        compose.onNodeWithText("Change type").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("row-menu-back").performClick()
        compose.waitForIdle()
        // Dismiss by tapping outside via back key is awkward in tests; click Edit then Cancel.
        compose.onNodeWithTag("menu-edit").performClick()
        waitForState { it.activeSheet is ActiveSheet.Edit }
        viewModel.cancelEdit(zeroId)
        waitForState { it.activeSheet == null }

        // Complete Repair, expand Completed, then use its menu Restore action.
        val repairId = rowFor("Repair").item.id
        compose.onNodeWithContentDescription("Mark Repair paid").performClick()
        waitForState { state ->
            state.view!!.sections
                .filter { it.section == com.duedash.core.SectionKind.COMPLETED }
                .flatMap { it.rows }
                .any { it.item.id == repairId && it.item.archived }
        }
        compose.onNodeWithTag("section-COMPLETED").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("more-$repairId").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("menu-pay-part").assertDoesNotExist()
        compose.onNodeWithTag("menu-restore").assertIsDisplayed()
        compose.onNodeWithTag("menu-restore").performClick()
        waitForState { state ->
            state.view!!.sections
                .filter { it.section != com.duedash.core.SectionKind.COMPLETED }
                .flatMap { it.rows }
                .any { it.item.id == repairId && !it.item.archived && it.canPay }
        }
    }

    @Test
    fun rowMenuNearBottomEdgeFlipsUpward() {
        repeat(8) { index ->
            seed(addItem("Bill $index", "${100 + index}", CivilDate(2027, 2, 1 + index)))
        }
        showHome()
        val last = rowFor("Bill 7").item.id
        compose.onNodeWithTag("home-list")
            .performScrollToNode(androidx.compose.ui.test.hasTestTag("more-$last"))
        compose.waitForIdle()
        val cardBounds = compose.onNodeWithTag("card-$last").fetchSemanticsNode().boundsInWindow
        compose.onNodeWithTag("more-$last").performClick()
        compose.waitForIdle()
        val menuBounds = compose.onNodeWithTag("row-menu-$last").fetchSemanticsNode().boundsInWindow
        // Near the bottom edge the menu opens above the row instead of below it.
        org.junit.Assert.assertTrue(
            "menu top ${menuBounds.top} should be above card bottom ${cardBounds.bottom}",
            menuBounds.top < cardBounds.bottom - menuBounds.height + 1f ||
                menuBounds.bottom <= cardBounds.bottom,
        )
        compose.onNodeWithTag("menu-edit").assertIsDisplayed()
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

    @Test
    fun detailBackAndSwipeDownReverseExpansionPreservingScroll() {
        repeat(10) { index ->
            seed(addItem("Bill $index", "${100 + index}", CivilDate(2027, 2, 1 + index)))
        }
        val dispatcher = NavigationEventDispatcher()
        showHome(backDispatcher = dispatcher)
        val input = DirectNavigationEventInput()
        dispatcher.addInput(input)
        val id = rowFor("Bill 9").item.id
        compose.onNodeWithTag("home-list").performScrollToNode(hasTestTag("row-$id"))
        compose.waitForIdle()
        val before = compose.onNodeWithTag("row-$id").fetchSemanticsNode().boundsInWindow

        compose.onNodeWithTag("row-$id").performClick()
        waitForState { it.expandedItemId == id && it.details?.row?.item?.id == id }
        compose.waitForIdle()
        compose.onNodeWithTag("detail-overlay").assertIsDisplayed()
        compose.onNodeWithTag("detail-scrim").assertIsDisplayed()

        // A completed predictive-back gesture reverses the expansion.
        compose.runOnIdle {
            input.backStarted(NavigationEvent(NavigationEvent.EDGE_LEFT, 0.2f, 0f, 0f, 0L))
            input.backProgressed(NavigationEvent(NavigationEvent.EDGE_LEFT, 0.6f, 0f, 0f, 0L))
            input.backCompleted()
        }
        waitForState { it.expandedItemId == null }
        compose.waitForIdle()
        compose.onNodeWithTag("detail-overlay").assertDoesNotExist()
        compose.onNodeWithTag("detail-scrim").assertDoesNotExist()
        val afterBack = compose.onNodeWithTag("row-$id").fetchSemanticsNode().boundsInWindow
        assertEquals(before.top, afterBack.top, 0.5f)

        compose.onNodeWithTag("row-$id").performClick()
        waitForState { it.expandedItemId == id && it.details?.row?.item?.id == id }
        compose.waitForIdle()
        compose.onNodeWithTag("detail-overlay").performTouchInput { swipeDown() }
        waitForState { it.expandedItemId == null }
        compose.waitForIdle()
        compose.onNodeWithTag("detail-overlay").assertDoesNotExist()
        val afterSwipe = compose.onNodeWithTag("row-$id").fetchSemanticsNode().boundsInWindow
        assertEquals(before.top, afterSwipe.top, 0.5f)
    }

    @Test
    fun reducedMotionExpandsWithShortCrossFadeInLightTheme() {
        seed(addItem("Internet", "1299.50", CivilDate(2027, 1, 22)))
        showHome(theme = ThemeMode.LIGHT, reducedMotion = true)
        val id = rowFor("Internet").item.id

        compose.onNodeWithTag("row-$id").performClick()
        waitForState { it.expandedItemId == id && it.details?.row?.item?.id == id }
        compose.waitForIdle()
        compose.onNodeWithTag("detail-overlay").assertIsDisplayed()
        compose.onNodeWithTag("detail-scrim").assertIsDisplayed()
        compose.onNodeWithTag("detail-due-$id").assertIsDisplayed()
        compose.onNodeWithTag("detail-pay").assertIsDisplayed()

        compose.onNodeWithTag("detail-back").performClick()
        waitForState { it.expandedItemId == null }
        compose.waitForIdle()
        compose.onNodeWithTag("detail-overlay").assertDoesNotExist()
    }

    @Test
    fun doubleTapPayRecordsSinglePayment() {
        seed(addItem("Rent", "15000", CivilDate(2027, 1, 6)))
        showHome()
        val id = rowFor("Rent").item.id

        compose.onNodeWithTag("pay-$id").performTouchInput { doubleClick() }
        waitForState { state ->
            state.view?.sections?.flatMap { it.rows }
                ?.firstOrNull { it.item.id == id }
                ?.item?.dueDate == CivilDate(2027, 2, 6)
        }
        compose.waitForIdle()
        val payments = runBlocking {
            repository.history(id).payments.count { it.itemId == id && !it.undone }
        }
        assertEquals(1, payments)
    }

    @Test
    fun reducedMotionMenuSubpanelsAreCrossFadesAndTapsStayResponsive() {
        seed(addItem("Rent", "15000", CivilDate(2027, 1, 6)))
        showHome(reducedMotion = true)
        val id = rowFor("Rent").item.id

        compose.onNodeWithTag("more-$id").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("row-menu-$id").assertIsDisplayed()
        compose.onNodeWithTag("menu-change-type").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("menu-page-change-type").assertIsDisplayed()
        compose.onNodeWithTag("row-menu-back").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("menu-page-main").assertIsDisplayed()
        compose.onNodeWithTag("menu-change-type").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("menu-type-LOAN").performClick()
        waitForState { state ->
            state.view!!.sections.flatMap { it.rows }
                .any { it.item.id == id && it.item.itemType == ItemType.LOAN }
        }
        compose.onNodeWithTag("row-menu-$id").assertDoesNotExist()
    }
}
