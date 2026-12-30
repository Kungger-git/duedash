package com.duedash.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import com.duedash.app.data.DueDashRepository
import com.duedash.app.data.ThemeMode
import com.duedash.app.ui.theme.DueDashTheme
import com.duedash.core.CivilDate
import com.duedash.core.Command
import com.duedash.core.ItemDraft
import com.duedash.core.ItemType
import com.duedash.core.PaletteCommandKind
import com.duedash.core.RepeatRule
import com.duedash.core.SearchMatchKind
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
class PaletteTest {
    @get:Rule
    val compose = createComposeRule()

    private val today = LocalDate.of(2027, 1, 20)
    private lateinit var tempDir: File
    private lateinit var repository: DueDashRepository
    private lateinit var viewModel: HomeViewModel
    private var themeClicks = 0
    private var importClicks = 0
    private var exportClicks = 0

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("duedash-palette").toFile()
        repository = DueDashRepository(
            dbPath = File(tempDir, "duedash.db").absolutePath,
            clock = { today },
        )
    }

    @After
    fun tearDown() {
        repository.close()
        tempDir.deleteRecursively()
    }

    private fun seed(
        name: String,
        amount: String,
        due: CivilDate,
        type: ItemType = ItemType.BILL,
    ): String = runBlocking {
        val pending = repository.submit(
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
            ),
        )
        val outcome = repository.commit(pending.token)
        assertNull(outcome.failure)
        outcome.itemId!!
    }

    private fun idleMain() {
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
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

    private fun waitForText(text: String, substring: Boolean = false) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline) {
            idleMain()
            compose.waitForIdle()
            if (compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()) return
            Thread.sleep(10)
        }
        throw AssertionError("Text not shown: $text")
    }

    private fun showHome(
        theme: ThemeMode = ThemeMode.DARK,
        reducedMotion: Boolean = false,
    ) {
        viewModel = HomeViewModel(repository)
        compose.setContent {
            DueDashTheme(theme) {
                HomeScreen(
                    viewModel = viewModel,
                    isDark = theme == ThemeMode.DARK,
                    onToggleTheme = { themeClicks += 1 },
                    onOpenHistory = {},
                    onOpenSettings = {},
                    onImportFromSheet = { importClicks += 1 },
                    onExportCsv = { exportClicks += 1 },
                    reducedMotion = reducedMotion,
                )
            }
        }
        waitForState { !it.loading && it.view != null }
        compose.waitForIdle()
    }

    private fun openPalette() {
        compose.onNodeWithTag("open-search").performClick()
        waitForState { it.paletteOpen && it.palette != null }
        compose.onNodeWithTag("search-field").assertIsDisplayed()
    }

    private fun typeQuery(query: String) {
        compose.onNodeWithTag("search-field").performTextInput(query)
        waitForState { it.palette?.query == query && !it.paletteLoading }
    }

    @Test
    fun emptyPaletteShowsOverdueNextDueAndRecentActions() {
        seed("Rent", "15000", CivilDate(2027, 1, 6))
        seed("Internet", "1299.50", CivilDate(2027, 1, 22))
        val gymId = seed("Gym", "2000", CivilDate(2027, 1, 6))
        showHome()

        compose.onNodeWithContentDescription("Mark Gym paid").performClick()
        waitForState { it.view?.sections?.flatMap { s -> s.rows }?.any { r -> r.item.id == gymId && r.item.dueDate == CivilDate(2027, 2, 6) } == true }
        openPalette()

        waitForState { it.palette?.recentActions?.isNotEmpty() == true }
        compose.onNodeWithTag("palette-section-overdue").assertIsDisplayed()
        compose.onNodeWithTag("palette-section-next-due").assertIsDisplayed()
        compose.onNodeWithTag("palette-section-recent").assertIsDisplayed()
        waitForText("Overdue")
        waitForText("Next due")
        waitForText("Recent actions")
        waitForText("Paid Gym", substring = true)
    }

    @Test
    fun typedSearchRanksPrefixThenSubstringAndPickingExpandsTheItem() {
        val prefixId = seed("Rent", "15000", CivilDate(2027, 1, 6))
        val substringId = seed("My Rent", "4500", CivilDate(2027, 1, 28))
        seed("Rnnt", "900", CivilDate(2027, 1, 29))
        showHome()
        openPalette()
        typeQuery("rent")

        val results = viewModel.state.value.palette!!.results
        assertEquals(listOf(prefixId, substringId), results.map { it.row.item.id })
        assertEquals(SearchMatchKind.PREFIX, results[0].matchKind)
        assertEquals(SearchMatchKind.SUBSTRING, results[1].matchKind)
        compose.onNodeWithTag("best-match").assertIsDisplayed()
        compose.onNodeWithTag("search-result-$prefixId").assertIsDisplayed()
        compose.onNodeWithTag("search-result-$substringId").assertIsDisplayed()

        // Clicking a result expands that row and closes the palette.
        compose.onNodeWithTag("search-result-$substringId").performClick()
        waitForState { it.expandedItemId == substringId && !it.paletteOpen }
        compose.onNodeWithTag("detail-overlay").assertIsDisplayed()
        compose.onNodeWithTag("detail-name-$substringId").assertTextContains("My Rent")
    }

    @Test
    fun enterRunsTheBestMatchAndTypeQueriesHighlightTheType() {
        val loanId = seed("Metro Bank", "150000", CivilDate(2027, 2, 1), ItemType.LOAN)
        showHome()
        openPalette()
        typeQuery("loans")

        val hit = viewModel.state.value.palette!!.results.single()
        assertEquals(SearchMatchKind.TYPE, hit.matchKind)
        assertTrue(hit.typeHighlight)
        compose.onNodeWithTag("search-result-$loanId").assertIsDisplayed()

        compose.onNodeWithTag("search-field").performImeAction()
        waitForState { it.expandedItemId == loanId && !it.paletteOpen }
        compose.onNodeWithTag("detail-overlay").assertIsDisplayed()
    }

    @Test
    fun payCommandShowsNameAndAmountThenEnterPaysExactlyOnce() {
        val rentId = seed("Rent", "15000", CivilDate(2027, 1, 6))
        showHome()
        openPalette()
        typeQuery("pay Rent")

        val command = viewModel.state.value.palette!!.command!!
        assertEquals(PaletteCommandKind.PAY, command.kind)
        assertTrue(command.canExecute)
        assertEquals(rentId, command.targetItemId)
        waitForText("Pay Rent · ₱15,000.00")
        // Nothing runs until Enter/command tap; the name and amount were visible first.
        assertEquals(1_500_000L, viewModel.state.value.view!!.totals.overdueCents)

        compose.onNodeWithTag("search-field").performImeAction()
        waitForState { it.view?.totals?.overdueCents == 0L && !it.paletteOpen }
        waitForText("Marked Rent paid")
        val history = runBlocking { repository.history(null) }
        assertEquals(1L, history.totalCount)
    }

    @Test
    fun ambiguousPayListsBothLoansAndNeverAutoPays() {
        val firstId = seed("Metro Bank Loan A", "150000", CivilDate(2027, 2, 1), ItemType.LOAN)
        val secondId = seed("Metro Bank Loan B", "250000", CivilDate(2027, 2, 2), ItemType.LOAN)
        showHome()
        openPalette()
        typeQuery("pay Metro Bank")

        val palette = viewModel.state.value.palette!!
        val command = palette.command!!
        assertFalse(command.canExecute)
        assertTrue(command.requiresChoice)
        assertNull(command.targetItemId)
        assertEquals(setOf(firstId, secondId), palette.results.map { it.row.item.id }.toSet())
        compose.onNodeWithTag("search-result-$firstId").assertIsDisplayed()
        compose.onNodeWithTag("search-result-$secondId").assertIsDisplayed()

        // Enter must not pay the first match when the name is ambiguous.
        compose.onNodeWithTag("search-field").performImeAction()
        compose.waitForIdle()
        idleMain()
        val state = viewModel.state.value
        assertTrue(state.paletteOpen)
        assertEquals(40_000_000L, state.view!!.totals.outstandingCents)
        assertEquals(0L, runBlocking { repository.history(null) }.totalCount)

        // Picking one expands it instead of paying either loan.
        compose.onNodeWithTag("search-result-$secondId").performClick()
        waitForState { it.expandedItemId == secondId && !it.paletteOpen }
        assertEquals(0L, runBlocking { repository.history(null) }.totalCount)
    }

    @Test
    fun addThemeImportExportCommandsRunAndRememberRecentActions() {
        seed("Rent", "15000", CivilDate(2027, 1, 6))
        showHome()
        openPalette()
        typeQuery("add Groceries")
        assertEquals(PaletteCommandKind.ADD, viewModel.state.value.palette!!.command!!.kind)
        compose.onNodeWithTag("search-field").performImeAction()
        waitForState { it.activeSheet == ActiveSheet.Add && it.addForm?.draft?.name == "Groceries" }
        viewModel.cancelAdd()
        waitForState { it.activeSheet == null }

        openPalette()
        typeQuery("theme")
        compose.onNodeWithTag("search-field").performImeAction()
        waitForState { !it.paletteOpen }
        assertEquals(1, themeClicks)

        openPalette()
        typeQuery("import")
        compose.onNodeWithTag("search-field").performImeAction()
        waitForState { !it.paletteOpen }
        assertEquals(1, importClicks)

        openPalette()
        typeQuery("export")
        compose.onNodeWithTag("search-field").performImeAction()
        waitForState { !it.paletteOpen }
        assertEquals(1, exportClicks)

        openPalette()
        waitForState {
            val labels = it.palette?.recentActions?.map { action -> action.label }.orEmpty()
            labels.any { label -> label.contains("Export") } &&
                labels.any { label -> label.contains("Import") } &&
                labels.any { label -> label.contains("theme") }
        }
    }

    @Test
    fun reducedMotionLightThemePaletteStillMorphsAndRuns() {
        val rentId = seed("Rent", "15000", CivilDate(2027, 1, 6))
        showHome(theme = ThemeMode.LIGHT, reducedMotion = true)
        openPalette()
        typeQuery("pay Rent")
        compose.onNodeWithTag("palette-command").assertIsDisplayed()
        compose.onNodeWithTag("search-field").performImeAction()
        waitForState { it.view?.totals?.overdueCents == 0L && !it.paletteOpen }
        assertEquals(rentId, runBlocking { repository.history(null) }.payments.single().itemId)
    }
}
