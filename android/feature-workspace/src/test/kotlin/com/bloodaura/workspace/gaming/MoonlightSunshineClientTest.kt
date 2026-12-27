package com.bloodaura.workspace.gaming

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MoonlightSunshineClientTest {

    // ── Fixtures ────────────────────────────────────────────────────────────

    private val validMac = "AA:BB:CC:DD:EE:FF"
    private val validHyphenMac = "aa-bb-cc-dd-ee-ff"

    private fun testHost(
        id: String = "host-1",
        name: String = "Gaming Rig",
        address: String = "192.168.1.50",
        mac: String = validMac,
        paired: Boolean = true,
        hevc10: Boolean = true,
        av1: Boolean = false,
    ) = SunshineHost(
        id = id,
        name = name,
        address = address,
        macAddress = mac,
        paired = paired,
        uniqueId = "unique-$id",
        gpuType = "RTX 4090",
        supportsHevc10Bit = hevc10,
        supportsAv1 = av1,
    )

    private fun testApp(
        id: String = "100",
        title: String = "Steam Big Picture",
        hdr: Boolean = true,
        running: Boolean = false,
    ) = SunshineApp(id = id, title = title, isHdrSupported = hdr, isRunning = running)

    private class Harness(
        now: Long = 10_000L,
        pin: String = "4821",
        initialPreset: StreamPreset = StreamPreset.AURA_120HZ_COMPETITIVE,
    ) {
        var now: Long = now
        var pin: String = pin
        val sentPackets = mutableListOf<ByteArray>()
        val client = MoonlightSunshineClient(
            clock = { this@Harness.now },
            pinProvider = { this@Harness.pin },
            wakePacketSender = { sentPackets += it.copyOf() },
            initialPreset = initialPreset,
        )
        val state: SunshineClientState get() = client.state.value
    }

    private val serverInfoXml = """
        <root status_code="200">
            <hostname>Living Room Rig</hostname>
            <appversion>0.0.0</appversion>
            <GfeVersion>3.0</GfeVersion>
            <uniqueid>abc-123</uniqueid>
            <HttpsPort>47984</HttpsPort>
            <ExternalPort>47989</ExternalPort>
            <mac>AA:BB:CC:DD:EE:FF</mac>
            <LocalIP>192.168.1.99</LocalIP>
            <MaxLumaPixelsHEVC>1</MaxLumaPixelsHEVC>
            <ServerCodecModeSupport>6</ServerCodecModeSupport>
            <GPUType>NVIDIA RTX 4070</GPUType>
            <state>SUNSHINE_SERVER_FREE</state>
        </root>
    """.trimIndent()

    private val appListXml = """
        <root status_code="200">
            <App>
                <ID>100</ID>
                <AppTitle>Steam Big Picture</AppTitle>
                <IsHdrSupported>1</IsHdrSupported>
                <IsRunning>0</IsRunning>
            </App>
            <App>
                <ID>200</ID>
                <AppTitle>Cyberpunk 2077</AppTitle>
                <IsHdrSupported>1</IsHdrSupported>
                <IsRunning>1</IsRunning>
            </App>
            <App>
                <ID>300</ID>
                <AppTitle>Desktop</AppTitle>
                <IsHdrSupported>0</IsHdrSupported>
                <IsRunning>0</IsRunning>
            </App>
        </root>
    """.trimIndent()

    // ── Model serialization ─────────────────────────────────────────────────

    @Test
    fun serializableModels_roundTripJson() {
        val host = SunshineHost(
            id = "h1",
            name = "PC",
            address = "10.0.0.5",
            macAddress = validMac,
            paired = true,
            uniqueId = "uid-1",
            gpuType = "RTX 4080",
            supportsHevc10Bit = true,
            supportsAv1 = true,
        )
        val json = Json { encodeDefaults = true }
        val hostJson = json.encodeToString(host)
        assertEquals(host, json.decodeFromString<SunshineHost>(hostJson))
        assertTrue(hostJson.contains("\"httpPort\":47989"))
        assertTrue(hostJson.contains("\"httpsPort\":47984"))

        val app = SunshineApp(id = "42", title = "Steam", isHdrSupported = true, isRunning = true)
        assertEquals(app, json.decodeFromString<SunshineApp>(json.encodeToString(app)))

        val config = StreamLaunchConfig(
            hostId = "h1",
            appId = "42",
            width = 1920,
            height = 1200,
            fps = 120,
            bitrateKbps = 65_000,
            codec = StreamVideoCodec.HEVC_HDR10,
            hdr = true,
            surround51 = true,
            gameOptimization = true,
            playAudioOnHost = false,
        )
        assertEquals(config, Json.decodeFromString<StreamLaunchConfig>(Json.encodeToString(config)))

        assertEquals(StreamVideoCodec.HEVC, Json.decodeFromString<StreamVideoCodec>(Json.encodeToString(StreamVideoCodec.HEVC)))
        assertEquals(StreamPreset.AURA_90HZ_HDR_CINEMA, Json.decodeFromString<StreamPreset>(Json.encodeToString(StreamPreset.AURA_90HZ_HDR_CINEMA)))
    }

    @Test
    fun hostDefaults_matchSunshinePorts() {
        val host = SunshineHost(id = "h", name = "n", address = "a", macAddress = "")
        assertEquals(47989, host.httpPort)
        assertEquals(47984, host.httpsPort)
        assertFalse(host.paired)
        assertFalse(host.supportsHevc10Bit)
        assertFalse(host.supportsAv1)
        assertEquals("http://a:47989", host.httpBaseUrl)
        assertEquals("https://a:47984", host.httpsBaseUrl)
    }

    @Test
    fun launchConfigDefaults_areAura120Friendly() {
        val config = StreamLaunchConfig(hostId = "h", appId = "a")
        assertEquals(1920, config.width)
        assertEquals(1200, config.height)
        assertEquals(120, config.fps)
        assertEquals(65_000, config.bitrateKbps)
        assertEquals(StreamVideoCodec.HEVC, config.codec)
        assertFalse(config.hdr)
        assertFalse(config.surround51)
        assertTrue(config.gameOptimization)
        assertFalse(config.playAudioOnHost)
        assertEquals(4, StreamVideoCodec.entries.size)
    }

    // ── Presets ─────────────────────────────────────────────────────────────

    @Test
    fun streamPresets_matchSpecifiedTargetsAndBitrates() {
        val competitive = StreamPreset.AURA_120HZ_COMPETITIVE
        assertEquals(1920, competitive.width)
        assertEquals(1200, competitive.height)
        assertEquals(120, competitive.fps)
        assertEquals(120, competitive.refreshHz)
        assertEquals(65_000, competitive.bitrateKbps)
        assertEquals(65, competitive.bitrateMbps)
        assertFalse(competitive.hdr)
        assertEquals(StreamVideoCodec.HEVC, competitive.codec)
        assertEquals("1920×1200 @ 120Hz · 65 Mbps", competitive.targetLabel)

        val cinema = StreamPreset.AURA_90HZ_HDR_CINEMA
        assertEquals(1920, cinema.width)
        assertEquals(1200, cinema.height)
        assertEquals(90, cinema.fps)
        assertEquals(85_000, cinema.bitrateKbps)
        assertTrue(cinema.hdr)
        assertEquals(StreamVideoCodec.HEVC_HDR10, cinema.codec)

        val battery = StreamPreset.AURA_72HZ_BATTERY
        assertEquals(1920, battery.width)
        assertEquals(1200, battery.height)
        assertEquals(72, battery.fps)
        assertEquals(30_000, battery.bitrateKbps)
        assertFalse(battery.hdr)
        assertEquals(StreamVideoCodec.H264, battery.codec)

        val ultrawide = StreamPreset.ULTRAWIDE_VIRTUAL_120HZ
        assertEquals(2560, ultrawide.width)
        assertEquals(1080, ultrawide.height)
        assertEquals(120, ultrawide.fps)
        assertEquals(80_000, ultrawide.bitrateKbps)
        assertFalse(ultrawide.hdr)
        assertEquals("2560×1080", ultrawide.resolutionLabel)

        assertEquals(4, StreamPreset.entries.size)
        assertEquals(4, StreamPreset.entries.map { it.name }.toSet().size)
        assertEquals(2560, ultrawide.widthPx)
        assertEquals(1080, ultrawide.heightPx)
    }

    // ── Pure XML parsers ────────────────────────────────────────────────────

    @Test
    fun parseServerInfo_extractsAllFieldsAndCapabilities() {
        val info = SunshineXmlParser.parseServerInfo(serverInfoXml)
        assertNotNull(info)
        info!!
        assertEquals("Living Room Rig", info.hostname)
        assertEquals("0.0.0", info.appVersion)
        assertEquals("3.0", info.gfeVersion)
        assertEquals("abc-123", info.uniqueId)
        assertEquals(47984, info.httpsPort)
        assertEquals(47989, info.httpPort)
        assertEquals(validMac, info.macAddress)
        assertEquals("192.168.1.99", info.localIp)
        assertEquals("NVIDIA RTX 4070", info.gpuType)
        assertEquals("SUNSHINE_SERVER_FREE", info.state)
        assertEquals(1L, info.maxLumaPixelsHevc)
        assertEquals(6, info.serverCodecModeSupport)
        // MaxLumaPixelsHEVC > 0 and ServerCodecModeSupport bit 2 (AV1).
        assertTrue(info.supportsHevc10Bit)
        assertTrue(info.supportsAv1)
    }

    @Test
    fun parseServerInfo_respectsExplicitCapabilityOverridesAndDefaults() {
        val xml = """
            <root status_code="200">
                <hostname>Minimal</hostname>
                <SupportsHevc10Bit>1</SupportsHevc10Bit>
                <SupportsAv1>0</SupportsAv1>
            </root>
        """.trimIndent()
        val info = parseSunshineServerInfo(xml)!!
        assertEquals("Minimal", info.hostname)
        assertEquals(47989, info.httpPort)
        assertEquals(47984, info.httpsPort)
        assertTrue(info.supportsHevc10Bit)
        assertFalse(info.supportsAv1)
    }

    @Test
    fun parseServerInfo_decodesXmlEntitiesAndCdata() {
        val xml = """
            <root status_code="200">
                <hostname>Alex &amp; Sam&#39;s &lt;PC&gt; &#x1F3AE;</hostname>
                <uniqueid><![CDATA[uid-&-123]]></uniqueid>
                <GfeVersion>v3 &quot;beta&quot;</GfeVersion>
                <mac>AA:BB:CC:DD:EE:FF</mac>
            </root>
        """.trimIndent()
        val info = parseSunshineServerInfo(xml)!!
        assertEquals("Alex & Sam's <PC> \uD83C\uDFAE", info.hostname)
        assertEquals("uid-&-123", info.uniqueId)
        assertEquals("v3 \"beta\"", info.gfeVersion)
    }

    @Test
    fun parseServerInfo_rejectsMalformedOrNon200Payloads() {
        assertNull(parseSunshineServerInfo(""))
        assertNull(parseSunshineServerInfo("   "))
        assertNull(parseSunshineServerInfo("<html><body>nope</body></html>"))
        assertNull(parseSunshineServerInfo("<root status_code=\"500\"><hostname>X</hostname></root>"))
        assertNull(parseSunshineServerInfo("<root status_code=\"200\"><unrelated>1</unrelated></root>"))
        // Missing status_code defaults to success if a recognizable field exists.
        val noStatus = parseSunshineServerInfo("<root><hostname>No Status</hostname></root>")
        assertNotNull(noStatus)
        assertEquals("No Status", noStatus!!.hostname)
    }

    @Test
    fun parseAppList_extractsAppsAndFlags() {
        val apps = SunshineXmlParser.parseAppList(appListXml)
        assertEquals(3, apps.size)
        assertEquals(SunshineApp("100", "Steam Big Picture", isHdrSupported = true, isRunning = false), apps[0])
        assertEquals(SunshineApp("200", "Cyberpunk 2077", isHdrSupported = true, isRunning = true), apps[1])
        assertEquals(SunshineApp("300", "Desktop", isHdrSupported = false, isRunning = false), apps[2])
    }

    @Test
    fun parseAppList_handlesEntitiesDuplicatesAndTitleFallback() {
        val xml = """
            <root status_code="200">
                <App><ID>1</ID><AppTitle>Tom &amp; Jerry</AppTitle><IsHdrSupported>true</IsHdrSupported></App>
                <App><ID>1</ID><AppTitle>Duplicate</AppTitle></App>
                <App><ID>2</ID><IsHdrSupported>no</IsHdrSupported><IsRunning>yes</IsRunning></App>
                <App><AppTitle>No Id</AppTitle></App>
                <App><ID> </ID><AppTitle>Blank Id</AppTitle></App>
            </root>
        """.trimIndent()
        val apps = parseSunshineAppList(xml)
        assertEquals(2, apps.size)
        assertEquals("1", apps[0].id)
        assertEquals("Tom & Jerry", apps[0].title)
        assertTrue(apps[0].isHdrSupported)
        assertFalse(apps[0].isRunning)
        assertEquals("2", apps[1].id)
        assertEquals("App 2", apps[1].title)
        assertFalse(apps[1].isHdrSupported)
        assertTrue(apps[1].isRunning)
    }

    @Test
    fun parseAppList_returnsEmptyForMalformedOrNon200Payloads() {
        assertTrue(parseSunshineAppList("").isEmpty())
        assertTrue(parseSunshineAppList("<root></root>").isEmpty())
        assertTrue(parseSunshineAppList("<root status_code=\"401\"><App><ID>1</ID></App></root>").isEmpty())
        assertTrue(parseSunshineAppList("<notxml><App><ID>1</ID></App></notxml>").isEmpty())
    }

    // ── Wake-on-LAN ─────────────────────────────────────────────────────────

    @Test
    fun wol_buildsExact102ByteMagicPacketWithSixFfAndSixteenMacRepetitions() {
        val packet = WakeOnLan.buildMagicPacket(validMac)
        assertNotNull(packet)
        assertEquals(102, packet!!.size)
        assertEquals(WakeOnLan.MAGIC_PACKET_SIZE, packet.size)
        val expectedHeader = ByteArray(6) { 0xFF.toByte() }
        assertArrayEquals(expectedHeader, packet.copyOfRange(0, 6))
        val expectedMac = byteArrayOf(
            0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(),
            0xDD.toByte(), 0xEE.toByte(), 0xFF.toByte(),
        )
        for (rep in 0 until 16) {
            val offset = 6 + rep * 6
            assertArrayEquals(expectedMac, packet.copyOfRange(offset, offset + 6))
        }
    }

    @Test
    fun wol_acceptsColonAndHyphenFormatsRegardlessOfCase() {
        assertTrue(isValidMacAddress(validMac))
        assertTrue(isValidMacAddress(validHyphenMac))
        assertTrue(WakeOnLan.isValidMacAddress("01:23:45:67:89:ab"))
        assertEquals("AA:BB:CC:DD:EE:FF", WakeOnLan.normalizeMacAddress(validHyphenMac))
        assertEquals("AA:BB:CC:DD:EE:FF", WakeOnLan.normalizeMacAddress("  $validMac  "))
        val colonPacket = WakeOnLan.buildMagicPacket(validMac)!!
        val hyphenPacket = WakeOnLan.buildMagicPacket(validHyphenMac)!!
        assertArrayEquals(colonPacket, hyphenPacket)
    }

    @Test
    fun wol_rejectsMalformedMacAddresses() {
        val invalid = listOf(
            "",
            "AA:BB:CC:DD:EE",
            "AA:BB:CC:DD:EE:FF:00",
            "AA:BB-CC:DD:EE:FF",
            "AA:BB:CC:DD:EE:GG",
            "AABBCCDDEEFF",
            "AA.BB.CC.DD.EE.FF",
        )
        for (mac in invalid) {
            assertFalse("Expected invalid: '$mac'", WakeOnLan.isValidMacAddress(mac))
            assertNull("Expected null packet for '$mac'", WakeOnLan.buildMagicPacket(mac))
            assertNull(WakeOnLan.normalizeMacAddress(mac))
        }
        val trailingSpace = "AA:BB:CC:DD:EE:FF "
        assertTrue(WakeOnLan.isValidMacAddress(trailingSpace))
        assertThrows(IllegalArgumentException::class.java) {
            WakeOnLan.buildMagicPacketOrThrow("NOT-A-MAC")
        }
    }

    @Test
    fun wol_parseMacAddressReturnsSixBytes() {
        val bytes = WakeOnLan.parseMacAddress(validHyphenMac)!!
        assertEquals(6, bytes.size)
        assertEquals(0xAA, bytes[0].toInt() and 0xFF)
        assertEquals(0xBB, bytes[1].toInt() and 0xFF)
        assertEquals(0xCC, bytes[2].toInt() and 0xFF)
        assertEquals(0xDD, bytes[3].toInt() and 0xFF)
        assertEquals(0xEE, bytes[4].toInt() and 0xFF)
        assertEquals(0xFF, bytes[5].toInt() and 0xFF)
        assertNull(WakeOnLan.parseMacAddress("bad"))
        assertEquals(102, buildWakeOnLanMagicPacket(validMac)!!.size)
    }

    // ── Pairing state machine ───────────────────────────────────────────────

    private fun pairingMachine(
        now: Long = 1_000L,
        pin: String = "4821",
        ttl: Long = 120_000L,
    ): Triple<SunshinePairingStateMachine, () -> Long, (String) -> Unit> {
        var current = now
        var nextPin = pin
        val machine = SunshinePairingStateMachine(
            hostId = "host-1",
            clock = { current },
            pinProvider = { nextPin },
            pinTtlMillis = ttl,
        )
        return Triple(machine, { current }, { nextPin = it })
    }

    @Test
    fun pairing_happyPathUnpairedToPaired() {
        val (machine, _, _) = pairingMachine()
        assertEquals(PairingState.UNPAIRED, machine.status.state)
        assertFalse(machine.status.isActive)

        val generated = machine.start()
        assertEquals(PairingState.PIN_GENERATED, generated.state)
        assertEquals("4821", generated.pin)
        assertEquals("host-1", generated.hostId)
        assertEquals(1_000L, generated.pinGeneratedAtMillis)
        assertEquals(121_000L, generated.expiresAtMillis)

        val challenge = machine.sendChallenge("chal-1")
        assertEquals(PairingState.CHALLENGE_SENT, challenge.state)
        assertEquals("chal-1", challenge.challengeId)
        assertEquals(1_000L, challenge.challengeSentAtMillis)

        val paired = machine.complete(accepted = true)
        assertEquals(PairingState.PAIRED, paired.state)
        assertEquals(1_000L, paired.pairedAtMillis)
        assertNull(paired.failureReason)
        assertTrue(paired.isPaired)
        assertTrue(paired.isTerminal)
        assertEquals(paired, machine.status)
    }

    @Test
    fun pairing_rejectionTransitionsToFailedWithReasonAndAttempts() {
        val (machine, _, _) = pairingMachine()
        machine.start()
        machine.sendChallenge("chal-x")
        val rejected = machine.submitChallengeResult(accepted = false, reason = "User entered wrong PIN")
        assertEquals(PairingState.FAILED, rejected.state)
        assertEquals("User entered wrong PIN", rejected.failureReason)
        assertEquals(1, rejected.attempts)
        assertTrue(rejected.isTerminal)
        assertFalse(rejected.isPaired)
        assertNull(rejected.pairedAtMillis)

        // Second rejection via regenerate increments attempts again.
        machine.generatePin()
        machine.sendChallenge()
        val rejectedAgain = machine.complete(false)
        assertEquals(PairingState.FAILED, rejectedAgain.state)
        assertEquals("Pairing rejected by host", rejectedAgain.failureReason)
        assertEquals(2, rejectedAgain.attempts)
    }

    @Test
    fun pairing_invalidTransitionsLeaveStateUntouched() {
        val (machine, _, _) = pairingMachine()
        // Cannot send challenge or complete before generating PIN.
        assertEquals(PairingState.UNPAIRED, machine.sendChallenge().state)
        assertEquals(PairingState.UNPAIRED, machine.complete(true).state)

        machine.start()
        // Cannot complete before sending the challenge.
        assertEquals(PairingState.PIN_GENERATED, machine.complete(true).state)
        machine.sendChallenge()
        // Cannot send a second challenge while challenge is pending.
        val duplicate = machine.sendChallenge("another")
        assertEquals(PairingState.CHALLENGE_SENT, duplicate.state)
        assertEquals("challenge-host-1-1000", duplicate.challengeId)

        machine.complete(true)
        // Paired is terminal for generatePin/reset via reset only.
        assertEquals(PairingState.PAIRED, machine.generatePin().state)
        assertEquals(PairingState.PAIRED, machine.fail("cannot fail paired").state)
    }

    @Test
    fun pairing_defaultChallengeIdUsesHostAndDeterministicClock() {
        var now = 5_000L
        val machine = SunshinePairingStateMachine(
            hostId = "rig-7",
            clock = { now },
            pinProvider = { "0007" },
        )
        machine.start()
        now = 6_234L
        val status = machine.sendChallenge()
        assertEquals("challenge-rig-7-6234", status.challengeId)
        assertEquals(6_234L, status.challengeSentAtMillis)
    }

    @Test
    fun pairing_expiredPinFailsBeforeChallenge() {
        val timed = machineWithMutableClock()
        timed.machine.start()
        assertEquals(PairingState.PIN_GENERATED, timed.machine.status.state)
        assertFalse(timed.machine.isExpired())
        timed.now = 1_501L
        assertTrue(timed.machine.isExpired())
        val failed = timed.machine.sendChallenge()
        assertEquals(PairingState.FAILED, failed.state)
        assertTrue(failed.failureReason!!.contains("expired"))
        assertNull(failed.challengeId)
    }

    private class TimedMachine(val machine: SunshinePairingStateMachine) {
        var now: Long = 1_000L
    }

    private fun machineWithMutableClock(): TimedMachine {
        var holder: TimedMachine? = null
        val machine = SunshinePairingStateMachine(
            hostId = "host-1",
            clock = { holder?.now ?: 1_000L },
            pinProvider = { "4821" },
            pinTtlMillis = 500L,
        )
        val timed = TimedMachine(machine)
        holder = timed
        return timed
    }

    @Test
    fun pairing_expiredPinFailsOnCompletion() {
        val timed = machineWithMutableClock()
        timed.machine.start()
        timed.machine.sendChallenge()
        timed.now = 5_000L
        val failed = timed.machine.complete(true)
        assertEquals(PairingState.FAILED, failed.state)
        assertTrue(failed.failureReason!!.contains("expired"))
        assertNull(failed.pairedAtMillis)
    }

    @Test
    fun pairing_invalidPinProviderFailsSafely() {
        val (machine, _, _) = pairingMachine(pin = "12")
        val failed = machine.start()
        assertEquals(PairingState.FAILED, failed.state)
        assertNull(failed.pin)
        assertTrue(failed.failureReason!!.contains("4 digits"))
        assertFalse(SunshinePairingStateMachine.isValidPin("12"))
        assertFalse(SunshinePairingStateMachine.isValidPin("12a4"))
        assertFalse(SunshinePairingStateMachine.isValidPin("12345"))
        assertTrue(SunshinePairingStateMachine.isValidPin(" 0123 "))
    }

    @Test
    fun pairing_failResetAndAttemptsCeiling() {
        val (machine, _, _) = pairingMachine()
        machine.start()
        machine.sendChallenge()
        machine.fail("Network timeout")
        assertEquals(PairingState.FAILED, machine.status.state)
        assertEquals("Network timeout", machine.status.failureReason)
        assertEquals(1, machine.status.attempts)
        assertFalse(machine.hasExhaustedAttempts())
        machine.fail("Network timeout")
        assertEquals(1, machine.status.attempts) // deduplicates identical failure
        machine.start()
        machine.sendChallenge()
        machine.complete(false)
        machine.start()
        machine.sendChallenge()
        machine.complete(false)
        assertTrue(machine.hasExhaustedAttempts())

        val reset = machine.reset()
        assertEquals(PairingState.UNPAIRED, reset.state)
        assertEquals(0, reset.attempts)
        assertNull(reset.pin)
        assertNull(reset.failureReason)
        assertFalse(machine.isExpired())
    }

    // ── Adaptive bitrate governor ───────────────────────────────────────────

    @Test
    fun governor_initialClampAndResetWithinBounds() {
        val low = AdaptiveBitrateGovernor(initialBitrateKbps = 1_000)
        assertEquals(8_000, low.currentBitrateKbps)
        val high = AdaptiveBitrateGovernor(initialBitrateKbps = 999_000)
        assertEquals(150_000, high.currentBitrateKbps)
        val custom = AdaptiveBitrateGovernor(
            initialBitrateKbps = 65_000,
            minBitrateKbps = 2_000,
            maxBitrateKbps = 500_000,
        )
        assertEquals(8_000, custom.minKbps)
        assertEquals(150_000, custom.maxKbps)
        custom.reset(20_000)
        assertEquals(20_000, custom.currentBitrateKbps)
        assertEquals(0, custom.cooldownSamples)
        assertEquals(0, custom.consecutiveHealthySamples)
    }

    @Test
    fun governor_moderatePressureStepsDownTenPercentAndAppliesCooldown() {
        val governor = AdaptiveBitrateGovernor(initialBitrateKbps = 65_000)
        val loss = governor.observe(StreamNetworkStats(packetLossPercent = 3f))
        assertEquals(BitrateAdjustment.DECREASE, loss.adjustment)
        assertEquals(65_000, loss.previousBitrateKbps)
        assertEquals(58_500, loss.bitrateKbps)
        assertEquals(58_500, governor.currentBitrateKbps)
        assertEquals(2, governor.cooldownSamples)
        assertTrue(loss.reason.contains("moderate"))

        val decode = AdaptiveBitrateGovernor(65_000).observe(StreamNetworkStats(decodeMs = 9.5f))
        assertEquals(58_500, decode.bitrateKbps)
        val rtt = AdaptiveBitrateGovernor(65_000).observe(StreamNetworkStats(rttMs = 36f))
        assertEquals(58_500, rtt.bitrateKbps)
        val thermal = AdaptiveBitrateGovernor(65_000).observe(StreamNetworkStats(thermalPressure = 0.7f))
        assertEquals(58_500, thermal.bitrateKbps)
    }

    @Test
    fun governor_severePressureStepsDownTwentyPercent() {
        val loss = AdaptiveBitrateGovernor(65_000).observe(StreamNetworkStats(packetLossPercent = 9f))
        assertEquals(BitrateAdjustment.DECREASE, loss.adjustment)
        assertEquals(52_000, loss.bitrateKbps)
        assertTrue(loss.reason.contains("severe"))

        assertEquals(52_000, AdaptiveBitrateGovernor(65_000).observe(StreamNetworkStats(decodeMs = 17f)).bitrateKbps)
        assertEquals(52_000, AdaptiveBitrateGovernor(65_000).observe(StreamNetworkStats(rttMs = 60f)).bitrateKbps)
        assertEquals(52_000, AdaptiveBitrateGovernor(65_000).observe(StreamNetworkStats(thermalPressure = 0.9f)).bitrateKbps)
    }

    @Test
    fun governor_holdsWithinHysteresisBandAndResetsHealthyStreak() {
        val governor = AdaptiveBitrateGovernor(65_000)
        // Healthy sample starts a streak.
        val first = governor.observe(StreamNetworkStats(packetLossPercent = 0.2f, decodeMs = 4f, rttMs = 15f))
        assertEquals(BitrateAdjustment.HOLD, first.adjustment)
        assertEquals(1, governor.consecutiveHealthySamples)
        // Neutral (hysteresis band) resets the streak without decreasing.
        val neutral = governor.observe(StreamNetworkStats(packetLossPercent = 1.5f, decodeMs = 4f, rttMs = 15f))
        assertEquals(BitrateAdjustment.HOLD, neutral.adjustment)
        assertEquals(65_000, neutral.bitrateKbps)
        assertEquals(0, governor.consecutiveHealthySamples)
        // A sample above healthy but below moderate also resets.
        governor.observe(StreamNetworkStats(rttMs = 25f))
        assertEquals(0, governor.consecutiveHealthySamples)
        assertEquals(65_000, governor.currentBitrateKbps)
    }

    @Test
    fun governor_increasesOnlyAfterThreeConsecutiveHealthySamples() {
        val governor = AdaptiveBitrateGovernor(65_000)
        val healthy = StreamNetworkStats(packetLossPercent = 0.1f, decodeMs = 3f, rttMs = 12f, thermalPressure = 0.2f)
        assertEquals(BitrateAdjustment.HOLD, governor.observe(healthy).adjustment)
        assertEquals(BitrateAdjustment.HOLD, governor.observe(healthy).adjustment)
        val third = governor.observe(healthy)
        assertEquals(BitrateAdjustment.INCREASE, third.adjustment)
        // 5% step of 65_000 = 3_250 -> 68_250.
        assertEquals(68_250, third.bitrateKbps)
        assertEquals(68_250, governor.currentBitrateKbps)
        assertEquals(2, governor.cooldownSamples)
    }

    @Test
    fun governor_cooldownBlocksImmediateIncreaseAfterDecrease() {
        val governor = AdaptiveBitrateGovernor(65_000)
        val down = governor.observe(StreamNetworkStats(packetLossPercent = 3f))
        assertEquals(58_500, down.bitrateKbps)
        val healthy = StreamNetworkStats(packetLossPercent = 0.1f, decodeMs = 3f, rttMs = 10f)
        // Cooldown = 2: two healthy samples hold without starting a streak.
        repeat(2) {
            val held = governor.observe(healthy)
            assertEquals(BitrateAdjustment.HOLD, held.adjustment)
            assertEquals(58_500, held.bitrateKbps)
            assertEquals(0, governor.consecutiveHealthySamples)
        }
        assertEquals(0, governor.cooldownSamples)
        // Now three healthy samples are needed to climb back up.
        assertEquals(BitrateAdjustment.HOLD, governor.observe(healthy).adjustment)
        assertEquals(BitrateAdjustment.HOLD, governor.observe(healthy).adjustment)
        val up = governor.observe(healthy)
        assertEquals(BitrateAdjustment.INCREASE, up.adjustment)
        assertEquals(61_425, up.bitrateKbps) // 58_500 * 1.05 = 61_425
    }

    @Test
    fun governor_clampsAtMinimumAndMaximum() {
        val atMinimum = AdaptiveBitrateGovernor(initialBitrateKbps = 8_000)
        val minHold = atMinimum.observe(StreamNetworkStats(packetLossPercent = 10f))
        assertEquals(BitrateAdjustment.HOLD, minHold.adjustment)
        assertEquals(8_000, minHold.bitrateKbps)
        assertTrue(minHold.reason.contains("minimum"))
        // A series of severe samples never dips below 8 Mbps.
        repeat(20) {
            atMinimum.observe(StreamNetworkStats(decodeMs = 25f, thermalPressure = 1f))
        }
        assertEquals(8_000, atMinimum.currentBitrateKbps)

        val atMaximum = AdaptiveBitrateGovernor(initialBitrateKbps = 150_000)
        val healthy = StreamNetworkStats(packetLossPercent = 0f, decodeMs = 2f, rttMs = 5f, thermalPressure = 0f)
        assertEquals(BitrateAdjustment.HOLD, atMaximum.observe(healthy).adjustment)
        assertEquals(BitrateAdjustment.HOLD, atMaximum.observe(healthy).adjustment)
        val maxHold = atMaximum.observe(healthy)
        assertEquals(BitrateAdjustment.HOLD, maxHold.adjustment)
        assertEquals("at maximum bitrate", maxHold.reason)
        assertEquals(150_000, atMaximum.currentBitrateKbps)
    }

    @Test
    fun governor_sanitizesNonFiniteAndOutOfRangeStats() {
        val stats = StreamNetworkStats(
            packetLossPercent = Float.NaN,
            decodeMs = Float.POSITIVE_INFINITY,
            rttMs = -50f,
            thermalPressure = 9f,
        ).sanitized()
        assertEquals(0f, stats.packetLossPercent, 0.0001f)
        assertEquals(0f, stats.decodeMs, 0.0001f)
        assertEquals(0f, stats.rttMs, 0.0001f)
        assertEquals(1f, stats.thermalPressure, 0.0001f)

        val governor = AdaptiveBitrateGovernor(65_000)
        // thermalPressure clamps to 1.0 -> severe.
        val decision = governor.observe(StreamNetworkStats(thermalPressure = 9f))
        assertEquals(BitrateAdjustment.DECREASE, decision.adjustment)
        assertEquals(52_000, decision.bitrateKbps)
        // NaN stats sanitize to 0 -> healthy, not a crash.
        val nanDecision = AdaptiveBitrateGovernor(65_000).observe(
            StreamNetworkStats(Float.NaN, Float.NaN, Float.NaN, Float.NaN),
        )
        assertEquals(BitrateAdjustment.HOLD, nanDecision.adjustment)
        assertEquals(65_000, nanDecision.bitrateKbps)
    }

    @Test
    fun governor_stepsSmoothlyOverManySevereSamples() {
        val governor = AdaptiveBitrateGovernor(150_000)
        var previous = 150_000
        repeat(30) {
            val decision = governor.observe(StreamNetworkStats(packetLossPercent = 20f))
            if (decision.adjustment == BitrateAdjustment.DECREASE) {
                assertTrue(decision.bitrateKbps < previous)
                // No single step exceeds the 20% severe cap.
                assertTrue(previous - decision.bitrateKbps <= (previous * 0.20f).toInt() + 2)
            }
            assertTrue(decision.bitrateKbps in 8_000..150_000)
            previous = decision.bitrateKbps
        }
        assertEquals(8_000, governor.currentBitrateKbps)
    }

    // ── Client host CRUD ────────────────────────────────────────────────────

    @Test
    fun clientHostCrud_addNormalizesUpdatesAndRemoves() {
        val h = Harness()
        assertTrue(h.client.addHost(
            testHost(mac = validHyphenMac).copy(name = "  ", httpPort = 0, httpsPort = 70_000),
        ))
        val added = h.client.getHost("host-1")!!
        assertEquals("192.168.1.50", added.name)
        assertEquals("AA:BB:CC:DD:EE:FF", added.macAddress)
        assertEquals(47989, added.httpPort)
        assertEquals(47984, added.httpsPort)
        assertEquals("host-1", h.state.activeHostId)
        assertEquals(1, h.state.hosts.size)

        assertFalse(h.client.addHost(testHost())) // duplicate id
        assertFalse(h.client.addHost(testHost(id = " ", address = "1.2.3.4")))
        assertFalse(h.client.addHost(testHost(id = "noaddr", address = "  ")))
        assertTrue(h.state.lastError != null)

        assertFalse(h.client.updateHost(testHost(id = "missing")))
        assertTrue(h.client.updateHost(added.copy(name = "Renamed Rig", httpPort = 48000, paired = false)))
        assertEquals("Renamed Rig", h.client.getHost("host-1")!!.name)
        assertEquals(48000, h.client.getHost("host-1")!!.httpPort)
        assertFalse(h.client.getHost("host-1")!!.paired)

        assertTrue(h.client.addHost(testHost(id = "host-2", name = "Laptop", address = "192.168.1.60")))
        assertEquals(2, h.state.hosts.size)
        assertTrue(h.client.selectHost("host-2"))
        assertEquals("host-2", h.state.activeHostId)
        assertFalse(h.client.selectHost("missing"))

        assertTrue(h.client.removeHost("host-1"))
        assertFalse(h.client.removeHost("host-1"))
        assertEquals(listOf("host-2"), h.state.hosts.map { it.id })
        assertEquals("host-2", h.state.activeHostId)

        // Removing the active host clears selection and app list.
        h.client.setApps("host-2", listOf(testApp()))
        assertTrue(h.client.removeHost("host-2"))
        assertNull(h.state.activeHostId)
        assertTrue(h.state.apps.isEmpty())
        assertNull(h.state.selectedAppId)
    }

    @Test
    fun clientHostCrud_selectHostSwapsActiveAppListAndSelection() {
        val h = Harness()
        h.client.addHost(testHost(id = "a"))
        h.client.addHost(testHost(id = "b", name = "Laptop", address = "192.168.1.60"))
        h.client.setApps("a", listOf(testApp(id = "1", title = "Game A")))
        h.client.setApps("b", listOf(testApp(id = "2", title = "Game B"), testApp(id = "3", title = "Game C")))
        assertTrue(h.client.selectHost("b"))
        assertEquals(listOf("2", "3"), h.state.apps.map { it.id })
        assertTrue(h.client.selectApp("2"))
        assertEquals("2", h.state.selectedAppId)
        assertTrue(h.client.selectHost("a"))
        assertEquals(listOf("1"), h.state.apps.map { it.id })
        assertNull(h.state.selectedAppId)
    }

    @Test
    fun clientApps_dedupeSanitizeAndParseXml() {
        val h = Harness()
        h.client.addHost(testHost())
        assertTrue(h.client.setApps(
            "host-1",
            listOf(
                SunshineApp(" 100 ", "  ", isHdrSupported = true),
                SunshineApp("100", "Duplicate"),
                SunshineApp("", "Blank"),
                SunshineApp("200", "Desktop"),
            ),
        ))
        assertEquals(2, h.state.apps.size)
        assertEquals("100", h.state.apps[0].id)
        assertEquals("App 100", h.state.apps[0].title)
        assertEquals("200", h.state.apps[1].id)

        assertTrue(h.client.selectApp("200"))
        assertEquals("200", h.state.selectedAppId)
        assertFalse(h.client.selectApp("999"))
        assertFalse(h.client.selectApp("  "))

        assertTrue(h.client.markAppRunning("200", true))
        assertTrue(h.client.getApp("200")!!.isRunning)
        assertEquals(true, h.state.apps.first { it.id == "200" }.isRunning)
        assertFalse(h.client.markAppRunning("999", true))
        assertFalse(h.client.setApps("missing", listOf(testApp())))
        assertFalse(h.client.applyAppListXml("missing", appListXml).isNotEmpty())

        val parsed = h.client.applyAppListXml("host-1", appListXml)
        assertEquals(3, parsed.size)
        assertEquals(listOf("100", "200", "300"), h.state.apps.map { it.id })
        assertEquals("200", h.state.selectedAppId) // id still exists after refresh

        // Refreshing with a list that drops the selected app clears the selection.
        h.client.setApps("host-1", listOf(testApp(id = "100")))
        assertNull(h.state.selectedAppId)
        assertEquals(1, h.state.apps.size)
        assertTrue(h.client.clearApps("host-1"))
        assertTrue(h.state.apps.isEmpty())
        assertTrue(h.client.getApps().isEmpty())
    }

    @Test
    fun clientServerInfoXml_mergesCapabilitiesAndPorts() {
        val h = Harness()
        h.client.addHost(testHost(paired = false, hevc10 = false, av1 = false).copy(
            name = "Placeholder",
            uniqueId = "",
            gpuType = "",
            httpPort = 1234,
            httpsPort = 5678,
        ))
        assertTrue(h.client.applyServerInfoXml("host-1", serverInfoXml))
        val updated = h.client.getHost("host-1")!!
        assertEquals("Living Room Rig", updated.name)
        assertEquals("abc-123", updated.uniqueId)
        assertEquals("NVIDIA RTX 4070", updated.gpuType)
        assertEquals(47989, updated.httpPort)
        assertEquals(47984, updated.httpsPort)
        assertEquals(validMac, updated.macAddress)
        assertTrue(updated.supportsHevc10Bit)
        assertTrue(updated.supportsAv1)
        assertFalse(updated.paired) // pairing flag not touched by serverinfo
        assertNotNull(h.state.lastServerInfo)
        assertEquals("Living Room Rig", h.state.lastServerInfo!!.hostname)

        assertFalse(h.client.applyServerInfoXml("host-1", "<xml/>"))
        assertFalse(h.client.applyServerInfoXml("missing", serverInfoXml))
    }

    // ── Client pairing integration ──────────────────────────────────────────

    @Test
    fun clientPairing_completeHandshakeMarksHostPaired() {
        val h = Harness(now = 20_000L, pin = "1357")
        h.client.addHost(testHost(paired = false))
        val generated = h.client.beginPairing()!!
        assertEquals(PairingState.PIN_GENERATED, generated.state)
        assertEquals("1357", generated.pin)
        assertEquals("host-1", h.state.pairingHostId)
        assertEquals(PairingState.PIN_GENERATED, h.state.pairing.state)

        h.now = 25_000L
        val challenge = h.client.sendPairingChallenge()!!
        assertEquals(PairingState.CHALLENGE_SENT, challenge.state)
        assertEquals("challenge-host-1-25000", challenge.challengeId)

        h.now = 30_000L
        val paired = h.client.completePairing(accepted = true)!!
        assertEquals(PairingState.PAIRED, paired.state)
        assertEquals(30_000L, paired.pairedAtMillis)
        assertTrue(h.client.getHost("host-1")!!.paired)
        assertEquals(PairingState.PAIRED, h.state.pairing.state)
        assertNull(h.state.lastError)
    }

    @Test
    fun clientPairing_rejectionAndResetPreserveUnpairedHost() {
        val h = Harness(pin = "9999")
        h.client.addHost(testHost(paired = false))
        h.client.beginPairing()
        h.client.sendPairingChallenge()
        val failed = h.client.completePairing(accepted = false, reason = "PIN rejected on host")!!
        assertEquals(PairingState.FAILED, failed.state)
        assertEquals("PIN rejected on host", failed.failureReason)
        assertFalse(h.client.getHost("host-1")!!.paired)
        assertEquals("PIN rejected on host", h.state.lastError)

        val reset = h.client.resetPairing()
        assertEquals(PairingState.UNPAIRED, reset.state)
        assertNull(h.state.pairingHostId)
        assertNull(h.state.lastError)
        assertNull(h.client.sendPairingChallenge())
        assertNull(h.client.completePairing(true))

        assertNull(h.client.beginPairing("missing"))
        h.client.beginPairing()
        assertEquals(PairingState.PIN_GENERATED, h.state.pairing.state)
        val forceFailed = h.client.failPairing("Bluetooth mesh issue")!!
        assertEquals(PairingState.FAILED, forceFailed.state)
        assertEquals("Bluetooth mesh issue", h.state.lastError)
    }

    @Test
    fun clientPairing_switchingHostOrRemovingHostResetsPairing() {
        val h = Harness(pin = "1234")
        h.client.addHost(testHost(id = "a", paired = false))
        h.client.addHost(testHost(id = "b", address = "192.168.1.60", paired = false))
        h.client.selectHost("a")
        h.client.beginPairing()
        assertEquals("a", h.state.pairingHostId)
        h.client.selectHost("b")
        assertNull(h.state.pairingHostId)
        assertEquals(PairingState.UNPAIRED, h.state.pairing.state)

        h.client.beginPairing()
        h.client.sendPairingChallenge()
        assertTrue(h.client.removeHost("b"))
        assertNull(h.state.pairingHostId)
        assertEquals(PairingState.UNPAIRED, h.state.pairing.state)
        assertNull(h.client.completePairing(true))
    }

    // ── Launch config resolution ────────────────────────────────────────────

    @Test
    fun buildLaunchConfig_resolvesHdrOnlyWithCapableHostAndApp() {
        val h = Harness()
        val capableHost = testHost(hevc10 = true)
        val hdrApp = testApp(hdr = true)
        val sdrApp = testApp(hdr = false)

        val hdrConfig = h.client.buildLaunchConfig(capableHost, hdrApp, StreamPreset.AURA_90HZ_HDR_CINEMA)
        assertEquals(StreamVideoCodec.HEVC_HDR10, hdrConfig.codec)
        assertTrue(hdrConfig.hdr)
        assertEquals(1920, hdrConfig.width)
        assertEquals(1200, hdrConfig.height)
        assertEquals(90, hdrConfig.fps)
        assertEquals(85_000, hdrConfig.bitrateKbps)
        assertEquals("host-1", hdrConfig.hostId)
        assertEquals("100", hdrConfig.appId)
        assertFalse(hdrConfig.surround51)
        assertTrue(hdrConfig.gameOptimization)
        assertFalse(hdrConfig.playAudioOnHost)

        val appFallback = h.client.buildLaunchConfig(capableHost, sdrApp, StreamPreset.AURA_90HZ_HDR_CINEMA)
        assertEquals(StreamVideoCodec.HEVC, appFallback.codec)
        assertFalse(appFallback.hdr)
        assertEquals(85_000, appFallback.bitrateKbps)

        val hostFallback = h.client.buildLaunchConfig(
            testHost(hevc10 = false),
            hdrApp,
            StreamPreset.AURA_90HZ_HDR_CINEMA,
        )
        assertEquals(StreamVideoCodec.HEVC, hostFallback.codec)
        assertFalse(hostFallback.hdr)
    }

    @Test
    fun buildLaunchConfig_selectsCodecPerPresetAndAv1Fallback() {
        val h = Harness()
        val host = testHost(av1 = false)
        val app = testApp(hdr = true)
        assertEquals(
            StreamVideoCodec.H264,
            h.client.buildLaunchConfig(host, app, StreamPreset.AURA_72HZ_BATTERY).codec,
        )
        assertEquals(
            StreamVideoCodec.HEVC,
            h.client.buildLaunchConfig(host, app, StreamPreset.AURA_120HZ_COMPETITIVE).codec,
        )
        assertEquals(
            2560,
            h.client.buildLaunchConfig(host, app, StreamPreset.ULTRAWIDE_VIRTUAL_120HZ).width,
        )
        val av1Host = testHost(av1 = true)
        val av1Config = StreamLaunchConfig(
            hostId = av1Host.id,
            appId = app.id,
            codec = StreamVideoCodec.AV1,
        )
        assertEquals(StreamVideoCodec.AV1, av1Config.codec)
        assertEquals("av1", av1Config.codec.wire)
        assertEquals("h264", StreamVideoCodec.H264.wire)
        assertEquals("hevc_hdr10", StreamVideoCodec.HEVC_HDR10.wire)
        assertEquals(1920, StreamPreset.AURA_120HZ_COMPETITIVE.width)
    }

    @Test
    fun setPreset_resetsAdaptiveBaselineAndRebuildsActiveConfig() {
        val h = Harness()
        h.client.addHost(testHost(hevc10 = true))
        h.client.setApps("host-1", listOf(testApp(hdr = true)))
        h.client.selectApp("100")
        // Drive bitrate down first.
        h.client.ingestStats(packetLossPercent = 9f, decodeMs = 2f, rttMs = 10f)
        assertEquals(52_000, h.state.adaptiveBitrateKbps)

        var next = h.client.setPreset(StreamPreset.AURA_90HZ_HDR_CINEMA)
        assertEquals(StreamPreset.AURA_90HZ_HDR_CINEMA, next.preset)
        assertEquals(85_000, next.adaptiveBitrateKbps)
        assertEquals(85_000, h.client.governor.currentBitrateKbps)
        assertEquals(StreamVideoCodec.HEVC_HDR10, next.lastLaunchConfig!!.codec)
        assertTrue(next.lastLaunchConfig!!.hdr)
        assertNull(next.lastStats)

        // During an active session the config + current bitrate update in place.
        next = h.client.setPreset(StreamPreset.AURA_72HZ_BATTERY)
        assertEquals(72, next.lastLaunchConfig!!.fps)
        assertEquals(30_000, next.lastLaunchConfig!!.bitrateKbps)
        assertEquals(StreamVideoCodec.H264, next.lastLaunchConfig!!.codec)
    }

    // ── WoL + client wake ───────────────────────────────────────────────────

    @Test
    fun clientWakeHost_sendsMagicPacketAndRejectsInvalidMac() {
        val h = Harness()
        h.client.addHost(testHost())
        val packet = h.client.wakeHost()!!
        assertEquals(102, packet.size)
        assertEquals(1, h.sentPackets.size)
        assertArrayEquals(packet, h.sentPackets.single())
        assertTrue(h.state.lastWakePacketSent)
        assertArrayEquals(packet, h.client.buildWakeOnLanPacket("host-1"))
        assertEquals(1, h.sentPackets.size) // building does not send
        assertNull(h.client.wakeHost("missing"))
        assertNull(h.client.buildWakeOnLanPacket("missing"))

        val invalid = Harness()
        invalid.client.addHost(testHost(id = "bad-mac", mac = "ZZ:BB:CC:DD:EE:FF"))
        assertNull(invalid.client.wakeHost("bad-mac"))
        assertTrue(invalid.sentPackets.isEmpty())
        assertTrue(invalid.state.lastError!!.contains("invalid MAC"))
    }

    // ── Session lifecycle ───────────────────────────────────────────────────

    @Test
    fun sessionLifecycle_fullHappyPathAndAppRunningFlags() {
        val h = Harness(now = 100_000L)
        h.client.addHost(testHost())
        h.client.setApps("host-1", listOf(testApp(id = "100", running = false)))
        h.client.selectApp("100")
        assertEquals(StreamSessionState.IDLE, h.state.sessionPhase)
        assertTrue(h.state.canStartSession)

        assertTrue(h.client.startSession())
        assertEquals(StreamSessionState.WAKING, h.state.sessionPhase)
        assertEquals(StreamSessionState.WAKING, h.state.session.state)
        assertEquals("host-1", h.state.session.hostId)
        assertEquals("100", h.state.session.appId)
        assertEquals("session-host-1-100000", h.state.session.id)
        assertEquals(100_000L, h.state.session.startedAtMillis)
        assertEquals(100_000L, h.state.session.wakeAtMillis)
        assertEquals(65_000, h.state.session.currentBitrateKbps)
        assertEquals(1, h.sentPackets.size)
        assertEquals(102, h.sentPackets.single().size)
        assertTrue(h.state.lastWakePacketSent)
        assertEquals(StreamPreset.AURA_120HZ_COMPETITIVE, h.state.preset)

        // Can't skip steps.
        assertFalse(h.client.markStreamConnected())
        assertEquals(StreamSessionState.WAKING, h.state.sessionPhase)

        h.now = 105_000L
        assertTrue(h.client.markHostAwake())
        assertEquals(StreamSessionState.CONNECTING, h.state.sessionPhase)
        assertEquals(105_000L, h.state.session.connectingAtMillis)
        assertTrue(h.client.beginReconnect("premature")) // active phases may reconnect
        assertEquals(StreamSessionState.RECONNECTING, h.state.sessionPhase)
        assertEquals(1, h.state.session.reconnectAttempts)
        assertTrue(h.client.retryConnection())
        assertEquals(StreamSessionState.CONNECTING, h.state.sessionPhase)

        h.now = 110_000L
        assertTrue(h.client.markStreamConnected())
        assertEquals(StreamSessionState.STREAMING, h.state.sessionPhase)
        assertEquals(110_000L, h.state.session.connectedAtMillis)
        assertTrue(h.state.isStreaming)
        assertTrue(h.client.getApp("100")!!.isRunning)
        assertTrue(h.state.activeApp!!.isRunning)
        assertFalse(h.client.markStreamConnected()) // already streaming

        // Stop from streaming.
        h.now = 120_000L
        assertTrue(h.client.stopSession("User exited"))
        assertEquals(StreamSessionState.STOPPED, h.state.sessionPhase)
        assertEquals(120_000L, h.state.session.stoppedAtMillis)
        assertEquals("User exited", h.state.session.lastTransitionReason)
        assertFalse(h.client.getApp("100")!!.isRunning)
        assertFalse(h.client.stopSession())
        assertFalse(h.client.markHostAwake())
        assertFalse(h.client.retryConnection())
    }

    @Test
    fun sessionLifecycle_reconnectRecoveryFlow() {
        val h = Harness(now = 1_000L)
        h.client.addHost(testHost())
        h.client.setApps("host-1", listOf(testApp(id = "100")))
        assertTrue(h.client.startSession(appId = "100"))
        assertTrue(h.client.markHostAwake())
        assertTrue(h.client.markStreamConnected())
        h.now = 2_000L
        val ok = h.client.beginReconnect("Network jitter")
        assertTrue(ok)
        assertEquals(StreamSessionState.RECONNECTING, h.state.sessionPhase)
        assertEquals(1, h.state.session.reconnectAttempts)
        assertEquals("Network jitter", h.state.session.lastTransitionReason)
        assertEquals("Network jitter", h.state.lastError)
        assertNull(h.state.session.connectedAtMillis)

        // Reconnect again bumps attempt count while staying RECONNECTING.
        assertTrue(h.client.beginReconnect("Still down"))
        assertEquals(2, h.state.session.reconnectAttempts)
        assertEquals(StreamSessionState.RECONNECTING, h.state.sessionPhase)

        h.now = 3_000L
        assertTrue(h.client.retryConnection())
        assertEquals(StreamSessionState.CONNECTING, h.state.sessionPhase)
        assertEquals(3_000L, h.state.session.connectingAtMillis)
        h.now = 4_000L
        assertTrue(h.client.markStreamConnected())
        assertEquals(StreamSessionState.STREAMING, h.state.sessionPhase)
        assertEquals(4_000L, h.state.session.connectedAtMillis)
        assertEquals(2, h.state.session.reconnectAttempts)

        assertTrue(h.client.stopSession())
        assertEquals(StreamSessionState.STOPPED, h.state.sessionPhase)
    }

    @Test
    fun sessionLifecycle_startValidationAndResetToIdle() {
        val h = Harness()
        assertFalse(h.client.startSession()) // no host
        h.client.addHost(testHost())
        assertFalse(h.client.startSession()) // no app selected
        assertFalse(h.client.startSession(hostId = "missing", appId = "100"))

        h.client.setApps("host-1", listOf(testApp(id = "100")))
        assertTrue(h.client.selectApp("100"))
        assertTrue(h.client.startSession())
        // Restart while active is rejected.
        assertFalse(h.client.startSession())
        assertEquals(StreamSessionState.WAKING, h.state.sessionPhase)

        // Reset only allowed once stopped.
        assertFalse(h.client.resetSession())
        assertTrue(h.client.stopSession())
        assertTrue(h.client.resetSession())
        assertEquals(StreamSessionState.IDLE, h.state.sessionPhase)
        assertNull(h.state.session.hostId)
        assertNull(h.state.session.config)
        assertNull(h.state.session.startedAtMillis)
        assertTrue(h.client.resetSession()) // IDLE reset is idempotent
    }

    @Test
    fun sessionLifecycle_startFromStoppedAllowedAndWakeIfNeededFalse() {
        val h = Harness(now = 5_000L)
        h.client.addHost(testHost())
        h.client.setApps("host-1", listOf(testApp(id = "100")))
        assertTrue(h.client.startSession(appId = "100", wakeIfNeeded = false))
        assertEquals(StreamSessionState.WAKING, h.state.sessionPhase)
        assertTrue(h.sentPackets.isEmpty())
        assertFalse(h.state.lastWakePacketSent)
        assertTrue(h.client.stopSession())
        h.now = 6_000L
        assertTrue(h.client.startSession(appId = "100", preset = StreamPreset.AURA_72HZ_BATTERY))
        assertEquals(StreamSessionState.WAKING, h.state.sessionPhase)
        assertEquals(StreamPreset.AURA_72HZ_BATTERY, h.state.preset)
        assertEquals(30_000, h.state.session.currentBitrateKbps)
        assertEquals(StreamVideoCodec.H264, h.state.session.config!!.codec)
        assertEquals("session-host-1-6000", h.state.session.id)
        assertEquals(1, h.sentPackets.size)
    }

    @Test
    fun removingHostDuringSessionStopsSession() {
        val h = Harness(now = 7_000L)
        h.client.addHost(testHost())
        h.client.setApps("host-1", listOf(testApp(id = "100")))
        assertTrue(h.client.startSession(appId = "100"))
        assertTrue(h.client.markHostAwake())
        assertTrue(h.client.markStreamConnected())
        assertTrue(h.client.removeHost("host-1"))
        assertEquals(StreamSessionState.STOPPED, h.state.sessionPhase)
        assertEquals("Host removed", h.state.session.lastTransitionReason)
        assertEquals(7_000L, h.state.session.stoppedAtMillis)
    }

    // ── Stats ingestion through the client ──────────────────────────────────

    @Test
    fun clientIngestStats_updatesAdaptiveBitrateSessionAndTelemetry() {
        val h = Harness()
        h.client.addHost(testHost())
        h.client.setApps("host-1", listOf(testApp(id = "100")))
        assertTrue(h.client.startSession(appId = "100"))
        assertTrue(h.client.markHostAwake())
        assertTrue(h.client.markStreamConnected())
        assertEquals(65_000, h.state.adaptiveBitrateKbps)

        val down = h.client.ingestStats(3f, 6f, 15f, 0.2f)
        assertEquals(BitrateAdjustment.DECREASE, down.adjustment)
        assertEquals(58_500, down.bitrateKbps)
        assertEquals(58_500, h.state.adaptiveBitrateKbps)
        assertEquals(58_500, h.state.session.currentBitrateKbps)
        assertEquals(58_500, h.client.governor.currentBitrateKbps)
        assertEquals(down, h.state.lastBitrateDecision)
        val stats = h.state.lastStats!!
        assertEquals(3f, stats.packetLossPercent, 0.001f)
        assertEquals(6f, stats.decodeMs, 0.001f)
        assertEquals(15f, stats.rttMs, 0.001f)
        assertEquals(0.2f, stats.thermalPressure, 0.001f)

        // Sanitization happens before storage.
        h.client.ingestStats(StreamNetworkStats(packetLossPercent = -4f, decodeMs = Float.NaN, rttMs = 9_999f, thermalPressure = 2f))
        val sanitized = h.state.lastStats!!
        assertEquals(0f, sanitized.packetLossPercent, 0.001f)
        assertEquals(0f, sanitized.decodeMs, 0.001f)
        assertEquals(5000f, sanitized.rttMs, 0.001f)
        assertEquals(1f, sanitized.thermalPressure, 0.001f)
        assertTrue(h.state.adaptiveBitrateKbps in 8_000..150_000)
    }

    @Test
    fun clientIngestStats_worksWhenIdleWithoutChangingSessionPhase() {
        val h = Harness()
        h.client.addHost(testHost())
        val decision = h.client.ingestStats(StreamNetworkStats(packetLossPercent = 10f))
        assertEquals(BitrateAdjustment.DECREASE, decision.adjustment)
        assertEquals(52_000, decision.bitrateKbps)
        assertEquals(52_000, h.state.adaptiveBitrateKbps)
        assertEquals(StreamSessionState.IDLE, h.state.sessionPhase)
        assertEquals(0, h.state.session.currentBitrateKbps)
    }

    // ── URL builders ────────────────────────────────────────────────────────

    @Test
    fun urlBuilders_serverInfoAndAppListUseSchemeAndPort() {
        val host = testHost(address = "192.168.1.50")
        assertEquals("http://192.168.1.50:47989/serverinfo", MoonlightSunshineClient.buildServerInfoUrl(host))
        assertEquals("https://192.168.1.50:47984/serverinfo", MoonlightSunshineClient.buildServerInfoUrl(host, useHttps = true))
        assertEquals("http://192.168.1.50:47989/applist", MoonlightSunshineClient.buildAppListUrl(host))
        assertEquals("https://192.168.1.50:47984/applist", MoonlightSunshineClient.buildAppListUrl(host, useHttps = true))

        val custom = host.copy(httpPort = 80, httpsPort = 443, address = "http://10.0.0.2/")
        assertEquals("http://10.0.0.2:80/serverinfo", MoonlightSunshineClient.buildServerInfoUrl(custom))
        assertEquals("https://10.0.0.2:443/applist", MoonlightSunshineClient.buildAppListUrl(custom, useHttps = true))

        val ipv6 = host.copy(address = "fe80::1", httpPort = 47989)
        assertEquals("http://[fe80::1]:47989/serverinfo", MoonlightSunshineClient.buildServerInfoUrl(ipv6))

        val badPorts = host.copy(httpPort = 0, httpsPort = -5)
        assertEquals("http://192.168.1.50:47989/serverinfo", MoonlightSunshineClient.buildServerInfoUrl(badPorts))
        assertEquals("https://192.168.1.50:47984/serverinfo", MoonlightSunshineClient.buildServerInfoUrl(badPorts, useHttps = true))
    }

    @Test
    fun urlBuilders_launchEncodesFullStreamConfiguration() {
        val host = testHost()
        val config = StreamLaunchConfig(
            hostId = "host-1",
            appId = "Steam Big Picture",
            width = 1920,
            height = 1200,
            fps = 120,
            bitrateKbps = 65_000,
            codec = StreamVideoCodec.HEVC_HDR10,
            hdr = true,
            surround51 = true,
            gameOptimization = true,
            playAudioOnHost = true,
        )
        val url = MoonlightSunshineClient.buildLaunchUrl(host, config)
        assertTrue(url.startsWith("http://192.168.1.50:47989/launch?"))
        assertTrue(url.contains("appid=Steam+Big+Picture"))
        assertTrue(url.contains("width=1920"))
        assertTrue(url.contains("height=1200"))
        assertTrue(url.contains("fps=120"))
        assertTrue(url.contains("bitrate=65000"))
        assertTrue(url.contains("codec=hevc_hdr10"))
        assertTrue(url.contains("hdr=1"))
        assertTrue(url.contains("surround51=1"))
        assertTrue(url.contains("gameoptimization=1"))
        assertTrue(url.contains("playaudioonhost=1"))

        val httpsUrl = MoonlightSunshineClient.buildLaunchUrl(host, config.copy(hdr = false, surround51 = false), useHttps = true)
        assertTrue(httpsUrl.startsWith("https://192.168.1.50:47984/launch?"))
        assertTrue(httpsUrl.contains("hdr=0"))
        assertTrue(httpsUrl.contains("surround51=0"))
    }

    @Test
    fun urlBuilders_resumeAndCancelVariants() {
        val host = testHost()
        val config = StreamLaunchConfig(
            hostId = "host-1",
            appId = "200",
            width = 2560,
            height = 1080,
            fps = 120,
            bitrateKbps = 80_000,
            codec = StreamVideoCodec.AV1,
            hdr = false,
            surround51 = false,
            gameOptimization = false,
            playAudioOnHost = false,
        )
        val resumeWithConfig = MoonlightSunshineClient.buildResumeUrl(host, config)
        assertTrue(resumeWithConfig.startsWith("http://192.168.1.50:47989/resume?"))
        assertTrue(resumeWithConfig.contains("appid=200"))
        assertTrue(resumeWithConfig.contains("codec=av1"))
        assertTrue(resumeWithConfig.contains("gameoptimization=0"))

        assertEquals(
            "http://192.168.1.50:47989/resume?appid=abc+def",
            MoonlightSunshineClient.buildResumeUrl(host, config = null, appId = "abc def"),
        )
        assertEquals(
            "https://192.168.1.50:47984/resume",
            MoonlightSunshineClient.buildResumeUrl(host, config = null, useHttps = true),
        )
        assertEquals(
            "http://192.168.1.50:47989/cancel",
            MoonlightSunshineClient.buildCancelUrl(host),
        )
        assertEquals(
            "http://192.168.1.50:47989/cancel?appid=Steam+Big+Picture",
            MoonlightSunshineClient.buildCancelUrl(host, appId = "Steam Big Picture"),
        )
        assertEquals(
            "https://192.168.1.50:47984/cancel?appid=200",
            MoonlightSunshineClient.buildCancelUrl(host, appId = "200", useHttps = true),
        )
    }

    @Test
    fun clientUrlBuilders_resolveActiveOrSpecifiedHost() {
        val h = Harness()
        assertNull(h.client.serverInfoUrl())
        assertNull(h.client.appListUrl())
        assertNull(h.client.launchUrl())
        assertNull(h.client.resumeUrl())
        assertNull(h.client.cancelUrl())

        h.client.addHost(testHost())
        h.client.addHost(testHost(id = "host-2", address = "10.0.0.8"))
        h.client.setApps("host-1", listOf(testApp(id = "100")))
        assertTrue(h.client.selectApp("100"))
        assertEquals("http://192.168.1.50:47989/serverinfo", h.client.serverInfoUrl())
        assertEquals("https://192.168.1.50:47984/serverinfo", h.client.serverInfoUrl(useHttps = true))
        assertEquals("http://10.0.0.8:47989/applist", h.client.appListUrl("host-2"))
        assertEquals("http://192.168.1.50:47989/cancel?appid=100", h.client.cancelUrl())
        assertEquals("http://10.0.0.8:47989/cancel?appid=200", h.client.cancelUrl("host-2", appId = "200"))
        assertNull(h.client.serverInfoUrl("missing"))
        assertNull(h.client.cancelUrl("missing"))

        assertTrue(h.client.startSession())
        val launchUrl = h.client.launchUrl()!!
        assertTrue(launchUrl.startsWith("http://192.168.1.50:47989/launch?"))
        assertTrue(launchUrl.contains("appid=100"))
        assertTrue(launchUrl.contains("bitrate=65000"))
        val resumeUrl = h.client.resumeUrl()!!
        assertTrue(resumeUrl.startsWith("http://192.168.1.50:47989/resume?"))
        assertTrue(resumeUrl.contains("fps=120"))
        assertTrue(h.client.launchUrl(config = null) == null)
    }
}
