package com.duedash.app

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.duedash.app.data.AppLogo
import com.duedash.app.data.SettingsRepository
import com.duedash.app.data.ThemeMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppIconManagerTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    private fun isEnabled(alias: ComponentName): Boolean =
        context.packageManager.getComponentEnabledSetting(alias) ==
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    private fun enabledAliases(): List<ComponentName> =
        AppIconManager.allAliasComponents(context).filter(::isEnabled)

    @Test
    fun manifestDefaultsToDashDDarkLauncherAlias() {
        val pm = context.packageManager
        val dark = AppIconManager.aliasComponent(context, AppLogo.DASH_D, isDark = true)
        val light = AppIconManager.aliasComponent(context, AppLogo.DASH_D, isDark = false)
        assertTrue(pm.getActivityInfo(dark, 0).enabled)
        try {
            pm.getActivityInfo(light, 0)
            throw AssertionError("Light alias should be disabled by default")
        } catch (_: PackageManager.NameNotFoundException) {
            // Disabled alias is not returned by getActivityInfo.
        }
    }

    @Test
    fun applyEnablesExactlyTheSelectedLogoAndThemeVariantAlias() {
        for (logo in AppLogo.entries) {
            for (isDark in listOf(true, false)) {
                AppIconManager.apply(context, logo, isDark)
                val expected = AppIconManager.aliasComponent(context, logo, isDark)
                assertEquals(listOf(expected), enabledAliases())

                // Re-applying is a no-op and keeps the same single alias enabled.
                AppIconManager.apply(context, logo, isDark)
                assertEquals(listOf(expected), enabledAliases())
            }
        }
    }

    @Test
    fun applyFromSettingsResolvesThemeModeAndSystemDarkness() = runBlocking {
        val settings = SettingsRepository(context)
        settings.setLogo(AppLogo.PESO_COIN)

        settings.setThemeMode(ThemeMode.LIGHT)
        AppIconManager.applyFromSettings(context, settings, systemDark = true)
        assertEquals(
            listOf(AppIconManager.aliasComponent(context, AppLogo.PESO_COIN, isDark = false)),
            enabledAliases(),
        )

        settings.setThemeMode(ThemeMode.DARK)
        AppIconManager.applyFromSettings(context, settings, systemDark = false)
        assertEquals(
            listOf(AppIconManager.aliasComponent(context, AppLogo.PESO_COIN, isDark = true)),
            enabledAliases(),
        )

        settings.setThemeMode(ThemeMode.SYSTEM)
        AppIconManager.applyFromSettings(context, settings, systemDark = true)
        assertEquals(
            listOf(AppIconManager.aliasComponent(context, AppLogo.PESO_COIN, isDark = true)),
            enabledAliases(),
        )
        AppIconManager.applyFromSettings(context, settings, systemDark = false)
        assertEquals(
            listOf(AppIconManager.aliasComponent(context, AppLogo.PESO_COIN, isDark = false)),
            enabledAliases(),
        )
    }

    @Test
    fun logoPreferenceDefaultsToDashDAndPersistsSelection() = runBlocking {
        val settings = SettingsRepository(context)
        settings.setLogo(AppLogo.default)
        assertEquals(AppLogo.DASH_D, settings.logo.first())
        for (logo in AppLogo.entries) {
            settings.setLogo(logo)
            assertEquals(logo, settings.logo.first())
        }
    }
}
