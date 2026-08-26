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
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClientResponseException;

/**
 * POST /api/flows/trigger - sends the v1 AMB Reminder Flow to a WhatsApp number (kept as its
 * own route since existing callers already use it).
 * POST /api/flows/trigger/{flowCode} - sends any other registered flow (e.g. {@code /v2}, the
 * full in-depth journey - see AMB_V2_FLOW_PLAN.md). Adding a flow v3 needs no new method here,
 * only a new {@link FlowRegistry} entry.
 */
@RestController
@RequestMapping("/api/flows")
@RequiredArgsConstructor
@Slf4j
public class TriggerController {

	private final FlowMessageSenderService flowMessageSenderService;
	private final WhatsAppProperties whatsAppProperties;
	private final FlowRegistry flowRegistry;

	public record TriggerRequest(String to) {
	}

	@PostMapping("/trigger")
	public ResponseEntity<Map<String, Object>> trigger(@RequestBody TriggerRequest request) {
		return triggerFlow("v1", request);
	}

	@PostMapping("/trigger/{flowCode}")
	public ResponseEntity<Map<String, Object>> triggerByCode(@PathVariable String flowCode,
			@RequestBody TriggerRequest request) {
		return triggerFlow(flowCode, request);
	}

	private ResponseEntity<Map<String, Object>> triggerFlow(String flowCode, TriggerRequest request) {
		List<String> missing = baseMissingConfig();
		if (isBlank(flowRegistry.metaFlowId(flowCode))) missing.add(flowRegistry.metaFlowIdEnvVarName(flowCode));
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
