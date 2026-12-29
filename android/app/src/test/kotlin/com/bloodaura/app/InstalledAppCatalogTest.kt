package com.bloodaura.app

import android.app.Application
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.graphics.asAndroidBitmap
import com.bloodaura.workspace.ui.InstalledAppInfo
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@Suppress("DEPRECATION") // Robolectric intent fixtures and receiver inspection.
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class InstalledAppCatalogTest {
    private val app = RuntimeEnvironment.getApplication()
    private val pm = shadowOf(app.packageManager)
    private val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)

    private fun install(pkg: String, label: String) {
        pm.addResolveInfoForIntent(query, ResolveInfo().apply {
            nonLocalizedLabel = label
            activityInfo = ActivityInfo().apply {
                name = "$pkg.Main"
                packageName = pkg
                applicationInfo = ApplicationInfo().apply { packageName = pkg }
            }
        })
    }

    @Test
    fun allAppsAreReachableAndVoicePrefersTheExactLabel() = runTest {
        install(app.packageName, "Aura")
        install("sample.city", "City Maps")
        install("sample.maps", "Maps")
        install("sample.maps", "Second launcher")
        repeat(75) { install("sample.app$it", "App $it") }
        val catalog = InstalledAppCatalog(app, StandardTestDispatcher(testScheduler))
        val apps = catalog.snapshots.first().apps
        assertEquals(77, apps.size)
        assertEquals(1, apps.count { it.packageName == "sample.maps" })
        assertFalse(apps.any { it.packageName == app.packageName })
        assertEquals(apps.sortedBy { it.label.lowercase() }, apps)
        assertEquals("sample.maps", catalog.packageForLabel("MAPS"))
        assertEquals("sample.city", catalog.packageForLabel("city"))
        assertNull(catalog.packageForLabel("not installed"))
        assertNull(catalog.packageForLabel(""))
    }

    @Test
    fun drawerTracksPackageChangesAndUnregistersWhileStopped() = runTest {
        val catalog = InstalledAppCatalog(app, StandardTestDispatcher(testScheduler))
        val states = mutableListOf<LauncherSnapshot>()
        val pkg = "sample.canary"
        fun change(action: String) = Intent(action, Uri.parse("package:$pkg"))
        val added = change(Intent.ACTION_PACKAGE_ADDED)
        val before = shadowOf(app).getReceiversForIntent(added).size
        val job = backgroundScope.launch { catalog.snapshots.toList(states) }
        runCurrent()
        assertEquals(before + 1, shadowOf(app).getReceiversForIntent(added).size)
        assertTrue(states.single().apps.isEmpty())
        install(pkg, "Canary")
        pm.setApplicationIcon(pkg, ColorDrawable(0xff000000.toInt()))
        app.sendBroadcast(added)
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        val installed = states.last()
        assertEquals(pkg, installed.apps.single().packageName)
        val icon = installed.icon(pkg)
        assertNotNull(icon)
        assertSame(icon, installed.icon(pkg))
        assertNull(installed.icon("https://example.org"))
        pm.setApplicationIcon(pkg, ColorDrawable(0xff123456.toInt()))
        app.sendBroadcast(change(Intent.ACTION_PACKAGE_CHANGED))
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        assertEquals(installed.apps, states.last().apps)
        assertNotSame(icon, states.last().icon(pkg))
        pm.removeResolveInfosForIntent(query, pkg)
        app.sendBroadcast(change(Intent.ACTION_PACKAGE_REMOVED))
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        assertTrue(states.last().apps.isEmpty())
        assertNull(catalog.packageForLabel("Canary"))
        assertNull(states.last().icon(pkg))
        job.cancelAndJoin()
        assertEquals(before, shadowOf(app).getReceiversForIntent(added).size)
        install(pkg, "Changed while stopped")
        assertEquals("Changed while stopped", catalog.snapshots.first().apps.single().label)
    }

    @Test
    fun packageReplacementRefreshesSnapshot() = runTest {
        val catalog = InstalledAppCatalog(app, StandardTestDispatcher(testScheduler))
        val states = mutableListOf<LauncherSnapshot>()
        val job = backgroundScope.launch { catalog.snapshots.toList(states) }
        runCurrent()
        val pkg = "sample.replaced"
        install(pkg, "Before")
        app.sendBroadcast(Intent(Intent.ACTION_PACKAGE_ADDED, Uri.parse("package:$pkg")))
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        assertEquals("Before", states.last().apps.single().label)
        pm.removeResolveInfosForIntent(query, pkg)
        install(pkg, "After")
        app.sendBroadcast(Intent(Intent.ACTION_PACKAGE_REPLACED, Uri.parse("package:$pkg")))
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        assertEquals("After", states.last().apps.single().label)
        job.cancelAndJoin()
    }

    @Test
    fun transientPackageManagerFailureDoesNotStopInstallRefresh() = runTest {
        val pkg = "sample.recovered"
        val failOnce = AtomicBoolean(true)
        val flaky = object : ContextWrapper(app) {
            override fun getPackageManager(): PackageManager {
                if (failOnce.compareAndSet(true, false)) {
                    throw IllegalStateException("package manager temporarily unavailable")
                }
                return super.getPackageManager()
            }
        }
        val catalog = InstalledAppCatalog(flaky, StandardTestDispatcher(testScheduler))
        val states = mutableListOf<LauncherSnapshot>()
        val job = backgroundScope.launch { catalog.snapshots.toList(states) }
        runCurrent()
        assertTrue(states.isEmpty())
        install(pkg, "Recovered")
        app.sendBroadcast(Intent(Intent.ACTION_PACKAGE_ADDED, Uri.parse("package:$pkg")))
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        assertEquals(pkg, states.last().apps.single().packageName)
        job.cancelAndJoin()
    }

    @Test
    fun launcherIconUsesActivityOverride() = runTest {
        val pkg = "sample.alias"
        install(pkg, "Alias")
        pm.setApplicationIcon(pkg, ColorDrawable(0xff0000ff.toInt()))
        pm.addActivityIcon(ComponentName(pkg, "$pkg.Main"), ColorDrawable(0xffff0000.toInt()))
        val catalog = InstalledAppCatalog(app, StandardTestDispatcher(testScheduler))
        val icon = catalog.snapshots.first().icon(pkg)
        assertNotNull(icon)
        assertEquals(0xffff0000.toInt(), icon!!.asAndroidBitmap().getPixel(0, 0))
    }

    @Test
    fun iconCacheEvictsOffscreenEntries() {
        val names = List(40) { "example.package$it" }
        for (name in names) pm.setApplicationIcon(name, ColorDrawable(0xff0000ff.toInt()))
        val snapshot = LauncherSnapshot(
            names.map { InstalledAppInfo(it, it) },
            app.packageManager,
        )
        val first = snapshot.icon(names.first())
        assertNotNull(first)
        names.drop(1).forEach { assertNotNull(snapshot.icon(it)) }
        assertNotSame(first, snapshot.icon(names.first()))
    }
}
