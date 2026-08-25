package com.hdfc.whatsapp_flow_engine_service.flowsession;

import com.hdfc.whatsapp_flow_engine_service.entity.HistoryActionType;
import java.time.Instant;
import java.util.Map;

/** REST-facing shape for one flow_node_history row - the "node access history" per session. */
public record FlowHistoryView(
		String screenId,
		HistoryActionType actionType,
		String selectedValue,
		Map<String, Object> requestData,
		Map<String, Object> responseData,
		Instant occurredAt
) {
}
