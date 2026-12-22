package ai.eventium.sdk

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The examples are RUN, not displayed.
 *
 * A snippet that no longer compiles is the cheapest documentation defect to
 * ship and the most expensive to discover, because whoever finds it
 * concludes the SDK is broken. Compiling them with the tests catches that;
 * running them catches the half that compiles and still misbehaves.
 *
 * Each runs as a real subprocess against [MockGateway], with a credential in
 * its environment, and the output is searched for that credential. An
 * example that prints a key teaches every reader to print a key.
 */
class ExamplesTest {

    private val key = "evk_live_EXAMPLESECRET0123456789"

    private data class Result(val exit: Int, val out: String, val err: String)

    private fun run(mainClass: String, baseUrl: String?, vararg args: String): Result {
        val java = File(System.getProperty("java.home"), "bin/java").absolutePath
        val command = buildList {
            add(java)
            add("-cp")
            add(System.getProperty("java.class.path"))
            add(mainClass)
            addAll(args)
        }
        val process = ProcessBuilder(command).apply {
            environment().remove("EVENTIUM_BEARER_TOKEN")
            environment()["EVENTIUM_API_KEY"] = key
            if (baseUrl != null) {
                environment()["EVENTIUM_BASE_URL"] = baseUrl
            } else {
                environment().remove("EVENTIUM_BASE_URL")
            }
        }.start()

        val out = process.inputStream.bufferedReader().readText()
        val err = process.errorStream.bufferedReader().readText()
        assertTrue(process.waitFor(60, TimeUnit.SECONDS), "$mainClass did not finish")
        return Result(process.exitValue(), out, err)
    }

    private fun assertNoCredential(result: Result, label: String) {
        for (stream in listOf(result.out, result.err)) {
            assertFalse(key in stream, "$label printed the credential")
            assertFalse("EXAMPLESECRET" in stream, "$label printed part of the credential")
        }
    }

    @Test
    fun `the health example reports status without printing the credential`() {
        MockGateway().use { gateway ->
            gateway.enqueue(MockGateway.Reply(200, """{"status":"ok"}"""))
            val result = run("ai.eventium.examples.Health", gateway.baseUrl)

            assertEquals(0, result.exit, "Health failed: ${result.err}")
            assertTrue("status     : ok" in result.out, result.out)
            assertTrue("credential : present" in result.out)
            assertNoCredential(result, "Health")
        }
    }

    @Test
    fun `the api keys example reads a populated collection from an object`() {
        // The response is an OBJECT with the collection under `keys`. An
        // example that reads it as a bare array prints "0 key(s)" from a good
        // response -- SDK-DEFECT-01, demonstrated rather than described.
        MockGateway().use { gateway ->
            gateway.enqueue(
                MockGateway.Reply(200, """{"keys":[{"id":"k_1","name":"ci"},{"id":"k_2","name":"local"}]}""")
            )
            val result = run("ai.eventium.examples.ApiKeys", gateway.baseUrl)

            assertEquals(0, result.exit, "ApiKeys failed: ${result.err}")
            assertTrue("2 key(s)" in result.out, result.out)
            assertTrue("k_1" in result.out)
            assertNoCredential(result, "ApiKeys")
        }
    }

    @Test
    fun `the api keys example tells a 401 apart from a 503`() {
        MockGateway().use { gateway ->
            gateway.enqueue(MockGateway.Reply(401, """{"error":"Invalid API key"}"""))
            val rejected = run("ai.eventium.examples.ApiKeys", gateway.baseUrl)

            assertEquals(1, rejected.exit)
            assertTrue("Invalid API key" in rejected.err, rejected.err)
            assertNoCredential(rejected, "ApiKeys")
        }

        MockGateway().use { gateway ->
            // The plan-limits gate. Reporting this as a bad key would send
            // someone to rotate a credential that is working.
            //
            // THREE replies, not one: the example uses the default retry
            // policy and a 503 on a GET is retryable, so the initial attempt
            // plus two retries all reach the gateway. A one-reply script made
            // this fail with NO_SCRIPTED_REPLY -- the mock reporting that the
            // example behaved correctly and the fixture was short.
            val gate = MockGateway.Reply(503, """{"error":{"code":"plan","message":"Plan limits not configured"}}""")
            gateway.enqueue(gate, gate, gate)
            val gated = run("ai.eventium.examples.ApiKeys", gateway.baseUrl)

            assertEquals(1, gated.exit)
            assertTrue(
                "not rejected" in gated.err,
                "the example must distinguish a gate from a rejection: ${gated.err}",
            )
        }
    }

    @Test
    fun `the streaming example completes a turn`() {
        MockGateway().use { gateway ->
            // The example creates a thread before streaming, because a turn
            // requires one -- so the first enqueued reply is the thread, not
            // the stream. Before 2026-12-11 the example streamed with no
            // thread at all, which is a request the gateway refuses.
            gateway.enqueue(
                MockGateway.Reply(
                    201,
                    """{"thread":{"id":"1e67bd79-0780-444c-ab6a-5c47844d2f86"}}""",
                )
            )
            gateway.enqueue(
                MockGateway.ndjson(
                    """{"type":"response.delta","data":{"delta":"hel"},"sequence":1,"event_id":"e1"}""",
                    """{"type":"response.delta","data":{"delta":"lo"},"sequence":2,"event_id":"e2"}""",
                    """{"type":"done","sequence":3,"event_id":"e3"}""",
                )
            )
            val result = run("ai.eventium.examples.ChatStreaming", gateway.baseUrl, "say hello")

            assertEquals(0, result.exit, "ChatStreaming failed: ${result.err}")
            assertTrue("hello" in result.out, result.out)
            assertTrue("[completed" in result.out)
            assertNoCredential(result, "ChatStreaming")
        }
    }

    @Test
    fun `the streaming example fails on a turn that stops early`() {
        // A 200 whose stream never reaches `done`. The transport succeeded;
        // the turn did not. An example that exits 0 here would teach the
        // exact mistake the SDK exists to prevent.
        MockGateway().use { gateway ->
            // The example creates a thread before streaming, because a turn
            // requires one -- so the first enqueued reply is the thread, not
            // the stream. Before 2026-12-11 the example streamed with no
            // thread at all, which is a request the gateway refuses.
            gateway.enqueue(
                MockGateway.Reply(
                    201,
                    """{"thread":{"id":"1e67bd79-0780-444c-ab6a-5c47844d2f86"}}""",
                )
            )
            gateway.enqueue(
                MockGateway.ndjson(
                    """{"type":"response.delta","data":{"delta":"half an ans"},"sequence":1,"event_id":"e1"}"""
                )
            )
            val result = run("ai.eventium.examples.ChatStreaming", gateway.baseUrl, "say hello")

            assertEquals(1, result.exit, "an unterminated stream must not exit 0")
            assertTrue("terminal event" in result.err, result.err)
            assertTrue("e1" in result.err, "the resume point must be reported")
            assertNoCredential(result, "ChatStreaming")
        }
    }

    @Test
    fun `the refusals example refuses all four and allows the safe one`() {
        // Entirely offline, so no gateway and no base URL.
        val result = run("ai.eventium.examples.Refusals", null)

        assertEquals(0, result.exit, "Refusals failed: ${result.err}")
        assertFalse(
            "NOT REFUSED" in result.out,
            "a refusal the example documents did not happen:\n${result.out}",
        )
        assertEquals(
            4, result.out.lines().count { it.startsWith("refused:") },
            "expected four refusals:\n${result.out}",
        )
        assertTrue("allowed: plaintext loopback" in result.out)
    }

    @Test
    fun `the readme names only examples that exist`() {
        val readme = File("README.md").readText()
        // The README teaches the same three things these examples run. If it
        // ever names a class, that class must be real.
        Regex("""ai\.eventium\.examples\.(\w+)""").findAll(readme).forEach {
            val name = it.groupValues[1]
            assertTrue(
                File("examples").walkTopDown().any { f -> f.isFile && "object $name" in f.readText() },
                "the README names ai.eventium.examples.$name, which does not exist",
            )
        }
    }
}
