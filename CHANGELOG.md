# Changelog

All notable changes to `ai.eventium:eventium-kotlin`.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/).

## [Unreleased]

Nothing yet.

## [0.1.0] - 2026-11-12

Initial release. **Not published to Maven Central**; see the status note in
the README.

### Added

- A client for every operation in the published Eventium developer contract
  that a server-to-server caller can use — 30 of 39, across twelve
  namespaces — with the contract pinned at `2026-08-11` and vendored
  byte-identical to the shared snapshot, asserted by a test.
- **One runtime dependency, `kotlin-stdlib`.** Transport is `java.net.http`,
  JSON is hand-written, and a test asserts nothing else is on the default
  path.
- One exception hierarchy over the gateway's three wire dialects.
  `ApiStatusException` carries `code`, `retryable` and `retryableStated`, so
  an inferred retryability is never reported as a statement the server made.
  `message` is narrowed to non-null, so callers are not forced into `?.` for
  a value this library always supplies.
- NDJSON chat streaming as a single-pass `Sequence`, where `completed`
  distinguishes a turn that finished from a connection that stopped, and an
  early `break` is not reported as a truncated turn.
- Full-jitter retries that refuse to replay a non-idempotent write without an
  idempotency key or an explicit server statement.
- Name-based redaction at any nesting depth, sharing the Python SDK's name
  lists by parsing them rather than copying them, with a bounded depth so a
  self-referential structure cannot turn a log call into a hang.
- Refusals that are security properties rather than conveniences: two
  credentials at once, a credential in a URL, a credential over plaintext
  (loopback exempt, matched on the parsed host), a credential header smuggled
  through `defaultHeaders`, and a cross-origin redirect.
- `Page` reads a collection by its contract key, with a test that DERIVES the
  required key set from the pinned contract — the guard against SDK-DEFECT-01,
  proven by removing `keys` and watching it fail.

### Excluded on purpose

- The nine `auth_flow` browser session operations. A server-side client
  cannot complete them, and wrapping them would imply it could.
- No `projects` namespace. The `/v1` developer agent surface is not in the
  published contract (CD-1).
- No coroutines. `kotlinx-coroutines` is a version constraint a client
  library should not impose; `withContext(Dispatchers.IO)` is one line and
  keeps the choice of dispatcher with the caller.
- `<scm>` names the public GitHub repository. Maven Central requires an SCM
  URL to publish; the OD-7 SCM half is resolved now the repo is public (the
  earlier absence was a self-hosted Gitea that answered 303). A test pins it
  present. Namespace + GPG key remain the owner-exclusive OD-7 prerequisites.

### Not yet verified

- No authorised live round trip. `atlas_plan_limits` is empty, so every
  non-sandbox key answers `503` before any handler runs. The live checks
  **skip rather than fake** a pass.
