package com.hdfc.whatsapp_flow_engine_service.seed;

import com.hdfc.whatsapp_flow_engine_service.entity.FlowNode;
import com.hdfc.whatsapp_flow_engine_service.entity.FlowTransition;
import com.hdfc.whatsapp_flow_engine_service.entity.NodeType;
import com.hdfc.whatsapp_flow_engine_service.repository.FlowNodeRepository;
import com.hdfc.whatsapp_flow_engine_service.repository.FlowTransitionRepository;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Seeds the v1, v2, and v3 AMB Reminder Flow graphs, each idempotent independently (checked by
 * {@code flow_code}, not by "does flow_node have any rows at all") - so any one of them seeds
 * correctly into a Postgres instance that already has another's rows from an earlier run. Same
 * idempotent-{@code ApplicationRunner} convention as chat-bot-service's {@code WorkflowSeeder}.
 *
 * <p>v1 matches {@code src/main/resources/flows/amb_reminder_flow.json} 1:1 - unchanged since
 * this Flow shipped. v2 matches {@code src/main/resources/flows/amb_reminder_flow_v2.json} 1:1 -
 * the full in-depth journey (see AMB_V2_FLOW_PLAN.md), reusing chat-bot-service's v2 script
 * (2026-08-10_amb_journey_v2_script_update.sql) as source material, minus its 3 nodes that
 * script no longer routes to. v3 matches {@code amb_reminder_flow_v3.json} - the same journey and
 * branching as v2, but with its 4 ack-screen-then-NavigationList-menu pairs each merged into one
 * RadioButtonsGroup form screen (WhatsApp Flow's native "screen" idiom, rather than chat-bot-
 * service's turn-by-turn MESSAGE-then-QUESTION shape) - so v3 has 4 fewer nodes/transitions than
 * v2 for the exact same set of terminal outcomes. v1 and v2 are completely untouched by v3's
 * existence.
 *
 * <p>Node ids are gapped by 10 within each flow's own disjoint range (v1: 100-240, v2:
 * 1000-1210, v3: 2000-2170) - same convention as chat-bot-service's {@code workflow_node} - to
 * leave room for a later insert without renumbering any of them.
 */
@Component
@RequiredArgsConstructor
public class FlowSeeder implements ApplicationRunner {

	private static final String FLOW_CODE_V1 = "AMB_REMINDER";
	private static final String FLOW_CODE_V2 = "AMB_REMINDER_V2";
	private static final String FLOW_CODE_V3 = "AMB_REMINDER_V3";

	private final FlowNodeRepository flowNodeRepository;
	private final FlowTransitionRepository flowTransitionRepository;

	@Override
	@Transactional
	public void run(ApplicationArguments args) {
		if (flowNodeRepository.findByScreenId("WELCOME_SCREEN").isEmpty()) {
			seedV1Nodes();
			seedV1Transitions();
		}
		if (flowNodeRepository.findByScreenId("FULL_WELCOME_SCREEN").isEmpty()) {
			seedV2Nodes();
			seedV2Transitions();
		}
		if (flowNodeRepository.findByScreenId("PRO_WELCOME_SCREEN").isEmpty()) {
			seedV3Nodes();
			seedV3Transitions();
		}
	}

	// ============================================================
	// v1 - AMB_REMINDER (unchanged)
	// ============================================================

	private void seedV1Nodes() {
		List<FlowNode> nodes = new ArrayList<>();

		nodes.add(node(100L, FLOW_CODE_V1, "WELCOME_SCREEN", NodeType.SCREEN, null, null));
		nodes.add(node(110L, FLOW_CODE_V1, "AMB_REASON_SCREEN", NodeType.SCREEN, 100L, null));

		nodes.add(node(200L, FLOW_CODE_V1, "FUND_NOW_SCREEN", NodeType.TERMINAL, 110L, null));
		nodes.add(node(210L, FLOW_CODE_V1, "FUNDS_SHORTLY_SCREEN", NodeType.TERMINAL, 110L, null));
		nodes.add(node(220L, FLOW_CODE_V1, "CASH_FLOW_SCREEN", NodeType.TERMINAL, 110L, null));
		nodes.add(node(230L, FLOW_CODE_V1, "UNAWARE_SCREEN", NodeType.TERMINAL, 110L, null));
		nodes.add(node(240L, FLOW_CODE_V1, "INACTIVE_SCREEN", NodeType.TERMINAL, 110L, null));

		flowNodeRepository.saveAll(nodes);
	}

	private void seedV1Transitions() {
		List<FlowTransition> transitions = new ArrayList<>();

		// WELCOME_SCREEN's Footer carries no distinguishing field (payload: {}) - a single
		// unconditional edge, optionValue left null.
		transitions.add(transition(100L, null, null, 110L, 1));

		// AMB_REASON_SCREEN's 5 NavigationList items - optionValue matches each item's "id" /
		// data_exchange payload value in amb_reminder_flow.json verbatim.
		transitions.add(transition(110L, "fund_now", "Fund my account now", 200L, 1));
		transitions.add(transition(110L, "funds_shortly", "I expect funds shortly", 210L, 2));
		transitions.add(transition(110L, "cash_flow_constraint", "Cash flow constraint", 220L, 3));
		transitions.add(transition(110L, "unaware_requirement", "I wasn't aware of this", 230L, 4));
		transitions.add(transition(110L, "inactive_account", "This account is inactive", 240L, 5));

		flowTransitionRepository.saveAll(transitions);
	}

	// ============================================================
	// v2 - AMB_REMINDER_V2 (full in-depth journey, see AMB_V2_FLOW_PLAN.md)
	// ============================================================

	private void seedV2Nodes() {
		List<FlowNode> nodes = new ArrayList<>();

		nodes.add(node(1000L, FLOW_CODE_V2, "FULL_WELCOME_SCREEN", NodeType.SCREEN, null, null));
		nodes.add(node(1010L, FLOW_CODE_V2, "FULL_AMB_MENU_SCREEN", NodeType.SCREEN, 1000L, null));

		// Branch 1 - fund now
		nodes.add(node(1020L, FLOW_CODE_V2, "FULL_FUND_NOW_SCREEN", NodeType.TERMINAL, 1010L, "GENERATE_FUND_LINK"));

		// Branch 2 - funds shortly (also reachable from Branch 3's "remind me later")
		nodes.add(node(1030L, FLOW_CODE_V2, "FULL_FUNDS_SHORTLY_ACK_SCREEN", NodeType.SCREEN, 1010L, null));
		nodes.add(node(1040L, FLOW_CODE_V2, "FULL_FUNDS_TIMING_SCREEN", NodeType.SCREEN, 1030L, null));
		nodes.add(node(1050L, FLOW_CODE_V2, "FULL_FUNDS_REMINDER_SET_SCREEN", NodeType.TERMINAL, 1040L,
				"SCHEDULE_FUNDS_REMINDER"));

		// Branch 3 - cash flow constraint
		nodes.add(node(1060L, FLOW_CODE_V2, "FULL_CASH_FLOW_ACK_SCREEN", NodeType.SCREEN, 1010L, null));
		nodes.add(node(1070L, FLOW_CODE_V2, "FULL_CASH_FLOW_MENU_SCREEN", NodeType.SCREEN, 1060L, null));
		nodes.add(node(1080L, FLOW_CODE_V2, "FULL_EXECUTIVE_HANDOFF_SCREEN", NodeType.TERMINAL, 1070L,
				"ROUTE_TO_EXECUTIVE"));
		nodes.add(node(1090L, FLOW_CODE_V2, "FULL_CHARGES_INFO_SCREEN", NodeType.TERMINAL, 1070L, null));

		// Branch 4 - unaware of requirement
		nodes.add(node(1100L, FLOW_CODE_V2, "FULL_UNAWARE_ACK_SCREEN", NodeType.SCREEN, 1010L, null));
		nodes.add(node(1110L, FLOW_CODE_V2, "FULL_INFO_MENU_SCREEN", NodeType.SCREEN, 1100L, null));
		nodes.add(node(1120L, FLOW_CODE_V2, "FULL_INFO_REDIRECT_SCREEN", NodeType.TERMINAL, 1110L, null));
		nodes.add(node(1130L, FLOW_CODE_V2, "FULL_ACCOUNT_UPGRADE_SCREEN", NodeType.TERMINAL, 1110L, null));

		// Branch 5 - no longer using this account (churn)
		nodes.add(node(1140L, FLOW_CODE_V2, "FULL_CHURN_ACK_SCREEN", NodeType.SCREEN, 1010L, null));
		nodes.add(node(1150L, FLOW_CODE_V2, "FULL_CHURN_REASON_SCREEN", NodeType.SCREEN, 1140L, null));
		nodes.add(node(1160L, FLOW_CODE_V2, "FULL_OTHER_REASON_SCREEN", NodeType.SCREEN, 1150L, null));
		// Reachable from both "service concern" and "other" - one fixed back target (accepted
		// simplification, see AMB_V2_FLOW_PLAN.md).
		nodes.add(node(1170L, FLOW_CODE_V2, "FULL_CALLBACK_CONFIRM_SCREEN", NodeType.SCREEN, 1150L, null));
		nodes.add(node(1180L, FLOW_CODE_V2, "FULL_CALLBACK_LOGGED_SCREEN", NodeType.TERMINAL, 1170L,
				"LOG_CALLBACK_REQUEST"));
		nodes.add(node(1190L, FLOW_CODE_V2, "FULL_SALARY_OFFER_SCREEN", NodeType.TERMINAL, 1150L,
				"CONVERT_SALARY_ACCOUNT"));
		nodes.add(node(1200L, FLOW_CODE_V2, "FULL_RETENTION_APPEAL_SCREEN", NodeType.TERMINAL, 1150L, null));
		nodes.add(node(1210L, FLOW_CODE_V2, "FULL_VISIT_BRANCH_SCREEN", NodeType.TERMINAL, 1150L, null));

		flowNodeRepository.saveAll(nodes);
	}

	private void seedV2Transitions() {
		List<FlowTransition> transitions = new ArrayList<>();

		transitions.add(transition(1000L, null, null, 1010L, 1));

		transitions.add(transition(1010L, "fund_now", "I will fund my account now", 1020L, 1));
		transitions.add(transition(1010L, "funds_shortly", "I expect funds shortly", 1030L, 2));
		transitions.add(transition(1010L, "cash_flow_constraint", "I'm facing temporary cash flow constraints", 1060L, 3));
		transitions.add(transition(1010L, "unaware_requirement", "I wasn't aware of the balance requirement", 1100L, 4));
		transitions.add(transition(1010L, "inactive_account", "I no longer actively use this account", 1140L, 5));

		transitions.add(transition(1030L, null, null, 1040L, 1));
		transitions.add(transition(1040L, "within_three_days", "Within 3 days", 1050L, 1));
		transitions.add(transition(1040L, "within_seven_days", "Within 7 days", 1050L, 2));
		transitions.add(transition(1040L, "within_fifteen_days", "Within 15 days", 1050L, 3));

		transitions.add(transition(1060L, null, null, 1070L, 1));
		// Direct to FULL_FUNDS_TIMING_SCREEN, skipping the funds-shortly ack - matches
		// chat-bot-service's 410 OPTION_1 "Remind me later" -> 310 FUNDS_TIMING directly.
		transitions.add(transition(1070L, "remind_me_later", "Remind me later", 1040L, 1));
		transitions.add(transition(1070L, "speak_to_executive", "Speak to an executive", 1080L, 2));
		transitions.add(transition(1070L, "understand_charges", "Understand applicable charges", 1090L, 3));

		transitions.add(transition(1100L, null, null, 1110L, 1));
		transitions.add(transition(1110L, "amb_charges", "AMB charges", 1120L, 1));
		transitions.add(transition(1110L, "easy_ways_to_maintain_balance", "Easy ways to maintain balance", 1120L, 2));
		transitions.add(transition(1110L, "upgrade_benefits", "Upgrade benefits", 1130L, 3));

		transitions.add(transition(1140L, null, null, 1150L, 1));
		transitions.add(transition(1150L, "salary_moved", "Salary moved elsewhere", 1190L, 1));
		transitions.add(transition(1150L, "better_offer_elsewhere", "Better offer elsewhere", 1200L, 2));
		transitions.add(transition(1150L, "account_no_longer_needed", "Account no longer needed", 1210L, 3));
		transitions.add(transition(1150L, "service_concern", "Service concern", 1170L, 4));
		transitions.add(transition(1150L, "other", "Other (please specify)", 1160L, 5));
		transitions.add(transition(1160L, null, null, 1170L, 1));
		transitions.add(transition(1170L, null, null, 1180L, 1));

		flowTransitionRepository.saveAll(transitions);
	}

	// ============================================================
	// v3 - AMB_REMINDER_V3 (v2's journey, redesigned for the Flow medium - RadioButtonsGroup
	// form screens instead of ack-then-NavigationList pairs; see amb_reminder_flow_v3.json)
	// ============================================================

	private void seedV3Nodes() {
		List<FlowNode> nodes = new ArrayList<>();

		nodes.add(node(2000L, FLOW_CODE_V3, "PRO_WELCOME_SCREEN", NodeType.SCREEN, null, null));
		nodes.add(node(2010L, FLOW_CODE_V3, "PRO_AMB_MENU_SCREEN", NodeType.SCREEN, 2000L, null));

		// Branch 1 - fund now
		nodes.add(node(2020L, FLOW_CODE_V3, "PRO_FUND_NOW_SCREEN", NodeType.TERMINAL, 2010L, "GENERATE_FUND_LINK"));

		// Branch 2 - funds shortly. No separate ack node here (unlike v2's 1030/1040 pair) - the
		// ack copy is merged straight into this screen's own body text in the JSON, so the menu
		// is reached directly from FULL_AMB_MENU_SCREEN's equivalent.
		nodes.add(node(2030L, FLOW_CODE_V3, "PRO_FUNDS_TIMING_SCREEN", NodeType.SCREEN, 2010L, null));
		nodes.add(node(2040L, FLOW_CODE_V3, "PRO_FUNDS_REMINDER_SET_SCREEN", NodeType.TERMINAL, 2030L,
				"SCHEDULE_FUNDS_REMINDER"));

		// Branch 3 - cash flow constraint (same no-separate-ack merge as Branch 2)
		nodes.add(node(2050L, FLOW_CODE_V3, "PRO_CASH_FLOW_MENU_SCREEN", NodeType.SCREEN, 2010L, null));
		nodes.add(node(2060L, FLOW_CODE_V3, "PRO_EXECUTIVE_HANDOFF_SCREEN", NodeType.TERMINAL, 2050L,
				"ROUTE_TO_EXECUTIVE"));
		nodes.add(node(2070L, FLOW_CODE_V3, "PRO_CHARGES_INFO_SCREEN", NodeType.TERMINAL, 2050L, null));

		// Branch 4 - unaware of requirement (same merge)
		nodes.add(node(2080L, FLOW_CODE_V3, "PRO_INFO_MENU_SCREEN", NodeType.SCREEN, 2010L, null));
		nodes.add(node(2090L, FLOW_CODE_V3, "PRO_INFO_REDIRECT_SCREEN", NodeType.TERMINAL, 2080L, null));
		nodes.add(node(2100L, FLOW_CODE_V3, "PRO_ACCOUNT_UPGRADE_SCREEN", NodeType.TERMINAL, 2080L, null));

		// Branch 5 - no longer using this account (churn) (same merge)
		nodes.add(node(2110L, FLOW_CODE_V3, "PRO_CHURN_REASON_SCREEN", NodeType.SCREEN, 2010L, null));
		nodes.add(node(2120L, FLOW_CODE_V3, "PRO_OTHER_REASON_SCREEN", NodeType.SCREEN, 2110L, null));
		// Reachable from both "service concern" and "other" - one fixed back target, same
		// accepted simplification v2 already made.
		nodes.add(node(2130L, FLOW_CODE_V3, "PRO_CALLBACK_CONFIRM_SCREEN", NodeType.SCREEN, 2110L, null));
		nodes.add(node(2140L, FLOW_CODE_V3, "PRO_CALLBACK_LOGGED_SCREEN", NodeType.TERMINAL, 2130L,
				"LOG_CALLBACK_REQUEST"));
		nodes.add(node(2150L, FLOW_CODE_V3, "PRO_SALARY_OFFER_SCREEN", NodeType.TERMINAL, 2110L,
				"CONVERT_SALARY_ACCOUNT"));
		nodes.add(node(2160L, FLOW_CODE_V3, "PRO_RETENTION_APPEAL_SCREEN", NodeType.TERMINAL, 2110L, null));
		nodes.add(node(2170L, FLOW_CODE_V3, "PRO_VISIT_BRANCH_SCREEN", NodeType.TERMINAL, 2110L, null));

		flowNodeRepository.saveAll(nodes);
	}

	private void seedV3Transitions() {
		List<FlowTransition> transitions = new ArrayList<>();

		transitions.add(transition(2000L, null, null, 2010L, 1));

		// Straight into each branch's (merged) menu screen - no unconditional ack-hop transition
		// needed, unlike v2's 1010->1030/1060/1100/1140 followed by a separate null-optionValue
		// hop into the actual menu.
		transitions.add(transition(2010L, "fund_now", "I'll fund my account now", 2020L, 1));
		transitions.add(transition(2010L, "funds_shortly", "I expect funds shortly", 2030L, 2));
		transitions.add(transition(2010L, "cash_flow_constraint", "I'm facing a cash flow issue", 2050L, 3));
		transitions.add(transition(2010L, "unaware_requirement", "I wasn't aware of this", 2080L, 4));
		transitions.add(transition(2010L, "inactive_account", "This account is inactive", 2110L, 5));

		transitions.add(transition(2030L, "within_three_days", "Within 3 days", 2040L, 1));
		transitions.add(transition(2030L, "within_seven_days", "Within 7 days", 2040L, 2));
		transitions.add(transition(2030L, "within_fifteen_days", "Within 15 days", 2040L, 3));

		// Direct to PRO_FUNDS_TIMING_SCREEN, matching v2's "remind me later" shortcut.
		transitions.add(transition(2050L, "remind_me_later", "Remind me later", 2030L, 1));
		transitions.add(transition(2050L, "speak_to_executive", "Speak to an executive", 2060L, 2));
		transitions.add(transition(2050L, "understand_charges", "Understand applicable charges", 2070L, 3));

		transitions.add(transition(2080L, "amb_charges", "AMB charges", 2090L, 1));
		transitions.add(transition(2080L, "easy_ways_to_maintain_balance", "Easy ways to maintain balance", 2090L, 2));
		transitions.add(transition(2080L, "upgrade_benefits", "Upgrade benefits", 2100L, 3));

		transitions.add(transition(2110L, "salary_moved", "Salary moved elsewhere", 2150L, 1));
		transitions.add(transition(2110L, "better_offer_elsewhere", "Better offer elsewhere", 2160L, 2));
		transitions.add(transition(2110L, "account_no_longer_needed", "Account no longer needed", 2170L, 3));
		transitions.add(transition(2110L, "service_concern", "Service concern", 2130L, 4));
		transitions.add(transition(2110L, "other", "Other (please specify)", 2120L, 5));
		transitions.add(transition(2120L, null, null, 2130L, 1));
		transitions.add(transition(2130L, null, null, 2140L, 1));

		flowTransitionRepository.saveAll(transitions);
	}

	// ============================================================
	// shared helpers
	// ============================================================

	private FlowNode node(Long nodeId, String flowCode, String screenId, NodeType nodeType, Long backTargetNodeId,
			String actionCode) {
		return FlowNode.builder()
				.nodeId(nodeId)
				.flowCode(flowCode)
				.screenId(screenId)
				.nodeType(nodeType)
				.backTargetNodeId(backTargetNodeId)
				.actionCode(actionCode)
				.build();
	}

	private FlowTransition transition(Long fromNodeId, String optionValue, String optionLabel,
			Long toNodeId, int displayOrder) {
		return FlowTransition.builder()
				.fromNodeId(fromNodeId)
				.optionValue(optionValue)
				.optionLabel(optionLabel)
				.toNodeId(toNodeId)
				.displayOrder(displayOrder)
				.build();
	}
}
