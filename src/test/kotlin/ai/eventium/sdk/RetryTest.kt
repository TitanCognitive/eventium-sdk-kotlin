package ai.eventium.sdk

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration

/**
 * When a failed request may be sent again.
 *
 * The rule that matters most: a `503` on a `POST` is **not** retried unless
 * the server said so or the caller supplied an idempotency key. The request
 * may well have been applied, and a silent duplicate is worse than an error
 * the caller can see.
 */
class RetryTest {

    private val policy = RetryPolicy.defaults()

    private fun error(status: Int, stated: Boolean? = null): ApiStatusException {
        val body = if (stated == null) "" else
            """{"error":{"code":"x","message":"m","retryable":$stated}}"""
        return Errors.fromResponse(status, emptyMap(), body)
    }

    @Test
    fun `a safe method is retried on a transient status`() {
        assertTrue(policy.shouldRetry(error(503), "GET", null))
        assertTrue(policy.shouldRetry(error(429), "HEAD", null))
        assertTrue(policy.shouldRetry(error(500), "OPTIONS", null))
    }

    @Test
    fun `a write is not replayed on an unstated transient status`() {
        // The one that protects against duplicate side effects.
        assertFalse(
            policy.shouldRetry(error(503), "POST", null),
            "a 503 on a POST may already have been applied",
        )
        assertFalse(policy.shouldRetry(error(500), "PATCH", null))
        assertFalse(policy.shouldRetry(error(502), "DELETE", null))
    }

    @Test
    fun `a stated retryable unlocks a write`() {
        // Only the server knows whether its handler had an effect.
        assertTrue(policy.shouldRetry(error(503, stated = true), "POST", null))
    }

    @Test
    fun `an idempotency key unlocks a write`() {
        assertTrue(policy.shouldRetry(error(503), "POST", "idem-1"))
        assertFalse(policy.shouldRetry(error(503), "POST", ""), "an empty key is not a key")
    }

    @Test
    fun `a stated not-retryable stops even a safe method`() {
        assertFalse(
            policy.shouldRetry(error(503, stated = false), "GET", null),
            "the server said no; a GET being safe does not override that",
        )
    }

    @Test
    fun `a permanent status is never retried`() {
        for (status in listOf(400, 401, 403, 404, 409, 422)) {
            assertFalse(policy.shouldRetry(error(status), "GET", null), "status $status")
        }
    }

    @Test
    fun `a stated retryable on a non-transient status is honoured`() {
        // 409 is not in the transient set, but a server that says retryable
        // is making a claim about its own handler.
        assertTrue(policy.shouldRetry(error(409, stated = true), "GET", null))
    }

    @Test
    fun `a transport failure follows the same rule minus the server statement`() {
        // The statement by definition never arrived.
        assertTrue(policy.shouldRetryConnection("GET", null))
        assertFalse(policy.shouldRetryConnection("POST", null))
        assertTrue(policy.shouldRetryConnection("POST", "idem-1"))
    }

    @Test
    fun `backoff is bounded and actually jittered`() {
        val p = RetryPolicy.of(5, Duration.ofMillis(100), Duration.ofSeconds(2))
        val samples = (1..200).map { p.backoff(3).toMillis() }

        assertTrue(samples.all { it in 0..2000 }, "backoff left its ceiling")
        // Full jitter is a uniform draw. Identical samples would mean the
        // randomness is absent, which is the failure that looks fine until
        // many clients retry an outage in lockstep.
        assertTrue(samples.distinct().size > 20, "backoff is not jittered: ${samples.distinct().size} distinct")
    }

    @Test
    fun `backoff grows with the attempt`() {
        val p = RetryPolicy.of(5, Duration.ofMillis(100), Duration.ofSeconds(60))
        // Compare ceilings via many samples: one draw proves nothing about a
        // uniform distribution.
        val early = (1..300).maxOf { p.backoff(0).toMillis() }
        val later = (1..300).maxOf { p.backoff(4).toMillis() }
        assertTrue(later > early, "the ceiling did not grow: $early then $later")
    }

    @Test
    fun `retry after is honoured but capped`() {
        val p = RetryPolicy.defaults()
        assertEquals(2000L, p.backoff(0, 2.0).toMillis(), "a reasonable Retry-After is honoured exactly")

        // Blocking the caller for ten minutes is not politeness.
        val capped = p.backoff(0, 600.0).toMillis()
        assertTrue(capped <= 8000L, "an absurd Retry-After was obeyed: ${capped}ms")
    }

    @Test
    fun `an invalid policy is refused at construction`() {
        val tooFew = runCatching { RetryPolicy.of(-1, Duration.ofMillis(1), Duration.ofSeconds(1)) }
        assertTrue(tooFew.exceptionOrNull() is EventiumConfigException)

        val zeroBackoff = runCatching { RetryPolicy.of(1, Duration.ZERO, Duration.ofSeconds(1)) }
        assertTrue(zeroBackoff.exceptionOrNull() is EventiumConfigException)
    }

    @Test
    fun `none means none`() {
        assertEquals(0, RetryPolicy.none().maxRetries)
    }
}
