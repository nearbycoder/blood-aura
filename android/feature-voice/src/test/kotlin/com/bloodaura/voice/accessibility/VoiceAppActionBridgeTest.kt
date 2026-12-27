package com.bloodaura.voice.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceAppActionBridgeTest {

    // ── Test fixtures ────────────────────────────────────────────────────────

    private fun node(
        id: String,
        text: String = "",
        desc: String = "",
        className: String = "android.widget.TextView",
        clickable: Boolean = false,
        scrollable: Boolean = false,
        editable: Boolean = false,
        focused: Boolean = false,
        left: Int = 0,
        top: Int = 0,
        right: Int = 100,
        bottom: Int = 40,
        password: Boolean = false,
        visible: Boolean = true,
        enabled: Boolean = true,
        children: List<SpatialUiNode> = emptyList(),
    ): SpatialUiNode = SpatialUiNode(
        nodeId = id,
        text = text,
        contentDescription = desc,
        className = className,
        clickable = clickable,
        scrollable = scrollable,
        editable = editable,
        focused = focused,
        boundsLeft = left,
        boundsTop = top,
        boundsRight = right,
        boundsBottom = bottom,
        children = children,
        isPassword = password,
        enabled = enabled,
        visible = visible,
    )

    private fun sampleScreen(): SpatialUiNode {
        val header = node(id = "header", text = "Aura Video Player", top = 0, left = 0)
        val subscribe = node(
            id = "subscribe",
            text = "Subscribe",
            clickable = true,
            top = 100,
            left = 20,
            right = 180,
            bottom = 150,
        )
        val share = node(
            id = "share",
            text = "Share",
            desc = "Share this video",
            clickable = true,
            top = 160,
            left = 20,
            right = 180,
            bottom = 210,
        )
        val comment = node(
            id = "comment",
            text = "",
            desc = "Add a comment",
            className = "android.widget.EditText",
            editable = true,
            focused = true,
            top = 260,
            left = 20,
            right = 300,
            bottom = 320,
            password = false,
        )
        val list = node(
            id = "list",
            className = "androidx.recyclerview.widget.RecyclerView",
            scrollable = true,
            top = 400,
            left = 0,
            right = 400,
            bottom = 800,
        )
        val label = node(id = "label", text = "Like", clickable = false, top = 500, left = 0)
        val likeButton = node(
            id = "like",
            text = "Like",
            clickable = true,
            top = 520,
            left = 0,
            right = 100,
            bottom = 570,
        )
        return node(
            id = "root",
            className = "android.widget.FrameLayout",
            left = 0,
            top = 0,
            right = 400,
            bottom = 800,
            children = listOf(header, subscribe, share, comment, list, label, likeButton),
        )
    }

    private fun passwordTree(): SpatialUiNode {
        val title = node(id = "title", text = "Sign in", top = 0)
        val email = node(
            id = "email",
            text = "Email address",
            className = "android.widget.EditText",
            editable = true,
            focused = true,
            top = 80,
        )
        val password = node(
            id = "password",
            text = "dummyPasswordEntry",
            desc = "PIN field",
            className = "android.widget.EditText",
            editable = true,
            clickable = true,
            top = 140,
            password = true,
        )
        val passwordChild = node(
            id = "password-child",
            text = "nestedPrivateEntry",
            top = 145,
            password = true,
        )
        val secretContainer = password.copy(children = listOf(passwordChild))
        val pinNote = node(id = "note", text = "Reset PIN required", top = 220)
        val signIn = node(id = "signin", text = "Sign in", clickable = true, top = 280)
        return node(
            id = "auth-root",
            className = "android.widget.FrameLayout",
            left = 0,
            top = 0,
            right = 400,
            bottom = 800,
            children = listOf(title, email, secretContainer, pinNote, signIn),
        )
    }

    private class RecordingExecutor : UiActionExecutor {
        val events = mutableListOf<String>()
        val spoken = mutableListOf<String>()
        val clickedNodes = mutableListOf<SpatialUiNode>()
        val inputPairs = mutableListOf<Pair<SpatialUiNode, String>>()
        var clickResult = true
        var inputResult = true
        var scrollResult = true
        var backResult = true
        var homeResult = true
        var overlayResult = true

        override fun click(node: SpatialUiNode): Boolean {
            events += "click:${node.nodeId}"
            clickedNodes += node
            return clickResult
        }

        override fun longClick(node: SpatialUiNode): Boolean {
            events += "longClick:${node.nodeId}"
            clickedNodes += node
            return clickResult
        }

        override fun scroll(direction: ScrollDirection): Boolean {
            events += "scroll:${direction.name}"
            return scrollResult
        }

        override fun inputText(node: SpatialUiNode, text: String): Boolean {
            events += "input:${node.nodeId}"
            inputPairs += node to text
            return inputResult
        }

        override fun clearText(node: SpatialUiNode): Boolean {
            events += "clear:${node.nodeId}"
            return clickResult
        }

        override fun back(): Boolean {
            events += "back"
            return backResult
        }

        override fun home(): Boolean {
            events += "home"
            return homeResult
        }

        override fun showNumberOverlay(labels: List<NumberedNode>): Boolean {
            events += "overlay:${labels.joinToString(",") { it.number.toString() }}"
            return overlayResult
        }

        override fun hideNumberOverlay(): Boolean {
            events += "hideOverlay"
            return true
        }

        override fun speak(text: String) {
            spoken += text
        }
    }

    // ── Number label assignment ──────────────────────────────────────────────

    @Test
    fun assignNumberLabelsAssignsOneIndexedBadgesInReadingOrder() {
        val labels = assignNumberLabels(sampleScreen())
        assertEquals(listOf(1, 2, 3, 4, 5), labels.map { it.number })
        assertEquals(
            listOf("subscribe", "share", "comment", "list", "like"),
            labels.map { it.node.nodeId },
        )
    }

    @Test
    fun assignNumberLabelsUsesTopThenLeftForReadingOrder() {
        val tree = node(
            id = "root",
            children = listOf(
                node(id = "bottom", text = "Bottom", clickable = true, left = 0, top = 300),
                node(id = "right", text = "Right", clickable = true, left = 200, top = 100),
                node(id = "left", text = "Left", clickable = true, left = 20, top = 100),
                node(id = "top", text = "Top", clickable = true, left = 0, top = 50),
            ),
        )
        assertEquals(listOf("top", "left", "right", "bottom"), assignNumberLabels(tree).map { it.node.nodeId })
    }

    @Test
    fun assignNumberLabelsTieBreaksByTraversalOrder() {
        val tree = node(
            id = "root",
            children = listOf(
                node(id = "first", text = "First", clickable = true, left = 0, top = 10),
                node(id = "second", text = "Second", clickable = true, left = 0, top = 10),
            ),
        )
        assertEquals(listOf("first", "second"), assignNumberLabels(tree).map { it.node.nodeId })
    }

    @Test
    fun assignNumberLabelsSkipsNonInteractiveInvisibleDisabledAndContainers() {
        val tree = node(
            id = "root",
            children = listOf(
                node(id = "text", text = "Plain text"),
                node(id = "hidden", text = "Hidden", clickable = true, visible = false),
                node(id = "disabled", text = "Disabled", clickable = true, enabled = false),
                node(id = "visible", text = "Visible", clickable = true),
            ),
        )
        assertEquals(listOf("visible"), assignNumberLabels(tree).map { it.node.nodeId })
    }

    @Test
    fun assignNumberLabelsIncludesInteractiveRoot() {
        val root = node(id = "root", text = "Tap anywhere", clickable = true)
        assertEquals(listOf(1), assignNumberLabels(root).map { it.number })
    }

    @Test
    fun assignNumberLabelsIncludesEditableAndScrollableNodes() {
        val tree = node(
            id = "root",
            children = listOf(
                node(id = "edit", editable = true, top = 0),
                node(id = "scroll", scrollable = true, top = 100),
            ),
        )
        assertEquals(listOf("edit", "scroll"), assignNumberLabels(tree).map { it.node.nodeId })
    }

    @Test
    fun assignNumberLabelsReturnsEmptyForNullAndEmptyTree() {
        assertTrue(assignNumberLabels(null).isEmpty())
        assertTrue(assignNumberLabels(node(id = "root")).isEmpty())
        assertTrue(numberLabelMap(null).isEmpty())
    }

    @Test
    fun assignNumberLabelsIsDeterministicAcrossCalls() {
        val tree = sampleScreen()
        val first = assignNumberLabels(tree).map { it.node.nodeId to it.number }
        val second = assignNumberLabels(tree).map { it.node.nodeId to it.number }
        assertEquals(first, second)
    }

    @Test
    fun numberLabelMapMapsBadgeToNode() {
        val map = numberLabelMap(sampleScreen())
        assertEquals(5, map.size)
        assertEquals("subscribe", map[1]?.nodeId)
        assertEquals("like", map[5]?.nodeId)
    }

    // ── Fuzzy target resolution ──────────────────────────────────────────────

    @Test
    fun resolveTargetMatchesExactNumberBadge() {
        val result = resolveTarget(sampleScreen(), "1")
        assertTrue(result is ResolvedTarget.Single)
        assertEquals("subscribe", (result as ResolvedTarget.Single).node.nodeId)
        assertEquals(1, result.number)
    }

    @Test
    fun resolveTargetMatchesNumberWithHashAndWordPrefix() {
        assertEquals("share", (resolveTarget(sampleScreen(), "#2") as ResolvedTarget.Single).node.nodeId)
        assertEquals("comment", (resolveTarget(sampleScreen(), "number 3") as ResolvedTarget.Single).node.nodeId)
        assertEquals("like", (resolveTarget(sampleScreen(), "tap 5") as ResolvedTarget.Single).node.nodeId)
    }

    @Test
    fun resolveTargetReturnsNotFoundForMissingNumberBadge() {
        assertEquals(ResolvedTarget.NotFound, resolveTarget(sampleScreen(), "99"))
    }

    @Test
    fun resolveTargetMatchesExactTextCaseInsensitively() {
        val result = resolveTarget(sampleScreen(), "subscribe")
        assertTrue(result is ResolvedTarget.Single)
        assertEquals("subscribe", (result as ResolvedTarget.Single).node.nodeId)
    }

    @Test
    fun resolveTargetMatchesExactContentDescription() {
        val result = resolveTarget(sampleScreen(), "Share this video")
        assertTrue(result is ResolvedTarget.Single)
        assertEquals("share", (result as ResolvedTarget.Single).node.nodeId)
    }

    @Test
    fun resolveTargetMatchesPrefix() {
        val result = resolveTarget(sampleScreen(), "sub")
        assertTrue(result is ResolvedTarget.Single)
        assertEquals("subscribe", (result as ResolvedTarget.Single).node.nodeId)
    }

    @Test
    fun resolveTargetMatchesSubstring() {
        val result = resolveTarget(sampleScreen(), "comment")
        assertTrue(result is ResolvedTarget.Single)
        assertEquals("comment", (result as ResolvedTarget.Single).node.nodeId)
    }

    @Test
    fun resolveTargetMatchesTokenOverlap() {
        val tree = node(
            id = "root",
            children = listOf(
                node(id = "channel", text = "Subscribe to my channel", clickable = true, top = 0),
                node(id = "plain", text = "Subscribe", clickable = true, top = 100),
            ),
        )
        val result = resolveTarget(tree, "subscribe channel")
        assertTrue(result is ResolvedTarget.Single)
        assertEquals("channel", (result as ResolvedTarget.Single).node.nodeId)
    }

    @Test
    fun resolveTargetExactMatchBeatsSubstringMatch() {
        val tree = node(
            id = "root",
            children = listOf(
                node(id = "long", text = "Subscribe to newsletter", clickable = true, top = 0),
                node(id = "exact", text = "Subscribe", clickable = true, top = 100),
            ),
        )
        val result = resolveTarget(tree, "Subscribe")
        assertTrue(result is ResolvedTarget.Single)
        assertEquals("exact", (result as ResolvedTarget.Single).node.nodeId)
    }

    @Test
    fun resolveTargetReturnsAmbiguousForDuplicateExactLabels() {
        val tree = node(
            id = "root",
            children = listOf(
                node(id = "a", text = "Subscribe", clickable = true, top = 0),
                node(id = "b", text = "Subscribe", clickable = true, top = 100),
            ),
        )
        val result = resolveTarget(tree, "Subscribe")
        assertTrue(result is ResolvedTarget.Ambiguous)
        assertEquals(listOf("a", "b"), (result as ResolvedTarget.Ambiguous).candidates.map { it.nodeId })
    }

    @Test
    fun resolveTargetReturnsAmbiguousForTiedSubstringMatches() {
        val tree = node(
            id = "root",
            children = listOf(
                node(id = "dark", text = "Dark mode", clickable = true, top = 0),
                node(id = "light", text = "Light mode", clickable = true, top = 100),
            ),
        )
        val result = resolveTarget(tree, "mode")
        assertTrue(result is ResolvedTarget.Ambiguous)
        assertEquals(2, (result as ResolvedTarget.Ambiguous).candidates.size)
    }

    @Test
    fun resolveTargetReturnsNotFoundWhenNoMatch() {
        assertEquals(ResolvedTarget.NotFound, resolveTarget(sampleScreen(), "definitely absent"))
    }

    @Test
    fun resolveTargetReturnsNotFoundForBlankQueryOrNullRoot() {
        assertEquals(ResolvedTarget.NotFound, resolveTarget(sampleScreen(), "  "))
        assertEquals(ResolvedTarget.NotFound, resolveTarget(null, "Subscribe"))
    }

    @Test
    fun resolveTargetIgnoresNonInteractiveNodes() {
        val tree = node(
            id = "root",
            children = listOf(
                node(id = "label", text = "Subscribe", clickable = false),
                node(id = "button", text = "Share", clickable = true),
            ),
        )
        assertEquals(ResolvedTarget.NotFound, resolveTarget(tree, "Subscribe"))
        assertTrue(resolveTarget(tree, "Share") is ResolvedTarget.Single)
    }

    // ── Intent parser ────────────────────────────────────────────────────────

    @Test
    fun parserHandlesClickIntent() {
        val intent = parseVoiceUiIntent("Click Subscribe")
        assertEquals(VoiceActionType.CLICK, intent.type)
        assertEquals("Subscribe", intent.query)
    }

    @Test
    fun parserHandlesTapNumber() {
        val intent = parseVoiceUiIntent("Tap 4")
        assertEquals(VoiceActionType.CLICK, intent.type)
        assertEquals("4", intent.query)
    }

    @Test
    fun parserHandlesLongClickAndLongPress() {
        val longClick = parseVoiceUiIntent("long click Subscribe")
        assertEquals(VoiceActionType.LONG_CLICK, longClick.type)
        assertEquals("Subscribe", longClick.query)
        val longPress = parseVoiceUiIntent("Long press share")
        assertEquals(VoiceActionType.LONG_CLICK, longPress.type)
        assertEquals("share", longPress.query)
    }

    @Test
    fun parserHandlesAllFourScrollDirections() {
        assertEquals(VoiceActionType.SCROLL_DOWN, parseVoiceUiIntent("Scroll down").type)
        assertEquals(VoiceActionType.SCROLL_UP, parseVoiceUiIntent("scroll up").type)
        assertEquals(VoiceActionType.SCROLL_LEFT, parseVoiceUiIntent("swipe left").type)
        assertEquals(VoiceActionType.SCROLL_RIGHT, parseVoiceUiIntent("page right").type)
    }

    @Test
    fun parserPreservesInputTextCaseAndSpacing() {
        val intent = parseVoiceUiIntent("Type hello world")
        assertEquals(VoiceActionType.INPUT_TEXT, intent.type)
        assertEquals("hello world", intent.text)
    }

    @Test
    fun parserStripsQuotesAroundInputText() {
        val intent = parseVoiceUiIntent("Enter \"Hello Aura\"")
        assertEquals(VoiceActionType.INPUT_TEXT, intent.type)
        assertEquals("Hello Aura", intent.text)
    }

    @Test
    fun parserHandlesClearTextVariants() {
        assertEquals(VoiceActionType.CLEAR_TEXT, parseVoiceUiIntent("clear text").type)
        assertEquals(VoiceActionType.CLEAR_TEXT, parseVoiceUiIntent("clear the field").type)
        assertEquals(VoiceActionType.CLEAR_TEXT, parseVoiceUiIntent("erase").type)
    }

    @Test
    fun parserHandlesBackAndHome() {
        assertEquals(VoiceActionType.BACK, parseVoiceUiIntent("back").type)
        assertEquals(VoiceActionType.BACK, parseVoiceUiIntent("go back").type)
        assertEquals(VoiceActionType.BACK, parseVoiceUiIntent("press back").type)
        assertEquals(VoiceActionType.HOME, parseVoiceUiIntent("home").type)
        assertEquals(VoiceActionType.HOME, parseVoiceUiIntent("go home").type)
    }

    @Test
    fun parserHandlesShowNumbersPhrases() {
        assertEquals(VoiceActionType.SHOW_NUMBERS, parseVoiceUiIntent("Number the buttons").type)
        assertEquals(VoiceActionType.SHOW_NUMBERS, parseVoiceUiIntent("show numbers").type)
        assertEquals(VoiceActionType.SHOW_NUMBERS, parseVoiceUiIntent("show me the labels").type)
        assertEquals(VoiceActionType.SHOW_NUMBERS, parseVoiceUiIntent("label the controls").type)
    }

    @Test
    fun parserHandlesHideNumbersPhrases() {
        assertEquals(VoiceActionType.HIDE_NUMBERS, parseVoiceUiIntent("Hide numbers").type)
        assertEquals(VoiceActionType.HIDE_NUMBERS, parseVoiceUiIntent("hide labels").type)
        assertEquals(VoiceActionType.HIDE_NUMBERS, parseVoiceUiIntent("remove numbers").type)
    }

    @Test
    fun parserHandlesReadVisibleTextPhrases() {
        assertEquals(VoiceActionType.READ_VISIBLE_TEXT, parseVoiceUiIntent("Read this page").type)
        assertEquals(VoiceActionType.READ_VISIBLE_TEXT, parseVoiceUiIntent("read the screen").type)
        assertEquals(VoiceActionType.READ_VISIBLE_TEXT, parseVoiceUiIntent("what's on screen").type)
        assertEquals(VoiceActionType.READ_VISIBLE_TEXT, parseVoiceUiIntent("read this").type)
    }

    @Test
    fun parserReturnsUnknownForUnrecognizedOrBlankUtterance() {
        assertEquals(VoiceActionType.UNKNOWN, parseVoiceUiIntent("dance for me").type)
        assertEquals(VoiceActionType.UNKNOWN, parseVoiceUiIntent("   ").type)
        assertEquals(VoiceActionType.UNKNOWN, parseVoiceUiIntent("").type)
    }

    @Test
    fun parserIgnoresTrailingPunctuationAndLeadingOn() {
        val intent = VoiceUiIntentParser.parse("Click on Subscribe.")
        assertEquals(VoiceActionType.CLICK, intent.type)
        assertEquals("Subscribe", intent.query)
    }

    // ── Read-aloud summary & sensitive guard ─────────────────────────────────

    @Test
    fun readableSummaryIsInReadingOrder() {
        val summary = extractReadableSummary(sampleScreen())
        assertTrue(summary.startsWith("Aura Video Player"))
        val subscribeIndex = summary.indexOf("Subscribe")
        val shareIndex = summary.indexOf("Share this video")
        val likeIndex = summary.indexOf("Like")
        assertTrue(subscribeIndex > 0)
        assertTrue(shareIndex > subscribeIndex)
        assertTrue(likeIndex > shareIndex)
    }

    @Test
    fun readableSummaryExcludesPasswordFieldsAndTheirSubtree() {
        val summary = extractReadableSummary(passwordTree())
        assertTrue(summary.contains("Sign in"))
        assertTrue(summary.contains("Email address"))
        assertFalse(summary.contains("dummyPasswordEntry"))
        assertFalse(summary.contains("PIN field"))
        assertFalse(summary.contains("nestedPrivateEntry"))
        assertTrue(summary.contains("Reset PIN required"))
    }

    @Test
    fun readableSummaryCapsLengthForNeuTts() {
        val longText = "This is a long sentence intended to exceed the cap. ".repeat(10)
        val tree = node(id = "root", children = listOf(node(id = "body", text = longText)))
        val capped = extractReadableSummary(tree, maxChars = 40)
        assertTrue(capped.length <= 40)
        assertTrue(capped.endsWith("…"))
    }

    @Test
    fun readableSummaryReturnsEmptyForNullOrNoText() {
        assertEquals("", extractReadableSummary(null))
        assertEquals("", extractReadableSummary(node(id = "root")))
    }

    @Test
    fun passwordNodeFlagsSensitiveAndHasSafeLabel() {
        val password = node(id = "p", text = "dummyPasswordEntry", password = true)
        assertTrue(password.isSensitive)
        assertEquals("password field", password.safeLabel)
        assertEquals("password field", password.label.let { if (password.isSensitive) "password field" else it })
    }

    @Test
    fun nonPasswordNodeIsNotSensitive() {
        val field = node(id = "email", text = "Email", editable = true)
        assertFalse(field.isSensitive)
        assertEquals("Email", field.safeLabel)
    }

    // ── Bridge: show/hide and click ──────────────────────────────────────────

    @Test
    fun bridgeStartsWithEmptyState() {
        val bridge = VoiceAppActionBridge(RecordingExecutor())
        assertFalse(bridge.state.value.numbersVisible)
        assertTrue(bridge.state.value.numberLabels.isEmpty())
        assertNull(bridge.state.value.lastResult)
        assertNull(bridge.state.value.root)
    }

    @Test
    fun bridgeShowNumbersUpdatesStateAndOverlaySink() {
        val executor = RecordingExecutor()
        val bridge = VoiceAppActionBridge(executor)
        val result = bridge.handleUtterance("number the buttons", sampleScreen())

        assertTrue(result.success)
        assertTrue(bridge.state.value.numbersVisible)
        assertEquals(5, bridge.state.value.numberLabels.size)
        assertEquals(listOf(1, 2, 3, 4, 5), bridge.state.value.numberLabels.map { it.number })
        assertTrue(executor.events.contains("overlay:1,2,3,4,5"))
        assertEquals(VoiceActionType.SHOW_NUMBERS, bridge.state.value.lastIntent?.type)
    }

    @Test
    fun bridgeHideNumbersClearsStateAndSinkOverlay() {
        val executor = RecordingExecutor()
        val bridge = VoiceAppActionBridge(executor)
        bridge.showNumbers(sampleScreen())
        val result = bridge.handleUtterance("hide numbers")

        assertTrue(result.success)
        assertFalse(bridge.state.value.numbersVisible)
        assertTrue(bridge.state.value.numberLabels.isEmpty())
        assertTrue(executor.events.contains("hideOverlay"))
    }

    @Test
    fun bridgeClickBySpokenTextInvokesSinkAndReportsSuccess() {
        val executor = RecordingExecutor()
        val bridge = VoiceAppActionBridge(executor)
        val result = bridge.handleUtterance("Click Subscribe", sampleScreen())

        assertTrue(result.success)
        assertEquals(VoiceActionType.CLICK, result.action)
        assertEquals("subscribe", result.resolvedNode?.nodeId)
        assertEquals(1, result.targetNumber)
        assertEquals(listOf("click:subscribe"), executor.events)
        assertTrue(result.spokenFeedback.contains("Subscribe"))
        assertEquals(result.spokenFeedback, bridge.state.value.lastSpokenFeedback)
    }

    @Test
    fun bridgeClickByNumberAfterShowNumbersWorks() {
        val executor = RecordingExecutor()
        val bridge = VoiceAppActionBridge(executor)
        bridge.showNumbers(sampleScreen())
        val result = bridge.handleUtterance("Tap 3")

        assertTrue(result.success)
        assertEquals("comment", result.resolvedNode?.nodeId)
        assertTrue(executor.events.contains("click:comment"))
    }

    @Test
    fun bridgeClickPassesRootAsFirstArgumentOverload() {
        val executor = RecordingExecutor()
        val bridge = VoiceAppActionBridge(executor)
        val result = bridge.handleUtterance(sampleScreen(), "tap Share")
        assertTrue(result.success)
        assertEquals("share", result.resolvedNode?.nodeId)
        assertEquals(listOf("click:share"), executor.events)
    }

    @Test
    fun bridgeLongClickInvokesLongClickSink() {
        val executor = RecordingExecutor()
        val bridge = VoiceAppActionBridge(executor)
        val result = bridge.handleUtterance("long press Like", sampleScreen())

        assertTrue(result.success)
        assertEquals(VoiceActionType.LONG_CLICK, result.action)
        assertEquals(listOf("longClick:like"), executor.events)
    }

    @Test
    fun bridgeAmbiguousClickReportsCandidatesWithoutAction() {
        val executor = RecordingExecutor()
        val bridge = VoiceAppActionBridge(executor)
        val tree = node(
            id = "root",
            children = listOf(
                node(id = "a", text = "Subscribe", clickable = true, top = 0),
                node(id = "b", text = "Subscribe", clickable = true, top = 100),
            ),
        )
        val result = bridge.handleUtterance("Click Subscribe", tree)

        assertFalse(result.success)
        assertEquals(listOf("a", "b"), result.ambiguousCandidates.map { it.nodeId })
        assertEquals(listOf("a", "b"), bridge.state.value.ambiguousCandidates.map { it.nodeId })
        assertTrue(result.spokenFeedback.startsWith("Did you mean"))
        assertTrue(executor.events.isEmpty())
    }

    @Test
    fun bridgeNotFoundClickReportsFailure() {
        val executor = RecordingExecutor()
        val bridge = VoiceAppActionBridge(executor)
        val result = bridge.handleUtterance("Click Nonexistent", sampleScreen())

        assertFalse(result.success)
        assertTrue(result.spokenFeedback.contains("couldn't find"))
        assertTrue(executor.events.isEmpty())
    }

    @Test
    fun bridgeClickFailureFromSinkReportsError() {
        val executor = RecordingExecutor().apply { clickResult = false }
        val bridge = VoiceAppActionBridge(executor)
        val result = bridge.handleUtterance("Click Subscribe", sampleScreen())

        assertFalse(result.success)
        assertEquals("click action failed", result.error)
        assertTrue(result.spokenFeedback.contains("Couldn't"))
    }

    @Test
    fun bridgeClickOnSensitiveFieldNeverEchoesFieldContents() {
        val executor = RecordingExecutor()
        val bridge = VoiceAppActionBridge(executor)
        val result = bridge.handleUtterance("Click PIN field", passwordTree())

        assertTrue(result.success)
        assertTrue(result.spokenFeedback.contains("password field"))
        assertFalse(result.spokenFeedback.contains("dummyPasswordEntry"))
        assertFalse(result.spokenFeedback.contains("PIN field"))
        assertTrue(executor.spoken.none { it.contains("dummyPasswordEntry") })
    }

    // ── Bridge: scroll / navigation / input ──────────────────────────────────

    @Test
    fun bridgeScrollActionsCallSinkWithDirection() {
        val executor = RecordingExecutor()
        val bridge = VoiceAppActionBridge(executor)
        assertTrue(bridge.handleUtterance("scroll down", sampleScreen()).success)
        assertTrue(bridge.handleUtterance("scroll up", sampleScreen()).success)
        assertTrue(bridge.handleUtterance("scroll left", sampleScreen()).success)
        assertTrue(bridge.handleUtterance("scroll right", sampleScreen()).success)
        assertEquals(
            listOf("scroll:DOWN", "scroll:UP", "scroll:LEFT", "scroll:RIGHT"),
            executor.events,
        )
    }

    @Test
    fun bridgeBackAndHomeCallSink() {
        val executor = RecordingExecutor()
        val bridge = VoiceAppActionBridge(executor)
        assertTrue(bridge.handleUtterance("go back").success)
        assertTrue(bridge.handleUtterance("go home").success)
        assertEquals(listOf("back", "home"), executor.events)
    }

    @Test
    fun bridgeBackFailureReportsFailure() {
        val executor = RecordingExecutor().apply { backResult = false }
        val bridge = VoiceAppActionBridge(executor)
        val result = bridge.handleUtterance("back")
        assertFalse(result.success)
        assertEquals("back action failed", result.error)
    }

    @Test
    fun bridgeInputTextTargetsFocusedEditableField() {
        val executor = RecordingExecutor()
        val bridge = VoiceAppActionBridge(executor)
        val result = bridge.handleUtterance("Type hello world", sampleScreen())

        assertTrue(result.success)
        assertEquals(VoiceActionType.INPUT_TEXT, result.action)
        assertEquals("comment", result.resolvedNode?.nodeId)
        assertEquals("comment" to "hello world", executor.inputPairs.single().let { it.first.nodeId to it.second })
        assertTrue(result.spokenFeedback.contains("hello world"))
    }

    @Test
    fun bridgeInputTextFailsWhenNoEditableField() {
        val executor = RecordingExecutor()
        val bridge = VoiceAppActionBridge(executor)
        val result = bridge.handleUtterance("Type hello", node(id = "root", text = "Read only"))
        assertFalse(result.success)
        assertTrue(result.spokenFeedback.contains("No text field"))
        assertTrue(executor.events.isEmpty())
    }

    @Test
    fun bridgeInputTextAmbiguousWhenMultipleUnfocusedFields() {
        val executor = RecordingExecutor()
        val bridge = VoiceAppActionBridge(executor)
        val tree = node(
            id = "root",
            children = listOf(
                node(id = "first", editable = true, top = 0),
                node(id = "second", editable = true, top = 100),
            ),
        )
        val result = bridge.handleUtterance("Type hello", tree)
        assertFalse(result.success)
        assertEquals(2, result.ambiguousCandidates.size)
        assertTrue(executor.events.isEmpty())
    }

    @Test
    fun bridgeInputIntoSensitiveFieldRedactsFeedbackAndState() {
        val executor = RecordingExecutor()
        val bridge = VoiceAppActionBridge(executor)
        val tree = node(
            id = "root",
            children = listOf(
                node(
                    id = "pin",
                    editable = true,
                    focused = true,
                    password = true,
                    className = "android.widget.EditText",
                ),
            ),
        )
        val result = bridge.handleUtterance("Type dummyPinValue", tree)

        assertTrue(result.success)
        assertEquals("Text entered.", result.spokenFeedback)
        assertEquals("[REDACTED]", bridge.state.value.lastIntent?.text)
        assertEquals("[REDACTED]", bridge.state.value.lastIntent?.rawUtterance)
        assertFalse(bridge.state.value.lastSpokenFeedback.orEmpty().contains("dummyPinValue"))
        assertTrue(executor.spoken.none { it.contains("dummyPinValue") })
        // The sink still receives the actual text so typing works.
        assertEquals("dummyPinValue", executor.inputPairs.single().second)
    }

    @Test
    fun bridgeClearTextInvokesSinkOnFocusedField() {
        val executor = RecordingExecutor()
        val bridge = VoiceAppActionBridge(executor)
        val result = bridge.handleUtterance("clear text", sampleScreen())

        assertTrue(result.success)
        assertEquals(VoiceActionType.CLEAR_TEXT, result.action)
        assertEquals("comment", result.resolvedNode?.nodeId)
        assertEquals(listOf("clear:comment"), executor.events)
    }

    @Test
    fun bridgeClearTextOnSensitiveFieldUsesSafeFeedback() {
        val executor = RecordingExecutor()
        val bridge = VoiceAppActionBridge(executor)
        val tree = node(
            id = "root",
            children = listOf(node(id = "pin", editable = true, focused = true, password = true, text = "dummyPinValue")),
        )
        val result = bridge.handleUtterance("clear text", tree)
        assertTrue(result.success)
        assertEquals("Field cleared.", result.spokenFeedback)
        assertFalse(result.spokenFeedback.contains("dummyPinValue"))
    }

    // ── Bridge: read-aloud & tree refresh ────────────────────────────────────

    @Test
    fun bridgeReadVisibleTextReturnsCappedSummaryAndState() {
        val executor = RecordingExecutor()
        val bridge = VoiceAppActionBridge(executor, maxReadAloudChars = 50)
        val result = bridge.handleUtterance("Read this page", sampleScreen())

        assertTrue(result.success)
        assertEquals(VoiceActionType.READ_VISIBLE_TEXT, result.action)
        assertTrue(result.readAloudText!!.length <= 50)
        assertEquals(result.readAloudText, bridge.state.value.lastReadAloudText)
        assertEquals(result.spokenFeedback, executor.spoken.last())
    }

    @Test
    fun bridgeReadVisibleTextNeverAlertsPasswordFields() {
        val executor = RecordingExecutor()
        val bridge = VoiceAppActionBridge(executor)
        val result = bridge.handleUtterance("read this page", passwordTree())

        assertTrue(result.success)
        assertFalse(result.spokenFeedback.contains("dummyPasswordEntry"))
        assertFalse(result.spokenFeedback.contains("nestedPrivateEntry"))
        assertFalse(result.spokenFeedback.contains("PIN field"))
        assertFalse(bridge.state.value.lastReadAloudText.orEmpty().contains("dummyPasswordEntry"))
        assertTrue(executor.spoken.none { it.contains("dummyPasswordEntry") })
    }

    @Test
    fun bridgeUpdateTreeRefreshesNumberOverlayWhenVisible() {
        val executor = RecordingExecutor()
        val bridge = VoiceAppActionBridge(executor)
        bridge.showNumbers(sampleScreen())

        val updated = node(
            id = "root",
            children = listOf(
                node(id = "a", text = "Alpha", clickable = true, top = 0),
                node(id = "b", text = "Beta", clickable = true, top = 100),
            ),
        )
        bridge.updateTree(updated)

        assertEquals(listOf("a", "b"), bridge.state.value.numberLabels.map { it.node.nodeId })
        assertEquals("overlay:1,2", executor.events.last())
    }

    @Test
    fun bridgeUnknownUtteranceReportsFailureAndPreservesState() {
        val executor = RecordingExecutor()
        val bridge = VoiceAppActionBridge(executor)
        bridge.showNumbers(sampleScreen())
        val result = bridge.handleUtterance("make me a sandwich", sampleScreen())

        assertFalse(result.success)
        assertEquals(VoiceActionType.UNKNOWN, result.action)
        assertEquals("unrecognized intent", result.error)
        assertTrue(bridge.state.value.numbersVisible)
        assertEquals(5, bridge.state.value.numberLabels.size)
    }

    @Test
    fun bridgeActingWithoutTreeFailsGracefully() {
        val executor = RecordingExecutor()
        val bridge = VoiceAppActionBridge(executor)
        assertFalse(bridge.handleUtterance("Click Subscribe").success)
        assertFalse(bridge.handleUtterance("Type hello").success)
        assertFalse(bridge.handleUtterance("Read this page").success)
    }

    @Test
    fun bridgeLongClickFailureReportsError() {
        val executor = RecordingExecutor().apply { clickResult = false }
        val bridge = VoiceAppActionBridge(executor)
        val result = bridge.handleUtterance("long click Subscribe", sampleScreen())
        assertFalse(result.success)
        assertEquals("long click action failed", result.error)
    }

    @Test
    fun bridgeClearTextFailureReportsError() {
        val executor = RecordingExecutor().apply { clickResult = false }
        val bridge = VoiceAppActionBridge(executor)
        val result = bridge.handleUtterance("clear text", sampleScreen())
        assertFalse(result.success)
        assertEquals("clear action failed", result.error)
    }

    @Test
    fun bridgeInputFailureReportsError() {
        val executor = RecordingExecutor().apply { inputResult = false }
        val bridge = VoiceAppActionBridge(executor)
        val result = bridge.handleUtterance("Type hello", sampleScreen())
        assertFalse(result.success)
        assertEquals("input action failed", result.error)
    }

    @Test
    fun bridgeScrollFailureReportsError() {
        val executor = RecordingExecutor().apply { scrollResult = false }
        val bridge = VoiceAppActionBridge(executor)
        val result = bridge.handleUtterance("scroll down", sampleScreen())
        assertFalse(result.success)
        assertEquals("scroll action failed", result.error)
    }

    @Test
    fun bridgeHomeFailureReportsError() {
        val executor = RecordingExecutor().apply { homeResult = false }
        val bridge = VoiceAppActionBridge(executor)
        val result = bridge.handleUtterance("go home")
        assertFalse(result.success)
        assertEquals("home action failed", result.error)
    }
}
