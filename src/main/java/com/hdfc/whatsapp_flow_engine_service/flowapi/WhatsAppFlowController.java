package com.hdfc.whatsapp_flow_engine_service.flowapi;

import com.hdfc.whatsapp_flow_engine_service.config.WhatsAppProperties;
import com.hdfc.whatsapp_flow_engine_service.crypto.FlowDecryptionException;
import com.hdfc.whatsapp_flow_engine_service.crypto.FlowEncryptionService;
import com.hdfc.whatsapp_flow_engine_service.engine.FlowEngine;
import com.hdfc.whatsapp_flow_engine_service.engine.ScreenResponse;
import com.hdfc.whatsapp_flow_engine_service.flow.FlowRegistry;
import com.hdfc.whatsapp_flow_engine_service.security.WhatsAppSignatureVerifier;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.SecretKey;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The WhatsApp Flow data-endpoint - every screen transition in this Flow is data_exchange, so
 * this endpoint decides all routing. Distinct from WhatsAppMessagingWebhookController: this is a
 * Flow's own {@code endpoint_uri} (set via PATCH /{flow-id} on the Flow object), not the regular
 * Cloud API messaging webhook.
 *
 * <p>Serves both v1 ({@code POST /webhook/flow}) and any other flow ({@code POST
 * /webhook/flow/{flowCode}}, e.g. {@code /v2}) - distinct paths, not one shared one, and that's
 * still required: a real Meta INIT request does NOT carry a "screen" field (unlike
 * data_exchange/BACK, confirmed by WhatsApp Manager's own Test UI rejecting a screen id that
 * isn't in that Flow's routing_model when it was previously assumed to), so WhatsApp Manager's
 * own "Preview"/Test button - which opens a Flow directly with a synthetic flow_token and no
 * flow_session row behind it - has no signal except the path to know which flow's default entry
 * screen to fall back to. See {@link FlowRegistry} for that per-path default.
 *
 * <p>For every REAL session (always opened via {@code POST /api/flows/trigger/{flowCode}}), the
 * path doesn't actually matter for correctness any more: {@link FlowEngine#init} trusts the
 * {@code flow_session} row's own {@code current_node_id} (already correct, written at trigger
 * time) over whatever default this controller passes in. So adding a new flow only means one new
 * {@link FlowRegistry} entry - never a new controller method here.
 *
 * <p>Per Meta's contract: this always returns HTTP 200 with an encrypted body, EXCEPT for
 * signature verification failure or decryption failure - those are the only two cases that
 * surface as a non-200 HTTP status. Any error once decryption succeeds (unknown action, engine
 * exception, etc.) is encoded inside the encrypted response payload instead.
 *
 * <p>{@code whatsapp.flow-encryption-enabled=false} switches every route on this controller to a
 * plain-JSON contract instead (and skips signature verification along with it) - see
 * {@link WhatsAppProperties} for why/when that's appropriate. That mode is NOT part of Meta's
 * contract; it exists purely for integrating behind a middleware that already speaks the real
 * encrypted contract to WABA on our behalf. It applies uniformly across every flow_code - v1, v2,
 * v3, or any future one - since it's orthogonal to which flow is being routed.
 */
@RestController
@RequestMapping("/webhook/flow")
@RequiredArgsConstructor
@Slf4j
public class WhatsAppFlowController {

	// Per Meta's Flow encryption spec - deliberately unusual codes unlikely to collide with any
	// normal web server error, so Meta's client can tell "reject this request" apart from "this
	// business logic failed" (verify against current Meta docs if these ever need re-checking).
	private static final int SIGNATURE_INVALID_STATUS = 432;
	private static final int DECRYPTION_FAILED_STATUS = 421;

	private final WhatsAppSignatureVerifier signatureVerifier;
	private final FlowEncryptionService encryptionService;
	private final FlowEngine flowEngine;
	private final FlowRegistry flowRegistry;
	private final ObjectMapper objectMapper;
	private final WhatsAppProperties properties;

	// Bare /webhook/flow is v1's already-registered endpoint_uri - kept as its own mapping
	// (rather than folding "v1" into the {flowCode} path below) so it never has to be
	// re-registered in WhatsApp Manager.
	@PostMapping
	public ResponseEntity<String> handle(
			@RequestBody String rawBody,
			@RequestHeader(value = "X-Hub-Signature-256", required = false) String signature) {
		return process(rawBody, signature, flowRegistry.entryScreenId("v1"));
	}

	// Any other flow's endpoint_uri, e.g. /webhook/flow/v2 - one flow_code path variable, no new
	// method needed per flow (see FlowRegistry).
	@PostMapping("/{flowCode}")
	public ResponseEntity<String> handleByCode(
			@PathVariable String flowCode,
			@RequestBody String rawBody,
			@RequestHeader(value = "X-Hub-Signature-256", required = false) String signature) {
		return process(rawBody, signature, flowRegistry.entryScreenId(flowCode));
	}

	private ResponseEntity<String> process(String rawBody, String signature, String entryScreenId) {
		boolean encryptionEnabled = properties.flowEncryptionEnabled();

		// Tied to the same flag as encryption: a plaintext request was never signed by Meta in
		// the first place (either it's a local/dev call, or a middleware in front of us already
		// validated Meta's real signature before forwarding), so there's nothing to check here.
		if (encryptionEnabled && !signatureVerifier.isValid(rawBody, signature)) {
			log.warn("Rejecting Flow data-endpoint request: invalid X-Hub-Signature-256");
			return ResponseEntity.status(SIGNATURE_INVALID_STATUS).build();
		}

		JsonNode body;
		SecretKey aesKey = null;
		byte[] originalIv = null;

		if (encryptionEnabled) {
			FlowEncryptionService.DecryptedRequest decrypted;
			try {
				JsonNode envelope = objectMapper.readTree(rawBody);
				decrypted = encryptionService.decrypt(
						envelope.path("encrypted_flow_data").asText(),
						envelope.path("encrypted_aes_key").asText(),
						envelope.path("initial_vector").asText());
			} catch (FlowDecryptionException e) {
				log.error("Failed to decrypt Flow data-endpoint request", e);
				return ResponseEntity.status(DECRYPTION_FAILED_STATUS).build();
			}
			body = decrypted.body();
			aesKey = decrypted.aesKey();
			originalIv = decrypted.originalIv();
		} else {
			try {
				body = objectMapper.readTree(rawBody);
			} catch (Exception e) {
				log.error("Failed to parse plaintext Flow data-endpoint request", e);
				return ResponseEntity.status(DECRYPTION_FAILED_STATUS).build();
			}
		}

		String action = body.path("action").asText(null);
		String flowToken = body.path("flow_token").asText(null);
		log.info("Flow data-endpoint request ({}): action={} flowToken={} body={}",
				encryptionEnabled ? "decrypted" : "plaintext", action, flowToken, body);

		Map<String, Object> responsePayload;
		try {
			responsePayload = dispatch(action, flowToken, body, entryScreenId);
		} catch (Exception e) {
			// Per Meta's contract: a processing error is encoded INSIDE the encrypted payload,
			// never as an HTTP error status - only signature/decryption failures get one of those.
			// Same rule applies in plaintext mode for consistency between the two.
			log.error("Error handling Flow action={} flowToken={}", action, flowToken, e);
			responsePayload = Map.of("data", Map.of("error_message", "Something went wrong. Please try again."));
		}
		log.info("Flow data-endpoint response ({}): action={} flowToken={} payload={}",
				encryptionEnabled ? "before encryption" : "plaintext", action, flowToken, responsePayload);

		if (encryptionEnabled) {
			String encryptedResponse = encryptionService.encrypt(responsePayload, aesKey, originalIv);
			return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body(encryptedResponse);
		}
		try {
			return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
					.body(objectMapper.writeValueAsString(responsePayload));
		} catch (Exception e) {
			log.error("Failed to serialize plaintext Flow data-endpoint response", e);
			return ResponseEntity.internalServerError().build();
		}
	}

	private Map<String, Object> dispatch(String action, String flowToken, JsonNode body, String entryScreenId) {
		return switch (action) {
			case "ping" -> Map.of("data", flowEngine.ping());
			// INIT never carries "screen" in practice (only data_exchange/BACK do, once a screen
			// is already established) - the entry screen is instead fixed per-route (see
			// handle()/handleByCode() above), which is what actually disambiguates one flow from
			// another when no flow_session row exists yet. A body-provided "screen" is still
			// honored if present (harmless, and costs nothing), but the per-route default is what
			// matters and is what's actually correct now.
			case "INIT" -> toResponsePayload(flowEngine.init(flowToken, body.path("data").path("wa_id").asText(null),
					entryScreenIdOrDefault(body, entryScreenId)));
			case "data_exchange" -> toResponsePayload(flowEngine.dataExchange(
					flowToken, body.path("screen").asText(null), toMap(body.path("data"))));
			case "BACK" -> toResponsePayload(flowEngine.back(flowToken, body.path("screen").asText(null)));
			default -> throw new IllegalArgumentException("Unsupported Flow action " + action);
		};
	}

	private String entryScreenIdOrDefault(JsonNode body, String defaultEntryScreenId) {
		String screenId = body.path("screen").asText(null);
		return (screenId == null || screenId.isBlank()) ? defaultEntryScreenId : screenId;
	}

	private Map<String, Object> toResponsePayload(ScreenResponse response) {
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("screen", response.screen());
		payload.put("data", response.data());
		return payload;
	}

	@SuppressWarnings("unchecked")
	private Map<String, Object> toMap(JsonNode dataNode) {
		if (dataNode == null || dataNode.isMissingNode() || dataNode.isNull()) {
			return Map.of();
		}
		return objectMapper.convertValue(dataNode, Map.class);
	}
}
