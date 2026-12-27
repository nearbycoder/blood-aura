package com.bloodaura.workspace.gaming

import com.bloodaura.core.protocol.AuraJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.random.Random

// ── World catalog ───────────────────────────────────────────────────────────

/**
 * Declarative description of a Blood XR multiplayer world, including its
 * player/spectator capacity and how many players must be ready before a match
 * can launch.
 */
@Serializable
data class GameRoomWorld(
    val id: String = "",
    val displayName: String = "",
    val maxPlayers: Int = 4,
    val maxSpectators: Int = 2,
    val minPlayersToLaunch: Int = 1,
    val countdownSeconds: Int = 5,
    val description: String = "",
) {
    /** Returns a copy with sane identifiers, capacities and countdown bounds. */
    fun normalized(): GameRoomWorld {
        val cleanId = id.trim().lowercase().ifEmpty { "aura-custom" }
        val cleanName = displayName.trim().ifEmpty { cleanId }
        val players = maxPlayers.coerceIn(1, SpatialGameRoomLobby.MAX_PLAYERS_CAPACITY)
        val spectators = maxSpectators.coerceIn(0, SpatialGameRoomLobby.MAX_SPECTATORS_CAPACITY)
        val minPlayers = minPlayersToLaunch.coerceIn(1, players)
        val countdown = countdownSeconds.coerceIn(0, MAX_COUNTDOWN_SECONDS)
        return copy(
            id = cleanId,
            displayName = cleanName,
            maxPlayers = players,
            maxSpectators = spectators,
            minPlayersToLaunch = minPlayers,
            countdownSeconds = countdown,
            description = description.trim(),
        )
    }

    companion object {
        const val MAX_COUNTDOWN_SECONDS: Int = 300
    }
}

/** Built-in Blood XR worlds supported by the LAN game room lobby. */
object GameRoomWorldCatalog {
    val AURA_TABLETOP: GameRoomWorld = GameRoomWorld(
        id = "aura-tabletop",
        displayName = "Aura Tabletop",
        maxPlayers = 4,
        maxSpectators = 2,
        minPlayersToLaunch = 2,
        countdownSeconds = 5,
        description = "Shared spatial tabletop with physical dice, cards and miniatures.",
    )

    val AURA_PULSE: GameRoomWorld = GameRoomWorld(
        id = "aura-pulse",
        displayName = "Aura Pulse",
        maxPlayers = 8,
        maxSpectators = 4,
        minPlayersToLaunch = 2,
        countdownSeconds = 5,
        description = "Eight-player rhythm dodge arena tuned for 120 Hz tracking.",
    )

    val AURA_BEATS: GameRoomWorld = GameRoomWorld(
        id = "aura-beats",
        displayName = "Aura Beats",
        maxPlayers = 4,
        maxSpectators = 4,
        minPlayersToLaunch = 1,
        countdownSeconds = 3,
        description = "Cooperative spatial beat sequencer with live jam sessions.",
    )

    val AURA_EARTH: GameRoomWorld = GameRoomWorld(
        id = "aura-earth",
        displayName = "Aura Earth",
        maxPlayers = 12,
        maxSpectators = 8,
        minPlayersToLaunch = 2,
        countdownSeconds = 8,
        description = "Large-scale shared globe exploration and strategy world.",
    )

    val AURA_SYNTH: GameRoomWorld = GameRoomWorld(
        id = "aura-synth",
        displayName = "Aura Synth",
        maxPlayers = 4,
        maxSpectators = 4,
        minPlayersToLaunch = 1,
        countdownSeconds = 3,
        description = "Floating modular synthesizer rack for collaborative sound design.",
    )

    val AURA_STUDIO3D: GameRoomWorld = GameRoomWorld(
        id = "aura-studio3d",
        displayName = "Aura Studio 3D",
        maxPlayers = 6,
        maxSpectators = 6,
        minPlayersToLaunch = 1,
        countdownSeconds = 5,
        description = "Spatial sculpting and scene-setting studio with spectator cameras.",
    )

    val AURA_CYBERDECK: GameRoomWorld = GameRoomWorld(
        id = "aura-cyberdeck",
        displayName = "Aura Cyberdeck",
        maxPlayers = 2,
        maxSpectators = 2,
        minPlayersToLaunch = 2,
        countdownSeconds = 5,
        description = "Head-to-head cyberdeck duel arena.",
    )

    val ALL: List<GameRoomWorld> = listOf(
        AURA_TABLETOP,
        AURA_PULSE,
        AURA_BEATS,
        AURA_EARTH,
        AURA_SYNTH,
        AURA_STUDIO3D,
        AURA_CYBERDECK,
    )

    fun find(worldId: String): GameRoomWorld? {
        val key = worldId.trim().lowercase()
        return ALL.firstOrNull { it.id == key }
    }

    fun resolve(worldId: String): GameRoomWorld =
        find(worldId) ?: GameRoomWorld(
            id = worldId.trim().lowercase().ifEmpty { "aura-custom" },
            displayName = worldId.trim().ifEmpty { "Aura Custom" },
        ).normalized()
}

// ── Lobby models ────────────────────────────────────────────────────────────

/** Lifecycle of a game room lobby: `OPEN -> COUNTDOWN -> IN_GAME -> POST_MATCH`. */
@Serializable
enum class LobbyPhase {
    OPEN,
    COUNTDOWN,
    IN_GAME,
    POST_MATCH,
}

/** Whether a lobby member occupies a player seat or watches from a spectator slot. */
@Serializable
enum class LobbyRole {
    PLAYER,
    SPECTATOR,
}

/** A persistent failure counter / lockout window for one requesting device. */
@Serializable
data class PinLockoutState(
    val failedAttempts: Int = 0,
    val lockedUntilMs: Long = 0L,
) {
    val isLocked: Boolean get() = lockedUntilMs > 0L

    fun isLockedAt(nowMs: Long): Boolean = lockedUntilMs > nowMs
}

/** A connected member of the lobby. [slot] is scoped to the member's [role]. */
@Serializable
data class LobbyMember(
    val id: String = "",
    val displayName: String = "",
    val role: LobbyRole = LobbyRole.PLAYER,
    val slot: Int = 0,
    val ready: Boolean = false,
    val joinedAtMs: Long = 0L,
) {
    val isSpectator: Boolean get() = role == LobbyRole.SPECTATOR
    val isPlayer: Boolean get() = role == LobbyRole.PLAYER
}

/** Audit record emitted whenever the host role moves to another member. */
@Serializable
data class HostMigrationEvent(
    val atMs: Long = 0L,
    val previousHostId: String? = null,
    val newHostId: String? = null,
    val promotedSpectatorId: String? = null,
)

/** Result of validating a join-code against the lobby's current PIN. */
sealed class PinCheckResult {
    /** The submitted PIN matched the active join code. */
    object Verified : PinCheckResult()

    /** The PIN was wrong; attempts remain before the requester is locked out. */
    data class Invalid(val attemptsRemaining: Int) : PinCheckResult()

    /** The requester is locked out until [lockedUntilMs] (after [retryAfterMs]). */
    data class LockedOut(val lockedUntilMs: Long, val retryAfterMs: Long) : PinCheckResult()
}

/** Outcome of attempting to join a lobby with a PIN. */
sealed class LobbyJoinResult {
    data class Accepted(val member: LobbyMember) : LobbyJoinResult()
    data class InvalidPin(val attemptsRemaining: Int) : LobbyJoinResult()
    data class LockedOut(val lockedUntilMs: Long, val retryAfterMs: Long) : LobbyJoinResult()
    data class SlotUnavailable(val role: LobbyRole) : LobbyJoinResult()
    data class Rejected(val reason: String) : LobbyJoinResult()
}

/** Serialized snapshot of the complete lobby state. */
@Serializable
data class GameRoomLobbyState(
    val world: GameRoomWorld = GameRoomWorldCatalog.AURA_TABLETOP,
    val joinCode: String = "000000",
    val joinCodeIssuedAtMs: Long = 0L,
    val phase: LobbyPhase = LobbyPhase.OPEN,
    val hostId: String? = null,
    val members: List<LobbyMember> = emptyList(),
    val countdownDurationMs: Long = 5_000L,
    val countdownStartedAtMs: Long? = null,
    val countdownEndsAtMs: Long? = null,
    val matchNumber: Int = 0,
    val matchStartedAtMs: Long? = null,
    val matchEndedAtMs: Long? = null,
    val winnerId: String? = null,
    val hostMigrationCount: Int = 0,
    val lastHostMigration: HostMigrationEvent? = null,
    val pinLockouts: Map<String, PinLockoutState> = emptyMap(),
    val revision: Long = 0L,
    val updatedAtMs: Long = 0L,
) {
    /** Player-seated members sorted by their player slot. */
    val players: List<LobbyMember>
        get() = members.filter { it.role == LobbyRole.PLAYER }.sortedBy { it.slot }

    /** Spectators sorted by their spectator slot. */
    val spectators: List<LobbyMember>
        get() = members.filter { it.role == LobbyRole.SPECTATOR }.sortedBy { it.slot }

    val host: LobbyMember?
        get() = members.firstOrNull { it.id == hostId }

    val playerCount: Int get() = members.count { it.role == LobbyRole.PLAYER }
    val spectatorCount: Int get() = members.count { it.role == LobbyRole.SPECTATOR }
    val readyPlayerCount: Int get() = members.count { it.role == LobbyRole.PLAYER && it.ready }

    val allPlayersReady: Boolean
        get() {
            val seated = players
            return seated.isNotEmpty() && seated.all { it.ready }
        }

    val freePlayerSlots: Int get() = (world.maxPlayers - playerCount).coerceAtLeast(0)
    val freeSpectatorSlots: Int get() = (world.maxSpectators - spectatorCount).coerceAtLeast(0)

    /** True when the host may launch the countdown right now. */
    val canStartCountdown: Boolean
        get() = phase == LobbyPhase.OPEN &&
            hostId != null &&
            playerCount >= world.minPlayersToLaunch &&
            allPlayersReady

    val isCountingDown: Boolean get() = phase == LobbyPhase.COUNTDOWN

    fun member(memberId: String): LobbyMember? = members.firstOrNull { it.id == memberId }

    fun isHost(memberId: String): Boolean = hostId != null && hostId == memberId

    /** Remaining milliseconds on the launch countdown, or zero outside COUNTDOWN. */
    fun remainingCountdownMs(nowMs: Long): Long {
        if (phase != LobbyPhase.COUNTDOWN) return 0L
        val endsAt = countdownEndsAtMs ?: return 0L
        return (endsAt - nowMs).coerceAtLeast(0L)
    }

    fun isPinLocked(requesterId: String, nowMs: Long): Boolean =
        pinLockouts[requesterId.trim().ifEmpty { SpatialGameRoomLobby.ANONYMOUS_REQUESTER }]
            ?.isLockedAt(nowMs) == true
}

// ── Lobby coordinator ───────────────────────────────────────────────────────

/**
 * LAN multiplayer lobby coordinator for Blood XR worlds.
 *
 * Manages a 6-digit PIN join code with brute-force lockout (5 bad attempts per
 * requester), player ready-up, spectator slots, deterministic host migration
 * and the `OPEN -> COUNTDOWN -> IN_GAME -> POST_MATCH` launch state machine.
 */
class SpatialGameRoomLobby(
    world: GameRoomWorld = GameRoomWorldCatalog.AURA_TABLETOP,
    initialJoinCode: String? = null,
    private val clock: () -> Long = { 0L },
    random: Random = Random.Default,
    lockoutDurationMs: Long = DEFAULT_LOCKOUT_DURATION_MS,
    countdownDurationMs: Long = world.countdownSeconds * 1_000L,
) {
    private val normalizedWorld: GameRoomWorld = world.normalized()
    private val rng: Random = random
    private val lockoutDurationMs: Long = lockoutDurationMs.coerceAtLeast(1L)

    private val _state = MutableStateFlow(
        GameRoomLobbyState(
            world = normalizedWorld,
            joinCode = initialJoinCode?.trim()?.also {
                require(isValidJoinCode(it)) { "initialJoinCode must be a 6-digit PIN" }
            } ?: generateJoinCode(previous = null),
            joinCodeIssuedAtMs = clock().coerceAtLeast(0L),
            countdownDurationMs = countdownDurationMs.coerceIn(0L, MAX_COUNTDOWN_DURATION_MS),
        ),
    )

    val state: StateFlow<GameRoomLobbyState> = _state

    val current: GameRoomLobbyState get() = _state.value

    // ── Join code + brute-force protection ──────────────────────────────────

    /** Generates a fresh 6-digit PIN, clears all lockouts and returns the new code. */
    fun regenerateJoinCode(now: Long = clock()): String {
        val current = _state.value
        val nextCode = generateJoinCode(previous = current.joinCode)
        publish(
            current.copy(
                joinCode = nextCode,
                joinCodeIssuedAtMs = now,
                pinLockouts = emptyMap(),
            ),
            now,
        )
        return nextCode
    }

    /**
     * Checks a PIN for [requesterId]. Five consecutive bad attempts lock the
     * requester out for the configured duration even if the correct PIN is
     * later supplied. A successful check resets the failure counter.
     */
    fun verifyJoinCode(
        requesterId: String,
        code: String,
        now: Long = clock(),
    ): PinCheckResult {
        val key = requesterId.trim().ifEmpty { ANONYMOUS_REQUESTER }
        val current = _state.value
        val existing = current.pinLockouts[key]

        if (existing != null && existing.isLockedAt(now)) {
            return PinCheckResult.LockedOut(
                lockedUntilMs = existing.lockedUntilMs,
                retryAfterMs = (existing.lockedUntilMs - now).coerceAtLeast(0L),
            )
        }

        if (code.trim() == current.joinCode) {
            if (existing != null) {
                publish(current.copy(pinLockouts = current.pinLockouts - key), now)
            }
            return PinCheckResult.Verified
        }

        // An expired lockout window starts a fresh attempt budget.
        val priorFailures = if (existing != null && !existing.isLocked) existing.failedAttempts else 0
        val failures = priorFailures + 1
        if (failures >= MAX_PIN_ATTEMPTS) {
            val lockedUntil = now + lockoutDurationMs
            val entry = PinLockoutState(failedAttempts = failures, lockedUntilMs = lockedUntil)
            publish(current.copy(pinLockouts = current.pinLockouts + (key to entry)), now)
            return PinCheckResult.LockedOut(
                lockedUntilMs = lockedUntil,
                retryAfterMs = lockoutDurationMs,
            )
        }

        val entry = PinLockoutState(failedAttempts = failures, lockedUntilMs = 0L)
        publish(current.copy(pinLockouts = current.pinLockouts + (key to entry)), now)
        return PinCheckResult.Invalid(attemptsRemaining = MAX_PIN_ATTEMPTS - failures)
    }

    // ── Membership ──────────────────────────────────────────────────────────

    /** Attempts to join the lobby using [pin] as a player or spectator. */
    fun join(
        pin: String,
        memberId: String,
        displayName: String,
        role: LobbyRole = LobbyRole.PLAYER,
        autoSpectator: Boolean = false,
        requesterId: String = memberId,
        now: Long = clock(),
    ): LobbyJoinResult {
        val id = memberId.trim()
        if (id.isEmpty()) return LobbyJoinResult.Rejected("missing-member-id")
        val name = displayName.trim().ifEmpty { id }.take(MAX_DISPLAY_NAME_LENGTH)
        val initial = _state.value
        if (initial.phase == LobbyPhase.COUNTDOWN || initial.phase == LobbyPhase.IN_GAME) {
            return LobbyJoinResult.Rejected("lobby-in-progress")
        }
        if (initial.members.any { it.id == id }) {
            return LobbyJoinResult.Rejected("already-joined")
        }

        when (val pinResult = verifyJoinCode(requesterId, pin, now)) {
            PinCheckResult.Verified -> Unit
            is PinCheckResult.Invalid -> return LobbyJoinResult.InvalidPin(pinResult.attemptsRemaining)
            is PinCheckResult.LockedOut ->
                return LobbyJoinResult.LockedOut(pinResult.lockedUntilMs, pinResult.retryAfterMs)
        }

        val base = _state.value
        if (base.phase == LobbyPhase.COUNTDOWN || base.phase == LobbyPhase.IN_GAME) {
            return LobbyJoinResult.Rejected("lobby-in-progress")
        }
        if (base.members.any { it.id == id }) {
            return LobbyJoinResult.Rejected("already-joined")
        }

        var effectiveRole = role
        if (effectiveRole == LobbyRole.PLAYER && base.playerCount >= base.world.maxPlayers) {
            if (autoSpectator && base.spectatorCount < base.world.maxSpectators) {
                effectiveRole = LobbyRole.SPECTATOR
            } else {
                return LobbyJoinResult.SlotUnavailable(LobbyRole.PLAYER)
            }
        }
        if (effectiveRole == LobbyRole.SPECTATOR && base.spectatorCount >= base.world.maxSpectators) {
            return LobbyJoinResult.SlotUnavailable(LobbyRole.SPECTATOR)
        }

        val member = LobbyMember(
            id = id,
            displayName = name,
            role = effectiveRole,
            slot = nextFreeSlot(base.members, effectiveRole, base.world),
            ready = false,
            joinedAtMs = now.coerceAtLeast(0L),
        )
        val members = base.members + member
        val hostId = when {
            base.hostId != null && members.any { it.id == base.hostId && it.role == LobbyRole.PLAYER } ->
                base.hostId
            effectiveRole == LobbyRole.PLAYER -> id
            else -> earliestHostCandidate(members)?.id
        }
        publish(base.copy(members = members, hostId = hostId), now)
        return LobbyJoinResult.Accepted(member)
    }

    /** Convenience wrapper for joining directly into a spectator slot. */
    fun joinAsSpectator(
        pin: String,
        memberId: String,
        displayName: String,
        requesterId: String = memberId,
        now: Long = clock(),
    ): LobbyJoinResult = join(
        pin = pin,
        memberId = memberId,
        displayName = displayName,
        role = LobbyRole.SPECTATOR,
        requesterId = requesterId,
        now = now,
    )

    /** Disconnects/removes a member, migrating the host role deterministically. */
    fun disconnect(memberId: String, now: Long = clock()): Boolean {
        val current = _state.value
        if (current.members.none { it.id == memberId }) return false
        val next = removeMemberLocked(current, memberId, now)
        publish(next, now)
        return true
    }

    /** Alias for [disconnect] used when a player voluntarily exits the lobby. */
    fun leave(memberId: String, now: Long = clock()): Boolean = disconnect(memberId, now)

    /** Host-only removal of another member. */
    fun kick(hostId: String, memberId: String, now: Long = clock()): Boolean {
        val current = _state.value
        if (current.hostId == null || hostId.trim() != current.hostId) return false
        if (memberId == current.hostId) return false
        if (current.members.none { it.id == memberId }) return false
        val next = removeMemberLocked(current, memberId, now)
        publish(next, now)
        return true
    }

    // ── Ready-up + roles ────────────────────────────────────────────────────

    /** Flips a player's ready flag and returns the new value, or null if invalid. */
    fun toggleReady(memberId: String, now: Long = clock()): Boolean? {
        val current = _state.value
        val member = current.members.firstOrNull { it.id == memberId } ?: return null
        if (member.role != LobbyRole.PLAYER) return null
        if (current.phase != LobbyPhase.OPEN && current.phase != LobbyPhase.COUNTDOWN) return null
        val nextReady = !member.ready
        return if (applyReadyLocked(current, member.id, nextReady, now)) nextReady else null
    }

    /** Sets a player's ready flag explicitly; returns false if the change is invalid. */
    fun setReady(memberId: String, ready: Boolean, now: Long = clock()): Boolean {
        val current = _state.value
        val member = current.members.firstOrNull { it.id == memberId } ?: return false
        if (member.role != LobbyRole.PLAYER) return false
        if (current.phase != LobbyPhase.OPEN && current.phase != LobbyPhase.COUNTDOWN) return false
        if (member.ready == ready) return true
        return applyReadyLocked(current, member.id, ready, now)
    }

    /** Switches a member between player and spectator roles outside active play. */
    fun setRole(memberId: String, role: LobbyRole, now: Long = clock()): Boolean {
        val current = _state.value
        if (current.phase != LobbyPhase.OPEN && current.phase != LobbyPhase.POST_MATCH) return false
        val member = current.members.firstOrNull { it.id == memberId } ?: return false
        if (member.role == role) return true
        if (role == LobbyRole.PLAYER && current.playerCount >= current.world.maxPlayers) return false
        if (role == LobbyRole.SPECTATOR && current.spectatorCount >= current.world.maxSpectators) return false

        val slot = nextFreeSlot(current.members, role, current.world)
        val members = current.members.map {
            if (it.id == memberId) it.copy(role = role, slot = slot, ready = false) else it
        }
        var next = current.copy(members = members)
        when {
            role == LobbyRole.SPECTATOR && current.hostId == memberId -> {
                val election = electHost(
                    members = members,
                    world = next.world,
                    excludeFromPromotion = memberId,
                )
                val previousHostId = current.hostId
                next = next.copy(
                    members = election.members,
                    hostId = election.hostId,
                    hostMigrationCount = current.hostMigrationCount + 1,
                    lastHostMigration = HostMigrationEvent(
                        atMs = now,
                        previousHostId = previousHostId,
                        newHostId = election.hostId,
                        promotedSpectatorId = election.promotedSpectatorId,
                    ),
                ).revalidateCountdown()
            }
            role == LobbyRole.PLAYER && next.hostId == null -> {
                next = next.copy(hostId = memberId)
            }
        }
        publish(next, now)
        return true
    }

    fun switchToSpectator(memberId: String, now: Long = clock()): Boolean =
        setRole(memberId, LobbyRole.SPECTATOR, now)

    fun switchToPlayer(memberId: String, now: Long = clock()): Boolean =
        setRole(memberId, LobbyRole.PLAYER, now)

    // ── Launch state machine ────────────────────────────────────────────────

    /** Host starts the launch countdown; requires min players and all players ready. */
    fun startCountdown(hostId: String, now: Long = clock()): Boolean {
        val current = _state.value
        if (current.phase != LobbyPhase.OPEN) return false
        if (current.hostId == null || hostId.trim() != current.hostId) return false
        if (!current.canStartCountdown) return false
        val next = if (current.countdownDurationMs <= 0L) {
            enterInGame(current, now)
        } else {
            current.copy(
                phase = LobbyPhase.COUNTDOWN,
                countdownStartedAtMs = now,
                countdownEndsAtMs = now + current.countdownDurationMs,
            )
        }
        publish(next, now)
        return true
    }

    /** Host aborts a running countdown and returns the lobby to OPEN. */
    fun cancelCountdown(hostId: String, now: Long = clock()): Boolean {
        val current = _state.value
        if (current.phase != LobbyPhase.COUNTDOWN) return false
        if (current.hostId == null || hostId.trim() != current.hostId) return false
        publish(
            current.copy(
                phase = LobbyPhase.OPEN,
                countdownStartedAtMs = null,
                countdownEndsAtMs = null,
            ),
            now,
        )
        return true
    }

    /** Host skips the remaining countdown and enters IN_GAME immediately. */
    fun launchNow(hostId: String, now: Long = clock()): Boolean {
        val current = _state.value
        if (current.phase != LobbyPhase.COUNTDOWN) return false
        if (current.hostId == null || hostId.trim() != current.hostId) return false
        publish(enterInGame(current, now), now)
        return true
    }

    /**
     * Advances timer-driven transitions. When the countdown reaches its end the
     * lobby enters IN_GAME stamped at the scheduled end time.
     */
    fun tick(now: Long = clock()): GameRoomLobbyState {
        val current = _state.value
        if (current.phase == LobbyPhase.COUNTDOWN) {
            val endsAt = current.countdownEndsAtMs
            if (endsAt != null && now >= endsAt) {
                publish(enterInGame(current, endsAt), now)
            }
        }
        return _state.value
    }

    /** Marks the active match complete and moves to POST_MATCH. */
    fun finishMatch(
        now: Long = clock(),
        winnerId: String? = null,
    ): Boolean {
        val current = _state.value
        if (current.phase != LobbyPhase.IN_GAME) return false
        val winner = winnerId?.trim()?.takeIf { id ->
            id.isNotEmpty() && current.members.any { it.id == id && it.role == LobbyRole.PLAYER }
        }
        publish(
            current.copy(
                phase = LobbyPhase.POST_MATCH,
                matchEndedAtMs = now,
                winnerId = winner,
                countdownStartedAtMs = null,
                countdownEndsAtMs = null,
            ),
            now,
        )
        return true
    }

    /** Host returns a finished match to OPEN, clearing ready flags for a rematch. */
    fun returnToLobby(hostId: String, now: Long = clock()): Boolean {
        val current = _state.value
        if (current.phase != LobbyPhase.POST_MATCH) return false
        if (current.hostId == null || hostId.trim() != current.hostId) return false
        val members = current.members.map {
            if (it.role == LobbyRole.PLAYER) it.copy(ready = false) else it
        }
        publish(
            current.copy(
                phase = LobbyPhase.OPEN,
                members = members,
                countdownStartedAtMs = null,
                countdownEndsAtMs = null,
            ),
            now,
        )
        return true
    }

    // ── JSON snapshots ──────────────────────────────────────────────────────

    /** Encodes the full lobby state (members, phase, PIN, lockouts) as JSON. */
    fun snapshotJson(prettyPrint: Boolean = false): String =
        (if (prettyPrint) AuraJson.pretty else AuraJson.state).encodeToString(_state.value)

    /**
     * Restores a lobby snapshot. Invalid payloads are ignored and return null
     * without mutating the lobby; valid payloads are sanitized before use.
     */
    fun restoreJson(json: String): GameRoomLobbyState? {
        val decoded = decodeState(json) ?: return null
        val sanitized = sanitizeRestored(decoded)
        _state.value = sanitized
        return sanitized
    }

    // ── Internals ───────────────────────────────────────────────────────────

    private fun publish(next: GameRoomLobbyState, now: Long) {
        val base = _state.value
        if (next == base) return
        _state.value = next.copy(
            revision = base.revision + 1L,
            updatedAtMs = now.coerceAtLeast(0L),
        )
    }

    private fun generateJoinCode(previous: String?): String {
        repeat(32) {
            val candidate = rng.nextInt(1_000_000).toString().padStart(JOIN_CODE_LENGTH, '0')
            if (candidate != previous) return candidate
        }
        val fallback = ((previous?.toIntOrNull() ?: 0) + 1) % 1_000_000
        return fallback.toString().padStart(JOIN_CODE_LENGTH, '0')
    }

    private fun applyReadyLocked(
        current: GameRoomLobbyState,
        memberId: String,
        ready: Boolean,
        now: Long,
    ): Boolean {
        val members = current.members.map {
            if (it.id == memberId) it.copy(ready = ready) else it
        }
        var next = current.copy(members = members)
        if (!ready && current.phase == LobbyPhase.COUNTDOWN) {
            next = next.copy(
                phase = LobbyPhase.OPEN,
                countdownStartedAtMs = null,
                countdownEndsAtMs = null,
            )
        }
        publish(next, now)
        return true
    }

    private fun removeMemberLocked(
        current: GameRoomLobbyState,
        memberId: String,
        now: Long,
    ): GameRoomLobbyState {
        val remaining = current.members.filterNot { it.id == memberId }
        val previousHostId = current.hostId
        if (previousHostId != memberId) {
            return current.copy(members = remaining).revalidateCountdown()
        }
        val election = electHost(remaining, current.world)
        return current.copy(
            members = election.members,
            hostId = election.hostId,
            hostMigrationCount = current.hostMigrationCount + 1,
            lastHostMigration = HostMigrationEvent(
                atMs = now,
                previousHostId = previousHostId,
                newHostId = election.hostId,
                promotedSpectatorId = election.promotedSpectatorId,
            ),
        ).revalidateCountdown()
    }

    private data class HostElection(
        val members: List<LobbyMember>,
        val hostId: String?,
        val promotedSpectatorId: String?,
    )

    private fun electHost(
        members: List<LobbyMember>,
        world: GameRoomWorld,
        excludeFromPromotion: String? = null,
    ): HostElection {
        val players = members.filter { it.role == LobbyRole.PLAYER }
        if (players.isNotEmpty()) {
            val host = players.sortedWith(HOST_ORDER).first()
            return HostElection(members, host.id, null)
        }
        val candidate = members
            .filter { it.role == LobbyRole.SPECTATOR && it.id != excludeFromPromotion }
            .sortedWith(HOST_ORDER)
            .firstOrNull()
            ?: return HostElection(members, null, null)
        val promoted = candidate.copy(
            role = LobbyRole.PLAYER,
            slot = nextFreeSlot(members, LobbyRole.PLAYER, world),
            ready = false,
        )
        val updated = members.map { if (it.id == candidate.id) promoted else it }
        return HostElection(updated, promoted.id, promoted.id)
    }

    private fun earliestHostCandidate(members: List<LobbyMember>): LobbyMember? =
        members.filter { it.role == LobbyRole.PLAYER }.sortedWith(HOST_ORDER).firstOrNull()

    private fun GameRoomLobbyState.revalidateCountdown(): GameRoomLobbyState {
        if (phase != LobbyPhase.COUNTDOWN) return this
        val currentPlayers = members.filter { it.role == LobbyRole.PLAYER }
        val stillValid = hostId != null &&
            currentPlayers.size >= world.minPlayersToLaunch &&
            currentPlayers.isNotEmpty() &&
            currentPlayers.all { it.ready }
        if (stillValid) return this
        return copy(
            phase = LobbyPhase.OPEN,
            countdownStartedAtMs = null,
            countdownEndsAtMs = null,
        )
    }

    private fun enterInGame(current: GameRoomLobbyState, startedAtMs: Long): GameRoomLobbyState =
        current.copy(
            phase = LobbyPhase.IN_GAME,
            countdownStartedAtMs = null,
            countdownEndsAtMs = null,
            matchNumber = current.matchNumber + 1,
            matchStartedAtMs = startedAtMs,
            matchEndedAtMs = null,
            winnerId = null,
        )

    private fun sanitizeRestored(decoded: GameRoomLobbyState): GameRoomLobbyState {
        val world = decoded.world.normalized()
        val members = sanitizeMembers(decoded.members, world)
        var hostId = decoded.hostId?.trim()?.takeIf { it.isNotEmpty() }
        if (hostId == null || members.none { it.id == hostId && it.role == LobbyRole.PLAYER }) {
            hostId = earliestHostCandidate(members)?.id
        }

        var countdownStartedAtMs = decoded.countdownStartedAtMs
        var countdownEndsAtMs = decoded.countdownEndsAtMs
        var matchStartedAtMs = decoded.matchStartedAtMs
        var matchEndedAtMs = decoded.matchEndedAtMs
        var matchNumber = decoded.matchNumber.coerceAtLeast(0)
        var winnerId = decoded.winnerId?.trim()?.takeIf { it.isNotEmpty() }
        var finalPhase = decoded.phase

        when (decoded.phase) {
            LobbyPhase.OPEN -> {
                countdownStartedAtMs = null
                countdownEndsAtMs = null
            }
            LobbyPhase.COUNTDOWN -> {
                val players = members.filter { it.role == LobbyRole.PLAYER }
                val started = countdownStartedAtMs
                val ends = countdownEndsAtMs
                val valid = started != null &&
                    ends != null &&
                    ends >= started &&
                    hostId != null &&
                    players.isNotEmpty() &&
                    players.size >= world.minPlayersToLaunch &&
                    players.all { it.ready }
                if (!valid) {
                    finalPhase = LobbyPhase.OPEN
                    countdownStartedAtMs = null
                    countdownEndsAtMs = null
                }
            }
            LobbyPhase.IN_GAME -> {
                countdownStartedAtMs = null
                countdownEndsAtMs = null
                if (matchStartedAtMs == null) {
                    matchStartedAtMs = decoded.updatedAtMs.coerceAtLeast(0L)
                }
                if (matchNumber == 0) matchNumber = 1
                matchEndedAtMs = null
                winnerId = null
            }
            LobbyPhase.POST_MATCH -> {
                countdownStartedAtMs = null
                countdownEndsAtMs = null
                if (matchStartedAtMs == null) {
                    matchStartedAtMs = matchEndedAtMs ?: decoded.updatedAtMs.coerceAtLeast(0L)
                }
                if (matchEndedAtMs == null) matchEndedAtMs = matchStartedAtMs
                if (matchNumber == 0) matchNumber = 1
            }
        }

        val lockouts = decoded.pinLockouts.entries
            .filter { it.key.isNotBlank() && it.value.failedAttempts > 0 }
            .associate { entry ->
                entry.key.trim() to entry.value.copy(
                    failedAttempts = entry.value.failedAttempts.coerceAtMost(MAX_PIN_ATTEMPTS),
                    lockedUntilMs = entry.value.lockedUntilMs.coerceAtLeast(0L),
                )
            }

        val migration = decoded.lastHostMigration?.let { event ->
            event.copy(
                atMs = event.atMs.coerceAtLeast(0L),
                previousHostId = event.previousHostId?.trim()?.takeIf { it.isNotEmpty() },
                newHostId = event.newHostId?.trim()?.takeIf { it.isNotEmpty() },
                promotedSpectatorId = event.promotedSpectatorId?.trim()?.takeIf { it.isNotEmpty() },
            )
        }

        return decoded.copy(
            world = world,
            joinCode = decoded.joinCode,
            joinCodeIssuedAtMs = decoded.joinCodeIssuedAtMs.coerceAtLeast(0L),
            phase = finalPhase,
            hostId = hostId,
            members = members,
            countdownDurationMs = decoded.countdownDurationMs.coerceIn(0L, MAX_COUNTDOWN_DURATION_MS),
            countdownStartedAtMs = countdownStartedAtMs,
            countdownEndsAtMs = countdownEndsAtMs,
            matchNumber = matchNumber,
            matchStartedAtMs = matchStartedAtMs,
            matchEndedAtMs = matchEndedAtMs,
            winnerId = winnerId,
            hostMigrationCount = decoded.hostMigrationCount.coerceAtLeast(0),
            lastHostMigration = migration,
            pinLockouts = lockouts,
            revision = decoded.revision.coerceAtLeast(0L),
            updatedAtMs = decoded.updatedAtMs.coerceAtLeast(0L),
        )
    }

    private fun sanitizeMembers(raw: List<LobbyMember>, world: GameRoomWorld): List<LobbyMember> {
        val seen = mutableSetOf<String>()
        val cleaned = raw.mapNotNull { member ->
            val id = member.id.trim()
            if (id.isEmpty() || !seen.add(id)) return@mapNotNull null
            member.copy(
                id = id,
                displayName = member.displayName.trim().ifEmpty { id }.take(MAX_DISPLAY_NAME_LENGTH),
                ready = member.role == LobbyRole.PLAYER && member.ready,
                joinedAtMs = member.joinedAtMs.coerceAtLeast(0L),
            )
        }
        val keptPlayers = cleaned.filter { it.role == LobbyRole.PLAYER }.take(world.maxPlayers)
        val keptSpectators = cleaned.filter { it.role == LobbyRole.SPECTATOR }.take(world.maxSpectators)
        val keptIds = (keptPlayers + keptSpectators).map { it.id }.toSet()
        val usedPlayerSlots = mutableSetOf<Int>()
        val usedSpectatorSlots = mutableSetOf<Int>()
        return cleaned.filter { it.id in keptIds }.map { member ->
            val capacity = if (member.role == LobbyRole.PLAYER) world.maxPlayers else world.maxSpectators
            val used = if (member.role == LobbyRole.PLAYER) usedPlayerSlots else usedSpectatorSlots
            val slot = if (member.slot in 0 until capacity && used.add(member.slot)) {
                member.slot
            } else {
                var free = 0
                while (free < capacity && free in used) free++
                used.add(free)
                free
            }
            member.copy(slot = slot)
        }
    }

    companion object {
        const val JOIN_CODE_LENGTH: Int = 6
        const val MAX_PIN_ATTEMPTS: Int = 5
        const val DEFAULT_LOCKOUT_DURATION_MS: Long = 30_000L
        const val MAX_PLAYERS_CAPACITY: Int = 16
        const val MAX_SPECTATORS_CAPACITY: Int = 8
        const val MAX_DISPLAY_NAME_LENGTH: Int = 24
        const val MAX_COUNTDOWN_DURATION_MS: Long = 600_000L
        internal const val ANONYMOUS_REQUESTER: String = "anonymous"

        private val PIN_REGEX = Regex("^\\d{$JOIN_CODE_LENGTH}$")
        private val HOST_ORDER: Comparator<LobbyMember> =
            compareBy<LobbyMember>({ it.joinedAtMs }, { it.id })

        private val SNAPSHOT_KEYS = setOf("world", "joinCode", "phase", "members")

        fun isValidJoinCode(code: String): Boolean = PIN_REGEX.matches(code)

        /** Creates a lobby pre-loaded from a JSON snapshot (or a fresh lobby). */
        fun fromJson(
            json: String,
            clock: () -> Long = { 0L },
            random: Random = Random.Default,
        ): SpatialGameRoomLobby {
            val world = decodeState(json)?.world ?: GameRoomWorldCatalog.AURA_TABLETOP
            val lobby = SpatialGameRoomLobby(world = world, clock = clock, random = random)
            lobby.restoreJson(json)
            return lobby
        }

        fun decodeState(json: String): GameRoomLobbyState? = runCatching {
            val element = AuraJson.state.parseToJsonElement(json)
            val obj = element.jsonObject
            if (obj.keys.none { it in SNAPSHOT_KEYS }) return@runCatching null
            val code = obj["joinCode"]?.jsonPrimitive?.contentOrNull
            if (code == null || !isValidJoinCode(code)) return@runCatching null
            AuraJson.state.decodeFromString<GameRoomLobbyState>(json)
        }.getOrNull()
    }
}

// ── Slot helpers ────────────────────────────────────────────────────────────

private fun nextFreeSlot(
    members: List<LobbyMember>,
    role: LobbyRole,
    world: GameRoomWorld,
): Int {
    val capacity = if (role == LobbyRole.PLAYER) world.maxPlayers else world.maxSpectators
    val used = members.filter { it.role == role }.map { it.slot }.toSet()
    var slot = 0
    while (slot < capacity && slot in used) slot++
    return slot
}
