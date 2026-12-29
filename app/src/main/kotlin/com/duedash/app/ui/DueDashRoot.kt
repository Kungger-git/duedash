package com.duedash.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.duedash.app.data.SettingsRepository
import com.duedash.app.data.ThemeMode
import com.duedash.app.ui.theme.DueDashTheme
import com.duedash.app.ui.theme.isDarkTheme
import kotlinx.coroutines.launch

private enum class AppScreen {
    HOME,
    HISTORY,
    SETTINGS,
}

/**
 * App-level navigation and theming. Kept deliberately small: the home list is the only
 * main destination, with full-screen Payment history and Settings pushed on top.
 */
@Composable
fun DueDashRoot(
    viewModel: HomeViewModel,
    settings: SettingsRepository,
    onAddItem: (() -> Unit)? = null,
    onImportFromSheet: (() -> Unit)? = null,
) {
    val themeMode by settings.themeMode.collectAsStateWithLifecycle(initialValue = ThemeMode.DARK)
    val dark = isDarkTheme(themeMode)
    var screenName by rememberSaveable { mutableStateOf(AppScreen.HOME.name) }
    val screen = AppScreen.valueOf(screenName)
    val scope = rememberCoroutineScope()
    val state by viewModel.state.collectAsStateWithLifecycle()

    DueDashTheme(mode = themeMode) {
        when (screen) {
            AppScreen.HOME -> HomeScreen(
                viewModel = viewModel,
                isDark = dark,
                onToggleTheme = {
                    scope.launch {
                        settings.setThemeMode(if (dark) ThemeMode.LIGHT else ThemeMode.DARK)
                    }
                },
                onOpenHistory = {
                    viewModel.openHistory()
                    screenName = AppScreen.HISTORY.name
                },
                onOpenSettings = { screenName = AppScreen.SETTINGS.name },
                onAddItem = onAddItem ?: { viewModel.openAddSheet() },
                onImportFromSheet = onImportFromSheet ?: {
                    viewModel.showMessage("Import from sheet is coming in the next step.")
                },
            )

            AppScreen.HISTORY -> {
                val close = {
                    viewModel.closeHistory()
                    screenName = AppScreen.HOME.name
                }
                BackHandler(onBack = close)
                HistoryScreen(
                    history = state.history,
                    onBack = close,
                    onUndoPayment = viewModel::undoPayment,
                )
            }

            AppScreen.SETTINGS -> {
                BackHandler { screenName = AppScreen.HOME.name }
                SettingsScreen(
                    themeMode = themeMode,
                    onThemeMode = { mode -> scope.launch { settings.setThemeMode(mode) } },
                    onBack = { screenName = AppScreen.HOME.name },
                )
            }
        }
    }
}
