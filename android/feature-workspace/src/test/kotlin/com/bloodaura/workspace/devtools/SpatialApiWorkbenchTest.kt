package com.bloodaura.workspace.devtools

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.Base64

class SpatialApiWorkbenchTest {

    // ── Helpers ──────────────────────────────────────────────────────────────

    private inner class RecordingExecutor(
        var responseProvider: (ApiRequestSpec) -> ApiResponse = { sampleResponse() },
        var failure: Throwable? = null,
    ) : ApiHttpExecutor {
        val requests = mutableListOf<ApiRequestSpec>()

        override suspend fun execute(request: ApiRequestSpec): ApiResponse {
            requests += request
            failure?.let { throw it }
            return responseProvider(request)
        }
    }

    private fun spec(
        id: String = "req-1",
        name: String = "Sample request",
        method: HttpVerb = HttpVerb.GET,
        url: String = "https://api.example.test/users",
        headers: Map<String, String> = emptyMap(),
        queryParams: Map<String, String> = emptyMap(),
        body: String? = null,
        timeoutMs: Long = 30_000L,
    ) = ApiRequestSpec(
        id = id,
        name = name,
        method = method,
        url = url,
        headers = headers,
        queryParams = queryParams,
        body = body,
        timeoutMs = timeoutMs,
    )

    private fun sampleResponse(
        status: Int = 200,
        body: String = """{"data":{"items":[{"name":"Ada"}]}}""",
        headers: Map<String, String> = mapOf(
            "Content-Type" to "application/json",
            "X-Request-Id" to "abc-123",
        ),
        timing: ResponseTiming = ResponseTiming(dnsMs = 2, tlsMs = 5, ttfbMs = 20, totalMs = 42),
    ) = ApiResponse(
        statusCode = status,
        headers = headers,
        body = body,
        timing = timing,
    )

    // ── Environment interpolation ────────────────────────────────────────────

    @Test
    fun interpolation_resolvesSimplePlaceholder() {
        val result = EnvironmentInterpolator.interpolate(
            "{{baseUrl}}/v1/users",
            mapOf("baseUrl" to "https://api.example.test"),
        )
        assertEquals("https://api.example.test/v1/users", result.text)
        assertTrue(result.unresolved.isEmpty())
        assertFalse(result.hasUnresolved)
    }

    @Test
    fun interpolation_supportsWhitespaceInsideBraces() {
        val result = EnvironmentInterpolator.interpolate(
            "Bearer {{ token }}",
            mapOf("token" to "demo-token-123"),
        )
        assertEquals("Bearer demo-token-123", result.text)
        assertFalse(result.hasUnresolved)
    }

    @Test
    fun interpolation_flagsUnresolvedVariablesOnce() {
        val result = EnvironmentInterpolator.interpolate(
            "{{baseUrl}}/{{missing}}/{{baseUrl}}/{{other}}",
            mapOf("baseUrl" to "https://api.example.test"),
        )
        assertEquals("https://api.example.test/{{missing}}/https://api.example.test/{{other}}", result.text)
        assertEquals(listOf("missing", "other"), result.unresolved)
        assertTrue(result.hasUnresolved)
    }

    @Test
    fun interpolation_leavesUnresolvedPlaceholderIntact() {
        val result = EnvironmentInterpolator.interpolate("{{baseUrl}}/users", emptyMap())
        assertEquals("{{baseUrl}}/users", result.text)
        assertEquals(listOf("baseUrl"), result.unresolved)
    }

    @Test
    fun interpolation_leavesNonPlaceholderBracesUntouched() {
        val json = """{"nested":{"value":1},"list":[1,2]}"""
        val result = EnvironmentInterpolator.interpolate(json, mapOf("unused" to "x"))
        assertEquals(json, result.text)
        assertFalse(result.hasUnresolved)
        val emptyBraces = EnvironmentInterpolator.interpolate("{{}}", emptyMap())
        assertEquals("{{}}", emptyBraces.text)
        assertTrue(emptyBraces.unresolved.isEmpty())
    }

    @Test
    fun requestInterpolation_resolvesAcrossAllFields() {
        val resolved = RequestInterpolator.resolve(
            spec(
                url = "{{baseUrl}}/items",
                headers = mapOf(
                    "Authorization" to "Bearer {{token}}",
                    "X-Trace" to "{{trace}}",
                ),
                queryParams = mapOf("q" to "{{query}}"),
                body = """{"token":"{{token}}"}""",
            ),
            mapOf(
                "baseUrl" to "https://api.example.test",
                "token" to "demo-token-123",
                "trace" to "trace-9",
                "query" to "hello world",
            ),
        )
        assertEquals("https://api.example.test/items", resolved.spec.url)
        assertEquals("Bearer demo-token-123", resolved.spec.headers["Authorization"])
        assertEquals("trace-9", resolved.spec.headers["X-Trace"])
        assertEquals("hello world", resolved.spec.queryParams["q"])
        assertEquals("""{"token":"demo-token-123"}""", resolved.spec.body)
        assertEquals("https://api.example.test/items?q=hello+world", resolved.fullUrl)
        assertFalse(resolved.hasUnresolvedVariables)
    }

    @Test
    fun requestInterpolation_collectsUnresolvedInOrder() {
        val resolved = RequestInterpolator.resolve(
            spec(
                url = "{{baseUrl}}/items",
                headers = mapOf("Authorization" to "Bearer {{token}}"),
                queryParams = mapOf("page" to "{{page}}"),
                body = "{{token}}",
            ),
            emptyMap(),
        )
        assertEquals(listOf("baseUrl", "token", "page"), resolved.unresolvedVariables)
        assertTrue(resolved.hasUnresolvedVariables)
        assertEquals("{{baseUrl}}/items", resolved.spec.url)
    }

    @Test
    fun requestInterpolation_buildsEncodedFullUrl() {
        val resolved = RequestInterpolator.resolve(
            spec(
                url = "https://api.example.test/search",
                queryParams = mapOf("q" to "kotlin lang", "filter" to "a&b"),
            ),
            emptyMap(),
        )
        assertEquals(
            "https://api.example.test/search?q=kotlin+lang&filter=a%26b",
            resolved.fullUrl,
        )
    }

    // ── Redaction ────────────────────────────────────────────────────────────

    @Test
    fun redactor_redactsSensitiveHeaderNamesCaseInsensitively() {
        val redacted = ApiRedactor.redactHeaders(
            mapOf(
                "authorization" to "Bearer demo-token-123",
                "AUTHORIZATION" to "Basic abc",
                "X-Api-Key" to "demo-key-456",
                "Cookie" to "session=demo",
                "X-Custom" to "visible",
            ),
        )
        assertEquals(ApiRedactor.REDACTED, redacted["authorization"])
        assertEquals(ApiRedactor.REDACTED, redacted["AUTHORIZATION"])
        assertEquals(ApiRedactor.REDACTED, redacted["X-Api-Key"])
        assertEquals(ApiRedactor.REDACTED, redacted["Cookie"])
        assertEquals("visible", redacted["X-Custom"])
    }

    @Test
    fun redactor_redactsApiKeyAndCookieHeaders() {
        assertTrue(ApiRedactor.isSensitiveHeader("X-Api-Key"))
        assertTrue(ApiRedactor.isSensitiveHeader(" cookie "))
        assertTrue(ApiRedactor.isSensitiveHeader("Authorization"))
        assertFalse(ApiRedactor.isSensitiveHeader("Content-Type"))
    }

    @Test
    fun redactor_preservesNonSensitiveHeaders() {
        val headers = mapOf("Accept" to "application/json", "X-Trace" to "trace-1")
        assertEquals(headers, ApiRedactor.redactHeaders(headers))
    }

    @Test
    fun redactor_redactRequestDoesNotMutateOriginal() {
        val original = spec(
            headers = mapOf(
                "Authorization" to "Bearer demo-token-123",
                "X-Trace" to "trace-1",
            ),
        )
        val redacted = ApiRedactor.redactRequest(original)
        assertEquals("Bearer demo-token-123", original.headers["Authorization"])
        assertEquals(ApiRedactor.REDACTED, redacted.headers["Authorization"])
        assertEquals("trace-1", redacted.headers["X-Trace"])
    }

    @Test
    fun redactor_redactCollectionRedactsAllRequests() {
        val collection = ApiCollection(
            id = "col-1",
            name = "API",
            requests = listOf(
                spec(id = "a", headers = mapOf("X-Api-Key" to "demo-key-456")),
                spec(id = "b", headers = mapOf("Cookie" to "session=demo")),
            ),
        )
        val redacted = ApiRedactor.redactCollection(collection)
        assertEquals(ApiRedactor.REDACTED, redacted.requests[0].headers["X-Api-Key"])
        assertEquals(ApiRedactor.REDACTED, redacted.requests[1].headers["Cookie"])
        assertEquals("demo-key-456", collection.requests[0].headers["X-Api-Key"])
    }

    // ── cURL parser ──────────────────────────────────────────────────────────

    @Test
    fun curlParse_simpleGet() {
        val parsed = CurlCodec.parse("curl https://api.example.test/users")
        assertEquals(HttpVerb.GET, parsed.method)
        assertEquals("https://api.example.test/users", parsed.url)
        assertTrue(parsed.headers.isEmpty())
        assertTrue(parsed.queryParams.isEmpty())
        assertNull(parsed.body)
        assertEquals(30_000L, parsed.timeoutMs)
        assertEquals("GET api.example.test", parsed.name)
    }

    @Test
    fun curlParse_postWithHeadersAndJsonBody() {
        val command = """curl -X POST 'https://api.example.test/users' -H 'Content-Type: application/json' -H "Authorization: Bearer demo-token-123" -d '{"name":"Ada","role":"admin"}'"""
        val parsed = CurlCodec.parse(command)
        assertEquals(HttpVerb.POST, parsed.method)
        assertEquals("https://api.example.test/users", parsed.url)
        assertEquals("application/json", parsed.headers["Content-Type"])
        assertEquals("Bearer demo-token-123", parsed.headers["Authorization"])
        assertEquals("""{"name":"Ada","role":"admin"}""", parsed.body)
    }

    @Test
    fun curlParse_longFlagsAndEqualsSyntax() {
        val command = "curl --request PATCH --url 'https://api.example.test/users/7' --header='Accept: application/json' --data-raw='{\"active\":true}'"
        val parsed = CurlCodec.parse(command)
        assertEquals(HttpVerb.PATCH, parsed.method)
        assertEquals("https://api.example.test/users/7", parsed.url)
        assertEquals("application/json", parsed.headers["Accept"])
        assertEquals("""{"active":true}""", parsed.body)
    }

    @Test
    fun curlParse_singleQuotedValues() {
        val parsed = CurlCodec.parse(
            "curl -X POST 'https://api.example.test/notes' -H 'X-Note: hello world' -d 'line one and line two'",
        )
        assertEquals("hello world", parsed.headers["X-Note"])
        assertEquals("line one and line two", parsed.body)
    }

    @Test
    fun curlParse_doubleQuotedEscapes() {
        val command = """curl -X POST "https://api.example.test/items" -H "X-Quote: say \"hi\"" -d "{\"a\":\"b\"}" """
        val parsed = CurlCodec.parse(command.trim())
        assertEquals("say \"hi\"", parsed.headers["X-Quote"])
        assertEquals("""{"a":"b"}""", parsed.body)
    }

    @Test
    fun curlParse_lineContinuations() {
        val command = """
            curl -X POST 'https://api.example.test/users' \
              -H 'Content-Type: application/json' \
              -H 'X-Trace: trace-1' \
              -d '{"name":"Ada"}'
        """.trimIndent()
        val parsed = CurlCodec.parse(command)
        assertEquals(HttpVerb.POST, parsed.method)
        assertEquals("https://api.example.test/users", parsed.url)
        assertEquals(2, parsed.headers.size)
        assertEquals("trace-1", parsed.headers["X-Trace"])
        assertEquals("""{"name":"Ada"}""", parsed.body)
    }

    @Test
    fun curlParse_basicAuthUserFlag() {
        val parsed = CurlCodec.parse("curl -u demo:secret https://api.example.test/me")
        val expected = "Basic " + Base64.getEncoder()
            .encodeToString("demo:secret".toByteArray(StandardCharsets.UTF_8))
        assertEquals(expected, parsed.headers["Authorization"])
    }

    @Test
    fun curlParse_basicAuthWithoutColon() {
        val parsed = CurlCodec.parse("curl --user demo https://api.example.test/me")
        val expected = "Basic " + Base64.getEncoder()
            .encodeToString("demo:".toByteArray(StandardCharsets.UTF_8))
        assertEquals(expected, parsed.headers["Authorization"])
    }

    @Test
    fun curlParse_splitsInlineQueryParams() {
        val parsed = CurlCodec.parse("curl 'https://api.example.test/search?q=kotlin&page=2'")
        assertEquals("https://api.example.test/search", parsed.url)
        assertEquals(mapOf("q" to "kotlin", "page" to "2"), parsed.queryParams)
    }

    @Test
    fun curlParse_decodesPercentEncodedQuery() {
        val parsed = CurlCodec.parse("curl 'https://api.example.test/search?q=hello%20world&empty='")
        assertEquals("hello world", parsed.queryParams["q"])
        assertEquals("", parsed.queryParams["empty"])
    }

    @Test
    fun curlParse_defaultsToPostWhenDataPresent() {
        val parsed = CurlCodec.parse("curl https://api.example.test/items -d 'a=1'")
        assertEquals(HttpVerb.POST, parsed.method)
        assertEquals("a=1", parsed.body)
    }

    @Test
    fun curlParse_headFlagAndExplicitMethodOverride() {
        val head = CurlCodec.parse("curl -I https://api.example.test/health")
        assertEquals(HttpVerb.HEAD, head.method)
        assertNull(head.body)

        val explicit = CurlCodec.parse("curl -X GET -I https://api.example.test/health")
        assertEquals(HttpVerb.GET, explicit.method)
    }

    @Test
    fun curlParse_timeoutSecondsAndAttachedFlag() {
        assertEquals(2_500L, CurlCodec.parse("curl --max-time 2.5 https://api.example.test/slow").timeoutMs)
        assertEquals(10_000L, CurlCodec.parse("curl -m 10 https://api.example.test/slow").timeoutMs)
        assertEquals(4_000L, CurlCodec.parse("curl -m4 https://api.example.test/slow").timeoutMs)
        assertEquals(1_500L, CurlCodec.parse("curl --max-time=1.5 https://api.example.test/slow").timeoutMs)
    }

    @Test
    fun curlParse_attachedShortFlags() {
        val parsed = CurlCodec.parse("curl -XDELETE -H'X-Test: 1' 'https://api.example.test/x/1'")
        assertEquals(HttpVerb.DELETE, parsed.method)
        assertEquals("1", parsed.headers["X-Test"])
        assertEquals("https://api.example.test/x/1", parsed.url)
    }

    @Test
    fun curlParse_concatenatedShellQuoteBody() {
        val command = "curl -X POST https://api.example.test/notes -d 'it'\\''s ok'"
        val parsed = CurlCodec.parse(command)
        assertEquals("it's ok", parsed.body)
    }

    @Test
    fun curlParse_multipleDataPartsJoinWithAmpersand() {
        val parsed = CurlCodec.parse("curl https://api.example.test/form -d 'a=1' --data 'b=2'")
        assertEquals("a=1&b=2", parsed.body)
        assertEquals(HttpVerb.POST, parsed.method)
    }

    @Test
    fun curlParse_jsonFlagSetsJsonHeaders() {
        val parsed = CurlCodec.parse("""curl --json '{"name":"Ada"}' https://api.example.test/users""")
        assertEquals(HttpVerb.POST, parsed.method)
        assertEquals("application/json", parsed.headers["Content-Type"])
        assertEquals("application/json", parsed.headers["Accept"])
        assertEquals("""{"name":"Ada"}""", parsed.body)
    }

    @Test
    fun curlParse_rejectsEmptyCommand() {
        var thrown = false
        try {
            CurlCodec.parse("   ")
        } catch (e: CurlCodecException) {
            thrown = true
        }
        assertTrue(thrown)
    }

    @Test
    fun curlParse_rejectsMissingUrl() {
        var thrown = false
        try {
            CurlCodec.parse("curl -X POST -d 'a=1'")
        } catch (e: CurlCodecException) {
            thrown = true
        }
        assertTrue(thrown)
    }

    @Test
    fun curlParse_rejectsInvalidHeader() {
        var thrown = false
        try {
            CurlCodec.parse("curl -H 'NoColonHere' https://api.example.test")
        } catch (e: CurlCodecException) {
            thrown = true
        }
        assertTrue(thrown)
    }

    @Test
    fun curlParse_rejectsUnsupportedMethod() {
        var thrown = false
        try {
            CurlCodec.parse("curl -X TRACE https://api.example.test")
        } catch (e: CurlCodecException) {
            thrown = true
        }
        assertTrue(thrown)
    }

    @Test
    fun curlParse_rejectsUnterminatedQuote() {
        var thrown = false
        try {
            CurlCodec.parse("curl -H 'X-Test: 1 https://api.example.test")
        } catch (e: CurlCodecException) {
            thrown = true
        }
        assertTrue(thrown)
    }

    // ── cURL generator ───────────────────────────────────────────────────────

    @Test
    fun curlGenerate_includesMethodUrlHeadersBodyAndQuery() {
        val exported = CurlCodec.generate(
            spec(
                method = HttpVerb.PUT,
                url = "https://api.example.test/items/5",
                headers = mapOf("Content-Type" to "application/json", "X-Trace" to "trace-1"),
                queryParams = mapOf("force" to "true"),
                body = """{"name":"Ada"}""",
            ),
            redactSensitiveHeaders = false,
        )
        assertTrue(exported.startsWith("curl -X PUT "))
        assertTrue(exported.contains("'https://api.example.test/items/5?force=true'"))
        assertTrue(exported.contains("-H 'Content-Type: application/json'"))
        assertTrue(exported.contains("-H 'X-Trace: trace-1'"))
        assertTrue(exported.contains("-d '{\"name\":\"Ada\"}'"))
    }

    @Test
    fun curlGenerate_redactsSensitiveHeadersByDefault() {
        val exported = CurlCodec.generate(
            spec(
                headers = mapOf(
                    "Authorization" to "Bearer demo-token-123",
                    "X-Api-Key" to "demo-key-456",
                    "X-Trace" to "trace-1",
                ),
            ),
        )
        assertTrue(exported.contains("-H 'Authorization: [REDACTED]'"))
        assertFalse(exported.contains("demo-token-123"))
        assertTrue(exported.contains("-H 'X-Trace: trace-1'"))
        assertFalse(exported.contains("demo-key-456"))
    }

    @Test
    fun curlGenerate_redactsCookieHeader() {
        val exported = CurlCodec.generate(
            spec(headers = mapOf("Cookie" to "session=demo-cookie")),
        )
        assertFalse(exported.contains("demo-cookie"))
        assertTrue(exported.contains("Cookie: [REDACTED]"))
    }

    @Test
    fun curlGenerate_canKeepSensitiveHeaders() {
        val exported = CurlCodec.generate(
            spec(headers = mapOf("Authorization" to "Bearer demo-token-123")),
            redactSensitiveHeaders = false,
        )
        assertTrue(exported.contains("Authorization: Bearer demo-token-123"))
    }

    @Test
    fun curlGenerate_shellEscapesSingleQuotes() {
        val exported = CurlCodec.generate(
            spec(
                method = HttpVerb.POST,
                url = "https://api.example.test/notes",
                body = "it's ok",
            ),
            redactSensitiveHeaders = false,
        )
        assertTrue(exported.contains("-d 'it'\\''s ok'"))
        val parsed = CurlCodec.parse(exported)
        assertEquals("it's ok", parsed.body)
    }

    @Test
    fun curlGenerate_roundTripsComplexRequest() {
        val original = spec(
            method = HttpVerb.PATCH,
            url = "https://api.example.test/items/5",
            headers = mapOf(
                "Content-Type" to "application/json",
                "X-Note" to "hello world",
            ),
            queryParams = mapOf("dryRun" to "true"),
            body = """{"name":"Ada's desk"}""",
            timeoutMs = 4_500L,
        )
        val exported = CurlCodec.generate(original, redactSensitiveHeaders = false)
        val parsed = CurlCodec.parse(exported)
        assertEquals(original.method, parsed.method)
        assertEquals(original.url, parsed.url)
        assertEquals(original.headers, parsed.headers)
        assertEquals(original.queryParams, parsed.queryParams)
        assertEquals(original.body, parsed.body)
        assertEquals(original.timeoutMs, parsed.timeoutMs)
    }

    @Test
    fun curlGenerate_omitsDefaultTimeoutAndEmitsCustom() {
        val defaultExport = CurlCodec.generate(spec(timeoutMs = 30_000L))
        assertFalse(defaultExport.contains("--max-time"))

        val customExport = CurlCodec.generate(spec(timeoutMs = 1_500L))
        assertTrue(customExport.contains("--max-time 1.5"))

        val wholeExport = CurlCodec.generate(spec(timeoutMs = 12_000L))
        assertTrue(wholeExport.contains("--max-time 12"))
    }

    @Test
    fun curlGenerate_usesDataRawForAtBody() {
        val exported = CurlCodec.generate(
            spec(method = HttpVerb.POST, body = "@payload.json"),
        )
        assertTrue(exported.contains("--data-raw @payload.json"))
        val parsed = CurlCodec.parse(exported)
        assertEquals("@payload.json", parsed.body)
    }

    @Test
    fun curlGenerate_quotesUrlsWithQueryParams() {
        val exported = CurlCodec.generate(
            spec(queryParams = mapOf("q" to "hello world")),
        )
        assertTrue(exported.contains("'https://api.example.test/users?q=hello+world'"))
    }

    // ── Response inspection ──────────────────────────────────────────────────

    @Test
    fun statusClass_mapsAllFamilies() {
        assertEquals(StatusClass.INFORMATIONAL, ApiResponseInspector.statusClassOf(102))
        assertEquals("1xx", ApiResponseInspector.statusClassLabel(102))
        assertEquals(StatusClass.SUCCESS, ApiResponseInspector.statusClassOf(200))
        assertEquals(StatusClass.SUCCESS, ApiResponseInspector.statusClassOf(204))
        assertEquals("2xx", ApiResponseInspector.statusClassLabel(299))
        assertEquals(StatusClass.REDIRECTION, ApiResponseInspector.statusClassOf(301))
        assertEquals("3xx", ApiResponseInspector.statusClassLabel(302))
        assertEquals(StatusClass.CLIENT_ERROR, ApiResponseInspector.statusClassOf(404))
        assertEquals("4xx", ApiResponseInspector.statusClassLabel(418))
        assertEquals(StatusClass.SERVER_ERROR, ApiResponseInspector.statusClassOf(503))
        assertEquals("5xx", ApiResponseInspector.statusClassLabel(500))
    }

    @Test
    fun statusClass_unknownForOutOfRange() {
        assertEquals(StatusClass.UNKNOWN, ApiResponseInspector.statusClassOf(0))
        assertEquals(StatusClass.UNKNOWN, ApiResponseInspector.statusClassOf(600))
        assertEquals(StatusClass.UNKNOWN, ApiResponseInspector.statusClassOf(-1))
        assertEquals("unknown", ApiResponseInspector.statusClassLabel(600))
    }

    @Test
    fun response_sizeBytesUsesUtf8() {
        assertEquals(0, ApiResponse(200, body = "").sizeBytes)
        assertEquals(5, ApiResponse(200, body = "é☃").sizeBytes)
        assertEquals(2, ApiResponseInspector.sizeBytes("ab"))
    }

    @Test
    fun inspector_prettyPrintsJson() {
        val pretty = ApiResponseInspector.prettyPrintJson("""{"b":1,"a":[1,2]}""")
        assertTrue(pretty.contains("\n"))
        assertTrue(pretty.contains("\"b\": 1"))
        assertTrue(pretty.contains("\"a\": ["))
        assertEquals("""{"b":1,"a":[1,2]}""", Json.parseToJsonElement(pretty).toString())
    }

    @Test
    fun inspector_prettyPrintFallsBackForInvalidJson() {
        val body = "{broken json"
        assertEquals(body, ApiResponseInspector.prettyPrintJson(body))
        assertEquals("", ApiResponseInspector.prettyPrintJson(""))
    }

    @Test
    fun inspector_detectsJsonBodies() {
        assertTrue(ApiResponseInspector.isJsonBody("""{"a":1}"""))
        assertTrue(ApiResponseInspector.isJsonBody("""[1,2,3]"""))
        assertFalse(ApiResponseInspector.isJsonBody("plain text"))
        assertFalse(ApiResponseInspector.isJsonBody("   "))
    }

    @Test
    fun inspector_inspectBuildsFullSummary() {
        val timing = ResponseTiming(dnsMs = 4, tlsMs = 12, ttfbMs = 40, totalMs = 55)
        val response = ApiResponse(
            statusCode = 201,
            headers = mapOf("Content-Type" to "application/json"),
            body = """{"ok":true}""",
            timing = timing,
        )
        val inspection = ApiResponseInspector.inspect(response)
        assertEquals(201, inspection.statusCode)
        assertEquals(StatusClass.SUCCESS, inspection.statusClass)
        assertEquals("2xx", inspection.statusClassLabel)
        assertEquals(response.sizeBytes, inspection.sizeBytes)
        assertTrue(inspection.isJson)
        assertTrue(inspection.prettyBody.contains("\n"))
        assertEquals(55L, inspection.timing.totalMs)
        assertEquals(15L, inspection.timing.contentDownloadMs)
        assertEquals("application/json", inspection.headers["Content-Type"])
    }

    @Test
    fun inspector_inspectNonJsonBody() {
        val response = ApiResponse(statusCode = 502, body = "Bad Gateway")
        val inspection = ApiResponseInspector.inspect(response)
        assertEquals(StatusClass.SERVER_ERROR, inspection.statusClass)
        assertEquals("Bad Gateway", inspection.prettyBody)
        assertFalse(inspection.isJson)
        assertEquals(11, inspection.sizeBytes)
    }

    // ── JSON path queries ────────────────────────────────────────────────────

    @Test
    fun jsonPath_extractsNestedFieldsAndArrayIndex() {
        val body = """{"data":{"items":[{"name":"Ada"},{"name":"Grace","tags":["x","y"]}]}}"""
        assertEquals("Ada", JsonPathQuery.extract(body, "data.items[0].name").value)
        val secondTag = JsonPathQuery.extract(body, "data.items[1].tags[1]")
        assertTrue(secondTag.found)
        assertEquals("y", secondTag.value)
        val secondName = JsonPathQuery.extract(body, "\$.data.items[1].name")
        assertTrue(secondName.found)
        assertEquals("Grace", secondName.value)
    }

    @Test
    fun jsonPath_negativeIndexAndRootPath() {
        val body = """{"items":[{"name":"Ada"},{"name":"Grace"}]}"""
        assertEquals("Grace", JsonPathQuery.extract(body, "items[-1].name").value)
        val root = JsonPathQuery.extract(body, "\$")
        assertTrue(root.found)
        assertEquals(body, root.rawJson)
        val emptyPath = JsonPathQuery.extract(body, "")
        assertTrue(emptyPath.found)
        assertEquals(body, emptyPath.rawJson)
    }

    @Test
    fun jsonPath_bracketQuotedKeys() {
        val body = """{"weird key":{"a.b":42},"list":[1,2]}"""
        val dotted = JsonPathQuery.extract(body, "\$['weird key'][\"a.b\"]")
        assertTrue(dotted.found)
        assertEquals("42", dotted.value)
        val rootArray = JsonPathQuery.extract("""[{"id":7}]""", "[0].id")
        assertTrue(rootArray.found)
        assertEquals("7", rootArray.value)
    }

    @Test
    fun jsonPath_missingPathReturnsNotFound() {
        val body = """{"data":{"items":[]}}"""
        val missingField = JsonPathQuery.extract(body, "data.missing")
        assertFalse(missingField.found)
        assertNull(missingField.value)
        assertNull(missingField.error)

        val outOfBounds = JsonPathQuery.extract(body, "data.items[3]")
        assertFalse(outOfBounds.found)
    }

    @Test
    fun jsonPath_invalidJsonReturnsError() {
        val result = JsonPathQuery.extract("{broken", "data")
        assertFalse(result.found)
        assertNotNull(result.error)
    }

    @Test
    fun jsonPath_wrongTypeReturnsNotFound() {
        val body = """{"items":[1,2],"name":"Ada"}"""
        assertFalse(JsonPathQuery.extract(body, "items.name").found)
        assertFalse(JsonPathQuery.extract(body, "name[0]").found)
        assertFalse(JsonPathQuery.extract(body, "items[oops]").found)
    }

    // ── Assertions ───────────────────────────────────────────────────────────

    @Test
    fun assertions_statusEqualsPassAndFail() {
        val passing = AssertionEvaluator.evaluateOne(sampleResponse(status = 200), ApiAssertion.statusEquals(200))
        assertTrue(passing.passed)
        assertEquals("200", passing.actual)

        val failing = AssertionEvaluator.evaluateOne(sampleResponse(status = 500), ApiAssertion.statusEquals(200))
        assertFalse(failing.passed)
        assertEquals("500", failing.actual)
    }

    @Test
    fun assertions_headerContainsIsCaseInsensitiveOnHeaderName() {
        val result = AssertionEvaluator.evaluateOne(
            sampleResponse(),
            ApiAssertion.headerContains("x-request-id", "abc"),
        )
        assertTrue(result.passed)
        assertEquals("abc-123", result.actual)
    }

    @Test
    fun assertions_headerContainsMissingHeaderFails() {
        val result = AssertionEvaluator.evaluateOne(
            sampleResponse(),
            ApiAssertion.headerContains("X-Missing", "anything"),
        )
        assertFalse(result.passed)
        assertNull(result.actual)
    }

    @Test
    fun assertions_jsonPathEqualsPassAndFail() {
        val passing = AssertionEvaluator.evaluateOne(
            sampleResponse(),
            ApiAssertion.jsonPathEquals("data.items[0].name", "Ada"),
        )
        assertTrue(passing.passed)
        assertEquals("Ada", passing.actual)

        val failing = AssertionEvaluator.evaluateOne(
            sampleResponse(),
            ApiAssertion.jsonPathEquals("data.items[0].name", "Grace"),
        )
        assertFalse(failing.passed)
        assertEquals("Ada", failing.actual)
    }

    @Test
    fun assertions_latencyUnderMsIsStrict() {
        val response = sampleResponse(timing = ResponseTiming(totalMs = 100))
        assertTrue(AssertionEvaluator.evaluateOne(response, ApiAssertion.latencyUnderMs(101)).passed)
        assertFalse(AssertionEvaluator.evaluateOne(response, ApiAssertion.latencyUnderMs(100)).passed)
        assertTrue(AssertionEvaluator.evaluateOne(response, ApiAssertion.latencyUnderMs(100)).actual == "100")
    }

    @Test
    fun assertions_invalidExpectedValuesFail() {
        val response = sampleResponse()
        assertFalse(AssertionEvaluator.evaluateOne(response, ApiAssertion(type = AssertionType.STATUS_EQUALS, expected = "abc")).passed)
        assertFalse(AssertionEvaluator.evaluateOne(response, ApiAssertion(type = AssertionType.LATENCY_UNDER_MS, expected = "fast")).passed)
    }

    @Test
    fun assertions_evaluateReturnsResultForEachAssertion() {
        val assertions = listOf(
            ApiAssertion.statusEquals(200),
            ApiAssertion.headerContains("X-Request-Id", "abc"),
            ApiAssertion.jsonPathEquals("data.items[0].name", "Ada"),
            ApiAssertion.latencyUnderMs(50),
        )
        val results = AssertionEvaluator.evaluate(sampleResponse(), assertions)
        assertEquals(4, results.size)
        assertTrue(results.all { it.passed })
    }

    // ── Workbench execution ──────────────────────────────────────────────────

    @Test
    fun workbench_sendResolvesVariablesAndInvokesExecutor() = runTest {
        val executor = RecordingExecutor()
        val workbench = SpatialApiWorkbench(executor = executor, clock = { 1_000L })
        workbench.setVariables(
            mapOf("baseUrl" to "https://api.example.test", "token" to "demo-token-123"),
        )
        val result = workbench.send(
            spec(
                url = "{{baseUrl}}/users",
                headers = mapOf("Authorization" to "Bearer {{token}}"),
                queryParams = mapOf("page" to "1"),
            ),
        )
        assertEquals(1, executor.requests.size)
        val sent = executor.requests.single()
        assertEquals("https://api.example.test/users", sent.url)
        assertEquals("Bearer demo-token-123", sent.headers["Authorization"])
        assertEquals("1", sent.queryParams["page"])
        assertEquals("https://api.example.test/users?page=1", result.resolvedUrl)
        assertTrue(result.passed)
        assertEquals(200, result.response?.statusCode)
        assertTrue(result.assertions.isEmpty())
        assertTrue(result.unresolvedVariables.isEmpty())
        assertNull(result.errorMessage)
    }

    @Test
    fun workbench_sendUpdatesStateWithInspectionAndHistory() = runTest {
        val executor = RecordingExecutor()
        val workbench = SpatialApiWorkbench(
            executor = executor,
            clock = { 2_000L },
            historyIdGenerator = { "hist-1" },
        )
        val result = workbench.send(
            spec(
                id = "req-42",
                name = "List users",
                url = "https://api.example.test/users",
                headers = mapOf("Authorization" to "Bearer demo-token-123"),
            ),
        )
        val state = workbench.state.value
        assertFalse(state.isRunning)
        assertNotNull(state.lastResponse)
        assertNotNull(state.lastResponseInspection)
        assertEquals("2xx", state.lastResponseInspection?.statusClassLabel)
        assertEquals(true, state.lastRunPassed)
        assertEquals(1, state.historyCount)
        assertEquals("[REDACTED]", state.lastCurl?.substringAfter("Authorization: ")?.substringBefore("'"))
        assertFalse(state.lastCurl!!.contains("demo-token-123"))
        val entry = state.history.single()
        assertEquals("hist-1", entry.id)
        assertEquals("req-42", entry.requestId)
        assertEquals("List users", entry.requestName)
        assertEquals(HttpVerb.GET, entry.method)
        assertEquals(200, entry.statusCode)
        assertEquals(42L, entry.latencyMs)
        assertEquals(2_000L, entry.executedAtMillis)
        assertTrue(entry.assertionsPassed)
        assertEquals(result.historyEntry, entry)
        assertNull(state.lastError)
    }

    @Test
    fun workbench_unresolvedVariablesBlockExecution() = runTest {
        val executor = RecordingExecutor()
        val workbench = SpatialApiWorkbench(executor = executor)
        val result = workbench.send(
            spec(
                url = "{{baseUrl}}/users",
                headers = mapOf("Authorization" to "Bearer {{token}}"),
            ),
        )
        assertTrue(executor.requests.isEmpty())
        assertFalse(result.passed)
        assertNull(result.response)
        assertEquals(listOf("baseUrl", "token"), result.unresolvedVariables)
        assertTrue(result.errorMessage!!.contains("Unresolved variables"))
        val state = workbench.state.value
        assertEquals(listOf("baseUrl", "token"), state.lastUnresolvedVariables)
        assertTrue(state.lastError!!.contains("baseUrl"))
        assertNull(state.lastResponse)
        assertTrue(state.history.isEmpty())
        assertFalse(state.isRunning)
        assertFalse(state.lastCurl!!.contains("demo-token-123"))
    }

    @Test
    fun workbench_executorFailureIsCapturedInStateAndHistory() = runTest {
        val executor = RecordingExecutor(failure = IllegalStateException("socket closed"))
        val workbench = SpatialApiWorkbench(
            executor = executor,
            clock = { 3_000L },
            historyIdGenerator = { "hist-err" },
        )
        val result = workbench.send(spec())
        assertFalse(result.passed)
        assertNull(result.response)
        assertTrue(result.errorMessage!!.contains("socket closed"))
        val state = workbench.state.value
        assertFalse(state.isRunning)
        assertNull(state.lastResponse)
        assertNull(state.lastResponseInspection)
        assertTrue(state.lastError!!.contains("socket closed"))
        val entry = state.history.single()
        assertEquals("hist-err", entry.id)
        assertNull(entry.statusCode)
        assertNull(entry.latencyMs)
        assertFalse(entry.assertionsPassed)
        assertTrue(entry.errorMessage!!.contains("socket closed"))
    }

    @Test
    fun workbench_historyRedactsSensitiveHeadersAndCurl() = runTest {
        val executor = RecordingExecutor()
        val workbench = SpatialApiWorkbench(executor = executor)
        workbench.send(
            spec(
                headers = mapOf(
                    "Authorization" to "Bearer demo-token-123",
                    "X-Api-Key" to "demo-key-456",
                    "Cookie" to "session=demo",
                    "X-Trace" to "trace-1",
                ),
            ),
        )
        val entry = workbench.state.value.history.single()
        assertEquals(ApiRedactor.REDACTED, entry.headers["Authorization"])
        assertEquals(ApiRedactor.REDACTED, entry.headers["X-Api-Key"])
        assertEquals(ApiRedactor.REDACTED, entry.headers["Cookie"])
        assertEquals("trace-1", entry.headers["X-Trace"])
        assertFalse(entry.curl.contains("demo-token-123"))
        assertFalse(entry.curl.contains("demo-key-456"))
        assertFalse(entry.curl.contains("session=demo"))
        assertTrue(entry.curl.contains("X-Trace: trace-1"))
        // The executor still receives the real credentials.
        assertEquals("Bearer demo-token-123", executor.requests.single().headers["Authorization"])
    }

    @Test
    fun workbench_historyIsCappedAndNewestFirst() = runTest {
        var now = 100L
        val executor = RecordingExecutor()
        val workbench = SpatialApiWorkbench(
            executor = executor,
            clock = { now },
            historyLimit = 2,
        )
        workbench.send(spec(id = "one"))
        now = 200L
        workbench.send(spec(id = "two"))
        now = 300L
        workbench.send(spec(id = "three"))
        val history = workbench.state.value.history
        assertEquals(2, history.size)
        assertEquals("three", history[0].requestId)
        assertEquals("two", history[1].requestId)
        assertEquals(300L, history[0].executedAtMillis)
    }

    @Test
    fun workbench_clearHistory() = runTest {
        val workbench = SpatialApiWorkbench(executor = RecordingExecutor())
        workbench.send(spec())
        assertEquals(1, workbench.state.value.historyCount)
        workbench.clearHistory()
        assertTrue(workbench.state.value.history.isEmpty())
    }

    @Test
    fun workbench_collectionAssertionsRunOnSendRequest() = runTest {
        val executor = RecordingExecutor()
        val workbench = SpatialApiWorkbench(executor = executor)
        val saved = workbench.saveCollection(
            ApiCollection(
                id = "col-1",
                name = "Users",
                requests = listOf(spec(id = "req-list", url = "https://api.example.test/users")),
            ),
        )
        assertTrue(saved.id.isNotBlank())
        assertTrue(
            workbench.setAssertions(
                "col-1",
                "req-list",
                listOf(
                    ApiAssertion.statusEquals(200),
                    ApiAssertion.headerContains("X-Request-Id", "abc"),
                    ApiAssertion.jsonPathEquals("data.items[0].name", "Ada"),
                    ApiAssertion.latencyUnderMs(100),
                ),
            ),
        )
        val result = workbench.sendRequest("col-1", "req-list")
        assertNotNull(result)
        assertTrue(result!!.passed)
        assertEquals(4, result.assertions.size)
        assertEquals(4, workbench.state.value.lastAssertionResults.size)
        assertTrue(workbench.state.value.history.single().assertionsPassed)
    }

    @Test
    fun workbench_collectionAssertionFailureMarksResultFailed() = runTest {
        val executor = RecordingExecutor(responseProvider = { sampleResponse(status = 500) })
        val workbench = SpatialApiWorkbench(executor = executor)
        workbench.saveCollection(
            ApiCollection(
                id = "col-1",
                name = "Users",
                requests = listOf(spec(id = "req-list")),
                assertions = mapOf("req-list" to listOf(ApiAssertion.statusEquals(200))),
            ),
        )
        val result = workbench.sendRequest("col-1", "req-list")!!
        assertFalse(result.passed)
        assertEquals(1, result.assertions.size)
        assertFalse(result.assertions.single().passed)
        assertEquals(false, workbench.state.value.lastRunPassed)
        assertFalse(workbench.state.value.history.single().assertionsPassed)
    }

    @Test
    fun workbench_sendRequestMissingReturnsNull() = runTest {
        val workbench = SpatialApiWorkbench(executor = RecordingExecutor())
        assertNull(workbench.sendRequest("missing", "req"))
        workbench.saveCollection(ApiCollection(id = "col-1", name = "Empty"))
        assertNull(workbench.sendRequest("col-1", "missing"))
    }

    @Test
    fun workbench_previewCurlResolvesVariablesAndRedacts() {
        val workbench = SpatialApiWorkbench()
        workbench.setVariables(
            mapOf("baseUrl" to "https://api.example.test", "token" to "demo-token-123"),
        )
        val curl = workbench.previewCurl(
            spec(
                url = "{{baseUrl}}/users",
                headers = mapOf("Authorization" to "Bearer {{token}}"),
                queryParams = mapOf("page" to "1"),
            ),
        )
        assertTrue(curl.startsWith("curl -X GET "))
        assertTrue(curl.contains("https://api.example.test/users?page=1"))
        assertTrue(curl.contains("Authorization: [REDACTED]"))
        assertFalse(curl.contains("demo-token-123"))
        assertFalse(curl.contains("{{"))

        val unredacted = workbench.previewCurl(
            spec(
                url = "{{baseUrl}}/users",
                headers = mapOf("Authorization" to "Bearer {{token}}"),
            ),
            redactSensitiveHeaders = false,
        )
        assertTrue(unredacted.contains("Bearer demo-token-123"))
    }

    @Test
    fun workbench_sendCurlParsesAndExecutes() = runTest {
        val executor = RecordingExecutor()
        val workbench = SpatialApiWorkbench(executor = executor)
        workbench.setVariables(
            mapOf("baseUrl" to "https://api.example.test", "token" to "demo-token-123"),
        )
        val result = workbench.sendCurl(
            "curl -X POST '{{baseUrl}}/items' -H 'Authorization: Bearer {{token}}' -d '{\"a\":1}'",
        )
        assertTrue(result.passed)
        val sent = executor.requests.single()
        assertEquals(HttpVerb.POST, sent.method)
        assertEquals("https://api.example.test/items", sent.url)
        assertEquals("Bearer demo-token-123", sent.headers["Authorization"])
        assertEquals("""{"a":1}""", sent.body)
    }

    @Test
    fun workbench_variablePrecedenceCollectionEnvironmentGlobal() {
        val workbench = SpatialApiWorkbench()
        workbench.saveCollection(
            ApiCollection(
                id = "col-1",
                name = "Users",
                variables = mapOf(
                    "baseUrl" to "https://collection.example.test",
                    "token" to "collection-token",
                ),
            ),
        )
        val env = workbench.upsertEnvironment(
            ApiEnvironment(
                id = "env-1",
                name = "Staging",
                variables = mapOf("token" to "env-token"),
            ),
        )
        assertEquals("Staging", workbench.state.value.activeEnvironment?.name)
        workbench.setVariable("token", "global-token")

        val resolved = workbench.resolve(spec(url = "{{baseUrl}}/me", headers = mapOf("X-Token" to "{{token}}")), "col-1")
        assertEquals("https://collection.example.test/me", resolved.spec.url)
        assertEquals("global-token", resolved.spec.headers["X-Token"])

        workbench.removeVariable("token")
        val withoutGlobal = workbench.resolve(spec(url = "{{baseUrl}}/me", headers = mapOf("X-Token" to "{{token}}")), "col-1")
        assertEquals("env-token", withoutGlobal.spec.headers["X-Token"])
        assertTrue(env.id.isNotBlank())
    }

    @Test
    fun workbench_environmentCrudAndSelection() {
        val workbench = SpatialApiWorkbench(historyIdGenerator = { "id" })
        val first = workbench.upsertEnvironment(ApiEnvironment(id = "env-1", name = "Dev"))
        assertEquals("env-1", workbench.state.value.activeEnvironmentId)
        assertTrue(workbench.selectEnvironment(first.id))

        val second = workbench.upsertEnvironment(ApiEnvironment(name = "Prod", variables = mapOf("x" to "1")))
        assertTrue(second.id.isNotBlank())
        assertEquals(2, workbench.state.value.environments.size)
        assertTrue(workbench.selectEnvironment(second.id))
        assertEquals(second.id, workbench.state.value.activeEnvironmentId)
        assertFalse(workbench.selectEnvironment("missing"))

        assertTrue(workbench.deleteEnvironment(second.id))
        assertEquals("env-1", workbench.state.value.activeEnvironmentId)
        assertFalse(workbench.deleteEnvironment(second.id))
        assertTrue(workbench.selectEnvironment(null))
        assertNull(workbench.state.value.activeEnvironmentId)
    }

    @Test
    fun workbench_setAndRemoveVariable() {
        val workbench = SpatialApiWorkbench()
        workbench.setVariable("host", "https://api.example.test")
        workbench.setVariable("token", "demo-token-123")
        assertEquals(2, workbench.state.value.variables.size)
        workbench.removeVariable("token")
        assertEquals(mapOf("host" to "https://api.example.test"), workbench.state.value.variables)
        workbench.setVariables(mapOf("a" to "1"))
        assertEquals(mapOf("a" to "1"), workbench.state.value.variables)
    }

    // ── Collections ──────────────────────────────────────────────────────────

    @Test
    fun collection_saveAssignsIdAndUpserts() {
        val workbench = SpatialApiWorkbench(idGenerator = { "generated-1" })
        val created = workbench.saveCollection(ApiCollection(name = "First"))
        assertEquals("generated-1", created.id)
        assertEquals("generated-1", workbench.state.value.activeCollectionId)

        workbench.saveCollection(ApiCollection(id = "generated-1", name = "Renamed"))
        assertEquals(1, workbench.state.value.collections.size)
        assertEquals("Renamed", workbench.getCollection("generated-1")?.name)

        workbench.saveCollection(ApiCollection(id = "col-2", name = "Second"))
        assertEquals(2, workbench.state.value.collections.size)
        assertEquals("generated-1", workbench.state.value.activeCollectionId)
    }

    @Test
    fun collection_deleteAndSelect() {
        val workbench = SpatialApiWorkbench()
        workbench.saveCollection(ApiCollection(id = "col-1", name = "One"))
        workbench.saveCollection(ApiCollection(id = "col-2", name = "Two"))
        assertTrue(workbench.selectCollection("col-2"))
        assertEquals("col-2", workbench.state.value.activeCollectionId)
        assertFalse(workbench.selectCollection("missing"))

        assertTrue(workbench.deleteCollection("col-2"))
        assertEquals("col-1", workbench.state.value.activeCollectionId)
        assertFalse(workbench.deleteCollection("col-2"))
        assertTrue(workbench.selectCollection(null))
        assertNull(workbench.state.value.activeCollectionId)
    }

    @Test
    fun collection_addUpdateRemoveRequest() {
        val counter = Array(1) { 0 }
        val workbench = SpatialApiWorkbench(idGenerator = { "gen-${++counter[0]}" })
        workbench.saveCollection(ApiCollection(id = "col-1", name = "Users"))
        val added = workbench.addRequest("col-1", spec(id = "", name = "List users"))
        assertNotNull(added)
        assertEquals("gen-1", added!!.id)
        assertEquals("gen-1", workbench.state.value.selectedRequestId)
        assertNull(workbench.addRequest("missing", spec()))
        assertNull(workbench.addRequest("col-1", spec(id = "gen-1")))

        val updated = added.copy(name = "List all users", method = HttpVerb.POST)
        assertTrue(workbench.updateRequest("col-1", updated))
        assertEquals("List all users", workbench.getRequest("col-1", "gen-1")?.name)
        assertEquals(HttpVerb.POST, workbench.getRequest("col-1", "gen-1")?.method)
        assertFalse(workbench.updateRequest("col-1", spec(id = "missing")))
        assertFalse(workbench.updateRequest("missing", spec(id = "gen-1")))

        assertTrue(workbench.setAssertions("col-1", "gen-1", listOf(ApiAssertion.statusEquals(200))))
        assertEquals(1, workbench.getCollection("col-1")?.assertions?.size)
        assertTrue(workbench.removeRequest("col-1", "gen-1"))
        assertTrue(workbench.getCollection("col-1")!!.requests.isEmpty())
        assertTrue(workbench.getCollection("col-1")!!.assertions.isEmpty())
        assertNull(workbench.state.value.selectedRequestId)
        assertFalse(workbench.removeRequest("col-1", "gen-1"))
    }

    @Test
    fun collection_setAssertionsValidationAndClearing() {
        val workbench = SpatialApiWorkbench()
        workbench.saveCollection(
            ApiCollection(id = "col-1", name = "Users", requests = listOf(spec(id = "req-1"))),
        )
        assertFalse(workbench.setAssertions("missing", "req-1", listOf(ApiAssertion.statusEquals(200))))
        assertFalse(workbench.setAssertions("col-1", "missing", listOf(ApiAssertion.statusEquals(200))))
        assertTrue(workbench.setAssertions("col-1", "req-1", listOf(ApiAssertion.statusEquals(204))))
        assertEquals(1, workbench.getCollection("col-1")!!.assertions["req-1"]?.size)
        assertTrue(workbench.setAssertions("col-1", "req-1", emptyList()))
        assertNull(workbench.getCollection("col-1")!!.assertions["req-1"])
    }

    @Test
    fun collection_exportRedactsSensitiveHeadersByDefault() {
        val workbench = SpatialApiWorkbench()
        workbench.saveCollection(
            ApiCollection(
                id = "col-1",
                name = "Secure",
                requests = listOf(
                    spec(
                        id = "req-1",
                        headers = mapOf(
                            "Authorization" to "Bearer demo-token-123",
                            "X-Api-Key" to "demo-key-456",
                            "X-Trace" to "trace-1",
                        ),
                    ),
                ),
            ),
        )
        val json = workbench.exportCollections()
        assertTrue(json.contains(ApiRedactor.REDACTED))
        assertTrue(json.contains("X-Trace"))
        assertFalse(json.contains("demo-token-123"))
        assertFalse(json.contains("demo-key-456"))
        val decoded = CollectionCodec.decode(json)
        assertEquals(ApiRedactor.REDACTED, decoded.single().requests.single().headers["Authorization"])
    }

    @Test
    fun collection_exportCanPreserveHeaders() {
        val workbench = SpatialApiWorkbench()
        workbench.saveCollection(
            ApiCollection(
                id = "col-1",
                name = "Secure",
                requests = listOf(
                    spec(id = "req-1", headers = mapOf("Authorization" to "Bearer demo-token-123")),
                ),
            ),
        )
        val json = workbench.exportCollections(redactSensitiveHeaders = false)
        assertTrue(json.contains("Bearer demo-token-123"))
        val decoded = CollectionCodec.decode(json)
        assertEquals("Bearer demo-token-123", decoded.single().requests.single().headers["Authorization"])
    }

    @Test
    fun collection_importExportRoundTrip() {
        val workbench = SpatialApiWorkbench()
        val collection = ApiCollection(
            id = "col-1",
            name = "Users API",
            description = "CRUD endpoints",
            variables = mapOf("baseUrl" to "https://api.example.test"),
            requests = listOf(
                spec(
                    id = "req-1",
                    name = "Create user",
                    method = HttpVerb.POST,
                    url = "{{baseUrl}}/users",
                    headers = mapOf("Content-Type" to "application/json"),
                    queryParams = mapOf("dryRun" to "true"),
                    body = """{"name":"Ada"}""",
                    timeoutMs = 5_000L,
                ),
            ),
            assertions = mapOf(
                "req-1" to listOf(ApiAssertion.statusEquals(201)),
                "req-2" to listOf(
                    ApiAssertion.headerContains("X-Trace", "abc"),
                    ApiAssertion.jsonPathEquals("id", "1"),
                    ApiAssertion.latencyUnderMs(250),
                ),
            ),
        )
        workbench.saveCollection(collection)
        val exported = workbench.exportCollections(pretty = false, redactSensitiveHeaders = false)
        val decoded = CollectionCodec.decode(exported)
        assertEquals(listOf(collection), decoded)
        assertEquals("Users API", decoded.single().name)
        assertEquals(2, decoded.single().assertions.size)
    }

    @Test
    fun collection_importReplacesOrMerges() {
        val workbench = SpatialApiWorkbench(idGenerator = { "gen" })
        workbench.saveCollection(ApiCollection(id = "col-1", name = "Existing"))
        workbench.saveCollection(ApiCollection(id = "col-2", name = "Keep"))

        val mergePayload = CollectionCodec.encode(
            listOf(
                ApiCollection(id = "col-2", name = "Updated"),
                ApiCollection(id = "col-3", name = "Added"),
            ),
            redactSensitiveHeaders = false,
        )
        val merged = workbench.importCollections(mergePayload, merge = true)
        assertEquals(2, merged.size)
        assertEquals(3, workbench.state.value.collections.size)
        assertEquals("Existing", workbench.getCollection("col-1")?.name)
        assertEquals("Updated", workbench.getCollection("col-2")?.name)
        assertEquals("Added", workbench.getCollection("col-3")?.name)

        val replacePayload = CollectionCodec.encode(
            listOf(ApiCollection(id = "col-9", name = "Only")),
            redactSensitiveHeaders = false,
        )
        workbench.importCollections(replacePayload, merge = false)
        assertEquals(1, workbench.state.value.collections.size)
        assertEquals("col-9", workbench.state.value.activeCollectionId)
        assertNull(workbench.state.value.lastError)
    }

    @Test
    fun collection_importInvalidJsonSetsError() {
        val workbench = SpatialApiWorkbench()
        val imported = workbench.importCollections("{not valid json")
        assertTrue(imported.isEmpty())
        assertTrue(workbench.state.value.lastError!!.contains("Collection import failed"))
    }

    @Test
    fun collection_importAcceptsBareArray() {
        val workbench = SpatialApiWorkbench(idGenerator = { "gen-id" })
        val payload = CollectionCodec.encode(
            listOf(ApiCollection(name = "Bare", requests = listOf(spec(id = "", name = "No id")))),
            redactSensitiveHeaders = false,
        )
        // Decode the archive and wrap its collections as a bare JSON array.
        val archive = CollectionCodec.decode(payload)
        val bareArray = """[{"id":"","name":"Bare","requests":[{"name":"No id"}]}]"""
        val imported = workbench.importCollections(bareArray)
        assertEquals(1, imported.size)
        assertEquals("gen-id", imported.single().id)
        assertEquals(1, archive.size)
    }

    @Test
    fun stateFlow_exposesInitialAndUpdatedState() = runTest {
        val workbench = SpatialApiWorkbench()
        assertEquals(ApiWorkbenchState(), workbench.state.value)
        workbench.setVariable("baseUrl", "https://api.example.test")
        val latest = workbench.state.first()
        assertEquals("https://api.example.test", latest.variables["baseUrl"])
        assertEquals(0, latest.historyCount)
    }
}
