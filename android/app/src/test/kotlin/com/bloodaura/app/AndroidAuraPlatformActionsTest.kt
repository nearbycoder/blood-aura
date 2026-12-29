package com.bloodaura.app

import android.app.Application
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.AuraXrSceneState
import com.bloodaura.core.protocol.SpatialWindow
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.xr.BloodXrHost
import com.bloodaura.workspace.ui.InstalledAppInfo
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@Suppress("DEPRECATION") // Robolectric launch fixtures.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AndroidAuraPlatformActionsTest {
    private val app = RuntimeEnvironment.getApplication()
    private val pm = shadowOf(app.packageManager)
    private val launcherQuery = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)

    private fun packageLaunchQuery(pkg: String): Intent =
        Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setPackage(pkg)

    private fun resolveInfo(pkg: String, label: String): ResolveInfo =
        ResolveInfo().apply {
            nonLocalizedLabel = label
            activityInfo = ActivityInfo().apply {
                name = "$pkg.Main"
                packageName = pkg
                applicationInfo = ApplicationInfo().apply { packageName = pkg }
            }
        }

    private fun install(pkg: String, label: String) {
        pm.addResolveInfoForIntent(launcherQuery, resolveInfo(pkg, label))
        pm.addResolveInfoForIntent(packageLaunchQuery(pkg), resolveInfo(pkg, label))
    }

    private fun uninstall(pkg: String) {
        pm.removeResolveInfosForIntent(launcherQuery, pkg)
        pm.removeResolveInfosForIntent(packageLaunchQuery(pkg), pkg)
    }

    private fun seedCatalog(catalog: InstalledAppCatalog, apps: List<InstalledAppInfo>) {
        val field = InstalledAppCatalog::class.java.getDeclaredField("latest")
        field.isAccessible = true
        field.set(catalog, apps)
    }

    private fun window(id: String) = SpatialWindow(
        id = id,
        title = id,
        kind = WindowKind.ANDROID_APP,
        target = "sample.$id",
    )

    @Test
    fun explicitPackageAndWebTargetsLaunchWithOwnTaskFlags() {
        install("sample.maps", "Maps")
        val actions = AndroidAuraPlatformActions(app)

        assertTrue(actions.launchAndroidApp("sample.maps", "Maps", "window-1"))
        val appIntent = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_MAIN, appIntent.action)
        assertEquals("sample.maps", appIntent.component?.packageName)
        assertTrue(appIntent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(appIntent.flags and Intent.FLAG_ACTIVITY_MULTIPLE_TASK != 0)
        assertTrue(appIntent.flags and Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED != 0)

        assertTrue(actions.launchAndroidApp("www.example.com", "Example", "window-2"))
        val webIntent = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, webIntent.action)
        assertEquals("https://www.example.com", webIntent.dataString)
        assertTrue(webIntent.categories?.contains(Intent.CATEGORY_BROWSABLE) == true)
        assertTrue(webIntent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)

        assertFalse(actions.launchAndroidApp("sample.missing.app", "Missing", "window-3"))
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun packageManagerFailureReturnsFalseInsteadOfThrowing() {
        val broken = object : ContextWrapper(app) {
            override fun getPackageManager(): PackageManager =
                throw IllegalStateException("package manager unavailable")
        }
        val actions = AndroidAuraPlatformActions(broken)

        assertFalse(actions.launchAndroidApp("sample.maps", "Maps", "window-1"))
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun staleCatalogPackageFallsBackToCurrentAppWithSameLabel() {
        install("sample.old", "Maps")
        val actions = AndroidAuraPlatformActions(app)
        seedCatalog(actions.launcher, listOf(InstalledAppInfo("sample.old", "Maps")))
        uninstall("sample.old")
        install("sample.new", "Maps")

        assertTrue(actions.launchAndroidApp("Maps", "Maps", "window-1"))
        val launched = shadowOf(app).nextStartedActivity
        assertEquals("sample.new", launched.component?.packageName)
    }

    @Test
    fun cachedLabelPackageIsInvalidatedWhenItsAppIsRemoved() {
        install("sample.old", "Maps")
        val actions = AndroidAuraPlatformActions(app)
        assertTrue(actions.launchAndroidApp("Maps", "Maps", "window-1"))
        assertEquals("sample.old", shadowOf(app).nextStartedActivity.component?.packageName)
        uninstall("sample.old")
        install("sample.new", "Maps")

        assertTrue(actions.launchAndroidApp("Maps", "Maps", "window-2"))
        assertEquals("sample.new", shadowOf(app).nextStartedActivity.component?.packageName)
    }

    @Test
    fun stateReplacementUpdatesWindowsEvenIfHostRejectsKeepOnly() {
        val actions = AndroidAuraPlatformActions(app)
        val host = RecordingHost()
        actions.attachHost(host)
        actions.updateWindow(window("stale"))
        host.failKeepOnly = true
        val kept = window("kept")

        actions.onStateReplaced(AuraWorkspaceState(windows = listOf(kept)))

        assertEquals(setOf("kept"), host.keepOnlyIds)
        assertEquals(setOf("kept"), actions.windowSnapshots.keys)
        assertSame(kept, actions.windowSnapshots["kept"])
    }

    private class RecordingHost : BloodXrHost {
        override val mountedWorldId = MutableStateFlow<String?>(null)
        var keepOnlyIds: Set<String>? = null
        var failKeepOnly = false

        override fun launchWorld(worldId: String, immersive: Boolean, windowId: String) = Unit

        override fun closeWorld(worldId: String, windowId: String?) = Unit

        override fun mutateScene(scene: AuraXrSceneState) = Unit

        override fun recenter(includePinned: Boolean) = Unit

        override fun keepOnly(windowIds: Set<String>) {
            keepOnlyIds = windowIds
            if (failKeepOnly) throw IllegalStateException("host unavailable")
        }

        override fun release() = Unit
    }
}
