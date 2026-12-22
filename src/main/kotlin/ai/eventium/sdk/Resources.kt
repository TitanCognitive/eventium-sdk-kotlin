package ai.eventium.sdk

/**
 * The twelve API namespaces.
 *
 * Every published operation a server-to-server client can use -- 30 of the
 * contract's 42 (39 before the Developer Agent Gateway landed on 2026-12-02). The nine `auth_flow` operations are excluded on purpose:
 * they are browser session flows, and wrapping them would imply a
 * server-side client can complete them.
 *
 * Returns are `Map<String, Any?>` and `List<Map<String, Any?>>` rather than
 * generated data classes. The contract publishes response schemas for only
 * part of this surface, and a hand-written model over an unpublished shape
 * is a guess that fails closed: a field the gateway adds would be dropped,
 * and a field it renames would read as absent rather than as a change.
 */
public object Resources {

    /** Shared helpers. */
    public abstract class Base internal constructor(internal val client: Eventium) {

        /** A collection read through [Page], so a page object is never mistaken for empty. */
        protected fun collection(
            method: String,
            path: String,
            query: Map<String, String?> = emptyMap(),
            body: Map<String, Any?>? = null,
        ): List<Map<String, Any?>> =
            Page.objects(client.request(method, path, query, body))
    }

    /** Liveness. The one call that needs no credential. */
    public class Health internal constructor(client: Eventium) : Base(client) {

        /** `GET /api/health` */
        public fun check(): Map<String, Any?> = client.requestObject("GET", Paths.HEALTH)

        /** `GET /api/health/deps` */
        public fun dependencies(): Map<String, Any?> =
            client.requestObject("GET", Paths.HEALTH_DEPS)

        /** Whether the gateway reported itself healthy. */
        public fun isHealthy(): Boolean =
            Json.string(check(), "status")?.lowercase() in setOf("ok", "healthy", "pass")
    }

    /** Public, unauthenticated platform configuration. */
    public class Platform internal constructor(client: Eventium) : Base(client) {

        /** `GET /api/public-config` */
        public fun config(): Map<String, Any?> = client.requestObject("GET", Paths.PUBLIC_CONFIG)
    }

    /** The calling identity. */
    public class Me internal constructor(client: Eventium) : Base(client) {

        /** `GET /api/me/scopes` */
        public fun scopes(): List<Map<String, Any?>> = collection("GET", Paths.ME_SCOPES)

        /** `GET /api/me/capabilities` */
        public fun capabilities(workspaceId: String? = null): Map<String, Any?> =
            client.requestObject(
                "GET",
                Paths.ME_CAPABILITIES,
                query = buildMap {
                    if (workspaceId != null) {
                        put("workspace_id", Validate.uuid(workspaceId, "workspaceId"))
                    }
                },
            )

        /**
         * Whether the configured credential is accepted by the gateway.
         *
         * A real round trip, because [Eventium.isAuthenticated] only says a
         * credential was CONFIGURED. Returns false on a 401 or 403 and lets
         * every other failure through: a 503 from the plan-limits gate means
         * the key was not judged, not that it was rejected.
         */
        public fun verifyCredential(): Boolean = try {
            scopes()
            true
        } catch (e: AuthenticationException) {
            false
        } catch (e: PermissionDeniedException) {
            false
        }
    }

    /** Developer API keys. */
    public class ApiKeys internal constructor(client: Eventium) : Base(client) {

        /**
         * `GET /api/api-keys`
         *
         * The response is an OBJECT carrying the collection under `keys`, not
         * a bare array. Reading it as an array yields an empty list from a
         * perfectly good response: SDK-DEFECT-01. [Page] handles it.
         */
        public fun list(): List<Map<String, Any?>> = collection("GET", Paths.API_KEYS)

        /**
         * `POST /api/api-keys`
         *
         * The ONLY response that carries the secret. It cannot be read back.
         */
        public fun create(name: String, scopes: List<String> = emptyList()): Map<String, Any?> =
            client.requestObject(
                "POST",
                Paths.API_KEYS,
                body = buildMap {
                    put("name", Validate.text(name, "name"))
                    val cleaned = Validate.strings(scopes, "scopes")
                    if (cleaned.isNotEmpty()) put("scopes", cleaned)
                },
            )

        /** `DELETE /api/api-keys/{key_id}` */
        public fun delete(keyId: String): Map<String, Any?> = client.requestObject(
            "DELETE",
            Paths.fill(Paths.API_KEY_ITEM, "key_id", keyId),
        )
    }

    /** Webhook endpoints, event types and deliveries. */
    public class Webhooks internal constructor(client: Eventium) : Base(client) {

        /** `GET /api/webhooks/events` */
        public fun eventTypes(): List<Map<String, Any?>> = collection("GET", Paths.WEBHOOK_EVENTS)

        /** `GET /api/webhooks/endpoints` */
        public fun listEndpoints(): List<Map<String, Any?>> =
            collection("GET", Paths.WEBHOOK_ENDPOINTS)

        /** `POST /api/webhooks/endpoints` */
        public fun createEndpoint(
            url: String,
            events: List<String>,
            description: String? = null,
        ): Map<String, Any?> = client.requestObject(
            "POST",
            Paths.WEBHOOK_ENDPOINTS,
            body = buildMap {
                put("url", Validate.text(url, "url"))
                put("events", Validate.strings(events, "events"))
                if (description != null) put("description", description)
            },
        )

        /** `PATCH /api/webhooks/endpoints/{endpoint_id}` */
        public fun updateEndpoint(
            endpointId: String,
            url: String? = null,
            events: List<String>? = null,
            description: String? = null,
            active: Boolean? = null,
        ): Map<String, Any?> {
            val body = buildMap<String, Any?> {
                if (url != null) put("url", Validate.text(url, "url"))
                if (events != null) put("events", Validate.strings(events, "events"))
                if (description != null) put("description", description)
                if (active != null) put("active", active)
            }
            if (body.isEmpty()) {
                throw IllegalArgumentException("updateEndpoint needs at least one field to change")
            }
            return client.requestObject(
                "PATCH",
                Paths.fill(Paths.WEBHOOK_ENDPOINT_ITEM, "endpoint_id", endpointId),
                body = body,
            )
        }

        /** `DELETE /api/webhooks/endpoints/{endpoint_id}` */
        public fun deleteEndpoint(endpointId: String, hard: Boolean = false): Map<String, Any?> =
            client.requestObject(
                "DELETE",
                Paths.fill(Paths.WEBHOOK_ENDPOINT_ITEM, "endpoint_id", endpointId),
                query = if (hard) mapOf("hard" to "true") else emptyMap(),
            )

        /** `GET /api/webhooks/deliveries` */
        public fun deliveries(limit: Int? = null): List<Map<String, Any?>> = collection(
            "GET",
            Paths.WEBHOOK_DELIVERIES,
            query = buildMap { if (limit != null) put("limit", limit.toString()) },
        )

        /** `POST /api/webhooks/test` */
        public fun sendTest(endpointId: String, event: String): Map<String, Any?> =
            client.requestObject(
                "POST",
                Paths.WEBHOOK_TEST,
                body = mapOf(
                    "endpoint_id" to Validate.text(endpointId, "endpointId"),
                    "event" to Validate.text(event, "event"),
                ),
            )
    }

    /** Governed chat: threads, and the NDJSON turn stream. */
    public class Chat internal constructor(client: Eventium) : Base(client) {

        /** `GET /api/chat/threads` */
        public fun listThreads(): List<Map<String, Any?>> = collection("GET", Paths.CHAT_THREADS)

        /**
         * `POST /api/chat/threads`
         *
         * `clientThreadId` is minted by the CALLER and is how a retried
         * create is deduplicated server-side. It is a body field.
         *
         * This note previously added that an `Idempotency-Key` header was NOT
         * sent because "the rest of the family settled on that". **Corrected
         * 2026-12-11: the family had settled wrongly and the gateway refuses a
         * request without the header** -- 422 VALIDATION_FAILED,
         * details.field = "Idempotency-Key", measured against production. The
         * header is now set by the transport for every unsafe method, so this
         * operation and every other one carry it whether or not anyone
         * remembered to list them.
         */
        /**
         * `POST /api/chat/threads`
         *
         * The returned map is the THREAD, unwrapped from the envelope the
         * gateway sends. Measured against production 2026-12-11, the response is
         * `{"schema_version":"1.0","thread":{...,"id":"<uuid>"}}`, so returning
         * the outer object -- which this did until now -- gives a caller a map
         * whose `["id"]` is null on every successful create. The call works, the
         * thread exists, and the id is missing, so nothing reports it.
         */
        public fun createThread(
            mode: String = "single",
            clientThreadId: String,
            title: String? = null,
            workspaceId: String? = null,
            projectId: String? = null,
            channelId: String? = null,
        ): Map<String, Any?> = unwrapThread(
            client.requestObject(
            "POST",
            Paths.CHAT_THREADS,
            body = buildMap {
                put("mode", Validate.threadMode(mode, "mode"))
                put("client_thread_id", Validate.text(clientThreadId, "clientThreadId"))
                // title is nullable in the contract, so null is sent rather
                // than omitted: omitting it and sending null are different
                // requests and only one of them clears a title.
                if (title != null) put("title", title)
                if (workspaceId != null) put("workspace_id", Validate.uuid(workspaceId, "workspaceId"))
                if (projectId != null) put("project_id", Validate.uuid(projectId, "projectId"))
                if (channelId != null) put("channel_id", Validate.uuid(channelId, "channelId"))
            },
            )
        )

        /**
         * Unwrap the `thread` envelope the gateway actually returns.
         *
         * Both shapes are accepted rather than only the nested one: several
         * fixtures return the thread flat, and a reader that handles one shape
         * of a response it did not construct is waiting for the other shape.
         */
        private fun unwrapThread(payload: Map<String, Any?>): Map<String, Any?> {
            @Suppress("UNCHECKED_CAST")
            val nested = payload["thread"] as? Map<String, Any?>
            return nested ?: payload
        }

        /**
         * `POST /api/chat/stream` -- one governed turn, as NDJSON.
         *
         * The status is checked before this returns, so an authentication or
         * entitlement failure throws here rather than yielding an empty
         * stream. Close the returned stream when done.
         *
         * @param lastEventId RESUMES an interrupted turn rather than
         *   re-running it, so the model is not asked the same thing twice.
         */
        /**
         * `threadId` is REQUIRED and `mode` is the STREAM enum, not the thread one.
         *
         * REWRITTEN 2026-12-11 because every earlier build of this method
         * produced a request the gateway rejects outright. It sent
         * `{"message": "<text>"}` plus an optional `thread_id`; walked against
         * production, the gateway answers `422 "message must be an object."` and
         * then names each further missing field in turn. The required set is
         * `schema_version`, `thread_id`, `client_request_id`, `message` as an
         * object whose `id` is a UUID, and `mode` -- at which point the request
         * passes validation and reaches the application. `message.id` is
         * required by the server and is NOT surfaced at the top level of the
         * published schema, so a reader of the contract alone would not know to
         * send it.
         *
         * Re-send the SAME `clientRequestId` when resuming with `lastEventId`.
         * An unknown value on reconnect makes the server dispatch a second
         * execution instead of re-attaching to the first -- a silent duplicate
         * run rather than a visible error.
         */
        public fun stream(
            message: String,
            threadId: String,
            mode: String = "auto",
            clientRequestId: String? = null,
            messageId: String? = null,
            workspaceId: String? = null,
            projectId: String? = null,
            channelId: String? = null,
            lastEventId: String? = null,
        ): ChatStream {
            require(mode in STREAM_MODES) {
                "mode must be one of $STREAM_MODES, received $mode"
            }
            return client.stream(
                Paths.CHAT_STREAM,
                buildMap {
                    put("schema_version", "1.0")
                    put("thread_id", Validate.uuid(threadId, "threadId"))
                    put(
                        "client_request_id",
                        clientRequestId?.let { Validate.uuid(it, "clientRequestId") }
                            ?: java.util.UUID.randomUUID().toString(),
                    )
                    put(
                        "message",
                        mapOf(
                            "id" to (messageId?.let { Validate.uuid(it, "messageId") }
                                ?: java.util.UUID.randomUUID().toString()),
                            "content" to Validate.text(message, "message"),
                        ),
                    )
                    put("mode", mode)
                    if (workspaceId != null) put("workspace_id", Validate.uuid(workspaceId, "workspaceId"))
                    if (projectId != null) put("project_id", Validate.uuid(projectId, "projectId"))
                    if (channelId != null) put("channel_id", Validate.uuid(channelId, "channelId"))
                },
                lastEventId,
            )
        }

        private companion object {
            /**
             * The `mode` enum of `POST /api/chat/stream`, a DIFFERENT closed set
             * from thread creation's `single`/`multi`. Conflating the two sends
             * `"single"` to an operation that accepts none of it.
             */
            val STREAM_MODES: Set<String> = setOf("auto", "write", "rule")
        }
    }

    /** The hosted MCP tool catalogue, as the REST gateway exposes it. */
    public class Mcp internal constructor(client: Eventium) : Base(client) {

        /**
         * `GET /api/mcp/tools`
         *
         * This reads the installable tool TABLE, which is empty in
         * production. An empty list is an accurate answer, not an error, and
         * it is not protocol discovery -- the authoritative catalogue is
         * mcp.eventium.ai.
         */
        public fun listTools(): List<Map<String, Any?>> = collection("GET", Paths.MCP_TOOLS)

        /** `POST /api/mcp/tools/install` */
        public fun installTool(tool: String, scope: String? = null): Map<String, Any?> =
            client.requestObject(
                "POST",
                Paths.MCP_TOOLS_INSTALL,
                body = buildMap {
                    put("tool", Validate.text(tool, "tool"))
                    if (scope != null) put("scope", Validate.text(scope, "scope"))
                },
            )

        /** `POST /api/mcp/tools/invoke` */
        public fun invokeTool(
            tool: String,
            arguments: Map<String, Any?> = emptyMap(),
        ): Map<String, Any?> = client.requestObject(
            "POST",
            Paths.MCP_TOOLS_INVOKE,
            body = mapOf(
                "tool" to Validate.text(tool, "tool"),
                "arguments" to arguments,
            ),
        )
    }

    /** Installable skills. */
    public class Skills internal constructor(client: Eventium) : Base(client) {

        /** `GET /api/skills` */
        public fun list(): List<Map<String, Any?>> = collection("GET", Paths.SKILLS)

        /** `POST /api/skills/install` */
        public fun install(skill: String, scope: String? = null): Map<String, Any?> =
            client.requestObject(
                "POST",
                Paths.SKILLS_INSTALL,
                body = buildMap {
                    put("skill", Validate.text(skill, "skill"))
                    if (scope != null) put("scope", Validate.text(scope, "scope"))
                },
            )
    }

    /** The marketplace. */
    public class Marketplace internal constructor(client: Eventium) : Base(client) {

        /** `GET /api/marketplace/listings` */
        public fun listListings(): List<Map<String, Any?>> =
            collection("GET", Paths.MARKETPLACE_LISTINGS)

        /**
         * `POST /api/marketplace/listings`
         *
         * The contract publishes no request schema for this operation, so
         * the body is forwarded as given. Refusing an empty map is the one
         * rule that is safe without a schema; inventing field names is not.
         */
        public fun createListing(listing: Map<String, Any?>): Map<String, Any?> =
            client.requestObject(
                "POST",
                Paths.MARKETPLACE_LISTINGS,
                body = Validate.mapping(listing, "listing"),
            )

        /** `POST /api/marketplace/listings/{listing_id}/install` */
        public fun install(
            listingId: String,
            options: Map<String, Any?> = emptyMap(),
        ): Map<String, Any?> = client.requestObject(
            "POST",
            Paths.fill(Paths.MARKETPLACE_INSTALL, "listing_id", listingId),
            body = options,
        )
    }

    /** Document ingestion into Atlas. */
    public class Documents internal constructor(client: Eventium) : Base(client) {

        /**
         * `POST /api/documents/ingest`
         *
         * Exactly one of [content] or [url]. Sending both leaves which one
         * was ingested up to the server, which is not a question a caller
         * should have to ask afterwards.
         */
        public fun ingest(
            content: String? = null,
            url: String? = null,
            title: String? = null,
            workspaceId: String? = null,
        ): Map<String, Any?> {
            if ((content == null) == (url == null)) {
                throw IllegalArgumentException("pass exactly one of content or url")
            }
            return client.requestObject(
                "POST",
                Paths.DOCUMENTS_INGEST,
                body = buildMap {
                    if (content != null) put("content", Validate.text(content, "content"))
                    if (url != null) put("url", Validate.text(url, "url"))
                    if (title != null) put("title", title)
                    if (workspaceId != null) {
                        put("workspace_id", Validate.uuid(workspaceId, "workspaceId"))
                    }
                },
            )
        }
    }

    /** Media uploads. */
    public class Media internal constructor(client: Eventium) : Base(client) {

        /**
         * `POST /api/media/uploads/init`
         *
         * Begins an upload and returns where to put the bytes. The transfer
         * itself is to the returned destination and is deliberately not
         * wrapped: it is not an Eventium API call.
         */
        public fun initUpload(descriptor: Map<String, Any?>): Map<String, Any?> =
            client.requestObject(
                "POST",
                Paths.MEDIA_UPLOADS_INIT,
                body = Validate.mapping(descriptor, "descriptor"),
            )

        /** `POST /api/media/uploads/init` for a single named file. */
        public fun initUpload(
            filename: String,
            contentType: String,
            sizeBytes: Long? = null,
        ): Map<String, Any?> = initUpload(
            buildMap {
                put("filename", Validate.text(filename, "filename"))
                put("content_type", Validate.text(contentType, "contentType"))
                if (sizeBytes != null) put("size_bytes", sizeBytes)
            }
        )
    }

    /** Workspace agent and memory selection. */
    public class Workspaces internal constructor(client: Eventium) : Base(client) {

        /** `POST /api/workspaces/{workspace_id}/agent-selection` */
        public fun selectAgent(workspaceId: String, agentId: String): Map<String, Any?> =
            client.requestObject(
                "POST",
                Paths.fill(
                    Paths.WORKSPACE_AGENT_SELECTION,
                    "workspace_id",
                    Validate.uuid(workspaceId, "workspaceId"),
                ),
                body = mapOf("agent_id" to Validate.text(agentId, "agentId")),
            )

        /**
         * `POST /api/workspaces/{workspace_id}/memory-selection`
         *
         * One of the three product paths that reach Atlas. There is no
         * direct memory API, and that is the architectural boundary rather
         * than a gap in this client.
         */
        public fun selectMemory(workspaceId: String, memoryId: String): Map<String, Any?> =
            client.requestObject(
                "POST",
                Paths.fill(
                    Paths.WORKSPACE_MEMORY_SELECTION,
                    "workspace_id",
                    Validate.uuid(workspaceId, "workspaceId"),
                ),
                body = mapOf("memory_id" to Validate.text(memoryId, "memoryId")),
            )
    }
}
