package com.hdfc.whatsapp_flow_engine_service.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Append-only audit log - one row per Meta call for a {@link FlowSession}. This is the "node
 * access history" the service exists to provide: {@code GET /api/flow-sessions/{flowToken}
 * /history} reads this table back in {@code occurred_at} order. Deliberately separate from the
 * mutable {@code flow_session} row, same reasoning as chat-bot-service's
 * {@code workflow_session_event}.
 */
@Entity
@Table(name = "flow_node_history")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class FlowNodeHistory {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	@Column(name = "id")
	private Long id;

	@Column(name = "flow_token", nullable = false, length = 64)
	private String flowToken;

	// Denormalized from FlowSession.waId - kept alongside flow_token so a journey report never
	// needs a join back to flow_session just to know which customer a row belongs to.
	@Column(name = "customer_id", nullable = false, length = 32)
	private String customerId;

	@Column(name = "node_id", nullable = false)
	private Long nodeId;

	// Denormalized from FlowNode.screenId - kept alongside node_id so a history read never
	// needs a join just to show which screen a row was for.
	@Column(name = "screen_id", nullable = false, length = 100)
	private String screenId;

	@Enumerated(EnumType.STRING)
	@Column(name = "action_type", nullable = false, length = 20)
	private HistoryActionType actionType;

	// The one meaningful choice a row records, promoted to its own column so a journey report
	// can filter/group on it without parsing response_data's jsonb - e.g. "fund_now" for an
	// AMB_REASON_SELECTED row. Null for INIT/WELCOME_CONTINUE/BACK/COMPLETED, which carry no
	// single chosen value.
	@Column(name = "selected_value", length = 100)
	private String selectedValue;

	// What Meta sent us for this call (decrypted data_exchange payload, or null for INIT/COMPLETED).
	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "request_data", columnDefinition = "jsonb")
	private Map<String, Object> requestData;

	// What we told the client to render next ({screen, data}), or the ping health response.
	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "response_data", columnDefinition = "jsonb")
	private Map<String, Object> responseData;

	@Column(name = "occurred_at", nullable = false)
	private Instant occurredAt;
}
