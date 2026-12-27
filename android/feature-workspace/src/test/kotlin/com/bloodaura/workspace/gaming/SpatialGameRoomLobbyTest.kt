package com.bloodaura.workspace.gaming

import com.bloodaura.core.protocol.AuraJson
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SpatialGameRoomLobbyTest {

    private companion object {
        const val PIN = "482913"
    }

    private var now: Long = 1_000L

    // ── Helpers ─────────────────────────────────────────────────────────────

    private fun newLobby(
        world: GameRoomWorld = GameRoomWorldCatalog.AURA_TABLETOP,
        pin: String? = PIN,
        seed: Int = 7,
        lockoutMs: Long = SpatialGameRoomLobby.DEFAULT_LOCKOUT_DURATION_MS,
        countdownMs: Long = world.countdownSeconds * 1_000L,
    ): SpatialGameRoomLobby = SpatialGameRoomLobby(
        world = world,
        initialJoinCode = pin,
        clock = { now },
        random = Random(seed),
        lockoutDurationMs = lockoutMs,
        countdownDurationMs = countdownMs,
    )

    private fun SpatialGameRoomLobby.joinOk(
        id: String,
        role: LobbyRole = LobbyRole.PLAYER,
        pin: String = PIN,
        at: Long = now,
        autoSpectator: Boolean = false,
        requesterId: String = id,
    ): LobbyMember {
        val result = join(
            pin = pin,
            memberId = id,
            displayName = id.replaceFirstChar { it.uppercase() },
            role = role,
            autoSpectator = autoSpectator,
            requesterId = requesterId,
            now = at,
        )
        assertTrue("expected Accepted for $id but was $result", result is LobbyJoinResult.Accepted)
        return (result as LobbyJoinResult.Accepted).member
    }

    private fun SpatialGameRoomLobby.seatTwoReady(
        first: String = "alice",
        second: String = "bob",
    ): Pair<String, String> {
        joinOk(first, at = now)
        joinOk(second, at = now)
        assertTrue(setReady(first, true, now))
        assertTrue(setReady(second, true, now))
        return first to second
    }

    private fun SpatialGameRoomLobby.failPin(requesterId: String, attempts: Int, at: Long = now) {
        repeat(attempts) {
            verifyJoinCode(requesterId, "000000", at)
        }
    }

    // ── World catalog ───────────────────────────────────────────────────────

    @Test
    fun worldCatalogContainsAllBloodXrWorlds() {
        val ids = GameRoomWorldCatalog.ALL.map { it.id }
        assertEquals(
            listOf(
                "aura-tabletop",
                "aura-pulse",
                "aura-beats",
                "aura-earth",
                "aura-synth",
                "aura-studio3d",
                "aura-cyberdeck",
            ),
            ids,
        )
        assertTrue(ids.all { SpatialGameRoomLobby.isValidJoinCode(PIN) })
    }

    @Test
    fun worldCatalogFindIsCaseInsensitiveAndTrims() {
        assertEquals("aura-tabletop", GameRoomWorldCatalog.find("  AURA-TABLETOP ")?.id)
        assertEquals("aura-cyberdeck", GameRoomWorldCatalog.find("Aura-Cyberdeck")?.id)
        assertNull(GameRoomWorldCatalog.find("aura-unknown"))
    }

    @Test
    fun worldCatalogResolveFallsBackToCustomWorld() {
        val resolved = GameRoomWorldCatalog.resolve("  Aura-MyWorld  ")
        assertEquals("aura-myworld", resolved.id)
        assertEquals("Aura-MyWorld", resolved.displayName)
        assertTrue(resolved.maxPlayers >= 1)
    }

    @Test
    fun worldNormalizationClampsBoundsAndIdentifiers() {
        val raw = GameRoomWorld(
            id = "  AURA-TEST ",
            displayName = "  ",
            maxPlayers = 999,
            maxSpectators = -4,
            minPlayersToLaunch = 999,
            countdownSeconds = -10,
            description = "  desc  ",
        )
        val normalized = raw.normalized()
        assertEquals("aura-test", normalized.id)
        assertEquals("aura-test", normalized.displayName)
        assertEquals(SpatialGameRoomLobby.MAX_PLAYERS_CAPACITY, normalized.maxPlayers)
        assertEquals(0, normalized.maxSpectators)
        assertEquals(SpatialGameRoomLobby.MAX_PLAYERS_CAPACITY, normalized.minPlayersToLaunch)
        assertEquals(0, normalized.countdownSeconds)
        assertEquals("desc", normalized.description)
    }

    // ── Join code generation ────────────────────────────────────────────────

    @Test
    fun joinCodeIsAlwaysSixDigits() {
        val lobby = newLobby(pin = PIN)
        assertEquals(PIN, lobby.current.joinCode)
        assertTrue(SpatialGameRoomLobby.isValidJoinCode(lobby.current.joinCode))
        assertFalse(SpatialGameRoomLobby.isValidJoinCode("12345"))
        assertFalse(SpatialGameRoomLobby.isValidJoinCode("1234567"))
        assertFalse(SpatialGameRoomLobby.isValidJoinCode("12a456"))
    }

    @Test
    fun generatedJoinCodeIsDeterministicForSameSeed() {
        val a = newLobby(pin = null, seed = 42)
        val b = newLobby(pin = null, seed = 42)
        assertEquals(a.current.joinCode, b.current.joinCode)
        assertTrue(SpatialGameRoomLobby.isValidJoinCode(a.current.joinCode))
    }

    @Test
    fun generatedJoinCodesVaryAcrossSeeds() {
        val codes = (0..9).map { newLobby(pin = null, seed = it).current.joinCode }.toSet()
        assertTrue(codes.size > 1)
        assertTrue(codes.all { SpatialGameRoomLobby.isValidJoinCode(it) })
    }

    @Test
    fun invalidInitialJoinCodeIsRejected() {
        val error = runCatching { SpatialGameRoomLobby(initialJoinCode = "12ab") }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun regenerateJoinCodeReplacesPinAndClearsLockouts() {
        val lobby = newLobby()
        lobby.failPin("device-1", 4)
        assertNotNull(lobby.current.pinLockouts["device-1"])
        val oldCode = lobby.current.joinCode
        now = 5_000L
        val newCode = lobby.regenerateJoinCode(now)
        assertTrue(SpatialGameRoomLobby.isValidJoinCode(newCode))
        assertNotEquals(oldCode, newCode)
        assertEquals(newCode, lobby.current.joinCode)
        assertEquals(now, lobby.current.joinCodeIssuedAtMs)
        assertTrue(lobby.current.pinLockouts.isEmpty())
        assertEquals(PinCheckResult.Invalid(4), lobby.verifyJoinCode("device-1", oldCode, now))
        assertEquals(PinCheckResult.Verified, lobby.verifyJoinCode("device-1", newCode, now))
    }

    @Test
    fun regenerateJoinCodeEscapesStuckRandomGenerator() {
        val stuck = object : Random() {
            override fun nextBits(bitCount: Int): Int = 0
        }
        val lobby = SpatialGameRoomLobby(
            initialJoinCode = "000000",
            clock = { now },
            random = stuck,
        )
        val code = lobby.regenerateJoinCode(now)
        assertEquals("000001", code)
        assertNotEquals("000000", code)
    }

    // ── PIN verification + brute-force lockout ──────────────────────────────

    @Test
    fun verifyJoinCodeAcceptsMatchingPin() {
        val lobby = newLobby()
        assertEquals(PinCheckResult.Verified, lobby.verifyJoinCode("device-1", PIN, now))
        assertEquals(PinCheckResult.Verified, lobby.verifyJoinCode("device-1", "  $PIN  ", now))
        assertTrue(lobby.current.pinLockouts.isEmpty())
    }

    @Test
    fun verifyJoinCodeDecrementsRemainingAttempts() {
        val lobby = newLobby()
        assertEquals(PinCheckResult.Invalid(4), lobby.verifyJoinCode("device-1", "111111", now))
        assertEquals(PinCheckResult.Invalid(3), lobby.verifyJoinCode("device-1", "222222", now))
        assertEquals(PinCheckResult.Invalid(2), lobby.verifyJoinCode("device-1", "333333", now))
        assertEquals(PinCheckResult.Invalid(1), lobby.verifyJoinCode("device-1", "444444", now))
        assertEquals(4, lobby.current.pinLockouts["device-1"]?.failedAttempts)
        assertFalse(lobby.current.isPinLocked("device-1", now))
    }

    @Test
    fun fifthBadAttemptLocksOutRequester() {
        val lobby = newLobby(lockoutMs = 30_000L)
        lobby.failPin("device-1", 4)
        val result = lobby.verifyJoinCode("device-1", "999999", now)
        assertEquals(PinCheckResult.LockedOut(31_000L, 30_000L), result)
        assertTrue(lobby.current.isPinLocked("device-1", now))
        val lockout = lobby.current.pinLockouts.getValue("device-1")
        assertEquals(5, lockout.failedAttempts)
        assertEquals(31_000L, lockout.lockedUntilMs)
    }

    @Test
    fun lockedOutRequesterRejectedEvenWithCorrectPin() {
        val lobby = newLobby(lockoutMs = 30_000L)
        lobby.failPin("device-1", 5)
        now = 6_000L
        assertEquals(
            PinCheckResult.LockedOut(31_000L, 25_000L),
            lobby.verifyJoinCode("device-1", PIN, now),
        )
        now = 30_999L
        assertEquals(
            PinCheckResult.LockedOut(31_000L, 1L),
            lobby.verifyJoinCode("device-1", PIN, now),
        )
    }

    @Test
    fun lockoutExpiresAtConfiguredBoundary() {
        val lobby = newLobby(lockoutMs = 10_000L)
        lobby.failPin("device-1", 5)
        now = 11_000L
        assertEquals(PinCheckResult.Verified, lobby.verifyJoinCode("device-1", PIN, now))
        assertNull(lobby.current.pinLockouts["device-1"])
        assertFalse(lobby.current.isPinLocked("device-1", now))
    }

    @Test
    fun wrongPinAfterLockoutExpiryStartsFreshBudget() {
        val lobby = newLobby(lockoutMs = 10_000L)
        lobby.failPin("device-1", 5)
        now = 11_000L
        assertEquals(PinCheckResult.Invalid(4), lobby.verifyJoinCode("device-1", "000000", now))
        assertEquals(1, lobby.current.pinLockouts["device-1"]?.failedAttempts)
        assertEquals(0L, lobby.current.pinLockouts["device-1"]?.lockedUntilMs)
        now = 11_001L
        assertEquals(PinCheckResult.Invalid(3), lobby.verifyJoinCode("device-1", "000000", now))
    }

    @Test
    fun lockoutIsIsolatedPerRequester() {
        val lobby = newLobby()
        lobby.failPin("device-1", 5)
        assertTrue(lobby.current.isPinLocked("device-1", now))
        assertEquals(PinCheckResult.Verified, lobby.verifyJoinCode("device-2", PIN, now))
        assertEquals(PinCheckResult.Invalid(4), lobby.verifyJoinCode("device-2", "000001", now))
        assertEquals(PinCheckResult.Invalid(4), lobby.verifyJoinCode("device-3", "000001", now))
    }

    @Test
    fun successfulVerificationResetsFailureCount() {
        val lobby = newLobby()
        lobby.verifyJoinCode("device-1", "111111", now)
        lobby.verifyJoinCode("device-1", "222222", now)
        lobby.verifyJoinCode("device-1", "333333", now)
        assertEquals(PinCheckResult.Verified, lobby.verifyJoinCode("device-1", PIN, now))
        assertNull(lobby.current.pinLockouts["device-1"])
        assertEquals(PinCheckResult.Invalid(4), lobby.verifyJoinCode("device-1", "444444", now))
    }

    @Test
    fun blankRequesterFallsBackToAnonymousKey() {
        val lobby = newLobby()
        lobby.failPin("  ", 5)
        assertTrue(lobby.current.pinLockouts.containsKey("anonymous"))
        assertEquals(
            PinCheckResult.LockedOut(now + 30_000L, 30_000L),
            lobby.verifyJoinCode("anonymous", PIN, now),
        )
    }

    // ── Joining + slots ─────────────────────────────────────────────────────

    @Test
    fun firstPlayerJoiningBecomesHost() {
        val lobby = newLobby()
        val member = lobby.joinOk("alice", at = 1_500L)
        assertEquals("alice", lobby.current.hostId)
        assertTrue(lobby.current.isHost("alice"))
        assertEquals(LobbyRole.PLAYER, member.role)
        assertEquals(0, member.slot)
        assertFalse(member.ready)
        assertEquals(1_500L, member.joinedAtMs)
        assertEquals(1, lobby.current.playerCount)
        assertEquals(0, lobby.current.hostMigrationCount)
        assertNull(lobby.current.lastHostMigration)
    }

    @Test
    fun spectatorJoiningEmptyLobbyDoesNotBecomeHost() {
        val lobby = newLobby()
        val spectator = lobby.joinOk("spec", role = LobbyRole.SPECTATOR)
        assertNull(lobby.current.hostId)
        assertTrue(spectator.isSpectator)
        assertEquals(0, spectator.slot)
        assertEquals(1, lobby.current.spectatorCount)
        assertEquals(0, lobby.current.playerCount)
    }

    @Test
    fun firstPlayerJoiningAfterSpectatorBecomesHost() {
        val lobby = newLobby()
        lobby.joinOk("spec", role = LobbyRole.SPECTATOR)
        lobby.joinOk("alice")
        assertEquals("alice", lobby.current.hostId)
        assertFalse(lobby.current.isHost("spec"))
        assertEquals(1, lobby.current.playerCount)
        assertEquals(1, lobby.current.spectators.size)
    }

    @Test
    fun joinRejectsWrongPinWithoutAddingMember() {
        val lobby = newLobby()
        val result = lobby.join("000000", "alice", "Alice", now = now)
        assertEquals(LobbyJoinResult.InvalidPin(4), result)
        assertTrue(lobby.current.members.isEmpty())
        assertNull(lobby.current.hostId)
    }

    @Test
    fun joinMapsFifthBadAttemptToLockout() {
        val lobby = newLobby(lockoutMs = 15_000L)
        repeat(4) { index ->
            assertEquals(
                LobbyJoinResult.InvalidPin(4 - index),
                lobby.join("000000", "alice", "Alice", now = now),
            )
        }
        val fifth = lobby.join("000000", "alice", "Alice", now = now)
        assertEquals(LobbyJoinResult.LockedOut(now + 15_000L, 15_000L), fifth)
        val correctWhileLocked = lobby.join(PIN, "alice", "Alice", requesterId = "alice", now = now)
        assertEquals(LobbyJoinResult.LockedOut(now + 15_000L, 15_000L), correctWhileLocked)
        assertTrue(lobby.current.members.isEmpty())
    }

    @Test
    fun joinUsesSeparateRequesterIdentityForLockout() {
        val lobby = newLobby()
        repeat(4) {
            lobby.join("000000", "alice", "Alice", requesterId = "device-a", now = now)
        }
        val locked = lobby.join("000000", "alice", "Alice", requesterId = "device-a", now = now)
        assertTrue(locked is LobbyJoinResult.LockedOut)
        // A different device with the correct PIN is not locked out.
        val ok = lobby.join(PIN, "alice", "Alice", requesterId = "device-b", now = now)
        assertTrue(ok is LobbyJoinResult.Accepted)
    }

    @Test
    fun joinRejectsInvalidIdentifiersAndDuplicates() {
        val lobby = newLobby()
        assertEquals(LobbyJoinResult.Rejected("missing-member-id"), lobby.join(PIN, "  ", "Alice", now = now))
        lobby.joinOk("alice")
        assertEquals(LobbyJoinResult.Rejected("already-joined"), lobby.join(PIN, "alice", "Other", now = now))
        assertEquals(
            LobbyJoinResult.Rejected("already-joined"),
            lobby.join(PIN, " alice ", "Other", now = now),
        )
    }

    @Test
    fun joinTrimsAndTruncatesIdentityFields() {
        val lobby = newLobby()
        val result = lobby.join(
            pin = PIN,
            memberId = "  alice  ",
            displayName = "  " + "A".repeat(40) + "  ",
            now = now,
        )
        assertTrue(result is LobbyJoinResult.Accepted)
        val member = (result as LobbyJoinResult.Accepted).member
        assertEquals("alice", member.id)
        assertEquals(SpatialGameRoomLobby.MAX_DISPLAY_NAME_LENGTH, member.displayName.length)
        assertTrue(member.displayName.all { it == 'A' })
    }

    @Test
    fun joinFallsBackToMemberIdForBlankDisplayName() {
        val lobby = newLobby()
        val result = lobby.join(PIN, "alice", "   ", now = now)
        val member = (result as LobbyJoinResult.Accepted).member
        assertEquals("alice", member.displayName)
    }

    @Test
    fun playerCapacityIsEnforcedAndAutoSpectatorFallsBack() {
        val lobby = newLobby(world = GameRoomWorldCatalog.AURA_CYBERDECK)
        lobby.joinOk("p1")
        lobby.joinOk("p2")
        val full = lobby.join(PIN, "p3", "P3", role = LobbyRole.PLAYER, now = now)
        assertEquals(LobbyJoinResult.SlotUnavailable(LobbyRole.PLAYER), full)

        val auto = lobby.join(
            pin = PIN,
            memberId = "p3",
            displayName = "P3",
            role = LobbyRole.PLAYER,
            autoSpectator = true,
            now = now,
        )
        assertTrue(auto is LobbyJoinResult.Accepted)
        val member = (auto as LobbyJoinResult.Accepted).member
        assertEquals(LobbyRole.SPECTATOR, member.role)
        assertEquals(0, member.slot)
        assertEquals(2, lobby.current.playerCount)
        assertEquals(1, lobby.current.spectatorCount)
    }

    @Test
    fun spectatorCapacityIsEnforcedAndSlotsAreReused() {
        val lobby = newLobby(world = GameRoomWorldCatalog.AURA_TABLETOP)
        val s1 = lobby.joinOk("s1", role = LobbyRole.SPECTATOR)
        val s2 = lobby.joinOk("s2", role = LobbyRole.SPECTATOR)
        assertEquals(0, s1.slot)
        assertEquals(1, s2.slot)
        assertEquals(
            LobbyJoinResult.SlotUnavailable(LobbyRole.SPECTATOR),
            lobby.join(PIN, "s3", "S3", role = LobbyRole.SPECTATOR, now = now),
        )
        assertTrue(lobby.disconnect("s1", now))
        val s3 = lobby.joinOk("s3", role = LobbyRole.SPECTATOR)
        assertEquals(0, s3.slot)
        assertEquals(2, lobby.current.spectatorCount)
    }

    @Test
    fun playerSlotsAreReusedLowestFirst() {
        val lobby = newLobby(world = GameRoomWorldCatalog.AURA_TABLETOP)
        lobby.joinOk("p1")
        lobby.joinOk("p2")
        lobby.joinOk("p3")
        lobby.joinOk("p4")
        assertEquals(listOf(0, 1, 2, 3), lobby.current.players.map { it.slot })
        assertTrue(lobby.disconnect("p2", now))
        val p5 = lobby.joinOk("p5")
        assertEquals(1, p5.slot)
        assertEquals(listOf("p1", "p5", "p3", "p4"), lobby.current.players.sortedBy { it.slot }.map { it.id })
    }

    @Test
    fun joinAsSpectatorUsesSpectatorRole() {
        val lobby = newLobby()
        val result = lobby.joinAsSpectator(PIN, "spec", "Spec", now = now)
        assertTrue(result is LobbyJoinResult.Accepted)
        assertEquals(LobbyRole.SPECTATOR, (result as LobbyJoinResult.Accepted).member.role)
    }

    @Test
    fun joinIsRejectedDuringCountdownAndInGame() {
        val lobby = newLobby()
        lobby.seatTwoReady()
        assertTrue(lobby.startCountdown("alice", now))
        assertEquals(
            LobbyJoinResult.Rejected("lobby-in-progress"),
            lobby.join(PIN, "carol", "Carol", now = now),
        )
        lobby.tick(now + 5_000L)
        assertEquals(LobbyPhase.IN_GAME, lobby.current.phase)
        assertEquals(
            LobbyJoinResult.Rejected("lobby-in-progress"),
            lobby.joinAsSpectator(PIN, "spec", "Spec", now = now),
        )
        assertTrue(lobby.finishMatch(now + 6_000L))
    }

    @Test
    fun joinIsAllowedInPostMatch() {
        val lobby = newLobby()
        lobby.seatTwoReady()
        lobby.startCountdown("alice", now)
        lobby.tick(now + 5_000L)
        assertTrue(lobby.finishMatch(now + 6_000L, winnerId = "alice"))
        assertEquals(LobbyPhase.POST_MATCH, lobby.current.phase)
        val member = lobby.joinOk("carol", at = now + 7_000L)
        assertEquals(LobbyRole.PLAYER, member.role)
        assertFalse(lobby.current.isHost("carol"))
    }

    // ── Ready-up + spectator role switching ─────────────────────────────────

    @Test
    fun toggleReadyFlipsPlayerState() {
        val lobby = newLobby()
        lobby.joinOk("alice")
        lobby.joinOk("bob")
        assertEquals(true, lobby.toggleReady("alice", now))
        assertTrue(lobby.current.member("alice")!!.ready)
        assertEquals(1, lobby.current.readyPlayerCount)
        assertEquals(false, lobby.toggleReady("alice", now))
        assertFalse(lobby.current.member("alice")!!.ready)
        assertEquals(0, lobby.current.readyPlayerCount)
    }

    @Test
    fun toggleReadyRejectsSpectatorsAndUnknownMembers() {
        val lobby = newLobby()
        lobby.joinOk("alice")
        lobby.joinOk("spec", role = LobbyRole.SPECTATOR)
        assertNull(lobby.toggleReady("spec", now))
        assertNull(lobby.toggleReady("ghost", now))
        assertFalse(lobby.setReady("spec", true, now))
        assertFalse(lobby.setReady("ghost", true, now))
        assertFalse(lobby.current.member("spec")!!.ready)
    }

    @Test
    fun setReadyIsIdempotentAndReportsSuccess() {
        val lobby = newLobby()
        lobby.joinOk("alice")
        assertTrue(lobby.setReady("alice", false, now))
        val revisionBefore = lobby.current.revision
        assertTrue(lobby.setReady("alice", false, now))
        assertEquals(revisionBefore, lobby.current.revision)
        assertTrue(lobby.setReady("alice", true, now))
        assertTrue(lobby.current.member("alice")!!.ready)
    }

    @Test
    fun readyRulesComputeCanStartCountdown() {
        val lobby = newLobby()
        assertFalse(lobby.current.canStartCountdown)
        lobby.joinOk("alice")
        assertFalse(lobby.current.canStartCountdown)
        assertFalse(lobby.current.allPlayersReady)
        assertTrue(lobby.setReady("alice", true, now))
        assertTrue(lobby.current.allPlayersReady)
        assertFalse(lobby.current.canStartCountdown) // needs 2 players
        lobby.joinOk("bob")
        assertFalse(lobby.current.canStartCountdown)
        assertEquals(1, lobby.current.readyPlayerCount)
        assertTrue(lobby.setReady("bob", true, now))
        assertTrue(lobby.current.canStartCountdown)
    }

    @Test
    fun spectatorReadinessDoesNotBlockCountdown() {
        val lobby = newLobby()
        lobby.seatTwoReady()
        lobby.joinOk("spec", role = LobbyRole.SPECTATOR)
        assertFalse(lobby.current.member("spec")!!.ready)
        assertTrue(lobby.startCountdown("alice", now))
        assertEquals(LobbyPhase.COUNTDOWN, lobby.current.phase)
    }

    @Test
    fun unreadyDuringCountdownCancelsBackToOpen() {
        val lobby = newLobby()
        lobby.seatTwoReady()
        assertTrue(lobby.startCountdown("alice", now))
        assertTrue(lobby.setReady("bob", false, now))
        assertEquals(LobbyPhase.OPEN, lobby.current.phase)
        assertNull(lobby.current.countdownStartedAtMs)
        assertNull(lobby.current.countdownEndsAtMs)
        assertFalse(lobby.current.member("bob")!!.ready)
        assertEquals(true, lobby.toggleReady("bob", now))
        assertTrue(lobby.current.member("bob")!!.ready)
    }

    @Test
    fun readyToggleDuringCountdownReturnsNewValueAndCancels() {
        val lobby = newLobby()
        lobby.seatTwoReady()
        lobby.startCountdown("alice", now)
        assertEquals(false, lobby.toggleReady("alice", now))
        assertEquals(LobbyPhase.OPEN, lobby.current.phase)
        assertNull(lobby.current.countdownEndsAtMs)
    }

    @Test
    fun toggleReadyDisallowedDuringInGameAndPostMatch() {
        val lobby = newLobby()
        lobby.seatTwoReady()
        lobby.startCountdown("alice", now)
        lobby.tick(now + 5_000L)
        assertNull(lobby.toggleReady("alice", now + 5_000L))
        assertFalse(lobby.setReady("alice", false, now + 5_000L))
        lobby.finishMatch(now + 6_000L)
        assertNull(lobby.toggleReady("alice", now + 6_000L))
        assertFalse(lobby.setReady("alice", true, now + 6_000L))
    }

    @Test
    fun spectatorCanSwitchToPlayerWhenSlotAvailable() {
        val lobby = newLobby()
        lobby.joinOk("alice")
        lobby.joinOk("spec", role = LobbyRole.SPECTATOR)
        assertTrue(lobby.switchToPlayer("spec", now))
        val member = lobby.current.member("spec")!!
        assertEquals(LobbyRole.PLAYER, member.role)
        assertEquals(1, member.slot)
        assertFalse(member.ready)
        assertEquals(2, lobby.current.playerCount)
        assertEquals(0, lobby.current.spectatorCount)
    }

    @Test
    fun spectatorCannotSwitchToPlayerWhenPlayersFull() {
        val lobby = newLobby(world = GameRoomWorldCatalog.AURA_CYBERDECK)
        lobby.joinOk("p1")
        lobby.joinOk("spec", role = LobbyRole.SPECTATOR)
        lobby.joinOk("p2")
        assertFalse(lobby.switchToPlayer("spec", now))
        assertEquals(LobbyRole.SPECTATOR, lobby.current.member("spec")!!.role)
    }

    @Test
    fun playerCanSwitchToSpectatorAndReadyResets() {
        val lobby = newLobby()
        lobby.joinOk("alice")
        lobby.joinOk("bob")
        lobby.setReady("bob", true, now)
        assertTrue(lobby.switchToSpectator("bob", now))
        val member = lobby.current.member("bob")!!
        assertEquals(LobbyRole.SPECTATOR, member.role)
        assertEquals(0, member.slot)
        assertFalse(member.ready)
        assertTrue(lobby.current.isHost("alice"))
    }

    @Test
    fun playerCannotSwitchToSpectatorWhenSpectatorsFull() {
        val lobby = newLobby(world = GameRoomWorldCatalog.AURA_CYBERDECK)
        lobby.joinOk("p1")
        lobby.joinOk("p2")
        lobby.joinOk("s1", role = LobbyRole.SPECTATOR)
        lobby.joinOk("s2", role = LobbyRole.SPECTATOR)
        assertFalse(lobby.switchToSpectator("p2", now))
        assertEquals(LobbyRole.PLAYER, lobby.current.member("p2")!!.role)
    }

    @Test
    fun hostSwitchingToSpectatorTriggersDeterministicMigration() {
        val lobby = newLobby()
        lobby.joinOk("alice", at = 1_000L)
        lobby.joinOk("bob", at = 1_000L)
        lobby.joinOk("carol", at = 1_000L)
        assertTrue(lobby.switchToSpectator("alice", now))
        assertEquals("bob", lobby.current.hostId)
        assertEquals(LobbyRole.SPECTATOR, lobby.current.member("alice")!!.role)
        assertEquals(1, lobby.current.hostMigrationCount)
        assertEquals("alice", lobby.current.lastHostMigration?.previousHostId)
        assertEquals("bob", lobby.current.lastHostMigration?.newHostId)
        assertNull(lobby.current.lastHostMigration?.promotedSpectatorId)
    }

    @Test
    fun loneHostSwitchingToSpectatorLeavesNoHost() {
        val lobby = newLobby()
        lobby.joinOk("alice")
        assertTrue(lobby.switchToSpectator("alice", now))
        assertNull(lobby.current.hostId)
        assertEquals(0, lobby.current.playerCount)
        assertEquals(1, lobby.current.spectatorCount)
        assertTrue(lobby.switchToPlayer("alice", now))
        assertEquals("alice", lobby.current.hostId)
    }

    @Test
    fun roleSwitchingIsBlockedDuringCountdownAndGame() {
        val lobby = newLobby()
        lobby.seatTwoReady()
        lobby.joinOk("spec", role = LobbyRole.SPECTATOR)
        lobby.startCountdown("alice", now)
        assertFalse(lobby.switchToSpectator("bob", now))
        assertFalse(lobby.switchToPlayer("spec", now))
        lobby.tick(now + 5_000L)
        assertFalse(lobby.switchToSpectator("bob", now + 5_000L))
        assertTrue(lobby.finishMatch(now + 6_000L))
        assertTrue(lobby.switchToSpectator("bob", now + 6_000L))
    }

    // ── Host migration + disconnect ─────────────────────────────────────────

    @Test
    fun disconnectNonHostKeepsHost() {
        val lobby = newLobby()
        lobby.joinOk("alice")
        lobby.joinOk("bob")
        assertTrue(lobby.disconnect("bob", now))
        assertEquals("alice", lobby.current.hostId)
        assertEquals(0, lobby.current.hostMigrationCount)
        assertNull(lobby.current.lastHostMigration)
        assertFalse(lobby.disconnect("bob", now))
    }

    @Test
    fun hostDisconnectMigratesToEarliestJoinedPlayer() {
        val lobby = newLobby()
        lobby.joinOk("alice", at = 1_000L)
        lobby.joinOk("carol", at = 2_000L)
        lobby.joinOk("bob", at = 1_500L)
        now = 3_000L
        assertTrue(lobby.disconnect("alice", now))
        assertEquals("bob", lobby.current.hostId)
        assertEquals(1, lobby.current.hostMigrationCount)
        assertEquals(
            HostMigrationEvent(3_000L, "alice", "bob", null),
            lobby.current.lastHostMigration,
        )
        assertEquals(2, lobby.current.playerCount)
        assertFalse(lobby.current.isHost("alice"))
        assertFalse(lobby.current.isHost("carol"))
    }

    @Test
    fun hostMigrationTieBreaksByMemberId() {
        val lobby = newLobby()
        lobby.joinOk("host", at = 1_000L)
        lobby.joinOk("zoe", at = 1_000L)
        lobby.joinOk("amy", at = 1_000L)
        assertTrue(lobby.disconnect("host", now))
        assertEquals("amy", lobby.current.hostId)
        assertTrue(lobby.disconnect("amy", now))
        assertEquals("zoe", lobby.current.hostId)
    }

    @Test
    fun leavingPromotesEarliestSpectatorWhenNoPlayersRemain() {
        val lobby = newLobby()
        lobby.joinOk("alice", at = 1_000L)
        lobby.joinOk("spec-late", role = LobbyRole.SPECTATOR, at = 3_000L)
        lobby.joinOk("spec-early", role = LobbyRole.SPECTATOR, at = 2_000L)
        now = 4_000L
        assertTrue(lobby.leave("alice", now))
        val newHost = lobby.current.hostId
        assertEquals("spec-early", newHost)
        val promoted = lobby.current.member("spec-early")!!
        assertEquals(LobbyRole.PLAYER, promoted.role)
        assertEquals(0, promoted.slot)
        assertFalse(promoted.ready)
        assertEquals(1, lobby.current.playerCount)
        assertEquals(1, lobby.current.spectatorCount)
        assertEquals(1, lobby.current.hostMigrationCount)
        assertEquals(
            HostMigrationEvent(4_000L, "alice", "spec-early", "spec-early"),
            lobby.current.lastHostMigration,
        )
    }

    @Test
    fun disconnectLastMemberLeavesLobbyWithoutHost() {
        val lobby = newLobby()
        lobby.joinOk("alice")
        assertTrue(lobby.disconnect("alice", now))
        assertTrue(lobby.current.members.isEmpty())
        assertNull(lobby.current.hostId)
        assertEquals(1, lobby.current.hostMigrationCount)
        assertNull(lobby.current.lastHostMigration?.newHostId)
        assertNull(lobby.current.lastHostMigration?.promotedSpectatorId)
    }

    @Test
    fun hostDisconnectDuringCountdownCancelsWhenRequirementsLost() {
        val lobby = newLobby()
        lobby.seatTwoReady()
        assertTrue(lobby.startCountdown("alice", now))
        assertTrue(lobby.disconnect("alice", now + 1_000L))
        assertEquals("bob", lobby.current.hostId)
        assertEquals(LobbyPhase.OPEN, lobby.current.phase)
        assertNull(lobby.current.countdownStartedAtMs)
        assertNull(lobby.current.countdownEndsAtMs)
        assertEquals(1, lobby.current.readyPlayerCount)
    }

    @Test
    fun hostDisconnectDuringCountdownContinuesWhenRequirementsStillMet() {
        val lobby = newLobby(world = GameRoomWorldCatalog.AURA_EARTH)
        lobby.joinOk("alice", at = 1_000L)
        lobby.joinOk("bob", at = 1_100L)
        lobby.joinOk("carol", at = 1_200L)
        lobby.setReady("alice", true, now)
        lobby.setReady("bob", true, now)
        lobby.setReady("carol", true, now)
        now = 2_000L
        assertTrue(lobby.startCountdown("alice", now))
        val endsAt = lobby.current.countdownEndsAtMs
        assertTrue(lobby.disconnect("alice", now + 500L))
        assertEquals("bob", lobby.current.hostId)
        assertEquals(LobbyPhase.COUNTDOWN, lobby.current.phase)
        assertEquals(2_000L, lobby.current.countdownStartedAtMs)
        assertEquals(endsAt, lobby.current.countdownEndsAtMs)
        assertEquals(1, lobby.current.hostMigrationCount)
    }

    @Test
    fun hostDisconnectDuringInGameMigratesHostAndKeepsMatchRunning() {
        val lobby = newLobby()
        lobby.seatTwoReady()
        lobby.startCountdown("alice", now)
        val matchStart = now + 5_000L
        lobby.tick(matchStart)
        assertEquals(LobbyPhase.IN_GAME, lobby.current.phase)
        assertTrue(lobby.disconnect("alice", matchStart + 1_000L))
        assertEquals("bob", lobby.current.hostId)
        assertEquals(LobbyPhase.IN_GAME, lobby.current.phase)
        assertEquals(1, lobby.current.matchNumber)
        assertTrue(lobby.current.isHost("bob"))
    }

    @Test
    fun kickRequiresHostAndMigratesIfNeeded() {
        val lobby = newLobby()
        lobby.joinOk("alice")
        lobby.joinOk("bob")
        lobby.joinOk("carol")
        assertFalse(lobby.kick("bob", "carol", now))
        assertFalse(lobby.kick("alice", "alice", now))
        assertFalse(lobby.kick("alice", "ghost", now))
        assertTrue(lobby.kick("alice", "bob", now))
        assertNull(lobby.current.member("bob"))
        assertEquals("alice", lobby.current.hostId)
        assertEquals(0, lobby.current.hostMigrationCount)
        assertTrue(lobby.kick("alice", "carol", now))
        assertTrue(lobby.disconnect("alice", now))
    }

    @Test
    fun nonHostLeavingDuringCountdownRevalidatesRequirements() {
        val lobby = newLobby(world = GameRoomWorldCatalog.AURA_TABLETOP)
        lobby.seatTwoReady()
        assertTrue(lobby.startCountdown("alice", now))
        assertTrue(lobby.disconnect("bob", now + 100L))
        assertEquals("alice", lobby.current.hostId)
        assertEquals(0, lobby.current.hostMigrationCount)
        assertEquals(LobbyPhase.OPEN, lobby.current.phase)
        assertNull(lobby.current.countdownEndsAtMs)
        assertEquals(1, lobby.current.playerCount)
    }

    // ── Launch state machine ────────────────────────────────────────────────

    @Test
    fun startCountdownRequiresHostPhasePlayersAndReady() {
        val lobby = newLobby()
        assertFalse(lobby.startCountdown("alice", now))
        lobby.joinOk("alice")
        assertFalse(lobby.startCountdown("alice", now)) // minPlayers = 2
        lobby.joinOk("bob")
        assertFalse(lobby.startCountdown("alice", now)) // nobody ready
        lobby.setReady("alice", true, now)
        assertFalse(lobby.startCountdown("alice", now)) // bob not ready
        lobby.setReady("bob", true, now)
        assertFalse(lobby.startCountdown("bob", now)) // not host
        assertFalse(lobby.startCountdown("ghost", now))
        assertTrue(lobby.startCountdown("alice", now))
        assertEquals(LobbyPhase.COUNTDOWN, lobby.current.phase)
    }

    @Test
    fun startCountdownRecordsTimestamps() {
        now = 10_000L
        val lobby = newLobby()
        lobby.seatTwoReady()
        now = 12_000L
        assertTrue(lobby.startCountdown("alice", now))
        val state = lobby.current
        assertEquals(LobbyPhase.COUNTDOWN, state.phase)
        assertEquals(12_000L, state.countdownStartedAtMs)
        assertEquals(17_000L, state.countdownEndsAtMs)
        assertEquals(5_000L, state.countdownDurationMs)
        assertEquals(4_000L, state.remainingCountdownMs(13_000L))
        assertEquals(0L, state.remainingCountdownMs(20_000L))
        assertTrue(state.isCountingDown)
    }

    @Test
    fun startCountdownCannotBeCalledTwice() {
        val lobby = newLobby()
        lobby.seatTwoReady()
        assertTrue(lobby.startCountdown("alice", now))
        val revision = lobby.current.revision
        assertFalse(lobby.startCountdown("alice", now + 100L))
        assertEquals(revision, lobby.current.revision)
    }

    @Test
    fun tickBeforeCountdownEndKeepsCountdown() {
        val lobby = newLobby()
        lobby.seatTwoReady()
        lobby.startCountdown("alice", now)
        val revision = lobby.current.revision
        val state = lobby.tick(now + 4_999L)
        assertEquals(LobbyPhase.COUNTDOWN, state.phase)
        assertEquals(revision, state.revision)
        assertTrue(state.remainingCountdownMs(now + 4_999L) == 1L)
    }

    @Test
    fun tickAtCountdownEndEntersInGameStampedAtEndTime() {
        val lobby = newLobby()
        lobby.seatTwoReady()
        lobby.startCountdown("alice", now)
        val endsAt = lobby.current.countdownEndsAtMs!!
        val state = lobby.tick(endsAt)
        assertEquals(LobbyPhase.IN_GAME, state.phase)
        assertEquals(1, state.matchNumber)
        assertEquals(endsAt, state.matchStartedAtMs)
        assertNull(state.matchEndedAtMs)
        assertNull(state.winnerId)
        assertNull(state.countdownStartedAtMs)
        assertNull(state.countdownEndsAtMs)
        assertFalse(state.isCountingDown)
        assertEquals(0L, state.remainingCountdownMs(endsAt + 10L))
    }

    @Test
    fun tickLateStillStampsGameAtScheduledEnd() {
        val lobby = newLobby()
        lobby.seatTwoReady()
        lobby.startCountdown("alice", now)
        val endsAt = lobby.current.countdownEndsAtMs!!
        val state = lobby.tick(endsAt + 9_000L)
        assertEquals(LobbyPhase.IN_GAME, state.phase)
        assertEquals(endsAt, state.matchStartedAtMs)
    }

    @Test
    fun tickIsNoOpOutsideCountdown() {
        val lobby = newLobby()
        val revision = lobby.current.revision
        assertEquals(LobbyPhase.OPEN, lobby.tick(now + 100_000L).phase)
        assertEquals(revision, lobby.current.revision)

        lobby.seatTwoReady()
        lobby.startCountdown("alice", now)
        lobby.tick(now + 5_000L)
        val inGameRevision = lobby.current.revision
        assertEquals(LobbyPhase.IN_GAME, lobby.tick(now + 9_000L).phase)
        assertEquals(inGameRevision, lobby.current.revision)
    }

    @Test
    fun cancelCountdownRequiresHostAndResetsPhase() {
        val lobby = newLobby()
        lobby.seatTwoReady()
        assertFalse(lobby.cancelCountdown("alice", now)) // not in countdown
        lobby.startCountdown("alice", now)
        assertFalse(lobby.cancelCountdown("bob", now))
        assertTrue(lobby.cancelCountdown("alice", now + 1_000L))
        val state = lobby.current
        assertEquals(LobbyPhase.OPEN, state.phase)
        assertNull(state.countdownStartedAtMs)
        assertNull(state.countdownEndsAtMs)
        assertTrue(state.allPlayersReady)
        assertTrue(lobby.startCountdown("alice", now + 2_000L))
    }

    @Test
    fun launchNowSkipsRemainingCountdown() {
        val lobby = newLobby()
        lobby.seatTwoReady()
        assertFalse(lobby.launchNow("alice", now)) // not counting down
        lobby.startCountdown("alice", now)
        assertFalse(lobby.launchNow("bob", now + 1_000L))
        now = 3_500L
        assertTrue(lobby.launchNow("alice", now))
        val state = lobby.current
        assertEquals(LobbyPhase.IN_GAME, state.phase)
        assertEquals(now, state.matchStartedAtMs)
        assertEquals(1, state.matchNumber)
        assertNull(state.countdownEndsAtMs)
    }

    @Test
    fun zeroDurationCountdownLaunchesImmediately() {
        val lobby = newLobby(countdownMs = 0L)
        lobby.seatTwoReady()
        assertTrue(lobby.startCountdown("alice", now))
        assertEquals(LobbyPhase.IN_GAME, lobby.current.phase)
        assertEquals(now, lobby.current.matchStartedAtMs)
        assertNull(lobby.current.countdownStartedAtMs)
        assertNull(lobby.current.countdownEndsAtMs)
        assertEquals(1, lobby.current.matchNumber)
    }

    @Test
    fun finishMatchTransitionsOnlyFromInGameAndValidatesWinner() {
        val lobby = newLobby()
        lobby.seatTwoReady()
        assertFalse(lobby.finishMatch(now, winnerId = "alice"))
        lobby.startCountdown("alice", now)
        lobby.tick(now + 5_000L)
        assertTrue(lobby.finishMatch(now + 6_000L, winnerId = "bob"))
        val state = lobby.current
        assertEquals(LobbyPhase.POST_MATCH, state.phase)
        assertEquals(now + 6_000L, state.matchEndedAtMs)
        assertEquals("bob", state.winnerId)
        assertFalse(lobby.finishMatch(now + 7_000L, winnerId = "alice"))
    }

    @Test
    fun finishMatchIgnoresUnknownOrSpectatorWinner() {
        val lobby = newLobby()
        lobby.seatTwoReady()
        lobby.joinOk("spec", role = LobbyRole.SPECTATOR)
        lobby.startCountdown("alice", now)
        lobby.tick(now + 5_000L)
        assertTrue(lobby.finishMatch(now + 6_000L, winnerId = "spec"))
        assertNull(lobby.current.winnerId)
        assertTrue(lobby.returnToLobby("alice", now + 7_000L))
        lobby.setReady("alice", true, now + 8_000L)
        lobby.setReady("bob", true, now + 8_000L)
        lobby.startCountdown("alice", now + 9_000L)
        lobby.tick(now + 14_000L)
        assertTrue(lobby.finishMatch(now + 15_000L, winnerId = "ghost"))
        assertNull(lobby.current.winnerId)
    }

    @Test
    fun returnToLobbyRequiresHostAndResetsReadyFlags() {
        val lobby = newLobby()
        lobby.seatTwoReady()
        assertFalse(lobby.returnToLobby("alice", now)) // not POST_MATCH
        lobby.startCountdown("alice", now)
        lobby.tick(now + 5_000L)
        lobby.finishMatch(now + 6_000L, winnerId = "alice")
        assertFalse(lobby.returnToLobby("bob", now + 7_000L))
        assertTrue(lobby.returnToLobby("alice", now + 7_000L))
        val state = lobby.current
        assertEquals(LobbyPhase.OPEN, state.phase)
        assertTrue(state.players.none { it.ready })
        assertEquals(0, state.readyPlayerCount)
        assertFalse(state.canStartCountdown)
        assertEquals(1, state.matchNumber)
        assertEquals("alice", state.winnerId)
        assertEquals(now + 6_000L, state.matchEndedAtMs)
    }

    @Test
    fun fullLaunchCycleCanRepeatForSecondMatch() {
        val lobby = newLobby()
        lobby.seatTwoReady()
        assertEquals(LobbyPhase.OPEN, lobby.current.phase)
        assertTrue(lobby.startCountdown("alice", now))
        assertEquals(LobbyPhase.COUNTDOWN, lobby.current.phase)
        lobby.tick(now + 5_000L)
        assertEquals(LobbyPhase.IN_GAME, lobby.current.phase)
        assertEquals(1, lobby.current.matchNumber)
        assertTrue(lobby.finishMatch(now + 6_000L, winnerId = "alice"))
        assertEquals(LobbyPhase.POST_MATCH, lobby.current.phase)
        assertTrue(lobby.returnToLobby("alice", now + 7_000L))
        assertEquals(LobbyPhase.OPEN, lobby.current.phase)

        now += 8_000L
        assertTrue(lobby.setReady("alice", true, now))
        assertTrue(lobby.setReady("bob", true, now))
        assertTrue(lobby.startCountdown("alice", now))
        assertEquals(1, lobby.current.matchNumber) // previous count until game starts
        val endsAt = lobby.current.countdownEndsAtMs!!
        lobby.tick(endsAt)
        val state = lobby.current
        assertEquals(LobbyPhase.IN_GAME, state.phase)
        assertEquals(2, state.matchNumber)
        assertEquals(endsAt, state.matchStartedAtMs)
        assertNull(state.matchEndedAtMs)
        assertNull(state.winnerId)
    }

    @Test
    fun revisionAndUpdatedAtAdvanceOnMutations() {
        val lobby = newLobby()
        val initialRevision = lobby.current.revision
        now = 2_000L
        lobby.joinOk("alice", at = now)
        assertTrue(lobby.current.revision > initialRevision)
        assertEquals(2_000L, lobby.current.updatedAtMs)
        val afterJoin = lobby.current.revision
        now = 2_500L
        assertTrue(lobby.setReady("alice", true, now))
        assertTrue(lobby.current.revision > afterJoin)
        assertEquals(2_500L, lobby.current.updatedAtMs)
    }

    // ── JSON snapshots ──────────────────────────────────────────────────────

    private fun richLobby(): SpatialGameRoomLobby {
        val lobby = newLobby(world = GameRoomWorldCatalog.AURA_PULSE)
        lobby.joinOk("alice", at = 1_000L)
        lobby.joinOk("bob", at = 1_100L)
        lobby.joinOk("carol", at = 1_200L)
        lobby.joinOk("spec", role = LobbyRole.SPECTATOR, at = 1_300L)
        lobby.setReady("bob", true, 1_400L)
        lobby.verifyJoinCode("device-x", "000000", 1_500L)
        lobby.verifyJoinCode("device-x", "000000", 1_500L)
        lobby.disconnect("alice", 2_000L)
        return lobby
    }

    @Test
    fun snapshotJsonContainsLobbyFields() {
        val lobby = richLobby()
        val json = lobby.snapshotJson()
        assertTrue(json.contains("\"joinCode\":\"$PIN\""))
        assertTrue(json.contains("\"phase\":\"OPEN\""))
        assertTrue(json.contains("\"hostId\":\"bob\""))
        assertTrue(json.contains("\"aura-pulse\""))
        assertTrue(json.contains("\"device-x\""))
        assertFalse(json.contains("\n"))
        val pretty = lobby.snapshotJson(prettyPrint = true)
        assertTrue(pretty.contains("\n"))
        assertEquals(SpatialGameRoomLobby.decodeState(json), SpatialGameRoomLobby.decodeState(pretty))
    }

    @Test
    fun snapshotJsonRoundTripsFullState() {
        val lobby = richLobby()
        val snapshot = lobby.current
        val decoded = SpatialGameRoomLobby.decodeState(lobby.snapshotJson())
        assertNotNull(decoded)
        assertEquals(snapshot, decoded)
        assertNull(lobby.restoreJson("not json at all"))
        assertEquals(snapshot, lobby.current)
    }

    @Test
    fun snapshotRoundTripsCountdownInGameAndPostMatch() {
        val lobby = newLobby()
        lobby.seatTwoReady()
        lobby.joinOk("spec", role = LobbyRole.SPECTATOR)
        now = 5_000L
        lobby.startCountdown("alice", now)
        val countdownState = lobby.current
        assertEquals(countdownState, SpatialGameRoomLobby.decodeState(lobby.snapshotJson()))
        assertEquals(countdownState, newLobby().also { it.restoreJson(lobby.snapshotJson()) }.current)

        now = 10_000L
        lobby.tick(now)
        val inGameState = lobby.current
        assertEquals(LobbyPhase.IN_GAME, inGameState.phase)
        assertEquals(inGameState, SpatialGameRoomLobby.decodeState(lobby.snapshotJson()))

        now = 12_000L
        lobby.finishMatch(now, winnerId = "alice")
        val postState = lobby.current
        val restored = newLobby().also { it.restoreJson(lobby.snapshotJson()) }
        assertEquals(postState, restored.current)
        assertEquals("alice", restored.current.winnerId)
        assertEquals(12_000L, restored.current.matchEndedAtMs)
    }

    @Test
    fun restoreJsonRejectsInvalidPayloadsAndKeepsState() {
        val lobby = richLobby()
        val before = lobby.current
        assertNull(lobby.restoreJson(""))
        assertNull(lobby.restoreJson("{broken"))
        assertNull(lobby.restoreJson("""{"definitely":"wrong"}"""))
        assertNull(lobby.restoreJson("""{"joinCode":"12345","phase":"OPEN","members":[]}"""))
        assertNull(lobby.restoreJson("""{"joinCode":"abcdef","phase":"OPEN","members":[]}"""))
        assertNull(lobby.restoreJson("""{"phase":"OPEN","members":[]}"""))
        assertEquals(before, lobby.current)
    }

    @Test
    fun restoreJsonSanitizesHostAndDuplicatesAndSpectatorReady() {
        val lobby = newLobby()
        lobby.joinOk("alice")
        lobby.joinOk("spec", role = LobbyRole.SPECTATOR)
        val decoded = SpatialGameRoomLobby.decodeState(lobby.snapshotJson())!!
        val duplicate = decoded.members.first().copy(displayName = "Duplicate")
        val dirty = decoded.copy(
            hostId = "ghost",
            members = listOf(duplicate, duplicate) + decoded.members.drop(1).map { it.copy(ready = true) },
        )
        val json = AuraJson.state.encodeToString(dirty)
        val restored = lobby.restoreJson(json)
        assertNotNull(restored)
        val state = lobby.current
        assertEquals(2, state.members.size)
        assertEquals("alice", state.hostId)
        val spectator = state.member("spec")!!
        assertEquals(LobbyRole.SPECTATOR, spectator.role)
        assertFalse(spectator.ready)
    }

    @Test
    fun restoreJsonRepairsHostWhenHostIdPointsToSpectator() {
        val lobby = newLobby()
        lobby.joinOk("alice", at = 1_000L)
        lobby.joinOk("bob", at = 900L)
        val decoded = SpatialGameRoomLobby.decodeState(lobby.snapshotJson())!!
        val dirty = decoded.copy(hostId = "bob", members = decoded.members.map {
            if (it.id == "bob") it.copy(role = LobbyRole.SPECTATOR) else it
        })
        val restored = lobby.restoreJson(AuraJson.state.encodeToString(dirty))!!
        assertEquals("alice", restored.hostId)
    }

    @Test
    fun restoreJsonRecomputesHostWhenMissingButPlayersExist() {
        val lobby = newLobby()
        lobby.joinOk("zoe", at = 1_000L)
        lobby.joinOk("amy", at = 1_000L)
        val decoded = SpatialGameRoomLobby.decodeState(lobby.snapshotJson())!!
        val restored = lobby.restoreJson(
            AuraJson.state.encodeToString(decoded.copy(hostId = null)),
        )!!
        assertEquals("amy", restored.hostId)
    }

    @Test
    fun restoreJsonDemotesInvalidCountdownToOpen() {
        val lobby = newLobby()
        lobby.seatTwoReady()
        lobby.startCountdown("alice", now)
        val decoded = SpatialGameRoomLobby.decodeState(lobby.snapshotJson())!!
        val dirty = decoded.copy(
            members = decoded.members.map {
                if (it.id == "bob") it.copy(ready = false) else it
            },
        )
        val restored = lobby.restoreJson(AuraJson.state.encodeToString(dirty))!!
        assertEquals(LobbyPhase.OPEN, restored.phase)
        assertNull(restored.countdownStartedAtMs)
        assertNull(restored.countdownEndsAtMs)
    }

    @Test
    fun restoreJsonPreservesValidCountdown() {
        val lobby = newLobby()
        lobby.seatTwoReady()
        lobby.startCountdown("alice", now)
        val snapshot = lobby.snapshotJson()
        val restored = newLobby().also { it.restoreJson(snapshot) }.current
        assertEquals(LobbyPhase.COUNTDOWN, restored.phase)
        assertEquals(now, restored.countdownStartedAtMs)
        assertEquals(now + 5_000L, restored.countdownEndsAtMs)
    }

    @Test
    fun restoreJsonSanitizesInGameAndPostMatchFields() {
        val lobby = newLobby()
        lobby.seatTwoReady()
        lobby.startCountdown("alice", now)
        lobby.tick(now + 5_000L)
        val inGame = SpatialGameRoomLobby.decodeState(lobby.snapshotJson())!!
        val dirtyGame = inGame.copy(
            winnerId = "alice",
            matchEndedAtMs = 99_000L,
            matchStartedAtMs = null,
            matchNumber = 0,
            updatedAtMs = 7_000L,
        )
        val restoredGame = lobby.restoreJson(AuraJson.state.encodeToString(dirtyGame))!!
        assertEquals(LobbyPhase.IN_GAME, restoredGame.phase)
        assertNull(restoredGame.winnerId)
        assertNull(restoredGame.matchEndedAtMs)
        assertEquals(7_000L, restoredGame.matchStartedAtMs)
        assertEquals(1, restoredGame.matchNumber)

        val postMatch = dirtyGame.copy(
            phase = LobbyPhase.POST_MATCH,
            matchStartedAtMs = null,
            matchEndedAtMs = 8_000L,
            winnerId = "alice",
        )
        val restoredPost = lobby.restoreJson(AuraJson.state.encodeToString(postMatch))!!
        assertEquals(LobbyPhase.POST_MATCH, restoredPost.phase)
        assertEquals(8_000L, restoredPost.matchStartedAtMs)
        assertEquals(8_000L, restoredPost.matchEndedAtMs)
        assertEquals("alice", restoredPost.winnerId)
        assertEquals(1, restoredPost.matchNumber)
    }

    @Test
    fun restoreJsonEnforcesWorldCapacitiesAndSlotSanitization() {
        val lobby = newLobby(world = GameRoomWorldCatalog.AURA_CYBERDECK)
        val world = GameRoomWorld(
            id = " AURA-CYBERDECK ",
            displayName = "",
            maxPlayers = 2,
            maxSpectators = 2,
            minPlayersToLaunch = 2,
            countdownSeconds = 5,
        )
        val members = listOf(
            LobbyMember("p1", "P1", LobbyRole.PLAYER, slot = 5),
            LobbyMember("p2", "P2", LobbyRole.PLAYER, slot = 5),
            LobbyMember("p3", "P3", LobbyRole.PLAYER, slot = 0),
            LobbyMember("s1", "S1", LobbyRole.SPECTATOR, slot = -1),
            LobbyMember("s2", "S2", LobbyRole.SPECTATOR, slot = 1),
            LobbyMember("s3", "S3", LobbyRole.SPECTATOR, slot = 1),
            LobbyMember(" ", "Blank", LobbyRole.PLAYER, slot = 0),
        )
        val dirty = lobby.current.copy(world = world, members = members, hostId = "p1")
        val restored = lobby.restoreJson(AuraJson.state.encodeToString(dirty))!!
        assertEquals("aura-cyberdeck", restored.world.id)
        assertEquals("aura-cyberdeck", restored.world.displayName)
        assertEquals(2, restored.playerCount)
        assertEquals(2, restored.spectatorCount)
        assertEquals(setOf("p1", "p2"), restored.players.map { it.id }.toSet())
        assertEquals(setOf("s1", "s2"), restored.spectators.map { it.id }.toSet())
        assertEquals(listOf(0, 1), restored.players.map { it.slot })
        assertEquals(listOf(0, 1), restored.spectators.map { it.slot })
    }

    @Test
    fun restoreJsonSanitizesLockoutsAndMemberTimestamps() {
        val lobby = newLobby()
        lobby.joinOk("alice")
        val decoded = SpatialGameRoomLobby.decodeState(lobby.snapshotJson())!!
        val dirty = decoded.copy(
            pinLockouts = mapOf(
                "device-1" to PinLockoutState(failedAttempts = 99, lockedUntilMs = -5L),
                "  " to PinLockoutState(failedAttempts = 3, lockedUntilMs = 100L),
                "device-2" to PinLockoutState(failedAttempts = 0, lockedUntilMs = 100L),
            ),
            members = decoded.members.map { it.copy(joinedAtMs = -100L) },
            hostMigrationCount = -3,
            joinCodeIssuedAtMs = -9L,
            updatedAtMs = -1L,
            revision = -2L,
        )
        val restored = lobby.restoreJson(AuraJson.state.encodeToString(dirty))!!
        assertEquals(1, restored.pinLockouts.size)
        assertEquals(5, restored.pinLockouts.getValue("device-1").failedAttempts)
        assertEquals(0L, restored.pinLockouts.getValue("device-1").lockedUntilMs)
        assertEquals(0L, restored.members.single().joinedAtMs)
        assertEquals(0, restored.hostMigrationCount)
        assertEquals(0L, restored.joinCodeIssuedAtMs)
        assertEquals(0L, restored.updatedAtMs)
        assertEquals(0L, restored.revision)
    }

    @Test
    fun fromJsonRestoresLobbyReadyForUse() {
        val original = richLobby()
        val snapshot = original.snapshotJson(prettyPrint = true)
        val restored = SpatialGameRoomLobby.fromJson(snapshot, clock = { 9_000L })
        assertEquals(original.current, restored.current)
        assertEquals(GameRoomWorldCatalog.AURA_PULSE, restored.current.world)
        val joined = restored.joinOk("dave", at = 9_000L)
        assertEquals(LobbyRole.PLAYER, joined.role)
        assertEquals(9_000L, joined.joinedAtMs)
        assertEquals("bob", restored.current.hostId)
        assertTrue(restored.current.member("device-x") == null)
        // Lockout state survives restore.
        assertEquals(PinCheckResult.Invalid(2), restored.verifyJoinCode("device-x", "000000", 9_000L))
    }

    @Test
    fun fromJsonFallsBackToFreshLobbyOnInvalidJson() {
        val lobby = SpatialGameRoomLobby.fromJson("{bad", clock = { 1_234L })
        assertEquals(LobbyPhase.OPEN, lobby.current.phase)
        assertNull(lobby.current.hostId)
        assertTrue(lobby.current.members.isEmpty())
        assertTrue(SpatialGameRoomLobby.isValidJoinCode(lobby.current.joinCode))
        assertEquals(1_234L, lobby.current.joinCodeIssuedAtMs)
    }

    @Test
    fun decodeStateRejectsNullOrMissingKeys() {
        assertNull(SpatialGameRoomLobby.decodeState("{}"))
        assertNull(SpatialGameRoomLobby.decodeState("""{"world":"aura-tabletop"}"""))
        assertNull(SpatialGameRoomLobby.decodeState("[]"))
    }
}
