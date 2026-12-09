package ai.eventium.sdk

/**
 * A minimal, dependency-free JSON reader and writer.
 *
 * **Why this exists rather than a dependency.** An SDK is a library: it does
 * not get to choose the host application's JSON stack. Shipping Jackson,
 * Gson or kotlinx.serialization would hand every user a version constraint
 * they did not ask for, for a contract whose shapes are small and known.
 *
 * **What it deliberately is not.** Not a general-purpose mapper: no
 * reflection, no annotations, no data-class binding. Typed models are built
 * by hand from the [Map] this returns, which keeps the mapping visible at
 * the point where the contract is interpreted.
 *
 * Parsing is bounded. A JSON parser reached by network input is
 * security-sensitive, so nesting is capped at [MAX_DEPTH]: without a cap,
 * `[[[[...]]]]` is a stack overflow triggered by a response. Values map to
 * `Map<String, Any?>`, `List<Any?>`, [String], [Double], [Long], [Boolean]
 * and null.
 */
internal object Json {

    /** Maximum nesting depth accepted while parsing. */
    const val MAX_DEPTH: Int = 64

    /** Thrown for input that is not well-formed JSON. */
    class JsonException(message: String) : RuntimeException(message)

    // -- reading --------------------------------------------------------

    /** Parse a complete JSON document. */
    fun parse(text: String?): Any? {
        if (text == null) throw JsonException("no JSON to parse")
        val parser = Parser(text)
        parser.skipWhitespace()
        val value = parser.readValue(0)
        parser.skipWhitespace()
        if (!parser.atEnd()) throw JsonException("trailing content at offset ${parser.index}")
        return value
    }

    /**
     * Parse a document that must be an object.
     *
     * @throws JsonException when the top level is an array, a scalar or malformed
     */
    @Suppress("UNCHECKED_CAST")
    fun parseObject(text: String?): Map<String, Any?> {
        val value = parse(text)
        if (value !is Map<*, *>) {
            throw JsonException(
                "expected a JSON object, received " +
                    (if (value == null) "null" else value::class.simpleName)
            )
        }
        return value as Map<String, Any?>
    }

    /**
     * The value as a JSON object, or null when it is anything else.
     *
     * The cast is unchecked because generics are erased: at runtime this can
     * confirm Map but not Map<String, Any?>. It is sound here because the
     * parser only ever builds LinkedHashMap<String, Any?>, and doing it once
     * beside that reason is better than an unchecked cast at every call site.
     */
    @Suppress("UNCHECKED_CAST")
    fun asObject(value: Any?): Map<String, Any?>? =
        if (value is Map<*, *>) value as Map<String, Any?> else null

    private class Parser(private val source: String) {
        var index: Int = 0

        fun atEnd(): Boolean = index >= source.length

        fun skipWhitespace() {
            while (index < source.length) {
                when (source[index]) {
                    ' ', '\t', '\n', '\r' -> index++
                    else -> return
                }
            }
        }

        private fun peek(): Char {
            if (atEnd()) throw JsonException("unexpected end of input")
            return source[index]
        }

        private fun expect(expected: Char) {
            if (atEnd() || source[index] != expected) {
                throw JsonException("expected '$expected' at offset $index")
            }
            index++
        }

        fun readValue(depth: Int): Any? {
            if (depth > MAX_DEPTH) {
                throw JsonException("JSON nested deeper than $MAX_DEPTH levels")
            }
            skipWhitespace()
            return when (peek()) {
                '{' -> readObject(depth)
                '[' -> readArray(depth)
                '"' -> readString()
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                'n' -> readLiteral("null", null)
                else -> readNumber()
            }
        }

        private fun readObject(depth: Int): Map<String, Any?> {
            expect('{')
            // Insertion order is preserved: a round-tripped document that
            // reorders its keys is needlessly hard to diff against the wire.
            val out = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (!atEnd() && peek() == '}') {
                index++
                return out
            }
            while (true) {
                skipWhitespace()
                val key = readString()
                skipWhitespace()
                expect(':')
                out[key] = readValue(depth + 1)
                skipWhitespace()
                when (peek()) {
                    ',' -> index++
                    '}' -> {
                        index++
                        return out
                    }
                    else -> throw JsonException("expected ',' or '}' at offset $index")
                }
            }
        }

        private fun readArray(depth: Int): List<Any?> {
            expect('[')
            val out = ArrayList<Any?>()
            skipWhitespace()
            if (!atEnd() && peek() == ']') {
                index++
                return out
            }
            while (true) {
                out.add(readValue(depth + 1))
                skipWhitespace()
                when (peek()) {
                    ',' -> index++
                    ']' -> {
                        index++
                        return out
                    }
                    else -> throw JsonException("expected ',' or ']' at offset $index")
                }
            }
        }

        private fun readString(): String {
            expect('"')
            val out = StringBuilder()
            while (true) {
                if (atEnd()) throw JsonException("unterminated string")
                when (val c = source[index++]) {
                    '"' -> return out.toString()
                    '\\' -> {
                        if (atEnd()) throw JsonException("unterminated escape")
                        when (val escape = source[index++]) {
                            '"' -> out.append('"')
                            '\\' -> out.append('\\')
                            '/' -> out.append('/')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (index + 4 > source.length) {
                                    throw JsonException("truncated unicode escape")
                                }
                                val hex = source.substring(index, index + 4)
                                index += 4
                                out.append(
                                    hex.toIntOrNull(16)?.toChar()
                                        ?: throw JsonException("bad unicode escape \\u$hex")
                                )
                            }
                            else -> throw JsonException("unknown escape \\$escape")
                        }
                    }
                    else -> out.append(c)
                }
            }
        }

        private fun readLiteral(literal: String, value: Any?): Any? {
            if (!source.startsWith(literal, index)) {
                throw JsonException("expected $literal at offset $index")
            }
            index += literal.length
            return value
        }

        private fun readNumber(): Any {
            val start = index
            if (!atEnd() && source[index] == '-') index++
            while (!atEnd() && (source[index].isDigit() || source[index] in ".eE+-")) index++
            val text = source.substring(start, index)
            if (text.isEmpty()) throw JsonException("expected a value at offset $start")
            // An integral literal stays a Long. Returning 1.0 for `1` makes an
            // id render as "1.0" in every log line that touches it.
            if (text.none { it == '.' || it == 'e' || it == 'E' }) {
                text.toLongOrNull()?.let { return it }
            }
            return text.toDoubleOrNull() ?: throw JsonException("bad number '$text' at offset $start")
        }
    }

    // -- writing --------------------------------------------------------

    /** Serialise a value built from maps, lists, strings, numbers and booleans. */
    fun write(value: Any?): String = StringBuilder().also { writeTo(it, value, 0) }.toString()

    private fun writeTo(out: StringBuilder, value: Any?, depth: Int) {
        if (depth > MAX_DEPTH) throw JsonException("value nested deeper than $MAX_DEPTH levels")
        when (value) {
            null -> out.append("null")
            is String -> writeString(out, value)
            is Boolean -> out.append(if (value) "true" else "false")
            is Double -> {
                if (!value.isFinite()) {
                    // NaN and Infinity are not JSON. Emitting them produces a
                    // document the receiver cannot parse, which surfaces as a
                    // confusing error far from here.
                    throw JsonException("$value cannot be represented in JSON")
                }
                out.append(if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString())
            }
            is Float -> writeTo(out, value.toDouble(), depth)
            is Number -> out.append(value.toString())
            is Map<*, *> -> {
                out.append('{')
                var first = true
                for ((key, item) in value) {
                    if (!first) out.append(',')
                    first = false
                    writeString(out, key.toString())
                    out.append(':')
                    writeTo(out, item, depth + 1)
                }
                out.append('}')
            }
            is Iterable<*> -> {
                out.append('[')
                var first = true
                for (item in value) {
                    if (!first) out.append(',')
                    first = false
                    writeTo(out, item, depth + 1)
                }
                out.append(']')
            }
            else -> writeString(out, value.toString())
        }
    }

    private fun writeString(out: StringBuilder, text: String) {
        out.append('"')
        for (c in text) {
            when {
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                c == '\n' -> out.append("\\n")
                c == '\r' -> out.append("\\r")
                c == '\t' -> out.append("\\t")
                c < ' ' -> out.append("\\u%04x".format(c.code))
                else -> out.append(c)
            }
        }
        out.append('"')
    }

    // -- typed reads ----------------------------------------------------

    /** A string field, or null when absent or of another type. */
    fun string(source: Map<String, Any?>?, key: String): String? = source?.get(key) as? String

    /** A boolean field, or null when absent or of another type. */
    fun bool(source: Map<String, Any?>?, key: String): Boolean? = source?.get(key) as? Boolean

    /** An integral field, or null. Accepts a Double that is exactly integral. */
    fun integer(source: Map<String, Any?>?, key: String): Long? =
        when (val value = source?.get(key)) {
            is Long -> value
            is Int -> value.toLong()
            is Double -> if (value == value.toLong().toDouble()) value.toLong() else null
            else -> null
        }

    /** An object field, or an empty map. */
    @Suppress("UNCHECKED_CAST")
    fun obj(source: Map<String, Any?>?, key: String): Map<String, Any?> =
        (source?.get(key) as? Map<String, Any?>) ?: emptyMap()

    /** A list field, or an empty list. */
    fun list(source: Map<String, Any?>?, key: String): List<Any?> =
        (source?.get(key) as? List<Any?>) ?: emptyList()

    /**
     * A deeply immutable copy.
     *
     * Kotlin's `Map.toMap()` is a shallow copy and, unlike `Map.copyOf`,
     * tolerates null values -- which matters because the contract declares
     * nullable fields such as a thread's `title`. The Java SDK hit exactly
     * this: `Map.copyOf` rejects null elements, and five sites would have
     * thrown on the first null the gateway sent.
     */
    @Suppress("UNCHECKED_CAST")
    fun immutable(value: Any?): Any? = when (value) {
        is Map<*, *> -> LinkedHashMap<String, Any?>(value.size).apply {
            for ((k, v) in value) put(k.toString(), immutable(v))
        }.let { java.util.Collections.unmodifiableMap(it) }
        is List<*> -> java.util.Collections.unmodifiableList(value.map { immutable(it) })
        else -> value
    }

    /** A deeply immutable copy of an object. */
    @Suppress("UNCHECKED_CAST")
    fun immutableMap(value: Map<String, Any?>?): Map<String, Any?> =
        if (value == null) emptyMap() else immutable(value) as Map<String, Any?>
}
