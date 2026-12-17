package com.nahinzaman.pulsebattery

import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.Display
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.nahinzaman.pulsebattery.data.ThemeMode
import com.nahinzaman.pulsebattery.ui.DashboardScreen
import com.nahinzaman.pulsebattery.ui.PulseBatteryTheme
import com.nahinzaman.pulsebattery.ui.PulseViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: PulseViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        enableHighRefreshRate120Hz()

        setContent {
            val themeMode by viewModel.themeMode.collectAsState()
            val colorPalette by viewModel.colorPalette.collectAsState()
            val systemDark = isSystemInDarkTheme()
            val isDark = when (themeMode) {
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
                ThemeMode.SYSTEM -> systemDark
            }

            LaunchedEffect(isDark) {
                enableEdgeToEdge(
                    statusBarStyle = if (isDark) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    },
                    navigationBarStyle = if (isDark) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    }
                )
            }

            PulseBatteryTheme(themeMode = themeMode, colorPalette = colorPalette) {
                DashboardScreen(viewModel = viewModel)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        enableHighRefreshRate120Hz()
        viewModel.onAppReturnedToForeground()
        viewModel.startForegroundPolling()
    }

    override fun onPause() {
        viewModel.stopForegroundPolling()
        super.onPause()
    }

    private fun enableHighRefreshRate120Hz() {
        runCatching {
            val activeDisplay: Display? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display
            } else {
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay
            }
            if (activeDisplay != null) {
                val currentMode = activeDisplay.mode
                val bestMode = activeDisplay.supportedModes
                    .filter {
                        it.physicalWidth == currentMode.physicalWidth &&
                            it.physicalHeight == currentMode.physicalHeight
                    }
                    .maxByOrNull { it.refreshRate }
                if (bestMode != null) {
                    val lp = window.attributes
                    if (lp.preferredDisplayModeId != bestMode.modeId ||
                        lp.preferredRefreshRate != bestMode.refreshRate
                    ) {
                        lp.preferredDisplayModeId = bestMode.modeId
                        lp.preferredRefreshRate = bestMode.refreshRate
                        window.attributes = lp
                    }
                }
            }

            // Disable Android 15 ARR 60Hz power-savings throttle and request 120Hz frame category
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                runCatching { window.frameRateBoostOnTouchEnabled = true }
                runCatching { window.isFrameRatePowerSavingsBalanced = false }
                runCatching {
                    window.decorView.requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
                }
            }
        }
    }
}
