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
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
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

	// v2-only action_code values - see FlowNode.actionCode and applySimulatedAction below.
	private static final String ACTION_GENERATE_FUND_LINK = "GENERATE_FUND_LINK";
	private static final String ACTION_SCHEDULE_FUNDS_REMINDER = "SCHEDULE_FUNDS_REMINDER";
	private static final String ACTION_ROUTE_TO_EXECUTIVE = "ROUTE_TO_EXECUTIVE";
	private static final String ACTION_CONVERT_SALARY_ACCOUNT = "CONVERT_SALARY_ACCOUNT";
	private static final String ACTION_LOG_CALLBACK_REQUEST = "LOG_CALLBACK_REQUEST";

	// v2-only: the field name the FUNDS_TIMING screen submits (see amb_reminder_flow_v2.json),
	// read back here to compute a reminder_date once SCHEDULE_FUNDS_REMINDER fires.
	private static final String FUNDS_TIMING_OPTION_FIELD = "funds_timing_option";

	private final FlowNodeRepository flowNodeRepository;
	private final FlowTransitionRepository flowTransitionRepository;
	private final FlowSessionRepository flowSessionRepository;
	private final FlowNodeHistoryRepository flowNodeHistoryRepository;

	/**
	 * Handles Meta's first call for a Flow instance. Normally the {@code flow_session} row
	 * already exists (created {@code OPENED} by {@code POST /api/flows/trigger*} when the Flow
	 * message was sent), with {@code current_node_id} already pointing at the correct entry node
	 * for whichever flow was actually triggered - so that row is trusted over {@code
	 * defaultEntryScreenId}, which only reflects which route Meta happened to call back on. This
	 * is what lets one physical webhook route correctly serve any number of flows for all real,
	 * trigger-originated traffic, with no per-flow branching needed here at all.
	 *
	 * <p>If no matching session is found - the Flow was opened outside this service's own
	 * trigger (WhatsApp Manager's own "Preview"/Test button mints its own synthetic flow_token
	 * with no row behind it) - a fallback session is created at {@code defaultEntryScreenId}
	 * instead, so the interaction isn't silently dropped. That default is the one remaining
	 * per-flow-route piece of this method: it's resolved from the URL path Meta actually called
	 * (see WhatsAppFlowController / FlowRegistry), since Preview gives no other signal. Same
	 * fallback-session precedent as Flow-Service's FlowSessionService.recordStep().
	 */
	@Transactional
	public ScreenResponse init(String flowToken, String waId, String defaultEntryScreenId) {
		Instant now = Instant.now();
		Optional<FlowSession> existing = flowSessionRepository.findById(flowToken);

		FlowSession session;
		FlowNode entryNode;
		if (existing.isPresent()) {
			session = existing.get();
			entryNode = loadNodeById(session.getCurrentNodeId());
		} else {
			log.warn("No flow_session found for flow_token={} on INIT; creating a fallback session at {}",
					flowToken, defaultEntryScreenId);
			entryNode = loadNodeByScreenId(defaultEntryScreenId);
			session = FlowSession.builder()
					.flowToken(flowToken)
					.waId(resolveWaId(waId))
					.startedAt(now)
					.build();
		}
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
	 *
	 * <p>Same fallback-session precedent as {@link #init} and {@link #completeSession}: normally
	 * a row already exists (created by INIT, or by the trigger call before that), but WhatsApp
	 * Manager's own Preview can render a static entry screen straight from the Flow JSON with no
	 * INIT round trip at all when that screen needs no dynamic data - so the very first call we
	 * ever see for a token can be a data_exchange, not an INIT. Without this, that legitimately
	 * unseen-before token 500s with "Unknown flow session" instead of just being treated as
	 * starting fresh from whichever screen it says it's on.
	 */
	@Transactional
	public ScreenResponse dataExchange(String flowToken, String screenId, Map<String, Object> formData) {
		FlowNode current = loadNodeByScreenId(screenId);
		Instant now = Instant.now();

		FlowSession session = flowSessionRepository.findById(flowToken).orElseGet(() -> {
			log.warn("No flow_session found for flow_token={} on data_exchange (screen={}); creating a "
					+ "fallback session", flowToken, screenId);
			return FlowSession.builder()
					.flowToken(flowToken)
					.waId(resolveWaId(null))
					.currentNodeId(current.getNodeId())
					.status(FlowSessionStatus.OPENED)
					.startedAt(now)
					.build();
		});
		session.setLastInteractionAt(now);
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
		if (next.getActionCode() != null) {
			applySimulatedAction(next.getActionCode(), session);
		}
		session.setCurrentNodeId(next.getNodeId());
		flowSessionRepository.save(session);

		ScreenResponse response = new ScreenResponse(next.getScreenId(), session.getContext());
		recordHistory(flowToken, session.getWaId(), current, journeyEventTypeFor(screenId), formData, response,
				transition.getOptionValue());
		return response;
	}

	/**
	 * v1's two screens keep their own named event (readable journey log); every v2 screen falls
	 * back to the generic {@link HistoryActionType#DATA_EXCHANGE} instead of throwing - the
	 * history row's own {@code screenId}/{@code selectedValue} columns already say which screen
	 * and choice it was, so a named constant per v2 screen isn't worth the enum bloat.
	 */
	private HistoryActionType journeyEventTypeFor(String screenId) {
		return switch (screenId) {
			case "WELCOME_SCREEN" -> HistoryActionType.WELCOME_CONTINUE;
			case "AMB_REASON_SCREEN" -> HistoryActionType.AMB_REASON_SELECTED;
			default -> HistoryActionType.DATA_EXCHANGE;
		};
	}

	/**
	 * v2-only: a handful of nodes simulate a backend call before their data is rendered - same
	 * "small switch over a closed set of cases, not a generic rule engine" precedent
	 * chat-bot-service's WorkflowEngine.simulateAction/applyRemindWhenRule already set. Fabricated
	 * fields are merged into the session's context, so they flow into the next screen's returned
	 * {@code data} exactly like any customer-submitted field would (see amb_reminder_flow_v2.json's
	 * {@code ${data.x}} bindings on each terminal screen).
	 */
	private void applySimulatedAction(String actionCode, FlowSession session) {
		Map<String, Object> context = session.getContext();
		switch (actionCode) {
			case ACTION_GENERATE_FUND_LINK ->
					context.put("payment_link", "https://pay.hdfcbank.com/amb/" + shortId());
			case ACTION_SCHEDULE_FUNDS_REMINDER -> {
				context.put("reminder_id", "REM-" + shortId());
				context.put("reminder_date", computeReminderDate(context.get(FUNDS_TIMING_OPTION_FIELD)));
			}
			case ACTION_ROUTE_TO_EXECUTIVE -> context.put("handoff_id", "HANDOFF-" + shortId());
			case ACTION_CONVERT_SALARY_ACCOUNT -> context.put("request_id", "REQ-" + shortId());
			case ACTION_LOG_CALLBACK_REQUEST -> context.put("callback_id", "CB-" + shortId());
			default -> log.warn("Unknown action_code {} on a flow_node - no simulated side effect applied", actionCode);
		}
	}

	private String shortId() {
		return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
	}

	// Mirrors chat-bot-service's applyRemindWhenRule (OPTION_1 -> +3 days, OPTION_2 -> +7 days) -
	// same idea extended to the v2 Flow's 3 fixed timing windows.
	private String computeReminderDate(Object timingOption) {
		int days = switch (String.valueOf(timingOption)) {
			case "within_three_days" -> 3;
			case "within_seven_days" -> 7;
			case "within_fifteen_days" -> 15;
			default -> 7;
		};
		return LocalDate.now().plusDays(days).toString();
	}

	/**
	 * Handles Meta's BACK action. v1 is only 2 screens deep, so back is a static lookup
	 * ({@link FlowNode#getBackTargetNodeId()}) rather than a reverse graph walk or history
	 * replay. v2 reuses the same static-lookup mechanism at greater depth - a couple of its
	 * screens have two possible parents and just pick one fixed back target (see
	 * AMB_V2_FLOW_PLAN.md's accepted simplification) - revisit this for real backward traversal
	 * if a future flow needs per-path back behavior.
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
		// Resolved from the nfm_reply payload directly, not from whatever the session's
		// current_node_id happens to hold - correct either way (happy path or the fallback-session
		// case below, where current_node_id was never set because no INIT/data_exchange ever ran
		// for this flow_token) and it's also what current_node_id NOT NULL requires on a fresh row.
		FlowNode terminalNode = resolveTerminalNode(ambReason, rawPayload);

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

	/**
	 * v2's terminal screens each embed a literal {@code outcome_screen} field (their own screen
	 * id) in their {@code complete} payload - see amb_reminder_flow_v2.json - so resolution there
	 * is a direct, depth-independent screen_id lookup, unlike v1's single-hop amb_reason match
	 * below. Checked first and purely additive: v1's payloads never carry this field, so v1 falls
	 * straight through to the exact same logic it always has.
	 */
	private FlowNode resolveTerminalNode(String ambReason, Map<String, Object> rawPayload) {
		Object outcomeScreen = rawPayload != null ? rawPayload.get("outcome_screen") : null;
		if (outcomeScreen != null) {
			return loadNodeByScreenId(String.valueOf(outcomeScreen));
		}
		return resolveTerminalNodeForAmbReason(ambReason);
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
	 * option_value - each data_exchange call only ever submits one meaningful field (v1's
	 * amb_reason; v2's per-screen fields like cash_flow_option/churn_reason_option/etc.), and
	 * this doesn't care which field name it came from, only that some submitted value matches.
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
