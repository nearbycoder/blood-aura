package com.bloodaura.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MainActivityLifecycleTest {

    private class LifecycleState(var started: Boolean = true, var resumed: Boolean = true) {
        val gate = MicrophoneRequestGate(isStarted = { started }, isResumed = { resumed })
    }

    @Test
    fun grantedMicrophoneRunsImmediatelyOnlyWhileResumed() {
        val lifecycle = LifecycleState()
        var runs = 0
        val record: () -> Unit = { runs++ }

        assertFalse(lifecycle.gate.request(granted = true, record = record))
        assertEquals(1, runs)

        lifecycle.resumed = false
        assertFalse(lifecycle.gate.request(granted = true, record = record))
        assertEquals("A paused activity must not start the microphone", 1, runs)
    }

    @Test
    fun missingMicrophoneQueuesOnePromptAndRetainsTheFirstAction() {
        val lifecycle = LifecycleState()
        var first = 0
        var second = 0

        assertTrue(lifecycle.gate.request(granted = false) { first++ })
        assertFalse("Repeated taps reuse the pending permission request", lifecycle.gate.request(granted = false) { second++ })

        lifecycle.gate.onPermissionResult(granted = true) { error("Not denied") }
        lifecycle.gate.onResume()

        assertEquals(1, first)
        assertEquals(0, second)
    }

    @Test
    fun permissionGrantDeliveredDuringStartWaitsForResume() {
        val lifecycle = LifecycleState(started = true, resumed = false)
        var runs = 0
        assertTrue(lifecycle.gate.request(granted = false) { runs++ })

        lifecycle.gate.onPermissionResult(granted = true) { error("Not denied") }
        assertEquals("The activity is only started, not resumed yet", 0, runs)

        lifecycle.resumed = true
        lifecycle.gate.onResume()
        lifecycle.gate.onResume()
        assertEquals(1, runs)
    }

    @Test
    fun grantThatArrivesAfterStopIsDroppedInsteadOfRecordingInBackground() {
        val lifecycle = LifecycleState(started = false, resumed = false)
        var runs = 0
        assertTrue(lifecycle.gate.request(granted = false) { runs++ })

        lifecycle.gate.onPermissionResult(granted = true) { error("Not denied") }
        lifecycle.started = true
        lifecycle.resumed = true
        lifecycle.gate.onResume()

        assertEquals(0, runs)
    }

    @Test
    fun stoppingBeforeResumeDiscardsARecordReadyAction() {
        val lifecycle = LifecycleState(started = true, resumed = false)
        var runs = 0
        assertTrue(lifecycle.gate.request(granted = false) { runs++ })

        lifecycle.gate.onPermissionResult(granted = true) { error("Not denied") }
        lifecycle.gate.onStop()
        lifecycle.resumed = true
        lifecycle.gate.onResume()

        assertEquals(0, runs)
    }

    @Test
    fun deniedMicrophoneReportsBlockedAndClearsThePendingAction() {
        val lifecycle = LifecycleState()
        var runs = 0
        var denied = 0
        assertTrue(lifecycle.gate.request(granted = false) { runs++ })

        lifecycle.gate.onPermissionResult(granted = false) { denied++ }
        lifecycle.gate.onPermissionResult(granted = true) { error("Nothing is pending") }
        lifecycle.gate.onResume()

        assertEquals(1, denied)
        assertEquals(0, runs)
    }
}
