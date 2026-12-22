package ai.eventium.sdk

/**
 * Every path this SDK calls, named once.
 *
 * `ContractCoverageTest` asserts each one is present in the pinned OpenAPI
 * document, so a typo or an operation that was never published cannot reach
 * a release. The key names match the other official SDKs', and a
 * cross-language test compares the tables against the Python source so they
 * cannot drift apart silently.
 */
internal object Paths {

    const val HEALTH = "/api/health"
    const val HEALTH_DEPS = "/api/health/deps"
    const val PUBLIC_CONFIG = "/api/public-config"
    const val AUTH_SESSION = "/api/auth/session"
    const val AUTH_LOGOUT = "/api/auth/logout"
    const val ME_SCOPES = "/api/me/scopes"
    const val ME_CAPABILITIES = "/api/me/capabilities"
    const val API_KEYS = "/api/api-keys"
    const val API_KEY_ITEM = "/api/api-keys/{key_id}"
    const val CHAT_THREADS = "/api/chat/threads"
    const val CHAT_STREAM = "/api/chat/stream"
    const val WEBHOOK_EVENTS = "/api/webhooks/events"
    const val WEBHOOK_ENDPOINTS = "/api/webhooks/endpoints"
    const val WEBHOOK_ENDPOINT_ITEM = "/api/webhooks/endpoints/{endpoint_id}"
    const val WEBHOOK_DELIVERIES = "/api/webhooks/deliveries"
    const val WEBHOOK_TEST = "/api/webhooks/test"
    const val MCP_TOOLS = "/api/mcp/tools"
    const val MCP_TOOLS_INSTALL = "/api/mcp/tools/install"
    const val MCP_TOOLS_INVOKE = "/api/mcp/tools/invoke"
    const val SKILLS = "/api/skills"
    const val SKILLS_INSTALL = "/api/skills/install"
    const val MARKETPLACE_LISTINGS = "/api/marketplace/listings"
    const val MARKETPLACE_INSTALL = "/api/marketplace/listings/{listing_id}/install"
    const val DOCUMENTS_INGEST = "/api/documents/ingest"
    const val MEDIA_UPLOADS_INIT = "/api/media/uploads/init"
    const val WORKSPACE_AGENT_SELECTION = "/api/workspaces/{workspace_id}/agent-selection"
    const val WORKSPACE_MEMORY_SELECTION = "/api/workspaces/{workspace_id}/memory-selection"
    const val DEV_AGENT_MODELS = "/api/dev/agent/models"
    const val DEV_AGENT_TURN = "/api/dev/agent/turn"
    const val DEVELOPER_MCP_TEST_CATALOG = "/api/developer/mcp-test/catalog"

    /**
     * The table, for the coverage and cross-language tests.
     *
     * There is deliberately no `projects` entry. The `/v1` prefix is
     * classified as the developer agent surface but is not in the published
     * contract (CD-1), and a client that invents an unpublished collection is
     * how a documented non-existent SDK happens.
     *
     * (The prefix is written without its wildcard on purpose: Kotlin block
     * comments NEST, unlike Java's, so a slash-star inside this KDoc opens a
     * second comment and the closing delimiter then closes only that one,
     * leaving the file unterminated. It cost one build.)
     */
    val ALL: Map<String, String> = linkedMapOf(
        "health" to HEALTH,
        "health_deps" to HEALTH_DEPS,
        "public_config" to PUBLIC_CONFIG,
        "auth_session" to AUTH_SESSION,
        "auth_logout" to AUTH_LOGOUT,
        "me_scopes" to ME_SCOPES,
        "me_capabilities" to ME_CAPABILITIES,
        "api_keys" to API_KEYS,
        "api_key_item" to API_KEY_ITEM,
        "chat_threads" to CHAT_THREADS,
        "chat_stream" to CHAT_STREAM,
        "webhook_events" to WEBHOOK_EVENTS,
        "webhook_endpoints" to WEBHOOK_ENDPOINTS,
        "webhook_endpoint_item" to WEBHOOK_ENDPOINT_ITEM,
        "webhook_deliveries" to WEBHOOK_DELIVERIES,
        "webhook_test" to WEBHOOK_TEST,
        "mcp_tools" to MCP_TOOLS,
        "mcp_tools_install" to MCP_TOOLS_INSTALL,
        "mcp_tools_invoke" to MCP_TOOLS_INVOKE,
        "skills" to SKILLS,
        "skills_install" to SKILLS_INSTALL,
        "marketplace_listings" to MARKETPLACE_LISTINGS,
        "marketplace_install" to MARKETPLACE_INSTALL,
        "documents_ingest" to DOCUMENTS_INGEST,
        "media_uploads_init" to MEDIA_UPLOADS_INIT,
        "workspace_agent_selection" to WORKSPACE_AGENT_SELECTION,
        "workspace_memory_selection" to WORKSPACE_MEMORY_SELECTION,
        "dev_agent_models" to DEV_AGENT_MODELS,
        "dev_agent_turn" to DEV_AGENT_TURN,
        "developer_mcp_test_catalog" to DEVELOPER_MCP_TEST_CATALOG,
    )

    /** Look a path up by its table name, failing loudly on a typo. */
    fun of(name: String): String =
        ALL[name] ?: throw IllegalArgumentException("no path named '$name'")

    /**
     * Fill a templated path, percent-encoding each value.
     *
     * A raw identifier interpolated into a path lets `../` or a `?` change
     * which operation is called.
     */
    fun fill(template: String, name: String, value: String): String =
        template.replace("{$name}", Validate.pathSegment(value, name))
}
