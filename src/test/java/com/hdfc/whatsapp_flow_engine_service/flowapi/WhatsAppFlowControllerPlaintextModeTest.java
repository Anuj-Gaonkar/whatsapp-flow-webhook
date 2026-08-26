package com.hdfc.whatsapp_flow_engine_service.flowapi;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Covers {@code whatsapp.flow-encryption-enabled=false}: every {@code /webhook/flow*} route must
 * accept and return plain JSON (no RSA/AES envelope) and must not require an
 * X-Hub-Signature-256 header - the integration case being a middleware in front of us that
 * already speaks Meta's real encrypted contract and forwards us the decrypted body. Applies
 * uniformly regardless of flow_code (v1's bare route and v2/v3's {flowCode} route both go through
 * the same {@code process()} in WhatsAppFlowController). The default (encryption enabled) path is
 * already exercised end-to-end by FlowEncryptionServiceTest / FlowEngineTest.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "whatsapp.flow-encryption-enabled=false")
class WhatsAppFlowControllerPlaintextModeTest {

	@Autowired
	private MockMvc mockMvc;

	private String newFlowToken() {
		return "TEST-" + UUID.randomUUID();
	}

	@Test
	void pingReturnsPlainJsonWithNoSignatureHeaderRequired() throws Exception {
		mockMvc.perform(post("/webhook/flow")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"action\":\"ping\"}"))
				.andExpect(status().isOk())
				.andExpect(content().contentType(MediaType.APPLICATION_JSON))
				.andExpect(jsonPath("$.data.status").value("active"));
	}

	@Test
	void initReturnsPlainJsonScreenResponse() throws Exception {
		String flowToken = newFlowToken();
		String body = "{\"action\":\"INIT\",\"flow_token\":\"" + flowToken
				+ "\",\"data\":{\"wa_id\":\"919999999999\"}}";

		mockMvc.perform(post("/webhook/flow")
						.contentType(MediaType.APPLICATION_JSON)
						.content(body))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.screen").value("WELCOME_SCREEN"));
	}

	@Test
	void plaintextModeAppliesToTheV2PathTooNotJustBareWebhookFlow() throws Exception {
		// flow-encryption-enabled is orthogonal to which flow_code is being routed - proves it
		// isn't accidentally only wired up for v1's bare route.
		String flowToken = newFlowToken();
		String body = "{\"action\":\"INIT\",\"flow_token\":\"" + flowToken
				+ "\",\"data\":{\"wa_id\":\"919999999999\"}}";

		mockMvc.perform(post("/webhook/flow/v2")
						.contentType(MediaType.APPLICATION_JSON)
						.content(body))
				.andExpect(status().isOk())
				.andExpect(content().contentType(MediaType.APPLICATION_JSON))
				.andExpect(jsonPath("$.screen").value("FULL_WELCOME_SCREEN"));
	}

	@Test
	void dataExchangeRoutesToTheNextScreenJustLikeTheEncryptedPath() throws Exception {
		String flowToken = newFlowToken();
		mockMvc.perform(post("/webhook/flow").contentType(MediaType.APPLICATION_JSON)
				.content("{\"action\":\"INIT\",\"flow_token\":\"" + flowToken
						+ "\",\"data\":{\"wa_id\":\"919999999999\"}}"));
		mockMvc.perform(post("/webhook/flow").contentType(MediaType.APPLICATION_JSON)
				.content("{\"action\":\"data_exchange\",\"flow_token\":\"" + flowToken
						+ "\",\"screen\":\"WELCOME_SCREEN\",\"data\":{}}"));

		mockMvc.perform(post("/webhook/flow")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"action\":\"data_exchange\",\"flow_token\":\"" + flowToken
								+ "\",\"screen\":\"AMB_REASON_SCREEN\",\"data\":{\"amb_reason\":\"fund_now\"}}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.screen").value("FUND_NOW_SCREEN"));
	}
}
