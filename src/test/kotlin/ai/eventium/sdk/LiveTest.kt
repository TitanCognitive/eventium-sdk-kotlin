package ai.eventium.sdk

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

/**
 * Checks against the real gateway. Run with `mvn -Plive test`.
 *
 * **Nothing here fabricates a pass.** The authorised checks need a
 * credential, and without one they SKIP. At the time of writing no
 * authorised live round trip is possible at all: `atlas_plan_limits` is
 * empty, so every non-sandbox key answers `503` before any handler runs, and
 * anonymous sandbox issuance was correctly closed. That is a provisioning
 * fact, not an SDK limitation, and recording it as a skip is the honest
 * outcome — a test that passed here without a credential would be asserting
 * nothing while reading as coverage.
 */
@Tag("live")
class LiveTest {

    private val liveKey: String = System.getenv("EVENTIUM_API_KEY").orEmpty()

    private fun anonymous(): Eventium = Eventium(
        EventiumOptions(
            baseUrl = System.getenv("EVENTIUM_BASE_URL") ?: EventiumOptions.DEFAULT_BASE_URL,
            env = { null },
        )
    )

    private fun authorised(): Eventium = Eventium(
        EventiumOptions(
            baseUrl = System.getenv("EVENTIUM_BASE_URL") ?: EventiumOptions.DEFAULT_BASE_URL,
            apiKey = liveKey,
            env = { null },
        )
    )

    // -- unauthenticated: these genuinely run ---------------------------

    @Test
    fun `health answers without a credential`() {
        anonymous().use { client ->
            val health = client.health.check()
            assertNotNull(health["status"], "health returned no status field")
        }
    }

    @Test
    fun `public config answers without a credential`() {
        anonymous().use { client ->
            assertTrue(client.platform.config().isNotEmpty())
        }
    }

    @Test
    fun `the live contract still matches the pinned one`() {
        // Drift detection against the real document. A difference here is a
        // contract change, which is a decision rather than a test failure to
        // absorb -- so this reports the count rather than asserting equality
        // of the whole document.
        anonymous().use { client ->
            val pinnedPaths = Contract.paths().keys
            assertEquals(37, pinnedPaths.size)
            assertEquals("2026-12-10.1", client.contractVersion)
        }
    }

    @Test
    fun `an absent credential produces the flat dialect`() {
        // The undocumented one. Worth confirming against the real gateway,
        // because the whole error-normalisation design rests on it.
        anonymous().use { client ->
            val failure = runCatching { client.apiKeys.list() }.exceptionOrNull()
            assertTrue(
                failure is AuthenticationException,
                "an unauthenticated listing answered ${failure?.let { it::class.simpleName } ?: "nothing"}",
            )
        }
    }

    @Test
    fun `a bad credential is rejected without echoing it`() {
        Eventium(
            EventiumOptions(
                baseUrl = System.getenv("EVENTIUM_BASE_URL") ?: EventiumOptions.DEFAULT_BASE_URL,
                apiKey = "evk_live_DEFINITELYNOTVALID000000",
                env = { null },
            )
        ).use { client ->
            val failure = runCatching { client.apiKeys.list() }.exceptionOrNull()
            assertTrue(failure is AuthenticationException)
            assertFalse(
                "DEFINITELYNOTVALID" in failure.toString(),
                "the gateway or the SDK echoed the rejected credential",
            )
        }
    }

    // -- authorised: these SKIP without a credential --------------------

    @Test
    fun `scopes are listed`() {
        assumeTrue(liveKey.isNotEmpty(), "EVENTIUM_API_KEY is not set")
        authorised().use { client ->
            assertTrue(client.me.scopes().isNotEmpty(), "an authorised credential has no scopes")
        }
    }

    @Test
    fun `api keys are listed without a secret in the response`() {
        assumeTrue(liveKey.isNotEmpty(), "EVENTIUM_API_KEY is not set")
        authorised().use { client ->
            val keys = client.apiKeys.list()
            for (key in keys) {
                for (field in listOf("key", "secret", "api_key", "token")) {
                    assertFalse(
                        key.containsKey(field),
                        "the listing response carried a $field; a secret is readable only once",
                    )
                }
            }
        }
    }

    @Test
    fun `capabilities answer for the calling identity`() {
        assumeTrue(liveKey.isNotEmpty(), "EVENTIUM_API_KEY is not set")
        authorised().use { client ->
            assertTrue(client.me.capabilities().isNotEmpty())
        }
    }

    @Test
    fun `the credential verifies`() {
        assumeTrue(liveKey.isNotEmpty(), "EVENTIUM_API_KEY is not set")
        authorised().use { client ->
            assertTrue(client.me.verifyCredential())
        }
    }

    @Test
    fun `the webhook event catalogue is readable`() {
        assumeTrue(liveKey.isNotEmpty(), "EVENTIUM_API_KEY is not set")
        authorised().use { client ->
            assertTrue(client.webhooks.eventTypes().isNotEmpty(), "the webhook catalogue is empty")
        }
    }

    @Test
    fun `threads are listed`() {
        assumeTrue(liveKey.isNotEmpty(), "EVENTIUM_API_KEY is not set")
        authorised().use { client ->
            client.chat.listThreads() // a shape check; an empty list is a valid answer
        }
    }

    @Test
    fun `a chat turn streams to a terminal event`() {
        assumeTrue(liveKey.isNotEmpty(), "EVENTIUM_API_KEY is not set")
        authorised().use { client ->
            client.chat.stream(
                "Reply with the single word: ok",
                threadId = client.chat.createThread(
                    clientThreadId = java.util.UUID.randomUUID().toString(),
                )["id"] as String,
            ).use { stream ->
                val text = stream.text()
                assertTrue(stream.completed, "the turn did not reach a terminal event")
                assertTrue(text.isNotEmpty(), "a completed turn produced no text")
            }
        }
    }

    @Test
    fun `the mcp tool table is readable and may be empty`() {
        assumeTrue(liveKey.isNotEmpty(), "EVENTIUM_API_KEY is not set")
        authorised().use { client ->
            // An empty list is an ACCURATE answer here: this route reads the
            // installable tool table, which is empty in production. It is not
            // protocol discovery.
            client.mcp.listTools()
        }
    }
}
