# Changelog

All notable changes to the ApiClay plugin for JetBrains IDEs are documented in this file.

## [1.2.0] - 2026-12-28

### Added
- Full ApiClay REST and MCP API support across all 18 hosted MCP tools (`apiclay_monitor_list`, `apiclay_monitor_create`, `apiclay_monitor_update`, `apiclay_monitor_delete`, `apiclay_webset_create`, `apiclay_webset_status`, `apiclay_webset_results`, `apiclay_extract_url`, `apiclay_import_spec`, `apiclay_api_create`, plus `X-ApiClay-Async`) and all ApiClay `/v1/` REST API endpoints in `ApiClayClient`.
- New **Account & Ops** tool window tab for live Account Status (`/v1/account/status`), Pricing Catalog (`/v1/pricing/catalog`), Monitors, Websets, and Automations.
- New Tools menu actions: **Account Status & Pricing Catalog** (`AccountStatusAction`) and **Import API Spec to Route Drafts** (`ImportSpecAction`).

### Fixed
- Made optional `ClientAppSdkInfo.callCode` and `ClientAppCreateOutput.sdks`/`calls` nullable and null-safe across UI and actions.
- Aligned client validation with server-authoritative validation while keeping strict URL path-traversal, CRLF header safety, and secret-key leak protection.

## [1.1.0] - 2026-12-27

### Added
- Full Client Apps MCP support (`apiclay_client_apps_list`, `apiclay_client_app_create`, `apiclay_client_app_add`, `apiclay_client_app_update`, `apiclay_client_app_call`) in `ApiClayClient`.
- New Client Apps tab in the ApiClay tool window to browse apps, inspect today's calls/errors/spend, pause/resume apps, add routes or web origins, run confirmed test calls as a Client App, and insert returned SDK `start_code` and `call_code` into the active editor.
- New Tools menu actions: Create ApiClay Client App and Test Call as Client App.
- Dark theme plugin icon (`META-INF/pluginIcon_dark.svg`).

### Changed
- Configured open-ended `untilBuild` compatibility in Gradle Plugin 2.x so future JetBrains IDE releases remain supported.

## [1.0.0] - 2026-12-27

### Added
- Initial release with ApiClay API Explorer tool window, PasswordSafe credential storage, MCP config exporter, `@apiclay/web` snippet action, URL extraction action, and JUnit 5 test suite.
