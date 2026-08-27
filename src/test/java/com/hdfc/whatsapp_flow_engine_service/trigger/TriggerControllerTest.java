package com.hdfc.whatsapp_flow_engine_service.trigger;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Covers {@code POST /api/flows/trigger}'s consolidation into a single route for every
 * flow_code (replacing the old {@code /trigger} + {@code /trigger/{flowCode}} pair) - which flow
 * gets sent is driven entirely by the request body's {@code flowCode}, defaulting to {@code "v1"}
 * when omitted so existing callers that never sent it keep working unchanged.
 *
 * <p>None of these reach WhatsAppClient's real HTTP call: WA_PHONE_NUMBER_ID/WA_ACCESS_TOKEN are
 * blank in the test environment (nothing sets them), so {@code TriggerController}'s own
 * missing-config check always short-circuits first - which is exactly what lets these assert
 * routing behavior (which flow_code's env var is being checked) without any network access or
 * mocking.
 */
@SpringBootTest
@AutoConfigureMockMvc
class TriggerControllerTest {

	@Autowired
	private MockMvc mockMvc;

	@Test
	void omittingFlowCodeDefaultsToV1() throws Exception {
		mockMvc.perform(post("/api/flows/trigger")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"to\":\"919999999999\"}"))
				.andExpect(status().isBadRequest())
				.andExpect(content().string(org.hamcrest.Matchers.containsString("WA_FLOW_ID")))
				.andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("WA_FLOW_ID_V2"))));
	}

	@Test
	void flowCodeInTheBodyRoutesToThatFlowsOwnMissingConfig() throws Exception {
		mockMvc.perform(post("/api/flows/trigger")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"to\":\"919999999999\",\"flowCode\":\"v2\"}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.missing").value(org.hamcrest.Matchers.hasItem("WA_FLOW_ID_V2")));
	}

	@Test
	void anUnrecognisedFlowCodeIsRejectedAsABadRequestNotA500() throws Exception {
		mockMvc.perform(post("/api/flows/trigger")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"to\":\"919999999999\",\"flowCode\":\"does-not-exist\"}"))
				.andExpect(status().isBadRequest());
	}

	@Test
	void missingToIsRejectedRegardlessOfFlowCode() throws Exception {
		mockMvc.perform(post("/api/flows/trigger")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"flowCode\":\"v2\"}"))
				.andExpect(status().isBadRequest())
				.andExpect(content().string(org.hamcrest.Matchers.containsString("is required")));
	}
}
