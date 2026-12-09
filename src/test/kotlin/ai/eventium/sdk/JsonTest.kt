package ai.eventium.sdk

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** The hand-written JSON codec, including the bounds that make it safe on network input. */
class JsonTest {

    @Test
    fun `an integral literal stays integral`() {
        // Returning 1.0 for `1` makes an id render as "1.0" in every log line
        // that touches it, and in a path it becomes a different resource.
        assertEquals(1L, Json.parse("1"))
        assertEquals(-42L, Json.parse("-42"))
        assertEquals(1.5, Json.parse("1.5"))
        assertEquals(1000.0, Json.parse("1e3"))
    }

    @Test
    fun `nesting is bounded`() {
        // Without a cap, [[[[...]]]] is a stack overflow triggered by a
        // RESPONSE, which in a server is a crash someone else can cause.
        val deep = "[".repeat(Json.MAX_DEPTH + 5) + "]".repeat(Json.MAX_DEPTH + 5)
        val failure = assertThrows<Json.JsonException> { Json.parse(deep) }
        assertTrue("deeper than" in failure.message.orEmpty())
    }

    @Test
    fun `nesting just within the bound is accepted`() {
        // The guard must not be so tight that a legitimate document fails.
        val ok = "[".repeat(Json.MAX_DEPTH - 1) + "]".repeat(Json.MAX_DEPTH - 1)
        assertTrue(Json.parse(ok) is List<*>)
    }

    @Test
    fun `trailing content is refused`() {
        assertThrows<Json.JsonException> { Json.parse("""{"a":1} junk""") }
    }

    @Test
    fun `escapes round trip`() {
        val original = mapOf("quote" to "a\"b", "newline" to "a\nb", "tab" to "a\tb", "slash" to "a\\b")
        assertEquals(original, Json.parseObject(Json.write(original)))
    }

    @Test
    fun `a unicode escape is decoded`() {
        assertEquals("é", Json.string(Json.parseObject("""{"a":"é"}"""), "a"))
    }

    @Test
    fun `a control character is escaped on the way out`() {
        assertTrue("\\u0001" in Json.write(mapOf("a" to "\u0001")))
    }

    @Test
    fun `nan and infinity are refused rather than emitted`() {
        // Neither is JSON. Emitting one produces a document the receiver
        // cannot parse, surfacing as a confusing error far from here.
        assertThrows<Json.JsonException> { Json.write(mapOf("a" to Double.NaN)) }
        assertThrows<Json.JsonException> { Json.write(mapOf("a" to Double.POSITIVE_INFINITY)) }
    }

    @Test
    fun `typed reads do not throw on the wrong type`() {
        val source = mapOf("s" to 1L, "b" to "yes", "n" to "x", "o" to 5L, "l" to 7L)
        assertNull(Json.string(source, "s"))
        assertNull(Json.bool(source, "b"))
        assertNull(Json.integer(source, "n"))
        assertEquals(emptyMap<String, Any?>(), Json.obj(source, "o"))
        assertEquals(emptyList<Any?>(), Json.list(source, "l"))
    }

    @Test
    fun `an integral double reads as an integer`() {
        assertEquals(3L, Json.integer(mapOf("a" to 3.0), "a"))
        assertNull(Json.integer(mapOf("a" to 3.5), "a"), "3.5 is not an integer")
    }

    @Test
    fun `immutable tolerates nulls where copyOf would not`() {
        // Map.copyOf REJECTS null elements, and `"title": null` is in the
        // thread schema. The Java SDK would have thrown on the first null
        // the gateway sent, at five sites.
        val withNull = mapOf("title" to null, "nested" to mapOf("also" to null))
        val copy = Json.immutableMap(withNull)
        assertNull(copy["title"])
        assertEquals(withNull, copy)
    }

    @Test
    fun `immutable really is immutable at depth`() {
        val copy = Json.immutableMap(mapOf("a" to mutableMapOf("b" to 1)))
        @Suppress("UNCHECKED_CAST")
        val inner = copy["a"] as Map<String, Any?>
        assertThrows<UnsupportedOperationException> { (inner as MutableMap<String, Any?>)["b"] = 2 }
    }

    @Test
    fun `key order is preserved`() {
        // A round-tripped document that reorders its keys is needlessly hard
        // to diff against the wire.
        assertEquals("""{"z":1,"a":2,"m":3}""", Json.write(linkedMapOf("z" to 1L, "a" to 2L, "m" to 3L)))
    }

    @Test
    fun `an empty object and array parse`() {
        assertEquals(emptyMap<String, Any?>(), Json.parseObject("{}"))
        assertEquals(emptyList<Any?>(), Json.parse("[]"))
    }

    @Test
    fun `an array at the top level is refused by parseObject`() {
        val failure = assertThrows<Json.JsonException> { Json.parseObject("[]") }
        assertTrue("expected a JSON object" in failure.message.orEmpty())
    }

    @Test
    fun `asObject returns null rather than throwing`() {
        assertNull(Json.asObject(listOf(1, 2)))
        assertNull(Json.asObject(null))
        assertEquals(emptyMap<String, Any?>(), Json.asObject(emptyMap<String, Any?>()))
    }
}
