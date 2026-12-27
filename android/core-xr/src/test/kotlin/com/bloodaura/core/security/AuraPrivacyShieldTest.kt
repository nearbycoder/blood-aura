package com.bloodaura.core.security

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuraPrivacyShieldTest {

    private class FakeClock(var nowMs: Long = 10_000L) {
        fun reader(): () -> Long = { nowMs }
    }

    private fun request(
        caller: String = "assistant",
        purpose: String = "visual-question-answer",
        ephemeralOnly: Boolean = true,
        consent: CaptureConsent? = CaptureConsent.ONE_SHOT_VOICE,
    ): VisionCaptureRequest = VisionCaptureRequest(
        caller = caller,
        purpose = purpose,
        ephemeralOnly = ephemeralOnly,
        consent = consent,
    )

    private fun controller(
        clock: FakeClock = FakeClock(),
        maxAuditEntries: Int = CameraPrivacyController.DEFAULT_MAX_AUDIT_ENTRIES,
        ttlMs: Long = CameraPrivacyController.DEFAULT_EPHEMERAL_FRAME_TTL_MS,
    ): CameraPrivacyController = CameraPrivacyController(
        now = clock.reader(),
        maxAuditEntries = maxAuditEntries,
        ephemeralFrameTtlMs = ttlMs,
    )

    // -------------------- CameraPrivacyController --------------------

    @Test
    fun manualCaptureAllowedWithLedShutterOpen() {
        val controller = controller()
        val decision = controller.requestCapture(request(consent = CaptureConsent.MANUAL_CAPTURE))
        assertTrue(decision.allowed)
        assertNull(decision.denialReason)
        assertNotNull(decision.frameLeaseId)
        assertEquals(1, controller.state.value.activeFrameLeases)
    }

    @Test
    fun allowedCaptureAssertsPrivacyLedHardwareInvariant() {
        val controller = controller()
        assertFalse(controller.state.value.privacyLedActive)
        controller.requestCapture(request())
        assertTrue(controller.state.value.privacyLedActive)
    }

    @Test
    fun allowedCaptureAuditRecordsAutoDeleteDeadline() {
        val clock = FakeClock(nowMs = 50_000L)
        val controller = controller(clock = clock, ttlMs = 4_000L)
        controller.requestCapture(request())
        val entry = controller.auditLog.single()
        assertTrue(entry.allowed)
        assertEquals(50_000L, entry.timestampMs)
        assertEquals("assistant", entry.caller)
        assertEquals("visual-question-answer", entry.purpose)
        assertNull(entry.denialReason)
        assertEquals(54_000L, entry.frameAutoDeletedMs)
    }

    @Test
    fun shutterEngagedSilentlyDeniesCapture() {
        val controller = controller()
        controller.setPrivacyShutterEngaged(true)
        val decision = controller.requestCapture(request())
        assertFalse(decision.allowed)
        assertEquals(CaptureDenialReason.PRIVACY_SHUTTER_ENGAGED, decision.denialReason)
        assertNull(decision.frameLeaseId)
        assertEquals(0, controller.state.value.activeFrameLeases)
    }

    @Test
    fun shutterDenialAuditHasNoFrameDeadline() {
        val controller = controller()
        controller.setPrivacyShutterEngaged(true)
        controller.requestCapture(request())
        val entry = controller.auditLog.single()
        assertFalse(entry.allowed)
        assertEquals(CaptureDenialReason.PRIVACY_SHUTTER_ENGAGED, entry.denialReason)
        assertNull(entry.frameAutoDeletedMs)
    }

    @Test
    fun shutterDenialDoesNotActivateLed() {
        val controller = controller()
        controller.setPrivacyShutterEngaged(true)
        controller.requestCapture(request())
        assertFalse(controller.state.value.privacyLedActive)
    }

    @Test
    fun ledSelfCheckFaultSilentlyDeniesCapture() {
        val controller = controller()
        controller.setLedSelfCheckFault(true)
        val decision = controller.requestCapture(request())
        assertFalse(decision.allowed)
        assertEquals(CaptureDenialReason.LED_SELF_CHECK_FAULT, decision.denialReason)
    }

    @Test
    fun ledFaultDenialAuditRecorded() {
        val controller = controller()
        controller.setLedSelfCheckFault(true)
        controller.requestCapture(request())
        assertEquals(CaptureDenialReason.LED_SELF_CHECK_FAULT, controller.auditLog.single().denialReason)
    }

    @Test
    fun missingConsentDenied() {
        val controller = controller()
        val decision = controller.requestCapture(request(consent = null))
        assertFalse(decision.allowed)
        assertEquals(CaptureDenialReason.CONSENT_REQUIRED, decision.denialReason)
    }

    @Test
    fun oneShotVoiceConsentAllowed() {
        val controller = controller()
        val decision = controller.requestCapture(request(consent = CaptureConsent.ONE_SHOT_VOICE))
        assertTrue(decision.allowed)
    }

    @Test
    fun manualCaptureConsentAllowed() {
        val controller = controller()
        val decision = controller.requestCapture(request(consent = CaptureConsent.MANUAL_CAPTURE))
        assertTrue(decision.allowed)
    }

    @Test
    fun sessionGrantedDeniedBeforeExplicitGrant() {
        val controller = controller()
        val decision = controller.requestCapture(request(consent = CaptureConsent.SESSION_GRANTED))
        assertFalse(decision.allowed)
        assertEquals(CaptureDenialReason.SESSION_NOT_GRANTED, decision.denialReason)
    }

    @Test
    fun sessionGrantedAllowedAfterGrant() {
        val controller = controller()
        controller.grantSessionConsent()
        val decision = controller.requestCapture(request(consent = CaptureConsent.SESSION_GRANTED))
        assertTrue(decision.allowed)
    }

    @Test
    fun revokingSessionConsentBlocksFurtherSessionCaptures() {
        val controller = controller()
        controller.grantSessionConsent()
        assertTrue(controller.requestCapture(request(consent = CaptureConsent.SESSION_GRANTED)).allowed)
        controller.revokeSessionConsent()
        val decision = controller.requestCapture(request(consent = CaptureConsent.SESSION_GRANTED))
        assertFalse(decision.allowed)
        assertEquals(CaptureDenialReason.SESSION_NOT_GRANTED, decision.denialReason)
    }

    @Test
    fun nonEphemeralCaptureDenied() {
        val controller = controller()
        val decision = controller.requestCapture(request(ephemeralOnly = false))
        assertFalse(decision.allowed)
        assertEquals(CaptureDenialReason.EPHEMERAL_ONLY_REQUIRED, decision.denialReason)
    }

    @Test
    fun blankCallerDenied() {
        val controller = controller()
        val decision = controller.requestCapture(request(caller = "   "))
        assertEquals(CaptureDenialReason.INVALID_CALLER, decision.denialReason)
        assertFalse(decision.allowed)
    }

    @Test
    fun blankPurposeDenied() {
        val controller = controller()
        val decision = controller.requestCapture(request(purpose = ""))
        assertEquals(CaptureDenialReason.INVALID_PURPOSE, decision.denialReason)
        assertFalse(decision.allowed)
    }

    @Test
    fun auditLogCapturesAllowedAndDeniedInOrder() {
        val clock = FakeClock()
        val controller = controller(clock = clock)
        controller.requestCapture(request())
        clock.nowMs = 11_000L
        controller.setPrivacyShutterEngaged(true)
        controller.requestCapture(request())
        clock.nowMs = 12_000L
        controller.setPrivacyShutterEngaged(false)
        controller.requestCapture(request(consent = CaptureConsent.MANUAL_CAPTURE))
        assertEquals(3, controller.auditLog.size)
        assertTrue(controller.auditLog[0].allowed)
        assertFalse(controller.auditLog[1].allowed)
        assertTrue(controller.auditLog[2].allowed)
        assertEquals(listOf(10_000L, 11_000L, 12_000L), controller.auditLog.map { it.timestampMs })
    }

    @Test
    fun auditLogCappedAtMaxEntries() {
        val controller = controller(maxAuditEntries = 3)
        repeat(5) { controller.requestCapture(request(caller = "caller-$it")) }
        assertEquals(3, controller.auditLog.size)
        assertEquals(listOf("caller-2", "caller-3", "caller-4"), controller.auditLog.map { it.caller })
    }

    @Test
    fun invalidAuditLimitRejected() {
        var threw = false
        try {
            controller(maxAuditEntries = 0)
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun invalidEphemeralTtlRejected() {
        var threw = false
        try {
            controller(ttlMs = 0L)
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun releasingLeaseClearsLedWhenNoActiveFramesRemain() {
        val controller = controller()
        val decision = controller.requestCapture(request())
        assertTrue(controller.releaseFrameLease(decision.frameLeaseId!!))
        assertEquals(0, controller.state.value.activeFrameLeases)
        assertFalse(controller.state.value.privacyLedActive)
    }

    @Test
    fun releasingUnknownLeaseReturnsFalse() {
        val controller = controller()
        assertFalse(controller.releaseFrameLease(999L))
    }

    @Test
    fun multipleLeasesKeepLedActiveUntilLastReleased() {
        val controller = controller()
        val first = controller.requestCapture(request(caller = "a"))
        val second = controller.requestCapture(request(caller = "b"))
        controller.releaseFrameLease(first.frameLeaseId!!)
        assertTrue(controller.state.value.privacyLedActive)
        assertEquals(1, controller.state.value.activeFrameLeases)
        controller.releaseFrameLease(second.frameLeaseId!!)
        assertFalse(controller.state.value.privacyLedActive)
    }

    @Test
    fun purgeExpiredLeasesRemovesOnlyExpired() {
        val clock = FakeClock(nowMs = 1_000L)
        val controller = controller(clock = clock, ttlMs = 5_000L)
        val first = controller.requestCapture(request(caller = "early"))
        clock.nowMs = 3_000L
        val second = controller.requestCapture(request(caller = "late"))
        clock.nowMs = 7_000L
        val purged = controller.purgeExpiredFrameLeases()
        assertEquals(1, purged)
        assertEquals(1, controller.state.value.activeFrameLeases)
        assertTrue(controller.state.value.privacyLedActive)
        assertFalse(controller.releaseFrameLease(first.frameLeaseId!!))
        assertTrue(controller.releaseFrameLease(second.frameLeaseId!!))
    }

    @Test
    fun purgeWithNothingExpiredReturnsZero() {
        val controller = controller()
        controller.requestCapture(request())
        assertEquals(0, controller.purgeExpiredFrameLeases(10_100L))
    }

    @Test
    fun auditEntryContainsNoRawFramePayloadFields() {
        val entry = CameraAccessAuditEntry(
            timestampMs = 1L,
            caller = "assistant",
            purpose = "ocr",
            allowed = true,
            frameAutoDeletedMs = 5_001L,
        )
        val fields = CameraAccessAuditEntry::class.java.declaredFields.map { it.name }.toSet()
        assertEquals(
            setOf("timestampMs", "caller", "purpose", "allowed", "denialReason", "frameAutoDeletedMs"),
            fields,
        )
        assertTrue(entry.frameAutoDeletedMs!! > entry.timestampMs)
    }

    // -------------------- PublicPrivacyShield --------------------

    @Test
    fun homeEnvironmentAllowsMirroringAndPreviews() {
        val shield = PublicPrivacyShield()
        assertTrue(shield.state.value.screenMirroringAllowed)
        assertTrue(shield.state.value.notificationPreviewsAllowed)
        assertTrue(shield.state.value.sensitivePanelsVisible)
    }

    @Test
    fun publicTransitDisablesScreenMirroring() {
        val shield = PublicPrivacyShield()
        shield.setEnvironment(PrivacyEnvironment.PUBLIC_TRANSIT)
        assertFalse(shield.state.value.screenMirroringAllowed)
        assertFalse(shield.requestScreenMirroring(true))
        assertFalse(shield.state.value.screenMirroringAllowed)
    }

    @Test
    fun officeSharedDisablesScreenMirroring() {
        val shield = PublicPrivacyShield()
        shield.setEnvironment(PrivacyEnvironment.OFFICE_SHARED)
        assertFalse(shield.state.value.screenMirroringAllowed)
    }

    @Test
    fun publicModeCapsOpenEarVolumeAtAntiLeakageThreshold() {
        val shield = PublicPrivacyShield()
        shield.setBoseVolumePercent(85)
        shield.setEnvironment(PrivacyEnvironment.PUBLIC_TRANSIT)
        assertEquals(55, shield.state.value.boseVolumePercent)
        assertTrue(shield.state.value.earbudsPromptVisible)
    }

    @Test
    fun publicModeAcceptsVolumeAtOrBelowThreshold() {
        val shield = PublicPrivacyShield()
        shield.setEnvironment(PrivacyEnvironment.PUBLIC_TRANSIT)
        assertEquals(40, shield.setBoseVolumePercent(40))
        assertEquals(40, shield.state.value.boseVolumePercent)
        assertFalse(shield.state.value.earbudsPromptVisible)
    }

    @Test
    fun publicModeVolumeRequestAboveCapClampsAndPromptsEarbuds() {
        val shield = PublicPrivacyShield()
        shield.setEnvironment(PrivacyEnvironment.OFFICE_SHARED)
        assertEquals(55, shield.setBoseVolumePercent(90))
        assertTrue(shield.state.value.earbudsPromptVisible)
    }

    @Test
    fun earbudsConnectedAllowsHigherVolumeInPublic() {
        val shield = PublicPrivacyShield()
        shield.setEnvironment(PrivacyEnvironment.PUBLIC_TRANSIT)
        shield.setBluetoothEarbudsConnected(true)
        assertEquals(90, shield.setBoseVolumePercent(90))
        assertEquals(90, shield.state.value.boseVolumePercent)
        assertFalse(shield.state.value.earbudsPromptVisible)
    }

    @Test
    fun disconnectingEarbudsInPublicClampsVolumeAndPrompts() {
        val shield = PublicPrivacyShield()
        shield.setEnvironment(PrivacyEnvironment.PUBLIC_TRANSIT)
        shield.setBluetoothEarbudsConnected(true)
        shield.setBoseVolumePercent(90)
        val applied = shield.setBluetoothEarbudsConnected(false)
        assertEquals(55, applied)
        assertEquals(55, shield.state.value.boseVolumePercent)
        assertTrue(shield.state.value.earbudsPromptVisible)
    }

    @Test
    fun homeModeAllowsHighVolumeWithoutPrompt() {
        val shield = PublicPrivacyShield()
        assertEquals(95, shield.setBoseVolumePercent(150))
        assertFalse(shield.state.value.earbudsPromptVisible)
    }

    @Test
    fun volumeIsCoercedToZeroThroughHundred() {
        val shield = PublicPrivacyShield()
        shield.setBoseVolumePercent(-20)
        assertEquals(0, shield.state.value.boseVolumePercent)
        shield.setBoseVolumePercent(500)
        assertEquals(100, shield.state.value.boseVolumePercent)
    }

    @Test
    fun publicModeHidesNotificationPreviews() {
        val shield = PublicPrivacyShield()
        shield.setEnvironment(PrivacyEnvironment.PUBLIC_TRANSIT)
        assertFalse(shield.state.value.notificationPreviewsAllowed)
        assertFalse(shield.requestNotificationPreviews(true))
    }

    @Test
    fun publicModeStillAllowsDisablingMirroringAndPreviews() {
        val shield = PublicPrivacyShield()
        shield.setEnvironment(PrivacyEnvironment.PUBLIC_TRANSIT)
        assertFalse(shield.requestScreenMirroring(false))
        assertFalse(shield.requestNotificationPreviews(false))
    }

    @Test
    fun panicBlackoutHidesSensitivePanelsAndOutwardChannels() {
        val shield = PublicPrivacyShield()
        shield.setEnvironment(PrivacyEnvironment.OFFICE_SHARED)
        shield.triggerPanicBlackout()
        val state = shield.state.value
        assertTrue(state.panicBlackoutActive)
        assertFalse(state.sensitivePanelsVisible)
        assertFalse(state.screenMirroringAllowed)
        assertFalse(state.notificationPreviewsAllowed)
    }

    @Test
    fun clearPanicInPublicKeepsMirroringAndPreviewsBlocked() {
        val shield = PublicPrivacyShield()
        shield.setEnvironment(PrivacyEnvironment.PUBLIC_TRANSIT)
        shield.triggerPanicBlackout()
        shield.clearPanicBlackout()
        val state = shield.state.value
        assertFalse(state.panicBlackoutActive)
        assertTrue(state.sensitivePanelsVisible)
        assertFalse(state.screenMirroringAllowed)
        assertFalse(state.notificationPreviewsAllowed)
    }

    @Test
    fun clearPanicInHomeRestoresPanelsAndChannels() {
        val shield = PublicPrivacyShield()
        shield.triggerPanicBlackout()
        shield.clearPanicBlackout()
        val state = shield.state.value
        assertFalse(state.panicBlackoutActive)
        assertTrue(state.sensitivePanelsVisible)
        assertTrue(state.screenMirroringAllowed)
        assertTrue(state.notificationPreviewsAllowed)
    }

    @Test
    fun returningHomeRestoresMirroringAndPreviews() {
        val shield = PublicPrivacyShield()
        shield.setEnvironment(PrivacyEnvironment.PUBLIC_TRANSIT)
        shield.triggerPanicBlackout()
        shield.setEnvironment(PrivacyEnvironment.HOME)
        val state = shield.state.value
        assertTrue(state.screenMirroringAllowed)
        assertTrue(state.notificationPreviewsAllowed)
        assertTrue(state.sensitivePanelsVisible)
        assertFalse(state.panicBlackoutActive)
    }

    @Test
    fun switchingToPublicWithEarbudsConnectedDoesNotCapVolume() {
        val shield = PublicPrivacyShield()
        shield.setBoseVolumePercent(80)
        shield.setBluetoothEarbudsConnected(true)
        shield.setEnvironment(PrivacyEnvironment.OFFICE_SHARED)
        assertEquals(80, shield.state.value.boseVolumePercent)
        assertFalse(shield.state.value.earbudsPromptVisible)
    }

    // -------------------- AuraPrivacyShield facade --------------------

    @Test
    fun initialFacadeStateHasNoIndicatorBanner() {
        val shield = AuraPrivacyShield()
        val state = shield.state.value
        assertFalse(state.indicator.bannerVisible)
        assertNull(state.indicator.hudBannerText)
        assertEquals(PrivacyIndicatorColor.NONE, state.indicator.indicatorColor)
        assertTrue(state.auditLog.isEmpty())
    }

    @Test
    fun microphoneActiveShowsAmberIndicatorAndBanner() {
        val shield = AuraPrivacyShield()
        assertTrue(shield.setMicrophoneActive(true))
        val indicator = shield.state.value.indicator
        assertTrue(indicator.microphoneInUse)
        assertTrue(indicator.bannerVisible)
        assertEquals(PrivacyIndicatorColor.AMBER, indicator.indicatorColor)
        assertEquals("Microphone in use", indicator.hudBannerText)
    }

    @Test
    fun cameraCaptureShowsGreenIndicatorAndBanner() {
        val shield = AuraPrivacyShield()
        val decision = shield.requestCameraCapture(request())
        assertTrue(decision.allowed)
        val state = shield.state.value
        assertTrue(state.indicator.cameraInUse)
        assertTrue(state.indicator.cameraPrivacyLedActive)
        assertTrue(state.indicator.bannerVisible)
        assertEquals(PrivacyIndicatorColor.GREEN, state.indicator.indicatorColor)
        assertEquals("Camera in use", state.indicator.hudBannerText)
        assertEquals(1, state.auditLog.size)
    }

    @Test
    fun microphoneAndCameraBothActiveShowGreenCombinedBanner() {
        val shield = AuraPrivacyShield()
        shield.setMicrophoneActive(true)
        shield.requestCameraCapture(request())
        val indicator = shield.state.value.indicator
        assertEquals(PrivacyIndicatorColor.GREEN, indicator.indicatorColor)
        assertEquals("Camera + microphone in use", indicator.hudBannerText)
        assertTrue(indicator.microphoneInUse)
        assertTrue(indicator.cameraInUse)
    }

    @Test
    fun hardwareMuteForcesMicrophoneOff() {
        val shield = AuraPrivacyShield()
        shield.setMicrophoneActive(true)
        shield.setMicrophoneHardwareMuted(true)
        val state = shield.state.value
        assertTrue(state.indicator.microphoneHardwareMuted)
        assertFalse(state.indicator.microphoneInUse)
        assertFalse(state.indicator.bannerVisible)
    }

    @Test
    fun hardwareMutedMicrophoneRejectsActivation() {
        val shield = AuraPrivacyShield()
        shield.setMicrophoneHardwareMuted(true)
        assertFalse(shield.setMicrophoneActive(true))
        assertFalse(shield.state.value.indicator.microphoneInUse)
    }

    @Test
    fun unmutingDoesNotReactivateMicrophoneAutomatically() {
        val shield = AuraPrivacyShield()
        shield.setMicrophoneActive(true)
        shield.setMicrophoneHardwareMuted(true)
        shield.setMicrophoneHardwareMuted(false)
        val indicator = shield.state.value.indicator
        assertFalse(indicator.microphoneHardwareMuted)
        assertFalse(indicator.microphoneInUse)
        assertEquals(PrivacyIndicatorColor.NONE, indicator.indicatorColor)
    }

    @Test
    fun microphoneWorksAgainAfterUnmuteAndNewActivation() {
        val shield = AuraPrivacyShield()
        shield.setMicrophoneHardwareMuted(true)
        shield.setMicrophoneHardwareMuted(false)
        assertTrue(shield.setMicrophoneActive(true))
        assertTrue(shield.state.value.indicator.microphoneInUse)
    }

    @Test
    fun deniedCameraCaptureDoesNotShowCameraIndicator() {
        val shield = AuraPrivacyShield()
        shield.setCameraPrivacyShutterEngaged(true)
        val decision = shield.requestCameraCapture(request())
        assertFalse(decision.allowed)
        assertFalse(shield.state.value.indicator.cameraInUse)
        assertFalse(shield.state.value.indicator.bannerVisible)
        assertEquals(1, shield.state.value.auditLog.size)
    }

    @Test
    fun releasingLeaseThroughFacadeUpdatesIndicator() {
        val shield = AuraPrivacyShield()
        val decision = shield.requestCameraCapture(request())
        assertTrue(shield.releaseCameraFrameLease(decision.frameLeaseId!!))
        val state = shield.state.value
        assertFalse(state.indicator.cameraInUse)
        assertFalse(state.camera.privacyLedActive)
        assertFalse(state.indicator.bannerVisible)
    }

    @Test
    fun cameraShutterStatePropagatesToIndicator() {
        val shield = AuraPrivacyShield()
        shield.setCameraPrivacyShutterEngaged(true)
        assertTrue(shield.state.value.indicator.privacyShutterEngaged)
    }

    @Test
    fun cameraLedFaultPropagatesToIndicator() {
        val shield = AuraPrivacyShield()
        shield.setCameraLedSelfCheckFault(true)
        assertTrue(shield.state.value.indicator.cameraLedFault)
    }

    @Test
    fun sessionConsentDelegatesThroughFacade() {
        val shield = AuraPrivacyShield()
        val req = request(consent = CaptureConsent.SESSION_GRANTED)
        assertFalse(shield.requestCameraCapture(req).allowed)
        shield.grantCameraSessionConsent()
        assertTrue(shield.requestCameraCapture(req).allowed)
        shield.revokeCameraSessionConsent()
        assertFalse(shield.requestCameraCapture(req).allowed)
    }

    @Test
    fun publicEnvironmentDelegatesThroughFacade() {
        val shield = AuraPrivacyShield()
        shield.setBoseVolumePercent(80)
        shield.setEnvironment(PrivacyEnvironment.PUBLIC_TRANSIT)
        val state = shield.state.value
        assertEquals(PrivacyEnvironment.PUBLIC_TRANSIT, state.publicSpace.environment)
        assertEquals(55, state.publicSpace.boseVolumePercent)
        assertFalse(state.publicSpace.screenMirroringAllowed)
        assertFalse(state.publicSpace.notificationPreviewsAllowed)
    }

    @Test
    fun panicBlackoutDelegatesThroughFacade() {
        val shield = AuraPrivacyShield()
        shield.triggerPanicBlackout()
        assertTrue(shield.state.value.publicSpace.panicBlackoutActive)
        assertFalse(shield.state.value.publicSpace.sensitivePanelsVisible)
        shield.clearPanicBlackout()
        assertFalse(shield.state.value.publicSpace.panicBlackoutActive)
        assertTrue(shield.state.value.publicSpace.sensitivePanelsVisible)
    }

    @Test
    fun earbudsDelegationAllowsHigherPublicVolume() {
        val shield = AuraPrivacyShield()
        shield.setEnvironment(PrivacyEnvironment.OFFICE_SHARED)
        shield.setBluetoothEarbudsConnected(true)
        assertEquals(88, shield.setBoseVolumePercent(88))
        assertEquals(88, shield.state.value.publicSpace.boseVolumePercent)
    }

    @Test
    fun mirroringDelegationRespectsPublicMode() {
        val shield = AuraPrivacyShield()
        assertTrue(shield.requestScreenMirroring(true))
        shield.setEnvironment(PrivacyEnvironment.PUBLIC_TRANSIT)
        assertFalse(shield.requestScreenMirroring(true))
        assertFalse(shield.state.value.publicSpace.screenMirroringAllowed)
    }

    @Test
    fun notificationDelegationRespectsPublicMode() {
        val shield = AuraPrivacyShield()
        shield.setEnvironment(PrivacyEnvironment.OFFICE_SHARED)
        assertFalse(shield.requestNotificationPreviews(true))
        assertFalse(shield.state.value.publicSpace.notificationPreviewsAllowed)
    }

    @Test
    fun facadeStateFlowEmitsSynchronouslyOnUpdates() = runBlocking {
        val shield = AuraPrivacyShield()
        shield.setMicrophoneActive(true)
        val state = shield.state.first()
        assertTrue(state.indicator.microphoneInUse)
        assertEquals(PrivacyIndicatorColor.AMBER, state.indicator.indicatorColor)
    }

    @Test
    fun purgeDelegationFreesExpiredFramesAndClearsIndicator() {
        val clock = FakeClock(nowMs = 1_000L)
        val shield = AuraPrivacyShield(now = clock.reader(), ephemeralFrameTtlMs = 2_000L)
        val decision = shield.requestCameraCapture(request())
        assertTrue(decision.allowed)
        assertEquals(0, shield.purgeExpiredCameraFrames(2_500L))
        assertEquals(1, shield.purgeExpiredCameraFrames(3_000L))
        assertFalse(shield.state.value.indicator.cameraInUse)
        assertFalse(shield.state.value.camera.privacyLedActive)
    }

    @Test
    fun microphoneOffReturnsIndicatorToNone() {
        val shield = AuraPrivacyShield()
        shield.setMicrophoneActive(true)
        assertTrue(shield.setMicrophoneActive(false))
        val indicator = shield.state.value.indicator
        assertFalse(indicator.microphoneInUse)
        assertFalse(indicator.bannerVisible)
        assertEquals(PrivacyIndicatorColor.NONE, indicator.indicatorColor)
    }
}
