package com.bloodaura.workspace.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import com.bloodaura.ui.AuraTheme
import org.junit.Test

/** Launcher behaviour with a library large enough to need scrolling. */
class AppLauncherRegressionTest : UiHarness() {
    private val manyApps = List(80) { index ->
        val number = (index + 1).toString().padStart(2, '0')
        InstalledAppInfo("com.example.app$number", "App $number")
    }

    private fun showLauncher(apps: List<InstalledAppInfo>) {
        rule.setContent {
            AuraTheme { AppLauncher(apps, onDismiss = {}, onCommand = {}) }
        }
    }

    @Test fun searchingAfterScrollingStartsAtTheTopMatches() {
        showLauncher(manyApps)
        rule.onNodeWithTag("launcher-grid").performScrollToIndex(50)
        rule.waitForIdle()
        rule.onNodeWithText("App 51").assertIsDisplayed()
        rule.onNodeWithText("App 01").assertDoesNotExist()

        rule.onNodeWithContentDescription("Search apps and sites").performTextInput("app")
        rule.waitForIdle()
        rule.onNodeWithText("App 01").assertIsDisplayed()
    }
}
