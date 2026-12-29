package com.bloodaura.app

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import com.bloodaura.workspace.ui.InstalledAppInfo
import java.util.Optional
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapNotNull

/** The drawer and voice commands share the same launchable apps, including their display names. */
internal class InstalledAppCatalog(
    private val context: Context,
    io: CoroutineDispatcher = Dispatchers.IO,
) {
    @Volatile private var latest: List<InstalledAppInfo>? = null

    // The activity collects only while STARTED. Register before scanning so an install can't
    // fall between them, and refresh on every restart to catch changes while we were stopped.
    val snapshots: Flow<LauncherSnapshot> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                trySend(Unit)
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        trySend(Unit)
        awaitClose { context.unregisterReceiver(receiver) }
    }.conflate().mapNotNull {
        val pm = runCatching { context.packageManager }.getOrNull() ?: return@mapNotNull null
        val scan = scan(pm) ?: return@mapNotNull null
        latest = scan.apps
        LauncherSnapshot(scan.apps, pm, scan.activityComponents)
    }.flowOn(io)

    fun packageForLabel(label: String): String? {
        if (label.isBlank()) return null
        val apps = latest ?: runCatching { context.packageManager }.getOrNull()
            ?.let { pm -> scan(pm)?.apps } ?: return null
        return (apps.firstOrNull { it.label.equals(label, ignoreCase = true) }
            ?: apps.firstOrNull { it.label.contains(label, ignoreCase = true) })?.packageName
    }

    private data class ScanResult(
        val apps: List<InstalledAppInfo>,
        val activityComponents: Map<String, ComponentName>,
    )

    private fun scan(pm: PackageManager): ScanResult? {
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = runCatching { pm.queryIntentActivities(query, 0) }.getOrNull() ?: return null
        val seen = hashSetOf(context.packageName)
        val components = hashMapOf<String, ComponentName>()
        val apps = activities.mapNotNull { info ->
            val activityInfo = info.activityInfo ?: return@mapNotNull null
            val pkg = activityInfo.packageName ?: return@mapNotNull null
            if (!seen.add(pkg)) return@mapNotNull null
            val activityName = activityInfo.name
            if (activityName != null && activityName.isNotBlank()) {
                val fullName = if (activityName.startsWith(".")) pkg + activityName else activityName
                components[pkg] = ComponentName(pkg, fullName)
            }
            val label = runCatching { info.loadLabel(pm)?.toString() }.getOrNull()
            InstalledAppInfo(pkg, label?.takeIf { it.isNotBlank() } ?: pkg)
        }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
        return ScanResult(apps, components)
    }
}

/** A new loader per scan refreshes even icon-only upgrades and isolates in-flight old loads. */
internal class LauncherSnapshot(
    val apps: List<InstalledAppInfo>,
    pm: PackageManager,
    private val activityComponents: Map<String, ComponentName> = emptyMap(),
) {
    private val packages = apps.mapTo(hashSetOf()) { it.packageName }
    // 32 ARGB icons at 192 px occupy at most 4.5 MiB. The grid loads visible icons off main.
    private val icons = object : LruCache<String, Optional<ImageBitmap>>(32) {
        override fun create(key: String): Optional<ImageBitmap> = Optional.ofNullable(
            runCatching {
                val drawable = activityComponents[key]?.let { component ->
                    runCatching { pm.getActivityIcon(component) }.getOrNull()
                } ?: pm.getApplicationIcon(key)
                drawable.toBitmap(192, 192).asImageBitmap()
            }.getOrNull(),
        )
    }
    val icon: (String) -> ImageBitmap? = { pkg ->
        if (pkg in packages) icons.get(pkg)?.orElse(null) else null
    }
}
