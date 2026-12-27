package com.bloodaura.workspace.devtools

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class GitHubSpatialDashboardTest {

    private companion object {
        const val REPO = "nearbycoder/blood-aura"
        const val OTHER_REPO = "nearbycoder/aura-xr-engine"
        const val VIEWER = "nearbycoder"
        const val NOW = 1_800_000_000_000L
        const val HOUR_MS = 3_600_000L
    }

    // ── Test builders ────────────────────────────────────────────────────────

    private fun pr(
        number: Int = 1,
        repo: String = REPO,
        title: String = "Pull request $number",
        author: String = "alice",
        draft: Boolean = false,
        state: String = "open",
        ci: CiCheckStatus = CiCheckStatus.SUCCESS,
        review: ReviewDecision = ReviewDecision.APPROVED,
        additions: Int = 12,
        deletions: Int = 3,
        changedFiles: Int = 2,
        updatedAtMs: Long = NOW - HOUR_MS,
        labels: List<String> = emptyList(),
        url: String = "https://github.com/$repo/pull/$number",
    ): PullRequestCard = PullRequestCard(
        number = number,
        repo = repo,
        title = title,
        author = author,
        draft = draft,
        state = state,
        ciStatus = ci,
        reviewStatus = review,
        additions = additions,
        deletions = deletions,
        changedFiles = changedFiles,
        updatedAtMs = updatedAtMs,
        labels = labels,
        url = url,
    )

    private fun run(
        runId: Long = 1L,
        repo: String = REPO,
        workflowName: String = "Android CI",
        branch: String = "main",
        headSha: String = "abc1234def5678",
        status: String = "completed",
        conclusion: String? = "success",
        durationSec: Int = 120,
        startedAtMs: Long = NOW - 600_000L,
    ): WorkflowRunCard = WorkflowRunCard(
        runId = runId,
        repo = repo,
        workflowName = workflowName,
        branch = branch,
        headSha = headSha,
        status = status,
        conclusion = conclusion,
        durationSec = durationSec,
        startedAtMs = startedAtMs,
    )

    private fun issue(
        number: Int = 1,
        repo: String = REPO,
        title: String = "Issue $number",
        author: String = "alice",
        assignees: List<String> = emptyList(),
        labels: List<String> = emptyList(),
        priority: IssuePriority = IssuePriority.MEDIUM,
        state: String = "open",
        updatedAtMs: Long = NOW - HOUR_MS,
    ): IssueCard = IssueCard(
        number = number,
        repo = repo,
        title = title,
        author = author,
        assignees = assignees,
        labels = labels,
        priority = priority,
        state = state,
        updatedAtMs = updatedAtMs,
    )

    private fun dashboard(
        clock: () -> Long = { NOW },
        viewerLogin: String = VIEWER,
        initialWatchlist: List<String> = emptyList(),
        initialPollIntervalMs: Long = DEFAULT_GITHUB_POLL_INTERVAL_MS,
        initialPollingEnabled: Boolean = false,
        onDiffPanelLaunch: (DiffPanelIntent) -> Unit = {},
        onRefreshRequested: (GitHubRefreshRequest) -> Unit = {},
    ): GitHubSpatialDashboard = GitHubSpatialDashboard(
        viewerLogin = viewerLogin,
        initialWatchlist = initialWatchlist,
        clock = clock,
        initialPollIntervalMs = initialPollIntervalMs,
        initialPollingEnabled = initialPollingEnabled,
        onDiffPanelLaunch = onDiffPanelLaunch,
        onRefreshRequested = onRefreshRequested,
    )

    private fun samplePullRequests(): List<PullRequestCard> = listOf(
        pr(number = 1, repo = REPO, title = "Add diff panel", author = VIEWER, labels = listOf("devtools")),
        pr(
            number = 2,
            repo = REPO,
            title = "Fix voice pipeline",
            author = "alice",
            review = ReviewDecision.REVIEW_REQUIRED,
            labels = listOf("voice"),
        ),
        pr(
            number = 3,
            repo = OTHER_REPO,
            title = "Draft spatial keyboard",
            author = VIEWER,
            draft = true,
            ci = CiCheckStatus.PENDING,
            review = ReviewDecision.NONE,
            labels = listOf("keyboard"),
        ),
        pr(
            number = 4,
            repo = REPO,
            title = "Refactor renderer",
            author = "alice",
            ci = CiCheckStatus.PENDING,
            review = ReviewDecision.CHANGES_REQUESTED,
            labels = listOf("renderer"),
        ),
        pr(
            number = 5,
            repo = OTHER_REPO,
            title = "Broken CI on haptics",
            author = "bob",
            ci = CiCheckStatus.FAILURE,
            review = ReviewDecision.NONE,
            labels = listOf("haptics"),
        ),
        pr(
            number = 6,
            repo = REPO,
            title = "Merged feature",
            author = VIEWER,
            state = "merged",
        ),
    )

    private fun dashboardWithSample(): GitHubSpatialDashboard {
        val d = dashboard()
        val cards = samplePullRequests()
        d.applyPullRequests(REPO, cards.filter { it.repo == REPO })
        d.applyPullRequests(OTHER_REPO, cards.filter { it.repo == OTHER_REPO })
        return d
    }

    private val pullsJson = """
        [
          {
            "number": 42,
            "title": "Add spatial diff panel",
            "user": {"login": "alice"},
            "draft": false,
            "state": "open",
            "additions": 120,
            "deletions": 18,
            "changed_files": 5,
            "updated_at": "2026-12-27T10:00:00Z",
            "labels": [{"name": "devtools"}, {"name": "P1"}],
            "html_url": "https://github.com/nearbycoder/blood-aura/pull/42",
            "requested_reviewers": [{"login": "nearbycoder"}],
            "base": {
              "ref": "main",
              "repo": {"full_name": "nearbycoder/blood-aura"},
              "sha": "baseSha123"
            },
            "head": {
              "ref": "feature/diff-panel",
              "sha": "abc1234def5678",
              "repo": {"full_name": "nearbycoder/blood-aura"}
            },
            "node_id": "PR_kwDO_unknown",
            "mergeable": true
          }
        ]
    """.trimIndent()

    private val workflowRunsJson = """
        {
          "total_count": 2,
          "workflow_runs": [
            {
              "id": 9001,
              "name": "Android CI",
              "head_branch": "main",
              "head_sha": "abc1234",
              "status": "completed",
              "conclusion": "success",
              "run_started_at": "2026-12-27T09:00:00Z",
              "updated_at": "2026-12-27T09:03:30Z",
              "repository": {"full_name": "nearbycoder/blood-aura"},
              "event": "push"
            },
            {
              "id": 9002,
              "name": "Voice Tests",
              "head_branch": "feature/tts",
              "head_sha": "def5678",
              "status": "in_progress",
              "conclusion": null,
              "run_started_at": "2026-12-27T09:10:00Z",
              "updated_at": "2026-12-27T09:11:00Z",
              "repository": {"full_name": "nearbycoder/blood-aura"},
              "unknown_field": {"nested": true}
            }
          ]
        }
    """.trimIndent()

    private val issuesJson = """
        [
          {
            "number": 10,
            "title": "VR overlay crashes on launch",
            "user": {"login": "alice"},
            "assignees": [{"login": "nearbycoder"}],
            "labels": [{"name": "P0"}, {"name": "bug"}],
            "state": "open",
            "updated_at": "2026-12-27T08:00:00Z",
            "repository_url": "https://api.github.com/repos/nearbycoder/blood-aura"
          },
          {
            "number": 11,
            "title": "Documentation typo",
            "user": {"login": "bob"},
            "assignees": [],
            "labels": [{"name": "documentation"}],
            "state": "open",
            "updated_at": "2026-12-26T08:00:00Z",
            "repository_url": "https://api.github.com/repos/nearbycoder/blood-aura"
          },
          {
            "number": 70,
            "title": "A pull request returned as issue",
            "user": {"login": "alice"},
            "labels": [],
            "state": "open",
            "pull_request": {"url": "https://api.github.com/repos/nearbycoder/blood-aura/pulls/70"},
            "repository_url": "https://api.github.com/repos/nearbycoder/blood-aura"
          },
          {
            "number": 12,
            "title": "Explicit low priority with high label",
            "user": {"login": "bob"},
            "assignees": [],
            "labels": [{"name": "priority: high"}],
            "priority": "low",
            "state": "closed",
            "updated_at": "not-a-date",
            "repository_url": "https://api.github.com/repos/nearbycoder/blood-aura"
          }
        ]
    """.trimIndent()

    // ── Parser: pull requests ────────────────────────────────────────────────

    @Test
    fun parsePullRequests_fullGitHubShapeExtractsCardFields() {
        val cards = GitHubApiParser.parsePullRequests(pullsJson, REPO)
        assertEquals(1, cards.size)
        val card = cards.single()
        assertEquals(42, card.number)
        assertEquals(REPO, card.repo)
        assertEquals("Add spatial diff panel", card.title)
        assertEquals("alice", card.author)
        assertFalse(card.draft)
        assertEquals("open", card.state)
        assertEquals(CiCheckStatus.PENDING, card.ciStatus)
        assertEquals(ReviewDecision.REVIEW_REQUIRED, card.reviewStatus)
        assertEquals(120, card.additions)
        assertEquals(18, card.deletions)
        assertEquals(5, card.changedFiles)
        assertEquals(Instant.parse("2026-12-27T10:00:00Z").toEpochMilli(), card.updatedAtMs)
        assertEquals(listOf("devtools", "P1"), card.labels)
        assertEquals("https://github.com/nearbycoder/blood-aura/pull/42", card.url)
    }

    @Test
    fun parsePullRequests_mergesStateAndRepairsMissingUrl() {
        val payload = """
            [
              {
                "number": 7,
                "title": "Fix window",
                "state": "closed",
                "merged_at": "2026-10-01T00:00:00Z",
                "user": {"login": "bob"},
                "base": {"repo": {"full_name": "nearbycoder/blood-aura"}}
              }
            ]
        """.trimIndent()
        val card = GitHubApiParser.parsePullRequests(payload).single()
        assertEquals("merged", card.state)
        assertEquals(REPO, card.repo)
        assertEquals("bob", card.author)
        assertEquals("https://github.com/nearbycoder/blood-aura/pull/7", card.url)
        assertEquals(0L, card.updatedAtMs)
        assertTrue(card.isMerged)
        assertFalse(card.isOpen)
    }

    @Test
    fun parsePullRequests_skipsMalformedEntriesAndIgnoresUnknownKeys() {
        val payload = """
            [
              null,
              123,
              {"title": "Missing number", "user": {"login": "alice"}},
              {"number": 0, "title": "Zero number"},
              {
                "number": 9,
                "title": "Valid",
                "user": {"login": "alice"},
                "extra_object": {"deep": [1, 2, 3]},
                "mystery": "ignored",
                "base": {"repo": {"full_name": "nearbycoder/blood-aura"}}
              }
            ]
        """.trimIndent()
        val cards = GitHubApiParser.parsePullRequests(payload)
        assertEquals(1, cards.size)
        assertEquals(9, cards.single().number)
        assertTrue(GitHubApiParser.parsePullRequests("{broken json").isEmpty())
        assertTrue(GitHubApiParser.parsePullRequests("""{"unrelated": true}""").isEmpty())
    }

    @Test
    fun parsePullRequests_acceptsObjectWrapperAndEnrichesChecksAndReviews() {
        val failedChecks = """
            {"total_count": 2, "check_runs": [
              {"status": "completed", "conclusion": "success"},
              {"status": "completed", "conclusion": "failure"}
            ]}
        """.trimIndent()
        val reviewChanges = """
            [
              {"user": {"login": "alice"}, "state": "APPROVED"},
              {"user": {"login": "bob"}, "state": "CHANGES_REQUESTED"}
            ]
        """.trimIndent()
        val failed = GitHubApiParser.parsePullRequests(
            """{"pull_requests": [{"number": 1, "title": "Failing", "user": {"login": "alice"}}]}""",
            REPO,
            checksByNumber = mapOf(1 to failedChecks),
            reviewsByNumber = mapOf(1 to reviewChanges),
        ).single()
        assertEquals(CiCheckStatus.FAILURE, failed.ciStatus)
        assertEquals(ReviewDecision.CHANGES_REQUESTED, failed.reviewStatus)

        val greenChecks = """
            {"check_runs": [
              {"status": "completed", "conclusion": "success"},
              {"status": "completed", "conclusion": "skipped"}
            ]}
        """.trimIndent()
        val reviewApproved = """
            [{"user": {"login": "nearbycoder"}, "state": "APPROVED"}]
        """.trimIndent()
        val ready = GitHubApiParser.parsePullRequests(
            pullsJson,
            REPO,
            checksByNumber = mapOf(42 to greenChecks),
            reviewsByNumber = mapOf(42 to reviewApproved),
        ).single()
        assertEquals(CiCheckStatus.SUCCESS, ready.ciStatus)
        assertEquals(ReviewDecision.APPROVED, ready.reviewStatus)
    }

    @Test
    fun parsePullRequests_derivesRepoFromRepositoryUrlAndHtmlUrl() {
        val payload = """
            [
              {
                "number": 3,
                "title": "From repository_url",
                "repository_url": "https://api.github.com/repos/nearbycoder/blood-aura"
              },
              {
                "number": 4,
                "title": "From html_url",
                "html_url": "https://github.com/nearbycoder/aura-xr-engine/pull/4"
              }
            ]
        """.trimIndent()
        val cards = GitHubApiParser.parsePullRequests(payload)
        assertEquals(listOf(REPO, OTHER_REPO), cards.map { it.repo })
        assertEquals(listOf("https://github.com/nearbycoder/blood-aura/pull/3", "https://github.com/nearbycoder/aura-xr-engine/pull/4"), cards.map { it.url })
    }

    // ── Parser: CI status ────────────────────────────────────────────────────

    @Test
    fun parseCheckStatus_aggregatesCheckRunsWithFailurePrecedence() {
        assertEquals(
            CiCheckStatus.SUCCESS,
            GitHubApiParser.parseCheckStatus("""{"check_runs":[{"status":"completed","conclusion":"success"}]}"""),
        )
        assertEquals(
            CiCheckStatus.PENDING,
            GitHubApiParser.parseCheckStatus(
                """{"check_runs":[{"status":"completed","conclusion":"success"},{"status":"in_progress","conclusion":null}]}""",
            ),
        )
        assertEquals(
            CiCheckStatus.FAILURE,
            GitHubApiParser.parseCheckStatus(
                """{"check_runs":[{"status":"in_progress","conclusion":null},{"status":"completed","conclusion":"timed_out"}]}""",
            ),
        )
        assertEquals(
            CiCheckStatus.CANCELLED,
            GitHubApiParser.parseCheckStatus("""{"check_runs":[{"status":"completed","conclusion":"cancelled"}]}"""),
        )
        assertEquals(
            CiCheckStatus.NEUTRAL,
            GitHubApiParser.parseCheckStatus("""{"check_runs":[{"status":"completed","conclusion":"skipped"}]}"""),
        )
        assertEquals(CiCheckStatus.NONE, GitHubApiParser.parseCheckStatus("""{"check_runs":[]}"""))
    }

    @Test
    fun parseCheckStatus_handlesCombinedStatusSingleRunAndWorkflowRuns() {
        assertEquals(
            CiCheckStatus.FAILURE,
            GitHubApiParser.parseCheckStatus("""{"state":"failure","statuses":[{"state":"success"}]}"""),
        )
        assertEquals(CiCheckStatus.PENDING, GitHubApiParser.parseCheckStatus("""{"state":"pending"}"""))
        assertEquals(CiCheckStatus.SUCCESS, GitHubApiParser.parseCheckStatus("""{"state":"success"}"""))
        assertEquals(
            CiCheckStatus.CANCELLED,
            GitHubApiParser.parseCheckStatus("""{"status":"completed","conclusion":"cancelled"}"""),
        )
        assertEquals(
            CiCheckStatus.PENDING,
            GitHubApiParser.parseCheckStatus("""{"status":"in_progress","conclusion":null}"""),
        )
        assertEquals(
            CiCheckStatus.FAILURE,
            GitHubApiParser.parseCheckStatus("""{"workflow_runs":[{"status":"completed","conclusion":"failure"}]}"""),
        )
        assertEquals(
            CiCheckStatus.PENDING,
            GitHubApiParser.parseCheckStatus(
                """{"workflow_runs":[{"status":"completed","conclusion":"success"},{"status":"queued","conclusion":null}]}""",
            ),
        )
        assertEquals(CiCheckStatus.NONE, GitHubApiParser.parseCheckStatus("not json"))
        assertEquals(CiCheckStatus.SUCCESS, GitHubApiParser.mapCiStatus("passing"))
        assertEquals(CiCheckStatus.FAILURE, GitHubApiParser.mapCiStatus("failed"))
    }

    // ── Parser: reviews ──────────────────────────────────────────────────────

    @Test
    fun parseReviewDecision_aggregatesLatestReviewPerReviewer() {
        assertEquals(
            ReviewDecision.APPROVED,
            GitHubApiParser.parseReviewDecision("""[{"user":{"login":"alice"},"state":"APPROVED"}]"""),
        )
        assertEquals(
            ReviewDecision.CHANGES_REQUESTED,
            GitHubApiParser.parseReviewDecision("""[{"user":{"login":"alice"},"state":"CHANGES_REQUESTED"}]"""),
        )
        assertEquals(
            ReviewDecision.APPROVED,
            GitHubApiParser.parseReviewDecision(
                """[{"user":{"login":"alice"},"state":"CHANGES_REQUESTED"},{"user":{"login":"alice"},"state":"APPROVED"}]""",
            ),
        )
        assertEquals(
            ReviewDecision.NONE,
            GitHubApiParser.parseReviewDecision(
                """[{"user":{"login":"alice"},"state":"APPROVED"},{"user":{"login":"alice"},"state":"DISMISSED"}]""",
            ),
        )
        assertEquals(
            ReviewDecision.REVIEW_REQUIRED,
            GitHubApiParser.parseReviewDecision("""[{"user":{"login":"alice"},"state":"PENDING"}]"""),
        )
    }

    @Test
    fun parseReviewDecision_respectsRequestedReviewersAndExplicitObject() {
        val approvedByAlice = """[{"user":{"login":"alice"},"state":"APPROVED"}]"""
        assertEquals(
            ReviewDecision.REVIEW_REQUIRED,
            GitHubApiParser.parseReviewDecision(approvedByAlice, requestedReviewers = listOf("bob")),
        )
        val approvedByBoth = """
            [{"user":{"login":"alice"},"state":"APPROVED"},{"user":{"login":"bob"},"state":"APPROVED"}]
        """.trimIndent()
        assertEquals(
            ReviewDecision.APPROVED,
            GitHubApiParser.parseReviewDecision(approvedByBoth, requestedReviewers = listOf("bob")),
        )
        assertEquals(
            ReviewDecision.REVIEW_REQUIRED,
            GitHubApiParser.parseReviewDecision("[]", requestedReviewers = listOf("bob")),
        )
        assertEquals(
            ReviewDecision.APPROVED,
            GitHubApiParser.parseReviewDecision("""{"review_decision":"APPROVED"}"""),
        )
        assertEquals(
            ReviewDecision.CHANGES_REQUESTED,
            GitHubApiParser.parseReviewDecision("""{"reviewDecision":"CHANGES_REQUESTED"}"""),
        )
        assertEquals(ReviewDecision.NONE, GitHubApiParser.parseReviewDecision("{broken"))
    }

    // ── Parser: workflow runs ────────────────────────────────────────────────

    @Test
    fun parseWorkflowRuns_parsesWrapperTimestampsDurationsAndNullConclusion() {
        val runs = GitHubApiParser.parseWorkflowRuns(workflowRunsJson)
        assertEquals(2, runs.size)
        val first = runs[0]
        assertEquals(9001L, first.runId)
        assertEquals(REPO, first.repo)
        assertEquals("Android CI", first.workflowName)
        assertEquals("main", first.branch)
        assertEquals("abc1234", first.headSha)
        assertEquals("completed", first.status)
        assertEquals("success", first.conclusion)
        assertEquals(210, first.durationSec)
        assertEquals(Instant.parse("2026-12-27T09:00:00Z").toEpochMilli(), first.startedAtMs)
        assertTrue(first.isCompleted)
        assertTrue(first.isPassing)

        val second = runs[1]
        assertEquals(9002L, second.runId)
        assertEquals("Voice Tests", second.workflowName)
        assertEquals("feature/tts", second.branch)
        assertEquals("in_progress", second.status)
        assertNull(second.conclusion)
        assertEquals(0, second.durationSec)
        assertEquals(Instant.parse("2026-12-27T09:10:00Z").toEpochMilli(), second.startedAtMs)
        assertTrue(second.isPending)
    }

    @Test
    fun parseWorkflowRuns_acceptsBareArrayAndSkipsInvalidEntries() {
        val payload = """
            [
              {"name": "Missing id"},
              42,
              {
                "id": 77,
                "name": "Lint",
                "head_branch": "feature/x",
                "head_sha": "deadbeef",
                "status": "completed",
                "conclusion": "failure",
                "run_started_at": "2026-12-27T09:00:00Z",
                "updated_at": "2026-12-27T09:01:00Z",
                "repository": {"full_name": "owner/repo"},
                "unknown": "ignored"
              }
            ]
        """.trimIndent()
        val runs = GitHubApiParser.parseWorkflowRuns(payload)
        assertEquals(1, runs.size)
        val run = runs.single()
        assertEquals(77L, run.runId)
        assertEquals("owner/repo", run.repo)
        assertEquals("Lint", run.workflowName)
        assertEquals(60, run.durationSec)
        assertTrue(run.isFailing)
        assertTrue(GitHubApiParser.parseWorkflowRuns("nope").isEmpty())
    }

    // ── Parser: issues ───────────────────────────────────────────────────────

    @Test
    fun parseIssues_filtersOutPullRequestsAndParsesAssigneesAndLabels() {
        val issues = GitHubApiParser.parseIssues(issuesJson)
        assertEquals(3, issues.size)
        assertTrue(issues.none { it.number == 70 })

        val crash = issues.first { it.number == 10 }
        assertEquals(REPO, crash.repo)
        assertEquals("VR overlay crashes on launch", crash.title)
        assertEquals("alice", crash.author)
        assertEquals(listOf("nearbycoder"), crash.assignees)
        assertEquals(listOf("P0", "bug"), crash.labels)
        assertEquals(IssuePriority.CRITICAL, crash.priority)
        assertEquals("open", crash.state)
        assertEquals(Instant.parse("2026-12-27T08:00:00Z").toEpochMilli(), crash.updatedAtMs)

        val docs = issues.first { it.number == 11 }
        assertEquals(IssuePriority.MEDIUM, docs.priority)

        val explicitLow = issues.first { it.number == 12 }
        assertEquals(IssuePriority.LOW, explicitLow.priority)
        assertEquals("closed", explicitLow.state)
        assertEquals(0L, explicitLow.updatedAtMs)
        assertFalse(explicitLow.isOpen)

        val wrapped = GitHubApiParser.parseIssues(
            """{"issues":[{"number":1,"title":"Wrapped","labels":[]}]}""",
            REPO,
        )
        assertEquals(1, wrapped.size)
        assertTrue(GitHubApiParser.parseIssues("oops").isEmpty())
    }

    @Test
    fun parseIssuePriority_mapsLabelsAndExplicitOverride() {
        assertEquals(IssuePriority.CRITICAL, GitHubApiParser.parseIssuePriority(listOf("priority: p0")))
        assertEquals(IssuePriority.CRITICAL, GitHubApiParser.parseIssuePriority(listOf("urgent")))
        assertEquals(IssuePriority.HIGH, GitHubApiParser.parseIssuePriority(listOf("priority: high")))
        assertEquals(IssuePriority.HIGH, GitHubApiParser.parseIssuePriority(listOf("P1")))
        assertEquals(IssuePriority.MEDIUM, GitHubApiParser.parseIssuePriority(listOf("bug")))
        assertEquals(IssuePriority.LOW, GitHubApiParser.parseIssuePriority(listOf("P3")))
        assertEquals(IssuePriority.MEDIUM, GitHubApiParser.parseIssuePriority(listOf("documentation")))
        assertEquals(
            IssuePriority.LOW,
            GitHubApiParser.parseIssuePriority(listOf("priority: high"), explicit = "low"),
        )
        assertEquals(
            IssuePriority.CRITICAL,
            GitHubApiParser.parseIssuePriority(emptyList(), explicit = "critical"),
        )
    }

    // ── Parser: timestamps, slugs, endpoints, serialization ──────────────────

    @Test
    fun parseTimestampMs_handlesIsoOffsetsLocalNumericAndInvalidValues() {
        val expected = Instant.parse("2026-12-27T10:00:00Z").toEpochMilli()
        assertEquals(expected, GitHubApiParser.parseTimestampMs("2026-12-27T10:00:00Z"))
        assertEquals(expected, GitHubApiParser.parseTimestampMs("2026-12-27T10:00:00.000Z"))
        assertEquals(expected, GitHubApiParser.parseTimestampMs("2026-12-27T12:00:00+02:00"))
        assertEquals(expected, GitHubApiParser.parseTimestampMs("2026-12-27T10:00:00"))
        assertEquals(1_800_000_000_000L, GitHubApiParser.parseTimestampMs("1800000000000"))
        assertEquals(0L, GitHubApiParser.parseTimestampMs("yesterday"))
        assertEquals(0L, GitHubApiParser.parseTimestampMs("null"))
        assertEquals(0L, GitHubApiParser.parseTimestampMs(""))
        assertEquals(0L, GitHubApiParser.parseTimestampMs(null))
    }

    @Test
    fun repoSlug_normalizesUrlsAndRejectsInvalidInputs() {
        assertEquals("nearbycoder/blood-aura", GitHubRepoSlug.normalize("nearbycoder/blood-aura"))
        assertEquals("NearbyCoder/Blood-Aura", GitHubRepoSlug.normalize("https://github.com/NearbyCoder/Blood-Aura.git"))
        assertEquals("NearbyCoder/Blood-Aura", GitHubRepoSlug.normalize("https://github.com/NearbyCoder/Blood-Aura/pull/42"))
        assertEquals("owner/name", GitHubRepoSlug.normalize("git@github.com:owner/name.git"))
        assertEquals("owner/name", GitHubRepoSlug.normalize("https://api.github.com/repos/owner/name"))
        assertEquals("owner/name", GitHubRepoSlug.normalize("github.com/owner/name"))
        assertEquals("owner/name", GitHubRepoSlug.normalize("owner/name/"))
        assertNull(GitHubRepoSlug.normalize(null))
        assertNull(GitHubRepoSlug.normalize("   "))
        assertNull(GitHubRepoSlug.normalize("owner"))
        assertNull(GitHubRepoSlug.normalize("own er/name"))
        assertNull(GitHubRepoSlug.normalize("owner/na*me"))
        assertTrue(GitHubRepoSlug.sameRepo("Owner/Repo", "owner/repo"))
        assertFalse(GitHubRepoSlug.sameRepo(null, "owner/repo"))
    }

    @Test
    fun endpointBuilders_coverRestPathsWithoutEmbeddingCredentials() {
        val pulls = GitHubApiParser.pullRequestsEndpoint("https://github.com/nearbycoder/blood-aura", perPage = 200)
        assertNotNull(pulls)
        assertTrue(pulls!!.startsWith("https://api.github.com/repos/nearbycoder/blood-aura/pulls?"))
        assertTrue(pulls.contains("state=open"))
        assertTrue(pulls.contains("per_page=100"))

        val runs = GitHubApiParser.workflowRunsEndpoint(REPO, branch = "feature/diff panel")
        assertNotNull(runs)
        assertTrue(runs!!.contains("/repos/nearbycoder/blood-aura/actions/runs"))
        assertTrue(runs.contains("branch=feature%2Fdiff+panel"))

        val issues = GitHubApiParser.issuesEndpoint(REPO, state = "all")
        assertNotNull(issues)
        assertTrue(issues!!.contains("/issues?state=all"))

        val reviews = GitHubApiParser.reviewsEndpoint(REPO, 42)
        assertNotNull(reviews)
        assertTrue(reviews!!.endsWith("/pulls/42/reviews?per_page=30"))
        assertNull(GitHubApiParser.reviewsEndpoint(REPO, 0))

        val checks = GitHubApiParser.checkRunsEndpoint(REPO, "abc1234def5678")
        assertNotNull(checks)
        assertTrue(checks!!.endsWith("/commits/abc1234def5678/check-runs"))
        assertNull(GitHubApiParser.checkRunsEndpoint(REPO, "not-a-sha"))
        assertNull(GitHubApiParser.combinedStatusEndpoint("bad", "abc1234"))

        for (endpoint in listOfNotNull(pulls, runs, issues, reviews, checks)) {
            assertFalse(endpoint.contains("token", ignoreCase = true))
            assertFalse(endpoint.contains("access_token", ignoreCase = true))
            assertFalse(endpoint.contains("authorization", ignoreCase = true))
            assertFalse(endpoint.contains("client_secret", ignoreCase = true))
        }
    }

    @Test
    fun serialization_roundTripsCardsAndDashboardStateWithUnknownKeysIgnored() {
        val json = Json { ignoreUnknownKeys = true }
        val state = GitHubDashboardState(
            viewerLogin = VIEWER,
            watchedRepos = listOf(REPO),
            pullRequests = listOf(pr(number = 1, labels = listOf("P0"))),
            workflowRuns = listOf(run(conclusion = "failure")),
            issues = listOf(issue(priority = IssuePriority.HIGH)),
            filter = DashboardFilter(repo = REPO, query = "diff", ciStatus = CiCheckStatus.SUCCESS),
            lens = DashboardLens.READY_TO_MERGE,
            health = RepoHealth(ciPassRatePct = 50, openPrCount = 1, failingWorkflowCount = 1, medianCiDurationSec = 120),
            pendingDiffPanelIntent = DiffPanelIntent(
                id = "diff-1",
                repo = REPO,
                prNumber = 1,
                title = "Diff",
                diffUrl = "https://github.com/$REPO/pull/1.diff",
                filesUrl = "https://github.com/$REPO/pull/1/files",
            ),
            isRefreshing = true,
            refreshTrigger = RefreshTrigger.POLL,
            pollingEnabled = true,
            pollIntervalMs = 60_000L,
            nextPollAtMs = NOW + 60_000L,
            revision = 4L,
            updatedAtMs = NOW,
        )
        val encoded = json.encodeToString(GitHubDashboardState.serializer(), state)
        val decoded = json.decodeFromString(GitHubDashboardState.serializer(), encoded)
        assertEquals(state, decoded)

        val cardWithExtras = json.decodeFromString(
            PullRequestCard.serializer(),
            """{"number":5,"repo":"a/b","unknownField":123,"labels":["x"]}""",
        )
        assertEquals(5, cardWithExtras.number)
        assertEquals(listOf("x"), cardWithExtras.labels)
        assertEquals(CiCheckStatus.PENDING, cardWithExtras.ciStatus)
    }

    // ── Merge readiness & triage scorer ─────────────────────────────────────

    @Test
    fun classify_returnsNullForClosedAndMergedPullRequests() {
        assertNull(MergeReadinessScorer.classify(pr(state = "closed"), VIEWER, NOW))
        assertNull(MergeReadinessScorer.classify(pr(state = "merged"), VIEWER, NOW))
        assertNotNull(MergeReadinessScorer.classify(pr(state = "open"), VIEWER, NOW))
    }

    @Test
    fun classify_needsMyReviewRanksFirstAndExcludesOwnPullRequests() {
        val needsReview = pr(
            number = 1,
            author = "alice",
            review = ReviewDecision.REVIEW_REQUIRED,
            ci = CiCheckStatus.SUCCESS,
        )
        assertEquals(TriageUrgency.NEEDS_MY_REVIEW, MergeReadinessScorer.classify(needsReview, VIEWER, NOW))

        val ownNeedsReview = pr(
            number = 2,
            author = VIEWER,
            review = ReviewDecision.REVIEW_REQUIRED,
            ci = CiCheckStatus.SUCCESS,
        )
        assertNotEquals(TriageUrgency.NEEDS_MY_REVIEW, MergeReadinessScorer.classify(ownNeedsReview, VIEWER, NOW))

        val draftNeedsReview = needsReview.copy(number = 3, draft = true)
        assertEquals(TriageUrgency.DRAFT, MergeReadinessScorer.classify(draftNeedsReview, VIEWER, NOW))
    }

    @Test
    fun classify_ciFailureOutranksReadyMergeAndDraft() {
        val failingReady = pr(ci = CiCheckStatus.FAILURE, review = ReviewDecision.APPROVED)
        assertEquals(TriageUrgency.CI_FAILED_MINE, MergeReadinessScorer.classify(failingReady, VIEWER, NOW))

        val failingDraft = pr(draft = true, ci = CiCheckStatus.CANCELLED, review = ReviewDecision.NONE)
        assertEquals(TriageUrgency.CI_FAILED_MINE, MergeReadinessScorer.classify(failingDraft, VIEWER, NOW))

        val failingNeedsReview = pr(author = "alice", ci = CiCheckStatus.FAILURE, review = ReviewDecision.REVIEW_REQUIRED)
        assertEquals(TriageUrgency.NEEDS_MY_REVIEW, MergeReadinessScorer.classify(failingNeedsReview, VIEWER, NOW))
    }

    @Test
    fun classify_readyToMergeRequiresGreenCiApprovalAndNonDraft() {
        assertTrue(MergeReadinessScorer.isReadyToMerge(pr()))
        assertEquals(TriageUrgency.READY_TO_MERGE, MergeReadinessScorer.classify(pr(), VIEWER, NOW))
        assertEquals(
            TriageUrgency.READY_TO_MERGE,
            MergeReadinessScorer.classify(pr(ci = CiCheckStatus.NEUTRAL), VIEWER, NOW),
        )
        assertEquals(
            TriageUrgency.READY_TO_MERGE,
            MergeReadinessScorer.classify(pr(ci = CiCheckStatus.NONE), VIEWER, NOW),
        )
        assertFalse(MergeReadinessScorer.isReadyToMerge(pr(draft = true)))
        assertFalse(MergeReadinessScorer.isReadyToMerge(pr(ci = CiCheckStatus.PENDING)))
        assertFalse(MergeReadinessScorer.isReadyToMerge(pr(review = ReviewDecision.REVIEW_REQUIRED)))
        assertFalse(MergeReadinessScorer.isReadyToMerge(pr(state = "closed")))
    }

    @Test
    fun classify_changesRequestedPrecedesDraftAndPendingFallsBackToBlockedTier() {
        val changes = pr(ci = CiCheckStatus.PENDING, review = ReviewDecision.CHANGES_REQUESTED)
        assertEquals(TriageUrgency.CHANGES_REQUESTED, MergeReadinessScorer.classify(changes, VIEWER, NOW))

        val draftChanges = changes.copy(draft = true)
        assertEquals(TriageUrgency.CHANGES_REQUESTED, MergeReadinessScorer.classify(draftChanges, VIEWER, NOW))

        val draft = pr(draft = true, ci = CiCheckStatus.SUCCESS, review = ReviewDecision.NONE)
        assertEquals(TriageUrgency.DRAFT, MergeReadinessScorer.classify(draft, VIEWER, NOW))

        val blockedPending = pr(ci = CiCheckStatus.PENDING, review = ReviewDecision.REVIEW_REQUIRED, author = VIEWER)
        assertEquals(TriageUrgency.CHANGES_REQUESTED, MergeReadinessScorer.classify(blockedPending, VIEWER, NOW))
    }

    @Test
    fun triage_sortsByUrgencyOrderThenStaleAndLabelScore() {
        val cards = listOf(
            pr(number = 1, author = "alice", review = ReviewDecision.REVIEW_REQUIRED),
            pr(number = 2, author = VIEWER, ci = CiCheckStatus.FAILURE, review = ReviewDecision.NONE),
            pr(number = 3, author = "alice"),
            pr(number = 4, author = "alice", ci = CiCheckStatus.PENDING, review = ReviewDecision.CHANGES_REQUESTED),
            pr(number = 5, draft = true, ci = CiCheckStatus.SUCCESS, review = ReviewDecision.NONE),
            pr(number = 6, state = "closed"),
            pr(number = 7, state = "merged"),
        )
        val queue = MergeReadinessScorer.triage(cards, VIEWER, NOW)
        assertEquals(listOf(1, 2, 3, 4, 5), queue.map { it.number })
        assertEquals(
            listOf(
                TriageUrgency.NEEDS_MY_REVIEW,
                TriageUrgency.CI_FAILED_MINE,
                TriageUrgency.READY_TO_MERGE,
                TriageUrgency.CHANGES_REQUESTED,
                TriageUrgency.DRAFT,
            ),
            queue.map { it.urgency },
        )

        val stale = pr(number = 11, author = VIEWER, ci = CiCheckStatus.FAILURE, review = ReviewDecision.NONE, updatedAtMs = NOW - 10 * 24 * HOUR_MS)
        val fresh = pr(number = 12, author = VIEWER, ci = CiCheckStatus.FAILURE, review = ReviewDecision.NONE, updatedAtMs = NOW - HOUR_MS)
        val urgentFresh = pr(
            number = 13,
            author = VIEWER,
            ci = CiCheckStatus.FAILURE,
            review = ReviewDecision.NONE,
            updatedAtMs = NOW - HOUR_MS,
            labels = listOf("P0"),
        )
        val byScore = MergeReadinessScorer.triage(listOf(stale, fresh, urgentFresh), VIEWER, NOW)
        assertEquals(listOf(13, 11, 12), byScore.map { it.number })
        assertTrue(byScore.first().score > byScore[1].score)
        assertTrue(byScore[1].score > byScore.last().score)
    }

    @Test
    fun triage_populatesReasonCodesMineFlagAndHoursSinceUpdate() {
        val needsReview = pr(
            number = 1,
            author = "alice",
            review = ReviewDecision.REVIEW_REQUIRED,
            ci = CiCheckStatus.PENDING,
            labels = listOf("P0"),
            updatedAtMs = NOW - 100 * HOUR_MS,
        )
        val item = MergeReadinessScorer.triage(listOf(needsReview), VIEWER, NOW).single()
        assertEquals(100L, item.hoursSinceUpdate)
        assertFalse(item.isMine)
        assertEquals(TriageUrgency.NEEDS_MY_REVIEW, item.urgency)
        assertTrue(item.reasons.containsAll(listOf("review-requested", "ci-pending", "stale", "urgent-label")))

        val failedMine = pr(
            number = 2,
            author = VIEWER,
            ci = CiCheckStatus.FAILURE,
            review = ReviewDecision.NONE,
            updatedAtMs = NOW,
        )
        val mineItem = MergeReadinessScorer.triage(listOf(failedMine), VIEWER, NOW).single()
        assertTrue(mineItem.isMine)
        assertTrue(mineItem.reasons.contains("ci-failed-mine"))
        assertEquals(0L, mineItem.hoursSinceUpdate)
    }

    @Test
    fun repoHealth_computesPassRateMedianOpenPrsAndFailingWorkflows() {
        val runs = listOf(
            run(runId = 1, workflowName = "CI", conclusion = "success", durationSec = 30, startedAtMs = 1000),
            run(runId = 2, workflowName = "Lint", conclusion = "failure", durationSec = 60, startedAtMs = 2000),
            run(runId = 3, workflowName = "CI", status = "in_progress", conclusion = null, durationSec = 999, startedAtMs = 3000),
            run(runId = 4, workflowName = "Docs", conclusion = "success", durationSec = 90, startedAtMs = 4000),
        )
        val cards = listOf(
            pr(number = 1, ci = CiCheckStatus.SUCCESS, review = ReviewDecision.APPROVED),
            pr(number = 2, draft = true, ci = CiCheckStatus.PENDING, review = ReviewDecision.NONE),
            pr(number = 3, state = "closed"),
        )
        val health = MergeReadinessScorer.health(cards, runs)
        assertEquals(2, health.openPrCount)
        // Latest CI run is in-progress (not failing); Lint's latest run failed.
        assertEquals(1, health.failingWorkflowCount)
        // Completed runs: success, failure, success -> 2/3 = 67%.
        assertEquals(67, health.ciPassRatePct)
        // Completed durations 30, 60, 90 (in-progress excluded) -> 60.
        assertEquals(60, health.medianCiDurationSec)
    }

    @Test
    fun repoHealth_handlesEmptyDataAndEvenMedianDurations() {
        assertEquals(RepoHealth(), MergeReadinessScorer.health(emptyList(), emptyList()))
        assertEquals(100, MergeReadinessScorer.ciPassRatePct(emptyList()))
        assertEquals(0, MergeReadinessScorer.medianCiDurationSec(emptyList()))

        val evenRuns = listOf(
            run(runId = 1, workflowName = "A", durationSec = 30, startedAtMs = 1),
            run(runId = 2, workflowName = "B", durationSec = 120, startedAtMs = 2),
            run(runId = 3, workflowName = "C", durationSec = 60, startedAtMs = 3),
            run(runId = 4, workflowName = "D", durationSec = 90, startedAtMs = 4),
            run(runId = 5, workflowName = "E", status = "queued", conclusion = null, durationSec = 500, startedAtMs = 5),
        )
        assertEquals(75, MergeReadinessScorer.medianCiDurationSec(evenRuns))
        assertEquals(100, MergeReadinessScorer.ciPassRatePct(evenRuns))

        val cancelledOnly = listOf(run(runId = 1, conclusion = "cancelled", durationSec = 0))
        assertEquals(0, MergeReadinessScorer.ciPassRatePct(cancelledOnly))
        assertEquals(0, MergeReadinessScorer.failingWorkflowCount(cancelledOnly))
        assertEquals(0, MergeReadinessScorer.medianCiDurationSec(cancelledOnly))

        val zeros = listOf(
            run(runId = 1, workflowName = "A", durationSec = 0),
            run(runId = 2, workflowName = "B", durationSec = 60),
        )
        assertEquals(30, MergeReadinessScorer.medianCiDurationSec(zeros))
    }

    @Test
    fun failingWorkflowCount_usesLatestRunPerRepoAndWorkflow() {
        val oldFailure = run(runId = 1, workflowName = "CI", startedAtMs = 1000, conclusion = "failure")
        val newSuccess = run(runId = 2, workflowName = "CI", startedAtMs = 2000, conclusion = "success")
        assertEquals(0, MergeReadinessScorer.failingWorkflowCount(listOf(oldFailure, newSuccess)))

        val lintFailure = run(runId = 3, workflowName = "Lint", startedAtMs = 1500, conclusion = "failure")
        assertEquals(1, MergeReadinessScorer.failingWorkflowCount(listOf(oldFailure, newSuccess, lintFailure)))

        val otherRepoTimeout = run(
            runId = 4,
            repo = OTHER_REPO,
            workflowName = "CI",
            startedAtMs = 1200,
            conclusion = "timed_out",
        )
        assertEquals(
            2,
            MergeReadinessScorer.failingWorkflowCount(listOf(oldFailure, newSuccess, lintFailure, otherRepoTimeout)),
        )

        val tieOldId = run(runId = 10, workflowName = "Deploy", startedAtMs = 5000, conclusion = "failure")
        val tieNewId = run(runId = 11, workflowName = "Deploy", startedAtMs = 5000, conclusion = "success")
        assertEquals(0, MergeReadinessScorer.failingWorkflowCount(listOf(tieOldId, tieNewId)))
    }

    @Test
    fun healthByRepo_groupsMetricsPerRepositoryCaseInsensitively() {
        val cards = listOf(
            pr(number = 1, repo = REPO),
            pr(number = 2, repo = OTHER_REPO, ci = CiCheckStatus.FAILURE),
        )
        val runs = listOf(
            run(runId = 1, repo = REPO, conclusion = "success"),
            run(runId = 2, repo = OTHER_REPO, conclusion = "failure"),
        )
        val health = MergeReadinessScorer.healthByRepo(listOf(REPO, OTHER_REPO), cards, runs)
        assertEquals(setOf(REPO, OTHER_REPO), health.keys)
        assertEquals(RepoHealth(ciPassRatePct = 100, openPrCount = 1, failingWorkflowCount = 0, medianCiDurationSec = 120), health[REPO])
        assertEquals(RepoHealth(ciPassRatePct = 0, openPrCount = 1, failingWorkflowCount = 1, medianCiDurationSec = 120), health[OTHER_REPO])
    }

    // ── Voice brief generator ───────────────────────────────────────────────

    @Test
    fun voiceSummary_matchesReadyToMergeExampleForTwoGreenPullRequests() {
        val cards = listOf(
            pr(number = 1, author = "alice"),
            pr(number = 2, author = "bob"),
        )
        val summary = GitHubVoiceBrief.buildVoiceSummary(cards, viewerLogin = VIEWER, nowMs = NOW)
        assertEquals(
            "Blood Aura has 2 pull requests ready to merge and all CI checks are green.",
            summary,
        )
    }

    @Test
    fun voiceSummary_handlesSingularReadyWithGreenWorkflows() {
        val summary = GitHubVoiceBrief.buildVoiceSummary(
            pullRequests = listOf(pr(number = 1)),
            workflowRuns = listOf(run(conclusion = "success")),
            viewerLogin = VIEWER,
            nowMs = NOW,
        )
        assertEquals(
            "Blood Aura has 1 pull request ready to merge and all CI checks are green.",
            summary,
        )
    }

    @Test
    fun voiceSummary_reportsFailingWorkflowAlongsideReadyChanges() {
        val cards = listOf(pr(number = 1), pr(number = 2))
        val runs = listOf(
            run(runId = 1, workflowName = "Android CI", conclusion = "failure", startedAtMs = NOW - 5_000),
        )
        val summary = GitHubVoiceBrief.buildVoiceSummary(cards, runs, viewerLogin = VIEWER, nowMs = NOW)
        assertEquals(
            "Blood Aura has 2 pull requests ready to merge, but 1 workflow is failing.",
            summary,
        )
    }

    @Test
    fun voiceSummary_reportsPendingChecksForReadyPullRequests() {
        val cards = listOf(pr(number = 1), pr(number = 2))
        val runs = listOf(run(runId = 1, status = "in_progress", conclusion = null))
        val summary = GitHubVoiceBrief.buildVoiceSummary(cards, runs, viewerLogin = VIEWER, nowMs = NOW)
        assertEquals(
            "Blood Aura has 2 pull requests ready to merge while CI checks are still running.",
            summary,
        )
    }

    @Test
    fun voiceSummary_prioritizesNeedsMyReview() {
        val cards = listOf(
            pr(
                number = 1,
                author = "alice",
                review = ReviewDecision.REVIEW_REQUIRED,
                ci = CiCheckStatus.SUCCESS,
            ),
        )
        val summary = GitHubVoiceBrief.buildVoiceSummary(cards, viewerLogin = VIEWER, nowMs = NOW)
        assertEquals(
            "Blood Aura has 1 pull request waiting for your review and all CI checks are green.",
            summary,
        )
    }

    @Test
    fun voiceSummary_handlesEmptyOpenPullRequests() {
        val summary = GitHubVoiceBrief.buildVoiceSummary(emptyList(), viewerLogin = VIEWER, nowMs = NOW)
        assertEquals("Blood Aura has no open pull requests and all CI checks are green.", summary)
    }

    @Test
    fun voiceSummary_mentionsFailingWorkflowAndUrgentIssueInTwoSentences() {
        val runs = listOf(run(runId = 1, workflowName = "CI", conclusion = "failure", startedAtMs = NOW - 10_000))
        val issues = listOf(
            issue(number = 9, priority = IssuePriority.CRITICAL),
            issue(number = 10, priority = IssuePriority.HIGH, state = "closed"),
            issue(number = 11, priority = IssuePriority.LOW),
        )
        val summary = GitHubVoiceBrief.buildVoiceSummary(
            pullRequests = emptyList(),
            workflowRuns = runs,
            issues = issues,
            viewerLogin = VIEWER,
            nowMs = NOW,
        )
        assertEquals(
            "Blood Aura has no open pull requests, but 1 workflow is failing. 1 urgent issue needs attention.",
            summary,
        )
        assertEquals(2, summary.count { it == '.' })
    }

    @Test
    fun voiceSummary_reportsDraftsWithPendingCiAndFailingPrChecks() {
        val draft = pr(number = 1, draft = true, ci = CiCheckStatus.PENDING, review = ReviewDecision.NONE)
        val draftSummary = GitHubVoiceBrief.buildVoiceSummary(
            listOf(draft),
            viewerLogin = VIEWER,
            nowMs = NOW,
        )
        assertEquals(
            "Blood Aura has 1 draft pull request in progress while CI checks are still running.",
            draftSummary,
        )

        val failing = pr(number = 2, author = "alice", ci = CiCheckStatus.FAILURE, review = ReviewDecision.NONE)
        val failingSummary = GitHubVoiceBrief.buildVoiceSummary(
            listOf(failing),
            viewerLogin = VIEWER,
            nowMs = NOW,
        )
        assertEquals(
            "Blood Aura has 1 open pull request and 1 CI check is failing.",
            failingSummary,
        )
    }

    @Test
    fun voiceSummary_neverExceedsTwoSentences() {
        val cards = listOf(
            pr(
                number = 1,
                author = "alice",
                review = ReviewDecision.REVIEW_REQUIRED,
                ci = CiCheckStatus.PENDING,
            ),
            pr(number = 2, draft = true, ci = CiCheckStatus.SUCCESS, review = ReviewDecision.NONE),
            pr(number = 3, author = "alice", ci = CiCheckStatus.PENDING, review = ReviewDecision.CHANGES_REQUESTED),
        )
        val runs = listOf(run(runId = 1, workflowName = "CI", conclusion = "failure"))
        val issues = listOf(issue(number = 10, priority = IssuePriority.CRITICAL))
        val summary = GitHubVoiceBrief.buildVoiceSummary(cards, runs, issues, VIEWER, NOW)
        assertTrue(summary.contains("waiting for your review"))
        assertTrue(summary.contains("workflow is failing"))
        assertTrue(summary.endsWith("."))
        assertTrue(summary.count { it == '.' } in 1..2)
        assertFalse(summary.contains("\n"))
        assertFalse(summary.contains("**"))
    }

    // ── Dashboard: initial state, watchlist and filters ─────────────────────

    @Test
    fun initialState_exposesEmptyDerivedStateAndNormalizesInitialWatchlist() {
        val d = dashboard(
            initialWatchlist = listOf(
                "bad",
                "nearbycoder/blood-aura",
                "https://github.com/NearbyCoder/Blood-Aura",
                "https://github.com/nearbycoder/aura-xr-engine.git",
            ),
        )
        val state = d.current
        assertEquals(VIEWER, state.viewerLogin)
        assertEquals(listOf(REPO, OTHER_REPO), state.watchedRepos)
        assertTrue(state.pullRequests.isEmpty())
        assertTrue(state.workflowRuns.isEmpty())
        assertTrue(state.issues.isEmpty())
        assertTrue(state.triage.isEmpty())
        assertTrue(state.filter.isDefault)
        assertEquals(DashboardLens.ALL, state.lens)
        assertEquals(RepoHealth(), state.health)
        assertEquals(2, state.repoHealth.size)
        assertEquals("Blood Aura has no open pull requests and all CI checks are green.", state.voiceSummary)
        assertNull(state.pendingDiffPanelIntent)
        assertNull(state.lastRefreshError)
        assertFalse(state.isRefreshing)
        assertFalse(state.pollingEnabled)
        assertEquals(DEFAULT_GITHUB_POLL_INTERVAL_MS, state.pollIntervalMs)
        assertEquals(NOW, state.updatedAtMs)
        assertEquals(0L, state.revision)
    }

    @Test
    fun watchRepo_normalizesDedupesAndRejectsInvalidSlugs() {
        val d = dashboard()
        assertFalse(d.watchRepo("not a repo"))
        assertFalse(d.watchRepo(""))
        assertEquals(0L, d.current.revision)

        assertTrue(d.watchRepo("https://github.com/NearbyCoder/Blood-Aura.git"))
        assertEquals(listOf("NearbyCoder/Blood-Aura"), d.watchedRepos)
        assertEquals(1L, d.current.revision)

        assertFalse(d.watchRepo("nearbycoder/blood-aura"))
        assertEquals(1L, d.current.revision)

        assertTrue(d.addRepo(OTHER_REPO))
        assertEquals(listOf("NearbyCoder/Blood-Aura", OTHER_REPO), d.watchedRepos)
        assertEquals(setOf("NearbyCoder/Blood-Aura", OTHER_REPO), d.current.repoHealth.keys)
    }

    @Test
    fun unwatchRepo_removesRepoDataAndClearsActiveRepoFilter() {
        val d = dashboardWithSample()
        d.selectRepo(REPO)
        assertNotNull(d.healthForRepo(REPO))

        assertTrue(d.unwatchRepo(REPO))
        assertFalse(d.current.watchedRepos.contains(REPO))
        assertTrue(d.current.pullRequests.none { it.repo == REPO })
        assertTrue(d.current.workflowRuns.none { it.repo == REPO })
        assertTrue(d.current.issues.none { it.repo == REPO })
        assertNull(d.current.filter.repo)
        assertNull(d.healthForRepo(REPO))
        assertNotNull(d.healthForRepo(OTHER_REPO))
        assertFalse(d.unwatchRepo(REPO))
        assertFalse(d.removeRepo("invalid"))
    }

    @Test
    fun setWatchlist_replacesListDedupesAndPrunesRemovedRepoData() {
        val d = dashboard()
        d.applyPullRequests(REPO, listOf(pr(number = 1)))
        d.applyPullRequests(OTHER_REPO, listOf(pr(number = 2, repo = OTHER_REPO)))
        d.selectRepo(REPO)

        val result = d.setWatchlist(listOf(OTHER_REPO, "bad", OTHER_REPO, "https://github.com/owner/third"))
        assertEquals(listOf(OTHER_REPO, "owner/third"), result)
        assertEquals(result, d.watchedRepos)
        assertEquals(listOf(2), d.current.pullRequests.map { it.number })
        assertNull(d.current.filter.repo)
        assertEquals(setOf(OTHER_REPO, "owner/third"), d.current.repoHealth.keys)
    }

    @Test
    fun ingestPullRequests_autoWatchesReplacesRepoDataAndRecomputesTriage() {
        val d = dashboard()
        val cards = d.ingestPullRequests(REPO, pullsJson)
        assertEquals(1, cards.size)
        assertEquals(listOf(REPO), d.current.watchedRepos)
        assertEquals(1, d.current.pullRequests.size)
        assertEquals("alice", d.current.pullRequests.single().author)
        assertEquals(TriageUrgency.NEEDS_MY_REVIEW, d.current.triage.single().urgency)

        val replacement = """
            [{"number": 43, "title": "Second PR", "state": "open", "user": {"login": "bob"}}]
        """.trimIndent()
        d.ingestPullRequests(REPO, replacement)
        assertEquals(listOf(43), d.current.pullRequests.map { it.number })
        assertEquals(1, d.current.health.openPrCount)
    }

    @Test
    fun ingestPullRequests_malformedPayloadDoesNotClobberExistingData() {
        val d = dashboard()
        d.applyPullRequests(REPO, listOf(pr(number = 1)))
        assertTrue(d.ingestPullRequests(REPO, "{not valid json").isEmpty())
        assertEquals(listOf(1), d.current.pullRequests.map { it.number })

        assertTrue(d.ingestPullRequests(REPO, "[]").isEmpty())
        assertTrue(d.current.pullRequests.isEmpty())
        assertTrue(d.current.watchedRepos.contains(REPO))
    }

    @Test
    fun ingestWorkflowRunsAndIssues_updateHealthAndIssues() {
        val d = dashboard()
        val runs = d.ingestWorkflowRuns(REPO, workflowRunsJson)
        assertEquals(2, runs.size)
        assertEquals(listOf(REPO), d.current.watchedRepos)
        assertEquals(2, d.current.workflowRuns.size)
        assertEquals(100, d.current.health.ciPassRatePct)
        assertEquals(210, d.current.health.medianCiDurationSec)
        assertEquals(0, d.current.health.failingWorkflowCount)

        val issues = d.ingestIssues(REPO, issuesJson)
        assertEquals(3, issues.size)
        assertEquals(3, d.current.issues.size)
        assertEquals(IssuePriority.CRITICAL, d.current.issues.first { it.number == 10 }.priority)

        assertTrue(d.ingestWorkflowRuns(REPO, "not json").isEmpty())
        assertTrue(d.ingestIssues(REPO, "not json").isEmpty())
        assertEquals(2, d.current.workflowRuns.size)
        assertEquals(3, d.current.issues.size)
    }

    @Test
    fun multiRepoIngestion_mergesDataAndComputesTriageAndHealthAcrossRepos() {
        val d = dashboard()
        d.applyPullRequests(REPO, listOf(pr(number = 1, repo = REPO, author = "alice", review = ReviewDecision.REVIEW_REQUIRED)))
        d.applyPullRequests(OTHER_REPO, listOf(pr(number = 2, repo = OTHER_REPO, author = VIEWER, ci = CiCheckStatus.FAILURE, review = ReviewDecision.NONE)))
        d.applyWorkflowRuns(REPO, listOf(run(runId = 1, repo = REPO, conclusion = "success", durationSec = 40)))
        d.applyWorkflowRuns(
            OTHER_REPO,
            listOf(
                run(runId = 2, repo = OTHER_REPO, workflowName = "Lint", conclusion = "failure", durationSec = 80, startedAtMs = NOW - 5000),
                run(runId = 3, repo = OTHER_REPO, workflowName = "CI", conclusion = "success", durationSec = 60, startedAtMs = NOW - 4000),
            ),
        )

        assertEquals(listOf(REPO, OTHER_REPO), d.watchedRepos)
        assertEquals(2, d.current.pullRequests.size)
        assertEquals(listOf(1, 2), d.current.triage.map { it.number })
        assertEquals(TriageUrgency.NEEDS_MY_REVIEW, d.current.triage[0].urgency)
        assertEquals(TriageUrgency.CI_FAILED_MINE, d.current.triage[1].urgency)
        assertEquals(2, d.current.health.openPrCount)
        assertEquals(1, d.current.health.failingWorkflowCount)
        assertEquals(67, d.current.health.ciPassRatePct)
        assertEquals(60, d.current.health.medianCiDurationSec)
        assertEquals(0, d.healthForRepo(REPO)!!.failingWorkflowCount)
        assertEquals(1, d.healthForRepo(OTHER_REPO)!!.failingWorkflowCount)
        assertEquals(40, d.healthForRepo(REPO)!!.medianCiDurationSec)
        assertEquals(70, d.healthForRepo(OTHER_REPO)!!.medianCiDurationSec)
    }

    @Test
    fun ingestRepoSnapshot_appliesAllPayloadsInOneCommit() {
        val d = dashboard()
        val beforeRevision = d.current.revision
        val state = d.ingestRepoSnapshot(
            repo = REPO,
            pullsPayload = pullsJson,
            workflowRunsPayload = workflowRunsJson,
            issuesPayload = issuesJson,
            checksByNumber = mapOf(
                42 to """{"check_runs":[{"status":"completed","conclusion":"success"}]}""",
            ),
            reviewsByNumber = mapOf(
                42 to """[{"user":{"login":"nearbycoder"},"state":"APPROVED"}]""",
            ),
        )
        assertEquals(beforeRevision + 1, state.revision)
        assertEquals(1, state.pullRequests.size)
        assertEquals(CiCheckStatus.SUCCESS, state.pullRequests.single().ciStatus)
        assertEquals(ReviewDecision.APPROVED, state.pullRequests.single().reviewStatus)
        assertEquals(TriageUrgency.READY_TO_MERGE, state.triage.single().urgency)
        assertEquals(2, state.workflowRuns.size)
        assertEquals(3, state.issues.size)
        assertEquals(listOf(REPO), state.watchedRepos)

        val unchanged = d.ingestRepoSnapshot(REPO, pullsPayload = "{bad")
        assertEquals(state.pullRequests, unchanged.pullRequests)
    }

    // ── Dashboard: filtering, lenses, sorting ────────────────────────────────

    @Test
    fun visiblePullRequests_appliesRepoQueryAndFieldFilters() {
        val d = dashboardWithSample()
        assertEquals(listOf(2, 5, 1, 4, 3), d.visiblePullRequests().map { it.number })

        d.selectRepo(REPO)
        assertEquals(listOf(2, 1, 4), d.visiblePullRequests().map { it.number })

        d.clearFilters()
        assertEquals(0, d.current.filter.activeChipCount)
        d.setSearchQuery("DIFF PANEL")
        assertEquals(listOf(1), d.visiblePullRequests().map { it.number })

        d.setSearchQuery("#5")
        assertEquals(listOf(5), d.visiblePullRequests().map { it.number })

        d.setSearchQuery("haptics")
        assertEquals(listOf(5), d.visiblePullRequests().map { it.number })

        d.setSearchQuery("bob")
        assertEquals(listOf(5), d.visiblePullRequests().map { it.number })

        d.setSearchQuery("failure")
        assertEquals(listOf(5), d.visiblePullRequests().map { it.number })

        d.clearFilters()
        d.setUrgencyFilter(TriageUrgency.READY_TO_MERGE)
        assertEquals(listOf(1), d.visiblePullRequests().map { it.number })
        d.setUrgencyFilter(null)
        d.setCiFilter(CiCheckStatus.FAILURE)
        assertEquals(listOf(5), d.visiblePullRequests().map { it.number })
        d.setCiFilter(null)
        d.setReviewFilter(ReviewDecision.CHANGES_REQUESTED)
        assertEquals(listOf(4), d.visiblePullRequests().map { it.number })

        d.clearFilters()
        d.setLabelFilter("devtools")
        assertEquals(listOf(1), d.visiblePullRequests().map { it.number })
        assertTrue(d.current.filter.activeChipCount >= 1)
    }

    @Test
    fun visiblePullRequests_appliesMineDraftAndClosedToggles() {
        val d = dashboardWithSample()
        d.setOnlyMine(true)
        assertEquals(listOf(1, 3), d.visiblePullRequests().map { it.number })

        d.updateFilter { it.copy(includeDrafts = false) }
        assertEquals(listOf(1), d.visiblePullRequests().map { it.number })
        assertTrue(d.current.filter.activeChipCount >= 2)

        d.clearFilters()
        assertEquals(5, d.visiblePullRequests().size)
        d.updateFilter { it.copy(includeClosed = true) }
        assertEquals(6, d.visiblePullRequests().size)
        assertEquals(6, d.visiblePullRequests().last().number)

        d.setSearchQuery("merged")
        assertEquals(listOf(6), d.visiblePullRequests().map { it.number })
        d.updateFilter { it.copy(includeClosed = false) }
        assertTrue(d.visiblePullRequests().isEmpty())

        d.clearFilters()
        assertEquals(listOf(2, 5, 1, 4, 3), d.visiblePullRequests().map { it.number })
    }

    @Test
    fun lenses_filterNeedsReviewReadyCiFailingMineAndDrafts() {
        val d = dashboardWithSample()
        d.setLens(DashboardLens.NEEDS_MY_REVIEW)
        assertEquals(listOf(2), d.visiblePullRequests().map { it.number })

        d.setLens(DashboardLens.READY_TO_MERGE)
        assertEquals(listOf(1), d.visiblePullRequests().map { it.number })

        d.setLens(DashboardLens.CI_FAILING)
        assertEquals(listOf(5), d.visiblePullRequests().map { it.number })

        d.setLens(DashboardLens.MINE)
        assertEquals(listOf(1, 3), d.visiblePullRequests().map { it.number })

        d.setLens(DashboardLens.DRAFTS)
        assertEquals(listOf(3), d.visiblePullRequests().map { it.number })

        d.setLens(DashboardLens.ALL)
        assertEquals(5, d.visiblePullRequests().size)
    }

    @Test
    fun visibleWorkflowRuns_filtersByRepoQueryAndNewestFirst() {
        val d = dashboard()
        d.applyWorkflowRuns(
            REPO,
            listOf(
                run(runId = 1, repo = REPO, workflowName = "Android CI", branch = "main", startedAtMs = 1_000L),
                run(runId = 2, repo = REPO, workflowName = "Lint", branch = "feature/voice", startedAtMs = 2_000L, conclusion = "failure"),
            ),
        )
        d.applyWorkflowRuns(
            OTHER_REPO,
            listOf(run(runId = 3, repo = OTHER_REPO, workflowName = "Spatial Tests", branch = "main", startedAtMs = 3_000L)),
        )
        assertEquals(listOf(3L, 2L, 1L), d.visibleWorkflowRuns().map { it.runId })

        d.selectRepo(REPO)
        assertEquals(listOf(2L, 1L), d.visibleWorkflowRuns().map { it.runId })
        assertEquals(listOf(2L), d.visibleWorkflowRuns("lint").map { it.runId })
        assertEquals(listOf(2L), d.visibleWorkflowRuns("feature/voice").map { it.runId })
        assertEquals(listOf(2L), d.visibleWorkflowRuns("failure").map { it.runId })
    }

    @Test
    fun visibleIssues_filtersByRepoQueryAssigneeAndClosedState() {
        val d = dashboard()
        d.applyIssues(
            REPO,
            listOf(
                issue(number = 1, repo = REPO, title = "VR crash", author = "alice", assignees = listOf(VIEWER), labels = listOf("bug"), priority = IssuePriority.CRITICAL, updatedAtMs = NOW - 1000),
                issue(number = 2, repo = REPO, title = "Docs update", author = VIEWER, labels = listOf("docs"), priority = IssuePriority.LOW, updatedAtMs = NOW - 500),
                issue(number = 3, repo = REPO, title = "Closed high issue", state = "closed", priority = IssuePriority.HIGH, updatedAtMs = NOW - 2000),
            ),
        )
        d.applyIssues(
            OTHER_REPO,
            listOf(issue(number = 4, repo = OTHER_REPO, title = "Haptics drift", assignees = listOf(VIEWER), labels = listOf("haptics"), priority = IssuePriority.HIGH)),
        )

        assertEquals(listOf(1, 4, 2), d.visibleIssues().map { it.number })
        d.selectRepo(REPO)
        assertEquals(listOf(1, 2), d.visibleIssues().map { it.number })
        d.selectRepo(null)

        d.setSearchQuery("haptics")
        assertEquals(listOf(4), d.visibleIssues().map { it.number })
        d.setSearchQuery("")
        d.setLabelFilter("bug")
        assertEquals(listOf(1), d.visibleIssues().map { it.number })
        d.setLabelFilter(null)

        d.setOnlyMine(true)
        assertEquals(listOf(1, 4, 2), d.visibleIssues().map { it.number })
        d.setOnlyMine(false)

        d.updateFilter { it.copy(includeClosed = true) }
        d.selectRepo(REPO)
        assertEquals(listOf(1, 3, 2), d.visibleIssues().map { it.number })
    }

    @Test
    fun clearingFiltersAndSettingRepoNormalizesFilterValues() {
        val d = dashboardWithSample()
        d.updateFilter {
            it.copy(repo = "https://github.com/nearbycoder/blood-aura", query = "  diff  ", label = " devtools ", onlyMine = true)
        }
        assertEquals(REPO, d.current.filter.repo)
        assertEquals("diff", d.current.filter.query)
        assertEquals("devtools", d.current.filter.label)
        assertFalse(d.current.filter.isDefault)
        assertTrue(d.current.filter.activeChipCount >= 3)

        d.clearFilters()
        assertTrue(d.current.filter.isDefault)
        assertEquals(0, d.current.filter.activeChipCount)

        d.setFilter(DashboardFilter(repo = OTHER_REPO, ciStatus = CiCheckStatus.FAILURE))
        assertEquals(OTHER_REPO, d.current.filter.repo)
        d.selectRepo("https://github.com/nearbycoder/aura-xr-engine")
        assertEquals(OTHER_REPO, d.current.filter.repo)
        d.selectRepo(null)
        assertNull(d.current.filter.repo)
        assertEquals(1, d.current.filter.activeChipCount)
    }

    // ── Dashboard: diff-panel intents ───────────────────────────────────────

    @Test
    fun openDiffPanel_setsPendingIntentAndInvokesCallbackWithUrls() {
        val launched = mutableListOf<DiffPanelIntent>()
        val d = dashboard(onDiffPanelLaunch = { launched += it })
        d.applyPullRequests(
            REPO,
            listOf(pr(number = 7, repo = REPO, title = "Spatial diff", author = "alice", additions = 40, deletions = 5, changedFiles = 3)),
        )
        val beforeRevision = d.current.revision

        val intent = d.openDiffPanel(REPO, 7, source = "triage-card")
        assertNotNull(intent)
        intent!!
        assertEquals(REPO, intent.repo)
        assertEquals(7, intent.prNumber)
        assertEquals("Spatial diff", intent.title)
        assertEquals("alice", intent.author)
        assertEquals("https://github.com/$REPO/pull/7.diff", intent.diffUrl)
        assertEquals("https://github.com/$REPO/pull/7/files", intent.filesUrl)
        assertEquals(40, intent.additions)
        assertEquals(5, intent.deletions)
        assertEquals(3, intent.changedFiles)
        assertEquals(NOW, intent.createdAtMs)
        assertEquals("triage-card", intent.source)
        assertTrue(intent.id.contains("7"))
        assertTrue(intent.isForOpenPr)

        assertEquals(listOf(intent), launched)
        assertEquals(intent, d.current.pendingDiffPanelIntent)
        assertEquals(intent, d.current.lastDiffPanelIntent)
        assertEquals(intent, d.current.pendingDiffIntent)
        assertTrue(d.current.hasPendingDiffPanel)
        assertEquals(beforeRevision + 1, d.current.revision)

        val byCard = d.openDiffPanel(d.current.pullRequests.single(), source = "card-tap")
        assertNotNull(byCard)
        assertNotEquals(intent.id, byCard!!.id)
        assertEquals(2, launched.size)
    }

    @Test
    fun openDiffPanel_handlesUnknownPullRequestsAndRejectsInvalidInput() {
        val launched = mutableListOf<DiffPanelIntent>()
        val d = dashboard(onDiffPanelLaunch = { launched += it })
        val fallback = d.openDiffPanel("https://github.com/nearbycoder/blood-aura", 99)
        assertNotNull(fallback)
        assertEquals(REPO, fallback!!.repo)
        assertEquals(99, fallback.prNumber)
        assertEquals("$REPO #99", fallback.title)
        assertEquals("dashboard", fallback.source)
        assertEquals("https://github.com/$REPO/pull/99.diff", fallback.diffUrl)
        assertEquals(1, launched.size)

        assertNull(d.openDiffPanel("bad slug", 1))
        assertNull(d.openDiffPanel(REPO, 0))
        assertNull(d.openDiffPanel(REPO, -3))
        assertEquals(1, launched.size)
        assertEquals(fallback.id, d.current.pendingDiffPanelIntent?.id)
    }

    @Test
    fun consumeAndDismissDiffPanelIntent_clearPendingButKeepLastLaunched() {
        val d = dashboard()
        val first = d.openDiffPanel(REPO, 1)!!
        assertTrue(d.current.hasPendingDiffPanel)

        val consumed = d.consumeDiffPanelIntent()
        assertEquals(first, consumed)
        assertNull(d.current.pendingDiffPanelIntent)
        assertEquals(first, d.current.lastDiffPanelIntent)
        assertNull(d.consumeDiffPanelIntent())
        assertFalse(d.dismissDiffPanelIntent())

        val second = d.openDiffPanel(REPO, 2)!!
        assertEquals(second, d.current.pendingDiffPanelIntent)
        assertTrue(d.dismissDiffPanelIntent())
        assertNull(d.current.pendingDiffPanelIntent)
        assertEquals(second, d.current.lastDiffPanelIntent)
    }

    // ── Dashboard: refresh and polling ──────────────────────────────────────

    @Test
    fun refreshLifecycle_requiresWatchlistPreventsOverlapTracksSuccessAndFailure() {
        val requests = mutableListOf<GitHubRefreshRequest>()
        var now = 10_000L
        val d = dashboard(clock = { now }, onRefreshRequested = { requests += it })
        assertNull(d.beginRefresh())
        assertFalse(d.current.isRefreshing)

        d.watchRepo(REPO)
        d.watchRepo(OTHER_REPO)
        now = 20_000L
        val request = d.beginRefresh(RefreshTrigger.MANUAL)
        assertNotNull(request)
        assertEquals(listOf(REPO, OTHER_REPO), request!!.repos)
        assertEquals(RefreshTrigger.MANUAL, request.trigger)
        assertEquals(20_000L, request.requestedAtMs)
        assertEquals(listOf(request), requests)
        assertTrue(d.current.isRefreshing)
        assertEquals(RefreshTrigger.MANUAL, d.current.refreshTrigger)
        assertEquals(20_000L, d.current.refreshRequestedAtMs)
        assertNull(d.current.lastRefreshError)

        assertNull(d.beginRefresh())
        assertNull(d.requestRefresh(RefreshTrigger.POLL))

        now = 25_000L
        assertTrue(d.completeRefresh())
        assertFalse(d.current.isRefreshing)
        assertNull(d.current.refreshTrigger)
        assertEquals(25_000L, d.current.lastRefreshedAtMs)
        assertEquals(1, d.current.refreshCount)
        assertEquals(0L, d.current.nextPollAtMs)
        assertFalse(d.completeRefresh())
        assertFalse(d.failRefresh("not running"))

        assertNotNull(d.startRefresh())
        now = 30_000L
        assertTrue(d.failRefresh("rate limited"))
        assertFalse(d.current.isRefreshing)
        assertEquals("rate limited", d.current.lastRefreshError)
        assertEquals(1, d.current.failedRefreshCount)
        assertEquals(1, d.current.refreshCount)
        assertEquals(25_000L, d.current.lastRefreshedAtMs)

        assertNotNull(d.beginRefresh())
        assertNull(d.current.lastRefreshError)
        d.failRefresh("   ")
        assertEquals("GitHub refresh failed", d.current.lastRefreshError)
        d.dismissRefreshError()
        assertNull(d.current.lastRefreshError)
    }

    @Test
    fun polling_tickDispatchesRequestsAtIntervalAndReschedulesAfterCompletion() {
        val requests = mutableListOf<GitHubRefreshRequest>()
        var now = 1_000_000L
        val d = dashboard(clock = { now }, onRefreshRequested = { requests += it })
        d.watchRepo(REPO)
        d.setPollingEnabled(true, now)
        assertTrue(d.current.pollingEnabled)
        assertTrue(d.current.isPollingActive)
        assertEquals(now + 60_000L, d.current.nextPollAtMs)

        assertFalse(d.tick(now + 59_999L))
        now += 60_000L
        assertTrue(d.tick(now))
        assertEquals(1, requests.size)
        assertEquals(RefreshTrigger.POLL, requests.single().trigger)
        assertEquals(listOf(REPO), requests.single().repos)
        assertEquals(now, requests.single().requestedAtMs)
        assertTrue(d.current.isRefreshing)
        assertFalse(d.current.isPollingActive)
        assertFalse(d.tick(now + 120_000L))

        val completedAt = now + 5_000L
        assertTrue(d.completeRefresh(completedAt))
        assertEquals(completedAt + 60_000L, d.current.nextPollAtMs)
        assertFalse(d.tick(completedAt + 59_999L))
        now = completedAt + 60_000L
        assertTrue(d.tick(now))
        assertEquals(2, requests.size)
        assertTrue(d.completeRefresh(now + 1_000L))
        assertEquals(2, d.current.refreshCount)

        d.setPollingEnabled(false, now)
        assertFalse(d.current.pollingEnabled)
        assertEquals(0L, d.current.nextPollAtMs)
        assertFalse(d.tick(now + 1_000_000L))
    }

    @Test
    fun polling_clampsIntervalAndReschedulesWhenChanged() {
        val d = dashboard()
        d.watchRepo(REPO)
        d.setPollIntervalMs(100L, NOW)
        assertEquals(MIN_GITHUB_POLL_INTERVAL_MS, d.current.pollIntervalMs)
        d.setPollIntervalMs(99_999_999L, NOW)
        assertEquals(MAX_GITHUB_POLL_INTERVAL_MS, d.current.pollIntervalMs)
        d.setPollIntervalMs(30_000L, NOW)
        assertEquals(30_000L, d.current.pollIntervalMs)

        d.setPollingEnabled(true, NOW)
        assertEquals(NOW + 30_000L, d.current.nextPollAtMs)
        d.setPollIntervalMs(45_000L, NOW + 10_000L)
        assertEquals(NOW + 55_000L, d.current.nextPollAtMs)
        d.updatePollInterval(15_000L, NOW + 20_000L)
        assertEquals(15_000L, d.current.pollIntervalMs)
        assertEquals(NOW + 35_000L, d.current.nextPollAtMs)
        assertFalse(d.tick(NOW + 34_999L))
        assertTrue(d.tick(NOW + 35_000L))
    }

    @Test
    fun polling_emptyWatchlistAndFailedRefreshRescheduleCorrectly() {
        val requests = mutableListOf<GitHubRefreshRequest>()
        var now = 500_000L
        val d = dashboard(clock = { now }, onRefreshRequested = { requests += it })
        d.setPollingEnabled(true, now)
        assertFalse(d.tick(now + 60_000L))
        assertNull(d.beginRefresh())
        assertTrue(requests.isEmpty())

        d.watchRepo(REPO)
        d.setPollingEnabled(false, now)
        d.setPollIntervalMs(20_000L, now)
        d.setPollingEnabled(true, now)
        assertEquals(now + 20_000L, d.current.nextPollAtMs)
        now += 20_000L
        assertTrue(d.tick(now))
        assertTrue(d.failRefresh("offline", now + 2_000L))
        assertEquals(now + 22_000L, d.current.nextPollAtMs)
        assertFalse(d.tick(now + 21_999L))
        assertTrue(d.tick(now + 22_000L))
        assertEquals(2, requests.size)
        assertEquals(RefreshTrigger.POLL, requests.last().trigger)
    }

    @Test
    fun polling_callbackCanCompleteRefreshSynchronously() {
        var callbackDashboard: GitHubSpatialDashboard? = null
        var completedAt = 0L
        val d = GitHubSpatialDashboard(
            viewerLogin = VIEWER,
            clock = { 100_000L },
            onRefreshRequested = { request ->
                completedAt = request.requestedAtMs + 500L
                callbackDashboard?.completeRefresh(request.requestedAtMs + 500L)
            },
        )
        callbackDashboard = d
        d.watchRepo(REPO)
        d.setPollingEnabled(true, 100_000L)

        assertTrue(d.tick(160_000L))
        assertFalse(d.current.isRefreshing)
        assertEquals(160_500L, completedAt)
        assertEquals(160_500L, d.current.lastRefreshedAtMs)
        assertEquals(160_500L + 60_000L, d.current.nextPollAtMs)
        assertEquals(1, d.current.refreshCount)
    }

    @Test
    fun initialPollingEnabled_schedulesFirstPollFromConstructionTime() {
        val d = dashboard(
            clock = { NOW },
            initialWatchlist = listOf(REPO),
            initialPollIntervalMs = 30_000L,
            initialPollingEnabled = true,
        )
        assertTrue(d.current.pollingEnabled)
        assertEquals(30_000L, d.current.pollIntervalMs)
        assertEquals(NOW + 30_000L, d.current.nextPollAtMs)
        assertTrue(d.tick(NOW + 30_000L))
        assertTrue(d.current.isRefreshing)
        assertEquals(RefreshTrigger.POLL, d.current.refreshTrigger)
    }

    // ── Dashboard: voice summary, state flow, end-to-end ────────────────────

    @Test
    fun buildVoiceSummary_tracksIngestedStateAndMatchesStateField() {
        val d = dashboard()
        d.applyPullRequests(REPO, listOf(pr(number = 1), pr(number = 2)))
        assertEquals(
            "Blood Aura has 2 pull requests ready to merge and all CI checks are green.",
            d.buildVoiceSummary(),
        )
        assertEquals(d.current.voiceSummary, d.buildVoiceSummary())

        d.applyWorkflowRuns(REPO, listOf(run(runId = 1, workflowName = "Android CI", conclusion = "failure")))
        assertTrue(d.buildVoiceSummary().contains("1 workflow is failing"))
        assertEquals(d.current.voiceSummary, d.buildVoiceSummary())
    }

    @Test
    fun endToEnd_ingestPullChecksReviewsWorkflowsAndIssues() {
        val d = dashboard()
        val checksOk = """{"total_count":1,"check_runs":[{"status":"completed","conclusion":"success"}]}"""
        val reviewsOk = """[{"user":{"login":"nearbycoder"},"state":"APPROVED"}]"""
        d.ingestPullRequests(REPO, pullsJson, mapOf(42 to checksOk), mapOf(42 to reviewsOk))

        val runsPayload = """
            {
              "total_count": 1,
              "workflow_runs": [
                {
                  "id": 501,
                  "name": "Android CI",
                  "head_branch": "main",
                  "head_sha": "abc1234def5678",
                  "status": "completed",
                  "conclusion": "success",
                  "run_started_at": "2026-12-27T09:00:00Z",
                  "updated_at": "2026-12-27T09:03:00Z",
                  "repository": {"full_name": "nearbycoder/blood-aura"}
                }
              ]
            }
        """.trimIndent()
        d.ingestWorkflowRuns(REPO, runsPayload)
        d.ingestIssues(REPO, issuesJson)

        val state = d.current
        assertEquals(listOf(REPO), state.watchedRepos)
        assertEquals(1, state.pullRequests.size)
        assertEquals(TriageUrgency.READY_TO_MERGE, state.triage.single().urgency)
        assertEquals(1, state.readyToMergeCount)
        assertEquals(0, state.ciFailedCount)
        assertEquals(1, state.health.openPrCount)
        assertEquals(100, state.health.ciPassRatePct)
        assertEquals(0, state.health.failingWorkflowCount)
        assertEquals(180, state.health.medianCiDurationSec)
        assertEquals(3, state.issues.size)
        assertEquals(
            "Blood Aura has 1 pull request ready to merge and all CI checks are green. 1 urgent issue needs attention.",
            state.voiceSummary,
        )
        assertEquals(state, d.state.value)
    }

    @Test
    fun stateFlow_emitsUpdatedStatesOnMutation() = runBlocking {
        val d = dashboard()
        val emissions = mutableListOf<GitHubDashboardState>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            d.state.collect { emissions += it }
        }
        assertTrue(emissions.isNotEmpty())
        assertEquals(0, emissions.first().watchedRepos.size)

        d.watchRepo(REPO)
        yield()
        d.applyPullRequests(REPO, listOf(pr(number = 1)))
        yield()
        assertTrue(emissions.size >= 3)
        assertEquals(listOf(REPO), emissions.last().watchedRepos)
        assertEquals(1, emissions.last().pullRequests.size)
        assertEquals(2, emissions.last().revision)

        d.setSearchQuery("nomatch")
        assertTrue(d.visiblePullRequests().isEmpty())
        job.cancel()
    }
}
