package com.hdfc.whatsapp_flow_engine_service.trigger;

import com.hdfc.whatsapp_flow_engine_service.config.WhatsAppProperties;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

/**
 * Thin wrapper around Meta's Cloud API "send message" endpoint, used to trigger the AMB
 * Reminder Flow. Same shape as Flow-Service's WhatsAppClient - a plain authenticated HTTPS
 * POST, no encryption involved (that's only for the data-endpoint, not for sending the
 * trigger message itself).
 */
@Service
@Slf4j
public class WhatsAppClient {

	private final RestClient restClient;
	private final WhatsAppProperties properties;

	public WhatsAppClient(WhatsAppProperties properties) {
		this.properties = properties;
		this.restClient = RestClient.builder()
				.baseUrl(properties.cloudApiBaseUrl())
				.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + properties.accessToken())
				.defaultHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
				.build();
	}

	/**
	 * Sends a Flow to {@code to}, entering at {@code entryScreenId} of the Meta Flow object
	 * identified by {@code metaFlowId}. flowToken is embedded so every subsequent data-endpoint
	 * call and the eventual completion webhook can be correlated back to this send. Parameterized
	 * (rather than hardcoded to v1's WELCOME_SCREEN/flow-id) so the same client sends both the v1
	 * and v2 Flows - see FlowMessageSenderService.
	 */
	public Map<String, Object> sendFlow(String to, String flowToken, String metaFlowId, String entryScreenId,
			String mode) {
		Map<String, Object> body = Map.of(
				"messaging_product", "whatsapp",
				"to", to,
				"type", "interactive",
				"interactive", Map.of(
						"type", "flow",
						"body", Map.of("text", "Please review your account balance status"),
						"action", Map.of(
								"name", "flow",
								"parameters", Map.of(
										"flow_message_version", "3",
										"flow_token", flowToken,
										"flow_id", metaFlowId,
										"flow_cta", "Review AMB",
										"flow_action", "navigate",
										// Must match the Flow object's actual Draft/Published state in WhatsApp
										// Manager - see WhatsAppProperties.flowMode.
										"mode", mode,
										// "data" round-trips back to us verbatim on Meta's INIT call (the data
								// endpoint's very first request never carries a phone number on its own) -
								// this is how FlowEngine.init() knows which customer opened the Flow.
								"flow_action_payload", Map.of("screen", entryScreenId, "data", Map.of("wa_id", to))
								)
						)
				)
		);

		log.info("Sending Flow trigger message to={} flowToken={} request={}", to, flowToken, body);
		Map<String, Object> response = restClient.post()
				.uri("/{phoneNumberId}/messages", properties.phoneNumberId())
				.body(body)
				.retrieve()
				.body(new ParameterizedTypeReference<Map<String, Object>>() {
				});
		log.info("Flow trigger message response to={} flowToken={} response={}", to, flowToken, response);
		return response;
	}
}
