package com.bloodaura.openai.agent

import com.bloodaura.core.protocol.AnchorMode
import com.bloodaura.core.protocol.ArrangeWorkspaceCommand
import com.bloodaura.core.protocol.AudioControlCommand
import com.bloodaura.core.protocol.AuraCommand
import com.bloodaura.core.protocol.AuraCommandBus
import com.bloodaura.core.protocol.AuraCommandResult
import com.bloodaura.core.protocol.AuraMode
import com.bloodaura.core.protocol.AuraThemePreset
import com.bloodaura.core.protocol.AuraWorkspaceState
import com.bloodaura.core.protocol.BloodXrCatalog
import com.bloodaura.core.protocol.CaptureSpatialMomentCommand
import com.bloodaura.core.protocol.CloseAppCommand
import com.bloodaura.core.protocol.CustomizeThemeCommand
import com.bloodaura.core.protocol.FocusWindowCommand
import com.bloodaura.core.protocol.GamingProfileCommand
import com.bloodaura.core.protocol.LaunchBloodXrWorldCommand
import com.bloodaura.core.protocol.ListOpenWindowsCommand
import com.bloodaura.core.protocol.LoadWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.MediaAction
import com.bloodaura.core.protocol.MediaControlCommand
import com.bloodaura.core.protocol.MoveResizeWindowCommand
import com.bloodaura.core.protocol.MutateXrSceneCommand
import com.bloodaura.core.protocol.OpenAppCommand
import com.bloodaura.core.protocol.PinWindowCommand
import com.bloodaura.core.protocol.RecenterSpaceCommand
import com.bloodaura.core.protocol.SaveWorkspaceSnapshotCommand
import com.bloodaura.core.protocol.SetDisplayBrightnessCommand
import com.bloodaura.core.protocol.SetElectrochromicDimmingCommand
import com.bloodaura.core.protocol.SetRefreshRateCommand
import com.bloodaura.core.protocol.SetVoicePersonaCommand
import com.bloodaura.core.protocol.SpatialCapture
import com.bloodaura.core.protocol.SpatialPose
import com.bloodaura.core.protocol.SpatialWindow
import com.bloodaura.core.protocol.StartVoiceCloneCommand
import com.bloodaura.core.protocol.SwitchModeCommand
import com.bloodaura.core.protocol.ThemePresetId
import com.bloodaura.core.protocol.ToggleHandRaysCommand
import com.bloodaura.core.protocol.VoiceCloneSession
import com.bloodaura.core.protocol.WindowKind
import com.bloodaura.core.protocol.WindowLod
import com.bloodaura.core.protocol.WindowSlot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/** Risk classification used by the confirmation gate. */
enum class RiskLevel(val order: Int) {
    LOW(0),
    MEDIUM(1),
    HIGH(2),
}

/** Lifecycle of one [AgentWorkflowPlan]. */
enum class WorkflowPlanStatus {
    DRAFT,
    AWAITING_CONFIRMATION,
    EXECUTING,
    COMPLETED,
    PARTIAL_ROLLED_BACK,
    CANCELLED,
    FAILED,
}

typealias WorkflowStatus = WorkflowPlanStatus
typealias PlanStatus = WorkflowPlanStatus
typealias PlanLifecycleState = WorkflowPlanStatus

/** Explicit user confirmation channel for gated workflows. */
enum class ConfirmationMethod(val wire: String) {
    VOICE("voice"),
    PINCH("pinch"),
}

/** Global undo/redo history action. */
enum class HistoryAction { UNDO, REDO }

/** Proof that the user explicitly approved a confirmation-gated workflow. */
data class ConfirmationRecord(
    val planId: String,
    val method: ConfirmationMethod,
    val confirmed: Boolean,
    val timestampMs: Long,
)

/**
 * One command in an [AgentWorkflowPlan].
 *
 * Construct this through [AgenticWorkflowPlanner.createPlan]; [inverseCommand]
 * is derived automatically from the pre-execution [AuraWorkspaceState] snapshot.
 */
data class PlannedStep(
    val index: Int,
    val command: AuraCommand,
    val rationale: String,
    val reversible: Boolean,
    val inverseCommand: AuraCommand?,
    val dependsOnStepIndices: List<Int> = emptyList(),
) {
    val riskLevel: RiskLevel
        get() = AgenticWorkflowPlanner.classifyCommandRiskStatic(command)
}

/**
 * A bounded (1..10 step), dry-runnable multi-step agentic spatial workflow.
 */
data class AgentWorkflowPlan(
    val planId: String,
    val goal: String,
    val steps: List<PlannedStep>,
    val riskLevel: RiskLevel,
    val estimatedDurationMs: Long,
    val requiresConfirmation: Boolean,
    val createdAtMs: Long,
) {
    val stepCount: Int get() = steps.size

    val isFullyReversible: Boolean get() = steps.all { it.reversible }

    /** Inverse commands in rollback order (last step first). */
    val compensatingCommands: List<AuraCommand>
        get() = steps.sortedByDescending { it.index }.mapNotNull { it.inverseCommand }
}

/** Result of one command dispatched during plan execution or rollback. */
data class CommandExecutionRecord(
    val index: Int,
    val command: AuraCommand,
    val success: Boolean,
    val summary: String,
    val stateJson: String = "{}",
)

/** Result of executing (or attempting to execute) a plan. */
data class WorkflowExecutionResult(
    val planId: String,
    val status: WorkflowPlanStatus,
    val success: Boolean,
    val executedStepIndices: List<Int> = emptyList(),
    val failedStepIndex: Int? = null,
    val stepResults: List<CommandExecutionRecord> = emptyList(),
    val rolledBackStepIndices: List<Int> = emptyList(),
    val rollbackResults: List<CommandExecutionRecord> = emptyList(),
    val awaitingConfirmation: Boolean = false,
    val message: String = "",
    val undoEntryAdded: Boolean = false,
)

/** One step in a dry-run preview, including its classified risk. */
data class DryRunStepPreview(
    val index: Int,
    val command: AuraCommand,
    val rationale: String,
    val riskLevel: RiskLevel,
    val reversible: Boolean,
    val inverseCommand: AuraCommand?,
    val dependsOnStepIndices: List<Int>,
    val requiresConfirmation: Boolean,
)

/** Complete simulation of an [AgentWorkflowPlan] before any command is dispatched. */
data class WorkflowDryRunPreview(
    val planId: String,
    val goal: String,
    val riskLevel: RiskLevel,
    val requiresConfirmation: Boolean,
    val estimatedDurationMs: Long,
    val steps: List<PlannedStep>,
    val stepPreviews: List<DryRunStepPreview>,
    val before: AuraWorkspaceState,
    val projectedAfter: AuraWorkspaceState,
    val reversibleStepCount: Int,
    val nonReversibleStepIndices: List<Int>,
    val warnings: List<String>,
    val confirmationReason: String?,
    val createdAtMs: Long,
) {
    val stepCount: Int get() = steps.size

    val inverseCommands: List<AuraCommand>
        get() = steps.sortedByDescending { it.index }.mapNotNull { it.inverseCommand }

    val requiresRollbackAcknowledgement: Boolean
        get() = nonReversibleStepIndices.isNotEmpty()
}

/** Bounded global undo/redo entry for a completed workflow. */
data class WorkflowUndoEntry(
    val entryId: String,
    val planId: String,
    val goal: String,
    val forwardCommands: List<AuraCommand>,
    val inverseCommands: List<AuraCommand>,
    val createdAtMs: Long,
)

/** Result of undoing or redoing the latest workflow. */
data class WorkflowHistoryResult(
    val action: HistoryAction,
    val success: Boolean,
    val planId: String? = null,
    val entryId: String? = null,
    val executedCommands: List<AuraCommand> = emptyList(),
    val stepResults: List<CommandExecutionRecord> = emptyList(),
    val failedCommandIndex: Int? = null,
    val message: String = "",
    val undoDepth: Int = 0,
    val redoDepth: Int = 0,
)

typealias UndoResult = WorkflowHistoryResult

/** Observable state exposed by [AgenticWorkflowPlanner.state]. */
data class AgentPlannerState(
    val plans: Map<String, AgentWorkflowPlan> = emptyMap(),
    val planStatuses: Map<String, WorkflowPlanStatus> = emptyMap(),
    val activePlanId: String? = null,
    val confirmations: Map<String, ConfirmationRecord> = emptyMap(),
    val previews: Map<String, WorkflowDryRunPreview> = emptyMap(),
    val lastPreview: WorkflowDryRunPreview? = null,
    val lastExecution: WorkflowExecutionResult? = null,
    val undoStack: List<WorkflowUndoEntry> = emptyList(),
    val redoStack: List<WorkflowUndoEntry> = emptyList(),
    val lastHistoryResult: WorkflowHistoryResult? = null,
    val workspaceState: AuraWorkspaceState = AuraWorkspaceState(),
) {
    val currentPlan: AgentWorkflowPlan? get() = activePlanId?.let { plans[it] }

    val plan: AgentWorkflowPlan? get() = currentPlan

    val workflowPlan: AgentWorkflowPlan? get() = currentPlan

    val preview: WorkflowDryRunPreview? get() = lastPreview

    val currentStatus: WorkflowPlanStatus? get() = activePlanId?.let { planStatuses[it] }

    val status: WorkflowPlanStatus? get() = currentStatus

    val activeStatus: WorkflowPlanStatus? get() = currentStatus

    val currentRiskLevel: RiskLevel? get() = currentPlan?.riskLevel

    val requiresConfirmation: Boolean get() = currentPlan?.requiresConfirmation == true

    val currentConfirmation: ConfirmationRecord? get() = activePlanId?.let { confirmations[it] }

    val isConfirmed: Boolean get() = currentConfirmation?.confirmed == true

    val isAwaitingConfirmation: Boolean
        get() = currentStatus == WorkflowPlanStatus.AWAITING_CONFIRMATION

    val canUndo: Boolean get() = undoStack.isNotEmpty()

    val canRedo: Boolean get() = redoStack.isNotEmpty()

    val undoDepth: Int get() = undoStack.size

    val redoDepth: Int get() = redoStack.size

    fun planStatus(planId: String): WorkflowPlanStatus? = planStatuses[planId]

    fun confirmationFor(planId: String): ConfirmationRecord? = confirmations[planId]
}

/**
 * Multi-step agentic spatial workflow planner with dry-run preview, an explicit
 * voice/pinch confirmation gate, automatic inverse-command generation, mid-chain
 * transactional rollback and a bounded global undo/redo stack (depth 20).
 *
 * Plans are capped at 1..10 steps so a model cannot enter a runaway loop. Every
 * [PlannedStep] carries an inverse command derived from the workspace snapshot
 * before that step runs, e.g.:
 *
 *  - [SwitchModeCommand] -> previous [AuraMode]
 *  - [SetElectrochromicDimmingCommand] -> previous dimming level / auto mode
 *  - [SetRefreshRateCommand] -> previous refresh rate in Hz
 *  - [OpenAppCommand] -> [CloseAppCommand] for the opened target
 *
 * Destructive or privacy-sensitive actions (closing all windows, capturing a
 * spatial camera moment, resetting theme presets, loading a snapshot, starting
 * a voice clone) are classified [RiskLevel.HIGH] and require an explicit
 * [confirmPlan] call using [ConfirmationMethod.VOICE] or
 * [ConfirmationMethod.PINCH] before [executePlan] may dispatch anything.
 */
class AgenticWorkflowPlanner(
    initialState: AuraWorkspaceState = AuraWorkspaceState(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val idGenerator: () -> String = { UUID.randomUUID().toString().take(8) },
    historyDepth: Int = DEFAULT_UNDO_DEPTH,
) {
    /**
     * Convenience constructor binding the planner to a command bus; plans still
     * use the explicit executor overloads, which lets callers wrap or simulate
     * dispatch failures deterministically.
     */
    constructor(commandBus: AuraCommandBus) : this(initialState = commandBus.state.value)

    val maxHistoryDepth: Int = historyDepth.coerceIn(1, DEFAULT_UNDO_DEPTH)

    private val lock = Any()
    private val executionMutex = Mutex()

    private val _state = MutableStateFlow(
        AgentPlannerState(
            workspaceState = initialState,
        ),
    )
    val state: StateFlow<AgentPlannerState> = _state.asStateFlow()

    /** Alias for [state]. */
    val plannerState: StateFlow<AgentPlannerState> get() = _state

    /** Alias for [state]. */
    val workflowState: StateFlow<AgentPlannerState> get() = _state

    // ── Snapshot / workspace helpers ─────────────────────────────────────────

    fun snapshotWorkspaceState(): AuraWorkspaceState = _state.value.workspaceState

    fun setWorkspaceState(workspaceState: AuraWorkspaceState) {
        updateState { it.copy(workspaceState = workspaceState) }
    }

    fun updateWorkspaceState(workspaceState: AuraWorkspaceState) = setWorkspaceState(workspaceState)

    /** Runs the deterministic local state simulator used for dry runs and inverse derivation. */
    fun simulateCommand(workspaceState: AuraWorkspaceState, command: AuraCommand): AuraWorkspaceState =
        WorkflowCommandSimulator.apply(workspaceState, command)

    // ── Planning / dry-run preview ───────────────────────────────────────────

    /**
     * Builds, validates and registers a workflow plan. Throws
     * [IllegalArgumentException] for empty chains, chains longer than 10 steps,
     * or dependencies that reference the step itself or a later step.
     */
    fun createPlan(
        goal: String,
        commands: List<AuraCommand>,
        snapshot: AuraWorkspaceState = snapshotWorkspaceState(),
        rationales: List<String> = emptyList(),
        dependencies: Map<Int, List<Int>> = emptyMap(),
        dependsOn: Map<Int, List<Int>> = emptyMap(),
        forceConfirmation: Boolean = false,
        planId: String? = null,
        createdAtMs: Long = clock(),
    ): AgentWorkflowPlan {
        val resolvedPlanId = resolvePlanId(planId)
        val built = assemblePlan(
            planId = resolvedPlanId,
            goal = goal,
            commands = commands,
            snapshot = snapshot,
            rationales = rationales,
            dependencies = dependencies + dependsOn,
            forceConfirmation = forceConfirmation,
            createdAtMs = createdAtMs,
        )
        updateState { current ->
            current.copy(
                plans = current.plans + (built.plan.planId to built.plan),
                planStatuses = current.planStatuses + (built.plan.planId to WorkflowPlanStatus.DRAFT),
                activePlanId = built.plan.planId,
                previews = current.previews + (built.plan.planId to built.preview),
                lastPreview = built.preview,
                confirmations = current.confirmations - built.plan.planId,
            )
        }
        return built.plan
    }

    /** Alias for [createPlan]. */
    fun planWorkflow(
        goal: String,
        commands: List<AuraCommand>,
        snapshot: AuraWorkspaceState = snapshotWorkspaceState(),
        rationales: List<String> = emptyList(),
        dependencies: Map<Int, List<Int>> = emptyMap(),
        dependsOn: Map<Int, List<Int>> = emptyMap(),
        forceConfirmation: Boolean = false,
        planId: String? = null,
        createdAtMs: Long = clock(),
    ): AgentWorkflowPlan = createPlan(
        goal = goal,
        commands = commands,
        snapshot = snapshot,
        rationales = rationales,
        dependencies = dependencies,
        dependsOn = dependsOn,
        forceConfirmation = forceConfirmation,
        planId = planId,
        createdAtMs = createdAtMs,
    )

    /** Alias for [createPlan]. */
    fun buildPlan(
        goal: String,
        commands: List<AuraCommand>,
        snapshot: AuraWorkspaceState = snapshotWorkspaceState(),
        rationales: List<String> = emptyList(),
        dependencies: Map<Int, List<Int>> = emptyMap(),
        dependsOn: Map<Int, List<Int>> = emptyMap(),
        forceConfirmation: Boolean = false,
        planId: String? = null,
        createdAtMs: Long = clock(),
    ): AgentWorkflowPlan = createPlan(
        goal = goal,
        commands = commands,
        snapshot = snapshot,
        rationales = rationales,
        dependencies = dependencies,
        dependsOn = dependsOn,
        forceConfirmation = forceConfirmation,
        planId = planId,
        createdAtMs = createdAtMs,
    )

    /** Alias for [createPlan]. */
    fun plan(
        goal: String,
        commands: List<AuraCommand>,
        snapshot: AuraWorkspaceState = snapshotWorkspaceState(),
        rationales: List<String> = emptyList(),
        dependencies: Map<Int, List<Int>> = emptyMap(),
        dependsOn: Map<Int, List<Int>> = emptyMap(),
        forceConfirmation: Boolean = false,
        planId: String? = null,
        createdAtMs: Long = clock(),
    ): AgentWorkflowPlan = createPlan(
        goal = goal,
        commands = commands,
        snapshot = snapshot,
        rationales = rationales,
        dependencies = dependencies,
        dependsOn = dependsOn,
        forceConfirmation = forceConfirmation,
        planId = planId,
        createdAtMs = createdAtMs,
    )

    /** Alias for [createPlan]. */
    fun generatePlan(
        goal: String,
        commands: List<AuraCommand>,
        snapshot: AuraWorkspaceState = snapshotWorkspaceState(),
        rationales: List<String> = emptyList(),
        dependencies: Map<Int, List<Int>> = emptyMap(),
        dependsOn: Map<Int, List<Int>> = emptyMap(),
        forceConfirmation: Boolean = false,
        planId: String? = null,
        createdAtMs: Long = clock(),
    ): AgentWorkflowPlan = createPlan(
        goal = goal,
        commands = commands,
        snapshot = snapshot,
        rationales = rationales,
        dependencies = dependencies,
        dependsOn = dependsOn,
        forceConfirmation = forceConfirmation,
        planId = planId,
        createdAtMs = createdAtMs,
    )

    /** Goal-first pure dry-run overload. */
    fun dryRun(
        goal: String,
        commands: List<AuraCommand>,
        snapshot: AuraWorkspaceState = snapshotWorkspaceState(),
        rationales: List<String> = emptyList(),
        dependencies: Map<Int, List<Int>> = emptyMap(),
        forceConfirmation: Boolean = false,
    ): WorkflowDryRunPreview = dryRun(
        commands,
        snapshot,
        goal,
        rationales,
        dependencies,
        forceConfirmation,
    )

    /** Pure dry run that does not register a plan or mutate planner state. */
    fun dryRun(
        commands: List<AuraCommand>,
        snapshot: AuraWorkspaceState,
        goal: String = "Dry-run preview",
        rationales: List<String> = emptyList(),
        dependencies: Map<Int, List<Int>> = emptyMap(),
        forceConfirmation: Boolean = false,
    ): WorkflowDryRunPreview = assemblePlan(
        planId = "preview-${idGenerator()}",
        goal = goal,
        commands = commands,
        snapshot = snapshot,
        rationales = rationales,
        dependencies = dependencies,
        forceConfirmation = forceConfirmation,
        createdAtMs = clock(),
    ).preview

    /** Pure dry run against the planner's current workspace snapshot. */
    fun dryRun(
        commands: List<AuraCommand>,
        goal: String = "Dry-run preview",
        rationales: List<String> = emptyList(),
        dependencies: Map<Int, List<Int>> = emptyMap(),
        forceConfirmation: Boolean = false,
    ): WorkflowDryRunPreview = dryRun(
        commands,
        snapshotWorkspaceState(),
        goal,
        rationales,
        dependencies,
        forceConfirmation,
    )

    /** Returns the stored dry-run preview for a registered plan. */
    fun previewPlan(planId: String): WorkflowDryRunPreview? = _state.value.previews[planId]

    /** Alias for [previewPlan]. */
    fun preview(planId: String): WorkflowDryRunPreview? = previewPlan(planId)

    /** Recomputes a preview for [plan] against [snapshot] without registering it. */
    fun previewPlan(
        plan: AgentWorkflowPlan,
        snapshot: AuraWorkspaceState = snapshotWorkspaceState(),
    ): WorkflowDryRunPreview = assemblePlan(
        planId = plan.planId,
        goal = plan.goal,
        commands = plan.steps.map { it.command },
        snapshot = snapshot,
        rationales = plan.steps.map { it.rationale },
        dependencies = plan.steps.associate { it.index to it.dependsOnStepIndices },
        forceConfirmation = plan.requiresConfirmation && plan.riskLevel != RiskLevel.HIGH,
        createdAtMs = plan.createdAtMs,
    ).preview

    private fun assemblePlan(
        planId: String,
        goal: String,
        commands: List<AuraCommand>,
        snapshot: AuraWorkspaceState,
        rationales: List<String>,
        dependencies: Map<Int, List<Int>>,
        forceConfirmation: Boolean,
        createdAtMs: Long,
    ): BuiltPlan {
        require(commands.size in MIN_CHAIN_LENGTH..MAX_CHAIN_LENGTH) {
            "Agentic workflow chain length must be between $MIN_CHAIN_LENGTH and $MAX_CHAIN_LENGTH steps " +
                "(got ${commands.size}); refusing to plan a runaway or empty loop"
        }
        dependencies.keys.forEach { key ->
            require(key in commands.indices) {
                "Dependency key $key is outside plan indices 0..${commands.lastIndex}"
            }
        }

        var workingState = snapshot
        val steps = ArrayList<PlannedStep>(commands.size)
        val stepPreviews = ArrayList<DryRunStepPreview>(commands.size)
        val stepRisks = ArrayList<RiskLevel>(commands.size)

        for (index in commands.indices) {
            val command = commands[index]
            val deps = (dependencies[index] ?: emptyList()).distinct().sorted()
            deps.forEach { dep ->
                require(dep in 0 until index) {
                    "Step $index cannot depend on step $dep; dependencies must reference earlier steps only"
                }
            }
            val (reversible, inverse) = inverseFor(command, workingState)
            val rationale = rationales.getOrNull(index)?.trim()?.takeIf { it.isNotEmpty() }
                ?: defaultRationale(command)
            val step = PlannedStep(
                index = index,
                command = command,
                rationale = rationale,
                reversible = reversible,
                inverseCommand = inverse,
                dependsOnStepIndices = deps,
            )
            steps += step
            val risk = classifyCommandRisk(command)
            stepRisks += risk
            stepPreviews += DryRunStepPreview(
                index = index,
                command = command,
                rationale = rationale,
                riskLevel = risk,
                reversible = reversible,
                inverseCommand = inverse,
                dependsOnStepIndices = deps,
                requiresConfirmation = risk == RiskLevel.HIGH,
            )
            workingState = WorkflowCommandSimulator.apply(workingState, command)
        }

        val planRisk = stepRisks.maxByOrNull { it.order } ?: RiskLevel.LOW
        val requiresConfirmation = forceConfirmation || planRisk == RiskLevel.HIGH
        val confirmationReason = if (requiresConfirmation) {
            confirmationReason(commands, planRisk, forceConfirmation)
        } else {
            null
        }
        val estimated = commands.sumOf { estimateStepDurationMs(it) }
        val cleanGoal = goal.trim().ifEmpty { "Untitled spatial workflow" }
        val plan = AgentWorkflowPlan(
            planId = planId,
            goal = cleanGoal,
            steps = steps.toList(),
            riskLevel = planRisk,
            estimatedDurationMs = estimated,
            requiresConfirmation = requiresConfirmation,
            createdAtMs = createdAtMs,
        )
        val warnings = buildList {
            if (requiresConfirmation) {
                add("Explicit voice or pinch confirmation required: ${confirmationReason ?: "high-risk workflow"}")
            }
            steps.filterNot { it.reversible }.forEach { step ->
                add("Step ${step.index} (${step.command.name}) is irreversible and cannot be automatically rolled back.")
            }
            if (commands.any { it is CloseAppCommand && it.closeAll }) {
                add("Closing all non-pinned windows cannot be automatically restored.")
            }
            if (commands.any { it is CaptureSpatialMomentCommand }) {
                add("Spatial capture activates the RGB camera privacy LED and cannot be undone.")
            }
            if (commands.any { it is StartVoiceCloneCommand }) {
                add("Voice cloning records a 6-second biometric voice sample.")
            }
            if (commands.any { isThemeResetCommand(it) }) {
                add("Resetting theme presets overwrites the current border glow and panel opacity.")
            }
        }
        val preview = WorkflowDryRunPreview(
            planId = plan.planId,
            goal = plan.goal,
            riskLevel = plan.riskLevel,
            requiresConfirmation = plan.requiresConfirmation,
            estimatedDurationMs = plan.estimatedDurationMs,
            steps = plan.steps,
            stepPreviews = stepPreviews.toList(),
            before = snapshot,
            projectedAfter = workingState,
            reversibleStepCount = steps.count { it.reversible },
            nonReversibleStepIndices = steps.filterNot { it.reversible }.map { it.index },
            warnings = warnings,
            confirmationReason = confirmationReason,
            createdAtMs = plan.createdAtMs,
        )
        return BuiltPlan(plan, preview)
    }

    private fun resolvePlanId(requested: String?): String {
        val clean = requested?.trim()?.takeIf { it.isNotEmpty() }
        if (clean != null) return clean
        val existing = _state.value.plans.keys
        var attempt = 0
        while (true) {
            val candidate = "plan-${idGenerator().trim().ifEmpty { UUID.randomUUID().toString().take(8) }}"
            if (attempt > 0) {
                val suffixed = "$candidate-$attempt"
                if (suffixed !in existing) return suffixed
            } else if (candidate !in existing) {
                return candidate
            }
            attempt++
        }
    }

    // ── Risk classification / duration estimation ────────────────────────────

    fun classifyRisk(command: AuraCommand): RiskLevel = classifyCommandRisk(command)

    fun classifyCommandRisk(command: AuraCommand): RiskLevel = classifyCommandRiskStatic(command)

    fun classifyRisk(commands: List<AuraCommand>): RiskLevel {
        val maxOrder = commands.maxOfOrNull { classifyCommandRisk(it).order } ?: return RiskLevel.LOW
        return RiskLevel.entries.first { it.order == maxOrder }
    }

    fun commandRequiresConfirmation(command: AuraCommand): Boolean =
        classifyCommandRisk(command) == RiskLevel.HIGH

    fun estimateStepDurationMs(command: AuraCommand): Long = when (command) {
        is OpenAppCommand -> 900L
        is CloseAppCommand -> 350L
        is FocusWindowCommand -> 250L
        is ArrangeWorkspaceCommand -> 600L
        is MoveResizeWindowCommand -> 220L
        is PinWindowCommand -> 200L
        is SwitchModeCommand -> 1_100L
        is SetElectrochromicDimmingCommand -> 400L
        is SetRefreshRateCommand -> 300L
        is SetDisplayBrightnessCommand -> 250L
        is MediaControlCommand -> 200L
        is AudioControlCommand -> 250L
        is LaunchBloodXrWorldCommand -> 1_400L
        is MutateXrSceneCommand -> 350L
        is GamingProfileCommand -> 500L
        is SetVoicePersonaCommand -> 300L
        is StartVoiceCloneCommand -> 3_000L
        is SaveWorkspaceSnapshotCommand -> 500L
        is LoadWorkspaceSnapshotCommand -> 1_200L
        is RecenterSpaceCommand -> 500L
        is ToggleHandRaysCommand -> 200L
        is CustomizeThemeCommand -> 300L
        is ListOpenWindowsCommand -> 100L
        is CaptureSpatialMomentCommand -> 800L
    }

    /** Public helper exposing the automatic inverse generator for one command. */
    fun generateInverseCommand(command: AuraCommand, snapshot: AuraWorkspaceState): AuraCommand? =
        inverseFor(command, snapshot).second

    /** Public helper exposing reversibility for one command against a snapshot. */
    fun isCommandReversible(command: AuraCommand, snapshot: AuraWorkspaceState): Boolean =
        inverseFor(command, snapshot).first

    // ── Confirmation gate ────────────────────────────────────────────────────

    /** Moves a DRAFT confirmation-gated plan to AWAITING_CONFIRMATION without approving it. */
    fun submitForConfirmation(planId: String): Boolean = synchronized(lock) {
        val current = _state.value
        val plan = current.plans[planId] ?: return false
        if (!plan.requiresConfirmation) return false
        val status = current.planStatuses[planId] ?: WorkflowPlanStatus.DRAFT
        if (status != WorkflowPlanStatus.DRAFT && status != WorkflowPlanStatus.AWAITING_CONFIRMATION) return false
        _state.value = current.withStatus(planId, WorkflowPlanStatus.AWAITING_CONFIRMATION)
        true
    }

    /**
     * Explicitly approves a plan via voice or pinch. High-risk plans remain
     * blocked in [executePlan] until this returns true.
     */
    fun confirmPlan(
        planId: String,
        method: ConfirmationMethod = ConfirmationMethod.VOICE,
    ): Boolean = synchronized(lock) {
        val current = _state.value
        current.plans[planId] ?: return false
        val status = current.planStatuses[planId] ?: WorkflowPlanStatus.DRAFT
        if (status != WorkflowPlanStatus.DRAFT && status != WorkflowPlanStatus.AWAITING_CONFIRMATION) {
            return false
        }
        val nextStatus = if (status == WorkflowPlanStatus.DRAFT) {
            WorkflowPlanStatus.AWAITING_CONFIRMATION
        } else {
            status
        }
        val record = ConfirmationRecord(
            planId = planId,
            method = method,
            confirmed = true,
            timestampMs = clock(),
        )
        _state.value = current.copy(
            planStatuses = current.planStatuses + (planId to nextStatus),
            confirmations = current.confirmations + (planId to record),
            activePlanId = planId,
        )
        true
    }

    /** Alias for [confirmPlan]. */
    fun approvePlan(
        planId: String,
        method: ConfirmationMethod = ConfirmationMethod.VOICE,
    ): Boolean = confirmPlan(planId, method)

    /** String-based confirmation overload accepting `"voice"` or `"pinch"`. */
    fun confirmPlan(planId: String, method: String): Boolean =
        confirmPlan(planId, ConfirmationMethod.entries.firstOrNull { it.wire.equals(method.trim(), ignoreCase = true) }
            ?: if (method.trim().equals("pinch", ignoreCase = true)) ConfirmationMethod.PINCH else ConfirmationMethod.VOICE)

    /** Explicitly rejects a pending plan; equivalent to [cancelPlan]. */
    fun rejectPlan(
        planId: String,
        method: ConfirmationMethod = ConfirmationMethod.VOICE,
    ): Boolean = synchronized(lock) {
        val current = _state.value
        current.plans[planId] ?: return false
        val status = current.planStatuses[planId] ?: WorkflowPlanStatus.DRAFT
        if (status != WorkflowPlanStatus.DRAFT && status != WorkflowPlanStatus.AWAITING_CONFIRMATION) {
            return false
        }
        val record = ConfirmationRecord(
            planId = planId,
            method = method,
            confirmed = false,
            timestampMs = clock(),
        )
        _state.value = current.copy(
            planStatuses = current.planStatuses + (planId to WorkflowPlanStatus.CANCELLED),
            confirmations = current.confirmations + (planId to record),
            activePlanId = planId,
        )
        true
    }

    /** Cancels a draft or awaiting-confirmation workflow. */
    fun cancelPlan(planId: String): Boolean = synchronized(lock) {
        val current = _state.value
        current.plans[planId] ?: return false
        val status = current.planStatuses[planId] ?: WorkflowPlanStatus.DRAFT
        if (status != WorkflowPlanStatus.DRAFT && status != WorkflowPlanStatus.AWAITING_CONFIRMATION) {
            return false
        }
        _state.value = current.copy(
            planStatuses = current.planStatuses + (planId to WorkflowPlanStatus.CANCELLED),
            confirmations = current.confirmations - planId,
            activePlanId = planId,
        )
        true
    }

    fun requiresConfirmation(planId: String): Boolean =
        _state.value.plans[planId]?.requiresConfirmation == true

    fun isAwaitingConfirmation(planId: String): Boolean =
        _state.value.planStatuses[planId] == WorkflowPlanStatus.AWAITING_CONFIRMATION

    // ── Execution engine ─────────────────────────────────────────────────────

    /**
     * Executes a registered plan step by step.
     *
     *  - Confirmation-gated plans transition `DRAFT -> AWAITING_CONFIRMATION`
     *    and return without dispatching anything until [confirmPlan] succeeds.
     *  - On a mid-chain failure with [rollbackOnFailure] = true, compensating
     *    inverse commands run in reverse order and the plan ends in
     *    [WorkflowPlanStatus.PARTIAL_ROLLED_BACK].
     *  - A fully completed reversible plan is pushed onto the bounded global
     *    undo stack (depth 20).
     */
    suspend fun executePlan(
        planId: String,
        rollbackOnFailure: Boolean = true,
        commandExecutor: suspend (AuraCommand) -> AuraCommandResult,
    ): WorkflowExecutionResult = executePlanInternal(planId, commandExecutor, rollbackOnFailure)

    /** Positional `(planId, executor)` overload matching the planner contract. */
    suspend fun executePlan(
        planId: String,
        executor: suspend (AuraCommand) -> AuraCommandResult,
        rollbackOnFailure: Boolean = true,
    ): WorkflowExecutionResult = executePlanInternal(planId, executor, rollbackOnFailure)

    private suspend fun executePlanInternal(
        planId: String,
        executor: suspend (AuraCommand) -> AuraCommandResult,
        rollbackOnFailure: Boolean,
    ): WorkflowExecutionResult = executionMutex.withLock {
        val snapshot = _state.value
        val plan = snapshot.plans[planId] ?: return WorkflowExecutionResult(
            planId = planId,
            status = WorkflowPlanStatus.FAILED,
            success = false,
            message = "Unknown workflow plan '$planId'",
        )
        val initialStatus = snapshot.planStatuses[planId] ?: WorkflowPlanStatus.DRAFT
        if (initialStatus != WorkflowPlanStatus.DRAFT && initialStatus != WorkflowPlanStatus.AWAITING_CONFIRMATION) {
            return WorkflowExecutionResult(
                planId = planId,
                status = initialStatus,
                success = false,
                message = "Plan '$planId' is $initialStatus and cannot be executed again",
            )
        }
        val confirmed = snapshot.confirmations[planId]?.confirmed == true
        if (plan.requiresConfirmation && !confirmed) {
            updateState { it.withStatus(planId, WorkflowPlanStatus.AWAITING_CONFIRMATION).copy(activePlanId = planId) }
            return WorkflowExecutionResult(
                planId = planId,
                status = WorkflowPlanStatus.AWAITING_CONFIRMATION,
                success = false,
                awaitingConfirmation = true,
                message = "Plan '$planId' requires explicit voice or pinch confirmation before execution",
            )
        }

        updateState {
            it.withStatus(planId, WorkflowPlanStatus.EXECUTING)
                .copy(activePlanId = planId)
        }

        var workingState = _state.value.workspaceState
        val forwardResults = ArrayList<CommandExecutionRecord>(plan.steps.size)
        val executedIndices = ArrayList<Int>(plan.steps.size)
        var failedIndex: Int? = null
        var failureSummary: String? = null

        for (step in plan.steps) {
            val cancelled = _state.value.planStatuses[planId] == WorkflowPlanStatus.CANCELLED
            if (cancelled) {
                failedIndex = step.index
                failureSummary = "Workflow cancelled before step ${step.index}"
                break
            }
            val result = safeDispatch(executor, step.command)
            if (result.success) {
                executedIndices += step.index
                workingState = WorkflowCommandSimulator.apply(workingState, step.command)
            } else {
                failedIndex = step.index
                failureSummary = result.summary.ifBlank { "Step ${step.index} failed" }
            }
            forwardResults += CommandExecutionRecord(
                index = step.index,
                command = step.command,
                success = result.success,
                summary = result.summary,
                stateJson = result.stateJson,
            )
            if (!result.success) break
        }

        if (failedIndex == null) {
            val entry = WorkflowUndoEntry(
                entryId = "undo-${idGenerator()}",
                planId = planId,
                goal = plan.goal,
                forwardCommands = plan.steps.map { it.command },
                inverseCommands = plan.compensatingCommands,
                createdAtMs = clock(),
            )
            val undoAdded = entry.inverseCommands.isNotEmpty()
            updateState { current ->
                val nextUndo = if (undoAdded) {
                    (current.undoStack + entry).takeLast(maxHistoryDepth)
                } else {
                    current.undoStack
                }
                current.withStatus(planId, WorkflowPlanStatus.COMPLETED)
                    .copy(
                        activePlanId = planId,
                        undoStack = nextUndo,
                        redoStack = if (undoAdded) emptyList() else current.redoStack,
                        workspaceState = workingState,
                    )
            }
            val result = WorkflowExecutionResult(
                planId = planId,
                status = WorkflowPlanStatus.COMPLETED,
                success = true,
                executedStepIndices = executedIndices.toList(),
                stepResults = forwardResults.toList(),
                message = "Completed ${plan.steps.size} step(s) for '${plan.goal}'",
                undoEntryAdded = undoAdded,
            )
            updateState { it.copy(lastExecution = result) }
            return result
        }

        // Mid-chain failure: execute compensating inverse commands in reverse order.
        val rollbackResults = ArrayList<CommandExecutionRecord>()
        val rolledBackIndices = ArrayList<Int>()
        if (rollbackOnFailure) {
            for (index in executedIndices.reversed()) {
                val step = plan.steps.firstOrNull { it.index == index } ?: continue
                val inverse = step.inverseCommand ?: continue
                val rollback = safeDispatch(executor, inverse)
                rollbackResults += CommandExecutionRecord(
                    index = step.index,
                    command = inverse,
                    success = rollback.success,
                    summary = rollback.summary,
                    stateJson = rollback.stateJson,
                )
                if (rollback.success) {
                    rolledBackIndices += step.index
                    workingState = WorkflowCommandSimulator.apply(workingState, inverse)
                }
            }
        }
        val finalStatus = if (rollbackOnFailure && rollbackResults.isNotEmpty()) {
            WorkflowPlanStatus.PARTIAL_ROLLED_BACK
        } else {
            WorkflowPlanStatus.FAILED
        }
        val result = WorkflowExecutionResult(
            planId = planId,
            status = finalStatus,
            success = false,
            executedStepIndices = executedIndices.toList(),
            failedStepIndex = failedIndex,
            stepResults = forwardResults.toList(),
            rolledBackStepIndices = rolledBackIndices.toList(),
            rollbackResults = rollbackResults.toList(),
            message = if (finalStatus == WorkflowPlanStatus.PARTIAL_ROLLED_BACK) {
                "Step $failedIndex failed (${failureSummary ?: "error"}); rolled back ${rolledBackIndices.size} prior step(s)"
            } else {
                "Step $failedIndex failed: ${failureSummary ?: "error"}"
            },
        )
        updateState { current ->
            current.withStatus(planId, finalStatus)
                .copy(activePlanId = planId, lastExecution = result, workspaceState = workingState)
        }
        return result
    }

    /** Convenience execution directly through an [AuraCommandBus]. */
    suspend fun executePlan(
        planId: String,
        bus: AuraCommandBus,
        rollbackOnFailure: Boolean = true,
    ): WorkflowExecutionResult = executePlanInternal(
        planId = planId,
        executor = { command -> bus.dispatch(command) },
        rollbackOnFailure = rollbackOnFailure,
    )

    /** Confirms (when required) and executes a plan in one call. */
    suspend fun confirmAndExecute(
        planId: String,
        method: ConfirmationMethod = ConfirmationMethod.VOICE,
        rollbackOnFailure: Boolean = true,
        commandExecutor: suspend (AuraCommand) -> AuraCommandResult,
    ): WorkflowExecutionResult = confirmAndExecuteInternal(planId, commandExecutor, method, rollbackOnFailure)

    /** Positional `(planId, executor)` overload of [confirmAndExecute]. */
    suspend fun confirmAndExecute(
        planId: String,
        executor: suspend (AuraCommand) -> AuraCommandResult,
        method: ConfirmationMethod = ConfirmationMethod.VOICE,
        rollbackOnFailure: Boolean = true,
    ): WorkflowExecutionResult = confirmAndExecuteInternal(planId, executor, method, rollbackOnFailure)

    private suspend fun confirmAndExecuteInternal(
        planId: String,
        executor: suspend (AuraCommand) -> AuraCommandResult,
        method: ConfirmationMethod,
        rollbackOnFailure: Boolean,
    ): WorkflowExecutionResult {
        val plan = _state.value.plans[planId] ?: return WorkflowExecutionResult(
            planId = planId,
            status = WorkflowPlanStatus.FAILED,
            success = false,
            message = "Unknown workflow plan '$planId'",
        )
        if (plan.requiresConfirmation) {
            if (!confirmPlan(planId, method)) {
                return WorkflowExecutionResult(
                    planId = planId,
                    status = _state.value.planStatuses[planId] ?: WorkflowPlanStatus.FAILED,
                    success = false,
                    message = "Unable to confirm plan '$planId'",
                )
            }
        }
        return executePlanInternal(planId, executor, rollbackOnFailure)
    }

    // ── Global undo / redo stack ─────────────────────────────────────────────

    /**
     * Reverts the most recent completed workflow by executing its inverse
     * commands in reverse order. Saying `"Undo that"` routes here through
     * [handleVoiceCommand].
     */
    suspend fun undo(
        executor: suspend (AuraCommand) -> AuraCommandResult,
    ): WorkflowHistoryResult = executionMutex.withLock {
        val current = _state.value
        val entry = current.undoStack.lastOrNull() ?: return WorkflowHistoryResult(
            action = HistoryAction.UNDO,
            success = false,
            message = "Nothing to undo",
            undoDepth = current.undoStack.size,
            redoDepth = current.redoStack.size,
        )
        if (entry.inverseCommands.isEmpty()) {
            return WorkflowHistoryResult(
                action = HistoryAction.UNDO,
                success = false,
                planId = entry.planId,
                entryId = entry.entryId,
                message = "Workflow '${entry.planId}' has no reversible steps",
                undoDepth = current.undoStack.size,
                redoDepth = current.redoStack.size,
            )
        }
        var workspace = current.workspaceState
        val records = ArrayList<CommandExecutionRecord>()
        val executed = ArrayList<AuraCommand>()
        for ((position, command) in entry.inverseCommands.withIndex()) {
            val result = safeDispatch(executor, command)
            records += CommandExecutionRecord(
                index = position,
                command = command,
                success = result.success,
                summary = result.summary,
                stateJson = result.stateJson,
            )
            if (!result.success) {
                val failure = WorkflowHistoryResult(
                    action = HistoryAction.UNDO,
                    success = false,
                    planId = entry.planId,
                    entryId = entry.entryId,
                    executedCommands = executed.toList(),
                    stepResults = records.toList(),
                    failedCommandIndex = position,
                    message = "Undo failed at inverse command $position (${command.name}): ${result.summary}",
                    undoDepth = _state.value.undoStack.size,
                    redoDepth = _state.value.redoStack.size,
                )
                updateState { it.copy(lastHistoryResult = failure) }
                return failure
            }
            executed += command
            workspace = WorkflowCommandSimulator.apply(workspace, command)
        }
        val updated = _state.value
        val history = WorkflowHistoryResult(
            action = HistoryAction.UNDO,
            success = true,
            planId = entry.planId,
            entryId = entry.entryId,
            executedCommands = executed.toList(),
            stepResults = records.toList(),
            message = "Undid workflow '${entry.planId}' with ${executed.size} compensating command(s)",
            undoDepth = (updated.undoStack.size - 1).coerceAtLeast(0),
            redoDepth = (updated.redoStack.size + 1).coerceAtMost(maxHistoryDepth),
        )
        updateState {
            it.copy(
                undoStack = it.undoStack.dropLast(1),
                redoStack = (it.redoStack + entry).takeLast(maxHistoryDepth),
                lastHistoryResult = history.copy(
                    undoDepth = it.undoStack.dropLast(1).size,
                    redoDepth = (it.redoStack + entry).takeLast(maxHistoryDepth).size,
                ),
                workspaceState = workspace,
            )
        }
        return history.copy(
            undoDepth = _state.value.undoStack.size,
            redoDepth = _state.value.redoStack.size,
        )
    }

    /** Bus-backed overload of [undo]. */
    suspend fun undo(bus: AuraCommandBus): WorkflowHistoryResult =
        undo { command -> bus.dispatch(command) }

    /** Alias for [undo]. */
    suspend fun undoLastWorkflow(executor: suspend (AuraCommand) -> AuraCommandResult): WorkflowHistoryResult =
        undo(executor)

    /** Alias for [undo]. */
    suspend fun undoLastWorkflow(bus: AuraCommandBus): WorkflowHistoryResult = undo(bus)

    /** Alias for [undo]. */
    suspend fun undoLast(executor: suspend (AuraCommand) -> AuraCommandResult): WorkflowHistoryResult =
        undo(executor)

    /** Alias for [undo]. */
    suspend fun undoLast(bus: AuraCommandBus): WorkflowHistoryResult = undo(bus)

    /**
     * Re-applies the most recently undone workflow in forward order.
     */
    suspend fun redo(
        executor: suspend (AuraCommand) -> AuraCommandResult,
    ): WorkflowHistoryResult = executionMutex.withLock {
        val current = _state.value
        val entry = current.redoStack.lastOrNull() ?: return WorkflowHistoryResult(
            action = HistoryAction.REDO,
            success = false,
            message = "Nothing to redo",
            undoDepth = current.undoStack.size,
            redoDepth = current.redoStack.size,
        )
        var workspace = current.workspaceState
        val records = ArrayList<CommandExecutionRecord>()
        val executed = ArrayList<AuraCommand>()
        for ((position, command) in entry.forwardCommands.withIndex()) {
            val result = safeDispatch(executor, command)
            records += CommandExecutionRecord(
                index = position,
                command = command,
                success = result.success,
                summary = result.summary,
                stateJson = result.stateJson,
            )
            if (!result.success) {
                val failure = WorkflowHistoryResult(
                    action = HistoryAction.REDO,
                    success = false,
                    planId = entry.planId,
                    entryId = entry.entryId,
                    executedCommands = executed.toList(),
                    stepResults = records.toList(),
                    failedCommandIndex = position,
                    message = "Redo failed at command $position (${command.name}): ${result.summary}",
                    undoDepth = _state.value.undoStack.size,
                    redoDepth = _state.value.redoStack.size,
                )
                updateState { it.copy(lastHistoryResult = failure) }
                return failure
            }
            executed += command
            workspace = WorkflowCommandSimulator.apply(workspace, command)
        }
        val updated = _state.value
        val history = WorkflowHistoryResult(
            action = HistoryAction.REDO,
            success = true,
            planId = entry.planId,
            entryId = entry.entryId,
            executedCommands = executed.toList(),
            stepResults = records.toList(),
            message = "Redid workflow '${entry.planId}' with ${executed.size} command(s)",
            undoDepth = (updated.undoStack.size + 1).coerceAtMost(maxHistoryDepth),
            redoDepth = (updated.redoStack.size - 1).coerceAtLeast(0),
        )
        updateState {
            it.copy(
                undoStack = (it.undoStack + entry).takeLast(maxHistoryDepth),
                redoStack = it.redoStack.dropLast(1),
                lastHistoryResult = history.copy(
                    undoDepth = (it.undoStack + entry).takeLast(maxHistoryDepth).size,
                    redoDepth = it.redoStack.dropLast(1).size,
                ),
                workspaceState = workspace,
            )
        }
        return history.copy(
            undoDepth = _state.value.undoStack.size,
            redoDepth = _state.value.redoStack.size,
        )
    }

    /** Bus-backed overload of [redo]. */
    suspend fun redo(bus: AuraCommandBus): WorkflowHistoryResult =
        redo { command -> bus.dispatch(command) }

    /**
     * Routes voice phrases such as `"Undo that"` and `"Redo that"` to the
     * global workflow history stack. Returns null when the phrase is unrelated.
     */
    suspend fun handleVoiceCommand(
        phrase: String,
        executor: suspend (AuraCommand) -> AuraCommandResult,
    ): WorkflowHistoryResult? {
        val normalized = phrase.trim().lowercase()
            .replace(Regex("[!?.,;:]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return when {
            normalized == "undo" || normalized.startsWith("undo ") || normalized.contains("undo that") ->
                undo(executor)
            normalized == "redo" || normalized.startsWith("redo ") || normalized.contains("redo that") ->
                redo(executor)
            else -> null
        }
    }

    /** Bus-backed overload of [handleVoiceCommand]. */
    suspend fun handleVoiceCommand(
        phrase: String,
        bus: AuraCommandBus,
    ): WorkflowHistoryResult? = handleVoiceCommand(phrase) { command -> bus.dispatch(command) }

    /** Alias for [handleVoiceCommand]. */
    suspend fun handleUtterance(
        phrase: String,
        executor: suspend (AuraCommand) -> AuraCommandResult,
    ): WorkflowHistoryResult? = handleVoiceCommand(phrase, executor)

    /** Clears the global undo/redo stacks without touching registered plans. */
    fun clearHistory() {
        updateState { it.copy(undoStack = emptyList(), redoStack = emptyList(), lastHistoryResult = null) }
    }

    // ── Internals ────────────────────────────────────────────────────────────

    private fun updateState(transform: (AgentPlannerState) -> AgentPlannerState) {
        synchronized(lock) {
            _state.value = transform(_state.value)
        }
    }

    private fun AgentPlannerState.withStatus(planId: String, status: WorkflowPlanStatus): AgentPlannerState =
        copy(planStatuses = planStatuses + (planId to status))

    private suspend fun safeDispatch(
        executor: suspend (AuraCommand) -> AuraCommandResult,
        command: AuraCommand,
    ): AuraCommandResult = try {
        executor(command)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        AuraCommandResult(
            success = false,
            summary = "Executor threw ${error::class.simpleName}: ${error.message ?: "unknown error"}",
        )
    }

    private fun inverseFor(
        command: AuraCommand,
        before: AuraWorkspaceState,
    ): Pair<Boolean, AuraCommand?> = when (command) {
        is OpenAppCommand -> inverseOpenApp(command, before)
        is CloseAppCommand -> inverseCloseApp(command, before)
        is FocusWindowCommand -> inverseFocusWindow(command, before)
        is ArrangeWorkspaceCommand -> true to ArrangeWorkspaceCommand(
            layout = before.layout,
            radiusMeters = before.layoutRadiusMeters,
            curvatureDeg = before.layoutCurvatureDeg,
        )
        is MoveResizeWindowCommand -> {
            val window = before.windows.firstOrNull { it.id.equals(command.windowId.trim(), ignoreCase = true) }
            if (window == null) {
                false to null
            } else {
                true to MoveResizeWindowCommand(
                    windowId = window.id,
                    x = window.pose.x,
                    y = window.pose.y,
                    z = window.pose.z,
                    scale = window.pose.scale,
                    curveDeg = window.pose.curveDeg,
                )
            }
        }
        is PinWindowCommand -> {
            val window = before.windows.firstOrNull { it.id.equals(command.windowId.trim(), ignoreCase = true) }
            if (window == null) {
                false to null
            } else {
                true to PinWindowCommand(windowId = window.id, anchorMode = window.anchorMode)
            }
        }
        is SwitchModeCommand -> true to SwitchModeCommand(mode = before.mode)
        is SetElectrochromicDimmingCommand -> true to SetElectrochromicDimmingCommand(
            level = before.hardware.dimmingLevel,
            auto = if (before.hardware.autoDimming) true else null,
        )
        is SetRefreshRateCommand -> true to SetRefreshRateCommand(hz = before.hardware.refreshRateHz)
        is SetDisplayBrightnessCommand -> true to SetDisplayBrightnessCommand(percent = before.hardware.brightnessPercent)
        is MediaControlCommand -> true to MediaControlCommand(
            action = when (command.action) {
                MediaAction.PLAY, MediaAction.PAUSE ->
                    if (before.media.isPlaying) MediaAction.PLAY else MediaAction.PAUSE
                MediaAction.TOGGLE -> MediaAction.TOGGLE
                MediaAction.NEXT -> MediaAction.PREVIOUS
                MediaAction.PREVIOUS -> MediaAction.NEXT
                MediaAction.SEEK_FORWARD -> MediaAction.SEEK_BACK
                MediaAction.SEEK_BACK -> MediaAction.SEEK_FORWARD
                MediaAction.TOGGLE_SUBTITLES -> MediaAction.TOGGLE_SUBTITLES
                MediaAction.TOGGLE_AMBIENT_GLOW -> MediaAction.TOGGLE_AMBIENT_GLOW
            },
            seconds = command.seconds,
        )
        is AudioControlCommand -> {
            val inverse = AudioControlCommand(
                volumePercent = if (command.volumePercent != null) before.audio.volumePercent else null,
                mute = if (command.mute != null) before.audio.muted else null,
                eqPreset = if (command.eqPreset != null) before.audio.eqPreset else null,
                spatialAnchorAudio = if (command.spatialAnchorAudio != null) before.audio.spatialAnchorAudio else null,
            )
            val touched = inverse.volumePercent != null || inverse.mute != null ||
                inverse.eqPreset != null || inverse.spatialAnchorAudio != null
            touched to inverse.takeIf { touched }
        }
        is LaunchBloodXrWorldCommand -> inverseLaunchWorld(command, before)
        is MutateXrSceneCommand -> {
            val inverse = MutateXrSceneCommand(
                accentColorHex = if (command.accentColorHex != null) before.xrScene.accentColorHex else null,
                gridIntensity = if (command.gridIntensity != null) before.xrScene.gridIntensity else null,
                ambientParticles = if (command.ambientParticles != null) before.xrScene.ambientParticles else null,
                backdrop = if (command.backdrop != null) before.xrScene.backdrop else null,
            )
            val touched = inverse.accentColorHex != null || inverse.gridIntensity != null ||
                inverse.ambientParticles != null || inverse.backdrop != null
            touched to inverse.takeIf { touched }
        }
        is GamingProfileCommand -> {
            val inverse = GamingProfileCommand(
                dpInEnabled = if (command.dpInEnabled != null) before.gaming.dpInEnabled else null,
                lowLatencyMode = if (command.lowLatencyMode != null) before.gaming.lowLatencyMode else null,
                fpsOverlay = if (command.fpsOverlay != null) before.gaming.fpsOverlay else null,
                crosshairHud = if (command.crosshairHud != null) before.gaming.crosshairHud else null,
            )
            val touched = inverse.dpInEnabled != null || inverse.lowLatencyMode != null ||
                inverse.fpsOverlay != null || inverse.crosshairHud != null
            touched to inverse.takeIf { touched }
        }
        is SetVoicePersonaCommand -> {
            val inverse = SetVoicePersonaCommand(
                voiceId = if (command.voiceId != null) before.voice.voiceId else null,
                language = if (command.language != null) before.voice.language else null,
                speechRate = if (command.speechRate != null) before.voice.speechRate else null,
                spatialCaptions = if (command.spatialCaptions != null) before.voice.spatialCaptions else null,
            )
            val touched = inverse.voiceId != null || inverse.language != null ||
                inverse.speechRate != null || inverse.spatialCaptions != null
            touched to inverse.takeIf { touched }
        }
        is StartVoiceCloneCommand -> false to null
        is SaveWorkspaceSnapshotCommand -> false to null
        is LoadWorkspaceSnapshotCommand -> {
            val previous = before.lastLoadedSnapshot?.takeIf { it.isNotBlank() }
            if (previous == null) {
                false to null
            } else {
                true to LoadWorkspaceSnapshotCommand(snapshotName = previous)
            }
        }
        is RecenterSpaceCommand -> false to null
        is ToggleHandRaysCommand -> {
            val inverse = ToggleHandRaysCommand(
                raysVisible = if (command.raysVisible != null) before.input.raysVisible else null,
                palmMenuHand = if (command.palmMenuHand != null) before.input.palmMenuHand else null,
                puckTouchpadMode = if (command.puckTouchpadMode != null) before.input.puckTouchpadMode else null,
            )
            val touched = inverse.raysVisible != null || inverse.palmMenuHand != null ||
                inverse.puckTouchpadMode != null
            touched to inverse.takeIf { touched }
        }
        is CustomizeThemeCommand -> {
            val touched = command.preset != null || command.borderGlow != null || command.panelOpacity != null
            if (!touched) {
                false to null
            } else {
                true to CustomizeThemeCommand(
                    preset = if (command.preset != null) before.theme.id else null,
                    borderGlow = if (command.borderGlow != null) before.theme.borderGlow else null,
                    panelOpacity = if (command.panelOpacity != null) before.theme.panelOpacity else null,
                )
            }
        }
        is ListOpenWindowsCommand -> true to null
        is CaptureSpatialMomentCommand -> false to null
    }

    private fun inverseOpenApp(
        command: OpenAppCommand,
        before: AuraWorkspaceState,
    ): Pair<Boolean, AuraCommand?> {
        val target = command.target.trim()
        if (target.isEmpty()) return false to null
        val kind = resolveOpenKind(command)
        if (kind == WindowKind.BLOOD_XR_WORLD) {
            val worldId = normalizeWorldId(target)
            val existing = before.windows.firstOrNull {
                it.kind == WindowKind.BLOOD_XR_WORLD &&
                    (it.worldId.equals(worldId, ignoreCase = true) || it.target.equals(worldId, ignoreCase = true))
            }
            if (existing != null) {
                val previousFocus = before.focusedWindowId ?: before.focusedWindow?.id
                return if (previousFocus != null && previousFocus != existing.id) {
                    true to FocusWindowCommand(windowId = previousFocus)
                } else {
                    false to null
                }
            }
            return true to CloseAppCommand(titleMatch = target)
        }
        if (kind == WindowKind.DP_IN_STREAM) {
            val existing = before.windows.firstOrNull { it.kind == WindowKind.DP_IN_STREAM }
            if (existing != null) {
                val previousFocus = before.focusedWindowId ?: before.focusedWindow?.id
                return if (previousFocus != null && previousFocus != existing.id) {
                    true to FocusWindowCommand(windowId = previousFocus)
                } else {
                    false to null
                }
            }
            return true to CloseAppCommand(titleMatch = "dp_in")
        }
        return true to CloseAppCommand(titleMatch = target)
    }

    private fun inverseCloseApp(
        command: CloseAppCommand,
        before: AuraWorkspaceState,
    ): Pair<Boolean, AuraCommand?> {
        val matched = windowsTargetedByClose(command, before)
        if (matched.size != 1) return false to null
        val window = matched.single()
        return true to OpenAppCommand(
            target = window.target,
            kind = window.kind,
            slot = WindowSlot.fromWire(window.slotLabel) ?: WindowSlot.AUTO,
            widthMeters = window.pose.widthMeters,
            aspectRatio = window.pose.aspectRatio,
            curveDeg = window.pose.curveDeg,
        )
    }

    private fun inverseFocusWindow(
        command: FocusWindowCommand,
        before: AuraWorkspaceState,
    ): Pair<Boolean, AuraCommand?> {
        val target = resolveFocusWindow(command, before) ?: return false to null
        val previousFocus = before.focusedWindowId ?: before.focusedWindow?.id
        return if (previousFocus != null && previousFocus != target.id) {
            true to FocusWindowCommand(windowId = previousFocus)
        } else {
            false to null
        }
    }

    private fun inverseLaunchWorld(
        command: LaunchBloodXrWorldCommand,
        before: AuraWorkspaceState,
    ): Pair<Boolean, AuraCommand?> {
        val worldId = normalizeWorldId(command.worldId)
        if (worldId.isEmpty()) return false to null
        val existing = before.windows.firstOrNull {
            it.kind == WindowKind.BLOOD_XR_WORLD &&
                (it.worldId.equals(worldId, ignoreCase = true) || it.target.equals(worldId, ignoreCase = true))
        }
        if (existing != null) {
            val previousFocus = before.focusedWindowId ?: before.focusedWindow?.id
            return if (previousFocus != null && previousFocus != existing.id) {
                true to FocusWindowCommand(windowId = previousFocus)
            } else {
                false to null
            }
        }
        return true to CloseAppCommand(titleMatch = worldId)
    }

    private fun defaultRationale(command: AuraCommand): String = when (command) {
        is OpenAppCommand -> "Open '${command.target.trim()}' in a spatial panel"
        is CloseAppCommand -> when {
            command.closeAll -> "Close all non-pinned spatial windows"
            !command.windowId.isNullOrBlank() -> "Close window ${command.windowId}"
            !command.titleMatch.isNullOrBlank() -> "Close windows matching '${command.titleMatch}'"
            else -> "Close requested window"
        }
        is FocusWindowCommand -> "Focus '${command.windowId ?: command.titleMatch ?: "target"}' at the center of view"
        is ArrangeWorkspaceCommand -> "Arrange workspace using ${command.layout.label}"
        is MoveResizeWindowCommand -> "Move or resize window ${command.windowId}"
        is PinWindowCommand -> "Pin window ${command.windowId} to ${command.anchorMode.label}"
        is SwitchModeCommand -> "Switch Aura into ${command.mode.label}"
        is SetElectrochromicDimmingCommand -> "Adjust electrochromic dimming"
        is SetRefreshRateCommand -> "Set display refresh rate to ${command.hz}Hz"
        is SetDisplayBrightnessCommand -> "Set display brightness to ${command.percent}%"
        is MediaControlCommand -> "Media ${command.action.wire.replace('_', ' ')}"
        is AudioControlCommand -> "Adjust spatial audio settings"
        is LaunchBloodXrWorldCommand -> "Launch Blood XR world '${command.worldId}'"
        is MutateXrSceneCommand -> "Update the Blood XR scene appearance"
        is GamingProfileCommand -> "Apply gaming profile settings"
        is SetVoicePersonaCommand -> "Update voice persona settings"
        is StartVoiceCloneCommand -> "Record a voice clone sample for '${command.voiceName}'"
        is SaveWorkspaceSnapshotCommand -> "Save workspace snapshot '${command.snapshotName}'"
        is LoadWorkspaceSnapshotCommand -> "Load workspace snapshot '${command.snapshotName}'"
        is RecenterSpaceCommand -> "Recenter floating panels to current head orientation"
        is ToggleHandRaysCommand -> "Update hand ray and puck input preferences"
        is CustomizeThemeCommand -> "Customize spatial UI theme"
        is ListOpenWindowsCommand -> "List open spatial windows"
        is CaptureSpatialMomentCommand -> "Capture a spatial ${command.kind.wire.replace('_', ' ')}"
    }

    private fun confirmationReason(
        commands: List<AuraCommand>,
        risk: RiskLevel,
        forceConfirmation: Boolean,
    ): String? = buildList {
        if (commands.any { it is CloseAppCommand && it.closeAll }) add("closing all non-pinned windows")
        if (commands.any { it is CaptureSpatialMomentCommand }) add("capturing a spatial camera moment")
        if (commands.any { isThemeResetCommand(it) }) add("resetting theme presets")
        if (commands.any { it is LoadWorkspaceSnapshotCommand }) add("loading a workspace snapshot")
        if (commands.any { it is StartVoiceCloneCommand }) add("recording a biometric voice clone sample")
        if (isEmpty() && forceConfirmation) add("confirmation explicitly requested for this workflow")
        if (isEmpty() && risk == RiskLevel.HIGH) add("high-risk spatial workflow")
    }.takeIf { it.isNotEmpty() }?.joinToString("; ")

    private data class BuiltPlan(
        val plan: AgentWorkflowPlan,
        val preview: WorkflowDryRunPreview,
    )

    companion object {
        const val MIN_CHAIN_LENGTH: Int = 1
        const val MAX_CHAIN_LENGTH: Int = 10
        const val MIN_STEPS: Int = MIN_CHAIN_LENGTH
        const val MAX_STEPS: Int = MAX_CHAIN_LENGTH
        const val DEFAULT_UNDO_DEPTH: Int = 20
        const val MAX_UNDO_DEPTH: Int = DEFAULT_UNDO_DEPTH
        const val UNDO_STACK_DEPTH: Int = DEFAULT_UNDO_DEPTH

        internal fun classifyCommandRiskStatic(command: AuraCommand): RiskLevel = when (command) {
            is CloseAppCommand -> if (command.closeAll) RiskLevel.HIGH else RiskLevel.MEDIUM
            is CaptureSpatialMomentCommand -> RiskLevel.HIGH
            is CustomizeThemeCommand -> if (isThemeResetCommand(command)) RiskLevel.HIGH else RiskLevel.MEDIUM
            is LoadWorkspaceSnapshotCommand -> RiskLevel.HIGH
            is StartVoiceCloneCommand -> RiskLevel.HIGH
            is SwitchModeCommand,
            is SetElectrochromicDimmingCommand,
            is SetRefreshRateCommand,
            is SetDisplayBrightnessCommand,
            is ArrangeWorkspaceCommand,
            is MoveResizeWindowCommand,
            is PinWindowCommand,
            is LaunchBloodXrWorldCommand,
            is MutateXrSceneCommand,
            is GamingProfileCommand,
            is SetVoicePersonaCommand,
            is SaveWorkspaceSnapshotCommand,
            -> RiskLevel.MEDIUM
            is OpenAppCommand,
            is FocusWindowCommand,
            is MediaControlCommand,
            is AudioControlCommand,
            is RecenterSpaceCommand,
            is ToggleHandRaysCommand,
            is ListOpenWindowsCommand,
            -> RiskLevel.LOW
        }

        internal fun isThemeResetCommand(command: AuraCommand): Boolean =
            command is CustomizeThemeCommand && (
                (command.preset == null && command.borderGlow == null && command.panelOpacity == null) ||
                    (command.preset == ThemePresetId.BLOOD_CRIMSON &&
                        command.borderGlow == null &&
                        command.panelOpacity == null)
                )
    }
}

// ── Shared command helpers / deterministic state simulator ──────────────────

private fun normalizeWorldId(raw: String): String = raw.trim().lowercase()

private fun resolveOpenKind(command: OpenAppCommand): WindowKind {
    command.kind?.let { return it }
    val target = command.target.trim()
    return when {
        target.equals("dp_in", ignoreCase = true) ||
            target.contains("dp-in", ignoreCase = true) ||
            target.contains("dp_in", ignoreCase = true) -> WindowKind.DP_IN_STREAM
        BloodXrCatalog.isWorld(target) -> WindowKind.BLOOD_XR_WORLD
        target.startsWith("http://", ignoreCase = true) ||
            target.startsWith("https://", ignoreCase = true) -> WindowKind.WEB_PANEL
        else -> WindowKind.ANDROID_APP
    }
}

private fun windowsTargetedByClose(
    command: CloseAppCommand,
    state: AuraWorkspaceState,
): List<SpatialWindow> {
    val windowId = command.windowId?.trim()
    val titleMatch = command.titleMatch?.trim()
    return when {
        command.closeAll -> state.windows.filter { !it.pinned }
        !windowId.isNullOrBlank() ->
            state.windows.filter { it.id.equals(windowId, ignoreCase = true) }
        !titleMatch.isNullOrBlank() -> state.windows.filter {
            it.title.contains(titleMatch, ignoreCase = true) ||
                it.target.contains(titleMatch, ignoreCase = true)
        }
        else -> emptyList()
    }
}

private fun resolveFocusWindow(
    command: FocusWindowCommand,
    state: AuraWorkspaceState,
): SpatialWindow? {
    val windowId = command.windowId?.trim()
    val titleMatch = command.titleMatch?.trim()
    return when {
        !windowId.isNullOrBlank() ->
            state.windows.firstOrNull { it.id.equals(windowId, ignoreCase = true) }
        !titleMatch.isNullOrBlank() -> {
            state.windows.firstOrNull { it.title.contains(titleMatch, ignoreCase = true) }
                ?: state.windows.firstOrNull { it.target.contains(titleMatch, ignoreCase = true) }
                ?: state.windows.firstOrNull { it.id.equals(titleMatch, ignoreCase = true) }
        }
        else -> null
    }
}

private fun findWindowIndex(
    state: AuraWorkspaceState,
    windowId: String?,
    titleMatch: String?,
): Int {
    if (!windowId.isNullOrBlank()) {
        val id = windowId.trim()
        return state.windows.indexOfFirst { it.id.equals(id, ignoreCase = true) }
    }
    if (!titleMatch.isNullOrBlank()) {
        val needle = titleMatch.trim()
        val byTitle = state.windows.indexOfFirst { it.title.contains(needle, ignoreCase = true) }
        if (byTitle >= 0) return byTitle
        val byTarget = state.windows.indexOfFirst { it.target.contains(needle, ignoreCase = true) }
        if (byTarget >= 0) return byTarget
        return state.windows.indexOfFirst { it.id.equals(needle, ignoreCase = true) }
    }
    return -1
}

/**
 * Deterministic local simulation of all 24 protocol commands against
 * [AuraWorkspaceState]. Used to derive correct chained inverses (each step's
 * inverse sees the state produced by earlier steps) and dry-run previews.
 */
internal object WorkflowCommandSimulator {

    fun apply(state: AuraWorkspaceState, command: AuraCommand): AuraWorkspaceState {
        val next = when (command) {
            is OpenAppCommand -> applyOpenApp(state, command)
            is CloseAppCommand -> applyCloseApp(state, command)
            is FocusWindowCommand -> {
                val index = findWindowIndex(state, command.windowId, command.titleMatch)
                if (index >= 0) focusWindowAt(state, index) else state
            }
            is ArrangeWorkspaceCommand -> {
                val radius = (command.radiusMeters ?: command.layout.defaultRadiusMeters).coerceIn(1.2f, 3.5f)
                val curvature = (command.curvatureDeg ?: command.layout.defaultCurvatureDeg).coerceIn(0f, 60f)
                state.copy(
                    layout = command.layout,
                    layoutRadiusMeters = radius,
                    layoutCurvatureDeg = curvature,
                )
            }
            is MoveResizeWindowCommand -> {
                val id = command.windowId.trim()
                val index = state.windows.indexOfFirst { it.id.equals(id, ignoreCase = true) }
                if (index < 0) {
                    state
                } else {
                    val windows = state.windows.mapIndexed { i, window ->
                        if (i != index) {
                            window
                        } else {
                            val pose = window.pose.copy(
                                x = command.x?.takeIf { it.isFinite() } ?: window.pose.x,
                                y = command.y?.takeIf { it.isFinite() } ?: window.pose.y,
                                z = command.z?.takeIf { it.isFinite() } ?: window.pose.z,
                                scale = (command.scale ?: window.pose.scale).coerceIn(0.4f, 3.0f),
                                curveDeg = (command.curveDeg ?: window.pose.curveDeg).coerceIn(0f, 60f),
                            )
                            window.copy(pose = pose)
                        }
                    }
                    state.copy(windows = windows)
                }
            }
            is PinWindowCommand -> {
                val id = command.windowId.trim()
                val windows = state.windows.map { window ->
                    if (window.id.equals(id, ignoreCase = true)) {
                        window.copy(pinned = true, anchorMode = command.anchorMode, minimized = false)
                    } else {
                        window
                    }
                }
                state.copy(windows = windows)
            }
            is SwitchModeCommand -> {
                val mode = command.mode
                state.copy(
                    mode = mode,
                    layout = mode.defaultLayout,
                    layoutRadiusMeters = mode.defaultLayout.defaultRadiusMeters,
                    layoutCurvatureDeg = mode.curvatureDeg,
                    gaming = state.gaming.copy(lowLatencyMode = mode == AuraMode.HYPER_GAMING),
                    audio = state.audio.copy(eqPreset = mode.defaultEq),
                    hardware = state.hardware.copy(
                        refreshRateHz = mode.targetRefreshHz,
                        dimmingLevel = mode.defaultDimming,
                        autoDimming = false,
                    ),
                )
            }
            is SetElectrochromicDimmingCommand -> when {
                command.level != null && command.auto != true -> {
                    val level = command.level?.takeIf { it in 0..5 }
                    if (level != null) {
                        state.copy(
                            hardware = state.hardware.copy(
                                dimmingLevel = level,
                                autoDimming = false,
                            ),
                        )
                    } else {
                        state
                    }
                }
                command.auto == true -> state.copy(
                    hardware = state.hardware.copy(autoDimming = true),
                )
                command.auto == false -> state.copy(
                    hardware = state.hardware.copy(autoDimming = false),
                )
                else -> state
            }
            is SetRefreshRateCommand -> if (command.hz in listOf(72, 90, 120)) {
                state.copy(hardware = state.hardware.copy(refreshRateHz = command.hz))
            } else {
                state
            }
            is SetDisplayBrightnessCommand -> state.copy(
                hardware = state.hardware.copy(brightnessPercent = command.percent.coerceIn(5, 100)),
            )
            is MediaControlCommand -> {
                val media = state.media
                val seconds = command.seconds?.takeIf { it.isFinite() && it > 0f } ?: 10f
                val updated = when (command.action) {
                    MediaAction.PLAY -> media.copy(isPlaying = true)
                    MediaAction.PAUSE -> media.copy(isPlaying = false)
                    MediaAction.TOGGLE -> media.copy(isPlaying = !media.isPlaying)
                    MediaAction.NEXT -> media.copy(queueIndex = media.queueIndex + 1, positionSec = 0.0)
                    MediaAction.PREVIOUS -> media.copy(
                        queueIndex = (media.queueIndex - 1).coerceAtLeast(0),
                        positionSec = 0.0,
                    )
                    MediaAction.SEEK_FORWARD -> media.copy(positionSec = media.positionSec + seconds)
                    MediaAction.SEEK_BACK -> media.copy(positionSec = (media.positionSec - seconds).coerceAtLeast(0.0))
                    MediaAction.TOGGLE_SUBTITLES -> media.copy(subtitlesEnabled = !media.subtitlesEnabled)
                    MediaAction.TOGGLE_AMBIENT_GLOW -> media.copy(ambientGlowEnabled = !media.ambientGlowEnabled)
                }.copy(lastAction = command.action.wire)
                state.copy(media = updated)
            }
            is AudioControlCommand -> {
                val audio = state.audio
                state.copy(
                    audio = audio.copy(
                        volumePercent = command.volumePercent?.coerceIn(0, 100) ?: audio.volumePercent,
                        muted = command.mute ?: audio.muted,
                        eqPreset = command.eqPreset ?: audio.eqPreset,
                        spatialAnchorAudio = command.spatialAnchorAudio ?: audio.spatialAnchorAudio,
                    ),
                )
            }
            is LaunchBloodXrWorldCommand -> applyLaunchWorld(state, command)
            is MutateXrSceneCommand -> {
                val scene = state.xrScene
                val hasAny = command.accentColorHex != null || command.gridIntensity != null ||
                    command.ambientParticles != null || command.backdrop != null
                if (!hasAny) {
                    state
                } else {
                    val accent = command.accentColorHex
                        ?.takeIf { AuraThemePreset.isValidHex(it) }
                        ?.let { "#" + it.trim().removePrefix("#").uppercase() }
                        ?: scene.accentColorHex
                    state.copy(
                        xrScene = scene.copy(
                            accentColorHex = accent,
                            gridIntensity = command.gridIntensity?.coerceIn(0f, 1f) ?: scene.gridIntensity,
                            ambientParticles = command.ambientParticles ?: scene.ambientParticles,
                            backdrop = command.backdrop ?: scene.backdrop,
                        ),
                    )
                }
            }
            is GamingProfileCommand -> applyGamingProfile(state, command)
            is SetVoicePersonaCommand -> {
                val voice = state.voice
                val hasAny = command.voiceId != null || command.language != null ||
                    command.speechRate != null || command.spatialCaptions != null
                if (!hasAny) {
                    state
                } else {
                    state.copy(
                        voice = voice.copy(
                            voiceId = command.voiceId?.trim()?.takeIf { it.isNotEmpty() } ?: voice.voiceId,
                            language = command.language?.trim()?.takeIf { it.isNotEmpty() } ?: voice.language,
                            speechRate = (command.speechRate ?: voice.speechRate).coerceIn(0.75f, 1.5f),
                            spatialCaptions = command.spatialCaptions ?: voice.spatialCaptions,
                        ),
                    )
                }
            }
            is StartVoiceCloneCommand -> {
                val name = command.voiceName.trim()
                if (name.isEmpty()) {
                    state
                } else {
                    state.copy(
                        voiceClone = VoiceCloneSession(
                            voiceName = name,
                            language = command.language?.trim()?.takeIf { it.isNotEmpty() } ?: "en",
                            durationSeconds = 6,
                            startedAtMillis = 0L,
                        ),
                    )
                }
            }
            is SaveWorkspaceSnapshotCommand -> {
                val name = command.snapshotName.trim()
                if (name.isEmpty()) state else state.copy(snapshotNames = (state.snapshotNames + name).distinct())
            }
            is LoadWorkspaceSnapshotCommand -> {
                val name = command.snapshotName.trim()
                if (name.isEmpty()) state else state.copy(lastLoadedSnapshot = name)
            }
            is RecenterSpaceCommand -> state.copy(lastRecenterAtMillis = 0L)
            is ToggleHandRaysCommand -> {
                val input = state.input
                val hasAny = command.raysVisible != null || command.palmMenuHand != null ||
                    command.puckTouchpadMode != null
                if (!hasAny) {
                    state
                } else {
                    state.copy(
                        input = input.copy(
                            raysVisible = command.raysVisible ?: input.raysVisible,
                            palmMenuHand = command.palmMenuHand ?: input.palmMenuHand,
                            puckTouchpadMode = command.puckTouchpadMode ?: input.puckTouchpadMode,
                        ),
                    )
                }
            }
            is CustomizeThemeCommand -> {
                val current = state.theme
                val hasAny = command.preset != null || command.borderGlow != null || command.panelOpacity != null
                if (!hasAny) {
                    state
                } else {
                    val presetId = command.preset ?: current.id
                    val defaults = AuraThemePreset.forPreset(presetId)
                    val glow = (command.borderGlow
                        ?: if (command.preset != null) defaults.borderGlow else current.borderGlow)
                        .coerceIn(0f, 1f)
                    val opacity = (command.panelOpacity
                        ?: if (command.preset != null) defaults.panelOpacity else current.panelOpacity)
                        .coerceIn(0.4f, 1f)
                    state.copy(
                        theme = current.copy(id = presetId, borderGlow = glow, panelOpacity = opacity),
                    )
                }
            }
            is ListOpenWindowsCommand -> state
            is CaptureSpatialMomentCommand -> {
                val capture = SpatialCapture(
                    id = "sim-cap-${state.revision + 1}",
                    kind = command.kind,
                    timestampMillis = 0L,
                    cameraPrivacyLed = true,
                    includedWindowIds = state.windows
                        .filter { it.lod != WindowLod.HIBERNATED }
                        .map { it.id },
                    path = null,
                )
                state.copy(lastCapture = capture)
            }
        }
        return next.copy(revision = state.revision + 1)
    }

    private fun applyOpenApp(state: AuraWorkspaceState, command: OpenAppCommand): AuraWorkspaceState {
        val target = command.target.trim()
        if (target.isEmpty()) return state
        val kind = resolveOpenKind(command)
        return when (kind) {
            WindowKind.BLOOD_XR_WORLD -> {
                val worldId = normalizeWorldId(target)
                val existingIndex = state.windows.indexOfFirst {
                    it.kind == WindowKind.BLOOD_XR_WORLD &&
                        (it.worldId.equals(worldId, ignoreCase = true) ||
                            it.target.equals(worldId, ignoreCase = true))
                }
                if (existingIndex >= 0) {
                    focusWindowAt(state, existingIndex).copy(
                        activeWorldId = state.windows[existingIndex].worldId ?: worldId,
                    )
                } else {
                    openWindowState(
                        state = state,
                        target = target,
                        kind = kind,
                        slot = command.slot,
                        widthMeters = command.widthMeters,
                        aspectRatio = command.aspectRatio,
                        curveDeg = command.curveDeg,
                        worldId = worldId,
                    ).copy(activeWorldId = worldId)
                }
            }
            WindowKind.DP_IN_STREAM -> {
                val existingIndex = state.windows.indexOfFirst { it.kind == WindowKind.DP_IN_STREAM }
                if (existingIndex >= 0) {
                    focusWindowAt(state, existingIndex).copy(
                        gaming = state.gaming.copy(dpInEnabled = true),
                    )
                } else {
                    openWindowState(
                        state = state,
                        target = "dp_in",
                        kind = kind,
                        slot = command.slot,
                        widthMeters = command.widthMeters ?: 1.6f,
                        aspectRatio = command.aspectRatio ?: (16f / 9f),
                        curveDeg = command.curveDeg ?: 30f,
                    ).copy(gaming = state.gaming.copy(dpInEnabled = true))
                }
            }
            else -> openWindowState(
                state = state,
                target = target,
                kind = kind,
                slot = command.slot,
                widthMeters = command.widthMeters,
                aspectRatio = command.aspectRatio,
                curveDeg = command.curveDeg,
            )
        }
    }

    private fun applyLaunchWorld(
        state: AuraWorkspaceState,
        command: LaunchBloodXrWorldCommand,
    ): AuraWorkspaceState {
        val worldId = normalizeWorldId(command.worldId)
        if (worldId.isEmpty()) return state
        val existingIndex = state.windows.indexOfFirst {
            it.kind == WindowKind.BLOOD_XR_WORLD &&
                (it.worldId.equals(worldId, ignoreCase = true) || it.target.equals(worldId, ignoreCase = true))
        }
        if (existingIndex >= 0) {
            return focusWindowAt(state, existingIndex).copy(
                activeWorldId = state.windows[existingIndex].worldId ?: worldId,
            )
        }
        return openWindowState(
            state = state,
            target = worldId,
            kind = WindowKind.BLOOD_XR_WORLD,
            slot = WindowSlot.AUTO,
            widthMeters = 1.25f,
            aspectRatio = 16f / 9f,
            curveDeg = state.layoutCurvatureDeg,
            worldId = worldId,
            immersive = command.immersive,
        ).copy(activeWorldId = worldId)
    }

    private fun applyGamingProfile(
        state: AuraWorkspaceState,
        command: GamingProfileCommand,
    ): AuraWorkspaceState {
        val hasAny = command.dpInEnabled != null || command.lowLatencyMode != null ||
            command.fpsOverlay != null || command.crosshairHud != null
        if (!hasAny) return state
        val gaming = state.gaming.copy(
            dpInEnabled = command.dpInEnabled ?: state.gaming.dpInEnabled,
            lowLatencyMode = command.lowLatencyMode ?: state.gaming.lowLatencyMode,
            fpsOverlay = command.fpsOverlay ?: state.gaming.fpsOverlay,
            crosshairHud = command.crosshairHud ?: state.gaming.crosshairHud,
        )
        var next = state.copy(gaming = gaming)
        if (command.dpInEnabled == true) {
            val dpIndex = next.windows.indexOfFirst { it.kind == WindowKind.DP_IN_STREAM }
            next = if (dpIndex >= 0) {
                focusWindowAt(next, dpIndex).copy(gaming = next.gaming.copy(dpInEnabled = true))
            } else {
                openWindowState(
                    state = next,
                    target = "dp_in",
                    kind = WindowKind.DP_IN_STREAM,
                    slot = WindowSlot.AUTO,
                    widthMeters = 1.6f,
                    aspectRatio = 16f / 9f,
                    curveDeg = 30f,
                ).copy(gaming = next.gaming.copy(dpInEnabled = true))
            }
        } else if (command.dpInEnabled == false) {
            val removedIds = next.windows
                .filter { it.kind == WindowKind.DP_IN_STREAM }
                .map { it.id }
                .toSet()
            if (removedIds.isNotEmpty()) {
                val remaining = next.windows.filterNot { it.id in removedIds }
                val nextFocus = next.focusedWindowId
                    ?.takeIf { id -> id !in removedIds && remaining.any { it.id == id } }
                    ?: remaining.lastOrNull()?.id
                next = next.copy(windows = remaining, focusedWindowId = nextFocus).normalizeFocus()
            }
        }
        return next
    }

    private fun applyCloseApp(state: AuraWorkspaceState, command: CloseAppCommand): AuraWorkspaceState {
        val matched = windowsTargetedByClose(command, state)
        if (matched.isEmpty()) return state
        val removedIds = matched.map { it.id }.toSet()
        val remaining = state.windows.filterNot { it.id in removedIds }
        val nextFocus = state.focusedWindowId
            ?.takeIf { id -> id !in removedIds && remaining.any { it.id == id } }
            ?: remaining.lastOrNull()?.id
        val activeWorldId = state.activeWorldId?.takeIf { world ->
            remaining.any { it.worldId == world }
        }
        return state.copy(
            windows = remaining,
            focusedWindowId = nextFocus,
            activeWorldId = activeWorldId,
        ).normalizeFocus()
    }

    private fun openWindowState(
        state: AuraWorkspaceState,
        target: String,
        kind: WindowKind,
        slot: WindowSlot,
        widthMeters: Float?,
        aspectRatio: Float?,
        curveDeg: Float?,
        worldId: String? = null,
        immersive: Boolean = false,
    ): AuraWorkspaceState {
        val radius = state.layoutRadiusMeters.coerceIn(1.2f, 3.5f)
        val width = (widthMeters ?: kind.defaultWidthMeters).coerceIn(0.35f, 4.0f)
        val aspect = (aspectRatio ?: kind.defaultAspectRatio).coerceIn(0.5f, 3.2f)
        val curve = (curveDeg ?: state.layoutCurvatureDeg).coerceIn(0f, 60f)
        val id = "sim-win-${state.revision + 1}-${state.windows.size + 1}"
        val newWindow = SpatialWindow(
            id = id,
            title = if (kind == WindowKind.BLOOD_XR_WORLD) {
                BloodXrCatalog.titleFor(target)
            } else {
                target
            },
            kind = kind,
            target = target,
            pose = SpatialPose.fromSpherical(
                yawDeg = 0f,
                elevationDeg = 0f,
                radiusMeters = radius,
                widthMeters = width,
                aspectRatio = aspect,
                curveDeg = curve,
            ),
            anchorMode = AnchorMode.WORLD_6DOF,
            pinned = false,
            minimized = false,
            focused = true,
            audioFocus = true,
            lod = WindowLod.FULL,
            worldId = worldId,
            immersive = immersive,
            slotLabel = slot.wire,
            createdAtMillis = 0L,
            lastFocusedAtMillis = 0L,
        )
        return state.copy(
            windows = state.windows + newWindow,
            focusedWindowId = id,
        ).normalizeFocus()
    }

    private fun focusWindowAt(state: AuraWorkspaceState, index: Int): AuraWorkspaceState {
        if (index !in state.windows.indices) return state
        val target = state.windows[index]
        val distance = target.pose.distanceMeters.coerceIn(1.2f, 3.5f)
        val centered = target.copy(
            minimized = false,
            pose = target.pose.copy(
                x = 0f,
                y = 0f,
                z = distance,
                yawDeg = 0f,
                pitchDeg = 0f,
            ),
        )
        val windows = state.windows.mapIndexed { i, window ->
            if (i == index) centered else window
        }
        return state.copy(
            windows = windows,
            focusedWindowId = target.id,
        ).normalizeFocus()
    }
}
