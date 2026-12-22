package ai.eventium.sdk

import java.nio.charset.StandardCharsets

/**
 * The package version.
 *
 * Kept in one place and asserted against `pom.xml` by `PackageMetadataTest`,
 * so a published jar whose manifest and `VERSION` disagree is not possible.
 */
public object Version {
    /** The released version of this SDK. */
    public const val VERSION: String = "0.1.0"
}

/**
 * The pinned contract this release was built and tested against.
 *
 * Shipped inside the jar so a client can state which contract it implements
 * without reaching the network, and so a drift check can compare the pinned
 * copy against the live one. The resource is byte-identical to
 * `sdk/contract/openapi.json`, and a test asserts that by digest.
 */
public object Contract {

    private const val RESOURCE = "/ai/eventium/sdk/openapi.json"

    /**
     * The pinned OpenAPI document, parsed once and cached.
     *
     * Deeply immutable, because this is shared state: a caller mutating it
     * would change what every other caller sees the contract to be.
     */
    public val snapshot: Map<String, Any?> by lazy { load() }

    /** The `info.version` of the pinned contract, e.g. `2026-12-10.1`. */
    @JvmStatic
    public fun version(): String = Json.string(Json.obj(snapshot, "info"), "version") ?: ""

    /** The paths the pinned contract publishes. */
    @JvmStatic
    public fun paths(): Map<String, Any?> = Json.obj(snapshot, "paths")

    private fun load(): Map<String, Any?> {
        val stream = Contract::class.java.getResourceAsStream(RESOURCE)
            ?: throw ApiResponseException(
                "the pinned contract is missing from the jar at $RESOURCE; " +
                    "the build did not include src/main/resources"
            )
        val text = stream.use { String(it.readAllBytes(), StandardCharsets.UTF_8) }
        return Json.immutableMap(Json.parseObject(text))
    }
}
