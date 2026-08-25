package com.hdfc.whatsapp_flow_engine_service.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.hdfc.whatsapp_flow_engine_service.entity.FlowSessionStatus;
import com.hdfc.whatsapp_flow_engine_service.repository.FlowSessionRepository;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Exercises {@link FlowEngine} against the seeded v2 ("full in-depth journey") graph - see
 * AMB_V2_FLOW_PLAN.md and amb_reminder_flow_v2.json. Same no-mocking convention as
 * {@link FlowEngineTest} (v1), which this deliberately does not touch or duplicate.
 */
@SpringBootTest
class FlowEngineV2Test {

	@Autowired
	private FlowEngine engine;

	private String newFlowToken() {
		return "TEST-V2-" + UUID.randomUUID();
	}

	private ScreenResponse enterMenu(String flowToken) {
		engine.init(flowToken, "919999999999", "FULL_WELCOME_SCREEN");
		return engine.dataExchange(flowToken, "FULL_WELCOME_SCREEN", Map.of());
	}

	@Test
	void initEntersAtFullWelcomeScreen() {
		String flowToken = newFlowToken();
		ScreenResponse response = engine.init(flowToken, "919999999999", "FULL_WELCOME_SCREEN");
		assertEquals("FULL_WELCOME_SCREEN", response.screen());
	}

	@Test
	void continuingFromWelcomeGoesToTheAmbMenu() {
		String flowToken = newFlowToken();
		ScreenResponse response = enterMenu(flowToken);
		assertEquals("FULL_AMB_MENU_SCREEN", response.screen());
	}

	@Test
	void fundNowRoutesDirectlyToATerminalScreenWithASimulatedPaymentLink() {
		String flowToken = newFlowToken();
		enterMenu(flowToken);

		ScreenResponse response = engine.dataExchange(flowToken, "FULL_AMB_MENU_SCREEN",
				Map.of("amb_menu_option", "fund_now"));

		assertEquals("FULL_FUND_NOW_SCREEN", response.screen());
		assertNotNull(response.data().get("payment_link"), "GENERATE_FUND_LINK should fabricate a payment_link");
		assertTrue(String.valueOf(response.data().get("payment_link")).startsWith("https://"));
	}

	@Test
	void fundsShortlyGoesThroughAnAckScreenThenTimingThenAReminderWithComputedDate() {
		String flowToken = newFlowToken();
		enterMenu(flowToken);

		ScreenResponse ack = engine.dataExchange(flowToken, "FULL_AMB_MENU_SCREEN",
				Map.of("amb_menu_option", "funds_shortly"));
		assertEquals("FULL_FUNDS_SHORTLY_ACK_SCREEN", ack.screen());

		ScreenResponse timing = engine.dataExchange(flowToken, "FULL_FUNDS_SHORTLY_ACK_SCREEN", Map.of());
		assertEquals("FULL_FUNDS_TIMING_SCREEN", timing.screen());

		ScreenResponse response = engine.dataExchange(flowToken, "FULL_FUNDS_TIMING_SCREEN",
				Map.of("funds_timing_option", "within_seven_days"));

		assertEquals("FULL_FUNDS_REMINDER_SET_SCREEN", response.screen());
		assertEquals(LocalDate.now().plusDays(7).toString(), response.data().get("reminder_date"));
		assertNotNull(response.data().get("reminder_id"));
	}

	@Test
	void cashFlowRemindMeLaterSkipsTheFundsShortlyAckAndSharesTheSameTimingScreen() {
		String flowToken = newFlowToken();
		enterMenu(flowToken);

		ScreenResponse ack = engine.dataExchange(flowToken, "FULL_AMB_MENU_SCREEN",
				Map.of("amb_menu_option", "cash_flow_constraint"));
		assertEquals("FULL_CASH_FLOW_ACK_SCREEN", ack.screen());

		ScreenResponse menu = engine.dataExchange(flowToken, "FULL_CASH_FLOW_ACK_SCREEN", Map.of());
		assertEquals("FULL_CASH_FLOW_MENU_SCREEN", menu.screen());

		ScreenResponse timing = engine.dataExchange(flowToken, "FULL_CASH_FLOW_MENU_SCREEN",
				Map.of("cash_flow_option", "remind_me_later"));
		assertEquals("FULL_FUNDS_TIMING_SCREEN", timing.screen());

		ScreenResponse response = engine.dataExchange(flowToken, "FULL_FUNDS_TIMING_SCREEN",
				Map.of("funds_timing_option", "within_three_days"));
		assertEquals("FULL_FUNDS_REMINDER_SET_SCREEN", response.screen());
		assertEquals(LocalDate.now().plusDays(3).toString(), response.data().get("reminder_date"));
	}

	@Test
	void cashFlowSpeakToExecutiveAndUnderstandChargesReachTheirOwnTerminalScreens() {
		String flowToken1 = newFlowToken();
		enterMenu(flowToken1);
		engine.dataExchange(flowToken1, "FULL_AMB_MENU_SCREEN", Map.of("amb_menu_option", "cash_flow_constraint"));
		engine.dataExchange(flowToken1, "FULL_CASH_FLOW_ACK_SCREEN", Map.of());
		ScreenResponse executive = engine.dataExchange(flowToken1, "FULL_CASH_FLOW_MENU_SCREEN",
				Map.of("cash_flow_option", "speak_to_executive"));
		assertEquals("FULL_EXECUTIVE_HANDOFF_SCREEN", executive.screen());
		assertNotNull(executive.data().get("handoff_id"));

		String flowToken2 = newFlowToken();
		enterMenu(flowToken2);
		engine.dataExchange(flowToken2, "FULL_AMB_MENU_SCREEN", Map.of("amb_menu_option", "cash_flow_constraint"));
		engine.dataExchange(flowToken2, "FULL_CASH_FLOW_ACK_SCREEN", Map.of());
		ScreenResponse charges = engine.dataExchange(flowToken2, "FULL_CASH_FLOW_MENU_SCREEN",
				Map.of("cash_flow_option", "understand_charges"));
		assertEquals("FULL_CHARGES_INFO_SCREEN", charges.screen());
	}

	@Test
	void unawareBranchesTwoOptionsToTheSameRedirectAndOneToAccountUpgrade() {
		String flowToken1 = newFlowToken();
		enterMenu(flowToken1);
		engine.dataExchange(flowToken1, "FULL_AMB_MENU_SCREEN", Map.of("amb_menu_option", "unaware_requirement"));
		engine.dataExchange(flowToken1, "FULL_UNAWARE_ACK_SCREEN", Map.of());
		ScreenResponse charges = engine.dataExchange(flowToken1, "FULL_INFO_MENU_SCREEN",
				Map.of("info_option", "amb_charges"));
		assertEquals("FULL_INFO_REDIRECT_SCREEN", charges.screen());

		String flowToken2 = newFlowToken();
		enterMenu(flowToken2);
		engine.dataExchange(flowToken2, "FULL_AMB_MENU_SCREEN", Map.of("amb_menu_option", "unaware_requirement"));
		engine.dataExchange(flowToken2, "FULL_UNAWARE_ACK_SCREEN", Map.of());
		ScreenResponse easyWays = engine.dataExchange(flowToken2, "FULL_INFO_MENU_SCREEN",
				Map.of("info_option", "easy_ways_to_maintain_balance"));
		assertEquals("FULL_INFO_REDIRECT_SCREEN", easyWays.screen());

		String flowToken3 = newFlowToken();
		enterMenu(flowToken3);
		engine.dataExchange(flowToken3, "FULL_AMB_MENU_SCREEN", Map.of("amb_menu_option", "unaware_requirement"));
		engine.dataExchange(flowToken3, "FULL_UNAWARE_ACK_SCREEN", Map.of());
		ScreenResponse upgrade = engine.dataExchange(flowToken3, "FULL_INFO_MENU_SCREEN",
				Map.of("info_option", "upgrade_benefits"));
		assertEquals("FULL_ACCOUNT_UPGRADE_SCREEN", upgrade.screen());
	}

	@Test
	void churnSalaryMovedRoutesToSalaryOfferWithASimulatedRequestId() {
		String flowToken = newFlowToken();
		enterMenu(flowToken);
		engine.dataExchange(flowToken, "FULL_AMB_MENU_SCREEN", Map.of("amb_menu_option", "inactive_account"));
		engine.dataExchange(flowToken, "FULL_CHURN_ACK_SCREEN", Map.of());

		ScreenResponse response = engine.dataExchange(flowToken, "FULL_CHURN_REASON_SCREEN",
				Map.of("churn_reason_option", "salary_moved"));

		assertEquals("FULL_SALARY_OFFER_SCREEN", response.screen());
		assertNotNull(response.data().get("request_id"));
	}

	@Test
	void churnServiceConcernAndOtherBothShareTheSameCallbackConfirmAndLoggedScreens() {
		String flowToken1 = newFlowToken();
		enterMenu(flowToken1);
		engine.dataExchange(flowToken1, "FULL_AMB_MENU_SCREEN", Map.of("amb_menu_option", "inactive_account"));
		engine.dataExchange(flowToken1, "FULL_CHURN_ACK_SCREEN", Map.of());
		ScreenResponse confirm1 = engine.dataExchange(flowToken1, "FULL_CHURN_REASON_SCREEN",
				Map.of("churn_reason_option", "service_concern"));
		assertEquals("FULL_CALLBACK_CONFIRM_SCREEN", confirm1.screen());
		ScreenResponse logged1 = engine.dataExchange(flowToken1, "FULL_CALLBACK_CONFIRM_SCREEN", Map.of());
		assertEquals("FULL_CALLBACK_LOGGED_SCREEN", logged1.screen());
		assertNotNull(logged1.data().get("callback_id"));

		String flowToken2 = newFlowToken();
		enterMenu(flowToken2);
		engine.dataExchange(flowToken2, "FULL_AMB_MENU_SCREEN", Map.of("amb_menu_option", "inactive_account"));
		engine.dataExchange(flowToken2, "FULL_CHURN_ACK_SCREEN", Map.of());
		ScreenResponse otherReason = engine.dataExchange(flowToken2, "FULL_CHURN_REASON_SCREEN",
				Map.of("churn_reason_option", "other"));
		assertEquals("FULL_OTHER_REASON_SCREEN", otherReason.screen());
		ScreenResponse confirm2 = engine.dataExchange(flowToken2, "FULL_OTHER_REASON_SCREEN",
				Map.of("other_reason", "Just switched banks"));
		assertEquals("FULL_CALLBACK_CONFIRM_SCREEN", confirm2.screen());
		ScreenResponse logged2 = engine.dataExchange(flowToken2, "FULL_CALLBACK_CONFIRM_SCREEN", Map.of());
		assertEquals("FULL_CALLBACK_LOGGED_SCREEN", logged2.screen());
	}

	@Test
	void completeSessionResolvesDirectlyFromTheLiteralOutcomeScreenField() {
		String flowToken = newFlowToken();
		enterMenu(flowToken);
		engine.dataExchange(flowToken, "FULL_AMB_MENU_SCREEN", Map.of("amb_menu_option", "inactive_account"));
		engine.dataExchange(flowToken, "FULL_CHURN_ACK_SCREEN", Map.of());
		engine.dataExchange(flowToken, "FULL_CHURN_REASON_SCREEN", Map.of("churn_reason_option", "better_offer_elsewhere"));

		// v1's amb_reason-keyed fallback would never resolve "better_offer_elsewhere" (it isn't
		// a v1 AMB_REASON_SCREEN option at all) - proving this only works via outcome_screen.
		engine.completeSession(flowToken, "919999999999", "better_offer_elsewhere",
				Map.of("outcome_screen", "FULL_RETENTION_APPEAL_SCREEN"));

		assertEquals(FlowSessionStatus.COMPLETED, flowSessionRepository.findById(flowToken).orElseThrow().getStatus());
	}

	@Autowired
	private FlowSessionRepository flowSessionRepository;
}
