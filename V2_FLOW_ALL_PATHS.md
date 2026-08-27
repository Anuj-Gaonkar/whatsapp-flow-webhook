# v2 Flow — every option path, request/response for each

Exhaustive walkthrough of `amb_reminder_flow_v2.json` (`FLOW_CODE_V2` in `FlowSeeder.java`) — every
branch off `FULL_AMB_MENU_SCREEN`, down to every distinct terminal outcome, in plaintext mode
(`whatsapp.flow-encryption-enabled=false`, see `PLAINTEXT_FLOW_JOURNEY.md` for that setup). All
calls are `POST /webhook/flow/v2` unless noted. Each path ends with the `POST /webhook` completion
call (always signature-checked regardless of the plaintext flag — see that file's §3c for how to
compute one locally).

13 distinct option values exist across the graph; several converge onto a shared screen (noted
inline) so there are 10 distinct terminal outcomes.

---

## Entry — shared by every path

```
flow_token = "<pick a unique one per path — used below>"
```

**Request**
```json
{
  "action": "data_exchange",
  "flow_token": "<token>",
  "screen": "FULL_WELCOME_SCREEN",
  "data": {}
}
```
**Response**
```json
{ "screen": "FULL_AMB_MENU_SCREEN", "data": {} }
```

Every branch below starts from here with its own `amb_menu_option` value.

---

## Branch 1 — `fund_now` (node 1020, terminal, `action_code=GENERATE_FUND_LINK`)

`flow_token = "TEST-V2-FUND"`

**Request**
```json
{
  "action": "data_exchange",
  "flow_token": "TEST-V2-FUND",
  "screen": "FULL_AMB_MENU_SCREEN",
  "data": { "amb_menu_option": "fund_now" }
}
```
**Response** — `payment_link` fabricated by `GENERATE_FUND_LINK`:
```json
{
  "screen": "FULL_FUND_NOW_SCREEN",
  "data": {
    "amb_menu_option": "fund_now",
    "payment_link": "https://pay.hdfcbank.com/amb/A1B2C3D4"
  }
}
```

**Completion** — `POST /webhook`, `nfm_reply.response_json` (stringified):
```json
{ "flow_token": "TEST-V2-FUND", "outcome_screen": "FULL_FUND_NOW_SCREEN", "payment_link": "https://pay.hdfcbank.com/amb/A1B2C3D4" }
```

---

## Branch 2 — `funds_shortly` → timing (node 1030 → 1040 → 1050, terminal, `action_code=SCHEDULE_FUNDS_REMINDER`)

`flow_token = "TEST-V2-SHORTLY"`

**Request 1** — ack screen, unconditional edge (`option_value=null` at node 1030):
```json
{
  "action": "data_exchange",
  "flow_token": "TEST-V2-SHORTLY",
  "screen": "FULL_AMB_MENU_SCREEN",
  "data": { "amb_menu_option": "funds_shortly" }
}
```
**Response 1**
```json
{ "screen": "FULL_FUNDS_SHORTLY_ACK_SCREEN", "data": { "amb_menu_option": "funds_shortly" } }
```

**Request 2** — the ack screen's own Footer carries no distinguishing field, still `data_exchange`:
```json
{
  "action": "data_exchange",
  "flow_token": "TEST-V2-SHORTLY",
  "screen": "FULL_FUNDS_SHORTLY_ACK_SCREEN",
  "data": {}
}
```
**Response 2**
```json
{ "screen": "FULL_FUNDS_TIMING_SCREEN", "data": { "amb_menu_option": "funds_shortly" } }
```

**Request 3** — any one of 3 valid `funds_timing_option` values, all routing to the same terminal:
`within_three_days` / `within_seven_days` / `within_fifteen_days`. Shown with `within_seven_days`:
```json
{
  "action": "data_exchange",
  "flow_token": "TEST-V2-SHORTLY",
  "screen": "FULL_FUNDS_TIMING_SCREEN",
  "data": { "funds_timing_option": "within_seven_days" }
}
```
**Response 3** — `reminder_id`/`reminder_date` fabricated by `SCHEDULE_FUNDS_REMINDER`
(`computeReminderDate`: 3/7/15 days added to today; shown here assuming a request made on
2026-08-27 → 2026-09-03):
```json
{
  "screen": "FULL_FUNDS_REMINDER_SET_SCREEN",
  "data": {
    "amb_menu_option": "funds_shortly",
    "funds_timing_option": "within_seven_days",
    "reminder_id": "REM-A1B2C3D4",
    "reminder_date": "2026-09-03"
  }
}
```

**Completion**
```json
{ "flow_token": "TEST-V2-SHORTLY", "outcome_screen": "FULL_FUNDS_REMINDER_SET_SCREEN", "reminder_date": "2026-09-03" }
```

---

## Branch 3 — `cash_flow_constraint` (node 1060 → 1070, then 3 sub-options)

### 3a. `remind_me_later` — converges onto Branch 2's `FULL_FUNDS_TIMING_SCREEN`/`FULL_FUNDS_REMINDER_SET_SCREEN`

`flow_token = "TEST-V2-CASHFLOW-REMIND"`

```json
// Request: screen=FULL_AMB_MENU_SCREEN, data={"amb_menu_option":"cash_flow_constraint"}
// Response: {"screen":"FULL_CASH_FLOW_ACK_SCREEN","data":{"amb_menu_option":"cash_flow_constraint"}}

// Request: screen=FULL_CASH_FLOW_ACK_SCREEN, data={}
// Response: {"screen":"FULL_CASH_FLOW_MENU_SCREEN","data":{"amb_menu_option":"cash_flow_constraint"}}

// Request: screen=FULL_CASH_FLOW_MENU_SCREEN, data={"cash_flow_option":"remind_me_later"}
// Response: {"screen":"FULL_FUNDS_TIMING_SCREEN","data":{"amb_menu_option":"cash_flow_constraint","cash_flow_option":"remind_me_later"}}
```
From here it's identical to Branch 2's Request 3/Response 3 and completion — pick a
`funds_timing_option`, land on `FULL_FUNDS_REMINDER_SET_SCREEN`, same `outcome_screen`/
`reminder_date` completion shape.

### 3b. `speak_to_executive` (node 1080, terminal, `action_code=ROUTE_TO_EXECUTIVE`)

`flow_token = "TEST-V2-CASHFLOW-EXEC"`

```json
// Request: screen=FULL_AMB_MENU_SCREEN, data={"amb_menu_option":"cash_flow_constraint"}
// Response: {"screen":"FULL_CASH_FLOW_ACK_SCREEN","data":{"amb_menu_option":"cash_flow_constraint"}}

// Request: screen=FULL_CASH_FLOW_ACK_SCREEN, data={}
// Response: {"screen":"FULL_CASH_FLOW_MENU_SCREEN","data":{"amb_menu_option":"cash_flow_constraint"}}
```
**Request**
```json
{
  "action": "data_exchange",
  "flow_token": "TEST-V2-CASHFLOW-EXEC",
  "screen": "FULL_CASH_FLOW_MENU_SCREEN",
  "data": { "cash_flow_option": "speak_to_executive" }
}
```
**Response** — `handoff_id` fabricated by `ROUTE_TO_EXECUTIVE` (note: not embedded in this screen's
own `complete` payload in the Flow JSON, so it never appears in the completion call below — it
only ever lives in `flow_session.context`/`flow_node_history`):
```json
{
  "screen": "FULL_EXECUTIVE_HANDOFF_SCREEN",
  "data": {
    "amb_menu_option": "cash_flow_constraint",
    "cash_flow_option": "speak_to_executive",
    "handoff_id": "HANDOFF-A1B2C3D4"
  }
}
```
**Completion**
```json
{ "flow_token": "TEST-V2-CASHFLOW-EXEC", "outcome_screen": "FULL_EXECUTIVE_HANDOFF_SCREEN" }
```

### 3c. `understand_charges` (node 1090, terminal, no action_code)

`flow_token = "TEST-V2-CASHFLOW-CHARGES"`

```json
// (same two hops as 3b: FULL_CASH_FLOW_ACK_SCREEN -> FULL_CASH_FLOW_MENU_SCREEN)
```
**Request**
```json
{
  "action": "data_exchange",
  "flow_token": "TEST-V2-CASHFLOW-CHARGES",
  "screen": "FULL_CASH_FLOW_MENU_SCREEN",
  "data": { "cash_flow_option": "understand_charges" }
}
```
**Response**
```json
{ "screen": "FULL_CHARGES_INFO_SCREEN", "data": { "amb_menu_option": "cash_flow_constraint", "cash_flow_option": "understand_charges" } }
```
**Completion**
```json
{ "flow_token": "TEST-V2-CASHFLOW-CHARGES", "outcome_screen": "FULL_CHARGES_INFO_SCREEN" }
```

---

## Branch 4 — `unaware_requirement` (node 1100 → 1110, then 2 outcomes over 3 option values)

### 4a. `amb_charges` (or `easy_ways_to_maintain_balance` — both route to the same node, 1120)

`flow_token = "TEST-V2-UNAWARE-CHARGES"`

```json
// Request: screen=FULL_AMB_MENU_SCREEN, data={"amb_menu_option":"unaware_requirement"}
// Response: {"screen":"FULL_UNAWARE_ACK_SCREEN","data":{"amb_menu_option":"unaware_requirement"}}

// Request: screen=FULL_UNAWARE_ACK_SCREEN, data={}
// Response: {"screen":"FULL_INFO_MENU_SCREEN","data":{"amb_menu_option":"unaware_requirement"}}
```
**Request** (`info_option: "amb_charges"` — swap in `"easy_ways_to_maintain_balance"` for the
identical alternate path; same target screen either way):
```json
{
  "action": "data_exchange",
  "flow_token": "TEST-V2-UNAWARE-CHARGES",
  "screen": "FULL_INFO_MENU_SCREEN",
  "data": { "info_option": "amb_charges" }
}
```
**Response**
```json
{ "screen": "FULL_INFO_REDIRECT_SCREEN", "data": { "amb_menu_option": "unaware_requirement", "info_option": "amb_charges" } }
```
**Completion**
```json
{ "flow_token": "TEST-V2-UNAWARE-CHARGES", "outcome_screen": "FULL_INFO_REDIRECT_SCREEN" }
```

### 4b. `upgrade_benefits` (node 1130, terminal, no action_code)

`flow_token = "TEST-V2-UNAWARE-UPGRADE"`

```json
// (same two hops as 4a: FULL_UNAWARE_ACK_SCREEN -> FULL_INFO_MENU_SCREEN)
```
**Request**
```json
{
  "action": "data_exchange",
  "flow_token": "TEST-V2-UNAWARE-UPGRADE",
  "screen": "FULL_INFO_MENU_SCREEN",
  "data": { "info_option": "upgrade_benefits" }
}
```
**Response**
```json
{ "screen": "FULL_ACCOUNT_UPGRADE_SCREEN", "data": { "amb_menu_option": "unaware_requirement", "info_option": "upgrade_benefits" } }
```
**Completion**
```json
{ "flow_token": "TEST-V2-UNAWARE-UPGRADE", "outcome_screen": "FULL_ACCOUNT_UPGRADE_SCREEN" }
```

---

## Branch 5 — `inactive_account` (node 1140 → 1150, then 5 outcomes)

Shared first two hops for all 5 sub-paths:
```json
// Request: screen=FULL_AMB_MENU_SCREEN, data={"amb_menu_option":"inactive_account"}
// Response: {"screen":"FULL_CHURN_ACK_SCREEN","data":{"amb_menu_option":"inactive_account"}}

// Request: screen=FULL_CHURN_ACK_SCREEN, data={}
// Response: {"screen":"FULL_CHURN_REASON_SCREEN","data":{"amb_menu_option":"inactive_account"}}
```

### 5a. `salary_moved` (node 1190, terminal, `action_code=CONVERT_SALARY_ACCOUNT`)

`flow_token = "TEST-V2-CHURN-SALARY"`
```json
{
  "action": "data_exchange",
  "flow_token": "TEST-V2-CHURN-SALARY",
  "screen": "FULL_CHURN_REASON_SCREEN",
  "data": { "churn_reason_option": "salary_moved" }
}
```
**Response** — `request_id` fabricated by `CONVERT_SALARY_ACCOUNT` (not in the completion payload,
same as `handoff_id` in 3b):
```json
{
  "screen": "FULL_SALARY_OFFER_SCREEN",
  "data": { "amb_menu_option": "inactive_account", "churn_reason_option": "salary_moved", "request_id": "REQ-A1B2C3D4" }
}
```
**Completion**
```json
{ "flow_token": "TEST-V2-CHURN-SALARY", "outcome_screen": "FULL_SALARY_OFFER_SCREEN" }
```

### 5b. `better_offer_elsewhere` (node 1200, terminal, no action_code)

`flow_token = "TEST-V2-CHURN-RETENTION"`
```json
{
  "action": "data_exchange",
  "flow_token": "TEST-V2-CHURN-RETENTION",
  "screen": "FULL_CHURN_REASON_SCREEN",
  "data": { "churn_reason_option": "better_offer_elsewhere" }
}
```
**Response**
```json
{ "screen": "FULL_RETENTION_APPEAL_SCREEN", "data": { "amb_menu_option": "inactive_account", "churn_reason_option": "better_offer_elsewhere" } }
```
**Completion**
```json
{ "flow_token": "TEST-V2-CHURN-RETENTION", "outcome_screen": "FULL_RETENTION_APPEAL_SCREEN" }
```

### 5c. `account_no_longer_needed` (node 1210, terminal, no action_code)

`flow_token = "TEST-V2-CHURN-BRANCH"`
```json
{
  "action": "data_exchange",
  "flow_token": "TEST-V2-CHURN-BRANCH",
  "screen": "FULL_CHURN_REASON_SCREEN",
  "data": { "churn_reason_option": "account_no_longer_needed" }
}
```
**Response**
```json
{ "screen": "FULL_VISIT_BRANCH_SCREEN", "data": { "amb_menu_option": "inactive_account", "churn_reason_option": "account_no_longer_needed" } }
```
**Completion**
```json
{ "flow_token": "TEST-V2-CHURN-BRANCH", "outcome_screen": "FULL_VISIT_BRANCH_SCREEN" }
```

### 5d. `service_concern` → `FULL_CALLBACK_CONFIRM_SCREEN` → terminal (node 1170 → 1180, `action_code=LOG_CALLBACK_REQUEST`)

`flow_token = "TEST-V2-CHURN-SERVICE"`

**Request**
```json
{
  "action": "data_exchange",
  "flow_token": "TEST-V2-CHURN-SERVICE",
  "screen": "FULL_CHURN_REASON_SCREEN",
  "data": { "churn_reason_option": "service_concern" }
}
```
**Response**
```json
{ "screen": "FULL_CALLBACK_CONFIRM_SCREEN", "data": { "amb_menu_option": "inactive_account", "churn_reason_option": "service_concern" } }
```

**Request** — confirm screen's Footer, unconditional edge:
```json
{
  "action": "data_exchange",
  "flow_token": "TEST-V2-CHURN-SERVICE",
  "screen": "FULL_CALLBACK_CONFIRM_SCREEN",
  "data": {}
}
```
**Response** — `callback_id` fabricated by `LOG_CALLBACK_REQUEST`:
```json
{
  "screen": "FULL_CALLBACK_LOGGED_SCREEN",
  "data": { "amb_menu_option": "inactive_account", "churn_reason_option": "service_concern", "callback_id": "CB-A1B2C3D4" }
}
```
**Completion**
```json
{ "flow_token": "TEST-V2-CHURN-SERVICE", "outcome_screen": "FULL_CALLBACK_LOGGED_SCREEN", "callback_id": "CB-A1B2C3D4" }
```

### 5e. `other` → free text → `FULL_CALLBACK_CONFIRM_SCREEN` → terminal (node 1160 → 1170 → 1180)

`flow_token = "TEST-V2-CHURN-OTHER"`

**Request**
```json
{
  "action": "data_exchange",
  "flow_token": "TEST-V2-CHURN-OTHER",
  "screen": "FULL_CHURN_REASON_SCREEN",
  "data": { "churn_reason_option": "other" }
}
```
**Response**
```json
{ "screen": "FULL_OTHER_REASON_SCREEN", "data": { "amb_menu_option": "inactive_account", "churn_reason_option": "other" } }
```

**Request** — free-text `TextInput` submission (`other_reason` per the Flow JSON's `${form.other_reason}` binding):
```json
{
  "action": "data_exchange",
  "flow_token": "TEST-V2-CHURN-OTHER",
  "screen": "FULL_OTHER_REASON_SCREEN",
  "data": { "other_reason": "Moving to a different city" }
}
```
**Response** — unconditional edge (node 1160 has a single, `option_value=null` transition to 1170):
```json
{ "screen": "FULL_CALLBACK_CONFIRM_SCREEN", "data": { "amb_menu_option": "inactive_account", "churn_reason_option": "other", "other_reason": "Moving to a different city" } }
```

**Request**
```json
{
  "action": "data_exchange",
  "flow_token": "TEST-V2-CHURN-OTHER",
  "screen": "FULL_CALLBACK_CONFIRM_SCREEN",
  "data": {}
}
```
**Response**
```json
{
  "screen": "FULL_CALLBACK_LOGGED_SCREEN",
  "data": { "amb_menu_option": "inactive_account", "churn_reason_option": "other", "other_reason": "Moving to a different city", "callback_id": "CB-E5F6A7B8" }
}
```
**Completion**
```json
{ "flow_token": "TEST-V2-CHURN-OTHER", "outcome_screen": "FULL_CALLBACK_LOGGED_SCREEN", "callback_id": "CB-E5F6A7B8" }
```

---

## Summary table — every option value and where it lands

| From screen | `data` field submitted | Value | Lands on |
|---|---|---|---|
| FULL_AMB_MENU_SCREEN | `amb_menu_option` | `fund_now` | FULL_FUND_NOW_SCREEN *(terminal)* |
| FULL_AMB_MENU_SCREEN | `amb_menu_option` | `funds_shortly` | FULL_FUNDS_SHORTLY_ACK_SCREEN → timing |
| FULL_AMB_MENU_SCREEN | `amb_menu_option` | `cash_flow_constraint` | FULL_CASH_FLOW_ACK_SCREEN → menu |
| FULL_AMB_MENU_SCREEN | `amb_menu_option` | `unaware_requirement` | FULL_UNAWARE_ACK_SCREEN → menu |
| FULL_AMB_MENU_SCREEN | `amb_menu_option` | `inactive_account` | FULL_CHURN_ACK_SCREEN → reason |
| FULL_FUNDS_TIMING_SCREEN | `funds_timing_option` | `within_three_days` / `within_seven_days` / `within_fifteen_days` | FULL_FUNDS_REMINDER_SET_SCREEN *(terminal, all 3)* |
| FULL_CASH_FLOW_MENU_SCREEN | `cash_flow_option` | `remind_me_later` | FULL_FUNDS_TIMING_SCREEN (joins Branch 2) |
| FULL_CASH_FLOW_MENU_SCREEN | `cash_flow_option` | `speak_to_executive` | FULL_EXECUTIVE_HANDOFF_SCREEN *(terminal)* |
| FULL_CASH_FLOW_MENU_SCREEN | `cash_flow_option` | `understand_charges` | FULL_CHARGES_INFO_SCREEN *(terminal)* |
| FULL_INFO_MENU_SCREEN | `info_option` | `amb_charges` / `easy_ways_to_maintain_balance` | FULL_INFO_REDIRECT_SCREEN *(terminal, both)* |
| FULL_INFO_MENU_SCREEN | `info_option` | `upgrade_benefits` | FULL_ACCOUNT_UPGRADE_SCREEN *(terminal)* |
| FULL_CHURN_REASON_SCREEN | `churn_reason_option` | `salary_moved` | FULL_SALARY_OFFER_SCREEN *(terminal)* |
| FULL_CHURN_REASON_SCREEN | `churn_reason_option` | `better_offer_elsewhere` | FULL_RETENTION_APPEAL_SCREEN *(terminal)* |
| FULL_CHURN_REASON_SCREEN | `churn_reason_option` | `account_no_longer_needed` | FULL_VISIT_BRANCH_SCREEN *(terminal)* |
| FULL_CHURN_REASON_SCREEN | `churn_reason_option` | `service_concern` | FULL_CALLBACK_CONFIRM_SCREEN → logged |
| FULL_CHURN_REASON_SCREEN | `churn_reason_option` | `other` | FULL_OTHER_REASON_SCREEN (free text) → FULL_CALLBACK_CONFIRM_SCREEN → logged |

All fabricated ids (`payment_link`, `reminder_id`/`reminder_date`, `handoff_id`, `request_id`,
`callback_id`) are randomly generated per call (`FlowEngine.shortId()`/`computeReminderDate()`) —
exact values above are illustrative, not literal expected output.
