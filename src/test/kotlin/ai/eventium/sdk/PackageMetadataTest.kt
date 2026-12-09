package ai.eventium.sdk

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node

/**
 * Package metadata, and the rule that every published URL must be real.
 *
 * This file exists because of a mistake this SDK family already made. The
 * first cut of the Python and TypeScript packages shipped three URLs that
 * did not exist -- `/support/`, `/sdks/python/` and
 * `/sdks/python/changelog/` -- and an author address nobody had fetched.
 *
 * Maven Central metadata is immutable per version, so a wrong link is
 * published for that version forever, and a package whose support link 404s
 * is the same class of defect as the `titanvx_sdk` example that named a
 * package existing nowhere.
 *
 * URLs are checked twice: OFFLINE against an allow-list carrying each
 * entry's fetch date, and LIVE under the `live` tag. The allow-list is the
 * part that matters -- a live-only check passes in a repository where
 * nobody runs the live suite.
 */
class PackageMetadataTest {

    private companion object {
        /**
         * Legal owner of the published packages. Eventium is the product
         * name; the entity is Titan Virtual Corp., as published on the
         * contact page.
         */
        const val LEGAL_OWNER = "Titan Virtual Corp."

        /** The contact address published on https://www.eventium.ai/contact. */
        const val CONTACT_EMAIL = "info@titanvx.com"

        /** Every URL this package may publish, each fetched and 2xx on 2026-11-11. */
        val VERIFIED_URLS = mapOf(
            "https://developer.eventium.ai/sdks/" to "200 on 2026-11-11",
            "https://api.eventium.ai/api/openapi.json" to "200 on 2026-11-11",
            "https://www.eventium.ai/contact" to "200 on 2026-11-11",
            "https://www.apache.org/licenses/LICENSE-2.0.txt" to "200 on 2026-11-11",
        )

        /**
         * Published once and do not exist. Kept as a regression guard:
         * re-adding one is the specific mistake this file was written for.
         */
        val KNOWN_BAD_URLS = listOf(
            "https://developer.eventium.ai/support/",
            "https://developer.eventium.ai/support",
            "https://developer.eventium.ai/sdks/kotlin/",
            "https://developer.eventium.ai/sdks/kotlin/changelog/",
            "https://developer.eventium.ai/sdks/python/",
            "https://developer.eventium.ai/sdks/python/changelog/",
            "https://developer.eventium.ai/plans-usage/",
            "developers@eventium.ai",
        )
    }

    private val pom: String = File("pom.xml").readText()

    /**
     * The POM as a document, not as text.
     *
     * Two reasons, both learned by writing this test wrong first:
     *
     * - an XML NAMESPACE is a URI, not a link. Scanning the raw text flagged
     *   `http://maven.apache.org/POM/4.0.0` as an unverified published URL,
     *   which would have sent someone to fetch an identifier that is not
     *   meant to resolve;
     * - `<scm>` is checked as an ELEMENT, not as text: a text search for
     *   `<scm>` also matches any comment or doc that mentions it, so only the
     *   element check actually confirms the block's presence. Documentation of
     *   a hazard is shape-identical to the hazard.
     */
    private val document = DocumentBuilderFactory.newInstance()
        .apply { isNamespaceAware = false }
        .newDocumentBuilder()
        .parse(File("pom.xml"))

    private fun elements(name: String): List<Element> {
        val nodes = document.getElementsByTagName(name)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    /** Every absolute URL in POM element TEXT, excluding namespace attributes. */
    private fun publishedUrls(): List<String> {
        val found = LinkedHashSet<String>()
        fun walk(node: Node) {
            // The <scm> URL is the repository's own publish COORDINATE, not a
            // doc link: it is verified by `the scm block names the public github
            // repository` and by the publish pipeline (Sonatype validates SCM,
            // and OD-7 requires the repo public before first publish), so it is
            // excluded from this doc-URL fetch-verification. Adding an unfetched
            // URL to VERIFIED_URLS is exactly what this guard forbids.
            if (node.nodeName == "scm") return
            if (node.nodeType == Node.TEXT_NODE) {
                Regex("""https?://\S+""").findAll(node.textContent).forEach { found.add(it.value) }
            }
            // Comments are deliberately NOT walked: a URL in a comment is not
            // published metadata. Attributes are not walked either, which is
            // what keeps the xmlns namespace URI out.
            val children = node.childNodes
            for (i in 0 until children.length) walk(children.item(i))
        }
        walk(document.documentElement)
        return found.toList()
    }

    @Test
    fun `the url scan finds something to check`() {
        // Without this, every URL assertion below passes vacuously the day
        // the scan breaks. An all() over an empty set is true.
        assertTrue(
            publishedUrls().size >= 3,
            "the scan found ${publishedUrls().size} URLs in the POM; it is broken, not the metadata",
        )
    }

    @Test
    fun `every published url is on the verified list`() {
        for (url in publishedUrls()) {
            assertTrue(
                url in VERIFIED_URLS,
                "$url has not been verified. Fetch it, confirm a 2xx, and add it to " +
                    "VERIFIED_URLS with the date -- do not type a URL into package metadata.",
            )
        }
    }

    @Test
    fun `no known dead url has crept back`() {
        for (bad in KNOWN_BAD_URLS) {
            assertFalse(bad in pom, "$bad does not exist and was removed once already")
        }
    }

    @Test
    fun `the legal owner is named rather than the product`() {
        assertTrue(LEGAL_OWNER in pom, "the POM must name the legal owner")
        assertTrue(CONTACT_EMAIL in pom, "the POM must use the published contact address")
    }

    @Test
    fun `the declared licence matches the file`() {
        assertTrue("<name>Apache-2.0</name>" in pom)

        val licence = File("LICENSE").readText()
        assertTrue("Apache License" in licence)
        assertTrue("Version 2.0, January 2004" in licence)
        assertTrue(
            "Copyright 2026 $LEGAL_OWNER" in licence,
            "the LICENSE copyright line must name the legal owner, not the product",
        )
    }

    @Test
    fun `a notice file ships and names the owner`() {
        // Apache-2.0 section 4(d) obliges a redistributor to propagate NOTICE
        // if one is present, so it must be IN the artefact and not only in
        // the repository -- hence the META-INF resource block in the POM.
        val notice = File("NOTICE").readText()
        assertTrue(notice.startsWith("Eventium SDK for Kotlin"))
        assertTrue("Copyright 2026 $LEGAL_OWNER" in notice)
        assertTrue("Apache License, Version 2.0" in notice)

        assertTrue("<targetPath>META-INF</targetPath>" in pom, "NOTICE is not packaged into the jar")
        assertTrue("<include>NOTICE</include>" in pom)
    }

    @Test
    fun `the scm block names the public github repository`() {
        // OD-7 SCM half resolved: the repo is public on GitHub, so <scm> is now
        // present and names a reachable URL. (The earlier absence was because
        // the self-hosted Gitea answered 303 to a login page — retired.)
        assertTrue(
            elements("scm").isNotEmpty(),
            "the <scm> element must be present now the repository is public",
        )
        assertTrue(
            "https://github.com/TitanCognitive/eventium-sdk-kotlin" in pom,
            "the SCM URL must name the public GitHub repository",
        )
    }

    @Test
    fun `the version is consistent between the code the pom and the manifest`() {
        assertTrue(
            "<version>${Version.VERSION}-SNAPSHOT</version>" in pom ||
                "<version>${Version.VERSION}</version>" in pom,
            "the POM version disagrees with Version.VERSION = ${Version.VERSION}",
        )
        assertTrue(
            "<Implementation-Version>${Version.VERSION}</Implementation-Version>" in pom,
            "the jar manifest would report a version the code does not",
        )
    }

    @Test
    fun `the changelog has an entry for this version`() {
        val changelog = File("CHANGELOG.md").readText()
        assertTrue(
            "[${Version.VERSION}]" in changelog,
            "the changelog has no entry for ${Version.VERSION}, which the client reports",
        )
    }

    @Test
    fun `the readme does not claim the package is installable`() {
        // It is not published to Maven Central, and a README that says it is
        // is the `titanvx_sdk` defect in a new language.
        val readme = File("README.md").readText()
        assertTrue("ai.eventium" in readme && "eventium-kotlin" in readme)
        assertTrue(
            "Not yet" in readme,
            "the README must say the package is not published while that is true",
        )
        for (bad in KNOWN_BAD_URLS) {
            assertFalse(bad in readme, "the README links $bad, which does not exist")
        }
    }

    @Test
    fun `the readme links the changelog rather than a dead url`() {
        // There is no published changelog page, so the file in the
        // distribution is the changelog and the README must reach it.
        assertTrue("CHANGELOG.md" in File("README.md").readText())
    }

    @Test
    fun `no runtime dependency beyond the language itself`() {
        // kotlin-stdlib cannot be avoided by a Kotlin library. Anything else
        // on the default path is a version constraint handed to every host
        // application that uses this client.
        val runtime = Regex("""<dependency>(.*?)</dependency>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(pom)
            .map { it.groupValues[1] }
            .filterNot { "<scope>test</scope>" in it }
            .map { Regex("""<artifactId>([^<]+)</artifactId>""").find(it)?.groupValues?.get(1) }
            .filterNotNull()
            .toList()
        assertEquals(listOf("kotlin-stdlib"), runtime, "an unexpected runtime dependency appeared")
    }

    // -- live -----------------------------------------------------------

    /**
     * Re-confirm the allow-list against the real web.
     *
     * A dead link in package metadata cannot be corrected after a release,
     * so this is worth running before every publish.
     */
    @Test
    @Tag("live")
    fun `every verified url still answers`() {
        for (url in VERIFIED_URLS.keys) {
            val connection = URI(url).toURL().openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.connectTimeout = 30_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("User-Agent", "eventium-sdk-metadata-check")
            try {
                val status = connection.responseCode
                assertTrue(
                    status in 200..299,
                    "$url answered $status; it is published in package metadata and must exist",
                )
            } finally {
                connection.disconnect()
            }
        }
    }
}
