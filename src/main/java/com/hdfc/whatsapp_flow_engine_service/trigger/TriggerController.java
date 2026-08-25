package com.hdfc.whatsapp_flow_engine_service.trigger;

import com.hdfc.whatsapp_flow_engine_service.config.WhatsAppProperties;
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

/** POST /api/flows/trigger - sends the AMB Reminder Flow to a WhatsApp number. */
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
		if (request.to() == null || request.to().isBlank()) {
			return ResponseEntity.badRequest().body(Map.of("error", "\"to\" is required (E.164 phone number)"));
		}

		List<String> missing = new ArrayList<>();
		if (isBlank(whatsAppProperties.phoneNumberId())) missing.add("WA_PHONE_NUMBER_ID");
		if (isBlank(whatsAppProperties.accessToken())) missing.add("WA_ACCESS_TOKEN");
		if (isBlank(whatsAppProperties.flowId())) missing.add("WA_FLOW_ID");
		if (!missing.isEmpty()) {
			return ResponseEntity.badRequest().body(Map.of(
					"error", "WhatsApp config not set, cannot trigger yet",
					"missing", missing
			));
		}

		try {
			FlowMessageSenderService.SendResult result = flowMessageSenderService.send(request.to());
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

	private boolean isBlank(String value) {
		return value == null || value.isBlank();
	}
}
