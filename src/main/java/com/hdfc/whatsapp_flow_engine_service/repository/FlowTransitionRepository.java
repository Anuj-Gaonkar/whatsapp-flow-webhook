package com.hdfc.whatsapp_flow_engine_service.repository;

import com.hdfc.whatsapp_flow_engine_service.entity.FlowTransition;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface FlowTransitionRepository extends JpaRepository<FlowTransition, Long> {

	// One node's outgoing options, in display order - used by dataExchange() to match a
	// submitted payload field against option_value.
	List<FlowTransition> findByFromNodeIdOrderByDisplayOrderAsc(Long fromNodeId);
}
