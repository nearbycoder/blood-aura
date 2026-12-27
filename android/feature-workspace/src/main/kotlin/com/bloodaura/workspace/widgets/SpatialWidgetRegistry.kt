package com.bloodaura.workspace.widgets

import com.bloodaura.core.hardware.AuraHardwareProfile
import com.bloodaura.core.hardware.DimmerState
import com.bloodaura.core.hardware.ElectrochromicDimmerController
import com.bloodaura.core.protocol.AuraMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.math.abs
import kotlin.math.roundToInt

/** Power breakdown of the XREAL Aura compute puck + dual micro-OLED panels. */
data class DrainBreakdown(
    val baselineWatts: Float,
    val displayWatts: Float,
    val panelWatts: Float,
    val neuttsWatts: Float,
    val totalWatts: Float,
    val effectiveRefreshHz: Int,
    val refreshFactor: Float,
    val brightnessFactor: Float,
    val dimmingFactor: Float,
    val activePanels: Int,
    val neuttsUsage: NeuttsUsage,
)

/**
 * Physics-inspired battery runtime estimator for XREAL Aura's compute puck:
 * **4,455 mAh / 34.84 Wh** (2S Li-ion, 7.82 V nominal) with **57W USB-C PD**.
 *
 * Drain model (documented so the UI can explain every watt):
 *  - `baselineWatts = 2.4 W`: Snapdragon Reality Elite, X1S co-processor, Wi-Fi 6E/BT 5.3,
 *    4-mic array and sensors at idle spatial load.
 *  - `displayWatts = 5.8 W × refreshFactor × brightnessFactor × dimmingFactor`:
 *    dual Sony Micro-OLED (1920×1200 per eye, 1050 nits peak) + display drivers at
 *    90 Hz / 100% brightness / dim 0.
 *      - refresh factor: 72 Hz = 0.82×, 90 Hz = 1.00×, 120 Hz = 1.32×.
 *      - brightness factor: `0.30 + 0.70 × brightness%` (backplane/driver floor at 0%).
 *      - dimming factor: `1 − 0.05 × level` (higher electrochromic tint = additive
 *        black pixels emit less light, saving up to 25% at level 5).
 *  - `panelWatts = activePanels × 0.42 W × refreshFactor`: GPU compositor + SceneCore
 *    surface cost per live spatial window.
 *  - `neuttsWatts = usage.averageWatts`: NeuTTS Mini 1 CPU synthesis / 4-mic capture.
 *
 * Runtime = `(34.84 Wh × batteryPct / 100) / totalDrainWatts`.
 */
object AuraBatteryEstimator {
    const val BATTERY_CAPACITY_MAH: Int = PuckTelemetrySnapshot.BATTERY_CAPACITY_MAH
    const val BATTERY_ENERGY_WH: Float = PuckTelemetrySnapshot.BATTERY_ENERGY_WH
    const val NOMINAL_VOLTAGE_V: Float = PuckTelemetrySnapshot.NOMINAL_VOLTAGE_V
    const val MAX_CHARGE_WATTS: Float = PuckTelemetrySnapshot.MAX_CHARGE_WATTS

    const val BASELINE_SYSTEM_WATTS: Float = 2.4f
    const val DISPLAY_PEAK_WATTS: Float = 5.8f
    const val PANEL_COMPOSITOR_WATTS: Float = 0.42f
    const val BRIGHTNESS_FLOOR_FRACTION: Float = 0.30f
    const val DIMMING_SAVING_PER_LEVEL: Float = 0.05f
    const val MIN_DRAIN_WATTS: Float = 0.5f
    const val MAX_ACTIVE_PANELS: Int = AuraHardwareProfile.MAX_CONCURRENT_APPS

    val REFRESH_POWER_FACTORS: Map<Int, Float> = mapOf(
        72 to 0.82f,
        90 to 1.00f,
        120 to 1.32f,
    )

    /** Maps any requested refresh rate onto the nearest supported panel mode (72 / 90 / 120 Hz). */
    fun normalizeRefreshRate(refreshRateHz: Int): Int =
        if (refreshRateHz in AuraHardwareProfile.REFRESH_RATES) {
            refreshRateHz
        } else {
            AuraHardwareProfile.REFRESH_RATES.minByOrNull { abs(it - refreshRateHz) } ?: 90
        }

    fun refreshFactor(refreshRateHz: Int): Float =
        REFRESH_POWER_FACTORS[normalizeRefreshRate(refreshRateHz)] ?: 1f

    fun brightnessFactor(brightnessPercent: Int): Float {
        val pct = brightnessPercent.coerceIn(0, 100) / 100f
        return BRIGHTNESS_FLOOR_FRACTION + (1f - BRIGHTNESS_FLOOR_FRACTION) * pct
    }

    fun dimmingFactor(dimmingLevel: Int): Float =
        1f - DIMMING_SAVING_PER_LEVEL * dimmingLevel.coerceIn(
            AuraHardwareProfile.DIMMING_LEVELS.first,
            AuraHardwareProfile.DIMMING_LEVELS.last,
        )

    fun normalizeInputs(inputs: BatteryDrainInputs): BatteryDrainInputs = inputs.copy(
        refreshRateHz = normalizeRefreshRate(inputs.refreshRateHz),
        brightnessPercent = inputs.brightnessPercent.coerceIn(0, 100),
        dimmingLevel = inputs.dimmingLevel.coerceIn(
            AuraHardwareProfile.DIMMING_LEVELS.first,
            AuraHardwareProfile.DIMMING_LEVELS.last,
        ),
        activePanels = inputs.activePanels.coerceIn(0, MAX_ACTIVE_PANELS),
    )

    fun breakdown(inputs: BatteryDrainInputs): DrainBreakdown {
        val normalized = normalizeInputs(inputs)
        val refresh = refreshFactor(normalized.refreshRateHz)
        val brightness = brightnessFactor(normalized.brightnessPercent)
        val dimming = dimmingFactor(normalized.dimmingLevel)
        val display = DISPLAY_PEAK_WATTS * refresh * brightness * dimming
        val panels = normalized.activePanels * PANEL_COMPOSITOR_WATTS * refresh
        val neutts = normalized.neuttsUsage.averageWatts
        val total = (BASELINE_SYSTEM_WATTS + display + panels + neutts).coerceAtLeast(MIN_DRAIN_WATTS)
        return DrainBreakdown(
            baselineWatts = BASELINE_SYSTEM_WATTS,
            displayWatts = display,
            panelWatts = panels,
            neuttsWatts = neutts,
            totalWatts = total,
            effectiveRefreshHz = normalized.refreshRateHz,
            refreshFactor = refresh,
            brightnessFactor = brightness,
            dimmingFactor = dimming,
            activePanels = normalized.activePanels,
            neuttsUsage = normalized.neuttsUsage,
        )
    }

    fun estimate(inputs: BatteryDrainInputs, batteryPct: Int = 100): BatteryRuntimeEstimate {
        val normalized = normalizeInputs(inputs)
        val breakdown = breakdown(normalized)
        val pct = batteryPct.coerceIn(0, 100)
        val remainingWh = BATTERY_ENERGY_WH * (pct / 100f)
        val hours = if (pct <= 0 || remainingWh <= 0f) 0f else remainingWh / breakdown.totalWatts
        return BatteryRuntimeEstimate(
            batteryPct = pct,
            remainingWh = remainingWh,
            drainWatts = breakdown.totalWatts,
            hoursRemaining = hours,
            minutesRemaining = (hours * 60f).roundToInt(),
            baselineWatts = breakdown.baselineWatts,
            displayWatts = breakdown.displayWatts,
            panelWatts = breakdown.panelWatts,
            neuttsWatts = breakdown.neuttsWatts,
            effectiveRefreshHz = breakdown.effectiveRefreshHz,
        )
    }

    fun hoursRemaining(
        refreshRateHz: Int = 90,
        brightnessPercent: Int = 80,
        dimmingLevel: Int = 2,
        activePanels: Int = 1,
        neuttsUsage: NeuttsUsage = NeuttsUsage.OFF,
        batteryPct: Int = 100,
    ): Float = estimate(
        BatteryDrainInputs(
            refreshRateHz = refreshRateHz,
            brightnessPercent = brightnessPercent,
            dimmingLevel = dimmingLevel,
            activePanels = activePanels,
            neuttsUsage = neuttsUsage,
        ),
        batteryPct = batteryPct,
    ).hoursRemaining
}

/**
 * Builds Home Assistant REST API service-call payloads for the smart-home widget.
 *
 * Endpoints follow the standard Home Assistant REST API:
 *  - `POST /api/services/{domain}/{service}` with `Authorization: Bearer <token>`,
 *  - `GET /api/states/{entity_id}` for state polling.
 */
object HomeAssistantRestPayloads {
    const val CONTENT_TYPE_JSON: String = "application/json"
    const val SERVICE_PREFIX: String = "/api/services"
    const val STATE_PREFIX: String = "/api/states"

    fun headers(accessToken: String? = null): Map<String, String> {
        val headers = linkedMapOf(
            "Content-Type" to CONTENT_TYPE_JSON,
            "Accept" to CONTENT_TYPE_JSON,
        )
        val token = accessToken?.trim().orEmpty()
        if (token.isNotEmpty()) headers["Authorization"] = "Bearer $token"
        return headers
    }

    fun servicePath(domain: String, service: String): String =
        "$SERVICE_PREFIX/${domain.trim().lowercase()}/${service.trim().lowercase()}"

    fun statePath(entityId: String): String = "$STATE_PREFIX/${entityId.trim()}"

    fun turnOnPayload(
        device: SmartHomeDevice,
        brightnessPct: Int? = null,
        color: SmartHomeColor? = null,
        transitionSec: Float? = null,
    ): String {
        val safe = device.sanitized()
        return buildJsonObject {
            put("entity_id", safe.entityId)
            if (safe.supportsBrightness && brightnessPct != null) {
                put("brightness", SmartHomeDevice.brightnessPctTo255(brightnessPct))
            }
            if (safe.supportsColor && color != null) {
                val safeColor = color.sanitized()
                putJsonArray("rgb_color") {
                    add(safeColor.red)
                    add(safeColor.green)
                    add(safeColor.blue)
                }
            }
            if (transitionSec != null && transitionSec.isFinite() && transitionSec > 0f) {
                put("transition", transitionSec.toDouble())
            }
        }.toString()
    }

    fun turnOnRequest(
        device: SmartHomeDevice,
        accessToken: String? = null,
        brightnessPct: Int? = null,
        color: SmartHomeColor? = null,
        transitionSec: Float? = null,
    ): HomeAssistantRequest {
        val safe = device.sanitized()
        val resolvedBrightness = brightnessPct ?: if (safe.supportsBrightness) safe.brightnessPct else null
        val resolvedColor = color ?: if (safe.supportsColor) safe.color else null
        return HomeAssistantRequest(
            method = "POST",
            path = servicePath(safe.domain.serviceDomain, "turn_on"),
            headers = headers(accessToken),
            body = turnOnPayload(
                device = safe,
                brightnessPct = resolvedBrightness,
                color = resolvedColor,
                transitionSec = transitionSec,
            ),
        )
    }

    fun turnOffPayload(entityId: String): String = buildJsonObject {
        put("entity_id", entityId.trim())
    }.toString()

    fun turnOffRequest(
        entityId: String,
        domain: String = entityId.trim().substringBefore('.', "light"),
        accessToken: String? = null,
    ): HomeAssistantRequest {
        val serviceDomain = SmartHomeDomain.fromWire(domain)?.serviceDomain ?: domain.trim().lowercase()
        return HomeAssistantRequest(
            method = "POST",
            path = servicePath(serviceDomain, "turn_off"),
            headers = headers(accessToken),
            body = turnOffPayload(entityId),
        )
    }

    fun sceneTurnOnPayload(sceneEntityId: String, transitionSec: Float? = null): String =
        buildJsonObject {
            put("entity_id", sceneEntityId.trim())
            if (transitionSec != null && transitionSec.isFinite() && transitionSec > 0f) {
                put("transition", transitionSec.toDouble())
            }
        }.toString()

    fun sceneTurnOnRequest(
        sceneEntityId: String,
        accessToken: String? = null,
        transitionSec: Float? = null,
    ): HomeAssistantRequest = HomeAssistantRequest(
        method = "POST",
        path = servicePath("scene", "turn_on"),
        headers = headers(accessToken),
        body = sceneTurnOnPayload(sceneEntityId, transitionSec),
    )
}

/**
 * Stateful manager for Blood Aura's floating ambient widgets and live
 * complications.
 *
 * Owns:
 *  - the reactive widget list ([widgets] `StateFlow<List<SpatialWidgetState>>`),
 *    with add / remove / pin / reposition / recenter operations,
 *  - the puck telemetry flow and realistic battery runtime estimation across
 *    72 / 90 / 120 Hz, brightness, electrochromic dimming, active panel count
 *    and NeuTTS usage,
 *  - the ambient-lux auto-dimmer bridge onto [ElectrochromicDimmerController],
 *  - the Home Assistant room devices and REST payload/request generation.
 */
class SpatialWidgetRegistry(
    initialWidgets: List<SpatialWidgetState>? = null,
    initialTelemetry: PuckTelemetrySnapshot = PuckTelemetrySnapshot(),
    initialDevices: List<SmartHomeDevice> = SmartHomeDevice.DEFAULT_ROOM_LIGHTS,
    initialAutoDimming: Boolean = false,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val idGenerator: (SpatialWidgetKind, Int) -> String = { kind, index -> "${kind.wire}-${index + 1}" },
) {
    /** Live electrochromic dimmer shared with the ambient-lux widget. */
    val dimmer: ElectrochromicDimmerController = ElectrochromicDimmerController(
        initialLevel = 2,
        initialAuto = initialAutoDimming,
    )

    val dimmerState: StateFlow<DimmerState> get() = dimmer.state

    private val _ambientLux = MutableStateFlow<Float?>(null)
    val ambientLux: StateFlow<Float?> = _ambientLux

    private val _widgets = MutableStateFlow((initialWidgets ?: defaultWidgets(clock())).map { it.normalized() })
    /** Reactive list of mounted ambient widgets. */
    val widgets: StateFlow<List<SpatialWidgetState>> = _widgets

    /** Alias for callers that refer to the registry state as a single flow. */
    val state: StateFlow<List<SpatialWidgetState>> get() = _widgets

    private val _telemetry = MutableStateFlow(initialTelemetry.sanitized())
    val telemetry: StateFlow<PuckTelemetrySnapshot> = _telemetry

    val puckTelemetry: StateFlow<PuckTelemetrySnapshot> get() = _telemetry

    private val _powerInputs = MutableStateFlow(
        BatteryDrainInputs(
            refreshRateHz = 90,
            brightnessPercent = 80,
            dimmingLevel = dimmer.level,
            activePanels = initialTelemetry.sanitized().activePanels,
            neuttsUsage = NeuttsUsage.OFF,
        ),
    )
    /** Current operating conditions feeding the battery runtime estimator. */
    val powerInputs: StateFlow<BatteryDrainInputs> = _powerInputs

    private val _smartHomeDevices = MutableStateFlow(initialDevices.map { it.sanitized() }.filter { it.entityId.isNotEmpty() })
    val smartHomeDevices: StateFlow<List<SmartHomeDevice>> = _smartHomeDevices

    init {
        val inputs = _powerInputs.value
        val safe = _telemetry.value
        _telemetry.value = safe.copy(
            activePanels = inputs.activePanels,
            estimatedHoursLeft = AuraBatteryEstimator.estimate(inputs, safe.batteryPct).hoursRemaining,
        )
    }

    // ── Widget inventory ─────────────────────────────────────────────────────

    fun snapshot(): List<SpatialWidgetState> = _widgets.value

    fun widgetById(id: String): SpatialWidgetState? =
        _widgets.value.firstOrNull { it.id == id.trim() }

    fun widgetByKind(kind: SpatialWidgetKind): SpatialWidgetState? =
        _widgets.value.firstOrNull { it.kind == kind }

    val hudWidgets: List<SpatialWidgetState> get() = _widgets.value.filter { it.placement.isHud }

    val worldPinnedWidgets: List<SpatialWidgetState> get() = _widgets.value.filter { it.placement.isWorldPinned }

    val dockAttachedWidgets: List<SpatialWidgetState> get() = _widgets.value.filter { it.placement.isDockAttached }

    fun widgetsAtCorner(corner: HudCorner): List<SpatialWidgetState> =
        _widgets.value.filter { (it.placement as? WidgetPlacement.Hud)?.corner == corner }

    fun addWidget(
        kind: SpatialWidgetKind,
        placement: WidgetPlacement = kind.defaultPlacement,
        title: String = kind.defaultTitle,
        pinned: Boolean = false,
        visible: Boolean = true,
        id: String? = null,
    ): SpatialWidgetState {
        val existing = _widgets.value
        val existingIds = existing.map { it.id }.toSet()
        val requestedId = id?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedId = if (requestedId != null && requestedId !in existingIds) {
            requestedId
        } else {
            nextUniqueId(kind, existingIds)
        }
        val now = clock()
        val widget = SpatialWidgetState(
            id = resolvedId,
            kind = kind,
            title = title,
            placement = placement,
            pinned = pinned,
            visible = visible,
            addedAtMillis = now,
            updatedAtMillis = now,
        ).normalized()
        _widgets.value = existing + widget
        return widget
    }

    private fun nextUniqueId(kind: SpatialWidgetKind, existingIds: Set<String>): String {
        var index = existingIds.size
        var candidate = idGenerator(kind, index)
        var guard = 0
        while (candidate.isBlank() || candidate in existingIds) {
            index++
            guard++
            if (guard > 10_000) {
                candidate = "${kind.wire}-${clock()}-$index"
                break
            }
            candidate = idGenerator(kind, index)
        }
        return candidate
    }

    fun removeWidget(id: String): SpatialWidgetState? {
        val key = id.trim()
        val existing = _widgets.value
        val target = existing.firstOrNull { it.id == key } ?: return null
        _widgets.value = existing.filterNot { it.id == key }
        return target
    }

    fun removeWidgetsByKind(kind: SpatialWidgetKind): List<SpatialWidgetState> {
        val existing = _widgets.value
        val removed = existing.filter { it.kind == kind }
        if (removed.isNotEmpty()) _widgets.value = existing.filterNot { it.kind == kind }
        return removed
    }

    fun clearWidgets(): List<SpatialWidgetState> {
        val existing = _widgets.value
        _widgets.value = emptyList()
        return existing
    }

    fun pinWidget(id: String, placement: WidgetPlacement? = null): SpatialWidgetState? =
        updateWidget(id) { current ->
            current.copy(pinned = true, placement = placement ?: current.placement)
        }

    fun unpinWidget(id: String): SpatialWidgetState? =
        updateWidget(id) { it.copy(pinned = false) }

    fun repositionWidget(id: String, placement: WidgetPlacement): SpatialWidgetState? =
        updateWidget(id) { it.copy(placement = placement) }

    fun moveWidgetToHud(
        id: String,
        corner: HudCorner,
        marginDp: Int = 12,
        slot: Int = 0,
    ): SpatialWidgetState? = repositionWidget(
        id = id,
        placement = WidgetPlacement.Hud(
            corner = corner,
            marginDp = marginDp.coerceIn(0, 64),
            slot = slot.coerceAtLeast(0),
        ),
    )

    fun pinWidgetToWorld(
        id: String,
        xMeters: Float,
        yMeters: Float,
        zMeters: Float,
        anchorId: String = "world-pin",
        yawDeg: Float = 0f,
        pitchDeg: Float = 0f,
    ): SpatialWidgetState? {
        val safeX = if (xMeters.isFinite()) xMeters.coerceIn(-4f, 4f) else 0f
        val safeY = if (yMeters.isFinite()) yMeters.coerceIn(-2f, 2f) else 0f
        val safeZ = if (zMeters.isFinite()) zMeters.coerceIn(0.5f, 5f) else 1.8f
        val safeYaw = if (yawDeg.isFinite()) yawDeg.coerceIn(-180f, 180f) else 0f
        val safePitch = if (pitchDeg.isFinite()) pitchDeg.coerceIn(-90f, 90f) else 0f
        return pinWidget(
            id = id,
            placement = WidgetPlacement.WorldPinned(
                anchorId = anchorId.trim().ifEmpty { "world-pin" },
                xMeters = safeX,
                yMeters = safeY,
                zMeters = safeZ,
                yawDeg = safeYaw,
                pitchDeg = safePitch,
            ),
        )
    }

    fun attachWidgetToDock(
        id: String,
        slot: Int = 0,
        edge: DockEdge = DockEdge.BOTTOM,
    ): SpatialWidgetState? = repositionWidget(
        id = id,
        placement = WidgetPlacement.DockAttached(slot = slot.coerceAtLeast(0), edge = edge),
    )

    fun setWidgetVisible(id: String, visible: Boolean): SpatialWidgetState? =
        updateWidget(id) { it.copy(visible = visible) }

    fun setWidgetOpacity(id: String, opacity: Float): SpatialWidgetState? =
        updateWidget(id) { it.copy(opacity = opacity) }

    fun setWidgetScale(id: String, scale: Float): SpatialWidgetState? =
        updateWidget(id) { it.copy(scale = scale) }

    /**
     * Resets unpinned widgets to their ergonomic default placements.
     * Pinned widgets stay put unless [includePinned] is true.
     * @return number of widgets whose placement changed.
     */
    fun recenterWidgets(includePinned: Boolean = false): Int {
        val existing = _widgets.value
        if (existing.isEmpty()) return 0
        val now = clock()
        var moved = 0
        val updated = existing.map { widget ->
            if (widget.pinned && !includePinned) {
                widget
            } else {
                val target = widget.kind.defaultPlacement
                if (widget.placement != target) {
                    moved++
                    widget.copy(placement = target, updatedAtMillis = now)
                } else {
                    widget
                }
            }
        }
        if (moved > 0) _widgets.value = updated
        return moved
    }

    private fun updateWidget(
        id: String,
        transform: (SpatialWidgetState) -> SpatialWidgetState,
    ): SpatialWidgetState? {
        val key = id.trim()
        val existing = _widgets.value
        val target = existing.firstOrNull { it.id == key } ?: return null
        val updated = transform(target).normalized().copy(updatedAtMillis = clock())
        _widgets.value = existing.map { if (it.id == key) updated else it }
        return updated
    }

    // ── Puck telemetry + battery runtime ─────────────────────────────────────

    /**
     * Ingests a new puck telemetry snapshot, clamps out-of-range sensor values
     * and recomputes `estimatedHoursLeft` from the current power inputs.
     */
    fun updatePuckTelemetry(snapshot: PuckTelemetrySnapshot): PuckTelemetrySnapshot {
        val safe = snapshot.sanitized()
        val inputs = _powerInputs.value.copy(
            activePanels = safe.activePanels,
            dimmingLevel = dimmer.level,
        )
        val estimate = AuraBatteryEstimator.estimate(inputs, safe.batteryPct)
        val normalized = safe.copy(estimatedHoursLeft = estimate.hoursRemaining)
        _powerInputs.value = inputs
        _telemetry.value = normalized
        return normalized
    }

    /** Sanitizes and updates raw sensor telemetry, deriving thermal state from X1S temperature. */
    fun updatePuckSensors(
        batteryPct: Int,
        wattsCharging: Float = 0f,
        x1sTempC: Float = PuckTelemetrySnapshot.DEFAULT_X1S_TEMP_C,
        ramUsedGb: Float = 3.6f,
        activePanels: Int = _telemetry.value.activePanels,
    ): PuckTelemetrySnapshot = updatePuckTelemetry(
        PuckTelemetrySnapshot.fromSensors(
            batteryPct = batteryPct,
            wattsCharging = wattsCharging,
            x1sTempC = x1sTempC,
            ramUsedGb = ramUsedGb,
            activePanels = activePanels,
        ),
    )

    fun setRefreshRate(refreshRateHz: Int): BatteryRuntimeEstimate =
        applyPowerInputs(_powerInputs.value.copy(refreshRateHz = refreshRateHz))

    fun setBrightnessPercent(brightnessPercent: Int): BatteryRuntimeEstimate =
        applyPowerInputs(_powerInputs.value.copy(brightnessPercent = brightnessPercent))

    fun setActivePanels(activePanels: Int): BatteryRuntimeEstimate =
        applyPowerInputs(_powerInputs.value.copy(activePanels = activePanels))

    fun setNeuttsUsage(usage: NeuttsUsage): BatteryRuntimeEstimate =
        applyPowerInputs(_powerInputs.value.copy(neuttsUsage = usage))

    fun setDimmingLevel(level: Int): BatteryRuntimeEstimate {
        dimmer.setLevel(level)
        return publishPowerInputs(_powerInputs.value.copy(dimmingLevel = dimmer.level))
    }

    /**
     * Applies a full set of operating conditions. Explicitly provided dimming
     * level is also pushed into the shared [dimmer] controller.
     */
    fun applyPowerInputs(inputs: BatteryDrainInputs): BatteryRuntimeEstimate {
        val normalized = AuraBatteryEstimator.normalizeInputs(inputs)
        if (dimmer.level != normalized.dimmingLevel) {
            dimmer.setLevel(normalized.dimmingLevel)
        }
        return publishPowerInputs(normalized)
    }

    private fun publishPowerInputs(inputs: BatteryDrainInputs): BatteryRuntimeEstimate {
        val normalized = AuraBatteryEstimator.normalizeInputs(inputs)
        val estimate = AuraBatteryEstimator.estimate(normalized, _telemetry.value.batteryPct)
        _powerInputs.value = normalized
        _telemetry.value = _telemetry.value.copy(
            activePanels = normalized.activePanels,
            estimatedHoursLeft = estimate.hoursRemaining,
        )
        return estimate
    }

    fun estimateBatteryRuntime(
        batteryPct: Int = _telemetry.value.batteryPct,
        inputs: BatteryDrainInputs = _powerInputs.value,
    ): BatteryRuntimeEstimate {
        val resolved = if (inputs == _powerInputs.value) {
            inputs.copy(dimmingLevel = dimmer.level)
        } else {
            inputs
        }
        return AuraBatteryEstimator.estimate(resolved, batteryPct)
    }

    fun estimatedHoursLeft(): Float = estimateBatteryRuntime().hoursRemaining

    /** Re-syncs the battery estimate after external changes to [dimmer]. */
    fun refreshBatteryEstimate(): BatteryRuntimeEstimate =
        publishPowerInputs(_powerInputs.value.copy(dimmingLevel = dimmer.level))

    // ── Ambient lux auto-dimmer ──────────────────────────────────────────────

    fun setAutoDimming(enabled: Boolean): Int {
        val level = dimmer.setAuto(enabled, _ambientLux.value)
        publishPowerInputs(_powerInputs.value.copy(dimmingLevel = dimmer.level))
        return level
    }

    fun onAmbientLuxChanged(lux: Float): Int {
        val safeLux = if (lux.isFinite()) lux.coerceAtLeast(0f) else 0f
        _ambientLux.value = safeLux
        val level = dimmer.onAmbientLuxChanged(safeLux)
        if (_powerInputs.value.dimmingLevel != dimmer.level) {
            publishPowerInputs(_powerInputs.value.copy(dimmingLevel = dimmer.level))
        }
        return level
    }

    fun applyModePreset(mode: AuraMode): Int {
        val level = dimmer.applyModePreset(mode)
        publishPowerInputs(_powerInputs.value.copy(dimmingLevel = dimmer.level))
        return level
    }

    // ── Home Assistant smart-home devices + REST ─────────────────────────────

    fun smartHomeDeviceById(entityId: String): SmartHomeDevice? {
        val id = entityId.trim()
        return _smartHomeDevices.value.firstOrNull { it.entityId == id }
    }

    fun setSmartHomeDevices(devices: List<SmartHomeDevice>): List<SmartHomeDevice> {
        val safe = devices.map { it.sanitized() }.filter { it.entityId.isNotEmpty() }
        _smartHomeDevices.value = safe
        return safe
    }

    fun upsertSmartHomeDevice(device: SmartHomeDevice): SmartHomeDevice {
        val safe = device.sanitized()
        if (safe.entityId.isEmpty()) return safe
        val existing = _smartHomeDevices.value
        _smartHomeDevices.value = if (existing.any { it.entityId == safe.entityId }) {
            existing.map { if (it.entityId == safe.entityId) safe else it }
        } else {
            existing + safe
        }
        return safe
    }

    private fun replaceSmartHomeDevice(device: SmartHomeDevice) {
        _smartHomeDevices.value = _smartHomeDevices.value.map {
            if (it.entityId == device.entityId) device else it
        }
    }

    /**
     * Toggles a light/switch locally and returns the matching Home Assistant
     * REST request (or `null` when the entity is unknown). Scenes always trigger
     * a `scene.turn_on` call and deactivate sibling scenes locally.
     */
    fun toggleSmartHomeDevice(entityId: String, accessToken: String? = null): HomeAssistantRequest? {
        val device = smartHomeDeviceById(entityId) ?: return null
        return if (device.domain == SmartHomeDomain.SCENE) {
            activateSmartHomeScene(device.entityId, accessToken)
        } else {
            setSmartHomeDeviceOn(device.entityId, !device.isOn, accessToken)
        }
    }

    fun setSmartHomeDeviceOn(
        entityId: String,
        on: Boolean,
        accessToken: String? = null,
    ): HomeAssistantRequest? {
        val device = smartHomeDeviceById(entityId) ?: return null
        if (device.domain == SmartHomeDomain.SCENE) {
            if (on) return activateSmartHomeScene(device.entityId, accessToken)
            replaceSmartHomeDevice(device.copy(isOn = false))
            return null
        }
        val updated = device.copy(
            isOn = on,
            brightnessPct = if (on && device.brightnessPct <= 0) 100 else device.brightnessPct,
        ).sanitized()
        replaceSmartHomeDevice(updated)
        return if (updated.isOn) {
            HomeAssistantRestPayloads.turnOnRequest(updated, accessToken = accessToken)
        } else {
            HomeAssistantRestPayloads.turnOffRequest(
                entityId = updated.entityId,
                domain = updated.domain.serviceDomain,
                accessToken = accessToken,
            )
        }
    }

    /**
     * Updates a light's brightness (0..100%). Setting 0 turns the light off;
     * any positive value powers it on and emits a `light.turn_on` payload.
     */
    fun setSmartHomeBrightness(
        entityId: String,
        brightnessPct: Int,
        accessToken: String? = null,
    ): HomeAssistantRequest? {
        val device = smartHomeDeviceById(entityId) ?: return null
        if (!device.domain.supportsBrightness) return null
        val clamped = brightnessPct.coerceIn(0, 100)
        val updated = device.copy(
            brightnessPct = clamped,
            isOn = clamped > 0,
        ).sanitized()
        replaceSmartHomeDevice(updated)
        return if (updated.isOn) {
            HomeAssistantRestPayloads.turnOnRequest(updated, accessToken = accessToken)
        } else {
            HomeAssistantRestPayloads.turnOffRequest(
                entityId = updated.entityId,
                domain = updated.domain.serviceDomain,
                accessToken = accessToken,
            )
        }
    }

    /**
     * Updates a light's RGB color. Returns a `light.turn_on` request when the
     * light is currently on (pushing the new color immediately), otherwise
     * `null` because color is only stored for the next power-on.
     */
    fun setSmartHomeColor(
        entityId: String,
        color: SmartHomeColor,
        accessToken: String? = null,
    ): HomeAssistantRequest? {
        val device = smartHomeDeviceById(entityId) ?: return null
        if (!device.domain.supportsColor) return null
        val updated = device.copy(color = color.sanitized(), supportsColor = true)
        replaceSmartHomeDevice(updated)
        return if (updated.isOn) {
            HomeAssistantRestPayloads.turnOnRequest(updated, accessToken = accessToken)
        } else {
            null
        }
    }

    fun activateSmartHomeScene(
        entityId: String,
        accessToken: String? = null,
        transitionSec: Float? = null,
    ): HomeAssistantRequest? {
        val device = smartHomeDeviceById(entityId) ?: return null
        if (device.domain != SmartHomeDomain.SCENE) return null
        _smartHomeDevices.value = _smartHomeDevices.value.map { candidate ->
            when {
                candidate.entityId == device.entityId -> candidate.copy(isOn = true)
                candidate.domain == SmartHomeDomain.SCENE -> candidate.copy(isOn = false)
                else -> candidate
            }
        }
        return HomeAssistantRestPayloads.sceneTurnOnRequest(
            sceneEntityId = device.entityId,
            accessToken = accessToken,
            transitionSec = transitionSec,
        )
    }

    /** Builds the REST request for an already known [device] without mutating state. */
    fun buildSmartHomeRequest(
        device: SmartHomeDevice,
        turnOn: Boolean,
        accessToken: String? = null,
    ): HomeAssistantRequest {
        val safe = device.sanitized()
        return when {
            safe.domain == SmartHomeDomain.SCENE ->
                HomeAssistantRestPayloads.sceneTurnOnRequest(safe.entityId, accessToken = accessToken)
            turnOn ->
                HomeAssistantRestPayloads.turnOnRequest(safe, accessToken = accessToken)
            else ->
                HomeAssistantRestPayloads.turnOffRequest(
                    entityId = safe.entityId,
                    domain = safe.domain.serviceDomain,
                    accessToken = accessToken,
                )
        }
    }

    companion object {
        /** All six ambient widgets in their ergonomic default placements. */
        fun defaultWidgets(nowMillis: Long = 0L): List<SpatialWidgetState> =
            SpatialWidgetKind.entries.map { kind ->
                SpatialWidgetState(
                    id = "widget-${kind.wire}",
                    kind = kind,
                    title = kind.defaultTitle,
                    placement = kind.defaultPlacement,
                    addedAtMillis = nowMillis,
                    updatedAtMillis = nowMillis,
                )
            }
    }
}
