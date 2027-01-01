package com.apiclay.jetbrains

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SnippetGeneratorTest {

    @Test
    fun `generates @apiclay_web Client App snippet and refuses secret apiclay_ keys`() {
        assertThrows(ApiClayException::class.java) {
            SnippetGenerator.validateClientAppId("apiclay_live_secret_99999")
        }
        assertThrows(ApiClayException::class.java) {
            SnippetGenerator.validateClientAppId("not_an_app_id")
        }
        assertEquals("app_" + "a".repeat(80), SnippetGenerator.validateClientAppId("app_" + "a".repeat(80)))
        assertEquals("app_a", SnippetGenerator.validateClientAppId("app_a"))

        val snippet = SnippetGenerator.generateClientAppSnippet(
            appId = "app_web1234",
            vendor = "recipes",
            routePath = "/search",
            method = "GET",
            paramsJson = """{"q": "paneer"}"""
        )

        assertTrue(snippet.contains("""import { ApiClay, ApiClayError } from "@apiclay/web";"""))
        assertTrue(snippet.contains("ApiClay.start("))
        assertTrue(snippet.contains("\"appId\": \"app_web1234\""))
        assertTrue(snippet.contains("ApiClay.call(\"recipes/search\""))
        assertTrue(snippet.contains("\"q\": \"paneer\""))
        assertFalse(snippet.contains("apiclay_live"))

        assertThrows(ApiClayException::class.java) {
            SnippetGenerator.generateClientAppSnippet(
                appId = "app_web1234",
                vendor = "recipes",
                routePath = "/search",
                paramsJson = "{not_valid_json}"
            )
        }
        assertThrows(ApiClayException::class.java) {
            SnippetGenerator.generateClientAppSnippet(
                appId = "app_web1234",
                vendor = "recipes",
                routePath = "/search",
                paramsJson = "[1, 2, 3]"
            )
        }
    }

    @Test
    fun `generates cURL, extract cURL, and Kotlin snippets using env var placeholder`() {
        val curl = SnippetGenerator.generateCurlSnippet(
            vendor = "finance",
            routePath = "/quotes",
            method = "POST",
            query = mapOf("market" to "US"),
            controls = ControlHeaderOptions(
                htmlFormat = "markdown",
                htmlSelector = "main",
                renderMode = "auto",
                requestId = "req-9"
            ),
            bodyJson = """{"symbol":"AAPL"}"""
        )
        assertTrue(curl.contains("https://api.apiclay.com/v1/api/finance/quotes?market=US"))
        assertTrue(curl.contains("Authorization: Bearer \${APICLAY_API_KEY}"))
        assertTrue(curl.contains("X-ApiClay-Html: markdown"))
        assertTrue(curl.contains("X-ApiClay-Html-Selector: main"))
        assertTrue(curl.contains("X-ApiClay-Render: auto"))
        assertTrue(curl.contains("X-Request-ID: req-9"))

        val extractCurl = SnippetGenerator.generateExtractCurlSnippet(
            targetUrl = "https://example.com/news",
            htmlFormat = "markdown",
            renderMode = "js"
        )
        assertTrue(extractCurl.contains("/v1/api/apiclay/extract?url=https%3A%2F%2Fexample.com%2Fnews"))
        assertTrue(extractCurl.contains("X-Proxy-Config:"))

        val kotlin = SnippetGenerator.generateKotlinSnippet(
            vendor = "finance",
            routePath = "/quotes",
            method = "GET"
        )
        assertTrue(kotlin.contains("""System.getenv("APICLAY_API_KEY")"""))
        assertTrue(kotlin.contains("https://api.apiclay.com/v1/api/finance/quotes"))

        val kotlinEscaped = SnippetGenerator.generateKotlinSnippet(
            vendor = "finance",
            routePath = "/quotes/\$price",
            method = "GET",
            query = mapOf("tag" to "a")
        )
        assertTrue(kotlinEscaped.contains("\\\$price"))
        assertFalse(kotlinEscaped.contains("URI.create(\"https://api.apiclay.com/v1/api/finance/quotes/\$price"))
    }

    @Test
    fun `exports MCP config targeting v1 mcp with zero hardcoded secrets`() {
        val projectCfg = JsonParser.parseString(
            SnippetGenerator.generateMcpConfigJson(SnippetGenerator.McpExportTarget.PROJECT_MCP_JSON)
        ).asJsonObject
        val server = projectCfg.getAsJsonObject("mcpServers").getAsJsonObject("apiclay")
        assertEquals("https://api.apiclay.com/v1/mcp", server.get("url").asString)
        assertEquals("APICLAY_API_KEY", server.get("bearer_token_env_var").asString)
        assertEquals("http", server.get("type").asString)

        val jbCfg = JsonParser.parseString(
            SnippetGenerator.generateMcpConfigJson(SnippetGenerator.McpExportTarget.JETBRAINS_AI)
        ).asJsonObject
        val jbServer = jbCfg.getAsJsonObject("mcpServers").getAsJsonObject("apiclay")
        assertEquals("https://api.apiclay.com/v1/mcp", jbServer.get("url").asString)
        assertEquals("Bearer \${env:APICLAY_API_KEY}", jbServer.getAsJsonObject("headers").get("Authorization").asString)
    }
}
