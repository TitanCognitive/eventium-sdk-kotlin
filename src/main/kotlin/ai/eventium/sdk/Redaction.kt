package ai.eventium.sdk

/**
 * Secret redaction for logs, `toString()` and exception text.
 *
 * A secret is redacted **by where it appears**, not by trying to recognise
 * it: an allow-list of header and body field names is a fixed, auditable set,
 * whereas a pattern that tries to spot "things that look like keys" fails
 * open the first time a format changes.
 *
 * The name lists are deliberately identical to the Python SDK's, and a test
 * parses them out of the Python source rather than copying them, so a value
 * redacted in one language and not another cannot happen quietly.
 */
internal object Redaction {

    const val REDACTED: String = "[REDACTED]"

    /** Header names whose value is a credential. Compared lower-case. */
    val SECRET_HEADERS: Set<String> = setOf(
        "authorization",
        "x-api-key",
        "x-sandbox-secret",
        "cookie",
        "set-cookie",
        "x-csrf-token",
        "proxy-authorization",
    )

    /** Body keys whose value is a credential or a bearer-equivalent. */
    val SECRET_BODY_KEYS: Set<String> = setOf(
        "key",
        "api_key",
        "apikey",
        "secret",
        "client_secret",
        "signing_secret",
        "password",
        "new_password",
        "token",
        "access_token",
        "refresh_token",
        "id_token",
        "authorization",
        "session",
    )

    private const val MAX_DEPTH = 6

    /**
     * Render a known credential as a short, non-reusable fingerprint.
     *
     * `evk_live_abcdef...` becomes `evk_...[redacted, len=24]`. The length is
     * kept because "the key I configured is 0 characters long" is the single
     * most common cause of a 401, and it cannot be read off a fully blanked
     * value.
     */
    fun mask(value: Any?): String {
        if (value == null) return REDACTED
        val text = value.toString()
        if (text.isEmpty()) return "[empty]"
        val keep = 4
        return if (text.length > keep) {
            text.substring(0, keep) + "...[redacted, len=" + text.length + "]"
        } else {
            "[redacted, len=" + text.length + "]"
        }
    }

    /** Copy [headers] with every credential-bearing value replaced. */
    fun headers(headers: Map<String, String>?): Map<String, String> {
        if (headers == null) return emptyMap()
        val out = LinkedHashMap<String, String>(headers.size)
        for ((name, value) in headers) {
            out[name] = if (name.lowercase() in SECRET_HEADERS) mask(value) else value
        }
        return out
    }

    /**
     * Recursively copy [value] with credential-bearing fields replaced.
     *
     * Depth is bounded so a self-referential structure cannot turn a log call
     * into a hang, and the bound is reported rather than truncating silently.
     */
    fun body(value: Any?): Any? = body(value, 0)

    private fun body(value: Any?, depth: Int): Any? {
        if (depth > MAX_DEPTH) return "[truncated: nesting depth]"
        return when (value) {
            is Map<*, *> -> {
                val out = LinkedHashMap<String, Any?>(value.size)
                for ((rawKey, item) in value) {
                    val key = rawKey.toString()
                    out[key] = if (key.lowercase() in SECRET_BODY_KEYS) {
                        mask(item)
                    } else {
                        body(item, depth + 1)
                    }
                }
                out
            }
            is Iterable<*> -> value.map { body(it, depth + 1) }
            else -> value
        }
    }
}
