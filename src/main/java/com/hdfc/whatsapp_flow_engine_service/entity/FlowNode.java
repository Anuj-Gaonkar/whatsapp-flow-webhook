package com.hdfc.whatsapp_flow_engine_service.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * One row per WhatsApp Flow screen. {@code node_id} is manually assigned and gapped by 10
 * (100, 110, 200, ...), same convention as chat-bot-service's {@code workflow_node} - leaves
 * room to insert a screen later without renumbering.
 */
@Entity
@Table(name = "flow_node")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class FlowNode {

	@Id
	@Column(name = "node_id")
	private Long nodeId;

	// Discriminator, not read anywhere yet - only one flow exists today ("AMB_REMINDER"). Lets
	// a second Flow share these tables later without a schema change.
	@Column(name = "flow_code", nullable = false, length = 50)
	private String flowCode;

	// The WhatsApp Flow's own screen id (matches "id" in amb_reminder_flow.json's screens
	// array, e.g. "AMB_REASON_SCREEN") - the natural lookup key for every INIT/data_exchange/
	// BACK call, since that's the identifier Meta actually sends us.
	@Column(name = "screen_id", nullable = false, unique = true, length = 100)
	private String screenId;

	@Enumerated(EnumType.STRING)
	@Column(name = "node_type", nullable = false, length = 20)
	private NodeType nodeType;

	// Null on the entry screen (nothing to go back to). Set for every other screen - a static
	// target rather than a reverse graph walk or history replay, since this flow is only 2
	// levels deep. Revisit if a deeper flow needs real backward traversal.
	@Column(name = "back_target_node_id")
	private Long backTargetNodeId;

	// Null on every v1 node. Set on a handful of v2 nodes that simulate a backend call before
	// their data is rendered (e.g. GENERATE_FUND_LINK, SCHEDULE_FUNDS_REMINDER) - matches
	// chat-bot-service's workflow_node.node_type=ACTION concept, but modeled as a marker on the
	// SCREEN/TERMINAL node it feeds rather than its own node/NodeType, since it's never its own
	// screen - see FlowEngine.applySimulatedAction.
	@Column(name = "action_code", length = 50)
	private String actionCode;
}
