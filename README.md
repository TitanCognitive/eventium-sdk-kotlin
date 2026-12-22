# Eventium Kotlin SDK

The official Kotlin client for the [Eventium API](https://api.eventium.ai).

```kotlin
import ai.eventium.sdk.Eventium

Eventium().use { client ->
    for (scope in client.me.scopes()) {
        println("${scope["kind"]} ${scope["id"]}")
    }
}
```

JVM 17 or newer. **One runtime dependency, and it is the language itself** —
`kotlin-stdlib`. Transport is `java.net.http`, JSON is hand-written. No
Jackson, no Gson, no `kotlinx.serialization`, and no coroutines: a client
library does not get to choose the host application's stack.

---

## Installing

```kotlin
dependencies {
    implementation("ai.eventium:eventium-kotlin:0.1.0")
}
```

**Not yet.** The artefact is not published to Maven Central, and no Eventium
surface claims it is. `0.1.0` is pre-release. Publishing is blocked on the
`ai.eventium` namespace claim and on a reachable `<scm>` URL (OD-7) — the POM
omits `<scm>` deliberately, and a test keeps it absent until there is a real
one.

## Configuring

`EventiumOptions` takes every setting as a named argument, and reads
`EVENTIUM_API_KEY`, `EVENTIUM_BEARER_TOKEN` and `EVENTIUM_BASE_URL` when a
value is not given. Explicit values win, so a process that exports a key for
one purpose can still build a client for another credential.

```kotlin
val client = Eventium(
    EventiumOptions(
        apiKey = System.getenv("EVENTIUM_API_KEY"),
        requestTimeout = Duration.ofSeconds(30),
        retry = RetryPolicy.of(3, Duration.ofMillis(500), Duration.ofSeconds(8)),
    )
)
```

Four things the client refuses, because the caller cannot see the consequence
from where they are standing:

- **two credentials at once** — not a precedence rule; which one authorised
  the call becomes unanswerable, which is the question asked after an incident;
- **a credential over plaintext `http://`** — loopback is the one exemption,
  matched on the parsed host, so `http://localhost.evil.test` is still refused;
- **a credential in `defaultHeaders`** — exactly `authorization` and
  `x-api-key`, not the whole redaction list: `Cookie` and `X-CSRF-Token` are
  redacted in logs but are legitimate for a caller to set;
- **a cross-origin redirect** — the destination is chosen by the response, not
  by you, which is how an API key reaches someone else's access log.

## What is wrapped

Twelve namespaces covering the 30 published operations a server-to-server
client can use: `health`, `platform`, `me`, `apiKeys`, `webhooks`, `chat`,
`mcp`, `skills`, `marketplace`, `documents`, `media`, `workspaces`.

The nine `auth_flow` operations are excluded on purpose — they are browser
session flows, and a server-side client cannot complete them. There is no
`projects` namespace: the `/v1` developer agent surface is not in the
published contract, and inventing it is how a documented non-existent SDK
happens.

## Errors

The gateway speaks three error dialects and only one is documented:

| Dialect | Where it comes from |
|---|---|
| `eventium.error.v1` | the documented envelope, from a handler |
| `{"error": "Invalid API key"}` | the credential layer, *before* any handler — every 401 |
| `{"code": 405, "message": …}` | the framework, for an unrouted path |

All three arrive as an `ApiStatusException` subclass with the same shape, so
an authentication failure never surfaces as "unknown error".

`retryable` and `retryableStated` are **different facts**. The first is this
client's answer; the second says whether the *server* made that claim. Only
the server knows whether its handler had an effect before it failed, which is
why a `503` on a `POST` is not retried unless the server said so or you
supplied an idempotency key — a silent duplicate is worse than an error you
can see.

## Streaming

`POST /api/chat/stream` is **NDJSON, not SSE**, and it carries failures
*inside* a 200: an `error` event, or a stream that ends without its terminal
`done`. Checking the HTTP status alone reports a failed turn as a success with
no content.

```kotlin
client.chat.stream("Summarise the contract.").use { stream ->
    for (event in stream.events()) print(event.text)

    if (!stream.completed) {
        // Resume from stream.lastEventId — it CONTINUES the turn rather than
        // re-running it, so the model is not asked the same thing twice.
    }
}
```

`completed` is `false` after an early `break`, which is the honest reading of
a partial answer: it was not finished, it was stopped.

The text lives under `data` — `data.delta`, then `data.text`, then
`data.content`. Reading a top-level `text` returns empty for every event,
which looks like a model that said nothing.

## Pagination

`Page.items` reads the collection out of a page response by its contract key.
This matters more than it sounds: `keys` was missing from that list in all
four original SDKs, so the API-keys listing returned an empty collection from
a perfectly good response — indistinguishable from an account with no keys.
The guard is a test that **derives** the key set from the pinned contract
rather than trusting the list.

## Testing

```bash
mvn test                                   # 100+ offline tests, no network
EVENTIUM_SDK_PARITY_REQUIRED=1 mvn test    # cross-language checks must RUN
mvn -Plive test                            # the live suite
```

The transport tests run against a real loopback socket rather than a stubbed
client, because header construction, the retry rule and the redirect refusal
are all decided by what actually arrives on a connection.

Two tests compare this SDK's path table and redaction list against the Python
SDK's **source**, parsed rather than copied. They skip when that source is not
present — correct for a standalone artefact, wrong for a verification run, so
`EVENTIUM_SDK_PARITY_REQUIRED=1` turns the skip into a failure.

The live checks **skip rather than fake** a pass. At the time of writing no
authorised live round trip is possible: `atlas_plan_limits` is empty, so every
non-sandbox key answers `503` before any handler runs.

## Security

Report a vulnerability through <https://www.eventium.ai/contact>. Do not open
a public issue. The SDK never logs a credential; if you find a path where it
does, that is the report worth sending.

## Changelog

[`CHANGELOG.md`](CHANGELOG.md). There is no published changelog page, so the
file in the distribution is the changelog.

## Licence

Apache-2.0. See [`LICENSE`](LICENSE) and [`NOTICE`](NOTICE).
