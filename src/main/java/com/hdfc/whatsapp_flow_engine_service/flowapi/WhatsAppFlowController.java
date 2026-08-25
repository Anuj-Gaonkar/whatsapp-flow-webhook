package com.hdfc.whatsapp_flow_engine_service.flowapi;

import com.hdfc.whatsapp_flow_engine_service.crypto.FlowDecryptionException;
import com.hdfc.whatsapp_flow_engine_service.crypto.FlowEncryptionService;
import com.hdfc.whatsapp_flow_engine_service.engine.FlowEngine;
import com.hdfc.whatsapp_flow_engine_service.engine.ScreenResponse;
import com.hdfc.whatsapp_flow_engine_service.security.WhatsAppSignatureVerifier;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The encrypted WhatsApp Flow data-endpoint - every screen transition in this Flow is
 * data_exchange, so this single POST endpoint decides all routing. Distinct from
 * WhatsAppMessagingWebhookController: this is the Flow's own {@code endpoint_uri} (set via
 * PATCH /{flow-id} on the Flow object), not the regular Cloud API messaging webhook.
 *
 * <p>Per Meta's contract: this always returns HTTP 200 with an encrypted body, EXCEPT for
 * signature verification failure or decryption failure - those are the only two cases that
 * surface as a non-200 HTTP status. Any error once decryption succeeds (unknown action, engine
 * exception, etc.) is encoded inside the encrypted response payload instead.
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
	private final ObjectMapper objectMapper;

	@PostMapping(produces = MediaType.TEXT_PLAIN_VALUE)
	public ResponseEntity<String> handle(
			@RequestBody String rawBody,
			@RequestHeader(value = "X-Hub-Signature-256", required = false) String signature) {

		if (!signatureVerifier.isValid(rawBody, signature)) {
			log.warn("Rejecting Flow data-endpoint request: invalid X-Hub-Signature-256");
			return ResponseEntity.status(SIGNATURE_INVALID_STATUS).build();
		}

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

		JsonNode body = decrypted.body();
		String action = body.path("action").asText(null);
		String flowToken = body.path("flow_token").asText(null);
		log.info("Flow data-endpoint request (decrypted): action={} flowToken={} body={}", action, flowToken, body);

		Map<String, Object> responsePayload;
		try {
			responsePayload = dispatch(action, flowToken, body);
		} catch (Exception e) {
			// Per Meta's contract: a processing error is encoded INSIDE the encrypted payload,
			// never as an HTTP error status - only signature/decryption failures get one of those.
			log.error("Error handling Flow action={} flowToken={}", action, flowToken, e);
			responsePayload = Map.of("data", Map.of("error_message", "Something went wrong. Please try again."));
		}
		log.info("Flow data-endpoint response (before encryption): action={} flowToken={} payload={}",
				action, flowToken, responsePayload);

		String encryptedResponse = encryptionService.encrypt(responsePayload, decrypted.aesKey(), decrypted.originalIv());
		return ResponseEntity.ok(encryptedResponse);
	}

	// Fallback only - a real INIT request always carries "screen" (see below), but nothing else
	// (WhatsApp Manager's Preview tool, an older captured request, etc.) is guaranteed to.
	private static final String DEFAULT_ENTRY_SCREEN_ID = "WELCOME_SCREEN";

	private Map<String, Object> dispatch(String action, String flowToken, JsonNode body) {
		return switch (action) {
			case "ping" -> Map.of("data", flowEngine.ping());
			// Meta's INIT request carries "screen" too, not just data_exchange/BACK - it's how the
			// client says which screen it expects to render first (derived from whichever Flow's
			// routing_model/flow_action_payload the trigger used). This used to be hardcoded to
			// "WELCOME_SCREEN", which silently rendered v1's entry screen even when v2 (or any
			// other Flow sharing this endpoint) triggered the INIT - reading it from the request
			// instead makes this endpoint correctly flow-agnostic.
			case "INIT" -> toResponsePayload(flowEngine.init(flowToken, body.path("data").path("wa_id").asText(null),
					entryScreenIdOrDefault(body)));
			case "data_exchange" -> toResponsePayload(flowEngine.dataExchange(
					flowToken, body.path("screen").asText(null), toMap(body.path("data"))));
			case "BACK" -> toResponsePayload(flowEngine.back(flowToken, body.path("screen").asText(null)));
			default -> throw new IllegalArgumentException("Unsupported Flow action " + action);
		};
	}

	private String entryScreenIdOrDefault(JsonNode body) {
		String screenId = body.path("screen").asText(null);
		return (screenId == null || screenId.isBlank()) ? DEFAULT_ENTRY_SCREEN_ID : screenId;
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
