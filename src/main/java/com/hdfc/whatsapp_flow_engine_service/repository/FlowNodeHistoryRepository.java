package com.hdfc.whatsapp_flow_engine_service.repository;

import com.hdfc.whatsapp_flow_engine_service.entity.FlowNodeHistory;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface FlowNodeHistoryRepository extends JpaRepository<FlowNodeHistory, Long> {

	// A session's whole history in chronological order - backs GET /api/flow-sessions/{token}/history.
	List<FlowNodeHistory> findByFlowTokenOrderByOccurredAtAsc(String flowToken);
}
