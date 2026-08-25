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
 * amb_reminder_flow_v2.json, not a variant of {@code flowId}. Both Flows can share the same
 * {@code endpoint_uri}, encryption keypair, and app-secret (those are registered per phone
 * number, not per Flow) - only the Flow ID and entry screen differ, handled by
 * POST /api/flows/trigger-v2.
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
		String flowIdV2
) {
}
