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
        device.executeShellCommand(
            "am broadcast -a com.duedash.app.action.BENCHMARK_SEED --ei count $count",
        )
        device.waitForIdle()
        device.executeShellCommand("am force-stop $targetPackage")
    }

    private fun waitForAppHome(device: UiDevice) {
        device.wait(Until.hasObject(By.text("DueDash")), 8_000)
        device.wait(Until.hasObject(By.text("Search")), 8_000)
        device.wait(Until.hasObject(By.text("Benchmark item 1")), 5_000)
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
        device.findObject(By.text("Search")).click()
        device.wait(Until.hasObject(By.text("Close")), 3_000)
        val field = device.wait(Until.findObject(By.clazz("android.widget.EditText")), 3_000)
        field?.text = "benchmark"
        device.wait(Until.hasObject(By.text("Best match")), 3_000)
        device.findObject(By.text("Close")).click()
        device.wait(Until.gone(By.text("Close")), 3_000)

        // Open row menu and slide into the Change type sub-panel, then back out.
        val more = device.wait(
            Until.findObject(By.desc("More actions for Benchmark item 1")),
            3_000,
        )
        more?.click()
        device.wait(Until.hasObject(By.text("Change type")), 3_000)
        device.findObject(By.text("Change type")).click()
        device.wait(Until.hasObject(By.text("Credit")), 3_000)
        device.findObject(By.desc("Back")).click()
        device.wait(Until.hasObject(By.text("Edit")), 3_000)
        device.pressBack()
        device.wait(Until.gone(By.text("Edit")), 3_000)

        // Shared-element expansion, tabs, and back collapse.
        device.findObject(By.text("Benchmark item 1")).click()
        device.wait(Until.hasObject(By.text("Details")), 3_000)
        device.findObject(By.text("History")).click()
        device.wait(Until.hasObject(By.text("Payment history")), 3_000)
        device.findObject(By.text("Overview")).click()
        device.pressBack()
        device.wait(Until.gone(By.text("Details")), 3_000)
    }
}
