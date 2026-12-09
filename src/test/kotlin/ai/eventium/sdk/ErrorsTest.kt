package ai.eventium.sdk

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The gateway speaks three error dialects and only one is documented.
 *
 * A client that understands the canonical envelope alone reports every
 * authentication failure as "unknown error", because the credential layer
 * answers before any handler runs and does not use that envelope.
 */
class ErrorsTest {

    @Test
    fun `the canonical envelope is read in full`() {
        val error = Errors.fromResponse(
            429,
            mapOf("x-request-id" to "req_header", "retry-after" to "2.5"),
            """{"error":{"schema_version":"eventium.error.v1","code":"rate_limited",
               "message":"too many requests","retryable":true,"request_id":"req_body",
               "details":{"limit":100},"capability":"chat.write"}}""",
        )

        assertInstanceOf(RateLimitException::class.java, error)
        assertEquals("rate_limited", error.code)
        assertEquals("too many requests", error.message)
        assertEquals("chat.write", error.capability)
        assertEquals(2.5, error.retryAfterSeconds)
        assertEquals(100L, error.details["limit"])
        // The envelope's request_id wins over the header: the body is the
        // handler's own account of the failure.
        assertEquals("req_body", error.requestId)
        assertTrue(error.retryable)
        assertTrue(error.retryableStated, "the server stated it; this must not read as inferred")
    }

    @Test
    fun `the flat credential dialect becomes a typed error`() {
        // What EVERY 401 looks like. It is not in the contract.
        val error = Errors.fromResponse(401, emptyMap(), """{"error":"Invalid API key"}""")

        assertInstanceOf(AuthenticationException::class.java, error)
        assertEquals("Invalid API key", error.message, "the server's own words must survive")
        assertNull(error.code, "there is no machine-readable code in this dialect")
        assertFalse(error.retryable)
        assertFalse(error.retryableStated)
    }

    @Test
    fun `the framework routing dialect does not become a machine code`() {
        // {"code": 405, ...} -- the numeric status in a field named `code`.
        // Presenting that as a machine-readable error code would have callers
        // branching on "405" as though it were a documented symbol.
        val error = Errors.fromResponse(405, emptyMap(), """{"code":405,"message":"Method Not Allowed"}""")

        assertEquals("Method Not Allowed", error.message)
        assertNull(error.code, "a numeric status must not be presented as an error code")
    }

    @Test
    fun `a string code in the framework dialect is kept`() {
        val error = Errors.fromResponse(400, emptyMap(), """{"code":"BAD_SHAPE","message":"no"}""")
        assertEquals("BAD_SHAPE", error.code)
    }

    @Test
    fun `an unstated transient status is retryable but not stated`() {
        // The distinction that matters for a write: inferred retryability
        // says nothing about whether the handler already had an effect.
        val error = Errors.fromResponse(503, emptyMap(), "")

        assertInstanceOf(ServiceUnavailableException::class.java, error)
        assertTrue(error.retryable)
        assertFalse(error.retryableStated)
        assertEquals("HTTP 503", error.message, "an empty body still needs a message")
    }

    @Test
    fun `a server stating not-retryable overrides the status`() {
        val error = Errors.fromResponse(
            503,
            emptyMap(),
            """{"error":{"code":"applied","message":"already applied","retryable":false}}""",
        )
        assertFalse(error.retryable, "the server knows whether its handler had an effect")
        assertTrue(error.retryableStated)
    }

    @Test
    fun `a body that is not json becomes the message`() {
        // More useful than reporting a parse failure: the proxy's HTML error
        // page is what the operator needs to see.
        val error = Errors.fromResponse(502, emptyMap(), "<html>bad gateway</html>")
        assertEquals("<html>bad gateway</html>", error.message)
    }

    @Test
    fun `a long non-json body is truncated`() {
        val error = Errors.fromResponse(500, emptyMap(), "x".repeat(5000))
        assertEquals(500, error.message.length, "a 5000-character message belongs in body, not message")
        assertEquals(5000, error.body?.length, "the full body stays available for diagnosis")
    }

    @Test
    fun `an unfollowed redirect explains itself`() {
        val error = Errors.fromResponse(302, mapOf("location" to "https://elsewhere.test/x"), "")

        assertInstanceOf(UnexpectedRedirectException::class.java, error)
        assertEquals("UNEXPECTED_REDIRECT", error.code)
        assertTrue(
            "https://elsewhere.test/x" in error.message,
            "the refused destination must be named, or the failure is unactionable",
        )
    }

    @Test
    fun `retry after is delta seconds only`() {
        // The HTTP-date form is deliberately not honoured: acting on an
        // absolute timestamp means trusting the client clock, and a skewed
        // clock turns a polite wait into a hot loop or a hang.
        assertEquals(30.0, Errors.parseRetryAfter("30"))
        assertEquals(1.5, Errors.parseRetryAfter("1.5"))
        assertNull(Errors.parseRetryAfter("Wed, 21 Oct 2026 07:28:00 GMT"))
        assertNull(Errors.parseRetryAfter("-5"), "a negative wait is not a wait")
        assertNull(Errors.parseRetryAfter(""))
        assertNull(Errors.parseRetryAfter(null))
    }

    @Test
    fun `each status maps to its own type`() {
        val cases = mapOf(
            400 to BadRequestException::class.java,
            401 to AuthenticationException::class.java,
            403 to PermissionDeniedException::class.java,
            404 to NotFoundException::class.java,
            409 to ConflictException::class.java,
            422 to UnprocessableEntityException::class.java,
            429 to RateLimitException::class.java,
            500 to ServerException::class.java,
            503 to ServiceUnavailableException::class.java,
        )
        for ((status, type) in cases) {
            assertInstanceOf(type, Errors.fromResponse(status, emptyMap(), ""), "status $status")
        }
    }

    @Test
    fun `the error headers are redacted`() {
        val error = Errors.fromResponse(
            401,
            mapOf("set-cookie" to "session=abcdef123456", "x-request-id" to "req_1"),
            """{"error":"nope"}""",
        )
        val cookie = error.headers["set-cookie"].orEmpty()
        assertFalse("abcdef123456" in cookie, "a Set-Cookie value reached an exception's headers")
        assertEquals("req_1", error.headers["x-request-id"], "a non-secret header must survive")
    }

    @Test
    fun `toString says whether retryability was stated`() {
        val inferred = Errors.fromResponse(503, emptyMap(), "")
        assertTrue("(inferred)" in inferred.toString())

        val stated = Errors.fromResponse(
            503, emptyMap(), """{"error":{"code":"x","message":"m","retryable":true}}"""
        )
        assertTrue("(stated)" in stated.toString())
    }
}
