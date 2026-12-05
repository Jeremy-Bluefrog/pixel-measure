package com.example

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.screens.MainScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.viewmodel.MeasureViewModel

class MainActivity : ComponentActivity() {

    private var appliedEdgeToEdgeDark: Boolean? = null

    private fun applyEdgeToEdgeIfChanged(darkTheme: Boolean) {
        if (appliedEdgeToEdgeDark == darkTheme) return
        appliedEdgeToEdgeDark = darkTheme
        enableEdgeToEdge(
            statusBarStyle = if (darkTheme) {
                SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
            } else {
                SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
            },
            navigationBarStyle = if (darkTheme) {
                SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
            } else {
                SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
            }
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val sysNight = (resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        applyEdgeToEdgeIfChanged(sysNight)

        viewModel = ViewModelProvider(this)[MeasureViewModel::class.java]

        val initialDark = when (viewModel.themeMode.value) {
            "LIGHT" -> false
            "DARK" -> true
            else -> sysNight
        }
        applyEdgeToEdgeIfChanged(initialDark)

        setContent {
            val dynamicColor by viewModel.dynamicColorEnabled.collectAsStateWithLifecycle()
            val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
            val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
            val darkTheme = when (themeMode) {
                "LIGHT" -> false
                "DARK" -> true
                else -> systemDark
            }
            LaunchedEffect(darkTheme) {
                applyEdgeToEdgeIfChanged(darkTheme)
            }
            MyApplicationTheme(darkTheme = darkTheme, dynamicColor = dynamicColor) {
                MainScreen(viewModel = viewModel)
            }
        }

        // Apply post-Frame-#0 window hints, reportFullyDrawn, and ARCore availability warmup
        // after initial composition commits to prevent SurfaceSyncGroup(wmsSync-VRI) stalls on Pixel.
        window.decorView.post {
            if (!isFinishing && !isDestroyed) {
                runCatching { reportFullyDrawn() }
                applyWideColorGamutIfSupported()
                enforceHighDisplayRefreshRate(viewModel.effectiveTargetFps.value.toFloat())
                viewModel.warmUpArCoreAvailability()
            }
        }
    }

    private lateinit var viewModel: MeasureViewModel

    private fun applyWideColorGamutIfSupported() {
        val isWide = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                this.display?.isWideColorGamut == true
            } else {
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay?.isWideColorGamut == true
            }
        }.getOrDefault(false)
        if (isWide && window.colorMode != android.content.pm.ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT) {
            runCatching {
                window.colorMode = android.content.pm.ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT
            }
        }
    }

    /**
     * Aligns Pixel LTPO Smooth Display refresh rate seamlessly via preferredRefreshRate
     * instead of forcing preferredDisplayModeId transitions that stall SurfaceSyncGroup.
     */
    fun enforceHighDisplayRefreshRate(targetHz: Float = 120.0f) {
        try {
            val desired = targetHz.coerceIn(30.0f, 120.0f)
            val lp = window.attributes
            if (kotlin.math.abs(lp.preferredRefreshRate - desired) > 0.5f) {
                lp.preferredRefreshRate = desired
                window.attributes = lp
            }
        } catch (e: Throwable) {
            android.util.Log.w("MainActivity", "Unable to align display refresh rate: ${e.message}")
        }
    }

    override fun onResume() {
        super.onResume()
        if (::viewModel.isInitialized) {
            viewModel.onResume()
            window.decorView.post {
                if (!isFinishing && !isDestroyed) {
                    enforceHighDisplayRefreshRate(viewModel.effectiveTargetFps.value.toFloat())
                    viewModel.pixelPerformanceMonitor.applySustainedPerformanceMode(window, true)
                }
            }
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::viewModel.isInitialized) {
            viewModel.syncWithSystemLocale()
        }
    }

    override fun onPause() {
        super.onPause()
        if (::viewModel.isInitialized) {
            viewModel.pixelPerformanceMonitor.applySustainedPerformanceMode(window, false)
            viewModel.onPause()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
    }
}
