package com.apiclay.jetbrains

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser

object SnippetGenerator {
    private val APP_ID_REGEX = Regex("^app_[A-Za-z0-9_-]+$")
    private val prettyGson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    enum class McpExportTarget {
        JETBRAINS_AI,
        PROJECT_MCP_JSON,
        CURSOR
    }

    fun validateClientAppId(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.startsWith("apiclay_")) {
            throw ApiClayException(
                "SECRET_KEY_IN_CLIENT_APP",
                "Never use a secret apiclay_* API key in @apiclay/web Client App snippets. Create a public App ID (app_...) at https://apiclay.com/dashboard/client-apps."
            )
        }
        if (!APP_ID_REGEX.matches(trimmed)) {
            throw ApiClayException("INVALID_APP_ID", """Client App ID must start with "app_" (e.g. "app_YOUR_WEB_ID")""")
        }
        return trimmed
    }

    fun shellQuote(value: String): String = "'${value.replace("'", "'\\''")}'"

    private fun escapeKotlinString(value: String): String = buildString(value.length) {
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '$' -> append("\\\$")
                '\r' -> append("\\r")
                '\n' -> append("\\n")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
    }

    fun generateClientAppSnippet(
        appId: String,
        vendor: String,
        routePath: String,
        method: String = "GET",
        paramsJson: String = "{}",
        baseUrl: String = ApiClayConstants.DEFAULT_BASE_URL
    ): String {
        val safeAppId = validateClientAppId(appId)
        val safeVendor = ApiClayClient.validateVendor(vendor)
        val safePath = ApiClayClient.normalizeRoutePath(routePath)
        val safeMethod = ApiClayClient.validateMethod(method)
        val safeBase = ApiClayClient.validateBaseUrl(baseUrl)
        val route = "$safeVendor/$safePath"

        val startObj = JsonObject().apply {
            addProperty("appId", safeAppId)
            if (safeBase != ApiClayConstants.DEFAULT_BASE_URL) {
                addProperty("baseUrl", safeBase)
            }
        }

        val normalizedParamsJson = if (paramsJson.isBlank()) {
            "{}"
        } else {
            val parsed = try {
                JsonParser.parseString(paramsJson)
            } catch (ex: Exception) {
                throw ApiClayException("INVALID_JSON", "paramsJson must be a valid JSON object", cause = ex)
            }
            if (!parsed.isJsonObject) {
                throw ApiClayException("INVALID_JSON", "paramsJson must be a JSON object")
            }
            prettyGson.toJson(parsed.asJsonObject)
        }

        val callLine = if (safeMethod == "GET") {
            """  const data = await ApiClay.call("$route", $normalizedParamsJson);"""
        } else {
            """  const data = await ApiClay.call("$route", $normalizedParamsJson, { method: "$safeMethod" });"""
        }

        return listOf(
            "// Browser-only ApiClay Client App snippet (use 'use client' in Next.js).",
            "// Uses a public App ID (app_...) - never embed a secret apiclay_* API key in frontend code.",
            "// Install: npm install @apiclay/web",
            """import { ApiClay, ApiClayError } from "@apiclay/web";""",
            "",
            "ApiClay.start(${prettyGson.toJson(startObj)});",
            "",
            "try {",
            callLine,
            "  console.log(data);",
            "} catch (err) {",
            "  if (err instanceof ApiClayError) {",
            "    console.error(err.code, err.message, err.status, err.retryAfter);",
            "  } else {",
            "    throw err;",
            "  }",
            "}"
        ).joinToString("\n")
    }

    fun generateCurlSnippet(
        vendor: String,
        routePath: String,
        method: String = "GET",
        query: Map<String, String> = emptyMap(),
        controls: ControlHeaderOptions = ControlHeaderOptions(),
        bodyJson: String? = null,
        baseUrl: String = ApiClayConstants.DEFAULT_BASE_URL
    ): String {
        val client = ApiClayClient(baseUrl = baseUrl)
        val safeMethod = ApiClayClient.validateMethod(method)
        val fullUrl = client.buildGatewayUrl(vendor, routePath, query)
        val controlHeaders = ApiClayClient.buildControlHeaders(controls, extractOnly = false)

        val lines = mutableListOf(
            "curl -X $safeMethod ${shellQuote(fullUrl)} \\",
            "  -H \"Authorization: Bearer \${APICLAY_API_KEY}\""
        )

        for ((k, v) in controlHeaders) {
            lines[lines.lastIndex] = lines.last() + " \\"
            lines.add("  -H ${shellQuote("$k: $v")}")
        }

        if (safeMethod != "GET" && !bodyJson.isNullOrBlank()) {
            lines[lines.lastIndex] = lines.last() + " \\"
            lines.add("  -H 'Content-Type: application/json' \\")
            lines.add("  -d ${shellQuote(bodyJson)}")
        }

        return lines.joinToString("\n")
    }

    fun generateExtractCurlSnippet(
        targetUrl: String,
        htmlFormat: String = "markdown",
        renderMode: String = "auto",
        htmlSelector: String? = null,
        proxyConfig: String = ApiClayConstants.DEFAULT_PROXY_CONFIG,
        requestId: String? = null,
        baseUrl: String = ApiClayConstants.DEFAULT_BASE_URL
    ): String {
        val client = ApiClayClient(baseUrl = baseUrl)
        val extractUrl = client.buildExtractUrl(targetUrl)
        val controlHeaders = ApiClayClient.buildControlHeaders(
            ControlHeaderOptions(
                htmlFormat = htmlFormat,
                htmlSelector = htmlSelector,
                renderMode = renderMode,
                proxyConfig = proxyConfig,
                requestId = requestId
            )
        )

        val lines = mutableListOf(
            "curl -X GET ${shellQuote(extractUrl)} \\",
            "  -H \"Authorization: Bearer \${APICLAY_API_KEY}\""
        )
        for ((k, v) in controlHeaders) {
            lines[lines.lastIndex] = lines.last() + " \\"
            lines.add("  -H ${shellQuote("$k: $v")}")
        }
        return lines.joinToString("\n")
    }

    fun generateKotlinSnippet(
        vendor: String,
        routePath: String,
        method: String = "GET",
        query: Map<String, String> = emptyMap(),
        baseUrl: String = ApiClayConstants.DEFAULT_BASE_URL
    ): String {
        val client = ApiClayClient(baseUrl = baseUrl)
        val safeMethod = ApiClayClient.validateMethod(method)
        val fullUrl = client.buildGatewayUrl(vendor, routePath, query)
        val escapedUrl = escapeKotlinString(fullUrl)
        return """
            |import java.net.URI
            |import java.net.http.HttpClient
            |import java.net.http.HttpRequest
            |import java.net.http.HttpResponse
            |
            |val apiKey = System.getenv("APICLAY_API_KEY") ?: error("Set APICLAY_API_KEY in your environment")
            |val request = HttpRequest.newBuilder()
            |    .uri(URI.create("$escapedUrl"))
            |    .header("Authorization", "Bearer ${'$'}apiKey")
            |    .method("$safeMethod", HttpRequest.BodyPublishers.noBody())
            |    .build()
            |val response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString())
            |println(response.body())
        """.trimMargin()
    }

    /**
     * Generates a secret-free MCP Streamable HTTP configuration pointing at https://api.apiclay.com/v1/mcp.
     * Always references APICLAY_API_KEY via environment variable instead of embedding a secret key.
     */
    fun generateMcpConfigJson(
        target: McpExportTarget = McpExportTarget.PROJECT_MCP_JSON,
        baseUrl: String = ApiClayConstants.DEFAULT_BASE_URL
    ): String {
        val safeBase = ApiClayClient.validateBaseUrl(baseUrl)
        val mcpUrl = "$safeBase${ApiClayConstants.MCP_ENDPOINT_PATH}"

        val serverObj = JsonObject().apply {
            addProperty("url", mcpUrl)
            when (target) {
                McpExportTarget.PROJECT_MCP_JSON -> {
                    addProperty("type", "http")
                    addProperty("bearer_token_env_var", "APICLAY_API_KEY")
                    add("tools", JsonObject().apply {
                        add("apiclay_call_api", JsonObject().apply {
                            addProperty("approval_mode", "prompt")
                        })
                    })
                }
                McpExportTarget.JETBRAINS_AI, McpExportTarget.CURSOR -> {
                    addProperty("type", "http")
                    add("headers", JsonObject().apply {
                        addProperty("Authorization", "Bearer \${env:APICLAY_API_KEY}")
                    })
                }
            }
        }

        val root = JsonObject().apply {
            add("mcpServers", JsonObject().apply {
                add("apiclay", serverObj)
            })
        }
        return prettyGson.toJson(root)
    }
}
