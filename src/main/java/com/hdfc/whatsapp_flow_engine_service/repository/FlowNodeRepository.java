package com.hdfc.whatsapp_flow_engine_service.repository;

import com.hdfc.whatsapp_flow_engine_service.entity.FlowNode;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface FlowNodeRepository extends JpaRepository<FlowNode, Long> {

	// The engine's primary lookup - Meta's INIT/data_exchange/BACK calls identify a screen by
	// its screen_id string, not by node_id.
	Optional<FlowNode> findByScreenId(String screenId);
}
