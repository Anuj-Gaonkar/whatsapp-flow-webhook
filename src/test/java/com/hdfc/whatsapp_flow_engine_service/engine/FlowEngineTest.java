package com.hdfc.whatsapp_flow_engine_service.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.hdfc.whatsapp_flow_engine_service.entity.FlowSession;
import com.hdfc.whatsapp_flow_engine_service.entity.FlowSessionStatus;
import com.hdfc.whatsapp_flow_engine_service.entity.HistoryActionType;
import com.hdfc.whatsapp_flow_engine_service.repository.FlowNodeHistoryRepository;
import com.hdfc.whatsapp_flow_engine_service.repository.FlowNodeRepository;
import com.hdfc.whatsapp_flow_engine_service.repository.FlowSessionRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Exercises {@link FlowEngine} against the seeded AMB Reminder Flow graph - runs against the
 * same shared dev Postgres as the app (own "flow_engine" schema, seeder is idempotent), same
 * no-mocking convention as chat-bot-service's WorkflowEngineTest.
 */
@SpringBootTest
class FlowEngineTest {

	@Autowired
	private FlowEngine engine;

	@Autowired
	private FlowSessionRepository flowSessionRepository;

	@Autowired
	private FlowNodeHistoryRepository flowNodeHistoryRepository;

	@Autowired
	private FlowNodeRepository flowNodeRepository;

	private String newFlowToken() {
		return "TEST-" + UUID.randomUUID();
	}

	@Test
	void initTrustsAnExistingSessionsCurrentNodeOverTheDefaultEntryScreen() {
		// Mirrors what FlowMessageSenderService.send() does at trigger time: it pre-creates the
		// flow_session row with current_node_id already pointing at the correct entry node,
		// before Meta ever calls INIT. init() must trust that over whatever default entry screen
		// this call happens to be passed (which only reflects which route/path Meta called back
		// on) - this is the fix that lets one physical webhook route correctly serve any number
		// of flows for all real, trigger-originated traffic.
		String flowToken = newFlowToken();
		Long ambReasonNodeId = flowNodeRepository.findByScreenId("AMB_REASON_SCREEN").orElseThrow().getNodeId();
		Instant now = Instant.now();
		flowSessionRepository.save(FlowSession.builder()
				.flowToken(flowToken)
				.waId("919999999999")
				.currentNodeId(ambReasonNodeId)
				.status(FlowSessionStatus.OPENED)
				.startedAt(now)
				.lastInteractionAt(now)
				.build());

		ScreenResponse response = engine.init(flowToken, "919999999999", "WELCOME_SCREEN");

		assertEquals("AMB_REASON_SCREEN", response.screen(),
				"the pre-existing session row's current_node_id must win over the route-provided default");
		assertEquals(FlowSessionStatus.IN_PROGRESS, flowSessionRepository.findById(flowToken).orElseThrow().getStatus());
	}

	@Test
	void initEntersAtWelcomeScreenAndCreatesAnInProgressSession() {
		String flowToken = newFlowToken();

		ScreenResponse response = engine.init(flowToken, "919999999999", "WELCOME_SCREEN");

		assertEquals("WELCOME_SCREEN", response.screen());
		assertEquals(FlowSessionStatus.IN_PROGRESS, flowSessionRepository.findById(flowToken).orElseThrow().getStatus());
		assertEquals(1, flowNodeHistoryRepository.findByFlowTokenOrderByOccurredAtAsc(flowToken).size());
		assertEquals(HistoryActionType.INIT,
				flowNodeHistoryRepository.findByFlowTokenOrderByOccurredAtAsc(flowToken).get(0).getActionType());
	}

	@Test
	void initWithNoWaIdStillCreatesAFallbackSessionInsteadOfViolatingTheNotNullConstraint() {
		// Mirrors WhatsApp Manager's own Flow Builder "Preview" tool: it calls INIT directly with
		// a synthetic flow_token and no wa_id at all (it isn't simulating a real customer) - this
		// used to throw a DataIntegrityViolationException on flow_session.wa_id NOT NULL.
		String flowToken = newFlowToken();

		ScreenResponse response = engine.init(flowToken, null, "WELCOME_SCREEN");

		assertEquals("WELCOME_SCREEN", response.screen());
		assertEquals("UNKNOWN", flowSessionRepository.findById(flowToken).orElseThrow().getWaId());
	}

	@Test
	void continuingFromWelcomeGoesToAmbReasonScreen() {
		String flowToken = newFlowToken();
		engine.init(flowToken, "919999999999", "WELCOME_SCREEN");

		ScreenResponse response = engine.dataExchange(flowToken, "WELCOME_SCREEN", Map.of());

		assertEquals("AMB_REASON_SCREEN", response.screen());
	}

	@Test
	void fundNowReasonRoutesToFundNowScreenAndMergesContext() {
		String flowToken = newFlowToken();
		engine.init(flowToken, "919999999999", "WELCOME_SCREEN");
		engine.dataExchange(flowToken, "WELCOME_SCREEN", Map.of());

		ScreenResponse response = engine.dataExchange(flowToken, "AMB_REASON_SCREEN", Map.of("amb_reason", "fund_now"));

		assertEquals("FUND_NOW_SCREEN", response.screen());
		assertEquals("fund_now", response.data().get("amb_reason"));
		assertEquals("fund_now", flowSessionRepository.findById(flowToken).orElseThrow().getContext().get("amb_reason"));
	}

	@Test
	void reInitOnAnExistingFlowTokenClearsLeftoverContextFromAPreviousPass() {
		// Mirrors WhatsApp Manager's Preview tool reusing the same flow_token across separate
		// test runs - a prior pass picking "fund_now" must not leak into a fresh restart's
		// responses (this used to happen because init() never cleared context).
		String flowToken = newFlowToken();
		engine.init(flowToken, "919999999999", "WELCOME_SCREEN");
		engine.dataExchange(flowToken, "WELCOME_SCREEN", Map.of());
		engine.dataExchange(flowToken, "AMB_REASON_SCREEN", Map.of("amb_reason", "fund_now"));

		engine.init(flowToken, "919999999999", "WELCOME_SCREEN");
		ScreenResponse response = engine.dataExchange(flowToken, "WELCOME_SCREEN", Map.of());

		assertEquals("AMB_REASON_SCREEN", response.screen());
		assertTrue(response.data().isEmpty(), "context from the previous pass must not leak into the restarted flow");
	}

	@Test
	void eachOfTheFiveReasonsRoutesToItsOwnTerminalScreen() {
		Map<String, String> reasonToScreen = Map.of(
				"fund_now", "FUND_NOW_SCREEN",
				"funds_shortly", "FUNDS_SHORTLY_SCREEN",
				"cash_flow_constraint", "CASH_FLOW_SCREEN",
				"unaware_requirement", "UNAWARE_SCREEN",
				"inactive_account", "INACTIVE_SCREEN");

		reasonToScreen.forEach((reason, expectedScreen) -> {
			String flowToken = newFlowToken();
			engine.init(flowToken, "919999999999", "WELCOME_SCREEN");
			engine.dataExchange(flowToken, "WELCOME_SCREEN", Map.of());

			ScreenResponse response = engine.dataExchange(flowToken, "AMB_REASON_SCREEN", Map.of("amb_reason", reason));

			assertEquals(expectedScreen, response.screen());
		});
	}

	@Test
	void backFromAmbReasonScreenReturnsToWelcomeScreen() {
		String flowToken = newFlowToken();
		engine.init(flowToken, "919999999999", "WELCOME_SCREEN");
		engine.dataExchange(flowToken, "WELCOME_SCREEN", Map.of());

		ScreenResponse response = engine.back(flowToken, "AMB_REASON_SCREEN");

		assertEquals("WELCOME_SCREEN", response.screen());
	}

	@Test
	void backFromWelcomeScreenIsRejectedSinceItHasNoBackTarget() {
		String flowToken = newFlowToken();
		engine.init(flowToken, "919999999999", "WELCOME_SCREEN");

		assertThrows(IllegalStateException.class, () -> engine.back(flowToken, "WELCOME_SCREEN"));
	}

	@Test
	void fullJourneyWritesOneHistoryRowPerCall() {
		String flowToken = newFlowToken();
		engine.init(flowToken, "919999999999", "WELCOME_SCREEN");
		engine.dataExchange(flowToken, "WELCOME_SCREEN", Map.of());
		engine.dataExchange(flowToken, "AMB_REASON_SCREEN", Map.of("amb_reason", "funds_shortly"));

		List<com.hdfc.whatsapp_flow_engine_service.entity.FlowNodeHistory> history =
				flowNodeHistoryRepository.findByFlowTokenOrderByOccurredAtAsc(flowToken);

		assertEquals(3, history.size());
		assertEquals(HistoryActionType.INIT, history.get(0).getActionType());
		assertEquals(HistoryActionType.WELCOME_CONTINUE, history.get(1).getActionType());
		assertEquals(HistoryActionType.AMB_REASON_SELECTED, history.get(2).getActionType());
		assertEquals("funds_shortly", history.get(2).getSelectedValue());
		assertTrue(history.get(2).getResponseData().get("screen").equals("FUNDS_SHORTLY_SCREEN"));
	}

	@Test
	void pingNeedsNoSessionAndWritesNoHistory() {
		assertEquals(Map.of("status", "active"), engine.ping());
	}

	@Test
	void historyRowsCarryCustomerIdDenormalizedFromTheSession() {
		String flowToken = newFlowToken();
		engine.init(flowToken, "919999999999", "WELCOME_SCREEN");

		assertEquals("919999999999",
				flowNodeHistoryRepository.findByFlowTokenOrderByOccurredAtAsc(flowToken).get(0).getCustomerId());
	}

	@Test
	void completeSessionMarksTheSessionCompletedAndWritesACompletedRow() {
		String flowToken = newFlowToken();
		engine.init(flowToken, "919999999999", "WELCOME_SCREEN");
		engine.dataExchange(flowToken, "WELCOME_SCREEN", Map.of());
		engine.dataExchange(flowToken, "AMB_REASON_SCREEN", Map.of("amb_reason", "fund_now"));

		engine.completeSession(flowToken, "919999999999", "fund_now", Map.of("amb_reason", "fund_now"));

		assertEquals(FlowSessionStatus.COMPLETED, flowSessionRepository.findById(flowToken).orElseThrow().getStatus());
		List<com.hdfc.whatsapp_flow_engine_service.entity.FlowNodeHistory> history =
				flowNodeHistoryRepository.findByFlowTokenOrderByOccurredAtAsc(flowToken);
		com.hdfc.whatsapp_flow_engine_service.entity.FlowNodeHistory last = history.get(history.size() - 1);
		assertEquals(HistoryActionType.COMPLETED, last.getActionType());
		assertEquals("fund_now", last.getSelectedValue());
		assertEquals("FUND_NOW_SCREEN", last.getScreenId());
	}

	@Test
	void dataExchangeWithNoPriorSessionAtAllStillWorksInsteadOfThrowingUnknownFlowSession() {
		// Mirrors what WhatsApp Manager's Preview can do: render a static entry screen straight
		// from the Flow JSON with no INIT round trip at all, so the first call we ever see for a
		// token is a data_exchange - this used to throw IllegalArgumentException("Unknown flow
		// session ...") since dataExchange() had no fallback-session handling, unlike init()/
		// completeSession().
		String flowToken = newFlowToken();

		ScreenResponse response = engine.dataExchange(flowToken, "WELCOME_SCREEN", Map.of());

		assertEquals("AMB_REASON_SCREEN", response.screen());
		FlowSessionStatus status = flowSessionRepository.findById(flowToken).orElseThrow().getStatus();
		assertEquals(FlowSessionStatus.IN_PROGRESS, status);
	}

	@Test
	void completeSessionWithNoPriorSessionAtAllStillResolvesTheCorrectTerminalScreen() {
		// No init()/dataExchange() call for this flow_token at all - exercises the fallback
		// branch where current_node_id would otherwise have no value to fall back on.
		String flowToken = newFlowToken();

		engine.completeSession(flowToken, "919999999999", "cash_flow_constraint", Map.of("amb_reason", "cash_flow_constraint"));

		assertEquals(FlowSessionStatus.COMPLETED, flowSessionRepository.findById(flowToken).orElseThrow().getStatus());
		List<com.hdfc.whatsapp_flow_engine_service.entity.FlowNodeHistory> history =
				flowNodeHistoryRepository.findByFlowTokenOrderByOccurredAtAsc(flowToken);
		assertEquals(1, history.size());
		assertEquals("CASH_FLOW_SCREEN", history.get(0).getScreenId());
	}
}
