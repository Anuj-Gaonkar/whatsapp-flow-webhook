# AMB Reminder Flow v2 — full in-depth journey (alongside v1)

**Status: implemented**, on branch `feature/amb-v2-flow`. This doc is kept as the design record;
see the README's [v2: the full in-depth journey](README.md#v2-the-full-in-depth-journey) section
for the short version and current config/endpoint reference.

**Superseded since this was written:** `/api/flows/trigger-v2` below is now `POST
/api/flows/trigger/v2` and `FlowMessageSenderService.sendV2(waId)` is now the generic
`send(flowCode, waId)` — both routes/methods were generalized to a `FlowRegistry`-driven
`{flowCode}` pattern so a third flow (v3, since added — see the README) needed zero new
controller code. The design/branching decisions below are otherwise unchanged and accurate.

## Context

`whatsapp-flow-engine-service` originally implemented only a flat, 2-hop version of the AMB
Reminder Flow: one 5-option menu (`AMB_REASON_SCREEN`) straight into one of five one-shot
terminal screens (still true today — that's v1, untouched). `chat-bot-service` (a sibling,
unrelated-transport project using plain conversational messages instead of WhatsApp Flow UI)
implements a much richer version of the same customer journey — 28 nodes / 39 transitions per
`chat-bot-service/db-backups/migrations/2026-08-10_amb_journey_v2_script_update.sql` — where each
of the 5 branches has its own sub-menu, a couple of branches share a target screen, some steps
run a simulated backend action (`GENERATE_FUND_LINK`, `SCHEDULE_FUNDS_REMINDER`,
`ROUTE_TO_EXECUTIVE`, `CONVERT_SALARY_ACCOUNT`, `LOG_CALLBACK_REQUEST`) before landing on an ack,
and one branch takes free-text input ("Other, please specify").

The user wanted that same depth of journey rebuilt as a native WhatsApp Flow (`data_exchange`,
same encryption contract) in this service — shipped as a **new, separate v2 Flow alongside the
existing v1** (confirmed via AskUserQuestion), not a replacement. v1 stays byte-for-byte
untouched and keeps working; v2 is new files/rows/endpoints plus small, additive generalizations
to the engine so both versions run through the same physical service.

Of the chat-bot-service graph's 28 nodes, 3 are unreachable dead weight in the current live graph
(`CHECK_FUNDING_STATUS`/`END_FUNDED`/`END_FUND_PENDING` — no transition routes into them per that
same migration's own header comment: Branch 1 is "still a one-way ack"). These were dropped, not
replicated.

## Screen ids: `FULL_*`, not `V2_*`

Meta's Flow JSON validator rejects any screen id or `routing_model` key containing a digit
(`'V2_WELCOME_SCREEN' should only consist of alphabets and underscores`) — so every screen uses
the `FULL_` prefix instead. Same rule caught three list-item ids too (`within_3_days` etc.),
renamed to word form (`within_three_days`).

## Screen design (22 screens, `amb_reminder_flow_v2.json`)

MESSAGE-then-QUESTION pairs from chat-bot-service fold into one screen where possible (ack
`TextBody` + menu) — **except** Meta also rejects a `NavigationList` sharing a screen with any
other component (`Only up to 2 NavigationList components can be used per screen. Please remove
other components` — misleadingly worded; the real rule is a `NavigationList` must be the screen's
only component). So every ack+menu pair that was originally folded into one screen had to be
split back into two: a plain ack screen (`TextBody` + Continue footer) followed by a bare
`NavigationList` screen — same shape v1 already uses for `WELCOME_SCREEN`→`AMB_REASON_SCREEN`.
That's what took the screen count from an initial 18 to the final 22.

ACTION nodes are never their own screen — they become an `action_code` executed as a server-side
side effect during the `data_exchange` call that lands on the following screen (mirrors
chat-bot-service's `WorkflowEngine` auto-walking `MESSAGE`/`ACTION` chains within one turn,
pausing only at `QUESTION`/`INPUT`/`END`).

| Screen id | Folds chat-bot-service node(s) | Notes |
|---|---|---|
| `FULL_WELCOME_SCREEN` | `INTRO`(110) | entry screen, Continue → menu |
| `FULL_AMB_MENU_SCREEN` | `AMB_MENU`(120) | 5-option `NavigationList`, one per branch |
| `FULL_FUND_NOW_SCREEN` | `GENERATE_FUND_LINK`(200,ACTION)+`FUND_TODAY_ACK`(205) | terminal; `action_code=GENERATE_FUND_LINK`; body embeds `${data.payment_link}` |
| `FULL_FUNDS_SHORTLY_ACK_SCREEN` | `FUNDS_SHORTLY_ACK`(300) | ack + Continue → timing |
| `FULL_FUNDS_TIMING_SCREEN` | `FUNDS_TIMING`(310) | 3-option (3/7/15 days); also reached directly from cash-flow menu's "Remind me later" (shared target, matches chat-bot-service's 410→310, skipping the ack) |
| `FULL_FUNDS_REMINDER_SET_SCREEN` | `SCHEDULE_FUNDS_REMINDER`(340,ACTION)+`END_FUNDS_REMINDER`(350) | terminal; `action_code=SCHEDULE_FUNDS_REMINDER` |
| `FULL_CASH_FLOW_ACK_SCREEN` | `CASH_FLOW_ACK`(400) | ack + Continue → menu |
| `FULL_CASH_FLOW_MENU_SCREEN` | `CASH_FLOW_MENU`(410) | 3-option: remind later / executive / charges |
| `FULL_EXECUTIVE_HANDOFF_SCREEN` | `ROUTE_TO_EXECUTIVE`(420,ACTION)+`END_EXECUTIVE_HANDOFF`(430) | terminal; `action_code=ROUTE_TO_EXECUTIVE` |
| `FULL_CHARGES_INFO_SCREEN` | `CHARGES_INFO_REDIRECT`(425) | terminal, no action |
| `FULL_UNAWARE_ACK_SCREEN` | `UNAWARE_ACK`(500) | ack + Continue → menu |
| `FULL_INFO_MENU_SCREEN` | `INFO_MENU`(510) | 3-option: charges / easy-ways (both → same redirect) / upgrade |
| `FULL_INFO_REDIRECT_SCREEN` | `INFO_WEBSITE_REDIRECT`(515) | terminal, no action |
| `FULL_ACCOUNT_UPGRADE_SCREEN` | `ACCOUNT_UPGRADE_JOURNEY`(520) | terminal, no action |
| `FULL_CHURN_ACK_SCREEN` | `CHURN_ACK`(600) | ack + Continue → menu |
| `FULL_CHURN_REASON_SCREEN` | `CHURN_REASON_MENU`(610) | 5-option reason menu |
| `FULL_OTHER_REASON_SCREEN` | `CHURN_REASON_OTHER`(620,INPUT) | free-text `TextInput`, single unconditional edge onward |
| `FULL_CALLBACK_CONFIRM_SCREEN` | `SERVICE_CONCERN_CALLBACK`(636)+`OTHER_CONCERN_CALLBACK`(637) | single-option "Request a callback"; shared by both Service-concern and Other paths |
| `FULL_CALLBACK_LOGGED_SCREEN` | `LOG_CALLBACK_REQUEST`(638,ACTION)+`END_CALLBACK_LOGGED`(639) | terminal; `action_code=LOG_CALLBACK_REQUEST` |
| `FULL_SALARY_OFFER_SCREEN` | `CONVERT_SALARY_ACCOUNT`(630,ACTION)+`END_SALARY_ACCOUNT_OFFER`(631) | terminal; `action_code=CONVERT_SALARY_ACCOUNT` |
| `FULL_RETENTION_APPEAL_SCREEN` | `END_RETENTION_APPEAL`(632) | terminal, no action |
| `FULL_VISIT_BRANCH_SCREEN` | `END_VISIT_BRANCH`(634) | terminal, no action |

Accepted simplification: `FULL_FUNDS_TIMING_SCREEN` and `FULL_CALLBACK_CONFIRM_SCREEN` are each
reachable from two different parents, but `FlowNode.backTargetNodeId` is a single static value
(already a documented simplification for v1 — "revisit if a deeper flow needs real backward
traversal"). Each just gets one sensible back target; not a blocker.

## Data model change (one nullable column)

Added `flow_node.action_code` (nullable `varchar(50)`) to `FlowNode` — no new table, no new
`NodeType` (stays `SCREEN`/`TERMINAL`). Picked up automatically by `ddl-auto: update`.

## Engine changes (`FlowEngine.java`) — additive, v1 paths unchanged

1. **Simulated actions**: in `dataExchange()`, after resolving `next`, if
   `next.getActionCode() != null`, `applySimulatedAction(actionCode, session)` mutates
   `session.getContext()` (fabricates `payment_link`, `reminder_id` + a `reminder_date` computed
   from whichever timing option was just submitted, `handoff_id`, `request_id`, `callback_id`) —
   same "small switch over a closed set of cases, not a generic rule engine" precedent
   `chat-bot-service`'s `WorkflowEngine.simulateAction`/`applyRemindWhenRule` already set.
2. **`journeyEventTypeFor`**: default case returns `HistoryActionType.DATA_EXCHANGE` (new enum
   value) instead of throwing — v1's two existing named mappings
   (`WELCOME_CONTINUE`/`AMB_REASON_SELECTED`) are unchanged.
3. **`completeSession`/terminal resolution**: each v2 terminal screen's `complete` action embeds a
   literal self-identifying field, e.g. `"outcome_screen": "FULL_FUND_NOW_SCREEN"`.
   `resolveTerminalNode()` checks for it first (direct, depth-independent screen_id lookup);
   absent → falls back to the original v1-only `amb_reason`-keyed lookup, completely unchanged.
4. `init()`, `dataExchange()`'s transition matching, and `back()` needed **no changes** — already
   generic over screen id / node id / submitted option value, not v1-specific.

## Seeder (`FlowSeeder.java`)

Guard changed from "does `flow_node` have any rows at all" (which would've permanently blocked v2
from seeding into an already-bootstrapped dev DB) to two independent per-`flow_code` checks
(`findByScreenId("WELCOME_SCREEN")` / `findByScreenId("FULL_WELCOME_SCREEN")`). v2 nodes use a
fresh, disjoint id range (1000-1210, gapped by 10).

## Trigger plumbing

- `WhatsAppProperties.flowIdV2` / `WA_FLOW_ID_V2`.
- `WhatsAppClient.sendFlow(to, flowToken, metaFlowId, entryScreenId)` — parameterized (was
  hardcoded to v1's flow id / `WELCOME_SCREEN`).
- `FlowMessageSenderService.sendV2(waId)` — picks `FULL_WELCOME_SCREEN` + `WA_FLOW_ID_V2`.
- `TriggerController`: `POST /api/flows/trigger-v2`, mirroring `/trigger`'s missing-config
  validation but checking `WA_FLOW_ID_V2`. `/trigger` (v1) is untouched.

Encryption keypair and `app-secret` are shared as-is (Meta registers those per **phone number**,
not per Flow).

## What the user still has to do in Meta (outside this codebase)

Create a **second** Flow object in WhatsApp Manager, upload `amb_reminder_flow_v2.json`, publish
it, copy its Flow ID into `WA_FLOW_ID_V2`, and set its `endpoint_uri` to
`.../webhook/flow/v2` — **not** the same URL as v1 (see "A second real bug" below for why).

## Tests

- `FlowEngineV2Test` (10 tests) — all 5 branches end-to-end, simulated-action fields present,
  shared screens (`FULL_FUNDS_TIMING_SCREEN`, `FULL_CALLBACK_CONFIRM_SCREEN`) reachable from both
  parents, `outcome_screen`-based completion resolving a reason v1's fallback never could.
- `FlowSeederTest` (2 tests) — v1 and v2 both seeded; re-running the seeder doesn't duplicate
  either flow's rows; v2 node count is exactly 22.
- `WhatsAppFlowControllerInitTest` (2 tests) — full encrypted controller round trip covering a
  bug found while manually testing v2 in WhatsApp Manager's Preview tool (see below).
- `FlowEngineTest` (v1, 13 tests) — unchanged, still green — proves v1 is unaffected.

Full suite: 30 tests, all passing.

## Two real bugs found testing v2 in WhatsApp Manager

**First attempt (wrong):** previewing/triggering v2 rendered v1's `WELCOME_SCREEN` instead of
`FULL_WELCOME_SCREEN`. Root cause: `WhatsAppFlowController.dispatch()`'s `INIT` case hardcoded
`"WELCOME_SCREEN"` as the entry screen id - a leftover from when only v1 existed, and both Flows
shared the same physical `/webhook/flow` endpoint. First fix attempt: read `screen` off the INIT
request body instead, mirroring how `data_exchange`/`BACK` already work.

**Second attempt (the actual fix):** that first fix was itself wrong - WhatsApp Manager's Test UI
came back with `The screen [WELCOME_SCREEN] that was provided with response does not exist in
Flow routing model`, proving a real Meta INIT request does **not** carry `screen` at all (only
`data_exchange`/`BACK` do, once a screen is already established) - so it fell straight through to
the same hardcoded default regardless. There is no reliable signal in the INIT request itself to
tell v1 and v2 apart. The real fix: split into two routes on `WhatsAppFlowController` -
`POST /webhook/flow` (v1, defaults to `WELCOME_SCREEN`) and `POST /webhook/flow/v2` (v2, defaults
to `FULL_WELCOME_SCREEN`) - so the **path** disambiguates, matching how Meta's `endpoint_uri` is
genuinely registered per-Flow, not shared. A body-provided `screen` is still honored if present
(harmless), but the per-route default is what actually matters.

## A dev-DB gotcha hit along the way

Adding `HistoryActionType.DATA_EXCHANGE` broke every v2 test with
`violates check constraint "flow_node_history_action_type_check"` — Hibernate had generated a
Postgres `CHECK` constraint listing only the enum values that existed the first time the table
was created, and `ddl-auto: update` doesn't rewrite it when the enum gains a value. Fixed by
dropping the stale constraint directly against the dev DB (see README's Testing section for the
exact command) — the enum is still enforced app-side, so this is safe.

## Verification

1. `./mvnw test` — full suite (28 tests) green. ✅ done.
2. Manual (still pending, needs a real Meta Flow object + `WA_FLOW_ID_V2`): create/publish the v2
   Flow in WhatsApp Manager against `amb_reminder_flow_v2.json`, set `WA_FLOW_ID_V2`, then
   `POST /api/flows/trigger-v2` and walk a real phone through all 5 branches to a terminal
   screen; confirm `flow_node_history` rows and the completion webhook's `outcome_screen`-based
   resolution both work.
3. `/api/flows/trigger` (v1) and its existing tests are completely unaffected. ✅ confirmed —
   `FlowEngineTest`'s 13 tests still pass unchanged.
