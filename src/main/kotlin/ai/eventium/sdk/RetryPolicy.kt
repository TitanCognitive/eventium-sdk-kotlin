package ai.eventium.sdk

import java.time.Duration
import java.util.concurrent.ThreadLocalRandom

/**
 * Bounded retries with exponential backoff and full jitter.
 *
 * Full jitter -- `sleep = random() * ceiling` -- rather than equal jitter:
 * with many clients retrying the same outage, the uniform draw is what
 * actually spreads the second wave out instead of merely blurring it.
 *
 * The retry *decision* lives here too, in [shouldRetry], so no two call
 * paths can drift apart on the one rule that most needs to be consistent.
 */
public class RetryPolicy private constructor(
    /** How many retries after the first attempt. */
    public val maxRetries: Int,
    private val initialBackoff: Duration,
    private val maxBackoff: Duration,
    private val maxRetryAfter: Duration,
) {

    init {
        if (maxRetries < 0) throw EventiumConfigException("maxRetries must be >= 0")
        if (initialBackoff.isZero || initialBackoff.isNegative ||
            maxBackoff.isZero || maxBackoff.isNegative
        ) {
            throw EventiumConfigException("backoff values must be greater than zero")
        }
    }

    public companion object {
        /** Methods a replay cannot give a second effect. */
        internal val SAFE_METHODS: Set<String> = setOf("GET", "HEAD", "OPTIONS")

        /** Statuses treated as transient when the server says nothing either way. */
        internal val RETRYABLE_STATUSES: Set<Int> = setOf(408, 425, 429, 500, 502, 503, 504)

        /** Two retries, 500 ms initial, 8 s ceiling, honouring `Retry-After` up to 30 s. */
        @JvmStatic
        public fun defaults(): RetryPolicy = RetryPolicy(
            maxRetries = 2,
            initialBackoff = Duration.ofMillis(500),
            maxBackoff = Duration.ofSeconds(8),
            maxRetryAfter = Duration.ofSeconds(30),
        )

        @JvmStatic
        public fun of(maxRetries: Int, initialBackoff: Duration, maxBackoff: Duration): RetryPolicy =
            RetryPolicy(maxRetries, initialBackoff, maxBackoff, Duration.ofSeconds(30))

        /** No retries at all. */
        @JvmStatic
        public fun none(): RetryPolicy = defaults().withMaxRetries(0)
    }

    public fun withMaxRetries(value: Int): RetryPolicy =
        RetryPolicy(value, initialBackoff, maxBackoff, maxRetryAfter)

    /**
     * How long to wait before the retry at [attempt] (zero-based).
     *
     * @param retryAfterSeconds the server's own `Retry-After`, or null
     */
    public fun backoff(attempt: Int, retryAfterSeconds: Double? = null): Duration {
        if (retryAfterSeconds != null) {
            val requested = Duration.ofMillis((retryAfterSeconds * 1000).toLong())
            if (requested <= maxRetryAfter) return requested
            // Blocking the caller for ten minutes is not politeness.
        }
        val ceiling = minOf(
            maxBackoff.toMillis(),
            initialBackoff.toMillis() shl minOf(attempt, 20),
        )
        return Duration.ofMillis((ThreadLocalRandom.current().nextDouble() * ceiling).toLong())
    }

    /**
     * Whether a failed request may be sent again.
     *
     * Three independent grounds, any one of which is enough:
     *
     * - the method is safe, so a replay cannot create a second effect;
     * - the server set `retryable: true` in its own envelope -- it is the
     *   only party that knows whether its handler had an effect before it
     *   failed;
     * - the caller supplied an idempotency key, accepting that a replay is
     *   deduplicated server-side.
     *
     * Absent all three, a `503` on a `POST` is **not** retried: the request
     * may well have been applied, and a silent duplicate is worse than an
     * error the caller can see.
     */
    public fun shouldRetry(
        error: ApiStatusException,
        method: String,
        idempotencyKey: String?,
    ): Boolean {
        if (error.status !in RETRYABLE_STATUSES && !error.retryableStated) return false
        if (!error.retryable) return false
        if (method.uppercase() in SAFE_METHODS) return true
        if (error.retryableStated) return true
        return !idempotencyKey.isNullOrEmpty()
    }

    /**
     * Whether a transport failure may be retried.
     *
     * A connection failure or timeout does not say whether the server
     * received and acted on the request, so the same rule applies minus the
     * server's own statement, which by definition never arrived.
     */
    public fun shouldRetryConnection(method: String, idempotencyKey: String?): Boolean =
        method.uppercase() in SAFE_METHODS || !idempotencyKey.isNullOrEmpty()

    override fun toString(): String =
        "RetryPolicy(maxRetries=$maxRetries, initialBackoff=$initialBackoff, " +
            "maxBackoff=$maxBackoff, maxRetryAfter=$maxRetryAfter)"
}
