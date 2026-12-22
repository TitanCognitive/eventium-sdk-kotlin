package ai.eventium.sdk

/**
 * Reading a collection out of a page response.
 *
 * **SDK-DEFECT-01.** `keys` was missing from [COLLECTION_KEYS] in all four
 * official SDKs until 2026-11-12, which made the API-keys listing return an
 * empty collection from a perfectly good response -- indistinguishable from
 * an account with no keys, and so a defect that reads as data.
 *
 * The guard against a repeat is not vigilance but
 * `ContractCoverageTest.everyContractCollectionKeyIsRecognised`, which
 * DERIVES the required set from the pinned contract instead of trusting this
 * list to be complete.
 *
 * Order is precedence and is observable for a response carrying two
 * recognised keys, so entries are APPENDED, never inserted.
 */
public object Page {

    /** Keys under which the gateway returns a collection. Order is precedence. */
    public val COLLECTION_KEYS: List<String> = listOf(
        "items", "data", "results", "threads", "scopes", "tools",
        "skills", "endpoints", "deliveries", "events", "listings", "keys",
        // api_key_scopes/models added 2026-12-02 with the 37/42 re-pin; appended, never inserted.
        "api_key_scopes", "models",
        // access_overlays/privileged_grants added for the 2026-12-09.3 re-pin:
        // CapabilityDocumentV1 (GET /api/me/capabilities) gained them; append so a
        // 200 never reads as []. SDK-DEFECT-01. Appended, never inserted.
        "access_overlays", "privileged_grants",
    )

    private val CURSOR_KEYS = listOf("next_cursor", "nextCursor", "cursor", "next")

    /**
     * The collection inside a page response, or an empty list.
     *
     * A bare list is a collection. An object is searched for the first
     * recognised key whose value **is a list** -- the value check matters
     * because `keys` is an ordinary English word and some other response may
     * use it for a scalar or an object, which is not a page.
     */
    @JvmStatic
    public fun items(page: Any?): List<Any?> {
        if (page is List<*>) return page
        if (page !is Map<*, *>) return emptyList()
        for (key in COLLECTION_KEYS) {
            val value = page[key]
            if (value is List<*>) return value
        }
        return emptyList()
    }

    /** The opaque cursor for the next page, if there is one. */
    @JvmStatic
    public fun nextCursor(page: Any?): String? {
        if (page !is Map<*, *>) return null
        for (key in CURSOR_KEYS) {
            val value = page[key]
            if (value is String && value.isNotEmpty()) return value
        }
        return null
    }

    /**
     * The objects inside a page, dropping any entry that is not an object.
     *
     * Convenience for the common case; [items] stays available for a
     * collection of scalars.
     */
    @Suppress("UNCHECKED_CAST")
    @JvmStatic
    public fun objects(page: Any?): List<Map<String, Any?>> =
        items(page).filterIsInstance<Map<*, *>>().map { it as Map<String, Any?> }
}
