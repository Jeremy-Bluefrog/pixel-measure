package com.example

import android.Manifest
import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rTW-w411dp-h891dp")
class MainActivityColdLaunchTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    @Before
    fun clearPrefsBefore() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        app.getSharedPreferences("measure_app_prefs", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @After
    fun clearPrefsAfter() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        app.getSharedPreferences("measure_app_prefs", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        runCatching { Shadows.shadowOf(Looper.getMainLooper()).idle() }
    }

    private fun assertHasNonZeroBounds(tag: String) {
        val bounds = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
        org.junit.Assert.assertTrue(
            "Node '$tag' must have positive laid-out dimensions, got ${bounds.width} x ${bounds.height}",
            bounds.width.value > 1f && bounds.height.value > 1f
        )
    }

    @Test
    fun `MainActivity cold launches into WelcomeScreen and transitions cleanly to AR camera and Ruler`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        app.getSharedPreferences("measure_app_prefs", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()

        ActivityScenario.launch(MainActivity::class.java).use {
            composeRule.mainClock.autoAdvance = false
            composeRule.mainClock.advanceTimeBy(450)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            composeRule.onNodeWithTag("welcome_screen").assertIsDisplayed()
            assertHasNonZeroBounds("welcome_screen")
            composeRule.onNodeWithTag("welcome_hero_card").assertIsDisplayed()
            assertHasNonZeroBounds("welcome_hero_card")
            composeRule.onNodeWithTag("welcome_next_btn").assertIsDisplayed()
            assertHasNonZeroBounds("welcome_next_btn")
            composeRule.onNodeWithTag("welcome_skip_btn").assertIsDisplayed()
            assertHasNonZeroBounds("welcome_skip_btn")
            composeRule.onNodeWithTag("welcome_skip_btn").performClick()

            composeRule.mainClock.advanceTimeBy(600)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            // Should now display the camera permission prompt or AR screen cleanly without crashing
            composeRule.onNodeWithTag("segmented_button_ruler").assertIsDisplayed().performClick()
            composeRule.mainClock.advanceTimeBy(500)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            composeRule.onNodeWithTag("ruler_screen").assertIsDisplayed()
            assertHasNonZeroBounds("ruler_screen")
        }
    }

    @Test
    fun `MainActivity cold launches with CAMERA permission and WelcomeScreen dismissed cleanly`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        app.getSharedPreferences("measure_app_prefs", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("has_seen_welcome_screen", true)
            .commit()

        ActivityScenario.launch(MainActivity::class.java).use {
            composeRule.mainClock.autoAdvance = false
            composeRule.mainClock.advanceTimeBy(500)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            composeRule.onNodeWithTag("welcome_screen").assertDoesNotExist()
            composeRule.onNodeWithTag("ar_flat_layout").assertIsDisplayed()
            assertHasNonZeroBounds("ar_flat_layout")
            composeRule.onNodeWithTag("ar_live_viewport").assertIsDisplayed()
            assertHasNonZeroBounds("ar_live_viewport")
            composeRule.onNodeWithTag("top_settings_button").assertIsDisplayed()
            assertHasNonZeroBounds("top_settings_button")
            composeRule.onNodeWithTag("segmented_button_ruler").assertIsDisplayed()
            assertHasNonZeroBounds("segmented_button_ruler")
        }
    }

    @Test
    fun `AR viewport dismisses loading spinner and shows non-blocking fallback backdrop when camera yields zero frames`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        app.getSharedPreferences("measure_app_prefs", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("has_seen_welcome_screen", true)
            .commit()

        ActivityScenario.launch(MainActivity::class.java).use {
            composeRule.mainClock.autoAdvance = false
            composeRule.mainClock.advanceTimeBy(300)
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(2200))
            composeRule.mainClock.advanceTimeBy(500)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            composeRule.onNodeWithTag("ar_camera_loading_indicator").assertDoesNotExist()
            composeRule.onNodeWithTag("ar_camera_fallback_backdrop").assertIsDisplayed()
            assertHasNonZeroBounds("ar_camera_fallback_backdrop")
            composeRule.onNodeWithTag("ar_live_viewport").assertIsDisplayed()
            assertHasNonZeroBounds("ar_live_viewport")
            composeRule.onNodeWithTag("top_settings_button").assertIsDisplayed()
            assertHasNonZeroBounds("top_settings_button")
        }
    }

    @Test
    fun `SettingsActivity cold launches cleanly`() {
        ActivityScenario.launch(SettingsActivity::class.java).use {
            composeRule.mainClock.autoAdvance = false
            composeRule.mainClock.advanceTimeBy(450)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            composeRule.onNodeWithTag("settings_screen").assertIsDisplayed()
            composeRule.onNodeWithTag("settings_back_btn").assertIsDisplayed()
        }
    }

    @Test
    fun `cold start defers network client calls and pauses AR session non-blockingly`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        var invokedOnStartup = false
        val trapFactory = okhttp3.Call.Factory {
            invokedOnStartup = true
            throw AssertionError("Network callFactory must not execute during cold start")
        }
        val repo = com.example.logic.ai.AiModelRepository.create(app, callFactory = trapFactory)
        org.junit.Assert.assertFalse(invokedOnStartup)
        org.junit.Assert.assertNotNull(repo.state.value)

        val arEngine = com.example.logic.ar.ModernArEngine(app)
        arEngine.pauseAsync()
        org.junit.Assert.assertFalse(arEngine.isSessionResumed)
        org.junit.Assert.assertFalse(arEngine.isSessionResumedFlow.value)
        arEngine.destroy()
    }

    @Test
    fun `MainActivity and SettingsActivity keep default window colorMode on cold launch`() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                org.junit.Assert.assertNotEquals(
                    android.content.pm.ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT,
                    activity.window.colorMode
                )
            }
        }
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                org.junit.Assert.assertNotEquals(
                    android.content.pm.ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT,
                    activity.window.colorMode
                )
            }
        }
    }

    @Test
    fun `TranslationManager resolves lazy major and extended locales cleanly with fallback`() {
        val jaTitle = com.example.logic.TranslationManager.getString("nav_camera", "ja")
        val esTitle = com.example.logic.TranslationManager.getString("nav_camera", "es")
        val swTitle = com.example.logic.TranslationManager.getString("nav_camera", "sw")
        org.junit.Assert.assertEquals("AR 測定", jaTitle)
        org.junit.Assert.assertEquals("Medición AR", esTitle)
        org.junit.Assert.assertTrue(swTitle.isNotBlank() && swTitle != "nav_camera")

        val fallback = com.example.logic.TranslationManager.getString("nonexistent_key_xyz", "ja")
        org.junit.Assert.assertEquals("nonexistent_key_xyz", fallback)
    }

    @Test
    fun `launcher activity and mipmap launcher icons resolve cleanly`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val launcherDrawable = androidx.core.content.ContextCompat.getDrawable(app, R.mipmap.ic_launcher)
        val roundLauncherDrawable = androidx.core.content.ContextCompat.getDrawable(app, R.mipmap.ic_launcher_round)
        org.junit.Assert.assertNotNull("ic_launcher drawable must resolve", launcherDrawable)
        org.junit.Assert.assertNotNull("ic_launcher_round drawable must resolve", roundLauncherDrawable)

        val launchIntent = android.content.Intent(android.content.Intent.ACTION_MAIN).apply {
            addCategory(android.content.Intent.CATEGORY_LAUNCHER)
            setPackage(app.packageName)
        }
        val resolved = app.packageManager.queryIntentActivities(launchIntent, 0)
        org.junit.Assert.assertTrue(
            "MainActivity must resolve as LAUNCHER activity",
            resolved.any { it.activityInfo.name == MainActivity::class.java.name && it.activityInfo.exported }
        )
    }

    @Test
    @Config(sdk = [35], qualifiers = "zh-rTW-w411dp-h891dp-night")
    fun `MainActivity cold launches cleanly in dark theme`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        app.getSharedPreferences("measure_app_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("theme_mode", "DARK")
            .commit()

        ActivityScenario.launch(MainActivity::class.java).use {
            composeRule.mainClock.autoAdvance = false
            composeRule.mainClock.advanceTimeBy(450)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            composeRule.onNodeWithTag("welcome_screen").assertIsDisplayed()
        }
    }
}
