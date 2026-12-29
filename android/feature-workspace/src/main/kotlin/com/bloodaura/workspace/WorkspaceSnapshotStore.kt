package com.bloodaura.workspace

import com.bloodaura.core.protocol.AuraJson
import com.bloodaura.core.protocol.AuraWorkspaceState
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption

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

/** A failed save leaves the last complete file in place. The temporary file shares its filesystem. */
class FileSnapshotStorage(private val file: File) : SnapshotStorage {
    override fun read(): String? = try {
        Files.newBufferedReader(file.toPath()).use { it.readText() }
    } catch (_: NoSuchFileException) {
        null
    }

    override fun write(json: String) {
        val parent = file.absoluteFile.parentFile
        parent?.mkdirs()
        val temp = File(parent, file.name + ".tmp")
        try {
            FileOutputStream(temp).use { stream ->
                stream.write(json.toByteArray())
                stream.fd.sync()
            }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            if (temp.isFile) temp.delete()
        }
    }
}

@Serializable
data class WorkspaceSnapshot(
    val name: String,
    val savedAtMillis: Long,
    val state: AuraWorkspaceState,
)

private const val SNAPSHOT_ARCHIVE_SCHEMA_VERSION = 1

@Serializable
private data class SnapshotArchive(
    val schemaVersion: Int,
    val snapshots: List<WorkspaceSnapshot>,
)

private fun emptyArchive() = SnapshotArchive(SNAPSHOT_ARCHIVE_SCHEMA_VERSION, emptyList())

/** Names and the selected space come from one archive read, including on slow storage. */
internal data class SnapshotSelection(val snapshot: WorkspaceSnapshot?, val names: List<String>)

private fun SnapshotArchive.names(): List<String> = snapshots.sortedByDescending { it.savedAtMillis }.map { it.name }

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
    fun save(name: String, state: AuraWorkspaceState, savedAtMillis: Long = clock()): WorkspaceSnapshot? =
        saveAndList(name, state, savedAtMillis)?.snapshot

    internal fun saveAndList(name: String, state: AuraWorkspaceState, savedAtMillis: Long): SnapshotSelection? {
        val clean = name.trim()
        if (clean.isEmpty()) return null
        val snapshot = WorkspaceSnapshot(
            name = clean,
            savedAtMillis = savedAtMillis,
            state = state.copy(snapshotNames = emptyList()),
        )
        return synchronized(lock) {
            val archive = readArchive()
            val updated = archive.copy(snapshots = archive.snapshots.filterNot { it.name.equals(clean, ignoreCase = true) } + snapshot)
            writeArchive(updated)
            SnapshotSelection(snapshot, updated.names())
        }
    }

    internal fun loadAndList(name: String): SnapshotSelection = synchronized(lock) {
        val archive = readArchive()
        val snapshot = archive.snapshots.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
        SnapshotSelection(snapshot, archive.names())
    }

    fun load(name: String): WorkspaceSnapshot? = synchronized(lock) {
        readArchive().snapshots.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
    }

    fun exists(name: String): Boolean = load(name) != null

    fun list(): List<String> = synchronized(lock) { readArchive().names() }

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

    fun delete(name: String): Boolean = deleteAndList(name).snapshot != null

    internal fun deleteAndList(name: String): SnapshotSelection = synchronized(lock) {
        val archive = readArchive()
        val clean = name.trim()
        val removed = archive.snapshots.firstOrNull { it.name.equals(clean, ignoreCase = true) }
            ?: return@synchronized SnapshotSelection(null, archive.names())
        val updated = archive.copy(snapshots = archive.snapshots.filterNot { it === removed })
        writeArchive(updated)
        SnapshotSelection(removed, updated.names())
    }

    fun clear() {
        synchronized(lock) { writeArchive(emptyArchive()) }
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
            writeArchive(SnapshotArchive(SNAPSHOT_ARCHIVE_SCHEMA_VERSION, updated))
        }
        normalized
    }.getOrNull()

    /** Exports all snapshots as one JSON archive string (for backup / sync). */
    fun exportArchiveJson(): String = synchronized(lock) {
        AuraJson.state.encodeToString(readArchive())
    }

    private fun readArchive(): SnapshotArchive {
        val raw = storage.read() ?: return emptyArchive()
        // A corrupt, malformed or newer archive is not an empty workspace. Never overwrite one on save.
        val archive = try {
            AuraJson.state.decodeFromString(SnapshotArchive.serializer(), raw)
        } catch (e: IllegalArgumentException) {
            throw IOException("Unreadable saved spaces", e)
        }
        if (archive.schemaVersion != SNAPSHOT_ARCHIVE_SCHEMA_VERSION) {
            throw IOException("Unsupported saved spaces version")
        }
        val names = sortedSetOf(String.CASE_INSENSITIVE_ORDER)
        for (snapshot in archive.snapshots) {
            val clean = snapshot.name.trim()
            if (clean.isEmpty() || clean != snapshot.name) throw IOException("Invalid saved space name")
            if (!names.add(clean)) throw IOException("Duplicate saved space name")
        }
        return archive
    }

    private fun writeArchive(archive: SnapshotArchive) {
        storage.write(AuraJson.state.encodeToString(archive))
    }
}
