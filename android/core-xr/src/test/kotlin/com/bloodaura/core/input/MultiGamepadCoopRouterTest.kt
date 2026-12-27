package com.bloodaura.core.input

import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiGamepadCoopRouterTest {

    // ── Helpers ───────────────────────────────────────────────────────────

    private fun passthroughConfig(
        radialDeadzone: Float = 0f,
        axialDeadzone: Float = 0f,
        outerDeadzone: Float = 1f,
        curve: ResponseCurve = ResponseCurve.LINEAR,
        exponent: Float = 2f,
        hairThreshold: Float = 0.08f,
        releaseThreshold: Float = 0.04f,
    ) = InputNormalizationConfig(
        radialDeadzone = radialDeadzone,
        axialDeadzone = axialDeadzone,
        outerDeadzone = outerDeadzone,
        responseCurve = curve,
        exponentialExponent = exponent,
        triggerHairThreshold = hairThreshold,
        triggerReleaseThreshold = releaseThreshold,
    )

    private fun focusedRouter(
        config: InputNormalizationConfig = passthroughConfig(),
        graceMillis: Long = 30_000L,
        windowId: String = "game-window",
    ): MultiGamepadCoopRouter {
        val router = MultiGamepadCoopRouter(config, graceMillis)
        router.setFocusedWindow(windowId)
        return router
    }

    private fun axisRouter(
        config: InputNormalizationConfig = passthroughConfig(),
    ): MultiGamepadCoopRouter {
        val router = focusedRouter(config)
        assertEquals(
            CoopPlayerSlot.P1,
            router.connectController(
                deviceId = "pad",
                vendorId = GamepadDetector.SONY_VENDOR_ID,
                productId = GamepadDetector.DUALSENSE_PRODUCT_ID,
            ),
        )
        return router
    }

    private fun connectDualSense(
        router: MultiGamepadCoopRouter,
        id: String,
        timestampMillis: Long = 0L,
    ): CoopPlayerSlot? = router.connectController(
        deviceId = id,
        vendorId = GamepadDetector.SONY_VENDOR_ID,
        productId = GamepadDetector.DUALSENSE_PRODUCT_ID,
        timestampMillis = timestampMillis,
    )

    private fun connectJoyCon(
        router: MultiGamepadCoopRouter,
        id: String,
        left: Boolean,
        timestampMillis: Long = 0L,
    ): CoopPlayerSlot? = router.connectController(
        deviceId = id,
        vendorId = GamepadDetector.NINTENDO_VENDOR_ID,
        productId = if (left) {
            GamepadDetector.JOYCON_LEFT_PRODUCT_ID
        } else {
            GamepadDetector.JOYCON_RIGHT_PRODUCT_ID
        },
        timestampMillis = timestampMillis,
    )

    private fun button(
        router: MultiGamepadCoopRouter,
        id: String,
        button: GamepadButton,
        pressed: Boolean,
        timestampMillis: Long = 0L,
    ): RoutedGamepadEvent? = router.routeInput(
        id,
        GamepadInputEvent.Button(button, pressed, timestampMillis),
    )

    private fun axis(
        router: MultiGamepadCoopRouter,
        id: String,
        axis: GamepadAxis,
        value: Float,
        timestampMillis: Long = 0L,
    ): RoutedGamepadEvent? = router.routeInput(
        id,
        GamepadInputEvent.Axis(axis, value, timestampMillis),
    )

    private fun normalizedValue(event: RoutedGamepadEvent?): Float {
        assertNotNull(event)
        val normalized = event!!.event
        assertTrue(normalized is NormalizedGamepadInput.Axis)
        return (normalized as NormalizedGamepadInput.Axis).value
    }

    private fun assertClose(expected: Float, actual: Float, delta: Float = 1e-4f) {
        assertEquals(expected, actual, delta)
    }

    // ── VID/PID + Bluetooth detection ─────────────────────────────────────

    @Test
    fun detect_dualsenseByUsbVidPid() {
        assertEquals(
            GamepadModel.SONY_DUALSENSE,
            GamepadDetector.detect(
                GamepadDetector.SONY_VENDOR_ID,
                GamepadDetector.DUALSENSE_PRODUCT_ID,
            ),
        )
        assertEquals(
            GamepadModel.SONY_DUALSENSE,
            GamepadDetector.detect(GamepadDetector.SONY_VENDOR_ID, 0x0DF2),
        )
    }

    @Test
    fun detect_dualshock4ByUsbVidPid() {
        assertEquals(
            GamepadModel.SONY_DUALSHOCK_4,
            GamepadDetector.detect(
                GamepadDetector.SONY_VENDOR_ID,
                GamepadDetector.DUALSHOCK4_PRODUCT_ID,
            ),
        )
        assertEquals(
            GamepadModel.SONY_DUALSHOCK_4,
            GamepadDetector.detect(
                GamepadDetector.SONY_VENDOR_ID,
                GamepadDetector.DUALSHOCK4_V2_PRODUCT_ID,
            ),
        )
        assertEquals(
            GamepadModel.SONY_DUALSHOCK_4,
            GamepadDetector.detect(GamepadDetector.SONY_VENDOR_ID, 0x05C5),
        )
    }

    @Test
    fun detect_xboxWirelessAndEliteByUsbVidPid() {
        assertEquals(
            GamepadModel.XBOX_WIRELESS_CONTROLLER,
            GamepadDetector.detect(GamepadDetector.MICROSOFT_VENDOR_ID, 0x0B12),
        )
        assertEquals(
            GamepadModel.XBOX_WIRELESS_CONTROLLER,
            GamepadDetector.detect(GamepadDetector.MICROSOFT_VENDOR_ID, 0x0B20),
        )
        assertEquals(
            GamepadModel.XBOX_ELITE_SERIES_2,
            GamepadDetector.detect(GamepadDetector.MICROSOFT_VENDOR_ID, 0x0B00),
        )
        assertEquals(
            GamepadModel.XBOX_ELITE_SERIES_2,
            GamepadDetector.detect(GamepadDetector.MICROSOFT_VENDOR_ID, 0x0B22),
        )
    }

    @Test
    fun detect_switchProAndJoyConsByUsbVidPid() {
        assertEquals(
            GamepadModel.NINTENDO_SWITCH_PRO,
            GamepadDetector.detect(
                GamepadDetector.NINTENDO_VENDOR_ID,
                GamepadDetector.SWITCH_PRO_PRODUCT_ID,
            ),
        )
        assertEquals(
            GamepadModel.NINTENDO_JOYCON_LEFT,
            GamepadDetector.detect(
                GamepadDetector.NINTENDO_VENDOR_ID,
                GamepadDetector.JOYCON_LEFT_PRODUCT_ID,
            ),
        )
        assertEquals(
            GamepadModel.NINTENDO_JOYCON_RIGHT,
            GamepadDetector.detect(
                GamepadDetector.NINTENDO_VENDOR_ID,
                GamepadDetector.JOYCON_RIGHT_PRODUCT_ID,
            ),
        )
    }

    @Test
    fun detect_eightBitDoProAndUltimateByUsbVidPid() {
        assertEquals(
            GamepadModel.EIGHTBITDO_PRO,
            GamepadDetector.detect(GamepadDetector.EIGHTBITDO_VENDOR_ID, 0x6001),
        )
        assertEquals(
            GamepadModel.EIGHTBITDO_ULTIMATE,
            GamepadDetector.detect(GamepadDetector.EIGHTBITDO_VENDOR_ID, 0x3106),
        )
    }

    @Test
    fun detect_steamDeckVirtualControllerByUsbVidPid() {
        assertEquals(
            GamepadModel.STEAM_DECK_VIRTUAL_CONTROLLER,
            GamepadDetector.detect(
                GamepadDetector.VALVE_VENDOR_ID,
                GamepadDetector.STEAM_DECK_VIRTUAL_PRODUCT_ID,
            ),
        )
        assertEquals(
            GamepadModel.STEAM_DECK_VIRTUAL_CONTROLLER,
            GamepadDetector.detect(GamepadDetector.VALVE_VENDOR_ID, 0x1205),
        )
    }

    @Test
    fun detect_unknownHardwareFallsBackToGenericHid() {
        assertEquals(
            GamepadModel.GENERIC_HID,
            GamepadDetector.detect(0x1234, 0x5678),
        )
        assertEquals(GamepadModel.GENERIC_HID, GamepadDetector.detect())
        assertEquals(
            GamepadModel.GENERIC_HID,
            GamepadDetector.detect(bluetoothName = "Random BT Pad"),
        )
        // Known vendor with an unrecognized PID and no name is still generic.
        assertEquals(
            GamepadModel.GENERIC_HID,
            GamepadDetector.detect(GamepadDetector.SONY_VENDOR_ID, 0x9999),
        )
    }

    @Test
    fun detect_bluetoothNameSonyControllers() {
        assertEquals(
            GamepadModel.SONY_DUALSENSE,
            GamepadDetector.detect(bluetoothName = "DualSense Wireless Controller"),
        )
        assertEquals(
            GamepadModel.SONY_DUALSHOCK_4,
            GamepadDetector.detect(bluetoothName = "Wireless Controller"),
        )
        assertEquals(
            GamepadModel.SONY_DUALSHOCK_4,
            GamepadDetector.detect(bluetoothName = "DualShock 4"),
        )
    }

    @Test
    fun detect_bluetoothNameXboxControllers() {
        assertEquals(
            GamepadModel.XBOX_WIRELESS_CONTROLLER,
            GamepadDetector.detect(bluetoothName = "Xbox Wireless Controller"),
        )
        assertEquals(
            GamepadModel.XBOX_ELITE_SERIES_2,
            GamepadDetector.detect(bluetoothName = "Xbox Elite Wireless Controller Series 2"),
        )
    }

    @Test
    fun detect_bluetoothNameNintendoControllers() {
        assertEquals(
            GamepadModel.NINTENDO_SWITCH_PRO,
            GamepadDetector.detect(bluetoothName = "Nintendo Switch Pro Controller"),
        )
        assertEquals(
            GamepadModel.NINTENDO_JOYCON_LEFT,
            GamepadDetector.detect(bluetoothName = "Joy-Con (L)"),
        )
        assertEquals(
            GamepadModel.NINTENDO_JOYCON_RIGHT,
            GamepadDetector.detect(bluetoothName = "Joy-Con (R)"),
        )
    }

    @Test
    fun detect_bluetoothNameEightBitDoAndSteamDeck() {
        assertEquals(
            GamepadModel.EIGHTBITDO_PRO,
            GamepadDetector.detect(bluetoothName = "8BitDo Pro 2"),
        )
        assertEquals(
            GamepadModel.EIGHTBITDO_ULTIMATE,
            GamepadDetector.detect(bluetoothName = "8BitDo Ultimate Wireless Controller"),
        )
        assertEquals(
            GamepadModel.STEAM_DECK_VIRTUAL_CONTROLLER,
            GamepadDetector.detect(bluetoothName = "Steam Deck Virtual Controller"),
        )
    }

    @Test
    fun detect_usbVidPidTakesPriorityOverBluetoothName() {
        assertEquals(
            GamepadModel.NINTENDO_SWITCH_PRO,
            GamepadDetector.detect(
                vendorId = GamepadDetector.NINTENDO_VENDOR_ID,
                productId = GamepadDetector.SWITCH_PRO_PRODUCT_ID,
                bluetoothName = "DualSense Wireless Controller",
            ),
        )
        assertEquals(
            GamepadModel.SONY_DUALSENSE,
            GamepadDetector.detect(
                GamepadHardwareInfo(
                    vendorId = GamepadDetector.SONY_VENDOR_ID,
                    productId = GamepadDetector.DUALSENSE_PRODUCT_ID,
                    bluetoothName = "8BitDo Ultimate",
                ),
            ),
        )
    }

    @Test
    fun detect_layoutsMatchControllerFamilies() {
        assertEquals(
            GamepadLayout.JOYCON_SIDEWAYS_MINI,
            GamepadDetector.layoutFor(GamepadModel.NINTENDO_JOYCON_LEFT),
        )
        assertEquals(
            GamepadLayout.JOYCON_SIDEWAYS_MINI,
            GamepadDetector.layoutFor(GamepadModel.NINTENDO_JOYCON_RIGHT),
        )
        assertEquals(
            GamepadLayout.JOYCON_PAIR_TWIN_STICK,
            GamepadDetector.layoutFor(GamepadModel.NINTENDO_JOYCON_PAIR),
        )
        assertTrue(GamepadDetector.layoutFor(GamepadModel.SONY_DUALSENSE).hasFullTwinStickLayout)
        assertTrue(
            GamepadDetector.layoutFor(GamepadModel.XBOX_ELITE_SERIES_2).hasFullTwinStickLayout,
        )
        assertTrue(
            GamepadDetector.layoutFor(GamepadModel.STEAM_DECK_VIRTUAL_CONTROLLER)
                .hasFullTwinStickLayout,
        )
        assertFalse(
            GamepadDetector.layoutFor(GamepadModel.NINTENDO_JOYCON_LEFT).hasFullTwinStickLayout,
        )
        assertEquals(GamepadLayout.valueOf("GENERIC_TWIN_STICK"), GamepadDetector.layoutFor(GamepadModel.GENERIC_HID))
    }

    // ── Slot assignment, reconnection memory, grace pause, swap ───────────

    @Test
    fun connect_assignsUpToFourPlayersDeterministically() {
        val router = focusedRouter()
        assertEquals(CoopPlayerSlot.P1, connectDualSense(router, "pad-1"))
        assertEquals(CoopPlayerSlot.P2, connectDualSense(router, "pad-2"))
        assertEquals(CoopPlayerSlot.P3, connectDualSense(router, "pad-3"))
        assertEquals(CoopPlayerSlot.P4, connectDualSense(router, "pad-4"))
        val state = router.state.value
        assertEquals(4, state.assignedPlayerCount)
        assertEquals(4, state.connectedControllerCount)
        assertEquals(CoopPlayerSlot.P1, state.slots[CoopPlayerSlot.P1]!!.slot)
        assertEquals(listOf("pad-1"), state.slots[CoopPlayerSlot.P1]!!.physicalDeviceIds)
        assertEquals("pad-4", state.slots[CoopPlayerSlot.P4]!!.physicalDeviceIds.single())
    }

    @Test
    fun connect_rejectsFifthControllerWithoutMutatingState() {
        val router = focusedRouter()
        for (i in 1..4) assertEquals(CoopPlayerSlot.fromNumber(i), connectDualSense(router, "pad-$i"))
        assertNull(connectDualSense(router, "pad-5"))
        val state = router.state.value
        assertEquals(4, state.assignedPlayerCount)
        assertEquals(4, state.connectedControllerCount)
        assertNull(state.controllers["pad-5"])
        assertNull(router.routeInput("pad-5", GamepadInputEvent.Button(GamepadButton.A, true)))
    }

    @Test
    fun connect_existingConnectedDeviceIsIdempotent() {
        val router = focusedRouter()
        assertEquals(CoopPlayerSlot.P1, connectDualSense(router, "pad-1"))
        assertEquals(CoopPlayerSlot.P1, connectDualSense(router, "pad-1"))
        assertEquals(1, router.state.value.assignedPlayerCount)
        assertEquals(1, router.state.value.connectedControllerCount)
    }

    @Test
    fun connect_blankDeviceIdIsRejected() {
        val router = focusedRouter()
        assertNull(router.connectController("", vendorId = 1, productId = 2))
        assertNull(router.connectController("   ", vendorId = 1, productId = 2))
        assertEquals(0, router.state.value.assignedPlayerCount)
    }

    @Test
    fun disconnect_unknownControllerReturnsFalse() {
        val router = focusedRouter()
        assertFalse(router.disconnectController("missing", 100L))
        assertFalse(router.disconnectController("missing"))
    }

    @Test
    fun disconnect_freesSlotAndRaisesGracePauseNotification() {
        val router = focusedRouter()
        connectDualSense(router, "pad-1")
        connectDualSense(router, "pad-2")
        assertTrue(router.disconnectController("pad-2", 1000L))
        val state = router.state.value
        assertFalse(state.controllers["pad-2"]!!.connected)
        assertNull(state.slots[CoopPlayerSlot.P2])
        assertEquals(1, state.assignedPlayerCount)
        assertEquals(1, state.gracePauses.size)
        val notice = state.gracePauses.single()
        assertEquals("pad-2", notice.deviceId)
        assertEquals(CoopPlayerSlot.P2, notice.slot)
        assertEquals(1000L, notice.disconnectedAtMillis)
        assertEquals(31_000L, notice.graceDeadlineMillis)
        assertTrue(notice.message.contains("Player 2"))
        assertTrue(notice.message.contains("paused"))
        assertTrue(state.rememberedSlots["pad-2"] == CoopPlayerSlot.P2)
    }

    @Test
    fun reconnect_beforeGraceExpiryReclaimsPreviousSlotAndClearsNotice() {
        val router = focusedRouter()
        connectDualSense(router, "pad-1")
        connectDualSense(router, "pad-2")
        router.disconnectController("pad-2", 1000L)
        assertEquals(CoopPlayerSlot.P2, connectDualSense(router, "pad-2", timestampMillis = 5000L))
        val state = router.state.value
        assertEquals("pad-2", state.slots[CoopPlayerSlot.P2]!!.physicalDeviceIds.single())
        assertTrue(state.gracePauses.isEmpty())
        assertTrue(state.controllers["pad-2"]!!.connected)
        assertNotNull(button(router, "pad-2", GamepadButton.A, true))
    }

    @Test
    fun reconnect_afterGraceExpiryReclaimsRememberedSlotWhenStillFree() {
        val router = focusedRouter()
        connectDualSense(router, "pad-1")
        connectDualSense(router, "pad-2")
        router.disconnectController("pad-2", 1000L)
        assertTrue(router.expireGrace(31_000L))
        assertFalse(router.expireGrace(31_000L))
        assertTrue(router.state.value.gracePauses.isEmpty())
        assertEquals(CoopPlayerSlot.P2, connectDualSense(router, "pad-2", timestampMillis = 40_000L))
        assertEquals("pad-2", router.state.value.slots[CoopPlayerSlot.P2]!!.physicalDeviceIds.single())
    }

    @Test
    fun graceReservationPreventsNewControllerFromStealingSlotDuringGrace() {
        val router = focusedRouter()
        for (i in 1..4) connectDualSense(router, "pad-$i")
        router.disconnectController("pad-2", 1000L)
        assertNull(connectDualSense(router, "pad-new", timestampMillis = 2000L))
        assertEquals(3, router.state.value.assignedPlayerCount)
        assertTrue(router.state.value.gracePauses.any { it.deviceId == "pad-2" })
        assertTrue(router.expireGrace(31_000L))
        assertEquals(CoopPlayerSlot.P2, connectDualSense(router, "pad-new", timestampMillis = 32_000L))
        assertNull(connectDualSense(router, "pad-2", timestampMillis = 33_000L))
    }

    @Test
    fun newControllerAvoidsReservedSlotAndTakesLowestFreeSlot() {
        val router = focusedRouter()
        connectDualSense(router, "pad-1")
        connectDualSense(router, "pad-2")
        connectDualSense(router, "pad-3")
        router.disconnectController("pad-1", 1000L)
        assertEquals(CoopPlayerSlot.P4, connectDualSense(router, "pad-new", timestampMillis = 2000L))
        assertEquals(CoopPlayerSlot.P1, connectDualSense(router, "pad-1", timestampMillis = 3000L))
        assertEquals(4, router.state.value.assignedPlayerCount)
        assertTrue(router.state.value.gracePauses.isEmpty())
    }

    @Test
    fun reconnectAfterExpiryGetsNextFreeSlotIfMemorySlotWasTaken() {
        val router = focusedRouter()
        connectDualSense(router, "pad-1")
        connectDualSense(router, "pad-2")
        connectDualSense(router, "pad-3")
        router.disconnectController("pad-1", 1000L)
        assertTrue(router.expireGrace(31_000L))
        assertEquals(CoopPlayerSlot.P1, connectDualSense(router, "pad-new", timestampMillis = 32_000L))
        // P4 is the only free slot; pad-1 cannot reclaim P1 because pad-new took it.
        assertEquals(CoopPlayerSlot.P4, connectDualSense(router, "pad-1", timestampMillis = 33_000L))
        assertTrue(router.state.value.rememberedSlots["pad-1"] == CoopPlayerSlot.P4)
    }

    @Test
    fun tickAliasExpiresGrace() {
        val router = focusedRouter()
        connectDualSense(router, "pad-1")
        router.disconnectController("pad-1", 0L)
        assertEquals(1, router.state.value.gracePauses.size)
        assertFalse(router.tick(29_999L))
        assertTrue(router.tick(30_000L))
        assertTrue(router.state.value.gracePauses.isEmpty())
    }

    @Test
    fun swapSlots_exchangesControllersAndUpdatesReconnectMemory() {
        val router = focusedRouter()
        connectDualSense(router, "pad-1")
        connectDualSense(router, "pad-2")
        assertTrue(router.swapSlots(CoopPlayerSlot.P1, CoopPlayerSlot.P2))
        var state = router.state.value
        assertEquals("pad-2", state.slots[CoopPlayerSlot.P1]!!.physicalDeviceIds.single())
        assertEquals("pad-1", state.slots[CoopPlayerSlot.P2]!!.physicalDeviceIds.single())
        assertEquals(CoopPlayerSlot.P2, state.controllers["pad-1"]!!.slot)
        assertEquals(CoopPlayerSlot.P1, state.controllers["pad-2"]!!.slot)
        assertEquals(CoopPlayerSlot.P2, state.rememberedSlots["pad-1"])
        assertEquals(CoopPlayerSlot.P1, state.rememberedSlots["pad-2"])

        router.disconnectController("pad-1", 1000L)
        assertEquals(CoopPlayerSlot.P2, connectDualSense(router, "pad-1", timestampMillis = 2000L))
        state = router.state.value
        assertEquals("pad-1", state.slots[CoopPlayerSlot.P2]!!.physicalDeviceIds.single())
    }

    @Test
    fun swapSlots_withEmptySlotMovesAssignment() {
        val router = focusedRouter()
        connectDualSense(router, "pad-1")
        connectDualSense(router, "pad-2")
        assertTrue(router.swapSlots(CoopPlayerSlot.P2, CoopPlayerSlot.P4))
        val state = router.state.value
        assertNull(state.slots[CoopPlayerSlot.P2])
        assertEquals("pad-2", state.slots[CoopPlayerSlot.P4]!!.physicalDeviceIds.single())
        assertEquals(CoopPlayerSlot.P4, state.controllers["pad-2"]!!.slot)
        assertEquals(CoopPlayerSlot.P4, state.rememberedSlots["pad-2"])
    }

    @Test
    fun swapSlots_rejectsSameOrBothEmpty() {
        val router = focusedRouter()
        connectDualSense(router, "pad-1")
        assertFalse(router.swapSlots(CoopPlayerSlot.P1, CoopPlayerSlot.P1))
        assertFalse(router.swapSlots(CoopPlayerSlot.P2, CoopPlayerSlot.P3))
        assertEquals(1, router.state.value.assignedPlayerCount)
    }

    @Test
    fun swapSlots_clearsGraceReservationOnTouchedSlots() {
        val router = focusedRouter()
        connectDualSense(router, "pad-1")
        connectDualSense(router, "pad-2")
        router.disconnectController("pad-2", 1000L)
        assertTrue(router.swapSlots(CoopPlayerSlot.P1, CoopPlayerSlot.P2))
        val state = router.state.value
        assertTrue(state.gracePauses.isEmpty())
        assertEquals("pad-1", state.slots[CoopPlayerSlot.P2]!!.physicalDeviceIds.single())
        assertNull(state.slots[CoopPlayerSlot.P1])
    }

    // ── Joy-Con pairing / splitting ───────────────────────────────────────

    @Test
    fun pairJoyCons_mergesIntoOneVirtualSlotAndFreesSecondSlot() {
        val router = focusedRouter()
        assertEquals(CoopPlayerSlot.P1, connectJoyCon(router, "joyL", left = true))
        assertEquals(CoopPlayerSlot.P2, connectJoyCon(router, "joyR", left = false))
        val pairId = router.pairJoyCons("joyL", "joyR")
        assertEquals("joycon-pair:joyL+joyR", pairId)
        val state = router.state.value
        assertEquals(1, state.assignedPlayerCount)
        val assignment = state.slots[CoopPlayerSlot.P1]!!
        assertEquals(GamepadModel.NINTENDO_JOYCON_PAIR, assignment.model)
        assertEquals(GamepadLayout.JOYCON_PAIR_TWIN_STICK, assignment.layout)
        assertEquals(listOf("joyL", "joyR"), assignment.physicalDeviceIds)
        assertEquals(pairId, assignment.virtualDeviceId)
        assertNull(state.slots[CoopPlayerSlot.P2])
        val pair = state.joyConPairs[pairId]!!
        assertEquals("joyL", pair.leftDeviceId)
        assertEquals("joyR", pair.rightDeviceId)
        assertEquals(CoopPlayerSlot.P1, pair.slot)
        assertTrue(pair.active)
        assertEquals(pairId, state.controllers["joyL"]!!.virtualDeviceId)
        assertEquals(pairId, state.controllers["joyR"]!!.virtualDeviceId)
    }

    @Test
    fun pairJoyCons_keepsLowerSlotWhenRightConnectedFirst() {
        val router = focusedRouter()
        assertEquals(CoopPlayerSlot.P1, connectJoyCon(router, "joyR", left = false))
        assertEquals(CoopPlayerSlot.P2, connectJoyCon(router, "joyL", left = true))
        assertNotNull(router.pairJoyCons("joyL", "joyR"))
        val state = router.state.value
        assertEquals(1, state.assignedPlayerCount)
        assertEquals(listOf("joyL", "joyR"), state.slots[CoopPlayerSlot.P1]!!.physicalDeviceIds)
        assertNull(state.slots[CoopPlayerSlot.P2])
        assertEquals(CoopPlayerSlot.P1, state.controllers["joyL"]!!.slot)
        assertEquals(CoopPlayerSlot.P1, state.controllers["joyR"]!!.slot)
    }

    @Test
    fun pairJoyCons_rejectsNonJoyConOrWrongSideModels() {
        val router = focusedRouter()
        connectDualSense(router, "sony")
        connectJoyCon(router, "joyL1", left = true)
        connectJoyCon(router, "joyL2", left = true)
        connectJoyCon(router, "joyR", left = false)
        assertNull(router.pairJoyCons("sony", "joyR"))
        assertNull(router.pairJoyCons("joyL1", "joyL2"))
        assertNull(router.pairJoyCons("joyR", "joyL1"))
        assertNull(router.pairJoyCons("joyL1", "joyL1"))
        assertTrue(router.state.value.joyConPairs.isEmpty())
    }

    @Test
    fun pairJoyCons_rejectsUnknownOrDisconnectedControllers() {
        val router = focusedRouter()
        connectJoyCon(router, "joyL", left = true)
        connectJoyCon(router, "joyR", left = false)
        assertNull(router.pairJoyCons("joyL", "missing"))
        assertNull(router.pairJoyCons("missing", "joyR"))
        router.disconnectController("joyR", 1000L)
        assertNull(router.pairJoyCons("joyL", "joyR"))
        assertTrue(router.state.value.joyConPairs.isEmpty())
    }

    @Test
    fun pairedJoyCons_routeTwinStickAxesToSharedVirtualSlot() {
        val router = focusedRouter()
        connectJoyCon(router, "joyL", left = true)
        connectJoyCon(router, "joyR", left = false)
        val pairId = router.pairJoyCons("joyL", "joyR")!!

        val leftEvent = axis(router, "joyL", GamepadAxis.LEFT_STICK_X, 0.75f)
        assertNotNull(leftEvent)
        assertEquals("joyL", leftEvent!!.deviceId)
        assertEquals(pairId, leftEvent.virtualDeviceId)
        assertEquals(CoopPlayerSlot.P1, leftEvent.slot)
        assertEquals(GamepadModel.NINTENDO_JOYCON_PAIR, leftEvent.model)
        assertEquals(GamepadLayout.JOYCON_PAIR_TWIN_STICK, leftEvent.layout)
        assertEquals("game-window", leftEvent.targetWindowId)
        assertClose(0.75f, normalizedValue(leftEvent))

        val rightEvent = axis(router, "joyR", GamepadAxis.RIGHT_STICK_X, -0.5f)
        assertNotNull(rightEvent)
        assertEquals(pairId, rightEvent!!.virtualDeviceId)
        assertEquals(CoopPlayerSlot.P1, rightEvent.slot)
        assertClose(-0.5f, normalizedValue(rightEvent))

        val snapshot = router.state.value.controllers["joyL"]!!.snapshot
        assertSame(snapshot, router.state.value.controllers["joyR"]!!.snapshot)
        assertClose(0.75f, snapshot.axis(GamepadAxis.LEFT_STICK_X))
        assertClose(-0.5f, snapshot.axis(GamepadAxis.RIGHT_STICK_X))
    }

    @Test
    fun pairedJoyCons_unionButtonsFromBothHalves() {
        val router = focusedRouter()
        connectJoyCon(router, "joyL", left = true)
        connectJoyCon(router, "joyR", left = false)
        router.pairJoyCons("joyL", "joyR")!!
        assertNotNull(button(router, "joyL", GamepadButton.SHARE, true))
        assertNotNull(button(router, "joyR", GamepadButton.A, true))
        val snapshot = router.state.value.controllers["joyR"]!!.snapshot
        assertTrue(snapshot.isPressed(GamepadButton.SHARE))
        assertTrue(snapshot.isPressed(GamepadButton.A))
        assertFalse(snapshot.isPressed(GamepadButton.B))
        assertNotNull(button(router, "joyL", GamepadButton.SHARE, false))
        assertFalse(snapshot.isPressed(GamepadButton.SHARE))
    }

    @Test
    fun pairedJoyCons_rejectsAxesOwnedByOppositeHalf() {
        val router = focusedRouter()
        connectJoyCon(router, "joyL", left = true)
        connectJoyCon(router, "joyR", left = false)
        router.pairJoyCons("joyL", "joyR")!!
        assertNull(axis(router, "joyL", GamepadAxis.RIGHT_STICK_X, 0.8f))
        assertNull(axis(router, "joyL", GamepadAxis.RIGHT_TRIGGER, 0.8f))
        assertNull(axis(router, "joyR", GamepadAxis.LEFT_STICK_Y, 0.8f))
        assertNull(axis(router, "joyR", GamepadAxis.LEFT_TRIGGER, 0.8f))
        assertNotNull(axis(router, "joyL", GamepadAxis.LEFT_TRIGGER, 0.5f))
        assertNotNull(axis(router, "joyR", GamepadAxis.RIGHT_TRIGGER, 0.5f))
        val snapshot = router.state.value.controllers["joyL"]!!.snapshot
        assertClose(0f, snapshot.axis(GamepadAxis.RIGHT_STICK_X))
    }

    @Test
    fun splitJoyCons_returnsTwoSidewaysMiniControllers() {
        val router = focusedRouter()
        connectJoyCon(router, "joyL", left = true)
        connectJoyCon(router, "joyR", left = false)
        val pairId = router.pairJoyCons("joyL", "joyR")!!
        val slots = router.splitJoyCons(pairId)
        assertEquals(listOf(CoopPlayerSlot.P1, CoopPlayerSlot.P2), slots)
        val state = router.state.value
        assertTrue(state.joyConPairs.isEmpty())
        assertEquals(2, state.assignedPlayerCount)
        val leftAssignment = state.slots[CoopPlayerSlot.P1]!!
        val rightAssignment = state.slots[CoopPlayerSlot.P2]!!
        assertEquals(GamepadModel.NINTENDO_JOYCON_LEFT, leftAssignment.model)
        assertEquals(GamepadModel.NINTENDO_JOYCON_RIGHT, rightAssignment.model)
        assertEquals(GamepadLayout.JOYCON_SIDEWAYS_MINI, leftAssignment.layout)
        assertEquals(GamepadLayout.JOYCON_SIDEWAYS_MINI, rightAssignment.layout)
        assertEquals("joyL", leftAssignment.physicalDeviceIds.single())
        assertEquals("joyR", rightAssignment.physicalDeviceIds.single())
        assertEquals(GamepadLayout.JOYCON_SIDEWAYS_MINI, state.controllers["joyL"]!!.layout)
        assertEquals(GamepadLayout.JOYCON_SIDEWAYS_MINI, state.controllers["joyR"]!!.layout)
        assertNull(state.controllers["joyL"]!!.pairedDeviceId)
        assertNull(state.controllers["joyR"]!!.pairedDeviceId)
    }

    @Test
    fun splitJoyCons_detachedControllersRouteIndependently() {
        val router = focusedRouter()
        connectJoyCon(router, "joyL", left = true)
        connectJoyCon(router, "joyR", left = false)
        router.pairJoyCons("joyL", "joyR")!!
        assertEquals(
            listOf(CoopPlayerSlot.P1, CoopPlayerSlot.P2),
            router.splitJoyCons("joyL", "joyR"),
        )
        val leftRouted = axis(router, "joyL", GamepadAxis.LEFT_STICK_Y, 0.6f)!!
        val rightRouted = axis(router, "joyR", GamepadAxis.RIGHT_STICK_X, -0.4f)!!
        assertEquals(CoopPlayerSlot.P1, leftRouted.slot)
        assertEquals(CoopPlayerSlot.P2, rightRouted.slot)
        assertEquals("joyL", leftRouted.virtualDeviceId)
        assertEquals("joyR", rightRouted.virtualDeviceId)
        assertClose(0.6f, normalizedValue(leftRouted))
        assertClose(-0.4f, normalizedValue(rightRouted))
        val leftSnapshot = router.state.value.controllers["joyL"]!!.snapshot
        val rightSnapshot = router.state.value.controllers["joyR"]!!.snapshot
        assertFalse(leftSnapshot === rightSnapshot)
        assertClose(0.6f, leftSnapshot.axis(GamepadAxis.LEFT_STICK_Y))
        assertClose(0f, leftSnapshot.axis(GamepadAxis.RIGHT_STICK_X))
        assertClose(-0.4f, rightSnapshot.axis(GamepadAxis.RIGHT_STICK_X))
    }

    @Test
    fun splitJoyCons_failsWhenNoFreeSlotExists() {
        val router = focusedRouter()
        connectJoyCon(router, "joyL", left = true)
        connectJoyCon(router, "joyR", left = false)
        router.pairJoyCons("joyL", "joyR")!!
        connectDualSense(router, "pad-2")
        connectDualSense(router, "pad-3")
        connectDualSense(router, "pad-4")
        assertTrue(router.splitJoyCons("joycon-pair:joyL+joyR").isEmpty())
        val state = router.state.value
        assertEquals(4, state.assignedPlayerCount)
        assertEquals(1, state.joyConPairs.size)
        assertTrue(state.joyConPairs.values.single().active)
        assertEquals(GamepadModel.NINTENDO_JOYCON_PAIR, state.slots[CoopPlayerSlot.P1]!!.model)
    }

    @Test
    fun splitJoyCons_unknownPairReturnsEmpty() {
        val router = focusedRouter()
        assertTrue(router.splitJoyCons("missing").isEmpty())
        connectDualSense(router, "pad-1")
        assertTrue(router.splitJoyCons("pad-1").isEmpty())
        assertTrue(router.splitJoyCons("joyL", "joyR").isEmpty())
    }

    @Test
    fun pairedJoyCons_disconnectAndReconnectRestoresPair() {
        val router = focusedRouter()
        connectJoyCon(router, "joyL", left = true)
        connectJoyCon(router, "joyR", left = false)
        val pairId = router.pairJoyCons("joyL", "joyR")!!
        assertTrue(router.disconnectController("joyR", 1000L))
        var state = router.state.value
        assertFalse(state.joyConPairs[pairId]!!.active)
        assertNull(state.slots[CoopPlayerSlot.P1])
        assertNull(axis(router, "joyL", GamepadAxis.LEFT_STICK_X, 0.5f))
        val notice = state.gracePauses.single()
        assertEquals(pairId, notice.virtualDeviceId)
        assertEquals(CoopPlayerSlot.P1, notice.slot)

        assertEquals(
            CoopPlayerSlot.P1,
            connectJoyCon(router, "joyR", left = false, timestampMillis = 2000L),
        )
        state = router.state.value
        assertTrue(state.joyConPairs[pairId]!!.active)
        assertTrue(state.gracePauses.isEmpty())
        assertEquals(listOf("joyL", "joyR"), state.slots[CoopPlayerSlot.P1]!!.physicalDeviceIds)
        assertNotNull(axis(router, "joyL", GamepadAxis.LEFT_STICK_X, 0.5f))
        assertNotNull(axis(router, "joyR", GamepadAxis.RIGHT_STICK_Y, 0.25f))
    }

    // ── Window routing modes ──────────────────────────────────────────────

    @Test
    fun allToFocusedGame_routesEveryPlayerToFocusedWindow() {
        val router = focusedRouter(windowId = "spatial-coop-window")
        connectDualSense(router, "pad-1")
        connectDualSense(router, "pad-2")
        connectDualSense(router, "pad-3")
        connectDualSense(router, "pad-4")
        val expected = listOf(
            "pad-1" to CoopPlayerSlot.P1,
            "pad-2" to CoopPlayerSlot.P2,
            "pad-3" to CoopPlayerSlot.P3,
            "pad-4" to CoopPlayerSlot.P4,
        )
        for ((id, slot) in expected) {
            val routed = button(router, id, GamepadButton.A, true)!!
            assertEquals(WindowRoutingMode.ALL_TO_FOCUSED_GAME, routed.routingMode)
            assertEquals("spatial-coop-window", routed.targetWindowId)
            assertEquals(slot, routed.slot)
        }
    }

    @Test
    fun allToFocusedGame_returnsNullWhenNoFocusedWindow() {
        val router = MultiGamepadCoopRouter(passthroughConfig())
        connectDualSense(router, "pad-1")
        assertNull(button(router, "pad-1", GamepadButton.A, true))
        router.setFocusedWindow("   ")
        assertNull(button(router, "pad-1", GamepadButton.A, true))
        router.setFocusedWindow("valid-window")
        assertNotNull(button(router, "pad-1", GamepadButton.A, true))
    }

    @Test
    fun perPlayerWindow_routesEachPlayerToOwnSplitScreenWindow() {
        val router = focusedRouter()
        connectDualSense(router, "pad-1")
        connectDualSense(router, "pad-2")
        router.setRoutingMode(WindowRoutingMode.PER_PLAYER_WINDOW)
        router.setPlayerWindow(CoopPlayerSlot.P1, "window-p1")
        router.setPlayerWindow(CoopPlayerSlot.P2, "window-p2")

        val routedP1 = button(router, "pad-1", GamepadButton.A, true)!!
        val routedP2 = axis(router, "pad-2", GamepadAxis.LEFT_STICK_X, 0.5f)!!
        assertEquals(WindowRoutingMode.PER_PLAYER_WINDOW, routedP1.routingMode)
        assertEquals("window-p1", routedP1.targetWindowId)
        assertEquals(CoopPlayerSlot.P1, routedP1.slot)
        assertEquals(WindowRoutingMode.PER_PLAYER_WINDOW, routedP2.routingMode)
        assertEquals("window-p2", routedP2.targetWindowId)
        assertEquals(CoopPlayerSlot.P2, routedP2.slot)
    }

    @Test
    fun perPlayerWindow_returnsNullForUnassignedPlayerWindow() {
        val router = focusedRouter()
        connectDualSense(router, "pad-1")
        connectDualSense(router, "pad-2")
        router.setRoutingMode(WindowRoutingMode.PER_PLAYER_WINDOW)
        router.setPlayerWindow(CoopPlayerSlot.P1, "window-p1")
        assertNotNull(button(router, "pad-1", GamepadButton.A, true))
        assertNull(button(router, "pad-2", GamepadButton.A, true))
        router.setPlayerWindow(CoopPlayerSlot.P2, "window-p2")
        assertNotNull(button(router, "pad-2", GamepadButton.A, true))
        router.setPlayerWindow(CoopPlayerSlot.P2, null)
        assertNull(button(router, "pad-2", GamepadButton.A, true))
    }

    @Test
    fun perPlayerWindow_clearingWindowsStopsRouting() {
        val router = focusedRouter()
        connectDualSense(router, "pad-1")
        router.setRoutingMode(WindowRoutingMode.PER_PLAYER_WINDOW)
        router.setPlayerWindow(CoopPlayerSlot.P1, "w1")
        assertNotNull(button(router, "pad-1", GamepadButton.A, true))
        router.clearPlayerWindows()
        assertNull(button(router, "pad-1", GamepadButton.A, true))
    }

    @Test
    fun hotseatPass_onlyActivePlayerRoutes() {
        val router = focusedRouter()
        connectDualSense(router, "pad-1")
        connectDualSense(router, "pad-2")
        router.setRoutingMode(WindowRoutingMode.HOTSEAT_PASS)
        assertEquals(CoopPlayerSlot.P1, router.state.value.hotseatActiveSlot)
        assertNotNull(button(router, "pad-1", GamepadButton.A, true))
        assertNull(button(router, "pad-2", GamepadButton.A, true))
        assertNotNull(router.advanceHotseatTurn())
        assertEquals(CoopPlayerSlot.P2, router.state.value.hotseatActiveSlot)
        assertNull(button(router, "pad-1", GamepadButton.A, true))
        val routed = button(router, "pad-2", GamepadButton.A, true)!!
        assertEquals(CoopPlayerSlot.P2, routed.slot)
        assertEquals(WindowRoutingMode.HOTSEAT_PASS, routed.routingMode)
    }

    @Test
    fun hotseatPass_rotationWrapsAndSkipsEmptySlots() {
        val router = focusedRouter()
        connectDualSense(router, "pad-1")
        connectDualSense(router, "pad-2")
        connectDualSense(router, "pad-3")
        connectDualSense(router, "pad-4")
        router.disconnectController("pad-2", 1000L)
        router.setRoutingMode(WindowRoutingMode.HOTSEAT_PASS)
        assertEquals(CoopPlayerSlot.P1, router.state.value.hotseatActiveSlot)
        assertEquals(CoopPlayerSlot.P3, router.advanceHotseatTurn())
        assertEquals(CoopPlayerSlot.P4, router.advanceHotseatTurn())
        assertEquals(CoopPlayerSlot.P1, router.advanceHotseatTurn())
    }

    @Test
    fun hotseatPass_disconnectActivePlayerAdvancesTurn() {
        val router = focusedRouter()
        connectDualSense(router, "pad-1")
        connectDualSense(router, "pad-2")
        router.setRoutingMode(WindowRoutingMode.HOTSEAT_PASS)
        assertTrue(router.disconnectController("pad-1", 1000L))
        assertEquals(CoopPlayerSlot.P2, router.state.value.hotseatActiveSlot)
        assertNotNull(button(router, "pad-2", GamepadButton.A, true))
    }

    @Test
    fun hotseatPass_manualActiveSlotValidation() {
        val router = focusedRouter()
        connectDualSense(router, "pad-1")
        connectDualSense(router, "pad-2")
        router.setRoutingMode(WindowRoutingMode.HOTSEAT_PASS)
        assertFalse(router.setHotseatActiveSlot(CoopPlayerSlot.P4))
        assertTrue(router.setHotseatActiveSlot(CoopPlayerSlot.P2))
        assertEquals(CoopPlayerSlot.P2, router.state.value.hotseatActiveSlot)
        assertTrue(router.setHotseatActiveSlot(null))
        assertNull(button(router, "pad-1", GamepadButton.A, true))
        assertNull(button(router, "pad-2", GamepadButton.A, true))
    }

    @Test
    fun hotseatPass_usesPlayerWindowThenFocusedWindowFallback() {
        val router = focusedRouter(windowId = "fallback-window")
        connectDualSense(router, "pad-1")
        router.setRoutingMode(WindowRoutingMode.HOTSEAT_PASS)
        assertEquals(
            "fallback-window",
            button(router, "pad-1", GamepadButton.A, true)!!.targetWindowId,
        )
        router.setPlayerWindow(CoopPlayerSlot.P1, "p1-turn-window")
        assertEquals(
            "p1-turn-window",
            button(router, "pad-1", GamepadButton.A, true)!!.targetWindowId,
        )
    }

    @Test
    fun hotseatPass_advanceWithNoPlayersReturnsNull() {
        val router = focusedRouter()
        router.setRoutingMode(WindowRoutingMode.HOTSEAT_PASS)
        assertNull(router.advanceHotseatTurn())
        assertNull(router.state.value.hotseatActiveSlot)
    }

    // ── Normalization: deadzones, curves, triggers ────────────────────────

    @Test
    fun radialDeadzone_zeroesStickInsideAndAtBoundary() {
        val router = axisRouter(passthroughConfig(radialDeadzone = 0.2f))
        assertClose(0f, normalizedValue(axis(router, "pad", GamepadAxis.LEFT_STICK_X, 0.1f)))
        assertClose(0f, normalizedValue(axis(router, "pad", GamepadAxis.LEFT_STICK_X, 0.2f)))
        val snapshot = router.state.value.controllers["pad"]!!.snapshot
        assertClose(0f, snapshot.axis(GamepadAxis.LEFT_STICK_X))
    }

    @Test
    fun radialDeadzone_rescalesOutsideDeadzone() {
        val router = axisRouter(passthroughConfig(radialDeadzone = 0.2f))
        assertClose(0.5f, normalizedValue(axis(router, "pad", GamepadAxis.LEFT_STICK_X, 0.6f)))
    }

    @Test
    fun radialDeadzone_handlesDiagonalMagnitudeAndOuterClamp() {
        val diagonalRouter = axisRouter(passthroughConfig(radialDeadzone = 0.2f))
        axis(diagonalRouter, "pad", GamepadAxis.LEFT_STICK_X, 0.5f)
        val diagonal = axis(diagonalRouter, "pad", GamepadAxis.LEFT_STICK_Y, 0.5f)!!
        val expected = ((sqrt(0.5f) - 0.2f) / 0.8f) * sqrt(0.5f)
        assertClose(expected, normalizedValue(diagonal))
        val snapshot = diagonalRouter.state.value.controllers["pad"]!!.snapshot
        assertClose(expected, snapshot.axis(GamepadAxis.LEFT_STICK_X))
        assertClose(expected, snapshot.axis(GamepadAxis.LEFT_STICK_Y))

        val clampedRouter = axisRouter(passthroughConfig())
        axis(clampedRouter, "pad", GamepadAxis.LEFT_STICK_X, 1f)
        val clamped = axis(clampedRouter, "pad", GamepadAxis.LEFT_STICK_Y, 1f)!!
        assertClose(1f / sqrt(2f), normalizedValue(clamped))
    }

    @Test
    fun axialDeadzone_zeroesSmallComponentAndRescales() {
        val router = axisRouter(passthroughConfig(axialDeadzone = 0.2f))
        assertClose(0f, normalizedValue(axis(router, "pad", GamepadAxis.LEFT_STICK_X, 0.1f)))
        assertClose(0.5f, normalizedValue(axis(router, "pad", GamepadAxis.LEFT_STICK_X, 0.6f)))
        assertClose(-0.5f, normalizedValue(axis(router, "pad", GamepadAxis.LEFT_STICK_X, -0.6f)))
    }

    @Test
    fun radialAndAxialDeadzonesCombinePerAxis() {
        val router = axisRouter(
            passthroughConfig(radialDeadzone = 0.2f, axialDeadzone = 0.2f),
        )
        axis(router, "pad", GamepadAxis.LEFT_STICK_X, 0.05f)
        val routed = axis(router, "pad", GamepadAxis.LEFT_STICK_Y, 0.5f)!!
        val snapshot = router.state.value.controllers["pad"]!!.snapshot
        assertClose(0f, snapshot.axis(GamepadAxis.LEFT_STICK_X))
        assertTrue(normalizedValue(routed) > 0.2f)
        assertTrue(normalizedValue(routed) < 0.3f)
    }

    @Test
    fun responseCurve_linearIsIdentityAfterDeadzone() {
        val router = axisRouter(passthroughConfig())
        assertClose(0.5f, normalizedValue(axis(router, "pad", GamepadAxis.LEFT_STICK_X, 0.5f)))
        assertClose(-0.5f, normalizedValue(axis(router, "pad", GamepadAxis.LEFT_STICK_X, -0.5f)))
        assertClose(1f, normalizedValue(axis(router, "pad", GamepadAxis.LEFT_STICK_X, 1f)))
    }

    @Test
    fun responseCurve_exponentialSquaresAndPreservesSign() {
        val router = axisRouter(passthroughConfig(curve = ResponseCurve.EXPONENTIAL))
        assertClose(0.25f, normalizedValue(axis(router, "pad", GamepadAxis.LEFT_STICK_X, 0.5f)))
        assertClose(-0.25f, normalizedValue(axis(router, "pad", GamepadAxis.LEFT_STICK_X, -0.5f)))
        assertClose(1f, normalizedValue(axis(router, "pad", GamepadAxis.LEFT_STICK_X, 1f)))
        assertClose(0f, normalizedValue(axis(router, "pad", GamepadAxis.LEFT_STICK_X, 0f)))
    }

    @Test
    fun responseCurve_exponentialRespectsCustomExponent() {
        val router = axisRouter(
            passthroughConfig(curve = ResponseCurve.EXPONENTIAL, exponent = 3f),
        )
        assertClose(0.125f, normalizedValue(axis(router, "pad", GamepadAxis.LEFT_STICK_X, 0.5f)))
        assertClose(-0.125f, normalizedValue(axis(router, "pad", GamepadAxis.LEFT_STICK_X, -0.5f)))
    }

    @Test
    fun responseCurve_sCurveSmoothstepValues() {
        val router = axisRouter(passthroughConfig(curve = ResponseCurve.S_CURVE))
        assertClose(0.15625f, normalizedValue(axis(router, "pad", GamepadAxis.LEFT_STICK_X, 0.25f)))
        assertClose(-0.15625f, normalizedValue(axis(router, "pad", GamepadAxis.LEFT_STICK_X, -0.25f)))
        assertClose(0.5f, normalizedValue(axis(router, "pad", GamepadAxis.LEFT_STICK_X, 0.5f)))
        assertClose(1f, normalizedValue(axis(router, "pad", GamepadAxis.LEFT_STICK_X, 1f)))
    }

    @Test
    fun normalization_appliesResponseCurveAfterDeadzoneRemoval() {
        val router = axisRouter(
            passthroughConfig(radialDeadzone = 0.2f, curve = ResponseCurve.EXPONENTIAL),
        )
        // 0.6 through radial 0.2 becomes 0.5, exponential squares to 0.25.
        assertClose(0.25f, normalizedValue(axis(router, "pad", GamepadAxis.LEFT_STICK_X, 0.6f)))
    }

    @Test
    fun GamepadNormalizer_directDeadzoneAndCurveMath() {
        val config = InputNormalizationConfig(
            radialDeadzone = 0.2f,
            axialDeadzone = 0f,
            responseCurve = ResponseCurve.LINEAR,
        )
        assertEquals(NormalizedStickPair(0f, 0f), GamepadNormalizer.normalizeStickPair(0.1f, 0f, config))
        val normalized = GamepadNormalizer.normalizeStickPair(0.6f, 0f, config)
        assertClose(0.5f, normalized.x)
        assertClose(0f, normalized.y)
        assertClose(0.5f, GamepadNormalizer.applyResponseCurve(0.5f, ResponseCurve.S_CURVE))
    }

    @Test
    fun trigger_hairThresholdBelowThresholdIsInactiveZero() {
        val router = axisRouter(passthroughConfig(hairThreshold = 0.1f, releaseThreshold = 0.05f))
        val routed = axis(router, "pad", GamepadAxis.LEFT_TRIGGER, 0.05f)!!
        assertClose(0f, normalizedValue(routed))
        val normalized = routed.event as NormalizedGamepadInput.Axis
        assertFalse(normalized.triggerHairActive)
        val snapshot = router.state.value.controllers["pad"]!!.snapshot
        assertFalse(snapshot.isTriggerHairActive(GamepadAxis.LEFT_TRIGGER))
        assertClose(0f, snapshot.axis(GamepadAxis.LEFT_TRIGGER))
    }

    @Test
    fun trigger_activatesAtHairThresholdAndRescalesOutput() {
        val router = axisRouter(passthroughConfig(hairThreshold = 0.1f, releaseThreshold = 0.05f))
        val atThreshold = axis(router, "pad", GamepadAxis.LEFT_TRIGGER, 0.1f)!!
        assertTrue((atThreshold.event as NormalizedGamepadInput.Axis).triggerHairActive)
        assertClose((0.1f - 0.05f) / 0.95f, normalizedValue(atThreshold))
        val half = axis(router, "pad", GamepadAxis.LEFT_TRIGGER, 0.5f)!!
        assertClose((0.5f - 0.05f) / 0.95f, normalizedValue(half))
        val full = axis(router, "pad", GamepadAxis.LEFT_TRIGGER, 1f)!!
        assertClose(1f, normalizedValue(full))
    }

    @Test
    fun trigger_hysteresisKeepsActiveBetweenReleaseAndHairThreshold() {
        val router = axisRouter(passthroughConfig(hairThreshold = 0.1f, releaseThreshold = 0.05f))
        val active = axis(router, "pad", GamepadAxis.LEFT_TRIGGER, 0.2f)!!
        assertTrue((active.event as NormalizedGamepadInput.Axis).triggerHairActive)
        // Above release (0.05) but below hair (0.1): stays active.
        val held = axis(router, "pad", GamepadAxis.LEFT_TRIGGER, 0.06f)!!
        assertTrue((held.event as NormalizedGamepadInput.Axis).triggerHairActive)
        assertClose((0.06f - 0.05f) / 0.95f, normalizedValue(held))
        val snapshot = router.state.value.controllers["pad"]!!.snapshot
        assertTrue(snapshot.isTriggerHairActive(GamepadAxis.LEFT_TRIGGER))
    }

    @Test
    fun trigger_releasesBelowReleaseThresholdAndResetsOutput() {
        val router = axisRouter(passthroughConfig(hairThreshold = 0.1f, releaseThreshold = 0.05f))
        axis(router, "pad", GamepadAxis.LEFT_TRIGGER, 0.4f)
        val released = axis(router, "pad", GamepadAxis.LEFT_TRIGGER, 0.04f)!!
        assertFalse((released.event as NormalizedGamepadInput.Axis).triggerHairActive)
        assertClose(0f, normalizedValue(released))
        val snapshot = router.state.value.controllers["pad"]!!.snapshot
        assertFalse(snapshot.isTriggerHairActive(GamepadAxis.LEFT_TRIGGER))
        assertClose(0f, snapshot.axis(GamepadAxis.LEFT_TRIGGER))
    }

    @Test
    fun trigger_clampsOutOfRangeValuesAndKeepsSidesIndependent() {
        val router = axisRouter(passthroughConfig(hairThreshold = 0.1f, releaseThreshold = 0.05f))
        assertClose(0f, normalizedValue(axis(router, "pad", GamepadAxis.LEFT_TRIGGER, -0.5f)))
        assertClose(1f, normalizedValue(axis(router, "pad", GamepadAxis.LEFT_TRIGGER, 1.5f)))
        val rightBelow = axis(router, "pad", GamepadAxis.RIGHT_TRIGGER, 0.05f)!!
        assertClose(0f, normalizedValue(rightBelow))
        val snapshot = router.state.value.controllers["pad"]!!.snapshot
        assertTrue(snapshot.isTriggerHairActive(GamepadAxis.LEFT_TRIGGER))
        assertFalse(snapshot.isTriggerHairActive(GamepadAxis.RIGHT_TRIGGER))
    }

    @Test
    fun trigger_responseCurveAppliesToRemappedTrigger() {
        val router = axisRouter(
            passthroughConfig(
                hairThreshold = 0.1f,
                releaseThreshold = 0.05f,
                curve = ResponseCurve.EXPONENTIAL,
            ),
        )
        val routed = axis(router, "pad", GamepadAxis.LEFT_TRIGGER, 0.5f)!!
        val remapped = (0.5f - 0.05f) / 0.95f
        assertClose(remapped * remapped, normalizedValue(routed))
    }

    // ── Snapshots, zero-allocation updates, polling estimator ─────────────

    @Test
    fun buttonSnapshot_tracksPressAndRelease() {
        val router = axisRouter()
        val routedDown = button(router, "pad", GamepadButton.A, true)!!
        assertEquals(
            NormalizedGamepadInput.Button(GamepadButton.A, true),
            routedDown.event,
        )
        val snapshot = router.state.value.controllers["pad"]!!.snapshot
        assertTrue(snapshot.isPressed(GamepadButton.A))
        assertFalse(snapshot.isPressed(GamepadButton.B))
        button(router, "pad", GamepadButton.A, false)
        assertFalse(snapshot.isPressed(GamepadButton.A))
        button(router, "pad", GamepadButton.X, true)
        assertTrue(snapshot.isPressed(GamepadButton.X))
        assertFalse(snapshot.isPressed(GamepadButton.A))
    }

    @Test
    fun immutableSnapshotCopy_doesNotChangeAfterFurtherInput() {
        val router = axisRouter()
        axis(router, "pad", GamepadAxis.LEFT_STICK_X, 0.5f)
        button(router, "pad", GamepadButton.A, true)
        val copy = router.snapshotFor("pad")!!
        assertClose(0.5f, copy.axis(GamepadAxis.LEFT_STICK_X))
        assertTrue(copy.isPressed(GamepadButton.A))
        val equalCopy = router.snapshotFor("pad")!!
        assertEquals(copy, equalCopy)
        assertEquals(copy.hashCode(), equalCopy.hashCode())
        axis(router, "pad", GamepadAxis.LEFT_STICK_X, 1f)
        button(router, "pad", GamepadButton.A, false)
        assertClose(0.5f, copy.axis(GamepadAxis.LEFT_STICK_X))
        assertTrue(copy.isPressed(GamepadButton.A))
        val fresh = router.snapshotFor("pad")!!
        assertClose(1f, fresh.axis(GamepadAxis.LEFT_STICK_X))
        assertFalse(fresh.isPressed(GamepadButton.A))
        assertNull(router.snapshotFor("missing"))
    }

    @Test
    fun snapshotUpdates_areZeroAllocationInPlace() {
        val router = axisRouter()
        val initial = router.state.value.controllers["pad"]!!.snapshot
        val axesBacking = initial.axesBackingArray()
        val buttonsBacking = initial.buttonsBackingArray()
        val triggerBacking = initial.triggerHairBackingArray()
        repeat(100) { i ->
            val ts = i.toLong()
            if (i % 2 == 0) {
                axis(router, "pad", GamepadAxis.LEFT_STICK_X, 0.5f, ts)
                axis(router, "pad", GamepadAxis.LEFT_TRIGGER, 0.5f, ts)
                button(router, "pad", GamepadButton.A, true, ts)
            } else {
                axis(router, "pad", GamepadAxis.LEFT_STICK_X, -0.5f, ts)
                axis(router, "pad", GamepadAxis.LEFT_TRIGGER, 0.04f, ts)
                button(router, "pad", GamepadButton.A, false, ts)
            }
        }
        val finalSnapshot = router.state.value.controllers["pad"]!!.snapshot
        assertSame(initial, finalSnapshot)
        assertSame(axesBacking, finalSnapshot.axesBackingArray())
        assertSame(buttonsBacking, finalSnapshot.buttonsBackingArray())
        assertSame(triggerBacking, finalSnapshot.triggerHairBackingArray())
        assertClose(-0.5f, finalSnapshot.axis(GamepadAxis.LEFT_STICK_X))
        assertClose(0f, finalSnapshot.axis(GamepadAxis.LEFT_TRIGGER))
        assertFalse(finalSnapshot.isPressed(GamepadButton.A))
    }

    @Test
    fun axisEvent_updatesBothAxesInSnapshotAndReturnsRequestedAxis() {
        val router = axisRouter()
        val first = axis(router, "pad", GamepadAxis.LEFT_STICK_X, 0.5f)!!
        assertClose(0.5f, normalizedValue(first))
        val second = axis(router, "pad", GamepadAxis.LEFT_STICK_Y, 0.25f)!!
        assertClose(0.25f, normalizedValue(second))
        val snapshot = router.state.value.controllers["pad"]!!.snapshot
        assertClose(0.5f, snapshot.axis(GamepadAxis.LEFT_STICK_X))
        assertClose(0.25f, snapshot.axis(GamepadAxis.LEFT_STICK_Y))
        val right = axis(router, "pad", GamepadAxis.RIGHT_STICK_Y, -0.75f)!!
        assertClose(-0.75f, normalizedValue(right))
        assertClose(0.5f, snapshot.axis(GamepadAxis.LEFT_STICK_X))
        assertClose(-0.75f, snapshot.axis(GamepadAxis.RIGHT_STICK_Y))
    }

    @Test
    fun pollingEstimator_estimates125HzFromEightMillisecondEvents() {
        val router = axisRouter()
        for (i in 0 until 17) {
            assertNotNull(button(router, "pad", GamepadButton.A, i % 2 == 0, i * 8L))
        }
        assertEquals(125, router.pollingRateHz("pad"))
        assertEquals(125, router.state.value.controllers["pad"]!!.pollingRateHz)
    }

    @Test
    fun pollingEstimator_reportsZeroUntilTwoDistinctTimestamps() {
        val router = axisRouter()
        assertEquals(0, router.pollingRateHz("pad"))
        button(router, "pad", GamepadButton.A, true, 100L)
        assertEquals(0, router.pollingRateHz("pad"))
        button(router, "pad", GamepadButton.A, false, 100L)
        assertEquals(0, router.pollingRateHz("pad"))
        // Three samples with the final 8 ms step still yields a positive estimate.
        button(router, "pad", GamepadButton.A, true, 108L)
        assertTrue(router.pollingRateHz("pad") > 0)
        assertEquals(0, router.pollingRateHz("unknown"))
    }

    @Test
    fun pollingEstimator_tracksEachControllerIndependently() {
        val router = axisRouter()
        assertEquals(CoopPlayerSlot.P2, connectDualSense(router, "pad-2"))
        for (i in 0 until 17) {
            button(router, "pad", GamepadButton.A, i % 2 == 0, i * 8L)
            button(router, "pad-2", GamepadButton.B, i % 2 == 0, 1000L + i * 10L)
        }
        assertEquals(125, router.pollingRateHz("pad"))
        assertEquals(100, router.pollingRateHz("pad-2"))
        assertEquals(125, router.state.value.controllers["pad"]!!.pollingRateHz)
        assertEquals(100, router.state.value.controllers["pad-2"]!!.pollingRateHz)
    }

    @Test
    fun pollingEstimator_resetsOnDisconnectAndReconnect() {
        val router = axisRouter()
        for (i in 0 until 17) button(router, "pad", GamepadButton.A, true, i * 8L)
        assertEquals(125, router.pollingRateHz("pad"))
        router.disconnectController("pad", 1000L)
        assertEquals(0, router.pollingRateHz("pad"))
        assertEquals(0, router.state.value.controllers["pad"]!!.pollingRateHz)
        connectDualSense(router, "pad", timestampMillis = 2000L)
        assertEquals(0, router.pollingRateHz("pad"))
        button(router, "pad", GamepadButton.A, true, 3000L)
        assertEquals(0, router.pollingRateHz("pad"))
    }

    // ── Routed event metadata + guard paths ───────────────────────────────

    @Test
    fun routedEvent_carriesSlotModelLayoutWindowAndTimestamp() {
        val router = axisRouter()
        val routed = axis(router, "pad", GamepadAxis.LEFT_STICK_X, 0.5f, 42L)!!
        assertEquals("pad", routed.deviceId)
        assertEquals("pad", routed.virtualDeviceId)
        assertEquals(CoopPlayerSlot.P1, routed.slot)
        assertEquals(1, routed.playerNumber)
        assertEquals(GamepadModel.SONY_DUALSENSE, routed.model)
        assertEquals(GamepadLayout.PLAYSTATION_TWIN_STICK, routed.layout)
        assertEquals(WindowRoutingMode.ALL_TO_FOCUSED_GAME, routed.routingMode)
        assertEquals("game-window", routed.targetWindowId)
        assertEquals(42L, routed.timestampMillis)
        assertEquals(42L, router.state.value.controllers["pad"]!!.lastEventTimestampMillis)
        assertTrue(router.state.value.revision > 0L)
    }

    @Test
    fun routeInput_returnsNullForUnknownOrDisconnectedController() {
        val router = axisRouter()
        assertNull(button(router, "unknown", GamepadButton.A, true))
        assertNull(axis(router, "unknown", GamepadAxis.LEFT_STICK_X, 0.5f))
        router.disconnectController("pad", 1000L)
        assertNull(button(router, "pad", GamepadButton.A, true))
        assertNull(axis(router, "pad", GamepadAxis.LEFT_STICK_X, 0.5f))
        assertFalse(router.state.value.controllers["pad"]!!.connected)
    }

    @Test
    fun stateHelpers_exposeSlotAndControllerLookups() {
        val router = focusedRouter()
        connectDualSense(router, "pad-1")
        connectDualSense(router, "pad-2")
        val state = router.state.value
        assertEquals(2, state.assignedPlayerCount)
        assertEquals(2, state.connectedControllerCount)
        assertNotNull(state.assignmentForSlot(CoopPlayerSlot.P1))
        assertNull(state.assignmentForSlot(CoopPlayerSlot.P4))
        assertEquals("pad-2", state.controllerForSlot(CoopPlayerSlot.P2)!!.deviceId)
        assertEquals("pad-1", state.controllerForDevice("pad-1")!!.deviceId)
        assertNull(state.controllerForDevice("missing"))
        assertEquals(CoopPlayerSlot.fromNumber(3), CoopPlayerSlot.P3)
        assertNull(CoopPlayerSlot.fromNumber(9))
        assertEquals("Player 4", CoopPlayerSlot.P4.displayName)
    }

    @Test
    fun inputConfig_validatesRanges() {
        assertThrows(IllegalArgumentException::class.java) {
            InputNormalizationConfig(radialDeadzone = 1f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            InputNormalizationConfig(axialDeadzone = -0.1f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            InputNormalizationConfig(radialDeadzone = 0.5f, outerDeadzone = 0.5f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            InputNormalizationConfig(outerDeadzone = 1.1f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            InputNormalizationConfig(exponentialExponent = 0f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            InputNormalizationConfig(
                triggerHairThreshold = 0.05f,
                triggerReleaseThreshold = 0.1f,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            MultiGamepadCoopRouter(disconnectGraceMillis = -1L)
        }
    }

    @Test
    fun gracefulDisconnectWithZeroGraceExpiresOnNextRefresh() {
        val router = focusedRouter(graceMillis = 0L)
        connectDualSense(router, "pad-1")
        router.disconnectController("pad-1", 1000L)
        assertEquals(1, router.state.value.gracePauses.size)
        assertTrue(router.expireGrace(1000L))
        assertTrue(router.state.value.gracePauses.isEmpty())
    }

    @Test
    fun connectingAfterDisconnectReusesDisconnectedSnapshotBufferInPlace() {
        val router = axisRouter()
        val oldSnapshot = router.state.value.controllers["pad"]!!.snapshot
        axis(router, "pad", GamepadAxis.LEFT_STICK_X, 0.5f)
        router.disconnectController("pad", 1000L)
        connectDualSense(router, "pad", timestampMillis = 2000L)
        val newSnapshot = router.state.value.controllers["pad"]!!.snapshot
        assertFalse(oldSnapshot === newSnapshot)
        assertClose(0f, newSnapshot.axis(GamepadAxis.LEFT_STICK_X))
        val routed = axis(router, "pad", GamepadAxis.LEFT_STICK_X, 0.7f)!!
        assertClose(0.7f, normalizedValue(routed))
    }

    @Test
    fun unusedExports_keepPublicEnumsAndDefaultsStable() {
        assertEquals(4, MultiGamepadCoopRouter.MAX_PLAYERS)
        assertEquals(4, CoopPlayerSlot.entries.size)
        assertEquals(3, WindowRoutingMode.entries.size)
        assertEquals(3, ResponseCurve.entries.size)
        assertEquals(4, ControllerTransport.entries.size)
        assertEquals(6, GamepadAxis.entries.size)
        assertTrue(GamepadAxis.LEFT_TRIGGER.isTrigger)
        assertFalse(GamepadAxis.LEFT_STICK_X.isTrigger)
        assertEquals(23, GamepadButton.entries.size)
        assertEquals(30_000L, MultiGamepadCoopRouter.DEFAULT_DISCONNECT_GRACE_MILLIS)
        assertTrue(GamepadModel.entries.contains(GamepadModel.NINTENDO_JOYCON_PAIR))
        val defaultConfig = InputNormalizationConfig()
        assertEquals(ResponseCurve.LINEAR, defaultConfig.responseCurve)
        assertTrue(defaultConfig.radialDeadzone > 0f)
    }
}
