package com.apiclay.jetbrains

import com.google.gson.annotations.SerializedName

object ApiClayConstants {
    const val DEFAULT_BASE_URL = "https://api.apiclay.com"
    const val GATEWAY_API_PREFIX = "/v1/api"
    const val EXTRACT_ROUTE_PATH = "/v1/api/apiclay/extract"
    const val MCP_ENDPOINT_PATH = "/v1/mcp"
    const val MCP_PROTOCOL_VERSION = "2025-06-18"
    const val DEFAULT_PROXY_CONFIG = """{"apiclay":"residential","country":"US","cap_bytes":2000000}"""
    const val MAX_EXTRACT_BATCH_URLS = 20
    const val MAX_HTML_SELECTOR_BYTES = 256
    const val MAX_HEADER_VALUE_BYTES = 8192
    const val MAX_INLINE_BINARY_BYTES = 10 * 1024 * 1024
    const val CLIENT_APP_MAX_LOCAL_CALLS_PER_HOUR = 10_000
    const val CLIENT_APP_MAX_ROUTES = 200
    const val CLIENT_APP_MAX_ORIGINS = 50

    val SUPPORTED_MCP_PROTOCOLS = setOf("2025-11-25", "2025-06-18", "2025-03-26")
    val HTML_OUTPUT_FORMATS = listOf("markdown", "json", "page_json", "semantic_tree", "text", "links", "xhr_json")
    val ROUTE_HTML_OUTPUT_FORMATS = listOf(
        "json", "raw", "markdown", "semantic_tree", "text", "links",
        "assets", "screenshot", "screenshot_full", "pdf", "xhr_json", "page_json"
    )
    val RENDER_MODES = listOf("auto", "static", "js")
    val WAIT_UNTIL_MODES = listOf("load", "domcontentloaded", "networkidle0", "networkidle2", "done")
    val HTTP_METHODS = listOf("GET", "POST", "PUT", "PATCH", "DELETE")
    val CLIENT_APP_PLATFORMS = listOf("web", "ios", "android")
    val IMPORT_KINDS = listOf("auto", "curl", "postman", "openapi", "har", "recorder")
    val WEBSET_KINDS = listOf("route", "extract")
    val WEBSET_EXPORT_FORMATS = listOf("jsonl", "csv")
    val API_LISTING_STATUSES = listOf("public", "private")

    val MCP_TOOL_NAMES = listOf(
        "apiclay_search_apis",
        "apiclay_describe_api",
        "apiclay_call_api",
        "apiclay_client_apps_list",
        "apiclay_client_app_create",
        "apiclay_client_app_add",
        "apiclay_client_app_update",
        "apiclay_client_app_call",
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
    )
}

class ApiClayException(
    val code: String,
    override val message: String,
    val status: Int = 0,
    cause: Throwable? = null,
    val isNotFound: Boolean = false,
    val isUpstreamError: Boolean = false
) : RuntimeException(message, cause)

data class OwnProxyCredentials(
    val hostname: String,
    val username: String? = null,
    val password: String? = null
)

data class McpPricing(
    @SerializedName("cost_per_request") val costPerRequest: Double = 0.0,
    @SerializedName("credits_per_call") val creditsPerCall: Double = 0.0,
    @SerializedName("trial_requests") val trialRequests: Int = 0
)

data class McpSearchItem(
    val vendor: String = "",
    val title: String = "",
    @SerializedName("short_description") val shortDescription: String? = null,
    val category: String? = null,
    val tags: List<String> = emptyList(),
    @SerializedName("datasource_type") val datasourceType: String = "",
    val visibility: String = "",
    val pricing: McpPricing = McpPricing(),
    @SerializedName("route_count") val routeCount: Int = 0
)

data class McpSearchOutput(
    val query: String? = null,
    val category: String? = null,
    @SerializedName("datasource_type") val datasourceType: String? = null,
    val count: Int = 0,
    val results: List<McpSearchItem> = emptyList(),
    @SerializedName("billing_note") val billingNote: String = ""
)

data class McpFieldOut(
    val name: String = "",
    val type: String = "string",
    val required: Boolean = false,
    val description: String? = null,
    val options: List<String>? = null,
    @SerializedName("max_picks") val maxPicks: Int? = null
)

data class McpBodyOut(
    val mode: String = "",
    val fields: List<McpFieldOut>? = null
)

data class McpDeliveryOut(
    @SerializedName("render_mode") val renderMode: String? = null,
    @SerializedName("wait_until") val waitUntil: String? = null,
    @SerializedName("output_mode") val outputMode: String? = null
)

data class McpCallExample(
    val vendor: String = "",
    val path: String = "",
    val method: String = "GET",
    val query: Map<String, String>? = null,
    val headers: Map<String, String>? = null
)

data class McpRouteOut(
    val kind: String = "",
    val id: String? = null,
    val name: String? = null,
    val method: String = "GET",
    val path: String = "",
    val headers: List<McpFieldOut>? = null,
    val query: List<McpFieldOut>? = null,
    @SerializedName("path_params") val pathParams: List<McpFieldOut>? = null,
    val body: McpBodyOut? = null,
    val proxy: String? = null,
    @SerializedName("proxy_note") val proxyNote: String? = null,
    @SerializedName("browser_note") val browserNote: String? = null,
    val delivery: McpDeliveryOut? = null,
    val example: McpCallExample = McpCallExample()
)

data class McpDescribeOutput(
    val vendor: String = "",
    val title: String = "",
    @SerializedName("short_description") val shortDescription: String? = null,
    val about: String? = null,
    val category: String? = null,
    val tags: List<String> = emptyList(),
    @SerializedName("datasource_type") val datasourceType: String = "",
    val visibility: String = "",
    val pricing: McpPricing = McpPricing(),
    @SerializedName("call_path_prefix") val callPathPrefix: String = "",
    val routes: List<McpRouteOut> = emptyList(),
    val truncated: Boolean = false,
    val notes: List<String> = emptyList()
)

data class ControlHeaderOptions(
    val htmlFormat: String? = null,
    val htmlSelector: String? = null,
    val renderMode: String? = null,
    val browserEngine: String? = null,
    val waitUntil: String? = null,
    val evalJs: String? = null,
    val interceptUrl: String? = null,
    val extractSpecJson: String? = null,
    val proxyConfig: String? = null,
    val requestId: String? = null,
    val asyncMode: Boolean = false
)

data class CallRouteRequest(
    val vendor: String,
    val path: String,
    val method: String = "GET",
    val query: Map<String, String> = emptyMap(),
    val headers: Map<String, String> = emptyMap(),
    val bodyJson: String? = null,
    val controls: ControlHeaderOptions = ControlHeaderOptions()
)

data class ExtractUrlRequest(
    val url: String,
    val proxyConfig: String,
    val htmlFormat: String? = "markdown",
    val htmlSelector: String? = null,
    val renderMode: String? = "auto",
    val browserEngine: String? = null,
    val waitUntil: String? = null,
    val evalJs: String? = null,
    val interceptUrl: String? = null,
    val extractSpecJson: String? = null,
    val requestId: String? = null
)

data class BatchExtractRequest(
    val urls: List<String>,
    val proxyConfigJson: String,
    val outputMode: String? = "markdown",
    val renderMode: String? = "auto",
    val browserEngine: String? = null,
    val waitUntil: String? = null,
    val htmlSelector: String? = null,
    val evalJs: String? = null,
    val interceptUrl: String? = null,
    val extractSpecJson: String? = null,
    val requestId: String? = null
)

data class BatchExtractLine(
    val index: Int = 0,
    val url: String = "",
    val status: Int = 0,
    @SerializedName("content_type") val contentType: String? = null,
    val result: Any? = null,
    val error: String? = null,
    val message: String? = null,
    val charged: Boolean = false,
    @SerializedName("browser_fee") val browserFee: Double? = null,
    @SerializedName("proxy_fee") val proxyFee: Double? = null,
    @SerializedName("data_bytes") val dataBytes: Long? = null
)

data class BillingMetadata(
    val extractCost: String? = null,
    val browserFee: String? = null,
    val proxyFee: String? = null,
    val dataBytes: String? = null
)

data class GatewayResponse(
    val status: Int,
    val contentType: String,
    val headers: Map<String, String>,
    val billing: BillingMetadata,
    val body: String,
    val isBinary: Boolean = false,
    val byteLength: Int = body.toByteArray(Charsets.UTF_8).size,
    val bodyBytes: ByteArray? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GatewayResponse) return false
        return status == other.status &&
            contentType == other.contentType &&
            headers == other.headers &&
            billing == other.billing &&
            body == other.body &&
            isBinary == other.isBinary &&
            byteLength == other.byteLength &&
            (bodyBytes?.contentEquals(other.bodyBytes) ?: (other.bodyBytes == null))
    }

    override fun hashCode(): Int {
        var result = status
        result = 31 * result + contentType.hashCode()
        result = 31 * result + headers.hashCode()
        result = 31 * result + billing.hashCode()
        result = 31 * result + body.hashCode()
        result = 31 * result + isBinary.hashCode()
        result = 31 * result + byteLength
        result = 31 * result + (bodyBytes?.contentHashCode() ?: 0)
        return result
    }
}

data class HttpRequestSpec(
    val method: String,
    val url: String,
    val headers: Map<String, String>,
    val body: String? = null,
    val timeoutMs: Long = 120_000L
)

data class HttpResponseData(
    val status: Int,
    val headers: Map<String, String>,
    val body: String,
    val bodyBytes: ByteArray? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HttpResponseData) return false
        return status == other.status &&
            headers == other.headers &&
            body == other.body &&
            (bodyBytes?.contentEquals(other.bodyBytes) ?: (other.bodyBytes == null))
    }

    override fun hashCode(): Int {
        var result = status
        result = 31 * result + headers.hashCode()
        result = 31 * result + body.hashCode()
        result = 31 * result + (bodyBytes?.contentHashCode() ?: 0)
        return result
    }
}

fun interface HttpTransport {
    fun send(request: HttpRequestSpec): HttpResponseData
}

data class ClientAppRouteSpec(
    val vendor: String = "",
    val method: String = "GET",
    val path: String = ""
)

data class ClientAppOut(
    @SerializedName("app_id") val appId: String = "",
    val name: String = "",
    val platform: String = "web",
    val paused: Boolean = false,
    val routes: List<ClientAppRouteSpec>? = null,
    @SerializedName("web_origins") val webOrigins: List<String>? = null,
    @SerializedName("local_calls_per_hour") val localCallsPerHour: Int? = null,
    @SerializedName("spend_alert_credits_per_day") val spendAlertCreditsPerDay: Double? = null
)

data class ClientAppSdkInfo(
    val sdk: String = "",
    val install: String = "",
    val setup: String? = null,
    @SerializedName("start_code") val startCode: String = "",
    @SerializedName("call_code") val callCode: String? = null
)

data class ClientAppCallRef(
    val call: String = "",
    val method: String = "GET"
)

data class ClientAppTodayStats(
    val calls: Long = 0L,
    val errors: Long = 0L,
    @SerializedName("errors_by_reason") val errorsByReason: Map<String, Long>? = null,
    @SerializedName("credits_spent") val creditsSpent: Double = 0.0
)

data class ClientAppsListOutput(
    val apps: List<ClientAppOut>? = null,
    @SerializedName("next_cursor") val nextCursor: String? = null,
    val app: ClientAppOut? = null,
    val sdks: List<ClientAppSdkInfo>? = null,
    val calls: List<ClientAppCallRef>? = null,
    val today: ClientAppTodayStats? = null,
    @SerializedName("credits_left") val creditsLeft: Double? = null,
    @SerializedName("add_credits_url") val addCreditsUrl: String? = null,
    @SerializedName("guide_url") val guideUrl: String? = null,
    @SerializedName("dashboard_url") val dashboardUrl: String? = null
)

data class ClientAppCreateRequest(
    val name: String,
    val routes: List<ClientAppRouteSpec>,
    val platform: String = "web",
    val webOrigins: List<String> = emptyList(),
    val requestId: String? = null
)

data class ClientAppCreateOutput(
    @SerializedName("app_id") val appId: String = "",
    val sdks: List<ClientAppSdkInfo>? = null,
    val calls: List<ClientAppCallRef>? = null,
    @SerializedName("credits_left") val creditsLeft: Double? = null,
    @SerializedName("add_credits_url") val addCreditsUrl: String? = null,
    @SerializedName("guide_url") val guideUrl: String? = null,
    @SerializedName("dashboard_url") val dashboardUrl: String? = null
)

data class ClientAppAddRequest(
    val appId: String,
    val routes: List<ClientAppRouteSpec> = emptyList(),
    val webOrigins: List<String> = emptyList()
)

data class ClientAppUpdateRequest(
    val appId: String,
    val removeWebOrigins: List<String> = emptyList(),
    val removeRoutes: List<ClientAppRouteSpec> = emptyList(),
    val paused: Boolean? = null,
    val localCallsPerHour: Int? = null,
    val spendAlertCreditsPerDay: Double? = null
)

data class ClientAppMutationOutput(
    val app: ClientAppOut = ClientAppOut()
)

data class ClientAppCallRequest(
    val appId: String,
    val vendor: String,
    val path: String,
    val method: String = "GET",
    val query: Map<String, String> = emptyMap(),
    val bodyJson: String? = null
)

data class MonitorTarget(
    val vendor: String,
    val path: String,
    val method: String = "GET",
    val query: Map<String, Any>? = null,
    val body: Map<String, Any>? = null,
    val headers: Map<String, String>? = null
)

data class MonitorSchedule(
    @SerializedName("interval_seconds") val intervalSeconds: Int? = null,
    val kind: String? = null,
    @SerializedName("run_at") val runAt: Long? = null
)

data class MonitorDiff(
    val mode: String = "sha256",
    val paths: List<String>? = null
)

data class MonitorWebhook(
    val url: String,
    val secret: String? = null
)

data class MonitorCreateRequest(
    val name: String,
    val target: MonitorTarget,
    val schedule: MonitorSchedule,
    val diff: MonitorDiff? = null,
    val webhook: MonitorWebhook,
    val active: Boolean? = null
)

data class MonitorUpdateRequest(
    val monitorId: String,
    val name: String,
    val target: MonitorTarget,
    val schedule: MonitorSchedule,
    val diff: MonitorDiff? = null,
    val webhook: MonitorWebhook? = null,
    val active: Boolean? = null,
    val triggerRouteJson: String? = null,
    val alertOnFailure: Boolean? = null,
    val saveRunHistory: Boolean? = null
)

data class WebsetCreateRequest(
    val name: String,
    val kind: String = "route",
    val rows: List<Map<String, Any?>>,
    val targetJson: String? = null,
    val mappingJson: String? = null,
    val extractJson: String? = null,
    val concurrency: Int? = null,
    val maxCostCredits: Double? = null
)

data class WebsetResultsRequest(
    val websetId: String,
    val offset: Int? = null,
    val limit: Int? = null,
    val exportFormat: String? = null
)

data class McpExtractUrlRequest(
    val url: String? = null,
    val urls: List<String>? = null,
    val format: String? = null,
    val render: String? = null,
    val selector: String? = null,
    val proxyType: String? = null,
    val country: String? = null,
    val capBytes: Long? = null,
    val hostname: String? = null,
    val username: String? = null,
    val password: String? = null
)

data class ImportSpecRequest(
    val content: String,
    val kind: String? = null
)

data class ApiListingCreateRequest(
    val name: String,
    val shortTitle: String,
    val version: String,
    val about: String,
    val category: String,
    val tags: List<String>,
    val payAsYouGoPrice: Double,
    val status: String,
    val isActive: Boolean,
    val datasourceType: String? = null,
    val datasourceValue: String? = null,
    val customHttpRoutesJson: String? = null,
    val datasourceTablesJson: String? = null,
    val datasourceAirtableToken: String? = null,
    val trialEnabled: Boolean? = null,
    val trialRequests: Int? = null,
    val rateLimitsJson: String? = null,
    val plansJson: String? = null,
    val activePlanIndex: Int? = null
)

data class AccountStatusRequest(
    val tz: String? = null,
    val includeAnalytics: Boolean? = null,
    val days: Int? = null,
    val startDate: String? = null
)

data class CatalogRestSearchRequest(
    val query: String? = null,
    val category: String? = null,
    val datasourceType: String? = null,
    val limit: Int? = null
)

data class WebsetRowsRequest(
    val offset: Int? = null,
    val limit: Int? = null
)

data class WebsetExportDescriptor(
    val url: String? = null,
    val status: String? = null,
    val format: String? = null,
    @SerializedName("webset_id") val websetId: String? = null,
    @SerializedName("retry_after") val retryAfter: Int? = null
)

data class AutomationRunsRequest(
    val automationId: String? = null,
    val limit: Int? = null
)
