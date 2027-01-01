package com.apiclay.jetbrains

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

class JavaHttpTransport(
    private val maxResponseBytes: Int = ApiClayConstants.MAX_INLINE_BINARY_BYTES
) : HttpTransport {
    private val httpClient: HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(Duration.ofSeconds(15))
        .build()

    override fun send(request: HttpRequestSpec): HttpResponseData {
        val builder = HttpRequest.newBuilder()
            .uri(URI.create(request.url))
            .timeout(Duration.ofMillis(request.timeoutMs))

        for ((name, value) in request.headers) {
            builder.header(name, value)
        }

        val publisher = if (request.body != null && request.method != "GET" && request.method != "HEAD") {
            HttpRequest.BodyPublishers.ofString(request.body, StandardCharsets.UTF_8)
        } else {
            HttpRequest.BodyPublishers.noBody()
        }
        builder.method(request.method, publisher)

        val response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream())
        val flatHeaders = linkedMapOf<String, String>()
        response.headers().map().forEach { (k, values) ->
            if (values.isNotEmpty()) {
                flatHeaders[k] = values.joinToString(", ")
            }
        }
        val contentType = flatHeaders.entries.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }?.value ?: ""
        val declaredLen = flatHeaders.entries
            .firstOrNull { it.key.equals("Content-Length", ignoreCase = true) }
            ?.value?.trim()?.toLongOrNull()
        val rawBytes = response.body().use { stream ->
            if (declaredLen != null && declaredLen > maxResponseBytes) {
                throw ApiClayException(
                    "BINARY_TOO_LARGE",
                    "Response ($declaredLen bytes) exceeds the $maxResponseBytes-byte inline limit.",
                    response.statusCode()
                )
            }
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val read = stream.read(buf)
                if (read <= 0) break
                total += read
                if (total > maxResponseBytes) {
                    throw ApiClayException(
                        "BINARY_TOO_LARGE",
                        "Response exceeds the $maxResponseBytes-byte inline limit.",
                        response.statusCode()
                    )
                }
                out.write(buf, 0, read)
            }
            out.toByteArray()
        }
        val isText = ApiClayClient.isTextContentType(contentType) || response.statusCode() !in 200..299
        return HttpResponseData(
            status = response.statusCode(),
            headers = flatHeaders,
            body = if (isText) String(rawBytes, StandardCharsets.UTF_8) else "",
            bodyBytes = rawBytes
        )
    }
}

class ApiClayClient(
    baseUrl: String = ApiClayConstants.DEFAULT_BASE_URL,
    private val timeoutMs: Long = 120_000L,
    private val allowInsecureLocalhost: Boolean = false,
    private val transport: HttpTransport = JavaHttpTransport()
) {
    val normalizedBaseUrl: String = validateBaseUrl(baseUrl, allowInsecureLocalhost)
    private val gson = Gson()
    private val rpcIdCounter = AtomicLong(1L)

    companion object {
        private val HEADER_NAME_REGEX = Regex("^[A-Za-z0-9!#$%&'*+.^_`|~-]{1,128}$")
        private val HTTP_METHOD_TOKEN_REGEX = Regex("^[A-Za-z][A-Za-z-]*$")
        private val SCHEME_PREFIX_REGEX = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
        private val CONTROL_CHAR_REGEX = Regex("[\\u0000-\\u001F\\u007F]")
        private val CLIENT_APP_ID_REGEX = Regex("^app_[A-Za-z0-9_-]+$")
        private val FORBIDDEN_CALLER_HEADERS = setOf(
            "authorization",
            "token",
            "host",
            "cookie",
            "x-proxy-config",
            "proxy-authorization"
        )
        private val TEXT_CONTENT_TYPE_REGEX = Regex(
            "^(text/.*|application/(.*\\+)?(json|xml|jsonl|ndjson|x-ndjson|yaml|x-yaml|javascript|x-www-form-urlencoded)|image/svg\\+xml)$",
            RegexOption.IGNORE_CASE
        )
        private val OWN_PROXY_SCHEME_REGEX = Regex("^[A-Za-z][A-Za-z0-9+.-]*://")
        private val NOT_FOUND_MCP_REGEX = Regex("^(NOT_OWNER:|SOURCE_UNAVAILABLE:\\s*API not found)", RegexOption.IGNORE_CASE)
        private val USER_DATA_TIMESTAMP_SKIP_KEYS = setOf(
            "target",
            "trigger_route",
            "input",
            "inputs",
            "result",
            "output_json",
            "last_sample",
            "extract",
            "browser_actions",
            "variable_defaults"
        )
        private val MONITOR_READ_ONLY_KEYS = setOf(
            "monitor_id",
            "id",
            "_id",
            "state",
            "created_at",
            "updated_at",
            "webhook_secret"
        )
        private val secureRandom = SecureRandom()

        fun isTextContentType(contentType: String?): Boolean {
            val clean = contentType?.substringBefore(';')?.trim().orEmpty()
            if (clean.isEmpty()) return true
            return TEXT_CONTENT_TYPE_REGEX.matches(clean)
        }

        fun isNotFoundError(err: Throwable?): Boolean {
            if (err is ApiClayException) {
                if (err.isNotFound) return true
                if (NOT_FOUND_MCP_REGEX.containsMatchIn(err.message)) return true
            }
            return false
        }

        fun generateWebhookSecret(): String {
            val bytes = ByteArray(32)
            secureRandom.nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }

        fun inferBinaryExtension(contentType: String?): String {
            return when (contentType?.substringBefore(';')?.trim()?.lowercase()) {
                "image/png" -> "png"
                "image/jpeg" -> "jpg"
                "image/gif" -> "gif"
                "image/webp" -> "webp"
                "application/pdf" -> "pdf"
                else -> "bin"
            }
        }

        fun normalizeStartDate(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            val match = Regex("^(\\d{4}-\\d{2}-\\d{2})(?:$|[T ])").find(trimmed)
            return match?.groupValues?.get(1) ?: trimmed
        }

        fun formatUnixTimestampsDeep(element: JsonElement): JsonElement {
            return when {
                element.isJsonArray -> JsonArray().apply {
                    element.asJsonArray.forEach { add(formatUnixTimestampsDeep(it)) }
                }
                element.isJsonObject -> JsonObject().apply {
                    for ((key, value) in element.asJsonObject.entrySet()) {
                        if (key in USER_DATA_TIMESTAMP_SKIP_KEYS) {
                            add(key, value.deepCopy())
                        } else if (
                            key.endsWith("_at") &&
                            value.isJsonPrimitive &&
                            value.asJsonPrimitive.isNumber
                        ) {
                            val num = value.asJsonPrimitive.asDouble
                            if (num.isFinite() && num >= 1_000_000_000.0 && num <= 9_999_999_999.0) {
                                addProperty(key, Instant.ofEpochSecond(num.toLong()).toString())
                            } else {
                                add(key, value.deepCopy())
                            }
                        } else {
                            add(key, formatUnixTimestampsDeep(value))
                        }
                    }
                }
                else -> element.deepCopy()
            }
        }

        fun parseStringListInput(raw: String): List<String> {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return emptyList()
            if (trimmed.startsWith("[")) {
                try {
                    val parsed = JsonParser.parseString(trimmed)
                    if (parsed.isJsonArray) {
                        return parsed.asJsonArray
                            .mapNotNull { el -> if (el.isJsonPrimitive) el.asString.trim() else null }
                            .filter { it.isNotEmpty() }
                    }
                } catch (_: Exception) {
                    // Fall through to delimiter split
                }
            }
            return trimmed.split(Regex("[\\r\\n,]+")).map { it.trim() }.filter { it.isNotEmpty() }
        }

        fun validateOwnProxyHostname(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) {
                throw ApiClayException("INVALID_PROXY_CONFIG", "Proxy hostname is required (expected host:port, without http://).")
            }
            if (CONTROL_CHAR_REGEX.containsMatchIn(trimmed) || trimmed.any { it.isWhitespace() }) {
                throw ApiClayException("INVALID_PROXY_CONFIG", "Proxy hostname must not contain spaces or control characters.")
            }
            if (OWN_PROXY_SCHEME_REGEX.containsMatchIn(trimmed)) {
                throw ApiClayException("INVALID_PROXY_CONFIG", "Proxy hostname must be host:port without http:// or https://.")
            }
            if (trimmed.contains('@') || trimmed.contains('/') || trimmed.contains('?') || trimmed.contains('#')) {
                throw ApiClayException(
                    "INVALID_PROXY_CONFIG",
                    "Proxy hostname must be host:port only. Put username and password in their dedicated fields."
                )
            }
            val lastColon = trimmed.lastIndexOf(':')
            if (lastColon <= 0 || lastColon == trimmed.lastIndex) {
                throw ApiClayException("INVALID_PROXY_CONFIG", "Proxy hostname must include a port (for example proxy.example.com:8080).")
            }
            val host = trimmed.substring(0, lastColon)
            val portStr = trimmed.substring(lastColon + 1)
            val port = portStr.toIntOrNull()
                ?: throw ApiClayException("INVALID_PROXY_CONFIG", "Proxy port must be a number between 1 and 65535.")
            if (port !in 1..65535 || host.isEmpty()) {
                throw ApiClayException("INVALID_PROXY_CONFIG", "Proxy port must be between 1 and 65535.")
            }
            return "${host.lowercase()}:$port"
        }

        fun buildOwnProxyConfig(creds: OwnProxyCredentials): JsonObject {
            val hostname = validateOwnProxyHostname(creds.hostname)
            return JsonObject().apply {
                addProperty("hostname", hostname)
                creds.username?.trim()?.takeIf { it.isNotEmpty() }?.let {
                    addProperty("username", validateHeaderValue("X-Proxy-Config", it))
                }
                creds.password?.takeIf { it.isNotEmpty() }?.let {
                    addProperty("password", validateHeaderValue("X-Proxy-Config", it))
                }
            }
        }

        fun attachOwnProxyIfHostMatches(
            rawProxy: String?,
            savedOwnProxy: OwnProxyCredentials?,
            useOwnProxy: Boolean
        ): String? {
            if (!useOwnProxy) return rawProxy
            if (savedOwnProxy == null || savedOwnProxy.hostname.isBlank()) {
                throw ApiClayException(
                    "MISSING_OWN_PROXY",
                    "No own proxy credentials saved. Configure them under Settings -> Tools -> ApiClay first."
                )
            }
            if (rawProxy.isNullOrBlank()) {
                return buildOwnProxyConfig(savedOwnProxy).toString()
            }
            val obj = normalizeProxyConfig(rawProxy)
            if (obj.has("apiclay")) {
                throw ApiClayException(
                    "INVALID_PROXY_CONFIG",
                    "Cannot combine an ApiClay managed proxy pool with own-proxy credentials."
                )
            }
            val savedHost = validateOwnProxyHostname(savedOwnProxy.hostname)
            val targetHost = obj.get("hostname")?.takeIf { it.isJsonPrimitive }?.asString
                ?.let { validateOwnProxyHostname(it) } ?: ""
            if (targetHost != savedHost) {
                throw ApiClayException(
                    "PROXY_HOST_MISMATCH",
                    "Saved own-proxy credentials only apply to $savedHost and will not be sent to a different host."
                )
            }
            val merged = obj.deepCopy()
            merged.addProperty("hostname", savedHost)
            if (!merged.has("username") && !savedOwnProxy.username.isNullOrBlank()) {
                merged.addProperty("username", savedOwnProxy.username.trim())
            }
            if (!merged.has("password") && !savedOwnProxy.password.isNullOrEmpty()) {
                merged.addProperty("password", savedOwnProxy.password)
            }
            return merged.toString()
        }

        internal fun assertNoBodyOnGetOrHead(method: String, body: String?) {
            if ((method == "GET" || method == "HEAD") && !body.isNullOrBlank()) {
                throw ApiClayException(
                    "BODY_NOT_ALLOWED_FOR_GET",
                    "Request body cannot be sent with $method. Choose another HTTP method, or clear the body."
                )
            }
        }

        fun validateBaseUrl(raw: String?, allowInsecureLocalhost: Boolean = false): String {
            val trimmed = (raw ?: ApiClayConstants.DEFAULT_BASE_URL).trim()
            if (trimmed.isEmpty()) return ApiClayConstants.DEFAULT_BASE_URL
            val uri = try {
                URI(trimmed)
            } catch (ex: Exception) {
                throw ApiClayException("INVALID_BASE_URL", "Invalid ApiClay base URL: $trimmed", cause = ex)
            }
            if (!uri.userInfo.isNullOrEmpty()) {
                throw ApiClayException("INVALID_BASE_URL", "Base URL must not embed credentials")
            }
            if (!uri.rawQuery.isNullOrEmpty() || !uri.rawFragment.isNullOrEmpty()) {
                throw ApiClayException("INVALID_BASE_URL", "Base URL must not include query or fragment")
            }
            val host = uri.host?.lowercase() ?: throw ApiClayException("INVALID_BASE_URL", "Base URL missing host")
            val scheme = uri.scheme?.lowercase()
            val isLocal = host == "localhost" || host == "127.0.0.1"
            if (scheme != "https" && !(allowInsecureLocalhost && scheme == "http" && isLocal)) {
                throw ApiClayException("INVALID_BASE_URL", "Base URL must use https://")
            }
            val portPart = if (uri.port > 0) ":${uri.port}" else ""
            val pathPart = (uri.rawPath ?: "").trimEnd('/')
            return "$scheme://$host$portPart$pathPart"
        }

        private fun validateSafeUrlSegment(raw: String, code: String, label: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) {
                throw ApiClayException(code, "$label is required")
            }
            if (
                CONTROL_CHAR_REGEX.containsMatchIn(trimmed) ||
                trimmed.any { it.isWhitespace() } ||
                trimmed.contains('/') ||
                trimmed.contains('\\') ||
                trimmed.contains('?') ||
                trimmed.contains('#')
            ) {
                throw ApiClayException(code, "$label contains unsafe URL characters")
            }
            val decoded = try {
                URLDecoder.decode(trimmed.replace("+", "%2B"), StandardCharsets.UTF_8)
            } catch (ex: Exception) {
                throw ApiClayException(code, "$label contains malformed percent-encoding", cause = ex)
            }
            if (
                decoded == "." ||
                decoded == ".." ||
                decoded.contains('/') ||
                decoded.contains('\\') ||
                CONTROL_CHAR_REGEX.containsMatchIn(decoded)
            ) {
                throw ApiClayException(code, "$label contains unsafe path traversal characters")
            }
            return trimmed
        }

        fun validateVendor(raw: String): String = validateSafeUrlSegment(raw, "INVALID_VENDOR", "Vendor")

        fun validateClientAppVendor(raw: String): String =
            validateSafeUrlSegment(raw, "INVALID_VENDOR", "Client App vendor")

        fun validateBridgeId(raw: String, label: String = "ID"): String =
            validateSafeUrlSegment(raw, "INVALID_ID", label)

        fun validateRequestId(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) {
                throw ApiClayException("INVALID_REQUEST_ID", "X-Request-ID cannot be empty")
            }
            return validateHeaderValue("X-Request-ID", trimmed)
        }

        fun validateWaitUntil(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) {
                throw ApiClayException("INVALID_WAIT_UNTIL", "X-ApiClay-Wait-Until cannot be empty")
            }
            return validateHeaderValue("X-ApiClay-Wait-Until", trimmed)
        }

        fun validateImportKind(raw: String?): String? = raw?.trim()?.takeIf { it.isNotEmpty() }

        fun normalizeRoutePath(rawPath: String): String {
            val trimmed = rawPath.trim()
            if (trimmed.isEmpty()) {
                throw ApiClayException("INVALID_PATH", "Route path is required")
            }
            if (CONTROL_CHAR_REGEX.containsMatchIn(trimmed)) {
                throw ApiClayException("INVALID_PATH", "Route path must not contain control characters")
            }
            if (trimmed.contains("\\") || trimmed.contains("?") || trimmed.contains("#")) {
                throw ApiClayException("INVALID_PATH", "Route path must not contain backslashes, query strings, or fragments")
            }
            if (SCHEME_PREFIX_REGEX.containsMatchIn(trimmed)) {
                throw ApiClayException("INVALID_PATH", "Route path must be relative, not a full URL")
            }
            val stripped = trimmed.trim('/')
            if (stripped.isEmpty()) {
                throw ApiClayException("INVALID_PATH", "Route path is required")
            }
            val segments = stripped.split('/')
            val encoded = segments.map { segment ->
                if (segment.isEmpty()) {
                    throw ApiClayException("INVALID_PATH", "Route path must not contain empty segments")
                }
                val decoded = try {
                    URLDecoder.decode(segment.replace("+", "%2B"), StandardCharsets.UTF_8)
                } catch (ex: Exception) {
                    throw ApiClayException("INVALID_PATH", "Malformed percent-encoding in segment: $segment", cause = ex)
                }
                if (
                    decoded == "." ||
                    decoded == ".." ||
                    decoded.contains('/') ||
                    decoded.contains('\\') ||
                    CONTROL_CHAR_REGEX.containsMatchIn(decoded)
                ) {
                    throw ApiClayException("INVALID_PATH", "Unsafe path segment rejected: $segment")
                }
                encodePathSegment(decoded)
            }
            return encoded.joinToString("/")
        }

        fun validateMethod(raw: String?): String {
            val method = (raw ?: "GET").trim().uppercase()
            if (!HTTP_METHOD_TOKEN_REGEX.matches(method)) {
                throw ApiClayException("INVALID_METHOD", "Invalid HTTP method token: $method")
            }
            return method
        }

        fun validateHttpUrl(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) {
                throw ApiClayException("INVALID_URL", "Target URL is required")
            }
            val uri = try {
                URI(trimmed)
            } catch (ex: Exception) {
                throw ApiClayException("INVALID_URL", "Invalid URL: $trimmed", cause = ex)
            }
            val scheme = uri.scheme?.lowercase()
            if ((scheme != "http" && scheme != "https") || uri.host.isNullOrBlank()) {
                throw ApiClayException("INVALID_URL", "Target URL must use http:// or https://")
            }
            return uri.toASCIIString()
        }

        fun validateHeaderValue(name: String, value: String): String {
            if (!HEADER_NAME_REGEX.matches(name)) {
                throw ApiClayException("INVALID_HEADER", "Invalid header name: $name")
            }
            if (CONTROL_CHAR_REGEX.containsMatchIn(value)) {
                throw ApiClayException("INVALID_HEADER", "Header \"$name\" contains illegal control characters")
            }
            return value
        }

        fun parseHeadersInput(raw: String): Map<String, String> {
            if (raw.isBlank()) return emptyMap()
            val parsed = try {
                JsonParser.parseString(raw)
            } catch (ex: Exception) {
                throw ApiClayException("INVALID_JSON", "Headers must be valid JSON.", cause = ex)
            }
            if (!parsed.isJsonObject) {
                throw ApiClayException("INVALID_JSON", "Headers must be a JSON object (for example {\"Accept-Language\": \"en\"}).")
            }
            val headers = linkedMapOf<String, String>()
            for ((name, value) in parsed.asJsonObject.entrySet()) {
                if (name.lowercase() in FORBIDDEN_CALLER_HEADERS) {
                    throw ApiClayException("INVALID_HEADER", "Header \"$name\" cannot be set here.")
                }
                if (!value.isJsonPrimitive) {
                    throw ApiClayException("INVALID_HEADER", "Header \"$name\" must be text.")
                }
                headers[name] = validateHeaderValue(name, value.asString)
            }
            return headers
        }

        /** Drops the fields the form offered that are still empty; null when nothing is left to send. */
        fun dropUnfilledFields(body: JsonElement, offeredFields: Collection<String>): JsonElement? {
            if (!body.isJsonObject) return body
            val filled = body.asJsonObject.deepCopy()
            var dropped = false
            for (name in offeredFields) {
                val value = filled.get(name) ?: continue
                if (value.isJsonPrimitive && value.asJsonPrimitive.isString && value.asString.isEmpty()) {
                    filled.remove(name)
                    dropped = true
                }
            }
            return if (dropped && filled.size() == 0) null else filled
        }

        fun validateClientAppId(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.startsWith("apiclay_")) {
                throw ApiClayException(
                    "SECRET_KEY_IN_CLIENT_APP",
                    "Secret apiclay_* API keys cannot be used as a Client App ID; use a public app_... ID"
                )
            }
            if (!CLIENT_APP_ID_REGEX.matches(trimmed)) {
                throw ApiClayException("INVALID_APP_ID", "Client App ID must start with app_ and contain safe characters")
            }
            return trimmed
        }

        fun validateClientAppRequestId(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || CONTROL_CHAR_REGEX.containsMatchIn(trimmed)) {
                throw ApiClayException("INVALID_REQUEST_ID", "request_id must be a non-empty string without control characters")
            }
            return trimmed
        }

        fun generateClientAppRequestId(): String =
            "ca_" + UUID.randomUUID().toString().replace("-", "")

        fun validateWebOrigin(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty() || CONTROL_CHAR_REGEX.containsMatchIn(trimmed) || trimmed.any { it.isWhitespace() }) {
                throw ApiClayException(
                    "INVALID_WEB_ORIGIN",
                    "Web origin must be a non-empty origin without whitespace or control characters: $raw"
                )
            }
            return trimmed
        }

        fun normalizeClientAppRouteTemplatePath(rawPath: String): String {
            val trimmed = rawPath.trim()
            if (trimmed.isEmpty()) {
                throw ApiClayException("INVALID_PATH", "Client App route path is required")
            }
            if (CONTROL_CHAR_REGEX.containsMatchIn(trimmed) || trimmed.any { it.isWhitespace() } ||
                trimmed.contains('\\') || trimmed.contains('?') || trimmed.contains('#')
            ) {
                throw ApiClayException("INVALID_PATH", "Client App route path contains illegal characters")
            }
            if (SCHEME_PREFIX_REGEX.containsMatchIn(trimmed)) {
                throw ApiClayException("INVALID_PATH", "Client App route path must be relative, not a full URL")
            }
            val stripped = trimmed.trim('/')
            if (stripped.isEmpty()) {
                throw ApiClayException("INVALID_PATH", "Client App route path is required")
            }
            val segments = stripped.split('/')
            for (seg in segments) {
                if (seg.isEmpty() || seg == "." || seg == "..") {
                    throw ApiClayException("INVALID_PATH", "Unsafe Client App route segment rejected: $seg")
                }
                val decoded = try {
                    URLDecoder.decode(seg.replace("+", "%2B"), StandardCharsets.UTF_8)
                } catch (ex: Exception) {
                    throw ApiClayException("INVALID_PATH", "Malformed percent-encoding in segment: $seg", cause = ex)
                }
                if (decoded == "." || decoded == ".." || decoded.contains('/') || decoded.contains('\\') || CONTROL_CHAR_REGEX.containsMatchIn(decoded)) {
                    throw ApiClayException("INVALID_PATH", "Unsafe Client App route segment rejected: $seg")
                }
            }
            return "/" + segments.joinToString("/")
        }

        fun normalizeClientAppRoutes(routes: List<ClientAppRouteSpec>): List<ClientAppRouteSpec> {
            if (routes.isEmpty()) {
                throw ApiClayException("INVALID_ROUTES", "At least one route is required")
            }
            return routes.map { r ->
                val vendor = validateClientAppVendor(r.vendor)
                val method = validateMethod(r.method)
                val formattedPath = normalizeClientAppRouteTemplatePath(r.path)
                ClientAppRouteSpec(vendor = vendor, method = method, path = formattedPath)
            }
        }

        fun normalizeWebOrigins(origins: List<String>): List<String> =
            origins.map { it.trim() }.filter { it.isNotEmpty() }.map { validateWebOrigin(it) }

        fun normalizeProxyConfig(raw: String): JsonObject {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) {
                throw ApiClayException("INVALID_PROXY_CONFIG", "X-Proxy-Config is required for URL extraction")
            }
            val element = try {
                JsonParser.parseString(trimmed)
            } catch (ex: Exception) {
                throw ApiClayException("INVALID_PROXY_CONFIG", "X-Proxy-Config must be valid JSON", cause = ex)
            }
            if (!element.isJsonObject) {
                throw ApiClayException("INVALID_PROXY_CONFIG", "X-Proxy-Config must be a JSON object")
            }
            val obj = element.asJsonObject
            validateHeaderValue("X-Proxy-Config", obj.toString())
            return obj
        }

        fun buildControlHeaders(options: ControlHeaderOptions, extractOnly: Boolean = true): Map<String, String> {
            val headers = linkedMapOf<String, String>()
            options.htmlFormat?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                headers["X-ApiClay-Html"] = validateHeaderValue("X-ApiClay-Html", raw)
            }
            options.htmlSelector?.trim()?.takeIf { it.isNotEmpty() }?.let { selector ->
                headers["X-ApiClay-Html-Selector"] = validateHeaderValue("X-ApiClay-Html-Selector", selector)
            }
            options.renderMode?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                headers["X-ApiClay-Render"] = validateHeaderValue("X-ApiClay-Render", raw)
            }
            options.browserEngine?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                val engine = raw.lowercase()
                if (engine != "auto") {
                    throw ApiClayException("INVALID_BROWSER_ENGINE", "browserEngine must be \"auto\"")
                }
                headers["X-ApiClay-Browser"] = engine
            }
            options.waitUntil?.trim()?.takeIf { it.isNotEmpty() }?.let { waitUntil ->
                headers["X-ApiClay-Wait-Until"] = validateWaitUntil(waitUntil)
            }
            options.evalJs?.trim()?.takeIf { it.isNotEmpty() }?.let { evalJs ->
                headers["X-ApiClay-Eval"] = validateHeaderValue("X-ApiClay-Eval", evalJs)
            }
            options.interceptUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { interceptUrl ->
                headers["X-ApiClay-Intercept-Url"] = validateHeaderValue("X-ApiClay-Intercept-Url", interceptUrl)
            }
            options.extractSpecJson?.trim()?.takeIf { it.isNotEmpty() }?.let { specRaw ->
                val parsedSpec = try {
                    JsonParser.parseString(specRaw)
                } catch (ex: Exception) {
                    throw ApiClayException("INVALID_EXTRACT_SPEC", "X-ApiClay-Extract must be valid JSON", cause = ex)
                }
                if (!parsedSpec.isJsonObject) {
                    throw ApiClayException("INVALID_EXTRACT_SPEC", "X-ApiClay-Extract must be a JSON object")
                }
                headers["X-ApiClay-Extract"] = validateHeaderValue("X-ApiClay-Extract", parsedSpec.asJsonObject.toString())
            }
            options.proxyConfig?.trim()?.takeIf { it.isNotEmpty() }?.let { proxy ->
                headers["X-Proxy-Config"] = normalizeProxyConfig(proxy).toString()
            }
            options.requestId?.trim()?.takeIf { it.isNotEmpty() }?.let { requestId ->
                headers["X-Request-ID"] = validateRequestId(requestId)
            }
            if (options.asyncMode) {
                headers["X-ApiClay-Async"] = "true"
            }
            return headers
        }

        fun extractBillingMetadata(headers: Map<String, String>): BillingMetadata {
            val lower = headers.entries.associate { it.key.lowercase() to it.value }
            return BillingMetadata(
                extractCost = lower["x-apiclay-extract-cost"],
                browserFee = lower["x-apiclay-browser-fee"],
                proxyFee = lower["x-apiclay-proxy-fee"],
                dataBytes = lower["x-apiclay-data-bytes"]
            )
        }

        private fun encodePathSegment(segment: String): String =
            URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20")

        private fun encodeQueryParam(value: String): String =
            URLEncoder.encode(value, StandardCharsets.UTF_8)
    }

    fun buildGatewayUrl(vendor: String, routePath: String, query: Map<String, String> = emptyMap()): String {
        val safeVendor = validateVendor(vendor)
        val safePath = normalizeRoutePath(routePath)
        val base = "$normalizedBaseUrl${ApiClayConstants.GATEWAY_API_PREFIX}/${encodePathSegment(safeVendor)}/$safePath"
        if (query.isEmpty()) return base
        val qs = query.entries.joinToString("&") { (k, v) -> "${encodeQueryParam(k)}=${encodeQueryParam(v)}" }
        return "$base?$qs"
    }

    fun buildExtractUrl(targetUrl: String): String {
        val safeTarget = validateHttpUrl(targetUrl)
        return "$normalizedBaseUrl${ApiClayConstants.EXTRACT_ROUTE_PATH}?url=${encodeQueryParam(safeTarget)}"
    }

    fun buildMcpUrl(): String = "$normalizedBaseUrl${ApiClayConstants.MCP_ENDPOINT_PATH}"

    fun buildMcpRequestJson(method: String, params: JsonObject? = null, id: Long = rpcIdCounter.getAndIncrement()): String {
        val rpc = JsonObject().apply {
            addProperty("jsonrpc", "2.0")
            addProperty("id", id)
            addProperty("method", method)
            if (params != null) {
                add("params", params)
            }
        }
        return gson.toJson(rpc)
    }

    private fun requireApiKey(rawApiKey: String?): String {
        val key = rawApiKey?.trim().orEmpty()
        if (key.isEmpty()) {
            throw ApiClayException(
                "MISSING_API_KEY",
                "ApiClay API key is not configured. Open Settings -> Tools -> ApiClay and enter a key from https://apiclay.com/dashboard/keys."
            )
        }
        validateHeaderValue("Authorization", "Bearer $key")
        return key
    }

    private fun sendMcpRpc(apiKey: String?, method: String, params: JsonObject? = null, requestId: String? = null): JsonObject {
        val safeKey = requireApiKey(apiKey)
        val payload = buildMcpRequestJson(method, params)
        val headers = linkedMapOf(
            "Authorization" to "Bearer $safeKey",
            "Content-Type" to "application/json",
            "Accept" to "application/json",
            "MCP-Protocol-Version" to ApiClayConstants.MCP_PROTOCOL_VERSION
        )
        requestId?.trim()?.takeIf { it.isNotEmpty() }?.let {
            headers["X-Request-ID"] = validateRequestId(it)
        }

        val response = transport.send(
            HttpRequestSpec(
                method = "POST",
                url = buildMcpUrl(),
                headers = headers,
                body = payload,
                timeoutMs = timeoutMs
            )
        )

        val root = try {
            JsonParser.parseString(response.body).asJsonObject
        } catch (ex: Exception) {
            val isAuth = response.status == 401
            val code = if (isAuth) "AUTH_FAILED" else "MCP_HTTP_ERROR"
            val msg = if (isAuth) {
                "ApiClay rejected your API key (HTTP ${response.status}). Check your key in Settings -> Tools -> ApiClay."
            } else {
                response.body.ifBlank { "MCP request failed with HTTP ${response.status}" }
            }
            throw ApiClayException(code, msg, response.status, ex)
        }

        if (root.has("error") && root.get("error").isJsonObject) {
            val errObj = root.getAsJsonObject("error")
            val code = errObj.get("code")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt ?: -32603
            val msg = errObj.get("message")?.takeIf { it.isJsonPrimitive }?.asString ?: "MCP JSON-RPC error"
            throw ApiClayException("MCP_RPC_ERROR", msg, code)
        }

        if (response.status !in 200..299) {
            val rawError = root.get("error")?.takeIf { it.isJsonPrimitive }?.asString
            val rawCode = root.get("code")?.takeIf { it.isJsonPrimitive }?.asString
            val ownCode = if (rawCode != null && rawCode == rawError) rawCode else null
            val rawMsg = root.get("message")?.takeIf { it.isJsonPrimitive }?.asString
                ?: "MCP HTTP error ${response.status}"
            if (ownCode == "AUTH_FAILED" || response.status == 401) {
                throw ApiClayException(
                    "AUTH_FAILED",
                    "ApiClay rejected your API key (HTTP ${response.status}): $rawMsg",
                    response.status
                )
            }
            if (ownCode == "INSUFFICIENT_BALANCE" || response.status == 402) {
                throw ApiClayException(
                    "INSUFFICIENT_BALANCE",
                    "Your ApiClay account does not have enough credits (HTTP 402): $rawMsg",
                    response.status
                )
            }
            val code = ownCode ?: rawCode ?: rawError ?: "MCP_HTTP_ERROR"
            throw ApiClayException(code, rawMsg, response.status)
        }
        return root
    }

    private fun extractMcpToolPayload(rpcRoot: JsonObject): JsonElement {
        val result = rpcRoot.getAsJsonObject("result")
            ?: throw ApiClayException("MCP_INVALID_RESPONSE", "MCP response is missing a result object")

        var payload: JsonElement? = result.get("structuredContent")?.takeIf { !it.isJsonNull }
        if (payload == null && result.has("content") && result.get("content").isJsonArray) {
            for (el in result.getAsJsonArray("content")) {
                if (el.isJsonObject) {
                    val block = el.asJsonObject
                    val blockType = block.get("type")?.takeIf { it.isJsonPrimitive }?.asString
                    val textEl = block.get("text")?.takeIf { it.isJsonPrimitive }
                    if (blockType == "text" && textEl != null) {
                        val rawText = textEl.asString
                        payload = try {
                            JsonParser.parseString(rawText)
                        } catch (_: Exception) {
                            textEl
                        }
                        break
                    }
                }
            }
        }

        val isError = result.get("isError")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean ?: false
        if (isError) {
            val payloadObj = payload?.takeIf { it.isJsonObject }?.asJsonObject
            val errEl = payloadObj?.get("error")
            val errObj = errEl?.takeIf { it.isJsonObject }?.asJsonObject
            val errCode = errObj?.get("code")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
                ?: payloadObj?.get("code")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
                ?: errEl?.takeIf { it.isJsonPrimitive }?.asString?.trim()?.takeIf { it.isNotEmpty() && !it.any(Char::isWhitespace) }
                ?: "MCP_TOOL_ERROR"
            val errMsg = errObj?.get("message")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
                ?: payloadObj?.get("message")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
                ?: errEl?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
                ?: payload?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
                ?: payload?.toString()
                ?: "MCP tool call failed"
            throw ApiClayException(errCode, errMsg)
        }

        return payload ?: JsonObject()
    }

    fun initializeMcp(apiKey: String?, clientName: String = "apiclay-jetbrains", clientVersion: String = "1.2.0"): JsonObject {
        val params = JsonObject().apply {
            addProperty("protocolVersion", ApiClayConstants.MCP_PROTOCOL_VERSION)
            add("capabilities", JsonObject())
            add("clientInfo", JsonObject().apply {
                addProperty("name", clientName)
                addProperty("version", clientVersion)
            })
        }
        val root = sendMcpRpc(apiKey, "initialize", params)
        return root.getAsJsonObject("result") ?: JsonObject()
    }

    fun searchApis(
        apiKey: String?,
        query: String? = null,
        category: String? = null,
        datasourceType: String? = null,
        limit: Int? = 20
    ): McpSearchOutput {
        val args = JsonObject().apply {
            query?.trim()?.takeIf { it.isNotEmpty() }?.let { addProperty("query", it) }
            category?.trim()?.takeIf { it.isNotEmpty() }?.let { addProperty("category", it) }
            datasourceType?.trim()?.takeIf { it.isNotEmpty() }?.let { addProperty("datasource_type", it) }
            limit?.let { addProperty("limit", it) }
        }
        val params = JsonObject().apply {
            addProperty("name", "apiclay_search_apis")
            add("arguments", args)
        }
        val payload = extractMcpToolPayload(sendMcpRpc(apiKey, "tools/call", params))
        return gson.fromJson(payload, McpSearchOutput::class.java)
    }

    fun describeApi(apiKey: String?, vendor: String): McpDescribeOutput {
        val safeVendor = validateVendor(vendor)
        val params = JsonObject().apply {
            addProperty("name", "apiclay_describe_api")
            add("arguments", JsonObject().apply { addProperty("vendor", safeVendor) })
        }
        val payload = extractMcpToolPayload(sendMcpRpc(apiKey, "tools/call", params))
        return gson.fromJson(payload, McpDescribeOutput::class.java)
    }

    fun callApiViaMcp(
        apiKey: String?,
        vendor: String,
        routePath: String,
        method: String = "GET",
        query: Map<String, String> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
        bodyJson: String? = null,
        asyncMode: Boolean = false
    ): JsonElement {
        val safeVendor = validateVendor(vendor)
        val safePath = normalizeRoutePath(routePath)
        val safeMethod = validateMethod(method)
        val mergedHeaders = linkedMapOf<String, String>()
        for ((k, v) in headers) {
            if (k.lowercase() in FORBIDDEN_CALLER_HEADERS) continue
            mergedHeaders[k] = validateHeaderValue(k, v)
        }
        if (asyncMode) {
            mergedHeaders["X-ApiClay-Async"] = "true"
        }
        val args = JsonObject().apply {
            addProperty("vendor", safeVendor)
            addProperty("path", safePath)
            addProperty("method", safeMethod)
            if (query.isNotEmpty()) {
                add("query", gson.toJsonTree(query))
            }
            if (mergedHeaders.isNotEmpty()) {
                add("headers", gson.toJsonTree(mergedHeaders))
            }
            if (!bodyJson.isNullOrBlank()) {
                assertNoBodyOnGetOrHead(safeMethod, bodyJson)
                val parsedBody = try {
                    JsonParser.parseString(bodyJson)
                } catch (ex: Exception) {
                    throw ApiClayException(
                        "INVALID_BODY",
                        "Request body must be valid JSON. Check for unescaped quotes or line breaks inside string values.",
                        cause = ex
                    )
                }
                if (!parsedBody.isJsonObject) {
                    throw ApiClayException("INVALID_BODY", "Request body must be a JSON object.")
                }
                add("body", parsedBody.asJsonObject)
            }
        }
        val params = JsonObject().apply {
            addProperty("name", "apiclay_call_api")
            add("arguments", args)
        }
        return extractMcpToolPayload(sendMcpRpc(apiKey, "tools/call", params))
    }

    fun listClientApps(apiKey: String?, appId: String? = null, cursor: String? = null): ClientAppsListOutput {
        val args = JsonObject().apply {
            val cleanAppId = appId?.trim().orEmpty()
            val cleanCursor = cursor?.trim().orEmpty()
            if (cleanAppId.isNotEmpty()) {
                addProperty("app_id", validateClientAppId(cleanAppId))
            } else if (cleanCursor.isNotEmpty()) {
                addProperty("cursor", cleanCursor)
            }
        }
        val params = JsonObject().apply {
            addProperty("name", "apiclay_client_apps_list")
            add("arguments", args)
        }
        val payload = extractMcpToolPayload(sendMcpRpc(apiKey, "tools/call", params))
        return gson.fromJson(payload, ClientAppsListOutput::class.java)
    }

    fun listAllClientApps(apiKey: String?, maxPages: Int = 20): ClientAppsListOutput {
        val allApps = mutableListOf<ClientAppOut>()
        val seenCursors = mutableSetOf<String>()
        var cursor: String? = null
        var creditsLeft: Double? = null
        for (page in 0 until maxPages) {
            val res = listClientApps(apiKey, cursor = cursor)
            if (res.creditsLeft != null) creditsLeft = res.creditsLeft
            res.apps?.let { allApps.addAll(it) }
            val next = res.nextCursor?.trim().orEmpty()
            if (next.isEmpty() || next in seenCursors) break
            seenCursors.add(next)
            cursor = next
        }
        return ClientAppsListOutput(apps = allApps, creditsLeft = creditsLeft)
    }

    fun createClientApp(apiKey: String?, request: ClientAppCreateRequest): ClientAppCreateOutput {
        val name = request.name.trim()
        if (name.isEmpty()) {
            throw ApiClayException("INVALID_NAME", "Client App name is required")
        }
        val platform = request.platform.trim()
        if (platform.isEmpty()) {
            throw ApiClayException("INVALID_PLATFORM", "Client App platform is required")
        }
        val requestId = validateClientAppRequestId(request.requestId ?: generateClientAppRequestId())
        val routes = normalizeClientAppRoutes(request.routes)

        val args = JsonObject().apply {
            addProperty("request_id", requestId)
            addProperty("name", name)
            addProperty("platform", platform)
            add("routes", gson.toJsonTree(routes))
            val origins = normalizeWebOrigins(request.webOrigins)
            if (origins.isNotEmpty()) {
                add("web_origins", gson.toJsonTree(origins))
            }
        }
        val params = JsonObject().apply {
            addProperty("name", "apiclay_client_app_create")
            add("arguments", args)
        }
        val payload = extractMcpToolPayload(sendMcpRpc(apiKey, "tools/call", params))
        return gson.fromJson(payload, ClientAppCreateOutput::class.java)
    }

    fun addClientAppRoutes(apiKey: String?, request: ClientAppAddRequest): ClientAppMutationOutput {
        val safeAppId = validateClientAppId(request.appId)
        if (request.routes.isEmpty() && request.webOrigins.isEmpty()) {
            throw ApiClayException("INVALID_ARGUMENT", "Provide at least one route or web origin to add")
        }
        val args = JsonObject().apply {
            addProperty("app_id", safeAppId)
            if (request.routes.isNotEmpty()) {
                add("routes", gson.toJsonTree(normalizeClientAppRoutes(request.routes)))
            }
            if (request.webOrigins.isNotEmpty()) {
                add("web_origins", gson.toJsonTree(normalizeWebOrigins(request.webOrigins)))
            }
        }
        val params = JsonObject().apply {
            addProperty("name", "apiclay_client_app_add")
            add("arguments", args)
        }
        val payload = extractMcpToolPayload(sendMcpRpc(apiKey, "tools/call", params))
        return gson.fromJson(payload, ClientAppMutationOutput::class.java)
    }

    fun updateClientApp(apiKey: String?, request: ClientAppUpdateRequest): ClientAppMutationOutput {
        val safeAppId = validateClientAppId(request.appId)
        val args = JsonObject().apply {
            addProperty("app_id", safeAppId)
            if (request.removeWebOrigins.isNotEmpty()) {
                add("remove_web_origins", gson.toJsonTree(normalizeWebOrigins(request.removeWebOrigins)))
            }
            if (request.removeRoutes.isNotEmpty()) {
                add("remove_routes", gson.toJsonTree(normalizeClientAppRoutes(request.removeRoutes)))
            }
            request.paused?.let { addProperty("paused", it) }
            request.localCallsPerHour?.let { limit ->
                addProperty("local_calls_per_hour", limit)
            }
            request.spendAlertCreditsPerDay?.let { spend ->
                if (!spend.isFinite()) {
                    throw ApiClayException("INVALID_NUMBER", "spend_alert_credits_per_day must be a finite number")
                }
                addProperty("spend_alert_credits_per_day", spend)
            }
        }
        if (args.size() == 1) {
            throw ApiClayException("INVALID_ARGUMENT", "Provide at least one field to update on the Client App")
        }
        val params = JsonObject().apply {
            addProperty("name", "apiclay_client_app_update")
            add("arguments", args)
        }
        val payload = extractMcpToolPayload(sendMcpRpc(apiKey, "tools/call", params))
        return gson.fromJson(payload, ClientAppMutationOutput::class.java)
    }

    fun callAsClientApp(apiKey: String?, request: ClientAppCallRequest): JsonElement {
        val safeAppId = validateClientAppId(request.appId)
        val safeVendor = validateClientAppVendor(request.vendor)
        val safePath = normalizeRoutePath(request.path)
        val safeMethod = validateMethod(request.method)

        // Note: apiclay_client_app_call intentionally disallows custom headers.
        val args = JsonObject().apply {
            addProperty("app_id", safeAppId)
            addProperty("vendor", safeVendor)
            addProperty("path", safePath)
            addProperty("method", safeMethod)
            if (request.query.isNotEmpty()) {
                add("query", gson.toJsonTree(request.query))
            }
            if (!request.bodyJson.isNullOrBlank()) {
                assertNoBodyOnGetOrHead(safeMethod, request.bodyJson)
                val parsedBody = try {
                    JsonParser.parseString(request.bodyJson)
                } catch (ex: Exception) {
                    throw ApiClayException(
                        "INVALID_BODY",
                        "Request body must be valid JSON. Check for unescaped quotes or line breaks inside string values.",
                        cause = ex
                    )
                }
                if (!parsedBody.isJsonObject) {
                    throw ApiClayException("INVALID_BODY", "Request body must be a JSON object.")
                }
                add("body", parsedBody.asJsonObject)
            }
        }
        val params = JsonObject().apply {
            addProperty("name", "apiclay_client_app_call")
            add("arguments", args)
        }
        return extractMcpToolPayload(sendMcpRpc(apiKey, "tools/call", params))
    }

    private fun setHeaderCaseInsensitive(headers: MutableMap<String, String>, name: String, value: String) {
        val existingKey = headers.keys.firstOrNull { it.equals(name, ignoreCase = true) }
        if (existingKey != null && existingKey != name) {
            headers.remove(existingKey)
        }
        headers[name] = value
    }

    fun callRoute(request: CallRouteRequest, apiKey: String?): GatewayResponse {
        val safeKey = requireApiKey(apiKey)
        val safeMethod = validateMethod(request.method)
        assertNoBodyOnGetOrHead(safeMethod, request.bodyJson)
        val url = buildGatewayUrl(request.vendor, request.path, request.query)

        val headers = linkedMapOf<String, String>()
        headers["Authorization"] = "Bearer $safeKey"
        headers.putAll(buildControlHeaders(request.controls, extractOnly = false))
        for ((k, v) in request.headers) {
            if (k.lowercase() in FORBIDDEN_CALLER_HEADERS) continue
            setHeaderCaseInsensitive(headers, k, validateHeaderValue(k, v))
        }

        val body = if (safeMethod != "GET" && safeMethod != "HEAD" && !request.bodyJson.isNullOrBlank()) {
            if (headers.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
                headers["Content-Type"] = "application/json"
            }
            request.bodyJson
        } else {
            null
        }

        val res = transport.send(
            HttpRequestSpec(
                method = safeMethod,
                url = url,
                headers = headers,
                body = body,
                timeoutMs = timeoutMs
            )
        )
        return toGatewayResponse(res, URI(url).rawPath ?: "", safeMethod)
    }

    fun extractUrl(request: ExtractUrlRequest, apiKey: String?): GatewayResponse {
        val safeKey = requireApiKey(apiKey)
        val url = buildExtractUrl(request.url)
        val headers = linkedMapOf<String, String>()
        headers["Authorization"] = "Bearer $safeKey"
        headers.putAll(
            buildControlHeaders(
                ControlHeaderOptions(
                    htmlFormat = request.htmlFormat,
                    htmlSelector = request.htmlSelector,
                    renderMode = request.renderMode,
                    browserEngine = request.browserEngine,
                    waitUntil = request.waitUntil,
                    evalJs = request.evalJs,
                    interceptUrl = request.interceptUrl,
                    extractSpecJson = request.extractSpecJson,
                    proxyConfig = request.proxyConfig,
                    requestId = request.requestId
                )
            )
        )
        val res = transport.send(
            HttpRequestSpec(
                method = "GET",
                url = url,
                headers = headers,
                timeoutMs = timeoutMs
            )
        )
        return toGatewayResponse(res, ApiClayConstants.EXTRACT_ROUTE_PATH, "GET")
    }

    fun extractBatch(request: BatchExtractRequest, apiKey: String?): List<BatchExtractLine> {
        if (request.urls.isEmpty()) {
            throw ApiClayException("INVALID_URLS", "At least one URL is required for batch extraction")
        }
        val safeKey = requireApiKey(apiKey)
        val safeUrls = request.urls.map { validateHttpUrl(it) }
        val proxyObj = normalizeProxyConfig(request.proxyConfigJson)

        val payload = JsonObject().apply {
            add("urls", gson.toJsonTree(safeUrls))
            add("proxy", proxyObj)
            request.outputMode?.trim()?.takeIf { it.isNotEmpty() }?.let { addProperty("output_mode", it) }
            request.renderMode?.trim()?.takeIf { it.isNotEmpty() }?.let { addProperty("render_mode", it) }
            request.browserEngine?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                val engine = raw.lowercase()
                if (engine != "auto") {
                    throw ApiClayException("INVALID_BROWSER_ENGINE", "browserEngine must be \"auto\"")
                }
                addProperty("browser_engine", engine)
            }
            request.waitUntil?.trim()?.takeIf { it.isNotEmpty() }?.let { addProperty("wait_until", validateWaitUntil(it)) }
            request.htmlSelector?.trim()?.takeIf { it.isNotEmpty() }?.let { sel ->
                addProperty("html_selector", validateHeaderValue("X-ApiClay-Html-Selector", sel))
            }
            request.evalJs?.takeIf { it.isNotBlank() }?.let { addProperty("eval_js", it) }
            request.interceptUrl?.takeIf { it.isNotBlank() }?.let { addProperty("intercept_url", it) }
            request.extractSpecJson?.takeIf { it.isNotBlank() }?.let { add("extract", parseJsonObject(it, "extract")) }
        }

        val headers = linkedMapOf(
            "Authorization" to "Bearer $safeKey",
            "Content-Type" to "application/json"
        )
        request.requestId?.trim()?.takeIf { it.isNotEmpty() }?.let {
            headers["X-Request-ID"] = validateRequestId(it)
        }

        val res = transport.send(
            HttpRequestSpec(
                method = "POST",
                url = "$normalizedBaseUrl${ApiClayConstants.EXTRACT_ROUTE_PATH}",
                headers = headers,
                body = gson.toJson(payload),
                timeoutMs = timeoutMs
            )
        )

        if (res.status !in 200..299) {
            toGatewayResponse(res, ApiClayConstants.EXTRACT_ROUTE_PATH)
        }

        return res.body.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { line ->
                try {
                    gson.fromJson(line, BatchExtractLine::class.java)
                } catch (ex: Exception) {
                    throw ApiClayException("INVALID_NDJSON", "Failed to parse NDJSON line: ${line.take(120)}", cause = ex)
                }
            }
            .toList()
    }

    // -- Hosted MCP Tools (Monitors, Websets, Extract, Import, API Create) ----

    fun listMonitorsViaMcp(apiKey: String?, monitorId: String? = null): JsonElement {
        val args = JsonObject().apply {
            monitorId?.trim()?.takeIf { it.isNotEmpty() }?.let {
                addProperty("monitor_id", validateBridgeId(it, "monitor_id"))
            }
        }
        return callMcpToolRaw(apiKey, "apiclay_monitor_list", args)
    }

    fun createMonitorViaMcp(apiKey: String?, request: MonitorCreateRequest): JsonElement {
        val args = buildMonitorJson(
            name = request.name,
            target = request.target,
            schedule = request.schedule,
            diff = request.diff,
            webhook = request.webhook,
            active = request.active,
            requireWebhook = true
        )
        return callMcpToolRaw(apiKey, "apiclay_monitor_create", args)
    }

    fun updateMonitorViaMcp(apiKey: String?, request: MonitorUpdateRequest): JsonElement {
        val safeId = validateBridgeId(request.monitorId, "monitor_id")
        val args = buildMonitorJson(
            name = request.name,
            target = request.target,
            schedule = request.schedule,
            diff = request.diff,
            webhook = request.webhook,
            active = request.active,
            requireWebhook = false
        ).apply {
            addProperty("monitor_id", safeId)
            request.triggerRouteJson?.takeIf { it.isNotBlank() }?.let { add("trigger_route", parseJsonObject(it, "trigger_route")) }
            request.alertOnFailure?.let { addProperty("alert_on_failure", it) }
            request.saveRunHistory?.let { addProperty("save_run_history", it) }
        }
        return callMcpToolRaw(apiKey, "apiclay_monitor_update", args)
    }

    fun deleteMonitorViaMcp(apiKey: String?, monitorId: String): JsonElement {
        val safeId = validateBridgeId(monitorId, "monitor_id")
        val args = JsonObject().apply { addProperty("monitor_id", safeId) }
        return callMcpToolRaw(apiKey, "apiclay_monitor_delete", args)
    }

    fun createWebsetViaMcp(apiKey: String?, request: WebsetCreateRequest): JsonElement {
        val args = buildWebsetJson(request)
        return callMcpToolRaw(apiKey, "apiclay_webset_create", args)
    }

    fun getWebsetStatusViaMcp(apiKey: String?, websetId: String? = null): JsonElement {
        val args = JsonObject().apply {
            websetId?.trim()?.takeIf { it.isNotEmpty() }?.let {
                addProperty("webset_id", validateBridgeId(it, "webset_id"))
            }
        }
        return callMcpToolRaw(apiKey, "apiclay_webset_status", args)
    }

    fun getWebsetResultsViaMcp(apiKey: String?, request: WebsetResultsRequest): JsonElement {
        val safeId = validateBridgeId(request.websetId, "webset_id")
        val args = JsonObject().apply {
            addProperty("webset_id", safeId)
            val exp = request.exportFormat?.trim().orEmpty()
            if (exp.isNotEmpty()) {
                addProperty("export", exp)
            } else {
                request.offset?.let { addProperty("offset", it) }
                request.limit?.let { addProperty("limit", it) }
            }
        }
        return callMcpToolRaw(apiKey, "apiclay_webset_results", args)
    }

    fun extractUrlViaMcp(apiKey: String?, request: McpExtractUrlRequest): JsonElement {
        val hasUrl = !request.url.isNullOrBlank()
        val hasUrls = !request.urls.isNullOrEmpty()
        if (!hasUrl && !hasUrls) {
            throw ApiClayException("INVALID_URLS", "Provide url or urls for apiclay_extract_url")
        }
        val args = JsonObject()
        if (hasUrl) {
            args.addProperty("url", validateHttpUrl(request.url!!))
        }
        if (hasUrls) {
            args.add("urls", gson.toJsonTree(request.urls!!.map { validateHttpUrl(it) }))
        }
        request.format?.trim()?.takeIf { it.isNotEmpty() }?.let { args.addProperty("format", it) }
        request.render?.trim()?.takeIf { it.isNotEmpty() }?.let { args.addProperty("render", it) }
        request.selector?.trim()?.takeIf { it.isNotEmpty() }?.let { sel ->
            args.addProperty("selector", validateHeaderValue("X-ApiClay-Html-Selector", sel))
        }
        request.proxyType?.trim()?.takeIf { it.isNotEmpty() }?.let { args.addProperty("proxy_type", it) }
        request.country?.trim()?.takeIf { it.isNotEmpty() }?.let { args.addProperty("country", it) }
        request.capBytes?.let { args.addProperty("cap_bytes", it) }
        request.hostname?.trim()?.takeIf { it.isNotEmpty() }?.let { args.addProperty("hostname", it) }
        request.username?.trim()?.takeIf { it.isNotEmpty() }?.let { args.addProperty("username", it) }
        request.password?.takeIf { it.isNotEmpty() }?.let { args.addProperty("password", it) }
        return callMcpToolRaw(apiKey, "apiclay_extract_url", args)
    }

    fun importSpecViaMcp(apiKey: String?, request: ImportSpecRequest): JsonElement {
        if (request.content.isBlank()) {
            throw ApiClayException("INVALID_CONTENT", "Spec content is required")
        }
        val safeKind = validateImportKind(request.kind)
        val args = JsonObject().apply {
            addProperty("content", request.content)
            if (safeKind != null) addProperty("kind", safeKind)
        }
        return callMcpToolRaw(apiKey, "apiclay_import_spec", args)
    }

    fun createApiViaMcp(apiKey: String?, request: ApiListingCreateRequest): JsonElement {
        val args = buildApiCreateJson(request)
        return callMcpToolRaw(apiKey, "apiclay_api_create", args)
    }

    // -- ApiClay /v1/ REST API Endpoints (Bearer API Key) ---------------------

    private fun callMcpToolRaw(apiKey: String?, toolName: String, args: JsonObject): JsonElement {
        val params = JsonObject().apply {
            addProperty("name", toolName)
            add("arguments", args)
        }
        return extractMcpToolPayload(sendMcpRpc(apiKey, "tools/call", params))
    }

    private fun sendRestBridge(
        apiKey: String?,
        method: String,
        bridgePath: String,
        query: Map<String, String> = emptyMap(),
        body: String? = null,
        contentType: String = "application/json",
        requestId: String? = null
    ): GatewayResponse {
        val safeKey = requireApiKey(apiKey)
        val qs = if (query.isEmpty()) {
            ""
        } else {
            "?" + query.entries.joinToString("&") { (k, v) -> "${encodeQueryParam(k)}=${encodeQueryParam(v)}" }
        }
        val headers = linkedMapOf(
            "Authorization" to "Bearer $safeKey",
            "Accept" to "application/json"
        )
        requestId?.trim()?.takeIf { it.isNotEmpty() }?.let {
            headers["X-Request-ID"] = validateRequestId(it)
        }
        val sendBody = if (body != null && (method == "POST" || method == "PUT")) {
            headers["Content-Type"] = contentType
            body
        } else {
            null
        }
        val res = transport.send(
            HttpRequestSpec(
                method = method,
                url = "$normalizedBaseUrl$bridgePath$qs",
                headers = headers,
                body = sendBody,
                timeoutMs = timeoutMs
            )
        )
        return toGatewayResponse(res, bridgePath, method)
    }

    fun getAsyncRun(apiKey: String?, runId: String): GatewayResponse =
        sendRestBridge(apiKey, "GET", "/v1/api/apiclay/runs/${validateBridgeId(runId, "run_id")}")

    fun cancelAsyncRun(apiKey: String?, runId: String, onlyApproving: Boolean = false): GatewayResponse =
        sendRestBridge(
            apiKey,
            "DELETE",
            "/v1/api/apiclay/runs/${validateBridgeId(runId, "run_id")}",
            query = if (onlyApproving) mapOf("only_approving" to "true") else emptyMap()
        )

    fun approveAsyncRun(apiKey: String?, runId: String, bodyJson: String? = null): GatewayResponse {
        val safeRunId = validateBridgeId(runId, "run_id")
        val normalizedBody = bodyJson?.trim()?.takeIf { it.isNotEmpty() }?.let { gson.toJson(parseJsonObject(it, "approve body")) }
        return sendRestBridge(apiKey, "POST", "/v1/api/apiclay/runs/$safeRunId/approve", body = normalizedBody)
    }

    fun getAccountStatus(apiKey: String?, request: AccountStatusRequest = AccountStatusRequest()): GatewayResponse {
        val query = linkedMapOf<String, String>()
        request.tz?.trim()?.takeIf { it.isNotEmpty() }?.let { query["tz"] = it }
        request.includeAnalytics?.let { query["include_analytics"] = if (it) "true" else "false" }
        request.days?.let { query["days"] = it.toString() }
        request.startDate?.trim()?.takeIf { it.isNotEmpty() }?.let {
            val normalized = normalizeStartDate(it)
            if (normalized.isNotEmpty()) query["start_date"] = normalized
        }
        return sendRestBridge(apiKey, "GET", "/v1/account/status", query = query)
    }

    fun getPricingCatalog(apiKey: String?, country: String? = null): GatewayResponse {
        val res = sendRestBridge(apiKey, "GET", "/v1/pricing/catalog")
        val targetCountry = country?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: return res
        return try {
            val root = JsonParser.parseString(res.body).asJsonObject
            if (root.has("options") && root.get("options").isJsonArray) {
                val filtered = JsonArray()
                for (el in root.getAsJsonArray("options")) {
                    if (!el.isJsonObject) {
                        filtered.add(el)
                        continue
                    }
                    val item = el.asJsonObject
                    val single = item.get("country")
                        ?.takeIf { it.isJsonPrimitive }
                        ?.asString
                        ?.trim()
                        ?.uppercase()
                        ?.takeIf { it.isNotEmpty() }
                    val multi = item.get("countries")?.takeIf { it.isJsonArray }?.asJsonArray
                        ?.mapNotNull { c -> if (c.isJsonPrimitive) c.asString.trim().uppercase() else null }
                    val matches = when {
                        single != null -> single == targetCountry
                        !multi.isNullOrEmpty() -> targetCountry in multi
                        else -> true
                    }
                    if (matches) filtered.add(item)
                }
                root.add("options", filtered)
                root.addProperty("filtered_country", targetCountry)
                res.copy(body = gson.toJson(root))
            } else {
                res
            }
        } catch (_: Exception) {
            res
        }
    }

    fun searchCatalogRest(apiKey: String?, request: CatalogRestSearchRequest = CatalogRestSearchRequest()): GatewayResponse {
        val query = linkedMapOf<String, String>()
        request.query?.trim()?.takeIf { it.isNotEmpty() }?.let { query["q"] = it }
        request.category?.trim()?.takeIf { it.isNotEmpty() }?.let { query["category"] = it }
        request.datasourceType?.trim()?.takeIf { it.isNotEmpty() }?.let { query["datasource_type"] = it }
        request.limit?.let { query["limit"] = it.toString() }
        return sendRestBridge(apiKey, "GET", "/v1/catalog/search", query = query)
    }

    fun describeCatalogRest(apiKey: String?, vendor: String): GatewayResponse {
        val safeVendor = validateVendor(vendor)
        return sendRestBridge(apiKey, "GET", "/v1/catalog/${encodePathSegment(safeVendor)}")
    }

    fun restListMonitors(apiKey: String?): GatewayResponse =
        sendRestBridge(apiKey, "GET", "/v1/monitors")

    fun restCreateMonitor(apiKey: String?, request: MonitorCreateRequest): GatewayResponse {
        val body = buildMonitorJson(
            name = request.name,
            target = request.target,
            schedule = request.schedule,
            diff = request.diff,
            webhook = request.webhook,
            active = request.active,
            requireWebhook = true
        )
        return sendRestBridge(apiKey, "POST", "/v1/monitors", body = gson.toJson(body))
    }

    fun restGetMonitor(apiKey: String?, monitorId: String): GatewayResponse =
        sendRestBridge(apiKey, "GET", "/v1/monitors/${validateBridgeId(monitorId, "monitor_id")}")

    fun restUpdateMonitor(apiKey: String?, request: MonitorUpdateRequest): GatewayResponse {
        val safeId = validateBridgeId(request.monitorId, "monitor_id")
        val body = buildMonitorJson(
            name = request.name,
            target = request.target,
            schedule = request.schedule,
            diff = request.diff,
            webhook = request.webhook,
            active = request.active,
            requireWebhook = false
        ).apply {
            request.triggerRouteJson?.takeIf { it.isNotBlank() }?.let { add("trigger_route", parseJsonObject(it, "trigger_route")) }
            request.alertOnFailure?.let { addProperty("alert_on_failure", it) }
            request.saveRunHistory?.let { addProperty("save_run_history", it) }
        }
        return sendRestBridge(apiKey, "PUT", "/v1/monitors/$safeId", body = gson.toJson(body))
    }

    fun restSetMonitorActive(apiKey: String?, monitorId: String, active: Boolean): GatewayResponse {
        val safeId = validateBridgeId(monitorId, "monitor_id")
        val existing = restGetMonitor(apiKey, safeId)
        val parsed = parseJsonObject(existing.body, "Existing monitor")
        val source = if (parsed.has("monitor") && parsed.get("monitor").isJsonObject) {
            parsed.getAsJsonObject("monitor")
        } else {
            parsed
        }
        val payload = JsonObject()
        for ((k, v) in source.entrySet()) {
            if (k in MONITOR_READ_ONLY_KEYS || v.isJsonNull) continue
            if (k == "webhook" && v.isJsonObject) {
                val hook = v.asJsonObject.deepCopy()
                hook.remove("secret_set")
                val secretEl = hook.get("secret")
                if (secretEl == null || secretEl.isJsonNull || (secretEl.isJsonPrimitive && secretEl.asString.isEmpty())) {
                    hook.remove("secret")
                }
                payload.add("webhook", hook)
            } else {
                payload.add(k, v.deepCopy())
            }
        }
        payload.addProperty("active", active)
        return sendRestBridge(apiKey, "PUT", "/v1/monitors/$safeId", body = gson.toJson(payload))
    }

    fun restGetMonitorIfFound(apiKey: String?, monitorId: String): GatewayResponse? {
        return try {
            restGetMonitor(apiKey, monitorId)
        } catch (ex: ApiClayException) {
            if (isNotFoundError(ex)) null else throw ex
        }
    }

    fun restDeleteMonitor(apiKey: String?, monitorId: String): GatewayResponse =
        sendRestBridge(apiKey, "DELETE", "/v1/monitors/${validateBridgeId(monitorId, "monitor_id")}")

    fun restRunMonitor(apiKey: String?, monitorId: String): GatewayResponse =
        sendRestBridge(apiKey, "POST", "/v1/monitors/${validateBridgeId(monitorId, "monitor_id")}/run")

    fun restListMonitorDeliveries(apiKey: String?, monitorId: String): GatewayResponse =
        sendRestBridge(apiKey, "GET", "/v1/monitors/${validateBridgeId(monitorId, "monitor_id")}/deliveries")

    fun restListWebsets(apiKey: String?): GatewayResponse =
        sendRestBridge(apiKey, "GET", "/v1/websets")

    fun restCreateWebset(apiKey: String?, request: WebsetCreateRequest): GatewayResponse =
        sendRestBridge(apiKey, "POST", "/v1/websets", body = gson.toJson(buildWebsetJson(request)))

    fun restCreateWebsetCsv(apiKey: String?, csvContent: String): GatewayResponse {
        if (csvContent.isBlank()) throw ApiClayException("INVALID_CSV", "CSV content is required")
        return sendRestBridge(apiKey, "POST", "/v1/websets", body = csvContent, contentType = "text/csv; charset=utf-8")
    }

    fun restGetWebset(apiKey: String?, websetId: String): GatewayResponse =
        sendRestBridge(apiKey, "GET", "/v1/websets/${validateBridgeId(websetId, "webset_id")}")

    fun restGetWebsetRows(apiKey: String?, websetId: String, request: WebsetRowsRequest = WebsetRowsRequest()): GatewayResponse {
        val safeId = validateBridgeId(websetId, "webset_id")
        val query = linkedMapOf<String, String>()
        request.offset?.let { query["offset"] = it.toString() }
        request.limit?.let { query["limit"] = it.toString() }
        return sendRestBridge(apiKey, "GET", "/v1/websets/$safeId/rows", query = query)
    }

    fun restExportWebset(apiKey: String?, websetId: String, format: String): GatewayResponse {
        val safeId = validateBridgeId(websetId, "webset_id")
        val safeFormat = validateSafeUrlSegment(format, "INVALID_EXPORT", "export format")
        val res = sendRestBridge(apiKey, "GET", "/v1/websets/$safeId/export.${encodePathSegment(safeFormat)}")
        val retryAfter = res.headers.entries
            .firstOrNull { it.key.equals("Retry-After", ignoreCase = true) }
            ?.value?.trim()?.toIntOrNull()
        if (retryAfter != null && retryAfter > 0) {
            return try {
                val parsed = JsonParser.parseString(res.body)
                if (parsed.isJsonObject) {
                    val obj = parsed.asJsonObject
                    if (!obj.has("retry_after")) {
                        obj.addProperty("retry_after", retryAfter)
                        return res.copy(body = gson.toJson(obj))
                    }
                }
                res
            } catch (_: Exception) {
                res
            }
        }
        return res
    }

    fun parseWebsetExportDescriptor(response: GatewayResponse): WebsetExportDescriptor {
        val desc = gson.fromJson(response.body, WebsetExportDescriptor::class.java) ?: WebsetExportDescriptor()
        if (desc.retryAfter != null) return desc
        val retryHeader = response.headers.entries
            .firstOrNull { it.key.equals("Retry-After", ignoreCase = true) }
            ?.value?.trim()?.toIntOrNull()
        return if (retryHeader != null && retryHeader > 0) desc.copy(retryAfter = retryHeader) else desc
    }

    fun restPauseWebset(apiKey: String?, websetId: String): GatewayResponse =
        sendRestBridge(apiKey, "POST", "/v1/websets/${validateBridgeId(websetId, "webset_id")}/pause")

    fun restResumeWebset(
        apiKey: String?,
        websetId: String,
        maxCostCredits: Double? = null
    ): GatewayResponse {
        val safeId = validateBridgeId(websetId, "webset_id")
        val body = if (maxCostCredits != null) {
            if (!maxCostCredits.isFinite()) {
                throw ApiClayException("INVALID_NUMBER", "max_cost_credits must be a finite number")
            }
            gson.toJson(JsonObject().apply { addProperty("max_cost_credits", maxCostCredits) })
        } else {
            null
        }
        return sendRestBridge(apiKey, "POST", "/v1/websets/$safeId/resume", body = body)
    }

    fun restCancelWebset(apiKey: String?, websetId: String): GatewayResponse =
        sendRestBridge(apiKey, "POST", "/v1/websets/${validateBridgeId(websetId, "webset_id")}/cancel")

    fun restDeleteWebset(apiKey: String?, websetId: String): GatewayResponse =
        sendRestBridge(apiKey, "DELETE", "/v1/websets/${validateBridgeId(websetId, "webset_id")}")

    fun restImportSpec(apiKey: String?, request: ImportSpecRequest): GatewayResponse {
        if (request.content.isBlank()) throw ApiClayException("INVALID_CONTENT", "Spec content is required")
        val safeKind = validateImportKind(request.kind)
        val body = JsonObject().apply {
            addProperty("content", request.content)
            if (safeKind != null) addProperty("kind", safeKind)
        }
        return sendRestBridge(apiKey, "POST", "/v1/import", body = gson.toJson(body))
    }

    fun restCreateApi(apiKey: String?, request: ApiListingCreateRequest): GatewayResponse {
        val res = sendRestBridge(apiKey, "POST", "/v1/apis", body = gson.toJson(buildApiCreateJson(request)))
        return try {
            val parsed = JsonParser.parseString(res.body)
            if (parsed.isJsonObject) {
                val obj = parsed.asJsonObject
                if (!obj.has("status")) obj.addProperty("status", request.status.trim())
                if (!obj.has("is_active")) obj.addProperty("is_active", request.isActive)
                res.copy(body = gson.toJson(obj))
            } else {
                res
            }
        } catch (_: Exception) {
            res
        }
    }

    fun restListAutomations(apiKey: String?): GatewayResponse =
        sendRestBridge(apiKey, "GET", "/v1/automations")

    fun restCreateAutomation(apiKey: String?, payloadJson: String): GatewayResponse {
        val obj = parseJsonObject(payloadJson, "automation payload")
        return sendRestBridge(apiKey, "POST", "/v1/automations", body = gson.toJson(obj))
    }

    fun restListAutomationRuns(apiKey: String?, request: AutomationRunsRequest = AutomationRunsRequest()): GatewayResponse {
        val query = linkedMapOf<String, String>()
        request.automationId?.trim()?.takeIf { it.isNotEmpty() }?.let {
            query["automation_id"] = validateBridgeId(it, "automation_id")
        }
        request.limit?.let { query["limit"] = it.toString() }
        return sendRestBridge(apiKey, "GET", "/v1/automations/runs", query = query)
    }

    private fun parseJsonObject(raw: String, label: String): JsonObject {
        val parsed = try {
            JsonParser.parseString(raw)
        } catch (ex: Exception) {
            throw ApiClayException(
                "INVALID_JSON",
                "$label must be valid JSON. Check for unescaped quotes or line breaks inside string values.",
                cause = ex
            )
        }
        if (!parsed.isJsonObject) {
            throw ApiClayException("INVALID_JSON", "$label must be a JSON object (for example {\"key\": \"value\"}).")
        }
        return parsed.asJsonObject
    }

    private fun parseJsonArray(raw: String, label: String): com.google.gson.JsonArray {
        val parsed = try {
            JsonParser.parseString(raw)
        } catch (ex: Exception) {
            throw ApiClayException(
                "INVALID_JSON",
                "$label must be valid JSON. Check for unescaped quotes or line breaks inside string values.",
                cause = ex
            )
        }
        if (!parsed.isJsonArray) {
            throw ApiClayException("INVALID_JSON", "$label must be a JSON array.")
        }
        return parsed.asJsonArray
    }

    private fun buildMonitorJson(
        name: String,
        target: MonitorTarget,
        schedule: MonitorSchedule,
        diff: MonitorDiff?,
        webhook: MonitorWebhook?,
        active: Boolean?,
        requireWebhook: Boolean
    ): JsonObject {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) {
            throw ApiClayException("INVALID_NAME", "Monitor name is required")
        }
        val safeVendor = validateVendor(target.vendor)
        val safePath = normalizeRoutePath(target.path)
        val safeMethod = validateMethod(target.method)

        val targetObj = JsonObject().apply {
            addProperty("vendor", safeVendor)
            addProperty("path", "/$safePath")
            addProperty("method", safeMethod)
            target.query?.let { add("query", gson.toJsonTree(it)) }
            target.body?.let { add("body", gson.toJsonTree(it)) }
            target.headers?.let { add("headers", gson.toJsonTree(it)) }
        }

        return JsonObject().apply {
            addProperty("name", cleanName)
            add("target", targetObj)
            add("schedule", gson.toJsonTree(schedule))
            diff?.let { add("diff", gson.toJsonTree(it)) }
            if (webhook != null) {
                val hookUrl = validateHttpUrl(webhook.url)
                val hookObj = JsonObject().apply {
                    addProperty("url", hookUrl)
                    webhook.secret?.let { addProperty("secret", it) }
                }
                add("webhook", hookObj)
            }
            active?.let { addProperty("active", it) }
        }
    }

    private fun buildWebsetJson(request: WebsetCreateRequest): JsonObject {
        val cleanName = request.name.trim()
        if (cleanName.isEmpty()) {
            throw ApiClayException("INVALID_NAME", "Webset name is required")
        }
        if (request.rows.isEmpty()) {
            throw ApiClayException("INVALID_ROWS", "Webset requires at least one row")
        }
        val kind = request.kind.trim().ifEmpty { "route" }
        return JsonObject().apply {
            addProperty("name", cleanName)
            addProperty("kind", kind)
            add("rows", gson.toJsonTree(request.rows))
            request.targetJson?.takeIf { it.isNotBlank() }?.let { add("target", parseJsonObject(it, "target")) }
            request.mappingJson?.takeIf { it.isNotBlank() }?.let { add("mapping", parseJsonArray(it, "mapping")) }
            request.extractJson?.takeIf { it.isNotBlank() }?.let { add("extract", parseJsonObject(it, "extract")) }
            request.concurrency?.let { addProperty("concurrency", it) }
            request.maxCostCredits?.let { mc ->
                if (!mc.isFinite()) throw ApiClayException("INVALID_NUMBER", "max_cost_credits must be a finite number")
                addProperty("max_cost_credits", mc)
            }
        }
    }

    private fun buildApiCreateJson(request: ApiListingCreateRequest): JsonObject {
        val cleanName = request.name.trim()
        if (cleanName.isEmpty()) throw ApiClayException("INVALID_NAME", "API name is required")
        if (!request.payAsYouGoPrice.isFinite()) {
            throw ApiClayException("INVALID_NUMBER", "pay_as_you_go_price must be a finite number")
        }
        val status = request.status.trim()
        if (status.isEmpty()) {
            throw ApiClayException("INVALID_STATUS", "status is required")
        }

        return JsonObject().apply {
            addProperty("name", cleanName)
            addProperty("short_title", request.shortTitle.trim())
            addProperty("version", request.version.trim())
            addProperty("about", request.about.trim())
            addProperty("category", request.category.trim())
            add("tags", gson.toJsonTree(request.tags))
            addProperty("pay_as_you_go_price", request.payAsYouGoPrice)
            addProperty("status", status)
            addProperty("is_active", request.isActive)
            request.datasourceType?.takeIf { it.isNotBlank() }?.let { addProperty("datasource_type", it) }
            request.datasourceValue?.takeIf { it.isNotBlank() }?.let { addProperty("datasource_value", it) }
            request.customHttpRoutesJson?.takeIf { it.isNotBlank() }?.let { add("custom_http_routes", parseJsonArray(it, "custom_http_routes")) }
            request.datasourceTablesJson?.takeIf { it.isNotBlank() }?.let { add("datasource_tables", parseJsonArray(it, "datasource_tables")) }
            request.datasourceAirtableToken?.takeIf { it.isNotBlank() }?.let { addProperty("datasource_airtable_token", it) }
            request.trialEnabled?.let { addProperty("trial_enabled", it) }
            request.trialRequests?.let { addProperty("trial_requests", it) }
            request.rateLimitsJson?.takeIf { it.isNotBlank() }?.let { add("rate_limits", parseJsonArray(it, "rate_limits")) }
            request.plansJson?.takeIf { it.isNotBlank() }?.let { add("plans", parseJsonArray(it, "plans")) }
            request.activePlanIndex?.let { addProperty("active_plan_index", it) }
        }
    }

    private fun toGatewayResponse(
        res: HttpResponseData,
        requestPath: String = "",
        method: String = "GET"
    ): GatewayResponse {
        val contentType = res.headers.entries.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }?.value ?: ""
        val billing = extractBillingMetadata(res.headers)
        if (res.status in 200..299 && method != "HEAD" && res.status != 204 && res.status != 205 && !isTextContentType(contentType)) {
            val rawBytes = res.bodyBytes ?: res.body.toByteArray(StandardCharsets.UTF_8)
            if (rawBytes.size > ApiClayConstants.MAX_INLINE_BINARY_BYTES) {
                throw ApiClayException(
                    "BINARY_TOO_LARGE",
                    "Binary response (${rawBytes.size} bytes) exceeds the ${ApiClayConstants.MAX_INLINE_BINARY_BYTES}-byte inline limit.",
                    res.status
                )
            }
            return GatewayResponse(
                status = res.status,
                contentType = contentType,
                headers = res.headers,
                billing = billing,
                body = "",
                isBinary = true,
                byteLength = rawBytes.size,
                bodyBytes = rawBytes
            )
        }

        if (res.status !in 200..299) {
            val rawText = res.body.ifEmpty {
                res.bodyBytes?.let { String(it, StandardCharsets.UTF_8) }.orEmpty()
            }
            var rawCode: String? = null
            var rawError: String? = null
            var msg = rawText.ifBlank { "Request failed with HTTP ${res.status}" }
            try {
                val obj = JsonParser.parseString(rawText).asJsonObject
                rawCode = obj.get("code")?.takeIf { it.isJsonPrimitive }?.asString
                rawError = obj.get("error")?.takeIf { it.isJsonPrimitive }?.asString
                obj.get("message")?.takeIf { it.isJsonPrimitive }?.asString?.let { msg = it }
            } catch (_: Exception) {
                // Keep raw status/body fallback
            }
            val ownCode = if (rawCode != null && rawCode.isNotEmpty() && rawCode == rawError) rawCode else null
            val isCalledApi = requestPath.startsWith("/v1/api/") && !requestPath.startsWith("/v1/api/apiclay/runs/")
            val isApiClayRefusal = ownCode != null && ownCode != "SOURCE_UNAVAILABLE"

            if (ownCode == "AUTH_FAILED" || (!isCalledApi && res.status == 401)) {
                throw ApiClayException(
                    "AUTH_FAILED",
                    "ApiClay rejected your API key (HTTP ${res.status}): $msg",
                    res.status
                )
            }
            if (res.status == 402 && (ownCode == "INSUFFICIENT_BALANCE" || !isCalledApi)) {
                throw ApiClayException(
                    "INSUFFICIENT_BALANCE",
                    "Your ApiClay account does not have enough credits (HTTP 402): $msg",
                    res.status
                )
            }
            if (res.status == 429 && (!isCalledApi || ownCode == "RATE_LIMIT_REACHED" || ownCode == "POLICY_LIMIT_EXCEEDED")) {
                val rateCode = ownCode ?: "RATE_LIMIT_REACHED"
                throw ApiClayException(
                    rateCode,
                    "ApiClay rate or policy limit reached (HTTP 429, $rateCode): $msg",
                    res.status
                )
            }
            if (res.status == 403 && ownCode != null && ownCode != "SOURCE_UNAVAILABLE") {
                throw ApiClayException(
                    ownCode,
                    "ApiClay refused request (HTTP 403, $ownCode): $msg",
                    res.status
                )
            }
            if (isCalledApi && !isApiClayRefusal && (res.status == 401 || res.status == 402 || res.status == 403 || res.status == 429)) {
                throw ApiClayException(
                    "UPSTREAM_HTTP_${res.status}",
                    "The API or webpage you called answered with HTTP ${res.status} (not from your ApiClay account): $msg",
                    res.status,
                    isUpstreamError = true
                )
            }
            val isResourceNotFound = res.status == 404 && rawCode == null
            val code = ownCode ?: rawCode ?: rawError ?: "HTTP_${res.status}"
            throw ApiClayException(code, msg, res.status, isNotFound = isResourceNotFound)
        }
        return GatewayResponse(
            status = res.status,
            contentType = contentType,
            headers = res.headers,
            billing = billing,
            body = res.body,
            isBinary = false,
            byteLength = res.bodyBytes?.size ?: res.body.toByteArray(StandardCharsets.UTF_8).size,
            bodyBytes = res.bodyBytes
        )
    }
}
