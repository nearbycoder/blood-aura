package com.bloodaura.workspace.devtools

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.math.roundToInt

// ─────────────────────────────────────────────────────────────────────────────
// Models
// ─────────────────────────────────────────────────────────────────────────────

/** Aggregated CI state for a pull request's head commit. */
@Serializable
enum class CiCheckStatus(val label: String) {
    SUCCESS("Passing"),
    FAILURE("Failing"),
    PENDING("Running"),
    CANCELLED("Cancelled"),
    NEUTRAL("Neutral"),
    NONE("No checks");

    /** True when CI is not failing and not pending (no checks counts as unblocked). */
    val isGreen: Boolean
        get() = this == SUCCESS || this == NEUTRAL || this == NONE
    val isReady: Boolean get() = isGreen
    val isFailing: Boolean get() = this == FAILURE || this == CANCELLED
    val isPending: Boolean get() = this == PENDING
}

/** Aggregated review state for a pull request. */
@Serializable
enum class ReviewDecision(val label: String) {
    APPROVED("Approved"),
    CHANGES_REQUESTED("Changes requested"),
    REVIEW_REQUIRED("Review required"),
    NONE("No review");

    val isApproved: Boolean get() = this == APPROVED
    val blocksMerge: Boolean get() = this == CHANGES_REQUESTED || this == REVIEW_REQUIRED
}

/** Triage severity for an issue, derived from labels or an explicit priority field. */
@Serializable
enum class IssuePriority(val severity: Int, val label: String) {
    CRITICAL(0, "Critical"),
    HIGH(1, "High"),
    MEDIUM(2, "Medium"),
    LOW(3, "Low");

    val isUrgent: Boolean get() = this == CRITICAL || this == HIGH
}

/**
 * Merge-readiness urgency tiers, ordered from most to least urgent:
 * `NEEDS_MY_REVIEW` → `CI_FAILED_MINE` → `READY_TO_MERGE` →
 * `CHANGES_REQUESTED` → `DRAFT`.
 */
@Serializable
enum class TriageUrgency(val order: Int, val label: String, val accentHex: String) {
    NEEDS_MY_REVIEW(0, "Needs my review", "#FF3B5C"),
    CI_FAILED_MINE(1, "CI failed", "#FF7A45"),
    READY_TO_MERGE(2, "Ready to merge", "#34D399"),
    CHANGES_REQUESTED(3, "Changes requested", "#F5B942"),
    DRAFT(4, "Draft", "#94A3B8"),
}

/** Quick-filter lens shown as chips above the spatial dashboard. */
@Serializable
enum class DashboardLens(val label: String) {
    ALL("All"),
    NEEDS_MY_REVIEW("Needs review"),
    READY_TO_MERGE("Ready to merge"),
    CI_FAILING("CI failing"),
    MINE("Mine"),
    DRAFTS("Drafts"),
}

/** Why a dashboard refresh was requested. */
@Serializable
enum class RefreshTrigger {
    MANUAL,
    POLL,
}

/**
 * A pull request as displayed on the floating spatial dashboard card.
 *
 * [state] is normalized to `"open"`, `"closed"` or `"merged"`.
 */
@Serializable
data class PullRequestCard(
    val number: Int = 0,
    val repo: String = "",
    val title: String = "",
    val author: String = "",
    val draft: Boolean = false,
    val state: String = "open",
    val ciStatus: CiCheckStatus = CiCheckStatus.PENDING,
    val reviewStatus: ReviewDecision = ReviewDecision.NONE,
    val additions: Int = 0,
    val deletions: Int = 0,
    val changedFiles: Int = 0,
    val updatedAtMs: Long = 0L,
    val labels: List<String> = emptyList(),
    val url: String = "",
) {
    val isOpen: Boolean get() = state.equals("open", ignoreCase = true)
    val isMerged: Boolean get() = state.equals("merged", ignoreCase = true)
    val totalChangedLines: Int get() = additions.coerceAtLeast(0) + deletions.coerceAtLeast(0)
    val resolvedUrl: String
        get() = url.takeIf { it.isNotBlank() }
            ?: if (repo.isNotBlank() && number > 0) "https://github.com/$repo/pull/$number" else ""
}

/** One GitHub Actions workflow run, normalized from `/actions/runs`. */
@Serializable
data class WorkflowRunCard(
    val runId: Long = 0L,
    val repo: String = "",
    val workflowName: String = "",
    val branch: String = "",
    val headSha: String = "",
    val status: String = "completed",
    val conclusion: String? = null,
    val durationSec: Int = 0,
    val startedAtMs: Long = 0L,
) {
    val normalizedConclusion: String?
        get() = conclusion?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it != "null" }
    val isCompleted: Boolean get() = status.equals("completed", ignoreCase = true)
    val isFailing: Boolean get() = normalizedConclusion in FAILING_CONCLUSIONS
    val isPassing: Boolean get() = normalizedConclusion in PASSING_CONCLUSIONS
    val isPending: Boolean get() = !isCompleted && normalizedConclusion == null

    companion object {
        val FAILING_CONCLUSIONS: Set<String> = setOf(
            "failure",
            "timed_out",
            "startup_failure",
            "action_required",
        )
        val PASSING_CONCLUSIONS: Set<String> = setOf(
            "success",
            "neutral",
            "skipped",
        )
        val CANCELLED_CONCLUSIONS: Set<String> = setOf(
            "cancelled",
            "stale",
        )
    }
}

/** One GitHub issue, normalized from `/issues` (pull-request entries filtered out). */
@Serializable
data class IssueCard(
    val number: Int = 0,
    val repo: String = "",
    val title: String = "",
    val author: String = "",
    val assignees: List<String> = emptyList(),
    val labels: List<String> = emptyList(),
    val priority: IssuePriority = IssuePriority.MEDIUM,
    val state: String = "open",
    val updatedAtMs: Long = 0L,
) {
    val isOpen: Boolean get() = state.equals("open", ignoreCase = true)
    val resolvedUrl: String
        get() = if (repo.isNotBlank() && number > 0) "https://github.com/$repo/issues/$number" else ""
}

/** Launch intent handed to the floating spatial diff panel. */
@Serializable
data class DiffPanelIntent(
    val id: String,
    val repo: String,
    val prNumber: Int,
    val title: String,
    val author: String = "",
    val diffUrl: String,
    val filesUrl: String,
    val additions: Int = 0,
    val deletions: Int = 0,
    val changedFiles: Int = 0,
    val createdAtMs: Long = 0L,
    val source: String = "dashboard",
) {
    val isForOpenPr: Boolean get() = prNumber > 0 && repo.isNotBlank()
}

/** A scored pull request in the triage queue. */
@Serializable
data class TriageItem(
    val pullRequest: PullRequestCard,
    val urgency: TriageUrgency,
    val score: Int,
    val isMine: Boolean = false,
    val hoursSinceUpdate: Long = 0L,
    val reasons: List<String> = emptyList(),
) {
    val rank: Int get() = urgency.order
    val repo: String get() = pullRequest.repo
    val number: Int get() = pullRequest.number
}

/** Aggregate repository health metrics shown in the dashboard header. */
@Serializable
data class RepoHealth(
    val ciPassRatePct: Int = 100,
    val openPrCount: Int = 0,
    val failingWorkflowCount: Int = 0,
    val medianCiDurationSec: Int = 0,
) {
    val allCiGreen: Boolean get() = failingWorkflowCount == 0
    val isHealthy: Boolean get() = failingWorkflowCount == 0 && ciPassRatePct >= 80
}

/** Filter state for the spatial dashboard cards. */
@Serializable
data class DashboardFilter(
    val repo: String? = null,
    val query: String = "",
    val urgency: TriageUrgency? = null,
    val ciStatus: CiCheckStatus? = null,
    val reviewStatus: ReviewDecision? = null,
    val label: String? = null,
    val onlyMine: Boolean = false,
    val includeDrafts: Boolean = true,
    val includeClosed: Boolean = false,
) {
    val isDefault: Boolean
        get() = repo == null && query.isBlank() && urgency == null && ciStatus == null &&
            reviewStatus == null && label == null && !onlyMine && includeDrafts && !includeClosed

    val activeChipCount: Int
        get() = listOfNotNull(repo, urgency, ciStatus, reviewStatus, label).size +
            (if (query.isNotBlank()) 1 else 0) +
            (if (onlyMine) 1 else 0) +
            (if (!includeDrafts) 1 else 0) +
            (if (includeClosed) 1 else 0)
}

/** Emitted when the dashboard needs fresh data for its watched repositories. */
@Serializable
data class GitHubRefreshRequest(
    val repos: List<String>,
    val trigger: RefreshTrigger,
    val requestedAtMs: Long,
)

const val DEFAULT_GITHUB_POLL_INTERVAL_MS: Long = 60_000L
const val MIN_GITHUB_POLL_INTERVAL_MS: Long = 1_000L
const val MAX_GITHUB_POLL_INTERVAL_MS: Long = 3_600_000L

/** Complete immutable UI state of the GitHub spatial dev dashboard. */
@Serializable
data class GitHubDashboardState(
    val viewerLogin: String = "",
    val watchedRepos: List<String> = emptyList(),
    val pullRequests: List<PullRequestCard> = emptyList(),
    val workflowRuns: List<WorkflowRunCard> = emptyList(),
    val issues: List<IssueCard> = emptyList(),
    val filter: DashboardFilter = DashboardFilter(),
    val lens: DashboardLens = DashboardLens.ALL,
    val triage: List<TriageItem> = emptyList(),
    val health: RepoHealth = RepoHealth(),
    val repoHealth: Map<String, RepoHealth> = emptyMap(),
    val voiceSummary: String = "",
    val pendingDiffPanelIntent: DiffPanelIntent? = null,
    val lastDiffPanelIntent: DiffPanelIntent? = null,
    val isRefreshing: Boolean = false,
    val refreshTrigger: RefreshTrigger? = null,
    val refreshRequestedAtMs: Long = 0L,
    val lastRefreshedAtMs: Long = 0L,
    val lastRefreshError: String? = null,
    val refreshCount: Int = 0,
    val failedRefreshCount: Int = 0,
    val pollingEnabled: Boolean = false,
    val pollIntervalMs: Long = DEFAULT_GITHUB_POLL_INTERVAL_MS,
    val nextPollAtMs: Long = 0L,
    val revision: Long = 0L,
    val updatedAtMs: Long = 0L,
) {
    val pendingDiffIntent: DiffPanelIntent? get() = pendingDiffPanelIntent
    val hasPendingDiffPanel: Boolean get() = pendingDiffPanelIntent != null
    val isPollingActive: Boolean get() = pollingEnabled && !isRefreshing

    val readyToMergeCount: Int get() = triage.count { it.urgency == TriageUrgency.READY_TO_MERGE }
    val needsMyReviewCount: Int get() = triage.count { it.urgency == TriageUrgency.NEEDS_MY_REVIEW }
    val ciFailedCount: Int get() = triage.count { it.urgency == TriageUrgency.CI_FAILED_MINE }
    val draftCount: Int get() = triage.count { it.urgency == TriageUrgency.DRAFT }
    val changesRequestedCount: Int get() = triage.count { it.urgency == TriageUrgency.CHANGES_REQUESTED }

    fun countByUrgency(): Map<TriageUrgency, Int> =
        TriageUrgency.entries.associateWith { urgency -> triage.count { it.urgency == urgency } }
}

// ─────────────────────────────────────────────────────────────────────────────
// Repository slug helpers
// ─────────────────────────────────────────────────────────────────────────────

/** Normalizes `owner/repo`, `github.com/owner/repo` and API/HTML URLs to `owner/repo`. */
object GitHubRepoSlug {
    private val SEGMENT_REGEX = Regex("^[A-Za-z0-9_.-]+$")

    fun normalize(raw: String?): String? {
        var text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        text = text.substringBefore('?').substringBefore('#')
        if (text.startsWith("git@github.com:")) {
            text = text.removePrefix("git@github.com:")
        }
        val schemeIndex = text.indexOf("://")
        if (schemeIndex >= 0) {
            text = text.substring(schemeIndex + 3)
            val slash = text.indexOf('/')
            text = if (slash >= 0) text.substring(slash + 1) else ""
        }
        val rawSegments = text.trim().trim('/').split('/').filter { it.isNotBlank() }
        val segments = ArrayDeque(rawSegments)
        // Drop host-style prefixes such as github.com or api.github.com.
        while (segments.isNotEmpty() && segments.first().lowercase().contains("github.com")) {
            segments.removeFirst()
        }
        if (segments.isNotEmpty() && segments.first().equals("repos", ignoreCase = true)) {
            segments.removeFirst()
        }
        if (segments.size < 2) return null
        val owner = segments.removeFirst()
        var name = segments.removeFirst()
        if (name.endsWith(".git", ignoreCase = true)) {
            name = name.dropLast(4)
        }
        if (owner.isBlank() || name.isBlank()) return null
        if (owner == "." || owner == ".." || name == "." || name == "..") return null
        if (!SEGMENT_REGEX.matches(owner) || !SEGMENT_REGEX.matches(name)) return null
        return "$owner/$name"
    }

    fun sameRepo(a: String?, b: String?): Boolean {
        if (a == null || b == null) return false
        return a.trim().equals(b.trim(), ignoreCase = true)
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// GitHub REST API JSON parsers
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Pure parsers for standard GitHub REST responses (`/pulls`, `/actions/runs`,
 * `/issues`, `/check-runs`, `/commits/{sha}/status`, `/pulls/{n}/reviews`).
 *
 * The parser never handles credentials: callers pass JSON payloads fetched by
 * their own transport, so zero tokens are embedded in this library.
 */
object GitHubApiParser {
    const val API_BASE_URL: String = "https://api.github.com"
    const val WEB_BASE_URL: String = "https://github.com"

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    // ── Endpoint builders (no credentials / tokens in URLs) ─────────────────

    fun pullRequestsEndpoint(repo: String, state: String = "open", perPage: Int = 50): String? {
        val slug = GitHubRepoSlug.normalize(repo) ?: return null
        return "$API_BASE_URL/repos/$slug/pulls?state=${encode(state)}&per_page=${perPage.coerceIn(1, 100)}"
    }

    fun workflowRunsEndpoint(repo: String, branch: String? = null, perPage: Int = 20): String? {
        val slug = GitHubRepoSlug.normalize(repo) ?: return null
        val branchQuery = branch?.trim()?.takeIf { it.isNotEmpty() }?.let { "&branch=${encode(it)}" }.orEmpty()
        return "$API_BASE_URL/repos/$slug/actions/runs?per_page=${perPage.coerceIn(1, 100)}$branchQuery"
    }

    fun issuesEndpoint(repo: String, state: String = "open", perPage: Int = 50): String? {
        val slug = GitHubRepoSlug.normalize(repo) ?: return null
        return "$API_BASE_URL/repos/$slug/issues?state=${encode(state)}&per_page=${perPage.coerceIn(1, 100)}"
    }

    fun reviewsEndpoint(repo: String, prNumber: Int, perPage: Int = 30): String? {
        val slug = GitHubRepoSlug.normalize(repo) ?: return null
        if (prNumber <= 0) return null
        return "$API_BASE_URL/repos/$slug/pulls/$prNumber/reviews?per_page=${perPage.coerceIn(1, 100)}"
    }

    fun checkRunsEndpoint(repo: String, headSha: String): String? {
        val slug = GitHubRepoSlug.normalize(repo) ?: return null
        val sha = headSha.trim()
        if (sha.isEmpty() || !sha.matches(Regex("^[0-9a-fA-F]{7,40}$"))) return null
        return "$API_BASE_URL/repos/$slug/commits/$sha/check-runs"
    }

    fun combinedStatusEndpoint(repo: String, headSha: String): String? {
        val slug = GitHubRepoSlug.normalize(repo) ?: return null
        val sha = headSha.trim()
        if (sha.isEmpty() || !sha.matches(Regex("^[0-9a-fA-F]{7,40}$"))) return null
        return "$API_BASE_URL/repos/$slug/commits/$sha/status"
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    // ── Pull requests ────────────────────────────────────────────────────────

    /**
     * Parses a GitHub `/pulls` response (or an options object wrapping
     * `pull_requests` / `items`).
     *
     * @param repo explicit `owner/name`; when blank the repo is derived from
     *   each entry (`base.repo.full_name`, `repository_url`, `html_url`).
     * @param checksByNumber optional `/check-runs` or `/status` payloads keyed
     *   by PR number for CI enrichment.
     * @param reviewsByNumber optional `/pulls/{n}/reviews` payloads keyed by PR
     *   number for review enrichment.
     */
    fun parsePullRequests(
        payload: String,
        repo: String = "",
        checksByNumber: Map<Int, String> = emptyMap(),
        reviewsByNumber: Map<Int, String> = emptyMap(),
    ): List<PullRequestCard> {
        val root = parseRoot(payload) ?: return emptyList()
        val array = when (root) {
            is JsonArray -> root
            is JsonObject -> root.arr("pull_requests") ?: root.arr("pulls") ?: root.arr("items")
            else -> null
        } ?: return emptyList()
        val explicitRepo = GitHubRepoSlug.normalize(repo)

        return array.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val number = obj.int("number") ?: return@mapNotNull null
            if (number <= 0) return@mapNotNull null

            val resolvedRepo = explicitRepo ?: deriveRepo(obj).orEmpty()
            val title = obj.str("title")?.trim()?.takeIf { it.isNotEmpty() } ?: "Pull request #$number"
            val author = obj.obj("user")?.str("login")?.trim()?.takeIf { it.isNotEmpty() }
                ?: obj.str("author")?.trim()?.takeIf { it.isNotEmpty() }
                ?: "ghost"
            val draft = obj.bool("draft") ?: false
            val merged = obj.bool("merged") ?: !obj.str("merged_at").isNullOrBlank()
            val rawState = obj.str("state")?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: "open"
            val state = if (merged) "merged" else rawState
            val labels = parseLabelNames(obj["labels"])
            val requestedReviewers = parseLogins(obj["requested_reviewers"])

            val ciStatus = checksByNumber[number]?.let { parseCheckStatus(it) }
                ?: obj.firstString("ci_status", "ciStatus")?.let { mapCiStatus(it, CiCheckStatus.PENDING) }
                ?: CiCheckStatus.PENDING

            val reviewStatus = reviewsByNumber[number]?.let {
                parseReviewDecision(it, requestedReviewers = requestedReviewers)
            } ?: obj.firstString("review_decision", "reviewDecision", "review_status", "reviewStatus")
                ?.let { mapReviewDecision(it) }
                ?: if (requestedReviewers.isNotEmpty()) ReviewDecision.REVIEW_REQUIRED else ReviewDecision.NONE

            val url = obj.str("html_url")?.trim()?.takeIf { it.isNotEmpty() }
                ?: if (resolvedRepo.isNotEmpty()) "$WEB_BASE_URL/$resolvedRepo/pull/$number" else ""

            PullRequestCard(
                number = number,
                repo = resolvedRepo,
                title = title,
                author = author,
                draft = draft,
                state = state,
                ciStatus = ciStatus,
                reviewStatus = reviewStatus,
                additions = (obj.int("additions") ?: 0).coerceAtLeast(0),
                deletions = (obj.int("deletions") ?: 0).coerceAtLeast(0),
                changedFiles = (obj.int("changed_files") ?: obj.int("changedFiles") ?: 0).coerceAtLeast(0),
                updatedAtMs = parseTimestampMs(obj.firstString("updated_at", "updatedAt")),
                labels = labels,
                url = url,
            )
        }
    }

    // ── CI / check status ────────────────────────────────────────────────────

    /**
     * Aggregates a `/check-runs`, `/commits/{sha}/status`, single run, or
     * workflow-runs payload into one [CiCheckStatus].
     *
     * Precedence: failure > pending > cancelled > success > neutral > none.
     */
    fun parseCheckStatus(payload: String): CiCheckStatus {
        val root = parseRoot(payload) ?: return CiCheckStatus.NONE
        if (root is JsonArray) return aggregateCheckRuns(root)
        val obj = root as? JsonObject ?: return CiCheckStatus.NONE

        obj.arr("check_runs")?.let { return aggregateCheckRuns(it) }
        obj.arr("workflow_runs")?.let { runs ->
            val statuses = runs.mapNotNull { (it as? JsonObject)?.let(::mapRunObject) }
            return aggregateStatusList(statuses)
        }
        obj.arr("statuses")?.let { statuses ->
            val combined = obj.str("state")
            if (!combined.isNullOrBlank()) return mapCiStatus(combined, CiCheckStatus.NONE)
            val mapped = statuses.mapNotNull { element ->
                val statusObj = element as? JsonObject ?: return@mapNotNull null
                val state = statusObj.firstString("state", "status", "conclusion")
                state?.let { mapCiStatus(it, CiCheckStatus.NONE) }
            }
            return aggregateStatusList(mapped)
        }
        obj.str("state")?.takeIf { it.isNotBlank() }?.let { return mapCiStatus(it, CiCheckStatus.NONE) }

        val status = obj.str("status")
        val conclusion = obj.str("conclusion")
        if (status != null || conclusion != null) {
            return mapCiStatusToken(status, conclusion)
        }
        return CiCheckStatus.NONE
    }

    private fun mapRunObject(obj: JsonObject): CiCheckStatus =
        mapCiStatusToken(obj.str("status"), obj.str("conclusion"))

    private fun aggregateCheckRuns(runs: JsonArray): CiCheckStatus {
        if (runs.isEmpty()) return CiCheckStatus.NONE
        val statuses = runs.map { element ->
            val obj = element as? JsonObject ?: return@map CiCheckStatus.NONE
            mapCiStatusToken(obj.str("status"), obj.str("conclusion"))
        }
        return aggregateStatusList(statuses)
    }

    private fun aggregateStatusList(statuses: List<CiCheckStatus>): CiCheckStatus {
        val meaningful = statuses.filter { it != CiCheckStatus.NONE }
        if (meaningful.isEmpty()) return CiCheckStatus.NONE
        if (meaningful.any { it == CiCheckStatus.FAILURE }) return CiCheckStatus.FAILURE
        if (meaningful.any { it == CiCheckStatus.PENDING }) return CiCheckStatus.PENDING
        if (meaningful.any { it == CiCheckStatus.CANCELLED }) return CiCheckStatus.CANCELLED
        if (meaningful.any { it == CiCheckStatus.SUCCESS }) return CiCheckStatus.SUCCESS
        return CiCheckStatus.NEUTRAL
    }

    private fun mapCiStatusToken(status: String?, conclusion: String?): CiCheckStatus {
        val rawConclusion = conclusion?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it != "null" }
        if (rawConclusion != null) {
            return when (rawConclusion) {
                "success" -> CiCheckStatus.SUCCESS
                "neutral", "skipped" -> CiCheckStatus.NEUTRAL
                "failure", "timed_out", "startup_failure", "action_required", "stale" -> CiCheckStatus.FAILURE
                "cancelled", "canceled" -> CiCheckStatus.CANCELLED
                else -> CiCheckStatus.NEUTRAL
            }
        }
        val rawStatus = status?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it != "null" }
        return when (rawStatus) {
            null -> CiCheckStatus.NONE
            "completed" -> CiCheckStatus.NONE
            "in_progress", "queued", "waiting", "requested", "pending" -> CiCheckStatus.PENDING
            "success" -> CiCheckStatus.SUCCESS
            "failure", "error" -> CiCheckStatus.FAILURE
            "cancelled", "canceled" -> CiCheckStatus.CANCELLED
            else -> CiCheckStatus.PENDING
        }
    }

    /** Maps a raw string such as `"success"`, `"failed"` or `"pending"` to [CiCheckStatus]. */
    fun mapCiStatus(raw: String?, default: CiCheckStatus = CiCheckStatus.NONE): CiCheckStatus {
        val token = raw?.trim()?.lowercase()?.replace('-', '_') ?: return default
        return when (token) {
            "success", "passing", "passed", "green", "ok" -> CiCheckStatus.SUCCESS
            "failure", "failed", "failing", "error", "red" -> CiCheckStatus.FAILURE
            "pending", "running", "queued", "in_progress", "waiting", "requested" -> CiCheckStatus.PENDING
            "cancelled", "canceled" -> CiCheckStatus.CANCELLED
            "neutral", "skipped" -> CiCheckStatus.NEUTRAL
            "none", "no_checks", "unknown" -> CiCheckStatus.NONE
            else -> default
        }
    }

    // ── Reviews ──────────────────────────────────────────────────────────────

    /**
     * Aggregates a `/pulls/{n}/reviews` array into one [ReviewDecision].
     * The latest non-comment review per reviewer wins; dismissed reviews are
     * ignored, and any reviewer still requested/not approved keeps the PR in
     * `REVIEW_REQUIRED`.
     */
    fun parseReviewDecision(
        payload: String,
        viewerLogin: String = "",
        requestedReviewers: List<String> = emptyList(),
    ): ReviewDecision {
        val root = parseRoot(payload)
            ?: return if (requestedReviewers.any { it.isNotBlank() }) ReviewDecision.REVIEW_REQUIRED else ReviewDecision.NONE

        if (root is JsonObject) {
            root.firstString("review_decision", "reviewDecision")?.let { return mapReviewDecision(it) }
        }
        val reviews = when (root) {
            is JsonArray -> root
            is JsonObject -> root.arr("reviews") ?: JsonArray(emptyList())
            else -> return ReviewDecision.NONE
        }

        val latestByReviewer = LinkedHashMap<String, String>()
        val pendingReviewers = LinkedHashSet<String>()
        var anonymousIndex = 0
        for (element in reviews) {
            val obj = element as? JsonObject ?: continue
            val reviewer = obj.obj("user")?.str("login")?.trim()?.takeIf { it.isNotEmpty() }
                ?: obj.str("author")?.trim()?.takeIf { it.isNotEmpty() }
                ?: "reviewer-${anonymousIndex++}"
            val key = reviewer.lowercase()
            val state = obj.str("state")?.trim()?.uppercase() ?: continue
            when (state) {
                "APPROVED" -> {
                    latestByReviewer[key] = "APPROVED"
                    pendingReviewers.remove(key)
                }
                "CHANGES_REQUESTED" -> {
                    latestByReviewer[key] = "CHANGES_REQUESTED"
                    pendingReviewers.remove(key)
                }
                "DISMISSED", "COMMENTED" -> {
                    if (state == "DISMISSED") latestByReviewer.remove(key)
                }
                "PENDING" -> pendingReviewers.add(key)
            }
        }

        if (latestByReviewer.values.any { it == "CHANGES_REQUESTED" }) return ReviewDecision.CHANGES_REQUESTED
        val anyApproved = latestByReviewer.values.any { it == "APPROVED" }
        val requested = requestedReviewers
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .distinct()
        val outstandingRequested = requested.any { latestByReviewer[it] != "APPROVED" }
        val viewer = viewerLogin.trim().lowercase()
        val viewerPending = viewer.isNotEmpty() && (pendingReviewers.contains(viewer) ||
            (requested.contains(viewer) && latestByReviewer[viewer] != "APPROVED"))

        return when {
            requested.isNotEmpty() && !outstandingRequested -> ReviewDecision.APPROVED
            requested.isNotEmpty() && outstandingRequested -> ReviewDecision.REVIEW_REQUIRED
            pendingReviewers.isNotEmpty() || viewerPending -> ReviewDecision.REVIEW_REQUIRED
            anyApproved -> ReviewDecision.APPROVED
            else -> ReviewDecision.NONE
        }
    }

    /** Maps a raw review-decision string to [ReviewDecision]. */
    fun mapReviewDecision(raw: String?): ReviewDecision {
        val token = raw?.trim()?.lowercase()
            ?.replace('-', '_')
            ?.replace(' ', '_')
            ?: return ReviewDecision.NONE
        return when (token) {
            "approved", "approve" -> ReviewDecision.APPROVED
            "changes_requested", "changesrequested", "requested_changes" -> ReviewDecision.CHANGES_REQUESTED
            "review_required", "reviewrequired", "pending", "requested" -> ReviewDecision.REVIEW_REQUIRED
            "none", "commented", "dismissed" -> ReviewDecision.NONE
            else -> ReviewDecision.NONE
        }
    }

    // ── Workflow runs ────────────────────────────────────────────────────────

    /**
     * Parses a GitHub `/actions/runs` response (`{ total_count, workflow_runs }`)
     * or a bare array of runs. Unknown fields are ignored.
     */
    fun parseWorkflowRuns(payload: String, repo: String = ""): List<WorkflowRunCard> {
        val root = parseRoot(payload) ?: return emptyList()
        val array = when (root) {
            is JsonArray -> root
            is JsonObject -> root.arr("workflow_runs") ?: root.arr("runs") ?: root.arr("items")
            else -> null
        } ?: return emptyList()
        val explicitRepo = GitHubRepoSlug.normalize(repo)

        return array.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val runId = obj.long("id") ?: obj.long("run_id") ?: obj.long("runId") ?: return@mapNotNull null
            if (runId <= 0L) return@mapNotNull null

            val resolvedRepo = explicitRepo ?: deriveRepo(obj).orEmpty()
            val workflowName = obj.str("name")?.trim()?.takeIf { it.isNotEmpty() }
                ?: obj.str("workflow_name")?.trim()?.takeIf { it.isNotEmpty() }
                ?: obj.str("display_title")?.trim()?.takeIf { it.isNotEmpty() }
                ?: "Workflow"
            val branch = obj.str("head_branch")?.trim()
                ?: obj.str("branch")?.trim()
                ?: obj.obj("head_commit")?.str("branch")?.trim()
                ?: ""
            val headSha = obj.str("head_sha")?.trim()
                ?: obj.str("sha")?.trim()
                ?: obj.obj("head_commit")?.str("id")?.trim()
                ?: ""
            val rawConclusion = obj.str("conclusion")?.trim()?.lowercase()
                ?.takeIf { it.isNotEmpty() && it != "null" }
            val rawStatus = obj.str("status")?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it != "null" }
            val status = rawStatus ?: if (rawConclusion != null) "completed" else "queued"
            val startedAtMs = parseTimestampMs(
                obj.firstString("run_started_at", "created_at", "started_at", "startedAt"),
            )
            val updatedAtMs = parseTimestampMs(
                obj.firstString("updated_at", "run_started_at", "created_at"),
            )
            val explicitDuration = obj.int("duration_sec") ?: obj.int("durationSec")
            val computedDuration = if (
                status == "completed" && startedAtMs > 0L && updatedAtMs >= startedAtMs
            ) {
                ((updatedAtMs - startedAtMs) / 1_000L).toInt()
            } else {
                0
            }
            val durationSec = (explicitDuration ?: computedDuration).coerceAtLeast(0)

            WorkflowRunCard(
                runId = runId,
                repo = resolvedRepo,
                workflowName = workflowName,
                branch = branch,
                headSha = headSha,
                status = status,
                conclusion = rawConclusion,
                durationSec = durationSec,
                startedAtMs = startedAtMs,
            )
        }
    }

    // ── Issues ───────────────────────────────────────────────────────────────

    /**
     * Parses a GitHub `/issues` response. Entries carrying a non-null
     * `pull_request` marker are skipped because GitHub returns PRs from the
     * issues endpoint too.
     */
    fun parseIssues(payload: String, repo: String = ""): List<IssueCard> {
        val root = parseRoot(payload) ?: return emptyList()
        val array = when (root) {
            is JsonArray -> root
            is JsonObject -> root.arr("issues") ?: root.arr("items")
            else -> null
        } ?: return emptyList()
        val explicitRepo = GitHubRepoSlug.normalize(repo)

        return array.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val pullMarker = obj["pull_request"]
            if (pullMarker != null && pullMarker != JsonNull) return@mapNotNull null
            val number = obj.int("number") ?: return@mapNotNull null
            if (number <= 0) return@mapNotNull null

            val resolvedRepo = explicitRepo ?: deriveRepo(obj).orEmpty()
            val title = obj.str("title")?.trim()?.takeIf { it.isNotEmpty() } ?: "Issue #$number"
            val author = obj.obj("user")?.str("login")?.trim()?.takeIf { it.isNotEmpty() }
                ?: obj.str("author")?.trim()?.takeIf { it.isNotEmpty() }
                ?: "ghost"
            val labels = parseLabelNames(obj["labels"])
            val assignees = parseLogins(obj["assignees"])
            val priority = parseIssuePriority(labels, explicit = obj.str("priority"))
            val state = obj.str("state")?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: "open"

            IssueCard(
                number = number,
                repo = resolvedRepo,
                title = title,
                author = author,
                assignees = assignees,
                labels = labels,
                priority = priority,
                state = state,
                updatedAtMs = parseTimestampMs(obj.firstString("updated_at", "updatedAt")),
            )
        }
    }

    /** Resolves an [IssuePriority] from an explicit field and/or labels. */
    fun parseIssuePriority(labels: List<String>, explicit: String? = null): IssuePriority {
        explicit?.let { raw ->
            priorityFromTokens(listOf(raw))?.let { return it }
        }
        return priorityFromTokens(labels) ?: IssuePriority.MEDIUM
    }

    private fun priorityFromTokens(rawTokens: List<String>): IssuePriority? {
        val tokens = rawTokens.map { raw ->
            raw.trim().lowercase().replace(SPACE_OR_UNDERSCORE_REGEX, "")
        }.filter { it.isNotEmpty() }

        fun matches(keys: Set<String>): Boolean = tokens.any { token ->
            keys.any { key ->
                token == key || token.endsWith(":$key") || token.endsWith("/$key") ||
                    token.startsWith("$key:") || token.startsWith("$key/")
            }
        }
        return when {
            matches(CRITICAL_PRIORITY_KEYS) -> IssuePriority.CRITICAL
            matches(HIGH_PRIORITY_KEYS) -> IssuePriority.HIGH
            matches(LOW_PRIORITY_KEYS) -> IssuePriority.LOW
            matches(MEDIUM_PRIORITY_KEYS) -> IssuePriority.MEDIUM
            else -> null
        }
    }

    /** Returns true when [payload] is syntactically valid JSON (any top-level value). */
    fun isValidJson(payload: String): Boolean = parseRoot(payload) != null

    // ── Shared helpers ───────────────────────────────────────────────────────

    /** Parses ISO-8601 timestamps (`Z`, offset, local) or epoch milliseconds. */
    fun parseTimestampMs(raw: String?): Long {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || text.equals("null", ignoreCase = true)) return 0L
        text.toLongOrNull()?.let { return it }
        runCatching { return Instant.parse(text).toEpochMilli() }
        runCatching { return OffsetDateTime.parse(text).toInstant().toEpochMilli() }
        runCatching { return LocalDateTime.parse(text).toInstant(ZoneOffset.UTC).toEpochMilli() }
        return 0L
    }

    private fun parseRoot(payload: String): JsonElement? {
        val trimmed = payload.trim()
        if (trimmed.isEmpty()) return null
        return runCatching { json.parseToJsonElement(trimmed) }.getOrNull()
    }

    private fun deriveRepo(obj: JsonObject): String? {
        val candidates = listOfNotNull(
            obj.obj("base")?.obj("repo")?.str("full_name"),
            obj.obj("head")?.obj("repo")?.str("full_name"),
            obj.obj("repository")?.str("full_name"),
            obj.obj("head_repository")?.str("full_name"),
            obj.str("repository_url"),
            obj.str("html_url"),
        )
        return candidates.firstNotNullOfOrNull { GitHubRepoSlug.normalize(it) }
    }

    private fun parseLabelNames(element: JsonElement?): List<String> {
        val array = element as? JsonArray ?: return emptyList()
        return array.mapNotNull { item ->
            when (item) {
                is JsonPrimitive -> item.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                is JsonObject -> item.str("name")?.trim()?.takeIf { it.isNotEmpty() }
                else -> null
            }
        }.distinct()
    }

    private fun parseLogins(element: JsonElement?): List<String> {
        val array = element as? JsonArray ?: return emptyList()
        return array.mapNotNull { item ->
            when (item) {
                is JsonPrimitive -> item.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                is JsonObject -> item.str("login")?.trim()?.takeIf { it.isNotEmpty() }
                else -> null
            }
        }.distinct()
    }

    private fun JsonElement?.asString(): String? = (this as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.str(key: String): String? = this[key].asString()
    private fun JsonObject.firstString(vararg keys: String): String? {
        for (key in keys) {
            val value = str(key)
            if (!value.isNullOrBlank()) return value
        }
        return null
    }
    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
    private fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray
    private fun JsonObject.int(key: String): Int? {
        val text = str(key)?.trim() ?: return null
        return text.toIntOrNull() ?: text.toDoubleOrNull()?.toInt()
    }
    private fun JsonObject.long(key: String): Long? {
        val text = str(key)?.trim() ?: return null
        return text.toLongOrNull() ?: text.toDoubleOrNull()?.toLong()
    }
    private fun JsonObject.bool(key: String): Boolean? {
        val text = str(key)?.trim()?.lowercase() ?: return null
        return when (text) {
            "true", "1" -> true
            "false", "0" -> false
            else -> null
        }
    }

    private val SPACE_OR_UNDERSCORE_REGEX = Regex("[\\s_]+")
    private val CRITICAL_PRIORITY_KEYS = setOf("p0", "critical", "urgent", "blocker", "sev0")
    private val HIGH_PRIORITY_KEYS = setOf("p1", "high", "severe", "sev1")
    private val MEDIUM_PRIORITY_KEYS = setOf("p2", "medium", "normal", "moderate", "sev2", "bug")
    private val LOW_PRIORITY_KEYS = setOf("p3", "low", "minor", "trivial", "sev3")
}

// ─────────────────────────────────────────────────────────────────────────────
// Merge-readiness and triage scoring
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Deterministic merge-readiness classifier, triage ranker and repo-health
 * calculator shared by the dashboard, voice brief and tests.
 */
object MergeReadinessScorer {
    private val URGENT_LABELS = setOf("p0", "critical", "urgent", "blocker", "security")
    private val HIGH_LABELS = setOf("p1", "high", "priority:high", "priority: high")

    fun isMine(pr: PullRequestCard, viewerLogin: String): Boolean {
        val viewer = viewerLogin.trim()
        return viewer.isNotEmpty() && pr.author.trim().equals(viewer, ignoreCase = true)
    }

    fun needsMyReview(pr: PullRequestCard, viewerLogin: String): Boolean {
        if (!pr.isOpen || pr.draft) return false
        if (isMine(pr, viewerLogin)) return false
        return pr.reviewStatus == ReviewDecision.REVIEW_REQUIRED
    }

    fun isReadyToMerge(pr: PullRequestCard): Boolean =
        pr.isOpen && !pr.draft && pr.ciStatus.isReady && pr.reviewStatus == ReviewDecision.APPROVED

    /**
     * Classifies an open PR into its [TriageUrgency]. Closed/merged PRs return
     * `null`. Open PRs in the `CHANGES_REQUESTED` tier include ones with an
     * explicit change request as well as PRs blocked on pending checks or an
     * undecided review.
     */
    fun classify(
        pr: PullRequestCard,
        viewerLogin: String = "",
        nowMs: Long = 0L,
    ): TriageUrgency? {
        if (!pr.isOpen) return null
        if (needsMyReview(pr, viewerLogin)) return TriageUrgency.NEEDS_MY_REVIEW
        if (pr.ciStatus.isFailing) return TriageUrgency.CI_FAILED_MINE
        if (isReadyToMerge(pr)) return TriageUrgency.READY_TO_MERGE
        if (pr.reviewStatus == ReviewDecision.CHANGES_REQUESTED) return TriageUrgency.CHANGES_REQUESTED
        if (pr.draft) return TriageUrgency.DRAFT
        return TriageUrgency.CHANGES_REQUESTED
    }

    /** Scores a PR within its urgency tier (stale PRs and P0 labels rank first). */
    fun score(
        pr: PullRequestCard,
        urgency: TriageUrgency,
        viewerLogin: String = "",
        nowMs: Long = 0L,
    ): Int {
        val base = when (urgency) {
            TriageUrgency.NEEDS_MY_REVIEW -> 1_000
            TriageUrgency.CI_FAILED_MINE -> 800
            TriageUrgency.READY_TO_MERGE -> 600
            TriageUrgency.CHANGES_REQUESTED -> 400
            TriageUrgency.DRAFT -> 200
        }
        val staleDays = staleHours(pr, nowMs) / 24L
        val staleBonus = staleDays.coerceIn(0L, 14L).toInt() * 3
        val normalizedLabels = pr.labels.map { it.trim().lowercase() }
        val labelBonus = when {
            normalizedLabels.any { it in URGENT_LABELS } -> 60
            normalizedLabels.any { it in HIGH_LABELS } -> 30
            else -> 0
        }
        val mineBonus = if (isMine(pr, viewerLogin)) 5 else 0
        return base + staleBonus + labelBonus + mineBonus
    }

    /** Builds the urgency-sorted triage queue for all open PRs. */
    fun triage(
        pullRequests: List<PullRequestCard>,
        viewerLogin: String = "",
        nowMs: Long = 0L,
    ): List<TriageItem> {
        return pullRequests.mapNotNull { pr ->
            val urgency = classify(pr, viewerLogin, nowMs) ?: return@mapNotNull null
            val mine = isMine(pr, viewerLogin)
            val hours = staleHours(pr, nowMs)
            TriageItem(
                pullRequest = pr,
                urgency = urgency,
                score = score(pr, urgency, viewerLogin, nowMs),
                isMine = mine,
                hoursSinceUpdate = hours,
                reasons = reasonsFor(pr, urgency, mine, hours),
            )
        }.sortedWith(
            compareBy<TriageItem> { it.urgency.order }
                .thenByDescending { it.score }
                .thenBy { it.pullRequest.updatedAtMs }
                .thenBy { it.pullRequest.repo.lowercase() }
                .thenBy { it.pullRequest.number },
        )
    }

    private fun reasonsFor(
        pr: PullRequestCard,
        urgency: TriageUrgency,
        mine: Boolean,
        hoursSinceUpdate: Long,
    ): List<String> {
        val reasons = mutableListOf<String>()
        when (urgency) {
            TriageUrgency.NEEDS_MY_REVIEW -> reasons += "review-requested"
            TriageUrgency.CI_FAILED_MINE -> reasons += if (mine) "ci-failed-mine" else "ci-failed"
            TriageUrgency.READY_TO_MERGE -> {
                reasons += "ci-green"
                reasons += "approved"
            }
            TriageUrgency.CHANGES_REQUESTED -> {
                if (pr.reviewStatus == ReviewDecision.CHANGES_REQUESTED) {
                    reasons += "changes-requested"
                } else {
                    reasons += "blocked-on-review-or-checks"
                }
            }
            TriageUrgency.DRAFT -> reasons += "draft"
        }
        if (pr.ciStatus.isPending) reasons += "ci-pending"
        if (hoursSinceUpdate >= 72L) reasons += "stale"
        val labels = pr.labels.map { it.trim().lowercase() }
        if (labels.any { it in URGENT_LABELS }) reasons += "urgent-label"
        return reasons
    }

    private fun staleHours(pr: PullRequestCard, nowMs: Long): Long {
        if (nowMs <= 0L || pr.updatedAtMs <= 0L || nowMs <= pr.updatedAtMs) return 0L
        return (nowMs - pr.updatedAtMs) / 3_600_000L
    }

    // ── Repo health ──────────────────────────────────────────────────────────

    fun health(
        pullRequests: List<PullRequestCard>,
        workflowRuns: List<WorkflowRunCard>,
    ): RepoHealth = RepoHealth(
        ciPassRatePct = ciPassRatePct(workflowRuns),
        openPrCount = pullRequests.count { it.isOpen },
        failingWorkflowCount = failingWorkflowCount(workflowRuns),
        medianCiDurationSec = medianCiDurationSec(workflowRuns),
    )

    fun healthByRepo(
        repos: List<String>,
        pullRequests: List<PullRequestCard>,
        workflowRuns: List<WorkflowRunCard>,
    ): Map<String, RepoHealth> {
        val result = LinkedHashMap<String, RepoHealth>()
        for (repo in repos) {
            result[repo] = health(
                pullRequests.filter { it.repo.equals(repo, ignoreCase = true) },
                workflowRuns.filter { it.repo.equals(repo, ignoreCase = true) },
            )
        }
        return result
    }

    /**
     * Pass rate across completed workflow runs (rounded to whole percent).
     * Returns 100 when there are no completed runs.
     */
    fun ciPassRatePct(workflowRuns: List<WorkflowRunCard>): Int {
        val completed = workflowRuns.filter { it.isCompleted && it.normalizedConclusion != null }
        if (completed.isEmpty()) return 100
        val passed = completed.count { it.isPassing }
        return ((passed * 100.0) / completed.size).roundToInt().coerceIn(0, 100)
    }

    /**
     * Counts workflows whose latest run (by start time, then run id) is
     * failing. Earlier failures superseded by a newer run no longer count.
     */
    fun failingWorkflowCount(workflowRuns: List<WorkflowRunCard>): Int {
        val latest = HashMap<String, WorkflowRunCard>()
        for (run in workflowRuns) {
            val workflowKey = run.workflowName.trim().lowercase().ifEmpty { "run-${run.runId}" }
            val key = "${run.repo.trim().lowercase()}|$workflowKey"
            val existing = latest[key]
            if (existing == null ||
                run.startedAtMs > existing.startedAtMs ||
                (run.startedAtMs == existing.startedAtMs && run.runId > existing.runId)
            ) {
                latest[key] = run
            }
        }
        return latest.values.count { it.isFailing }
    }

    /** Median duration of completed CI runs in seconds (0 when none exist). */
    fun medianCiDurationSec(workflowRuns: List<WorkflowRunCard>): Int {
        val durations = workflowRuns
            .filter { it.isCompleted && it.normalizedConclusion != null && it.durationSec >= 0 }
            .map { it.durationSec }
            .sorted()
        if (durations.isEmpty()) return 0
        val middle = durations.size / 2
        if (durations.size % 2 == 1) return durations[middle]
        return ((durations[middle - 1].toLong() + durations[middle].toLong()) / 2.0).roundToInt()
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Voice brief generator (NeuTTS Mini 1)
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Generates a concise 1–2 sentence spoken briefing for NeuTTS Mini 1, for
 * example: `"Blood Aura has 2 pull requests ready to merge and all CI checks
 * are green."` Output is plain speech-friendly text with no markdown.
 */
object GitHubVoiceBrief {
    const val PROJECT_NAME: String = "Blood Aura"
    const val MAX_SENTENCES: Int = 2

    fun buildVoiceSummary(
        pullRequests: List<PullRequestCard>,
        workflowRuns: List<WorkflowRunCard> = emptyList(),
        issues: List<IssueCard> = emptyList(),
        viewerLogin: String = "",
        nowMs: Long = 0L,
        projectName: String = PROJECT_NAME,
    ): String {
        val project = projectName.trim().ifBlank { PROJECT_NAME }
        val openPrs = pullRequests.filter { it.isOpen }
        val triage = MergeReadinessScorer.triage(openPrs, viewerLogin, nowMs)
        val health = MergeReadinessScorer.health(openPrs, workflowRuns)

        val readyCount = triage.count { it.urgency == TriageUrgency.READY_TO_MERGE }
        val needsReviewCount = triage.count { it.urgency == TriageUrgency.NEEDS_MY_REVIEW }
        val changesCount = triage.count { it.urgency == TriageUrgency.CHANGES_REQUESTED }
        val draftCount = triage.count { it.urgency == TriageUrgency.DRAFT }

        val failingPrs = openPrs.count { it.ciStatus.isFailing }
        val failingWorkflows = health.failingWorkflowCount
        val hasCiFailure = failingWorkflows > 0 || failingPrs > 0
        val failurePhrase = when {
            failingWorkflows > 0 -> workflowFailurePhrase(failingWorkflows)
            failingPrs > 0 -> ciFailurePhrase(failingPrs)
            else -> ""
        }
        val pendingPrs = openPrs.count { it.ciStatus.isPending }
        val pendingRuns = workflowRuns.count { it.isPending }
        val pendingCi = pendingPrs > 0 || pendingRuns > 0
        val urgentIssues = issues.count { it.isOpen && it.priority.isUrgent }

        val mentioned = mutableSetOf<String>()
        val first: String = when {
            openPrs.isEmpty() -> {
                when {
                    hasCiFailure -> {
                        mentioned += "failing"
                        "$project has no open pull requests, but $failurePhrase."
                    }
                    else -> {
                        mentioned += "green"
                        "$project has no open pull requests and all CI checks are green."
                    }
                }
            }
            readyCount > 0 -> {
                val readyPhrase = "${prCountPhrase(readyCount)} ready to merge"
                when {
                    hasCiFailure -> {
                        mentioned += "ready"
                        mentioned += "failing"
                        "$project has $readyPhrase, but $failurePhrase."
                    }
                    pendingCi -> {
                        mentioned += "ready"
                        mentioned += "pending"
                        "$project has $readyPhrase while CI checks are still running."
                    }
                    else -> {
                        mentioned += "ready"
                        mentioned += "green"
                        "$project has $readyPhrase and all CI checks are green."
                    }
                }
            }
            needsReviewCount > 0 -> {
                val reviewPhrase = "${prCountPhrase(needsReviewCount)} waiting for your review"
                when {
                    hasCiFailure -> {
                        mentioned += "review"
                        mentioned += "failing"
                        "$project has $reviewPhrase and $failurePhrase."
                    }
                    pendingCi -> {
                        mentioned += "review"
                        mentioned += "pending"
                        "$project has $reviewPhrase while CI checks are still running."
                    }
                    else -> {
                        mentioned += "review"
                        mentioned += "green"
                        "$project has $reviewPhrase and all CI checks are green."
                    }
                }
            }
            hasCiFailure -> {
                mentioned += "failing"
                "$project has ${openPrCountPhrase(openPrs.size)} and $failurePhrase."
            }
            changesCount > 0 -> {
                mentioned += "changes"
                val base = "$project has ${changesPhrase(changesCount)}"
                if (pendingCi) {
                    mentioned += "pending"
                    "$base while CI checks are still running."
                } else {
                    mentioned += "green"
                    "$base and all CI checks are green."
                }
            }
            draftCount > 0 -> {
                mentioned += "drafts"
                val base = "$project has ${draftPhrase(draftCount)} in progress"
                if (pendingCi) {
                    mentioned += "pending"
                    "$base while CI checks are still running."
                } else {
                    mentioned += "green"
                    "$base and all CI checks are green."
                }
            }
            else -> {
                val base = "$project has ${openPrCountPhrase(openPrs.size)}"
                if (pendingCi) {
                    mentioned += "pending"
                    "$base while CI checks are still running."
                } else {
                    mentioned += "green"
                    "$base and all CI checks are green."
                }
            }
        }

        val sentences = mutableListOf(first)
        if (sentences.size < MAX_SENTENCES) {
            val second: String? = when {
                needsReviewCount > 0 && "review" !in mentioned -> {
                    val phrase = if (needsReviewCount == 1) {
                        "1 pull request is waiting for your review"
                    } else {
                        "$needsReviewCount pull requests are waiting for your review"
                    }
                    "$phrase."
                }
                hasCiFailure && "failing" !in mentioned -> {
                    failurePhrase.replaceFirstChar { it.uppercase() } + "."
                }
                changesCount > 0 && "changes" !in mentioned -> {
                    val phrase = changesPhrase(changesCount)
                    phrase.replaceFirstChar { it.uppercase() } + "."
                }
                draftCount > 0 && "drafts" !in mentioned -> {
                    val phrase = if (draftCount == 1) {
                        "1 pull request is still a draft"
                    } else {
                        "$draftCount pull requests are still drafts"
                    }
                    "$phrase."
                }
                pendingCi && "pending" !in mentioned -> "CI checks are still running."
                urgentIssues > 0 -> {
                    if (urgentIssues == 1) {
                        "1 urgent issue needs attention."
                    } else {
                        "$urgentIssues urgent issues need attention."
                    }
                }
                else -> null
            }
            if (!second.isNullOrBlank()) sentences += second
        }
        // If the second slot was taken by something less important, urgent issues
        // still deserve a mention only when sentence one had no call to action.
        return sentences.take(MAX_SENTENCES).joinToString(" ")
    }

    private fun prCountPhrase(count: Int): String =
        if (count == 1) "1 pull request" else "$count pull requests"

    private fun openPrCountPhrase(count: Int): String =
        if (count == 1) "1 open pull request" else "$count open pull requests"

    private fun workflowFailurePhrase(count: Int): String =
        if (count == 1) "1 workflow is failing" else "$count workflows are failing"

    private fun ciFailurePhrase(count: Int): String =
        if (count == 1) "1 CI check is failing" else "$count CI checks are failing"

    private fun changesPhrase(count: Int): String =
        if (count == 1) "1 pull request awaiting changes" else "$count pull requests awaiting changes"

    private fun draftPhrase(count: Int): String =
        if (count == 1) "1 draft pull request" else "$count draft pull requests"
}

// ─────────────────────────────────────────────────────────────────────────────
// Spatial dashboard controller
// ─────────────────────────────────────────────────────────────────────────────

/**
 * State controller for the GitHub Live PR, CI Workflow & Issue Spatial Dev
 * Dashboard.
 *
 * The dashboard owns a multi-repo watchlist, ingests raw GitHub REST JSON
 * payloads, recomputes triage/health/voice brief on every mutation, exposes
 * immutable [StateFlow] state, and emits diff-panel and refresh intents.
 * It performs no network I/O and stores no credentials.
 */
class GitHubSpatialDashboard(
    viewerLogin: String = "",
    initialWatchlist: List<String> = emptyList(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    initialPollIntervalMs: Long = DEFAULT_GITHUB_POLL_INTERVAL_MS,
    initialPollingEnabled: Boolean = false,
    private val onDiffPanelLaunch: (DiffPanelIntent) -> Unit = {},
    private val onRefreshRequested: (GitHubRefreshRequest) -> Unit = {},
) {
    private val lock = Any()
    private var diffIntentSequence: Long = 0L
    private val _state: MutableStateFlow<GitHubDashboardState>

    val state: StateFlow<GitHubDashboardState> get() = _state
    val current: GitHubDashboardState get() = _state.value
    val watchedRepos: List<String> get() = _state.value.watchedRepos

    init {
        val now = clock()
        val interval = clampPollInterval(initialPollIntervalMs)
        val repos = normalizeWatchlist(initialWatchlist)
        val base = GitHubDashboardState(
            viewerLogin = viewerLogin.trim(),
            watchedRepos = repos,
            pollIntervalMs = interval,
            pollingEnabled = initialPollingEnabled,
            nextPollAtMs = if (initialPollingEnabled) now + interval else 0L,
            updatedAtMs = now,
        )
        _state = MutableStateFlow(derive(base, now))
    }

    // ── State mutation plumbing ──────────────────────────────────────────────

    private fun derive(source: GitHubDashboardState, now: Long): GitHubDashboardState {
        val triage = MergeReadinessScorer.triage(source.pullRequests, source.viewerLogin, now)
        val health = MergeReadinessScorer.health(source.pullRequests, source.workflowRuns)
        val repoHealth = MergeReadinessScorer.healthByRepo(
            source.watchedRepos,
            source.pullRequests,
            source.workflowRuns,
        )
        val voice = GitHubVoiceBrief.buildVoiceSummary(
            pullRequests = source.pullRequests,
            workflowRuns = source.workflowRuns,
            issues = source.issues,
            viewerLogin = source.viewerLogin,
            nowMs = now,
        )
        return source.copy(
            triage = triage,
            health = health,
            repoHealth = repoHealth,
            voiceSummary = voice,
            updatedAtMs = now,
        )
    }

    private fun commit(
        now: Long = clock(),
        transform: (GitHubDashboardState, Long) -> GitHubDashboardState,
    ): GitHubDashboardState {
        return synchronized(lock) {
            val currentState = _state.value
            val changed = transform(currentState, now)
            if (changed == currentState) return currentState
            val next = derive(changed, now).copy(revision = currentState.revision + 1)
            _state.value = next
            next
        }
    }

    private fun normalizeWatchlist(candidates: List<String>): List<String> {
        val result = mutableListOf<String>()
        for (raw in candidates) {
            val slug = GitHubRepoSlug.normalize(raw) ?: continue
            if (result.none { it.equals(slug, ignoreCase = true) }) result += slug
        }
        return result
    }

    private fun clampPollInterval(intervalMs: Long): Long =
        intervalMs.coerceIn(MIN_GITHUB_POLL_INTERVAL_MS, MAX_GITHUB_POLL_INTERVAL_MS)

    private fun canonicalRepo(current: GitHubDashboardState, slug: String): String =
        current.watchedRepos.firstOrNull { it.equals(slug, ignoreCase = true) } ?: slug

    private fun <T> replaceRepoItems(
        items: List<T>,
        repo: String,
        repoOf: (T) -> String,
        replacement: List<T>,
    ): List<T> {
        val kept = items.filterNot { repoOf(it).equals(repo, ignoreCase = true) }
        return kept + replacement
    }

    // ── Multi-repo watchlist ────────────────────────────────────────────────

    /** Adds a repo to the watchlist. Returns false for invalid or duplicate slugs. */
    fun watchRepo(repo: String): Boolean {
        val slug = GitHubRepoSlug.normalize(repo) ?: return false
        var added = false
        commit { current, _ ->
            if (current.watchedRepos.any { it.equals(slug, ignoreCase = true) }) {
                current
            } else {
                added = true
                current.copy(watchedRepos = current.watchedRepos + slug)
            }
        }
        return added
    }

    fun addRepo(repo: String): Boolean = watchRepo(repo)

    /** Removes a repo and prunes its PRs, workflows, issues and repo filter. */
    fun unwatchRepo(repo: String): Boolean {
        val slug = GitHubRepoSlug.normalize(repo) ?: return false
        var removed = false
        commit { current, _ ->
            val existing = current.watchedRepos.firstOrNull { it.equals(slug, ignoreCase = true) }
                ?: return@commit current
            removed = true
            val filter = current.filter
            current.copy(
                watchedRepos = current.watchedRepos.filterNot { it.equals(existing, ignoreCase = true) },
                pullRequests = current.pullRequests.filterNot { it.repo.equals(existing, ignoreCase = true) },
                workflowRuns = current.workflowRuns.filterNot { it.repo.equals(existing, ignoreCase = true) },
                issues = current.issues.filterNot { it.repo.equals(existing, ignoreCase = true) },
                filter = if (filter.repo != null && filter.repo.equals(existing, ignoreCase = true)) {
                    filter.copy(repo = null)
                } else {
                    filter
                },
            )
        }
        return removed
    }

    fun removeRepo(repo: String): Boolean = unwatchRepo(repo)

    /** Replaces the watchlist, normalizing/deduping and pruning data of removed repos. */
    fun setWatchlist(repos: List<String>): List<String> {
        val normalized = normalizeWatchlist(repos)
        commit { current, _ ->
            val removed = current.watchedRepos.filter { old ->
                normalized.none { it.equals(old, ignoreCase = true) }
            }
            if (current.watchedRepos == normalized && removed.isEmpty()) {
                current
            } else {
                val filterRepo = current.filter.repo
                val activeFilterRepo = filterRepo?.takeIf { repo ->
                    normalized.any { it.equals(repo, ignoreCase = true) }
                }
                current.copy(
                    watchedRepos = normalized,
                    pullRequests = current.pullRequests.filterNot { pr ->
                        removed.any { it.equals(pr.repo, ignoreCase = true) }
                    },
                    workflowRuns = current.workflowRuns.filterNot { run ->
                        removed.any { it.equals(run.repo, ignoreCase = true) }
                    },
                    issues = current.issues.filterNot { issue ->
                        removed.any { it.equals(issue.repo, ignoreCase = true) }
                    },
                    filter = if (activeFilterRepo == null && filterRepo != null) {
                        current.filter.copy(repo = null)
                    } else {
                        current.filter
                    },
                )
            }
        }
        return _state.value.watchedRepos
    }

    // ── Payload ingestion ───────────────────────────────────────────────────

    /**
     * Parses a `/pulls` payload and replaces the pull requests stored for
     * [repo] (auto-watching it when needed). Returns the parsed cards.
     */
    fun ingestPullRequests(
        repo: String,
        payload: String,
        checksByNumber: Map<Int, String> = emptyMap(),
        reviewsByNumber: Map<Int, String> = emptyMap(),
    ): List<PullRequestCard> {
        if (!GitHubApiParser.isValidJson(payload)) return emptyList()
        val parsed = GitHubApiParser.parsePullRequests(
            payload = payload,
            repo = repo,
            checksByNumber = checksByNumber,
            reviewsByNumber = reviewsByNumber,
        )
        val baseSlug = GitHubRepoSlug.normalize(repo)
            ?: parsed.firstOrNull()?.let { GitHubRepoSlug.normalize(it.repo) }
            ?: return emptyList()
        var applied: List<PullRequestCard> = emptyList()
        commit { current, _ ->
            val canonical = canonicalRepo(current, baseSlug)
            applied = parsed.map { it.copy(repo = canonical) }
            val watched = if (current.watchedRepos.any { it.equals(canonical, ignoreCase = true) }) {
                current.watchedRepos
            } else {
                current.watchedRepos + canonical
            }
            current.copy(
                watchedRepos = watched,
                pullRequests = replaceRepoItems(
                    current.pullRequests,
                    canonical,
                    { it.repo },
                    applied,
                ),
            )
        }
        return applied
    }

    /** Parses an `/actions/runs` payload and replaces workflow runs for [repo]. */
    fun ingestWorkflowRuns(repo: String, payload: String): List<WorkflowRunCard> {
        if (!GitHubApiParser.isValidJson(payload)) return emptyList()
        val parsed = GitHubApiParser.parseWorkflowRuns(payload, repo)
        val baseSlug = GitHubRepoSlug.normalize(repo)
            ?: parsed.firstOrNull()?.let { GitHubRepoSlug.normalize(it.repo) }
            ?: return emptyList()
        var applied: List<WorkflowRunCard> = emptyList()
        commit { current, _ ->
            val canonical = canonicalRepo(current, baseSlug)
            applied = parsed.map { it.copy(repo = canonical) }
            val watched = if (current.watchedRepos.any { it.equals(canonical, ignoreCase = true) }) {
                current.watchedRepos
            } else {
                current.watchedRepos + canonical
            }
            current.copy(
                watchedRepos = watched,
                workflowRuns = replaceRepoItems(
                    current.workflowRuns,
                    canonical,
                    { it.repo },
                    applied,
                ),
            )
        }
        return applied
    }

    /** Parses an `/issues` payload (skipping PR entries) and replaces issues for [repo]. */
    fun ingestIssues(repo: String, payload: String): List<IssueCard> {
        if (!GitHubApiParser.isValidJson(payload)) return emptyList()
        val parsed = GitHubApiParser.parseIssues(payload, repo)
        val baseSlug = GitHubRepoSlug.normalize(repo)
            ?: parsed.firstOrNull()?.let { GitHubRepoSlug.normalize(it.repo) }
            ?: return emptyList()
        var applied: List<IssueCard> = emptyList()
        commit { current, _ ->
            val canonical = canonicalRepo(current, baseSlug)
            applied = parsed.map { it.copy(repo = canonical) }
            val watched = if (current.watchedRepos.any { it.equals(canonical, ignoreCase = true) }) {
                current.watchedRepos
            } else {
                current.watchedRepos + canonical
            }
            current.copy(
                watchedRepos = watched,
                issues = replaceRepoItems(
                    current.issues,
                    canonical,
                    { it.repo },
                    applied,
                ),
            )
        }
        return applied
    }

    /** Convenience alias for [ingestPullRequests]. */
    fun applyPullRequestsJson(
        repo: String,
        payload: String,
        checksByNumber: Map<Int, String> = emptyMap(),
        reviewsByNumber: Map<Int, String> = emptyMap(),
    ): List<PullRequestCard> = ingestPullRequests(repo, payload, checksByNumber, reviewsByNumber)

    /** Convenience alias for [ingestWorkflowRuns]. */
    fun applyWorkflowRunsJson(repo: String, payload: String): List<WorkflowRunCard> =
        ingestWorkflowRuns(repo, payload)

    /** Convenience alias for [ingestIssues]. */
    fun applyIssuesJson(repo: String, payload: String): List<IssueCard> =
        ingestIssues(repo, payload)

    /** Ingests any combination of repository payloads in one state mutation. */
    fun ingestRepoSnapshot(
        repo: String,
        pullsPayload: String? = null,
        workflowRunsPayload: String? = null,
        issuesPayload: String? = null,
        checksByNumber: Map<Int, String> = emptyMap(),
        reviewsByNumber: Map<Int, String> = emptyMap(),
    ): GitHubDashboardState {
        val slug = GitHubRepoSlug.normalize(repo) ?: return _state.value
        val pulls = pullsPayload?.takeIf { GitHubApiParser.isValidJson(it) }?.let {
            GitHubApiParser.parsePullRequests(it, slug, checksByNumber, reviewsByNumber)
        }
        val runs = workflowRunsPayload?.takeIf { GitHubApiParser.isValidJson(it) }?.let {
            GitHubApiParser.parseWorkflowRuns(it, slug)
        }
        val parsedIssues = issuesPayload?.takeIf { GitHubApiParser.isValidJson(it) }?.let {
            GitHubApiParser.parseIssues(it, slug)
        }
        commit { current, _ ->
            val canonical = canonicalRepo(current, slug)
            val watched = if (current.watchedRepos.any { it.equals(canonical, ignoreCase = true) }) {
                current.watchedRepos
            } else {
                current.watchedRepos + canonical
            }
            var prs = current.pullRequests
            if (pulls != null) {
                prs = replaceRepoItems(prs, canonical, { it.repo }, pulls.map { it.copy(repo = canonical) })
            }
            var workflowRuns = current.workflowRuns
            if (runs != null) {
                workflowRuns = replaceRepoItems(
                    workflowRuns,
                    canonical,
                    { it.repo },
                    runs.map { it.copy(repo = canonical) },
                )
            }
            var issues = current.issues
            if (parsedIssues != null) {
                issues = replaceRepoItems(
                    issues,
                    canonical,
                    { it.repo },
                    parsedIssues.map { it.copy(repo = canonical) },
                )
            }
            current.copy(
                watchedRepos = watched,
                pullRequests = prs,
                workflowRuns = workflowRuns,
                issues = issues,
            )
        }
        return _state.value
    }

    /** Replaces PRs for [repo] from already-parsed cards and returns the new state. */
    fun applyPullRequests(repo: String, pullRequests: List<PullRequestCard>): GitHubDashboardState {
        val slug = GitHubRepoSlug.normalize(repo) ?: return _state.value
        commit { current, _ ->
            val canonical = canonicalRepo(current, slug)
            val watched = if (current.watchedRepos.any { it.equals(canonical, ignoreCase = true) }) {
                current.watchedRepos
            } else {
                current.watchedRepos + canonical
            }
            current.copy(
                watchedRepos = watched,
                pullRequests = replaceRepoItems(
                    current.pullRequests,
                    canonical,
                    { it.repo },
                    pullRequests.map { it.copy(repo = canonical) },
                ),
            )
        }
        return _state.value
    }

    /** Replaces workflow runs for [repo] from already-parsed cards. */
    fun applyWorkflowRuns(repo: String, workflowRuns: List<WorkflowRunCard>): GitHubDashboardState {
        val slug = GitHubRepoSlug.normalize(repo) ?: return _state.value
        commit { current, _ ->
            val canonical = canonicalRepo(current, slug)
            val watched = if (current.watchedRepos.any { it.equals(canonical, ignoreCase = true) }) {
                current.watchedRepos
            } else {
                current.watchedRepos + canonical
            }
            current.copy(
                watchedRepos = watched,
                workflowRuns = replaceRepoItems(
                    current.workflowRuns,
                    canonical,
                    { it.repo },
                    workflowRuns.map { it.copy(repo = canonical) },
                ),
            )
        }
        return _state.value
    }

    /** Replaces issues for [repo] from already-parsed cards. */
    fun applyIssues(repo: String, issues: List<IssueCard>): GitHubDashboardState {
        val slug = GitHubRepoSlug.normalize(repo) ?: return _state.value
        commit { current, _ ->
            val canonical = canonicalRepo(current, slug)
            val watched = if (current.watchedRepos.any { it.equals(canonical, ignoreCase = true) }) {
                current.watchedRepos
            } else {
                current.watchedRepos + canonical
            }
            current.copy(
                watchedRepos = watched,
                issues = replaceRepoItems(
                    current.issues,
                    canonical,
                    { it.repo },
                    issues.map { it.copy(repo = canonical) },
                ),
            )
        }
        return _state.value
    }

    // ── Filters and lenses ──────────────────────────────────────────────────

    fun setFilter(filter: DashboardFilter): GitHubDashboardState =
        commit { current, _ -> current.copy(filter = sanitizeFilter(filter)) }

    fun updateFilter(transform: (DashboardFilter) -> DashboardFilter): GitHubDashboardState =
        commit { current, _ -> current.copy(filter = sanitizeFilter(transform(current.filter))) }

    fun clearFilters(): GitHubDashboardState =
        commit { current, _ ->
            if (current.filter.isDefault) current else current.copy(filter = DashboardFilter())
        }

    fun setLens(lens: DashboardLens): GitHubDashboardState =
        commit { current, _ -> if (current.lens == lens) current else current.copy(lens = lens) }

    fun selectRepo(repo: String?): GitHubDashboardState =
        updateFilter { it.copy(repo = repo?.let { raw -> GitHubRepoSlug.normalize(raw) ?: raw.trim() }) }

    fun setSearchQuery(query: String): GitHubDashboardState =
        updateFilter { it.copy(query = query) }

    fun setUrgencyFilter(urgency: TriageUrgency?): GitHubDashboardState =
        updateFilter { it.copy(urgency = urgency) }

    fun setCiFilter(status: CiCheckStatus?): GitHubDashboardState =
        updateFilter { it.copy(ciStatus = status) }

    fun setReviewFilter(decision: ReviewDecision?): GitHubDashboardState =
        updateFilter { it.copy(reviewStatus = decision) }

    fun setLabelFilter(label: String?): GitHubDashboardState =
        updateFilter { it.copy(label = label) }

    fun setOnlyMine(enabled: Boolean): GitHubDashboardState =
        updateFilter { it.copy(onlyMine = enabled) }

    private fun sanitizeFilter(filter: DashboardFilter): DashboardFilter {
        val repo = filter.repo?.trim()?.takeIf { it.isNotEmpty() }?.let {
            GitHubRepoSlug.normalize(it) ?: it
        }
        val label = filter.label?.trim()?.takeIf { it.isNotEmpty() }
        return filter.copy(
            repo = repo,
            query = filter.query.trim(),
            label = label,
        )
    }

    /** Pull requests after applying the current filter, lens and urgency sort. */
    fun visiblePullRequests(nowMs: Long = clock()): List<PullRequestCard> {
        val state = _state.value
        val viewer = state.viewerLogin.trim()
        val filter = state.filter
        val triageByKey = MergeReadinessScorer.triage(state.pullRequests, viewer, nowMs)
            .associateBy { prKey(it.pullRequest) }

        return state.pullRequests.filter { pr ->
            val urgency = triageByKey[prKey(pr)]?.urgency
                ?: MergeReadinessScorer.classify(pr, viewer, nowMs)
            if (!filter.includeClosed && !pr.isOpen) return@filter false
            if (!filter.includeDrafts && pr.draft) return@filter false
            if (filter.repo != null && !pr.repo.equals(filter.repo, ignoreCase = true)) return@filter false
            if (filter.urgency != null && urgency != filter.urgency) return@filter false
            if (filter.ciStatus != null && pr.ciStatus != filter.ciStatus) return@filter false
            if (filter.reviewStatus != null && pr.reviewStatus != filter.reviewStatus) return@filter false
            if (filter.label != null && pr.labels.none { it.equals(filter.label, ignoreCase = true) }) {
                return@filter false
            }
            if (filter.onlyMine) {
                if (viewer.isEmpty() || !pr.author.equals(viewer, ignoreCase = true)) return@filter false
            }
            if (filter.query.isNotEmpty() && !prMatchesQuery(pr, filter.query)) return@filter false
            when (state.lens) {
                DashboardLens.ALL -> Unit
                DashboardLens.NEEDS_MY_REVIEW -> if (urgency != TriageUrgency.NEEDS_MY_REVIEW) return@filter false
                DashboardLens.READY_TO_MERGE -> if (urgency != TriageUrgency.READY_TO_MERGE) return@filter false
                DashboardLens.CI_FAILING -> if (!pr.ciStatus.isFailing && urgency != TriageUrgency.CI_FAILED_MINE) {
                    return@filter false
                }
                DashboardLens.MINE -> {
                    if (viewer.isEmpty() || !pr.author.equals(viewer, ignoreCase = true)) return@filter false
                }
                DashboardLens.DRAFTS -> if (!pr.draft) return@filter false
            }
            true
        }.sortedWith(Comparator { a, b ->
            val openA = if (a.isOpen) 0 else 1
            val openB = if (b.isOpen) 0 else 1
            if (openA != openB) return@Comparator openA.compareTo(openB)
            val itemA = triageByKey[prKey(a)]
            val itemB = triageByKey[prKey(b)]
            val rankA = itemA?.urgency?.order ?: Int.MAX_VALUE
            val rankB = itemB?.urgency?.order ?: Int.MAX_VALUE
            if (rankA != rankB) return@Comparator rankA.compareTo(rankB)
            val scoreA = itemA?.score ?: 0
            val scoreB = itemB?.score ?: 0
            if (scoreA != scoreB) return@Comparator scoreB.compareTo(scoreA)
            if (a.updatedAtMs != b.updatedAtMs) return@Comparator b.updatedAtMs.compareTo(a.updatedAtMs)
            val repoCmp = a.repo.compareTo(b.repo, ignoreCase = true)
            if (repoCmp != 0) return@Comparator repoCmp
            a.number.compareTo(b.number)
        })
    }

    /** Workflow runs filtered by repo filter and query, newest first. */
    fun visibleWorkflowRuns(query: String = ""): List<WorkflowRunCard> {
        val state = _state.value
        val repoFilter = state.filter.repo
        val text = (if (query.isNotBlank()) query else state.filter.query).trim().lowercase()
        return state.workflowRuns.filter { run ->
            val repoOk = repoFilter == null || run.repo.equals(repoFilter, ignoreCase = true)
            val queryOk = text.isEmpty() ||
                run.workflowName.lowercase().contains(text) ||
                run.branch.lowercase().contains(text) ||
                run.headSha.lowercase().contains(text) ||
                run.status.lowercase().contains(text) ||
                (run.normalizedConclusion?.contains(text) == true) ||
                run.repo.lowercase().contains(text)
            repoOk && queryOk
        }.sortedWith(
            compareByDescending<WorkflowRunCard> { it.startedAtMs }.thenByDescending { it.runId },
        )
    }

    /** Issues filtered by repo/query/label, open unless `includeClosed`, priority sorted. */
    fun visibleIssues(): List<IssueCard> {
        val state = _state.value
        val filter = state.filter
        val viewer = state.viewerLogin.trim()
        return state.issues.filter { issue ->
            if (filter.repo != null && !issue.repo.equals(filter.repo, ignoreCase = true)) return@filter false
            if (!filter.includeClosed && !issue.isOpen) return@filter false
            if (filter.label != null && issue.labels.none { it.equals(filter.label, ignoreCase = true) }) {
                return@filter false
            }
            if (filter.onlyMine) {
                if (viewer.isEmpty()) return@filter false
                val mine = issue.author.equals(viewer, ignoreCase = true) ||
                    issue.assignees.any { it.equals(viewer, ignoreCase = true) }
                if (!mine) return@filter false
            }
            if (filter.query.isNotEmpty() && !issueMatchesQuery(issue, filter.query)) return@filter false
            true
        }.sortedWith(
            compareBy<IssueCard> { it.priority.severity }
                .thenByDescending { it.updatedAtMs }
                .thenBy { it.repo.lowercase() }
                .thenBy { it.number },
        )
    }

    private fun prKey(pr: PullRequestCard): Pair<String, Int> = pr.repo.lowercase() to pr.number

    private fun prMatchesQuery(pr: PullRequestCard, rawQuery: String): Boolean {
        val query = rawQuery.trim().lowercase()
        if (query.isEmpty()) return true
        val numberToken = query.removePrefix("#")
        return pr.title.lowercase().contains(query) ||
            pr.author.lowercase().contains(query) ||
            pr.repo.lowercase().contains(query) ||
            pr.labels.any { it.lowercase().contains(query) } ||
            pr.number.toString() == numberToken ||
            "#${pr.number}" == query ||
            pr.state.lowercase().contains(query) ||
            pr.ciStatus.name.lowercase().replace('_', ' ').contains(query) ||
            pr.reviewStatus.name.lowercase().replace('_', ' ').contains(query)
    }

    private fun issueMatchesQuery(issue: IssueCard, rawQuery: String): Boolean {
        val query = rawQuery.trim().lowercase()
        if (query.isEmpty()) return true
        val numberToken = query.removePrefix("#")
        return issue.title.lowercase().contains(query) ||
            issue.author.lowercase().contains(query) ||
            issue.repo.lowercase().contains(query) ||
            issue.assignees.any { it.lowercase().contains(query) } ||
            issue.labels.any { it.lowercase().contains(query) } ||
            issue.number.toString() == numberToken ||
            "#${issue.number}" == query ||
            issue.priority.name.lowercase().contains(query) ||
            issue.state.lowercase().contains(query)
    }

    // ── Derived accessors ───────────────────────────────────────────────────

    fun triageQueue(): List<TriageItem> = _state.value.triage

    fun healthForRepo(repo: String): RepoHealth? {
        val slug = GitHubRepoSlug.normalize(repo)
        val state = _state.value
        return state.repoHealth.entries.firstOrNull { (key, _) ->
            GitHubRepoSlug.sameRepo(key, slug)
        }?.value
    }

    fun buildVoiceSummary(): String = _state.value.voiceSummary

    // ── Diff-panel launch intents ───────────────────────────────────────────

    /**
     * Creates a diff-panel launch intent for a PR and stores it in
     * [GitHubDashboardState.pendingDiffPanelIntent] for consumption on the
     * next frame. Invokes the launch callback with the same intent.
     */
    fun openDiffPanel(
        repo: String,
        prNumber: Int,
        source: String = "dashboard",
    ): DiffPanelIntent? {
        val slug = GitHubRepoSlug.normalize(repo) ?: return null
        if (prNumber <= 0) return null
        val now = clock()
        var created: DiffPanelIntent? = null
        synchronized(lock) {
            val currentState = _state.value
            val card = currentState.pullRequests.firstOrNull {
                it.number == prNumber && it.repo.equals(slug, ignoreCase = true)
            }
            val canonical = card?.repo ?: canonicalRepo(currentState, slug)
            val sequence = ++diffIntentSequence
            val intent = DiffPanelIntent(
                id = "diff-${canonical.replace('/', '-')}-$prNumber-$sequence",
                repo = canonical,
                prNumber = prNumber,
                title = card?.title?.takeIf { it.isNotBlank() } ?: "$canonical #$prNumber",
                author = card?.author.orEmpty(),
                diffUrl = "${GitHubApiParser.WEB_BASE_URL}/$canonical/pull/$prNumber.diff",
                filesUrl = "${GitHubApiParser.WEB_BASE_URL}/$canonical/pull/$prNumber/files",
                additions = card?.additions ?: 0,
                deletions = card?.deletions ?: 0,
                changedFiles = card?.changedFiles ?: 0,
                createdAtMs = now,
                source = source.trim().ifEmpty { "dashboard" },
            )
            val changed = currentState.copy(
                pendingDiffPanelIntent = intent,
                lastDiffPanelIntent = intent,
            )
            _state.value = derive(changed, now).copy(revision = currentState.revision + 1)
            created = intent
        }
        val intent = created ?: return null
        onDiffPanelLaunch(intent)
        return intent
    }

    fun openDiffPanel(card: PullRequestCard, source: String = "dashboard"): DiffPanelIntent? =
        openDiffPanel(card.repo, card.number, source)

    fun requestDiffPanel(repo: String, prNumber: Int, source: String = "dashboard"): DiffPanelIntent? =
        openDiffPanel(repo, prNumber, source)

    /** Consumes and clears the pending diff-panel intent, returning it. */
    fun consumeDiffPanelIntent(): DiffPanelIntent? {
        val now = clock()
        var consumed: DiffPanelIntent? = null
        synchronized(lock) {
            val currentState = _state.value
            val pending = currentState.pendingDiffPanelIntent ?: return null
            consumed = pending
            val changed = currentState.copy(pendingDiffPanelIntent = null)
            _state.value = derive(changed, now).copy(revision = currentState.revision + 1)
        }
        return consumed
    }

    /** Dismisses the pending diff-panel intent; true when one was pending. */
    fun dismissDiffPanelIntent(): Boolean = consumeDiffPanelIntent() != null

    // ── Refresh and polling ─────────────────────────────────────────────────

    /**
     * Starts a refresh if one is not already in flight and the watchlist is
     * non-empty. Emits a [GitHubRefreshRequest] to the callback.
     */
    fun beginRefresh(trigger: RefreshTrigger = RefreshTrigger.MANUAL): GitHubRefreshRequest? =
        beginRefreshAt(clock(), trigger)

    private fun beginRefreshAt(nowMs: Long, trigger: RefreshTrigger): GitHubRefreshRequest? {
        var request: GitHubRefreshRequest? = null
        commit(nowMs) { current, _ ->
            if (current.isRefreshing || current.watchedRepos.isEmpty()) return@commit current
            request = GitHubRefreshRequest(
                repos = current.watchedRepos.toList(),
                trigger = trigger,
                requestedAtMs = nowMs,
            )
            current.copy(
                isRefreshing = true,
                refreshTrigger = trigger,
                refreshRequestedAtMs = nowMs,
                lastRefreshError = null,
            )
        }
        val emitted = request ?: return null
        onRefreshRequested(emitted)
        return emitted
    }

    fun requestRefresh(trigger: RefreshTrigger = RefreshTrigger.MANUAL): GitHubRefreshRequest? =
        beginRefresh(trigger)

    fun startRefresh(): GitHubRefreshRequest? = beginRefresh(RefreshTrigger.MANUAL)

    /** Marks the active refresh successful and schedules the next poll. */
    fun completeRefresh(nowMs: Long = clock()): Boolean {
        var completed = false
        commit(nowMs) { current, _ ->
            if (!current.isRefreshing) return@commit current
            completed = true
            current.copy(
                isRefreshing = false,
                refreshTrigger = null,
                lastRefreshedAtMs = nowMs,
                lastRefreshError = null,
                refreshCount = current.refreshCount + 1,
                nextPollAtMs = if (current.pollingEnabled) nowMs + current.pollIntervalMs else 0L,
            )
        }
        return completed
    }

    /** Marks the active refresh failed, keeping the previous success timestamp. */
    fun failRefresh(
        message: String = "GitHub refresh failed",
        nowMs: Long = clock(),
    ): Boolean {
        var failed = false
        commit(nowMs) { current, _ ->
            if (!current.isRefreshing) return@commit current
            failed = true
            current.copy(
                isRefreshing = false,
                refreshTrigger = null,
                lastRefreshError = message.trim().ifEmpty { "GitHub refresh failed" },
                failedRefreshCount = current.failedRefreshCount + 1,
                nextPollAtMs = if (current.pollingEnabled) nowMs + current.pollIntervalMs else 0L,
            )
        }
        return failed
    }

    fun dismissRefreshError(): GitHubDashboardState {
        val now = clock()
        return commit(now) { current, _ ->
            if (current.lastRefreshError == null) current else current.copy(lastRefreshError = null)
        }
    }

    fun setPollingEnabled(enabled: Boolean, nowMs: Long = clock()): GitHubDashboardState =
        commit(nowMs) { current, _ ->
            if (current.pollingEnabled == enabled) {
                current
            } else {
                current.copy(
                    pollingEnabled = enabled,
                    nextPollAtMs = if (enabled) nowMs + current.pollIntervalMs else 0L,
                )
            }
        }

    fun setPollIntervalMs(intervalMs: Long, nowMs: Long = clock()): GitHubDashboardState {
        val clamped = clampPollInterval(intervalMs)
        return commit(nowMs) { current, _ ->
            if (current.pollIntervalMs == clamped) {
                current
            } else {
                current.copy(
                    pollIntervalMs = clamped,
                    nextPollAtMs = if (current.pollingEnabled) nowMs + clamped else 0L,
                )
            }
        }
    }

    fun updatePollInterval(intervalMs: Long, nowMs: Long = clock()): GitHubDashboardState =
        setPollIntervalMs(intervalMs, nowMs)

    /**
     * Advances the polling clock. When polling is enabled and the scheduled
     * time has arrived, begins a [RefreshTrigger.POLL] refresh and returns true.
     */
    fun tick(nowMs: Long = clock()): Boolean {
        val snapshot = _state.value
        if (!snapshot.pollingEnabled || snapshot.isRefreshing) return false
        if (snapshot.watchedRepos.isEmpty()) return false
        if (snapshot.nextPollAtMs <= 0L || nowMs < snapshot.nextPollAtMs) return false
        return beginRefreshAt(nowMs, RefreshTrigger.POLL) != null
    }

    companion object {
        const val DEFAULT_POLL_INTERVAL_MS: Long = DEFAULT_GITHUB_POLL_INTERVAL_MS
        const val MIN_POLL_INTERVAL_MS: Long = MIN_GITHUB_POLL_INTERVAL_MS
        const val MAX_POLL_INTERVAL_MS: Long = MAX_GITHUB_POLL_INTERVAL_MS
    }
}
