package ai.eventium.sdk

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * The refusals that are security properties rather than conveniences.
 *
 * Each of these is a thing the SDK will not do even when asked, because the
 * caller cannot see the consequence from where they are standing.
 */
class SecurityTest {

    private val secret = "evk_live_TOPSECRET0123456789"

    private fun options(
        baseUrl: String? = "https://api.eventium.ai",
        apiKey: String? = secret,
        bearerToken: String? = null,
        defaultHeaders: Map<String, String> = emptyMap(),
    ) = EventiumOptions(
        baseUrl = baseUrl,
        apiKey = apiKey,
        bearerToken = bearerToken,
        defaultHeaders = defaultHeaders,
        env = { null },
    )

    // -- credentials ----------------------------------------------------

    @Test
    fun `two credentials at once are refused`() {
        // Not a precedence rule: which one authorised the call becomes
        // unanswerable from the client side, which is exactly the question
        // asked after an incident.
        val failure = assertThrows<EventiumConfigException> {
            options(apiKey = secret, bearerToken = "tok")
        }
        assertTrue("not both" in failure.message)
    }

    @Test
    fun `a credential header cannot be smuggled through defaultHeaders`() {
        for (name in listOf("Authorization", "authorization", "X-Api-Key", "x-api-key")) {
            val failure = assertThrows<EventiumConfigException>("header $name") {
                options(defaultHeaders = mapOf(name to "evk_live_sneaky"))
            }
            assertTrue("bypasses redaction" in failure.message)
        }
    }

    @Test
    fun `every other header is the caller's business`() {
        // EXACTLY the two credential headers are refused, not the whole
        // redaction list. `cookie` and `x-csrf-token` are redacted in logs
        // but are legitimate things to set, and refusing them would break
        // browser-adjacent use for no security gain.
        val client = options(defaultHeaders = mapOf("X-Tenant" to "t", "Cookie" to "a=b"))
        assertEquals("t", client.defaultHeaders["X-Tenant"])
        assertEquals("a=b", client.defaultHeaders["Cookie"])
    }

    @Test
    fun `a credential over plaintext is refused`() {
        val failure = assertThrows<EventiumConfigException> {
            options(baseUrl = "http://api.eventium.ai")
        }
        assertTrue("plaintext" in failure.message)
    }

    @Test
    fun `plaintext without a credential is allowed`() {
        // There is nothing to leak, and refusing it would block a local
        // gateway probe for no reason.
        assertEquals("http://example.test", options(baseUrl = "http://example.test", apiKey = null).baseUrl)
    }

    @Test
    fun `loopback is exempt`() {
        for (host in listOf("localhost", "127.0.0.1", "0.0.0.0")) {
            assertEquals("http://$host:8000", options(baseUrl = "http://$host:8000").baseUrl)
        }
    }

    @Test
    fun `only genuine loopback is exempt`() {
        // The exemption matches the PARSED HOST, never a prefix or a suffix
        // of the URL. Each of these contains a local host name and none of
        // them is one.
        val tricks = listOf(
            "http://localhost.evil.test",
            "http://evil.test/localhost",
            "http://127.0.0.1.evil.test",
            "http://10.0.0.5",
        )
        for (url in tricks) {
            assertThrows<EventiumConfigException>("$url was accepted") { options(baseUrl = url) }
        }
    }

    // -- redaction ------------------------------------------------------

    @Test
    fun `toString never prints a credential`() {
        val text = options().toString()
        assertFalse(secret in text, "the options printed the key")
        assertFalse("TOPSECRET" in text, "the options printed part of the key")
        assertTrue("len=${secret.length}" in text, "the length must survive; it diagnoses most 401s")
    }

    @Test
    fun `mask keeps a prefix and the length`() {
        // "the key I configured is 0 characters long" is the single most
        // common cause of a 401 and cannot be read off a blanked value.
        // The PROPERTY, not a transcribed constant: a hardcoded 27 for a
        // 28-character fixture fails for a reason that has nothing to do
        // with redaction, and sends the next reader looking in the wrong file.
        assertEquals("evk_...[redacted, len=${secret.length}]", Redaction.mask(secret))
        assertEquals("[empty]", Redaction.mask(""))
        assertEquals("[REDACTED]", Redaction.mask(null))
        assertEquals("[redacted, len=3]", Redaction.mask("abc"), "a short value must not leak itself")
    }

    @Test
    fun `nested and arrayed secrets are redacted`() {
        val body = mapOf(
            "outer" to mapOf("api_key" to secret, "safe" to "visible"),
            "list" to listOf(mapOf("token" to "t0ken")),
        )
        val text = Json.write(Redaction.body(body))
        assertFalse(secret in text)
        assertFalse("t0ken" in text)
        assertTrue("visible" in text, "redaction must not blank everything")
    }

    @Test
    fun `redaction is bounded rather than recursive`() {
        // A self-referential structure must not turn a log call into a hang.
        val deep = mutableMapOf<String, Any?>()
        var cursor = deep
        repeat(30) {
            val next = mutableMapOf<String, Any?>()
            cursor["next"] = next
            cursor = next
        }
        val text = Json.write(Redaction.body(deep))
        assertTrue("truncated" in text, "the depth bound must be reported, not silent")
    }

    @Test
    fun `header redaction is case insensitive`() {
        val redacted = Redaction.headers(mapOf("AUTHORIZATION" to "Bearer $secret"))
        assertFalse(secret in redacted.values.joinToString())
    }

    // -- path safety ----------------------------------------------------

    @Test
    fun `a slash in an id cannot add a path segment`() {
        val filled = Paths.fill(Paths.API_KEY_ITEM, "key_id", "a/b")
        assertEquals("/api/api-keys/a%2Fb", filled)
    }

    @Test
    fun `traversal and query injection are encoded`() {
        assertEquals("/api/api-keys/..%2F..%2Fadmin", Paths.fill(Paths.API_KEY_ITEM, "key_id", "../../admin"))
        assertEquals("/api/api-keys/x%3Fy%3Dz", Paths.fill(Paths.API_KEY_ITEM, "key_id", "x?y=z"))
    }

    @Test
    fun `a space becomes percent twenty not a plus`() {
        // URLEncoder does FORM encoding and would produce a `+`, which inside
        // a path is a literal plus, not a space.
        assertEquals("/api/api-keys/a%20b", Paths.fill(Paths.API_KEY_ITEM, "key_id", "a b"))
    }

    @Test
    fun `an empty id is refused before a request is sent`() {
        assertThrows<IllegalArgumentException> { Paths.fill(Paths.API_KEY_ITEM, "key_id", "  ") }
    }

    // -- base url -------------------------------------------------------

    @Test
    fun `a base url with a query or fragment is refused`() {
        assertThrows<EventiumConfigException> { options(baseUrl = "https://api.eventium.ai?x=1") }
        assertThrows<EventiumConfigException> { options(baseUrl = "https://api.eventium.ai#f") }
    }

    @Test
    fun `a non http scheme is refused`() {
        for (url in listOf("ftp://api.eventium.ai", "file:///etc/passwd", "api.eventium.ai")) {
            assertThrows<EventiumConfigException>("$url was accepted") { options(baseUrl = url) }
        }
    }

    @Test
    fun `trailing slashes are stripped`() {
        assertEquals("https://api.eventium.ai", options(baseUrl = "https://api.eventium.ai///").baseUrl)
    }

    @Test
    fun `a copy does not resurrect a cleared credential from the environment`() {
        // copy() must not consult the environment again: an exported key
        // reappearing in a copy that deliberately cleared it would be a
        // credential the caller thought they had removed.
        val original = EventiumOptions(apiKey = secret, env = { null })
        val cleared = original.copy(apiKey = null)
        assertFalse(cleared.isAuthenticated)
    }
}
