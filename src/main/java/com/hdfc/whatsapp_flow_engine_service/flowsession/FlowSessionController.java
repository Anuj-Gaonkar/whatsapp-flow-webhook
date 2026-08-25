package com.hdfc.whatsapp_flow_engine_service.flowsession;

import com.hdfc.whatsapp_flow_engine_service.repository.FlowNodeHistoryRepository;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** GET /api/flow-sessions/{flowToken}/history - the per-session node access history. */
@RestController
@RequestMapping("/api/flow-sessions")
@RequiredArgsConstructor
public class FlowSessionController {

	private final FlowNodeHistoryRepository flowNodeHistoryRepository;

	@GetMapping("/{flowToken}/history")
	public List<FlowHistoryView> history(@PathVariable String flowToken) {
		return flowNodeHistoryRepository.findByFlowTokenOrderByOccurredAtAsc(flowToken).stream()
				.map(row -> new FlowHistoryView(
						row.getScreenId(),
						row.getActionType(),
						row.getSelectedValue(),
						row.getRequestData(),
						row.getResponseData(),
						row.getOccurredAt()))
				.toList();
	}
}
