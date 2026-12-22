/*
 * Runnable examples for the Eventium Kotlin SDK.
 *
 * Copyright 2026 Titan Virtual Corp.
 * SPDX-License-Identifier: Apache-2.0
 *
 * Compiled by `mvn -Pexamples compile` and run with:
 *
 *     EVENTIUM_API_KEY=evk_... kotlin -cp target/classes ai.eventium.examples.HealthKt
 *
 * They are deliberately small and each one carries the single fact that is
 * worth copying, because the thing that costs people time in this API is
 * never the call -- it is what the response means.
 */
package ai.eventium.examples

import ai.eventium.sdk.ApiStatusException
import ai.eventium.sdk.AuthenticationException
import ai.eventium.sdk.Eventium
import ai.eventium.sdk.EventiumOptions
import ai.eventium.sdk.ServiceUnavailableException
import ai.eventium.sdk.StreamException
import kotlin.system.exitProcess

/**
 * The one call that needs no credential.
 *
 * Worth running first when something is wrong, because it separates "the
 * gateway is unreachable" from "my credential is not accepted" -- two
 * problems with very different fixes that look identical from one failed
 * request.
 */
object Health {
    @JvmStatic
    fun main(args: Array<String>) {
        Eventium().use { client ->
            println("base url   : ${client.baseUrl}")
            println("contract   : ${client.contractVersion}")
            println("credential : ${if (client.isAuthenticated) "present" else "none"}")
            println("status     : ${client.health.check()["status"] ?: "(unreported)"}")
        }
        // isAuthenticated says a credential was CONFIGURED, not that it
        // works. Proving the second needs a request the gateway authorises,
        // which is me.verifyCredential().
    }
}

/**
 * A collection, and what an empty one means.
 *
 * The list response is an OBJECT carrying the collection under `keys`, not a
 * bare array. Reading it as an array yields an empty list from a perfectly
 * good response -- SDK-DEFECT-01, which shipped green tests because the
 * fixture had been written from the same wrong assumption as the code.
 */
object ApiKeys {
    @JvmStatic
    fun main(args: Array<String>) {
        Eventium().use { client ->
            val keys = try {
                client.apiKeys.list()
            } catch (e: AuthenticationException) {
                // The credential layer answers before any handler runs, and
                // this flat dialect is what every 401 looks like.
                System.err.println("${e.status} ${e.message}")
                exitProcess(1)
            } catch (e: ServiceUnavailableException) {
                // Not the same thing as a bad key: the plan-limits gate
                // answers 503 before the key is ever judged.
                System.err.println("${e.status} ${e.message} -- the key was not rejected, it was not reached")
                exitProcess(1)
            } catch (e: ApiStatusException) {
                System.err.println(
                    "${e.status} ${e.code ?: "-"} retryable=${e.retryable} " +
                        if (e.retryableStated) "(stated by the server)" else "(inferred from the status)"
                )
                exitProcess(1)
            }

            println("${keys.size} key(s)")
            for (key in keys) {
                // The list response never carries a secret. If one appears
                // here, that is a gateway defect worth reporting.
                println("  ${key["id"] ?: "?"}  ${key["name"] ?: "(unnamed)"}")
            }
            if (keys.isEmpty()) {
                println("An empty collection and a misread response look identical from here,")
                println("which is why the SDK reads the collection by its contract key.")
            }
        }
    }
}

/**
 * A streamed turn, and proving it finished.
 *
 * /api/chat/stream is NDJSON, not SSE, and it carries failures INSIDE a 200:
 * an `error` event, or a stream that ends without its terminal `done`. A
 * client that checks only the HTTP status reports a failed turn as a success
 * with no content -- no error and no answer.
 */
object ChatStreaming {
    @JvmStatic
    fun main(args: Array<String>) {
        val message = args.firstOrNull() ?: "Say hello in one short sentence."

        Eventium().use { client ->
            client.chat.stream(
                message,
                threadId = client.chat.createThread(
                    clientThreadId = java.util.UUID.randomUUID().toString(),
                )["id"] as String,
            ).use { stream ->
                try {
                    for (event in stream.events()) print(event.text)
                    println()
                } catch (e: StreamException) {
                    // The transport succeeded. The TURN did not.
                    println()
                    System.err.println(e.message)
                    System.err.println(
                        "Resume with lastEventId=${e.lastEventId} -- it continues the turn " +
                            "rather than re-running it, so the model is not asked twice."
                    )
                    exitProcess(1)
                }
                println("[completed, request ${stream.requestId ?: "-"}]")
            }
        }
    }
}

/**
 * Configuration the client refuses, and why.
 *
 * Runs entirely offline. Each refusal is a security property rather than a
 * convenience: the caller cannot see the consequence from where they stand.
 */
object Refusals {
    @JvmStatic
    fun main(args: Array<String>) {
        val cases = listOf<Pair<String, () -> Unit>>(
            "two credentials at once" to {
                EventiumOptions(apiKey = "evk_live_x", bearerToken = "tok", env = { null })
            },
            "a credential over plaintext http" to {
                EventiumOptions(baseUrl = "http://api.eventium.ai", apiKey = "evk_live_x", env = { null })
            },
            "a host that merely looks like loopback" to {
                EventiumOptions(baseUrl = "http://localhost.evil.test", apiKey = "evk_live_x", env = { null })
            },
            "a credential smuggled through defaultHeaders" to {
                EventiumOptions(
                    apiKey = null,
                    defaultHeaders = mapOf("X-Api-Key" to "evk_live_x"),
                    env = { null },
                )
            },
        )

        for ((name, build) in cases) {
            val failure = runCatching(build).exceptionOrNull()
            println(if (failure == null) "NOT REFUSED: $name" else "refused: $name")
            failure?.let { println("    ${it.message}") }
        }

        // And one that is allowed, because there is nothing to leak.
        val plain = EventiumOptions(baseUrl = "http://localhost:8000", apiKey = null, env = { null })
        println("allowed: plaintext loopback without a credential -> ${plain.baseUrl}")
    }
}
