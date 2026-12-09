package ai.eventium.sdk

/**
 * One `eventium.chat.event.v1` record from a streamed chat response.
 *
 * [type] is a plain string rather than an enum: a future gateway release may
 * add a type, and an enum would turn that into an exception in a client that
 * is otherwise working. [TYPES] lists the ones the contract defines today,
 * for callers that want to check.
 *
 * [raw] holds the whole decoded event, so a field this release does not name
 * stays reachable rather than being dropped.
 */
public class ChatEvent internal constructor(
    /** The whole decoded event, deeply immutable. */
    public val raw: Map<String, Any?>,
) {

    public companion object {
        /** The event types the contract defines. */
        public val TYPES: Set<String> = setOf(
            "request.accepted",
            "atlas.evidence",
            "atlas.no_evidence",
            "atlas.write.acknowledged",
            "response.delta",
            "done",
            "error",
            "request.cancelled",
            "approval.required",
            "approval.decision_reserved",
            "approval.decision_recorded",
            "approval.approved",
            "approval.rejected",
            "approval.abandoned",
        )

        /** Types that end a stream. `done` is the only success terminal. */
        public val TERMINAL: Set<String> = setOf("done", "error", "request.cancelled")

        /** Build an event from a decoded NDJSON line. */
        internal fun from(raw: Map<String, Any?>): ChatEvent = ChatEvent(Json.immutableMap(raw))
    }

    public val schemaVersion: String? get() = Json.string(raw, "schema_version")

    /** The event id. Hand the newest one back as `Last-Event-ID` to resume. */
    public val eventId: String? get() = Json.string(raw, "event_id")

    public val requestId: String? get() = Json.string(raw, "request_id")

    public val sequence: Long? get() = Json.integer(raw, "sequence")

    /** The event type, e.g. `response.delta`. */
    public val type: String? get() = Json.string(raw, "type")

    /** The event's `data` object, or an empty map. */
    public val data: Map<String, Any?> get() = Json.obj(raw, "data")

    public val occurredAt: String? get() = Json.string(raw, "occurred_at")

    /** Whether this event ends the stream. */
    public val isTerminal: Boolean get() = type in TERMINAL

    /**
     * The incremental text of a `response.delta` event, else `""`.
     *
     * The text lives under `data`, not at the top level -- `data.delta`,
     * then `data.text`, then `data.content`, the same precedence as every
     * other official SDK. Reading a top-level `text` returns empty for every
     * event, which looks like a model that said nothing.
     *
     * Returns an empty string rather than null so that concatenating a whole
     * stream is a plain loop.
     */
    public val text: String
        get() {
            if (type != "response.delta") return ""
            val payload = data
            for (key in listOf("delta", "text", "content")) {
                Json.string(payload, key)?.let { return it }
            }
            return ""
        }

    override fun toString(): String =
        "ChatEvent(type=${type ?: "?"}, sequence=${sequence ?: "?"}, eventId=${eventId ?: "?"})"
}
