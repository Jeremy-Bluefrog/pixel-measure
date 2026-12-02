package com.example

import android.Manifest
import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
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
            composeRule.onNodeWithTag("welcome_skip_btn").assertIsDisplayed().performClick()

            composeRule.mainClock.advanceTimeBy(600)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            // Should now display the camera permission prompt or AR screen cleanly without crashing
            composeRule.onNodeWithTag("segmented_button_ruler").assertIsDisplayed().performClick()
            composeRule.mainClock.advanceTimeBy(500)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            composeRule.onNodeWithTag("ruler_screen").assertIsDisplayed()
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
            composeRule.onNodeWithTag("top_settings_button").assertIsDisplayed()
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
}
