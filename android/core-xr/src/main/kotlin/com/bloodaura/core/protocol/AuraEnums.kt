package com.bloodaura.core.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Shared enums and catalogs for the Blood Aura spatial command protocol.
 *
 * Every [wire] value matches `shared/protocol/aura_commands.json` exactly, so
 * state snapshots, OpenAI tool-call arguments and the live web simulator all
 * speak the same snake_case vocabulary.
 */
@Serializable
enum class WindowKind(val wire: String, val label: String, val defaultWidthMeters: Float, val defaultAspectRatio: Float) {
    @SerialName("android_app")
    ANDROID_APP("android_app", "Android App", 0.68f, 1.6f),

    @SerialName("web_panel")
    WEB_PANEL("web_panel", "Web Panel", 0.72f, 1.6f),

    @SerialName("dp_in_stream")
    DP_IN_STREAM("dp_in_stream", "USB-C DP-In", 1.6f, 16f / 9f),

    @SerialName("blood_xr_world")
    BLOOD_XR_WORLD("blood_xr_world", "Blood XR World", 1.25f, 16f / 9f),

    @SerialName("media_player")
    MEDIA_PLAYER("media_player", "Media Player", 0.92f, 16f / 9f);

    companion object {
        fun fromWire(raw: String?): WindowKind? {
            if (raw == null) return null
            val normalized = raw.trim().lowercase().replace('-', '_').replace(' ', '_')
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
        }
    }
}

@Serializable
enum class AnchorMode(val wire: String, val label: String) {
    @SerialName("world_6dof")
    WORLD_6DOF("world_6dof", "World 6DoF"),

    @SerialName("body_follow")
    BODY_FOLLOW("body_follow", "Body Follow"),

    @SerialName("head_hud")
    HEAD_HUD("head_hud", "Head HUD");

    companion object {
        fun fromWire(raw: String?): AnchorMode? {
            if (raw == null) return null
            val normalized = raw.trim().lowercase().replace('-', '_').replace(' ', '_')
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
        }
    }
}

@Serializable
enum class WindowSlot(val wire: String) {
    @SerialName("auto") AUTO("auto"),
    @SerialName("center") CENTER("center"),
    @SerialName("left") LEFT("left"),
    @SerialName("right") RIGHT("right"),
    @SerialName("upper") UPPER("upper"),
    @SerialName("lower") LOWER("lower"),
    @SerialName("free") FREE("free");

    companion object {
        fun fromWire(raw: String?): WindowSlot? = raw?.let { value ->
            val normalized = value.trim().lowercase()
            entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
        }
    }
}

@Serializable
enum class WorkspaceLayout(
    val wire: String,
    val label: String,
    val defaultCurvatureDeg: Float,
    val defaultRadiusMeters: Float,
) {
    @SerialName("panoramic_arc")
    PANORAMIC_ARC("panoramic_arc", "Panoramic Arc", 24f, 2.1f),

    @SerialName("cinema_hero")
    CINEMA_HERO("cinema_hero", "Cinema Hero", 42f, 3.2f),

    @SerialName("tiered_wall")
    TIERED_WALL("tiered_wall", "Tiered Wall", 18f, 2.4f),

    @SerialName("carousel_ring")
    CAROUSEL_RING("carousel_ring", "Carousel Ring", 20f, 2.0f),

    @SerialName("gaming_cockpit")
    GAMING_COCKPIT("gaming_cockpit", "Gaming Cockpit", 30f, 1.8f),

    @SerialName("stacked_focus")
    STACKED_FOCUS("stacked_focus", "Stacked Focus", 12f, 1.7f);

    companion object {
        fun fromWire(raw: String?): WorkspaceLayout? {
            if (raw == null) return null
            val normalized = raw.trim().lowercase().replace('-', '_').replace(' ', '_')
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
        }
    }
}

@Serializable
enum class AudioEqPreset(val wire: String, val label: String) {
    @SerialName("bose_spatial")
    BOSE_SPATIAL("bose_spatial", "Bose Spatial"),

    @SerialName("cinema_bass")
    CINEMA_BASS("cinema_bass", "Cinema Bass"),

    @SerialName("gaming_footsteps")
    GAMING_FOOTSTEPS("gaming_footsteps", "Gaming Footsteps"),

    @SerialName("voice_clarity")
    VOICE_CLARITY("voice_clarity", "Voice Clarity");

    companion object {
        fun fromWire(raw: String?): AudioEqPreset? {
            if (raw == null) return null
            val normalized = raw.trim().lowercase().replace('-', '_').replace(' ', '_')
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
        }
    }
}

/**
 * The five Blood Aura experience presets from the protocol. Each preset carries
 * its hardware target values so mode switching is deterministic.
 */
@Serializable
enum class AuraMode(
    val wire: String,
    val label: String,
    val defaultDimming: Int,
    val targetRefreshHz: Int,
    val curvatureDeg: Float,
    val defaultLayout: WorkspaceLayout,
    val defaultEq: AudioEqPreset,
    val description: String,
) {
    @SerialName("command_center")
    COMMAND_CENTER(
        wire = "command_center",
        label = "Command Center",
        defaultDimming = 2,
        targetRefreshHz = 90,
        curvatureDeg = 24f,
        defaultLayout = WorkspaceLayout.PANORAMIC_ARC,
        defaultEq = AudioEqPreset.BOSE_SPATIAL,
        description = "Curved panoramic multi-app productivity arc supporting unlimited live Android & web panels.",
    ),

    @SerialName("imax_cinema")
    IMAX_CINEMA(
        wire = "imax_cinema",
        label = "IMAX Cinema",
        defaultDimming = 5,
        targetRefreshHz = 90,
        curvatureDeg = 42f,
        defaultLayout = WorkspaceLayout.CINEMA_HERO,
        defaultEq = AudioEqPreset.CINEMA_BASS,
        description = "Ultra-wide curved virtual theater screen with max electrochromic dimming and spatial Bose audio.",
    ),

    @SerialName("hyper_gaming")
    HYPER_GAMING(
        wire = "hyper_gaming",
        label = "Hyper Gaming",
        defaultDimming = 4,
        targetRefreshHz = 120,
        curvatureDeg = 30f,
        defaultLayout = WorkspaceLayout.GAMING_COCKPIT,
        defaultEq = AudioEqPreset.GAMING_FOOTSTEPS,
        description = "120Hz low-latency gaming rig supporting USB-C DP-In consoles, cloud streaming, and native Blood XR 3D games.",
    ),

    @SerialName("focus_pod")
    FOCUS_POD(
        wire = "focus_pod",
        label = "Focus Pod",
        defaultDimming = 3,
        targetRefreshHz = 90,
        curvatureDeg = 12f,
        defaultLayout = WorkspaceLayout.STACKED_FOCUS,
        defaultEq = AudioEqPreset.VOICE_CLARITY,
        description = "Single pinned primary workspace with peripheral distraction dimming and ambient soundscape.",
    ),

    @SerialName("spatial_party")
    SPATIAL_PARTY(
        wire = "spatial_party",
        label = "Spatial Sandbox",
        defaultDimming = 1,
        targetRefreshHz = 90,
        curvatureDeg = 18f,
        defaultLayout = WorkspaceLayout.CAROUSEL_RING,
        defaultEq = AudioEqPreset.BOSE_SPATIAL,
        description = "Mixed-reality passthrough blending live Blood XR 3D worlds with floating social, media, and browser panels.",
    );

    companion object {
        fun fromWire(raw: String?): AuraMode? {
            if (raw == null) return null
            val normalized = raw.trim().lowercase().replace('-', '_').replace(' ', '_')
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
        }

        fun forLayout(layout: WorkspaceLayout): AuraMode = when (layout) {
            WorkspaceLayout.PANORAMIC_ARC -> COMMAND_CENTER
            WorkspaceLayout.CINEMA_HERO -> IMAX_CINEMA
            WorkspaceLayout.GAMING_COCKPIT -> HYPER_GAMING
            WorkspaceLayout.STACKED_FOCUS -> FOCUS_POD
            WorkspaceLayout.CAROUSEL_RING, WorkspaceLayout.TIERED_WALL -> SPATIAL_PARTY
        }
    }
}

@Serializable
enum class MediaAction(val wire: String) {
    @SerialName("play") PLAY("play"),
    @SerialName("pause") PAUSE("pause"),
    @SerialName("toggle") TOGGLE("toggle"),
    @SerialName("next") NEXT("next"),
    @SerialName("previous") PREVIOUS("previous"),
    @SerialName("seek_forward") SEEK_FORWARD("seek_forward"),
    @SerialName("seek_back") SEEK_BACK("seek_back"),
    @SerialName("toggle_subtitles") TOGGLE_SUBTITLES("toggle_subtitles"),
    @SerialName("toggle_ambient_glow") TOGGLE_AMBIENT_GLOW("toggle_ambient_glow");

    companion object {
        fun fromWire(raw: String?): MediaAction? {
            if (raw == null) return null
            val normalized = raw.trim().lowercase().replace('-', '_').replace(' ', '_')
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
        }
    }
}

@Serializable
enum class XrBackdrop(val wire: String, val label: String) {
    @SerialName("passthrough_clear")
    PASSTHROUGH_CLEAR("passthrough_clear", "Passthrough Clear"),

    @SerialName("crimson_nebula")
    CRIMSON_NEBULA("crimson_nebula", "Crimson Nebula"),

    @SerialName("cyber_deck")
    CYBER_DECK("cyber_deck", "Cyber Deck"),

    @SerialName("midnight_cinema")
    MIDNIGHT_CINEMA("midnight_cinema", "Midnight Cinema"),

    @SerialName("orbital_ring")
    ORBITAL_RING("orbital_ring", "Orbital Ring");

    companion object {
        fun fromWire(raw: String?): XrBackdrop? {
            if (raw == null) return null
            val normalized = raw.trim().lowercase().replace('-', '_').replace(' ', '_')
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
        }
    }
}

@Serializable
enum class ThemePresetId(
    val wire: String,
    val label: String,
    val primaryHex: String,
    val accentHex: String,
) {
    @SerialName("blood_crimson")
    BLOOD_CRIMSON("blood_crimson", "Blood Crimson", "#FF3B5C", "#38BDF8"),

    @SerialName("prism_cyan")
    PRISM_CYAN("prism_cyan", "Prism Cyan", "#38BDF8", "#A78BFA"),

    @SerialName("obsidian_gold")
    OBSIDIAN_GOLD("obsidian_gold", "Obsidian Gold", "#F5B942", "#FF7A45"),

    @SerialName("pure_minimal")
    PURE_MINIMAL("pure_minimal", "Pure Minimal", "#FFFFFF", "#9CA3AF"),

    @SerialName("neon_arcade")
    NEON_ARCADE("neon_arcade", "Neon Arcade", "#FF2DAA", "#22FFB5");

    companion object {
        fun fromWire(raw: String?): ThemePresetId? {
            if (raw == null) return null
            val normalized = raw.trim().lowercase().replace('-', '_').replace(' ', '_')
            return entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
        }
    }
}

@Serializable
enum class PalmMenuHand(val wire: String) {
    @SerialName("left") LEFT("left"),
    @SerialName("right") RIGHT("right"),
    @SerialName("both") BOTH("both");

    companion object {
        fun fromWire(raw: String?): PalmMenuHand? = raw?.let { value ->
            val normalized = value.trim().lowercase()
            entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
        }
    }
}

@Serializable
enum class PuckTouchpadMode(val wire: String, val label: String) {
    @SerialName("laser_pointer") LASER_POINTER("laser_pointer", "Laser Pointer"),
    @SerialName("trackpad") TRACKPAD("trackpad", "Trackpad"),
    @SerialName("scroll_wheel") SCROLL_WHEEL("scroll_wheel", "Scroll Wheel");

    companion object {
        fun fromWire(raw: String?): PuckTouchpadMode? = raw?.let { value ->
            val normalized = value.trim().lowercase()
            entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
        }
    }
}

@Serializable
enum class CaptureKind(val wire: String) {
    @SerialName("photo") PHOTO("photo"),
    @SerialName("clip_15s") CLIP_15S("clip_15s");

    companion object {
        fun fromWire(raw: String?): CaptureKind? = raw?.let { value ->
            val normalized = value.trim().lowercase()
            entries.firstOrNull { it.wire == normalized || it.name.lowercase() == normalized }
        }
    }
}

/** Languages supported by the NeuTTS Mini 1 voice-preset command. */
object AuraLanguages {
    val SUPPORTED: List<String> = listOf("en", "en-GB", "fr", "de", "es", "pt", "it", "ko", "zh", "ja")

    fun normalize(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()
        return SUPPORTED.firstOrNull { it.equals(trimmed, ignoreCase = true) }
            ?: SUPPORTED.firstOrNull { it.substringBefore('-').equals(trimmed.substringBefore('-'), ignoreCase = true) }
    }
}

/** Built-in NeuTTS Mini 1 voices surfaced by the launcher / radial wheel. */
object NeuVoiceCatalog {
    data class Voice(val id: String, val label: String, val language: String)

    val BUILT_IN: List<Voice> = listOf(
        Voice("amelia", "Amelia", "en"),
        Voice("oscar", "Oscar", "en"),
        Voice("jonas", "Jonas", "de"),
        Voice("lena", "Lena", "de"),
        Voice("felix", "Felix", "de"),
        Voice("lucia", "Lucía", "es"),
        Voice("carmen", "Carmen", "es"),
        Voice("diego", "Diego", "es"),
        Voice("camille", "Camille", "fr"),
        Voice("chloe", "Chloé", "fr"),
        Voice("louis", "Louis", "fr"),
        Voice("giulia", "Giulia", "it"),
        Voice("marco", "Marco", "it"),
        Voice("haruka", "Haruka", "ja"),
        Voice("kenji", "Kenji", "ja"),
        Voice("minji", "Minji", "ko"),
        Voice("junho", "Junho", "ko"),
        Voice("rafael", "Rafael", "pt"),
        Voice("beatriz", "Beatriz", "pt"),
        Voice("wei", "Wei", "zh"),
        Voice("mei", "Mei", "zh"),
        Voice("hao", "Hao", "zh"),
    )

    fun labelFor(id: String): String = BUILT_IN.firstOrNull { it.id == id }?.label ?: id.replaceFirstChar { it.uppercase() }
}

/** The Blood XR worlds people can open by name. */
object BloodXrCatalog {
    data class World(
        val id: String,
        val title: String,
        val subtitle: String,
        val category: String,
        val accentHex: String,
    )

    /** The worlds that come with the app. */
    val WORLDS: List<World> = listOf(
        World("blood-aura", "Aura Stage", "Panels around a glowing orb", "stage", "#FF3B5C"),
        World("aura-solar", "Aura Solar", "The planets circling the sun", "learn", "#F5B942"),
        World("aura-zen", "Aura Zen", "A quiet sand garden with a pond", "calm", "#FF8FB1"),
        World("aura-pulse", "Aura Pulse", "Catch the light as it flies at you", "game", "#7C9CFF"),
        World("aura-beats", "Aura Beats", "Tap pads to build a beat", "music", "#A78BFA"),
        World("aura-synth", "Aura Synth", "Patch glowing modules together", "music", "#5EEAD4"),
        World("aura-tabletop", "Aura Tabletop", "A chessboard on the table", "game", "#38BDF8"),
        World("aura-whiteboard", "Aura Whiteboard", "Draw with light in the air", "create", "#67E8F9"),
        World("aura-studio3d", "Aura Studio 3D", "Build a figure out of blocks", "create", "#60A5FA"),
        World("aura-earth", "Aura Earth", "A globe to turn and explore", "learn", "#38BDF8"),
        World("aura-cinema", "Aura Cinema", "A screening room with lights to dim", "watch", "#E7D9B0"),
        World("aura-cyberdeck", "Aura Cyberdeck", "A wall of moving charts", "work", "#FF5C8A"),
    )

    /** Worlds people ask for by name that don't come with the app. */
    val ELSEWHERE: List<World> = listOf(
        World("blood-hunt", "Blood Hunt", "Immortal 3D hunting arena", "game", "#E11D48"),
        World("veinshot", "VeinShot", "Precision spatial target range", "game", "#38BDF8"),
        World("mechanic-vr", "Mechanic VR", "Engine teardown & repair sim", "sim", "#F5B942"),
        World("bloodmart", "BloodMart", "Spatial commerce & collectibles", "social", "#FF7A45"),
        World("hold-my-beer", "Hold My Beer", "Physics party chaos", "party", "#A78BFA"),
    )

    /** An older name of the main stage, which commands and saved workspaces still use. */
    private val HUB = World("aura-hub", "Aura Hub", "Panels around a glowing orb", "stage", "#FF3B5C")

    private val known = WORLDS + ELSEWHERE + HUB
    private val byKey = known.associateBy { it.id }
    private val byTitle = known.associateBy { it.title.lowercase() }
    private val bundled = WORLDS.associateBy { it.id } + (HUB.id to WORLDS.first())

    fun byId(id: String): World? = byKey[id.trim().lowercase()]

    fun isWorld(id: String): Boolean = byId(id) != null

    /** The id meant by what someone said or typed: "Aura Solar", "solar" and "aura-solar" are the same. */
    fun idFor(name: String): String {
        val key = name.trim().lowercase()
        val dashed = key.replace(' ', '-')
        return byKey[dashed]?.id ?: byTitle[key]?.id
            ?: byKey["aura-$dashed"]?.id ?: byTitle["aura $key"]?.id
            ?: key
    }

    /** The world of this app that [id] means, or null when it doesn't have it. */
    fun included(id: String): World? = bundled[id.trim().lowercase()]

    fun titleFor(id: String): String = byId(id)?.title ?: id.split('-', '_').joinToString(" ") { part ->
        part.replaceFirstChar { it.uppercase() }
    }
}

/** Shared launcher fallback order and display names for known Android packages. */
object AndroidAppCatalog {
    val defaults = mapOf(
        "com.android.chrome" to "Chrome",
        "com.google.android.youtube" to "YouTube",
        "com.google.android.apps.youtube.music" to "YouTube Music",
        "com.spotify.music" to "Spotify",
        "com.netflix.mediaclient" to "Netflix",
        "com.google.android.gm" to "Gmail",
        "com.google.android.apps.docs" to "Drive",
        "com.google.android.calendar" to "Calendar",
        "com.google.android.apps.maps" to "Maps",
        "com.google.android.apps.photos" to "Photos",
        "com.google.android.apps.messaging" to "Messages",
        "com.discord" to "Discord",
        "com.slack" to "Slack",
        "com.android.settings" to "Settings",
        "com.android.deskclock" to "Clock",
    )
    private val labels = defaults + mapOf(
        "com.android.camera" to "Camera",
        "com.android.calculator2" to "Calculator",
        "org.mozilla.firefox" to "Firefox",
        "com.microsoft.office.officehubrow" to "Office",
        "com.google.android.apps.nexuslauncher" to "Launcher",
    )
    private val byName = defaults.entries.associate { (pkg, label) -> label.lowercase() to pkg }

    fun labelFor(packageName: String): String? = labels[packageName.lowercase()]

    /** Let the device resolve other labels such as Camera or Calculator. */
    fun packageFor(name: String): String? {
        val key = name.trim().lowercase()
        if (key in labels) return key
        return byName[key] ?: when (key) {
            "google chrome", "google drive", "google calendar", "google maps", "google photos" ->
                byName[key.removePrefix("google ")]
            else -> null
        }
    }
}

/** Catalog of the remote / web apps surfaced by the launcher drawer. */
object WebAppCatalog {
    data class Entry(val id: String, val label: String, val url: String, val category: String)

    val ENTRIES: List<Entry> = listOf(
        Entry("youtube", "YouTube", "https://www.youtube.com", "Media"),
        Entry("netflix", "Netflix", "https://www.netflix.com", "Cinema"),
        Entry("prime-video", "Prime Video", "https://www.primevideo.com", "Cinema"),
        Entry("disney-plus", "Disney+", "https://www.disneyplus.com", "Cinema"),
        Entry("twitch", "Twitch", "https://www.twitch.tv", "Gaming"),
        Entry("docs", "Google Docs", "https://docs.google.com", "Productivity"),
        Entry("gmail", "Gmail", "https://mail.google.com", "Productivity"),
        Entry("calendar", "Calendar", "https://calendar.google.com", "Productivity"),
        Entry("maps", "Google Maps", "https://maps.google.com", "Productivity"),
        Entry("github", "GitHub", "https://github.com", "Productivity"),
        Entry("spotify", "Spotify", "https://open.spotify.com", "Media"),
    )
}
