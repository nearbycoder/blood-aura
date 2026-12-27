package com.bloodaura.workspace.gaming

import com.bloodaura.core.protocol.ArrangeWorkspaceCommand
import com.bloodaura.core.protocol.AudioControlCommand
import com.bloodaura.core.protocol.AudioEqPreset
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraJson
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.GamingProfileCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SetRefreshRateCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.WorkspaceLayout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.util.Locale
import kotlin.math.abs

// ── Tuning vocabulary ───────────────────────────────────────────────────────

/** Supported game genres used for genre-fallback matching and defaults. */
@Serializable
enum class GameGenre(val wire: String, val label: String) {
    @SerialName("fps") FPS("fps", "FPS"),
    @SerialName("racing") RACING("racing", "Racing"),
    @SerialName("fighting") FIGHTING("fighting", "Fighting"),
    @SerialName("rpg") RPG("rpg", "RPG"),
    @SerialName("flight_sim") FLIGHT_SIM("flight_sim", "Flight Sim"),
    @SerialName("retro") RETRO("retro", "Retro"),
    @SerialName("strategy") STRATEGY("strategy", "Strategy"),
    @SerialName("blood_xr") BLOOD_XR("blood_xr", "Blood XR"),
    ;

    companion object {
        fun fromWire(raw: String?): GameGenre? {
            val key = raw?.trim()?.lowercase(Locale.US)
                ?.replace('-', '_')
                ?.replace(' ', '_') ?: return null
            return entries.firstOrNull { it.wire == key || it.name.lowercase(Locale.US) == key }
        }
    }
}

/** Named TrackIR-style motion-tracking presets persisted on a game profile. */
object TrackIrPresets {
    const val OFF: String = "off"
    const val SMOOTH: String = "smooth"
    const val HEAD_TRACKING: String = "head_tracking"
    const val FULL_6DOF: String = "full_6dof"

    val KNOWN: List<String> = listOf(OFF, SMOOTH, HEAD_TRACKING, FULL_6DOF)
}

/** Named thermal cap tiers persisted on a game profile. */
object ThermalCapTiers {
    const val COOL: String = "cool"
    const val BALANCED: String = "balanced"
    const val PERFORMANCE: String = "performance"
    const val MAX: String = "max"

    val KNOWN: List<String> = listOf(COOL, BALANCED, PERFORMANCE, MAX)
}

// ── Profile model ───────────────────────────────────────────────────────────

/**
 * A complete per-game spatial tuning profile for XREAL Aura.
 *
 * Copy this profile's [gameId] into [PerGameProfileStore.upsertProfile] to
 * modify a built-in profile without touching the immutable built-in catalog.
 */
@Serializable
data class GameSpatialProfile(
    val gameId: String,
    val title: String,
    val packageOrExecutableNames: List<String> = emptyList(),
    val genre: GameGenre = GameGenre.RPG,
    val refreshHz: Int = 120,
    val dimmingLevel: Int = 3,
    val screenDiagonalInches: Float = 150f,
    val curvatureDeg: Float = 30f,
    val distanceMeters: Float = 2.0f,
    val boseEqPreset: AudioEqPreset = AudioEqPreset.BOSE_SPATIAL,
    val crosshairEnabled: Boolean = false,
    val crosshairColorHex: String = "#34D399",
    val trackIrPreset: String = TrackIrPresets.OFF,
    val dndShieldEnabled: Boolean = false,
    val thermalCapTier: String = ThermalCapTiers.BALANCED,
    val customNotes: String = "",
) {
    /** Clamps every numeric/string field into the supported hardware envelope. */
    fun normalized(): GameSpatialProfile {
        val cleanTitle = title.trim()
        val rawId = gameId.trim()
        val resolvedId = when {
            rawId.isNotEmpty() -> rawId
            cleanTitle.isNotEmpty() -> slugify(cleanTitle)
            else -> "custom-game"
        }
        val aliases = packageOrExecutableNames
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase(Locale.US) }
        return copy(
            gameId = resolvedId,
            title = cleanTitle.ifEmpty { resolvedId },
            packageOrExecutableNames = aliases,
            refreshHz = normalizeRefreshFrequency(refreshHz),
            dimmingLevel = dimmingLevel.coerceIn(MIN_DIMMING, MAX_DIMMING),
            screenDiagonalInches = screenDiagonalInches.clampFinite(
                fallback = DEFAULT_SCREEN_DIAGONAL,
                min = MIN_SCREEN_DIAGONAL,
                max = MAX_SCREEN_DIAGONAL,
            ),
            curvatureDeg = curvatureDeg.clampFinite(
                fallback = DEFAULT_CURVATURE,
                min = MIN_CURVATURE,
                max = MAX_CURVATURE,
            ),
            distanceMeters = distanceMeters.clampFinite(
                fallback = DEFAULT_DISTANCE,
                min = MIN_DISTANCE,
                max = MAX_DISTANCE,
            ),
            crosshairColorHex = normalizeCrosshairColorHex(crosshairColorHex),
            trackIrPreset = normalizePresetToken(trackIrPreset, TrackIrPresets.OFF),
            thermalCapTier = normalizePresetToken(thermalCapTier, ThermalCapTiers.BALANCED),
            customNotes = customNotes.trim(),
        )
    }

    /** True when [packageName], a window title or an EDID source names this profile. */
    fun hasAliasNamed(name: String): Boolean {
        val key = name.trim().lowercase(Locale.US)
        if (key.isEmpty()) return false
        return gameId.equals(key, ignoreCase = true) ||
            title.trim().lowercase(Locale.US) == key ||
            packageOrExecutableNames.any { it.trim().lowercase(Locale.US) == key }
    }

    companion object {
        const val MIN_DIMMING: Int = 0
        const val MAX_DIMMING: Int = 5
        const val MIN_SCREEN_DIAGONAL: Float = 90f
        const val MAX_SCREEN_DIAGONAL: Float = 260f
        const val DEFAULT_SCREEN_DIAGONAL: Float = 150f
        const val MIN_CURVATURE: Float = 0f
        const val MAX_CURVATURE: Float = 45f
        const val DEFAULT_CURVATURE: Float = 30f
        const val MIN_DISTANCE: Float = 1.2f
        const val MAX_DISTANCE: Float = 3.5f
        const val DEFAULT_DISTANCE: Float = 2.0f
        const val DEFAULT_CROSSHAIR_COLOR: String = "#34D399"

        val SUPPORTED_REFRESH_RATES: List<Int> = listOf(72, 90, 120)

        fun normalizeRefreshFrequency(refreshHz: Int): Int =
            if (refreshHz in SUPPORTED_REFRESH_RATES) {
                refreshHz
            } else {
                SUPPORTED_REFRESH_RATES.minByOrNull { abs(it - refreshHz) } ?: 120
            }

        /** Normalizes `#RRGGBB`, `RRGGBB`, `#RGB` or `AARRGGBB` into `#RRGGBB`. */
        fun normalizeCrosshairColorHex(raw: String): String {
            var cleaned = raw.trim()
                .uppercase(Locale.US)
                .replace(" ", "")
                .removePrefix("#")
            if (cleaned.startsWith("0X")) cleaned = cleaned.removePrefix("0X")
            val expanded = when {
                cleaned.length == 8 -> cleaned.takeLast(6)
                cleaned.length == 6 -> cleaned
                cleaned.length == 3 && cleaned.all(::isHexDigit) ->
                    cleaned.map { "$it$it" }.joinToString("")
                else -> return DEFAULT_CROSSHAIR_COLOR
            }
            if (expanded.length != 6 || !expanded.all(::isHexDigit)) {
                return DEFAULT_CROSSHAIR_COLOR
            }
            return "#$expanded"
        }

        internal fun slugify(raw: String): String {
            val slug = raw.trim().lowercase(Locale.US)
                .replace(Regex("[^a-z0-9]+"), "-")
                .trim('-')
            return slug.ifEmpty { "custom-game" }
        }

        private fun normalizePresetToken(raw: String, fallback: String): String {
            val token = raw.trim().lowercase(Locale.US)
                .replace('-', '_')
                .replace(Regex("\\s+"), "_")
            return token.ifEmpty { fallback }
        }

        private fun isHexDigit(ch: Char): Boolean =
            ch in '0'..'9' || ch in 'A'..'F'
    }
}

// ── Built-in flagship catalog ───────────────────────────────────────────────

/**
 * The 10 shipped flagship game profiles. They are immutable defaults; user
 * edits are layered on top as overrides inside [PerGameProfileStore].
 */
val BUILT_IN_GAME_PROFILES: List<GameSpatialProfile> = listOf(
    GameSpatialProfile(
        gameId = "cyberpunk-2077",
        title = "Cyberpunk 2077 / AAA RPG",
        packageOrExecutableNames = listOf(
            "Cyberpunk2077.exe",
            "cyberpunk2077",
            "Cyberpunk 2077",
            "com.cdprojektred.cyberpunk2077",
            "com.cdprojektred.cyberpunk",
            "com.cdprojektred.cyberpunk2077.cloud",
            "1091500",
        ),
        genre = GameGenre.RPG,
        refreshHz = 90,
        dimmingLevel = 4,
        screenDiagonalInches = 150f,
        curvatureDeg = 34f,
        distanceMeters = 2.2f,
        boseEqPreset = AudioEqPreset.CINEMA_BASS,
        crosshairEnabled = false,
        crosshairColorHex = "#F5B942",
        trackIrPreset = TrackIrPresets.OFF,
        dndShieldEnabled = true,
        thermalCapTier = ThermalCapTiers.BALANCED,
        customNotes = "AAA RPG tuning: cinema bass, 90Hz headroom lock, DND shield for immersion.",
    ),
    GameSpatialProfile(
        gameId = "tactical-fps",
        title = "Counter-Strike 2 / Valorant Tactical FPS",
        packageOrExecutableNames = listOf(
            "cs2.exe",
            "cs2",
            "csgo.exe",
            "counter-strike 2",
            "valorant.exe",
            "valorant",
            "com.valvesoftware.cs2",
            "com.valvesoftware.cstrike",
            "com.riotgames.valorant",
            "com.riotgames.valorantmobile",
        ),
        genre = GameGenre.FPS,
        refreshHz = 120,
        dimmingLevel = 4,
        screenDiagonalInches = 120f,
        curvatureDeg = 24f,
        distanceMeters = 1.8f,
        boseEqPreset = AudioEqPreset.GAMING_FOOTSTEPS,
        crosshairEnabled = true,
        crosshairColorHex = "#34D399",
        trackIrPreset = TrackIrPresets.OFF,
        dndShieldEnabled = true,
        thermalCapTier = ThermalCapTiers.PERFORMANCE,
        customNotes = "Tactical FPS: green dot reticle, boosted footsteps, 120Hz short-throw rig.",
    ),
    GameSpatialProfile(
        gameId = "sim-racing",
        title = "Assetto Corsa Competizione / iRacing",
        packageOrExecutableNames = listOf(
            "AssettoCorsaCompetizione.exe",
            "acs.exe",
            "acc.exe",
            "assettocorsa.exe",
            "Assetto Corsa",
            "assetto corsa competizione",
            "iRacingSim64DX11.exe",
            "iracing.exe",
            "iracing",
            "com.kunos.acc",
            "com.kunos.assettocorsa",
            "com.iracing.iracing",
        ),
        genre = GameGenre.RACING,
        refreshHz = 120,
        dimmingLevel = 3,
        screenDiagonalInches = 220f,
        curvatureDeg = 42f,
        distanceMeters = 2.0f,
        boseEqPreset = AudioEqPreset.CINEMA_BASS,
        crosshairEnabled = false,
        crosshairColorHex = "#38BDF8",
        trackIrPreset = TrackIrPresets.SMOOTH,
        dndShieldEnabled = false,
        thermalCapTier = ThermalCapTiers.PERFORMANCE,
        customNotes = "Sim racing: 220-inch wrap-around cockpit with 42 deg curvature and smooth head tracking.",
    ),
    GameSpatialProfile(
        gameId = "fighting-arena",
        title = "Street Fighter 6 / Tekken 8",
        packageOrExecutableNames = listOf(
            "StreetFighter6.exe",
            "sf6.exe",
            "sf6",
            "Street Fighter 6",
            "Tekken8.exe",
            "tekk8.exe",
            "Tekken 8",
            "com.capcom.streetfighter6",
            "com.capcom.sf6",
            "com.bandainamcoent.tekken8",
            "playstation 5",
            "ps5",
            "sony ps5",
            "xbox series x",
            "xbox series s",
        ),
        genre = GameGenre.FIGHTING,
        refreshHz = 120,
        dimmingLevel = 3,
        screenDiagonalInches = 150f,
        curvatureDeg = 20f,
        distanceMeters = 2.0f,
        boseEqPreset = AudioEqPreset.GAMING_FOOTSTEPS,
        crosshairEnabled = false,
        crosshairColorHex = "#FF3B5C",
        trackIrPreset = TrackIrPresets.OFF,
        dndShieldEnabled = true,
        thermalCapTier = ThermalCapTiers.BALANCED,
        customNotes = "Fighting arena: low-curvature 150-inch stage for frame-perfect reads, DND on.",
    ),
    GameSpatialProfile(
        gameId = "flight-sim-2024",
        title = "Microsoft Flight Simulator 2024",
        packageOrExecutableNames = listOf(
            "FlightSimulator2024.exe",
            "FlightSimulator.exe",
            "flightsimulator2024",
            "msfs2024",
            "msfs",
            "Microsoft Flight Simulator 2024",
            "com.microsoft.flightsimulator2024",
            "com.microsoft.flightsim",
        ),
        genre = GameGenre.FLIGHT_SIM,
        refreshHz = 90,
        dimmingLevel = 1,
        screenDiagonalInches = 260f,
        curvatureDeg = 45f,
        distanceMeters = 3.2f,
        boseEqPreset = AudioEqPreset.VOICE_CLARITY,
        crosshairEnabled = false,
        crosshairColorHex = "#38BDF8",
        trackIrPreset = TrackIrPresets.FULL_6DOF,
        dndShieldEnabled = false,
        thermalCapTier = ThermalCapTiers.PERFORMANCE,
        customNotes = "Flight sim: 260-inch panorama, full 6DoF head tracking, voice clarity for ATC comms.",
    ),
    GameSpatialProfile(
        gameId = "elden-ring",
        title = "Elden Ring / Dark Souls",
        packageOrExecutableNames = listOf(
            "eldenring.exe",
            "elden ring",
            "DarkSouls3.exe",
            "DarkSoulsRemastered.exe",
            "darksouls3",
            "sekiro.exe",
            "com.bandainamcoent.eldenring",
            "com.fromsoftware.eldenring",
            "com.fromsoftware.darksouls",
        ),
        genre = GameGenre.RPG,
        refreshHz = 90,
        dimmingLevel = 5,
        screenDiagonalInches = 150f,
        curvatureDeg = 32f,
        distanceMeters = 2.2f,
        boseEqPreset = AudioEqPreset.CINEMA_BASS,
        crosshairEnabled = false,
        crosshairColorHex = "#F5B942",
        trackIrPreset = TrackIrPresets.OFF,
        dndShieldEnabled = true,
        thermalCapTier = ThermalCapTiers.BALANCED,
        customNotes = "Souls-like: max electrochromic dimming for dark dungeons with cinematic bass.",
    ),
    GameSpatialProfile(
        gameId = "hades-indie-120",
        title = "Hades II / Indie 120Hz",
        packageOrExecutableNames = listOf(
            "Hades2.exe",
            "hades2",
            "Hades II",
            "Hades.exe",
            "Hades",
            "com.supergiantgames.hades2",
            "com.supergiantgames.hadesii",
            "com.supergiantgames.hades",
            "steam deck",
            "steamdeck",
        ),
        genre = GameGenre.RPG,
        refreshHz = 120,
        dimmingLevel = 3,
        screenDiagonalInches = 110f,
        curvatureDeg = 18f,
        distanceMeters = 1.7f,
        boseEqPreset = AudioEqPreset.GAMING_FOOTSTEPS,
        crosshairEnabled = false,
        crosshairColorHex = "#A78BFA",
        trackIrPreset = TrackIrPresets.OFF,
        dndShieldEnabled = false,
        thermalCapTier = ThermalCapTiers.PERFORMANCE,
        customNotes = "Indie 120Hz: compact close-range panel tuned for fast isometric action.",
    ),
    GameSpatialProfile(
        gameId = "retro-crt",
        title = "Retro SNES/PS1 CRT",
        packageOrExecutableNames = listOf(
            "retroarch",
            "RetroArch.exe",
            "com.retroarch",
            "com.retroarch.aarch64",
            "snes9x.exe",
            "snes9x",
            "duckstation.exe",
            "duckstation",
            "me.duckstation",
            "pcsx2.exe",
            "pcsx2",
            "epsxe.exe",
            "mame.exe",
            "com.snes9x",
            "nintendo switch",
            "switch",
        ),
        genre = GameGenre.RETRO,
        refreshHz = 72,
        dimmingLevel = 5,
        screenDiagonalInches = 200f,
        curvatureDeg = 40f,
        distanceMeters = 2.4f,
        boseEqPreset = AudioEqPreset.BOSE_SPATIAL,
        crosshairEnabled = false,
        crosshairColorHex = "#F8FAFC",
        trackIrPreset = TrackIrPresets.OFF,
        dndShieldEnabled = true,
        thermalCapTier = ThermalCapTiers.COOL,
        customNotes = "Retro CRT: 72Hz phosphor-style pacing, deep dimming, 200-inch curved tube illusion.",
    ),
    GameSpatialProfile(
        gameId = "blood-hunt-xr",
        title = "Blood Hunt XR",
        packageOrExecutableNames = listOf(
            "blood-hunt",
            "bloodhunt",
            "Blood Hunt",
            "Blood Hunt XR",
            "com.bloodaura.bloodhunt",
            "com.bloodaura.bloodxr",
            "com.bloodaura.bloodhuntxr",
            "blood xr native",
        ),
        genre = GameGenre.BLOOD_XR,
        refreshHz = 120,
        dimmingLevel = 4,
        screenDiagonalInches = 160f,
        curvatureDeg = 30f,
        distanceMeters = 1.8f,
        boseEqPreset = AudioEqPreset.BOSE_SPATIAL,
        crosshairEnabled = true,
        crosshairColorHex = "#FF3B5C",
        trackIrPreset = TrackIrPresets.OFF,
        dndShieldEnabled = true,
        thermalCapTier = ThermalCapTiers.PERFORMANCE,
        customNotes = "Native Blood XR hunter: crimson reticle, spatial audio, 120Hz cockpit.",
    ),
    GameSpatialProfile(
        gameId = "aura-pulse-120",
        title = "Aura Pulse 120Hz",
        packageOrExecutableNames = listOf(
            "aura-pulse",
            "aurapulse",
            "Aura Pulse",
            "Aura Pulse 120Hz",
            "com.bloodaura.aurapulse",
            "com.bloodaura.aura.pulse",
            "aura_pulse_120",
        ),
        genre = GameGenre.STRATEGY,
        refreshHz = 120,
        dimmingLevel = 2,
        screenDiagonalInches = 180f,
        curvatureDeg = 24f,
        distanceMeters = 1.9f,
        boseEqPreset = AudioEqPreset.CINEMA_BASS,
        crosshairEnabled = true,
        crosshairColorHex = "#38BDF8",
        trackIrPreset = TrackIrPresets.OFF,
        dndShieldEnabled = false,
        thermalCapTier = ThermalCapTiers.PERFORMANCE,
        customNotes = "Aura Pulse 120Hz: wide spatial command board with cyan pulse reticle.",
    ),
)

/** Convenience lookup object for the immutable built-in catalog. */
object BuiltInGameProfiles {
    val ALL: List<GameSpatialProfile> = BUILT_IN_GAME_PROFILES
    val PROFILES: List<GameSpatialProfile> get() = ALL

    fun byId(gameId: String): GameSpatialProfile? =
        ALL.firstOrNull { it.gameId.equals(gameId.trim(), ignoreCase = true) }

    fun forGenre(genre: GameGenre): List<GameSpatialProfile> = ALL.filter { it.genre == genre }
}

// ── Matching ────────────────────────────────────────────────────────────────

enum class GameMatchKind {
    EXACT_PACKAGE,
    EXACT_TITLE,
    ALIAS,
    GENRE_FALLBACK,
}

data class GameMatchResult(
    val profile: GameSpatialProfile,
    val score: Int,
    val kind: GameMatchKind,
    val matchedToken: String? = null,
)

/**
 * Deterministic auto-matcher for Android packages, Steam/Moonlight window
 * titles, DP-In EDID console names and genre keywords.
 *
 * Scoring tiers (highest wins, first catalog entry wins ties):
 *  - exact package / executable alias: 1000
 *  - exact case-insensitive title: 950
 *  - alias contained in title / package segment: 600..810
 *  - console/EDID source alias: 620..700
 *  - shared significant title token: 430+
 *  - genre keyword fallback: 250+
 */
object GameProfileMatcher {
    private val GENERIC_TOKENS: Set<String> = setOf(
        "game", "games", "gaming", "profile", "mode", "pro", "plus", "ultra",
        "android", "windows", "steam", "moonlight", "bloodaura", "com", "org", "net",
        "xbox", "playstation", "sony", "nintendo", "switch", "microsoft", "edition",
        "deluxe", "remastered", "native", "window", "mobile", "cloud",
    )

    private val GENRE_KEYWORDS: Map<GameGenre, List<String>> = mapOf(
        GameGenre.FPS to listOf(
            "fps", "first person shooter", "shooter", "counter-strike", "counter strike", "cs2",
            "csgo", "valorant", "call of duty", "cod", "battlefield", "apex legends", "overwatch",
            "halo", "destiny", "titanfall", "splitgate", "crossfire", "rainbow six",
        ),
        GameGenre.RACING to listOf(
            "racing", "race", "racer", "assetto", "iracing", "forza", "gran turismo",
            "f1 2024", "f1 2025", "dirt rally", "rally", "need for speed", "kart", "motogp",
        ),
        GameGenre.FIGHTING to listOf(
            "fighting", "fighter", "street fighter", "tekken", "guilty gear", "mortal kombat",
            "smash bros", "super smash", "king of fighters", "kof", "soulcalibur", "virtua fighter",
        ),
        GameGenre.RPG to listOf(
            "rpg", "role playing", "cyberpunk", "witcher", "skyrim", "elder scrolls",
            "final fantasy", "elden ring", "dark souls", "sekiro", "baldur", "hades",
            "persona", "fallout", "diablo", "mass effect", "dragon quest",
        ),
        GameGenre.FLIGHT_SIM to listOf(
            "flight sim", "flight simulator", "flightsim", "msfs", "x-plane", "xplane",
            "ace combat", "elite dangerous", "star citizen", "dovetail", "microsoft flight",
        ),
        GameGenre.RETRO to listOf(
            "retro", "crt", "snes", "super nintendo", "nes", "ps1", "playstation 1", "psx",
            "sega genesis", "mega drive", "arcade", "emulator", "retroarch", "duckstation",
            "snes9x", "pcsx2", "mame", "gba", "game boy",
        ),
        GameGenre.STRATEGY to listOf(
            "strategy", "rts", "turn-based", "turn based", "4x", "civilization", "starcraft",
            "age of empires", "total war", "xcom", "command and conquer", "command & conquer",
            "tower defense", "aura pulse", "aurapulse", "fleet command",
        ),
        GameGenre.BLOOD_XR to listOf(
            "blood xr", "blood hunt", "bloodhunt", "veinshot", "aura hub", "spatial native",
            "xr native",
        ),
    )

    /** Returns the best matching profile, or null when nothing scores above zero. */
    fun match(
        packageName: String? = null,
        windowTitle: String? = null,
        consoleSource: String? = null,
        profiles: List<GameSpatialProfile> = BUILT_IN_GAME_PROFILES,
        allowGenreFallback: Boolean = true,
    ): GameMatchResult? {
        if (profiles.isEmpty()) return null
        val pkg = normalizeText(packageName)
        val title = normalizeText(windowTitle)
        val source = normalizeText(consoleSource)
        if (pkg.isEmpty() && title.isEmpty() && source.isEmpty()) return null

        val titleCompact = compact(title)
        val pkgCompact = compact(pkg)
        val sourceCompact = compact(source)
        val genre = if (allowGenreFallback) detectGenre(listOf(pkg, title, source).filter { it.isNotEmpty() }.joinToString(" ")) else null
        val genreHits = if (genre != null) countGenreHits(genre, listOf(pkg, title, source).joinToString(" ")) else 0

        var best: GameMatchResult? = null

        for (profile in profiles) {
            var candidate = scoreProfile(
                profile = profile,
                pkg = pkg,
                title = title,
                source = source,
                titleCompact = titleCompact,
                pkgCompact = pkgCompact,
                sourceCompact = sourceCompact,
            )
            if (genre != null && profile.genre == genre) {
                val fallbackScore = GENRE_FALLBACK_BASE + genreHits * 10
                if (candidate == null || fallbackScore > candidate.score) {
                    val keyword = GENRE_KEYWORDS[genre].orEmpty().firstOrNull { matchesKeyword(listOf(pkg, title, source).joinToString(" "), it) }
                    candidate = GameMatchResult(
                        profile = profile,
                        score = fallbackScore,
                        kind = GameMatchKind.GENRE_FALLBACK,
                        matchedToken = keyword ?: genre.wire,
                    )
                }
            }
            if (candidate != null && (best == null || candidate.score > best.score)) {
                best = candidate
            }
        }
        return best
    }

    fun matchProfile(
        packageName: String? = null,
        windowTitle: String? = null,
        consoleSource: String? = null,
        profiles: List<GameSpatialProfile> = BUILT_IN_GAME_PROFILES,
    ): GameSpatialProfile? = match(packageName, windowTitle, consoleSource, profiles)?.profile

    /** Resolves a genre from free-form package/title/EDID text. */
    fun detectGenre(rawText: String): GameGenre? {
        val text = normalizeText(rawText)
        if (text.isEmpty()) return null
        var bestGenre: GameGenre? = null
        var bestHits = 0
        for (genre in GameGenre.entries) {
            val hits = countGenreHits(genre, text)
            if (hits > bestHits) {
                bestHits = hits
                bestGenre = genre
            }
        }
        return bestGenre
    }

    private fun countGenreHits(genre: GameGenre, rawText: String): Int {
        val text = normalizeText(rawText)
        if (text.isEmpty()) return 0
        return GENRE_KEYWORDS[genre].orEmpty().count { matchesKeyword(text, it) }
    }

    private fun matchesKeyword(normalizedText: String, keyword: String): Boolean {
        val key = normalizeText(keyword)
        if (key.isEmpty()) return false
        if (key.length <= 3) {
            // Short acronyms (fps, rts, 4x, cod, kof) must match a whole token.
            return normalizedText.split(Regex("[^a-z0-9]+")).any { it == key }
        }
        if (key.contains(' ')) {
            return normalizedText.contains(key) || compact(normalizedText).contains(compact(key))
        }
        return containsPhrase(normalizedText, key) || compact(normalizedText).contains(compact(key))
    }

    private fun scoreProfile(
        profile: GameSpatialProfile,
        pkg: String,
        title: String,
        source: String,
        titleCompact: String,
        pkgCompact: String,
        sourceCompact: String,
    ): GameMatchResult? {
        var best: GameMatchResult? = null
        fun consider(score: Int, kind: GameMatchKind, token: String?) {
            if (best == null || score > best!!.score) {
                best = GameMatchResult(profile = profile, score = score, kind = kind, matchedToken = token)
            }
        }

        val profileTitle = normalizeText(profile.title)
        val aliases = (profile.packageOrExecutableNames + profile.gameId + profileTitle)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase(Locale.US) }

        for (aliasRaw in aliases) {
            val alias = normalizeText(aliasRaw)
            if (alias.isEmpty()) continue
            val base = alias.removeSuffix(".exe")
                .removeSuffix(".x86_64")
                .removeSuffix(".app")
                .removeSuffix(".bin")
                .trim()
            val baseCompact = compact(base)
            val aliasCompact = compact(alias)

            // 1. Exact package / executable name.
            if (pkg.isNotEmpty() && (pkg == alias || pkg == base)) {
                consider(SCORE_EXACT_PACKAGE, GameMatchKind.EXACT_PACKAGE, aliasRaw)
            }
            if (pkgCompact.isNotEmpty() && pkgCompact == aliasCompact && aliasCompact.length >= 3) {
                consider(SCORE_EXACT_PACKAGE - 10, GameMatchKind.EXACT_PACKAGE, aliasRaw)
            }

            // 2. Exact case-insensitive title (or profile title).
            if (title.isNotEmpty() && (title == alias || title == base || title == profileTitle)) {
                consider(SCORE_EXACT_TITLE, GameMatchKind.EXACT_TITLE, aliasRaw)
            }

            // 3. Alias contained in a window title.
            if (title.isNotEmpty() && base.length >= 3) {
                if (containsPhrase(title, base)) {
                    consider(SCORE_TITLE_ALIAS + base.length.coerceAtMost(30), GameMatchKind.ALIAS, aliasRaw)
                }
                if (baseCompact.length >= 4 && titleCompact.contains(baseCompact)) {
                    consider(SCORE_TITLE_COMPACT + baseCompact.length.coerceAtMost(30), GameMatchKind.ALIAS, aliasRaw)
                }
            }

            // 4. Package segment / substring match (reverse-DNS Android packages).
            if (pkg.isNotEmpty() && base.length >= 3) {
                val segments = pkg.split('.', ':', '/', '_')
                if (segments.any { it == base }) {
                    consider(SCORE_PACKAGE_SEGMENT, GameMatchKind.ALIAS, aliasRaw)
                } else if (base.length >= 4 && pkg.contains(base)) {
                    consider(SCORE_PACKAGE_SUBSTRING, GameMatchKind.ALIAS, aliasRaw)
                }
                if (baseCompact.length >= 4 && pkgCompact.contains(baseCompact)) {
                    consider(SCORE_PACKAGE_SUBSTRING - 10, GameMatchKind.ALIAS, aliasRaw)
                }
            }

            // 5. DP-In EDID / console source match.
            if (source.isNotEmpty() && base.length >= 3) {
                if (source == base || containsPhrase(source, base)) {
                    consider(SCORE_SOURCE_ALIAS + base.length.coerceAtMost(20), GameMatchKind.ALIAS, aliasRaw)
                }
                if (baseCompact.length >= 4 && sourceCompact.contains(baseCompact)) {
                    consider(SCORE_SOURCE_COMPACT, GameMatchKind.ALIAS, aliasRaw)
                }
            }
        }

        // 6. Shared significant tokens across title/source and profile metadata.
        val queryTokens = tokenize(listOf(pkg, title, source).joinToString(" "))
        if (queryTokens.isNotEmpty()) {
            val profileTokens = tokenize(
                (listOf(profile.title) + profile.packageOrExecutableNames).joinToString(" "),
            )
            val overlap = queryTokens.intersect(profileTokens)
            if (overlap.isNotEmpty()) {
                consider(
                    SCORE_TOKEN_OVERLAP + overlap.size.coerceAtMost(5) * 15,
                    GameMatchKind.ALIAS,
                    overlap.first(),
                )
            }
        }
        return best
    }

    private fun tokenize(text: String): List<String> =
        normalizeText(text)
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 4 && it !in GENERIC_TOKENS }

    private fun normalizeText(raw: String?): String =
        raw?.trim()?.lowercase(Locale.US)?.replace(Regex("\\s+"), " ").orEmpty()

    private fun compact(raw: String): String =
        raw.lowercase(Locale.US).filter { it in 'a'..'z' || it in '0'..'9' }

    /** Whole-phrase containment with word/digit boundaries on both ends. */
    private fun containsPhrase(haystackLower: String, needleLower: String): Boolean {
        if (needleLower.isEmpty() || haystackLower.length < needleLower.length) return false
        var from = 0
        while (true) {
            val idx = haystackLower.indexOf(needleLower, from)
            if (idx < 0) return false
            val beforeOk = idx == 0 || !haystackLower[idx - 1].isLetterOrDigit()
            val after = idx + needleLower.length
            val afterOk = after >= haystackLower.length || !haystackLower[after].isLetterOrDigit()
            if (beforeOk && afterOk) return true
            from = idx + 1
        }
    }

    private const val SCORE_EXACT_PACKAGE: Int = 1000
    private const val SCORE_EXACT_TITLE: Int = 950
    private const val SCORE_TITLE_COMPACT: Int = 760
    private const val SCORE_TITLE_ALIAS: Int = 720
    private const val SCORE_PACKAGE_SEGMENT: Int = 700
    private const val SCORE_SOURCE_COMPACT: Int = 650
    private const val SCORE_SOURCE_ALIAS: Int = 620
    private const val SCORE_PACKAGE_SUBSTRING: Int = 600
    private const val SCORE_TOKEN_OVERLAP: Int = 430
    private const val GENRE_FALLBACK_BASE: Int = 250
}

// ── Command compiler ────────────────────────────────────────────────────────

internal fun compileGameSpatialCommands(profile: GameSpatialProfile): List<AuraCommand> {
    val clean = profile.normalized()
    return listOf(
        SwitchModeCommand(mode = AuraMode.HYPER_GAMING),
        SetRefreshRateCommand(hz = clean.refreshHz),
        SetElectrochromicDimmingCommand(level = clean.dimmingLevel, auto = false),
        AudioControlCommand(eqPreset = clean.boseEqPreset, spatialAnchorAudio = true),
        GamingProfileCommand(
            dpInEnabled = true,
            lowLatencyMode = true,
            fpsOverlay = true,
            crosshairHud = clean.crosshairEnabled,
        ),
        ArrangeWorkspaceCommand(
            layout = WorkspaceLayout.GAMING_COCKPIT,
            radiusMeters = clean.distanceMeters,
            curvatureDeg = clean.curvatureDeg,
        ),
    )
}

/**
 * Compiles a profile into the ordered spatial command sequence:
 * mode → refresh → dimming → audio → gaming HUD → workspace geometry.
 */
fun toAuraCommands(profile: GameSpatialProfile): List<AuraCommand> =
    compileGameSpatialCommands(profile)

/** Receiver extension sugar for `profile.toAuraCommands()`. */
@JvmName("profileToAuraCommands")
fun GameSpatialProfile.toAuraCommands(): List<AuraCommand> =
    compileGameSpatialCommands(this)

// ── Archive + state ─────────────────────────────────────────────────────────

const val GAME_PROFILE_ARCHIVE_SCHEMA_VERSION: Int = 1

/** Portable JSON archive of resolved + custom game profiles. */
@Serializable
data class GameProfileArchive(
    val schemaVersion: Int = GAME_PROFILE_ARCHIVE_SCHEMA_VERSION,
    val exportedAtMillis: Long = 0L,
    val activeProfileId: String? = null,
    val profiles: List<GameSpatialProfile> = emptyList(),
)

/**
 * Observable store state. Built-ins stay immutable in [builtInProfiles];
 * user edits to built-ins live in [overrides] keyed by built-in gameId, and
 * brand-new user games live in [customProfiles].
 */
data class GameProfileStoreState(
    val builtInProfiles: List<GameSpatialProfile> = BUILT_IN_GAME_PROFILES,
    val overrides: Map<String, GameSpatialProfile> = emptyMap(),
    val customProfiles: List<GameSpatialProfile> = emptyList(),
    val activeProfile: GameSpatialProfile? = null,
    val lastMatch: GameMatchResult? = null,
) {
    /** Effective catalog: built-ins with overrides applied, then custom games. */
    val profiles: List<GameSpatialProfile>
        get() = builtInProfiles.map { overrides[it.gameId] ?: it } + customProfiles

    val allProfiles: List<GameSpatialProfile> get() = profiles

    val resolvedProfiles: List<GameSpatialProfile> get() = profiles

    val userProfiles: List<GameSpatialProfile> get() = customProfiles

    val activeProfileId: String? get() = activeProfile?.gameId

    val overrideCount: Int get() = overrides.size

    val customProfileCount: Int get() = customProfiles.size

    val hasOverrides: Boolean get() = overrides.isNotEmpty()

    fun profileById(gameId: String): GameSpatialProfile? {
        val key = gameId.trim()
        if (key.isEmpty()) return null
        val builtIn = builtInProfiles.firstOrNull { it.gameId.equals(key, ignoreCase = true) }
        if (builtIn != null) return overrides[builtIn.gameId] ?: builtIn
        return customProfiles.firstOrNull { it.gameId.equals(key, ignoreCase = true) }
    }

    fun overrideFor(gameId: String): GameSpatialProfile? {
        val builtIn = builtInProfiles.firstOrNull { it.gameId.equals(gameId.trim(), ignoreCase = true) }
            ?: return null
        return overrides[builtIn.gameId]
    }

    fun isOverridden(gameId: String): Boolean = overrideFor(gameId) != null
}

/**
 * Per-game spatial profile engine with built-in catalog, auto-matching,
 * command compilation, override layering and JSON archive import/export.
 */
class PerGameProfileStore(
    private val clock: () -> Long = { System.currentTimeMillis() },
    initialOverrides: List<GameSpatialProfile> = emptyList(),
    initialCustomProfiles: List<GameSpatialProfile> = emptyList(),
) {
    private val lock = Any()

    private val _state: MutableStateFlow<GameProfileStoreState>
    val state: StateFlow<GameProfileStoreState>

    init {
        var builtIns = BUILT_IN_GAME_PROFILES
        var overrides = linkedMapOf<String, GameSpatialProfile>()
        var customs = mutableListOf<GameSpatialProfile>()
        for (raw in initialOverrides) {
            val normalized = raw.normalized()
            val builtIn = builtIns.firstOrNull { it.gameId.equals(normalized.gameId, ignoreCase = true) }
            if (builtIn != null) {
                val canonical = normalized.copy(gameId = builtIn.gameId)
                if (canonical != builtIn) overrides[builtIn.gameId] = canonical
            } else {
                val existing = customs.firstOrNull { it.gameId.equals(normalized.gameId, ignoreCase = true) }
                val id = existing?.gameId ?: normalized.gameId
                customs = customs.filterNot { it.gameId.equals(id, ignoreCase = true) }.toMutableList()
                customs += normalized.copy(gameId = id)
            }
        }
        for (raw in initialCustomProfiles) {
            val normalized = raw.normalized()
            val builtIn = builtIns.firstOrNull { it.gameId.equals(normalized.gameId, ignoreCase = true) }
            if (builtIn != null) {
                val canonical = normalized.copy(gameId = builtIn.gameId)
                if (canonical != builtIn) overrides[builtIn.gameId] = canonical
            } else {
                val existing = customs.firstOrNull { it.gameId.equals(normalized.gameId, ignoreCase = true) }
                val id = existing?.gameId ?: normalized.gameId
                customs = customs.filterNot { it.gameId.equals(id, ignoreCase = true) }.toMutableList()
                customs += normalized.copy(gameId = id)
            }
        }
        builtIns = builtIns.toList()
        val initial = GameProfileStoreState(
            builtInProfiles = builtIns,
            overrides = overrides.toMap(),
            customProfiles = customs.toList(),
        )
        _state = MutableStateFlow(initial)
        state = _state
    }

    val current: GameProfileStoreState get() = _state.value

    private fun mutate(transform: (GameProfileStoreState) -> GameProfileStoreState): GameProfileStoreState =
        synchronized(lock) {
            val next = transform(_state.value)
            _state.value = next
            next
        }

    // ── Queries ─────────────────────────────────────────────────────────────

    fun getProfile(gameId: String): GameSpatialProfile? = _state.value.profileById(gameId)

    fun findProfile(gameId: String): GameSpatialProfile? = getProfile(gameId)

    fun listProfiles(): List<GameSpatialProfile> = _state.value.profiles

    val profiles: List<GameSpatialProfile> get() = _state.value.profiles

    val builtInProfiles: List<GameSpatialProfile> get() = _state.value.builtInProfiles

    fun isBuiltIn(gameId: String): Boolean =
        _state.value.builtInProfiles.any { it.gameId.equals(gameId.trim(), ignoreCase = true) }

    fun isOverridden(gameId: String): Boolean = _state.value.isOverridden(gameId)

    fun setActiveProfile(gameId: String): GameSpatialProfile? {
        val profile = getProfile(gameId) ?: return null
        mutate { it.copy(activeProfile = profile) }
        return profile
    }

    // ── CRUD + override layering ────────────────────────────────────────────

    /**
     * Creates or updates a profile. If the gameId matches a built-in profile
     * the edit is stored as an override; otherwise it becomes a custom profile.
     */
    fun upsertProfile(profile: GameSpatialProfile): GameSpatialProfile {
        val normalized = profile.normalized()
        val next = mutate { state ->
            val builtIn = state.builtInProfiles.firstOrNull {
                it.gameId.equals(normalized.gameId, ignoreCase = true)
            }
            if (builtIn != null) {
                val canonical = normalized.copy(gameId = builtIn.gameId)
                val updatedOverrides = if (canonical == builtIn) {
                    state.overrides - builtIn.gameId
                } else {
                    state.overrides + (builtIn.gameId to canonical)
                }
                val updatedActive = state.activeProfile?.let { active ->
                    if (active.gameId.equals(builtIn.gameId, ignoreCase = true)) canonical else active
                }
                state.copy(
                    overrides = updatedOverrides,
                    customProfiles = state.customProfiles.filterNot {
                        it.gameId.equals(builtIn.gameId, ignoreCase = true)
                    },
                    activeProfile = updatedActive,
                )
            } else {
                val existing = state.customProfiles.firstOrNull {
                    it.gameId.equals(normalized.gameId, ignoreCase = true)
                }
                val resolved = normalized.copy(gameId = existing?.gameId ?: normalized.gameId)
                val updatedCustoms = state.customProfiles.filterNot {
                    it.gameId.equals(resolved.gameId, ignoreCase = true)
                } + resolved
                val updatedActive = state.activeProfile?.let { active ->
                    if (active.gameId.equals(resolved.gameId, ignoreCase = true)) resolved else active
                }
                state.copy(
                    customProfiles = updatedCustoms,
                    activeProfile = updatedActive,
                )
            }
        }
        return next.profileById(normalized.gameId) ?: normalized
    }

    fun saveProfile(profile: GameSpatialProfile): GameSpatialProfile = upsertProfile(profile)

    fun addProfile(profile: GameSpatialProfile): GameSpatialProfile = upsertProfile(profile)

    fun updateProfile(
        gameId: String,
        transform: (GameSpatialProfile) -> GameSpatialProfile,
    ): GameSpatialProfile? {
        val existing = getProfile(gameId) ?: return null
        return upsertProfile(transform(existing))
    }

    /**
     * Deletes a custom profile, or clears an override on a built-in profile.
     * Returns false for untouched built-ins or unknown ids.
     */
    fun deleteProfile(gameId: String): Boolean = synchronized(lock) {
        val state = _state.value
        val key = gameId.trim()
        if (key.isEmpty()) return false
        val custom = state.customProfiles.firstOrNull { it.gameId.equals(key, ignoreCase = true) }
        if (custom != null) {
            _state.value = state.copy(
                customProfiles = state.customProfiles.filterNot { it.gameId.equals(custom.gameId, ignoreCase = true) },
                activeProfile = state.activeProfile?.takeUnless { it.gameId.equals(custom.gameId, ignoreCase = true) },
            )
            return true
        }
        val builtIn = state.builtInProfiles.firstOrNull { it.gameId.equals(key, ignoreCase = true) }
        if (builtIn != null && state.overrides.containsKey(builtIn.gameId)) {
            _state.value = state.copy(
                overrides = state.overrides - builtIn.gameId,
                activeProfile = state.activeProfile?.let { active ->
                    if (active.gameId.equals(builtIn.gameId, ignoreCase = true)) builtIn else active
                },
            )
            return true
        }
        false
    }

    /** Clears any user override for [gameId] and returns the pristine built-in. */
    fun resetToBuiltIn(gameId: String): GameSpatialProfile? {
        val key = gameId.trim()
        val next = mutate { state ->
            val builtIn = state.builtInProfiles.firstOrNull { it.gameId.equals(key, ignoreCase = true) }
                ?: return@mutate state
            val active = state.activeProfile?.let { currentProfile ->
                if (currentProfile.gameId.equals(builtIn.gameId, ignoreCase = true)) builtIn else currentProfile
            }
            state.copy(
                overrides = state.overrides - builtIn.gameId,
                activeProfile = active,
            )
        }
        return next.builtInProfiles.firstOrNull { it.gameId.equals(key, ignoreCase = true) }
    }

    /** Clears all built-in overrides (custom profiles are preserved). */
    fun resetAllToBuiltIn(): GameProfileStoreState = mutate { state ->
        val active = state.activeProfile?.let { activeProfile ->
            state.builtInProfiles.firstOrNull { it.gameId.equals(activeProfile.gameId, ignoreCase = true) }
                ?: activeProfile
        }
        state.copy(overrides = emptyMap(), activeProfile = active)
    }

    fun clearCustomProfiles(): GameProfileStoreState = mutate { state ->
        val active = state.activeProfile?.takeUnless { activeProfile ->
            state.customProfiles.any { it.gameId.equals(activeProfile.gameId, ignoreCase = true) }
        }
        state.copy(customProfiles = emptyList(), activeProfile = active)
    }

    // ── Matching ────────────────────────────────────────────────────────────

    /**
     * Auto-detects the best game profile for an Android package, Steam/Moonlight
     * window title and/or USB-C DP-In EDID source, updating [state] with the
     * match result and active profile.
     */
    fun matchGame(
        packageName: String? = null,
        windowTitle: String? = null,
        consoleSource: String? = null,
    ): GameSpatialProfile? = matchGameDetailed(packageName, windowTitle, consoleSource)?.profile

    fun matchGameDetailed(
        packageName: String? = null,
        windowTitle: String? = null,
        consoleSource: String? = null,
    ): GameMatchResult? {
        val result = GameProfileMatcher.match(
            packageName = packageName,
            windowTitle = windowTitle,
            consoleSource = consoleSource,
            profiles = current.profiles,
        )
        mutate { state ->
            state.copy(
                lastMatch = result,
                activeProfile = result?.profile ?: state.activeProfile,
            )
        }
        return result
    }

    // ── Command compilation ─────────────────────────────────────────────────

    fun toAuraCommands(profile: GameSpatialProfile): List<AuraCommand> =
        compileGameSpatialCommands(profile)

    fun commandsFor(gameId: String): List<AuraCommand>? =
        getProfile(gameId)?.let { compileGameSpatialCommands(it) }

    // ── JSON import / export ────────────────────────────────────────────────

    /** Exports the full resolved catalog (overrides + custom games included). */
    fun exportArchiveJson(pretty: Boolean = true): String = synchronized(lock) {
        val state = _state.value
        val archive = GameProfileArchive(
            schemaVersion = GAME_PROFILE_ARCHIVE_SCHEMA_VERSION,
            exportedAtMillis = clock(),
            activeProfileId = state.activeProfile?.gameId,
            profiles = state.profiles,
        )
        val json = if (pretty) AuraJson.pretty else AuraJson.state
        json.encodeToString(GameProfileArchive.serializer(), archive)
    }

    fun exportArchive(): String = exportArchiveJson()

    fun exportJson(): String = exportArchiveJson()

    /** Exports an arbitrary list of profiles as a JSON array. */
    fun exportProfilesJson(
        profiles: List<GameSpatialProfile> = listProfiles(),
        pretty: Boolean = true,
    ): String {
        val json = if (pretty) AuraJson.pretty else AuraJson.state
        return json.encodeToString(ListSerializer(GameSpatialProfile.serializer()), profiles)
    }

    /**
     * Replaces store overrides/custom profiles from a JSON archive. Malformed or
     * future-versioned documents return false and leave the store unchanged.
     */
    fun importArchiveJson(json: String): Boolean {
        val trimmed = json.trim()
        if (trimmed.isEmpty()) return false
        val decodedDocument: Pair<List<GameSpatialProfile>, String?> = runCatching {
            val list = AuraJson.state.decodeFromString(
                ListSerializer(GameSpatialProfile.serializer()),
                trimmed,
            )
            list to null
        }.recoverCatching {
            val single = AuraJson.state.decodeFromString(GameSpatialProfile.serializer(), trimmed)
            require(single.gameId.isNotBlank())
            val normalized = single.normalized()
            listOf(normalized) to normalized.gameId
        }.recoverCatching {
            val archive = AuraJson.state.decodeFromString(GameProfileArchive.serializer(), trimmed)
            require(archive.schemaVersion in 1..GAME_PROFILE_ARCHIVE_SCHEMA_VERSION) {
                "Unsupported game profile archive schema: ${archive.schemaVersion}"
            }
            archive.profiles to archive.activeProfileId
        }.getOrNull() ?: return false
        val decoded = decodedDocument.first
        val requestedActiveId = decodedDocument.second

        synchronized(lock) {
            val state = _state.value
            val newOverrides = linkedMapOf<String, GameSpatialProfile>()
            val newCustoms = mutableListOf<GameSpatialProfile>()
            for (raw in decoded) {
                val normalized = raw.normalized()
                val builtIn = state.builtInProfiles.firstOrNull {
                    it.gameId.equals(normalized.gameId, ignoreCase = true)
                }
                if (builtIn != null) {
                    val canonical = normalized.copy(gameId = builtIn.gameId)
                    if (canonical != builtIn) newOverrides[builtIn.gameId] = canonical
                } else {
                    val existing = newCustoms.firstOrNull {
                        it.gameId.equals(normalized.gameId, ignoreCase = true)
                    }
                    val id = existing?.gameId ?: normalized.gameId
                    newCustoms.removeAll { it.gameId.equals(id, ignoreCase = true) }
                    newCustoms += normalized.copy(gameId = id)
                }
            }
            val active = requestedActiveId?.let { activeId ->
                val builtIn = state.builtInProfiles.firstOrNull {
                    it.gameId.equals(activeId, ignoreCase = true)
                }
                when {
                    builtIn != null -> newOverrides[builtIn.gameId] ?: builtIn
                    else -> newCustoms.firstOrNull {
                        it.gameId.equals(activeId, ignoreCase = true)
                    }
                }
            }
            _state.value = state.copy(
                overrides = newOverrides.toMap(),
                customProfiles = newCustoms.toList(),
                activeProfile = active,
                lastMatch = null,
            )
        }
        return true
    }

    fun importArchive(json: String): Boolean = importArchiveJson(json)

    fun importJson(json: String): Boolean = importArchiveJson(json)

    /**
     * Merges a JSON array, single profile or archive object into the store.
     * Returns the saved profiles or null when the JSON cannot be decoded.
     */
    fun importProfilesJson(json: String): List<GameSpatialProfile>? {
        val trimmed = json.trim()
        if (trimmed.isEmpty()) return null
        val decoded: List<GameSpatialProfile> = runCatching {
            AuraJson.state.decodeFromString(ListSerializer(GameSpatialProfile.serializer()), trimmed)
        }.recoverCatching {
            val single = AuraJson.state.decodeFromString(GameSpatialProfile.serializer(), trimmed)
            require(single.gameId.isNotBlank())
            listOf(single)
        }.recoverCatching {
            val archive = AuraJson.state.decodeFromString(GameProfileArchive.serializer(), trimmed)
            require(archive.schemaVersion in 1..GAME_PROFILE_ARCHIVE_SCHEMA_VERSION)
            archive.profiles
        }.getOrNull() ?: return null
        return decoded.map { upsertProfile(it) }
    }

    companion object {
        const val ARCHIVE_SCHEMA_VERSION: Int = GAME_PROFILE_ARCHIVE_SCHEMA_VERSION

        val BUILT_IN_PROFILES: List<GameSpatialProfile> get() = BUILT_IN_GAME_PROFILES
        val builtInProfiles: List<GameSpatialProfile> get() = BUILT_IN_GAME_PROFILES

        fun builtInProfile(gameId: String): GameSpatialProfile? = BuiltInGameProfiles.byId(gameId)

        fun toAuraCommands(profile: GameSpatialProfile): List<AuraCommand> =
            compileGameSpatialCommands(profile)

        fun matchGame(
            packageName: String? = null,
            windowTitle: String? = null,
            consoleSource: String? = null,
        ): GameSpatialProfile? = GameProfileMatcher.matchProfile(
            packageName = packageName,
            windowTitle = windowTitle,
            consoleSource = consoleSource,
            profiles = BUILT_IN_GAME_PROFILES,
        )
    }
}
