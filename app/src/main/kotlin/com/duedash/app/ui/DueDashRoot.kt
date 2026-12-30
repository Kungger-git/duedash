package com.duedash.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.duedash.app.background.BiometricRunner
import com.duedash.app.background.NotificationActions
import com.duedash.app.background.NotificationPermission
import com.duedash.app.background.NotificationPublisher
import com.duedash.app.background.defaultBiometricRunner
import com.duedash.app.background.openBiometricSettings
import com.duedash.app.data.Documents
import com.duedash.app.data.SettingsRepository
import com.duedash.app.data.ThemeMode
import com.duedash.app.data.AppLogo
import com.duedash.app.ui.theme.DueDashTheme
import com.duedash.app.ui.theme.isDarkTheme
import kotlinx.coroutines.launch
import java.time.LocalDate

private enum class AppScreen {
    HOME,
    HISTORY,
    SETTINGS,
}

/**
 * App-level navigation, theming, SAF document pickers and the import/restore sheets.
 * Kept deliberately small: the home list is the only main destination, with
 * full-screen Payment history and Settings pushed on top.
 */
@Composable
fun DueDashRoot(
    viewModel: HomeViewModel,
    settings: SettingsRepository,
    onAddItem: (() -> Unit)? = null,
    onImportFromSheet: (() -> Unit)? = null,
    promptBiometrics: BiometricRunner? = null,
    lockLifecycleOwner: LifecycleOwner? = null,
) {
    val themeMode by settings.themeMode.collectAsStateWithLifecycle(initialValue = ThemeMode.DARK)
    val logo by settings.logo.collectAsStateWithLifecycle(initialValue = AppLogo.default)
    val storedLockEnabled by settings.appLockEnabled.collectAsStateWithLifecycle(initialValue = null)
    val dark = isDarkTheme(themeMode)
    var screenName by rememberSaveable { mutableStateOf(AppScreen.HOME.name) }
    val screen = AppScreen.valueOf(screenName)
    val scope = rememberCoroutineScope()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resolver = context.contentResolver
    val dataSnackbar = remember { SnackbarHostState() }

    // ---- App lock (optional, off by default) ------------------------------------------
    val lockActive = storedLockEnabled == true
    val lifecycleOwner = lockLifecycleOwner ?: LocalLifecycleOwner.current
    var unlocked by remember { mutableStateOf(false) }
    var lockError by remember { mutableStateOf<String?>(null) }
    var promptNonce by remember { mutableIntStateOf(0) }
    var promptInFlight by remember { mutableStateOf(false) }
    val runner = promptBiometrics ?: remember(context) { defaultBiometricRunner(context) }
    var biometricsAvailable by remember { mutableStateOf(runner.isAvailable(context)) }
    val currentLockActive by rememberUpdatedState(lockActive)
    val currentUnlocked by rememberUpdatedState(unlocked)

    fun refreshPrivacyNotifications() {
        // Reminder bodies contain amounts when the lock is off; scrub and re-post with
        // the new privacy setting, then refresh widgets/alarms.
        scope.launch {
            NotificationPublisher.cancelAllReminders(context)
            NotificationActions.deliverReminders(context)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    biometricsAvailable = runner.isAvailable(context)
                    // Prompt only once the host is resumed. BiometricPrompt silently
                    // ignores requests made while stopped/state-saved, which used to
                    // leave promptInFlight stuck and swallowed the Unlock tap later.
                    if (currentLockActive && !currentUnlocked) promptNonce += 1
                }
                Lifecycle.Event.ON_STOP -> {
                    if (currentLockActive) {
                        unlocked = false
                        lockError = null
                        promptInFlight = false
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun startUnlockPrompt() {
        if (promptInFlight) return
        if (!runner.isAvailable(context)) {
            biometricsAvailable = false
            lockError = "Set up fingerprint or face unlock in system settings."
            return
        }
        biometricsAvailable = true
        promptInFlight = true
        lockError = null
        runner.prompt(
            onSuccess = {
                promptInFlight = false
                lockError = null
                unlocked = true
            },
            onError = { message ->
                promptInFlight = false
                lockError = message
            },
            onCancel = { promptInFlight = false },
        )
    }

    LaunchedEffect(lockActive, unlocked, promptNonce) {
        if (lockActive && !unlocked &&
            lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        ) {
            startUnlockPrompt()
        }
    }

    fun setAppLock(enabled: Boolean) {
        if (!enabled) {
            scope.launch {
                settings.setAppLockEnabled(false)
                refreshPrivacyNotifications()
            }
            return
        }
        if (!runner.isAvailable(context)) {
            biometricsAvailable = false
            viewModel.notifyData("Set up fingerprint or face unlock in system settings first.")
            return
        }
        if (promptInFlight) return
        promptInFlight = true
        runner.prompt(
            onSuccess = {
                promptInFlight = false
                // The user just authenticated, so don't immediately lock the screen again.
                unlocked = true
                lockError = null
                scope.launch {
                    settings.setAppLockEnabled(true)
                    refreshPrivacyNotifications()
                }
            },
            onError = { message ->
                promptInFlight = false
                viewModel.notifyData(message)
            },
            onCancel = { promptInFlight = false },
        )
    }

    // ---- SAF pickers ------------------------------------------------------------------
    val importCsvLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                Documents.readText(resolver, uri)
                    .onSuccess { csv -> viewModel.previewImport(csv) }
                    .onFailure { viewModel.notifyData("Couldn't read that file. Try another one.") }
            }
        }
    }
    val exportCsvLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(Documents.CSV_MIME),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val csv = viewModel.exportCsvText() ?: return@launch
                Documents.writeText(resolver, uri, csv)
                    .onSuccess { viewModel.notifyData("CSV exported.") }
                    .onFailure { viewModel.notifyData("Couldn't save the CSV file.") }
            }
        }
    }
    val backupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(Documents.JSON_MIME),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val json = viewModel.exportBackupText() ?: return@launch
                Documents.writeText(resolver, uri, json)
                    .onSuccess { viewModel.notifyData("Backup saved.") }
                    .onFailure { viewModel.notifyData("Couldn't save the backup file.") }
            }
        }
    }
    val restoreLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                Documents.readText(resolver, uri)
                    .onSuccess { json -> viewModel.previewRestore(json) }
                    .onFailure { viewModel.notifyData("Couldn't read that file. Try another one.") }
            }
        }
    }

    // ---- Notification permission (Settings row) -------------------------------------
    var notificationRequested by rememberSaveable { mutableStateOf(false) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        notificationRequested = true
        if (!granted && Build.VERSION.SDK_INT >= 33) {
            NotificationPermission.openSystemSettings(context)
        }
    }
    val enableNotifications: () -> Unit = {
        val needsRuntime = Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        if (needsRuntime && !notificationRequested) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            NotificationPermission.openSystemSettings(context)
        }
    }

    val launchImport: () -> Unit = {
        importCsvLauncher.launch(Documents.CSV_MIME_TYPES)
    }
    val launchExportCsv: () -> Unit = {
        // The filename is only a suggestion; the date comes from the device picker moment.
        val date = LocalDate.now()
        exportCsvLauncher.launch(
            Documents.exportCsvName(date.year, date.monthValue, date.dayOfMonth),
        )
    }
    val launchBackup: () -> Unit = {
        val date = LocalDate.now()
        backupLauncher.launch(
            Documents.exportBackupName(date.year, date.monthValue, date.dayOfMonth),
        )
    }
    val launchRestore: () -> Unit = {
        restoreLauncher.launch(Documents.JSON_MIME_TYPES)
    }

    // App-level notices appear above Home, History, Settings and any open sheet.
    LaunchedEffect(state.dataNotice?.id) {
        val notice = state.dataNotice ?: return@LaunchedEffect
        dataSnackbar.showSnackbar(message = notice.text, duration = SnackbarDuration.Short)
        viewModel.clearDataNotice(notice.id)
    }

    DueDashTheme(mode = themeMode) {
        when {
            storedLockEnabled == null -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background),
                )
            }

            lockActive && !unlocked -> {
                AppLockScreen(
                    logo = logo,
                    error = lockError,
                    biometricsAvailable = biometricsAvailable,
                    onUnlock = {
                        if (runner.isAvailable(context)) {
                            startUnlockPrompt()
                        } else {
                            biometricsAvailable = false
                            lockError = "Set up fingerprint or face unlock in system settings."
                        }
                    },
                    onOpenSecuritySettings = { openBiometricSettings(context) },
                )
            }

            else -> Box(modifier = Modifier.fillMaxSize()) {
            when (screen) {
                AppScreen.HOME -> HomeScreen(
                    viewModel = viewModel,
                    isDark = dark,
                    logo = logo,
                    onToggleTheme = {
                        scope.launch {
                            settings.setThemeMode(if (dark) ThemeMode.LIGHT else ThemeMode.DARK)
                        }
                    },
                    onOpenHistory = {
                        viewModel.openHistory()
                        screenName = AppScreen.HISTORY.name
                    },
                    onOpenItemHistory = { itemId ->
                        viewModel.openHistory(itemId)
                        screenName = AppScreen.HISTORY.name
                    },
                    onOpenSettings = { screenName = AppScreen.SETTINGS.name },
                    onAddItem = onAddItem ?: { viewModel.openAddSheet() },
                    onImportFromSheet = onImportFromSheet ?: launchImport,
                    onExportCsv = launchExportCsv,
                )

                AppScreen.HISTORY -> {
                    val close = {
                        viewModel.closeHistory()
                        screenName = AppScreen.HOME.name
                    }
                    BackHandler(onBack = close)
                    HistoryScreen(
                        history = state.history,
                        recentlyDeleted = state.recentlyDeleted,
                        onBack = close,
                        onUndoPayment = viewModel::undoPayment,
                        onRestoreDeleted = viewModel::restoreDeleted,
                    )
                }

                AppScreen.SETTINGS -> {
                    BackHandler { screenName = AppScreen.HOME.name }
                    SettingsScreen(
                        themeMode = themeMode,
                        onThemeMode = { mode -> scope.launch { settings.setThemeMode(mode) } },
                        logo = logo,
                        onLogo = { selected -> scope.launch { settings.setLogo(selected) } },
                        onBack = { screenName = AppScreen.HOME.name },
                        onImportFromSheet = launchImport,
                        onExportCsv = launchExportCsv,
                        onBackup = launchBackup,
                        onRestoreBackup = launchRestore,
                        onEnableNotifications = enableNotifications,
                        appLockEnabled = lockActive,
                        onAppLockChange = ::setAppLock,
                    )
                }
            }

            SnackbarHost(
                hostState = dataSnackbar,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .safeDrawingPadding()
                    .padding(
                        start = 8.dp,
                        end = 8.dp,
                        bottom = if (screen == AppScreen.HOME) 80.dp else 12.dp,
                    ),
                snackbar = { data ->
                    Snackbar(
                        snackbarData = data,
                        shape = RoundedCornerShape(12.dp),
                        containerColor = MaterialTheme.colorScheme.inverseSurface,
                        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                        actionColor = MaterialTheme.colorScheme.inversePrimary,
                        dismissActionContentColor = MaterialTheme.colorScheme.inverseOnSurface,
                    )
                },
            )

            if (state.importCsv != null) {
                ImportPreviewSheet(
                    loading = state.importLoading,
                    preview = state.importPreview,
                    errorText = state.importError,
                    onCommit = viewModel::commitImport,
                    onCancel = viewModel::cancelImport,
                    onDismissRequest = viewModel::cancelImport,
                )
            }

            val restoreJson = state.restoreJson
            val restoreSummary = state.restoreSummary
            if (restoreJson != null && restoreSummary != null) {
                RestoreConfirmSheet(
                    summary = restoreSummary,
                    errorText = state.restoreError,
                    onConfirm = viewModel::confirmRestore,
                    onCancel = viewModel::cancelRestore,
                    onDismissRequest = viewModel::cancelRestore,
                )
            }
        }
        }
        }
    }
