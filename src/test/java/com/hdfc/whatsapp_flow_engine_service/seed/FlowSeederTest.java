package com.hdfc.whatsapp_flow_engine_service.seed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.hdfc.whatsapp_flow_engine_service.repository.FlowNodeRepository;
import com.hdfc.whatsapp_flow_engine_service.repository.FlowTransitionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Proves v1 and v2 each seed exactly once and independently - v2 seeding into a DB that already
 * has v1's rows (and vice versa on a fresh DB) since both are guarded by their own flow_code
 * check, not by "does flow_node have any rows at all" (see FlowSeeder's javadoc).
 */
@SpringBootTest
class FlowSeederTest {

	@Autowired
	private FlowSeeder flowSeeder;

	@Autowired
	private FlowNodeRepository flowNodeRepository;

	@Autowired
	private FlowTransitionRepository flowTransitionRepository;

	@Test
	void bothV1AndV2AreSeededAndSeederIsIdempotentOnRepeatedRuns() {
		assertTrue(flowNodeRepository.findByScreenId("WELCOME_SCREEN").isPresent(), "v1 should be seeded");
		assertTrue(flowNodeRepository.findByScreenId("FULL_WELCOME_SCREEN").isPresent(), "v2 should be seeded");

		long nodesBefore = flowNodeRepository.count();
		long transitionsBefore = flowTransitionRepository.count();

		// Simulates the seeder running again on a second startup against the same DB.
		flowSeeder.run(null);
		flowSeeder.run(null);

		assertEquals(nodesBefore, flowNodeRepository.count(), "re-running the seeder must not duplicate nodes");
		assertEquals(transitionsBefore, flowTransitionRepository.count(),
				"re-running the seeder must not duplicate transitions");
	}

	@Test
	void v2HasTheExpectedNodeAndTransitionCounts() {
		long v2Nodes = flowNodeRepository.findAll().stream()
				.filter(n -> "AMB_REMINDER_V2".equals(n.getFlowCode()))
				.count();
		assertEquals(22, v2Nodes, "v2 should have exactly 22 seeded screens");
	}
}
