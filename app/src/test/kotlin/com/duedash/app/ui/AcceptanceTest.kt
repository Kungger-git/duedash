package com.duedash.app.ui

import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import com.duedash.app.data.DueDashRepository
import com.duedash.app.data.ThemeMode
import com.duedash.app.ui.theme.DueDashTheme
import com.duedash.core.CivilDate
import com.duedash.core.Command
import com.duedash.core.InstallmentInput
import com.duedash.core.ItemDraft
import com.duedash.core.ItemType
import com.duedash.core.RepeatRule
import com.duedash.core.RowView
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.time.LocalDate

/**
 * Acceptance-table regression tests: every user task is driven through the UI in both
 * the dark (default) and light themes, with the real Rust core on a temp SQLite DB.
 * `taps` counts pointer taps on interactive controls; typing and swipes are tracked
 * separately so the maxima from the acceptance table stay enforced.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class AcceptanceTest(private val theme: ThemeMode) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun themes(): List<Array<Any>> = listOf(
            arrayOf(ThemeMode.DARK),
            arrayOf(ThemeMode.LIGHT),
        )
    }

    @get:Rule
    val compose = createComposeRule()

    private val today = LocalDate.of(2027, 1, 20)
    private lateinit var tempDir: File
    private lateinit var repository: DueDashRepository
    private lateinit var viewModel: HomeViewModel
    private var taps = 0
    private var swipes = 0

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("duedash-acceptance").toFile()
        repository = DueDashRepository(File(tempDir, "duedash.db").absolutePath, clock = { today })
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

    private fun waitFor(predicate: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline) {
            idleMain()
            compose.waitForIdle()
            if (predicate()) return
            Thread.sleep(10)
        }
        throw AssertionError("Condition not met")
    }

    private fun seed(
        name: String,
        amount: String,
        due: CivilDate,
        type: ItemType = ItemType.BILL,
        repeat: RepeatRule = RepeatRule.MONTHLY,
        installments: InstallmentInput? = null,
    ) {
        runBlocking {
            val pending = repository.submit(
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
            assertNull(repository.commit(pending.token).failure)
        }
    }

    private fun row(name: String): RowView =
        viewModel.state.value.view!!.sections.flatMap { it.rows }.first { it.item.name == name }

    private fun showHome() {
        viewModel = HomeViewModel(repository)
        compose.setContent {
            DueDashTheme(theme) {
                HomeScreen(
                    viewModel = viewModel,
                    isDark = theme == ThemeMode.DARK,
                    onToggleTheme = {},
                    onOpenHistory = {},
                    onOpenSettings = {},
                )
            }
        }
        waitForState { !it.loading && it.view != null }
        compose.waitForIdle()
    }

    private fun tap(node: SemanticsNodeInteraction) {
        taps += 1
        node.performClick()
        idleMain()
    }

    private fun tapInSheet(node: SemanticsNodeInteraction) {
        taps += 1
        node.performSemanticsAction(SemanticsActions.OnClick)
        idleMain()
    }

    @Test
    fun markPaidIsOneTap() {
        seed("Rent", "15000", CivilDate(2027, 1, 6))
        showHome()

        tap(compose.onNodeWithContentDescription("Mark Rent paid"))
        waitForState { it.view?.totals?.overdueCents == 0L }
        waitFor { row("Rent").item.dueDate == CivilDate(2027, 2, 6) }

        assertEquals(1, taps)
        assertEquals(0, swipes)
        compose.onNodeWithTag("total-overdue").assertTextContains("₱0.00")
    }

    @Test
    fun markPaidIsOneSwipe() {
        seed("Rent", "15000", CivilDate(2027, 1, 6))
        showHome()
        val id = row("Rent").item.id

        swipes += 1
        compose.onNodeWithTag("card-$id").performTouchInput { swipeRight() }
        compose.waitForIdle()
        idleMain()
        waitForState { it.view?.totals?.overdueCents == 0L }
        waitFor { row("Rent").item.dueDate == CivilDate(2027, 2, 6) }

        assertEquals(0, taps)
        assertEquals(1, swipes)
    }

    @Test
    fun undoIsOneTap() {
        seed("Rent", "15000", CivilDate(2027, 1, 6))
        showHome()
        // Pay first; Undo itself is measured from the next tap.
        compose.onNodeWithContentDescription("Mark Rent paid").performClick()
        waitForState { it.view?.totals?.overdueCents == 0L }
        waitFor { compose.onAllNodesWithTag("total-overdue").fetchSemanticsNodes().isNotEmpty() }
        waitFor { compose.onAllNodesWithText("Undo").fetchSemanticsNodes().isNotEmpty() }

        taps = 0
        tap(compose.onNodeWithText("Undo"))
        waitForState { it.view?.totals?.overdueCents == 1_500_000L }

        assertEquals(1, taps)
        compose.onNodeWithTag("total-overdue").assertTextContains("₱15,000.00")
    }

    @Test
    fun changeAmountIsTapTypeSave() {
        seed("Internet", "1299.50", CivilDate(2027, 1, 22))
        showHome()
        val id = row("Internet").item.id

        tap(compose.onNodeWithTag("amount-$id"))
        waitForState { it.activeSheet is ActiveSheet.Edit && it.editForms[id] != null }
        val amountField = compose.onNodeWithTag("form-amount")
        amountField.assertTextContains("1299.50")
        val selection = amountField.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]
        assertEquals(0, selection.start)
        assertEquals("1299.50".length, selection.end)

        amountField.performTextReplacement("1500")
        tapInSheet(compose.onNodeWithTag("form-save"))
        waitForState { it.activeSheet == null && it.view?.totals?.due7Cents == 150_000L }

        assertEquals("tap + type + Save", 2, taps)
        compose.onNodeWithTag("total-due7").assertTextContains("₱1,500.00")
    }

    @Test
    fun changeDueDateIsTapAndPick() {
        seed("Internet", "1299.50", CivilDate(2027, 1, 22))
        showHome()
        val id = row("Internet").item.id

        taps = 0
        tap(compose.onNodeWithTag("due-$id"))
        waitFor { compose.onAllNodesWithTag("date-picker").fetchSemanticsNodes().isNotEmpty() }

        // Picking a day applies immediately and closes the picker: no extra Save.
        tapInSheet(compose.onNodeWithText("Monday, January 25, 2027"))
        waitFor { row("Internet").item.dueDate == CivilDate(2027, 1, 25) }
        waitFor { compose.onAllNodesWithTag("date-picker").fetchSemanticsNodes().isEmpty() }

        assertEquals(2, taps)
        compose.onNodeWithText("Jan 25, 2027").assertIsDisplayed()
    }

    @Test
    fun expansionShowsTravelingDetailsTabsAndPinnedPay() {
        seed("Internet", "1299.50", CivilDate(2027, 1, 22), installments = InstallmentInput(1, 6))
        showHome()
        val id = row("Internet").item.id

        tap(compose.onNodeWithTag("row-$id"))
        waitForState { it.expandedItemId == id && it.details?.row?.item?.id == id }
        compose.waitForIdle()
        compose.onNodeWithTag("detail-overlay").assertIsDisplayed()
        compose.onNodeWithTag("detail-scrim").assertIsDisplayed()
        compose.onNodeWithTag("detail-name-$id").assertTextContains("Internet")
        compose.onNodeWithTag("detail-amount-$id").assertTextContains("₱1,299.50")
        compose.onNodeWithTag("detail-due-$id").assertTextContains("Jan 22, 2027")
        compose.onNodeWithTag("detail-type").assertTextContains("Bill")
        compose.onNodeWithTag("detail-repeat").assertTextContains("Monthly", substring = true)
        compose.onNodeWithTag("detail-amount-mode").assertIsDisplayed()
        compose.onNodeWithTag("detail-installments").assertTextContains("1 of 6 paid")
        compose.onNodeWithTag("detail-pay").assertIsDisplayed()

        tap(compose.onNodeWithTag("detail-tab-history"))
        compose.onNodeWithTag("detail-history").assertIsDisplayed()
        compose.onNodeWithText("Payment history").assertIsDisplayed()
        compose.onNodeWithText("No payments yet.").assertIsDisplayed()
        tap(compose.onNodeWithTag("detail-tab-overview"))
        compose.onNodeWithTag("detail-overview").assertIsDisplayed()

        // Pinned Pay is reachable without scrolling and records one payment here.
        tap(compose.onNodeWithTag("detail-pay"))
        waitForState { it.details?.payments?.isNotEmpty() == true }
        assertEquals(1L, viewModel.state.value.details?.paymentCount)

        // Editor entry points are still direct from the row.
        tap(compose.onNodeWithTag("detail-back"))
        waitForState { it.expandedItemId == null }
        tap(compose.onNodeWithTag("amount-$id"))
        waitForState { it.activeSheet is ActiveSheet.Edit && it.editForms[id] != null }
        compose.onNodeWithTag("form-amount").assertTextContains("1299.50")
    }

    @Test
    fun searchPalettePaysInBothThemes() {
        seed("Internet", "1299.50", CivilDate(2027, 1, 22))
        showHome()

        tap(compose.onNodeWithTag("open-search"))
        waitForState { it.paletteOpen && it.palette != null }
        compose.onNodeWithTag("search-field").performTextInput("pay Internet")
        waitForState { it.palette?.command?.canExecute == true }
        waitFor { compose.onAllNodesWithText("Pay Internet · ₱1,299.50").fetchSemanticsNodes().isNotEmpty() }
        // Just showing the command must not pay yet.
        assertEquals(CivilDate(2027, 1, 22), row("Internet").item.dueDate)

        compose.onNodeWithTag("search-field").performImeAction()
        waitForState { !it.paletteOpen && it.view?.sections?.flatMap { s -> s.rows }?.firstOrNull { r -> r.item.name == "Internet" }?.item?.dueDate == CivilDate(2027, 2, 22) }
        compose.waitForIdle()
        assertEquals(CivilDate(2027, 2, 22), row("Internet").item.dueDate)
    }

    @Test
    fun addItemIsPlusNameAmountDateSave() {
        showHome()
        tap(compose.onNodeWithTag("add-item"))
        waitForState { it.activeSheet == ActiveSheet.Add }

        compose.onNodeWithTag("form-name").performTextInput("Meralco")
        compose.onNodeWithTag("form-amount").performTextInput("1200")
        tapInSheet(compose.onNodeWithTag("date-plus-month"))
        waitFor { compose.onAllNodesWithText("Feb 20, 2027").fetchSemanticsNodes().isNotEmpty() }
        tapInSheet(compose.onNodeWithTag("form-save"))
        waitForState { it.activeSheet == null && it.view?.hasAnyItems == true }

        assertEquals(3, taps)
        val saved = row("Meralco")
        assertEquals(CivilDate(2027, 2, 20), saved.item.dueDate)
        assertEquals(120_000L, saved.item.amountCents)
        compose.onNodeWithTag("total-outstanding").assertTextContains("₱1,200.00")
    }
}
