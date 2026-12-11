package com.example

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

    private var hasCommittedFirstFrame = false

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
        val savedThemeMode = getSharedPreferences("measure_app_prefs", MODE_PRIVATE)
            .getString("theme_mode", "SYSTEM")
        val initialDark = when (savedThemeMode) {
            "LIGHT" -> false
            "DARK" -> true
            else -> sysNight
        }
        applyEdgeToEdgeIfChanged(initialDark)

        window.setBackgroundDrawable(
            android.graphics.drawable.ColorDrawable(
                if (initialDark) android.graphics.Color.parseColor("#FF090D16")
                else android.graphics.Color.parseColor("#FFF8FAFC")
            )
        )

        val vmFactory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                if (modelClass.isAssignableFrom(MeasureViewModel::class.java)) {
                    return MeasureViewModel(application) as T
                }
                throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
            }
        }
        viewModel = ViewModelProvider(this, vmFactory)[MeasureViewModel::class.java]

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
            androidx.compose.runtime.DisposableEffect(window) {
                val decor = window.decorView
                var triggered = false
                val drawListener = object : android.view.ViewTreeObserver.OnDrawListener {
                    override fun onDraw() {
                        if (triggered) return
                        triggered = true
                        val self = this
                        decor.post {
                            val vto = decor.viewTreeObserver
                            if (vto.isAlive) {
                                vto.removeOnDrawListener(self)
                            }
                            if (!isFinishing && !isDestroyed && !hasCommittedFirstFrame) {
                                hasCommittedFirstFrame = true
                                viewModel.warmUpArCoreAvailability()
                                viewModel.pixelPerformanceMonitor.applySustainedPerformanceModeAsync(window, true)
                            }
                        }
                    }
                }
                decor.viewTreeObserver.addOnDrawListener(drawListener)
                onDispose {
                    val vto = decor.viewTreeObserver
                    if (vto.isAlive) {
                        vto.removeOnDrawListener(drawListener)
                    }
                }
            }
            androidx.activity.compose.ReportDrawn()
            MyApplicationTheme(darkTheme = darkTheme, dynamicColor = dynamicColor) {
                MainScreen(viewModel = viewModel)
            }
        }
    }

    private lateinit var viewModel: MeasureViewModel

    /**
     * Aligns Pixel LTPO Smooth Display refresh rate seamlessly via preferredRefreshRate
     * once AR measurement is active without interfering with initial SurfaceSyncGroup #0.
     */
    fun enforceHighDisplayRefreshRate(targetHz: Float = 120.0f) {
        if (!hasCommittedFirstFrame) return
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
            if (hasCommittedFirstFrame) {
                window.decorView.post {
                    if (!isFinishing && !isDestroyed) {
                        viewModel.pixelPerformanceMonitor.applySustainedPerformanceModeAsync(window, true)
                    }
                }
            }
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::viewModel.isInitialized) {
            viewModel.syncWithSystemLocaleAsync()
        }
    }

    override fun onPause() {
        super.onPause()
        if (::viewModel.isInitialized) {
            viewModel.pixelPerformanceMonitor.applySustainedPerformanceModeAsync(window, false)
            viewModel.onPause()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
    }
}
