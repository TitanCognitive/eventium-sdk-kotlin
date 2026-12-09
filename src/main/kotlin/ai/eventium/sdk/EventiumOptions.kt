package ai.eventium.sdk

import java.net.URI
import java.net.URISyntaxException
import java.time.Duration

/**
 * Resolved client configuration.
 *
 * Kotlin named arguments and defaults replace the Java SDK's builder: the
 * same construction reads as one expression here, and a forgotten field is a
 * compile error rather than a half-built object.
 *
 * Explicit values win over environment variables, so a process that exports
 * `EVENTIUM_API_KEY` for one purpose can still construct a client for another
 * credential without unsetting it.
 *
 * Every validation happens at construction, before any network call, so a
 * misconfiguration never consumes a retry budget or produces a confusing 401.
 */
public class EventiumOptions @JvmOverloads constructor(
    baseUrl: String? = null,
    apiKey: String? = null,
    bearerToken: String? = null,
    /** How long to wait for a connection. */
    public val connectTimeout: Duration = Duration.ofSeconds(10),
    /** How long to wait for a complete non-streaming response. */
    public val requestTimeout: Duration = Duration.ofSeconds(60),
    /** How long a chat stream may remain open. */
    public val streamTimeout: Duration = Duration.ofMinutes(5),
    /** The retry policy. */
    public val retry: RetryPolicy = RetryPolicy.defaults(),
    /** Headers added to every request. */
    defaultHeaders: Map<String, String> = emptyMap(),
    /**
     * Whether to follow redirects.
     *
     * Off by default: a redirect that changes origin would carry the
     * credential somewhere the caller did not name.
     */
    public val followRedirects: Boolean = false,
    /** Environment lookup, replaceable so tests never touch the real one. */
    env: (String) -> String? = { System.getenv(it) },
) {

    public companion object {
        /** The production gateway. */
        public const val DEFAULT_BASE_URL: String = "https://api.eventium.ai"

        public const val ENV_API_KEY: String = "EVENTIUM_API_KEY"
        public const val ENV_BEARER_TOKEN: String = "EVENTIUM_BEARER_TOKEN"
        public const val ENV_BASE_URL: String = "EVENTIUM_BASE_URL"

        /**
         * Hosts for which a plaintext `http://` base URL is accepted.
         *
         * Anywhere else, sending a credential without TLS is refused rather
         * than warned about. Matching is on the parsed HOST, never on a
         * prefix or suffix of the URL: `https://localhost.evil.test` and
         * `http://127.0.0.1.evil.test` both contain a local host name and
         * neither is one.
         */
        internal val LOCAL_HOSTS: Set<String> =
            setOf("localhost", "127.0.0.1", "::1", "[::1]", "0.0.0.0")

        private fun clean(value: String?): String? = value?.trim()?.ifEmpty { null }

        internal fun normaliseBaseUrl(value: String): String {
            val uri = try {
                URI(value)
            } catch (e: URISyntaxException) {
                throw EventiumConfigException(
                    "baseUrl must be an absolute http(s) URL, received $value"
                )
            }
            val scheme = uri.scheme
            if (scheme == null || !(scheme.equals("http", true) || scheme.equals("https", true))) {
                throw EventiumConfigException("baseUrl must be an http(s) URL, received $value")
            }
            if (uri.host == null) {
                throw EventiumConfigException("baseUrl must include a host, received $value")
            }
            if (uri.query != null || uri.fragment != null) {
                throw EventiumConfigException("baseUrl must not carry a query string or fragment")
            }
            // Trailing slashes are stripped so joining a path cannot double one.
            return value.trimEnd('/')
        }

        private fun assertTransportIsSafe(baseUrl: String, hasCredential: Boolean) {
            val uri = URI.create(baseUrl)
            if (uri.scheme.equals("https", true) || !hasCredential) return
            val host = uri.host?.lowercase().orEmpty()
            if (host in LOCAL_HOSTS) return
            throw EventiumConfigException(
                "Refusing to send an Eventium credential over plaintext http:// to $host. " +
                    "Use https://, or point baseUrl at localhost for a local gateway."
            )
        }
    }

    /** The configured API key, or null. Never logged; see [toString]. */
    public val apiKey: String?

    /** The configured bearer token, or null. Never logged. */
    public val bearerToken: String?

    /** The normalised base URL, without a trailing slash. */
    public val baseUrl: String

    /** Headers added to every request, immutable. */
    public val defaultHeaders: Map<String, String>

    init {
        val key = clean(apiKey) ?: clean(env(ENV_API_KEY))
        val bearer = clean(bearerToken) ?: clean(env(ENV_BEARER_TOKEN))
        if (key != null && bearer != null) {
            throw EventiumConfigException(
                "Pass either apiKey or bearerToken, not both: the gateway accepts one " +
                    "credential per request, and sending two makes which one authorised " +
                    "the call unanswerable from the client side."
            )
        }
        this.apiKey = key
        this.bearerToken = bearer

        this.baseUrl = normaliseBaseUrl(
            clean(baseUrl) ?: clean(env(ENV_BASE_URL)) ?: DEFAULT_BASE_URL
        )
        assertTransportIsSafe(this.baseUrl, key != null || bearer != null)

        requirePositive(connectTimeout, "connectTimeout")
        requirePositive(requestTimeout, "requestTimeout")
        requirePositive(streamTimeout, "streamTimeout")

        val headers = LinkedHashMap<String, String>(defaultHeaders.size)
        for ((name, value) in defaultHeaders) {
            // EXACTLY the two credential headers, not the whole redaction
            // list: `cookie` and `x-csrf-token` are redacted in logs but are
            // legitimate things for a caller to set, and refusing them would
            // break browser-adjacent use for no security gain.
            when (name.lowercase()) {
                "x-api-key", "authorization" -> throw EventiumConfigException(
                    "Set the credential with apiKey or bearerToken, not through " +
                        "defaultHeaders: a credential passed as a header bypasses redaction " +
                        "and the transport-safety check."
                )
            }
            headers[name] = value
        }
        this.defaultHeaders = java.util.Collections.unmodifiableMap(headers)
    }

    /** Whether a credential was configured. Not whether it WORKS. */
    public val isAuthenticated: Boolean get() = apiKey != null || bearerToken != null

    /** The credential header for a request, or null when there is no credential. */
    internal fun credentialHeader(): Pair<String, String>? = when {
        apiKey != null -> "X-Api-Key" to apiKey
        bearerToken != null -> "Authorization" to "Bearer $bearerToken"
        else -> null
    }

    /** A copy with one field replaced; everything else is carried over. */
    public fun copy(
        baseUrl: String? = this.baseUrl,
        apiKey: String? = this.apiKey,
        bearerToken: String? = this.bearerToken,
        connectTimeout: Duration = this.connectTimeout,
        requestTimeout: Duration = this.requestTimeout,
        streamTimeout: Duration = this.streamTimeout,
        retry: RetryPolicy = this.retry,
        defaultHeaders: Map<String, String> = this.defaultHeaders,
        followRedirects: Boolean = this.followRedirects,
    ): EventiumOptions = EventiumOptions(
        baseUrl = baseUrl,
        apiKey = apiKey,
        bearerToken = bearerToken,
        connectTimeout = connectTimeout,
        requestTimeout = requestTimeout,
        streamTimeout = streamTimeout,
        retry = retry,
        defaultHeaders = defaultHeaders,
        followRedirects = followRedirects,
        // The credential is already resolved, so the environment must not be
        // consulted again -- doing so would let an exported key reappear in a
        // copy that deliberately cleared it.
        env = { null },
    )

    /**
     * Configuration without any credential.
     *
     * The key is reported as a masked fingerprint carrying its length,
     * because "the key I configured is 0 characters long" is the most common
     * cause of a 401 and cannot be read off a fully blanked value.
     */
    override fun toString(): String =
        "EventiumOptions(baseUrl=$baseUrl, credential=" +
            (when {
                apiKey != null -> "apiKey ${Redaction.mask(apiKey)}"
                bearerToken != null -> "bearerToken ${Redaction.mask(bearerToken)}"
                else -> "none"
            }) +
            ", connectTimeout=$connectTimeout, requestTimeout=$requestTimeout" +
            ", streamTimeout=$streamTimeout, retry=$retry" +
            ", defaultHeaders=${Redaction.headers(defaultHeaders)}" +
            ", followRedirects=$followRedirects)"
}

private fun requirePositive(value: Duration, name: String) {
    if (value.isZero || value.isNegative) {
        throw EventiumConfigException("$name must be greater than zero, received $value")
    }
}
