import ai.eventium.sdk.Contract
import ai.eventium.sdk.Eventium
import ai.eventium.sdk.EventiumOptions
import ai.eventium.sdk.Page
import ai.eventium.sdk.Version

/**
 * What a consumer must be able to do with the published jar, and nothing more.
 *
 * Every check here is one that passing tests inside the module would NOT
 * catch: the contract is read from the jar rather than from
 * src/main/resources, and the credential redaction is exercised through the
 * public surface a caller actually has.
 */
fun main() {
    check(Contract.version().isNotEmpty()) { "no embedded contract in the jar" }

    val client = Eventium(EventiumOptions(apiKey = "evk_ci_placeholder", env = { null }))
    check("evk_ci_placeholder" !in client.toString()) {
        "the credential is reachable through Eventium.toString"
    }
    check("evk_ci_placeholder" !in client.options.toString()) {
        "the credential is reachable through EventiumOptions.toString"
    }

    // The defect that made a populated response read as an empty account,
    // exercised through the public API a consumer has.
    check(Page.items(mapOf("keys" to listOf(1, 2))).size == 2) {
        "the page reader does not read the keys collection"
    }

    check(client.contractVersion == Contract.version())
    println("kotlin consumer ok ${Version.VERSION} ${Contract.version()}")
}
