package com.hdfc.whatsapp_flow_engine_service.repository;

import com.hdfc.whatsapp_flow_engine_service.entity.FlowSession;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface FlowSessionRepository extends JpaRepository<FlowSession, String> {

	// A customer can trigger the Flow more than once over time - "their most recent one",
	// same shape as chat-bot-service's WorkflowSessionRepository.findFirstByCustomerId...
	Optional<FlowSession> findFirstByWaIdOrderByStartedAtDesc(String waId);
}
