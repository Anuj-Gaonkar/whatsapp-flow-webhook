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
 * Exercises {@link FlowEngine} against the seeded v3 graph - the same journey/branching as v2,
 * but each ack-screen-then-NavigationList-menu pair merged into one RadioButtonsGroup form
 * screen (see amb_reminder_flow_v3.json). Mirrors {@link FlowEngineV2Test} test-for-test, minus
 * the separate ack-screen dataExchange hop each branch no longer has. Same no-mocking convention
 * as {@link FlowEngineTest} (v1) and {@link FlowEngineV2Test}, which this deliberately does not
 * touch or duplicate.
 */
@SpringBootTest
class FlowEngineV3Test {

	@Autowired
	private FlowEngine engine;

	@Autowired
	private FlowSessionRepository flowSessionRepository;

	private String newFlowToken() {
		return "TEST-V3-" + UUID.randomUUID();
	}

	private ScreenResponse enterMenu(String flowToken) {
		engine.init(flowToken, "919999999999", "PRO_WELCOME_SCREEN");
		return engine.dataExchange(flowToken, "PRO_WELCOME_SCREEN", Map.of());
	}

	@Test
	void initEntersAtProWelcomeScreen() {
		String flowToken = newFlowToken();
		ScreenResponse response = engine.init(flowToken, "919999999999", "PRO_WELCOME_SCREEN");
		assertEquals("PRO_WELCOME_SCREEN", response.screen());
	}

	@Test
	void continuingFromWelcomeGoesToTheAmbMenu() {
		String flowToken = newFlowToken();
		ScreenResponse response = enterMenu(flowToken);
		assertEquals("PRO_AMB_MENU_SCREEN", response.screen());
	}

	@Test
	void fundNowRoutesDirectlyToATerminalScreenWithASimulatedPaymentLink() {
		String flowToken = newFlowToken();
		enterMenu(flowToken);

		ScreenResponse response = engine.dataExchange(flowToken, "PRO_AMB_MENU_SCREEN",
				Map.of("amb_menu_option", "fund_now"));

		assertEquals("PRO_FUND_NOW_SCREEN", response.screen());
		assertNotNull(response.data().get("payment_link"), "GENERATE_FUND_LINK should fabricate a payment_link");
		assertTrue(String.valueOf(response.data().get("payment_link")).startsWith("https://"));
	}

	@Test
	void fundsShortlyGoesDirectlyToTimingThenAReminderWithComputedDate() {
		// No separate ack-screen hop here (unlike v2's FULL_FUNDS_SHORTLY_ACK_SCREEN) - the ack
		// copy is merged into PRO_FUNDS_TIMING_SCREEN itself, reached directly from the menu.
		String flowToken = newFlowToken();
		enterMenu(flowToken);

		ScreenResponse timing = engine.dataExchange(flowToken, "PRO_AMB_MENU_SCREEN",
				Map.of("amb_menu_option", "funds_shortly"));
		assertEquals("PRO_FUNDS_TIMING_SCREEN", timing.screen());

		ScreenResponse response = engine.dataExchange(flowToken, "PRO_FUNDS_TIMING_SCREEN",
				Map.of("funds_timing_option", "within_seven_days"));

		assertEquals("PRO_FUNDS_REMINDER_SET_SCREEN", response.screen());
		assertEquals(LocalDate.now().plusDays(7).toString(), response.data().get("reminder_date"));
		assertNotNull(response.data().get("reminder_id"));
	}

	@Test
	void cashFlowRemindMeLaterSharesTheSameTimingScreen() {
		String flowToken = newFlowToken();
		enterMenu(flowToken);

		ScreenResponse menu = engine.dataExchange(flowToken, "PRO_AMB_MENU_SCREEN",
				Map.of("amb_menu_option", "cash_flow_constraint"));
		assertEquals("PRO_CASH_FLOW_MENU_SCREEN", menu.screen());

		ScreenResponse timing = engine.dataExchange(flowToken, "PRO_CASH_FLOW_MENU_SCREEN",
				Map.of("cash_flow_option", "remind_me_later"));
		assertEquals("PRO_FUNDS_TIMING_SCREEN", timing.screen());

		ScreenResponse response = engine.dataExchange(flowToken, "PRO_FUNDS_TIMING_SCREEN",
				Map.of("funds_timing_option", "within_three_days"));
		assertEquals("PRO_FUNDS_REMINDER_SET_SCREEN", response.screen());
		assertEquals(LocalDate.now().plusDays(3).toString(), response.data().get("reminder_date"));
	}

	@Test
	void cashFlowSpeakToExecutiveAndUnderstandChargesReachTheirOwnTerminalScreens() {
		String flowToken1 = newFlowToken();
		enterMenu(flowToken1);
		engine.dataExchange(flowToken1, "PRO_AMB_MENU_SCREEN", Map.of("amb_menu_option", "cash_flow_constraint"));
		ScreenResponse executive = engine.dataExchange(flowToken1, "PRO_CASH_FLOW_MENU_SCREEN",
				Map.of("cash_flow_option", "speak_to_executive"));
		assertEquals("PRO_EXECUTIVE_HANDOFF_SCREEN", executive.screen());
		assertNotNull(executive.data().get("handoff_id"));

		String flowToken2 = newFlowToken();
		enterMenu(flowToken2);
		engine.dataExchange(flowToken2, "PRO_AMB_MENU_SCREEN", Map.of("amb_menu_option", "cash_flow_constraint"));
		ScreenResponse charges = engine.dataExchange(flowToken2, "PRO_CASH_FLOW_MENU_SCREEN",
				Map.of("cash_flow_option", "understand_charges"));
		assertEquals("PRO_CHARGES_INFO_SCREEN", charges.screen());
	}

	@Test
	void unawareBranchesTwoOptionsToTheSameRedirectAndOneToAccountUpgrade() {
		String flowToken1 = newFlowToken();
		enterMenu(flowToken1);
		engine.dataExchange(flowToken1, "PRO_AMB_MENU_SCREEN", Map.of("amb_menu_option", "unaware_requirement"));
		ScreenResponse charges = engine.dataExchange(flowToken1, "PRO_INFO_MENU_SCREEN",
				Map.of("info_option", "amb_charges"));
		assertEquals("PRO_INFO_REDIRECT_SCREEN", charges.screen());

		String flowToken2 = newFlowToken();
		enterMenu(flowToken2);
		engine.dataExchange(flowToken2, "PRO_AMB_MENU_SCREEN", Map.of("amb_menu_option", "unaware_requirement"));
		ScreenResponse easyWays = engine.dataExchange(flowToken2, "PRO_INFO_MENU_SCREEN",
				Map.of("info_option", "easy_ways_to_maintain_balance"));
		assertEquals("PRO_INFO_REDIRECT_SCREEN", easyWays.screen());

		String flowToken3 = newFlowToken();
		enterMenu(flowToken3);
		engine.dataExchange(flowToken3, "PRO_AMB_MENU_SCREEN", Map.of("amb_menu_option", "unaware_requirement"));
		ScreenResponse upgrade = engine.dataExchange(flowToken3, "PRO_INFO_MENU_SCREEN",
				Map.of("info_option", "upgrade_benefits"));
		assertEquals("PRO_ACCOUNT_UPGRADE_SCREEN", upgrade.screen());
	}

	@Test
	void churnSalaryMovedRoutesToSalaryOfferWithASimulatedRequestId() {
		String flowToken = newFlowToken();
		enterMenu(flowToken);
		engine.dataExchange(flowToken, "PRO_AMB_MENU_SCREEN", Map.of("amb_menu_option", "inactive_account"));

		ScreenResponse response = engine.dataExchange(flowToken, "PRO_CHURN_REASON_SCREEN",
				Map.of("churn_reason_option", "salary_moved"));

		assertEquals("PRO_SALARY_OFFER_SCREEN", response.screen());
		assertNotNull(response.data().get("request_id"));
	}

	@Test
	void churnServiceConcernAndOtherBothShareTheSameCallbackConfirmAndLoggedScreens() {
		String flowToken1 = newFlowToken();
		enterMenu(flowToken1);
		engine.dataExchange(flowToken1, "PRO_AMB_MENU_SCREEN", Map.of("amb_menu_option", "inactive_account"));
		ScreenResponse confirm1 = engine.dataExchange(flowToken1, "PRO_CHURN_REASON_SCREEN",
				Map.of("churn_reason_option", "service_concern"));
		assertEquals("PRO_CALLBACK_CONFIRM_SCREEN", confirm1.screen());
		ScreenResponse logged1 = engine.dataExchange(flowToken1, "PRO_CALLBACK_CONFIRM_SCREEN", Map.of());
		assertEquals("PRO_CALLBACK_LOGGED_SCREEN", logged1.screen());
		assertNotNull(logged1.data().get("callback_id"));

		String flowToken2 = newFlowToken();
		enterMenu(flowToken2);
		engine.dataExchange(flowToken2, "PRO_AMB_MENU_SCREEN", Map.of("amb_menu_option", "inactive_account"));
		ScreenResponse otherReason = engine.dataExchange(flowToken2, "PRO_CHURN_REASON_SCREEN",
				Map.of("churn_reason_option", "other"));
		assertEquals("PRO_OTHER_REASON_SCREEN", otherReason.screen());
		ScreenResponse confirm2 = engine.dataExchange(flowToken2, "PRO_OTHER_REASON_SCREEN",
				Map.of("other_reason", "Just switched banks"));
		assertEquals("PRO_CALLBACK_CONFIRM_SCREEN", confirm2.screen());
		ScreenResponse logged2 = engine.dataExchange(flowToken2, "PRO_CALLBACK_CONFIRM_SCREEN", Map.of());
		assertEquals("PRO_CALLBACK_LOGGED_SCREEN", logged2.screen());
	}

	@Test
	void completeSessionResolvesDirectlyFromTheLiteralOutcomeScreenField() {
		String flowToken = newFlowToken();
		enterMenu(flowToken);
		engine.dataExchange(flowToken, "PRO_AMB_MENU_SCREEN", Map.of("amb_menu_option", "inactive_account"));
		engine.dataExchange(flowToken, "PRO_CHURN_REASON_SCREEN", Map.of("churn_reason_option", "better_offer_elsewhere"));

		// v1's amb_reason-keyed fallback would never resolve "better_offer_elsewhere" (it isn't
		// a v1 AMB_REASON_SCREEN option at all) - proving this only works via outcome_screen.
		engine.completeSession(flowToken, "919999999999", "better_offer_elsewhere",
				Map.of("outcome_screen", "PRO_RETENTION_APPEAL_SCREEN"));

		assertEquals(FlowSessionStatus.COMPLETED, flowSessionRepository.findById(flowToken).orElseThrow().getStatus());
	}
}
