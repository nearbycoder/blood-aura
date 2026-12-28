package com.bloodaura.app.xr

import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class BloodAuraXrShellTest {
    // App unit tests use the app's manifest. Register the Compose host only in Robolectric.
    init {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
    }

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private fun showsTheApp(vararg features: String) {
        val packages = shadowOf(rule.activity.packageManager)
        for (feature in features) packages.setSystemFeature(feature, true)
        rule.setContent { BloodAuraXrShell { BasicText("The app") } }
        rule.onNodeWithText("The app").assertIsDisplayed()
    }

    @Test
    fun aPhoneShowsTheApp() = showsTheApp()

    /** Also catches a Compose XR that doesn't fit the XR runtime, which crashes only on such a device. */
    @Test
    fun anXrDeviceWhoseSessionDoesNotStartShowsTheApp() =
        showsTheApp("android.software.xr.api.spatial", "android.software.xr.api.openxr")

    @Test
    fun aDeviceWithOnlyOpenXrShowsTheApp() = showsTheApp("android.software.xr.api.openxr")
}
