package ai.eventium.sdk

/**
 * Base class for every exception this library throws.
 *
 * The hierarchy mirrors the Python, TypeScript and Java SDKs so a team using
 * more than one does not have to learn the failure model twice:
 *
 * ```
 * EventiumException
 * ├── EventiumConfigException        local misconfiguration, thrown before any call
 * ├── ApiConnectionException         no HTTP response was produced
 * │   └── ApiTimeoutException        a timeout elapsed
 * ├── ApiResponseException           a 2xx body could not be read as the contract describes
 * ├── StreamException                a stream failed after the status was already 200
 * └── ApiStatusException             a non-2xx response
 *     ├── BadRequestException            400
 *     ├── AuthenticationException        401
 *     ├── PermissionDeniedException      403
 *     ├── NotFoundException              404
 *     ├── ConflictException              409
 *     ├── UnprocessableEntityException   422
 *     ├── RateLimitException             429
 *     ├── UnexpectedRedirectException    3xx that was not followed
 *     └── ServerException                5xx
 *         └── ServiceUnavailableException    503
 * ```
 *
 * All are unchecked, which on the JVM they would be anyway -- the useful
 * distinction is which *kind* of failure it was, which `is` and
 * [ApiStatusException.code] answer.
 */
public open class EventiumException internal constructor(
    /**
     * Always present, and narrowed to non-null.
     *
     * `Throwable.message` is nullable on the JVM, which forces a `?.` or a
     * `!!` at every call site for a value this library always supplies.
     * Narrowing it here is the difference between an SDK that reads like
     * Kotlin and one that reads like Java with a different syntax.
     */
    override val message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/**
 * The client was constructed with an unusable configuration.
 *
 * Thrown before any network call, so it never consumes a retry budget.
 */
public class EventiumConfigException internal constructor(message: String) :
    EventiumException(message)

/** No HTTP response was produced: DNS, TCP, TLS or a dropped connection. */
public open class ApiConnectionException internal constructor(
    message: String,
    cause: Throwable? = null,
) : EventiumException(message, cause)

/** A timeout elapsed before the response was complete. */
public class ApiTimeoutException internal constructor(
    message: String,
    cause: Throwable? = null,
) : ApiConnectionException(message, cause)

/** A 2xx body could not be read as the contract describes it. */
public class ApiResponseException internal constructor(
    message: String,
    /** The body that could not be read, for diagnosis. */
    public val body: String? = null,
) : EventiumException(message)

/**
 * A stream failed after the status was already 200.
 *
 * This is its own type precisely because the HTTP call succeeded. A caller
 * that only checks the status will never see the failure it represents.
 */
public class StreamException internal constructor(
    message: String,
    /**
     * The resume point, when the gateway supplied one before failing.
     *
     * Sending it as `Last-Event-ID` CONTINUES the turn rather than re-running
     * it, so the model is not asked the same question twice.
     */
    public val lastEventId: String = "",
    cause: Throwable? = null,
) : EventiumException(message, cause)

/**
 * The normalised fields of a failure.
 *
 * One carrier rather than ten constructor signatures: a field added here
 * reaches every subclass, and none can be built with a subset by accident.
 */
internal class ErrorFields(
    val status: Int,
    val message: String,
    val code: String?,
    val retryable: Boolean,
    val retryableStated: Boolean,
    val requestId: String?,
    val capability: String?,
    val retryAfterSeconds: Double?,
    val details: Map<String, Any?>,
    val headers: Map<String, String>,
    val body: String?,
)

/**
 * A non-2xx response, normalised from whichever of the three gateway error
 * dialects produced it.
 */
public open class ApiStatusException internal constructor(
    internal val fields: ErrorFields,
) : EventiumException(fields.message) {

    /** The HTTP status. */
    public val status: Int get() = fields.status

    /** The machine-readable error code, when the server supplied a string one. */
    public val code: String? get() = fields.code

    /** Whether this failure may be retried. */
    public val retryable: Boolean get() = fields.retryable

    /**
     * Whether [retryable] is the SERVER's statement or this client's
     * inference from the status.
     *
     * These are different facts and the SDK does not blur them: an inference
     * says nothing about whether the handler already had an effect before it
     * failed, and only the server knows that.
     */
    public val retryableStated: Boolean get() = fields.retryableStated

    /** The gateway's request id, for support. */
    public val requestId: String? get() = fields.requestId

    /** The capability the server named as missing, when it named one. */
    public val capability: String? get() = fields.capability

    /** `Retry-After` in seconds, delta-seconds form only. */
    public val retryAfterSeconds: Double? get() = fields.retryAfterSeconds

    /** The `details` object from the canonical envelope. */
    public val details: Map<String, Any?> get() = fields.details

    /** Response headers, already redacted. */
    public val headers: Map<String, String> get() = fields.headers

    /** The raw body, for a failure the envelope did not describe. */
    public val body: String? get() = fields.body

    override fun toString(): String =
        "${this::class.simpleName}(status=$status, code=${code ?: "-"}, " +
            "retryable=$retryable${if (retryableStated) " (stated)" else " (inferred)"}, " +
            "requestId=${requestId ?: "-"}): $message"
}

public class BadRequestException internal constructor(f: ErrorFields) : ApiStatusException(f)

public class AuthenticationException internal constructor(f: ErrorFields) : ApiStatusException(f)

public class PermissionDeniedException internal constructor(f: ErrorFields) : ApiStatusException(f)

public class NotFoundException internal constructor(f: ErrorFields) : ApiStatusException(f)

public class ConflictException internal constructor(f: ErrorFields) : ApiStatusException(f)

public class UnprocessableEntityException internal constructor(f: ErrorFields) : ApiStatusException(f)

public class RateLimitException internal constructor(f: ErrorFields) : ApiStatusException(f)

public class UnexpectedRedirectException internal constructor(f: ErrorFields) : ApiStatusException(f)

public open class ServerException internal constructor(f: ErrorFields) : ApiStatusException(f)

public class ServiceUnavailableException internal constructor(f: ErrorFields) : ServerException(f)
