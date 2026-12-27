package com.bloodaura.workspace

import com.bloodaura.core.protocol.AuraJson
import com.bloodaura.core.protocol.AuraWorkspaceState
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.io.File

/** Persistence backend for the snapshot archive JSON. */
interface SnapshotStorage {
    fun read(): String?

    fun write(json: String)
}

class InMemorySnapshotStorage(initialJson: String? = null) : SnapshotStorage {
    private var content: String? = initialJson

    override fun read(): String? = content

    override fun write(json: String) {
        content = json
    }
}

/** Simple JVM/Android file-backed storage (`filesDir/workspace_snapshots.json`). */
class FileSnapshotStorage(private val file: File) : SnapshotStorage {
    override fun read(): String? = if (file.exists()) runCatching { file.readText() }.getOrNull() else null

    override fun write(json: String) {
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(json)
        }
    }
}

@Serializable
data class WorkspaceSnapshot(
    val name: String,
    val savedAtMillis: Long,
    val state: AuraWorkspaceState,
)

@Serializable
private data class SnapshotArchive(
    val schemaVersion: Int = 1,
    val snapshots: List<WorkspaceSnapshot> = emptyList(),
)

data class SnapshotSummary(
    val name: String,
    val savedAtMillis: Long,
    val windowCount: Int,
    val mode: String,
)

/**
 * Save / load / list named spatial workspace snapshots as JSON.
 *
 * A snapshot captures the full [AuraWorkspaceState]: unlimited open windows
 * with poses + anchors, active layout, mode, dimming/refresh/brightness,
 * theme, audio/media/voice/gaming preferences and Blood XR scene state.
 */
class WorkspaceSnapshotStore(
    private val storage: SnapshotStorage = InMemorySnapshotStorage(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()

    /** Saves [state] under [name] (overwrites an existing snapshot with the same name). */
    fun save(name: String, state: AuraWorkspaceState, savedAtMillis: Long = clock()): WorkspaceSnapshot? {
        val clean = name.trim()
        if (clean.isEmpty()) return null
        val snapshot = WorkspaceSnapshot(
            name = clean,
            savedAtMillis = savedAtMillis,
            state = state.copy(snapshotNames = emptyList()),
        )
        synchronized(lock) {
            val archive = readArchive()
            val updated = archive.snapshots.filterNot { it.name.equals(clean, ignoreCase = true) } + snapshot
            writeArchive(SnapshotArchive(snapshots = updated))
        }
        return snapshot
    }

    fun load(name: String): WorkspaceSnapshot? = synchronized(lock) {
        readArchive().snapshots.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
    }

    fun exists(name: String): Boolean = load(name) != null

    fun list(): List<String> = listSummaries().map { it.name }

    fun listSummaries(): List<SnapshotSummary> = synchronized(lock) {
        readArchive().snapshots
            .sortedByDescending { it.savedAtMillis }
            .map {
                SnapshotSummary(
                    name = it.name,
                    savedAtMillis = it.savedAtMillis,
                    windowCount = it.state.windows.size,
                    mode = it.state.mode.wire,
                )
            }
    }

    fun delete(name: String): Boolean = synchronized(lock) {
        val archive = readArchive()
        val remaining = archive.snapshots.filterNot { it.name.equals(name.trim(), ignoreCase = true) }
        if (remaining.size == archive.snapshots.size) return false
        writeArchive(SnapshotArchive(snapshots = remaining))
        true
    }

    fun clear() {
        synchronized(lock) { writeArchive(SnapshotArchive()) }
    }

    /** Serializes a named snapshot to a standalone JSON document. */
    fun exportJson(name: String): String? {
        val snapshot = load(name) ?: return null
        return AuraJson.state.encodeToString(snapshot)
    }

    /** Imports a standalone snapshot JSON document and persists it. */
    fun importJson(json: String): WorkspaceSnapshot? = runCatching {
        val snapshot = AuraJson.state.decodeFromString(WorkspaceSnapshot.serializer(), json)
        val clean = snapshot.name.trim()
        require(clean.isNotEmpty())
        val normalized = snapshot.copy(name = clean)
        synchronized(lock) {
            val archive = readArchive()
            val updated = archive.snapshots.filterNot { it.name.equals(clean, ignoreCase = true) } + normalized
            writeArchive(SnapshotArchive(snapshots = updated))
        }
        normalized
    }.getOrNull()

    /** Exports all snapshots as one JSON archive string (for backup / sync). */
    fun exportArchiveJson(): String = synchronized(lock) {
        AuraJson.state.encodeToString(readArchive())
    }

    private fun readArchive(): SnapshotArchive {
        val raw = storage.read() ?: return SnapshotArchive()
        return runCatching {
            AuraJson.state.decodeFromString(SnapshotArchive.serializer(), raw)
        }.getOrDefault(SnapshotArchive())
    }

    private fun writeArchive(archive: SnapshotArchive) {
        storage.write(AuraJson.state.encodeToString(archive))
    }
}
