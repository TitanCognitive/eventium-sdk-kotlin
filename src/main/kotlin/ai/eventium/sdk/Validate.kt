package ai.eventium.sdk

import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Client-side validation, kept to what is cheap and certain.
 *
 * A required argument that is empty, an enum the contract closes, a path
 * segment that would change which resource is addressed. Anything the server
 * decides -- entitlement, quota, whether a workspace exists -- is left to the
 * server, because a client that guesses at those will eventually refuse a
 * call the server would have allowed.
 *
 * Failures are [IllegalArgumentException], thrown before a request is sent:
 * an empty required field is always the caller's bug, and a round trip to
 * learn that wastes a request and, on a rate-limited key, part of a budget.
 */
internal object Validate {

    fun text(value: String?, name: String): String {
        if (value == null) throw IllegalArgumentException("$name is required")
        val trimmed = value.trim()
        if (trimmed.isEmpty()) throw IllegalArgumentException("$name must not be empty")
        return trimmed
    }

    fun uuid(value: String?, name: String): String {
        val trimmed = text(value, name)
        try {
            UUID.fromString(trimmed)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("$name must be a UUID, received \"$trimmed\"")
        }
        return trimmed
    }

    /**
     * Percent-encode one path segment.
     *
     * Hand-rolled rather than `URLEncoder`, which does *form* encoding: it
     * turns a space into `+`, which is wrong inside a path, and leaves `/`
     * alone, which is the whole point of escaping here.
     */
    fun pathSegment(value: String?, name: String): String {
        val trimmed = text(value, name)
        val out = StringBuilder()
        for (byte in trimmed.toByteArray(StandardCharsets.UTF_8)) {
            val c = byte.toInt() and 0xFF
            val unreserved = (c >= 'A'.code && c <= 'Z'.code) ||
                (c >= 'a'.code && c <= 'z'.code) ||
                (c >= '0'.code && c <= '9'.code) ||
                c == '-'.code || c == '.'.code || c == '_'.code || c == '~'.code
            if (unreserved) out.append(c.toChar()) else out.append('%').append("%02X".format(c))
        }
        return out.toString()
    }

    fun strings(values: List<String>?, name: String): List<String> =
        values?.mapIndexed { i, v -> text(v, "$name[$i]") } ?: emptyList()

    /**
     * A non-empty map, forwarded unchanged.
     *
     * Used where the contract publishes no request schema. Refusing an empty
     * body is the one rule that is safe to apply without one; inventing field
     * names is not.
     */
    fun mapping(value: Map<String, Any?>?, name: String): Map<String, Any?> {
        if (value.isNullOrEmpty()) throw IllegalArgumentException("$name must be a non-empty map")
        return Json.immutableMap(value)
    }

    /** Thread modes the contract closes to exactly these two values. */
    val THREAD_MODES: Set<String> = setOf("single", "multi")

    fun threadMode(value: String?, name: String): String {
        val trimmed = text(value, name)
        if (trimmed !in THREAD_MODES) {
            throw IllegalArgumentException(
                "$name must be one of ${THREAD_MODES.sorted().joinToString(", ")}, received \"$trimmed\""
            )
        }
        return trimmed
    }
}
