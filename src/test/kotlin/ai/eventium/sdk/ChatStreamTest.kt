package ai.eventium.sdk

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets

/**
 * NDJSON chat streaming, and the failures that arrive inside a 200.
 *
 * The HTTP status is sent before the first token exists. A client that
 * checks only the status reports a failed turn as a success with no content
 * -- no error and no answer, which is the worst of both.
 */
class ChatStreamTest {

    private fun streamOf(vararg lines: String, strict: Boolean = true): ChatStream =
        ChatStream(
            ByteArrayInputStream(
                lines.joinToString("\n", postfix = "\n").toByteArray(StandardCharsets.UTF_8)
            ),
            strict,
        )

    @Test
    fun `a complete turn streams and reports completed`() {
        val stream = streamOf(
            """{"type":"response.delta","data":{"delta":"Hel"},"sequence":1,"event_id":"e1"}""",
            """{"type":"response.delta","data":{"delta":"lo"},"sequence":2,"event_id":"e2"}""",
            """{"type":"done","sequence":3,"event_id":"e3"}""",
        )
        assertEquals("Hello", stream.text())
        assertTrue(stream.completed)
        assertEquals("e3", stream.lastEventId)
    }

    @Test
    fun `the text lives under data not at the top level`() {
        // Every SDK in this family got this wrong at least once. A top-level
        // `text` yields "" for every event, which looks like a model that
        // said nothing rather than like a client reading the wrong field.
        val topLevel = ChatEvent(mapOf("type" to "response.delta", "text" to "wrong"))
        assertEquals("", topLevel.text, "a top-level text must not be read as the payload")

        val nested = ChatEvent(mapOf("type" to "response.delta", "data" to mapOf("text" to "right")))
        assertEquals("right", nested.text)
    }

    @Test
    fun `the delta text content precedence is fixed`() {
        val all = ChatEvent(
            mapOf(
                "type" to "response.delta",
                "data" to mapOf("content" to "c", "text" to "t", "delta" to "d"),
            )
        )
        assertEquals("d", all.text, "delta wins")

        val noDelta = ChatEvent(
            mapOf("type" to "response.delta", "data" to mapOf("content" to "c", "text" to "t"))
        )
        assertEquals("t", noDelta.text, "then text")

        val onlyContent = ChatEvent(
            mapOf("type" to "response.delta", "data" to mapOf("content" to "c"))
        )
        assertEquals("c", onlyContent.text, "then content")
    }

    @Test
    fun `only a response delta carries text`() {
        val done = ChatEvent(mapOf("type" to "done", "data" to mapOf("delta" to "x")))
        assertEquals("", done.text)
    }

    @Test
    fun `a turn that stops early is an error not an end`() {
        // No done event. A 200 is not a completed turn, and reporting this as
        // a clean end is how a truncated reply gets stored as a complete one.
        val stream = streamOf(
            """{"type":"response.delta","data":{"delta":"par"},"sequence":1,"event_id":"e1"}""",
        )
        val failure = assertThrows<StreamException> { stream.text() }

        assertTrue("terminal" in failure.message)
        assertFalse(stream.completed)
        assertEquals("e1", failure.lastEventId, "the resume point must survive the failure")
        assertTrue(
            "re-running" in failure.message,
            "the message must say resuming continues rather than repeats the turn",
        )
    }

    @Test
    fun `an error event inside a 200 is an error`() {
        val stream = streamOf(
            """{"type":"response.delta","data":{"delta":"x"},"sequence":1}""",
            """{"type":"error","data":{"message":"the model refused"},"sequence":2}""",
        )
        var seen = 0
        val failure = assertThrows<StreamException> {
            for (event in stream.events()) seen++
        }
        assertEquals("the model refused", failure.message, "the server's own message must survive")
        assertEquals(1, seen, "events before the error are delivered")
    }

    @Test
    fun `events out of order are refused`() {
        // Sequence is monotonic. Accepting a regression would mean silently
        // assembling an answer in the wrong order.
        val stream = streamOf(
            """{"type":"response.delta","data":{"delta":"a"},"sequence":2}""",
            """{"type":"response.delta","data":{"delta":"b"},"sequence":1}""",
        )
        val failure = assertThrows<StreamException> { stream.text() }
        assertTrue("out of order" in failure.message)
    }

    @Test
    fun `a blank line is a heartbeat not an end`() {
        val stream = streamOf(
            """{"type":"response.delta","data":{"delta":"a"},"sequence":1}""",
            "",
            """{"type":"done","sequence":2}""",
        )
        assertEquals("a", stream.text())
        assertTrue(stream.completed)
    }

    @Test
    fun `a line that is not a json object is reported with its text`() {
        val stream = streamOf("not json at all")
        val failure = assertThrows<ApiResponseException> { stream.text() }
        assertEquals("not json at all", failure.body, "the offending line must be visible")
    }

    @Test
    fun `terminal events are exactly three`() {
        assertEquals(setOf("done", "error", "request.cancelled"), ChatEvent.TERMINAL)
        assertTrue(ChatEvent(mapOf("type" to "request.cancelled")).isTerminal)
        assertFalse(ChatEvent(mapOf("type" to "atlas.evidence")).isTerminal)
    }

    @Test
    fun `a cancelled turn is terminal but is not a completed answer`() {
        val stream = streamOf(
            """{"type":"response.delta","data":{"delta":"a"},"sequence":1}""",
            """{"type":"request.cancelled","sequence":2}""",
        )
        assertEquals("a", stream.text())
        // completed() means "a terminal event arrived", not "the answer is
        // good". The type is what distinguishes them, which is why the raw
        // event stays reachable.
        assertTrue(stream.completed)
    }

    @Test
    fun `a stream can only be iterated once`() {
        val stream = streamOf("""{"type":"done","sequence":1}""")
        stream.collect()
        assertThrows<IllegalStateException> { stream.events().toList() }
    }

    @Test
    fun `an early break does not report a truncated turn`() {
        // The caller stopped it. Telling them their turn was truncated would
        // be reporting their own decision back to them as a failure.
        val stream = streamOf(
            """{"type":"response.delta","data":{"delta":"a"},"sequence":1}""",
            """{"type":"response.delta","data":{"delta":"b"},"sequence":2}""",
        )
        var first: String? = null
        for (event in stream.events()) {
            first = event.text
            break
        }
        assertEquals("a", first)
        assertFalse(stream.completed, "it was stopped, not finished")
    }

    @Test
    fun `an unknown event type does not break the stream`() {
        // A future gateway release may add a type. An enum would turn that
        // into an exception in a client that is otherwise working.
        val stream = streamOf(
            """{"type":"atlas.something.new","data":{},"sequence":1}""",
            """{"type":"done","sequence":2}""",
        )
        assertEquals(2, stream.collect().size)
        assertTrue(stream.completed)
    }

    @Test
    fun `a raw field this release does not name stays reachable`() {
        val event = ChatEvent(mapOf("type" to "done", "unmapped_field" to "kept"))
        assertEquals("kept", event.raw["unmapped_field"])
    }
}
