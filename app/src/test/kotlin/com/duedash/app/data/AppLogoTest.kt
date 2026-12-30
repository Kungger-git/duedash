package com.duedash.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class AppLogoTest {
    @Test
    fun defaultsToDashDAndFallsBackForUnknownStoredValues() {
        assertEquals(AppLogo.DASH_D, AppLogo.default)
        assertEquals(AppLogo.DASH_D, AppLogo.fromStored(null))
        assertEquals(AppLogo.DASH_D, AppLogo.fromStored("UNKNOWN"))
        assertEquals(AppLogo.PESO_COIN, AppLogo.fromStored(AppLogo.PESO_COIN.name))
    }

    @Test
    fun eachLogoHasDistinctDarkLightArtworkAndLauncherAliases() {
        val drawables = AppLogo.entries.flatMap { listOf(it.drawableRes(true), it.drawableRes(false)) }
        assertEquals(AppLogo.entries.size * 2, drawables.toSet().size)

        val aliases = AppLogo.entries.flatMap {
            listOf(it.launcherAliasName(true), it.launcherAliasName(false))
        }
        assertEquals(AppLogo.entries.size * 2, aliases.toSet().size)
        assertNotEquals(
            AppLogo.DASH_D.launcherAliasName(true),
            AppLogo.DASH_D.launcherAliasName(false),
        )
        assertEquals("LauncherDashDDark", AppLogo.DASH_D.launcherAliasName(true))
        assertEquals("LauncherDashDLight", AppLogo.DASH_D.launcherAliasName(false))
    }
}
