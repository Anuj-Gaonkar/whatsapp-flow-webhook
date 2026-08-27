package com.hdfc.whatsapp_flow_engine_service.trigger;

import com.hdfc.whatsapp_flow_engine_service.config.WhatsAppProperties;
import com.hdfc.whatsapp_flow_engine_service.flow.FlowRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClientResponseException;

/**
 * POST /api/flows/trigger - the single endpoint for sending ANY registered flow. Which one is
 * picked is driven entirely by the request body's {@code flowCode} (defaults to {@code "v2"}
 * when omitted - v2 is the only Flow object actually deployed on this WABA account; flip this
 * back to {@code "v1"} only if v1 is ever deployed as a real, separate Flow object alongside it)
 * - never by the URL, so triggering a new flow (v3, v4, ...) needs no new route here, only a new
 * {@link FlowRegistry} entry. This mirrors {@link
 * com.hdfc.whatsapp_flow_engine_service.flowapi.WhatsAppFlowController}'s bare {@code
 * /webhook/flow} - see that class's javadoc for why the data-endpoint side can be a single URL
 * too once every Flow's {@code endpoint_uri} is pointed at it.
 */
@RestController
@RequestMapping("/api/flows")
@RequiredArgsConstructor
@Slf4j
public class TriggerController {

	private static final String DEFAULT_FLOW_CODE = "v2";

	private final FlowMessageSenderService flowMessageSenderService;
	private final WhatsAppProperties whatsAppProperties;
	private final FlowRegistry flowRegistry;

	public record TriggerRequest(String to, String flowCode) {
	}

	@PostMapping("/trigger")
	public ResponseEntity<Map<String, Object>> trigger(@RequestBody TriggerRequest request) {
		String flowCode = isBlank(request.flowCode()) ? DEFAULT_FLOW_CODE : request.flowCode();

		List<String> missing = baseMissingConfig();
		try {
			if (isBlank(flowRegistry.metaFlowId(flowCode))) missing.add(flowRegistry.metaFlowIdEnvVarName(flowCode));
		} catch (IllegalArgumentException e) {
			return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
		}
		return validateAndSend(request, missing, flowCode);
	}

	private ResponseEntity<Map<String, Object>> validateAndSend(TriggerRequest request, List<String> missing,
			String flowCode) {
		if (request.to() == null || request.to().isBlank()) {
			return ResponseEntity.badRequest().body(Map.of("error", "\"to\" is required (E.164 phone number)"));
		}
		if (!missing.isEmpty()) {
			return ResponseEntity.badRequest().body(Map.of(
					"error", "WhatsApp config not set, cannot trigger yet",
					"missing", missing
			));
		}

		try {
			FlowMessageSenderService.SendResult result = flowMessageSenderService.send(flowCode, request.to());
			return ResponseEntity.ok(Map.of(
					"flow_token", result.flowToken(),
					"meta_response", result.metaResponse()
			));
		} catch (RestClientResponseException ex) {
			log.error("WhatsApp trigger failed: status={} body={}", ex.getStatusCode(), ex.getResponseBodyAsString());
			return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of(
					"error", "WhatsApp send failed",
					"status", ex.getStatusCode().value(),
					"body", ex.getResponseBodyAsString()
			));
		}
	}

	private List<String> baseMissingConfig() {
		List<String> missing = new ArrayList<>();
		if (isBlank(whatsAppProperties.phoneNumberId())) missing.add("WA_PHONE_NUMBER_ID");
		if (isBlank(whatsAppProperties.accessToken())) missing.add("WA_ACCESS_TOKEN");
		return missing;
	}

	private boolean isBlank(String value) {
		return value == null || value.isBlank();
	}
}
