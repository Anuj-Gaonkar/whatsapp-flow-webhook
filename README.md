# whatsapp-flow-engine-service

Standalone Spring Boot service that drives the **AMB Reminder** WhatsApp Flow end-to-end as a
fully **dynamic** (`data_exchange`) Flow — every screen transition is decided server-side, with
full per-step interaction history, rather than the static `navigate`/`complete`-only version
built earlier in `Flow-Service`. No REST calls to any other service in this repo; own database
schema, own encryption layer, own trigger endpoint.

## Overview

```
Meta Cloud API
      │
      ├── POST /webhook/flow   (encrypted, Flow's own endpoint_uri)  ─┐
      │      INIT / data_exchange / BACK / ping                       │  drives screen-to-screen
      │                                                                │  navigation
      ├── POST /webhook        (plain, classic messaging webhook)    ─┘  + records completion
      │      nfm_reply → terminal screen's "complete" action
      │
      └── POST /api/flows/trigger   (internal, not called by Meta)
             sends the Flow message to a WhatsApp number
```

These are **two genuinely separate registrations in Meta** — see
[Two webhooks, not one](#two-webhooks-not-one) below. Conflating them is the single most common
source of confusion when testing this service.

## Architecture

| Layer | Classes | Responsibility |
|---|---|---|
| Entities | `FlowNode`, `FlowTransition`, `FlowSession`, `FlowNodeHistory` | The flow graph (nodes + transitions, seeded from the Flow JSON) and per-customer runtime state (one `FlowSession` row per Flow instance, one `FlowNodeHistory` row per interaction) |
| Engine | `FlowEngine` | One method per Meta action (`init`/`dataExchange`/`back`/`ping`/`completeSession`); the only place that touches session state or writes history |
| Crypto | `FlowEncryptionService`, `WhatsAppSignatureVerifier` | RSA-OAEP-SHA256 unwrap of the per-request AES key, AES-128-GCM decrypt/encrypt, `X-Hub-Signature-256` HMAC verification |
| Controllers | `WhatsAppFlowController`, `WhatsAppMessagingWebhookController`, `TriggerController`, `FlowSessionController` | HTTP boundary — see [Two webhooks, not one](#two-webhooks-not-one) |
| Trigger | `FlowMessageSenderService`, `WhatsAppClient` | Mints a `flow_token`, creates the `OPENED` session row, sends the Flow message via Meta's Graph API |
| Seeding | `FlowSeeder` | Idempotent `ApplicationRunner` that seeds the AMB Reminder Flow's 7 nodes / 6 transitions on startup |

## Data model

Own Postgres **schema** (`flow_engine`), inside the same shared instance `chat-bot-service` and
`Flow-Service` already use (`localhost:5434`, db `chatbot`) — no tables shared with either.

- **`flow_node`** — `node_id` (manual PK, matches the Flow JSON's screen IDs numerically),
  `flow_code`, `screen_id` (unique), `node_type` (`SCREEN`/`TERMINAL`), `back_target_node_id`.
- **`flow_transition`** — `from_node_id`, `option_value` (null = single unconditional edge),
  `option_label`, `to_node_id`, `display_order`.
- **`flow_session`** — one row per Flow instance: `flow_token` (PK), `wa_id`, `current_node_id`,
  `status` (`OPENED`/`IN_PROGRESS`/`COMPLETED`/`EXPIRED`), `context` (jsonb, accumulated
  `data_exchange` payloads), `started_at`/`last_interaction_at`/`completed_at`.
- **`flow_node_history`** — one row per interaction: `flow_token`, `customer_id` (denormalized
  from `wa_id`), `node_id`/`screen_id`, `action_type` (`INIT`/`WELCOME_CONTINUE`/
  `AMB_REASON_SELECTED`/`BACK`/`COMPLETED`), `selected_value`, `request_data`/`response_data`
  (jsonb), `occurred_at` — the full "node access history" this service exists to provide.

Tables and the schema itself are created automatically on startup
(`hibernate.hbm2ddl.create_namespaces: true` + `ddl-auto: update`) — no manual migration needed.

## Two webhooks, not one

| | `/webhook/flow` (`WhatsAppFlowController`) | `/webhook` (`WhatsAppMessagingWebhookController`) |
|---|---|---|
| Registered as | The **Flow object's own `endpoint_uri`**, set in WhatsApp Manager against that specific Flow | The app's general messaging webhook, subscribed to the `messages` field under **Meta App Dashboard → Webhooks → Whatsapp Business Account** |
| Encryption | RSA/AES-encrypted, `data_api_version: 3.0` | Plain JSON, HMAC-signed only |
| Called for | Every screen tap while the Flow is open — `INIT`, `data_exchange`, `BACK`, and Meta's periodic `ping` health check | Only when the customer taps **"Done"** on a *terminal* screen (`"on-click-action": {"name": "complete"}`) — arrives as an ordinary inbound message with `interactive.type == "nfm_reply"` |
| Effect | Drives screen-to-screen navigation via `FlowEngine.init/dataExchange/back` | Extracts `amb_reason` from `nfm_reply.response_json` and calls `FlowEngine.completeSession()` — the only place `flow_session.status` becomes `COMPLETED` |

**Important:** WhatsApp Manager's own **Flow Builder "Preview" tool** only exercises
`/webhook/flow` — it has no real phone number attached, so it can never deliver an `nfm_reply`
and a Preview session will never reach `COMPLETED`. Seeing `INIT` fire again immediately after a
terminal screen in Preview logs is expected behavior, not a bug. To see a real completion, you
need the full real-phone path: `/api/flows/trigger` → an actual WhatsApp conversation → tapping
"Done" on the phone.

## Prerequisites

- Java 21, Maven wrapper (`./mvnw`, included).
- Postgres reachable at `localhost:5434`, database `chatbot`, user/password `chatbot` — same
  instance as `chat-bot-service`/`Flow-Service`. This service creates its own `flow_engine`
  schema and tables; it does not create the database itself.
- A Meta developer account with:
  - A WhatsApp Business Account (WABA) and phone number.
  - An access token with `whatsapp_business_messaging` (+ `whatsapp_business_management` to
    create/publish the Flow via API).
  - An RSA key pair (`tools/GenerateFlowKeys` generates one, JDK-only, no OpenSSL needed) whose
    **public** half is registered via `POST /{phone-number-id}/whatsapp_business_encryption` as
    `application/x-www-form-urlencoded` with `--data-urlencode 'business_public_key=...'` — not
    JSON, not multipart. Confirm registration with
    `GET /{phone-number-id}/whatsapp_business_encryption` (`business_public_key_signature_status:
    "VALID"`).
  - The Flow (`src/main/resources/flows/amb_reminder_flow.json`) created in WhatsApp Manager,
    its `endpoint_uri` pointed at your tunnel's `/webhook/flow`, and its business-encryption
    health check passing.
  - Your test recipient's number added to the **allowed recipients list** (required in
    development mode — see [Known issues](#known-issues--current-blockers)).
- [ngrok](https://ngrok.com/) (or similar) — Meta requires an HTTPS URL for both webhooks above;
  the URL changes on every free-tier restart, so re-verify both registrations each time.

## Configuration

`application.yaml`'s `whatsapp` block, entirely env-var backed:

| Property | Env var | Notes |
|---|---|---|
| `waba-id` | `WA_WABA_ID` | |
| `phone-number-id` | `WA_PHONE_NUMBER_ID` | |
| `access-token` | `WA_ACCESS_TOKEN` | Prefer a System User token over a 24h temporary one |
| `verify-token` | `WA_VERIFY_TOKEN` | You choose this; must match what you enter when registering `/webhook` |
| `app-secret` | `WA_APP_SECRET` | HMAC key for `X-Hub-Signature-256`, verified on **both** webhooks |
| `rsa-private-key-path` | `WA_RSA_PRIVATE_KEY_PATH` | Defaults to `keys/private_plain.pem`; PKCS8 PEM |
| `rsa-private-key-passphrase` | `WA_RSA_PRIVATE_KEY_PASSPHRASE` | Only if the key above is `-----BEGIN ENCRYPTED PRIVATE KEY-----` and AES-encrypted — see caveat below |
| `flow-id` | `WA_FLOW_ID` | The published/testable Flow's ID |
| `flow-encryption-enabled` | `WA_FLOW_ENCRYPTION_ENABLED` | Defaults to `true`. See caveat below |

Set these as real environment variables (IntelliJ Run Configuration → Environment variables, or
your shell) — never put real values in `application.yaml` or commit them. `.gitignore` already
excludes `keys/`, `application-local.yaml`, and `*.env`.

**`flow-encryption-enabled` caveat:** this is a dev/integration escape hatch, not part of Meta's
contract. Set to `false` and `/webhook/flow` accepts and returns **plain JSON** instead of the
RSA/AES envelope, and skips `X-Hub-Signature-256` verification too (tied to the same flag — a
plaintext request was never signed by Meta in the first place). This exists for the case where
this service sits behind a middleware that is itself the thing registered with WABA and already
handles Meta's real encryption/signing before forwarding the (now-decrypted) request here. Never
set this to `false` for a Flow whose public key is registered directly with Meta — Meta's real
client will keep sending genuinely encrypted, genuinely signed requests regardless of what this
flag says, and they'll fail to parse as JSON.

**Passphrase-encrypted key caveat:** `readPrivateKeyFromDisk()` supports
`-----BEGIN ENCRYPTED PRIVATE KEY-----` PKCS8 keys via `EncryptedPrivateKeyInfo` — but only if
the PBES2 encryption scheme is **AES** (the JDK's `SunJCE` provider's `PBES2Parameters` parser
doesn't reliably support other ciphers like 3DES). If you generate a key with
`openssl genrsa -des3` (3DES) and hit `PBE parameter parsing error: expecting the object
identifier for AES cipher`, don't fight the JDK — pre-decrypt it once instead:

```bash
openssl pkey -in private.pem -passin pass:<passphrase> -out private_plain.pem
```

and point `rsa-private-key-path` at the resulting plain PKCS8 file. Meta's contract never
requires a passphrase-protected key in the first place, so this is the simplest fix.

## Running it

```powershell
./mvnw spring-boot:run
```

App starts on `:8081` (deliberately different from `chat-bot-service`/`Flow-Service`, both on
`8080`, so all three can run side by side locally).

## API endpoints

| Endpoint | Purpose |
|---|---|
| `POST /webhook/flow` | Encrypted Flow data-endpoint (Meta calls this) |
| `GET` / `POST /webhook` | Classic messaging webhook — verification handshake + `nfm_reply` completion (Meta calls this) |
| `POST /api/flows/trigger` | `{"to": "<E.164>"}` → sends the Flow message, mints `flow_token` |
| `GET /api/flow-sessions/{flowToken}/history` | Full `flow_node_history` for one session |
| `GET /actuator/health` | Ops health check |
| `GET /swagger-ui/index.html` | OpenAPI UI for the two endpoints above |

## How we fixed the encryption issue

The encrypted data-endpoint's RSA-OAEP unwrap failed against **every real Meta request** with
`BadPaddingException`, for most of a debugging session — despite the key, its registration, and
the algorithm all eventually being independently confirmed correct. This is what actually broke,
in the order it was found:

### Symptom
`unwrapAesKey()` threw `BadPaddingException: Padding error in decryption` on every live health
check and every real Flow interaction, while a from-scratch, all-Java round-trip test
(`FlowEncryptionServiceTest`) always passed using the exact same code.

### False leads, ruled out one at a time
1. **Missing app secret** — was genuinely missing at first; fixed, didn't resolve the failure.
2. **Stale/wrong key registered with Meta** — ruled out: `GET
   /{phone-number-id}/whatsapp_business_encryption` showed `business_public_key_signature_status:
   "VALID"` and the key was byte-identical (`openssl rsa -pubin -modulus`) to the local file.
3. **Request tampering in transit (ngrok)** — ruled out: our own `X-Hub-Signature-256` HMAC check
   passed on every attempt, which is only possible if the body arrived byte-for-byte unmodified.
4. **Wrong public-key registration format** — this one was real: the first attempt used a JSON
   body, the second used `multipart/form-data`. Both wrong. The correct format, confirmed from
   Meta's own official docs, is `application/x-www-form-urlencoded` with
   `--data-urlencode 'business_public_key=...'`. Fixed, but the health check still failed
   identically afterward — so this wasn't the (whole) answer either.
5. **Passphrase-encrypted private key** — a real, separate bug (see the caveat in
   [Configuration](#configuration) above), but fixing it didn't resolve the OAEP failure once the
   key itself was loadable.

### Root cause
Java's named cipher transformation `"RSA/ECB/OAEPWithSHA-256AndMGF1Padding"` does **not** mean
"SHA-256 for both the main OAEP hash and the MGF1 digest." It only sets the main hash to
SHA-256 — **the MGF1 digest silently stays at the JDK's default of SHA-1** unless you pass an
explicit `OAEPParameterSpec` naming the MGF1 digest too. Meta's real Node.js client sets
`oaepHash: "sha256"`, which sets *both* the main hash and MGF1 to SHA-256 — a genuine mismatch
against what the named transformation was actually doing.

This was invisible in self-testing because `FlowEncryptionServiceTest` used the same ambiguous
named transformation on **both** the simulated-Meta encrypt side and the real decrypt side — so
it was internally self-consistent (SHA-256 main / SHA-1 MGF1 on both ends) and always passed,
regardless of whether the assumption matched reality.

### How it was proven, independent of any of our own code
A raw OpenSSL decrypt of an **actual captured Meta health-check request** (from ngrok's
inspector), forcing explicit SHA-256 for both hashes:

```bash
openssl pkeyutl -decrypt -inkey private_plain.pem -in encrypted_aes_key.bin \
  -pkeyopt rsa_padding_mode:oaep -pkeyopt rsa_oaep_md:sha256 -pkeyopt rsa_mgf1_md:sha256 \
  -out decrypted_aes_key.bin
```

succeeded on the first try, cleanly, entirely outside the JVM — proving the key, the
registration, and the true SHA-256/SHA-256 assumption were all correct, and pinpointing the bug
specifically to how Java's named transformation had been interpreted.

### The fix
`FlowEncryptionService.unwrapAesKey()` now uses the generic `"RSA/ECB/OAEPPadding"`
transformation with an **explicit** `OAEPParameterSpec`:

```java
private static final String RSA_TRANSFORMATION = "RSA/ECB/OAEPPadding";
private static final OAEPParameterSpec RSA_OAEP_PARAMETER_SPEC =
        new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT);
```

`FlowEncryptionServiceTest`'s simulated-Meta encrypt side was fixed the same way, so it now
genuinely proves correctness instead of just being self-consistent with a wrong assumption.

**Takeaway for anyone touching this code:** never trust a JDK named OAEP transformation string
like `OAEPWithSHA-256AndMGF1Padding` to mean what it sounds like it means for *both* hash
parameters — always pass an explicit `OAEPParameterSpec` naming both, and verify against a real
captured request (not just an all-Java round trip) whenever integrating with a non-Java peer.

## Testing

`@SpringBootTest`, no mocking, runs against the real dev Postgres — same convention as every
sibling project in this repo.

```powershell
./mvnw test
```

- `FlowEngineTest` (13 tests) — full screen-graph traversal, back navigation, fallback-session
  edge cases (no prior trigger call, no `wa_id`, stale context from a reused `flow_token`),
  history recording.
- `FlowEncryptionServiceTest` (2 tests) — full encrypt/decrypt round trip playing Meta's side,
  flipped-IV response verification, garbage-input rejection.

## Known issues / current blockers

The encryption layer and the engine are both fully verified working. What's currently blocking a
complete real-phone end-to-end test is entirely on the Meta/WhatsApp account side, not this
codebase:

- **`(#131030) Recipient phone number not in allowed list`** — expected in development mode;
  add the recipient in Meta App Dashboard → WhatsApp → API Setup, verify the code sent to their
  phone.
- **`(#139000) Blocked by Integrity`** — most likely no active 24-hour customer service window
  (have the recipient message the business number first) or the Flow still being in **Draft**
  status rather than **Published**; account quality/restriction status is a further fallback
  check. See `RESUME_NOTES.md` for the full troubleshooting order.

## Further reading

- `flow-engine-service-notes.md` — original design doc: locked-in architecture decisions, full
  annotated Flow JSON, data model rationale.
- `RESUME_NOTES.md` — session-by-session debugging history and current status, kept up to date
  as a resume point between sessions.
