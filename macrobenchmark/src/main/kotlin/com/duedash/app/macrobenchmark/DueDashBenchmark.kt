package com.duedash.app.macrobenchmark

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Macrobenchmarks for DueDash on a physical device:
 * cold/warm startup and frame timing while scrolling and driving the new interactions.
 * The benchmark build type is minified/profileable and seeded with 30 items.
 */
@RunWith(AndroidJUnit4::class)
class DueDashBenchmark {
    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    private val targetPackage = "com.duedash.app"

    private fun device(): UiDevice =
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    private fun seed(count: Int = 30) {
        val device = device()
        device.executeShellCommand("am force-stop $targetPackage")
        // Fresh installs ask for notification permission at launch, which would cover the
        // home screen and steal input; grant it up front.
        device.executeShellCommand(
            "pm grant $targetPackage android.permission.POST_NOTIFICATIONS",
        )
        // Explicit component + FLAG_INCLUDE_STOPPED_PACKAGES: implicit manifest broadcasts
        // are not delivered to a force-stopped app.
        val output = device.executeShellCommand(
            "am broadcast -n $targetPackage/com.duedash.app.benchmark.BenchmarkSeedReceiver " +
                "-f 0x20 --ei count $count",
        )
        check(output.contains("Broadcast completed: result=-1")) {
            "Benchmark seed receiver did not run: $output"
        }
        device.waitForIdle()
        device.executeShellCommand("am force-stop $targetPackage")
    }

    private fun waitForAppHome(device: UiDevice) {
        check(device.wait(Until.hasObject(By.text("DueDash")), 8_000)) { "DueDash title missing" }
        check(device.wait(Until.hasObject(By.text("Search")), 8_000)) { "Search button missing" }
        check(device.wait(Until.hasObject(By.text("Benchmark item 1")), 8_000)) {
            "Seeded benchmark rows missing"
        }
    }

    @Before
    fun setUp() {
        seed(30)
    }

    @Test
    fun coldStartup() = benchmarkRule.measureRepeated(
        packageName = targetPackage,
        metrics = listOf(StartupTimingMetric()),
        compilationMode = CompilationMode.None(),
        iterations = 5,
        startupMode = StartupMode.COLD,
        setupBlock = {
            pressHome()
        },
    ) {
        startActivityAndWait()
        waitForAppHome(device())
    }

    @Test
    fun warmStartup() = benchmarkRule.measureRepeated(
        packageName = targetPackage,
        metrics = listOf(StartupTimingMetric()),
        compilationMode = CompilationMode.None(),
        iterations = 5,
        startupMode = StartupMode.WARM,
        setupBlock = {
            pressHome()
        },
    ) {
        startActivityAndWait()
        waitForAppHome(device())
    }

    @Test
    fun homeScrollFrameTiming() = benchmarkRule.measureRepeated(
        packageName = targetPackage,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.None(),
        iterations = 5,
        startupMode = StartupMode.WARM,
        setupBlock = {
            pressHome()
            startActivityAndWait()
            waitForAppHome(device())
        },
    ) {
        val device = device()
        val width = device.displayWidth
        val height = device.displayHeight
        val centerX = width / 2
        val lowerY = (height * 0.70f).toInt()
        val upperY = (height * 0.32f).toInt()
        repeat(3) {
            device.swipe(centerX, lowerY, centerX, upperY, 18)
        }
        repeat(3) {
            device.swipe(centerX, upperY, centerX, lowerY, 18)
        }
    }

    @Test
    fun paletteExpandAndMenuFrameTiming() = benchmarkRule.measureRepeated(
        packageName = targetPackage,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.None(),
        iterations = 5,
        startupMode = StartupMode.WARM,
        setupBlock = {
            pressHome()
            startActivityAndWait()
            waitForAppHome(device())
        },
    ) {
        val device = device()

        // Search palette morph + query ranking + close.
        check(device.wait(Until.findObject(By.text("Search")), 3_000)?.click() != null) {
            "Search button not clickable"
        }
        check(device.wait(Until.hasObject(By.text("Close")), 3_000)) { "Palette did not open" }
        val field = device.wait(Until.findObject(By.clazz("android.widget.EditText")), 3_000)
            ?: error("Palette field missing")
        field.text = "benchmark"
        check(device.wait(Until.hasObject(By.text("Best match")), 3_000)) { "No best match" }
        check(device.wait(Until.findObject(By.text("Close")), 3_000)?.click() != null) {
            "Palette close missing"
        }
        check(device.wait(Until.gone(By.text("Close")), 3_000)) { "Palette did not close" }

        // Open row menu and slide into the Change type sub-panel, then back out.
        val more = device.wait(
            Until.findObject(By.desc("More actions for Benchmark item 1")),
            3_000,
        ) ?: error("Row menu button missing")
        more.click()
        check(device.wait(Until.findObject(By.text("Change type")), 3_000)?.click() != null) {
            "Change type action missing"
        }
        check(device.wait(Until.hasObject(By.text("Credit")), 3_000)) { "Sub-panel did not slide in" }
        check(device.wait(Until.findObject(By.desc("Back")), 3_000)?.click() != null) {
            "Sub-panel back missing"
        }
        check(device.wait(Until.hasObject(By.text("Edit")), 3_000)) { "Menu did not return" }
        // Dismiss the anchored menu by tapping outside it. System Back can be consumed by
        // the IME left over from the palette field, leaving the popup open.
        device.click(device.displayWidth / 2, 300)
        check(device.wait(Until.gone(By.text("Change type")), 3_000)) { "Menu did not dismiss" }

        // Shared-element expansion, tabs, and back collapse.
        check(device.wait(Until.findObject(By.text("Benchmark item 1")), 3_000)?.click() != null) {
            "Benchmark row not clickable"
        }
        check(device.wait(Until.hasObject(By.text("Overview")), 3_000)) {
            "Expansion missing"
        }
        check(device.wait(Until.findObject(By.text("History")), 3_000)?.click() != null) {
            "History tab missing"
        }
        check(device.wait(Until.hasObject(By.text("Payment history")), 3_000)) {
            "Payment history missing"
        }
        check(device.wait(Until.findObject(By.text("Overview")), 3_000)?.click() != null) {
            "Overview tab missing"
        }
        device.pressBack()
        check(device.wait(Until.gone(By.text("Overview")), 3_000)) { "Expansion did not collapse" }
        check(device.wait(Until.hasObject(By.text("Benchmark item 1")), 3_000)) {
            "Home list did not return after collapse"
        }
    }
}
