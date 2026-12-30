package com.duedash.app

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import com.duedash.app.data.AppLogo
import com.duedash.app.data.SettingsRepository
import com.duedash.app.data.ThemeMode
import kotlinx.coroutines.flow.first

/**
 * Switches the launcher icon by enabling exactly one activity-alias for the selected
 * logo and theme variant. The target alias is enabled before the old one is disabled so
 * the app never disappears from the launcher mid-switch.
 */
object AppIconManager {
    // Activity names in the manifest use the code namespace even in debug builds whose
    // applicationId ends in ".debug".
    private const val COMPONENT_PACKAGE = "com.duedash.app"
    private const val PREFS_NAME = "duedash_launcher_icon"
    private const val KEY_ALIAS = "active_alias"

    fun aliasComponent(context: Context, logo: AppLogo, isDark: Boolean): ComponentName =
        ComponentName(
            context.packageName,
            "$COMPONENT_PACKAGE.${logo.launcherAliasName(isDark)}",
        )

    fun allAliasComponents(context: Context): List<ComponentName> =
        AppLogo.entries.flatMap { logo ->
            listOf(
                aliasComponent(context, logo, isDark = true),
                aliasComponent(context, logo, isDark = false),
            )
        }

    /**
     * Applies the stored logo after resolving the theme mode. Called when the app goes
     * to the background so switching aliases never finishes the foreground task.
     */
    suspend fun applyFromSettings(
        context: Context,
        settings: SettingsRepository,
        systemDark: Boolean,
    ) {
        val logo = settings.logo.first()
        val dark = when (settings.themeMode.first()) {
            ThemeMode.DARK -> true
            ThemeMode.LIGHT -> false
            ThemeMode.SYSTEM -> systemDark
        }
        apply(context, logo, dark)
    }

    fun apply(context: Context, logo: AppLogo, isDark: Boolean) {
        val appContext = context.applicationContext
        val target = aliasComponent(appContext, logo, isDark)
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val pm = appContext.packageManager
        val desiredName = target.className
        val alreadyApplied = prefs.getString(KEY_ALIAS, null) == desiredName &&
            pm.getComponentEnabledSetting(target) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        if (alreadyApplied) return

        if (pm.getComponentEnabledSetting(target) != PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
            pm.setComponentEnabledSetting(
                target,
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP,
            )
        }
        for (alias in allAliasComponents(appContext)) {
            if (alias == target) continue
            if (pm.getComponentEnabledSetting(alias) != PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
                pm.setComponentEnabledSetting(
                    alias,
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP,
                )
            }
        }
        prefs.edit().putString(KEY_ALIAS, desiredName).apply()
    }
}
