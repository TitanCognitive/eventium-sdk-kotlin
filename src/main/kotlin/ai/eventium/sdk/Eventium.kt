package ai.eventium.sdk

import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.nio.charset.StandardCharsets

/**
 * The Eventium API client.
 *
 * ```
 * Eventium().use { client ->
 *     for (scope in client.me.scopes()) println(scope)
 * }
 * ```
 *
 * Blocking, and safe to share between threads: all state is the immutable
 * [EventiumOptions] plus a `java.net.http.HttpClient`, which is itself
 * thread-safe. A [ChatStream] is the exception and belongs to one thread.
 *
 * No coroutines dependency. `kotlinx-coroutines` is a version constraint a
 * client library should not impose on its host; a caller who wants
 * suspension wraps a call in `withContext(Dispatchers.IO)`, which is one
 * line and keeps the choice of dispatcher theirs.
 */
public class Eventium @JvmOverloads constructor(
    /** Resolved configuration. */
    public val options: EventiumOptions = EventiumOptions(),
) : AutoCloseable {

    private val http: HttpClient = HttpClient.newBuilder()
        .connectTimeout(options.connectTimeout)
        // NEVER, not NORMAL: the redirect decision belongs to redirectTarget
        // below, which refuses a cross-origin hop while holding a credential.
        // Delegating it to HttpClient would follow one silently.
        .followRedirects(HttpClient.Redirect.NEVER)
        .build()

    private val userAgent: String =
        "eventium-kotlin/${Version.VERSION} (jvm ${System.getProperty("java.version")})"

    // -- namespaces -----------------------------------------------------
    // Twelve, matching the rest of the family. There is deliberately no
    // `projects`: it is not in the published contract (CD-1).

    public val health: Resources.Health = Resources.Health(this)
    public val platform: Resources.Platform = Resources.Platform(this)
    public val me: Resources.Me = Resources.Me(this)
    public val apiKeys: Resources.ApiKeys = Resources.ApiKeys(this)
    public val webhooks: Resources.Webhooks = Resources.Webhooks(this)
    public val chat: Resources.Chat = Resources.Chat(this)
    public val mcp: Resources.Mcp = Resources.Mcp(this)
    public val skills: Resources.Skills = Resources.Skills(this)
    public val marketplace: Resources.Marketplace = Resources.Marketplace(this)
    public val documents: Resources.Documents = Resources.Documents(this)
    public val media: Resources.Media = Resources.Media(this)
    public val workspaces: Resources.Workspaces = Resources.Workspaces(this)

    /** The base URL this client calls. */
    public val baseUrl: String get() = options.baseUrl

    /** Whether a credential was configured. Not whether it works. */
    public val isAuthenticated: Boolean get() = options.isAuthenticated

    /** The `info.version` of the contract this release was built against. */
    public val contractVersion: String get() = Contract.version()

    /** The pinned contract, for callers that want to inspect it. */
    public fun contract(): Map<String, Any?> = Contract.snapshot

    override fun close() {
        // HttpClient has no close() before JDK 21. Nothing to release here;
        // the method exists so `use { }` reads the same as the rest of the
        // family and keeps working when that changes.
    }

    override fun toString(): String = "Eventium(${options})"

    // -- transport ------------------------------------------------------

    internal fun urlFor(path: String, query: Map<String, String?> = emptyMap()): String {
        val builder = StringBuilder(options.baseUrl).append(path)
        val pairs = query.entries.filter { it.value != null }
        if (pairs.isNotEmpty()) {
            builder.append('?')
            pairs.forEachIndexed { index, (name, value) ->
                if (index > 0) builder.append('&')
                builder.append(URLEncoder.encode(name, StandardCharsets.UTF_8))
                builder.append('=')
                builder.append(URLEncoder.encode(value, StandardCharsets.UTF_8))
            }
        }
        return builder.toString()
    }

    internal fun headerLines(accept: String, idempotencyKey: String?): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        headers.putAll(options.defaultHeaders)
        headers["Accept"] = accept
        headers["User-Agent"] = userAgent
        options.credentialHeader()?.let { (name, value) -> headers[name] = value }
        if (!idempotencyKey.isNullOrEmpty()) headers["Idempotency-Key"] = idempotencyKey
        return headers
    }

    /**
     * Send a request and decode its JSON body.
     *
     * @param idempotencyKey makes an unsafe method replayable; see
     *   [RetryPolicy.shouldRetry] for why a `POST` is otherwise not retried.
     */
    internal fun request(
        method: String,
        path: String,
        query: Map<String, String?> = emptyMap(),
        body: Map<String, Any?>? = null,
        idempotencyKey: String? = null,
    ): Any? {
        val raw = send(method, path, query, body, idempotencyKey)
        if (raw.isBlank()) return null
        return try {
            Json.parse(raw)
        } catch (e: Json.JsonException) {
            throw ApiResponseException(
                "$method $path answered 2xx with a body that is not JSON: ${e.message}",
                raw.take(500),
            )
        }
    }

    /** As [request], but the result must be an object. */
    internal fun requestObject(
        method: String,
        path: String,
        query: Map<String, String?> = emptyMap(),
        body: Map<String, Any?>? = null,
        idempotencyKey: String? = null,
    ): Map<String, Any?> {
        val value = request(method, path, query, body, idempotencyKey)
        return Json.asObject(value) ?: throw ApiResponseException(
            "$method $path answered 2xx with ${describe(value)} where the contract " +
                "describes an object"
        )
    }

    private fun describe(value: Any?): String = when (value) {
        null -> "an empty body"
        is List<*> -> "an array"
        else -> "a ${value::class.simpleName}"
    }

    private fun send(
        method: String,
        path: String,
        query: Map<String, String?>,
        body: Map<String, Any?>?,
        idempotencyKey: String?,
    ): String {
        var uri = URI.create(urlFor(path, query))
        var attempt = 0
        var redirects = 0

        while (true) {
            val builder = HttpRequest.newBuilder(uri).timeout(options.requestTimeout)
            // The gateway requires Idempotency-Key on EVERY mutating operation,
            // not only on the five the published contract marks required.
            // Measured 2026-12-11: POST /api/chat/threads without it answers
            // 422 VALIDATION_FAILED, details.field = "Idempotency-Key". The
            // server's IdempotencyService.claim defaults to required=true at
            // ~30 call sites, 21 of which build their path at runtime, so the
            // surface cannot be enumerated from outside. Minting here covers
            // operations nobody listed and ones the server adds later.
            //
            // `idempotencyKey` stays the CALLER's value and is the ONLY thing
            // RetryPolicy sees. Merging the two would make every POST on every
            // path retryable in one step -- a second write, not a replay.
            val wireIdempotencyKey = idempotencyKey.takeUnless { it.isNullOrEmpty() }
                ?: if (method.uppercase() in RetryPolicy.SAFE_METHODS) null
                else java.util.UUID.randomUUID().toString()
            for ((name, value) in headerLines("application/json", wireIdempotencyKey)) {
                builder.header(name, value)
            }
            if (body != null) {
                builder.header("Content-Type", "application/json")
                builder.method(method, HttpRequest.BodyPublishers.ofString(Json.write(body)))
            } else {
                builder.method(method, HttpRequest.BodyPublishers.noBody())
            }

            val response: HttpResponse<InputStream> = try {
                http.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream())
            } catch (e: HttpTimeoutException) {
                if (attempt < options.retry.maxRetries &&
                    options.retry.shouldRetryConnection(method, idempotencyKey)
                ) {
                    sleepBefore(attempt++, null)
                    continue
                }
                throw ApiTimeoutException("$method $path timed out: ${e.message}", e)
            } catch (e: IOException) {
                if (attempt < options.retry.maxRetries &&
                    options.retry.shouldRetryConnection(method, idempotencyKey)
                ) {
                    sleepBefore(attempt++, null)
                    continue
                }
                throw ApiConnectionException("$method $path failed: ${e.message}", e)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw ApiConnectionException("$method $path was interrupted", e)
            }

            val headers = collapseHeaders(response)
            val text = response.body().use { readAllQuietly(it) }
            val status = response.statusCode()

            if (status in 200..299) return text

            // A redirect this client is willing to follow. Anything else --
            // including a cross-origin hop -- falls through and becomes an
            // UnexpectedRedirectException, which names the Location it
            // refused rather than failing silently.
            val target = redirectTarget(status, headers, uri)
            if (target != null) {
                if (redirects++ >= MAX_REDIRECTS) {
                    throw ApiResponseException(
                        "$method $path redirected more than $MAX_REDIRECTS times"
                    )
                }
                uri = target
                continue
            }

            val error = Errors.fromResponse(status, headers, text)
            if (attempt < options.retry.maxRetries &&
                options.retry.shouldRetry(error, method, idempotencyKey)
            ) {
                sleepBefore(attempt++, error.retryAfterSeconds)
                continue
            }
            throw error
        }
    }

    /** Open a streaming response; the caller owns the body. */
    internal fun stream(
        path: String,
        body: Map<String, Any?>,
        lastEventId: String?,
    ): ChatStream {
        val builder = HttpRequest.newBuilder(URI.create(urlFor(path)))
            .timeout(options.streamTimeout)
        for ((name, value) in headerLines("application/x-ndjson", null)) {
            builder.header(name, value)
        }
        builder.header("Content-Type", "application/json")
        if (!lastEventId.isNullOrEmpty()) builder.header("Last-Event-ID", lastEventId)
        builder.method("POST", HttpRequest.BodyPublishers.ofString(Json.write(body)))

        val response = try {
            http.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream())
        } catch (e: HttpTimeoutException) {
            throw ApiTimeoutException("POST $path timed out before the stream opened", e)
        } catch (e: IOException) {
            throw ApiConnectionException("POST $path failed before a response arrived", e)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw ApiConnectionException("POST $path was interrupted", e)
        }

        // The status is checked BEFORE returning, so an authentication or
        // entitlement failure throws here rather than yielding a stream that
        // ends immediately and looks like a model with nothing to say.
        if (response.statusCode() !in 200..299) {
            val text = response.body().use { readAllQuietly(it) }
            throw Errors.fromResponse(response.statusCode(), collapseHeaders(response), text)
        }
        return ChatStream(response.body())
    }

    private fun sleepBefore(attempt: Int, retryAfterSeconds: Double?) {
        val wait = options.retry.backoff(attempt, retryAfterSeconds)
        try {
            Thread.sleep(maxOf(0L, wait.toMillis()))
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw ApiConnectionException("interrupted while backing off", e)
        }
    }

    /**
     * Resolve a redirect this client is willing to follow, or null.
     *
     * A cross-origin redirect is never followed with the credential
     * attached, because the destination is chosen by the response, not by
     * the caller -- that is how an API key ends up in someone else's access
     * log.
     */
    private fun redirectTarget(status: Int, headers: Map<String, String>, from: URI): URI? {
        if (status !in 300..399 || !options.followRedirects) return null
        val location = headers["location"]?.takeIf { it.isNotBlank() } ?: return null
        val target = try {
            from.resolve(location)
        } catch (e: IllegalArgumentException) {
            return null
        }
        val sameOrigin = target.scheme == from.scheme &&
            target.host == from.host &&
            target.port == from.port
        return if (sameOrigin) target else null
    }

    private companion object {
        const val MAX_REDIRECTS = 5

        fun collapseHeaders(response: HttpResponse<*>): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            for ((name, values) in response.headers().map()) {
                if (values.isNotEmpty()) out[name.lowercase()] = values[0]
            }
            return out
        }

        fun readAllQuietly(stream: InputStream): String = try {
            String(stream.readAllBytes(), StandardCharsets.UTF_8)
        } catch (e: IOException) {
            ""
        }
    }
}

/** Build a client from the environment alone. */
public fun eventiumFromEnvironment(): Eventium = Eventium(EventiumOptions())

/** Build a client with an explicit API key. */
public fun eventiumWithApiKey(apiKey: String, baseUrl: String? = null): Eventium =
    Eventium(EventiumOptions(apiKey = apiKey, baseUrl = baseUrl))
