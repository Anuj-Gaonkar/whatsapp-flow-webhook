package com.hdfc.whatsapp_flow_engine_service.trigger;

import com.hdfc.whatsapp_flow_engine_service.config.WhatsAppProperties;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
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
 * POST /api/flows/trigger - sends the v1 AMB Reminder Flow to a WhatsApp number.
 * POST /api/flows/trigger-v2 - sends the v2 full in-depth journey Flow instead (see
 * AMB_V2_FLOW_PLAN.md) - a genuinely separate Meta Flow object/Flow ID, not a variant.
 */
@RestController
@RequestMapping("/api/flows")
@RequiredArgsConstructor
@Slf4j
public class TriggerController {

	private final FlowMessageSenderService flowMessageSenderService;
	private final WhatsAppProperties whatsAppProperties;

	public record TriggerRequest(String to) {
	}

	@PostMapping("/trigger")
	public ResponseEntity<Map<String, Object>> trigger(@RequestBody TriggerRequest request) {
		List<String> missing = baseMissingConfig();
		if (isBlank(whatsAppProperties.flowId())) missing.add("WA_FLOW_ID");
		return validateAndSend(request, missing, flowMessageSenderService::send);
	}

	@PostMapping("/trigger-v2")
	public ResponseEntity<Map<String, Object>> triggerV2(@RequestBody TriggerRequest request) {
		List<String> missing = baseMissingConfig();
		if (isBlank(whatsAppProperties.flowIdV2())) missing.add("WA_FLOW_ID_V2");
		return validateAndSend(request, missing, flowMessageSenderService::sendV2);
	}

	private ResponseEntity<Map<String, Object>> validateAndSend(TriggerRequest request, List<String> missing,
			Function<String, FlowMessageSenderService.SendResult> sender) {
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
			FlowMessageSenderService.SendResult result = sender.apply(request.to());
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
