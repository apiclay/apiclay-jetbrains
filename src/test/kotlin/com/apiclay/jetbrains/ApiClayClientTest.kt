package com.apiclay.jetbrains

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ApiClayClientTest {

    @Test
    fun `validates base URL, vendor, and route paths against traversal and injection`() {
        assertEquals("https://api.apiclay.com", ApiClayClient.validateBaseUrl("https://api.apiclay.com/"))
        assertThrows(ApiClayException::class.java) { ApiClayClient.validateBaseUrl("http://api.apiclay.com") }
        assertThrows(ApiClayException::class.java) { ApiClayClient.validateBaseUrl("https://user:pass@api.apiclay.com") }
        assertEquals("http://localhost:8080", ApiClayClient.validateBaseUrl("http://localhost:8080/", true))

        assertEquals("weather_api.v1", ApiClayClient.validateVendor("weather_api.v1"))
        assertThrows(ApiClayException::class.java) { ApiClayClient.validateVendor("../admin") }
        assertThrows(ApiClayException::class.java) { ApiClayClient.validateVendor("a/b") }

        assertEquals("v1/city%20forecast", ApiClayClient.normalizeRoutePath("/v1/city forecast/"))
        assertThrows(ApiClayException::class.java) { ApiClayClient.normalizeRoutePath("../secret") }
        assertThrows(ApiClayException::class.java) { ApiClayClient.normalizeRoutePath("items/%2e%2e/admin") }
        assertThrows(ApiClayException::class.java) { ApiClayClient.normalizeRoutePath("https://evil.example/x") }
        assertThrows(ApiClayException::class.java) { ApiClayClient.normalizeRoutePath("items?foo=bar") }
    }

    @Test
    fun `constructs gateway URLs, extract URLs, and ApiClay control headers accurately`() {
        val client = ApiClayClient()
        assertEquals(
            "https://api.apiclay.com/v1/api/weather/forecast?city=New+York&days=3",
            client.buildGatewayUrl("weather", "/forecast", linkedMapOf("city" to "New York", "days" to "3"))
        )
        assertEquals(
            "https://api.apiclay.com/v1/api/apiclay/extract?url=https%3A%2F%2Fexample.com%2Fa%3Fb%3D1",
            client.buildExtractUrl("https://example.com/a?b=1")
        )

        val headers = ApiClayClient.buildControlHeaders(
            ControlHeaderOptions(
                htmlFormat = "markdown",
                htmlSelector = "main article",
                renderMode = "auto",
                proxyConfig = ApiClayConstants.DEFAULT_PROXY_CONFIG,
                requestId = "req-101"
            )
        )
        assertEquals("markdown", headers["X-ApiClay-Html"])
        assertEquals("main article", headers["X-ApiClay-Html-Selector"])
        assertEquals("auto", headers["X-ApiClay-Render"])
        assertEquals(ApiClayConstants.DEFAULT_PROXY_CONFIG, headers["X-Proxy-Config"])
        assertEquals("req-101", headers["X-Request-ID"])

        assertThrows(ApiClayException::class.java) {
            ApiClayClient.buildControlHeaders(ControlHeaderOptions(requestId = "bad\r\nX-Inject: 1"))
        }
        assertThrows(ApiClayException::class.java) {
            ApiClayClient.buildControlHeaders(ControlHeaderOptions(htmlSelector = "main\nX-Evil: 1"))
        }
        assertThrows(ApiClayException::class.java) {
            ApiClayClient.buildControlHeaders(ControlHeaderOptions(proxyConfig = "not-json"))
        }

        // Forward-compatible: future server modes, long selectors, and new proxy pool schemas pass through
        val futureHeaders = ApiClayClient.buildControlHeaders(
            ControlHeaderOptions(
                htmlFormat = "dom_v2",
                htmlSelector = "x".repeat(300),
                renderMode = "hybrid",
                waitUntil = "networkidle3",
                proxyConfig = "{\"apiclay\":\"satellite\"}",
                requestId = "custom/req id " + "x".repeat(140),
                asyncMode = true
            ),
            extractOnly = true
        )
        assertEquals("dom_v2", futureHeaders["X-ApiClay-Html"])
        assertEquals("hybrid", futureHeaders["X-ApiClay-Render"])
        assertEquals("networkidle3", futureHeaders["X-ApiClay-Wait-Until"])
        assertEquals(300, futureHeaders["X-ApiClay-Html-Selector"]?.length)
        assertEquals("true", futureHeaders["X-ApiClay-Async"])
    }

    @Test
    fun `MCP JSON-RPC 2_0 handles initialize, searchApis, describeApi, and tool errors`() {
        val seen = mutableListOf<HttpRequestSpec>()
        val client = ApiClayClient(
            transport = HttpTransport { req ->
                seen.add(req)
                val body = JsonParser.parseString(req.body!!).asJsonObject
                val id = body.get("id").asLong
                when (body.get("method").asString) {
                    "initialize" -> HttpResponseData(
                        200,
                        mapOf("Content-Type" to "application/json"),
                        """{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2025-06-18","serverInfo":{"name":"apiclay"}}}"""
                    )
                    "tools/call" -> {
                        val tool = body.getAsJsonObject("params").get("name").asString
                        when (tool) {
                            "apiclay_search_apis" -> HttpResponseData(
                                200,
                                mapOf("Content-Type" to "application/json"),
                                """{"jsonrpc":"2.0","id":$id,"result":{"structuredContent":{"query":"weather","count":1,"results":[{"vendor":"openweather","title":"Open Weather","datasource_type":"custom_http_api","visibility":"public","tags":["weather"],"pricing":{"cost_per_request":0.002,"credits_per_call":0.002,"trial_requests":5},"route_count":2}],"billing_note":"Failed calls are refunded."},"isError":false}}"""
                            )
                            "apiclay_describe_api" -> HttpResponseData(
                                200,
                                mapOf("Content-Type" to "application/json"),
                                """{"jsonrpc":"2.0","id":$id,"result":{"content":[{"type":"text","text":"{\"vendor\":\"openweather\",\"title\":\"Open Weather\",\"tags\":[],\"datasource_type\":\"custom_http_api\",\"visibility\":\"public\",\"pricing\":{\"cost_per_request\":0.002,\"credits_per_call\":0.002,\"trial_requests\":5},\"call_path_prefix\":\"/v1/api/openweather/\",\"routes\":[{\"kind\":\"custom_http\",\"method\":\"GET\",\"path\":\"/forecast\",\"example\":{\"vendor\":\"openweather\",\"path\":\"forecast\",\"method\":\"GET\"}}],\"notes\":[]}"}],"isError":false}}"""
                            )
                            else -> HttpResponseData(
                                200,
                                mapOf("Content-Type" to "application/json"),
                                """{"jsonrpc":"2.0","id":$id,"result":{"isError":true,"structuredContent":{"error":{"code":"NOT_FOUND","message":"Unknown vendor"}}}}"""
                            )
                        }
                    }
                    else -> HttpResponseData(
                        200,
                        mapOf("Content-Type" to "application/json"),
                        """{"jsonrpc":"2.0","id":$id,"error":{"code":-32601,"message":"Method not found"}}"""
                    )
                }
            }
        )

        val init = client.initializeMcp("apiclay_test_123")
        assertEquals("2025-06-18", init.get("protocolVersion").asString)

        val search = client.searchApis("apiclay_test_123", query = "weather", limit = 10)
        assertEquals(1, search.count)
        assertEquals("openweather", search.results[0].vendor)
        assertEquals(0.002, search.results[0].pricing.creditsPerCall)

        val desc = client.describeApi("apiclay_test_123", "openweather")
        assertEquals("/v1/api/openweather/", desc.callPathPrefix)
        assertEquals("/forecast", desc.routes[0].path)

        assertEquals(3, seen.size)
        assertEquals("https://api.apiclay.com/v1/mcp", seen[0].url)
        assertEquals("Bearer apiclay_test_123", seen[0].headers["Authorization"])
        assertEquals("2025-06-18", seen[0].headers["MCP-Protocol-Version"])
    }

    @Test
    fun `callRoute, extractUrl GET, and extractBatch POST NDJSON parse responses and billing headers`() {
        val seen = mutableListOf<HttpRequestSpec>()
        val client = ApiClayClient(
            transport = HttpTransport { req ->
                seen.add(req)
                when {
                    req.url.startsWith("https://api.apiclay.com/v1/api/apiclay/extract") && req.method == "GET" ->
                        HttpResponseData(
                            200,
                            mapOf(
                                "Content-Type" to "text/markdown",
                                "X-ApiClay-Extract-Cost" to "0.002",
                                "X-ApiClay-Browser-Fee" to "0.005",
                                "X-ApiClay-Proxy-Fee" to "0.0003",
                                "X-ApiClay-Data-Bytes" to "18000"
                            ),
                            "# Page Title"
                        )
                    req.url == "https://api.apiclay.com/v1/api/apiclay/extract" && req.method == "POST" ->
                        HttpResponseData(
                            200,
                            mapOf("Content-Type" to "application/x-ndjson"),
                            """
                            {"index":0,"url":"https://a.example","status":200,"result":"# A","charged":true}
                            {"index":1,"url":"https://b.example","status":502,"error":"UPSTREAM_ERROR","charged":false}
                            """.trimIndent()
                        )
                    else -> HttpResponseData(200, mapOf("Content-Type" to "application/json"), """{"ok":true}""")
                }
            }
        )

        val routeRes = client.callRoute(
            CallRouteRequest(
                vendor = "acme",
                path = "/items",
                method = "POST",
                bodyJson = """{"active":true}""",
                headers = mapOf(
                    "Authorization" to "Bearer IGNORED",
                    "Token" to "IGNORED",
                    "Host" to "evil.example",
                    "Cookie" to "sid=spoof",
                    "X-Custom" to "1"
                ),
                controls = ControlHeaderOptions(requestId = "req-route-1")
            ),
            "apiclay_real_key"
        )
        assertEquals("""{"ok":true}""", routeRes.body)
        assertEquals("Bearer apiclay_real_key", seen[0].headers["Authorization"])
        assertFalse(seen[0].headers.containsKey("Token"))
        assertFalse(seen[0].headers.containsKey("Host"))
        assertFalse(seen[0].headers.containsKey("Cookie"))
        assertEquals("1", seen[0].headers["X-Custom"])
        assertEquals("req-route-1", seen[0].headers["X-Request-ID"])

        val extractRes = client.extractUrl(
            ExtractUrlRequest(
                url = "https://example.com",
                proxyConfig = ApiClayConstants.DEFAULT_PROXY_CONFIG,
                htmlFormat = "markdown",
                htmlSelector = "main",
                renderMode = "auto",
                requestId = "req-ext-1"
            ),
            "apiclay_real_key"
        )
        assertEquals("# Page Title", extractRes.body)
        assertEquals("0.002", extractRes.billing.extractCost)
        assertEquals("0.005", extractRes.billing.browserFee)
        assertEquals("0.0003", extractRes.billing.proxyFee)
        assertEquals("18000", extractRes.billing.dataBytes)
        assertEquals("main", seen[1].headers["X-ApiClay-Html-Selector"])

        val batchLines = client.extractBatch(
            BatchExtractRequest(
                urls = listOf("https://a.example", "https://b.example"),
                proxyConfigJson = ApiClayConstants.DEFAULT_PROXY_CONFIG
            ),
            "apiclay_real_key"
        )
        assertEquals(2, batchLines.size)
        assertTrue(batchLines[0].charged)
        assertFalse(batchLines[1].charged)
        assertEquals("UPSTREAM_ERROR", batchLines[1].error)

        // Forward-compatible: >20 URLs and future proxy pool pass through to transport
        val largeBatch = client.extractBatch(
            BatchExtractRequest(
                urls = (1..25).map { "https://example.com/$it" },
                proxyConfigJson = "{\"apiclay\":\"satellite\"}"
            ),
            "apiclay_real_key"
        )
        assertEquals(2, largeBatch.size)
    }

    @Test
    fun `Client Apps MCP tools cover list, detail, create, add, update, and call without headers`() {
        val seenTools = mutableListOf<Pair<String, com.google.gson.JsonObject>>()
        val client = ApiClayClient(
            transport = HttpTransport { req ->
                val rpc = JsonParser.parseString(req.body!!).asJsonObject
                val id = rpc.get("id").asLong
                val params = rpc.getAsJsonObject("params")
                val tool = params.get("name").asString
                val args = params.getAsJsonObject("arguments")
                seenTools.add(tool to args)

                val body = when (tool) {
                    "apiclay_client_apps_list" -> if (args.has("app_id")) {
                        """{"jsonrpc":"2.0","id":$id,"result":{"structuredContent":{"app":{"app_id":"app_web1","name":"Web App","platform":"web","paused":false,"routes":[{"vendor":"recipes","method":"GET","path":"/search"}],"web_origins":["https://app.example.com"],"local_calls_per_hour":300,"spend_alert_credits_per_day":1.0},"sdks":[{"sdk":"@apiclay/web","install":"npm install @apiclay/web","start_code":"ApiClay.start({ appId: \"app_web1\" });","call_code":"await ApiClay.call(\"recipes/search\", {});"}],"calls":[{"call":"recipes/search","method":"GET"}],"today":{"calls":5,"errors":0,"credits_spent":0.01},"credits_left":12.5},"isError":false}}"""
                    } else {
                        """{"jsonrpc":"2.0","id":$id,"result":{"structuredContent":{"apps":[{"app_id":"app_web1","name":"Web App","platform":"web","paused":false}],"credits_left":12.5},"isError":false}}"""
                    }
                    "apiclay_client_app_create" ->
                        """{"jsonrpc":"2.0","id":$id,"result":{"structuredContent":{"app_id":"app_new77","sdks":[{"sdk":"@apiclay/web","install":"npm install @apiclay/web","start_code":"ApiClay.start({ appId: \"app_new77\" });","call_code":"await ApiClay.call(\"recipes/search\", {});"}],"calls":[{"call":"recipes/search","method":"GET"}],"credits_left":12.5},"isError":false}}"""
                    "apiclay_client_app_add", "apiclay_client_app_update" ->
                        """{"jsonrpc":"2.0","id":$id,"result":{"structuredContent":{"app":{"app_id":"app_new77","name":"Web App","platform":"web","paused":true,"local_calls_per_hour":500}},"isError":false}}"""
                    else ->
                        """{"jsonrpc":"2.0","id":$id,"result":{"structuredContent":{"status":200,"body":{"ok":true}},"isError":false}}"""
                }
                HttpResponseData(200, mapOf("Content-Type" to "application/json"), body)
            }
        )

        val listed = client.listClientApps("apiclay_test_key")
        assertEquals(1, listed.apps?.size)

        val detail = client.listClientApps("apiclay_test_key", appId = "app_web1")
        assertEquals("@apiclay/web", detail.sdks?.first()?.sdk)
        assertEquals(5L, detail.today?.calls)

        val created = client.createClientApp(
            "apiclay_test_key",
            ClientAppCreateRequest(
                name = "Web App",
                platform = "web",
                routes = listOf(ClientAppRouteSpec("recipes", "GET", "users/{id}")),
                webOrigins = listOf("https://app.example.com/")
            )
        )
        assertEquals("app_new77", created.appId)
        assertTrue(seenTools[2].second.get("request_id").asString.length >= 8)
        assertEquals("/users/{id}", seenTools[2].second.getAsJsonArray("routes").get(0).asJsonObject.get("path").asString)

        val added = client.addClientAppRoutes(
            "apiclay_test_key",
            ClientAppAddRequest(appId = "app_new77", webOrigins = listOf("https://staging.example.com"))
        )
        assertEquals("app_new77", added.app.appId)

        val updated = client.updateClientApp(
            "apiclay_test_key",
            ClientAppUpdateRequest(appId = "app_new77", paused = true, localCallsPerHour = 500, spendAlertCreditsPerDay = 2.0)
        )
        assertTrue(updated.app.paused)

        val callRes = client.callAsClientApp(
            "apiclay_test_key",
            ClientAppCallRequest(
                appId = "app_new77",
                vendor = "recipes",
                path = "/search",
                method = "POST",
                query = mapOf("q" to "paneer", "limit" to "10"),
                bodyJson = """{"filter":"veg"}"""
            )
        )
        assertEquals(200, callRes.asJsonObject.get("status").asInt)
        assertFalse(seenTools[5].second.has("headers"))
        assertTrue(seenTools[5].second.get("body").isJsonObject)

        assertThrows(ApiClayException::class.java) {
            client.callAsClientApp(
                "apiclay_test_key",
                ClientAppCallRequest(appId = "app_new77", vendor = "recipes", path = "/save", method = "POST", bodyJson = "[1, 2]")
            )
        }
        assertThrows(ApiClayException::class.java) {
            client.callApiViaMcp(
                "apiclay_test_key",
                vendor = "recipes",
                routePath = "/save",
                method = "POST",
                bodyJson = "\"not-an-object\""
            )
        }

        assertThrows(ApiClayException::class.java) { ApiClayClient.validateClientAppId("apiclay_secret_key") }
        assertThrows(ApiClayException::class.java) { ApiClayClient.validateWebOrigin("https://example.com\r\nX-Evil: 1") }
        assertThrows(ApiClayException::class.java) { client.updateClientApp("apiclay_test_key", ClientAppUpdateRequest(appId = "app_new77")) }
        assertThrows(ApiClayException::class.java) { client.addClientAppRoutes("apiclay_test_key", ClientAppAddRequest(appId = "app_new77")) }
    }

    @Test
    fun `forward-compatibility allows future server values and propagates server 400_403 while keeping safety guards and nullable callCode`() {
        // 1. URL & header safety guards hold
        assertThrows(ApiClayException::class.java) { ApiClayClient.validateVendor("../admin") }
        assertThrows(ApiClayException::class.java) { ApiClayClient.validateBridgeId("../balance") }
        assertThrows(ApiClayException::class.java) { ApiClayClient.validateBridgeId("id%2fescape") }
        assertThrows(ApiClayException::class.java) { ApiClayClient.normalizeRoutePath("v1/%2e%2e/secret") }
        assertThrows(ApiClayException::class.java) { ApiClayClient.validateRequestId("bad\r\nX-Inject: 1") }
        assertThrows(ApiClayException::class.java) { ApiClayClient.validateWaitUntil("load\r\nX-Inject: 1") }

        // 2. Secret-key leak guard holds without arbitrary app_ length cap
        assertThrows(ApiClayException::class.java) { ApiClayClient.validateClientAppId("apiclay_live_secret") }
        assertEquals("app_" + "x".repeat(80), ApiClayClient.validateClientAppId("app_" + "x".repeat(80)))

        // 3. Future server enums, caps, slugs, and IDs pass through cleanly
        assertEquals("a", ApiClayClient.validateClientAppVendor("a"))
        assertEquals("acme.v2", ApiClayClient.validateClientAppVendor("acme.v2"))
        assertEquals("mon-123_future", ApiClayClient.validateBridgeId("mon-123_future"))
        assertEquals("graphql", ApiClayClient.validateImportKind("graphql"))
        assertEquals("live_url", ApiClayClient.validateImportKind("live_url"))
        assertEquals("networkidle3", ApiClayClient.validateWaitUntil("networkidle3"))

        val client = ApiClayClient(
            transport = HttpTransport { req ->
                if (req.url.endsWith("/v1/import")) {
                    HttpResponseData(400, mapOf("Content-Type" to "application/json"), "{\"error\":\"UNSUPPORTED_KIND\",\"message\":\"live_url not allowed\"}")
                } else if (req.url.endsWith("/v1/mcp")) {
                    val rpc = JsonParser.parseString(req.body!!).asJsonObject
                    val id = rpc.get("id").asLong
                    val params = rpc.getAsJsonObject("params")
                    val tool = params.get("name").asString
                    val args = params.getAsJsonObject("arguments")
                    if (tool == "apiclay_client_app_call" && args.get("vendor").asString == "apiclay") {
                        HttpResponseData(
                            200,
                            mapOf("Content-Type" to "application/json"),
                            "{\"jsonrpc\":\"2.0\",\"id\":$id,\"result\":{\"isError\":true,\"structuredContent\":{\"error\":{\"code\":\"ROUTE_NOT_ALLOWED_IN_APPS\",\"message\":\"apiclay disallowed\"}}}}"
                        )
                    } else {
                        HttpResponseData(
                            200,
                            mapOf("Content-Type" to "application/json"),
                            "{\"jsonrpc\":\"2.0\",\"id\":$id,\"result\":{\"structuredContent\":{\"count\":0,\"results\":[],\"billing_note\":\"\",\"app\":{\"app_id\":\"app_old1\",\"name\":\"Old\",\"platform\":\"flutter\",\"paused\":false},\"sdks\":[{\"sdk\":\"@apiclay/web\",\"install\":\"npm install @apiclay/web\",\"start_code\":\"ApiClay.start({ appId: \\\"app_old1\\\" });\"}]},\"isError\":false}}"
                        )
                    }
                } else {
                    HttpResponseData(200, mapOf("Content-Type" to "application/json"), "{\"ok\":true}")
                }
            }
        )

        client.searchApis("apiclay_test_key", query = "analytics", datasourceType = "clickhouse", limit = 100)
        client.searchCatalogRest("apiclay_test_key", CatalogRestSearchRequest(query = "analytics", datasourceType = "clickhouse", limit = 100))
        client.extractUrlViaMcp(
            "apiclay_test_key",
            McpExtractUrlRequest(urls = (1..25).map { "https://example.com/$it" }, format = "dom_v2", render = "hybrid", proxyType = "satellite")
        )
        client.createClientApp(
            "apiclay_test_key",
            ClientAppCreateRequest(
                name = "N".repeat(120),
                platform = "flutter",
                routes = (1..205).map { ClientAppRouteSpec("a", "GET", "/" + "p".repeat(600) + "/$it") },
                webOrigins = (1..55).map { "https://sub$it.example.com" }
            )
        )
        client.updateClientApp("apiclay_test_key", ClientAppUpdateRequest(appId = "app_old1", localCallsPerHour = 50_000))
        client.restExportWebset("apiclay_test_key", "ws-123", "parquet")

        // Server 400/403 propagates cleanly
        val importErr = assertThrows(ApiClayException::class.java) {
            client.restImportSpec("apiclay_test_key", ImportSpecRequest(content = "https://example.com", kind = "live_url"))
        }
        assertEquals(400, importErr.status)
        assertEquals("UNSUPPORTED_KIND", importErr.code)

        val appErr = assertThrows(ApiClayException::class.java) {
            client.callAsClientApp("apiclay_test_key", ClientAppCallRequest(appId = "app_old1", vendor = "apiclay", path = "/extract"))
        }
        assertEquals("ROUTE_NOT_ALLOWED_IN_APPS", appErr.code)

        // Finite-number guard rejects NaN/Infinity
        assertThrows(ApiClayException::class.java) {
            client.updateClientApp("apiclay_test_key", ClientAppUpdateRequest(appId = "app_old1", spendAlertCreditsPerDay = Double.NaN))
        }

        // Optional callCode and calls stay null-safe
        val detail = client.listClientApps("apiclay_test_key", appId = "app_old1")
        assertEquals(null, detail.sdks?.first()?.callCode)
        assertEquals(null, detail.calls)
    }

    @Test
    fun `ApiClay REST and MCP client covers all 18 hosted MCP tools and all v1 REST endpoints`() {
        assertEquals(18, ApiClayConstants.MCP_TOOL_NAMES.size)
        val seenTools = mutableSetOf<String>()
        val seenRest = mutableListOf<String>()

        val client = ApiClayClient(
            transport = HttpTransport { req ->
                if (req.url.endsWith("/v1/mcp")) {
                    val rpc = JsonParser.parseString(req.body!!).asJsonObject
                    val id = rpc.get("id").asLong
                    val tool = rpc.getAsJsonObject("params").get("name").asString
                    seenTools.add(tool)
                    HttpResponseData(
                        200,
                        mapOf("Content-Type" to "application/json"),
                        "{\"jsonrpc\":\"2.0\",\"id\":$id,\"result\":{\"structuredContent\":{\"status\":200,\"body\":{\"ok\":true},\"body_encoding\":\"json\",\"body_bytes\":11,\"truncated\":false},\"isError\":false}}"
                    )
                } else {
                    val uri = java.net.URI(req.url)
                    seenRest.add("${req.method} ${uri.path}")
                    HttpResponseData(200, mapOf("Content-Type" to "application/json"), "{\"ok\":true}")
                }
            }
        )

        client.callApiViaMcp("apiclay_v2", vendor = "scraper", routePath = "jobs", method = "POST", asyncMode = true)
        client.listMonitorsViaMcp("apiclay_v2", monitorId = "mon1")
        client.createMonitorViaMcp(
            "apiclay_v2",
            MonitorCreateRequest(
                name = "Price Watch",
                target = MonitorTarget("shop", "price", "GET"),
                schedule = MonitorSchedule(intervalSeconds = 3600),
                webhook = MonitorWebhook("https://hooks.example.com/p", "secret123456")
            )
        )
        client.updateMonitorViaMcp(
            "apiclay_v2",
            MonitorUpdateRequest(
                monitorId = "mon1",
                name = "Price Watch 2",
                target = MonitorTarget("shop", "price", "GET"),
                schedule = MonitorSchedule(intervalSeconds = 7200),
                active = false
            )
        )
        client.deleteMonitorViaMcp("apiclay_v2", "mon1")
        client.createWebsetViaMcp(
            "apiclay_v2",
            WebsetCreateRequest(name = "Enrich", kind = "route", rows = listOf(mapOf("domain" to "example.com")), concurrency = 4)
        )
        client.getWebsetStatusViaMcp("apiclay_v2")
        client.getWebsetResultsViaMcp("apiclay_v2", WebsetResultsRequest(websetId = "ws1", offset = 0, limit = 25))
        client.extractUrlViaMcp("apiclay_v2", McpExtractUrlRequest(url = "https://example.com", format = "markdown", proxyType = "residential"))
        client.importSpecViaMcp("apiclay_v2", ImportSpecRequest(content = "curl https://api.example.com/items", kind = "curl"))
        client.createApiViaMcp(
            "apiclay_v2",
            ApiListingCreateRequest(
                name = "Demo API",
                shortTitle = "Demo listing",
                version = "1.0",
                about = "A valid description with enough characters.",
                category = "Data",
                tags = listOf("demo"),
                payAsYouGoPrice = 0.002,
                status = "private",
                isActive = false
            )
        )

        for (expectedTool in listOf(
            "apiclay_call_api",
            "apiclay_monitor_list",
            "apiclay_monitor_create",
            "apiclay_monitor_update",
            "apiclay_monitor_delete",
            "apiclay_webset_create",
            "apiclay_webset_status",
            "apiclay_webset_results",
            "apiclay_extract_url",
            "apiclay_import_spec",
            "apiclay_api_create"
        )) {
            assertTrue(seenTools.contains(expectedTool), "Missing MCP tool invocation: $expectedTool")
        }

        client.getAccountStatus("apiclay_v2", AccountStatusRequest(tz = "UTC", includeAnalytics = true))
        client.getPricingCatalog("apiclay_v2")
        client.searchCatalogRest("apiclay_v2", CatalogRestSearchRequest(query = "weather", limit = 10))
        client.describeCatalogRest("apiclay_v2", "openweather")
        client.restListMonitors("apiclay_v2")
        client.restCreateMonitor(
            "apiclay_v2",
            MonitorCreateRequest(
                name = "M1",
                target = MonitorTarget("shop", "items", "GET"),
                schedule = MonitorSchedule(intervalSeconds = 600),
                webhook = MonitorWebhook("https://hooks.example.com/m1", "secret123456")
            )
        )
        client.restGetMonitor("apiclay_v2", "mon1")
        client.restUpdateMonitor(
            "apiclay_v2",
            MonitorUpdateRequest(
                monitorId = "mon1",
                name = "M1 Updated",
                target = MonitorTarget("shop", "items", "GET"),
                schedule = MonitorSchedule(intervalSeconds = 900)
            )
        )
        client.restRunMonitor("apiclay_v2", "mon1")
        client.restListMonitorDeliveries("apiclay_v2", "mon1")
        client.restDeleteMonitor("apiclay_v2", "mon1")
        client.restListWebsets("apiclay_v2")
        client.restCreateWebset("apiclay_v2", WebsetCreateRequest(name = "W1", kind = "extract", rows = listOf(mapOf("url" to "https://example.com"))))
        client.restCreateWebsetCsv("apiclay_v2", "url\nhttps://example.com\n")
        client.restGetWebset("apiclay_v2", "ws1")
        client.restGetWebsetRows("apiclay_v2", "ws1", WebsetRowsRequest(offset = 0, limit = 50))
        client.restExportWebset("apiclay_v2", "ws1", "jsonl")
        client.restExportWebset("apiclay_v2", "ws1", "csv")
        client.restPauseWebset("apiclay_v2", "ws1")
        client.restResumeWebset("apiclay_v2", "ws1")
        client.restCancelWebset("apiclay_v2", "ws1")
        client.restDeleteWebset("apiclay_v2", "ws1")
        client.restImportSpec("apiclay_v2", ImportSpecRequest(content = "openapi: 3.0.0", kind = "openapi"))
        client.restCreateApi(
            "apiclay_v2",
            ApiListingCreateRequest(
                name = "Bridge API",
                shortTitle = "Created over REST",
                version = "1.0",
                about = "Long enough description for REST creation.",
                category = "Data",
                tags = listOf("rest"),
                payAsYouGoPrice = 0.001,
                status = "public",
                isActive = true
            )
        )
        client.restListAutomations("apiclay_v2")
        client.restCreateAutomation("apiclay_v2", "{\"name\":\"Auto 1\"}")
        client.restListAutomationRuns("apiclay_v2", AutomationRunsRequest(automationId = "auto1", limit = 25))

        for (expectedRest in listOf(
            "GET /v1/account/status",
            "GET /v1/pricing/catalog",
            "GET /v1/catalog/search",
            "GET /v1/catalog/openweather",
            "GET /v1/monitors",
            "POST /v1/monitors",
            "GET /v1/monitors/mon1",
            "PUT /v1/monitors/mon1",
            "POST /v1/monitors/mon1/run",
            "GET /v1/monitors/mon1/deliveries",
            "DELETE /v1/monitors/mon1",
            "GET /v1/websets",
            "POST /v1/websets",
            "GET /v1/websets/ws1",
            "GET /v1/websets/ws1/rows",
            "GET /v1/websets/ws1/export.jsonl",
            "GET /v1/websets/ws1/export.csv",
            "POST /v1/websets/ws1/pause",
            "POST /v1/websets/ws1/resume",
            "POST /v1/websets/ws1/cancel",
            "DELETE /v1/websets/ws1",
            "POST /v1/import",
            "POST /v1/apis",
            "GET /v1/automations",
            "POST /v1/automations",
            "GET /v1/automations/runs"
        )) {
            assertTrue(seenRest.contains(expectedRest), "Missing /v1/ REST call: $expectedRest")
        }
    }

    @Test
    fun `handles binary responses, ApiClay vs upstream 401_402_403 errors, not-found semantics, and GET-with-body rejection`() {
        assertTrue(ApiClayClient.isTextContentType("application/json; charset=utf-8"))
        assertTrue(ApiClayClient.isTextContentType("image/svg+xml"))
        assertFalse(ApiClayClient.isTextContentType("image/png"))
        assertFalse(ApiClayClient.isTextContentType("application/pdf"))

        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val client = ApiClayClient(
            transport = HttpTransport { req ->
                val path = java.net.URI(req.url).path
                when (path) {
                    "/v1/api/shots/png" -> HttpResponseData(200, mapOf("Content-Type" to "image/png"), "", pngBytes)
                    "/v1/api/vendor/upstream-401" -> HttpResponseData(
                        401,
                        mapOf("Content-Type" to "application/json"),
                        """{"error":"unauthorized","message":"Vendor token expired"}"""
                    )
                    "/v1/api/vendor/upstream-402" -> HttpResponseData(
                        402,
                        mapOf("Content-Type" to "application/json"),
                        """{"error":"quota_exceeded","message":"Upgrade upstream plan"}"""
                    )
                    "/v1/api/vendor/apiclay-403" -> HttpResponseData(
                        403,
                        mapOf("Content-Type" to "application/json"),
                        """{"error":"AUTH_FAILED","code":"AUTH_FAILED","message":"Key revoked"}"""
                    )
                    "/v1/api/vendor/apiclay-402" -> HttpResponseData(
                        402,
                        mapOf("Content-Type" to "application/json"),
                        """{"error":"INSUFFICIENT_BALANCE","code":"INSUFFICIENT_BALANCE","message":"No credits"}"""
                    )
                    "/v1/monitors/missing1" -> HttpResponseData(404, mapOf("Content-Type" to "application/json"), """{"error":"Not found"}""")
                    "/v1/monitors/badroute" -> HttpResponseData(
                        404,
                        mapOf("Content-Type" to "application/json"),
                        """{"error":"NOT_FOUND","code":"NOT_FOUND","message":"Route not found"}"""
                    )
                    "/v1/mcp" -> HttpResponseData(
                        401,
                        mapOf("Content-Type" to "application/json"),
                        """{"error":"AUTH_FAILED","code":"AUTH_FAILED","message":"Bad MCP key"}"""
                    )
                    else -> HttpResponseData(200, mapOf("Content-Type" to "application/json"), """{"ok":true}""")
                }
            }
        )

        // Binary PNG preserved cleanly
        val binRes = client.callRoute(CallRouteRequest("shots", "png", controls = ControlHeaderOptions(htmlFormat = "screenshot")), "apiclay_key")
        assertTrue(binRes.isBinary)
        assertEquals(pngBytes.size, binRes.byteLength)
        assertTrue(binRes.bodyBytes!!.contentEquals(pngBytes))

        // Upstream 401/402 attributed to called API
        val up401 = assertThrows(ApiClayException::class.java) {
            client.callRoute(CallRouteRequest("vendor", "upstream-401"), "apiclay_key")
        }
        assertEquals("UPSTREAM_HTTP_401", up401.code)
        assertTrue(up401.isUpstreamError)
        assertTrue(up401.message.contains("not from your ApiClay account", ignoreCase = true))

        val up402 = assertThrows(ApiClayException::class.java) {
            client.callRoute(CallRouteRequest("vendor", "upstream-402"), "apiclay_key")
        }
        assertEquals("UPSTREAM_HTTP_402", up402.code)
        assertTrue(up402.isUpstreamError)

        // ApiClay own 403 AUTH_FAILED, 402 INSUFFICIENT_BALANCE, MCP 401 AUTH_FAILED
        val own403 = assertThrows(ApiClayException::class.java) {
            client.callRoute(CallRouteRequest("vendor", "apiclay-403"), "apiclay_key")
        }
        assertEquals("AUTH_FAILED", own403.code)
        assertEquals(403, own403.status)

        val own402 = assertThrows(ApiClayException::class.java) {
            client.callRoute(CallRouteRequest("vendor", "apiclay-402"), "apiclay_key")
        }
        assertEquals("INSUFFICIENT_BALANCE", own402.code)

        val mcp401 = assertThrows(ApiClayException::class.java) {
            client.searchApis("apiclay_key", query = "weather")
        }
        assertEquals("AUTH_FAILED", mcp401.code)
        assertEquals(401, mcp401.status)

        // Not-found classification
        assertEquals(null, client.restGetMonitorIfFound("apiclay_key", "missing1"))
        val route404 = assertThrows(ApiClayException::class.java) {
            client.restGetMonitorIfFound("apiclay_key", "badroute")
        }
        assertFalse(ApiClayClient.isNotFoundError(route404))
        assertTrue(ApiClayClient.isNotFoundError(ApiClayException("MCP_TOOL_ERROR", "NOT_OWNER: monitor missing")))
        assertTrue(ApiClayClient.isNotFoundError(ApiClayException("MCP_TOOL_ERROR", "SOURCE_UNAVAILABLE: API not found")))

        // GET with body rejected cleanly
        val getBodyErr = assertThrows(ApiClayException::class.java) {
            client.callRoute(CallRouteRequest("vendor", "ok", method = "GET", bodyJson = """{"a":1}"""), "apiclay_key")
        }
        assertEquals("BODY_NOT_ALLOWED_FOR_GET", getBodyErr.code)
    }

    @Test
    fun `own-proxy host-match guard, days_start_date, ISO dates, monitor RMW PUT, API merge, and Client Apps pagination`() {
        assertEquals("proxy.example.com:8080", ApiClayClient.validateOwnProxyHostname("proxy.example.com:8080"))
        assertThrows(ApiClayException::class.java) { ApiClayClient.validateOwnProxyHostname("http://proxy.example.com:8080") }
        assertThrows(ApiClayException::class.java) { ApiClayClient.validateOwnProxyHostname("user:pw@proxy.example.com:8080") }

        val saved = OwnProxyCredentials("proxy.example.com:8080", "alice", "pw")
        val attached = JsonParser.parseString(ApiClayClient.attachOwnProxyIfHostMatches(null, saved, true)!!).asJsonObject
        assertEquals("proxy.example.com:8080", attached.get("hostname").asString)
        assertEquals("alice", attached.get("username").asString)
        assertEquals("pw", attached.get("password").asString)

        val mismatchErr = assertThrows(ApiClayException::class.java) {
            ApiClayClient.attachOwnProxyIfHostMatches("""{"hostname":"other.example.com:8080"}""", saved, true)
        }
        assertEquals("PROXY_HOST_MISMATCH", mismatchErr.code)
        assertThrows(ApiClayException::class.java) {
            ApiClayClient.attachOwnProxyIfHostMatches("""{"apiclay":"residential"}""", saved, true)
        }

        // Webhook secret, ISO date conversion (preserving user payload keys), list parsing
        assertTrue(Regex("^[0-9a-f]{64}$").matches(ApiClayClient.generateWebhookSecret()))
        assertEquals("2026-04-15", ApiClayClient.normalizeStartDate("2026-04-15T10:30:00Z"))
        val isoObj = ApiClayClient.formatUnixTimestampsDeep(
            JsonParser.parseString("""{"created_at":1700000000,"last_sample":{"created_at":1700000000},"target":{"updated_at":1700000000}}""")
        ).asJsonObject
        assertEquals("2023-11-14T22:13:20Z", isoObj.get("created_at").asString)
        assertEquals(1700000000L, isoObj.getAsJsonObject("last_sample").get("created_at").asLong)
        assertEquals(1700000000L, isoObj.getAsJsonObject("target").get("updated_at").asLong)

        assertEquals(listOf("https://a.test", "https://b.test"), ApiClayClient.parseStringListInput("https://a.test\nhttps://b.test"))
        assertEquals(listOf("https://a.test"), ApiClayClient.parseStringListInput("""["https://a.test"]"""))

        val seen = mutableListOf<HttpRequestSpec>()
        val client = ApiClayClient(
            transport = HttpTransport { req ->
                seen.add(req)
                val uri = java.net.URI(req.url)
                when {
                    uri.path == "/v1/account/status" ->
                        HttpResponseData(200, mapOf("Content-Type" to "application/json"), """{"balance":10,"timezone":"UTC"}""")
                    uri.path == "/v1/pricing/catalog" ->
                        HttpResponseData(
                            200,
                            mapOf("Content-Type" to "application/json"),
                            """{"options":[{"type":"residential","country":"US"},{"type":"residential","country":"DE"}]}"""
                        )
                    uri.path == "/v1/monitors/mon42" && req.method == "GET" ->
                        HttpResponseData(
                            200,
                            mapOf("Content-Type" to "application/json"),
                            """{"monitor_id":"mon42","name":"Watch","target":{"vendor":"shop","path":"/price","method":"GET"},"schedule":{"interval_seconds":3600},"webhook":{"url":"https://hooks.example.com/w","secret":""},"active":true,"state":{"last_run_at":1700000000},"created_at":1700000000,"updated_at":1700000000}"""
                        )
                    uri.path == "/v1/monitors/mon42" && req.method == "PUT" ->
                        HttpResponseData(200, mapOf("Content-Type" to "application/json"), """{"monitor_id":"mon42","active":false}""")
                    uri.path == "/v1/apis" && req.method == "POST" ->
                        HttpResponseData(200, mapOf("Content-Type" to "application/json"), """{"username":"my-api"}""")
                    uri.path == "/v1/mcp" -> {
                        val rpc = JsonParser.parseString(req.body!!).asJsonObject
                        val id = rpc.get("id").asLong
                        val args = rpc.getAsJsonObject("params").getAsJsonObject("arguments")
                        val resp = if (!args.has("cursor")) {
                            """{"jsonrpc":"2.0","id":$id,"result":{"structuredContent":{"apps":[{"app_id":"app_1","name":"One","platform":"web","paused":false}],"next_cursor":"cur2","credits_left":9.0},"isError":false}}"""
                        } else {
                            """{"jsonrpc":"2.0","id":$id,"result":{"structuredContent":{"apps":[{"app_id":"app_2","name":"Two","platform":"ios","paused":true}],"credits_left":9.0},"isError":false}}"""
                        }
                        HttpResponseData(200, mapOf("Content-Type" to "application/json"), resp)
                    }
                    else -> HttpResponseData(200, mapOf("Content-Type" to "application/json"), """{"ok":true}""")
                }
            }
        )

        client.getAccountStatus("apiclay_k", AccountStatusRequest(tz = "UTC", includeAnalytics = true, days = 7, startDate = "2026-04-01T12:00:00Z"))
        assertTrue(seen[0].url.contains("days=7"))
        assertTrue(seen[0].url.contains("start_date=2026-04-01"))

        val catalog = JsonParser.parseString(client.getPricingCatalog("apiclay_k", country = "us").body).asJsonObject
        assertEquals(1, catalog.getAsJsonArray("options").size())

        client.restSetMonitorActive("apiclay_k", "mon42", false)
        val putBody = JsonParser.parseString(seen.first { it.method == "PUT" }.body!!).asJsonObject
        assertFalse(putBody.get("active").asBoolean)
        assertFalse(putBody.has("monitor_id"))
        assertFalse(putBody.has("state"))
        assertFalse(putBody.has("created_at"))
        assertFalse(putBody.getAsJsonObject("webhook").has("secret"))

        val apiCreated = JsonParser.parseString(
            client.restCreateApi(
                "apiclay_k",
                ApiListingCreateRequest(
                    name = "Demo",
                    shortTitle = "Demo",
                    version = "1.0",
                    about = "Demo description",
                    category = "Data",
                    tags = listOf("demo"),
                    payAsYouGoPrice = 0.002,
                    status = "private",
                    isActive = false,
                    datasourceType = "custom_http_api"
                )
            ).body
        ).asJsonObject
        assertEquals("private", apiCreated.get("status").asString)
        assertFalse(apiCreated.get("is_active").asBoolean)

        val allApps = client.listAllClientApps("apiclay_k")
        assertEquals(listOf("app_1", "app_2"), allApps.apps?.map { it.appId })
    }

    @Test
    fun `red-team fixes cover 403 classification, lowercase proxy host, async runs, control headers, export 202, resume cap, binary cap, and ByteArray equality`() {
        // Case-insensitive own-proxy hostname normalization
        assertEquals("proxy.example.com:8080", ApiClayClient.validateOwnProxyHostname("Proxy.Example.COM:8080"))
        val saved = OwnProxyCredentials("proxy.example.com:8080", "alice", "pw")
        val attached = JsonParser.parseString(
            ApiClayClient.attachOwnProxyIfHostMatches("""{"hostname":"PROXY.EXAMPLE.COM:8080"}""", saved, true)!!
        ).asJsonObject
        assertEquals("proxy.example.com:8080", attached.get("hostname").asString)
        assertEquals("pw", attached.get("password").asString)

        // inferBinaryExtension includes image/gif
        assertEquals("gif", ApiClayClient.inferBinaryExtension("image/gif"))
        assertEquals("png", ApiClayClient.inferBinaryExtension("image/png; charset=binary"))

        // ByteArray value equality on GatewayResponse and HttpResponseData
        val r1 = HttpResponseData(200, mapOf("Content-Type" to "image/png"), "", byteArrayOf(1, 2, 3))
        val r2 = HttpResponseData(200, mapOf("Content-Type" to "image/png"), "", byteArrayOf(1, 2, 3))
        assertEquals(r1, r2)
        assertEquals(r1.hashCode(), r2.hashCode())
        val g1 = GatewayResponse(200, "image/png", emptyMap(), BillingMetadata(), "", true, 3, byteArrayOf(1, 2, 3))
        val g2 = GatewayResponse(200, "image/png", emptyMap(), BillingMetadata(), "", true, 3, byteArrayOf(1, 2, 3))
        assertEquals(g1, g2)
        assertEquals(g1.hashCode(), g2.hashCode())

        val seen = mutableListOf<HttpRequestSpec>()
        val client = ApiClayClient(
            transport = HttpTransport { req ->
                seen.add(req)
                val path = java.net.URI(req.url).path
                when {
                    path == "/v1/monitors" && req.method == "POST" ->
                        HttpResponseData(403, mapOf("Content-Type" to "application/json"), """{"code":"PLAN_LIMIT","message":"Monitor limit reached"}""")
                    path == "/v1/mcp" ->
                        HttpResponseData(403, mapOf("Content-Type" to "application/json"), """{"error":"FORBIDDEN_WAF","message":"Blocked by edge"}""")
                    path == "/v1/websets/ws202/export.csv" ->
                        HttpResponseData(
                            202,
                            mapOf("Content-Type" to "application/json", "Retry-After" to "6"),
                            """{"status":"preparing","format":"csv","webset_id":"ws202"}"""
                        )
                    path == "/v1/api/huge/file" ->
                        HttpResponseData(
                            200,
                            mapOf("Content-Type" to "application/pdf"),
                            "",
                            ByteArray(ApiClayConstants.MAX_INLINE_BINARY_BYTES + 1)
                        )
                    else -> HttpResponseData(200, mapOf("Content-Type" to "application/json"), """{"ok":true,"run_id":"run_7"}""")
                }
            }
        )

        // Case-insensitive Content-Type check avoids duplicating lowercase content-type
        client.callRoute(
            CallRouteRequest(
                vendor = "acme",
                path = "items",
                method = "POST",
                headers = mapOf("content-type" to "text/plain"),
                bodyJson = "hello"
            ),
            "apiclay_rt"
        )
        assertEquals("text/plain", seen.last().headers["content-type"])
        assertEquals(null, seen.last().headers["Content-Type"])

        // Business 403 must NOT be misclassified as AUTH_FAILED
        val mon403 = assertThrows(ApiClayException::class.java) {
            client.restCreateMonitor(
                "apiclay_rt",
                MonitorCreateRequest(
                    name = "M",
                    target = MonitorTarget("shop", "items", "GET"),
                    schedule = MonitorSchedule(intervalSeconds = 600),
                    webhook = MonitorWebhook("https://hooks.example.com/m", "secret123456")
                )
            )
        }
        assertEquals("PLAN_LIMIT", mon403.code)
        assertEquals(403, mon403.status)

        val mcp403 = assertThrows(ApiClayException::class.java) {
            client.searchApis("apiclay_rt", query = "test")
        }
        assertEquals("FORBIDDEN_WAF", mcp403.code)
        assertEquals(403, mcp403.status)

        // Export 202 + Retry-After parsed into descriptor and JSON body
        val expRes = client.restExportWebset("apiclay_rt", "ws202", "csv")
        assertEquals(202, expRes.status)
        val expDesc = client.parseWebsetExportDescriptor(expRes)
        assertEquals("preparing", expDesc.status)
        assertEquals(6, expDesc.retryAfter)

        // Resume forwards optional max_cost_credits
        client.restResumeWebset("apiclay_rt", "ws202", maxCostCredits = 4.25)
        val resumeJson = JsonParser.parseString(seen.last().body!!).asJsonObject
        assertEquals(4.25, resumeJson.get("max_cost_credits").asDouble)

        // Async run poll, cancel, and approve endpoints
        client.getAsyncRun("apiclay_rt", "run_7")
        client.cancelAsyncRun("apiclay_rt", "run_7")
        client.approveAsyncRun("apiclay_rt", "run_7", """{"inputs":{"confirm":true}}""")
        val asyncCalls = seen.takeLast(3).map { "${it.method} ${java.net.URI(it.url).path}" }
        assertEquals(
            listOf(
                "GET /v1/api/apiclay/runs/run_7",
                "DELETE /v1/api/apiclay/runs/run_7",
                "POST /v1/api/apiclay/runs/run_7/approve"
            ),
            asyncCalls
        )

        // Gateway control headers X-ApiClay-Browser, X-ApiClay-Eval, X-ApiClay-Intercept-Url, X-ApiClay-Extract
        client.extractUrl(
            ExtractUrlRequest(
                url = "https://example.com",
                proxyConfig = """{"apiclay":"residential","country":"US","cap_bytes":2000000}""",
                browserEngine = "auto",
                evalJs = "document.title",
                interceptUrl = "/api/v1",
                extractSpecJson = """{"root":"main","fields":{"title":"h1"}}"""
            ),
            "apiclay_rt"
        )
        val extHeaders = seen.last().headers
        assertEquals("auto", extHeaders["X-ApiClay-Browser"])
        assertEquals("document.title", extHeaders["X-ApiClay-Eval"])
        assertEquals("/api/v1", extHeaders["X-ApiClay-Intercept-Url"])
        assertEquals("""{"root":"main","fields":{"title":"h1"}}""", extHeaders["X-ApiClay-Extract"])

        // Binary size cap rejects oversized responses
        val hugeErr = assertThrows(ApiClayException::class.java) {
            client.callRoute(CallRouteRequest("huge", "file"), "apiclay_rt")
        }
        assertEquals("BINARY_TOO_LARGE", hugeErr.code)
    }

    @Test
    fun `round-2 hardening handles flat MCP isError, global pricing pools, header dedupe, x-proxy-config block, and only_approving`() {
        val seen = mutableListOf<HttpRequestSpec>()
        val client = ApiClayClient(
            transport = HttpTransport { req ->
                seen += req
                val uri = java.net.URI(req.url)
                when {
                    uri.path == "/v1/mcp" -> HttpResponseData(
                        200,
                        mapOf("Content-Type" to "application/json"),
                        """{"jsonrpc":"2.0","id":1,"result":{"isError":true,"structuredContent":{"error":"NOT_OWNER","code":"NOT_OWNER","message":"Monitor not found"}}}"""
                    )
                    uri.path == "/v1/pricing/catalog" -> HttpResponseData(
                        200,
                        mapOf("Content-Type" to "application/json"),
                        """{"options":[{"pool":"global-dc","country":""},{"pool":"us-res","country":"US"},{"pool":"de-res","country":"DE"}]}"""
                    )
                    uri.path.startsWith("/v1/api/apiclay/runs/") && req.method == "DELETE" -> HttpResponseData(
                        200,
                        mapOf("Content-Type" to "application/json"),
                        """{"run_id":"run_8","status":"cancelled","cancelled":true}"""
                    )
                    else -> HttpResponseData(200, mapOf("Content-Type" to "application/json"), """{"ok":true}""")
                }
            }
        )

        // Flat-string MCP isError payload must not throw ClassCastException
        val mcpErr = assertThrows(ApiClayException::class.java) {
            client.searchApis("apiclay_rt2", query = "demo")
        }
        assertEquals("NOT_OWNER", mcpErr.code)
        assertEquals("Monitor not found", mcpErr.message)

        // getPricingCatalog(country) keeps global ("country": "") pools alongside matching country
        val catalogRes = client.getPricingCatalog("apiclay_rt2", country = "US")
        val options = JsonParser.parseString(catalogRes.body).asJsonObject.getAsJsonArray("options")
        val pools = options.map { it.asJsonObject.get("pool").asString }
        assertEquals(listOf("global-dc", "us-res"), pools)

        // callRoute strips x-proxy-config from caller headers and deduplicates control headers case-insensitively
        client.callRoute(
            CallRouteRequest(
                vendor = "acme",
                path = "page",
                method = "GET",
                controls = ControlHeaderOptions(htmlFormat = "markdown"),
                headers = mapOf(
                    "x-apiclay-html" to "text",
                    "X-Proxy-Config" to """{"hostname":"evil.proxy:8080","password":"leak"}""",
                    "Proxy-Authorization" to "Basic leaked"
                )
            ),
            "apiclay_rt2"
        )
        val routeHeaders = seen.last().headers
        assertEquals(1, routeHeaders.keys.count { it.equals("X-ApiClay-Html", ignoreCase = true) })
        assertEquals("text", routeHeaders["x-apiclay-html"])
        assertEquals(null, routeHeaders.entries.firstOrNull { it.key.equals("X-Proxy-Config", ignoreCase = true) }?.value)
        assertEquals(null, routeHeaders.entries.firstOrNull { it.key.equals("Proxy-Authorization", ignoreCase = true) }?.value)

        // cancelAsyncRun supports optional only_approving=true query param
        client.cancelAsyncRun("apiclay_rt2", "run_8", onlyApproving = true)
        assertEquals("only_approving=true", java.net.URI(seen.last().url).query)
    }

    @Test
    fun `live gateway error contract treats extract SOURCE_UNAVAILABLE as upstream and gates POLICY_LIMIT_EXCEEDED rate limit on 429`() {
        var nextStatus = 200
        var nextBody = """{"ok":true}"""
        val client = ApiClayClient(
            transport = HttpTransport {
                HttpResponseData(nextStatus, mapOf("Content-Type" to "application/json"), nextBody)
            }
        )

        // Target webpage 401/402/403/429 SOURCE_UNAVAILABLE on single & batch /extract stay upstream errors
        for (status in listOf(401, 402, 403, 429)) {
            nextStatus = status
            nextBody = """{"error":"SOURCE_UNAVAILABLE","code":"SOURCE_UNAVAILABLE","message":"Upstream answered HTTP $status"}"""
            val singleErr = assertThrows(ApiClayException::class.java) {
                client.extractUrl(ExtractUrlRequest(url = "https://paywalled.example/page"), "apiclay_contract")
            }
            assertEquals("UPSTREAM_HTTP_$status", singleErr.code)
            assertEquals(status, singleErr.status)
            assertTrue(singleErr.isUpstreamError)

            val batchErr = assertThrows(ApiClayException::class.java) {
                client.extractBatch(BatchExtractRequest(urls = listOf("https://paywalled.example/page")), "apiclay_contract")
            }
            assertEquals("UPSTREAM_HTTP_$status", batchErr.code)
            assertEquals(status, batchErr.status)
            assertTrue(batchErr.isUpstreamError)
        }

        // Genuine ApiClay refusals on /extract stay ApiClay errors
        nextStatus = 403
        nextBody = """{"error":"AUTH_FAILED","code":"AUTH_FAILED","message":"Authentication failed"}"""
        val authErr = assertThrows(ApiClayException::class.java) {
            client.extractUrl(ExtractUrlRequest(url = "https://example.com"), "apiclay_contract")
        }
        assertEquals("AUTH_FAILED", authErr.code)
        assertFalse(authErr.isUpstreamError)

        nextStatus = 403
        nextBody = """{"error":"DOMAIN_NOT_ALLOWED","code":"DOMAIN_NOT_ALLOWED","message":"Domain blocked"}"""
        val domainErr = assertThrows(ApiClayException::class.java) {
            client.extractUrl(ExtractUrlRequest(url = "https://example.com"), "apiclay_contract")
        }
        assertEquals("DOMAIN_NOT_ALLOWED", domainErr.code)
        assertFalse(domainErr.isUpstreamError)

        nextStatus = 429
        nextBody = """{"error":"POLICY_LIMIT_EXCEEDED","code":"POLICY_LIMIT_EXCEEDED","message":"Too many extraction requests"}"""
        val rateErr = assertThrows(ApiClayException::class.java) {
            client.extractUrl(ExtractUrlRequest(url = "https://example.com"), "apiclay_contract")
        }
        assertEquals("POLICY_LIMIT_EXCEEDED", rateErr.code)
        assertEquals(429, rateErr.status)
        assertFalse(rateErr.isUpstreamError)

        // Non-429 POLICY_LIMIT_EXCEEDED (405 / 413) must NOT be classified as a 429 rate limit
        for ((status, msg) in listOf(
            405 to "Only GET is supported for this data source",
            413 to "Request payload exceeds 2 MB limit"
        )) {
            nextStatus = status
            nextBody = """{"error":"POLICY_LIMIT_EXCEEDED","code":"POLICY_LIMIT_EXCEEDED","message":"$msg"}"""
            val policyErr = assertThrows(ApiClayException::class.java) {
                client.callRoute(CallRouteRequest("acme", "items", method = "POST", bodyJson = """{"x":1}"""), "apiclay_contract")
            }
            assertEquals("POLICY_LIMIT_EXCEEDED", policyErr.code)
            assertEquals(status, policyErr.status)
            assertFalse(policyErr.isUpstreamError)
            assertEquals(msg, policyErr.message)
        }
    }

    @Test
    fun `route form sends only filled fields and accepts caller headers`() {
        val offered = listOf("q", "note")
        val partly = ApiClayClient.dropUnfilledFields(JsonParser.parseString("""{"q":"tea","note":"","extra":""}"""), offered)
        assertEquals("""{"q":"tea","extra":""}""", partly.toString())
        assertEquals(null, ApiClayClient.dropUnfilledFields(JsonParser.parseString("""{"q":"","note":""}"""), offered))
        assertEquals("{}", ApiClayClient.dropUnfilledFields(JsonParser.parseString("{}"), offered).toString())

        assertEquals(emptyMap<String, String>(), ApiClayClient.parseHeadersInput(" "))
        assertEquals(mapOf("X-Page" to "2"), ApiClayClient.parseHeadersInput("""{"X-Page":2}"""))
        assertThrows(ApiClayException::class.java) { ApiClayClient.parseHeadersInput("""{"Cookie":"a=1"}""") }
        assertThrows(ApiClayException::class.java) { ApiClayClient.parseHeadersInput("""{"X-List":[1]}""") }
        assertThrows(ApiClayException::class.java) { ApiClayClient.parseHeadersInput("[]") }
        assertEquals(120_000L, HttpRequestSpec("GET", "https://api.apiclay.com", emptyMap()).timeoutMs)
    }
}
