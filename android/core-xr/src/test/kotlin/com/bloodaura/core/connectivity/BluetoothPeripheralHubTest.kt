package com.bloodaura.core.connectivity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothPeripheralHubTest {

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    private fun earbuds(
        id: String,
        codec: BluetoothCodec = BluetoothCodec.SBC,
        name: String = id,
        battery: Int = 100,
        anc: Boolean = false,
        connected: Boolean = false,
        autoModes: Set<HubMode> = defaultAutoConnectModes(PeripheralCategory.AUDIO_HEADPHONES, codec),
    ): PairedPeripheral = PairedPeripheral(
        id = id,
        displayName = name,
        category = PeripheralCategory.AUDIO_HEADPHONES,
        codec = codec,
        batteryPercent = battery,
        supportsNoiseCancellation = anc,
        connected = connected,
        autoConnectModes = autoModes,
    )

    private fun accessory(
        id: String,
        category: PeripheralCategory,
        battery: Int = 100,
        connected: Boolean = false,
        autoModes: Set<HubMode> = category.defaultAutoConnectModes,
    ): PairedPeripheral = PairedPeripheral(
        id = id,
        displayName = id,
        category = category,
        batteryPercent = battery,
        connected = connected,
        autoConnectModes = autoModes,
    )

    private fun gamepad(id: String = "pad", battery: Int = 100): PairedPeripheral =
        accessory(id, PeripheralCategory.GAMEPAD, battery)

    private fun keyboard(id: String = "keyboard", battery: Int = 100): PairedPeripheral =
        accessory(id, PeripheralCategory.KEYBOARD, battery)

    private fun mouse(id: String = "mouse", battery: Int = 100): PairedPeripheral =
        accessory(id, PeripheralCategory.MOUSE_TRACKPAD, battery)

    private fun BluetoothPeripheralHub.pairAndConnect(peripheral: PairedPeripheral) {
        assertTrue(pair(peripheral))
        assertEquals(ConnectionResult.CONNECTED, connect(peripheral.id))
    }

    private fun hubWithConnected(
        vararg peripherals: PairedPeripheral,
        mode: HubMode = HubMode.MEDIA,
        config: BluetoothHubConfig = BluetoothHubConfig(),
    ): BluetoothPeripheralHub {
        val hub = BluetoothPeripheralHub(config)
        peripherals.forEach { hub.pairAndConnect(it) }
        hub.applyMode(mode)
        return hub
    }

    // ---------------------------------------------------------------------
    // Codec catalog and peripheral model
    // ---------------------------------------------------------------------

    @Test
    fun leAudioLc3IsLowLatencyAtAboutTwentyMilliseconds() {
        val lc3 = BluetoothCodec.LE_AUDIO_LC3
        assertEquals(20, lc3.typicalLatencyMs)
        assertTrue(lc3.typicalLatencyMs <= BluetoothHubLimits.GAMING_MAX_LATENCY_MS)
        assertTrue(lc3.isLowLatency)
        assertFalse(lc3.isHighLatency)
    }

    @Test
    fun sbcAndAacAreHighLatencyCodecs() {
        assertTrue(BluetoothCodec.SBC.typicalLatencyMs > BluetoothHubLimits.HIGH_LATENCY_WARNING_THRESHOLD_MS)
        assertTrue(BluetoothCodec.AAC.typicalLatencyMs > BluetoothHubLimits.HIGH_LATENCY_WARNING_THRESHOLD_MS)
        assertTrue(BluetoothCodec.SBC.isHighLatency)
        assertTrue(BluetoothCodec.AAC.isHighLatency)
        assertFalse(BluetoothCodec.SBC.isLowLatency)
        assertFalse(BluetoothCodec.AAC.isLowLatency)
    }

    @Test
    fun aptxAdaptiveAndLdacAreNeitherLowLatencyGamingNorHighLatencyWarning() {
        listOf(BluetoothCodec.APTX_ADAPTIVE, BluetoothCodec.LDAC).forEach { codec ->
            assertFalse(codec.isLowLatency)
            assertFalse(codec.isHighLatency)
            assertTrue(codec.typicalLatencyMs > BluetoothHubLimits.GAMING_MAX_LATENCY_MS)
            assertTrue(codec.typicalLatencyMs <= BluetoothHubLimits.HIGH_LATENCY_WARNING_THRESHOLD_MS)
        }
    }

    @Test
    fun codecQualityRankingPrefersHiResThenLowLatencyOverLegacy() {
        assertTrue(BluetoothCodec.LDAC.qualityRank > BluetoothCodec.APTX_ADAPTIVE.qualityRank)
        assertTrue(BluetoothCodec.APTX_ADAPTIVE.qualityRank > BluetoothCodec.LE_AUDIO_LC3.qualityRank)
        assertTrue(BluetoothCodec.LE_AUDIO_LC3.qualityRank > BluetoothCodec.AAC.qualityRank)
        assertTrue(BluetoothCodec.AAC.qualityRank > BluetoothCodec.SBC.qualityRank)
    }

    @Test
    fun codecCompanionListsMatchThresholds() {
        assertEquals(listOf(BluetoothCodec.LE_AUDIO_LC3), BluetoothCodec.LOW_LATENCY)
        assertEquals(listOf(BluetoothCodec.AAC, BluetoothCodec.SBC), BluetoothCodec.HIGH_LATENCY)
    }

    @Test
    fun defaultAutoConnectModesMatchPeripheralCategories() {
        assertTrue(HubMode.HYPER_GAMING in PeripheralCategory.GAMEPAD.defaultAutoConnectModes)
        assertEquals(setOf(HubMode.HYPER_GAMING), PeripheralCategory.GAMEPAD.defaultAutoConnectModes)
        assertEquals(setOf(HubMode.COMMAND_CENTER), PeripheralCategory.KEYBOARD.defaultAutoConnectModes)
        assertEquals(setOf(HubMode.COMMAND_CENTER), PeripheralCategory.MOUSE_TRACKPAD.defaultAutoConnectModes)
    }

    @Test
    fun lc3EarbudsAutoConnectInHyperGamingWhileSbcEarbudsDoNot() {
        val lc3Modes = defaultAutoConnectModes(PeripheralCategory.AUDIO_HEADPHONES, BluetoothCodec.LE_AUDIO_LC3)
        val sbcModes = defaultAutoConnectModes(PeripheralCategory.AUDIO_HEADPHONES, BluetoothCodec.SBC)
        assertTrue(HubMode.HYPER_GAMING in lc3Modes)
        assertFalse(HubMode.HYPER_GAMING in sbcModes)
        assertTrue(HubMode.PUBLIC_PRIVACY in sbcModes)
        assertTrue(HubMode.AIRPLANE in sbcModes)
        assertTrue(HubMode.MEDIA in sbcModes)
    }

    @Test
    fun peripheralCategoryForWireIsNormalized() {
        assertEquals(PeripheralCategory.AUDIO_HEADPHONES, PeripheralCategory.forWire("audio_headphones"))
        assertEquals(PeripheralCategory.MOUSE_TRACKPAD, PeripheralCategory.forWire("mouse-trackpad"))
        assertEquals(PeripheralCategory.FITNESS_SENSOR, PeripheralCategory.forWire("Fitness Sensor"))
        assertNull(PeripheralCategory.forWire(null))
        assertNull(PeripheralCategory.forWire("unknown"))
    }

    @Test
    fun pairedPeripheralRejectsBlankIdentity() {
        assertThrows(IllegalArgumentException::class.java) {
            PairedPeripheral(id = " ", displayName = "Buds", category = PeripheralCategory.AUDIO_HEADPHONES)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PairedPeripheral(id = "buds", displayName = "", category = PeripheralCategory.AUDIO_HEADPHONES)
        }
    }

    @Test
    fun pairedPeripheralRejectsInvalidBatteryRange() {
        assertThrows(IllegalArgumentException::class.java) {
            PairedPeripheral(
                id = "buds",
                displayName = "Buds",
                category = PeripheralCategory.AUDIO_HEADPHONES,
                batteryPercent = -1,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PairedPeripheral(
                id = "pad",
                displayName = "Pad",
                category = PeripheralCategory.GAMEPAD,
                batteryPercent = 101,
            )
        }
    }

    @Test
    fun pairedPeripheralRequiresAudioCodecOnlyForAudioCategory() {
        assertThrows(IllegalArgumentException::class.java) {
            PairedPeripheral(
                id = "buds",
                displayName = "Buds",
                category = PeripheralCategory.AUDIO_HEADPHONES,
                codec = null,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PairedPeripheral(
                id = "pad",
                displayName = "Pad",
                category = PeripheralCategory.GAMEPAD,
                codec = BluetoothCodec.AAC,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PairedPeripheral(
                id = "pad",
                displayName = "Pad",
                category = PeripheralCategory.GAMEPAD,
                supportsNoiseCancellation = true,
            )
        }
    }

    @Test
    fun pairedPeripheralDerivedPropertiesAndLowBatteryBoundary() {
        val low = earbuds("buds", battery = 15)
        val okay = earbuds("buds2", battery = 16, codec = BluetoothCodec.LDAC)
        assertTrue(low.isAudioPeripheral)
        assertEquals(220, low.latencyMs)
        assertTrue(low.isLowBattery)
        assertFalse(okay.isLowBattery)
        val pad = gamepad("pad", battery = 15)
        assertFalse(pad.isAudioPeripheral)
        assertNull(pad.latencyMs)
        assertTrue(pad.isLowBattery)
    }

    @Test
    fun hubConfigValidatesLimitsAndThresholds() {
        assertThrows(IllegalArgumentException::class.java) {
            BluetoothHubConfig(maxPairedPeripherals = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BluetoothHubConfig(maxSimultaneousConnections = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BluetoothHubConfig(maxPairedPeripherals = 2, maxSimultaneousConnections = 3)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BluetoothHubConfig(lowBatteryThresholdPercent = 101)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BluetoothHubConfig(gamingMaxLatencyMs = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BluetoothHubConfig(highLatencyWarningThresholdMs = 0)
        }
    }

    @Test
    fun routeDecisionRejectsOutOfRangeVolumes() {
        assertThrows(IllegalArgumentException::class.java) {
            AudioRouteDecision(boseVolumePercent = 101)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AudioRouteDecision(bluetoothVolumePercent = -1)
        }
    }

    @Test
    fun manualOverrideRequiresPeripheralIdForBluetooth() {
        assertThrows(IllegalArgumentException::class.java) {
            ManualAudioOverride(AudioRouteTarget.BLUETOOTH_EARBUDS)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ManualAudioOverride(AudioRouteTarget.BLUETOOTH_EARBUDS, " ")
        }
        val bose = ManualAudioOverride(AudioRouteTarget.BOSE_OPEN_EAR)
        assertNull(bose.peripheralId)
    }

    // ---------------------------------------------------------------------
    // Hub state, pairing, connection limits and battery
    // ---------------------------------------------------------------------

    @Test
    fun initialStateRoutesToBoseWithEmptyInventory() {
        val state = BluetoothPeripheralHub().state.value
        assertEquals(0, state.pairedCount)
        assertEquals(0, state.activeConnectionCount)
        assertEquals(0, state.activeConnections)
        assertTrue(state.peripherals.isEmpty())
        assertEquals(AudioRouteTarget.BOSE_OPEN_EAR, state.audioRoute.target)
        assertEquals(100, state.audioRoute.boseVolumePercent)
        assertEquals(0, state.audioRoute.bluetoothVolumePercent)
        assertEquals(AudioRouteReason.BOSE_DEFAULT, state.audioRoute.reason)
        assertTrue(state.audioRoute.isBose)
        assertFalse(state.audioRoute.isBluetooth)
        assertTrue(state.warnings.isEmpty())
        assertFalse(state.hasLowBattery)
        assertEquals(8, state.maxPairedPeripherals)
        assertEquals(4, state.maxSimultaneousConnections)
        assertEquals(8, state.remainingPairingSlots)
        assertEquals(4, state.remainingConnectionSlots)
        assertNull(state.manualAudioOverride)
        assertFalse(state.fallbackToBose)
    }

    @Test
    fun pairAddsDisconnectedPeripheralAndStripsConnectedFlag() {
        val hub = BluetoothPeripheralHub()
        val paired = hub.pair(gamepad("pad", battery = 90).copy(connected = true))
        assertTrue(paired)
        val stored = hub.state.value.peripheral("pad")
        assertNotNull(stored)
        assertFalse(stored!!.connected)
        assertEquals(1, hub.state.value.pairedCount)
        assertEquals(0, hub.state.value.activeConnectionCount)
        assertEquals(stored, hub.peripheral("pad"))
        assertFalse(hub.state.value.isConnected("pad"))
    }

    @Test
    fun pairRejectsDuplicateIdWithoutMutatingState() {
        val hub = BluetoothPeripheralHub()
        assertTrue(hub.pair(gamepad("pad")))
        hub.connect("pad")
        val before = hub.state.value
        assertFalse(hub.pair(gamepad("pad", battery = 20)))
        assertEquals(before, hub.state.value)
        assertEquals(1, hub.state.value.pairedCount)
        assertEquals(100, hub.peripheral("pad")!!.batteryPercent)
    }

    @Test
    fun pairEnforcesEightPairedPeripheralsAndUnpairFreesSlot() {
        val hub = BluetoothPeripheralHub()
        repeat(8) { index ->
            assertTrue(hub.pair(accessory("watch-$index", PeripheralCategory.SMARTWATCH)))
        }
        assertEquals(8, hub.state.value.pairedCount)
        assertEquals(0, hub.state.value.remainingPairingSlots)
        assertFalse(hub.pair(accessory("watch-8", PeripheralCategory.SMARTWATCH)))
        assertEquals(8, hub.state.value.pairedCount)

        assertTrue(hub.unpair("watch-0"))
        assertEquals(7, hub.state.value.pairedCount)
        assertNull(hub.peripheral("watch-0"))
        assertTrue(hub.pair(accessory("watch-8", PeripheralCategory.SMARTWATCH)))
        assertEquals(8, hub.state.value.pairedCount)
    }

    @Test
    fun unpairUnknownReturnsFalse() {
        val hub = BluetoothPeripheralHub()
        assertFalse(hub.unpair("missing"))
        assertTrue(hub.state.value.peripherals.isEmpty())
    }

    @Test
    fun connectAndDisconnectTransitionsUpdateActiveCount() {
        val hub = BluetoothPeripheralHub()
        assertTrue(hub.pair(gamepad("pad")))
        assertEquals(ConnectionResult.NOT_PAIRED, hub.connect("missing"))
        assertEquals(ConnectionResult.CONNECTED, hub.connect("pad"))
        assertEquals(ConnectionResult.ALREADY_CONNECTED, hub.connect("pad"))
        assertEquals(1, hub.state.value.activeConnectionCount)
        assertEquals(setOf("pad"), hub.state.value.connectedPeripheralIds)
        assertTrue(hub.state.value.isConnected("pad"))
        assertEquals(3, hub.state.value.remainingConnectionSlots)

        assertEquals(ConnectionResult.DISCONNECTED, hub.disconnect("pad"))
        assertEquals(ConnectionResult.NOT_CONNECTED, hub.disconnect("pad"))
        assertEquals(ConnectionResult.NOT_PAIRED, hub.disconnect("missing"))
        assertEquals(0, hub.state.value.activeConnectionCount)
        assertTrue(hub.state.value.connectedPeripheralIds.isEmpty())
        assertEquals(4, hub.state.value.remainingConnectionSlots)
    }

    @Test
    fun connectEnforcesFourSimultaneousConnections() {
        val hub = BluetoothPeripheralHub()
        repeat(5) { index -> assertTrue(hub.pair(gamepad("pad-$index"))) }
        repeat(4) { index -> assertEquals(ConnectionResult.CONNECTED, hub.connect("pad-$index")) }
        assertEquals(4, hub.state.value.activeConnectionCount)
        assertEquals(0, hub.state.value.remainingConnectionSlots)
        assertEquals(ConnectionResult.CAPACITY_REACHED, hub.connect("pad-4"))
        assertFalse(hub.state.value.isConnected("pad-4"))
        assertEquals(4, hub.state.value.activeConnectionCount)

        assertEquals(ConnectionResult.DISCONNECTED, hub.disconnect("pad-1"))
        assertEquals(ConnectionResult.CONNECTED, hub.connect("pad-4"))
        assertEquals(4, hub.state.value.activeConnectionCount)
        assertEquals(setOf("pad-0", "pad-2", "pad-3", "pad-4"), hub.state.value.connectedPeripheralIds)
    }

    @Test
    fun connectedPeripheralsCanBeFilteredByCategory() {
        val hub = hubWithConnected(
            earbuds("buds"),
            gamepad("pad"),
            keyboard("keyboard"),
        )
        val state = hub.state.value
        assertEquals(3, state.connectedPeripherals.size)
        assertEquals(listOf("pad"), state.connectedPeripherals(PeripheralCategory.GAMEPAD).map { it.id })
        assertEquals(listOf("keyboard"), state.connectedPeripherals(PeripheralCategory.KEYBOARD).map { it.id })
        assertTrue(state.connectedPeripherals(PeripheralCategory.SMARTWATCH).isEmpty())
    }

    @Test
    fun lowBatteryWarningTriggersAtFifteenPercentAndClearsAtSixteen() {
        val hub = BluetoothPeripheralHub()
        assertTrue(hub.pair(earbuds("buds", name = "Aura Buds")))
        assertFalse(hub.state.value.hasLowBattery)

        assertTrue(hub.updateBatteryLevel("buds", 15))
        var state = hub.state.value
        assertTrue(state.hasLowBattery)
        assertEquals(setOf("buds"), state.lowBatteryPeripheralIds)
        assertEquals(listOf("buds"), state.lowBatteryPeripherals.map { it.id })
        val warning = state.warningsOfType(HubWarningType.LOW_BATTERY).single()
        assertEquals("buds", warning.peripheralId)
        assertEquals(15, warning.batteryPercent)
        assertTrue(warning.message.contains("Aura Buds"))
        assertTrue(warning.message.contains("15%"))

        assertTrue(hub.updateBatteryLevel("buds", 16))
        state = hub.state.value
        assertFalse(state.hasLowBattery)
        assertTrue(state.warningsOfType(HubWarningType.LOW_BATTERY).isEmpty())
    }

    @Test
    fun batteryUpdateBoundariesAndUnknownPeripheral() {
        val hub = BluetoothPeripheralHub()
        assertTrue(hub.pair(gamepad("pad")))
        assertTrue(hub.updateBatteryLevel("pad", 0))
        assertTrue(hub.state.value.hasLowBattery)
        assertTrue(hub.updateBatteryLevel("pad", 100))
        assertFalse(hub.state.value.hasLowBattery)
        assertFalse(hub.updateBatteryLevel("missing", 50))
        assertThrows(IllegalArgumentException::class.java) { hub.updateBatteryLevel("pad", 101) }
        assertThrows(IllegalArgumentException::class.java) { hub.updateBatteryLevel("pad", -1) }
    }

    @Test
    fun lowBatteryWarningsIncludeDisconnectedPairedPeripherals() {
        val hub = BluetoothPeripheralHub()
        assertTrue(hub.pair(earbuds("buds", battery = 10)))
        assertEquals(setOf("buds"), hub.state.value.lowBatteryPeripheralIds)
        assertEquals(1, hub.state.value.warningsOfType(HubWarningType.LOW_BATTERY).size)
    }

    @Test
    fun customLowBatteryThresholdIsHonored() {
        val hub = BluetoothPeripheralHub(BluetoothHubConfig(lowBatteryThresholdPercent = 25))
        assertTrue(hub.pair(earbuds("buds", battery = 25)))
        assertTrue(hub.state.value.hasLowBattery)
        assertTrue(hub.updateBatteryLevel("buds", 26))
        assertFalse(hub.state.value.hasLowBattery)
    }

    @Test
    fun audioRouteWarningsCombineWithLowBatteryWarningsInState() {
        val hub = BluetoothPeripheralHub()
        hub.pair(earbuds("sbc", codec = BluetoothCodec.SBC, battery = 12))
        hub.connect("sbc")
        hub.applyMode(HubMode.HYPER_GAMING)
        val state = hub.state.value
        assertTrue(state.warnings.any { it.type == HubWarningType.HIGH_LATENCY_EARBUDS_IN_GAMING })
        assertTrue(state.warnings.any { it.type == HubWarningType.LOW_BATTERY })
        // Route-specific warnings stay separate from the aggregate state warnings.
        assertTrue(state.audioRoute.warnings.none { it.type == HubWarningType.LOW_BATTERY })
        assertTrue(state.audioRoute.warnings.any { it.type == HubWarningType.HIGH_LATENCY_EARBUDS_IN_GAMING })
    }

    @Test
    fun stateFlowSnapshotChangesAfterEveryMutation() {
        val hub = BluetoothPeripheralHub()
        val initial = hub.state.value
        assertTrue(hub.pair(earbuds("buds", codec = BluetoothCodec.LDAC)))
        val afterPair = hub.state.value
        assertNotEquals(initial, afterPair)
        assertEquals(afterPair, hub.currentState)
        hub.connect("buds")
        assertNotEquals(afterPair, hub.state.value)
        assertNotNull(hub.state.value.activeAudioPeripheral)
    }

    // ---------------------------------------------------------------------
    // Hyper Gaming routing
    // ---------------------------------------------------------------------

    @Test
    fun hyperGamingWithoutEarbudsUsesBoseOpenEar() {
        val hub = BluetoothPeripheralHub()
        hub.applyMode(HubMode.HYPER_GAMING)
        val route = hub.state.value.audioRoute
        assertEquals(AudioRouteTarget.BOSE_OPEN_EAR, route.target)
        assertEquals(100, route.boseVolumePercent)
        assertEquals(0, route.bluetoothVolumePercent)
        assertEquals(AudioRouteReason.GAMING_BOSE_OPEN_EAR, route.reason)
        assertNull(route.peripheralId)
        assertTrue(route.warnings.isEmpty())
    }

    @Test
    fun hyperGamingPrefersConnectedLeAudioLc3Earbuds() {
        val hub = BluetoothPeripheralHub()
        hub.pairAndConnect(earbuds("lc3", codec = BluetoothCodec.LE_AUDIO_LC3))
        hub.applyMode(HubMode.HYPER_GAMING)
        val route = hub.state.value.audioRoute
        assertEquals(AudioRouteTarget.BLUETOOTH_EARBUDS, route.target)
        assertEquals("lc3", route.peripheralId)
        assertEquals(BluetoothCodec.LE_AUDIO_LC3, route.codec)
        assertEquals(20, route.latencyMs)
        assertEquals(0, route.boseVolumePercent)
        assertEquals(100, route.bluetoothVolumePercent)
        assertEquals(AudioRouteReason.GAMING_LOW_LATENCY_BLUETOOTH, route.reason)
        assertTrue(route.isBluetooth)
        assertTrue(route.isLowLatencyBluetooth)
        assertTrue(route.warnings.isEmpty())
    }

    @Test
    fun hyperGamingWarnsWhenHighLatencySbcEarbudsAreConnectedAndStaysOnBose() {
        val hub = BluetoothPeripheralHub()
        hub.pairAndConnect(earbuds("sbc", codec = BluetoothCodec.SBC, name = "Legacy Buds"))
        hub.applyMode(HubMode.HYPER_GAMING)
        val route = hub.state.value.audioRoute
        assertEquals(AudioRouteTarget.BOSE_OPEN_EAR, route.target)
        assertEquals(100, route.boseVolumePercent)
        assertEquals(0, route.bluetoothVolumePercent)
        assertEquals(AudioRouteReason.GAMING_BOSE_OPEN_EAR, route.reason)
        val warning = route.warnings.single { it.type == HubWarningType.HIGH_LATENCY_EARBUDS_IN_GAMING }
        assertEquals("sbc", warning.peripheralId)
        assertEquals(BluetoothCodec.SBC, warning.codec)
        assertEquals(220, warning.latencyMs)
        assertTrue(warning.message.contains("Legacy Buds"))
    }

    @Test
    fun hyperGamingWarnsWhenHighLatencyAacEarbudsAreConnected() {
        val hub = BluetoothPeripheralHub()
        hub.pairAndConnect(earbuds("aac", codec = BluetoothCodec.AAC))
        hub.applyMode(HubMode.HYPER_GAMING)
        val route = hub.state.value.audioRoute
        assertEquals(AudioRouteTarget.BOSE_OPEN_EAR, route.target)
        val warning = route.warnings.single()
        assertEquals(HubWarningType.HIGH_LATENCY_EARBUDS_IN_GAMING, warning.type)
        assertEquals("aac", warning.peripheralId)
        assertEquals(180, warning.latencyMs)
    }

    @Test
    fun hyperGamingDoesNotWarnForAptxAdaptiveOrLdac() {
        val hub = BluetoothPeripheralHub()
        hub.pairAndConnect(earbuds("aptx", codec = BluetoothCodec.APTX_ADAPTIVE))
        hub.pairAndConnect(earbuds("ldac", codec = BluetoothCodec.LDAC))
        hub.applyMode(HubMode.HYPER_GAMING)
        val route = hub.state.value.audioRoute
        assertEquals(AudioRouteTarget.BOSE_OPEN_EAR, route.target)
        assertEquals(AudioRouteReason.GAMING_BOSE_OPEN_EAR, route.reason)
        assertTrue(route.warnings.none { it.type == HubWarningType.HIGH_LATENCY_EARBUDS_IN_GAMING })
    }

    @Test
    fun hyperGamingSelectsLc3OverSbcAndStillWarnsAboutSbc() {
        val hub = BluetoothPeripheralHub()
        hub.pairAndConnect(earbuds("lc3", codec = BluetoothCodec.LE_AUDIO_LC3))
        hub.pairAndConnect(earbuds("sbc", codec = BluetoothCodec.SBC))
        hub.applyMode(HubMode.HYPER_GAMING)
        val route = hub.state.value.audioRoute
        assertEquals(AudioRouteTarget.BLUETOOTH_EARBUDS, route.target)
        assertEquals("lc3", route.peripheralId)
        assertEquals(AudioRouteReason.GAMING_LOW_LATENCY_BLUETOOTH, route.reason)
        val warning = route.warnings.single()
        assertEquals(HubWarningType.HIGH_LATENCY_EARBUDS_IN_GAMING, warning.type)
        assertEquals("sbc", warning.peripheralId)
    }

    @Test
    fun hyperGamingWarnsForEveryConnectedHighLatencyPeripheral() {
        val hub = BluetoothPeripheralHub()
        hub.pairAndConnect(earbuds("sbc", codec = BluetoothCodec.SBC))
        hub.pairAndConnect(earbuds("aac", codec = BluetoothCodec.AAC))
        hub.applyMode(HubMode.HYPER_GAMING)
        val highLatency = hub.state.value.audioRoute.warnings
            .filter { it.type == HubWarningType.HIGH_LATENCY_EARBUDS_IN_GAMING }
        assertEquals(setOf("sbc", "aac"), highLatency.mapNotNull { it.peripheralId }.toSet())
    }

    @Test
    fun hyperGamingPicksHigherBatteryLc3PeripheralWhenLatenciesMatch() {
        val hub = BluetoothPeripheralHub()
        hub.pairAndConnect(earbuds("low", codec = BluetoothCodec.LE_AUDIO_LC3, battery = 40))
        hub.pairAndConnect(earbuds("high", codec = BluetoothCodec.LE_AUDIO_LC3, battery = 90))
        hub.applyMode(HubMode.HYPER_GAMING)
        assertEquals("high", hub.state.value.audioRoute.peripheralId)
    }

    @Test
    fun customGamingLatencyBudgetAllowsAptxAdaptive() {
        val hub = BluetoothPeripheralHub(BluetoothHubConfig(gamingMaxLatencyMs = 70))
        hub.pairAndConnect(earbuds("aptx", codec = BluetoothCodec.APTX_ADAPTIVE))
        hub.applyMode(HubMode.HYPER_GAMING)
        val route = hub.state.value.audioRoute
        assertEquals(AudioRouteTarget.BLUETOOTH_EARBUDS, route.target)
        assertEquals("aptx", route.peripheralId)
        assertEquals(AudioRouteReason.GAMING_LOW_LATENCY_BLUETOOTH, route.reason)
    }

    // ---------------------------------------------------------------------
    // Privacy and media routing
    // ---------------------------------------------------------------------

    @Test
    fun publicPrivacyWithoutEarbudsFallsBackToBose() {
        val hub = BluetoothPeripheralHub()
        hub.applyMode(HubMode.PUBLIC_PRIVACY)
        val route = hub.state.value.audioRoute
        assertEquals(AudioRouteTarget.BOSE_OPEN_EAR, route.target)
        assertEquals(AudioRouteReason.NO_EARBUDS_CONNECTED, route.reason)
        assertEquals(100, route.boseVolumePercent)
    }

    @Test
    fun publicPrivacyRoutesToNoiseCancellingEarbudsAndDropsBoseToZero() {
        val hub = BluetoothPeripheralHub()
        hub.pairAndConnect(earbuds("anc", codec = BluetoothCodec.AAC, anc = true))
        hub.applyMode(HubMode.PUBLIC_PRIVACY)
        val route = hub.state.value.audioRoute
        assertEquals(AudioRouteTarget.BLUETOOTH_EARBUDS, route.target)
        assertEquals("anc", route.peripheralId)
        assertEquals(0, route.boseVolumePercent)
        assertEquals(100, route.bluetoothVolumePercent)
        assertEquals(AudioRouteReason.PRIVACY_NOISE_CANCELLING_EARBUDS, route.reason)
        assertTrue(route.warnings.isEmpty())
    }

    @Test
    fun airplaneModeAlsoPrefersNoiseCancellingEarbuds() {
        val hub = BluetoothPeripheralHub()
        hub.pairAndConnect(earbuds("anc", codec = BluetoothCodec.LDAC, anc = true))
        hub.applyMode(HubMode.AIRPLANE)
        val route = hub.state.value.audioRoute
        assertEquals(AudioRouteTarget.BLUETOOTH_EARBUDS, route.target)
        assertEquals(AudioRouteReason.PRIVACY_NOISE_CANCELLING_EARBUDS, route.reason)
        assertEquals(0, route.boseVolumePercent)
        assertEquals(100, route.bluetoothVolumePercent)
    }

    @Test
    fun privacyPrefersNoiseCancellingOverHigherQualityNonAncEarbuds() {
        val hub = BluetoothPeripheralHub()
        hub.pairAndConnect(earbuds("anc-sbc", codec = BluetoothCodec.SBC, anc = true))
        hub.pairAndConnect(earbuds("ldac-no-anc", codec = BluetoothCodec.LDAC, anc = false))
        hub.applyMode(HubMode.PUBLIC_PRIVACY)
        val route = hub.state.value.audioRoute
        assertEquals("anc-sbc", route.peripheralId)
        assertEquals(AudioRouteReason.PRIVACY_NOISE_CANCELLING_EARBUDS, route.reason)
        assertTrue(route.warnings.isEmpty())
    }

    @Test
    fun privacyRoutesToNonAncEarbudsWithWarning() {
        val hub = BluetoothPeripheralHub()
        hub.pairAndConnect(earbuds("open", codec = BluetoothCodec.AAC, name = "Open Buds", anc = false))
        hub.applyMode(HubMode.PUBLIC_PRIVACY)
        val route = hub.state.value.audioRoute
        assertEquals(AudioRouteTarget.BLUETOOTH_EARBUDS, route.target)
        assertEquals("open", route.peripheralId)
        assertEquals(0, route.boseVolumePercent)
        assertEquals(100, route.bluetoothVolumePercent)
        assertEquals(AudioRouteReason.PRIVACY_EARBUDS, route.reason)
        val warning = route.warnings.single()
        assertEquals(HubWarningType.PRIVACY_EARBUDS_WITHOUT_ANC, warning.type)
        assertEquals("open", warning.peripheralId)
        assertTrue(warning.message.contains("Open Buds"))
    }

    @Test
    fun privacyChoosesHighestQualityAncEarbudsWhenMultipleConnect() {
        val hub = BluetoothPeripheralHub()
        hub.pairAndConnect(earbuds("anc-sbc", codec = BluetoothCodec.SBC, anc = true))
        hub.pairAndConnect(earbuds("anc-ldac", codec = BluetoothCodec.LDAC, anc = true))
        hub.pairAndConnect(earbuds("anc-aac", codec = BluetoothCodec.AAC, anc = true))
        hub.applyMode(HubMode.AIRPLANE)
        assertEquals("anc-ldac", hub.state.value.audioRoute.peripheralId)
    }

    @Test
    fun defaultModeRoutesToConnectedBluetoothEarbuds() {
        val hub = BluetoothPeripheralHub()
        hub.pairAndConnect(earbuds("buds", codec = BluetoothCodec.SBC))
        val route = hub.state.value.audioRoute
        assertEquals(AudioRouteTarget.BLUETOOTH_EARBUDS, route.target)
        assertEquals("buds", route.peripheralId)
        assertEquals(0, route.boseVolumePercent)
        assertEquals(100, route.bluetoothVolumePercent)
        assertEquals(AudioRouteReason.BEST_CONNECTED_EARBUDS, route.reason)
    }

    @Test
    fun mediaModePrefersHighestQualityEarbuds() {
        val hub = BluetoothPeripheralHub()
        hub.pairAndConnect(earbuds("sbc", codec = BluetoothCodec.SBC))
        hub.pairAndConnect(earbuds("ldac", codec = BluetoothCodec.LDAC))
        hub.pairAndConnect(earbuds("aac", codec = BluetoothCodec.AAC))
        hub.applyMode(HubMode.MEDIA)
        val route = hub.state.value.audioRoute
        assertEquals("ldac", route.peripheralId)
        assertEquals(BluetoothCodec.LDAC, route.codec)
        assertEquals(90, route.latencyMs)
        assertFalse(route.isLowLatencyBluetooth)
    }

    @Test
    fun commandCenterRoutesToConnectedEarbudsBeforeAddressingSpeakers() {
        val hub = BluetoothPeripheralHub()
        hub.pairAndConnect(earbuds("buds", codec = BluetoothCodec.AAC))
        hub.applyMode(HubMode.COMMAND_CENTER)
        assertEquals(AudioRouteTarget.BLUETOOTH_EARBUDS, hub.state.value.audioRoute.target)
        assertEquals(AudioRouteReason.BEST_CONNECTED_EARBUDS, hub.state.value.audioRoute.reason)
    }

    // ---------------------------------------------------------------------
    // Per-mode auto-connect and simultaneous limits
    // ---------------------------------------------------------------------

    @Test
    fun commandCenterAutoWakesKeyboardAndMouseButNotGamepad() {
        val hub = BluetoothPeripheralHub()
        assertTrue(hub.pair(keyboard()))
        assertTrue(hub.pair(mouse()))
        assertTrue(hub.pair(gamepad()))
        val connected = hub.applyMode(HubMode.COMMAND_CENTER)
        assertEquals(listOf("keyboard", "mouse"), connected)
        assertTrue(hub.state.value.isConnected("keyboard"))
        assertTrue(hub.state.value.isConnected("mouse"))
        assertFalse(hub.state.value.isConnected("pad"))
        assertEquals(2, hub.state.value.activeConnectionCount)
    }

    @Test
    fun hyperGamingAutoConnectsGamepadAndLc3EarbudsOnly() {
        val hub = BluetoothPeripheralHub()
        assertTrue(hub.pair(earbuds("lc3", codec = BluetoothCodec.LE_AUDIO_LC3)))
        assertTrue(hub.pair(earbuds("sbc", codec = BluetoothCodec.SBC)))
        assertTrue(hub.pair(gamepad()))
        assertTrue(hub.pair(keyboard()))
        val connected = hub.applyMode(HubMode.HYPER_GAMING)
        assertEquals(listOf("lc3", "pad"), connected)
        assertTrue(hub.state.value.isConnected("lc3"))
        assertTrue(hub.state.value.isConnected("pad"))
        assertFalse(hub.state.value.isConnected("sbc"))
        assertFalse(hub.state.value.isConnected("keyboard"))
        assertEquals(AudioRouteTarget.BLUETOOTH_EARBUDS, hub.state.value.audioRoute.target)
        assertEquals(AudioRouteReason.GAMING_LOW_LATENCY_BLUETOOTH, hub.state.value.audioRoute.reason)
    }

    @Test
    fun modeSwitchClearsBoseFallbackLockAndReevaluatesRoute() {
        val hub = hubWithConnected(earbuds("buds", codec = BluetoothCodec.AAC), mode = HubMode.MEDIA)
        hub.disconnect("buds")
        assertTrue(hub.state.value.fallbackToBose)
        assertEquals(AudioRouteReason.FALLBACK_BOSE_ON_DISCONNECT, hub.state.value.audioRoute.reason)
        hub.applyMode(HubMode.COMMAND_CENTER)
        assertFalse(hub.state.value.fallbackToBose)
        assertEquals(AudioRouteReason.BOSE_DEFAULT, hub.state.value.audioRoute.reason)
    }

    @Test
    fun autoConnectRespectsSimultaneousConnectionLimit() {
        val hub = BluetoothPeripheralHub()
        val preconnected = (0 until 3).map { index ->
            accessory("watch-$index", PeripheralCategory.SMARTWATCH, autoModes = emptySet())
        }
        preconnected.forEach { hub.pairAndConnect(it) }
        assertTrue(hub.pair(earbuds("lc3", codec = BluetoothCodec.LE_AUDIO_LC3)))
        assertTrue(hub.pair(gamepad()))
        val connected = hub.applyMode(HubMode.HYPER_GAMING)
        assertEquals(4, hub.state.value.activeConnectionCount)
        assertEquals(listOf("lc3"), connected)
        assertTrue(hub.state.value.isConnected("lc3"))
        assertFalse(hub.state.value.isConnected("pad"))
    }

    @Test
    fun autoConnectMakesNoProgressWhenAllFourSlotsAreFull() {
        val hub = BluetoothPeripheralHub()
        val preconnected = (0 until 4).map { index ->
            accessory("watch-$index", PeripheralCategory.SMARTWATCH, autoModes = emptySet())
        }
        preconnected.forEach { hub.pairAndConnect(it) }
        assertTrue(hub.pair(keyboard()))
        val connected = hub.applyMode(HubMode.COMMAND_CENTER)
        assertTrue(connected.isEmpty())
        assertFalse(hub.state.value.isConnected("keyboard"))
        assertEquals(4, hub.state.value.activeConnectionCount)
    }

    @Test
    fun repeatedApplyModeDoesNotReconnectAlreadyConnectedPeripherals() {
        val hub = BluetoothPeripheralHub()
        assertTrue(hub.pair(keyboard()))
        assertEquals(listOf("keyboard"), hub.applyMode(HubMode.COMMAND_CENTER))
        assertTrue(hub.applyMode(HubMode.COMMAND_CENTER).isEmpty())
        assertEquals(1, hub.state.value.activeConnectionCount)
    }

    @Test
    fun setModeAliasesApplyMode() {
        val hub = BluetoothPeripheralHub()
        assertTrue(hub.pair(gamepad("pad")))
        assertEquals(listOf("pad"), hub.setMode(HubMode.HYPER_GAMING))
        assertEquals(HubMode.HYPER_GAMING, hub.state.value.mode)
    }

    @Test
    fun applyModeAutoConnectsPrivacyBudsAndSkipsOtherModes() {
        val hub = BluetoothPeripheralHub()
        assertTrue(hub.pair(earbuds("anc", codec = BluetoothCodec.AAC, anc = true)))
        assertTrue(hub.pair(keyboard()))
        val connected = hub.applyMode(HubMode.AIRPLANE)
        assertEquals(listOf("anc"), connected)
        assertEquals(AudioRouteTarget.BLUETOOTH_EARBUDS, hub.state.value.audioRoute.target)
        assertEquals(AudioRouteReason.PRIVACY_NOISE_CANCELLING_EARBUDS, hub.state.value.audioRoute.reason)
    }

    // ---------------------------------------------------------------------
    // Manual override and fallback
    // ---------------------------------------------------------------------

    @Test
    fun manualOverrideToBoseInPrivacyMode() {
        val hub = hubWithConnected(earbuds("anc", codec = BluetoothCodec.AAC, anc = true), mode = HubMode.PUBLIC_PRIVACY)
        assertTrue(hub.overrideAudioRoute(AudioRouteTarget.BOSE_OPEN_EAR))
        var route = hub.state.value.audioRoute
        assertEquals(AudioRouteTarget.BOSE_OPEN_EAR, route.target)
        assertEquals(100, route.boseVolumePercent)
        assertEquals(0, route.bluetoothVolumePercent)
        assertEquals(AudioRouteReason.MANUAL_OVERRIDE_BOSE, route.reason)
        assertTrue(route.isManualOverride)
        assertEquals(ManualAudioOverride(AudioRouteTarget.BOSE_OPEN_EAR), hub.state.value.manualAudioOverride)

        hub.clearAudioOverride()
        route = hub.state.value.audioRoute
        assertEquals(AudioRouteTarget.BLUETOOTH_EARBUDS, route.target)
        assertEquals(AudioRouteReason.PRIVACY_NOISE_CANCELLING_EARBUDS, route.reason)
        assertFalse(route.isManualOverride)
        assertNull(hub.state.value.manualAudioOverride)
    }

    @Test
    fun manualOverrideToHighLatencyBluetoothInGamingStillWarns() {
        val hub = BluetoothPeripheralHub()
        hub.pairAndConnect(earbuds("sbc", codec = BluetoothCodec.SBC))
        hub.applyMode(HubMode.HYPER_GAMING)
        assertEquals(AudioRouteTarget.BOSE_OPEN_EAR, hub.state.value.audioRoute.target)

        assertTrue(hub.overrideAudioRoute(AudioRouteTarget.BLUETOOTH_EARBUDS, "sbc"))
        val route = hub.state.value.audioRoute
        assertEquals(AudioRouteTarget.BLUETOOTH_EARBUDS, route.target)
        assertEquals("sbc", route.peripheralId)
        assertEquals(0, route.boseVolumePercent)
        assertEquals(100, route.bluetoothVolumePercent)
        assertEquals(AudioRouteReason.MANUAL_OVERRIDE_BLUETOOTH, route.reason)
        assertTrue(route.isManualOverride)
        assertTrue(route.warnings.any { it.type == HubWarningType.HIGH_LATENCY_EARBUDS_IN_GAMING })
        assertEquals(ManualAudioOverride(AudioRouteTarget.BLUETOOTH_EARBUDS, "sbc"), hub.state.value.manualAudioOverride)

        hub.clearAudioOverride()
        assertEquals(AudioRouteTarget.BOSE_OPEN_EAR, hub.state.value.audioRoute.target)
        assertEquals(AudioRouteReason.GAMING_BOSE_OPEN_EAR, hub.state.value.audioRoute.reason)
    }

    @Test
    fun manualOverrideWithoutPeripheralPinsBestConnectedEarbud() {
        val hub = hubWithConnected(
            earbuds("sbc", codec = BluetoothCodec.SBC),
            earbuds("ldac", codec = BluetoothCodec.LDAC),
            mode = HubMode.MEDIA,
        )
        assertTrue(hub.overrideAudioRoute(AudioRouteTarget.BLUETOOTH_EARBUDS))
        assertEquals(ManualAudioOverride(AudioRouteTarget.BLUETOOTH_EARBUDS, "ldac"), hub.state.value.manualAudioOverride)
        assertEquals("ldac", hub.state.value.audioRoute.peripheralId)
        assertEquals(AudioRouteReason.MANUAL_OVERRIDE_BLUETOOTH, hub.state.value.audioRoute.reason)
    }

    @Test
    fun manualOverrideCanSelectSpecificConnectedEarbud() {
        val hub = hubWithConnected(
            earbuds("sbc", codec = BluetoothCodec.SBC),
            earbuds("ldac", codec = BluetoothCodec.LDAC),
            mode = HubMode.MEDIA,
        )
        assertTrue(hub.overrideAudioRoute(AudioRouteTarget.BLUETOOTH_EARBUDS, "sbc"))
        assertEquals("sbc", hub.state.value.audioRoute.peripheralId)
        assertEquals(BluetoothCodec.SBC, hub.state.value.audioRoute.codec)
        assertEquals(220, hub.state.value.audioRoute.latencyMs)
    }

    @Test
    fun manualOverrideRejectsBluetoothWhenNoAudioConnected() {
        val hub = BluetoothPeripheralHub()
        hub.pairAndConnect(gamepad("pad"))
        assertFalse(hub.overrideAudioRoute(AudioRouteTarget.BLUETOOTH_EARBUDS))
        assertFalse(hub.overrideAudioRoute(AudioRouteTarget.BLUETOOTH_EARBUDS, "pad"))
        assertNull(hub.state.value.manualAudioOverride)
        assertEquals(AudioRouteTarget.BOSE_OPEN_EAR, hub.state.value.audioRoute.target)
    }

    @Test
    fun manualOverrideRejectsUnknownOrDisconnectedOrNonAudioTarget() {
        val hub = hubWithConnected(earbuds("buds"), gamepad("pad"), mode = HubMode.MEDIA)
        assertFalse(hub.overrideAudioRoute(AudioRouteTarget.BLUETOOTH_EARBUDS, "missing"))
        assertFalse(hub.overrideAudioRoute(AudioRouteTarget.BLUETOOTH_EARBUDS, "pad"))
        hub.pair(earbuds("offline", codec = BluetoothCodec.LDAC))
        assertFalse(hub.overrideAudioRoute(AudioRouteTarget.BLUETOOTH_EARBUDS, "offline"))
        assertNull(hub.state.value.manualAudioOverride)
        assertEquals("buds", hub.state.value.audioRoute.peripheralId)
    }

    @Test
    fun manualOverrideInPrivacyForNonAncEarbudStillWarns() {
        val hub = hubWithConnected(earbuds("open", codec = BluetoothCodec.AAC, anc = false), mode = HubMode.MEDIA)
        hub.overrideAudioRoute(AudioRouteTarget.BLUETOOTH_EARBUDS, "open")
        hub.applyMode(HubMode.PUBLIC_PRIVACY)
        val route = hub.state.value.audioRoute
        assertEquals(AudioRouteReason.MANUAL_OVERRIDE_BLUETOOTH, route.reason)
        assertTrue(route.isManualOverride)
        assertTrue(route.warnings.any { it.type == HubWarningType.PRIVACY_EARBUDS_WITHOUT_ANC && it.peripheralId == "open" })
    }

    @Test
    fun manualOverridePersistsAcrossModeSwitch() {
        val hub = hubWithConnected(
            earbuds("sbc", codec = BluetoothCodec.SBC),
            earbuds("illi", codec = BluetoothCodec.LDAC),
            mode = HubMode.MEDIA,
        )
        assertTrue(hub.overrideAudioRoute(AudioRouteTarget.BLUETOOTH_EARBUDS, "sbc"))
        hub.applyMode(HubMode.PUBLIC_PRIVACY)
        val route = hub.state.value.audioRoute
        assertEquals("sbc", route.peripheralId)
        assertEquals(AudioRouteReason.MANUAL_OVERRIDE_BLUETOOTH, route.reason)
        assertTrue(route.isManualOverride)
    }

    @Test
    fun manualOverrideFallbackToBoseOnEarbudDisconnect() {
        val hub = hubWithConnected(earbuds("buds", codec = BluetoothCodec.AAC), mode = HubMode.MEDIA)
        assertTrue(hub.overrideAudioRoute(AudioRouteTarget.BLUETOOTH_EARBUDS, "buds"))
        assertEquals(ConnectionResult.DISCONNECTED, hub.disconnect("buds"))
        val state = hub.state.value
        val route = state.audioRoute
        assertEquals(AudioRouteTarget.BOSE_OPEN_EAR, route.target)
        assertEquals(100, route.boseVolumePercent)
        assertEquals(0, route.bluetoothVolumePercent)
        assertEquals(AudioRouteReason.FALLBACK_BOSE_ON_DISCONNECT, route.reason)
        assertFalse(route.isManualOverride)
        assertNull(state.manualAudioOverride)
        assertTrue(state.fallbackToBose)
        assertTrue(state.warnings.any { it.type == HubWarningType.EARBUD_DISCONNECTED_FALLBACK })
    }

    @Test
    fun autoRoutedEarbudDisconnectFallsBackToBoseEvenIfAnotherEarbudRemains() {
        val hub = hubWithConnected(
            earbuds("ldac", codec = BluetoothCodec.LDAC),
            earbuds("sbc", codec = BluetoothCodec.SBC),
            mode = HubMode.MEDIA,
        )
        assertEquals("ldac", hub.state.value.audioRoute.peripheralId)
        assertEquals(ConnectionResult.DISCONNECTED, hub.disconnect("ldac"))
        var route = hub.state.value.audioRoute
        assertEquals(AudioRouteTarget.BOSE_OPEN_EAR, route.target)
        assertEquals(AudioRouteReason.FALLBACK_BOSE_ON_DISCONNECT, route.reason)
        assertEquals(100, route.boseVolumePercent)
        assertEquals(0, route.bluetoothVolumePercent)
        assertTrue(hub.state.value.fallbackToBose)
        assertTrue(hub.state.value.isConnected("sbc"))

        // Reconnecting an audio peripheral clears the fallback lock and resumes routing.
        assertEquals(ConnectionResult.CONNECTED, hub.connect("ldac"))
        route = hub.state.value.audioRoute
        assertEquals(AudioRouteTarget.BLUETOOTH_EARBUDS, route.target)
        assertEquals("ldac", route.peripheralId)
        assertEquals(AudioRouteReason.BEST_CONNECTED_EARBUDS, route.reason)
        assertFalse(hub.state.value.fallbackToBose)
        assertFalse(hub.state.value.warnings.any { it.type == HubWarningType.EARBUD_DISCONNECTED_FALLBACK })
    }

    @Test
    fun disconnectingNonRoutedEarbudDoesNotTriggerFallback() {
        val hub = hubWithConnected(
            earbuds("ldac", codec = BluetoothCodec.LDAC),
            earbuds("sbc", codec = BluetoothCodec.SBC),
            mode = HubMode.MEDIA,
        )
        assertEquals(ConnectionResult.DISCONNECTED, hub.disconnect("sbc"))
        val state = hub.state.value
        assertEquals(AudioRouteTarget.BLUETOOTH_EARBUDS, state.audioRoute.target)
        assertEquals("ldac", state.audioRoute.peripheralId)
        assertEquals(AudioRouteReason.BEST_CONNECTED_EARBUDS, state.audioRoute.reason)
        assertFalse(state.fallbackToBose)
    }

    @Test
    fun unpairingRoutedEarbudFallsBackToBoseAndClearsOverride() {
        val hub = hubWithConnected(earbuds("buds", codec = BluetoothCodec.AAC), mode = HubMode.MEDIA)
        assertTrue(hub.overrideAudioRoute(AudioRouteTarget.BLUETOOTH_EARBUDS, "buds"))
        assertTrue(hub.unpair("buds"))
        val state = hub.state.value
        assertNull(state.peripheral("buds"))
        assertNull(state.manualAudioOverride)
        assertTrue(state.fallbackToBose)
        assertEquals(AudioRouteTarget.BOSE_OPEN_EAR, state.audioRoute.target)
        assertEquals(AudioRouteReason.FALLBACK_BOSE_ON_DISCONNECT, state.audioRoute.reason)
    }

    @Test
    fun disconnectingNonAudioPeripheralDoesNotDisturbAudioRoute() {
        val hub = hubWithConnected(
            earbuds("buds", codec = BluetoothCodec.AAC),
            gamepad("pad"),
            mode = HubMode.MEDIA,
        )
        val before = hub.state.value.audioRoute
        assertEquals(ConnectionResult.DISCONNECTED, hub.disconnect("pad"))
        assertEquals(before, hub.state.value.audioRoute)
        assertFalse(hub.state.value.fallbackToBose)
    }

    @Test
    fun disconnectingBoseOverrideEarbudDoesNotForceFallbackReason() {
        val hub = hubWithConnected(earbuds("buds", codec = BluetoothCodec.AAC), mode = HubMode.MEDIA)
        assertTrue(hub.overrideAudioRoute(AudioRouteTarget.BOSE_OPEN_EAR))
        assertEquals(ConnectionResult.DISCONNECTED, hub.disconnect("buds"))
        val state = hub.state.value
        assertEquals(AudioRouteTarget.BOSE_OPEN_EAR, state.audioRoute.target)
        assertEquals(AudioRouteReason.MANUAL_OVERRIDE_BOSE, state.audioRoute.reason)
        assertFalse(state.fallbackToBose)
        assertEquals(ManualAudioOverride(AudioRouteTarget.BOSE_OPEN_EAR), state.manualAudioOverride)
    }

    @Test
    fun disconnectAllDisconnectsEverythingAndFallsBackWhenAudioWasRouted() {
        val hub = hubWithConnected(
            earbuds("buds", codec = BluetoothCodec.AAC),
            keyboard("keyboard"),
            gamepad("pad"),
            mode = HubMode.MEDIA,
        )
        assertEquals(3, hub.state.value.activeConnectionCount)
        assertEquals(3, hub.disconnectAll())
        val state = hub.state.value
        assertEquals(0, state.activeConnectionCount)
        assertTrue(state.connectedPeripheralIds.isEmpty())
        assertEquals(AudioRouteTarget.BOSE_OPEN_EAR, state.audioRoute.target)
        assertEquals(AudioRouteReason.FALLBACK_BOSE_ON_DISCONNECT, state.audioRoute.reason)
        assertTrue(state.fallbackToBose)
        assertEquals(0, hub.disconnectAll())
    }

    @Test
    fun disconnectAllWithNoActivePeripheralsReturnsZero() {
        val hub = BluetoothPeripheralHub()
        assertEquals(0, hub.disconnectAll())
        assertEquals(AudioRouteReason.BOSE_DEFAULT, hub.state.value.audioRoute.reason)
        assertFalse(hub.state.value.fallbackToBose)
    }

    @Test
    fun unpairDisconnectedPeripheralDoesNotTriggerFallback() {
        val hub = BluetoothPeripheralHub()
        hub.pair(earbuds("buds", codec = BluetoothCodec.LDAC))
        hub.pairAndConnect(earbuds("connected", codec = BluetoothCodec.AAC))
        assertEquals("connected", hub.state.value.audioRoute.peripheralId)
        assertTrue(hub.unpair("buds"))
        assertEquals("connected", hub.state.value.audioRoute.peripheralId)
        assertFalse(hub.state.value.fallbackToBose)
    }

    // ---------------------------------------------------------------------
    // Codec updates and pure policy behavior
    // ---------------------------------------------------------------------

    @Test
    fun updateCodecCanPromoteSbcEarbudsToLowLatencyLc3InGaming() {
        val hub = BluetoothPeripheralHub()
        hub.pairAndConnect(earbuds("buds", codec = BluetoothCodec.SBC))
        hub.applyMode(HubMode.HYPER_GAMING)
        assertEquals(AudioRouteTarget.BOSE_OPEN_EAR, hub.state.value.audioRoute.target)
        assertTrue(hub.state.value.audioRoute.warnings.any { it.type == HubWarningType.HIGH_LATENCY_EARBUDS_IN_GAMING })

        assertTrue(hub.updateCodec("buds", BluetoothCodec.LE_AUDIO_LC3))
        val route = hub.state.value.audioRoute
        assertEquals(BluetoothCodec.LE_AUDIO_LC3, hub.peripheral("buds")!!.codec)
        assertEquals(AudioRouteTarget.BLUETOOTH_EARBUDS, route.target)
        assertEquals(AudioRouteReason.GAMING_LOW_LATENCY_BLUETOOTH, route.reason)
        assertTrue(route.warnings.isEmpty())
    }

    @Test
    fun updateCodecRejectsNonAudioAndUnknownPeripherals() {
        val hub = BluetoothPeripheralHub()
        hub.pairAndConnect(gamepad("pad"))
        hub.pairAndConnect(earbuds("buds"))
        assertFalse(hub.updateCodec("pad", BluetoothCodec.AAC))
        assertFalse(hub.updateCodec("missing", BluetoothCodec.AAC))
        assertEquals(BluetoothCodec.SBC, hub.peripheral("buds")!!.codec)
    }

    @Test
    fun purePolicyEvaluatesWithoutHubState() {
        val sbc = earbuds("sbc", codec = BluetoothCodec.SBC, connected = true)
        val route = AudioRoutePolicy.evaluate(
            peripherals = listOf(sbc),
            mode = HubMode.HYPER_GAMING,
        )
        assertEquals(AudioRouteTarget.BOSE_OPEN_EAR, route.target)
        assertEquals(AudioRouteReason.GAMING_BOSE_OPEN_EAR, route.reason)
        assertEquals(220, route.warnings.single().latencyMs)

        val lc3 = earbuds("lc3", codec = BluetoothCodec.LE_AUDIO_LC3, connected = true)
        val gamingRoute = AudioRoutePolicy.evaluate(listOf(lc3), HubMode.HYPER_GAMING)
        assertEquals(AudioRouteTarget.BLUETOOTH_EARBUDS, gamingRoute.target)
        assertEquals("lc3", gamingRoute.peripheralId)
    }

    @Test
    fun purePolicyManualOverrideToMissingPeripheralReportsDisconnectFallback() {
        val route = AudioRoutePolicy.evaluate(
            peripherals = emptyList(),
            mode = HubMode.MEDIA,
            manualOverride = ManualAudioOverride(AudioRouteTarget.BLUETOOTH_EARBUDS, "gone"),
        )
        assertEquals(AudioRouteTarget.BOSE_OPEN_EAR, route.target)
        assertEquals(AudioRouteReason.FALLBACK_BOSE_ON_DISCONNECT, route.reason)
        assertEquals(100, route.boseVolumePercent)
        assertFalse(route.isManualOverride)
    }

    @Test
    fun selectBestEarbudsReturnsNullWhenNoneConnected() {
        val disconnected = earbuds("buds", codec = BluetoothCodec.LDAC, connected = false)
        assertNull(AudioRoutePolicy.selectBestEarbuds(listOf(disconnected), HubMode.MEDIA))
        assertNull(AudioRoutePolicy.selectBestEarbuds(emptyList(), HubMode.HYPER_GAMING))
    }

    @Test
    fun policyDefaultModePrefersQualityThenBatteryThenId() {
        val lowerBattery = earbuds("a-high", codec = BluetoothCodec.AAC, battery = 50, connected = true)
        val higherBattery = earbuds("z-high", codec = BluetoothCodec.AAC, battery = 80, connected = true)
        val selected = AudioRoutePolicy.selectBestEarbuds(listOf(lowerBattery, higherBattery), HubMode.MEDIA)
        assertEquals("z-high", selected?.id)
    }

    @Test
    fun policyPrivacyWithConfigStillRespectsAncAndWarnings() {
        val nonAnc = earbuds("open", codec = BluetoothCodec.LDAC, anc = false, connected = true)
        val route = AudioRoutePolicy.evaluate(
            peripherals = listOf(nonAnc),
            mode = HubMode.AIRPLANE,
            config = BluetoothHubConfig(lowBatteryThresholdPercent = 20),
        )
        assertEquals(AudioRouteTarget.BLUETOOTH_EARBUDS, route.target)
        assertEquals(AudioRouteReason.PRIVACY_EARBUDS, route.reason)
        assertEquals(HubWarningType.PRIVACY_EARBUDS_WITHOUT_ANC, route.warnings.single().type)
    }
}
