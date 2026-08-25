package com.hdfc.whatsapp_flow_engine_service.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * One open (or finished) WhatsApp Flow instance for one customer. {@code flow_token} is minted
 * by this service when the Flow message is sent, embedded in the outbound message, and echoed
 * back by Meta on every subsequent INIT/data_exchange/BACK call and on the terminal {@code
 * nfm_reply} - that's how every call gets tied back to this row.
 */
@Entity
@Table(name = "flow_session")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class FlowSession {

	@Id
	@Column(name = "flow_token", length = 64)
	private String flowToken;

	@Column(name = "wa_id", nullable = false, length = 32)
	private String waId;

	@Column(name = "current_node_id", nullable = false)
	private Long currentNodeId;

	@Enumerated(EnumType.STRING)
	@Column(name = "status", nullable = false, length = 20)
	private FlowSessionStatus status;

	// Real Postgres jsonb, mapped natively by Hibernate (no custom AttributeConverter) - deliberately
	// not the com.fasterxml.jackson-based converter chat-bot-service uses, since this project's
	// classpath only has Jackson 3 (tools.jackson, via spring-boot-starter-webmvc) and adding a
	// Jackson 2 databind dependency just to support that converter would reintroduce the exact
	// classpath ambiguity Flow-Service's pom.xml warns against.
	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "context", columnDefinition = "jsonb", nullable = false)
	@Builder.Default
	private Map<String, Object> context = new LinkedHashMap<>();

	@Column(name = "started_at", nullable = false)
	private Instant startedAt;

	@Column(name = "last_interaction_at", nullable = false)
	private Instant lastInteractionAt;

	// Null until status flips to COMPLETED - set from the plain webhook's nfm_reply, not from
	// data_exchange reaching a TERMINAL node (see FlowSessionStatus).
	@Column(name = "completed_at")
	private Instant completedAt;
}
