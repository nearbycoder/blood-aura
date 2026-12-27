package com.bloodaura.core.connectivity

import com.bloodaura.core.protocol.AuraMode
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiPuckClusterCoordinatorTest {

    // ── Test harness ────────────────────────────────────────────────────────

    private class MutableClock(var nowMs: Long = 1_000L) {
        fun advance(deltaMs: Long) {
            nowMs += deltaMs
        }
    }

    private fun coordinator(
        clock: MutableClock,
        clusterId: String = "demo-class",
        localDeviceId: String = "host-1",
        maxMembers: Int = MultiPuckClusterCoordinator.MAX_HEADSETS,
        heartbeatTimeoutMs: Long = 15_000L,
        commandTtlMs: Long = 30_000L,
        commandHistoryLimit: Int = 128,
    ): MultiPuckClusterCoordinator = MultiPuckClusterCoordinator(
        clusterId = clusterId,
        localDeviceId = localDeviceId,
        now = { clock.nowMs },
        maxMembers = maxMembers,
        heartbeatTimeoutMs = heartbeatTimeoutMs,
        commandTtlMs = commandTtlMs,
        commandHistoryLimit = commandHistoryLimit,
    )

    private fun MultiPuckClusterCoordinator.addHost(
        clock: MutableClock,
        id: String = "host-1",
        name: String = "Host Aura",
        lan: String = "192.168.1.10",
        battery: Int? = 80,
        charging: Boolean = false,
        temperature: Double? = 35.0,
        thermal: ClusterThermalStatus = ClusterThermalStatus.NOMINAL,
        atMs: Long = clock.nowMs,
    ): ClusterMemberSnapshot = registerHost(
        deviceId = id,
        displayName = name,
        lanAddress = lan,
        batteryPercent = battery,
        isCharging = charging,
        batteryTemperatureC = temperature,
        thermalStatus = thermal,
        atMs = atMs,
    )

    private fun MultiPuckClusterCoordinator.addFollower(
        clock: MutableClock,
        id: String,
        lan: String,
        name: String = "Aura $id",
        battery: Int? = 60,
        charging: Boolean = false,
        temperature: Double? = 36.0,
        thermal: ClusterThermalStatus = ClusterThermalStatus.NOMINAL,
        atMs: Long = clock.nowMs,
    ): ClusterMemberSnapshot = registerFollower(
        deviceId = id,
        displayName = name,
        lanAddress = lan,
        batteryPercent = battery,
        isCharging = charging,
        batteryTemperatureC = temperature,
        thermalStatus = thermal,
        atMs = atMs,
    )

    private fun assertDoubleEquals(expected: Double, actual: Double?, delta: Double = 1e-9) {
        assertNotNull("Expected $expected but was null", actual)
        assertEquals(expected, actual!!, delta)
    }

    private fun assertThrowsIllegalArgument(block: () -> Unit) {
        assertThrows(IllegalArgumentException::class.java) { block() }
    }

    private fun assertThrowsIllegalState(block: () -> Unit) {
        assertThrows(IllegalStateException::class.java) { block() }
    }

    // ── Registration & roles ────────────────────────────────────────────────

    @Test
    fun registerHostAndFollowers_buildsRolesAndCounts() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock, clusterId = "  demo-class  ", localDeviceId = " host-1 ")

        val host = coordinator.addHost(clock, name = "  Host Aura  ", lan = " 192.168.1.10 ")
        val follower1 = coordinator.addFollower(clock, id = "f1", lan = "192.168.1.11", name = "Aura F1")
        val follower2 = coordinator.addFollower(clock, id = "f2", lan = "192.168.1.12", name = "Aura F2")

        assertEquals("demo-class", coordinator.clusterId)
        assertEquals("host-1", coordinator.localDeviceId)
        assertEquals("host-1", coordinator.hostDeviceId)
        assertTrue(coordinator.isLocalDeviceHost)

        assertEquals("host-1", host.deviceId)
        assertEquals("Host Aura", host.displayName)
        assertEquals("192.168.1.10", host.lanAddress)
        assertEquals(ClusterRole.HOST, host.role)
        assertTrue(host.isOnline)
        assertEquals(1_000L, host.joinedAtMs)
        assertEquals(1_000L, host.lastHeartbeatAtMs)
        assertEquals(0L, host.heartbeatCount)
        assertNull(host.offlineSinceMs)
        assertEquals(80, host.batteryPercent)
        assertEquals(35.0, host.batteryTemperatureC!!, 0.0)
        assertEquals(ClusterThermalStatus.NOMINAL, host.thermalStatus)

        assertEquals(ClusterRole.FOLLOWER, follower1.role)
        assertEquals(ClusterRole.FOLLOWER, follower2.role)
        assertEquals(60, follower1.batteryPercent)

        val snapshot = coordinator.snapshot(1_000L)
        assertEquals("demo-class", snapshot.clusterId)
        assertEquals(1_000L, snapshot.generatedAtMs)
        assertEquals("host-1", snapshot.hostDeviceId)
        assertEquals(16, snapshot.maxMembers)
        assertEquals(3, snapshot.memberCount)
        assertEquals(3, snapshot.onlineCount)
        assertEquals(0, snapshot.offlineCount)
        assertEquals(1, snapshot.hostCount)
        assertEquals(2, snapshot.followerCount)
        assertEquals(listOf("host-1", "f1", "f2"), snapshot.members.map { it.deviceId })
        assertTrue(snapshot.hasHost)
        assertTrue(snapshot.isFleetFullyOnline)
        assertNotNull(snapshot.member("f1"))
        assertNull(snapshot.member("ghost"))
    }

    @Test
    fun registerHostAndFollowers_trimIdentifiersAndAddresses() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        val host = coordinator.addHost(clock, id = "  host-1  ", name = "  Host  ", lan = " 10.0.0.5 ")

        assertEquals("host-1", host.deviceId)
        assertEquals("Host", host.displayName)
        assertEquals("10.0.0.5", host.lanAddress)
        assertEquals("host-1", coordinator.hostDeviceId)
    }

    @Test
    fun registerSecondHost_isRejected() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        coordinator.addHost(clock)

        assertThrowsIllegalState {
            coordinator.registerHost(
                deviceId = "host-2",
                displayName = "Second Host",
                lanAddress = "192.168.1.11",
                atMs = clock.nowMs,
            )
        }
        assertThrowsIllegalState {
            coordinator.registerMember(
                deviceId = "host-3",
                displayName = "Third Host",
                lanAddress = "192.168.1.12",
                role = ClusterRole.HOST,
                atMs = clock.nowMs,
            )
        }
        assertEquals("host-1", coordinator.hostDeviceId)
        assertEquals(1, coordinator.memberCount())
        assertEquals(1, coordinator.snapshot(clock.nowMs).hostCount)
    }

    @Test
    fun duplicateDeviceIdAndLanAddressAreRejected() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        coordinator.addHost(clock, lan = "192.168.1.10")

        assertThrowsIllegalArgument {
            coordinator.registerFollower("host-1", "Impostor", "192.168.1.11", atMs = clock.nowMs)
        }
        assertThrowsIllegalArgument {
            coordinator.registerFollower("f1", "Duplicate Address", "192.168.1.10", atMs = clock.nowMs)
        }
        // Address comparison happens after trimming.
        assertThrowsIllegalArgument {
            coordinator.registerFollower("f2", "Padded Address", " 192.168.1.10 ", atMs = clock.nowMs)
        }
        assertEquals(1, coordinator.memberCount())
        assertNull(coordinator.member("f1"))
    }

    @Test
    fun capacityIsEnforcedAtSixteenHeadsets() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        assertEquals(16, MultiPuckClusterCoordinator.MAX_HEADSETS)
        assertEquals(16, MultiPuckClusterCoordinator.MAX_MEMBERS)

        coordinator.addHost(clock)
        for (i in 1..15) {
            coordinator.addFollower(clock, id = "f$i", lan = "192.168.1.${10 + i}")
        }
        assertEquals(16, coordinator.snapshot(clock.nowMs).memberCount)

        assertThrowsIllegalState {
            coordinator.registerFollower(
                deviceId = "f16",
                displayName = "One Too Many",
                lanAddress = "192.168.1.26",
                atMs = clock.nowMs,
            )
        }
        assertEquals(16, coordinator.memberCount())
        assertEquals(15, coordinator.snapshot(clock.nowMs).followerCount)
        assertNull(coordinator.member("f16"))
    }

    @Test
    fun customMaxMembersIsEnforced() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock, maxMembers = 3)
        coordinator.addHost(clock)
        coordinator.addFollower(clock, id = "f1", lan = "192.168.1.11")
        coordinator.addFollower(clock, id = "f2", lan = "192.168.1.12")
        assertEquals(3, coordinator.snapshot(clock.nowMs).maxMembers)

        assertThrowsIllegalState {
            coordinator.registerFollower("f3", "Overflow", "192.168.1.13", atMs = clock.nowMs)
        }
        assertEquals(3, coordinator.memberCount())
    }

    @Test
    fun registrationValidatesIdentityAndTelemetry() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)

        assertThrowsIllegalArgument {
            coordinator.registerFollower("   ", "Name", "192.168.1.11", atMs = clock.nowMs)
        }
        assertThrowsIllegalArgument {
            coordinator.registerFollower("f1", "   ", "192.168.1.11", atMs = clock.nowMs)
        }
        assertThrowsIllegalArgument {
            coordinator.registerFollower("f".repeat(65), "Name", "192.168.1.11", atMs = clock.nowMs)
        }
        assertThrowsIllegalArgument {
            coordinator.registerFollower("f1", "n".repeat(81), "192.168.1.11", atMs = clock.nowMs)
        }
        assertThrowsIllegalArgument {
            coordinator.registerFollower("f1", "Bad\nName", "192.168.1.11", atMs = clock.nowMs)
        }
        assertThrowsIllegalArgument {
            coordinator.registerFollower("f1", "Name", "not-an-ip", atMs = clock.nowMs)
        }
        assertThrowsIllegalArgument {
            coordinator.registerFollower("f1", "Name", "192.168.1.11", batteryPercent = -1, atMs = clock.nowMs)
        }
        assertThrowsIllegalArgument {
            coordinator.registerFollower("f1", "Name", "192.168.1.11", batteryPercent = 101, atMs = clock.nowMs)
        }
        assertThrowsIllegalArgument {
            coordinator.registerFollower(
                "f1",
                "Name",
                "192.168.1.11",
                batteryTemperatureC = -41.0,
                atMs = clock.nowMs,
            )
        }
        assertThrowsIllegalArgument {
            coordinator.registerFollower(
                "f1",
                "Name",
                "192.168.1.11",
                batteryTemperatureC = 125.5,
                atMs = clock.nowMs,
            )
        }
        assertThrowsIllegalArgument {
            coordinator.registerFollower(
                "f1",
                "Name",
                "192.168.1.11",
                batteryTemperatureC = Double.NaN,
                atMs = clock.nowMs,
            )
        }
        assertThrowsIllegalArgument {
            coordinator.registerFollower(
                "f1",
                "Name",
                "192.168.1.11",
                batteryTemperatureC = Double.POSITIVE_INFINITY,
                atMs = clock.nowMs,
            )
        }
        assertThrowsIllegalArgument {
            coordinator.registerFollower("f1", "Name", "192.168.1.11", atMs = -1L)
        }
        assertEquals(0, coordinator.memberCount())

        // Boundary telemetry values are accepted.
        val boundary = coordinator.registerFollower(
            deviceId = "f-boundary",
            displayName = "Boundary",
            lanAddress = "192.168.1.11",
            batteryPercent = 0,
            batteryTemperatureC = -40.0,
            thermalStatus = ClusterThermalStatus.EMERGENCY,
            atMs = 0L,
        )
        assertEquals(0, boundary.batteryPercent)
        assertEquals(-40.0, boundary.batteryTemperatureC!!, 0.0)
        assertEquals(ClusterThermalStatus.EMERGENCY, boundary.thermalStatus)
        val high = coordinator.registerFollower(
            deviceId = "f-high",
            displayName = "High",
            lanAddress = "192.168.1.12",
            batteryPercent = 100,
            batteryTemperatureC = 125.0,
            thermalStatus = ClusterThermalStatus.SHUTDOWN,
            atMs = 0L,
        )
        assertEquals(100, high.batteryPercent)
        assertEquals(125.0, high.batteryTemperatureC!!, 0.0)
    }

    @Test
    fun constructorValidatesConfiguration() {
        assertThrowsIllegalArgument { MultiPuckClusterCoordinator("   ", "host-1", now = { 1_000L }) }
        assertThrowsIllegalArgument { MultiPuckClusterCoordinator("demo", "   ", now = { 1_000L }) }
        assertThrowsIllegalArgument {
            MultiPuckClusterCoordinator("c".repeat(65), "host-1", now = { 1_000L })
        }
        assertThrowsIllegalArgument {
            MultiPuckClusterCoordinator("demo", "h".repeat(65), now = { 1_000L })
        }
        assertThrowsIllegalArgument {
            MultiPuckClusterCoordinator("demo", "host-1", now = { 1_000L }, maxMembers = 0)
        }
        assertThrowsIllegalArgument {
            MultiPuckClusterCoordinator("demo", "host-1", now = { 1_000L }, maxMembers = 17)
        }
        assertThrowsIllegalArgument {
            MultiPuckClusterCoordinator("demo", "host-1", now = { 1_000L }, heartbeatTimeoutMs = 0L)
        }
        assertThrowsIllegalArgument {
            MultiPuckClusterCoordinator("demo", "host-1", now = { 1_000L }, heartbeatTimeoutMs = -1L)
        }
        assertThrowsIllegalArgument {
            MultiPuckClusterCoordinator("demo", "host-1", now = { 1_000L }, commandTtlMs = 0L)
        }
        assertThrowsIllegalArgument {
            MultiPuckClusterCoordinator("demo", "host-1", now = { 1_000L }, commandHistoryLimit = 0)
        }

        val valid = MultiPuckClusterCoordinator("demo", "host-1", now = { 1_000L })
        assertEquals(16, valid.maxMembers)
        assertEquals(15_000L, valid.heartbeatTimeoutMs)
        assertEquals(30_000L, valid.commandTtlMs)
        assertEquals(128, valid.commandHistoryLimit)
        assertFalse(valid.isLocalDeviceHost)
        assertEquals(0, valid.snapshot(1_000L).memberCount)
        assertTrue(valid.snapshot(1_000L).members.isEmpty())

        // Secondary fixed-clock constructor.
        val fixed = MultiPuckClusterCoordinator("demo", "host-1", nowMs = 42_000L)
        val host = fixed.registerHost("host-1", "Host", "192.168.1.10")
        assertEquals(42_000L, host.joinedAtMs)
        assertEquals(1, fixed.snapshot(42_000L).onlineCount)
        val offline = fixed.snapshot(42_000L + 15_001L)
        assertEquals(1, offline.offlineCount)
        assertFalse(fixed.member("host-1", 42_000L + 15_001L)!!.isOnline)
    }

    // ── RFC-1918 LAN enforcement ────────────────────────────────────────────

    @Test
    fun lanGuardAcceptsAllRfc1918RangesAndLoopback() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        val accepted = listOf(
            "10.0.0.1",
            "10.255.255.254",
            "172.16.0.1",
            "172.31.255.254",
            "192.168.0.1",
            "192.168.255.254",
            "127.0.0.1",
        )
        accepted.forEachIndexed { index, address ->
            assertTrue("$address should be LAN", LanPeerGuard.isLanAddress(address))
            coordinator.registerFollower(
                deviceId = "h$index",
                displayName = "Headset $index",
                lanAddress = address,
                atMs = clock.nowMs,
            )
        }
        val snapshot = coordinator.snapshot(clock.nowMs)
        assertEquals(accepted.size, snapshot.memberCount)
        assertEquals(accepted, snapshot.members.map { it.lanAddress })
    }

    @Test
    fun lanGuardRejectsNonPrivateAndMalformedAddresses() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        val rejected = listOf(
            "8.8.8.8",
            "1.1.1.1",
            "11.0.0.1",
            "100.64.0.1", // CGNAT, not RFC-1918
            "169.254.1.1", // link-local, not RFC-1918
            "172.15.255.255",
            "172.32.0.1",
            "192.167.255.255",
            "192.169.0.1",
            "127.0.0.2", // only 127.0.0.1 is allowed loopback
            "0.0.0.0",
            "255.255.255.255",
            "224.0.0.1",
            "::1",
            "fe80::1",
            "fdb4:5a2e::1",
            "192.168.1",
            "192.168.1.1.1",
            "192.168.1.256",
            "192.168.01.1",
            "-1.0.0.1",
            "",
            "   ",
            "192.168.1.1:8080",
            "192.168..1",
            "192.168.1.a",
            "192.168.1.1/24",
            "http://192.168.1.1",
        )
        rejected.forEachIndexed { index, address ->
            assertFalse("$address should not be parsed as LAN", LanPeerGuard.isLanAddress(address))
            assertThrowsIllegalArgument {
                coordinator.registerFollower(
                    deviceId = "bad$index",
                    displayName = "Bad $index",
                    lanAddress = address,
                    atMs = clock.nowMs,
                )
            }
        }
        assertEquals(0, coordinator.memberCount())
        assertTrue(coordinator.snapshot(clock.nowMs).members.isEmpty())
    }

    @Test
    fun registrationRollsBackCompletelyWhenLanCheckFails() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        coordinator.addHost(clock)

        assertThrowsIllegalArgument {
            coordinator.registerFollower("f-public", "Public", "203.0.113.9", atMs = clock.nowMs)
        }
        // The rejected public address must not block a later valid registration
        // of the same ID, and no partial member state may leak.
        val follower = coordinator.addFollower(clock, id = "f-public", lan = "192.168.1.11")
        assertEquals("192.168.1.11", follower.lanAddress)
        assertEquals(2, coordinator.memberCount())
    }

    // ── Heartbeat liveness ──────────────────────────────────────────────────

    @Test
    fun heartbeatTimeout_marksMembersOfflineAutomatically() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock, heartbeatTimeoutMs = 15_000L)
        coordinator.addHost(clock)
        coordinator.addFollower(clock, id = "f1", lan = "192.168.1.11")

        // Lease is valid through the exact timeout boundary.
        val atBoundary = coordinator.snapshot(16_000L)
        assertEquals(2, atBoundary.onlineCount)
        assertEquals(0, atBoundary.offlineCount)

        clock.nowMs = 16_001L
        val expired = coordinator.snapshot()
        assertEquals(0, expired.onlineCount)
        assertEquals(2, expired.offlineCount)
        expired.members.forEach { member ->
            assertFalse(member.isOnline)
            assertEquals(16_000L, member.offlineSinceMs)
            assertEquals(1_000L, member.lastHeartbeatAtMs)
            assertEquals(0L, member.heartbeatCount)
        }
    }

    @Test
    fun refreshLivenessReturnsNewlyOfflineOnlyOnceAndUpdatesStateFlow() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock, heartbeatTimeoutMs = 15_000L)
        coordinator.addHost(clock)
        coordinator.addFollower(clock, id = "f1", lan = "192.168.1.11")
        coordinator.addFollower(clock, id = "f2", lan = "192.168.1.12")

        clock.nowMs = 5_000L
        coordinator.heartbeat("f1", batteryPercent = 70, atMs = clock.nowMs)

        clock.nowMs = 21_000L
        val newlyOffline = coordinator.refreshLiveness()
        assertEquals(listOf("host-1", "f1", "f2"), newlyOffline)
        assertEquals(21_000L, coordinator.fleetSnapshot.value.generatedAtMs)
        assertEquals(3, coordinator.fleetSnapshot.value.offlineCount)

        // f1's lease expired at 20_000, the others at 16_000.
        assertEquals(16_000L, coordinator.member("host-1")!!.offlineSinceMs)
        assertEquals(20_000L, coordinator.member("f1")!!.offlineSinceMs)
        assertEquals(16_000L, coordinator.member("f2")!!.offlineSinceMs)

        assertTrue(coordinator.refreshLiveness(21_500L).isEmpty())
        assertEquals(3, coordinator.snapshot(21_500L).offlineCount)
    }

    @Test
    fun heartbeatRevivesOfflineMemberAndRefreshesTelemetry() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        coordinator.addHost(clock)
        coordinator.addFollower(clock, id = "f1", lan = "192.168.1.11")

        clock.nowMs = 20_000L
        assertEquals(2, coordinator.snapshot().offlineCount)
        assertFalse(coordinator.member("f1")!!.isOnline)

        val revived = coordinator.heartbeat(
            deviceId = "f1",
            batteryPercent = 64,
            isCharging = true,
            batteryTemperatureC = 39.5,
            thermalStatus = ClusterThermalStatus.MODERATE,
            activeMode = AuraMode.FOCUS_POD,
            dimmingLevel = 3,
            dimmingAuto = true,
            kioskLocked = true,
            activeWorldId = "  world-neon  ",
            atMs = 20_000L,
        )
        assertTrue(revived.isOnline)
        assertNull(revived.offlineSinceMs)
        assertEquals(20_000L, revived.lastHeartbeatAtMs)
        assertEquals(1L, revived.heartbeatCount)
        assertEquals(64, revived.batteryPercent)
        assertTrue(revived.isCharging)
        assertEquals(39.5, revived.batteryTemperatureC!!, 0.0)
        assertEquals(ClusterThermalStatus.MODERATE, revived.thermalStatus)
        assertEquals(AuraMode.FOCUS_POD, revived.activeMode)
        assertEquals(3, revived.dimmingLevel)
        assertTrue(revived.dimmingAuto)
        assertTrue(revived.kioskLocked)
        assertEquals("world-neon", revived.activeWorldId)

        val snapshot = coordinator.snapshot()
        assertEquals(1, snapshot.onlineCount)
        assertEquals(1, snapshot.offlineCount)
        assertEquals(1, snapshot.kioskLockedCount)
        assertEquals(64, snapshot.minBatteryPercent)
        assertEquals(64, snapshot.maxBatteryPercent)
        assertEquals(39.5, snapshot.maxBatteryTemperatureC!!, 0.0)
        assertEquals(ClusterThermalStatus.MODERATE, snapshot.highestThermalStatus)
    }

    @Test
    fun heartbeatPreservesUnspecifiedTelemetryAndUpdatesOnLaterHeartbeats() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        coordinator.addHost(clock)
        coordinator.addFollower(
            clock,
            id = "f1",
            lan = "192.168.1.11",
            battery = 55,
            charging = true,
            temperature = 33.0,
            thermal = ClusterThermalStatus.LIGHT,
        )

        clock.nowMs = 2_000L
        val silent = coordinator.heartbeat("f1", atMs = clock.nowMs)
        assertEquals(55, silent.batteryPercent)
        assertTrue(silent.isCharging)
        assertEquals(33.0, silent.batteryTemperatureC!!, 0.0)
        assertEquals(ClusterThermalStatus.LIGHT, silent.thermalStatus)
        assertEquals(1L, silent.heartbeatCount)
        assertNull(silent.activeMode)
        assertNull(silent.dimmingLevel)
        assertNull(silent.activeWorldId)

        clock.nowMs = 3_000L
        val batteryOnly = coordinator.heartbeat("f1", batteryPercent = 54, atMs = clock.nowMs)
        assertEquals(54, batteryOnly.batteryPercent)
        assertTrue(batteryOnly.isCharging)
        assertEquals(33.0, batteryOnly.batteryTemperatureC!!, 0.0)
        assertEquals(2L, batteryOnly.heartbeatCount)

        clock.nowMs = 4_000L
        val dimmingOnly = coordinator.heartbeat(
            "f1",
            dimmingLevel = 4,
            activeMode = AuraMode.IMAX_CINEMA,
            atMs = clock.nowMs,
        )
        assertEquals(4, dimmingOnly.dimmingLevel)
        assertFalse(dimmingOnly.dimmingAuto)
        assertEquals(AuraMode.IMAX_CINEMA, dimmingOnly.activeMode)
        assertEquals(54, dimmingOnly.batteryPercent)

        clock.nowMs = 5_000L
        val autoOnly = coordinator.heartbeat(
            "f1",
            dimmingAuto = true,
            activeWorldId = "world-a",
            atMs = clock.nowMs,
        )
        assertEquals(4, autoOnly.dimmingLevel)
        assertTrue(autoOnly.dimmingAuto)
        assertEquals(4L, autoOnly.heartbeatCount)

        // A later heartbeat with no world keeps the previous world, but an
        // explicit dimming level resets auto unless auto is also supplied.
        clock.nowMs = 6_000L
        val reset = coordinator.heartbeat("f1", dimmingLevel = 2, atMs = clock.nowMs)
        assertEquals("world-a", reset.activeWorldId)
        assertEquals(2, reset.dimmingLevel)
        assertFalse(reset.dimmingAuto)
        assertEquals(5L, reset.heartbeatCount)
    }

    @Test
    fun heartbeatRejectsStaleUnknownAndOutOfRangeValues() {
        val clock = MutableClock(5_000L)
        val coordinator = coordinator(clock, heartbeatTimeoutMs = 15_000L)
        coordinator.addHost(clock)
        coordinator.addFollower(clock, id = "f1", lan = "192.168.1.11", battery = 70)

        assertThrowsIllegalArgument { coordinator.heartbeat("ghost", atMs = clock.nowMs) }
        // Stale replay relative to the registration heartbeat.
        assertThrowsIllegalArgument { coordinator.heartbeat("f1", batteryPercent = 10, atMs = 4_999L) }
        assertThrowsIllegalArgument { coordinator.heartbeat("f1", batteryPercent = -1, atMs = clock.nowMs) }
        assertThrowsIllegalArgument { coordinator.heartbeat("f1", batteryPercent = 101, atMs = clock.nowMs) }
        assertThrowsIllegalArgument {
            coordinator.heartbeat("f1", batteryTemperatureC = -40.5, atMs = clock.nowMs)
        }
        assertThrowsIllegalArgument {
            coordinator.heartbeat("f1", batteryTemperatureC = 125.1, atMs = clock.nowMs)
        }
        assertThrowsIllegalArgument {
            coordinator.heartbeat("f1", batteryTemperatureC = Double.NaN, atMs = clock.nowMs)
        }
        assertThrowsIllegalArgument { coordinator.heartbeat("f1", dimmingLevel = -1, atMs = clock.nowMs) }
        assertThrowsIllegalArgument { coordinator.heartbeat("f1", dimmingLevel = 6, atMs = clock.nowMs) }
        assertThrowsIllegalArgument {
            coordinator.heartbeat("f1", activeWorldId = "   ", atMs = clock.nowMs)
        }
        assertThrowsIllegalArgument {
            coordinator.heartbeat("f1", activeWorldId = "w".repeat(129), atMs = clock.nowMs)
        }
        assertThrowsIllegalArgument { coordinator.heartbeat("f1", atMs = -1L) }

        val unchanged = coordinator.member("f1", 5_000L)!!
        assertEquals(70, unchanged.batteryPercent)
        assertEquals(0L, unchanged.heartbeatCount)
        assertEquals(5_000L, unchanged.lastHeartbeatAtMs)
        assertFalse(unchanged.isCharging)

        // Same timestamp as the last heartbeat is allowed (non-decreasing).
        val accepted = coordinator.heartbeat("f1", atMs = 5_000L)
        assertEquals(1L, accepted.heartbeatCount)
        assertEquals(5_000L, accepted.lastHeartbeatAtMs)
    }

    @Test
    fun heartbeatExtendsLeaseAfterSilentPeriod() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock, heartbeatTimeoutMs = 15_000L)
        coordinator.addHost(clock)

        // 9 seconds of silence, then a heartbeat at t=10_000 resets the lease.
        clock.nowMs = 10_000L
        coordinator.heartbeat("host-1", atMs = clock.nowMs)
        assertEquals(1, coordinator.snapshot(25_000L - 1).onlineCount)
        assertEquals(1, coordinator.snapshot(25_000L).onlineCount)
        clock.nowMs = 25_001L
        val offline = coordinator.snapshot()
        assertEquals(1, offline.offlineCount)
        assertEquals(25_000L, offline.members.single().offlineSinceMs)
        assertEquals(10_000L, offline.members.single().lastHeartbeatAtMs)
    }

    // ── Broadcast command delivery ──────────────────────────────────────────

    @Test
    fun broadcastSyncWorld_deliversToOnlineFollowersAndSkipsOffline() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        coordinator.addHost(clock)
        coordinator.addFollower(clock, id = "f1", lan = "192.168.1.11")
        coordinator.addFollower(clock, id = "f2", lan = "192.168.1.12")
        coordinator.addFollower(clock, id = "f3", lan = "192.168.1.13")

        clock.nowMs = 17_000L
        coordinator.heartbeat("host-1", atMs = clock.nowMs)
        coordinator.heartbeat("f1", atMs = clock.nowMs)
        coordinator.heartbeat("f2", atMs = clock.nowMs)
        // f3 has been silent for 16s and is now offline.

        val receipt = coordinator.broadcastSyncWorld(
            worldId = "  world-neon  ",
            worldUrl = " https://worlds.bloodaura.dev/neon ",
            atMs = 17_000L,
        )

        assertEquals(ClusterBroadcastType.SYNC_WORLD, receipt.command.type)
        assertEquals("demo-class-1", receipt.command.commandId)
        assertEquals(1L, receipt.command.sequence)
        assertEquals("host-1", receipt.command.issuedByDeviceId)
        assertEquals(17_000L, receipt.command.issuedAtMs)
        assertEquals(47_000L, receipt.command.expiresAtMs)
        assertEquals("world-neon", receipt.command.worldId)
        assertEquals("https://worlds.bloodaura.dev/neon", receipt.command.worldUrl)
        assertTrue(receipt.command.isValid())
        assertTrue(receipt.wasDeliveredToAnyTarget)
        assertEquals(listOf("f1", "f2"), receipt.deliveredDeviceIds)
        assertEquals(listOf("f3"), receipt.skippedOfflineDeviceIds)
        assertEquals(2, receipt.deliveredCount)
        assertEquals(1, receipt.skippedOfflineCount)
        assertEquals(3, receipt.totalFollowerCount)

        assertEquals(1, coordinator.member("f1", 17_000L)!!.pendingCommandCount)
        assertEquals(1, coordinator.member("f2", 17_000L)!!.pendingCommandCount)
        assertEquals(0, coordinator.member("f3", 17_000L)!!.pendingCommandCount)
        assertFalse(coordinator.member("f3", 17_000L)!!.isOnline)

        val snapshot = coordinator.snapshot(17_000L)
        assertEquals(2, snapshot.totalPendingCommandCount)
        assertEquals(1L, snapshot.lastCommandSequence)
        assertEquals(listOf(receipt.command), coordinator.commandHistory())
        assertEquals(receipt.command, coordinator.latestCommand())
        assertEquals(receipt.command, coordinator.command("demo-class-1"))
        assertEquals(listOf(receipt.command), coordinator.pendingCommands("f1", 17_000L))
        assertTrue(coordinator.pendingCommands("f3", 17_000L).isEmpty())
    }

    @Test
    fun onlyHostCanBroadcast() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        coordinator.addHost(clock)
        coordinator.addFollower(clock, id = "f1", lan = "192.168.1.11")

        assertThrowsIllegalState {
            coordinator.broadcastSyncWorld("world-neon", issuedByDeviceId = "f1", atMs = clock.nowMs)
        }
        assertThrowsIllegalState {
            coordinator.broadcastSyncMode(AuraMode.FOCUS_POD, issuedByDeviceId = "f1", atMs = clock.nowMs)
        }
        assertThrowsIllegalArgument {
            coordinator.broadcastSyncWorld("world-neon", issuedByDeviceId = "ghost", atMs = clock.nowMs)
        }
        assertTrue(coordinator.commandHistory().isEmpty())
        assertEquals(0L, coordinator.snapshot(clock.nowMs).lastCommandSequence)
        assertEquals(0, coordinator.snapshot(clock.nowMs).totalPendingCommandCount)

        // No host registered at all.
        val hostless = coordinator(clock, clusterId = "hostless", localDeviceId = "f9")
        hostless.addFollower(clock, id = "f9", lan = "192.168.1.19")
        assertThrowsIllegalState { hostless.broadcastSyncDimming(2, atMs = clock.nowMs) }
        assertThrowsIllegalArgument {
            hostless.broadcastSyncDimming(2, issuedByDeviceId = "missing", atMs = clock.nowMs)
        }

        // Host offline due to silent heartbeat.
        clock.nowMs = 17_000L
        assertThrowsIllegalState { coordinator.broadcastSyncWorld("world-neon") }
        assertTrue(coordinator.commandHistory().isEmpty())
        assertFalse(coordinator.member("host-1", 17_000L)!!.isOnline)

        coordinator.heartbeat("host-1", atMs = 17_000L)
        coordinator.heartbeat("f1", atMs = 17_000L)
        val receipt = coordinator.broadcastSyncWorld("world-neon", atMs = 17_000L)
        assertEquals(listOf("f1"), receipt.deliveredDeviceIds)
        assertEquals(1L, receipt.command.sequence)
    }

    @Test
    fun broadcastRejectsInvalidPayloadsWithoutConsumingSequence() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        coordinator.addHost(clock)
        coordinator.addFollower(clock, id = "f1", lan = "192.168.1.11")

        fun attempt(block: () -> Unit) {
            assertThrowsIllegalArgument(block)
            assertEquals(0L, coordinator.snapshot(clock.nowMs).lastCommandSequence)
            assertTrue(coordinator.commandHistory().isEmpty())
            assertEquals(0, coordinator.snapshot(clock.nowMs).totalPendingCommandCount)
        }

        attempt { coordinator.broadcastSyncWorld("", atMs = clock.nowMs) }
        attempt { coordinator.broadcastSyncWorld("   ", atMs = clock.nowMs) }
        attempt { coordinator.broadcastSyncWorld("w".repeat(129), atMs = clock.nowMs) }
        attempt { coordinator.broadcastSyncWorld("world", worldUrl = "   ", atMs = clock.nowMs) }
        attempt { coordinator.broadcastSyncWorld("world", worldUrl = "https://x y", atMs = clock.nowMs) }
        attempt { coordinator.broadcastSyncWorld("bad\nworld", atMs = clock.nowMs) }
        attempt {
            coordinator.broadcast(
                type = ClusterBroadcastType.SYNC_WORLD,
                worldId = "world",
                mode = AuraMode.FOCUS_POD,
                atMs = clock.nowMs,
            )
        }
        attempt {
            coordinator.broadcast(
                type = ClusterBroadcastType.SYNC_WORLD,
                worldId = "world",
                dimmingLevel = 2,
                atMs = clock.nowMs,
            )
        }
        attempt {
            coordinator.broadcast(
                type = ClusterBroadcastType.SYNC_WORLD,
                worldId = "world",
                kioskLocked = true,
                atMs = clock.nowMs,
            )
        }
        attempt {
            coordinator.broadcast(type = ClusterBroadcastType.SYNC_MODE, mode = null, atMs = clock.nowMs)
        }
        attempt {
            coordinator.broadcast(
                type = ClusterBroadcastType.SYNC_MODE,
                mode = AuraMode.FOCUS_POD,
                worldId = "world",
                atMs = clock.nowMs,
            )
        }
        attempt {
            coordinator.broadcast(
                type = ClusterBroadcastType.SYNC_MODE,
                mode = AuraMode.FOCUS_POD,
                dimmingLevel = 2,
                atMs = clock.nowMs,
            )
        }
        attempt {
            coordinator.broadcast(
                type = ClusterBroadcastType.SYNC_DIMMING,
                dimmingLevel = null,
                atMs = clock.nowMs,
            )
        }
        attempt { coordinator.broadcastSyncDimming(-1, atMs = clock.nowMs) }
        attempt { coordinator.broadcastSyncDimming(6, atMs = clock.nowMs) }
        attempt {
            coordinator.broadcast(
                type = ClusterBroadcastType.SYNC_DIMMING,
                dimmingLevel = 2,
                mode = AuraMode.FOCUS_POD,
                atMs = clock.nowMs,
            )
        }
        attempt {
            coordinator.broadcast(
                type = ClusterBroadcastType.KIOSK_LOCK,
                kioskLocked = null,
                atMs = clock.nowMs,
            )
        }
        attempt {
            coordinator.broadcast(
                type = ClusterBroadcastType.KIOSK_LOCK,
                kioskLocked = true,
                dimmingAuto = true,
                atMs = clock.nowMs,
            )
        }
        attempt {
            coordinator.broadcast(
                type = ClusterBroadcastType.KIOSK_LOCK,
                kioskLocked = true,
                mode = AuraMode.FOCUS_POD,
                atMs = clock.nowMs,
            )
        }

        // First valid command still receives sequence 1.
        val receipt = coordinator.broadcastSyncDimming(2, atMs = clock.nowMs)
        assertEquals(1L, receipt.command.sequence)
        assertEquals("demo-class-1", receipt.command.commandId)
        assertEquals(1, coordinator.snapshot(clock.nowMs).totalPendingCommandCount)
    }

    @Test
    fun synchronizedCommandsApplyOnAcknowledge() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        coordinator.addHost(clock)
        coordinator.addFollower(clock, id = "f1", lan = "192.168.1.11")
        coordinator.addFollower(clock, id = "f2", lan = "192.168.1.12")

        val worldReceipt = coordinator.broadcastSyncWorld(
            "world-neon",
            "https://worlds.bloodaura.dev/neon",
            atMs = 2_000L,
        )
        val modeReceipt = coordinator.broadcastSyncMode(AuraMode.IMAX_CINEMA, atMs = 2_100L)
        val dimmingReceipt = coordinator.broadcastSyncDimming(level = 5, auto = true, atMs = 2_200L)
        val kioskReceipt = coordinator.broadcastKioskLock(locked = true, atMs = 2_300L)

        assertEquals(listOf(1L, 2L, 3L, 4L), coordinator.commandHistory().map { it.sequence })
        assertEquals(listOf("f1", "f2"), worldReceipt.deliveredDeviceIds)
        assertEquals(listOf("f1", "f2"), modeReceipt.deliveredDeviceIds)
        assertEquals(listOf("f1", "f2"), dimmingReceipt.deliveredDeviceIds)
        assertEquals(listOf("f1", "f2"), kioskReceipt.deliveredDeviceIds)
        assertEquals(8, coordinator.snapshot(2_300L).totalPendingCommandCount)
        assertEquals(4L, coordinator.snapshot(2_300L).lastCommandSequence)
        assertEquals(4, coordinator.member("f1", 2_300L)!!.pendingCommandCount)

        clock.nowMs = 2_300L
        var f1 = coordinator.acknowledgeCommand("f1", worldReceipt.command.commandId)
        assertEquals("world-neon", f1.activeWorldId)
        assertNull(f1.activeMode)
        assertEquals(1L, f1.lastAppliedCommandSequence)
        assertEquals(3, f1.pendingCommandCount)

        f1 = coordinator.acknowledgeCommand("f1", modeReceipt.command.commandId)
        assertEquals(AuraMode.IMAX_CINEMA, f1.activeMode)
        assertEquals("world-neon", f1.activeWorldId)
        assertEquals(2L, f1.lastAppliedCommandSequence)
        assertEquals(2, f1.pendingCommandCount)

        f1 = coordinator.acknowledgeCommand("f1", dimmingReceipt.command.commandId)
        assertEquals(5, f1.dimmingLevel)
        assertTrue(f1.dimmingAuto)
        assertEquals(3L, f1.lastAppliedCommandSequence)
        assertEquals(1, f1.pendingCommandCount)

        f1 = coordinator.acknowledgeCommand("f1", kioskReceipt.command.commandId)
        assertTrue(f1.kioskLocked)
        assertEquals(4L, f1.lastAppliedCommandSequence)
        assertEquals(0, f1.pendingCommandCount)

        // Idempotent duplicate acknowledgement changes nothing.
        val duplicate = coordinator.acknowledgeCommand("f1", worldReceipt.command.commandId, atMs = 2_400L)
        assertEquals(f1, duplicate)
        assertEquals(0, duplicate.pendingCommandCount)
        assertEquals("world-neon", duplicate.activeWorldId)
        assertEquals(AuraMode.IMAX_CINEMA, duplicate.activeMode)
        assertEquals(5, duplicate.dimmingLevel)
        assertTrue(duplicate.kioskLocked)

        // f2 is still untouched and has all four commands pending.
        var f2 = coordinator.member("f2", 2_400L)!!
        assertEquals(4, f2.pendingCommandCount)
        assertEquals(0L, f2.lastAppliedCommandSequence)
        assertNull(f2.activeWorldId)
        assertEquals(4, coordinator.snapshot(2_400L).totalPendingCommandCount)
        assertEquals(1, coordinator.snapshot(2_400L).kioskLockedCount)

        f2 = coordinator.acknowledgeCommand("f2", worldReceipt.command.commandId, atMs = 2_400L)
        f2 = coordinator.acknowledgeCommand("f2", modeReceipt.command.commandId, atMs = 2_400L)
        f2 = coordinator.acknowledgeCommand("f2", dimmingReceipt.command.commandId, atMs = 2_400L)
        f2 = coordinator.acknowledgeCommand("f2", kioskReceipt.command.commandId, atMs = 2_400L)
        assertTrue(f2.kioskLocked)
        assertEquals(AuraMode.IMAX_CINEMA, f2.activeMode)
        assertEquals("world-neon", f2.activeWorldId)
        assertEquals(5, f2.dimmingLevel)
        assertTrue(f2.dimmingAuto)
        assertEquals(4L, f2.lastAppliedCommandSequence)
        assertEquals(0, f2.pendingCommandCount)
        assertEquals(0, coordinator.snapshot(2_400L).totalPendingCommandCount)
    }

    @Test
    fun kioskUnlockAndManualDimmingOverrideAuto() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        coordinator.addHost(clock)
        coordinator.addFollower(clock, id = "f1", lan = "192.168.1.11")

        val lock = coordinator.broadcastKioskLock(true, atMs = 1_000L)
        coordinator.acknowledgeCommand("f1", lock.command.commandId, atMs = 1_000L)
        assertTrue(coordinator.member("f1", 1_000L)!!.kioskLocked)
        assertEquals(1, coordinator.snapshot(1_000L).kioskLockedCount)

        val unlock = coordinator.broadcastKioskLock(false, atMs = 1_100L)
        coordinator.acknowledgeCommand("f1", unlock.command.commandId, atMs = 1_100L)
        assertFalse(coordinator.member("f1", 1_100L)!!.kioskLocked)
        assertEquals(0, coordinator.snapshot(1_100L).kioskLockedCount)

        val auto = coordinator.broadcastSyncDimming(4, auto = true, atMs = 1_200L)
        coordinator.acknowledgeCommand("f1", auto.command.commandId, atMs = 1_200L)
        val afterAuto = coordinator.member("f1", 1_200L)!!
        assertEquals(4, afterAuto.dimmingLevel)
        assertTrue(afterAuto.dimmingAuto)

        val manual = coordinator.broadcastSyncDimming(1, auto = false, atMs = 1_300L)
        val afterManual = coordinator.acknowledgeCommand("f1", manual.command.commandId, atMs = 1_300L)
        assertEquals(1, afterManual.dimmingLevel)
        assertFalse(afterManual.dimmingAuto)
        assertEquals(4L, afterManual.lastAppliedCommandSequence)
    }

    @Test
    fun broadcastWithEmptyFleetOrNoOnlineFollowersStillRecordsCommand() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        coordinator.addHost(clock)

        val receipt = coordinator.broadcastSyncDimming(3, atMs = clock.nowMs)
        assertTrue(receipt.deliveredDeviceIds.isEmpty())
        assertTrue(receipt.skippedOfflineDeviceIds.isEmpty())
        assertEquals(0, receipt.totalFollowerCount)
        assertFalse(receipt.wasDeliveredToAnyTarget)
        assertEquals(1L, receipt.command.sequence)
        assertEquals(1, coordinator.commandHistory().size)
        assertEquals(0, coordinator.snapshot(clock.nowMs).totalPendingCommandCount)

        // Add a follower that is silently offline at broadcast time.
        coordinator.addFollower(clock, id = "f1", lan = "192.168.1.11")
        clock.nowMs = 20_000L
        coordinator.heartbeat("host-1", atMs = clock.nowMs)
        val skipped = coordinator.broadcastSyncMode(AuraMode.FOCUS_POD, atMs = clock.nowMs)
        assertTrue(skipped.deliveredDeviceIds.isEmpty())
        assertEquals(listOf("f1"), skipped.skippedOfflineDeviceIds)
        assertEquals(2L, skipped.command.sequence)
        assertEquals(2, coordinator.commandHistory().size)
        assertEquals(0, coordinator.snapshot(clock.nowMs).totalPendingCommandCount)
        assertNull(coordinator.member("f1", clock.nowMs)!!.activeMode)
    }

    @Test
    fun offlineFollowerIsNotQueuedAndCannotAcknowledge() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        coordinator.addHost(clock)
        coordinator.addFollower(clock, id = "f1", lan = "192.168.1.11")

        clock.nowMs = 17_000L
        coordinator.heartbeat("host-1", atMs = clock.nowMs)
        val receipt = coordinator.broadcastSyncMode(AuraMode.HYPER_GAMING, atMs = clock.nowMs)
        assertEquals(listOf("f1"), receipt.skippedOfflineDeviceIds)
        assertEquals(0, coordinator.member("f1", clock.nowMs)!!.pendingCommandCount)

        clock.nowMs = 17_100L
        coordinator.heartbeat("f1", atMs = clock.nowMs)
        assertTrue(coordinator.member("f1", clock.nowMs)!!.isOnline)
        assertThrowsIllegalState {
            coordinator.acknowledgeCommand("f1", receipt.command.commandId, atMs = clock.nowMs)
        }
        val stillUntouched = coordinator.member("f1", clock.nowMs)!!
        assertNull(stillUntouched.activeMode)
        assertEquals(0L, stillUntouched.lastAppliedCommandSequence)
        assertEquals(0, stillUntouched.pendingCommandCount)

        // Even if pending state were somehow present, an offline target cannot ack.
        val world = coordinator.broadcastSyncWorld("world-neon", atMs = clock.nowMs)
        assertEquals(listOf("f1"), world.deliveredDeviceIds)
        clock.nowMs = 40_000L
        coordinator.heartbeat("host-1", atMs = clock.nowMs)
        assertThrowsIllegalState {
            coordinator.acknowledgeCommand("f1", world.command.commandId, atMs = clock.nowMs)
        }
        // The command was queued before f1 timed out and is still pending.
        assertEquals(1, coordinator.member("f1", clock.nowMs)!!.pendingCommandCount)
        // Host never acknowledges its own broadcast.
        assertThrowsIllegalState {
            coordinator.acknowledgeCommand("host-1", world.command.commandId, atMs = clock.nowMs)
        }
    }

    @Test
    fun acknowledgeExpiresAfterCommandTtl() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock, commandTtlMs = 5_000L)
        coordinator.addHost(clock)
        coordinator.addFollower(clock, id = "f1", lan = "192.168.1.11")
        coordinator.addFollower(clock, id = "f2", lan = "192.168.1.12")

        val first = coordinator.broadcastSyncWorld("world-neon", atMs = 1_000L)
        assertEquals(6_000L, first.command.expiresAtMs)

        // At the exact expiry instant the command is still acceptable.
        val applied = coordinator.acknowledgeCommand("f1", first.command.commandId, atMs = 6_000L)
        assertEquals("world-neon", applied.activeWorldId)
        assertEquals(1L, applied.lastAppliedCommandSequence)

        // f2 acknowledges one millisecond late; the pending command is dropped.
        assertThrowsIllegalState {
            coordinator.acknowledgeCommand("f2", first.command.commandId, atMs = 6_001L)
        }
        var f2 = coordinator.member("f2", 6_001L)!!
        assertNull(f2.activeWorldId)
        assertEquals(0, f2.pendingCommandCount)
        assertEquals(0L, f2.lastAppliedCommandSequence)
        // A dropped/expired command cannot be retried.
        assertThrowsIllegalState {
            coordinator.acknowledgeCommand("f2", first.command.commandId, atMs = 6_002L)
        }

        // Next command gets a fresh TTL window.
        val second = coordinator.broadcastSyncWorld("world-two", atMs = 6_100L)
        assertEquals(11_100L, second.command.expiresAtMs)
        f2 = coordinator.acknowledgeCommand("f2", second.command.commandId, atMs = 11_100L)
        assertEquals("world-two", f2.activeWorldId)
        assertEquals(2L, f2.lastAppliedCommandSequence)
    }

    @Test
    fun acknowledgeValidationRejectsUnknownMembersAndCommands() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        coordinator.addHost(clock)
        coordinator.addFollower(clock, id = "f1", lan = "192.168.1.11")
        val receipt = coordinator.broadcastSyncWorld("world-neon", atMs = clock.nowMs)
        val commandId = receipt.command.commandId

        assertThrowsIllegalArgument { coordinator.acknowledgeCommand("ghost", commandId, atMs = clock.nowMs) }
        assertThrowsIllegalArgument { coordinator.acknowledgeCommand("f1", "no-such-command", atMs = clock.nowMs) }
        assertThrowsIllegalArgument { coordinator.acknowledgeCommand("f1", "   ", atMs = clock.nowMs) }
        assertThrowsIllegalArgument { coordinator.acknowledgeCommand("   ", commandId, atMs = clock.nowMs) }
        assertThrowsIllegalArgument { coordinator.acknowledgeCommand("f1", commandId, atMs = -1L) }
        assertEquals(1, coordinator.member("f1", clock.nowMs)!!.pendingCommandCount)
        assertEquals(0, coordinator.member("host-1", clock.nowMs)!!.pendingCommandCount)
        assertEquals(0L, coordinator.member("f1", clock.nowMs)!!.lastAppliedCommandSequence)

        assertThrowsIllegalArgument { coordinator.pendingCommands("ghost", clock.nowMs) }
        assertThrowsIllegalArgument { coordinator.member("   ", clock.nowMs) }
        assertThrowsIllegalArgument { coordinator.snapshot(-1L) }
        assertNull(coordinator.command("   "))
        assertNull(coordinator.command("no-such-command"))
    }

    @Test
    fun broadcastTimestampMustNotMoveBackwards() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        coordinator.addHost(clock)
        coordinator.addFollower(clock, id = "f1", lan = "192.168.1.11")

        val first = coordinator.broadcastSyncWorld("world-one", atMs = 2_000L)
        assertEquals(1L, first.command.sequence)

        assertThrowsIllegalArgument { coordinator.broadcastSyncWorld("world-two", atMs = 1_999L) }
        assertEquals(1L, coordinator.snapshot(2_000L).lastCommandSequence)
        assertEquals(1, coordinator.commandHistory().size)
        assertEquals(1, coordinator.member("f1", 2_000L)!!.pendingCommandCount)

        // Equal timestamps are allowed and still get a new sequence.
        val second = coordinator.broadcastSyncWorld("world-two", atMs = 2_000L)
        assertEquals(2L, second.command.sequence)
        assertEquals("demo-class-2", second.command.commandId)
        assertEquals(2, coordinator.member("f1", 2_000L)!!.pendingCommandCount)
    }

    @Test
    fun commandHistoryIsBoundedButPendingCommandsRemainAcknowledgeable() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock, commandHistoryLimit = 2)
        coordinator.addHost(clock)
        coordinator.addFollower(clock, id = "f1", lan = "192.168.1.11")

        val first = coordinator.broadcastSyncWorld("world-one", atMs = 1_000L)
        val second = coordinator.broadcastSyncWorld("world-two", atMs = 1_100L)
        val third = coordinator.broadcastSyncWorld("world-three", atMs = 1_200L)

        assertEquals(2, coordinator.commandHistory().size)
        assertEquals(listOf(second.command, third.command), coordinator.commandHistory())
        assertEquals(third.command, coordinator.latestCommand())

        // The first command left the bounded history but is still pending on f1,
        // so it can be looked up and acknowledged.
        assertNotNull(coordinator.command(first.command.commandId))
        val appliedFirst = coordinator.acknowledgeCommand("f1", first.command.commandId, atMs = 1_200L)
        assertEquals("world-one", appliedFirst.activeWorldId)
        assertEquals(1L, appliedFirst.lastAppliedCommandSequence)
        assertEquals(2, appliedFirst.pendingCommandCount)

        val appliedSecond = coordinator.acknowledgeCommand("f1", second.command.commandId, atMs = 1_200L)
        val appliedThird = coordinator.acknowledgeCommand("f1", third.command.commandId, atMs = 1_200L)
        assertEquals("world-three", appliedThird.activeWorldId)
        assertEquals(3L, appliedThird.lastAppliedCommandSequence)
        assertEquals(0, appliedThird.pendingCommandCount)
        assertEquals(1, appliedSecond.pendingCommandCount)

        // Once acknowledged and outside history, the old command is gone.
        assertNull(coordinator.command(first.command.commandId))
        assertEquals(listOf(second.command, third.command), coordinator.commandHistory())
    }

    // ── Host transfer & membership changes ──────────────────────────────────

    @Test
    fun transferHostSemantics() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock, localDeviceId = "host-1")
        coordinator.addHost(clock)
        coordinator.addFollower(clock, id = "f1", lan = "192.168.1.11")
        coordinator.addFollower(clock, id = "f2", lan = "192.168.1.12")
        assertTrue(coordinator.isLocalDeviceHost)

        val first = coordinator.broadcastSyncMode(AuraMode.COMMAND_CENTER, atMs = 1_000L)
        assertEquals(1, coordinator.member("f1", 1_000L)!!.pendingCommandCount)
        assertEquals(1, coordinator.member("f2", 1_000L)!!.pendingCommandCount)

        val promoted = coordinator.transferHost("f1", atMs = 2_000L)
        assertEquals(ClusterRole.HOST, promoted.role)
        assertEquals(0, promoted.pendingCommandCount)
        assertEquals("f1", coordinator.hostDeviceId)
        assertFalse(coordinator.isLocalDeviceHost)
        assertEquals(ClusterRole.FOLLOWER, coordinator.member("host-1", 2_000L)!!.role)
        assertEquals(1, coordinator.member("f2", 2_000L)!!.pendingCommandCount)

        val snapshot = coordinator.snapshot(2_000L)
        assertEquals(1, snapshot.hostCount)
        assertEquals(2, snapshot.followerCount)
        assertEquals("f1", snapshot.hostDeviceId)

        // f2 can still acknowledge the command issued by the previous host.
        val ackedByF2 = coordinator.acknowledgeCommand("f2", first.command.commandId, atMs = 2_000L)
        assertEquals(AuraMode.COMMAND_CENTER, ackedByF2.activeMode)
        assertEquals(1L, ackedByF2.lastAppliedCommandSequence)
        assertEquals(0, ackedByF2.pendingCommandCount)

        // Previous host lost broadcast authority.
        assertThrowsIllegalState {
            coordinator.broadcastSyncWorld("world-neon", issuedByDeviceId = "host-1", atMs = 3_000L)
        }
        // Default issuer is now the new host; sequence continues monotonically.
        val second = coordinator.broadcastSyncWorld("world-neon", atMs = 3_000L)
        assertEquals("f1", second.command.issuedByDeviceId)
        assertEquals(2L, second.command.sequence)
        assertEquals("demo-class-2", second.command.commandId)
        assertEquals(listOf("host-1", "f2"), second.deliveredDeviceIds)
        assertEquals(1, coordinator.member("host-1", 3_000L)!!.pendingCommandCount)

        // Old host receives and can acknowledge commands from the new host.
        val ackedByOldHost = coordinator.acknowledgeCommand("host-1", second.command.commandId, atMs = 3_000L)
        assertEquals("world-neon", ackedByOldHost.activeWorldId)
        assertEquals(2L, ackedByOldHost.lastAppliedCommandSequence)

        // Transferring to the current host is a no-op.
        val noOp = coordinator.transferHost("f1", atMs = 3_500L)
        assertEquals("f1", coordinator.hostDeviceId)
        assertEquals(ClusterRole.HOST, noOp.role)

        // Transfer to f2 discards f2's pending command queue.
        assertEquals(1, coordinator.member("f2", 3_500L)!!.pendingCommandCount)
        val secondPromotion = coordinator.transferHost("f2", atMs = 4_000L)
        assertEquals(ClusterRole.HOST, secondPromotion.role)
        assertEquals(0, secondPromotion.pendingCommandCount)
        assertEquals("f2", coordinator.hostDeviceId)
        assertEquals(ClusterRole.FOLLOWER, coordinator.member("f1", 4_000L)!!.role)
        assertEquals(0, coordinator.member("f1", 4_000L)!!.pendingCommandCount)
        assertEquals(2, coordinator.snapshot(4_000L).followerCount)

        val third = coordinator.broadcastSyncDimming(2, atMs = 4_100L)
        assertEquals("f2", third.command.issuedByDeviceId)
        assertEquals(3L, third.command.sequence)
        assertEquals(listOf("host-1", "f1"), third.deliveredDeviceIds)
    }

    @Test
    fun transferHostRejectsOfflineAndUnknownTargets() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        coordinator.addHost(clock)
        coordinator.addFollower(clock, id = "f1", lan = "192.168.1.11")

        assertThrowsIllegalArgument { coordinator.transferHost("ghost", atMs = clock.nowMs) }
        assertThrowsIllegalArgument { coordinator.transferHost("   ", atMs = clock.nowMs) }
        assertThrowsIllegalArgument { coordinator.transferHost("f1", atMs = -1L) }

        clock.nowMs = 20_000L
        coordinator.heartbeat("host-1", atMs = clock.nowMs)
        assertThrowsIllegalState { coordinator.transferHost("f1", atMs = clock.nowMs) }
        assertEquals("host-1", coordinator.hostDeviceId)
        assertEquals(ClusterRole.FOLLOWER, coordinator.member("f1", clock.nowMs)!!.role)

        // Once f1 checks in, transfer succeeds even if the old host is stale:
        // the host checked in at t=20s (expires at 35s) while f1 checks in at
        // t=36s.
        clock.nowMs = 36_000L
        coordinator.heartbeat("f1", atMs = clock.nowMs)
        val promoted = coordinator.transferHost("f1", atMs = clock.nowMs)
        assertEquals(ClusterRole.HOST, promoted.role)
        assertEquals("f1", coordinator.hostDeviceId)
        assertEquals(ClusterRole.FOLLOWER, coordinator.member("host-1", clock.nowMs)!!.role)
        assertFalse(coordinator.member("host-1", clock.nowMs)!!.isOnline)
        assertEquals(1, coordinator.snapshot(clock.nowMs).hostCount)

        // New host is online and can broadcast; stale old host is skipped.
        val receipt = coordinator.broadcastSyncMode(AuraMode.FOCUS_POD, atMs = clock.nowMs)
        assertEquals(listOf("host-1"), receipt.skippedOfflineDeviceIds)
        assertTrue(receipt.deliveredDeviceIds.isEmpty())
    }

    @Test
    fun assignRoleRules() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        coordinator.addHost(clock)
        coordinator.addFollower(clock, id = "f1", lan = "192.168.1.11")

        val stillFollower = coordinator.assignRole("f1", ClusterRole.FOLLOWER, atMs = clock.nowMs)
        assertEquals(ClusterRole.FOLLOWER, stillFollower.role)
        assertEquals("host-1", coordinator.hostDeviceId)

        assertThrowsIllegalState {
            coordinator.assignRole("host-1", ClusterRole.FOLLOWER, atMs = clock.nowMs)
        }
        assertEquals("host-1", coordinator.hostDeviceId)
        assertEquals(ClusterRole.HOST, coordinator.member("host-1", clock.nowMs)!!.role)

        val newHost = coordinator.assignRole("f1", ClusterRole.HOST, atMs = 2_000L)
        assertEquals(ClusterRole.HOST, newHost.role)
        assertEquals("f1", coordinator.hostDeviceId)
        assertEquals(ClusterRole.FOLLOWER, coordinator.member("host-1", 2_000L)!!.role)

        val restoredHost = coordinator.assignRole("host-1", ClusterRole.HOST, atMs = 3_000L)
        assertEquals(ClusterRole.HOST, restoredHost.role)
        assertEquals("host-1", coordinator.hostDeviceId)
        assertEquals(ClusterRole.FOLLOWER, coordinator.member("f1", 3_000L)!!.role)

        assertThrowsIllegalArgument { coordinator.assignRole("ghost", ClusterRole.HOST, atMs = 3_000L) }
        assertThrowsIllegalArgument { coordinator.assignRole("ghost", ClusterRole.FOLLOWER, atMs = 3_000L) }
        assertThrowsIllegalArgument { coordinator.assignRole("f1", ClusterRole.FOLLOWER, atMs = -1L) }
        assertEquals(1, coordinator.snapshot(3_000L).hostCount)
    }

    @Test
    fun removeMemberRules() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        coordinator.addHost(clock)
        coordinator.addFollower(clock, id = "f1", lan = "192.168.1.11")
        coordinator.addFollower(clock, id = "f2", lan = "192.168.1.12")

        val receipt = coordinator.broadcastSyncWorld("world-neon", atMs = 1_000L)
        assertEquals(2, coordinator.snapshot(1_000L).totalPendingCommandCount)

        assertThrowsIllegalArgument { coordinator.removeMember("ghost", atMs = 1_000L) }
        assertThrowsIllegalArgument { coordinator.removeMember("   ", atMs = 1_000L) }
        assertThrowsIllegalState { coordinator.removeMember("host-1", atMs = 1_000L) }
        assertEquals("host-1", coordinator.hostDeviceId)
        assertEquals(3, coordinator.memberCount())

        val removedF1 = coordinator.removeMember("f1", atMs = 1_500L)
        assertEquals("f1", removedF1.deviceId)
        assertEquals(ClusterRole.FOLLOWER, removedF1.role)
        assertNull(coordinator.member("f1", 1_500L))
        assertEquals(2, coordinator.memberCount())
        assertEquals(1, coordinator.snapshot(1_500L).totalPendingCommandCount)
        // History retains the command even though f1 is gone.
        assertEquals(receipt.command, coordinator.latestCommand())

        val removedF2 = coordinator.unregisterMember("f2", atMs = 1_600L)
        assertEquals("f2", removedF2.deviceId)
        assertEquals(1, coordinator.memberCount())
        assertEquals(0, coordinator.snapshot(1_600L).totalPendingCommandCount)

        val removedHost = coordinator.removeMember("host-1", atMs = 1_700L)
        assertEquals(ClusterRole.HOST, removedHost.role)
        assertEquals(0, coordinator.memberCount())
        val empty = coordinator.snapshot(1_700L)
        assertNull(empty.hostDeviceId)
        assertFalse(empty.hasHost)
        assertEquals(0, empty.hostCount)
        assertEquals(0, empty.followerCount)
        assertThrowsIllegalState { coordinator.broadcastSyncWorld("world-neon", atMs = 1_700L) }

        // A fresh host can be registered afterwards and sequences continue.
        coordinator.addHost(clock, id = "host-2", lan = "192.168.1.20", atMs = 2_000L)
        assertEquals("host-2", coordinator.hostDeviceId)
        val next = coordinator.broadcastSyncWorld("world-after-reset", atMs = 2_000L)
        assertEquals(2L, next.command.sequence)
        assertEquals(listOf<String>(), next.deliveredDeviceIds)
    }

    // ── Fleet battery / thermal roll-ups ────────────────────────────────────

    @Test
    fun batteryRollUpAveragesAndCountsOnlineHeadsetsOnly() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        coordinator.addHost(clock, battery = 80, charging = false, temperature = 35.0)
        coordinator.addFollower(
            clock,
            id = "f1",
            lan = "192.168.1.11",
            battery = 20,
            charging = false,
            temperature = 40.0,
            thermal = ClusterThermalStatus.MODERATE,
        )
        coordinator.addFollower(
            clock,
            id = "f2",
            lan = "192.168.1.12",
            battery = 10,
            charging = true,
            temperature = 45.0,
            thermal = ClusterThermalStatus.CRITICAL,
        )
        coordinator.addFollower(
            clock,
            id = "f3",
            lan = "192.168.1.13",
            battery = 50,
            charging = false,
            temperature = null,
            thermal = ClusterThermalStatus.UNKNOWN,
        )
        coordinator.addFollower(
            clock,
            id = "f4",
            lan = "192.168.1.14",
            battery = 1,
            charging = true,
            temperature = 60.0,
            thermal = ClusterThermalStatus.SEVERE,
        )

        clock.nowMs = 20_000L
        coordinator.heartbeat("host-1", atMs = clock.nowMs)
        coordinator.heartbeat("f1", atMs = clock.nowMs)
        coordinator.heartbeat("f2", atMs = clock.nowMs)
        coordinator.heartbeat("f3", atMs = clock.nowMs)
        // f4 stays silent and is marked offline.

        val snapshot = coordinator.snapshot()
        assertEquals(5, snapshot.memberCount)
        assertEquals(4, snapshot.onlineCount)
        assertEquals(1, snapshot.offlineCount)

        val battery = snapshot.batteryRollup
        assertEquals(4, battery.reportingCount)
        assertDoubleEquals(40.0, battery.averagePercent)
        assertEquals(10, battery.minPercent)
        assertEquals(80, battery.maxPercent)
        assertEquals(2, battery.lowBatteryCount)
        assertEquals(1, battery.criticalBatteryCount)
        assertEquals(1, battery.chargingCount)
        assertTrue(battery.hasLowBattery)
        assertTrue(battery.hasCriticalBattery)

        assertEquals(40.0, snapshot.averageBatteryPercent!!, 0.0)
        assertEquals(10, snapshot.minBatteryPercent)
        assertEquals(80, snapshot.maxBatteryPercent)
        assertEquals(2, snapshot.lowBatteryCount)
        assertEquals(1, snapshot.criticalBatteryCount)
        assertEquals(1, snapshot.chargingCount)

        // Offline f4 keeps its last known per-headset telemetry but is excluded
        // from the fleet aggregate.
        val offlineF4 = snapshot.member("f4")!!
        assertFalse(offlineF4.isOnline)
        assertEquals(1, offlineF4.batteryPercent)
        assertTrue(offlineF4.isCharging)
        assertEquals(60.0, offlineF4.batteryTemperatureC!!, 0.0)
        assertEquals(ClusterThermalStatus.SEVERE, offlineF4.thermalStatus)
    }

    @Test
    fun thermalRollUpCountsStatusesAndExcludesOffline() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        coordinator.addHost(clock, temperature = 35.0, thermal = ClusterThermalStatus.NOMINAL)
        coordinator.addFollower(
            clock,
            id = "f1",
            lan = "192.168.1.11",
            temperature = 40.0,
            thermal = ClusterThermalStatus.MODERATE,
        )
        coordinator.addFollower(
            clock,
            id = "f2",
            lan = "192.168.1.12",
            temperature = 45.0,
            thermal = ClusterThermalStatus.CRITICAL,
        )
        coordinator.addFollower(
            clock,
            id = "f3",
            lan = "192.168.1.13",
            temperature = null,
            thermal = ClusterThermalStatus.UNKNOWN,
        )
        coordinator.addFollower(
            clock,
            id = "f4",
            lan = "192.168.1.14",
            temperature = 60.0,
            thermal = ClusterThermalStatus.SEVERE,
        )

        clock.nowMs = 20_000L
        coordinator.heartbeat("host-1", atMs = clock.nowMs)
        coordinator.heartbeat("f1", atMs = clock.nowMs)
        coordinator.heartbeat("f2", atMs = clock.nowMs)
        coordinator.heartbeat("f3", atMs = clock.nowMs)

        val snapshot = coordinator.snapshot()
        val thermal = snapshot.thermalRollup
        assertEquals(4, thermal.reportingCount)
        assertEquals(1, thermal.nominalCount)
        assertEquals(0, thermal.lightCount)
        assertEquals(1, thermal.moderateCount)
        assertEquals(0, thermal.severeCount) // offline f4 excluded
        assertEquals(1, thermal.criticalCount)
        assertEquals(0, thermal.emergencyCount)
        assertEquals(0, thermal.shutdownCount)
        assertEquals(1, thermal.unknownCount)
        assertEquals(2, thermal.throttledCount) // MODERATE + CRITICAL
        assertEquals(1, thermal.criticalOrWorseCount)
        assertEquals(3, thermal.temperatureReportingCount)
        assertDoubleEquals(40.0, thermal.averageTemperatureC) // (35 + 40 + 45) / 3
        assertEquals(45.0, thermal.maxTemperatureC!!, 0.0)
        assertEquals(ClusterThermalStatus.CRITICAL, thermal.highestStatus)
        assertEquals(3, thermal.knownStatusCount)
        assertTrue(thermal.hasThrottling)
        assertTrue(thermal.hasCriticalThermalPressure)
        assertEquals(ClusterThermalStatus.entries.size, thermal.statusCounts.size)
        assertEquals(4, thermal.statusCounts.values.count { it > 0 })
        assertEquals(1, thermal.statusCounts[ClusterThermalStatus.NOMINAL])
        assertEquals(1, thermal.statusCounts[ClusterThermalStatus.MODERATE])
        assertEquals(1, thermal.statusCounts[ClusterThermalStatus.CRITICAL])
        assertEquals(1, thermal.statusCounts[ClusterThermalStatus.UNKNOWN])
        assertEquals(0, thermal.statusCounts[ClusterThermalStatus.SEVERE])

        assertEquals(2, snapshot.throttledThermalCount)
        assertEquals(1, snapshot.criticalThermalCount)
        assertEquals(40.0, snapshot.averageBatteryTemperatureC!!, 0.0)
        assertEquals(45.0, snapshot.maxBatteryTemperatureC!!, 0.0)
        assertEquals(ClusterThermalStatus.CRITICAL, snapshot.highestThermalStatus)
    }

    @Test
    fun thermalRollUpCoversEveryKnownStatusAndOrdersByHighestSeverity() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        val statuses = listOf(
            ClusterThermalStatus.UNKNOWN,
            ClusterThermalStatus.NOMINAL,
            ClusterThermalStatus.LIGHT,
            ClusterThermalStatus.MODERATE,
            ClusterThermalStatus.SEVERE,
            ClusterThermalStatus.CRITICAL,
            ClusterThermalStatus.EMERGENCY,
            ClusterThermalStatus.SHUTDOWN,
        )
        coordinator.addHost(
            clock,
            temperature = 30.0,
            thermal = statuses[0],
        )
        for (i in 1 until statuses.size) {
            val id = "f$i"
            coordinator.addFollower(
                clock,
                id = id,
                lan = "192.168.1.${10 + i}",
                temperature = 30.0 + i,
                thermal = statuses[i],
            )
        }

        val snapshot = coordinator.snapshot(clock.nowMs)
        assertEquals(8, snapshot.onlineCount)
        val thermal = snapshot.thermalRollup
        assertEquals(8, thermal.reportingCount)
        assertEquals(1, thermal.unknownCount)
        assertEquals(1, thermal.nominalCount)
        assertEquals(1, thermal.lightCount)
        assertEquals(1, thermal.moderateCount)
        assertEquals(1, thermal.severeCount)
        assertEquals(1, thermal.criticalCount)
        assertEquals(1, thermal.emergencyCount)
        assertEquals(1, thermal.shutdownCount)
        assertEquals(5, thermal.throttledCount) // MODERATE..SHUTDOWN
        assertEquals(3, thermal.criticalOrWorseCount) // CRITICAL..SHUTDOWN
        assertEquals(ClusterThermalStatus.SHUTDOWN, thermal.highestStatus)
        assertEquals(7, thermal.knownStatusCount)
        assertEquals(8, thermal.statusCounts.size)
        // Temps are 30..37 -> average 33.5, max 37.0.
        assertEquals(8, thermal.temperatureReportingCount)
        assertDoubleEquals(33.5, thermal.averageTemperatureC)
        assertEquals(37.0, thermal.maxTemperatureC!!, 0.0)
        assertTrue(thermal.hasThrottling)
        assertTrue(thermal.hasCriticalThermalPressure)

        // Severity ordering helpers.
        assertEquals(-1, ClusterThermalStatus.UNKNOWN.severity)
        assertFalse(ClusterThermalStatus.UNKNOWN.isThrottled)
        assertFalse(ClusterThermalStatus.UNKNOWN.isCriticalOrWorse)
        assertFalse(ClusterThermalStatus.LIGHT.isThrottled)
        assertTrue(ClusterThermalStatus.MODERATE.isThrottled)
        assertFalse(ClusterThermalStatus.MODERATE.isCriticalOrWorse)
        assertTrue(ClusterThermalStatus.CRITICAL.isCriticalOrWorse)
        assertTrue(ClusterThermalStatus.SHUTDOWN.isCriticalOrWorse)
        assertNull(ClusterThermalStatus.highest(listOf(ClusterThermalStatus.UNKNOWN)))
        assertNull(ClusterThermalStatus.highest(emptyList()))
    }

    @Test
    fun offlineFleetHasEmptyRollUpsThenRecoversIncrementally() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        coordinator.addHost(clock, battery = 80, charging = true, temperature = 35.0, thermal = ClusterThermalStatus.NOMINAL)
        coordinator.addFollower(
            clock,
            id = "f1",
            lan = "192.168.1.11",
            battery = 10,
            charging = true,
            temperature = 50.0,
            thermal = ClusterThermalStatus.EMERGENCY,
        )

        clock.nowMs = 20_000L
        val offline = coordinator.snapshot()
        assertEquals(2, offline.memberCount)
        assertEquals(0, offline.onlineCount)
        assertEquals(2, offline.offlineCount)
        assertEquals(0, offline.batteryRollup.reportingCount)
        assertNull(offline.batteryRollup.averagePercent)
        assertNull(offline.batteryRollup.minPercent)
        assertNull(offline.batteryRollup.maxPercent)
        assertEquals(0, offline.batteryRollup.lowBatteryCount)
        assertEquals(0, offline.batteryRollup.criticalBatteryCount)
        assertEquals(0, offline.batteryRollup.chargingCount)
        assertFalse(offline.batteryRollup.hasLowBattery)
        assertFalse(offline.batteryRollup.hasCriticalBattery)
        assertEquals(0, offline.thermalRollup.reportingCount)
        assertEquals(0, offline.thermalRollup.unknownCount)
        assertEquals(0, offline.thermalRollup.throttledCount)
        assertEquals(0, offline.thermalRollup.criticalOrWorseCount)
        assertEquals(0, offline.thermalRollup.temperatureReportingCount)
        assertNull(offline.thermalRollup.averageTemperatureC)
        assertNull(offline.thermalRollup.maxTemperatureC)
        assertNull(offline.thermalRollup.highestStatus)
        assertEquals(ClusterThermalStatus.entries.size, offline.thermalRollup.statusCounts.size)
        offline.thermalRollup.statusCounts.values.forEach { assertEquals(0, it) }
        assertEquals(ClusterThermalStatus.entries.size, offline.thermalRollup.statusCounts.size)
        assertTrue(offline.thermalRollup.statusCounts.keys.containsAll(ClusterThermalStatus.entries))
        assertNull(offline.averageBatteryPercent)
        assertNull(offline.averageBatteryTemperatureC)
        assertNull(offline.highestThermalStatus)

        // Only the host returns. Fleet aggregates now cover just the host.
        clock.nowMs = 20_000L
        coordinator.heartbeat("host-1", atMs = clock.nowMs)
        val hostOnly = coordinator.snapshot()
        assertEquals(1, hostOnly.onlineCount)
        assertEquals(1, hostOnly.offlineCount)
        assertEquals(1, hostOnly.batteryRollup.reportingCount)
        assertEquals(80.0, hostOnly.batteryRollup.averagePercent!!, 0.0)
        assertEquals(80, hostOnly.batteryRollup.minPercent)
        assertEquals(80, hostOnly.batteryRollup.maxPercent)
        assertEquals(0, hostOnly.batteryRollup.lowBatteryCount)
        assertEquals(0, hostOnly.batteryRollup.criticalBatteryCount)
        assertEquals(1, hostOnly.batteryRollup.chargingCount)
        assertEquals(1, hostOnly.thermalRollup.reportingCount)
        assertEquals(1, hostOnly.thermalRollup.nominalCount)
        assertEquals(0, hostOnly.thermalRollup.unknownCount)
        assertEquals(0, hostOnly.thermalRollup.throttledCount)
        assertEquals(1, hostOnly.thermalRollup.temperatureReportingCount)
        assertEquals(35.0, hostOnly.thermalRollup.averageTemperatureC!!, 0.0)
        assertEquals(35.0, hostOnly.thermalRollup.maxTemperatureC!!, 0.0)
        assertEquals(ClusterThermalStatus.NOMINAL, hostOnly.thermalRollup.highestStatus)

        // Now f1 returns as well; online-only aggregates include both again.
        coordinator.heartbeat("f1", atMs = clock.nowMs)
        val both = coordinator.snapshot()
        assertEquals(2, both.onlineCount)
        assertEquals(0, both.offlineCount)
        assertDoubleEquals(45.0, both.batteryRollup.averagePercent)
        assertEquals(10, both.batteryRollup.minPercent)
        assertEquals(80, both.batteryRollup.maxPercent)
        assertEquals(1, both.batteryRollup.lowBatteryCount)
        assertEquals(1, both.batteryRollup.criticalBatteryCount)
        assertEquals(2, both.batteryRollup.chargingCount)
        assertEquals(2, both.thermalRollup.reportingCount)
        assertEquals(1, both.thermalRollup.nominalCount)
        assertEquals(1, both.thermalRollup.emergencyCount)
        assertEquals(1, both.thermalRollup.throttledCount)
        assertEquals(1, both.thermalRollup.criticalOrWorseCount)
        assertDoubleEquals(42.5, both.thermalRollup.averageTemperatureC)
        assertEquals(50.0, both.thermalRollup.maxTemperatureC!!, 0.0)
        assertEquals(ClusterThermalStatus.EMERGENCY, both.thermalRollup.highestStatus)
    }

    @Test
    fun rollUpExcludesMissingBatteryReadingsAndHandlesBoundaryValues() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        // Online, charging, but no battery percentage reported.
        coordinator.addHost(clock, battery = null, charging = true, temperature = null, thermal = ClusterThermalStatus.UNKNOWN)
        coordinator.addFollower(
            clock,
            id = "f1",
            lan = "192.168.1.11",
            battery = null,
            charging = false,
            temperature = null,
            thermal = ClusterThermalStatus.UNKNOWN,
        )
        coordinator.addFollower(
            clock,
            id = "f2",
            lan = "192.168.1.12",
            battery = 0,
            charging = true,
            temperature = 125.0,
            thermal = ClusterThermalStatus.EMERGENCY,
        )
        coordinator.addFollower(
            clock,
            id = "f3",
            lan = "192.168.1.13",
            battery = 100,
            charging = false,
            temperature = -40.0,
            thermal = ClusterThermalStatus.NOMINAL,
        )

        val snapshot = coordinator.snapshot(clock.nowMs)
        val battery = snapshot.batteryRollup
        assertEquals(2, battery.reportingCount)
        assertDoubleEquals(50.0, battery.averagePercent)
        assertEquals(0, battery.minPercent)
        assertEquals(100, battery.maxPercent)
        assertEquals(1, battery.lowBatteryCount) // 0 is low; 100 is not
        assertEquals(1, battery.criticalBatteryCount) // 0 is critical; 20 would be low-only
        assertEquals(2, battery.chargingCount) // host and f2, even though host has no reading

        val thermal = snapshot.thermalRollup
        assertEquals(4, thermal.reportingCount)
        assertEquals(2, thermal.unknownCount)
        assertEquals(2, thermal.knownStatusCount)
        assertEquals(1, thermal.emergencyCount)
        assertEquals(1, thermal.nominalCount)
        assertEquals(1, thermal.throttledCount)
        assertEquals(1, thermal.criticalOrWorseCount)
        assertEquals(2, thermal.temperatureReportingCount)
        assertDoubleEquals(42.5, thermal.averageTemperatureC) // (125 + -40) / 2
        assertEquals(125.0, thermal.maxTemperatureC!!, 0.0)
        assertEquals(ClusterThermalStatus.EMERGENCY, thermal.highestStatus)
    }

    @Test
    fun rollUpRecomputesAsTelemetryChangesAndMembersTimeoutIndividually() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        coordinator.addHost(clock, battery = 100, charging = false, temperature = 30.0, thermal = ClusterThermalStatus.NOMINAL)
        coordinator.addFollower(
            clock,
            id = "f1",
            lan = "192.168.1.11",
            battery = 60,
            charging = false,
            temperature = 40.0,
            thermal = ClusterThermalStatus.MODERATE,
        )

        val initial = coordinator.snapshot(clock.nowMs)
        assertEquals(2, initial.batteryRollup.reportingCount)
        assertDoubleEquals(80.0, initial.batteryRollup.averagePercent)
        assertEquals(2, initial.thermalRollup.reportingCount)
        assertEquals(1, initial.thermalRollup.throttledCount)
        assertEquals(1, initial.thermalRollup.moderateCount)
        assertEquals(1, initial.thermalRollup.nominalCount)
        assertEquals(ClusterThermalStatus.MODERATE, initial.thermalRollup.highestStatus)

        // f1 checks in at t=5s with degraded battery and hotter thermal state.
        clock.nowMs = 5_000L
        coordinator.heartbeat(
            "f1",
            batteryPercent = 10,
            isCharging = false,
            batteryTemperatureC = 50.0,
            thermalStatus = ClusterThermalStatus.CRITICAL,
            activeMode = AuraMode.HYPER_GAMING,
            atMs = clock.nowMs,
        )
        val updated = coordinator.snapshot()
        assertEquals(2, updated.batteryRollup.reportingCount)
        assertDoubleEquals(55.0, updated.batteryRollup.averagePercent) // (100 + 10) / 2
        assertEquals(10, updated.batteryRollup.minPercent)
        assertEquals(100, updated.batteryRollup.maxPercent)
        assertEquals(1, updated.batteryRollup.lowBatteryCount)
        assertEquals(1, updated.batteryRollup.criticalBatteryCount)
        assertEquals(2, updated.thermalRollup.reportingCount)
        assertEquals(1, updated.thermalRollup.criticalCount)
        assertEquals(1, updated.thermalRollup.nominalCount)
        assertEquals(1, updated.thermalRollup.throttledCount)
        assertEquals(1, updated.thermalRollup.criticalOrWorseCount)
        assertDoubleEquals(40.0, updated.thermalRollup.averageTemperatureC)
        assertEquals(50.0, updated.thermalRollup.maxTemperatureC!!, 0.0)
        assertEquals(ClusterThermalStatus.CRITICAL, updated.highestThermalStatus)
        assertEquals(AuraMode.HYPER_GAMING, updated.member("f1")!!.activeMode)

        // At t=20s the host's lease (last heartbeat t=1s) has expired, while
        // f1 (last heartbeat t=5s) sits exactly on its 15s timeout boundary.
        clock.nowMs = 20_000L
        val hostExpired = coordinator.snapshot()
        assertEquals(1, hostExpired.onlineCount)
        assertEquals(1, hostExpired.offlineCount)
        assertFalse(hostExpired.member("host-1")!!.isOnline)
        assertTrue(hostExpired.member("f1")!!.isOnline)
        assertEquals(1, hostExpired.batteryRollup.reportingCount)
        assertDoubleEquals(10.0, hostExpired.batteryRollup.averagePercent)
        assertEquals(10, hostExpired.batteryRollup.minPercent)
        assertEquals(10, hostExpired.batteryRollup.maxPercent)
        assertEquals(1, hostExpired.batteryRollup.lowBatteryCount)
        assertEquals(1, hostExpired.batteryRollup.criticalBatteryCount)
        assertEquals(1, hostExpired.thermalRollup.reportingCount)
        assertEquals(1, hostExpired.thermalRollup.criticalCount)
        assertEquals(0, hostExpired.thermalRollup.nominalCount)
        assertEquals(1, hostExpired.thermalRollup.criticalOrWorseCount)
        assertDoubleEquals(50.0, hostExpired.thermalRollup.averageTemperatureC)
        assertEquals(ClusterThermalStatus.CRITICAL, hostExpired.highestThermalStatus)

        // At t=20_001 f1 expires too; aggregates become empty but per-headset
        // telemetry stays visible.
        clock.nowMs = 20_001L
        val allExpired = coordinator.snapshot()
        assertEquals(0, allExpired.onlineCount)
        assertEquals(2, allExpired.offlineCount)
        assertEquals(0, allExpired.batteryRollup.reportingCount)
        assertNull(allExpired.batteryRollup.averagePercent)
        assertEquals(0, allExpired.thermalRollup.reportingCount)
        assertNull(allExpired.thermalRollup.highestStatus)
        assertEquals(10, allExpired.member("f1")!!.batteryPercent)
        assertEquals(50.0, allExpired.member("f1")!!.batteryTemperatureC!!, 0.0)
        assertEquals(ClusterThermalStatus.CRITICAL, allExpired.member("f1")!!.thermalStatus)
        assertEquals(AuraMode.HYPER_GAMING, allExpired.member("f1")!!.activeMode)
    }

    // ── Serialization ───────────────────────────────────────────────────────

    @Test
    fun fleetSnapshotRoundTripsThroughJson() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        coordinator.addHost(
            clock,
            battery = 88,
            charging = true,
            temperature = 34.5,
            thermal = ClusterThermalStatus.NOMINAL,
        )
        coordinator.addFollower(
            clock,
            id = "f1",
            lan = "192.168.1.11",
            battery = 42,
            charging = false,
            temperature = 41.0,
            thermal = ClusterThermalStatus.MODERATE,
        )
        coordinator.addFollower(
            clock,
            id = "f2",
            lan = "192.168.1.12",
            battery = 7,
            charging = true,
            temperature = 47.5,
            thermal = ClusterThermalStatus.CRITICAL,
        )

        clock.nowMs = 2_000L
        val world = coordinator.broadcastSyncWorld("world-neon", "https://worlds.bloodaura.dev/neon", atMs = 2_000L)
        val mode = coordinator.broadcastSyncMode(AuraMode.HYPER_GAMING, atMs = 2_100L)
        val dimming = coordinator.broadcastSyncDimming(level = 4, auto = true, atMs = 2_200L)
        val kiosk = coordinator.broadcastKioskLock(true, atMs = 2_300L)
        coordinator.acknowledgeCommand("f1", world.command.commandId, atMs = 2_300L)
        coordinator.acknowledgeCommand("f1", mode.command.commandId, atMs = 2_300L)
        coordinator.acknowledgeCommand("f1", dimming.command.commandId, atMs = 2_300L)
        clock.nowMs = 2_500L
        coordinator.heartbeat(
            "f2",
            batteryPercent = 6,
            batteryTemperatureC = 48.0,
            thermalStatus = ClusterThermalStatus.EMERGENCY,
            atMs = 2_500L,
        )

        val snapshot = coordinator.snapshot()
        val encoded = coordinator.encodeFleetSnapshot(snapshot)
        val decoded = MultiPuckClusterCoordinator.decodeFleetSnapshot(encoded)
        assertEquals(snapshot, decoded)
        assertEquals(snapshot.hashCode(), decoded.hashCode())
        assertEquals(snapshot.members, decoded.members)
        assertEquals(snapshot.batteryRollup, decoded.batteryRollup)
        assertEquals(snapshot.thermalRollup, decoded.thermalRollup)
        assertEquals(snapshot.member("f1"), decoded.member("f1"))
        assertEquals(AuraMode.HYPER_GAMING, decoded.member("f1")!!.activeMode)
        assertEquals(4, decoded.member("f1")!!.dimmingLevel)
        assertTrue(decoded.member("f1")!!.dimmingAuto)
        assertEquals("world-neon", decoded.member("f1")!!.activeWorldId)
        assertEquals(1, decoded.member("f1")!!.pendingCommandCount) // kiosk still pending
        assertEquals(ClusterThermalStatus.EMERGENCY, decoded.highestThermalStatus)
        assertEquals(4L, decoded.lastCommandSequence)
        assertEquals(5, decoded.totalPendingCommandCount) // f1:1 (kiosk) + f2:4

        // @Serializable works with default Json encoders/decoders too.
        val defaultJson = Json { encodeDefaults = true; ignoreUnknownKeys = true }
        val raw = defaultJson.encodeToString(ClusterFleetSnapshot.serializer(), snapshot)
        // Spot-check serialized shape and enum names.
        assertTrue(raw.contains("\"clusterId\":\"demo-class\""))
        assertTrue(raw.contains("\"batteryRollup\""))
        assertTrue(raw.contains("\"thermalRollup\""))
        assertTrue(raw.contains("\"activeMode\":\"hyper_gaming\""))
        assertTrue(raw.contains("\"thermalStatus\":\"EMERGENCY\""))
        assertTrue(raw.contains("\"EMERGENCY\""))
        assertFalse(raw.contains("\"hasHost\""))
        assertEquals(snapshot, defaultJson.decodeFromString(ClusterFleetSnapshot.serializer(), raw))
        assertEquals(snapshot, MultiPuckClusterCoordinator.encodeSnapshot(snapshot).let {
            MultiPuckClusterCoordinator.decodeFleetSnapshot(it)
        })

        // Compact Json (defaults omitted) still decodes to the same snapshot.
        val compact = Json.encodeToString(ClusterFleetSnapshot.serializer(), snapshot)
        assertEquals(snapshot, Json.decodeFromString(ClusterFleetSnapshot.serializer(), compact))
        val coordinatorDefaultEncoded = coordinator.encodeFleetSnapshot()
        assertEquals(snapshot, MultiPuckClusterCoordinator.decodeFleetSnapshot(coordinatorDefaultEncoded))
    }

    @Test
    fun snapshotJsonToleratesUnknownFieldsAndRejectsMalformedInput() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        coordinator.addHost(clock)
        val snapshot = coordinator.snapshot(clock.nowMs)
        val encoded = coordinator.encodeFleetSnapshot(snapshot)
        assertTrue(encoded.startsWith("{"))

        val withFutureField = encoded.replaceFirst("{", "{\"futureField\":{\"nested\":[1,2,3]},")
        val decoded = MultiPuckClusterCoordinator.decodeFleetSnapshot(withFutureField)
        assertEquals(snapshot, decoded)

        assertThrows(SerializationException::class.java) {
            MultiPuckClusterCoordinator.decodeFleetSnapshot("not-json")
        }
        assertThrows(SerializationException::class.java) {
            MultiPuckClusterCoordinator.decodeFleetSnapshot("{}")
        }
        assertThrows(SerializationException::class.java) {
            MultiPuckClusterCoordinator.decodeFleetSnapshot("")
        }
    }

    @Test
    fun commandsAndReceiptsAreSerializable() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        coordinator.addHost(clock)
        coordinator.addFollower(clock, id = "f1", lan = "192.168.1.11")
        val receipt = coordinator.broadcastSyncWorld(
            "world-neon",
            "https://worlds.bloodaura.dev/neon",
            atMs = clock.nowMs,
        )
        val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
        val encodedReceipt = json.encodeToString(ClusterBroadcastReceipt.serializer(), receipt)
        assertEquals(receipt, json.decodeFromString(ClusterBroadcastReceipt.serializer(), encodedReceipt))

        for (command in listOf(
            receipt.command,
            coordinator.broadcastSyncMode(AuraMode.SPATIAL_PARTY, atMs = 1_100L).command,
            coordinator.broadcastSyncDimming(3, auto = true, atMs = 1_200L).command,
            coordinator.broadcastKioskLock(true, atMs = 1_300L).command,
        )) {
            val encoded = json.encodeToString(ClusterBroadcastCommand.serializer(), command)
            assertEquals(command, json.decodeFromString(ClusterBroadcastCommand.serializer(), encoded))
            assertTrue(encoded.contains("\"type\":\"${command.type.name}\""))
        }
        val encodedDoor = json.encodeToString(ClusterBroadcastCommand.serializer(), receipt.command)
        assertTrue(encodedDoor.contains("\"type\":\"SYNC_WORLD\""))
        assertTrue(encodedDoor.contains("\"worldId\":\"world-neon\""))

        val receiptJson = json.encodeToString(ClusterBroadcastReceipt.serializer(), receipt)
        val decodedReceipt = json.decodeFromString(ClusterBroadcastReceipt.serializer(), receiptJson)
        assertEquals(receipt, decodedReceipt)
        assertEquals(1, decodedReceipt.deliveredCount)
        assertEquals(0, decodedReceipt.skippedOfflineCount)
    }

    // ── Direct command validation ───────────────────────────────────────────

    @Test
    fun broadcastCommandValidationAcceptsCoherentPayloadsAndRejectsMixedOnes() {
        val issuedAt = 5_000L
        val world = ClusterBroadcastCommand(
            commandId = "c-1",
            sequence = 1,
            type = ClusterBroadcastType.SYNC_WORLD,
            issuedByDeviceId = "host-1",
            issuedAtMs = issuedAt,
            expiresAtMs = 15_000L,
            worldId = "world-neon",
        )
        val worldWithUrl = world.copy(worldUrl = "bloodaura://world/neon")
        val mode = ClusterBroadcastCommand(
            commandId = "c-2",
            sequence = 2,
            type = ClusterBroadcastType.SYNC_MODE,
            issuedByDeviceId = "host-1",
            issuedAtMs = issuedAt,
            mode = AuraMode.IMAX_CINEMA,
        )
        val dimming = ClusterBroadcastCommand(
            commandId = "c-3",
            sequence = 3,
            type = ClusterBroadcastType.SYNC_DIMMING,
            issuedByDeviceId = "host-1",
            issuedAtMs = issuedAt,
            dimmingLevel = 5,
            dimmingAuto = true,
        )
        val kiosk = ClusterBroadcastCommand(
            commandId = "c-4",
            sequence = 4,
            type = ClusterBroadcastType.KIOSK_LOCK,
            issuedByDeviceId = "host-1",
            issuedAtMs = issuedAt,
            kioskLocked = true,
        )
        val valid = listOf(world, worldWithUrl, mode, dimming, kiosk, kiosk.copy(kioskLocked = false))
        valid.forEach { command ->
            assertTrue("${command.type} should be valid", command.isValid())
            command.validate()
        }

        val invalid = listOf(
            // Metadata.
            world.copy(commandId = ""),
            world.copy(commandId = "   "),
            world.copy(sequence = 0),
            world.copy(sequence = -1),
            world.copy(issuedByDeviceId = ""),
            world.copy(issuedAtMs = -1),
            world.copy(expiresAtMs = issuedAt - 1),
            // SYNC_WORLD payload.
            world.copy(worldId = null),
            world.copy(worldId = "   "),
            world.copy(worldId = "  world-neon"),
            world.copy(worldId = "w".repeat(129)),
            world.copy(worldId = "bad\nid"),
            world.copy(worldUrl = " "),
            world.copy(worldUrl = "https://x y"),
            world.copy(worldUrl = "https://x/".repeat(300)),
            world.copy(mode = AuraMode.FOCUS_POD),
            world.copy(dimmingLevel = 2),
            world.copy(dimmingAuto = true),
            world.copy(kioskLocked = true),
            // SYNC_MODE payload.
            mode.copy(mode = null),
            mode.copy(worldId = "world-neon"),
            mode.copy(worldUrl = "https://worlds.bloodaura.dev"),
            mode.copy(dimmingLevel = 2),
            mode.copy(dimmingAuto = true),
            mode.copy(kioskLocked = false),
            // SYNC_DIMMING payload.
            dimming.copy(dimmingLevel = null),
            dimming.copy(dimmingLevel = -1),
            dimming.copy(dimmingLevel = 6),
            dimming.copy(mode = AuraMode.FOCUS_POD),
            dimming.copy(worldId = "world-neon"),
            dimming.copy(kioskLocked = true),
            // KIOSK_LOCK payload.
            kiosk.copy(kioskLocked = null),
            kiosk.copy(mode = AuraMode.FOCUS_POD),
            kiosk.copy(worldId = "world-neon"),
            kiosk.copy(dimmingLevel = 2),
            kiosk.copy(dimmingAuto = true),
        )
        invalid.forEachIndexed { index, command ->
            assertFalse("invalid[$index] should be rejected: $command", command.isValid())
            assertThrowsIllegalArgument { command.validate() }
        }
    }

    // ── StateFlow & convenience behavior ────────────────────────────────────

    @Test
    fun stateFlowPublishesSnapshotsAcrossLifecycle() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        val initial = coordinator.fleetSnapshot.value
        assertEquals(0, initial.memberCount)
        assertEquals(0, initial.onlineCount)
        assertEquals(0, initial.offlineCount)
        assertEquals(0, initial.hostCount)
        assertEquals(0, initial.followerCount)
        assertEquals("demo-class", initial.clusterId)
        assertEquals(1_000L, initial.generatedAtMs)
        assertEquals(16, initial.maxMembers)
        assertEquals(0L, initial.lastCommandSequence)
        assertEquals(0, initial.batteryRollup.reportingCount)
        assertEquals(0, initial.thermalRollup.reportingCount)
        assertFalse(initial.hasHost)
        assertFalse(initial.isFleetFullyOnline)

        coordinator.addHost(clock)
        assertEquals(1, coordinator.fleetSnapshot.value.memberCount)
        assertEquals(1, coordinator.fleetSnapshot.value.onlineCount)
        assertEquals("host-1", coordinator.fleetSnapshot.value.hostDeviceId)

        coordinator.addFollower(clock, id = "f1", lan = "192.168.1.11")
        assertEquals(2, coordinator.fleetSnapshot.value.memberCount)

        clock.nowMs = 20_000L
        // No explicit refresh: snapshot() performs liveness sweep and publishes.
        val expired = coordinator.snapshot()
        assertEquals(2, expired.offlineCount)
        assertEquals(expired, coordinator.fleetSnapshot.value)
        assertEquals(20_000L, coordinator.fleetSnapshot.value.generatedAtMs)

        coordinator.heartbeat("host-1", atMs = clock.nowMs)
        assertEquals(1, coordinator.fleetSnapshot.value.onlineCount)
        assertEquals(1, coordinator.fleetSnapshot.value.offlineCount)

        val receipt = coordinator.broadcastSyncWorld("world-neon", atMs = clock.nowMs)
        assertEquals(1L, coordinator.fleetSnapshot.value.lastCommandSequence)
        assertEquals(0, coordinator.fleetSnapshot.value.totalPendingCommandCount)

        coordinator.heartbeat("f1", atMs = clock.nowMs)
        assertEquals(2, coordinator.fleetSnapshot.value.onlineCount)
        assertEquals(0, coordinator.fleetSnapshot.value.offlineCount)

        // A second broadcast reaches the now-online follower.
        val second = coordinator.broadcastSyncMode(AuraMode.FOCUS_POD, atMs = clock.nowMs)
        assertEquals(listOf("f1"), second.deliveredDeviceIds)
        assertEquals(1, coordinator.fleetSnapshot.value.totalPendingCommandCount)
        assertEquals(receipt.command, coordinator.commandHistory().first())
        assertEquals(second.command, coordinator.latestCommand())
    }

    @Test
    fun helperAccessorsReflectLiveState() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        coordinator.addHost(clock)
        coordinator.addFollower(clock, id = "f1", lan = "192.168.1.11")

        assertEquals(listOf("host-1", "f1"), coordinator.members(clock.nowMs).map { it.deviceId })
        assertNotNull(coordinator.member("f1", clock.nowMs))
        assertNotNull(coordinator.member(" f1 ", clock.nowMs))
        assertNull(coordinator.member("ghost", clock.nowMs))
        assertTrue(coordinator.commandHistory().isEmpty())
        assertNull(coordinator.latestCommand())
        assertNull(coordinator.command("missing"))
        assertTrue(coordinator.pendingCommands("host-1", clock.nowMs).isEmpty())
        assertTrue(coordinator.fleetSnapshot.value.members.isNotEmpty())

        clock.nowMs = 30_000L
        val members = coordinator.members()
        assertEquals(2, members.size)
        members.forEach { assertFalse(it.isOnline) }
        // Returned lists are defensive copies.
        val history = coordinator.commandHistory()
        assertTrue(history.isEmpty())
        val snapshot = coordinator.snapshot()
        assertEquals(2, snapshot.offlineCount)
        assertEquals(0, snapshot.onlineCount)
    }

    @Test
    fun sixteenHeadsetClassroomBroadcastRollUpAndRecovery() {
        val clock = MutableClock(1_000L)
        val coordinator = coordinator(clock)
        coordinator.addHost(clock, battery = 90, temperature = 32.0, thermal = ClusterThermalStatus.NOMINAL)
        for (i in 1..15) {
            coordinator.addFollower(
                clock,
                id = "puck-$i",
                lan = "10.20.30.${10 + i}",
                battery = 100 - i * 5, // 95, 90, ... 25
                charging = i % 3 == 0,
                temperature = 34.0 + i,
                thermal = when {
                    i >= 13 -> ClusterThermalStatus.SEVERE
                    i >= 7 -> ClusterThermalStatus.MODERATE
                    else -> ClusterThermalStatus.NOMINAL
                },
            )
        }
        assertEquals(16, coordinator.memberCount())
        assertEquals(16, coordinator.snapshot(clock.nowMs).onlineCount)

        // All followers miss two heartbeat windows except the host and puck-1.
        clock.nowMs = 1_000L + 15_001L
        coordinator.heartbeat("host-1", atMs = clock.nowMs)
        coordinator.heartbeat("puck-1", atMs = clock.nowMs)
        val partial = coordinator.snapshot()
        assertEquals(2, partial.onlineCount)
        assertEquals(14, partial.offlineCount)

        val receipt = coordinator.broadcastSyncWorld("world-arena", atMs = clock.nowMs)
        assertEquals(listOf("puck-1"), receipt.deliveredDeviceIds)
        assertEquals((2..15).map { "puck-$it" }, receipt.skippedOfflineDeviceIds)
        assertEquals(15, receipt.totalFollowerCount)
        assertEquals(1, partial.members.count { it.isOnline && it.role == ClusterRole.FOLLOWER })

        // Remaining followers check back in; only puck-1 drains the in-flight
        // command, while the rest need a fresh broadcast once online.
        for (i in 2..15) {
            coordinator.heartbeat("puck-$i", atMs = clock.nowMs)
        }
        coordinator.acknowledgeCommand("puck-1", receipt.command.commandId, atMs = clock.nowMs)
        assertEquals(0, coordinator.member("puck-1", clock.nowMs)!!.pendingCommandCount)
        assertEquals(1L, coordinator.member("puck-1", clock.nowMs)!!.lastAppliedCommandSequence)

        val secondReceipt = coordinator.broadcastSyncWorld("world-arena", atMs = clock.nowMs)
        assertEquals((1..15).map { "puck-$it" }, secondReceipt.deliveredDeviceIds)
        assertTrue(secondReceipt.skippedOfflineDeviceIds.isEmpty())
        assertEquals(2L, secondReceipt.command.sequence)

        for (i in 1..15) {
            coordinator.acknowledgeCommand("puck-$i", secondReceipt.command.commandId, atMs = clock.nowMs)
        }
        val recovered = coordinator.snapshot()
        assertEquals(16, recovered.onlineCount)
        assertEquals(0, recovered.offlineCount)
        assertEquals(0, recovered.totalPendingCommandCount)
        recovered.members.filter { it.role == ClusterRole.FOLLOWER }.forEach { follower ->
            assertEquals("world-arena", follower.activeWorldId)
            assertEquals(2L, follower.lastAppliedCommandSequence)
        }
        assertTrue(recovered.isFleetFullyOnline)
    }
}
