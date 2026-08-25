# Flow-Engine-Service — Design Notes

Design doc for a **new, standalone** service that drives the AMB Reminder WhatsApp Flow
dynamically (Mode B — `data_exchange`), with per-screen session/history tracking. Written
before any scaffolding exists; captures the analysis and decisions behind the plan so the
reasoning survives the "let's start from scratch" reset. Companion to `whatsapp-flows-notes.md`
(the original Mode A/B explainer) and `Flow-Service/` (the existing Mode A static-flow
implementation, which this does not touch or replace).

## 0. Locked-in decisions

These came out of explicit discussion — not defaults, don't relitigate without cause:

1. **No REST calls to `chat-bot-service`.** This service gets its own workflow engine,
   written from scratch, even though `chat-bot-service/engine/WorkflowEngine.java` already
   solves a similar problem. Reason discussed: `chat-bot-service`'s business rules
   (`applyNodeChoiceRule`, `simulateAction`, `applyFundsTimingRule`) are hardcoded Java per
   `nodeCode`, not data-driven — reading its `workflow_node`/`workflow_transition` tables
   directly would only get the graph shape, not the behavior, so a clean rewrite was chosen
   over both "call its API" and "reimplement by reading its tables."
2. **Scope = the 5-branch AMB flow already drafted** at
   `Flow-Service/src/main/resources/flows/amb_reminder_flow.json` (`WELCOME_SCREEN` →
   `AMB_REASON_SCREEN` (5 options) → one of 5 terminal screens). Not the full ~20-node
   `chat-bot-service` AMB_MENU graph (FUNDS_TIMING sub-questions, CASH_FLOW_MENU sub-branches,
   CHURN_REASON_MENU, etc.) — that graph stays out of scope unless asked for later.
3. **Same Postgres instance, new schema, zero shared tables.** Reuses the existing instance
   `chat-bot-service` and `Flow-Service` already share (docker-compose container
   `chat-bot-service-v2-postgres`, host port `5434`, db `chatbot`) rather than standing up a
   dedicated one — but gets its own Postgres **schema**, `flow_engine`, so it owns zero tables
   in common with `workflow_*` (`chat-bot-service`) or `flow_session`/`flow_step_event`
   (`Flow-Service`). `spring.datasource.url` sets `currentSchema=flow_engine`; `ddl-auto:
   update` plus `hibernate.hbm2ddl.create_namespaces: true` creates the schema itself on first
   boot, no manual migration needed. (Revision of the original plan, which called for a fully
   separate instance — changed once the scaffold existed, to cut down on extra infra to run
   locally. The isolation goal — no shared tables, no risk to the other two services' data —
   is unchanged, just enforced at the schema level instead of the instance level.)

## 1. What this service does

Two jobs:

1. **Drives WhatsApp Flow screens dynamically** — every screen transition is a `data_exchange`
   call Meta makes to us; the server decides the next screen instead of the Flow JSON
   resolving it client-side.
2. **Records every screen a customer was shown, as ordered history per session** — queryable
   later, e.g. "what did this customer see, in what order, with what data."

This is Mode B (`data_exchange`, encrypted) for navigation + Mode A (plain webhook) for the
final "complete" tap — same split `whatsapp-flows-notes.md` §3 already documents. Completion
stays unencrypted because nothing needs deciding once a terminal screen is reached — matches
the "Mode B does not replace Mode A" finding from that doc.

## 2. What was checked in `chat-bot-service` before designing this

- **`workflow_node`** (32 seeded rows) / **`workflow_transition`** (38 seeded rows) — confirmed
  the real shape: manually-assigned gapped node ids (100, 110, 120, ...), `node_type`
  (`START`/`MESSAGE`/`QUESTION`/`INPUT`/`ACTION`/`END`), transitions keyed by
  `event_code` + `option_index` (no more `OPTION_1/2/3` enum ceiling), `entry_reason_code`
  tagging on `AMB_MENU`'s 5 options, `conclusion_code` tagging on every `END` node.
- **`workflow_session`** (226 rows) / **`workflow_session_event`** — confirmed sessions are a
  straight line through the graph (`current_node_id`, `context` jsonb, `status`
  ACTIVE/COMPLETED — the other three enum values are unused scaffolding), and the event table
  is the append-only per-hop audit log this new service's `flow_node_history` is modeled after.
- **`WorkflowEngine.java`** (via `ENGINE_WALKTHROUGH.md`) — confirmed the engine is strictly
  forward-only (`start()`/`reply()`, no backward move), and that `WorkflowNode` already has
  dormant `backAllowed`/`homeAllowed`/`exitAllowed` columns that the engine never actually
  reads — i.e. "back" was scaffolded once but never implemented. Relevant because WhatsApp
  Flow's `BACK` action is a real thing Meta can send, and nothing in `chat-bot-service` shows
  how to handle it — this service has to solve that itself (see §4).
- **`ConversationController`** — confirmed it's explicitly documented as channel-agnostic
  ("A WhatsApp/web/IVR adapter would be a client of these same endpoints, not a fork of them"),
  which is *why* calling it was a real option on the table — ruled out per §0.1 anyway.
- **Postgres reality check** (`docker exec ... psql`) — confirmed `Flow-Service`'s
  `flow_session`/`flow_step_event` tables already live in the same `chatbot` database as
  `chat-bot-service`'s `workflow_*` tables, on the same instance (port 5434). This is the
  precedent §0.3 deliberately breaks from.

## 3. Data model (new schema, nothing shared)

Same *shape of idea* as `chat-bot-service`'s `workflow_node`/`workflow_transition`/
`workflow_session`/`workflow_session_event` — proven pattern — reimplemented standalone and
trimmed to what a Flow screen graph actually needs (no `ACTION`/`MESSAGE` node types, no
simulated backend calls, at least not yet).

| Table | Purpose | Key columns |
|---|---|---|
| `flow_node` | One row per WhatsApp screen | `node_id` (manual, gapped by 10 like `chat-bot-service`), `flow_code` (discriminator, default value now so a second flow later doesn't force a schema change), `screen_id` (WA screen name, e.g. `AMB_REASON_SCREEN`), `node_type` (`SCREEN` \| `TERMINAL`), `back_target_node_id` (nullable — where `BACK` goes) |
| `flow_transition` | One row per option → next screen | `transition_id` (auto-increment), `from_node_id`, `option_value` (e.g. `fund_now` — matches the form field's `data-source` id in the Flow JSON), `option_label`, `to_node_id`, `display_order` |
| `flow_session` | One open Flow instance | `flow_token` (PK), `wa_id`, `current_node_id`, `status` (`OPENED`/`IN_PROGRESS`/`COMPLETED`/`EXPIRED`), `context` jsonb (accumulated form fields, e.g. `amb_reason`), `started_at`, `last_interaction_at`, `completed_at` |
| `flow_node_history` | **The history table** — one row per Meta call for a session | `id`, `flow_token` FK, `node_id` FK, `screen_id` (denormalized for easy querying), `action_type` (`INIT`/`DATA_EXCHANGE`/`BACK`/`PING`/`COMPLETE`), `request_data` jsonb, `response_data` jsonb, `occurred_at` |

## 4. The engine (new, standalone — no HTTP calls out)

Four methods, mirroring `WorkflowEngine`'s shape but rewritten for this domain:

- **`init(flowToken, waId, entryScreenId)`** — creates `flow_session`, loads the entry node,
  writes a `flow_node_history` row (`INIT`), returns `{screen, data}`.
- **`dataExchange(flowToken, screenId, formData)`** — loads session + current node, matches
  the submitted field (e.g. `amb_reason=fund_now`) against that node's `flow_transition` rows
  by `option_value`, merges `formData` into `session.context`, moves `current_node_id`, writes
  a history row (`DATA_EXCHANGE`, request + response payloads), returns `{screen, data}` for
  the next screen. If the resolved node is `TERMINAL`, marks the session pre-completed —
  actual `COMPLETED` timestamp still comes from the plain webhook, since that's the
  authoritative "customer actually tapped Done" signal, not just "we routed them here."
- **`back(flowToken, screenId)`** — for this shallow 2-level graph, just look up
  `back_target_node_id` on the current node and re-serve that screen's last-known `data` from
  `context`; no reverse graph walk or history replay needed. (Simpler than replaying
  `flow_node_history`; revisit only if a deeper flow ever needs it.)
- **`ping()`** — stateless, returns `{"data": {"status": "active"}}`.

## 5. Endpoints

| Endpoint | Mode | Purpose |
|---|---|---|
| `POST /flows/data-endpoint` | Encrypted (RSA-OAEP + AES-GCM) | Dispatches `ping`/`INIT`/`data_exchange`/`BACK` to the engine — what Meta calls on every screen tap |
| `GET /webhook` / `POST /webhook` | Plain | Verification handshake + catches the terminal `nfm_reply` when a customer taps "Done" — marks `flow_session.status = COMPLETED`, writes a final history row |
| `POST /api/flows/trigger` | Plain, internal | Sends the Flow message to a WA number, mints `flow_token`, creates the `flow_session` row (same shape as `Flow-Service`'s `send-flow`, scoped to this service) |
| `GET /api/flow-sessions/{flowToken}/history` | Plain, internal | Returns the ordered `flow_node_history` rows — the "check user's history" requirement |

## 6. Crypto (mandatory now — navigation is `data_exchange`)

- `GenerateFlowKeys` — JDK-only RSA keypair generator (no OpenSSL), public key registered with
  Meta via `POST /{phone-number-id}/whatsapp_business_encryption`.
- `FlowCryptoService` — RSA-OAEP(SHA-256) to unwrap the AES key, AES/GCM/NoPadding to decrypt
  each request; re-encrypt the response with the same AES key and a bit-flipped IV,
  base64-encoded, `text/plain`, always HTTP 200 (errors go inside the encrypted payload, not
  the status code).
- Keys live under a gitignored `keys/` directory — same convention `Flow-Service` already uses.

## 7. Flow JSON changes needed

Structure (`routing_model`, screens, terminal `data` blocks) stays exactly as the version
already drafted in `Flow-Service/src/main/resources/flows/amb_reminder_flow.json` — only the
`on-click-action`s that used to resolve locally now call out to us. Full annotated version:

```json
{
  "version": "7.3",
  "routing_model": {
    "WELCOME_SCREEN": ["AMB_REASON_SCREEN"],
    "AMB_REASON_SCREEN": [
      "FUND_NOW_SCREEN",
      "FUNDS_SHORTLY_SCREEN",
      "CASH_FLOW_SCREEN",
      "UNAWARE_SCREEN",
      "INACTIVE_SCREEN"
    ],
    "FUND_NOW_SCREEN": [],
    "FUNDS_SHORTLY_SCREEN": [],
    "CASH_FLOW_SCREEN": [],
    "UNAWARE_SCREEN": [],
    "INACTIVE_SCREEN": []
  },
  "screens": [
    {
      "id": "WELCOME_SCREEN",
      "title": "AMB Reminder",
      "terminal": false,
      "data": {},
      "layout": {
        "type": "SingleColumnLayout",
        "children": [
          {
            "type": "TextBody",
            "text": "Welcome to HDFC\nHello, you are on the HDFC Bank WhatsApp Chat.\nWe need to share some urgent and important information about AMB maintenance in your Savings Account.\nYour balance maintenance in your saving account is currently low.\nTo help you continue enjoying all account benefits and avoid AMB non-maintenance charges in future, please let us know how you'd like to proceed."
          },
          {
            "type": "Footer",
            "label": "Continue",
            "on-click-action": {
              "name": "data_exchange",
              "payload": {}
            }
          }
        ]
      }
    },
    {
      "id": "AMB_REASON_SCREEN",
      "title": "Select a Reason",
      "terminal": false,
      "data": {},
      "layout": {
        "type": "SingleColumnLayout",
        "children": [
          {
            "type": "NavigationList",
            "name": "amb_reason",
            "list-items": [
              {
                "id": "fund_now",
                "main-content": {
                  "title": "Fund my account now",
                  "description": "Get a top-up link"
                },
                "on-click-action": {
                  "name": "data_exchange",
                  "payload": { "amb_reason": "fund_now" }
                }
              },
              {
                "id": "funds_shortly",
                "main-content": {
                  "title": "I expect funds shortly",
                  "description": "Funds arriving soon"
                },
                "on-click-action": {
                  "name": "data_exchange",
                  "payload": { "amb_reason": "funds_shortly" }
                }
              },
              {
                "id": "cash_flow_constraint",
                "main-content": {
                  "title": "Cash flow constraint",
                  "description": "Need more time"
                },
                "on-click-action": {
                  "name": "data_exchange",
                  "payload": { "amb_reason": "cash_flow_constraint" }
                }
              },
              {
                "id": "unaware_requirement",
                "main-content": {
                  "title": "I wasn't aware of this",
                  "description": "Didn't know about it"
                },
                "on-click-action": {
                  "name": "data_exchange",
                  "payload": { "amb_reason": "unaware_requirement" }
                }
              },
              {
                "id": "inactive_account",
                "main-content": {
                  "title": "This account is inactive",
                  "description": "Not in active use"
                },
                "on-click-action": {
                  "name": "data_exchange",
                  "payload": { "amb_reason": "inactive_account" }
                }
              }
            ]
          }
        ]
      }
    },
    {
      "id": "FUND_NOW_SCREEN",
      "title": "Fund Your Account",
      "terminal": true,
      "success": true,
      "data": {
        "amb_reason": { "type": "string", "__example__": "fund_now" }
      },
      "layout": {
        "type": "SingleColumnLayout",
        "children": [
          { "type": "TextHeading", "text": "Thank you!" },
          {
            "type": "TextBody",
            "text": "Please fund your account using the secure link below. This will help you avoid AMB non-maintenance charges."
          },
          {
            "type": "EmbeddedLink",
            "text": "Fund my account securely",
            "on-click-action": {
              "name": "open_url",
              "url": "https://www.hdfcbank.com/personal/save/accounts/fund-account"
            }
          },
          {
            "type": "Footer",
            "label": "Done",
            "on-click-action": {
              "name": "complete",
              "payload": { "amb_reason": "${data.amb_reason}" }
            }
          }
        ]
      }
    },
    {
      "id": "FUNDS_SHORTLY_SCREEN",
      "title": "Funds Expected",
      "terminal": true,
      "success": true,
      "data": {
        "amb_reason": { "type": "string", "__example__": "funds_shortly" }
      },
      "layout": {
        "type": "SingleColumnLayout",
        "children": [
          { "type": "TextHeading", "text": "You're all set" },
          {
            "type": "TextBody",
            "text": "Thanks for letting us know. We'll check back with you soon to make sure your balance is maintained."
          },
          {
            "type": "Footer",
            "label": "Done",
            "on-click-action": {
              "name": "complete",
              "payload": { "amb_reason": "${data.amb_reason}" }
            }
          }
        ]
      }
    },
    {
      "id": "CASH_FLOW_SCREEN",
      "title": "We Understand",
      "terminal": true,
      "success": true,
      "data": {
        "amb_reason": { "type": "string", "__example__": "cash_flow_constraint" }
      },
      "layout": {
        "type": "SingleColumnLayout",
        "children": [
          { "type": "TextHeading", "text": "We understand" },
          {
            "type": "TextBody",
            "text": "Thank you for sharing this with us. Our team will reach out to discuss options that may help ease your account maintenance requirements."
          },
          {
            "type": "Footer",
            "label": "Done",
            "on-click-action": {
              "name": "complete",
              "payload": { "amb_reason": "${data.amb_reason}" }
            }
          }
        ]
      }
    },
    {
      "id": "UNAWARE_SCREEN",
      "title": "About AMB",
      "terminal": true,
      "success": true,
      "data": {
        "amb_reason": { "type": "string", "__example__": "unaware_requirement" }
      },
      "layout": {
        "type": "SingleColumnLayout",
        "children": [
          { "type": "TextHeading", "text": "Here's a quick overview" },
          {
            "type": "TextBody",
            "text": "Average Monthly Balance (AMB) is the minimum balance your savings account must maintain each month to avoid a non-maintenance charge. Maintaining it helps you continue enjoying all account benefits without extra fees."
          },
          {
            "type": "Footer",
            "label": "Done",
            "on-click-action": {
              "name": "complete",
              "payload": { "amb_reason": "${data.amb_reason}" }
            }
          }
        ]
      }
    },
    {
      "id": "INACTIVE_SCREEN",
      "title": "Account Status",
      "terminal": true,
      "success": true,
      "data": {
        "amb_reason": { "type": "string", "__example__": "inactive_account" }
      },
      "layout": {
        "type": "SingleColumnLayout",
        "children": [
          { "type": "TextHeading", "text": "Thanks for letting us know" },
          {
            "type": "TextBody",
            "text": "Since this account isn't in active use, our team will review it and reach out with options, including closure if that's what you'd prefer."
          },
          {
            "type": "Footer",
            "label": "Done",
            "on-click-action": {
              "name": "complete",
              "payload": { "amb_reason": "${data.amb_reason}" }
            }
          }
        ]
      }
    }
  ]
}
```

Diff summary vs. the original static file:
- `WELCOME_SCREEN` Footer — `"name": "navigate"` → `"name": "data_exchange"`, dropped `"next"`.
- `AMB_REASON_SCREEN`'s 5 `NavigationList` items — each `"name": "navigate"` →
  `"name": "data_exchange"`, dropped each `"next"`. Payloads unchanged — that's exactly the
  `formData` `dataExchange()` matches against `option_value`.
- Terminal screens' `"complete"` actions — **unchanged**. Completion still goes through the
  plain webhook, not `data_exchange`.
- `routing_model` — unchanged. Meta still uses it to validate which screens our server is
  allowed to return, static or dynamic.
- **To confirm at implementation time**: whether this schema version requires a top-level
  `"data_api_version"` key once any screen uses `data_exchange` — not verified against current
  Meta docs yet, don't assume either way.
- `endpoint_uri` gets set on the Flow object via `PATCH /{flow-id}` (Graph API), not inside
  this JSON file — same as `whatsapp-flows-notes.md` §3 describes.

## 8. Project layout (for when the scaffold arrives)

```
entity/      FlowNode, FlowTransition, FlowSession, FlowNodeHistory, enums
repository/  Spring Data interfaces
engine/      FlowEngine — init / dataExchange / back / ping
crypto/      FlowCryptoService, GenerateFlowKeys
flowapi/     encrypted data-endpoint controller
webhook/     verification + plain nfm_reply receiver
trigger/     send-flow controller + WhatsAppClient
seed/        FlowSeeder — inserts this 6-node graph on startup, idempotent
config/      WhatsAppProperties
resources/flows/amb_reminder_flow.json   — the data_exchange version above
```

Build order once scaffolded: entities + seeder first (lowest risk, matches
`Flow-Service/tasks.md`'s ordering), crypto + encrypted endpoint last.

## 8a. Implementation status (2026-08-24) — everything above is now built and tested

All of §8's layout exists and every layer has passed its own test suite against the real shared
Postgres instance (`FlowEngineTest` — 11 cases; `FlowEncryptionServiceTest` — 2 cases, a
self-contained RSA/AES round-trip since no live Meta account exists to test against) plus a
manual curl smoke test of every HTTP endpoint. A few things changed or got added along the way,
reconciling this doc against a separate spec handed over mid-build:

- **`flow_node_history` gained real columns, kept its name.** The spec that prompted this pass
  called the entity `FlowJourneyLog` with `customer_id`/`event_type`/`selected_value` columns.
  Rather than rename the already-tested entity/table, `FlowNodeHistory` picked up `customerId`
  (denormalized from `FlowSession.waId`) and `selectedValue` (the matched option, e.g.
  `"fund_now"` — promoted out of the jsonb blobs so it's filterable without JSON parsing), and
  `HistoryActionType`'s values became business-readable and per-screen: `INIT`,
  `WELCOME_CONTINUE`, `AMB_REASON_SELECTED`, `BACK`, `COMPLETED` (no more generic
  `DATA_EXCHANGE`; no `PING`, since pings are never persisted — see `FlowEngine.ping()`). The
  `request_data`/`response_data` jsonb columns were kept alongside the new fields rather than
  dropped, since the spec's column list was a minimum, not an exclusive one.
- **"NOT_MET_AMB" batch/job linkage — confirmed not present anywhere in this repo tree**
  (searched `chat-bot-service`, `Flow-Service`, `WhatsappFlow`, this service — no matches).
  `WhatsappFlow/FLOW_SERVICE_ARCHITECTURE.md` turned out to be an unrelated, never-implemented
  discussion draft for wiring this same Flow JSON into `chat-bot-service` directly via a static
  `outcome_node_code` field — a different architecture than this service's dynamic
  `data_exchange` approach, nothing to reconcile there. Skipped per the spec's own "if
  available" hedge.
- **New config**: `whatsapp.waba-id` (`WA_WABA_ID` — one-time Flow registration only, unused at
  runtime so far), `whatsapp.app-secret` (`WA_APP_SECRET` — HMAC key for `X-Hub-Signature-256`),
  `whatsapp.rsa-private-key-path` (`WA_RSA_PRIVATE_KEY_PATH`, defaults to `keys/private_key.pem`,
  gitignored).
- **`X-Hub-Signature-256` is verified on BOTH endpoints**, not just the plain webhook as §3
  originally assumed — Meta signs the raw body on every request to a registered endpoint URI,
  encrypted payload or not. `WhatsAppSignatureVerifier` is shared by both controllers; both read
  the body as a raw `String` (not an `@RequestBody` DTO) specifically so the signature check runs
  against the exact bytes Meta signed, before Jackson touches anything.
- **`FlowEngine` gained `completeSession(flowToken, waIdFallback, ambReason, rawPayload)`** —
  called from the plain webhook once the terminal screen's `nfm_reply` arrives. Resolves the
  terminal `FlowNode` from `ambReason` directly (via `AMB_REASON_SCREEN`'s transitions), not from
  whatever `current_node_id` happens to hold — correct either way, and it's also what avoids a
  `NOT NULL` violation on the fallback-session path (a real bug caught by
  `completeSessionWithNoPriorSessionAtAllStillResolvesTheCorrectTerminalScreen`, fixed before it
  shipped).
- **`wa_id` passthrough hack for `INIT`**: Meta's `INIT` request never carries a phone number on
  its own — `WhatsAppClient.sendFlow()` now sets `flow_action_payload.data.wa_id` on the outbound
  trigger message specifically so it round-trips back verbatim on `INIT`, letting
  `FlowEngine.init()` populate a real `waId` instead of falling back to a placeholder.
- **Response codes on the encrypted endpoint**: `432` for a signature mismatch, `421` for a
  decryption failure — everything else (including business-logic errors) returns `200` with the
  error encoded inside the encrypted payload, per Meta's contract. These two specific numbers are
  from memory of Meta's reference implementation, not re-verified against current docs this
  session — worth double-checking before relying on them in a real integration test.

**Still open / not yet done**: no live Meta account or ngrok tunnel exists in this environment,
so nothing above has been exercised against Meta's actual Cloud API or Flow Builder — only
against real Postgres and a self-simulated crypto round-trip. `GenerateFlowKeys` (a JDK-only RSA
keypair generator, so a real key pair can be produced without OpenSSL) hasn't been built yet —
needed before any real end-to-end test.

## 9. Open items — not blocking, revisit during/after scaffolding

- Service name/package: settled as `whatsapp-flow-engine-service`,
  `com.hdfc.whatsapp_flow_engine_service`, port `8081` (distinct from `chat-bot-service`'s and
  `Flow-Service`'s default `8080`, so all three can run side by side locally).
- Postgres isolation level: settled per §0.3 — shared instance, dedicated `flow_engine` schema.
- Whether `Flow-Service`'s `/api/test/send-flow` becomes redundant for this specific flow once
  this service owns triggering + driving it dynamically — no action needed now, `Flow-Service`
  is untouched either way.
- `BACK` strategy (`back_target_node_id` column vs. history replay) — static column chosen for
  this shallow graph; revisit only if a deeper flow is added later.
- RSA key storage/rotation policy — not decided beyond "gitignored `keys/` dir," same as
  `Flow-Service`'s deferred plan.
