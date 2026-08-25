package com.hdfc.whatsapp_flow_engine_service.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * One row = one possible move: {@code from_node_id} -> {@code to_node_id}, chosen by matching
 * a {@code data_exchange} payload field against {@code option_value}.
 */
@Entity
@Table(name = "flow_transition")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class FlowTransition {

	// Plain auto-increment - transitions aren't inserted "between" other transitions the way
	// nodes are, same reasoning as chat-bot-service's workflow_transition.
	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	@Column(name = "transition_id")
	private Long transitionId;

	@Column(name = "from_node_id", nullable = false)
	private Long fromNodeId;

	// Null when a node has exactly one, unconditional outgoing edge (e.g. WELCOME_SCREEN's
	// Continue button, whose data_exchange payload carries no distinguishing field) - the
	// engine takes that edge regardless of payload. Set to the WhatsApp form field's value
	// (e.g. "fund_now", matching amb_reminder_flow.json's list-item ids) when a node offers
	// more than one option and the submitted payload has to be matched against it.
	@Column(name = "option_value", length = 100)
	private String optionValue;

	@Column(name = "option_label")
	private String optionLabel;

	@Column(name = "to_node_id", nullable = false)
	private Long toNodeId;

	@Column(name = "display_order", nullable = false)
	private Integer displayOrder;
}
