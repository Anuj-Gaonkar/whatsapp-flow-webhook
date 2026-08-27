# whatsapp-flow-engine-service

Standalone Spring Boot service that drives the **AMB Reminder** WhatsApp Flow end-to-end as a
fully **dynamic** (`data_exchange`) Flow — every screen transition is decided server-side, with
full per-step interaction history, rather than the static `navigate`/`complete`-only version
built earlier in `Flow-Service`. No REST calls to any other service in this repo; own database
schema, own encryption layer, own trigger endpoint.

Ships **three independent Flows** side by side: **v1** (the original 2-screen AMB Reminder Flow),
**v2** (a full in-depth, 22-screen journey matching chat-bot-service's richer conversational
script — see [v2: the full in-depth journey](#v2-the-full-in-depth-journey) and
`AMB_V2_FLOW_PLAN.md`), and **v3** (the same journey as v2, redesigned for the Flow medium's
native form idiom instead of chat-lifted copy — see
[v3: redesigned for the Flow medium](#v3-redesigned-for-the-flow-medium)). They're genuinely
separate Meta Flow objects/Flow IDs, registered with their own `endpoint_uri`s, sharing the same
codebase and encryption keypair — none is touched by another's existence. Adding a fourth flow
needs one new `FlowRegistry` entry, not new controller code — see
[One webhook route serving many flows](#one-webhook-route-serving-many-flows) (proven for real by
v3, added after that generalization with zero new controller code).

**See `ARCHITECTURE.md`** for the full request/response lifecycle of one Flow instance end to
end, the `flow_token`/`flow_id` mental model, and how v1/v2/v3 coexist in one codebase — this
README is organized by topic/feature, that doc is organized by "what happens, in what order."

## Overview

```
Meta Cloud API
      │
      ├── POST /webhook/flow[/{flowCode}]   (encrypted, each Flow's own endpoint_uri)  ─┐
      │      INIT / data_exchange / BACK / ping                                         │  drives
      │                                                                                  │  screen
      ├── POST /webhook        (plain, classic messaging webhook)                      ─┘  nav +
      │      nfm_reply → terminal screen's "complete" action                               records
      │                                                                                     completion
      └── POST /api/flows/trigger   (internal, not called by Meta - {"to", "flowCode"} in the body)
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
| Seeding | `FlowSeeder` | Idempotent `ApplicationRunner` — seeds v1 (7 nodes / 6 transitions) and v2 (22 nodes / 26 transitions), each guarded by its own `flow_code` check so either can seed independently into an already-bootstrapped DB |

## Data model

Own Postgres **schema** (`flow_engine`), inside the same shared instance `chat-bot-service` and
`Flow-Service` already use (`localhost:5434`, db `chatbot`) — no tables shared with either.

- **`flow_node`** — `node_id` (manual PK, matches the Flow JSON's screen IDs numerically),
  `flow_code` (`AMB_REMINDER` v1 / `AMB_REMINDER_V2` v2 — disjoint node-id ranges, 100-240 vs
  1000-1210), `screen_id` (unique across both flows), `node_type` (`SCREEN`/`TERMINAL`),
  `back_target_node_id`, `action_code` (nullable — v2-only; see below).
- **`flow_transition`** — `from_node_id`, `option_value` (null = single unconditional edge),
  `option_label`, `to_node_id`, `display_order`.
- **`flow_session`** — one row per Flow instance: `flow_token` (PK), `wa_id`, `current_node_id`,
  `status` (`OPENED`/`IN_PROGRESS`/`COMPLETED`/`EXPIRED`), `context` (jsonb, accumulated
  `data_exchange` payloads), `started_at`/`last_interaction_at`/`completed_at`.
- **`flow_node_history`** — one row per interaction: `flow_token`, `customer_id` (denormalized
  from `wa_id`), `node_id`/`screen_id`, `action_type` (`INIT`/`WELCOME_CONTINUE`/
  `AMB_REASON_SELECTED`/`DATA_EXCHANGE`/`BACK`/`COMPLETED` — `DATA_EXCHANGE` is v2's generic
  fallback; v1's two screens keep their own named event), `selected_value`,
  `request_data`/`response_data` (jsonb), `occurred_at` — the full "node access history" this
  service exists to provide.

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

## v2: the full in-depth journey

`amb_reminder_flow_v2.json` (22 screens, `FULL_*` screen ids) replicates the richer conversational
journey `chat-bot-service` implements as plain messages (`2026-08-10_amb_journey_v2_script_update.sql`)
as a native WhatsApp Flow instead — each of the 5 top-level branches gets its own sub-menu, a
couple of branches share a target screen, and several steps simulate a backend call before
landing on an ack. See `AMB_V2_FLOW_PLAN.md` for the full screen-by-screen design.

- **Simulated actions** (`flow_node.action_code`): `GENERATE_FUND_LINK`, `SCHEDULE_FUNDS_REMINDER`,
  `ROUTE_TO_EXECUTIVE`, `CONVERT_SALARY_ACCOUNT`, `LOG_CALLBACK_REQUEST` — a small hardcoded
  switch in `FlowEngine.applySimulatedAction()` (not a generic rule engine, same precedent as
  chat-bot-service's `WorkflowEngine.simulateAction`), fabricating fields like `payment_link`/
  `reminder_date`/`callback_id` into the session's context so they flow into the next screen's
  `${data.x}` bindings.
- **Completion routing**: every v2 terminal screen embeds a literal `outcome_screen` field (its
  own screen id) in its `complete` payload, so `FlowEngine.completeSession()` resolves the reached
  node with a direct, depth-independent screen_id lookup — instead of v1's single-hop
  `amb_reason`-keyed match, which can't generalize past one level. v1's payloads never carry this
  field, so v1 falls straight through to its original, unchanged logic.
- **v1 and v2 need two different `endpoint_uri`s** — `/webhook/flow` (v1) and
  `/webhook/flow/v2` (v2), both handled by `WhatsAppFlowController` (one generic
  `/webhook/flow/{flowCode}` route plus the bare `/webhook/flow` alias for v1 - see
  `FlowRegistry`). A real Meta INIT request does **not** carry a `screen` field (only
  `data_exchange`/`BACK` do, confirmed by WhatsApp Manager's Test UI rejecting a screen id absent
  from that Flow's routing_model when this was previously resolved from the body instead), so
  there is no way to tell v1 and v2 INITs apart from the request content alone when there's no
  `flow_session` row yet - the **path** is what disambiguates which entry screen (`WELCOME_SCREEN`
  vs `FULL_WELCOME_SCREEN`) that case falls back to. Trying to share one `endpoint_uri` between
  them would only matter for that no-row case (WhatsApp Manager's own Preview/Test button); see
  [One webhook route serving many flows](#one-webhook-route-serving-many-flows) below for why real
  traffic doesn't depend on the path at all.
- **Triggering v2**: `POST /api/flows/trigger` with `{"to": "...", "flowCode": "v2"}` (see
  [API endpoints](#api-endpoints)) — needs its own `WA_FLOW_ID_V2`, a genuinely separate Flow
  object created/published in WhatsApp Manager against `amb_reminder_flow_v2.json`. Its
  `endpoint_uri` can be set to either `.../webhook/flow/v2` or the same bare `.../webhook/flow`
  URL v1 uses — see [One webhook route serving many flows](#one-webhook-route-serving-many-flows)
  for why the bare URL works for every flow once real (trigger-originated) traffic is all you're
  serving. The encryption keypair and `app-secret` are shared as-is (Meta registers those per
  phone number, not per Flow).

### One webhook route serving many flows

`flow_token` is minted by **us**, not Meta — `FlowMessageSenderService.send()` writes the
`flow_session` row (with `current_node_id` already pointing at the right entry node for whichever
flow was just triggered) *before* the trigger message is even sent. Meta only ever echoes
`flow_token` back on every later INIT/data_exchange/BACK/`nfm_reply` call; it never repeats which
Flow ID it belongs to. So by the time INIT arrives, `FlowEngine.init()` can — and does — trust that
pre-existing row's `current_node_id` instead of a per-route default. That default (resolved via
`FlowRegistry`, keyed off the URL path) is only ever used as a **fallback** for the one case with
no such row: WhatsApp Manager's own Preview/Test button, which mints its own synthetic
`flow_token` out of band.

Net effect: for every real, trigger-originated session, which of the registered webhook paths Meta
happens to call back on no longer affects correctness at all. Adding a new flow (v3, ...) needs
one new `FlowRegistry` entry (`entryScreenId`, `metaFlowId` accessor, env var name) — no new
controller method, no new engine branching. `TriggerController` is a single route the same way:
`POST /api/flows/trigger` takes `flowCode` in the request body (defaults to `"v2"` when omitted —
v2 is the only Flow object actually deployed on this WABA account), not in the URL — so triggering
a fourth flow needs zero new endpoints on either side.

**Practical upshot once you're testing against a real, verified WABA number** (rather than
WhatsApp Manager's Preview button): you can point *every* Flow object's `endpoint_uri` at the
exact same `.../webhook/flow` URL and call `POST /api/flows/trigger` for all of them — the
`flowCode` you pass there is what picks the entry screen/Meta Flow ID to send, and the resulting
`flow_session` row is what correctly routes every subsequent `data_exchange` back through that
one shared webhook URL, regardless of which flow it belongs to. The per-flow paths
(`/webhook/flow/v2`, `/webhook/flow/v3`, ...) still exist and keep working — they're only needed
again if you go back to testing an unpublished/no-trigger-call flow via Preview, since that's the
one case with no `flow_session` row to trust yet.

**Another WhatsApp Manager Preview quirk found alongside this**: Preview can render a Flow's
static entry screen straight from the JSON with no `INIT` round trip at all (nothing dynamic to
fetch for it) — so the very first call we ever see for a token can be a `data_exchange`, not an
`INIT`. `dataExchange()` had no fallback-session handling (unlike `init()`/`completeSession()`,
which both already tolerate "no row yet"), so this 500'd with `Unknown flow session`. Fixed the
same way: a missing row is treated as starting fresh from whichever screen the call says it's on.
- **Accepted simplification**: `FULL_FUNDS_TIMING_SCREEN` and `FULL_CALLBACK_CONFIRM_SCREEN` are
  each reachable from two different parent screens, but `back_target_node_id` is a single static
  value (same simplification v1 already made) — each just picks one fixed back target.

## v3: redesigned for the Flow medium

A third, independent Flow — `amb_reminder_flow_v3.json`, flow_code `AMB_REMINDER_V3`, screen ids
prefixed `PRO_` — added after testing v2 surfaced a real design problem: v2's copy was ported
almost verbatim from `chat-bot-service`'s **chat** script, and WhatsApp Flow is a **screen-based
form** medium, not a chat thread. Concretely, 6 of v2's screens were just one lifted chat line
(`"Thank you for letting us know."`) sitting on an otherwise-empty full-screen canvas — because
each was forced onto its own screen by Meta's rule that a `NavigationList` can't share a screen
with any other component, splitting what was originally one combined ack+menu screen into two
thin ones.

v3 doesn't touch v1 or v2 at all — it's a genuinely separate Flow object, sharing only the
codebase, `FlowRegistry`-driven routing, and encryption keypair, added purely as new `FlowRegistry`
entries/seed data/JSON (see [One webhook route serving many flows](#one-webhook-route-serving-many-flows)
above — this is the first real flow added since that generalization, and needed zero new
controller code). Same branching/terminal outcomes as v2, but:

- The 4 ack+menu pairs are each **merged into one screen**, using `RadioButtonsGroup` instead of
  `NavigationList` (a component Meta allows alongside headings/body text on the same screen) —
  `FULL_FUNDS_SHORTLY_ACK_SCREEN` + `FULL_FUNDS_TIMING_SCREEN` becomes one `PRO_FUNDS_TIMING_SCREEN`,
  and likewise for the cash-flow, unaware, and churn-reason branches. 22 screens → 18, and one
  fewer screen-transition tap per branch.
- Copy on the merged/menu screens is rewritten for a screen (a real heading plus 1–2 sentences of
  context), not lifted one-liners — e.g. `PRO_FUNDS_TIMING_SCREEN`: *"Got It" / "Thanks for
  letting us know funds are on the way. When should we expect them, so we can set the right
  reminder?"* The 13 screens that were already fine in v2 (every terminal screen, `PRO_WELCOME_SCREEN`,
  `PRO_FUND_NOW_SCREEN`, `PRO_OTHER_REASON_SCREEN`) carry over with only their id renamed.
- `FlowEngine` needed **zero changes** for this — `matchTransition()` already only checks whether
  the submitted form data contains a transition's `option_value`, regardless of which component
  or field name produced it, so `RadioButtonsGroup`'s `${form.field_name}` submission works
  identically to `NavigationList`'s per-row payload.
- Node ids: 2000–2170, gapped by 10, in `FlowSeeder`'s `seedV3Nodes()`/`seedV3Transitions()` —
  4 fewer transitions than v2 too (no unconditional ack→menu hop needed once they're one screen).
- Triggered via `POST /api/flows/trigger` with `{"flowCode": "v3", ...}` (needs `WA_FLOW_ID_V3`);
  Meta calls back on whichever `endpoint_uri` this Flow object is registered against —
  `/webhook/flow/v3`, or the shared bare `/webhook/flow` (see
  [One webhook route serving many flows](#one-webhook-route-serving-many-flows)).

**Not yet confirmed**: whether Meta's per-list-item title-length limits (hit on `NavigationList`
in v2, ≤30 chars) also apply to `RadioButtonsGroup`'s `data-source` — kept all v3 option titles
short regardless as a precaution, but this hasn't been upload-tested against the real validator
yet.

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
| `flow-id` | `WA_FLOW_ID` | The published/testable v1 Flow's ID |
| `flow-id-v2` | `WA_FLOW_ID_V2` | The **separate** v2 Flow's ID — see [v2: the full in-depth journey](#v2-the-full-in-depth-journey) |
| `flow-id-v3` | `WA_FLOW_ID_V3` | The **separate** v3 Flow's ID — see [v3: redesigned for the Flow medium](#v3-redesigned-for-the-flow-medium) |
| `flow-mode` / `flow-mode-v2` / `flow-mode-v3` | `WA_FLOW_MODE` / `WA_FLOW_MODE_V2` / `WA_FLOW_MODE_V3` | `"draft"` or `"published"`, defaults to `published`. Must match that Flow object's actual state in WhatsApp Manager, or triggering it fails with `131009` ("Sending a flow in a draft state requires setting the mode to 'draft'") |
| `flow-encryption-enabled` | `WA_FLOW_ENCRYPTION_ENABLED` | Defaults to `true`; applies to every flow (v1/v2/v3/...) uniformly. See caveat below |

Set these as real environment variables (IntelliJ Run Configuration → Environment variables, or
your shell) — never put real values in `application.yaml` or commit them. `.gitignore` already
excludes `keys/`, `application-local.yaml`, and `*.env`.

**`flow-mode*` caveat:** while you're iterating on a Flow's JSON in WhatsApp Manager without
hitting Publish yet, set its `WA_FLOW_MODE*` to `draft` so trigger calls keep working against the
draft version; flip it back to `published` (or unset it — that's the default) once you actually
publish that Flow there.

**`flow-encryption-enabled` caveat:** this is a dev/integration escape hatch, not part of Meta's
contract. Set to `false` and every `/webhook/flow*` route (v1, v2, v3, or any future flow —
orthogonal to which flow_code is being routed) accepts and returns **plain JSON** instead of the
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
| `POST /webhook/flow` | Encrypted Flow data-endpoint for **v1** (Meta calls this) |
| `POST /webhook/flow/{flowCode}` | Same, for any other flow (`/v2`, `/v3`) — a distinct `endpoint_uri` registered against that Flow object; see [FlowRegistry](#one-webhook-route-serving-many-flows) |
| `GET` / `POST /webhook` | Classic messaging webhook — verification handshake + `nfm_reply` completion (Meta calls this) |
| `POST /api/flows/trigger` | `{"to": "<E.164>", "flowCode": "v2"}` → sends that flow's message, mints `flow_token`. `flowCode` defaults to `"v2"` when omitted — one route for every flow, see [One webhook route serving many flows](#one-webhook-route-serving-many-flows) |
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

- `FlowEngineTest` (15 tests) — v1: full screen-graph traversal, back navigation,
  fallback-session edge cases (no prior trigger call, no `wa_id`, stale context from a reused
  `flow_token`, and a `data_exchange` arriving with no prior session row at all - see WhatsApp
  Manager's Preview quirk below), history recording, and
  `initTrustsAnExistingSessionsCurrentNodeOverTheDefaultEntryScreen` — the regression test for the
  one-webhook-route-per-many-flows fix: pre-creates a `flow_session` row (mirroring what
  `FlowMessageSenderService.send()` does at trigger time) and proves `init()` resolves the entry
  screen from that row, not from whatever default the route passed in.
- `FlowEngineV2Test` (10 tests) — v2: all 5 branches end-to-end, simulated-action fields
  (`payment_link`/`reminder_date`/`callback_id`/etc.) landing in the response, shared screens
  reachable from both parents, `outcome_screen`-based completion routing.
- `FlowEngineV3Test` (10 tests) — v3: the same 5 branches/assertions as `FlowEngineV2Test`, minus
  the separate ack-screen hop each branch no longer has now that it's merged into the menu screen.
- `FlowSeederTest` (3 tests) — v1, v2, and v3 all seed independently, re-running the seeder
  doesn't duplicate any flow's rows, and v3 has exactly 18 screens (v2's 22 minus the 4 merged
  ack screens).
- `WhatsAppFlowControllerInitTest` (3 tests) — full encrypted controller round trip sending **no**
  `screen` field at all (matching what a real INIT actually looks like) and proving the entry
  screen is decided purely by which path was called (`/webhook/flow` → `WELCOME_SCREEN`,
  `/webhook/flow/v2` → `FULL_WELCOME_SCREEN`, `/webhook/flow/v3` → `PRO_WELCOME_SCREEN`) when no
  `flow_session` row exists yet.
- `FlowEncryptionServiceTest` (2 tests) — full encrypt/decrypt round trip playing Meta's side,
  flipped-IV response verification, garbage-input rejection.
- `WhatsAppFlowControllerPlaintextModeTest` (4 tests) — `whatsapp.flow-encryption-enabled=false`:
  every `/webhook/flow*` route accepts/returns plain JSON and skips signature verification,
  proven on both the bare v1 path and `/webhook/flow/v2` (not accidentally v1-only).
- `TriggerControllerTest` (4 tests) — the single-route `POST /api/flows/trigger` consolidation:
  an omitted `flowCode` still defaults to `v2`'s own missing-config check, an explicit `flowCode`
  routes to that flow's own env var, and an unrecognized `flowCode` is a 400, not a 500. Exercises
  only the config-validation branch (no real Meta/network call), since WA_PHONE_NUMBER_ID/
  WA_ACCESS_TOKEN are blank in the test environment and short-circuit before any HTTP call.

**Dev-DB gotcha if you add another `HistoryActionType` value later:** Hibernate generates a
Postgres `CHECK` constraint listing an enum's valid values *at the time the DDL was first
created* — `ddl-auto: update` does not rewrite that constraint when the Java enum gains a new
constant, so inserting the new value fails with
`violates check constraint "flow_node_history_action_type_check"` even though the column/table
already exist. Fix on an already-bootstrapped dev DB:
```sql
ALTER TABLE flow_engine.flow_node_history DROP CONSTRAINT IF EXISTS flow_node_history_action_type_check;
```
(harmless to drop — the enum itself is still enforced app-side; only matters for a DB that was
bootstrapped before the enum gained its latest value.)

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
