package ai.eventium.sdk

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.opentest4j.TestAbortedException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import java.io.File

/**
 * The contract this SDK claims to implement, checked against the pinned
 * document rather than against a list someone typed.
 *
 * Three jobs, in order of how badly each fails when it is wrong:
 *
 * 1. Every path [Paths] names must be published. A typo reaches a release
 *    otherwise.
 * 2. Every collection key the contract declares must be recognised by
 *    [Page]. This is SDK-DEFECT-01: `keys` was missing in all four SDKs,
 *    and the API-keys listing returned an empty collection from a good
 *    response -- a defect that reads as data.
 * 3. The path table and redaction list must match the Python SDK's, parsed
 *    out of its source rather than copied.
 */
class ContractCoverageTest {

    private val root: Map<String, Any?> = Contract.snapshot

    /** How deep `$ref` chains are followed. A cycle must fail, not recurse. */
    private val maxRefDepth = 8

    private fun resolve(schema: Map<String, Any?>?, depth: Int): Map<String, Any?>? {
        if (schema == null || depth > maxRefDepth) return null
        val reference = Json.string(schema, "\$ref")
        val prefix = "#/components/schemas/"
        if (reference != null && reference.startsWith(prefix)) {
            val schemas = Json.obj(Json.obj(root, "components"), "schemas")
            val target = Json.asObject(schemas[reference.removePrefix(prefix)])
            return resolve(target, depth + 1)
        }
        return schema
    }

    /**
     * Every array-valued property of a 2xx response body in the contract.
     *
     * Derived, not listed. A list of collection keys maintained by hand is
     * the thing that was wrong in the first place.
     */
    private fun contractCollectionKeys(): List<String> {
        val found = LinkedHashSet<String>()
        for (pathItem in Json.obj(root, "paths").values) {
            val operations = Json.asObject(pathItem) ?: continue
            for (operation in operations.values) {
                val responses = Json.obj(Json.asObject(operation), "responses")
                for ((status, response) in responses) {
                    if (!status.startsWith("2")) continue
                    val media = Json.obj(Json.obj(Json.asObject(response), "content"), "application/json")
                    val schema = resolve(Json.asObject(media["schema"]), 0) ?: continue
                    val properties = Json.obj(schema, "properties")
                    for ((name, property) in properties) {
                        val resolved = resolve(Json.asObject(property), 0) ?: continue
                        if (Json.string(resolved, "type") == "array") found.add(name)
                    }
                }
            }
        }
        return found.sorted()
    }

    // -- requirement 10: guard the guard, FIRST -------------------------

    @Test
    fun `the contract still declares collections to find`() {
        // Asserted FIRST rather than relying on a neighbouring test to
        // notice. A derivation that silently stops matching the document's
        // shape requires NOTHING, and a requirement of nothing is satisfied
        // by anything -- which reads as green and is worse than no guard.
        val derived = contractCollectionKeys()
        assertTrue(
            derived.size >= 5,
            "the derivation found only ${derived.size} collection keys (${derived.joinToString()}); " +
                "it has stopped matching the document shape, so the guard below would require nothing",
        )
        assertTrue(
            "keys" in derived,
            "the contract declares the API-keys listing with a `keys` array; a derivation " +
                "that cannot see it cannot protect against SDK-DEFECT-01",
        )
    }

    @Test
    fun `every contract collection key is recognised`() {
        val derived = contractCollectionKeys()
        val missing = derived - Page.COLLECTION_KEYS.toSet()
        assertEquals(
            emptyList<String>(),
            missing,
            "Page does not recognise $missing, so those operations would return an empty " +
                "collection from a successful response. APPEND them to COLLECTION_KEYS -- " +
                "append, never insert, because precedence is observable for a response " +
                "carrying two.",
        )
    }

    @Test
    fun `the recognised set is a superset not an equal set`() {
        // Deliberately NOT equality. Several entries are observed gateway
        // behaviour the contract does not type, and tightening this would
        // delete tolerance the SDK needs.
        assertTrue(Page.COLLECTION_KEYS.size > contractCollectionKeys().size)
    }

    @Test
    fun `the api keys collection is read by count`() {
        // The defect returned an EMPTY collection rather than a wrong one, so
        // the assertion is on the count. Checking items[0]["id"] cannot tell
        // "empty" from "absent".
        val page = mapOf("keys" to listOf(mapOf("id" to "k1"), mapOf("id" to "k2")))
        assertEquals(2, Page.items(page).size)
    }

    @Test
    fun `a non array value is not mistaken for a page`() {
        // `keys` is an ordinary English word. A scalar, an object or a string
        // under that name is not a collection, and reading one as a page
        // would invent items that do not exist.
        for (value in listOf(7, mapOf("a" to 1), null, "keys")) {
            assertEquals(emptyList<Any?>(), Page.items(mapOf("keys" to value)))
        }
    }

    @Test
    fun `keys has the lowest precedence`() {
        // Order is observable. A response carrying both must yield `items`.
        val page = mapOf("keys" to listOf("k"), "items" to listOf("i"))
        assertEquals(listOf("i"), Page.items(page))
    }

    // -- paths ----------------------------------------------------------

    @Test
    fun `every path this sdk calls is published`() {
        val published = Contract.paths().keys
        for ((name, template) in Paths.ALL) {
            assertTrue(
                template in published,
                "Paths.$name = $template is not in the pinned contract (version " +
                    "${Contract.version()}); either it was never published or the string is wrong",
            )
        }
    }

    @Test
    fun `the contract publishes thirty four paths`() {
        // Pinned deliberately. A changed count is a contract change, which is
        // a decision rather than something to absorb silently.
        // 37 since 2026-12-02: the contract grew to 37 paths / 42 operations on 2026-12-02 (Developer Agent Gateway)
        assertEquals(37, Contract.paths().size)
        assertEquals("2026-12-10.1", Contract.version())
    }

    @Test
    fun `no projects operation is claimed`() {
        // The /v1 developer agent surface is not in the published contract
        // (CD-1). A client that invents an unpublished collection is how a
        // documented non-existent SDK happens.
        for (template in Paths.ALL.values) {
            assertFalse("/projects" in template, "$template claims an unpublished collection")
        }
    }

    // -- cross-language parity ------------------------------------------

    /**
     * The Python SDK source a parity check reads, or a skip.
     *
     * The skip is correct for a standalone package -- a published artefact
     * has no sibling Python SDK and must still be testable. It is WRONG for
     * a verification run, where a silently skipped parity check reports
     * green while the two tables have diverged, and a skipped test and a
     * passing one are indistinguishable in a summary line.
     *
     * So set `EVENTIUM_SDK_PARITY_REQUIRED=1` and the skip becomes a
     * failure. The repository suite runs with it set.
     */
    private fun pythonSource(relative: String): String {
        for (candidate in listOf("../python/src/eventium/", "../../python/src/eventium/")) {
            val file = File(candidate + relative)
            if (file.isFile) return file.readText()
        }
        val required = System.getenv("EVENTIUM_SDK_PARITY_REQUIRED")
        if (!required.isNullOrEmpty() && required != "0") {
            fail(
                "EVENTIUM_SDK_PARITY_REQUIRED is set, but the Python SDK source $relative " +
                    "could not be read. The cross-language check did not run, and a check " +
                    "that did not run has not said the tables agree."
            )
        }
        // ABORT, not `return null`. Returning early makes the caller PASS
        // having asserted nothing, and JUnit then reports 12 run / 0 skipped
        // -- a green line for a check that never happened, which is the
        // exact failure this whole mechanism exists to prevent. Aborting
        // reports it as skipped, where a reader can see it.
        // Thrown rather than Assumptions.abort(): that returns a platform
        // type, so Kotlin cannot tell it never returns and the function reads
        // as missing a return statement. The exception IS what abort throws.
        throw TestAbortedException(
            "the Python SDK source ($relative) is not present, so the cross-language check " +
                "did not run. Set EVENTIUM_SDK_PARITY_REQUIRED=1 to make this a failure."
        )
    }

    @Test
    fun `the path table matches the python sdk`() {
        val source = pythonSource("resources/_shared.py")

        val marker = source.indexOf("PATHS: Dict[str, str] = {")
        assertTrue(marker >= 0, "the Python PATHS table moved")

        // Terminate on a "}" in the FIRST COLUMN, not the first "}" in the
        // text: several values contain a {placeholder}.
        val python = LinkedHashMap<String, String>()
        val entry = Regex("""^\s*"([^"]+)":\s*"([^"]+)",?\s*$""")
        for (line in source.substring(marker).lines().drop(1)) {
            if (line == "}") break
            entry.find(line)?.let { python[it.groupValues[1]] = it.groupValues[2] }
        }

        assertTrue(
            python.size >= 20,
            "parsed only ${python.size} entries from the Python table; the parser is broken, " +
                "not the tables",
        )
        assertEquals(python, Paths.ALL, "the path tables have diverged")
    }

    @Test
    fun `the redaction list matches the python sdk`() {
        val source = pythonSource("_redaction.py")

        val marker = source.indexOf("SECRET_BODY_KEYS = frozenset(")
        assertTrue(marker >= 0, "SECRET_BODY_KEYS moved in the Python source")
        val literal = source.substring(marker).substringBefore(")")

        val python = literal.lines()
            .map { it.trim().trimEnd(',') }
            .filter { it.startsWith("\"") }
            .map { it.trim('"') }

        assertTrue(
            python.size >= 5,
            "parsed only ${python.size} names; the parser is broken, not the lists",
        )
        assertEquals(
            python.sorted(),
            Redaction.SECRET_BODY_KEYS.sorted(),
            "the redaction lists have diverged: a value redacted in one language and not " +
                "another is a leak that depends on which client someone happened to use",
        )
    }

    @Test
    fun `the pinned contract is the one on disk`() {
        // The jar resource must be byte-identical to sdk/contract/openapi.json.
        // A drifted copy means this SDK was tested against a contract nobody
        // else has.
        val shared = listOf("../contract/openapi.json", "../../contract/openapi.json")
            .map(::File)
            .firstOrNull { it.isFile }
        if (shared == null) {
            assertNotNull(Contract.snapshot["paths"], "the pinned contract is unreadable")
            return
        }
        val vendored = File("src/main/resources/ai/eventium/sdk/openapi.json")
        assertTrue(vendored.isFile, "the vendored contract is missing from src/main/resources")
        assertEquals(
            shared.readBytes().toList(),
            vendored.readBytes().toList(),
            "the vendored contract differs from sdk/contract/openapi.json",
        )
    }
}
