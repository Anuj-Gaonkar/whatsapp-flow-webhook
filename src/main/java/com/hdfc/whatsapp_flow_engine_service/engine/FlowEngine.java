package com.hdfc.whatsapp_flow_engine_service.engine;

import com.hdfc.whatsapp_flow_engine_service.entity.FlowNode;
import com.hdfc.whatsapp_flow_engine_service.entity.FlowNodeHistory;
import com.hdfc.whatsapp_flow_engine_service.entity.FlowSession;
import com.hdfc.whatsapp_flow_engine_service.entity.FlowSessionStatus;
import com.hdfc.whatsapp_flow_engine_service.entity.FlowTransition;
import com.hdfc.whatsapp_flow_engine_service.entity.HistoryActionType;
import com.hdfc.whatsapp_flow_engine_service.repository.FlowNodeHistoryRepository;
import com.hdfc.whatsapp_flow_engine_service.repository.FlowNodeRepository;
import com.hdfc.whatsapp_flow_engine_service.repository.FlowSessionRepository;
import com.hdfc.whatsapp_flow_engine_service.repository.FlowTransitionRepository;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Standalone engine driving the AMB Reminder Flow's screens - no HTTP calls to chat-bot-service
 * or anywhere else. One method per action Meta's encrypted data-endpoint can send
 * (INIT/data_exchange/BACK), plus ping. Every call that touches a session also writes a
 * {@link FlowNodeHistory} row - the "node access history" this service exists to provide.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class FlowEngine {

	// wa_id is NOT NULL on flow_session (every real customer session has one), but WhatsApp
	// Manager's own "Preview"/Flow Builder testing tool calls INIT directly with a synthetic
	// flow_token (e.g. "flows-builder-...") and no wa_id at all - it isn't simulating a real
	// customer, just exercising the flow's screens. Rather than relax the NOT NULL constraint
	// for every real session, fall back to this placeholder only when no wa_id is available.
	private static final String UNKNOWN_WA_ID_PLACEHOLDER = "UNKNOWN";

	private final FlowNodeRepository flowNodeRepository;
	private final FlowTransitionRepository flowTransitionRepository;
	private final FlowSessionRepository flowSessionRepository;
	private final FlowNodeHistoryRepository flowNodeHistoryRepository;

	/**
	 * Handles Meta's first call for a Flow instance. Normally the {@code flow_session} row
	 * already exists (created {@code OPENED} by {@code POST /api/flows/trigger} when the Flow
	 * message was sent) and this just moves it to the entry screen and flips it {@code
	 * IN_PROGRESS}. If no matching session is found - the Flow was opened outside this
	 * service's own trigger (e.g. Meta's own preview tool) - a fallback session is created
	 * instead, so the interaction isn't silently dropped. Same fallback-session precedent as
	 * Flow-Service's FlowSessionService.recordStep().
	 */
	@Transactional
	public ScreenResponse init(String flowToken, String waId, String entryScreenId) {
		FlowNode entryNode = loadNodeByScreenId(entryScreenId);
		Instant now = Instant.now();

		FlowSession session = flowSessionRepository.findById(flowToken).orElseGet(() -> {
			log.warn("No flow_session found for flow_token={} on INIT; creating a fallback session", flowToken);
			return FlowSession.builder()
					.flowToken(flowToken)
					.waId(resolveWaId(waId))
					.startedAt(now)
					.build();
		});
		session.setCurrentNodeId(entryNode.getNodeId());
		session.setStatus(FlowSessionStatus.IN_PROGRESS);
		session.setLastInteractionAt(now);
		// INIT means the flow is being (re)started from the top - clear any answers left over
		// from a previous pass. Real usage never reuses a flow_token (each trigger mints a fresh
		// UUID, so context is already empty here), but WhatsApp Manager's own Preview tool always
		// reopens with the SAME synthetic flow_token, so without this a stale amb_reason from an
		// earlier Preview run would silently leak into this run's responses.
		session.getContext().clear();
		flowSessionRepository.save(session);

		ScreenResponse response = new ScreenResponse(entryNode.getScreenId(), Map.of());
		recordHistory(flowToken, session.getWaId(), entryNode, HistoryActionType.INIT, null, response, null);
		return response;
	}

	/**
	 * Handles a screen tap. Matches the submitted payload against the current screen's
	 * outgoing {@link FlowTransition} rows, merges the payload into the session's context, and
	 * moves {@code current_node_id} to whichever screen the match resolves to.
	 */
	@Transactional
	public ScreenResponse dataExchange(String flowToken, String screenId, Map<String, Object> formData) {
		FlowSession session = loadSession(flowToken);
		FlowNode current = loadNodeByScreenId(screenId);
		session.setLastInteractionAt(Instant.now());
		if (session.getStatus() == FlowSessionStatus.OPENED) {
			session.setStatus(FlowSessionStatus.IN_PROGRESS);
		}
		if (formData != null) {
			session.getContext().putAll(formData);
		}

		List<FlowTransition> options = flowTransitionRepository.findByFromNodeIdOrderByDisplayOrderAsc(current.getNodeId());
		FlowTransition transition = matchTransition(options, formData)
				.orElseThrow(() -> new IllegalStateException(
						"No transition matched for screen " + screenId + " with payload " + formData));

		FlowNode next = loadNodeById(transition.getToNodeId());
		session.setCurrentNodeId(next.getNodeId());
		flowSessionRepository.save(session);

		ScreenResponse response = new ScreenResponse(next.getScreenId(), session.getContext());
		recordHistory(flowToken, session.getWaId(), current, journeyEventTypeFor(screenId), formData, response,
				transition.getOptionValue());
		return response;
	}

	/**
	 * Only two screens ever receive a data_exchange call in this flow, so this is a small
	 * node-code-keyed switch rather than a new DB column - same "small switch over a generic
	 * rule mechanism" precedent chat-bot-service's applyNodeChoiceRule already sets for a
	 * closed, enumerable set of cases.
	 */
	private HistoryActionType journeyEventTypeFor(String screenId) {
		return switch (screenId) {
			case "WELCOME_SCREEN" -> HistoryActionType.WELCOME_CONTINUE;
			case "AMB_REASON_SCREEN" -> HistoryActionType.AMB_REASON_SELECTED;
			default -> throw new IllegalStateException("No journey event type mapped for screen " + screenId);
		};
	}

	/**
	 * Handles Meta's BACK action. This flow is only 2 screens deep, so back is a static lookup
	 * ({@link FlowNode#getBackTargetNodeId()}) rather than a reverse graph walk or history
	 * replay - see the notes doc's open item on revisiting this for a deeper flow later.
	 */
	@Transactional
	public ScreenResponse back(String flowToken, String screenId) {
		FlowSession session = loadSession(flowToken);
		FlowNode current = loadNodeByScreenId(screenId);
		session.setLastInteractionAt(Instant.now());

		Long backTargetNodeId = current.getBackTargetNodeId();
		if (backTargetNodeId == null) {
			throw new IllegalStateException("Screen " + screenId + " has no back target");
		}
		FlowNode backNode = loadNodeById(backTargetNodeId);
		session.setCurrentNodeId(backNode.getNodeId());
		flowSessionRepository.save(session);

		ScreenResponse response = new ScreenResponse(backNode.getScreenId(), session.getContext());
		recordHistory(flowToken, session.getWaId(), current, HistoryActionType.BACK, null, response, null);
		return response;
	}

	/**
	 * Meta's periodic health check on the data-endpoint itself, not on any particular session -
	 * no flow_token accompanies it, so nothing gets written to flow_node_history here.
	 */
	public Map<String, Object> ping() {
		return Map.of("status", "active");
	}

	/**
	 * Called from the plain messaging webhook once the terminal screen's {@code complete}
	 * nfm_reply arrives - the authoritative "customer tapped Done" signal (see
	 * FlowSessionStatus). Not called from this engine's own data_exchange/BACK handling, since
	 * completion never goes through the encrypted data-endpoint at all. Same fallback-session
	 * precedent as init() if no matching flow_token is found.
	 */
	@Transactional
	public void completeSession(String flowToken, String waIdFallback, String ambReason, Map<String, Object> rawPayload) {
		Instant now = Instant.now();
		// Resolved from ambReason directly, not from whatever the session's current_node_id
		// happens to hold - correct either way (happy path or the fallback-session case below,
		// where current_node_id was never set because no INIT/data_exchange ever ran for this
		// flow_token) and it's also what current_node_id NOT NULL requires on a fresh row.
		FlowNode terminalNode = resolveTerminalNodeForAmbReason(ambReason);

		FlowSession session = flowSessionRepository.findById(flowToken).orElseGet(() -> {
			log.warn("No flow_session found for flow_token={} on completion; creating a fallback session", flowToken);
			return FlowSession.builder()
					.flowToken(flowToken)
					.waId(resolveWaId(waIdFallback))
					.startedAt(now)
					.build();
		});
		session.setCurrentNodeId(terminalNode.getNodeId());
		session.setStatus(FlowSessionStatus.COMPLETED);
		session.setLastInteractionAt(now);
		session.setCompletedAt(now);
		flowSessionRepository.save(session);

		ScreenResponse response = new ScreenResponse(terminalNode.getScreenId(), Map.of());
		recordHistory(flowToken, session.getWaId(), terminalNode, HistoryActionType.COMPLETED, rawPayload, response,
				ambReason);
	}

	private FlowNode resolveTerminalNodeForAmbReason(String ambReason) {
		FlowNode ambReasonScreen = loadNodeByScreenId("AMB_REASON_SCREEN");
		List<FlowTransition> options =
				flowTransitionRepository.findByFromNodeIdOrderByDisplayOrderAsc(ambReasonScreen.getNodeId());
		FlowTransition match = options.stream()
				.filter(t -> ambReason != null && ambReason.equals(t.getOptionValue()))
				.findFirst()
				.orElseThrow(() -> new IllegalArgumentException("Unknown amb_reason " + ambReason));
		return loadNodeById(match.getToNodeId());
	}

	/**
	 * A node with exactly one, unconditional outgoing edge (option_value null) is taken
	 * regardless of payload - e.g. WELCOME_SCREEN's Continue button, whose payload is {@code
	 * {}}. Otherwise, match whichever submitted field's value equals a transition's
	 * option_value - this flow only ever submits one meaningful field (amb_reason) per
	 * data_exchange call.
	 */
	private Optional<FlowTransition> matchTransition(List<FlowTransition> options, Map<String, Object> formData) {
		if (options.size() == 1 && options.get(0).getOptionValue() == null) {
			return Optional.of(options.get(0));
		}
		if (formData == null || formData.isEmpty()) {
			return Optional.empty();
		}
		return options.stream()
				.filter(t -> t.getOptionValue() != null && formData.containsValue(t.getOptionValue()))
				.findFirst();
	}

	private void recordHistory(String flowToken, String customerId, FlowNode node, HistoryActionType actionType,
			Map<String, Object> requestData, ScreenResponse response, String selectedValue) {
		Map<String, Object> responseData = new LinkedHashMap<>();
		responseData.put("screen", response.screen());
		responseData.put("data", response.data());

		flowNodeHistoryRepository.save(FlowNodeHistory.builder()
				.flowToken(flowToken)
				.customerId(customerId)
				.nodeId(node.getNodeId())
				.screenId(node.getScreenId())
				.actionType(actionType)
				.selectedValue(selectedValue)
				.requestData(requestData)
				.responseData(responseData)
				.occurredAt(Instant.now())
				.build());
	}

	private FlowNode loadNodeByScreenId(String screenId) {
		return flowNodeRepository.findByScreenId(screenId)
				.orElseThrow(() -> new IllegalStateException("Unknown screen " + screenId));
	}

	private FlowNode loadNodeById(Long nodeId) {
		return flowNodeRepository.findById(nodeId)
				.orElseThrow(() -> new IllegalStateException("Unknown node " + nodeId));
	}

	private String resolveWaId(String waId) {
		return (waId == null || waId.isBlank()) ? UNKNOWN_WA_ID_PLACEHOLDER : waId;
	}

	private FlowSession loadSession(String flowToken) {
		return flowSessionRepository.findById(flowToken)
				.orElseThrow(() -> new IllegalArgumentException("Unknown flow session " + flowToken));
	}
}
