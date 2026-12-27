package com.bloodaura.workspace.gaming

import com.bloodaura.core.hardware.DpInSource
import com.bloodaura.core.hardware.DpInSourceKind
import com.bloodaura.core.hardware.DpInStreamProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

class HyperGamingEngineTest {

    private class Harness {
        var now: Long = 10_000L
        val refreshRates = mutableListOf<Int>()
        val dpInEvents = mutableListOf<Pair<ConsoleDeviceProfile, DpInStreamProfile?>>()
        val launches = mutableListOf<QuickLaunchRequest>()
        val engine = HyperGamingEngine(
            clock = { now },
            onRefreshRateChange = { refreshRates += it },
            onDpInProfileChanged = { console, profile -> dpInEvents += console to profile },
            onQuickLaunch = { launches += it },
        )
        val state: HyperGamingState get() = engine.state.value
    }

    private fun dpSource(
        name: String,
        kind: DpInSourceKind,
        width: Int = 3840,
        height: Int = 2160,
        refreshHz: Int = 120,
        hdr: Boolean = true,
    ) = DpInSource(
        name = name,
        kind = kind,
        maxWidth = width,
        maxHeight = height,
        maxRefreshHz = refreshHz,
        hdrCapable = hdr,
    )

    private val steamDeckSource = dpSource("Steam Deck", DpInSourceKind.HANDHELD, 2560, 1600, 120, true)
    private val ps5Source = dpSource("PlayStation 5", DpInSourceKind.CONSOLE, 3840, 2160, 120, true)
    private val xboxSource = dpSource("Xbox Series X", DpInSourceKind.CONSOLE, 3840, 2160, 120, true)
    private val switchSource = dpSource("Nintendo Switch", DpInSourceKind.HANDHELD, 1920, 1080, 60, false)
    private val macBook4kSource = dpSource("MacBook Pro 16", DpInSourceKind.PC, 3840, 2160, 60, true)
    private val macBookRetinaSource = dpSource("MacBook Air", DpInSourceKind.PC, 3024, 1964, 120, true)

    // ── Initial state + 120 Hz lock ─────────────────────────────────────────

    @Test
    fun initialState_locks120HzAndDefaultsToNativeBloodXr() {
        val h = Harness()
        val state = h.state
        assertEquals(120, state.refreshRateHz)
        assertTrue(state.refreshRateLocked)
        assertTrue(state.is120HzLocked)
        assertEquals(ConsoleDeviceProfile.NATIVE_BLOOD_XR, state.consoleProfile)
        assertFalse(state.dpInConnected)
        assertNull(state.dpInSource)
        assertNull(state.dpInProfile)
        assertTrue(state.dpInLowLatency)
        assertNull(state.dpInConnectedAtMillis)
        assertTrue(state.frameSamples.isEmpty())
        assertEquals(0, state.frameStats.sampleCount)
        assertEquals(0, state.fps)
        assertFalse(state.gamepad.connected)
        assertFalse(state.crosshair.enabled)
        assertNull(state.activeCloudService)
        assertNull(state.activeBloodXrGameId)
        assertNull(state.lastQuickLaunch)
        assertTrue(h.refreshRates.isEmpty())
        assertTrue(state.lastNegotiationSummary.contains("Blood XR native"))
        assertFalse(state.frameStats.hasSamples)
    }

    @Test
    fun refreshLock_guardsRatesThenAllowsUnlocked72And90() {
        val h = Harness()
        assertFalse(h.engine.setRefreshRate(90))
        assertFalse(h.engine.setRefreshRate(144))
        assertFalse(h.engine.setRefreshRate(71))
        assertEquals(120, h.state.refreshRateHz)
        assertTrue(h.refreshRates.isEmpty())

        assertTrue(h.engine.setRefreshRate(120))
        assertEquals(listOf(120), h.refreshRates)

        h.engine.setRefreshRateLock(false)
        assertFalse(h.state.refreshRateLocked)
        assertFalse(h.state.is120HzLocked)
        assertEquals(120, h.state.refreshRateHz)

        assertTrue(h.engine.setRefreshRate(90))
        assertEquals(90, h.state.refreshRateHz)
        assertFalse(h.state.refreshRateLocked)
        assertTrue(h.engine.setRefreshRate(72))
        assertEquals(72, h.state.refreshRateHz)
        assertFalse(h.engine.setRefreshRate(100))
        assertTrue(h.engine.setRefreshRate(120))
        assertEquals(120, h.state.refreshRateHz)
        assertFalse(h.state.is120HzLocked)
        assertEquals(listOf(120, 90, 72, 120), h.refreshRates)

        h.engine.lock120Hz()
        assertTrue(h.state.refreshRateLocked)
        assertTrue(h.state.is120HzLocked)
        assertEquals(120, h.refreshRates.last())
        assertFalse(h.engine.setRefreshRate(90))

        // setRefreshRateLock(true) re-locks at 120 Hz.
        h.engine.setRefreshRateLock(false)
        assertTrue(h.engine.setRefreshRate(72))
        h.engine.setRefreshRateLock(true)
        assertEquals(120, h.state.refreshRateHz)
        assertTrue(h.state.is120HzLocked)
    }

    @Test
    fun constructor_normalizesInitialRefreshConfiguration() {
        val unlocked = HyperGamingEngine(initialRefreshRateHz = 90, initialRefreshRateLocked = false)
        assertEquals(90, unlocked.state.value.refreshRateHz)
        assertFalse(unlocked.state.value.refreshRateLocked)
        assertFalse(unlocked.state.value.is120HzLocked)

        val locked = HyperGamingEngine(initialRefreshRateHz = 90, initialRefreshRateLocked = true)
        assertEquals(120, locked.state.value.refreshRateHz)
        assertTrue(locked.state.value.is120HzLocked)

        val invalid = HyperGamingEngine(initialRefreshRateHz = 100, initialRefreshRateLocked = false)
        assertEquals(120, invalid.state.value.refreshRateHz)
        assertFalse(invalid.state.value.is120HzLocked)
    }

    // ── DP-In auto-profile negotiation ──────────────────────────────────────

    @Test
    fun steamDeck_autoNegotiates1200p120With8msBudget() {
        val h = Harness()
        val state = h.engine.onDpInSourceConnected(steamDeckSource, activeWindowId = "win-dp")
        assertEquals(ConsoleDeviceProfile.STEAM_DECK_1200P_120, state.consoleProfile)
        assertTrue(state.dpInConnected)
        assertEquals(steamDeckSource, state.dpInSource)
        assertEquals("win-dp", state.activeWindowId)
        assertEquals(10_000L, state.dpInConnectedAtMillis ?: -1L)
        assertTrue(state.autoProfileNegotiation)
        val profile = state.dpInProfile!!
        assertEquals(1920, profile.width)
        assertEquals(1200, profile.height)
        assertEquals(120, profile.refreshHz)
        assertFalse(profile.hdr)
        assertEquals(8f, profile.latencyMs, 0.001f)
        assertTrue(state.dpInLowLatency)
        assertTrue(state.lastNegotiationSummary.contains("Steam Deck"))
        assertTrue(state.lastNegotiationSummary.contains("1920×1200 @ 120Hz"))
        assertTrue(state.lastNegotiationSummary.contains("8ms budget"))
        assertEquals(listOf(ConsoleDeviceProfile.STEAM_DECK_1200P_120 to profile), h.dpInEvents)

        val manager = h.engine.dpInManager.state.value
        assertTrue(manager.connected)
        assertEquals(profile, manager.profile)
        assertEquals(steamDeckSource, manager.source)
        assertEquals("win-dp", manager.activeWindowId)
        assertTrue(manager.lowLatencyMode)
    }

    @Test
    fun consoles_autoDetectPs5XboxSwitchAndHdrRules() {
        val ps5 = Harness().engine.onDpInSourceConnected(ps5Source)
        assertEquals(ConsoleDeviceProfile.PS5_1080P_120, ps5.consoleProfile)
        assertEquals(1920, ps5.dpInProfile!!.width)
        assertEquals(1080, ps5.dpInProfile!!.height)
        assertEquals(120, ps5.dpInProfile!!.refreshHz)
        assertTrue(ps5.dpInProfile!!.hdr)
        assertEquals(8f, ps5.dpInProfile!!.latencyMs, 0.001f)

        val xbox = Harness().engine.onDpInSourceConnected(xboxSource)
        assertEquals(ConsoleDeviceProfile.XBOX_SERIES_1080P_120, xbox.consoleProfile)
        assertEquals(1920, xbox.dpInProfile!!.width)
        assertEquals(1080, xbox.dpInProfile!!.height)
        assertEquals(120, xbox.dpInProfile!!.refreshHz)
        assertTrue(xbox.dpInProfile!!.hdr)

        val h = Harness()
        val switch = h.engine.onDpInSourceConnected(switchSource, requestedRefreshHz = 120)
        assertEquals(ConsoleDeviceProfile.SWITCH_1080P_60, switch.consoleProfile)
        assertEquals(1920, switch.dpInProfile!!.width)
        assertEquals(1080, switch.dpInProfile!!.height)
        assertEquals(60, switch.dpInProfile!!.refreshHz)
        assertFalse(switch.dpInProfile!!.hdr)
        assertEquals(8f, switch.dpInProfile!!.latencyMs, 0.001f)
    }

    @Test
    fun macBook_negotiates4K60OrRetinaFallbackAndNeverExceedsSourceEdid() {
        val full4k = Harness().engine.onDpInSourceConnected(macBook4kSource)
        assertEquals(ConsoleDeviceProfile.MACBOOK_4K_60, full4k.consoleProfile)
        assertEquals(3840, full4k.dpInProfile!!.width)
        assertEquals(2160, full4k.dpInProfile!!.height)
        assertEquals(60, full4k.dpInProfile!!.refreshHz)
        assertTrue(full4k.dpInProfile!!.hdr)

        // A 3024×1964 Retina panel falls back to clean 1440p rather than 4K.
        val retina = Harness().engine.onDpInSourceConnected(macBookRetinaSource)
        assertEquals(ConsoleDeviceProfile.MACBOOK_4K_60, retina.consoleProfile)
        assertEquals(2560, retina.dpInProfile!!.width)
        assertEquals(1440, retina.dpInProfile!!.height)
        assertEquals(60, retina.dpInProfile!!.refreshHz)

        // Tiny 1080p60 edid on a MacBook degrades cleanly to 1080p60.
        val small = dpSource("MacBook", DpInSourceKind.PC, 1920, 1080, 60, true)
        val negotiated = HyperGamingEngine.negotiateProfile(small)
        assertEquals(ConsoleDeviceProfile.MACBOOK_4K_60, ConsoleDeviceProfile.detect(small))
        assertEquals(1920, negotiated.width)
        assertEquals(1080, negotiated.height)
        assertEquals(60, negotiated.refreshHz)
        assertTrue(negotiated.hdr)
    }

    @Test
    fun detect_profileNameKindAndCapabilityFallbacks() {
        assertEquals(ConsoleDeviceProfile.STEAM_DECK_1200P_120, ConsoleDeviceProfile.detect(steamDeckSource))
        assertEquals(ConsoleDeviceProfile.PS5_1080P_120, ConsoleDeviceProfile.detect(ps5Source))
        assertEquals(ConsoleDeviceProfile.XBOX_SERIES_1080P_120, ConsoleDeviceProfile.detect(dpSource("Xbox Series S", DpInSourceKind.CONSOLE)))
        assertEquals(ConsoleDeviceProfile.SWITCH_1080P_60, ConsoleDeviceProfile.detect(switchSource))
        assertEquals(ConsoleDeviceProfile.MACBOOK_4K_60, ConsoleDeviceProfile.detect(macBook4kSource))
        assertEquals(
            ConsoleDeviceProfile.STEAM_DECK_1200P_120,
            ConsoleDeviceProfile.detect(dpSource("AYANEO 2", DpInSourceKind.HANDHELD, 1920, 1200, 60, false)),
        )
        assertEquals(
            ConsoleDeviceProfile.PS5_1080P_120,
            ConsoleDeviceProfile.detect(dpSource("Mystery Console", DpInSourceKind.CONSOLE, 1920, 1080, 120, false)),
        )
        assertEquals(
            ConsoleDeviceProfile.SWITCH_1080P_60,
            ConsoleDeviceProfile.detect(dpSource("Mystery Console", DpInSourceKind.CONSOLE, 1920, 1080, 60, false)),
        )
        assertEquals(
            ConsoleDeviceProfile.MACBOOK_4K_60,
            ConsoleDeviceProfile.detect(dpSource("USB-C Hub", DpInSourceKind.UNKNOWN, 3840, 2160, 60, false)),
        )
        assertEquals(
            ConsoleDeviceProfile.STEAM_DECK_1200P_120,
            ConsoleDeviceProfile.detect(dpSource("USB-C Hub", DpInSourceKind.UNKNOWN, 2560, 1600, 120, false)),
        )
        assertEquals(
            ConsoleDeviceProfile.PS5_1080P_120,
            ConsoleDeviceProfile.detect(dpSource("USB-C Hub", DpInSourceKind.UNKNOWN, 1920, 1080, 120, false)),
        )
        assertEquals(
            ConsoleDeviceProfile.SWITCH_1080P_60,
            ConsoleDeviceProfile.detect(dpSource("USB-C Hub", DpInSourceKind.UNKNOWN, 1280, 720, 60, false)),
        )
        assertEquals(
            ConsoleDeviceProfile.CLOUD_STREAMING,
            ConsoleDeviceProfile.detect(dpSource("Pixel Phone", DpInSourceKind.PHONE)),
        )
        assertEquals(ConsoleDeviceProfile.PS5_1080P_120, ConsoleDeviceProfile.fromWire("ps5_1080p_120"))
        assertEquals(ConsoleDeviceProfile.MACBOOK_4K_60, ConsoleDeviceProfile.fromWire("macbook_4k_60"))
        assertNull(ConsoleDeviceProfile.fromWire("not-a-profile"))
        assertNull(ConsoleDeviceProfile.fromWire(null))
        assertEquals(5, ConsoleDeviceProfile.physicalProfiles().size)
        assertEquals(ConsoleDeviceProfile.PS5_1080P_120, ConsoleDeviceProfile.forSourceKind(DpInSourceKind.CONSOLE))
        assertEquals(ConsoleDeviceProfile.STEAM_DECK_1200P_120, ConsoleDeviceProfile.forSourceKind(DpInSourceKind.HANDHELD))
        assertEquals(ConsoleDeviceProfile.MACBOOK_4K_60, ConsoleDeviceProfile.forSourceKind(DpInSourceKind.PC))
        assertNull(ConsoleDeviceProfile.forSourceKind(DpInSourceKind.UNKNOWN))
    }

    @Test
    fun negotiation_respectsRequestedRefreshLowLatencyAndHdrPreferences() {
        val h = Harness()
        val ninety = h.engine.onDpInSourceConnected(ps5Source, requestedRefreshHz = 90, lowLatencyMode = false)
        assertEquals(90, ninety.dpInProfile!!.refreshHz)
        assertFalse(ninety.dpInLowLatency)
        assertEquals(22f, ninety.dpInProfile!!.latencyMs, 0.001f)
        assertTrue(ninety.dpInProfile!!.hdr)
        assertTrue(ninety.lastNegotiationSummary.contains("22ms budget"))
        assertEquals(22f, h.engine.dpInManager.state.value.profile!!.latencyMs, 0.001f)
        assertFalse(h.engine.dpInManager.state.value.lowLatencyMode)

        // Steam Deck never advertises HDR preference even on an HDR-capable capture.
        val steam = Harness().engine.onDpInSourceConnected(steamDeckSource)
        assertFalse(steam.dpInProfile!!.hdr)

        // SDR source + HDR-preferred PS5 profile yields SDR.
        val sdr = dpSource("PlayStation 5", DpInSourceKind.CONSOLE, 3840, 2160, 120, false)
        assertFalse(HyperGamingEngine.negotiateProfile(sdr, ConsoleDeviceProfile.PS5_1080P_120).hdr)

        // Requested 144 clamps to the 120 Hz panel ceiling.
        val clampedHigh = HyperGamingEngine.negotiateProfile(ps5Source, requestedRefreshHz = 144)
        assertEquals(120, clampedHigh.refreshHz)
        // Requested 24 clamps to 30 and is honored for a 30 Hz source ceiling.
        val lowSource = dpSource("Low Refresh Console", DpInSourceKind.CONSOLE, 1280, 720, 30, false)
        val low = HyperGamingEngine.negotiateProfile(lowSource, requestedRefreshHz = 24)
        assertEquals(30, low.refreshHz)
        assertEquals(1280, low.width)
        assertEquals(720, low.height)
    }

    @Test
    fun tinyUnknownEdid_fallsBackInsideSourceDimensions() {
        val tiny = dpSource("Tiny Display", DpInSourceKind.UNKNOWN, 800, 480, 30, false)
        val profile = HyperGamingEngine.negotiateProfile(tiny)
        assertEquals(800, profile.width)
        assertEquals(480, profile.height)
        assertEquals(30, profile.refreshHz)
        assertFalse(profile.hdr)
    }

    @Test
    fun manualProfileOverride_renegotiatesAndPersistsUntilAutoRestored() {
        val h = Harness()
        h.engine.onDpInSourceConnected(ps5Source)
        h.dpInEvents.clear()

        val manual = h.engine.selectConsoleProfile(ConsoleDeviceProfile.STEAM_DECK_1200P_120)
        assertEquals(ConsoleDeviceProfile.STEAM_DECK_1200P_120, manual.consoleProfile)
        assertFalse(manual.autoProfileNegotiation)
        assertTrue(manual.dpInConnected)
        assertEquals(1920, manual.dpInProfile!!.width)
        assertEquals(1200, manual.dpInProfile!!.height)
        assertEquals(120, manual.dpInProfile!!.refreshHz)
        assertTrue(manual.lastNegotiationSummary.contains("Steam Deck"))
        assertEquals(
            ConsoleDeviceProfile.STEAM_DECK_1200P_120 to manual.dpInProfile,
            h.dpInEvents.last(),
        )
        assertEquals(1920, h.engine.dpInManager.state.value.profile!!.width)

        // Re-plugging the PS5 keeps the manual Steam Deck profile while auto is off.
        h.engine.onDpInSourceDisconnected()
        val replug = h.engine.onDpInSourceConnected(ps5Source)
        assertEquals(ConsoleDeviceProfile.STEAM_DECK_1200P_120, replug.consoleProfile)
        assertFalse(replug.autoProfileNegotiation)
        assertEquals(1920, replug.dpInProfile!!.width)
        assertEquals(1200, replug.dpInProfile!!.height)

        // Auto negotiation re-detects the PS5 and renegotiates 1080p120.
        val auto = h.engine.setAutoProfileNegotiation(true)
        assertTrue(auto.autoProfileNegotiation)
        assertEquals(ConsoleDeviceProfile.PS5_1080P_120, auto.consoleProfile)
        assertEquals(1920, auto.dpInProfile!!.width)
        assertEquals(1080, auto.dpInProfile!!.height)
        assertEquals(120, auto.dpInProfile!!.refreshHz)
        assertEquals(1920, h.engine.dpInManager.state.value.profile!!.width)

        // Disabling auto alone keeps the current profile.
        val disabled = h.engine.setAutoProfileNegotiation(false)
        assertFalse(disabled.autoProfileNegotiation)
        assertEquals(ConsoleDeviceProfile.PS5_1080P_120, disabled.consoleProfile)
    }

    @Test
    fun manualProfileSelectionWithoutSource_previewsTargetOnly() {
        val h = Harness()
        val selected = h.engine.selectConsoleProfile(ConsoleDeviceProfile.CLOUD_STREAMING)
        assertEquals(ConsoleDeviceProfile.CLOUD_STREAMING, selected.consoleProfile)
        assertFalse(selected.autoProfileNegotiation)
        assertFalse(selected.dpInConnected)
        assertNull(selected.dpInProfile)
        assertTrue(selected.lastNegotiationSummary.contains("1920×1080 @ 120Hz"))
        assertEquals(ConsoleDeviceProfile.CLOUD_STREAMING to null, h.dpInEvents.last())

        val native = h.engine.selectConsoleProfile(ConsoleDeviceProfile.NATIVE_BLOOD_XR)
        assertTrue(native.lastNegotiationSummary.contains("1920×1200 @ 120Hz"))

        val physical = h.engine.selectConsoleProfile(ConsoleDeviceProfile.SWITCH_1080P_60)
        assertTrue(physical.lastNegotiationSummary.contains("Nintendo Switch"))
        assertTrue(physical.lastNegotiationSummary.contains("60Hz"))

        // Re-enabling auto with no source simply flips the flag.
        val auto = h.engine.setAutoProfileNegotiation(true)
        assertTrue(auto.autoProfileNegotiation)
        assertEquals(ConsoleDeviceProfile.SWITCH_1080P_60, auto.consoleProfile)
    }

    @Test
    fun lowLatencyToggle_updatesBudgetAndManagerWhileConnected() {
        val h = Harness()
        h.engine.onDpInSourceConnected(steamDeckSource)
        h.dpInEvents.clear()

        val standard = h.engine.setDpInLowLatency(false)
        assertFalse(standard.dpInLowLatency)
        assertEquals(22f, standard.dpInProfile!!.latencyMs, 0.001f)
        assertEquals(1920, standard.dpInProfile!!.width)
        assertEquals(120, standard.dpInProfile!!.refreshHz)
        assertFalse(h.engine.dpInManager.state.value.lowLatencyMode)
        assertEquals(22f, h.engine.dpInManager.state.value.profile!!.latencyMs, 0.001f)
        assertTrue(standard.lastNegotiationSummary.contains("22ms budget"))
        assertEquals(
            ConsoleDeviceProfile.STEAM_DECK_1200P_120 to standard.dpInProfile,
            h.dpInEvents.last(),
        )

        val low = h.engine.setDpInLowLatency(true)
        assertTrue(low.dpInLowLatency)
        assertEquals(8f, low.dpInProfile!!.latencyMs, 0.001f)
        assertTrue(h.engine.dpInManager.state.value.lowLatencyMode)
        assertTrue(low.lastNegotiationSummary.contains("8ms budget"))

        // Disconnected: the preference is remembered for the next hot-plug.
        val disconnected = Harness()
        val off = disconnected.engine.setDpInLowLatency(false)
        assertFalse(off.dpInLowLatency)
        val next = disconnected.engine.onDpInSourceConnected(ps5Source)
        assertFalse(next.dpInLowLatency)
        assertEquals(22f, next.dpInProfile!!.latencyMs, 0.001f)
    }

    @Test
    fun dpInWindowBindingAndSpec_syncWithManagerAndDisconnectResetsState() {
        val h = Harness()
        assertNull(h.engine.createDpInWindowSpec())
        h.engine.onDpInSourceConnected(steamDeckSource)

        val spec = h.engine.createDpInWindowSpec()
        assertNotNull(spec)
        assertEquals("DP-In · Steam Deck", spec!!.title)
        assertEquals(120, spec.refreshHz)
        assertEquals(1920, spec.widthPx)
        assertEquals(1200, spec.heightPx)
        assertEquals(8f, spec.latencyBudgetMs, 0.001f)
        assertEquals(1.6f, spec.widthMeters, 0.001f)
        assertEquals(30f, spec.curveDeg, 0.001f)
        assertEquals(1920f / 1200f, spec.aspectRatio, 0.001f)
        assertFalse(spec.hdr)
        assertTrue(spec.lowLatency)

        val bound = h.engine.bindDpInWindow("dp-win-7")
        assertEquals("dp-win-7", bound.activeWindowId)
        assertEquals("dp-win-7", h.engine.dpInManager.state.value.activeWindowId)
        h.engine.dpInManager.bindWindow("dp-win-7")

        h.dpInEvents.clear()
        val off = h.engine.onDpInSourceDisconnected()
        assertFalse(off.dpInConnected)
        assertNull(off.dpInSource)
        assertNull(off.dpInProfile)
        assertNull(off.dpInConnectedAtMillis)
        assertNull(off.activeWindowId)
        assertEquals(ConsoleDeviceProfile.NATIVE_BLOOD_XR, off.consoleProfile)
        assertTrue(off.lastNegotiationSummary.contains("No USB-C DP-In signal"))
        assertFalse(h.engine.dpInManager.state.value.connected)
        assertNull(h.engine.dpInManager.state.value.source)
        assertNull(h.engine.dpInManager.state.value.activeWindowId)
        assertEquals(listOf(ConsoleDeviceProfile.NATIVE_BLOOD_XR to null), h.dpInEvents)
        assertNull(h.engine.createDpInWindowSpec())

        // Unplugging a never-connected engine is a harmless no-op.
        val idle = Harness().engine.onDpInSourceDisconnected()
        assertFalse(idle.dpInConnected)
        assertEquals(ConsoleDeviceProfile.NATIVE_BLOOD_XR, idle.consoleProfile)
    }

    // ── Frame pacing math ───────────────────────────────────────────────────

    @Test
    fun percentile_usesNearestRankAndHandlesEdges() {
        val values = (1..100).map { it.toFloat() }
        assertEquals(95f, HyperGamingEngine.percentile(values, 95f), 0.0001f)
        assertEquals(99f, HyperGamingEngine.percentile(values, 99f), 0.0001f)
        assertEquals(50f, HyperGamingEngine.percentile(values, 50f), 0.0001f)
        assertEquals(100f, HyperGamingEngine.percentile(values, 100f), 0.0001f)
        assertEquals(1f, HyperGamingEngine.percentile(values, 0f), 0.0001f)
        assertEquals(100f, HyperGamingEngine.percentile(values, 250f), 0.0001f)
        assertEquals(1f, HyperGamingEngine.percentile(values, -50f), 0.0001f)
        assertEquals(0f, HyperGamingEngine.percentile(emptyList(), 99f), 0.0001f)
        assertEquals(7f, HyperGamingEngine.percentile(listOf(7f), 99f), 0.0001f)

        val unsorted = listOf(16f, 4f, 8f, 12f)
        assertEquals(8f, HyperGamingEngine.percentile(unsorted, 50f), 0.0001f) // ceil(2) -> 2nd = 8
        assertEquals(16f, HyperGamingEngine.percentile(unsorted, 99f), 0.0001f)
    }

    @Test
    fun computeStats_p95P99AveragesDropsLatencyAndThermals() {
        val samples = (1..100).map { i ->
            FramePacingSample(
                fps = 120,
                frametimeMs = i.toFloat(),
                x1sMtpMs = 3f,
                droppedFrames = if (i % 10 == 0) 1 else 0,
                thermalHeadroom = 0.8f,
            )
        }
        val stats = HyperGamingEngine.computeStats(samples)
        assertEquals(100, stats.sampleCount)
        assertEquals(120, stats.currentFps)
        assertEquals(120f, stats.avgFps, 0.001f)
        assertEquals(120, stats.minFps)
        assertEquals(120, stats.maxFps)
        assertEquals(50.5f, stats.avgFrametimeMs, 0.001f)
        assertEquals(95f, stats.p95FrametimeMs, 0.001f)
        assertEquals(99f, stats.p99FrametimeMs, 0.001f)
        assertEquals(10, stats.droppedFrames)
        assertEquals(10f / 110f * 100f, stats.dropRatePercent, 0.001f)
        assertEquals(3f, stats.x1sMtpMs, 0.001f)
        assertEquals(0.8f, stats.thermalHeadroom, 0.001f)
        assertEquals(100, stats.sparklineFps.size)
        assertEquals(100, stats.sparklineFrametimeMs.size)
        assertEquals(120f, stats.sparklineFps.first(), 0.001f)
        assertEquals(1f, stats.sparklineFrametimeMs.first(), 0.001f)
        assertEquals(100f, stats.sparklineFrametimeMs.last(), 0.001f)
        assertTrue(stats.hasSamples)
        assertFalse(stats.is120HzPaced)
        assertEquals("COOL", stats.thermalLabel)
        assertEquals(1000f / 120f, stats.frameBudgetMs, 0.001f)

        val empty = HyperGamingEngine.computeStats(emptyList())
        assertEquals(0, empty.sampleCount)
        assertFalse(empty.hasSamples)
        assertTrue(empty.sparklineFps.isEmpty())
        assertTrue(empty.sparklineFrametimeMs.isEmpty())
    }

    @Test
    fun computeStats_detectsLocked120HzPacingAndThermalStates() {
        val paced = (1..120).map { index ->
            FramePacingSample(
                fps = 120,
                frametimeMs = if (index == 120) 9.0f else 8.33f,
                x1sMtpMs = 3f,
                thermalHeadroom = 0.4f,
            )
        }
        val stats = HyperGamingEngine.computeStats(paced)
        assertEquals(120, stats.sampleCount)
        // Nearest rank for p99 of 120 samples -> rank 119 -> 8.33 ms.
        assertEquals(8.33f, stats.p99FrametimeMs, 0.001f)
        assertTrue(stats.is120HzPaced)
        assertEquals("WARM", stats.thermalLabel)

        val hot = HyperGamingEngine.computeStats(
            listOf(FramePacingSample(fps = 90, frametimeMs = 11.1f, x1sMtpMs = 3f, thermalHeadroom = 0.1f)),
        )
        assertEquals("HOT", hot.thermalLabel)
        assertFalse(hot.is120HzPaced)
    }

    @Test
    fun recordFrame_rolls120SampleWindowAndSanitizesInputs() {
        val h = Harness()
        for (i in 1..150) {
            val fps = 60 + (i % 60)
            h.engine.recordFrame(
                fps = fps,
                frametimeMs = 1000f / fps,
                x1sMtpMs = 3f,
                droppedFrames = if (i == 150) 2 else 0,
                thermalHeadroom = 2f,
            )
        }
        val state = h.state
        assertEquals(120, state.frameSamples.size)
        assertEquals(120, state.frameStats.sampleCount)
        assertEquals(120, state.frameStats.sparklineFps.size)
        assertEquals(120, state.frameStats.sparklineFrametimeMs.size)
        // Samples 1..30 evicted: oldest surviving is i=31 -> fps 60 + 31 = 91.
        assertEquals(91, state.frameSamples.first().fps)
        assertEquals(90, state.frameSamples.last().fps)
        assertEquals(90, state.frameStats.currentFps)
        assertEquals(60, state.frameStats.minFps)
        assertEquals(119, state.frameStats.maxFps)
        assertEquals(90f, state.frameStats.sparklineFps.last(), 0.001f)
        assertEquals(2, state.frameStats.droppedFrames)
        assertEquals(2f / 122f * 100f, state.frameStats.dropRatePercent, 0.001f)
        assertEquals(1f, state.frameStats.thermalHeadroom, 0.001f)
        assertEquals(3f, state.frameStats.x1sMtpMs, 0.001f)
        assertEquals(90, state.fps)

        val reset = h.engine.resetFrameStats()
        assertEquals(0, reset.frameSamples.size)
        assertEquals(0, reset.frameStats.sampleCount)
        assertTrue(reset.frameStats.sparklineFps.isEmpty())

        // Defaults derive frametime from FPS and X1S latency from hardware profile.
        val derived = h.engine.recordFrame(fps = 120)
        assertEquals(1, derived.sampleCount)
        assertEquals(1000f / 120f, derived.sparklineFrametimeMs.single(), 0.01f)
        assertEquals(3f, derived.x1sMtpMs, 0.001f)
        assertEquals(1f, derived.thermalHeadroom, 0.001f)
        assertEquals(0, derived.droppedFrames)

        // Invalid values are clamped/sanitized.
        h.engine.resetFrameStats()
        val sanitized = h.engine.recordSample(
            FramePacingSample(
                fps = -12,
                frametimeMs = -4f,
                x1sMtpMs = -1f,
                droppedFrames = -5,
                thermalHeadroom = 9f,
            ),
        )
        assertEquals(1, sanitized.sampleCount)
        assertEquals(0, sanitized.currentFps)
        assertEquals(0f, sanitized.p99FrametimeMs, 0.001f)
        assertEquals(0f, sanitized.x1sMtpMs, 0.001f)
        assertEquals(0, sanitized.droppedFrames)
        assertEquals(1f, sanitized.thermalHeadroom, 0.001f)

        h.engine.resetFrameStats()
        val nanSample = h.engine.recordSample(
            FramePacingSample(
                fps = 120,
                frametimeMs = Float.NaN,
                x1sMtpMs = Float.POSITIVE_INFINITY,
                droppedFrames = 0,
                thermalHeadroom = Float.NaN,
            ),
        )
        assertEquals(120, nanSample.currentFps)
        assertEquals(0f, nanSample.sparklineFrametimeMs.last(), 0.001f)
        assertEquals(0f, nanSample.x1sMtpMs, 0.001f)
        assertEquals(0f, nanSample.thermalHeadroom, 0.001f)
    }

    // ── Gamepad mapping + tuning ────────────────────────────────────────────

    @Test
    fun gamepadVendor_detectionCoversAllBluetoothNames() {
        assertEquals(GamepadVendor.XBOX, GamepadVendor.detect("Xbox Wireless Controller"))
        assertEquals(GamepadVendor.XBOX, GamepadVendor.detect("Microsoft X-Box Pad"))
        assertEquals(GamepadVendor.DUALSENSE, GamepadVendor.detect("DualSense Wireless Controller"))
        assertEquals(GamepadVendor.DUALSENSE, GamepadVendor.detect("Sony Wireless Controller"))
        assertEquals(GamepadVendor.SWITCH_PRO, GamepadVendor.detect("Nintendo Switch Pro Controller"))
        assertEquals(GamepadVendor.SWITCH_PRO, GamepadVendor.detect("Joy-Con (L)"))
        assertEquals(GamepadVendor.EIGHTBITDO, GamepadVendor.detect("8BitDo Pro 2"))
        assertEquals(GamepadVendor.EIGHTBITDO, GamepadVendor.detect("8BitDo Ultimate"))
        assertEquals(GamepadVendor.GENERIC_HID, GamepadVendor.detect("Bluetooth Gamepad"))
        assertEquals(GamepadVendor.GENERIC_HID, GamepadVendor.detect("   "))
        assertEquals(5, GamepadVendor.entries.size)
        assertTrue(GamepadVendor.DUALSENSE.supportsGyro)
        assertFalse(GamepadVendor.XBOX.supportsGyro)
        assertTrue(GamepadVendor.XBOX.supportsHaptics)
        assertFalse(GamepadVendor.EIGHTBITDO.supportsHaptics)
        assertEquals(8, GamepadAction.entries.size)
        assertEquals(8, defaultGamepadBindings(GamepadVendor.XBOX).size)
        assertEquals(8, defaultGamepadBindings(GamepadVendor.SWITCH_PRO).size)
        assertEquals(8, GamepadButtonMapping.defaultsFor(GamepadVendor.DUALSENSE).size)
    }

    @Test
    fun connectGamepad_autoDetectsVendorPreservesTuningAndClampsBattery() {
        val h = Harness()
        h.engine.setGamepadDeadzone(0.2f)
        val ds = h.engine.connectGamepad("DualSense Wireless Controller", batteryPercent = 150)
        assertTrue(ds.connected)
        assertEquals(GamepadVendor.DUALSENSE, ds.vendor)
        assertEquals("DualSense Wireless Controller", ds.deviceName)
        assertEquals(100, ds.batteryPercent)
        assertEquals(GamepadVendor.DUALSENSE, ds.mapping.vendor)
        assertEquals(GamepadControl.A, ds.mapping.buttonFor(GamepadAction.CONFIRM))
        assertEquals(GamepadControl.B, ds.mapping.buttonFor(GamepadAction.CANCEL))
        assertEquals(GamepadControl.MIC, ds.mapping.buttonFor(GamepadAction.VOICE_ASSIST))
        assertEquals(0.2f, ds.mapping.deadzone, 0.001f)
        assertNull(ds.activeAction)
        assertNull(ds.lastInputAtMillis)
        assertEquals(ds, h.state.gamepad)
        assertTrue(ds.statusLabel.contains("DualSense"))
        assertTrue(h.state.activeTargetLabel == ConsoleDeviceProfile.NATIVE_BLOOD_XR.label)

        // Switch Pro swaps A/B for Nintendo confirm/cancel semantics.
        val switch = h.engine.connectGamepad("Nintendo Switch Pro Controller", batteryPercent = -5)
        assertEquals(GamepadVendor.SWITCH_PRO, switch.vendor)
        assertEquals(0, switch.batteryPercent)
        assertEquals(GamepadControl.B, switch.mapping.buttonFor(GamepadAction.CONFIRM))
        assertEquals(GamepadControl.A, switch.mapping.buttonFor(GamepadAction.CANCEL))
        assertEquals(GamepadControl.Y, switch.mapping.buttonFor(GamepadAction.INTERACT))
        assertEquals(0.2f, switch.mapping.deadzone, 0.001f)

        // Empty name falls back to the generic HID profile name.
        val generic = h.engine.connectGamepad("   ")
        assertEquals("Bluetooth Gamepad", generic.deviceName)
        assertEquals(GamepadVendor.GENERIC_HID, generic.vendor)
        assertNull(generic.batteryPercent)
        assertTrue(h.state.gamepad.mappingSummary.contains("Confirm A"))

        // Explicit vendor wins over name detection.
        val xbox = h.engine.connectGamepad("Arcade Stick", vendor = GamepadVendor.XBOX, batteryPercent = 42)
        assertEquals(GamepadVendor.XBOX, xbox.vendor)
        assertEquals(42, xbox.batteryPercent)
        assertEquals(GamepadControl.DPAD_UP, xbox.mapping.buttonFor(GamepadAction.CROSSHAIR_TOGGLE))
        assertEquals(GamepadControl.SHARE, xbox.mapping.buttonFor(GamepadAction.SCREENSHOT))
    }

    @Test
    fun gamepadTuning_clampsDeadzoneTriggerCurveAndInvertY() {
        val h = Harness()
        h.engine.connectGamepad("Xbox Wireless Controller")
        assertEquals(0.12f, h.state.gamepad.mapping.deadzone, 0.001f)
        assertEquals(0.08f, h.state.gamepad.mapping.triggerThreshold, 0.001f)
        assertEquals(1f, h.state.gamepad.mapping.triggerExponent, 0.001f)

        assertEquals(0f, h.engine.setGamepadDeadzone(-1f).mapping.deadzone, 0.001f)
        assertEquals(0.45f, h.engine.setGamepadDeadzone(9f).mapping.deadzone, 0.001f)
        assertEquals(0.12f, h.engine.setGamepadDeadzone(0.12f).mapping.deadzone, 0.001f)
        assertEquals(0.12f, h.engine.setGamepadDeadzone(Float.NaN).mapping.deadzone, 0.001f)

        assertEquals(0.02f, h.engine.setTriggerThreshold(-2f).mapping.triggerThreshold, 0.001f)
        assertEquals(0.5f, h.engine.setTriggerThreshold(2f).mapping.triggerThreshold, 0.001f)
        assertEquals(0.08f, h.engine.setTriggerThreshold(0.08f).mapping.triggerThreshold, 0.001f)

        assertEquals(0.5f, h.engine.setTriggerExponent(0.1f).mapping.triggerExponent, 0.001f)
        assertEquals(2f, h.engine.setTriggerExponent(9f).mapping.triggerExponent, 0.001f)
        assertEquals(1f, h.engine.setTriggerExponent(1f).mapping.triggerExponent, 0.001f)

        val inverted = h.engine.setGamepadInvertY(true)
        assertTrue(inverted.mapping.invertY)
        assertEquals(inverted, h.state.gamepad)
    }

    @Test
    fun deadzoneAndTriggerMath_rescaleRadialStickAndApplyCurve() {
        val mapping = GamepadButtonMapping(
            deadzone = 0.12f,
            triggerThreshold = 0.08f,
            triggerExponent = 1f,
        )
        val below = mapping.applyDeadzone(0.05f, 0.05f)
        assertEquals(0f, below.first, 0.0001f)
        assertEquals(0f, below.second, 0.0001f)

        val edge = mapping.applyDeadzone(0.12f, 0f)
        assertEquals(0f, edge.first, 0.0001f)
        assertEquals(0f, edge.second, 0.0001f)

        // Radial deadzone rescales 0.56 -> (0.56 - 0.12) / (1 - 0.12) = 0.5.
        val half = mapping.applyDeadzone(0.56f, 0f)
        assertEquals(0.5f, half.first, 0.0001f)
        assertEquals(0f, half.second, 0.0001f)

        val full = mapping.applyDeadzone(-1f, 0f)
        assertEquals(-1f, full.first, 0.0001f)
        assertEquals(0f, full.second, 0.0001f)

        val diagonal = mapping.applyDeadzone(0.3f, 0.4f)
        val magnitude = sqrt(diagonal.first * diagonal.first + diagonal.second * diagonal.second)
        assertEquals((0.5f - 0.12f) / (1f - 0.12f), magnitude, 0.0005f)
        assertEquals(diagonal.first / diagonal.second, 0.3f / 0.4f, 0.001f)

        val inverted = mapping.copy(invertY = true).applyDeadzone(0f, 0.56f)
        assertEquals(0f, inverted.first, 0.0001f)
        assertEquals(-0.5f, inverted.second, 0.0001f)

        val clamped = mapping.copy(deadzone = 1.5f).applyDeadzone(1f, 0f)
        assertEquals(1f, clamped.first, 0.0001f)

        // Triggers: cut-off below threshold, rescale after, then apply exponent.
        assertEquals(0f, mapping.triggerValue(-1f), 0.0001f)
        assertEquals(0f, mapping.triggerValue(0.04f), 0.0001f)
        assertEquals(0f, mapping.triggerValue(0.08f), 0.0001f)
        // (0.54 - 0.08) / (1 - 0.08) = 0.5.
        assertEquals(0.5f, mapping.triggerValue(0.54f), 0.0001f)
        assertEquals(1f, mapping.triggerValue(1f), 0.0001f)
        assertEquals(1f, mapping.triggerValue(3f), 0.0001f)

        val quadratic = mapping.copy(triggerExponent = 2f)
        assertEquals(0.25f, quadratic.triggerValue(0.54f), 0.0001f)
        val soft = mapping.copy(triggerExponent = 0.5f)
        assertEquals(sqrt(0.5f), soft.triggerValue(0.54f), 0.0001f)
    }

    @Test
    fun remapButton_swapsOccupiedControlsAndResolvesPresses() {
        val h = Harness()
        h.engine.connectGamepad("Xbox Wireless Controller")
        h.now = 20_000L

        val first = h.engine.remapButton(GamepadAction.CONFIRM, GamepadControl.DPAD_DOWN)
        assertEquals(GamepadControl.DPAD_DOWN, first.mapping.buttonFor(GamepadAction.CONFIRM))
        assertNull(first.mapping.actionFor(GamepadControl.A))
        assertEquals(GamepadAction.CONFIRM, first.mapping.actionFor(GamepadControl.DPAD_DOWN))

        // Rebinding CANCEL onto DPAD_DOWN swaps the old CANCEL control (B) to CONFIRM.
        val second = h.engine.remapButton(GamepadAction.CANCEL, GamepadControl.DPAD_DOWN)
        assertEquals(GamepadControl.DPAD_DOWN, second.mapping.buttonFor(GamepadAction.CANCEL))
        assertEquals(GamepadControl.B, second.mapping.buttonFor(GamepadAction.CONFIRM))
        assertEquals(GamepadAction.CONFIRM, second.mapping.actionFor(GamepadControl.B))
        assertEquals(GamepadAction.CANCEL, second.mapping.actionFor(GamepadControl.DPAD_DOWN))
        assertNull(second.mapping.actionFor(GamepadControl.A))

        assertEquals(GamepadAction.CONFIRM, h.engine.pressGamepadButton(GamepadControl.B))
        assertEquals(GamepadAction.CONFIRM, h.state.gamepad.activeAction)
        assertEquals(20_000L, h.state.gamepad.lastInputAtMillis ?: -1L)
        assertTrue(h.state.gamepad.mappingSummary.contains("Confirm B"))

        assertNull(h.engine.releaseGamepadButton().activeAction)
        assertEquals(GamepadAction.CANCEL, h.engine.pressGamepadButton(GamepadControl.DPAD_DOWN))
        assertNull(h.engine.pressGamepadButton(GamepadControl.A))
        // Failed presses preserve the previous active action and timestamp.
        assertEquals(GamepadAction.CANCEL, h.state.gamepad.activeAction)
        assertEquals(20_000L, h.state.gamepad.lastInputAtMillis ?: -1L)

        h.now = 25_000L
        assertEquals(GamepadAction.QUICK_HUD, h.engine.pressGamepadButton(GamepadControl.BACK))
        assertEquals(25_000L, h.state.gamepad.lastInputAtMillis ?: -1L)

        val off = h.engine.disconnectGamepad()
        assertFalse(off.connected)
        assertEquals("", off.deviceName)
        assertNull(off.batteryPercent)
        assertNull(off.activeAction)
        assertNull(off.lastInputAtMillis)
        assertNull(h.engine.pressGamepadButton(GamepadControl.BACK))
        assertEquals(off.mapping, h.state.gamepad.mapping)
        assertTrue(off.statusLabel.contains("BT 5.3"))
    }

    @Test
    fun resetGamepadMapping_restoresVendorDefaultsButKeepsTuning() {
        val h = Harness()
        h.engine.connectGamepad("Nintendo Switch Pro Controller")
        h.engine.setGamepadDeadzone(0.2f)
        h.engine.setTriggerThreshold(0.15f)
        h.engine.setTriggerExponent(1.5f)
        h.engine.remapButton(GamepadAction.CONFIRM, GamepadControl.A)
        assertEquals(GamepadControl.A, h.state.gamepad.mapping.buttonFor(GamepadAction.CONFIRM))
        assertEquals(GamepadControl.B, h.state.gamepad.mapping.buttonFor(GamepadAction.CANCEL))

        val reset = h.engine.resetGamepadMapping()
        assertEquals(GamepadControl.B, reset.mapping.buttonFor(GamepadAction.CONFIRM))
        assertEquals(GamepadControl.A, reset.mapping.buttonFor(GamepadAction.CANCEL))
        assertEquals(GamepadControl.Y, reset.mapping.buttonFor(GamepadAction.INTERACT))
        assertEquals(0.2f, reset.mapping.deadzone, 0.001f)
        assertEquals(0.15f, reset.mapping.triggerThreshold, 0.001f)
        assertEquals(1.5f, reset.mapping.triggerExponent, 0.001f)
        assertEquals(GamepadVendor.SWITCH_PRO, reset.vendor)
    }

    // ── Crosshair clamping + presets ────────────────────────────────────────

    @Test
    fun crosshairNormalization_clampsEveryFieldAndForcesOpaqueNeonRgb() {
        val raw = CrosshairConfig(
            enabled = true,
            style = CrosshairStyle.CROSS,
            colorArgb = 0x80123456L,
            thickness = 999f,
            opacity = 5f,
            size = -10f,
            gap = 99f,
            offsetX = -999f,
            offsetY = 999f,
        )
        val clamped = raw.normalized()
        assertTrue(clamped.enabled)
        assertEquals(CrosshairStyle.CROSS, clamped.style)
        assertEquals(0xFF123456L, clamped.colorArgb)
        assertEquals(8f, clamped.thickness, 0.001f)
        assertEquals(1f, clamped.opacity, 0.001f)
        assertEquals(8f, clamped.size, 0.001f)
        assertEquals(24f, clamped.gap, 0.001f)
        assertEquals(-200f, clamped.offsetX, 0.001f)
        assertEquals(200f, clamped.offsetY, 0.001f)
        assertEquals("#123456", clamped.colorHex)
        assertEquals(1f, clamped.alpha, 0.001f)

        val lower = CrosshairConfig(
            enabled = true,
            colorArgb = 0xFF000000L,
            thickness = 0f,
            opacity = -2f,
            size = 0f,
            gap = -5f,
            offsetX = -1000f,
            offsetY = -1000f,
        ).normalized()
        assertEquals(CrosshairConfig.MIN_THICKNESS, lower.thickness, 0.001f)
        assertEquals(CrosshairConfig.MIN_OPACITY, lower.opacity, 0.001f)
        assertEquals(CrosshairConfig.MIN_SIZE, lower.size, 0.001f)
        assertEquals(CrosshairConfig.MIN_GAP, lower.gap, 0.001f)
        assertEquals(CrosshairConfig.MIN_OFFSET, lower.offsetX, 0.001f)
        assertEquals(CrosshairConfig.MIN_OFFSET, lower.offsetY, 0.001f)
        assertEquals("#000000", lower.colorHex)
        assertEquals(CrosshairConfig.MIN_OPACITY, lower.alpha, 0.001f)

        val nan = CrosshairConfig(
            enabled = true,
            thickness = Float.NaN,
            opacity = Float.NaN,
            size = Float.NaN,
            gap = Float.NaN,
            offsetX = Float.NaN,
            offsetY = Float.NaN,
        ).normalized()
        assertEquals(2f, nan.thickness, 0.001f)
        assertEquals(0.9f, nan.opacity, 0.001f)
        assertEquals(16f, nan.size, 0.001f)
        assertEquals(4f, nan.gap, 0.001f)
        assertEquals(0f, nan.offsetX, 0.001f)
        assertEquals(0f, nan.offsetY, 0.001f)

        assertEquals(4, CrosshairStyle.entries.size)
        assertEquals(6, CrosshairConfig.NEON_COLORS.size)
        assertEquals(6, CrosshairConfig.NEON_COLORS.toSet().size)
        assertTrue(CrosshairConfig.NEON_COLORS.all { (it and 0xFF000000L) == 0xFF000000L })
        assertEquals(CrosshairStyle.DOT, CrosshairConfig.default().style)
        assertFalse(CrosshairConfig.default().enabled)
    }

    @Test
    fun crosshairEngineSetters_toggleCycleNudgeAndReset() {
        val h = Harness()
        assertFalse(h.state.crosshair.enabled)
        assertEquals(CrosshairStyle.DOT, h.state.crosshair.style)

        assertTrue(h.engine.toggleCrosshair().crosshair.enabled)
        assertFalse(h.engine.toggleCrosshair().crosshair.enabled)
        assertTrue(h.engine.setCrosshairEnabled(true).crosshair.enabled)

        assertEquals(CrosshairStyle.CROSS, h.engine.cycleCrosshairStyle().crosshair.style)
        assertEquals(CrosshairStyle.CHEVRON, h.engine.cycleCrosshairStyle().crosshair.style)
        assertEquals(CrosshairStyle.CIRCLE_DOT, h.engine.cycleCrosshairStyle().crosshair.style)
        assertEquals(CrosshairStyle.DOT, h.engine.cycleCrosshairStyle().crosshair.style)
        assertEquals(CrosshairStyle.CHEVRON, h.engine.setCrosshairStyle(CrosshairStyle.CHEVRON).crosshair.style)

        assertEquals(0xFFABCDEFL, h.engine.setCrosshairColor(0x00ABCDEFL).crosshair.colorArgb)
        assertEquals("#ABCDEF", h.state.crosshair.colorHex)
        assertEquals(8f, h.engine.setCrosshairThickness(99f).crosshair.thickness, 0.001f)
        assertEquals(0.5f, h.engine.setCrosshairThickness(0.01f).crosshair.thickness, 0.001f)
        assertEquals(1f, h.engine.setCrosshairOpacity(9f).crosshair.opacity, 0.001f)
        assertEquals(0.1f, h.engine.setCrosshairOpacity(0f).crosshair.opacity, 0.001f)
        assertEquals(64f, h.engine.setCrosshairSize(999f).crosshair.size, 0.001f)
        assertEquals(24f, h.engine.setCrosshairGap(999f).crosshair.gap, 0.001f)

        val nudged = h.engine.nudgeCrosshair(10f, -5f)
        assertEquals(10f, nudged.crosshair.offsetX, 0.001f)
        assertEquals(-5f, nudged.crosshair.offsetY, 0.001f)
        val overdrawn = h.engine.nudgeCrosshair(500f, 500f)
        assertEquals(200f, overdrawn.crosshair.offsetX, 0.001f)
        assertEquals(200f, overdrawn.crosshair.offsetY, 0.001f)

        val reset = h.engine.resetCrosshair()
        assertTrue(reset.crosshair.enabled)
        assertEquals(CrosshairStyle.DOT, reset.crosshair.style)
        assertEquals(CrosshairConfig.NEON_GREEN, reset.crosshair.colorArgb)
        assertEquals(2f, reset.crosshair.thickness, 0.001f)
        assertEquals(0.9f, reset.crosshair.opacity, 0.001f)
        assertEquals(16f, reset.crosshair.size, 0.001f)
        assertEquals(4f, reset.crosshair.gap, 0.001f)
        assertEquals(0f, reset.crosshair.offsetX, 0.001f)
        assertEquals(0f, reset.crosshair.offsetY, 0.001f)
    }

    // ── Cloud + Blood XR quick launch ───────────────────────────────────────

    @Test
    fun cloudPresets_exposeStreamTargetsBitratesAndLatencyBudgets() {
        assertEquals(5, CloudGamingService.entries.size)
        assertEquals(5, CloudGamingService.entries.map { it.wire }.toSet().size)
        assertEquals(CloudGamingService.MOONLIGHT, CloudGamingService.fromWire("moonlight"))
        assertEquals(CloudGamingService.GEFORCE_NOW, CloudGamingService.fromWire("geforce_now"))
        assertEquals(CloudGamingService.PS_REMOTE_PLAY, CloudGamingService.fromWire("PS Remote Play"))
        assertNull(CloudGamingService.fromWire("stadia"))
        assertNull(CloudGamingService.fromWire(null))

        val moonlight = CloudGamingService.MOONLIGHT
        assertEquals("Moonlight", moonlight.label)
        assertEquals("com.limelight", moonlight.packageName)
        assertEquals(1920, moonlight.streamWidth)
        assertEquals(1080, moonlight.streamHeight)
        assertEquals(120, moonlight.streamRefreshHz)
        assertEquals(80, moonlight.recommendedBitrateMbps)
        assertEquals(12, moonlight.latencyBudgetMs)
        assertEquals(1920, moonlight.streamProfile.width)
        assertEquals(1080, moonlight.streamProfile.height)
        assertEquals(120, moonlight.streamProfile.refreshHz)
        assertEquals(12f, moonlight.streamProfile.latencyMs, 0.001f)
        assertFalse(moonlight.streamProfile.hdr)
        assertEquals("1920×1080 @ 120Hz", moonlight.streamProfile.label)

        val xbox = CloudGamingService.XBOX_CLOUD
        assertEquals(1920, xbox.streamWidth)
        assertEquals(1080, xbox.streamHeight)
        assertEquals(60, xbox.streamRefreshHz)
        assertEquals(35, xbox.recommendedBitrateMbps)
        assertEquals(25, xbox.latencyBudgetMs)
        assertEquals("com.microsoft.xcloud", xbox.packageName)

        val geforce = CloudGamingService.GEFORCE_NOW
        assertEquals(1920, geforce.streamWidth)
        assertEquals(1200, geforce.streamHeight)
        assertEquals(120, geforce.streamRefreshHz)
        assertEquals(75, geforce.recommendedBitrateMbps)
        assertEquals(15, geforce.latencyBudgetMs)
        assertEquals(0xFF76B900L, geforce.accentArgb)

        val steamLink = CloudGamingService.STEAM_LINK
        assertEquals(1920, steamLink.streamWidth)
        assertEquals(1200, steamLink.streamHeight)
        assertEquals(120, steamLink.streamRefreshHz)
        assertEquals(100, steamLink.recommendedBitrateMbps)
        assertEquals(8, steamLink.latencyBudgetMs)
        assertEquals("com.valvesoftware.steamlink", steamLink.packageName)

        val remotePlay = CloudGamingService.PS_REMOTE_PLAY
        assertEquals(1920, remotePlay.streamWidth)
        assertEquals(1080, remotePlay.streamHeight)
        assertEquals(60, remotePlay.streamRefreshHz)
        assertEquals(30, remotePlay.recommendedBitrateMbps)
        assertEquals(20, remotePlay.latencyBudgetMs)
        assertEquals("com.playstation.psremoteplay", remotePlay.packageName)
    }

    @Test
    fun quickLaunchCloud_updatesTargetSummaryAndEmitsRequest() {
        val h = Harness()
        val state = h.engine.quickLaunchCloud(CloudGamingService.MOONLIGHT)
        assertEquals(CloudGamingService.MOONLIGHT, state.activeCloudService)
        assertNull(state.activeBloodXrGameId)
        assertEquals(ConsoleDeviceProfile.CLOUD_STREAMING, state.consoleProfile)
        assertEquals("Moonlight", state.activeTargetLabel)
        assertTrue(state.lastNegotiationSummary.contains("Moonlight"))
        assertTrue(state.lastNegotiationSummary.contains("1920×1080 @ 120Hz"))
        assertTrue(state.lastNegotiationSummary.contains("80 Mbps"))
        assertTrue(state.lastNegotiationSummary.contains("≤12ms"))

        val request = state.lastQuickLaunch!!
        assertEquals(QuickLaunchKind.CLOUD, request.kind)
        assertEquals("moonlight", request.id)
        assertEquals("Moonlight", request.label)
        assertEquals(CloudGamingService.MOONLIGHT.streamProfile, request.streamProfile)
        assertNull(request.worldId)
        assertFalse(request.immersive)
        assertEquals(listOf(request), h.launches)

        // Switching services replaces the active cloud target.
        val geforce = h.engine.quickLaunchCloud(CloudGamingService.GEFORCE_NOW)
        assertEquals(CloudGamingService.GEFORCE_NOW, geforce.activeCloudService)
        assertEquals("geforce_now", geforce.lastQuickLaunch!!.id)
        assertTrue(geforce.lastNegotiationSummary.contains("75 Mbps"))
        assertEquals(2, h.launches.size)
        assertEquals("GeForce NOW", geforce.activeTargetLabel)
    }

    @Test
    fun quickLaunchBloodXr_usesCatalogAndRejectsUnknownWorlds() {
        val h = Harness()
        assertEquals(3, BLOOD_XR_QUICK_GAMES.size)
        assertEquals(setOf("aura-pulse", "aura-beats", "aura-tabletop"), BLOOD_XR_QUICK_GAMES.map { it.worldId }.toSet())

        val launched = h.engine.quickLaunchBloodXr("aura-beats")
        assertNotNull(launched)
        val state = launched!!
        assertEquals("aura-beats", state.activeBloodXrGameId)
        assertNull(state.activeCloudService)
        assertEquals(ConsoleDeviceProfile.NATIVE_BLOOD_XR, state.consoleProfile)
        assertEquals("Aura Beats", state.activeTargetLabel)
        assertTrue(state.lastNegotiationSummary.contains("Aura Beats"))
        assertTrue(state.lastNegotiationSummary.contains("120 FPS target"))

        val request = state.lastQuickLaunch!!
        assertEquals(QuickLaunchKind.BLOOD_XR, request.kind)
        assertEquals("aura-beats", request.id)
        assertEquals("Aura Beats", request.label)
        assertEquals("aura-beats", request.worldId)
        assertTrue(request.immersive)
        assertEquals(1920, request.streamProfile!!.width)
        assertEquals(1200, request.streamProfile!!.height)
        assertEquals(120, request.streamProfile!!.refreshHz)
        assertEquals(3f, request.streamProfile!!.latencyMs, 0.001f)
        assertEquals(listOf(request), h.launches)

        // Case-insensitive catalog lookup; Aura Tabletop targets 90 Hz.
        val chess = h.engine.quickLaunchBloodXr("  Aura Tabletop  ") ?: h.engine.quickLaunchBloodXr("aura-tabletop")!!
        assertEquals("aura-tabletop", chess.activeBloodXrGameId)
        assertEquals(90, chess.lastQuickLaunch!!.streamProfile!!.refreshHz)
        assertEquals(2, h.launches.size)

        // Cloud launch clears the active Blood XR game and vice versa.
        val cloud = h.engine.quickLaunchCloud(CloudGamingService.STEAM_LINK)
        assertEquals(CloudGamingService.STEAM_LINK, cloud.activeCloudService)
        assertNull(cloud.activeBloodXrGameId)
        val backToGame = h.engine.quickLaunchBloodXr("aura-pulse")!!
        assertEquals("aura-pulse", backToGame.activeBloodXrGameId)
        assertNull(backToGame.activeCloudService)

        val before = h.state
        val launchesBefore = h.launches.size
        assertNull(h.engine.quickLaunchBloodXr("missing-world"))
        assertNull(h.engine.quickLaunchBloodXr("   "))
        assertEquals(before, h.state)
        assertEquals(launchesBefore, h.launches.size)
    }

    @Test
    fun quickLaunch_detectsVendorNameCaseInsensitivelyAndKeepsDpInProfileWhenConnected() {
        val h = Harness()
        // Unknown display name must not match the catalog.
        assertNull(h.engine.quickLaunchBloodXr("blood-hunt-2"))

        h.engine.onDpInSourceConnected(ps5Source)
        val dpProfile = h.state.dpInProfile
        val summary = h.state.lastNegotiationSummary
        val launched = h.engine.quickLaunchCloud(CloudGamingService.GEFORCE_NOW)
        assertEquals(CloudGamingService.GEFORCE_NOW, launched.activeCloudService)
        assertEquals(ConsoleDeviceProfile.PS5_1080P_120, launched.consoleProfile)
        assertEquals(dpProfile, launched.dpInProfile)
        assertEquals(summary, launched.lastNegotiationSummary)
        assertEquals(QuickLaunchKind.CLOUD, launched.lastQuickLaunch!!.kind)

        val game = h.engine.quickLaunchBloodXr("aura-pulse")!!
        assertEquals(ConsoleDeviceProfile.PS5_1080P_120, game.consoleProfile)
        assertEquals(dpProfile, game.dpInProfile)
        assertEquals(2, h.launches.size)
    }

    // ── Companion HUDs ──────────────────────────────────────────────────────

    @Test
    fun companionHuds_defaultsTogglesSquadVoiceAndMute() {
        val h = Harness()
        val initial = h.state.companion
        assertFalse(initial.discordOverlayVisible)
        assertFalse(initial.walkthroughVisible)
        assertEquals(3, initial.squad.size)
        assertEquals(1, initial.speakingCount)
        assertEquals(1, initial.mutedCount)
        assertTrue(initial.discordChannel.contains("Squad Voice"))
        assertEquals(CompanionHudState.default(), initial)

        assertTrue(h.engine.toggleDiscordOverlay().companion.discordOverlayVisible)
        assertTrue(h.engine.toggleWalkthroughGuide().companion.walkthroughVisible)
        assertTrue(h.state.companion.discordOverlayVisible)
        assertTrue(h.state.companion.walkthroughVisible)
        assertFalse(h.engine.setDiscordOverlayVisible(false).companion.discordOverlayVisible)
        assertFalse(h.engine.setWalkthroughVisible(false).companion.walkthroughVisible)

        // Muted members never register as speaking.
        assertEquals(2, h.engine.setSquadMemberSpeaking("kai", true).companion.speakingCount)
        assertEquals(2, h.engine.setSquadMemberSpeaking("rook", true).companion.speakingCount)
        assertEquals(1, h.engine.setSquadMemberSpeaking("nova", false).companion.speakingCount)
        assertEquals(0, h.engine.setSquadMemberSpeaking("kai", false).companion.speakingCount)

        // Muting the speaking member clears their talk indicator.
        val mutedNova = h.engine.toggleSquadMute("nova")
        assertTrue(mutedNova.companion.squad.first { it.id == "nova" }.muted)
        assertFalse(mutedNova.companion.squad.first { it.id == "nova" }.speaking)
        assertEquals(0, mutedNova.companion.speakingCount)
        assertEquals(2, mutedNova.companion.mutedCount)

        val unmutedRook = h.engine.toggleSquadMute("rook")
        assertFalse(unmutedRook.companion.squad.first { it.id == "rook" }.muted)
        assertEquals(1, unmutedRook.companion.mutedCount)
        // Unknown member id is a no-op.
        val unchanged = h.engine.toggleSquadMute("ghost")
        assertEquals(unmutedRook.companion, unchanged.companion)

        val squad = listOf(
            VoiceSquadMember(id = "echo", displayName = "Echo", speaking = true),
            VoiceSquadMember(id = "sable", displayName = "Sable", muted = true),
        )
        val custom = h.engine.setSquad("  Raid Room  ", squad)
        assertEquals("Raid Room", custom.companion.discordChannel)
        assertEquals(2, custom.companion.squad.size)
        assertEquals(1, custom.companion.speakingCount)
        val blankChannel = h.engine.setSquad("   ", squad)
        assertEquals("Raid Room", blankChannel.companion.discordChannel)
    }

    @Test
    fun walkthroughGuide_advancesMarksCompletionRewindsAndResets() {
        val h = Harness()
        val initial = h.state.companion
        assertEquals(4, initial.walkthroughSteps.size)
        assertEquals(0, initial.completedSteps)
        assertEquals(0, initial.activeStepIndex)
        assertEquals(0f, initial.walkthroughProgress, 0.001f)
        assertFalse(initial.allStepsCompleted)
        assertEquals("Scout the reliquary", initial.currentStep!!.title)

        val first = h.engine.advanceWalkthroughStep().companion
        assertEquals(1, first.activeStepIndex)
        assertEquals(1, first.completedSteps)
        assertEquals(0.25f, first.walkthroughProgress, 0.001f)
        assertTrue(first.walkthroughSteps[0].completed)
        assertFalse(first.walkthroughSteps[1].completed)
        assertEquals("Break the blood seals", first.currentStep!!.title)
        assertFalse(first.allStepsCompleted)

        val second = h.engine.advanceWalkthroughStep().companion
        assertEquals(2, second.activeStepIndex)
        assertEquals(2, second.completedSteps)
        assertEquals(0.5f, second.walkthroughProgress, 0.001f)
        assertEquals("Stagger the Warden", second.currentStep!!.title)

        val third = h.engine.advanceWalkthroughStep().companion
        assertEquals(3, third.activeStepIndex)
        assertEquals(3, third.completedSteps)
        assertEquals(0.75f, third.walkthroughProgress, 0.001f)

        // Advancing on the final step marks everything complete and stays at the end.
        val done = h.engine.advanceWalkthroughStep().companion
        assertEquals(3, done.activeStepIndex)
        assertEquals(4, done.completedSteps)
        assertEquals(1f, done.walkthroughProgress, 0.001f)
        assertTrue(done.allStepsCompleted)
        assertTrue(done.walkthroughSteps.all { it.completed })

        val back = h.engine.previousWalkthroughStep().companion
        assertEquals(2, back.activeStepIndex)
        assertEquals(2, back.completedSteps)
        assertFalse(back.allStepsCompleted)
        assertFalse(back.walkthroughSteps[3].completed)

        val reset = h.engine.resetWalkthroughProgress().companion
        assertEquals(0, reset.activeStepIndex)
        assertEquals(0, reset.completedSteps)
        assertEquals(0f, reset.walkthroughProgress, 0.001f)
        assertTrue(reset.walkthroughSteps.none { it.completed })

        // previous at step 0 stays at step 0.
        assertEquals(0, h.engine.previousWalkthroughStep().companion.activeStepIndex)

        val customSteps = listOf(
            WalkthroughStep(title = "Phase 1"),
            WalkthroughStep(title = "Phase 2"),
            WalkthroughStep(title = "Phase 3"),
        )
        val custom = h.engine.setWalkthrough("  Raid Guide  ", customSteps).companion
        assertEquals("Raid Guide", custom.walkthroughTitle)
        assertEquals(3, custom.walkthroughSteps.size)
        assertEquals(0, custom.activeStepIndex)
        assertTrue(custom.currentStep!!.detail.isEmpty())
        assertFalse(custom.currentStep!!.completed)

        val blank = h.engine.setWalkthrough("   ", emptyList()).companion
        assertEquals("Walkthrough", blank.walkthroughTitle)
        assertEquals(4, blank.walkthroughSteps.size)
    }

    // ── Action dispatch ─────────────────────────────────────────────────────

    @Test
    fun dispatch_routesEveryUiIntentFamily() {
        val h = Harness()

        h.engine.dispatch(HyperGamingAction.SetRefreshRateLock(false))
        h.engine.dispatch(HyperGamingAction.SetRefreshRate(90))
        assertEquals(90, h.state.refreshRateHz)
        assertFalse(h.state.refreshRateLocked)
        h.engine.dispatch(HyperGamingAction.Lock120Hz)
        assertEquals(120, h.state.refreshRateHz)
        assertTrue(h.state.is120HzLocked)

        h.engine.onDpInSourceConnected(steamDeckSource)
        h.engine.dispatch(HyperGamingAction.SelectConsoleProfile(ConsoleDeviceProfile.PS5_1080P_120))
        assertEquals(ConsoleDeviceProfile.PS5_1080P_120, h.state.consoleProfile)
        assertFalse(h.state.autoProfileNegotiation)
        h.engine.dispatch(HyperGamingAction.SetAutoProfileNegotiation(true))
        assertEquals(ConsoleDeviceProfile.STEAM_DECK_1200P_120, h.state.consoleProfile)
        h.engine.dispatch(HyperGamingAction.SetDpInLowLatency(false))
        assertFalse(h.state.dpInLowLatency)
        assertEquals(22f, h.state.dpInProfile!!.latencyMs, 0.001f)

        h.engine.dispatch(HyperGamingAction.ConnectGamepad("Xbox Wireless Controller"))
        assertTrue(h.state.gamepad.connected)
        assertEquals(GamepadVendor.XBOX, h.state.gamepad.vendor)
        h.engine.dispatch(HyperGamingAction.SetGamepadDeadzone(0.25f))
        assertEquals(0.25f, h.state.gamepad.mapping.deadzone, 0.001f)
        h.engine.dispatch(HyperGamingAction.SetTriggerThreshold(0.2f))
        assertEquals(0.2f, h.state.gamepad.mapping.triggerThreshold, 0.001f)
        h.engine.dispatch(HyperGamingAction.RemapButton(GamepadAction.SCREENSHOT, GamepadControl.DPAD_RIGHT))
        assertEquals(GamepadControl.DPAD_RIGHT, h.state.gamepad.mapping.buttonFor(GamepadAction.SCREENSHOT))
        h.engine.dispatch(HyperGamingAction.ResetGamepadMapping)
        assertEquals(GamepadControl.SHARE, h.state.gamepad.mapping.buttonFor(GamepadAction.SCREENSHOT))
        h.engine.dispatch(HyperGamingAction.DisconnectGamepad)
        assertFalse(h.state.gamepad.connected)

        h.engine.dispatch(HyperGamingAction.ToggleCrosshair)
        assertTrue(h.state.crosshair.enabled)
        h.engine.dispatch(HyperGamingAction.SetCrosshairStyle(CrosshairStyle.CIRCLE_DOT))
        assertEquals(CrosshairStyle.CIRCLE_DOT, h.state.crosshair.style)
        h.engine.dispatch(HyperGamingAction.SetCrosshairColor(CrosshairConfig.NEON_CYAN))
        assertEquals(CrosshairConfig.NEON_CYAN, h.state.crosshair.colorArgb)
        h.engine.dispatch(HyperGamingAction.SetCrosshairThickness(100f))
        assertEquals(8f, h.state.crosshair.thickness, 0.001f)
        h.engine.dispatch(HyperGamingAction.SetCrosshairOpacity(0f))
        assertEquals(0.1f, h.state.crosshair.opacity, 0.001f)
        h.engine.dispatch(HyperGamingAction.SetCrosshairSize(40f))
        assertEquals(40f, h.state.crosshair.size, 0.001f)
        h.engine.dispatch(HyperGamingAction.SetCrosshairGap(8f))
        assertEquals(8f, h.state.crosshair.gap, 0.001f)
        h.engine.dispatch(HyperGamingAction.NudgeCrosshair(3f, 4f))
        assertEquals(3f, h.state.crosshair.offsetX, 0.001f)
        assertEquals(4f, h.state.crosshair.offsetY, 0.001f)
        h.engine.dispatch(HyperGamingAction.ResetCrosshair)
        assertEquals(CrosshairConfig.NEON_GREEN, h.state.crosshair.colorArgb)
        assertEquals(CrosshairStyle.DOT, h.state.crosshair.style)
        assertTrue(h.state.crosshair.enabled)

        h.engine.dispatch(HyperGamingAction.QuickLaunchCloud(CloudGamingService.MOONLIGHT))
        assertEquals(CloudGamingService.MOONLIGHT, h.state.activeCloudService)
        h.engine.dispatch(HyperGamingAction.QuickLaunchBloodXr("aura-pulse"))
        assertEquals("aura-pulse", h.state.activeBloodXrGameId)
        val beforeInvalid = h.state
        h.engine.dispatch(HyperGamingAction.QuickLaunchBloodXr("unknown"))
        assertEquals(beforeInvalid, h.state)

        h.engine.dispatch(HyperGamingAction.ToggleDiscordOverlay)
        assertTrue(h.state.companion.discordOverlayVisible)
        h.engine.dispatch(HyperGamingAction.ToggleWalkthroughGuide)
        assertTrue(h.state.companion.walkthroughVisible)
        h.engine.dispatch(HyperGamingAction.ToggleSquadMute("nova"))
        assertTrue(h.state.companion.squad.first { it.id == "nova" }.muted)
        h.engine.dispatch(HyperGamingAction.AdvanceWalkthrough)
        assertEquals(1, h.state.companion.activeStepIndex)
        h.engine.dispatch(HyperGamingAction.PreviousWalkthrough)
        assertEquals(0, h.state.companion.activeStepIndex)
        h.engine.dispatch(HyperGamingAction.AdvanceWalkthrough)
        h.engine.dispatch(HyperGamingAction.ResetWalkthrough)
        assertEquals(0, h.state.companion.activeStepIndex)
        assertEquals(0, h.state.companion.completedSteps)
    }

    @Test
    fun rejectUnsupportedRefreshRate_keepsStateAndDoesNotNotify() {
        val h = Harness()
        val before = h.state
        assertFalse(h.engine.setRefreshRate(60))
        assertFalse(h.engine.setRefreshRate(0))
        assertFalse(h.engine.setRefreshRate(-120))
        assertFalse(h.engine.setRefreshRate(240))
        assertEquals(before, h.state)
        assertTrue(h.refreshRates.isEmpty())
    }
}
