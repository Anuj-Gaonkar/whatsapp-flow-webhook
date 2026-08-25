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
 * Seeds the AMB Reminder Flow's graph exactly once. Idempotent - skips entirely if any
 * {@code flow_node} row already exists, so it's safe to run on every startup, same convention
 * as chat-bot-service's {@code WorkflowSeeder}.
 *
 * <p>Matches {@code src/main/resources/flows/amb_reminder_flow.json} 1:1: {@code WELCOME_SCREEN}
 * -> {@code AMB_REASON_SCREEN} (5 options) -> one of 5 terminal screens. Node ids are gapped by
 * 10 (100, 110, 200, 210, ...) - same convention as chat-bot-service's {@code workflow_node} -
 * to leave room for a later insert without renumbering.
 */
@Component
@RequiredArgsConstructor
public class FlowSeeder implements ApplicationRunner {

	private static final String FLOW_CODE = "AMB_REMINDER";

	private final FlowNodeRepository flowNodeRepository;
	private final FlowTransitionRepository flowTransitionRepository;

	@Override
	@Transactional
	public void run(ApplicationArguments args) {
		if (flowNodeRepository.count() > 0) {
			return;
		}

		seedNodes();
		seedTransitions();
	}

	private void seedNodes() {
		List<FlowNode> nodes = new ArrayList<>();

		nodes.add(node(100L, "WELCOME_SCREEN", NodeType.SCREEN, null));
		nodes.add(node(110L, "AMB_REASON_SCREEN", NodeType.SCREEN, 100L));

		nodes.add(node(200L, "FUND_NOW_SCREEN", NodeType.TERMINAL, 110L));
		nodes.add(node(210L, "FUNDS_SHORTLY_SCREEN", NodeType.TERMINAL, 110L));
		nodes.add(node(220L, "CASH_FLOW_SCREEN", NodeType.TERMINAL, 110L));
		nodes.add(node(230L, "UNAWARE_SCREEN", NodeType.TERMINAL, 110L));
		nodes.add(node(240L, "INACTIVE_SCREEN", NodeType.TERMINAL, 110L));

		flowNodeRepository.saveAll(nodes);
	}

	private FlowNode node(Long nodeId, String screenId, NodeType nodeType, Long backTargetNodeId) {
		return FlowNode.builder()
				.nodeId(nodeId)
				.flowCode(FLOW_CODE)
				.screenId(screenId)
				.nodeType(nodeType)
				.backTargetNodeId(backTargetNodeId)
				.build();
	}

	private void seedTransitions() {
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
