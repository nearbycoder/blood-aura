package com.bloodaura.core.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BloodXrCatalogTest {
    @Test
    fun aWorldIsFoundByAnyWayOfSayingItsName() {
        for (said in listOf("aura-solar", "Aura Solar", " AURA SOLAR ", "solar", "Solar")) {
            assertEquals(said, "aura-solar", BloodXrCatalog.idFor(said))
        }
        assertEquals("aura-studio3d", BloodXrCatalog.idFor("Aura Studio 3D"))
        for (world in BloodXrCatalog.WORLDS) {
            assertEquals(world.id, BloodXrCatalog.idFor(world.title.removePrefix("Aura ")))
        }
        assertEquals("blood-aura", BloodXrCatalog.idFor("Aura Stage"))
    }

    @Test
    fun everyTitleLeadsBackToItsWorld() {
        for (world in BloodXrCatalog.WORLDS + BloodXrCatalog.ELSEWHERE) {
            assertEquals(world.id, BloodXrCatalog.idFor(world.title))
        }
    }

    @Test
    fun anUnknownNameStaysAsItWasAndIsNotAWorld() {
        assertEquals("my own world", BloodXrCatalog.idFor("My own world"))
        assertFalse(BloodXrCatalog.isWorld("my own world"))
        assertNull(BloodXrCatalog.included("my own world"))
    }

    @Test
    fun theOldNameOfTheStageStillOpensIt() {
        assertEquals("blood-aura", BloodXrCatalog.included("aura-hub")?.id)
    }

    @Test
    fun worldsFromElsewhereAreKnownButNotIncluded() {
        assertTrue(BloodXrCatalog.isWorld("blood-hunt"))
        assertNull(BloodXrCatalog.included("blood-hunt"))
        assertTrue(BloodXrCatalog.WORLDS.all { BloodXrCatalog.included(it.id) === it })
    }
}
