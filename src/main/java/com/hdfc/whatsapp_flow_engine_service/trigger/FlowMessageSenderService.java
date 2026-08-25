package com.hdfc.whatsapp_flow_engine_service.trigger;

import com.hdfc.whatsapp_flow_engine_service.config.WhatsAppProperties;
import com.hdfc.whatsapp_flow_engine_service.entity.FlowSession;
import com.hdfc.whatsapp_flow_engine_service.entity.FlowSessionStatus;
import com.hdfc.whatsapp_flow_engine_service.repository.FlowNodeRepository;
import com.hdfc.whatsapp_flow_engine_service.repository.FlowSessionRepository;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Mints a flow_token, creates the flow_session row (OPENED - Meta hasn't called INIT yet), and
 * sends the Flow message. Called from POST /api/flows/trigger (v1) or /trigger-v2 (v2). Once
 * Meta's INIT call arrives, FlowEngine.init() looks this row up by flow_token and moves it to
 * IN_PROGRESS; if no trigger call happened first (e.g. Meta's own Flow preview tool), FlowEngine
 * falls back to creating one there instead - this service is the normal path, not the only path.
 */
@Service
@RequiredArgsConstructor
public class FlowMessageSenderService {

	private static final String ENTRY_SCREEN_ID_V1 = "WELCOME_SCREEN";
	private static final String ENTRY_SCREEN_ID_V2 = "FULL_WELCOME_SCREEN";

	private final WhatsAppClient whatsAppClient;
	private final WhatsAppProperties properties;
	private final FlowSessionRepository flowSessionRepository;
	private final FlowNodeRepository flowNodeRepository;

	@Transactional
	public SendResult send(String waId) {
		return send(waId, ENTRY_SCREEN_ID_V1, properties.flowId());
	}

	@Transactional
	public SendResult sendV2(String waId) {
		return send(waId, ENTRY_SCREEN_ID_V2, properties.flowIdV2());
	}

	private SendResult send(String waId, String entryScreenId, String metaFlowId) {
		String flowToken = UUID.randomUUID().toString();
		Instant now = Instant.now();

		Long entryNodeId = flowNodeRepository.findByScreenId(entryScreenId)
				.orElseThrow(() -> new IllegalStateException("Entry screen " + entryScreenId + " is not seeded"))
				.getNodeId();

		flowSessionRepository.save(FlowSession.builder()
				.flowToken(flowToken)
				.waId(waId)
				.currentNodeId(entryNodeId)
				.status(FlowSessionStatus.OPENED)
				.startedAt(now)
				.lastInteractionAt(now)
				.build());

		Map<String, Object> metaResponse = whatsAppClient.sendFlow(waId, flowToken, metaFlowId, entryScreenId);
		return new SendResult(flowToken, metaResponse);
	}

	public record SendResult(String flowToken, Map<String, Object> metaResponse) {
	}
}
