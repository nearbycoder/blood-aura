package com.bloodaura.voice.nlu

import com.bloodaura.core.protocol.LaunchBloodXrWorldCommand
import com.bloodaura.core.protocol.LoadWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.OpenAppCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class OfflineSpatialNluEngineWakeNormalizationTest {

    private val engine = OfflineSpatialNluEngine()

    @Test
    fun commaInsideWakePhraseDoesNotLeakIntoParsedCommand() {
        val result = engine.parse("Hey, Aura, open YouTube.")

        assertFalse(result.needsCloudFallback)
        assertEquals("open_app", result.matchedIntent)
        assertEquals("youtube", (result.commands.single() as OpenAppCommand).target)
    }

    @Test
    fun punctuatedWakePhraseStillMatchesWorkspaceWorldShortcut() {
        val command = engine.workspaceShortcut("Hey Aura. Open Solar.")

        assertEquals(LaunchBloodXrWorldCommand("aura-solar"), command)
    }

    @Test
    fun punctuatedWakePhraseStillResolvesSavedSpaceShortcut() {
        val command = engine.workspaceShortcut(
            "Okay, Aura, open space Night Studio.",
            savedSpaces = listOf("Night Studio"),
        )

        assertEquals(LoadWorkspaceSnapshotCommand("Night Studio"), command)
    }
}
