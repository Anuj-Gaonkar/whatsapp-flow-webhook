# Architecture & Flow Lifecycle

This document explains how `whatsapp-flow-engine-service` actually works end-to-end: the two
distinct webhooks Meta calls, the full request/response lifecycle of one Flow instance, how
multiple Flow versions (v1/v2/v3) coexist in one codebase, and the current layered architecture.
It's a companion to `README.md` (which is organized by topic/feature) — this one is organized by
"what happens, in what order."

---

## 1. The two webhooks — `/webhook` vs `/webhook/flow`

Meta calls this service on **two completely separate URLs**, registered in two completely
separate places in Meta's tooling. Conflating them is the single most common source of confusion
when testing this service.

| | `/webhook/flow` (`WhatsAppFlowController`) | `/webhook` (`WhatsAppMessagingWebhookController`) |
|---|---|---|
| Registered as | A **Flow object's own `endpoint_uri`** — set per-Flow in WhatsApp Manager | The app's general messaging webhook — subscribed once in **Meta App Dashboard → Webhooks → WhatsApp Business Account** |
| Transport | Encrypted (RSA-OAEP-wrapped AES key + AES-128-GCM body), `data_api_version: 3.0` | Plain JSON |
| Signed by | `X-Hub-Signature-256` (HMAC-SHA256 over the raw body, keyed on the app secret) — checked on both | |
| Called for | Every screen interaction while the Flow is open: `INIT`, `data_exchange`, `BACK`, plus Meta's periodic `ping` health check | Only once, when the customer taps **"Done"** on a *terminal* screen — arrives as an ordinary inbound message with `interactive.type == "nfm_reply"` |
| Drives | Screen-to-screen navigation, via `FlowEngine.init/dataExchange/back` | Extracts the terminal screen's payload from `nfm_reply.response_json` and calls `FlowEngine.completeSession()` — the **only** place `flow_session.status` becomes `COMPLETED` |
| Verification handshake | None (Meta doesn't do a `GET` challenge against this one) | `GET /webhook` with `hub.mode`/`hub.verify_token`/`hub.challenge` — Meta's one-time proof you own the URL, checked against `WA_VERIFY_TOKEN` |

**Why both exist:** the Flow's own screens are a self-contained mini-app that Meta drives through
your `endpoint_uri` — that's `/webhook/flow`. But the *result* of that mini-app (what the customer
ultimately chose) is delivered back to you the same way any other message would be — as a normal
inbound WhatsApp message on your regular messaging webhook, `/webhook`. A Flow session is only
really "done," from this service's point of view, once that second webhook fires — reaching a
`TERMINAL` screen server-side is not the same as the customer tapping the final "Done" button on
their phone.

**WhatsApp Manager's own "Preview"/Test button only exercises `/webhook/flow`** — it has no real
phone number attached, so it can never deliver an `nfm_reply`, and a Preview session never reaches
`COMPLETED`. Seeing an `INIT` fire again right after what looks like a terminal screen in Preview
logs is expected, not a bug.

---

## 2. Full lifecycle of one Flow instance

### 2.1 The mental model: `flow_token` vs `flow_id`

- **`flow_id`** is Meta's identifier for the *Flow object itself* (the JSON you upload and
  publish in WhatsApp Manager). One per Flow — `WA_FLOW_ID` (v1), `WA_FLOW_ID_V2`, `WA_FLOW_ID_V3`.
  It only ever appears **once**, in the trigger message we send to open the Flow.
- **`flow_token`** is an opaque string **we mint**, not Meta — a fresh `UUID` per Flow instance,
  created in `FlowMessageSenderService.send()` before the trigger message is even sent. Meta
  never inspects it; it just echoes it back verbatim on every subsequent `INIT`/`data_exchange`/
  `BACK`/`ping`(no)/`nfm_reply` call. **`flow_token` is the only thing that ties a later call back
  to "which flow, which customer, which screen"** — Meta does not repeat `flow_id` on any of those
  later calls.

This is exactly why the `flow_session` table (keyed by `flow_token`) is the single source of
truth for "what flow/screen is this token on" — not the URL Meta happens to call back on.

### 2.2 Step by step

```
 1. POST /api/flows/trigger  {"to": "...", "flowCode": "v2"}
        │
        ▼
 2. FlowMessageSenderService.send("v2", waId)
        - looks up entryScreenId + metaFlowId from FlowRegistry
        - mints a fresh flow_token (UUID)
        - INSERTs flow_session row: status=OPENED, current_node_id = v2's entry node
        - calls WhatsAppClient.sendFlow(...) -> Meta Graph API POST /{phone_number_id}/messages
          with interactive.action.parameters = { flow_id, flow_token, flow_cta, mode,
          flow_action: "navigate", flow_action_payload: { screen: entryScreenId, data: {wa_id} } }
        │
        ▼
 3. Customer receives the WhatsApp message, taps the CTA button. Flow opens.
        │
        ├── 3a. IF the entry screen declares a non-empty "data" schema (dynamic values needed):
        │        Meta calls POST /webhook/flow[/{flowCode}]  action=INIT, flow_token=<ours>
        │           -> FlowEngine.init(): flow_session row found by flow_token -> trusts its
        │              current_node_id (already correct) -> status flips to IN_PROGRESS
        │           -> responds with that screen's data
        │
        └── 3b. IF the entry screen's "data" schema is EMPTY (all 3 flows today - "data": {}):
                 Meta renders it straight from the static Flow JSON. NO INIT call happens at all.
                 The very first server call is whatever the customer does next (3c).
        │
        ▼
 3c. Customer acts (taps Continue / picks an option) -> Meta calls
        POST /webhook/flow[/{flowCode}]  action=data_exchange, flow_token=<ours>, screen=<current>
           -> FlowEngine.dataExchange():
                - flow_session found by flow_token (works whether or not 3a happened - if no row
                  existed at all it would fall back to creating one at `screen`, same tolerance)
                - merges submitted form fields into session.context
                - matches a FlowTransition from the current screen (unconditional edge, or the
                  submitted field's value == a transition's option_value)
                - if the destination node has an action_code (v2/v3 only), runs
                  applySimulatedAction() first (fabricates payment_link / reminder_date / etc.
                  into context)
                - moves current_node_id forward, saves the session
                - writes one flow_node_history row (INIT/DATA_EXCHANGE/named-event, per screen)
           -> responds with the next screen + accumulated context data
        │
        ▼  (repeats 3c for every further screen tap - menus, sub-menus, forms...)
        │
        ▼
 4. Customer reaches a TERMINAL screen and taps its "Done"/"complete" action. This does NOT go
    through /webhook/flow at all - Meta delivers it as a completely ordinary inbound WhatsApp
    message on the OTHER webhook:
        POST /webhook   interactive.type=nfm_reply, nfm_reply.response_json = {...,
                          "outcome_screen": "FULL_FUND_NOW_SCREEN", "flow_token": "..."}
           -> WhatsAppMessagingWebhookController.receive() parses response_json
           -> FlowEngine.completeSession(flowToken, from, ambReason, rawPayload):
                - resolves the terminal FlowNode (v2/v3: direct outcome_screen lookup; v1: legacy
                  single-hop amb_reason match)
                - flow_session.status -> COMPLETED, completed_at set
                - writes the final flow_node_history row (COMPLETED)
```

### 2.3 `flow_session.status` state machine

```
OPENED  ──(first data_exchange, or INIT if it happens)──▶  IN_PROGRESS  ──(nfm_reply "Done")──▶  COMPLETED
  │
  └─ minted by /api/flows/trigger, before Meta ever calls back
                                                              EXPIRED  (reserved - nothing sets this yet)
```

- **`OPENED`**: `flow_session` row exists (trigger call already ran), but Meta hasn't called
  anything back yet.
- **`IN_PROGRESS`**: at least one `data_exchange` (or `INIT`) has happened.
- **`COMPLETED`**: the customer tapped "Done" on a terminal screen — the *only* thing that sets
  this, driven exclusively by the `/webhook` `nfm_reply`, never by merely routing to a `TERMINAL`
  node server-side.
- **`EXPIRED`**: scaffolded for a future idle-session sweep; nothing sets it today.

### 2.4 Why `INIT` may never fire

Every entry screen in this codebase (`WELCOME_SCREEN`, `FULL_WELCOME_SCREEN`,
`PRO_WELCOME_SCREEN`) declares `"data": {}` — no dynamic values needed to render it. Meta only
calls `INIT` when a screen needs data it doesn't already have; with an empty schema, it renders
straight from the static Flow JSON and the true first server call ends up being `data_exchange`
(step 3b/3c above). `FlowEngine.dataExchange()`'s fallback-session handling exists specifically
because of this — without it, a `data_exchange` arriving for a token nobody ever called `INIT`
for would 500 with `Unknown flow session`.

---

## 3. How multiple Flow versions coexist (v1 / v2 / v3)

### 3.1 The problem this solves

Each Flow version is a genuinely separate **Meta Flow object** (own Flow ID, own JSON, own entry
screen id) — but they all run through the exact same Spring Boot process, same controllers, same
`FlowEngine`. Nothing about the engine, the crypto layer, or the trigger mechanics is aware that
more than one Flow exists — the only place that knowledge lives is `FlowRegistry`.

### 3.2 `FlowRegistry` — the one place a new flow is registered

```java
private static final Map<String, FlowDefinition> FLOWS = Map.of(
    "v1", new FlowDefinition("WELCOME_SCREEN",      WhatsAppProperties::flowId,   "WA_FLOW_ID",   WhatsAppProperties::flowMode),
    "v2", new FlowDefinition("FULL_WELCOME_SCREEN",  WhatsAppProperties::flowIdV2, "WA_FLOW_ID_V2",WhatsAppProperties::flowModeV2),
    "v3", new FlowDefinition("PRO_WELCOME_SCREEN",   WhatsAppProperties::flowIdV3, "WA_FLOW_ID_V3",WhatsAppProperties::flowModeV3));
```

A `flow_code` string (`"v1"`/`"v2"`/`"v3"`) is the key used everywhere: the trigger request body,
the DB's `flow_node.flow_code` discriminator column, and (as a fallback default only) the webhook
path. Adding a v4 means **one new map entry** — no new controller method, no new engine branch.

### 3.3 Where `flow_code` actually matters, end to end

| Concern | How it's resolved | Only needed when... |
|---|---|---|
| Which Meta Flow ID to send | `FlowRegistry.metaFlowId(flowCode)` at trigger time | Always (trigger time only) |
| Which entry screen to open at | `FlowRegistry.entryScreenId(flowCode)` at trigger time, written into the `flow_session` row | Always (trigger time only) |
| Which entry screen `INIT` falls back to | The **route** Meta calls (`/webhook/flow` → v1's default, `/webhook/flow/{flowCode}` → that flow's default) | **Only** if no `flow_session` row exists yet — i.e. WhatsApp Manager's Preview button, not real traffic |
| Which screen graph a `data_exchange`/`BACK` call is on | The request's own `screen` field, looked up directly by `screen_id` (globally unique across all flows) | Always — never needs `flow_code` at all |
| Draft vs. published | `FlowRegistry.mode(flowCode)` (`WA_FLOW_MODE*`, default `"published"`) at trigger time | Only while a Flow hasn't been published yet |

The key insight: **once a `flow_session` row exists (i.e., for every real, trigger-originated
session), `flow_code`/path stops mattering entirely.** `FlowEngine.init()` trusts the row's
`current_node_id` over any route-derived default, and `dataExchange()`/`back()` resolve purely by
`screen_id`, which is globally unique across every flow's screens. This is what lets:

- **`POST /api/flows/trigger`** be a single route (flow_code from the request body, defaulting to
  `"v1"`), instead of one route per flow.
- **Every Flow's `endpoint_uri`** be pointed at the *same* bare `/webhook/flow` URL in WhatsApp
  Manager, instead of a distinct URL per flow — the per-flow paths (`/webhook/flow/v2`, `/v3`)
  still exist and still work, but are only needed again for Preview-style testing of a Flow with
  no prior trigger call.

### 3.4 Database-level disambiguation

- **`flow_node.flow_code`** (`AMB_REMINDER` / `AMB_REMINDER_V2` / `AMB_REMINDER_V3`) — a pure
  discriminator column, not read by any query at runtime; every lookup goes by `screen_id`
  (globally unique) or `node_id` instead.
- **Disjoint `node_id` ranges** so the three graphs never collide: v1 100–240, v2 1000–1210, v3
  2000–2170 (all gapped by 10, room to insert later).
- **`FlowSeeder`** guards each flow's seeding independently (`if no node with this flow's entry
  screen_id exists yet, seed it`) — so v1/v2/v3 each seed exactly once and independently, even on
  an already-bootstrapped DB, and adding v3 later didn't require touching v1/v2's seed data.

### 3.5 Version comparison

| | v1 | v2 | v3 |
|---|---|---|---|
| Screens | 7 (2 reachable in the live graph — `WELCOME_SCREEN`, `AMB_REASON_SCREEN` — plus 5 one-shot terminals) | 22 (`FULL_*`) | 18 (`PRO_*`) |
| Design | Original flat 2-hop menu | Full in-depth journey mirroring chat-bot-service's richer script — ack screen + menu screen as separate taps (chat-lifted) | Same journey as v2, redesigned for the Flow *screen* medium: each ack+menu pair merged into one `RadioButtonsGroup` screen (4 pairs merged, 22→18 screens) |
| Simulated backend actions | None | `GENERATE_FUND_LINK`/`SCHEDULE_FUNDS_REMINDER`/`ROUTE_TO_EXECUTIVE`/`CONVERT_SALARY_ACCOUNT`/`LOG_CALLBACK_REQUEST` via `flow_node.action_code` | Same 5, unchanged |
| Completion routing | Single-hop `amb_reason` match (`resolveTerminalNodeForAmbReason`) | Literal `outcome_screen` field per terminal screen (depth-independent lookup) | Same as v2 |
| Trigger | `POST /api/flows/trigger` (or `flowCode` omitted) | `{"flowCode": "v2"}` | `{"flowCode": "v3"}` |
| Env vars | `WA_FLOW_ID`, `WA_FLOW_MODE` | `WA_FLOW_ID_V2`, `WA_FLOW_MODE_V2` | `WA_FLOW_ID_V3`, `WA_FLOW_MODE_V3` |

---

## 4. Current architecture

```
                         Meta Cloud API / WhatsApp Manager
                                       │
            ┌──────────────────────────┼──────────────────────────┐
            │                          │                          │
   POST /webhook/flow[/{code}]   GET/POST /webhook          POST /api/flows/trigger
   (encrypted, per-Flow                (plain,                 (internal only -
    endpoint_uri)                 messaging webhook)             not called by Meta)
            │                          │                          │
   WhatsAppFlowController      WhatsAppMessagingWebhook     TriggerController
   - decrypts (or passes       Controller                  - validates config
     through plain JSON if     - verifies handshake /       - delegates to
     flow-encryption-enabled     signature                    FlowMessageSenderService
     =false)                   - parses nfm_reply
   - verifies signature                  │                          │
            │                           │                          ▼
            ▼                           ▼                 FlowMessageSenderService
        FlowEngine  ◀───────────────────┘                 - mints flow_token
   (init/dataExchange/back/                               - creates OPENED flow_session
    ping/completeSession)                                 - calls WhatsAppClient.sendFlow()
            │                                                        │
            ▼                                                        ▼
   FlowNodeRepository / FlowTransitionRepository /          WhatsAppClient
   FlowSessionRepository / FlowNodeHistoryRepository        (Graph API POST .../messages)
            │
            ▼
     Postgres, schema "flow_engine"
     (flow_node, flow_transition, flow_session, flow_node_history)
```

| Layer | Classes | Responsibility |
|---|---|---|
| Entities | `FlowNode`, `FlowTransition`, `FlowSession`, `FlowNodeHistory` | The flow graph (seeded from Flow JSON) + per-instance runtime state + interaction log |
| Engine | `FlowEngine` | One method per Meta action; the only place that touches session state or writes history |
| Crypto | `FlowEncryptionService`, `WhatsAppSignatureVerifier` | RSA-OAEP unwrap of the per-request AES key, AES-128-GCM decrypt/encrypt, HMAC signature verification |
| Controllers | `WhatsAppFlowController`, `WhatsAppMessagingWebhookController`, `TriggerController`, `FlowSessionController` | HTTP boundary — see §1 |
| Routing config | `FlowRegistry` | flow_code → entry screen / Meta Flow ID / draft-or-published mode |
| Trigger | `FlowMessageSenderService`, `WhatsAppClient` | Mints `flow_token`, creates the `OPENED` session, sends the Flow message |
| Seeding | `FlowSeeder` | Idempotent `ApplicationRunner`, one independent guard per flow_code |

### Data model

- **`flow_node`** — `node_id` (manual PK), `flow_code` (discriminator only), `screen_id` (unique
  across *all* flows), `node_type` (`SCREEN`/`TERMINAL`), `back_target_node_id`, `action_code`
  (nullable, v2/v3 only).
- **`flow_transition`** — `from_node_id`, `option_value` (null = single unconditional edge),
  `option_label`, `to_node_id`, `display_order`.
- **`flow_session`** — one row per Flow instance: `flow_token` (PK), `wa_id`, `current_node_id`,
  `status`, `context` (jsonb — accumulated `data_exchange` payloads and simulated-action fields),
  `started_at`/`last_interaction_at`/`completed_at`.
- **`flow_node_history`** — one row per interaction: `flow_token`, `customer_id`, `node_id`/
  `screen_id`, `action_type`, `selected_value`, `request_data`/`response_data` (jsonb),
  `occurred_at` — the full node-access history this service exists to provide.

Tables and schema are created automatically on startup (`ddl-auto: update` +
`hibernate.hbm2ddl.create_namespaces: true`) — no manual migration.

---

## 5. Operational quick reference

- **Add a new flow**: upload/publish its JSON in WhatsApp Manager → add one `FlowRegistry` entry
  → add its `WA_FLOW_ID_Vn`/`WA_FLOW_MODE_Vn` env vars → add its seed nodes/transitions in
  `FlowSeeder`. No new controller or engine code.
- **Trigger any flow**: `POST /api/flows/trigger` with `{"to": "<E.164>", "flowCode": "v2"}`
  (`flowCode` optional, defaults to `v2` — the only Flow object actually deployed on this WABA
  account today).
- **Point every Flow at one shared webhook**: set every Flow's `endpoint_uri` in WhatsApp Manager
  to the same bare `.../webhook/flow` — safe once you're only testing via real trigger calls, not
  WhatsApp Manager's Preview button (see §3.3).
- **`draft` vs `published`**: `WA_FLOW_MODE*` must match that Flow's actual state in WhatsApp
  Manager, or triggering it fails with Meta error `131009`.
- **Dev-loop gotcha**: this JVM does not hot-reload — restart after any Java change, or a call
  will silently hit stale compiled behavior.
