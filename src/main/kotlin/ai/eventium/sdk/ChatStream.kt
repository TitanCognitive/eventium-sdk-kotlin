package ai.eventium.sdk

import java.io.BufferedReader
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

/**
 * An NDJSON stream of chat events.
 *
 * `POST /api/chat/stream` answers `application/x-ndjson`: one
 * `eventium.chat.event.v1` object per line, in `sequence` order, ending with
 * a `done` event. It is **not** Server-Sent Events, so there is no `data:`
 * prefix and no SSE framing -- a client written against SSE reads the whole
 * body as one unparseable blob.
 *
 * Two properties of this transport shape the design:
 *
 * - The HTTP status is 200 before the first event exists, so a failure
 *   arrives *inside* the stream as an `error` event. A client that only
 *   checks the status reports a failed turn as a success with no content.
 * - The gateway accepts `Last-Event-ID`, so an interrupted stream can be
 *   RESUMED instead of re-running the whole turn. [lastEventId] is what you
 *   hand back.
 *
 * Use it with [use], so the connection is released even when you stop
 * reading early -- which is also how a turn is cancelled from the client
 * side:
 *
 * ```
 * client.chat.stream("What is project Helios?").use { stream ->
 *     for (event in stream.events()) {
 *         print(event.text)
 *         if (enough) break        // cancels; the body is closed on exit
 *     }
 *     println(stream.completed)
 * }
 * ```
 *
 * Not thread-safe, and single-pass: it reads a live socket, so it can be
 * iterated once.
 */
public class ChatStream internal constructor(
    body: InputStream,
    private val strictSequence: Boolean = true,
) : AutoCloseable {

    private val reader: BufferedReader =
        BufferedReader(InputStreamReader(body, StandardCharsets.UTF_8))

    private var iterated = false
    private var closed = false
    private var lastSequence: Long? = null
    private var sawTerminal = false

    /** The newest `event_id` seen; pass it back to resume. */
    public var lastEventId: String? = null
        private set

    /** The gateway's request id for this turn. */
    public var requestId: String? = null
        private set

    /**
     * Whether a terminal event was observed.
     *
     * `false` after an early `break`, which is the honest reading of a
     * partial answer: it was not finished, it was stopped.
     */
    public val completed: Boolean get() = sawTerminal

    /**
     * The events, as a single-pass [Sequence].
     *
     * The truncation check fires when the sequence is drained to its end, so
     * a caller who breaks out early is not told their turn was truncated --
     * they already know they stopped it.
     */
    public fun events(): Sequence<ChatEvent> {
        check(!iterated) { "a ChatStream reads a live connection and can be iterated once" }
        iterated = true
        return sequence {
            while (true) {
                val event = readNext() ?: break
                yield(event)
            }
            assertComplete()
        }
    }

    /** Consume the stream and return the concatenated assistant text. */
    public fun text(): String = events().joinToString("") { it.text }

    /** Consume the stream and collect every event. */
    public fun collect(): List<ChatEvent> = events().toList()

    override fun close() {
        if (closed) return
        closed = true
        try {
            reader.close()
        } catch (ignored: IOException) {
            // The body may already be closed or errored. Throwing here would
            // replace a real failure with a cleanup one.
        }
    }

    private fun readNext(): ChatEvent? {
        while (true) {
            val line = try {
                reader.readLine()
            } catch (e: IOException) {
                throw StreamException(
                    "chat stream failed while reading: ${e.message}",
                    lastEventId.orEmpty(),
                    e,
                )
            } ?: return null

            val text = line.trim()
            // A blank line is a heartbeat, not an end.
            if (text.isEmpty()) continue

            val payload = try {
                Json.parseObject(text)
            } catch (e: Json.JsonException) {
                throw ApiResponseException(
                    "chat stream produced a line that is not a JSON object: ${e.message}",
                    text.take(500),
                )
            }
            val event = ChatEvent.from(payload)
            observe(event)
            return event
        }
    }

    private fun observe(event: ChatEvent) {
        event.eventId?.let { lastEventId = it }
        if (requestId == null) event.requestId?.let { requestId = it }

        event.sequence?.let { sequence ->
            val previous = lastSequence
            if (strictSequence && previous != null && sequence <= previous) {
                throw StreamException(
                    "chat stream events arrived out of order: sequence $sequence " +
                        "followed $previous",
                    lastEventId.orEmpty(),
                )
            }
            lastSequence = sequence
        }

        if (event.isTerminal) sawTerminal = true

        if (event.type == "error") {
            // An error event inside a 200. The transport succeeded; the turn
            // did not, and that distinction is the whole reason this type
            // exists separately from ApiStatusException.
            val data = event.data
            throw StreamException(
                Json.string(data, "message") ?: "chat stream reported an error",
                lastEventId.orEmpty(),
            )
        }
    }

    private fun assertComplete() {
        if (sawTerminal) return
        throw StreamException(
            "chat stream ended without a terminal event; the turn did not finish. " +
                "Resume with lastEventId=${lastEventId ?: "(none)"} -- it continues the " +
                "turn rather than re-running it.",
            lastEventId.orEmpty(),
        )
    }
}
