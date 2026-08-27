# Plaintext (non-encrypted) Flow Journey — request/response reference

This is a copy-pasteable walkthrough of a full Flow instance, screen by screen, with the actual
JSON bodies exchanged when `whatsapp.flow-encryption-enabled=false`. Useful for local testing
without RSA keys, HMAC signing, or any real Meta traffic on the `/webhook/flow*` side.

All examples assume the service is running locally on `http://localhost:8081`.

---

## 0. Setup

```
WA_FLOW_ENCRYPTION_ENABLED=false
```

(this is already the config default — `application.yaml:75` — so it only matters if your run
config currently overrides it to `true` for real Meta testing). Restart the JVM after changing it
— no hot reload.

**One nuance:** this flag only affects `/webhook/flow*` (`WhatsAppFlowController`). The plain
messaging webhook, `POST /webhook` (`WhatsAppMessagingWebhookController`), is a completely
separate controller that **always** verifies `X-Hub-Signature-256`, regardless of this flag — see
§4 below for how to compute a valid one locally for the completion step.

Nothing in this document ever calls `POST /api/flows/trigger` or Meta's Graph API — every request
below is *inbound* (simulating what Meta would call), so none of it sends a real WhatsApp message.

---

## 1. v1 — full journey (`fund_now` branch)

v1 has 5 branches off `AMB_REASON_SCREEN`; only `fund_now` is walked in full here since the other
four (`funds_shortly`, `cash_flow_constraint`, `unaware_requirement`, `inactive_account`) are
structurally identical — same two calls, just a different `amb_reason` value and a different
terminal screen name (see `amb_reminder_flow.json` for the other four screen ids/copy).

Pick any token — it doesn't need a prior trigger call:

```
flow_token = "TEST-V1-0001"
```

### 1a. `INIT` (optional — real traffic skips this; WELCOME_SCREEN's `"data": {}` means Meta
renders it straight from the static Flow JSON. Included here for completeness/manual testing.)

**Request** — `POST /webhook/flow`
```json
{
  "action": "INIT",
  "flow_token": "TEST-V1-0001",
  "data": { "wa_id": "919999999999" }
}
```

**Response** — `200 OK`, `Content-Type: application/json`
```json
{
  "screen": "WELCOME_SCREEN",
  "data": {}
}
```

### 1b. `data_exchange` — WELCOME_SCREEN → AMB_REASON_SCREEN

**Request** — `POST /webhook/flow`
```json
{
  "action": "data_exchange",
  "flow_token": "TEST-V1-0001",
  "screen": "WELCOME_SCREEN",
  "data": {}
}
```

**Response**
```json
{
  "screen": "AMB_REASON_SCREEN",
  "data": {}
}
```

### 1c. `data_exchange` — AMB_REASON_SCREEN → FUND_NOW_SCREEN

**Request** — `POST /webhook/flow`
```json
{
  "action": "data_exchange",
  "flow_token": "TEST-V1-0001",
  "screen": "AMB_REASON_SCREEN",
  "data": { "amb_reason": "fund_now" }
}
```

**Response** — `data` is the session's whole accumulated context, not just this screen's declared
schema, so `amb_reason` shows up here even though `FUND_NOW_SCREEN`'s own Flow JSON only declares
it for the `${data.amb_reason}` binding in its `complete` payload:
```json
{
  "screen": "FUND_NOW_SCREEN",
  "data": { "amb_reason": "fund_now" }
}
```

At this point `flow_session.status` = `IN_PROGRESS`, `current_node_id` = `FUND_NOW_SCREEN`'s node.
This is also the **last** `/webhook/flow` call in the journey — the customer's next action (tapping
"Done") never goes through this controller at all (see §3).

---

## 2. v2 — full journey (`fund_now` branch, shows the `action_code` mechanism)

```
flow_token = "TEST-V2-0001"
```

### 2a. `data_exchange` — FULL_WELCOME_SCREEN → FULL_AMB_MENU_SCREEN

**Request** — `POST /webhook/flow/v2`
```json
{
  "action": "data_exchange",
  "flow_token": "TEST-V2-0001",
  "screen": "FULL_WELCOME_SCREEN",
  "data": {}
}
```

**Response**
```json
{
  "screen": "FULL_AMB_MENU_SCREEN",
  "data": {}
}
```

### 2b. `data_exchange` — FULL_AMB_MENU_SCREEN → FULL_FUND_NOW_SCREEN

This transition's *target* node (`FULL_FUND_NOW_SCREEN`) carries `action_code=GENERATE_FUND_LINK`
(`FlowSeeder.java:113`), so `FlowEngine.applySimulatedAction()` fires before the response is built,
fabricating `payment_link` into the session context.

**Request** — `POST /webhook/flow/v2`
```json
{
  "action": "data_exchange",
  "flow_token": "TEST-V2-0001",
  "screen": "FULL_AMB_MENU_SCREEN",
  "data": { "amb_menu_option": "fund_now" }
}
```

**Response** — `payment_link` is fabricated (`https://pay.hdfcbank.com/amb/<8-char-uuid>`), not
submitted by the caller:
```json
{
  "screen": "FULL_FUND_NOW_SCREEN",
  "data": {
    "amb_menu_option": "fund_now",
    "payment_link": "https://pay.hdfcbank.com/amb/A1B2C3D4"
  }
}
```

`flow_session.status` = `IN_PROGRESS`. Same as v1: the next step (Done) skips `/webhook/flow`
entirely.

---

## 3. Completion — `POST /webhook` (the OTHER webhook, always signature-checked)

Tapping "Done" on a terminal screen never calls `/webhook/flow` — it arrives as an ordinary
inbound message on the plain messaging webhook, shaped exactly like Meta's real Cloud API payload,
with the terminal screen's `complete` payload embedded (stringified) inside `nfm_reply.response_json`.
`flow_token` is added automatically by Meta into `response_json` alongside whatever fields the
screen's own `complete` action declared — it is **not** part of the Flow JSON's own payload.

### 3a. v1 completion (`FUND_NOW_SCREEN`'s payload only declares `amb_reason`)

**Request** — `POST /webhook`
```json
{
  "object": "whatsapp_business_account",
  "entry": [
    {
      "id": "YOUR_WABA_ID",
      "changes": [
        {
          "field": "messages",
          "value": {
            "messaging_product": "whatsapp",
            "metadata": { "phone_number_id": "YOUR_PHONE_NUMBER_ID" },
            "messages": [
              {
                "from": "919999999999",
                "id": "wamid.TEST0001",
                "timestamp": "1735300000",
                "type": "interactive",
                "interactive": {
                  "type": "nfm_reply",
                  "nfm_reply": {
                    "name": "flow",
                    "body": "Sent",
                    "response_json": "{\"flow_token\":\"TEST-V1-0001\",\"amb_reason\":\"fund_now\"}"
                  }
                }
              }
            ]
          }
        }
      ]
    }
  ]
}
```

**Response** — `200 OK`, empty body. (Meta doesn't care about the response content here; it just
needs a 200 so it doesn't retry.)

**Side effect**: `flow_session` row for `TEST-V1-0001` → `status=COMPLETED`, `completed_at` set,
`current_node_id` resolved via `resolveTerminalNodeForAmbReason("fund_now")` since v1's payload has
no `outcome_screen` field. A final `flow_node_history` row is written with `action_type=COMPLETED`.

### 3b. v2 completion (`FULL_FUND_NOW_SCREEN`'s payload declares `outcome_screen` + `payment_link`)

Same envelope shape, different `response_json`:
```json
"{\"flow_token\":\"TEST-V2-0001\",\"outcome_screen\":\"FULL_FUND_NOW_SCREEN\",\"payment_link\":\"https://pay.hdfcbank.com/amb/A1B2C3D4\"}"
```

**Side effect**: same as above, but resolved via the direct `outcome_screen` lookup
(`FlowEngine.resolveTerminalNode()`), not the `amb_reason` fallback.

### 3c. Computing a valid signature locally (PowerShell)

`/webhook` always calls `WhatsAppSignatureVerifier.isValid()` — there's no flag that skips it, so
you need `WA_APP_SECRET` set to *some* value (any string, for local testing — it just has to match
between what the service reads and what you sign with) and a matching signature header:

```powershell
$appSecret = "whatever-you-set-WA_APP_SECRET-to"
$body = Get-Content -Raw ".\completion-body.json"   # must be byte-for-byte what you POST
$hmac = New-Object System.Security.Cryptography.HMACSHA256
$hmac.Key = [Text.Encoding]::UTF8.GetBytes($appSecret)
$hash = ($hmac.ComputeHash([Text.Encoding]::UTF8.GetBytes($body)) | ForEach-Object { $_.ToString("x2") }) -join ""
$signature = "sha256=$hash"

Invoke-RestMethod -Method Post -Uri "http://localhost:8081/webhook" `
  -ContentType "application/json" -Headers @{ "X-Hub-Signature-256" = $signature } `
  -Body $body
```

The `$body` you sign must be the exact raw bytes you send — build the JSON in a file first (as
above) rather than inline, so PowerShell's string escaping can't quietly change what gets signed
vs. what gets sent.

---

## 4. Other actions

**`ping`** (Meta's periodic data-endpoint health check — no `flow_token`, nothing written to
history):
```json
// Request:  POST /webhook/flow   {"action":"ping"}
// Response: 200 OK  {"data":{"status":"active"}}
```

**`BACK`** (static lookup via `FlowNode.backTargetNodeId`, not a real reverse walk):
```json
// Request:  POST /webhook/flow
{
  "action": "BACK",
  "flow_token": "TEST-V1-0001",
  "screen": "AMB_REASON_SCREEN"
}
// Response: 200 OK  {"screen":"WELCOME_SCREEN","data":{}}
```

---

## 5. Quick reference — end state after a full journey

| Table | Field | Value after §1c / §2b (mid-flow) | Value after §3a / §3b (completed) |
|---|---|---|---|
| `flow_session` | `status` | `IN_PROGRESS` | `COMPLETED` |
| `flow_session` | `current_node_id` | last screen reached | the resolved terminal node |
| `flow_session` | `completed_at` | `null` | set |
| `flow_node_history` | last row's `action_type` | `DATA_EXCHANGE` (or `WELCOME_CONTINUE`/`AMB_REASON_SELECTED` for v1's two named screens) | `COMPLETED` |
