package com.duedash.app.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

/** Appearance choice. Dark is the default; System only applies when picked in Settings. */
enum class ThemeMode {
    DARK,
    LIGHT,
    SYSTEM,
}

private val Context.settingsDataStore by preferencesDataStore(name = "settings")

/**
 * Device-local preferences that never enter the Rust backup: theme and the optional
 * biometric app lock. Kept in DataStore, separate from the SQLite business database.
 */
class SettingsRepository(context: Context) {
    private val store = context.applicationContext.settingsDataStore

    val themeMode: Flow<ThemeMode> = store.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .map { prefs ->
            prefs[THEME_KEY]?.let { stored ->
                ThemeMode.entries.firstOrNull { it.name == stored }
            } ?: ThemeMode.DARK
        }

    suspend fun setThemeMode(mode: ThemeMode) {
        store.edit { prefs -> prefs[THEME_KEY] = mode.name }
    }

    /** Selected app logo; the dark/light artwork is resolved from the active theme. */
    val logo: Flow<AppLogo> = store.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .map { prefs -> AppLogo.fromStored(prefs[LOGO_KEY]) }

    suspend fun setLogo(logo: AppLogo) {
        store.edit { prefs -> prefs[LOGO_KEY] = logo.name }
    }

    /**
     * Optional app lock (off by default). When enabled, widget and notification text
     * hide peso amounts until the user unlocks the app.
     */
    val appLockEnabled: Flow<Boolean> = store.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .map { prefs -> prefs[APP_LOCK_KEY] ?: false }

    suspend fun setAppLockEnabled(enabled: Boolean) {
        store.edit { prefs -> prefs[APP_LOCK_KEY] = enabled }
    }

    private companion object {
        val THEME_KEY = stringPreferencesKey("theme_mode")
        val LOGO_KEY = stringPreferencesKey("app_logo")
        val APP_LOCK_KEY = booleanPreferencesKey("app_lock_enabled")
    }
}
