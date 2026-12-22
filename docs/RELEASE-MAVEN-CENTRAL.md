# Publishing the Java and Kotlin SDKs to Maven Central

This is the procedure for a signed release of `ai.eventium:eventium-sdk` (Java)
and `ai.eventium:eventium-kotlin` (Kotlin) to Maven Central. It is written for
the release engineer / owner who runs the deploy, because the two prerequisites
and the signing key are owner-held and cannot be supplied by the build.

The pom carries the mechanism (the opt-in `release` profile: GPG signing, a
Central-compliant artifact set, and the Central Portal upload). This document
carries the parts the pom must not: the credentials, the key custody, and the
security model.

## 1. Owner-exclusive prerequisites (the deploy fails closed without them)

1. **A Sonatype Central account** at <https://central.sonatype.com>, and a
   **Portal publishing token** (username/password pair) generated from it.
2. **The `ai.eventium` namespace, verified.** Central verifies it by a DNS TXT
   record on `eventium.ai` (the token Central shows during namespace
   registration). The DNS write is coordinated with Phase 1 (they own the zone;
   the GoDaddy credential is owner-held). The namespace must show **verified** in
   the Portal before the first deploy — a green `verify-apex-txt.py` proves the
   record is live, **not** that Central has accepted it; only the Portal's own
   namespace status does.
3. **A GPG signing key** (next section).

None of these is in the repository, and none can be. A Central signature is an
identity assertion about who published the artifact, so the key is yours.

## 2. One-time GPG key setup

Do this **on your own machine or a real Linux host you control**, not on a
shared CI runner.

> **Windows note (measured):** `chmod 600` is a **no-op** on this Windows
> workstation — the file stays `rw-r--r--` and `chmod` returns 0 while changing
> nothing. On Windows, a key file's protection comes from the **directory ACL**
> (your user profile is already restricted to SYSTEM / Administrators / you), not
> from mode bits. So: keep key material under your user profile, and do not rely
> on a `chmod 600` step reading as protection. On Linux/macOS `chmod 600` does
> what it says.

```bash
# Generate the PRIMARY key offline. It never leaves this machine.
gpg --full-generate-key            # RSA 4096 or Ed25519; set an expiry

# Add a dedicated SIGNING SUBKEY (so a leaked CI key is revocable without
# burning the identity).
gpg --edit-key <your-key-id>
  gpg> addkey                      # choose a sign-only key, set an expiry
  gpg> save

# Publish the PUBLIC half so Central can verify signatures.
gpg --keyserver keyserver.ubuntu.com --send-keys <your-key-id>
gpg --keyserver keys.openpgp.org   --send-keys <your-key-id>

# Export the SUBKEY secret for the one-shot deploy host (the trailing ! means
# "this subkey only", not the primary). Keep this file under your profile.
gpg --export-secret-subkeys <subkey-id>! > eventium-signing-subkey.gpg
```

Note the **subkey id** — the deploy selects it with `-Dgpg.keyname=<subkey-id>!`.

## 3. `~/.m2/settings.xml` on the deploy machine

```xml
<settings>
  <servers>
    <server>
      <id>central</id>                     <!-- matches publishingServerId -->
      <username>CENTRAL_TOKEN_USERNAME</username>
      <password>CENTRAL_TOKEN_PASSWORD</password>
    </server>
  </servers>
  <profiles>
    <profile>
      <id>gpg</id>
      <properties>
        <gpg.passphrase>YOUR_SUBKEY_PASSPHRASE</gpg.passphrase>
      </properties>
    </profile>
  </profiles>
  <activeProfiles><activeProfile>gpg</activeProfile></activeProfiles>
</settings>
```

This file is on your machine only. Nothing here is in the repo.

## 4. Dry run first, then deploy (one shot each)

Run from `sdk/java` and `sdk/kotlin`. **Verify before deploy** — `verify` produces
the signed, Central-shaped artifacts locally without uploading, so a signing or
packaging problem surfaces before anything leaves the machine.

```bash
# Java
cd sdk/java
mvn -Prelease -Dgpg.keyname=<subkey-id>! clean verify      # dry run: signs, builds -sources/-javadoc, no upload
mvn -Prelease -Dgpg.keyname=<subkey-id>! clean deploy       # uploads to the Portal

# Kotlin (Dokka produces the -javadoc jar here)
cd ../kotlin
mvn -Prelease -Dgpg.keyname=<subkey-id>! clean verify
mvn -Prelease -Dgpg.keyname=<subkey-id>! clean deploy
```

`autoPublish` is **false**, so `deploy` uploads a *deployment* that waits in the
Portal. Review it at <https://central.sonatype.com/publishing/deployments> and
click **Publish** for each. A first publication under a brand-new namespace is
worth a human look before release.

## 5. After publishing

- `ai.eventium:eventium-sdk:0.1.0` and `ai.eventium:eventium-kotlin:0.1.0`
  appear on <https://central.sonatype.com> and, after sync (minutes to an hour),
  on <https://repo1.maven.org/maven2/ai/eventium/>.
- Confirm each artifact has its `.asc` signature and a `-sources.jar` and
  `-javadoc.jar` beside it — Central rejects a release missing any of them, so
  their presence is the post-hoc proof the profile did its job.
- Hand the published coordinates to Phase 7 for independent acceptance from the
  live registry (the same end-to-end check the five already-published SDKs
  passed).

## 6. The CI path (deferred; do NOT enable during a release window)

A later automated path replaces the one-shot local deploy. It is **not** enabled
yet, and must not land during the Dec 12 window — it is a CI-topology change.
When it does, the constraints are non-negotiable (Phase 1):

- The signing subkey + passphrase live as secrets on a **protected environment**
  with a **required reviewer**, so a workflow edit cannot self-serve them.
- Triggered on `workflow_dispatch` / tag only — **never** `pull_request` from a
  fork.
- Every action **pinned by commit SHA**, not a tag.
- **Never** on `eventium-ws-runner` / local-highcpu or any runner that shares a
  dind daemon: a job there can read a sibling job's injected secrets
  (measured — tcp 172.17.0.1:2375 open, unauthenticated). The dind remediation
  (Option D) lands first; CI signing follows it, with no deadline.

Until then, the one-shot local deploy in §4 is the supported path, and it
depends on nothing in CI.
