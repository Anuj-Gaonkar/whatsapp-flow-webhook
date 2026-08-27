package com.hdfc.whatsapp_flow_engine_service.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Binds the {@code whatsapp.*} block in application.yaml. All values are env-var backed there -
 * nothing is hardcoded. Same shape as Flow-Service's WhatsAppProperties, plus the additional
 * values the encrypted data-endpoint needs: {@code appSecret} (HMAC key for verifying
 * X-Hub-Signature-256 on both the plain webhook and the Flow data-endpoint) and {@code
 * rsaPrivateKeyPath} (PKCS8 PEM, unwraps the AES key Meta encrypts every data-endpoint request
 * with). {@code rsaPrivateKeyPassphrase} is only needed if that PEM is passphrase-encrypted
 * (-----BEGIN ENCRYPTED PRIVATE KEY-----) - leave blank for a plain PKCS8 key (what
 * GenerateFlowKeys produces). {@code wabaId} is only used by one-time Flow
 * registration/publishing, not by anything at runtime yet.
 *
 * <p>{@code flowIdV2} is the separate Meta Flow object for the full in-depth journey (see
 * AMB_V2_FLOW_PLAN.md) - a genuinely different Flow registered against
 * amb_reminder_flow_v2.json, not a variant of {@code flowId}. {@code flowIdV3} is a third,
 * separate Flow object registered against amb_reminder_flow_v3.json - the same journey as v2,
 * redesigned for the Flow medium (RadioButtonsGroup form screens instead of chat-lifted
 * ack-then-NavigationList pairs). All three Flows can share the same encryption keypair and
 * app-secret (those are registered per phone number, not per Flow) but each needs its own
 * {@code endpoint_uri} - only the Flow ID and entry screen differ per flow_code, resolved via
 * {@link com.hdfc.whatsapp_flow_engine_service.flow.FlowRegistry}.
 *
 * <p>{@code flowMode}/{@code flowModeV2}/{@code flowModeV3} (default {@code "published"}) is the
 * {@code mode} declared on the trigger send-message call for that flow_code - Meta rejects the
 * call outright (131009: "Sending a flow in a draft state requires setting the mode to 'draft'")
 * if a Flow is still in Draft state in WhatsApp Manager and this doesn't say {@code "draft"}. Flip
 * the relevant one while iterating on a not-yet-published Flow; back to (or leave at) {@code
 * published} once you actually publish it there.
 *
 * <p>{@code flowEncryptionEnabled} (default true) is a dev/integration escape hatch: when
 * false, WhatsAppFlowController accepts and returns PLAIN JSON on every {@code /webhook/flow*}
 * route instead of Meta's encrypted contract, and skips X-Hub-Signature-256 verification too
 * (tied to the same flag - there's no real Meta signature to check against a request that was
 * never encrypted by Meta in the first place). Applies uniformly across every flow_code (v1, v2,
 * v3, ...) - useful when this service sits behind a middleware that is itself the thing
 * registered with WABA and already handles Meta's encryption/signing on our behalf. Meta's own
 * Flow client ALWAYS sends genuinely encrypted, genuinely signed requests once a public key is
 * registered directly against this service - never set this false in that configuration.
 */
@ConfigurationProperties(prefix = "whatsapp")
public record WhatsAppProperties(
		String cloudApiBaseUrl,
		String wabaId,
		String phoneNumberId,
		String accessToken,
		String verifyToken,
		String appSecret,
		String rsaPrivateKeyPath,
		String rsaPrivateKeyPassphrase,
		String flowId,
		String flowIdV2,
		String flowIdV3,
		String flowMode,
		String flowModeV2,
		String flowModeV3,
		boolean flowEncryptionEnabled
) {
}
