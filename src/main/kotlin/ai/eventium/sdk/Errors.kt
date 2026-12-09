package ai.eventium.sdk

/**
 * Translation of a non-2xx response into a typed exception.
 *
 * The gateway speaks **three** error dialects, and a client that understands
 * only one reports the other two as "unknown error":
 *
 * 1. `eventium.error.v1` -- the canonical envelope
 *    (`{"error":{"schema_version","code","message","retryable","request_id",
 *    "details"}}`), emitted by application handlers and the only one the
 *    published contract describes;
 * 2. a flat `{"error":"Invalid API key"}`, emitted by the credential layer
 *    *before* a handler runs. Observed live on 2026-11-11 for every 401, and
 *    absent from the contract;
 * 3. the framework's own `{"code":405,"message":...}` for a path the gateway
 *    does not route at all.
 *
 * [fromResponse] normalises all three, so [ApiStatusException.code] and
 * [ApiStatusException.retryable] mean the same thing wherever the failure
 * came from -- and the same thing they mean in the other official SDKs.
 */
internal object Errors {

    /**
     * Parse `Retry-After`; delta-seconds only.
     *
     * The HTTP-date form is deliberately not honoured: acting on an absolute
     * timestamp means trusting the client clock, and a skewed clock turns a
     * polite wait into either a hot loop or a hang.
     */
    fun parseRetryAfter(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val value = raw.trim().toDoubleOrNull() ?: return null
        return if (value < 0) null else value
    }

    private fun header(headers: Map<String, String>?, name: String): String {
        if (headers == null) return ""
        headers[name]?.let { return it }
        for ((key, value) in headers) {
            if (key.equals(name, ignoreCase = true)) return value
        }
        return ""
    }

    fun fromResponse(
        status: Int,
        headers: Map<String, String>,
        rawBody: String?,
    ): ApiStatusException {
        var code: String? = null
        var retryable = status in RetryPolicy.RETRYABLE_STATUSES
        var retryableStated = false
        var requestId: String? = header(headers, "x-request-id").ifEmpty { null }
        var capability: String? = null
        val details = LinkedHashMap<String, Any?>()
        var message = ""

        val payload: Map<String, Any?>? =
            if (rawBody.isNullOrBlank()) {
                null
            } else {
                try {
                    Json.asObject(Json.parse(rawBody))
                } catch (e: Json.JsonException) {
                    // Not JSON. The raw text becomes the message below, which
                    // is more useful than reporting a parse failure.
                    null
                }
            }

        if (payload != null) {
            when (val error = payload["error"]) {
                is Map<*, *> -> {
                    @Suppress("UNCHECKED_CAST")
                    val envelope = error as Map<String, Any?>
                    code = Json.string(envelope, "code")
                    message = Json.string(envelope, "message") ?: ""
                    Json.bool(envelope, "retryable")?.let {
                        retryable = it
                        retryableStated = true
                    }
                    Json.string(envelope, "request_id")?.takeIf { it.isNotEmpty() }?.let {
                        requestId = it
                    }
                    details.putAll(Json.obj(envelope, "details"))
                    capability = Json.string(envelope, "capability")
                }
                is String -> message = error // Credential-layer dialect.
            }

            if (message.isEmpty()) {
                for (key in listOf("message", "detail", "error_description")) {
                    val value = Json.string(payload, key)
                    if (!value.isNullOrEmpty()) {
                        message = value
                        break
                    }
                }
            }

            if (code.isNullOrEmpty()) {
                // The framework puts the numeric status in "code"; that is not
                // a machine-readable error code and must not be presented as
                // one, so only a String is accepted here.
                Json.string(payload, "code")?.takeIf { it.isNotEmpty() }?.let { code = it }
            }

            Json.string(payload, "detail")
                ?.takeIf { it.isNotEmpty() && it != message }
                ?.let { details.putIfAbsent("detail", it) }
        }

        if (message.isEmpty() && status in 300..399) {
            val location = header(headers, "location")
            message = "the gateway answered $status and this client does not follow that " +
                "redirect; Location was " + (if (location.isEmpty()) "(none)" else "\"$location\"")
            if (code.isNullOrEmpty()) code = "UNEXPECTED_REDIRECT"
        }

        if (message.isEmpty()) {
            val trimmed = rawBody?.trim().orEmpty()
            message = if (trimmed.isEmpty()) "HTTP $status" else trimmed.take(500)
        }

        val fields = ErrorFields(
            status = status,
            message = message,
            code = code,
            retryable = retryable,
            retryableStated = retryableStated,
            requestId = requestId,
            capability = capability,
            retryAfterSeconds = parseRetryAfter(header(headers, "retry-after")),
            details = Json.immutableMap(details),
            headers = Redaction.headers(headers),
            body = rawBody,
        )

        return when {
            status == 400 -> BadRequestException(fields)
            status == 401 -> AuthenticationException(fields)
            status == 403 -> PermissionDeniedException(fields)
            status == 404 -> NotFoundException(fields)
            status == 409 -> ConflictException(fields)
            status == 422 -> UnprocessableEntityException(fields)
            status == 429 -> RateLimitException(fields)
            status == 503 -> ServiceUnavailableException(fields)
            status in 300..399 -> UnexpectedRedirectException(fields)
            status >= 500 -> ServerException(fields)
            else -> ApiStatusException(fields)
        }
    }
}
