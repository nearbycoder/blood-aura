package com.bloodaura.workspace

import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.LaunchBloodXrWorldCommand
import com.bloodaura.core.protocol.LoadWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.SaveWorkspaceSnapshotCommand
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkspaceSnapshotStoreTest {
    @get:Rule val temp = TemporaryFolder()

    private fun dispatcher(file: File) = AuraCommandDispatcher(
        snapshotStore = WorkspaceSnapshotStore(FileSnapshotStorage(file)),
    )

    @Test
    fun restartListsSpacesWithoutOpeningThemAndRestoresTheSelectedWorld() = runTest {
        val file = File(temp.root, "workspace_snapshots.json")
        val original = dispatcher(file)
        assertTrue(original.dispatch(LaunchBloodXrWorldCommand("aura-beats")).success)
        assertTrue(original.dispatch(SaveWorkspaceSnapshotCommand("My studio")).success)
        assertFalse(File(temp.root, "workspace_snapshots.json.tmp").exists())
        val fresh = dispatcher(file)
        fresh.refreshSnapshotNames()
        val initial = fresh.state.value
        assertEquals(listOf("My studio"), initial.snapshotNames)
        assertTrue(initial.windows.isEmpty())
        assertTrue(fresh.dispatch(LoadWorkspaceSnapshotCommand("my STUDIO")).success)
        assertEquals("aura-beats", fresh.state.value.windows.single().worldId)
        assertEquals("My studio", fresh.state.value.lastLoadedSnapshot)
    }

    @Test
    fun deletingASavedSpaceUpdatesOnlyTheArchiveAndKeepsTheRoomOpen() = runTest {
        val file = File(temp.root, "workspace_snapshots.json")
        val active = dispatcher(file)
        active.dispatchLocal(SaveWorkspaceSnapshotCommand("Quiet"))
        active.dispatchLocal(LaunchBloodXrWorldCommand("aura-synth"))
        active.dispatchLocal(SaveWorkspaceSnapshotCommand("Studio"))
        active.dispatchLocal(LoadWorkspaceSnapshotCommand("Studio"))
        val before = active.state.value

        assertTrue(active.deleteSnapshot("  STUDIO  ").success)
        val expected = before.copy(
            snapshotNames = listOf("Quiet"),
            lastLoadedSnapshot = null,
            revision = before.revision + 1,
        )
        assertEquals(expected, active.state.value)
        assertFalse(active.deleteSnapshot("Studio").success)
        assertEquals(expected, active.state.value)
        val fresh = dispatcher(file)
        fresh.refreshSnapshotNames()
        assertEquals(listOf("Quiet"), fresh.state.value.snapshotNames)
        assertTrue(fresh.dispatchLocal(LoadWorkspaceSnapshotCommand("Quiet")).success)
    }

    @Test
    fun failedSavedSpaceRemovalLeavesOriginalAndVisibleListIntact() = runTest {
        val file = File(temp.root, "workspace_snapshots.json")
        val active = dispatcher(file)
        active.dispatchLocal(SaveWorkspaceSnapshotCommand("Original"))
        val before = active.state.value
        val saved = file.readText()
        temp.newFolder("workspace_snapshots.json.tmp")

        assertFalse(active.deleteSnapshot("Original").success)
        assertEquals(before, active.state.value)
        assertEquals(saved, file.readText())
    }

    @Test
    fun failedReplacementPreservesPreviousFileAndPublishedState() = runTest {
        val file = File(temp.root, "workspace_snapshots.json")
        val dispatcher = dispatcher(file)
        assertTrue(dispatcher.dispatch(SaveWorkspaceSnapshotCommand("Original")).success)
        val saved = file.readText()
        assertTrue(dispatcher.dispatch(LaunchBloodXrWorldCommand("aura-synth")).success)
        val before = dispatcher.state.value
        // A directory in place of the staging file reliably fails even as root.
        val blocked = temp.newFolder("workspace_snapshots.json.tmp")
        val failure = dispatcher.dispatch(SaveWorkspaceSnapshotCommand("Original"))
        assertFalse(failure.success)
        assertTrue(failure.summary.contains("save"))
        assertEquals(before, dispatcher.state.value)
        assertEquals(saved, file.readText())
        assertTrue(blocked.delete())
        assertTrue(dispatcher.dispatch(SaveWorkspaceSnapshotCommand("Original")).success)
        assertEquals("aura-synth", dispatcher(file).snapshotStore.load("Original")?.state?.windows?.single()?.worldId)
    }

    @Test
    fun corruptAndFutureArchivesAreNeverSilentlyReplaced() = runTest {
        val file = File(temp.root, "workspace_snapshots.json")
        val dispatcher = dispatcher(file)
        for (data in listOf("{truncated", """{"schemaVersion":99,"snapshots":[]}""")) {
            file.writeText(data)
            dispatcher.refreshSnapshotNames()
            val before = dispatcher.state.value
            assertFalse(dispatcher.dispatch(LoadWorkspaceSnapshotCommand("Test")).success)
            assertFalse(dispatcher.dispatch(SaveWorkspaceSnapshotCommand("Test")).success)
            assertEquals(before, dispatcher.state.value)
            assertEquals(data, file.readText())
        }
    }

    @Test
    fun malformedArchiveLayoutIsRejectedAndNeverOverwritten() = runTest {
        val valid = WorkspaceSnapshotStore().run {
            save("Desk", AuraWorkspaceState(), 10)
            exportArchiveJson()
        }
        val malformed = listOf(
            """{"schemaVersion":1}""",
            valid.replace("\"snapshots\":", "\"spaces\":"),
            valid.replace("\"schemaVersion\":1,", ""),
        )
        val file = File(temp.root, "workspace_snapshots.json")
        for (data in malformed) {
            assertTrue(data != valid)
            file.writeText(data)
            val dispatcher = dispatcher(file)
            dispatcher.refreshSnapshotNames()
            val before = dispatcher.state.value
            assertFalse(dispatcher.dispatch(SaveWorkspaceSnapshotCommand("New")).success)
            assertFalse(dispatcher.dispatch(LoadWorkspaceSnapshotCommand("desk")).success)
            assertEquals(data, file.readText())
            assertEquals(before, dispatcher.state.value)
        }
    }

    @Test
    fun duplicateOrBlankPersistedNamesAreRejectedAndNeverOverwritten() = runTest {
        val store = WorkspaceSnapshotStore()
        store.save("Home", AuraWorkspaceState(), 1)
        store.save("Desk", AuraWorkspaceState(), 2)
        val valid = store.exportArchiveJson()
        val invalid = listOf(
            valid.replace("\"name\":\"Desk\"", "\"name\":\"home\""),
            valid.replace("\"name\":\"Desk\"", "\"name\":\"   \""),
            valid.replace("\"name\":\"Desk\"", "\"name\":\" Desk \""),
        )
        val file = File(temp.root, "workspace_snapshots.json")
        for (data in invalid) {
            assertTrue(data != valid)
            file.writeText(data)
            val dispatcher = dispatcher(file)
            dispatcher.refreshSnapshotNames()
            assertFalse(dispatcher.dispatch(SaveWorkspaceSnapshotCommand("New")).success)
            assertFalse(dispatcher.dispatch(LoadWorkspaceSnapshotCommand("Home")).success)
            assertEquals(data, file.readText())
        }
    }

    @Test
    fun listAndSelectedStateUseOneBackgroundReadPerCommand() = runTest {
        val caller = Thread.currentThread()
        val backend = object : SnapshotStorage {
            var data: String? = null
            var reads = 0
            var onCaller = false
            override fun read(): String? {
                if (Thread.currentThread() === caller) onCaller = true
                reads++
                return data
            }
            override fun write(json: String) {
                if (Thread.currentThread() === caller) onCaller = true
                data = json
            }
        }
        val dispatcher = AuraCommandDispatcher(snapshotStore = WorkspaceSnapshotStore(backend))
        assertTrue(dispatcher.dispatch(SaveWorkspaceSnapshotCommand("Home")).success)
        assertEquals(1, backend.reads)
        assertTrue(dispatcher.dispatch(LoadWorkspaceSnapshotCommand("Home")).success)
        assertEquals(2, backend.reads)
        assertFalse(dispatcher.dispatch(LoadWorkspaceSnapshotCommand("Missing")).success)
        assertEquals(3, backend.reads)
        assertFalse(backend.onCaller)
    }

    @Test
    fun namesRemainNewestFirstAfterCaseInsensitiveReplacement() {
        val store = WorkspaceSnapshotStore()
        store.save("Earlier", AuraWorkspaceState(), 1)
        store.save("Later", AuraWorkspaceState(), 2)
        store.save(" EARLIER ", AuraWorkspaceState(), 3)
        assertEquals(listOf("EARLIER", "Later"), store.list())
        assertEquals(store.listSummaries().map { it.name }, store.list())
    }
}
