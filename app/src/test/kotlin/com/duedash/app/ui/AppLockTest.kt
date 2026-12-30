package com.duedash.app.ui

import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import com.duedash.app.background.BiometricAuth
import com.duedash.app.background.BiometricRunner
import com.duedash.app.background.defaultBiometricRunner
import com.duedash.app.background.findFragmentActivity
import com.duedash.app.data.DueDashRepository
import com.duedash.app.data.SettingsRepository
import com.duedash.app.data.ThemeMode
import com.duedash.core.CivilDate
import com.duedash.core.Command
import com.duedash.core.ItemDraft
import com.duedash.core.ItemType
import com.duedash.core.RepeatRule
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBiometricManager
import java.io.File
import java.nio.file.Files
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class AppLockTest {
    @get:Rule
    val compose = createComposeRule()

    private val today = LocalDate.of(2027, 1, 20)
    private lateinit var context: Context
    private lateinit var tempDir: File
    private lateinit var repository: DueDashRepository
    private lateinit var settings: SettingsRepository
    private lateinit var viewModel: HomeViewModel
    private lateinit var lifecycleOwner: FakeLifecycleOwner

    /** Lets a test decide exactly when the biometric prompt succeeds, fails or is cancelled. */
    private class FakeRunner : BiometricRunner {
        val pending = ArrayDeque<BiometricRunnerCall>()
        var available = true

        override fun isAvailable(context: Context): Boolean = available

        override fun prompt(
            onSuccess: () -> Unit,
            onError: (String) -> Unit,
            onCancel: () -> Unit,
        ) {
            pending.addLast(BiometricRunnerCall(onSuccess, onError, onCancel))
        }

        val calls: Int get() = pending.size + completed

        var completed = 0

        fun succeed() {
            val call = pending.removeFirst()
            completed++
            call.onSuccess()
        }

        fun fail(message: String) {
            val call = pending.removeFirst()
            completed++
            call.onError(message)
        }

        fun cancel() {
            val call = pending.removeFirst()
            completed++
            call.onCancel()
        }
    }

    private data class BiometricRunnerCall(
        val onSuccess: () -> Unit,
        val onError: (String) -> Unit,
        val onCancel: () -> Unit,
    )

    /** Lifecycle that a test can drive between foreground and background. */
    private class FakeLifecycleOwner : LifecycleOwner {
        private val registry = LifecycleRegistry(this).apply {
            currentState = Lifecycle.State.RESUMED
        }
        override val lifecycle: Lifecycle get() = registry

        fun background() {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        }

        fun foreground() {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = Files.createTempDirectory("duedash-lock").toFile()
        repository = DueDashRepository(File(tempDir, "duedash.db").absolutePath, clock = { today })
        settings = SettingsRepository(context)
        runBlocking {
            settings.setThemeMode(ThemeMode.DARK)
            settings.setAppLockEnabled(false)
        }
        lifecycleOwner = FakeLifecycleOwner()
    }

    @After
    fun tearDown() {
        runBlocking { settings.setAppLockEnabled(false) }
        repository.close()
        tempDir.deleteRecursively()
    }

    private fun setSystemBiometricsAvailable(available: Boolean) {
        val frameworkManager = context.getSystemService(android.hardware.biometrics.BiometricManager::class.java)
        Shadow.extract<ShadowBiometricManager>(frameworkManager).setCanAuthenticate(available)
    }

    private fun idleMain() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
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

    private fun hasText(text: String): Boolean =
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun hasTag(tag: String): Boolean =
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun lockEnabled(): Boolean = runBlocking {
        withTimeout(5_000) { settings.appLockEnabled.first { true } }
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
                        repeatRule = RepeatRule.MONTHLY,
                        installments = null,
                        amountMode = null,
                    ),
                ),
            )
            assertNull(repository.commit(pending.token).failure)
        }
    }

    private fun showRoot(runner: FakeRunner) {
        viewModel = HomeViewModel(repository)
        compose.setContent {
            DueDashRoot(
                viewModel = viewModel,
                settings = settings,
                promptBiometrics = runner,
                lockLifecycleOwner = lifecycleOwner,
            )
        }
        waitForState { !it.loading }
        waitFor { !compose.onAllNodesWithTag("lock-screen").fetchSemanticsNodes().isEmpty() || hasText("Rent") || hasText("Add") }
    }

    private fun openSettings() {
        compose.onNodeWithTag("open-settings").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Appearance").assertIsDisplayed()
    }

    @Test
    fun biometricAvailabilityComesFromTheSystemManager() {
        setSystemBiometricsAvailable(false)
        assertFalse(BiometricAuth.canAuthenticate(context))
        setSystemBiometricsAvailable(true)
        assertTrue(BiometricAuth.canAuthenticate(context))
        assertNull(context.findFragmentActivity())
        assertNotNull(defaultBiometricRunner(context))
    }

    @Test
    fun lockedAppHidesPaymentDataUntilBiometricsSucceed() {
        seedRent()
        runBlocking { settings.setAppLockEnabled(true) }
        val runner = FakeRunner()
        showRoot(runner)

        waitFor { hasTag("lock-screen") }
        waitFor { runner.pending.size == 1 }
        // No payment data, totals or navigation is composed behind the lock screen.
        assertFalse(hasText("Rent"))
        assertFalse(hasText("₱15,000.00"))
        assertFalse(hasTag("total-outstanding"))
        assertFalse(hasTag("open-settings"))

        runner.succeed()
        waitFor { hasText("Rent") && !hasTag("lock-screen") }
        compose.onNodeWithTag("total-outstanding").assertExists()

        // Going to the background relocks; returning to the foreground prompts again.
        lifecycleOwner.background()
        idleMain()
        waitFor { hasTag("lock-screen") && !hasText("Rent") }
        // A stopped host must not start a prompt: BiometricPrompt would silently drop it.
        assertEquals(0, runner.pending.size)
        lifecycleOwner.foreground()
        idleMain()
        waitFor { runner.pending.size == 1 }
        assertFalse(hasText("Rent"))
        runner.succeed()
        waitFor { hasText("Rent") && !hasTag("lock-screen") }
    }

    @Test
    fun cancellingOrFailingUnlockKeepsContentHidden() {
        seedRent()
        runBlocking { settings.setAppLockEnabled(true) }
        val runner = FakeRunner()
        showRoot(runner)
        waitFor { hasTag("lock-screen") && runner.pending.size == 1 }

        runner.cancel()
        idleMain()
        compose.waitForIdle()
        assertTrue(hasTag("lock-screen"))
        assertFalse(hasText("Rent"))
        assertFalse(hasTag("lock-error"))

        compose.onNodeWithTag("lock-unlock").performClick()
        idleMain()
        waitFor { runner.pending.size == 1 }
        runner.fail("Too many attempts")
        waitFor { hasTag("lock-error") && hasText("Too many attempts") }
        assertFalse(hasText("Rent"))
        assertTrue(hasTag("lock-settings"))

        compose.onNodeWithTag("lock-unlock").performClick()
        idleMain()
        waitFor { runner.pending.size == 1 }
        runner.succeed()
        waitFor { hasText("Rent") && !hasTag("lock-screen") }
    }

    @Test
    fun unavailableBiometricsShowsGuidanceAndBlocksEnabling() {
        seedRent()
        val runner = FakeRunner().apply { available = false }
        showRoot(runner)
        openSettings()

        compose.onNodeWithTag("settings-app-lock").performScrollTo().assertIsOff().performClick()
        waitForState { it.dataNotice?.text == "Set up fingerprint or face unlock in system settings first." }
        waitFor { hasText("Set up fingerprint or face unlock in system settings first.") }
        assertFalse(lockEnabled())
        assertEquals(0, runner.calls)

        // With the lock already on but no enrolled biometrics, the lock screen explains
        // what to do and never exposes payment data.
        runBlocking { settings.setAppLockEnabled(true) }
        waitFor { hasTag("lock-screen") }
        assertTrue(hasText("Set up fingerprint or face unlock in system settings to open DueDash."))
        assertTrue(hasTag("lock-settings"))
        compose.onNodeWithTag("lock-unlock").performClick()
        idleMain()
        waitFor { hasTag("lock-error") && hasText("Set up fingerprint or face unlock in system settings.") }
        assertFalse(hasText("Rent"))
        assertEquals(0, runner.calls)
    }

    @Test
    fun enablingAppLockRequiresBiometricsAndDisablingDoesNot() {
        seedRent()
        val runner = FakeRunner()
        showRoot(runner)
        openSettings()

        compose.onNodeWithTag("settings-app-lock").performScrollTo().assertIsOff().performClick()
        idleMain()
        waitFor { runner.pending.size == 1 }
        // Nothing is persisted until the prompt succeeds.
        assertFalse(lockEnabled())
        compose.onNodeWithTag("settings-app-lock").assertIsOff()

        // Cancelling leaves the lock off.
        runner.cancel()
        idleMain()
        compose.waitForIdle()
        assertFalse(lockEnabled())

        compose.onNodeWithTag("settings-app-lock").performClick()
        idleMain()
        waitFor { runner.pending.size == 1 }
        runner.succeed()
        waitFor { lockEnabled() }
        waitFor { compose.onAllNodesWithTag("settings-app-lock").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("settings-app-lock").assertIsOn()
        // The user just authenticated, so enabling does not immediately re-lock.
        assertFalse(hasTag("lock-screen"))

        // Backgrounding now locks the app; unlocking returns to Settings.
        lifecycleOwner.background()
        idleMain()
        lifecycleOwner.foreground()
        idleMain()
        waitFor { hasTag("lock-screen") }
        waitFor { runner.pending.size == 1 }
        runner.succeed()
        waitFor { hasTag("settings-app-lock") && !hasTag("lock-screen") }

        // Turning the lock off from inside the unlocked app needs no prompt.
        val promptsBefore = runner.completed
        compose.onNodeWithTag("settings-app-lock").performScrollTo().performClick()
        waitFor { !lockEnabled() }
        idleMain()
        compose.waitForIdle()
        assertEquals(promptsBefore, runner.completed)
        assertEquals(0, runner.pending.size)
    }
}
