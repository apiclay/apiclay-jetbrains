# ApiClay for JetBrains IDEs (IntelliJ IDEA, PyCharm, WebStorm)

Search REST APIs, access 18 hosted MCP tools and /v1/ REST endpoints, extract webpages, and insert code snippets in JetBrains IDEs.

## Why Use ApiClay in JetBrains IDEs

Integrating external data APIs or scraping JavaScript-heavy sites usually means bouncing between browser tabs, Postman collections, proxy dashboards, and custom wrapper code. This plugin brings ApiClay's marketplace catalog, execution gateway, URL extraction endpoint, and hosted MCP server (`https://api.apiclay.com/v1/mcp`) directly into your JetBrains workspace.

- **One API key for every API**: Query any listing through `https://api.apiclay.com/v1/api/<vendor>/<path>` with a single bearer credential.
- **Automatic refunds on failed calls**: Free trial requests apply first, followed by active plans and credits, with failed calls refunded automatically.
- **Live browser rendering and HTML-to-Markdown extraction**: Convert public URLs into Markdown, structured JSON, semantic trees, text, links, or intercepted XHR JSON via `/v1/api/apiclay/extract`.
- **Browser-safe Client Apps**: Insert `@apiclay/web` frontend snippets backed by a public App ID (`app_...`) with no backend proxy server required.

## Key Features

- **ApiClay API Explorer Tool Window**: Search listings (`apiclay_search_apis`), inspect route methods, required parameters, delivery modes, and per-call credit pricing (`apiclay_describe_api`), and test live routes with explicit confirmation.
- **Client Apps Tool Window Tab and Actions**: List, create, update, pause/resume, and test-call Client Apps using all 5 Client App MCP tools (`apiclay_client_apps_list`, `apiclay_client_app_create`, `apiclay_client_app_add`, `apiclay_client_app_update`, and `apiclay_client_app_call`). Insert the SDK `start_code` and `call_code` returned by ApiClay directly into your active editor, or launch `Tools > ApiClay > Create ApiClay Client App...` and `Tools > ApiClay > Test Call as Client App...`.
- **Account & Ops Tab and ApiClay `/v1/` REST API**: Inspect live credit balance and spend (`GET /v1/account/status`), proxy and browser fees (`GET /v1/pricing/catalog`), Monitors (`/v1/monitors*` including `POST /v1/monitors/<id>/run` and deliveries), Websets (`/v1/websets*`), Spec Import (`POST /v1/import`), API Listing Creation (`POST /v1/apis`), and Automations (`/v1/automations*`), plus `Tools > ApiClay > Account Status & Pricing Catalog...` and `Tools > ApiClay > Import API Spec to Route Drafts...`.
- **All 18 MCP Tools in `ApiClayClient`**: Covers catalog discovery/execution (`X-ApiClay-Async`), all 5 Client App tools, Monitors (`apiclay_monitor_list`, `apiclay_monitor_create`, `apiclay_monitor_update`, `apiclay_monitor_delete`), Websets (`apiclay_webset_create`, `apiclay_webset_status`, `apiclay_webset_results`), URL extraction (`apiclay_extract_url`), spec import (`apiclay_import_spec`), and API creation (`apiclay_api_create`).
- **JetBrains PasswordSafe Integration**: Stores your buyer API key in JetBrains `PasswordSafe` (OS Keychain or KeePass). Non-secret defaults live separately in `apiclay.xml`.
- **MCP Config Exporter**: Under `Tools > ApiClay > Export ApiClay MCP Config...`, copy JetBrains AI Assistant or Cursor MCP JSON, or write a secret-free `.mcp.json` to your project root pointing at `https://api.apiclay.com/v1/mcp`.
- **Client App and Gateway Snippets**: Insert browser-safe `@apiclay/web` snippets directly at the active editor caret (`Tools > ApiClay > Insert @apiclay/web Client App Snippet...`), or copy cURL and Kotlin (`java.net.http.HttpClient`) snippets from the tool window.
- **URL Extraction Action**: Under `Tools > ApiClay > Extract URL via ApiClay...`, fetch any public webpage using `X-ApiClay-Html`, `X-ApiClay-Html-Selector`, `X-ApiClay-Render`, `X-ApiClay-Wait-Until`, and `X-Proxy-Config`, and open the extracted Markdown or JSON in a new editor tab.
- **Full JetBrains Platform Compatibility**: Depends only on `com.intellij.modules.platform`, supporting IntelliJ IDEA, PyCharm, WebStorm, GoLand, Rider, PhpStorm, and CLion (builds `242` and newer, with open-ended `untilBuild` compatibility and light/dark `pluginIcon.svg` assets).

## Common Use Cases

1. **Discover and inspect APIs during backend development**: Look up vendor endpoints, query parameters, and per-call credit costs in the right-hand ApiClay tool window while writing Kotlin, Java, Python, or TypeScript.
2. **Configure MCP for JetBrains AI Assistant or project repos**: Generate a valid `.mcp.json` that references `APICLAY_API_KEY` from the environment instead of hardcoding secrets in Git.
3. **Extract clean Markdown or JSON from live web pages**: Pull structured data from documentation or SPA pages into an editor buffer without writing a standalone scraper.
4. **Insert safe `@apiclay/web` calls in WebStorm**: Add browser-ready API calls backed by a public `app_...` Client App ID directly into React, Vue, or Next.js components.

## Quick Start and Installation

### Install from JetBrains Marketplace

1. Open **Settings > Plugins > Marketplace** in IntelliJ IDEA, PyCharm, WebStorm, or another JetBrains IDE.
2. Search for **ApiClay** and click **Install**.
3. Restart the IDE if prompted.

### Configure Your API Key

1. Generate a buyer API key at [https://apiclay.com/dashboard/keys](https://apiclay.com/dashboard/keys).
2. Open **Settings > Tools > ApiClay**.
3. Paste your key into **Buyer API Key (PasswordSafe)** and click **Test MCP Connection** to verify connectivity to `https://api.apiclay.com/v1/mcp`.
4. Click **Apply** and open the **ApiClay** tool window on the right sidebar.

## Configuration and Working Examples

### Settings (`Settings > Tools > ApiClay`)

| Field | Storage | Default |
|---|---|---|
| Buyer API Key | JetBrains `PasswordSafe` (encrypted) | None |
| Gateway Base URL | `apiclay.xml` (non-secret) | `https://api.apiclay.com` |
| Default `X-ApiClay-Render` | `apiclay.xml` | `auto` (`auto`, `static`, `js`) |
| Default `X-ApiClay-Html` | `apiclay.xml` | `markdown` (`markdown`, `json`, `page_json`, `semantic_tree`, `text`, `links`, `xhr_json`) |
| Default `X-Proxy-Config` | `apiclay.xml` | `{"apiclay":"residential","country":"US","cap_bytes":2000000}` |
| Public Client App ID (`app_...`) | `apiclay.xml` | Empty (public ID only) |

### Exported Project `.mcp.json` Example

```json
{
  "mcpServers": {
    "apiclay": {
      "url": "https://api.apiclay.com/v1/mcp",
      "bearer_token_env_var": "APICLAY_API_KEY",
      "tools": {
        "apiclay_call_api": {
          "approval_mode": "prompt"
        }
      }
    }
  }
}
```

### Generated `@apiclay/web` Client App Snippet

```ts
// Browser-only ApiClay Client App snippet (use 'use client' in Next.js).
// Uses a public App ID (app_...) - never embed a secret apiclay_* API key in frontend code.
// Install: npm install @apiclay/web
import { ApiClay, ApiClayError } from "@apiclay/web";

ApiClay.start({
  "appId": "app_YOUR_WEB_ID"
});

try {
  const data = await ApiClay.call("recipes/search", {
    "q": "paneer"
  });
  console.log(data);
} catch (err) {
  if (err instanceof ApiClayError) {
    console.error(err.code, err.message, err.status, err.retryAfter);
  } else {
    throw err;
  }
}
```

## Security and Privacy

- **Encrypted credential storage**: API keys are stored exclusively through `ApiClayCredentialStore` using JetBrains `PasswordSafe` and are never written to `apiclay.xml` or project files. JetBrains connects with your personal buyer API key; ApiClay also offers OAuth 2.1 (`https://apiclay.com/.well-known/oauth-authorization-server` and `https://api.apiclay.com/.well-known/oauth-protected-resource`) for compatible CIMD or known MCP clients such as VS Code, Cursor, Claude, and ChatGPT, with every issued credential revocable in [Dashboard > API Keys](https://apiclay.com/dashboard/keys).
- **Privacy disclosure**: See [PRIVACY.md](PRIVACY.md) for details on MCP and gateway upstream API forwarding.
- **Secret-free MCP exports**: Exported MCP configurations always reference `APICLAY_API_KEY` from your environment and never serialize your saved API key.
- **Client App guardrails**: Both Settings validation and `SnippetGenerator` enforce the canonical public App ID format (`^app_[A-Za-z0-9_-]{1,60}$`), reject secret `apiclay_*` keys, and parse JSON parameters strictly before generating code.
- **Billed call confirmations**: Searching and describing APIs are free. Executing live routes or URL extractions shows a confirmation dialog before sending the request.
- **Transport safety**: Network calls run on pooled background threads off the Swing EDT, enforce HTTPS by default, and reject path traversal segments and CRLF header values.

## FAQ

### Which JetBrains IDEs are supported?

Any IntelliJ Platform IDE on build `242` or newer (2024.2+), including IntelliJ IDEA Community and Ultimate, PyCharm, WebStorm, GoLand, Rider, PhpStorm, and CLion.

### Does the plugin save my API key in project files?

No. Your API key is stored in JetBrains `PasswordSafe` at the IDE application level. Project `.mcp.json` exports reference the `APICLAY_API_KEY` environment variable instead of writing the key.

### How does the Test MCP Connection button work?

It sends a JSON-RPC 2.0 `initialize` handshake to `https://api.apiclay.com/v1/mcp` using `MCP-Protocol-Version: 2025-06-18` and your bearer key. It does not invoke any billed API route.

### Why is `X-Proxy-Config` required for URL extraction?

ApiClay's `/v1/api/apiclay/extract` endpoint routes web fetches through either an ApiClay metered proxy pool (such as `{"apiclay":"residential","country":"US","cap_bytes":2000000}`) or your own proxy (`{"hostname":"host:port","username":"","password":""}`). Failed URLs are refunded.

### Can I call `/v1/api/apiclay/extract` in batch from Kotlin code?

Yes. `ApiClayClient.extractBatch` sends a `POST /v1/api/apiclay/extract` request for up to 20 URLs and parses the `application/x-ndjson` response stream into typed `BatchExtractLine` objects.

## Local Development and Testing

Requires JDK 21. The Gradle wrapper uses Gradle 8.10.2, which matches Kotlin 2.1.0 and IntelliJ Platform Gradle Plugin 2.2.1. Kotlin 2.1.0 officially supports Gradle only up to 8.10, so use `./gradlew`, not a system `gradle`.

If `gradlew` is missing, create the wrapper files once. This needs any installed Gradle and runs in a temporary folder, so that Gradle never has to load this project:

```bash
d=$(mktemp -d) && touch "$d/settings.gradle" && gradle -p "$d" wrapper --gradle-version 8.10.2 && cp -R "$d/gradlew" "$d/gradlew.bat" "$d/gradle" .
```

```bash
# Run JUnit 5 unit tests (uses stubbed HttpTransport, no network required)
./gradlew test

# Build the plugin ZIP archive (build/distributions/apiclay-jetbrains-1.2.0.zip)
./gradlew buildPlugin

# Run the IntelliJ Plugin Verifier against recommended IDE builds
./gradlew verifyPlugin

# Launch a sandboxed IDE instance with the plugin installed
./gradlew runIde
```

Signing and publishing environment variables supported by `build.gradle.kts`: `JETBRAINS_CERTIFICATE_CHAIN`, `JETBRAINS_PRIVATE_KEY`, `JETBRAINS_PRIVATE_KEY_PASSWORD`, and `JETBRAINS_PUBLISH_TOKEN` (`./gradlew buildPlugin signPlugin publishPlugin`).

## Resources and License

- Website: [https://apiclay.com](https://apiclay.com)
- API Marketplace: [https://apiclay.com/discover](https://apiclay.com/discover)
- API Keys Dashboard: [https://apiclay.com/dashboard/keys](https://apiclay.com/dashboard/keys)
- Client Apps Dashboard: [https://apiclay.com/dashboard/client-apps](https://apiclay.com/dashboard/client-apps)
- Hosted MCP Server Guide: [https://apiclay.com/solutions/mcp-server](https://apiclay.com/solutions/mcp-server)
- LLM Documentation Index: [https://apiclay.com/llms.txt](https://apiclay.com/llms.txt)
- Privacy Policy: [PRIVACY.md](PRIVACY.md) and [https://apiclay.com/privacy](https://apiclay.com/privacy)
- Terms of Service: [https://apiclay.com/terms](https://apiclay.com/terms)
- Contact and Support: [hello@apiclay.com](mailto:hello@apiclay.com) and [https://apiclay.com/contact](https://apiclay.com/contact)

Maintained by **ApiClay Team**. Licensed under the [MIT License](LICENSE).
