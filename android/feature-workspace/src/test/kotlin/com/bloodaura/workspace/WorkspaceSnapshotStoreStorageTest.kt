package com.bloodaura.workspace

import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkspaceSnapshotStoreStorageTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun readTreatsArchiveRemovedAfterExistenceProbeAsAbsent() {
        val missing = File(temp.root, "workspace_snapshots.json")
        val staleHandle = object : File(missing.path) {
            override fun exists(): Boolean = true
        }
        assertNull(FileSnapshotStorage(staleHandle).read())
    }

    @Test
    fun readOnlyOpensTheArchiveWithoutExistenceProbe() {
        val file = File(temp.root, "workspace_snapshots.json")
        file.writeText("archive")
        var probes = 0
        val observed = object : File(file.path) {
            override fun exists(): Boolean {
                probes++
                return super.exists()
            }
        }
        assertEquals("archive", FileSnapshotStorage(observed).read())
        assertEquals(0, probes)
    }

    @Test
    fun directoryAtArchivePathStillFailsInsteadOfLookingEmpty() {
        val directory = temp.newFolder("workspace_snapshots.json")
        try {
            FileSnapshotStorage(directory).read()
            fail("A directory at the archive path must not read as an empty store")
        } catch (_: IOException) {
            assertTrue(directory.isDirectory)
        }
    }
}
