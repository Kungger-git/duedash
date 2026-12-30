package com.duedash.app.ui

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.duedash.app.data.DueDashRepository
import com.duedash.app.data.ThemeMode
import com.duedash.app.ui.theme.DueDashTheme
import com.duedash.core.CivilDate
import com.duedash.core.Command
import com.duedash.core.ItemDraft
import com.duedash.core.ItemType
import com.duedash.core.RepeatRule
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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

/** TalkBack reachability checks for labels, actions, roles and 48 dp touch targets. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class AccessibilityTest {
    @get:Rule
    val compose = createComposeRule()

    private val today = LocalDate.of(2027, 1, 20)
    private lateinit var tempDir: File
    private lateinit var repository: DueDashRepository
    private lateinit var viewModel: HomeViewModel

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("duedash-a11y").toFile()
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
        waitForState { !it.loading && it.view != null }
        compose.waitForIdle()
    }

    private fun density(): Float =
        ApplicationProvider.getApplicationContext<Context>().resources.displayMetrics.density

    private fun assertMinTouchTarget(tag: String) {
        val node = compose.onNodeWithTag(tag).fetchSemanticsNode()
        val minPx = 48f * density()
        assertTrue(
            "$tag height ${node.size.height}px is below 48dp (${minPx}px)",
            node.size.height >= minPx - 1f,
        )
    }

    private fun textOf(tag: String): String =
        compose.onNodeWithTag(tag).fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.Text)
            ?.joinToString(" ") { it.text }
            .orEmpty()

    @Test
    fun homeControlsExposeTalkBackLabelsAndCustomActions() {
        val rentId = seed("Rent", "15000", CivilDate(2027, 1, 6))
        showHome()

        val payNode = compose.onNodeWithContentDescription("Mark Rent paid").fetchSemanticsNode()
        val customActions = payNode.config.getOrNull(SemanticsActions.CustomActions).orEmpty()
        assertTrue(customActions.any { it.label == "Partial payment" })
        assertTrue(payNode.config.contains(SemanticsActions.OnClick))
        assertMinTouchTarget("pay-$rentId")

        val moreNode = compose.onNodeWithContentDescription("More actions for Rent").fetchSemanticsNode()
        assertTrue(moreNode.config.contains(SemanticsActions.OnClick))
        assertMinTouchTarget("more-$rentId")

        val rowNode = compose.onNodeWithTag("row-$rentId").fetchSemanticsNode()
        assertTrue(rowNode.config.contains(SemanticsActions.OnClick))
        assertTrue(rowNode.config.contains(SemanticsActions.OnLongClick))

        assertMinTouchTarget("open-search")
        assertMinTouchTarget("add-item")
        assertMinTouchTarget("filter-ALL")
        compose.onNodeWithText("Search").assertIsDisplayed()
        compose.onNodeWithText("+ Add").assertIsDisplayed()

        // Expand the row: detail actions are labeled and reachable too.
        compose.onNodeWithTag("row-$rentId").performClick()
        waitForState { it.expandedItemId == rentId && it.details != null }
        val detailPay = compose.onNodeWithContentDescription("Mark Rent paid").fetchSemanticsNode()
        assertTrue(detailPay.config.contains(SemanticsActions.OnClick))
        assertMinTouchTarget("detail-pay")
        assertMinTouchTarget("detail-back")
        assertMinTouchTarget("detail-tab-overview")
        compose.onNodeWithContentDescription("Back").performClick()
        waitForState { it.expandedItemId == null }
    }

    @Test
    fun paletteControlsResultsAndCommandsAreTalkBackReachable() {
        val rentId = seed("Rent", "15000", CivilDate(2027, 1, 6))
        val loanA = seed("Metro Bank Loan A", "150000", CivilDate(2027, 2, 1), ItemType.LOAN)
        val loanB = seed("Metro Bank Loan B", "250000", CivilDate(2027, 2, 2), ItemType.LOAN)
        showHome()

        compose.onNodeWithTag("open-search").performClick()
        waitForState { it.paletteOpen && it.palette != null }
        val field = compose.onNodeWithTag("search-field").fetchSemanticsNode()
        assertTrue(field.config.contains(SemanticsActions.SetText))
        assertTrue(field.config.contains(SemanticsActions.OnClick))
        val fieldDescription = field.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        assertTrue(fieldDescription.any { it.contains("Search items") })
        assertMinTouchTarget("search-field")
        assertMinTouchTarget("palette-close")
        val overdueHeader = compose.onNodeWithTag("palette-section-overdue").fetchSemanticsNode()
        assertTrue(overdueHeader.config.contains(SemanticsProperties.Heading))

        // Blank query shortcuts are clickable buttons with readable labels.
        compose.onNodeWithTag("palette-close").assertIsDisplayed()
        assertMinTouchTarget("search-result-$rentId")

        compose.onNodeWithTag("search-field").performTextInput("rent")
        waitForState { it.palette?.query == "rent" && !it.paletteLoading }
        val result = compose.onNodeWithTag("search-result-$rentId").fetchSemanticsNode()
        assertTrue(result.config.contains(SemanticsActions.OnClick))
        val resultText = textOf("search-result-$rentId")
        assertTrue(resultText.contains("Rent"))
        assertTrue(resultText.contains("₱15,000.00"))

        // Ambiguous pay is disabled as a command, exposes both options as buttons and
        // never auto-pays from TalkBack's activate action.
        compose.onNodeWithTag("search-field").performTextReplacement("pay Metro Bank")
        waitForState { it.palette?.query == "pay Metro Bank" && !it.paletteLoading }
        waitForText("Choose an item")
        val command = compose.onNodeWithTag("palette-command").fetchSemanticsNode()
        assertTrue(command.config.contains(SemanticsProperties.Disabled))
        assertTrue(textOf("palette-command").contains("Pay", ignoreCase = true))
        val hitA = compose.onNodeWithTag("search-result-$loanA").fetchSemanticsNode()
        val hitB = compose.onNodeWithTag("search-result-$loanB").fetchSemanticsNode()
        assertTrue(hitA.config.contains(SemanticsActions.OnClick))
        assertTrue(hitB.config.contains(SemanticsActions.OnClick))
        assertTrue(textOf("search-result-$loanA").contains("Metro Bank Loan A"))
        assertTrue(textOf("search-result-$loanB").contains("Metro Bank Loan B"))
        assertTrue(hitA.size.height >= 48f * density() - 1f)
        assertTrue(hitB.size.height >= 48f * density() - 1f)
    }

    @Test
    fun historyUndoAndRecentlyDeletedRestoreHaveUniqueLabels() {
        val rentId = seed("Rent", "15000", CivilDate(2027, 1, 6))
        val internetId = seed("Internet", "1299.50", CivilDate(2027, 1, 22))
        runBlocking {
            val paid = repository.submit(Command.MarkPaid(rentId, null, null))
            repository.commit(paid.token)
            val deleted = repository.submit(Command.DeleteItem(internetId))
            repository.commit(deleted.token)
        }
        val history = runBlocking { repository.history(null) }
        val deleted = runBlocking { repository.recentlyDeleted() }
        val undoIds = mutableListOf<String>()
        val restoreIds = mutableListOf<String>()
        compose.setContent {
            DueDashTheme(ThemeMode.DARK) {
                HistoryScreen(
                    history = history,
                    onBack = {},
                    onUndoPayment = { undoIds += it },
                    recentlyDeleted = deleted,
                    onRestoreDeleted = { restoreIds += it },
                )
            }
        }
        compose.waitForIdle()

        compose.onNodeWithContentDescription("Undo payment for Rent").assertIsDisplayed()
        compose.onNodeWithContentDescription("Undo payment for Rent").performClick()
        assertEquals(1, undoIds.size)

        compose.onNodeWithTag("history-tab-deleted").performClick()
        compose.waitForIdle()
        val restore = compose.onNodeWithContentDescription("Restore Internet")
        restore.assertIsDisplayed()
        val node = restore.fetchSemanticsNode()
        assertTrue(node.size.height >= 48f * density() - 1f)
        restore.performClick()
        assertEquals(listOf(internetId), restoreIds)
    }

    @Test
    fun accessibilityTimeoutExtendsUndoToastWindow() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val shadow = Shadows.shadowOf(manager)
        shadow.setInteractiveUiTimeout(0)
        shadow.setNonInteractiveUiTimeout(0)
        assertEquals(6_000L, recommendedUndoTimeout(context))

        shadow.setInteractiveUiTimeout(12_000)
        assertEquals(12_000L, recommendedUndoTimeout(context))

        // Very short system values never make the toast shorter than the default.
        shadow.setInteractiveUiTimeout(1_000)
        assertEquals(6_000L, recommendedUndoTimeout(context))
    }
}
