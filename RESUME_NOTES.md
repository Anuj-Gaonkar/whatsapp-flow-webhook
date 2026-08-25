# Resume notes — updated 2026-08-25

The live debugging saga documented below is **RESOLVED**. Root cause found and fixed; all 13
tests pass; the last remaining step is to click "Run health check" in WhatsApp Manager one more
time to get the final green confirmation (untried as of this writing — everything up to that
point is done and verified).

## Root cause (finally found)

Java's named cipher transformation `"RSA/ECB/OAEPWithSHA-256AndMGF1Padding"` does **not** mean
"SHA-256 for both the main OAEP hash and the MGF1 digest." It only sets the main hash to
SHA-256 — the MGF1 digest silently stays at the JDK's default of **SHA-1** unless you pass an
explicit `OAEPParameterSpec` naming the MGF1 digest too.

That's why the whole saga looked so confusing:
- Our **from-scratch round-trip test** (`FlowEncryptionServiceTest`) used this same named
  transformation on BOTH the simulated-Meta encrypt side and our decrypt side, so it was
  internally consistent (SHA-256 main / SHA-1 MGF1 on both ends) and always passed — regardless
  of whether the assumption was actually right.
- Meta's real Node.js client sets `oaepHash: "sha256"`, which (per Node's crypto docs) sets
  **both** the main hash and MGF1 digest to SHA-256. Our code, using the ambiguous named
  transformation, was unwrapping with SHA-1 MGF1 instead — a genuine mismatch, invisible in
  self-testing, guaranteed to fail against every real request.

**Confirmed via a raw OpenSSL decrypt of an actual captured Meta health-check request** (not a
self-generated one): `openssl pkeyutl -decrypt -pkeyopt rsa_oaep_md:sha256 -pkeyopt
rsa_mgf1_md:sha256` against the real `encrypted_aes_key` succeeded first try, cleanly, producing
a valid 16-byte AES key. That's genuine SHA-256/SHA-256, done independently of our Java code -
proof the algorithm, the key pair, and the registration were all correct, and the bug was
specifically in how Java's named transformation was being interpreted.

## The fix

`FlowEncryptionService.unwrapAesKey()` now uses an explicit `OAEPParameterSpec("SHA-256", "MGF1",
MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT)` with the generic `"RSA/ECB/OAEPPadding"`
transformation, instead of the ambiguous named one. The temporary 5-candidate diagnostic loop is
gone; this is now the single, hardcoded, confirmed-correct path.

`FlowEncryptionServiceTest`'s simulated-Meta encrypt side was fixed the same way (it had the
identical latent bug) - it now uses the same explicit spec to genuinely simulate what Meta's
Node.js client does, rather than accidentally matching our own (previously wrong) assumption.

`tools/VerifyActualKeyPair.java` (the temporary diagnostic CLI) has been deleted - its job is
done.

## Passphrase saga (also resolved, separately)

Along the way, a *second*, independent issue was found and fixed: the private key was at one
point regenerated with `openssl genrsa -des3` (passphrase-encrypted PKCS8,
`-----BEGIN ENCRYPTED PRIVATE KEY-----`), which used **3DES** as its PBES2 encryption scheme.
Java's built-in `SunJCE` provider's `PBES2Parameters` parser only reliably handles the AES-CBC
family and threw `IOException: PBE parameter parsing error: expecting the object identifier for
AES cipher` on this file — a real JDK provider limitation, not a bug in our code.

Rather than pull in Bouncy Castle just to parse a 3DES-wrapped key (a self-inflicted problem from
the `-des3` flag, since Meta's contract never requires a passphrase-protected key), the key was
pre-decrypted once via `openssl pkey -in private.pem -passin pass:<passphrase> -out
private_plain.pem`, producing a plain, unencrypted PKCS8 file. Same underlying RSA key (confirmed
byte-identical modulus against both the original encrypted file and against Meta's registered
`business_public_key`), no passphrase needed at runtime. `application.yaml` now points
`rsa-private-key-path` at `keys/private_plain.pem` and `rsa-private-key-passphrase` is back to a
blank env-var placeholder (it had briefly been hardcoded as a literal value in this tracked file
- fixed).

The passphrase-decryption code path itself (`readPrivateKeyFromDisk()`'s `EncryptedPrivateKeyInfo`
branch) is still in place and still correct for a properly AES-encrypted PKCS8 key - it was never
actually broken, it just never got a key that used a JDK-supported cipher to prove it against.
No need to remove it; it's a reasonable feature to keep for a future key rotation as long as
whoever generates the key uses AES (the OpenSSL default for `-topk8` in recent versions), not
`-des3`.

## What's built and fully tested (all still true, all still passing)

- **Entities/repositories/seeder** — `FlowNode`, `FlowTransition`, `FlowSession`,
  `FlowNodeHistory` + enums, seeded 1:1 with `amb_reminder_flow.json` (7 nodes, 6 transitions) in
  the dedicated `flow_engine` Postgres schema (shared instance, port 5434).
- **`engine/FlowEngine`** — 11 passing tests.
- **`crypto/FlowEncryptionService`** — 2 passing tests, now genuinely correct (see above), not
  just self-consistent.
- **`security/WhatsAppSignatureVerifier`**, **`webhook/WhatsAppMessagingWebhookController`**,
  **`flowapi/WhatsAppFlowController`**, **`trigger/*`**, **`flowsession/FlowSessionController`**
  — all as before, unchanged by this fix.
- All 13 tests pass (`FlowEncryptionServiceTest`: 2, `FlowEngineTest`: 11) as of this update.

## Immediate next step

Click "Run health check" in WhatsApp Manager one more time. Expect it to pass now. If it somehow
still doesn't:
1. Confirm the app was restarted after this fix (it needs a fresh JVM to pick up the code
   change - the one running during this debugging session, PID 27012 started via IntelliJ, will
   need restarting).
2. Re-run the same ngrok-capture + raw-OpenSSL-decrypt technique used to find this bug - it's a
   reliable way to test the crypto layer completely independent of the app.

## Not yet done (unrelated to the crypto saga, deferred from the original build order)

- `POST /api/flows/trigger` never tested against a real WhatsApp number (env vars
  `WA_PHONE_NUMBER_ID`/`WA_ACCESS_TOKEN`/`WA_FLOW_ID` still unset).
- No real end-to-end customer journey tested yet (tap through `WELCOME_SCREEN` →
  `AMB_REASON_SCREEN` → a terminal screen on an actual phone) - now unblocked, since the
  encrypted data-endpoint itself is confirmed correct.
- `git init` for this project hasn't happened yet.
- **Security cleanup still needed before this goes near a git remote or real use**:
  - `app-secret` is still hardcoded directly in `application.yaml` (not an env var) - move it
    back to `${WA_APP_SECRET:}`.
  - At least 3 different WhatsApp access tokens were pasted into chat sessions over the course
    of debugging - treat all as burned, rotate before any real use.
  - `keys/` is gitignored, so `private.pem`/`private_plain.pem`/`public.pem` are safe from being
    committed - but double check `keys/private_plain.pem` specifically got created inside that
    gitignored directory (it should have, but worth a final look before `git init`).
