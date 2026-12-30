package com.duedash.app

import android.Manifest
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import com.duedash.app.background.NotificationPermission
import com.duedash.app.data.ThemeMode
import com.duedash.app.ui.DueDashRoot
import com.duedash.app.ui.HomeViewModel
import com.duedash.app.ui.theme.isDarkTheme

class MainActivity : FragmentActivity() {
    private val viewModel: HomeViewModel by viewModels {
        val app = application as DueDashApp
        HomeViewModel.factory(app.container.repository)
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotificationPermissionOnce()
        enableEdgeToEdge()
        setContent {
            val app = application as DueDashApp
            val settings = app.container.settings
            val themeMode by settings.themeMode.collectAsStateWithLifecycle(initialValue = ThemeMode.DARK)
            val dark = isDarkTheme(themeMode)
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            DueDashRoot(viewModel = viewModel, settings = settings)
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refresh()
    }

    override fun onStop() {
        super.onStop()
        if (isChangingConfigurations) return
        // Launcher icon aliases can only be swapped safely once DueDash is no longer
        // foreground; doing it during a tap used to finish the task and kick the user out.
        val app = application as DueDashApp
        val systemDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        app.applicationScope.launch {
            AppIconManager.applyFromSettings(applicationContext, app.container.settings, systemDark)
        }
    }

    /** On Android 13+ asks once; the Settings screen can request or open system settings later. */
    private fun requestNotificationPermissionOnce() {
        if (Build.VERSION.SDK_INT < 33 || NotificationPermission.isGranted(this)) return
        val prefs = getSharedPreferences("duedash_device", Context.MODE_PRIVATE)
        if (prefs.getBoolean("notification_permission_asked", false)) return
        prefs.edit().putBoolean("notification_permission_asked", true).apply()
        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}
