package com.bloodaura.core.optics

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.round
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Which eye a monocular prescription or optical calculation applies to. */
enum class EyeSide {
    LEFT,
    RIGHT,
}

/**
 * Optical prescription for a single eye carrying a magnetic Rx lens insert.
 *
 * Clinical ranges follow the Aura prescription-insert spec:
 *  - [sphereDiopters] `-12.00 .. +6.00 D` in `0.25 D` steps
 *  - [cylinderDiopters] `-6.00 .. 0.00 D`
 *  - [axisDegrees] `0 .. 180°`
 *
 * Values are stored raw and sanitised on demand via [sanitized] so sliders and
 * draft edits can never feed out-of-range optics into the renderer. Sphere is
 * snapped to the nearest `0.25 D` step; cylinder and axis are clamped.
 */
@Serializable
data class EyeRxSpec(
    val sphereDiopters: Float = 0f,
    val cylinderDiopters: Float = 0f,
    val axisDegrees: Float = 0f,
) {
    /** Spherical equivalent `sphere + cylinder / 2` after sanitisation. */
    val sphericalEquivalentDiopters: Float
        get() {
            val clean = sanitized()
            return clean.sphereDiopters + clean.cylinderDiopters / 2f
        }

    /** True when either refractive power is non-zero. */
    val hasCorrection: Boolean
        get() = sanitized().let { it.sphereDiopters != 0f || it.cylinderDiopters != 0f }

    /**
     * True when `|sphere| >= 4.00 D`. High-power inserts are sensitive to
     * vertex distance and trigger a fitting warning in the store.
     */
    val isHighPrescription: Boolean
        get() = abs(sanitized().sphereDiopters) >= HIGH_PRESCRIPTION_THRESHOLD_DIPTERS

    /** Returns a copy with sphere quantised to 0.25 D and every field clamped. */
    fun sanitized(): EyeRxSpec = EyeRxSpec(
        sphereDiopters = sanitizeSphere(sphereDiopters),
        cylinderDiopters = sanitizeCylinder(cylinderDiopters),
        axisDegrees = sanitizeAxis(axisDegrees),
    )

    /**
     * Strict validation used by JSON import. Returns field-addressed error
     * strings; an empty list means the spec is legal and already on-step.
     */
    fun validationErrors(fieldPrefix: String = "eye"): List<String> {
        val errors = mutableListOf<String>()

        val sphereField = "$fieldPrefix.sphereDiopters"
        if (!sphereDiopters.isFinite()) {
            errors += "$sphereField must be finite"
        } else if (sphereDiopters < SPHERE_MIN_DIPTERS || sphereDiopters > SPHERE_MAX_DIPTERS) {
            errors += "$sphereField must be within -12.00..+6.00 D"
        } else if (abs(sphereDiopters - quantizeSphere(sphereDiopters)) > SPHERE_STEP_TOLERANCE) {
            errors += "$sphereField must land on a 0.25 D step"
        }

        val cylinderField = "$fieldPrefix.cylinderDiopters"
        if (!cylinderDiopters.isFinite()) {
            errors += "$cylinderField must be finite"
        } else if (cylinderDiopters < CYLINDER_MIN_DIPTERS || cylinderDiopters > CYLINDER_MAX_DIPTERS) {
            errors += "$cylinderField must be within -6.00..0.00 D"
        }

        val axisField = "$fieldPrefix.axisDegrees"
        if (!axisDegrees.isFinite()) {
            errors += "$axisField must be finite"
        } else if (axisDegrees < AXIS_MIN_DEGREES || axisDegrees > AXIS_MAX_DEGREES) {
            errors += "$axisField must be within 0..180 degrees"
        }

        return errors
    }

    companion object {
        const val SPHERE_MIN_DIPTERS: Float = -12f
        const val SPHERE_MAX_DIPTERS: Float = 6f
        const val SPHERE_STEP_DIPTERS: Float = 0.25f
        const val CYLINDER_MIN_DIPTERS: Float = -6f
        const val CYLINDER_MAX_DIPTERS: Float = 0f
        const val AXIS_MIN_DEGREES: Float = 0f
        const val AXIS_MAX_DEGREES: Float = 180f
        const val HIGH_PRESCRIPTION_THRESHOLD_DIPTERS: Float = 4f

        /** Tolerance used when checking whether a sphere value is on-step. */
        internal const val SPHERE_STEP_TOLERANCE: Float = 0.001f

        /**
         * Clamps [value] into the legal sphere range and snaps it to the
         * nearest 0.25 D step using symmetric half-away-from-zero rounding.
         */
        internal fun quantizeSphere(value: Float): Float {
            if (!value.isFinite()) return 0f
            val clamped = value.coerceIn(SPHERE_MIN_DIPTERS, SPHERE_MAX_DIPTERS)
            val steps = clamped / SPHERE_STEP_DIPTERS
            val roundedSteps = if (steps >= 0f) floor(steps + 0.5f) else ceil(steps - 0.5f)
            val quantized = (roundedSteps * SPHERE_STEP_DIPTERS)
                .coerceIn(SPHERE_MIN_DIPTERS, SPHERE_MAX_DIPTERS)
            return normalizeZero(quantized)
        }

        internal fun sanitizeSphere(value: Float): Float = quantizeSphere(value)

        internal fun sanitizeCylinder(value: Float): Float {
            if (!value.isFinite()) return 0f
            val clamped = value.coerceIn(CYLINDER_MIN_DIPTERS, CYLINDER_MAX_DIPTERS)
            return normalizeZero(clamped)
        }

        internal fun sanitizeAxis(value: Float): Float {
            if (!value.isFinite()) return 0f
            val clamped = value.coerceIn(AXIS_MIN_DEGREES, AXIS_MAX_DEGREES)
            return normalizeZero(clamped)
        }

        private fun normalizeZero(value: Float): Float = if (value == 0f) 0f else value
    }
}

/**
 * Per-user magnetic Rx lens insert profile stored in the multi-user vault.
 *
 * [ipdMm] is clamped to the Aura hardware range `54 .. 74 mm` (nominal 63 mm).
 * [eyeReliefOffsetMm] trims the nominal vertex distance by `±6 mm`.
 * [insertAttached] records whether the user's magnetic insert is seated in the
 * glasses; detached inserts produce a neutral magnification compensation.
 */
@Serializable
data class UserPrescriptionProfile(
    val displayName: String = "",
    val leftEye: EyeRxSpec = EyeRxSpec(),
    val rightEye: EyeRxSpec = EyeRxSpec(),
    val ipdMm: Float = IPD_NOMINAL_MM,
    val eyeReliefOffsetMm: Float = 0f,
    val insertAttached: Boolean = false,
) {
    /** True when either eye carries non-zero sphere or cylinder power. */
    val hasRefractiveCorrection: Boolean
        get() = sanitized().let { it.leftEye.hasCorrection || it.rightEye.hasCorrection }

    /** True when either eye has `|sphere| >= 4.00 D`. */
    val isHighPrescription: Boolean
        get() = sanitized().let { it.leftEye.isHighPrescription || it.rightEye.isHighPrescription }

    /** Returns the requested eye's spec without sanitisation. */
    fun eye(side: EyeSide): EyeRxSpec = when (side) {
        EyeSide.LEFT -> leftEye
        EyeSide.RIGHT -> rightEye
    }

    /** Returns a copy with clamped fields and sanitised per-eye specs. */
    fun sanitized(): UserPrescriptionProfile = UserPrescriptionProfile(
        displayName = sanitizeDisplayName(displayName),
        leftEye = leftEye.sanitized(),
        rightEye = rightEye.sanitized(),
        ipdMm = sanitizeRange(ipdMm, IPD_NOMINAL_MM, IPD_MIN_MM, IPD_MAX_MM),
        eyeReliefOffsetMm = sanitizeRange(
            eyeReliefOffsetMm,
            0f,
            EYE_RELIEF_OFFSET_MIN_MM,
            EYE_RELIEF_OFFSET_MAX_MM,
        ),
        insertAttached = insertAttached,
    )

    /** Strict JSON-import validation; an empty list means the profile is legal. */
    fun validationErrors(fieldPrefix: String = "profile"): List<String> {
        val errors = mutableListOf<String>()

        if (displayName.length > MAX_DISPLAY_NAME_LENGTH) {
            errors += "$fieldPrefix.displayName must be at most $MAX_DISPLAY_NAME_LENGTH characters"
        }
        errors += leftEye.validationErrors("$fieldPrefix.leftEye")
        errors += rightEye.validationErrors("$fieldPrefix.rightEye")

        val ipdField = "$fieldPrefix.ipdMm"
        if (!ipdMm.isFinite()) {
            errors += "$ipdField must be finite"
        } else if (ipdMm < IPD_MIN_MM || ipdMm > IPD_MAX_MM) {
            errors += "$ipdField must be within 54..74 mm"
        }

        val offsetField = "$fieldPrefix.eyeReliefOffsetMm"
        if (!eyeReliefOffsetMm.isFinite()) {
            errors += "$offsetField must be finite"
        } else if (eyeReliefOffsetMm < EYE_RELIEF_OFFSET_MIN_MM || eyeReliefOffsetMm > EYE_RELIEF_OFFSET_MAX_MM) {
            errors += "$offsetField must be within -6..+6 mm"
        }

        return errors
    }

    companion object {
        const val IPD_MIN_MM: Float = 54f
        const val IPD_MAX_MM: Float = 74f
        const val IPD_NOMINAL_MM: Float = 63f
        const val EYE_RELIEF_OFFSET_MIN_MM: Float = -6f
        const val EYE_RELIEF_OFFSET_MAX_MM: Float = 6f
        const val MAX_DISPLAY_NAME_LENGTH: Int = 40

        internal fun sanitizeDisplayName(value: String): String =
            value.trim().take(MAX_DISPLAY_NAME_LENGTH)

        private fun sanitizeRange(value: Float, fallback: Float, min: Float, max: Float): Float {
            if (!value.isFinite()) return fallback
            val clamped = value.coerceIn(min, max)
            return if (clamped == 0f) 0f else clamped
        }
    }
}

/** Derived magnification and vertex-distance diagnostics for one profile. */
data class PrescriptionOpticalAssessment(
    val profile: UserPrescriptionProfile,
    val effectiveVertexDistanceMm: Float,
    val leftCompensationScale: Float,
    val rightCompensationScale: Float,
    val effectiveCompensationScale: Float,
    val leftSpectacleMagnification: Float,
    val rightSpectacleMagnification: Float,
    val highPrescription: Boolean,
    val vertexDistanceWarning: String?,
) {
    val hasVertexDistanceWarning: Boolean
        get() = vertexDistanceWarning != null
}

/** Serializable envelope used by validated JSON export/import. */
@Serializable
data class PrescriptionProfileBundle(
    val schemaVersion: Int = PrescriptionLensProfileStore.CURRENT_SCHEMA_VERSION,
    val activeProfileId: String = "",
    val profiles: Map<String, UserPrescriptionProfile> = emptyMap(),
)

/** Immutable snapshot of the multi-user prescription vault. */
data class PrescriptionVaultState(
    val profiles: Map<String, UserPrescriptionProfile> = emptyMap(),
    val activeProfileId: String? = null,
    val lastMessage: String? = null,
) {
    /** Profile currently worn by the glasses, or `null` when the vault is empty. */
    val activeProfile: UserPrescriptionProfile?
        get() = activeProfileId?.let { profiles[it] }

    val profileIds: List<String>
        get() = profiles.keys.toList()

    val isEmpty: Boolean
        get() = profiles.isEmpty()
}

/** Outcome of a validated JSON import. */
sealed class PrescriptionImportResult {
    data class Success(
        val importedProfileCount: Int,
        val activeProfileId: String,
    ) : PrescriptionImportResult()

    data class Failure(
        val errors: List<String>,
    ) : PrescriptionImportResult()
}

/**
 * Multi-user magnetic Rx lens insert & optical diopter profile vault.
 *
 * The store keeps one [UserPrescriptionProfile] per user ID, tracks which
 * profile is currently active for the glasses, and performs clean profile
 * switching for handoff between users. In addition to persistence state it
 * exposes the optical maths needed to render through prescription inserts:
 *
 *  - [effectiveVertexDistanceMm]: nominal 12 mm vertex distance + per-user
 *    eye-relief offset + 3.5 mm magnetic insert stack when attached, clamped
 *    to 8..20 mm.
 *  - [magnificationCompensationScale]: factor to apply to rendered angular
 *    size so a corrective insert's spectacle magnification cancels out.
 *    Derived as `1 - d * SE` where `d` is the vertex distance in metres and
 *    `SE = sphere + cylinder / 2` is the spherical equivalent in dioptres.
 *    Neutral `1.0` when the insert is detached or power is zero.
 *  - [spectacleMagnification]: reciprocal `1 / (1 - d * SE)` of the
 *    compensation factor, i.e. the insert's raw magnification.
 *  - [vertexDistanceWarning]: non-null fitting warning for high prescriptions
 *    (`|sphere| >= 4.00 D` on either eye), because small vertex-distance
 *    errors swing effective power sharply at high dioptres.
 *
 * JSON export/import uses [PrescriptionProfileBundle] with strict validation:
 * malformed JSON, unsupported schema versions, dangling active IDs, and any
 * out-of-range or off-step optical value fail atomically without mutating the
 * vault.
 */
class PrescriptionLensProfileStore(
    initialProfiles: Map<String, UserPrescriptionProfile> = emptyMap(),
    initialActiveProfileId: String? = null,
) {
    private val _state: MutableStateFlow<PrescriptionVaultState>
    val state: StateFlow<PrescriptionVaultState>

    init {
        val cleaned = sanitizeProfiles(initialProfiles)
        val requested = initialActiveProfileId?.trim().orEmpty()
        val active = when {
            cleaned.isEmpty() -> null
            cleaned.containsKey(requested) -> requested
            else -> cleaned.keys.first()
        }
        _state = MutableStateFlow(
            PrescriptionVaultState(
                profiles = cleaned,
                activeProfileId = active,
                lastMessage = null,
            ),
        )
        state = _state.asStateFlow()
    }

    /** Profile currently active on the glasses, if any. */
    val activeProfile: UserPrescriptionProfile?
        get() = _state.value.activeProfile

    /** Ordered list of stored user IDs. */
    fun profileIds(): List<String> = _state.value.profileIds

    /** Looks up a stored profile by user ID. */
    fun profile(userId: String): UserPrescriptionProfile? {
        val id = userId.trim()
        if (id.isEmpty()) return null
        return _state.value.profiles[id]
    }

    /**
     * Creates or replaces the profile for [userId]. The input is sanitised
     * before storage; the first saved profile becomes active. Blank or overly
     * long user IDs are rejected with [IllegalArgumentException].
     */
    fun saveProfile(userId: String, profile: UserPrescriptionProfile): UserPrescriptionProfile {
        val id = userId.trim()
        require(id.isNotEmpty()) { "userId must not be blank" }
        require(id.length <= MAX_USER_ID_LENGTH) {
            "userId must be at most $MAX_USER_ID_LENGTH characters"
        }
        val sanitized = profile.sanitized()
        val existing = _state.value
        val updated = LinkedHashMap(existing.profiles)
        updated[id] = sanitized
        _state.value = PrescriptionVaultState(
            profiles = updated.toMap(),
            activeProfileId = existing.activeProfileId ?: id,
            lastMessage = "Saved prescription profile '$id'",
        )
        return sanitized
    }

    /**
     * Removes a profile. When the active profile is removed the store cleanly
     * falls back to the first remaining profile, or `null` when empty.
     */
    fun removeProfile(userId: String): Boolean {
        val id = userId.trim()
        val existing = _state.value
        if (id.isEmpty() || !existing.profiles.containsKey(id)) return false
        val updated = LinkedHashMap(existing.profiles)
        updated.remove(id)
        val previousActive = existing.activeProfileId
        val active = when {
            updated.isEmpty() -> null
            previousActive != null && previousActive != id && updated.containsKey(previousActive) -> {
                previousActive
            }
            else -> updated.keys.first()
        }
        _state.value = PrescriptionVaultState(
            profiles = updated.toMap(),
            activeProfileId = active,
            lastMessage = "Removed prescription profile '$id'",
        )
        return true
    }

    /**
     * Switches the active profile for multi-user glasses handoff. Unknown or
     * blank IDs are ignored and leave the vault untouched; switching to the
     * already-active profile is a successful no-op.
     */
    fun switchProfile(userId: String): Boolean {
        val id = userId.trim()
        val existing = _state.value
        if (id.isEmpty() || !existing.profiles.containsKey(id)) return false
        if (existing.activeProfileId == id) return true
        _state.value = existing.copy(
            activeProfileId = id,
            lastMessage = "Active prescription profile switched to '$id'",
        )
        return true
    }

    /** Toggles the magnetic insert-attached flag for [userId]. */
    fun setInsertAttached(userId: String, attached: Boolean): Boolean {
        val id = userId.trim()
        val existing = _state.value
        val stored = existing.profiles[id] ?: return false
        if (stored.insertAttached == attached) return true
        val updated = LinkedHashMap(existing.profiles)
        updated[id] = stored.copy(insertAttached = attached)
        _state.value = existing.copy(
            profiles = updated.toMap(),
            lastMessage = if (attached) {
                "Magnetic insert attached for '$id'"
            } else {
                "Magnetic insert detached for '$id'"
            },
        )
        return true
    }

    /** Clears every stored profile and the active selection. */
    fun clear() {
        _state.value = PrescriptionVaultState(
            profiles = emptyMap(),
            activeProfileId = null,
            lastMessage = "Cleared prescription profile vault",
        )
    }

    /** Computes magnification and vertex-distance diagnostics for the active profile. */
    fun assessActiveProfile(): PrescriptionOpticalAssessment? =
        activeProfile?.let { assess(it) }

    /** Serialises the vault to validated, pretty-printed JSON. */
    fun exportJson(): String {
        val snapshot = _state.value
        val bundle = PrescriptionProfileBundle(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            activeProfileId = snapshot.activeProfileId.orEmpty(),
            profiles = snapshot.profiles.mapValues { (_, profile) -> profile.sanitized() },
        )
        return json.encodeToString(bundle)
    }

    /**
     * Parses and strictly validates a JSON vault export. On success the vault
     * is atomically replaced; on failure the current state is left untouched
     * and every validation error is reported.
     */
    fun importJson(payload: String): PrescriptionImportResult {
        val trimmed = payload.trim()
        if (trimmed.isEmpty()) {
            return PrescriptionImportResult.Failure(listOf("Import payload is empty"))
        }
        val decoded = runCatching { json.decodeFromString<PrescriptionProfileBundle>(trimmed) }
        val bundle = decoded.getOrNull()
        if (bundle == null) {
            val reason = decoded.exceptionOrNull()?.message ?: "unparseable payload"
            return PrescriptionImportResult.Failure(listOf("Malformed prescription JSON: $reason"))
        }

        val errors = validateBundle(bundle)
        if (errors.isNotEmpty()) {
            return PrescriptionImportResult.Failure(errors)
        }

        val cleanedProfiles = LinkedHashMap<String, UserPrescriptionProfile>()
        for ((id, profile) in bundle.profiles) {
            cleanedProfiles[id] = profile.sanitized()
        }
        val active = bundle.activeProfileId
        _state.value = PrescriptionVaultState(
            profiles = cleanedProfiles.toMap(),
            activeProfileId = active.ifEmpty { null },
            lastMessage = "Imported ${cleanedProfiles.size} prescription profile(s)",
        )
        return PrescriptionImportResult.Success(
            importedProfileCount = cleanedProfiles.size,
            activeProfileId = active,
        )
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION: Int = 1
        const val MAX_USER_ID_LENGTH: Int = 64

        /** Distance from cornea to a detached prescription lens plane. */
        const val NOMINAL_VERTEX_DISTANCE_MM: Float = 12f

        /** Magnetic insert stack thickness, matching OpticalCalibrationMath. */
        const val INSERT_STACK_THICKNESS_MM: Float = 3.5f

        const val MIN_VERTEX_DISTANCE_MM: Float = 8f
        const val MAX_VERTEX_DISTANCE_MM: Float = 20f

        /** Defensive band around the theoretical compensation factor. */
        const val MIN_COMPENSATION_SCALE: Float = 0.5f
        const val MAX_COMPENSATION_SCALE: Float = 2f

        /** Pretty JSON codec for vault import/export. */
        val json: Json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = true
            isLenient = false
        }

        /** Cleans constructor input: trims keys, skips blank IDs, sanitises profiles. */
        internal fun sanitizeProfiles(
            raw: Map<String, UserPrescriptionProfile>,
        ): Map<String, UserPrescriptionProfile> {
            val cleaned = LinkedHashMap<String, UserPrescriptionProfile>()
            for ((rawId, profile) in raw) {
                val id = rawId.trim()
                if (id.isEmpty()) continue
                cleaned[id.take(MAX_USER_ID_LENGTH)] = profile.sanitized()
            }
            return cleaned.toMap()
        }

        /**
         * Validates an imported bundle and returns field-addressed error
         * strings; an empty list means the bundle is safe to apply.
         */
        fun validateBundle(bundle: PrescriptionProfileBundle): List<String> {
            val errors = mutableListOf<String>()
            if (bundle.schemaVersion != CURRENT_SCHEMA_VERSION) {
                errors += "Unsupported schemaVersion ${bundle.schemaVersion}; expected $CURRENT_SCHEMA_VERSION"
            }
            if (bundle.profiles.isEmpty()) {
                if (bundle.activeProfileId.isNotEmpty()) {
                    errors += "activeProfileId must be empty when profiles is empty"
                }
                return errors
            }

            for ((id, profile) in bundle.profiles) {
                if (id.isBlank()) {
                    errors += "profiles contains a blank userId key"
                    continue
                }
                if (id != id.trim()) {
                    errors += "profiles.$id: userId must not contain leading or trailing whitespace"
                }
                if (id.length > MAX_USER_ID_LENGTH) {
                    errors += "profiles.$id: userId must be at most $MAX_USER_ID_LENGTH characters"
                }
                errors += profile.validationErrors("profiles.$id")
            }

            if (bundle.activeProfileId.isBlank()) {
                errors += "activeProfileId must be set when profiles is not empty"
            } else if (!bundle.profiles.containsKey(bundle.activeProfileId)) {
                errors += "activeProfileId '${bundle.activeProfileId}' does not match any stored profile"
            }
            return errors
        }

        /**
         * Effective vertex distance from cornea to the Rx lens plane in
         * millimetres: nominal 12 mm plus the user's eye-relief offset plus
         * the 3.5 mm insert stack when the magnetic insert is attached,
         * clamped to 8..20 mm.
         */
        fun effectiveVertexDistanceMm(profile: UserPrescriptionProfile): Float {
            val clean = profile.sanitized()
            val stackOffset = if (clean.insertAttached) INSERT_STACK_THICKNESS_MM else 0f
            return (NOMINAL_VERTEX_DISTANCE_MM + clean.eyeReliefOffsetMm + stackOffset)
                .coerceIn(MIN_VERTEX_DISTANCE_MM, MAX_VERTEX_DISTANCE_MM)
        }

        /**
         * Per-eye magnification compensation scale for [profile] and [side].
         *
         * `scale = 1 - d * SE`, where `d` is [effectiveVertexDistanceMm] in
         * metres and `SE` is the eye's spherical equivalent. Rendering content
         * at this scale cancels the insert's spectacle magnification. Returns
         * `1.0` when the insert is detached (or no correction is needed).
         */
        fun magnificationCompensationScale(
            profile: UserPrescriptionProfile,
            side: EyeSide,
        ): Float {
            val clean = profile.sanitized()
            if (!clean.insertAttached) return 1f
            val vertexMetres = effectiveVertexDistanceMm(clean) / 1000f
            val sphericalEquivalent = clean.eye(side).sanitized().sphericalEquivalentDiopters
            val raw = 1f - vertexMetres * sphericalEquivalent
            return raw.coerceIn(MIN_COMPENSATION_SCALE, MAX_COMPENSATION_SCALE)
        }

        /**
         * Binocular effective compensation scale: arithmetic mean of the left
         * and right eye scales. Neutral `1.0` when detached.
         */
        fun magnificationCompensationScale(profile: UserPrescriptionProfile): Float =
            (magnificationCompensationScale(profile, EyeSide.LEFT) +
                magnificationCompensationScale(profile, EyeSide.RIGHT)) / 2f

        /**
         * Raw spectacle magnification factor `1 / (1 - d * SE)` of the insert
         * for [side]. Reciprocal of [magnificationCompensationScale].
         */
        fun spectacleMagnification(profile: UserPrescriptionProfile, side: EyeSide): Float =
            1f / magnificationCompensationScale(profile, side)

        /**
         * True when either eye has `|sphere| >= 4.00 D` and therefore needs a
         * vertex-distance fitting warning.
         */
        fun requiresVertexDistanceWarning(profile: UserPrescriptionProfile): Boolean =
            profile.sanitized().isHighPrescription

        /**
         * Human-readable fitting warning for high prescriptions, or `null`
         * when both eyes are below the 4.00 D threshold. Mentions the affected
         * eye(s), effective vertex distance, and insert attachment state.
         */
        fun vertexDistanceWarning(profile: UserPrescriptionProfile): String? {
            val clean = profile.sanitized()
            if (!clean.isHighPrescription) return null
            val affected = buildList {
                if (clean.leftEye.isHighPrescription) add("left")
                if (clean.rightEye.isHighPrescription) add("right")
            }.joinToString("+")
            val vertex = effectiveVertexDistanceMm(clean)
            val attachment = if (clean.insertAttached) {
                "magnetic insert attached"
            } else {
                "magnetic insert not attached"
            }
            return "High prescription ($affected eye |sphere| >= 4.00 D): check vertex distance " +
                "(${formatOneDecimal(vertex)} mm, $attachment) for accurate magnification compensation."
        }

        /** Full derived optical assessment for [profile]. */
        fun assess(profile: UserPrescriptionProfile): PrescriptionOpticalAssessment {
            val clean = profile.sanitized()
            val leftCompensation = magnificationCompensationScale(clean, EyeSide.LEFT)
            val rightCompensation = magnificationCompensationScale(clean, EyeSide.RIGHT)
            return PrescriptionOpticalAssessment(
                profile = clean,
                effectiveVertexDistanceMm = effectiveVertexDistanceMm(clean),
                leftCompensationScale = leftCompensation,
                rightCompensationScale = rightCompensation,
                effectiveCompensationScale = (leftCompensation + rightCompensation) / 2f,
                leftSpectacleMagnification = 1f / leftCompensation,
                rightSpectacleMagnification = 1f / rightCompensation,
                highPrescription = requiresVertexDistanceWarning(clean),
                vertexDistanceWarning = vertexDistanceWarning(clean),
            )
        }

        private fun formatOneDecimal(value: Float): String {
            val tenths = round(value * 10f).toInt()
            val whole = tenths / 10
            val fraction = abs(tenths % 10)
            return "$whole.$fraction"
        }
    }
}
