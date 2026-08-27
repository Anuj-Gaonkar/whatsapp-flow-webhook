package com.hdfc.whatsapp_flow_engine_service.trigger;

import com.hdfc.whatsapp_flow_engine_service.entity.FlowSession;
import com.hdfc.whatsapp_flow_engine_service.entity.FlowSessionStatus;
import com.hdfc.whatsapp_flow_engine_service.flow.FlowRegistry;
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
 * sends the Flow message. Called from POST /api/flows/trigger/{flowCode}. Once Meta's INIT call
 * arrives, FlowEngine.init() looks this row up by flow_token, trusts its current_node_id (set
 * below), and moves it to IN_PROGRESS; if no trigger call happened first (e.g. Meta's own Flow
 * preview tool), FlowEngine falls back to creating one there instead - this service is the
 * normal path, not the only path.
 */
@Service
@RequiredArgsConstructor
public class FlowMessageSenderService {

	private final WhatsAppClient whatsAppClient;
	private final FlowRegistry flowRegistry;
	private final FlowSessionRepository flowSessionRepository;
	private final FlowNodeRepository flowNodeRepository;

	@Transactional
	public SendResult send(String flowCode, String waId) {
		String entryScreenId = flowRegistry.entryScreenId(flowCode);
		String metaFlowId = flowRegistry.metaFlowId(flowCode);
		String mode = flowRegistry.mode(flowCode);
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

		Map<String, Object> metaResponse = whatsAppClient.sendFlow(waId, flowToken, metaFlowId, entryScreenId, mode);
		return new SendResult(flowToken, metaResponse);
	}

	public record SendResult(String flowToken, Map<String, Object> metaResponse) {
	}
}
