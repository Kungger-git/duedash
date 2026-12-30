package com.duedash.app.data

import androidx.annotation.DrawableRes
import com.duedash.app.R

/** One of the five DueDash logo concepts, each with a dark and light mode artwork. */
enum class AppLogo(
    val title: String,
    private val aliasBase: String,
) {
    DUE_DIAL("DueDial", "DueDial"),
    DATE_MARK("DateMark", "DateMark"),
    DASH_D("DashD", "DashD"),
    PESO_COIN("PesoCoin", "PesoCoin"),
    CHECK_DASH("CheckDash", "CheckDash");

    @DrawableRes
    fun drawableRes(isDark: Boolean): Int = when (this) {
        DUE_DIAL -> if (isDark) R.drawable.logo_duedial_dark else R.drawable.logo_duedial_light
        DATE_MARK -> if (isDark) R.drawable.logo_datemark_dark else R.drawable.logo_datemark_light
        DASH_D -> if (isDark) R.drawable.logo_dashd_dark else R.drawable.logo_dashd_light
        PESO_COIN -> if (isDark) R.drawable.logo_pesocoin_dark else R.drawable.logo_pesocoin_light
        CHECK_DASH -> if (isDark) R.drawable.logo_checkdash_dark else R.drawable.logo_checkdash_light
    }

    /** Simple class name of the launcher activity-alias for this logo and theme variant. */
    fun launcherAliasName(isDark: Boolean): String =
        "Launcher$aliasBase${if (isDark) "Dark" else "Light"}"

    companion object {
        val default: AppLogo = DASH_D

        fun fromStored(value: String?): AppLogo =
            entries.firstOrNull { it.name == value } ?: default
    }
}
