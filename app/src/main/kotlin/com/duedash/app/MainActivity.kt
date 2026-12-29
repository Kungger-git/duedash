package com.duedash.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.duedash.app.data.ThemeMode
import com.duedash.app.ui.DueDashRoot
import com.duedash.app.ui.HomeViewModel
import com.duedash.app.ui.theme.isDarkTheme

class MainActivity : ComponentActivity() {
    private val viewModel: HomeViewModel by viewModels {
        val app = application as DueDashApp
        HomeViewModel.factory(app.container.repository)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
}
