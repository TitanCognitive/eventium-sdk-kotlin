package ai.eventium.sdk

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Duration

/**
 * The transport, over a real socket.
 *
 * Header construction, the retry rule and the redirect refusal are all
 * decided by what genuinely arrives on a connection, so these go through
 * [MockGateway] rather than a stubbed client. A stub tests the stub.
 */
class ClientTest {

    @Test
    fun `the credential travels in a header and never in the url`() {
        MockGateway().use { gateway ->
            gateway.enqueue(MockGateway.Reply(200, """{"status":"ok"}"""))
            gateway.client().health.check()

            val request = gateway.onlyRequest()
            assertEquals(MockGateway.TEST_KEY, request.header("X-Api-Key"))
            assertFalse(
                "MOCKSECRET" in (request.path + (request.query ?: "")),
                "the credential reached the URL, where it lands in access logs",
            )
            assertNull(request.header("Authorization"), "only one credential header is sent")
        }
    }

    @Test
    fun `a bearer token is sent as authorization`() {
        MockGateway().use { gateway ->
            gateway.enqueue(MockGateway.Reply(200, """{"status":"ok"}"""))
            Eventium(
                EventiumOptions(
                    baseUrl = gateway.baseUrl,
                    bearerToken = "tok_123",
                    retry = RetryPolicy.none(),
                    env = { null },
                )
            ).health.check()

            assertEquals("Bearer tok_123", gateway.onlyRequest().header("Authorization"))
        }
    }

    @Test
    fun `no credential means no credential header`() {
        MockGateway().use { gateway ->
            gateway.enqueue(MockGateway.Reply(200, """{"status":"ok"}"""))
            gateway.client(apiKey = null).health.check()

            val request = gateway.onlyRequest()
            assertNull(request.header("X-Api-Key"))
            assertNull(request.header("Authorization"))
        }
    }

    @Test
    fun `the user agent names the sdk and its version`() {
        MockGateway().use { gateway ->
            gateway.enqueue(MockGateway.Reply(200, """{"status":"ok"}"""))
            gateway.client().health.check()

            val agent = gateway.onlyRequest().header("User-Agent").orEmpty()
            assertTrue(agent.startsWith("eventium-kotlin/"), "User-Agent was $agent")
            assertTrue(Version.VERSION in agent)
        }
    }

    @Test
    fun `the api keys collection is read from the wire`() {
        // End to end over a socket, not just Page in isolation: this is the
        // path SDK-DEFECT-01 actually broke.
        MockGateway().use { gateway ->
            gateway.enqueue(
                MockGateway.Reply(200, """{"keys":[{"id":"k1","name":"ci"},{"id":"k2","name":"local"}]}""")
            )
            val keys = gateway.client().apiKeys.list()

            assertEquals(2, keys.size, "a populated response must not read as empty")
            assertEquals("k1", keys[0]["id"])
        }
    }

    @Test
    fun `the flat credential dialect becomes a typed error`() {
        MockGateway().use { gateway ->
            gateway.enqueue(MockGateway.Reply(401, """{"error":"Invalid API key"}"""))
            val failure = assertThrows<AuthenticationException> { gateway.client().apiKeys.list() }
            assertEquals("Invalid API key", failure.message)
        }
    }

    @Test
    fun `a get is retried and a post without a key is not`() {
        MockGateway().use { gateway ->
            gateway.enqueue(
                MockGateway.Reply(503, ""),
                MockGateway.Reply(200, """{"status":"ok"}"""),
            )
            val fast = RetryPolicy.of(2, Duration.ofMillis(1), Duration.ofMillis(2))
            gateway.client(retry = fast).health.check()
            assertEquals(2, gateway.requests().size, "a GET must be retried")
        }

        MockGateway().use { gateway ->
            gateway.enqueue(MockGateway.Reply(503, ""))
            val fast = RetryPolicy.of(2, Duration.ofMillis(1), Duration.ofMillis(2))
            assertThrows<ServiceUnavailableException> {
                gateway.client(retry = fast).apiKeys.create("x")
            }
            assertEquals(
                1, gateway.requests().size,
                "a POST was replayed on an unstated 503; it may already have been applied",
            )
        }
    }

    @Test
    fun `a stated retryable unlocks a write`() {
        MockGateway().use { gateway ->
            gateway.enqueue(
                MockGateway.Reply(503, """{"error":{"code":"x","message":"m","retryable":true}}"""),
                MockGateway.Reply(200, """{"id":"k1"}"""),
            )
            val fast = RetryPolicy.of(2, Duration.ofMillis(1), Duration.ofMillis(2))
            gateway.client(retry = fast).apiKeys.create("x")
            assertEquals(2, gateway.requests().size)
        }
    }

    @Test
    fun `a cross origin redirect is refused even when following is enabled`() {
        MockGateway().use { gateway ->
            gateway.enqueue(
                MockGateway.Reply(302, "", headers = mapOf("Location" to "https://evil.test/steal"))
            )
            val failure = assertThrows<UnexpectedRedirectException> {
                gateway.client(followRedirects = true).health.check()
            }
            assertTrue("evil.test" in failure.message, "the refused destination must be named")
            assertEquals(1, gateway.requests().size, "the client followed a cross-origin redirect")
        }
    }

    @Test
    fun `a same origin redirect is followed only when enabled`() {
        MockGateway().use { gateway ->
            gateway.enqueue(
                MockGateway.Reply(307, "", headers = mapOf("Location" to "/api/health/deps")),
                MockGateway.Reply(200, """{"status":"ok"}"""),
            )
            gateway.client(followRedirects = true).health.check()
            assertEquals(2, gateway.requests().size)
            assertEquals("/api/health/deps", gateway.requests()[1].path)
        }

        MockGateway().use { gateway ->
            gateway.enqueue(
                MockGateway.Reply(307, "", headers = mapOf("Location" to "/api/health/deps"))
            )
            assertThrows<UnexpectedRedirectException> { gateway.client().health.check() }
            assertEquals(1, gateway.requests().size, "following is off by default")
        }
    }

    @Test
    fun `an idempotency key is sent when given`() {
        MockGateway().use { gateway ->
            gateway.enqueue(MockGateway.Reply(200, "{}"))
            gateway.client().requestObject("POST", "/api/health", idempotencyKey = "idem-7")
            assertEquals("idem-7", gateway.onlyRequest().header("Idempotency-Key"))
        }
    }

    @Test
    fun `no idempotency header is sent when none is given`() {
        // The Rust SDK sent one the rest of the family does not. A header
        // present in one client and absent in another is a difference nobody
        // documented.
        MockGateway().use { gateway ->
            gateway.enqueue(MockGateway.Reply(200, """{"keys":[]}"""))
            gateway.client().apiKeys.list()
            assertNull(gateway.onlyRequest().header("Idempotency-Key"))
        }
    }

    @Test
    fun `a thread create sends BOTH a client thread id and an idempotency header`() {
        // RENAMED AND INVERTED 2026-12-11. The old name was
        // "...in the body not a header" and it asserted the header was
        // ABSENT -- it encoded the defect as the expectation, so it would
        // have failed the fix and passed the bug. The two are not
        // alternatives: clientThreadId deduplicates the THREAD server-side,
        // and Idempotency-Key is what the gateway requires before it will
        // process the request at all (422 VALIDATION_FAILED,
        // details.field = "Idempotency-Key", measured against production).
        MockGateway().use { gateway ->
            gateway.enqueue(MockGateway.Reply(200, """{"id":"t1"}"""))
            gateway.client().chat.createThread(clientThreadId = "ct-1", title = "hello")

            val request = gateway.onlyRequest()
            val minted = request.header("Idempotency-Key")
            assertNotNull(minted, "no Idempotency-Key was sent on a POST")
            assertTrue(minted!!.isNotEmpty(), "the minted key was empty")
            assertTrue(""""client_thread_id":"ct-1"""" in request.body)
            assertTrue(""""mode":"single"""" in request.body)
        }
    }

    @Test
    fun `an invalid thread mode is refused before a request`() {
        MockGateway().use { gateway ->
            assertThrows<IllegalArgumentException> {
                gateway.client().chat.createThread(mode = "triple", clientThreadId = "ct-1")
            }
            assertEquals(0, gateway.requests().size, "a local validation must not cost a request")
        }
    }

    @Test
    fun `query parameters are encoded`() {
        MockGateway().use { gateway ->
            gateway.enqueue(MockGateway.Reply(200, """{"deliveries":[]}"""))
            gateway.client().webhooks.deliveries(limit = 25)
            assertEquals("limit=25", gateway.onlyRequest().query)
        }
    }

    @Test
    fun `a 2xx body that is not json is reported as a response error`() {
        MockGateway().use { gateway ->
            gateway.enqueue(MockGateway.Reply(200, "<html>hello</html>"))
            val failure = assertThrows<ApiResponseException> { gateway.client().health.check() }
            assertTrue("not JSON" in failure.message)
        }
    }

    @Test
    fun `a 2xx array where an object is expected is reported`() {
        MockGateway().use { gateway ->
            gateway.enqueue(MockGateway.Reply(200, """["a","b"]"""))
            val failure = assertThrows<ApiResponseException> { gateway.client().health.check() }
            assertTrue("an array" in failure.message)
        }
    }

    @Test
    fun `the twelve namespaces are reachable`() {
        MockGateway().use { gateway ->
            val client = gateway.client()
            val namespaces = listOf(
                client.health, client.platform, client.me, client.apiKeys,
                client.webhooks, client.chat, client.mcp, client.skills,
                client.marketplace, client.documents, client.media, client.workspaces,
            )
            assertEquals(12, namespaces.size)
            assertEquals(12, namespaces.distinct().size)
        }
    }

    @Test
    fun `verifyCredential is false on a 401 and rethrows anything else`() {
        MockGateway().use { gateway ->
            gateway.enqueue(MockGateway.Reply(401, """{"error":"Invalid API key"}"""))
            assertFalse(gateway.client().me.verifyCredential())
        }

        MockGateway().use { gateway ->
            // The plan-limits gate. The key was not judged, so reporting it
            // as invalid would send someone to rotate a working credential.
            gateway.enqueue(
                MockGateway.Reply(503, """{"error":{"code":"plan","message":"Plan limits not configured"}}""")
            )
            assertThrows<ServiceUnavailableException> { gateway.client().me.verifyCredential() }
        }
    }

    @Test
    fun `the contract version is reported without a network call`() {
        MockGateway().use { gateway ->
            assertEquals("2026-12-10.1", gateway.client().contractVersion)
            assertEquals(0, gateway.requests().size)
        }
    }

    @Test
    fun `ingest refuses both content and url`() {
        MockGateway().use { gateway ->
            assertThrows<IllegalArgumentException> {
                gateway.client().documents.ingest(content = "a", url = "https://x.test")
            }
            assertThrows<IllegalArgumentException> { gateway.client().documents.ingest() }
            assertEquals(0, gateway.requests().size)
        }
    }
}
