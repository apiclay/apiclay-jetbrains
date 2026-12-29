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
}
