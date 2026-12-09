package ai.eventium.sdk

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * A scripted gateway on a real loopback socket.
 *
 * The transport tests go over an actual socket rather than through a stubbed
 * HttpClient, because header construction, the retry rule, the redirect
 * refusal and the NDJSON framing are all decided by what genuinely arrives
 * on a connection. A stub tests the stub.
 *
 * `com.sun.net.httpserver` ships with the JDK, so this adds no dependency.
 */
internal class MockGateway : Closeable {

    /** One scripted response. */
    data class Reply(
        val status: Int,
        val body: String,
        val headers: Map<String, String> = emptyMap(),
        val contentType: String = "application/json",
    )

    /** One request as it actually arrived. */
    data class Recorded(
        val method: String,
        val path: String,
        val query: String?,
        val headers: Map<String, List<String>>,
        val body: String,
    ) {
        fun header(name: String): String? =
            headers.entries.firstOrNull { it.key.equals(name, true) }?.value?.firstOrNull()
    }

    private val replies = ConcurrentLinkedQueue<Reply>()
    private val recorded = ConcurrentLinkedQueue<Recorded>()

    private val server: HttpServer =
        HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            createContext("/") { exchange -> handle(exchange) }
            executor = null
            start()
        }

    /** The base URL to point a client at. */
    val baseUrl: String = "http://127.0.0.1:${server.address.port}"

    /** Queue replies, consumed in order. */
    fun enqueue(vararg values: Reply): MockGateway {
        replies.addAll(values)
        return this
    }

    /** Every request that arrived, in order. */
    fun requests(): List<Recorded> = recorded.toList()

    /** The one request that arrived; fails loudly when that is not true. */
    fun onlyRequest(): Recorded {
        val all = requests()
        check(all.size == 1) { "expected exactly one request, recorded ${all.size}" }
        return all.first()
    }

    private fun handle(exchange: HttpExchange) {
        val body = exchange.requestBody.use {
            String(it.readAllBytes(), StandardCharsets.UTF_8)
        }
        recorded.add(
            Recorded(
                method = exchange.requestMethod,
                path = exchange.requestURI.path,
                query = exchange.requestURI.query,
                headers = exchange.requestHeaders.mapValues { it.value.toList() },
                body = body,
            )
        )

        // Running out of script is a test bug, and a 500 with a message that
        // says so beats a hang or a confusing assertion failure later.
        val reply = replies.poll() ?: Reply(
            status = 500,
            body = """{"error":{"code":"NO_SCRIPTED_REPLY","message":"the MockGateway script is exhausted"}}""",
        )

        val bytes = reply.body.toByteArray(StandardCharsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", reply.contentType)
        for ((name, value) in reply.headers) exchange.responseHeaders.add(name, value)
        exchange.sendResponseHeaders(reply.status, if (bytes.isEmpty()) -1L else bytes.size.toLong())
        if (bytes.isNotEmpty()) exchange.responseBody.use { it.write(bytes) }
        exchange.close()
    }

    override fun close() {
        server.stop(0)
    }

    companion object {
        /** An NDJSON body from whole lines. */
        fun ndjson(vararg lines: String): Reply = Reply(
            status = 200,
            body = lines.joinToString("\n", postfix = "\n"),
            contentType = "application/x-ndjson",
        )

        /** A client pointed at this gateway, with a credential that must never appear. */
        const val TEST_KEY: String = "evk_live_MOCKSECRET0123456789"
    }

    /** A client pointed at this gateway. */
    fun client(
        retry: RetryPolicy = RetryPolicy.none(),
        apiKey: String? = TEST_KEY,
        defaultHeaders: Map<String, String> = emptyMap(),
        followRedirects: Boolean = false,
    ): Eventium = Eventium(
        EventiumOptions(
            baseUrl = baseUrl,
            apiKey = apiKey,
            retry = retry,
            defaultHeaders = defaultHeaders,
            followRedirects = followRedirects,
            // The real environment must never leak into a test: an exported
            // EVENTIUM_API_KEY on a developer machine would otherwise change
            // what these assertions mean.
            env = { null },
        )
    )
}
