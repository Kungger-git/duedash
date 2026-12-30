package com.duedash.app.ui

import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import com.duedash.app.data.AppLogo
import com.duedash.app.data.DueDashRepository
import com.duedash.app.data.SettingsRepository
import com.duedash.app.data.ThemeMode
import com.duedash.core.CivilDate
import com.duedash.core.Command
import com.duedash.core.ItemDraft
import com.duedash.core.ItemType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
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
class DueDashRootTest {
    @get:Rule
    val compose = createComposeRule()

    private val today = LocalDate.of(2027, 1, 20)
    private lateinit var tempDir: File
    private lateinit var repository: DueDashRepository
    private lateinit var settings: SettingsRepository
    private lateinit var viewModel: HomeViewModel

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("duedash-root").toFile()
        repository = DueDashRepository(File(tempDir, "duedash.db").absolutePath, clock = { today })
        settings = SettingsRepository(ApplicationProvider.getApplicationContext())
        runBlocking {
            settings.setThemeMode(ThemeMode.DARK)
            settings.setLogo(AppLogo.default)
        }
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

    private fun seedRent() {
        runBlocking {
            val pending = repository.submit(
                Command.AddItem(
                    ItemDraft(
                        name = "Rent",
                        amountInput = "15000",
                        dueDate = CivilDate(2027, 1, 6),
                        itemType = ItemType.BILL,
                        repeatRule = com.duedash.core.RepeatRule.MONTHLY,
                        installments = null,
                        amountMode = null,
                    ),
                ),
            )
            val outcome = repository.commit(pending.token)
            assertNull(outcome.failure)
        }
    }

    private fun showRoot() {
        viewModel = HomeViewModel(repository)
        compose.setContent {
            DueDashRoot(viewModel = viewModel, settings = settings)
        }
        waitFor { viewModel.state.value.loading.not() }
    }

    private fun themeMode(): ThemeMode = runBlocking {
        withTimeout(5_000) { settings.themeMode.first { true } }
    }

    private fun logo(): AppLogo = runBlocking {
        withTimeout(5_000) { settings.logo.first { true } }
    }

    @Test
    fun logoSelectionPersistsAndSwitchesVariantWithTheme() {
        showRoot()

        // DashD is the default logo in dark mode.
        compose.onNodeWithTag("app-logo-DASH_D-dark").assertExists()

        compose.onNodeWithTag("open-settings").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("logo-DASH_D").performScrollTo().assertIsSelected()
        compose.onNodeWithTag("logo-PESO_COIN").performScrollTo().performClick()
        waitFor { logo() == AppLogo.PESO_COIN }
        compose.onNodeWithTag("logo-PESO_COIN").assertIsSelected()
        compose.onNodeWithTag("logo-PESO_COIN-dark", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("settings-back").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("app-logo-PESO_COIN-dark").assertExists()

        // Switching to light keeps the chosen logo but swaps artwork immediately.
        compose.onNodeWithTag("theme-toggle").performClick()
        waitFor { themeMode() == ThemeMode.LIGHT }
        waitFor {
            compose.onAllNodesWithTag("app-logo-PESO_COIN-light").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("app-logo-PESO_COIN-light").assertExists()

        compose.onNodeWithTag("open-settings").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("logo-PESO_COIN-light", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("logo-PESO_COIN").assertIsSelected()
    }

    @Test
    fun headerThemeTogglePersistsAndSettingsCanChooseDarkAgain() {
        showRoot()

        // Dark is the default; the header offers a one-tap switch to Light.
        compose.onNodeWithText("Light").assertIsDisplayed()
        compose.onNodeWithTag("theme-toggle").performClick()
        waitFor { themeMode() == ThemeMode.LIGHT }
        waitFor { compose.onAllNodesWithText("Dark").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(ThemeMode.LIGHT, themeMode())

        // Settings shows the current choice and offers System as well.
        compose.onNodeWithTag("open-settings").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Appearance").assertIsDisplayed()
        compose.onNodeWithTag("theme-DARK").performClick()
        waitFor { themeMode() == ThemeMode.DARK }
        compose.onNodeWithTag("theme-SYSTEM").performClick()
        waitFor { themeMode() == ThemeMode.SYSTEM }
        compose.onNodeWithTag("theme-DARK").performClick()
        waitFor { themeMode() == ThemeMode.DARK }
        compose.onNodeWithTag("settings-back").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Light").assertIsDisplayed()
        assertEquals(ThemeMode.DARK, themeMode())
    }

    @Test
    fun historyOffersUndoOnlyForLatestPaymentAndUndoRestoresHome() {
        seedRent()
        showRoot()

        compose.onNodeWithContentDescription("Mark Rent paid").performClick()
        waitForState { it.view?.totals?.overdueCents == 0L }

        compose.onNodeWithTag("open-history").performClick()
        waitForState { it.historyOpen && it.history != null }
        compose.onNodeWithText("Payment history").assertIsDisplayed()
        // Exactly one Undo: only the latest non-undone payment for the item.
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Undo").fetchSemanticsNodes().size == 1
        }

        val undo = compose.onAllNodesWithText("Undo")[0]
        undo.performSemanticsAction(SemanticsActions.OnClick)
        waitFor { viewModel.state.value.history?.payments?.firstOrNull()?.undone == true }
        waitFor {
            compose.onAllNodesWithText("Undone", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(
            0,
            compose.onAllNodesWithText("Undo").fetchSemanticsNodes().size,
        )

        // Home reflects the restored overdue state.
        compose.onNodeWithTag("history-back").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("total-overdue").assertTextContains("₱15,000.00")
    }
}
