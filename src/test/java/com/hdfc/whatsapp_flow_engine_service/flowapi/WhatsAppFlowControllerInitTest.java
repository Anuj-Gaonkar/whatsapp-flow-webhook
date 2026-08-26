package com.hdfc.whatsapp_flow_engine_service.flowapi;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.MGF1ParameterSpec;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Covers the exact bug this test class exists to prevent regressing: {@code
 * WhatsAppFlowController} used to hardcode {@code "WELCOME_SCREEN"} (v1's entry screen) for
 * EVERY Flow's INIT, since v1 and v2 shared one endpoint. A first fix (reading "screen" from the
 * request body, like data_exchange/BACK do) turned out to be wrong too - WhatsApp Manager's own
 * Test UI proved a real INIT request does NOT carry "screen" at all, so it fell through to the
 * same wrong hardcoded default regardless. The actual fix: v1 and v2 are two distinct paths
 * ({@code /webhook/flow} vs {@code /webhook/flow/v2}), each with its own correct default entry
 * screen - these tests deliberately send NO "screen" field, matching what a real INIT looks like,
 * and assert the PATH alone determines which entry screen comes back. Exercised at the
 * controller layer (not just FlowEngine directly) since the bug lived specifically in how the
 * controller resolved the entry screen, not in the engine itself.
 */
@SpringBootTest
@AutoConfigureMockMvc
class WhatsAppFlowControllerInitTest {

	private static final String APP_SECRET = "test-app-secret";
	private static PublicKey publicKey;

	@DynamicPropertySource
	static void registerRsaKeyAndAppSecret(DynamicPropertyRegistry registry) throws Exception {
		KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
		generator.initialize(2048);
		KeyPair keyPair = generator.generateKeyPair();
		publicKey = keyPair.getPublic();

		String pem = "-----BEGIN PRIVATE KEY-----\n"
				+ Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8))
						.encodeToString(keyPair.getPrivate().getEncoded())
				+ "\n-----END PRIVATE KEY-----\n";
		Path privateKeyPath = Files.createTempFile("flow-engine-test-key", ".pem");
		Files.writeString(privateKeyPath, pem);
		registry.add("whatsapp.rsa-private-key-path", () -> privateKeyPath.toString());
		registry.add("whatsapp.app-secret", () -> APP_SECRET);
	}

	@Autowired
	private MockMvc mockMvc;

	@Test
	void initOnTheV2PathRendersFullWelcomeScreenWithNoScreenFieldInTheRequestAtAll() throws Exception {
		String responseJson = postInit("/webhook/flow/v2");
		assertTrue(responseJson.contains("FULL_WELCOME_SCREEN"),
				"INIT on the v2 path must render v2's entry screen even with no \"screen\" in the request");
	}

	@Test
	void initOnTheV1PathStillRendersWelcomeScreenWithNoScreenFieldInTheRequest() throws Exception {
		String responseJson = postInit("/webhook/flow");
		assertTrue(responseJson.contains("\"WELCOME_SCREEN\""),
				"INIT on the v1 path must still render v1's entry screen");
	}

	@Test
	void initOnTheV3PathRendersProWelcomeScreen() throws Exception {
		// v3 was added purely via a new FlowRegistry entry, with zero new controller code - this
		// proves the {flowCode} path variable genuinely generalizes to a third flow, not just v2.
		String responseJson = postInit("/webhook/flow/v3");
		assertTrue(responseJson.contains("PRO_WELCOME_SCREEN"),
				"INIT on the v3 path must render v3's entry screen even with no \"screen\" in the request");
	}

	// Deliberately no "screen" field - a real Meta INIT request doesn't carry one (confirmed by
	// WhatsApp Manager's Test UI rejecting a screen id absent from that Flow's routing_model when
	// this used to be resolved from a body field instead of the request path).
	private String postInit(String path) throws Exception {
		SecretKey aesKey = randomAesKey();
		byte[] iv = randomIv();

		String requestJson = "{\"version\":\"3.0\",\"action\":\"INIT\",\"flow_token\":\"" + "TEST-INIT-"
				+ UUID.randomUUID() + "\",\"data\":{}}";
		byte[] encryptedFlowData = aesEncrypt(requestJson.getBytes(StandardCharsets.UTF_8), aesKey, iv);
		byte[] encryptedAesKey = rsaWrap(aesKey.getEncoded());

		String envelope = "{"
				+ "\"encrypted_flow_data\":\"" + b64(encryptedFlowData) + "\","
				+ "\"encrypted_aes_key\":\"" + b64(encryptedAesKey) + "\","
				+ "\"initial_vector\":\"" + b64(iv) + "\"}";

		MvcResult result = mockMvc.perform(post(path)
						.contentType(MediaType.APPLICATION_JSON)
						.header("X-Hub-Signature-256", "sha256=" + hmacHex(envelope))
						.content(envelope))
				.andExpect(status().isOk())
				.andReturn();

		byte[] encryptedResponse = Base64.getDecoder().decode(result.getResponse().getContentAsString());
		byte[] flippedIv = flipBits(iv);
		byte[] decrypted = aesDecrypt(encryptedResponse, aesKey, flippedIv);
		return new String(decrypted, StandardCharsets.UTF_8);
	}

	private SecretKey randomAesKey() {
		byte[] bytes = new byte[16];
		new SecureRandom().nextBytes(bytes);
		return new SecretKeySpec(bytes, "AES");
	}

	private byte[] randomIv() {
		byte[] iv = new byte[16];
		new SecureRandom().nextBytes(iv);
		return iv;
	}

	private byte[] aesEncrypt(byte[] plaintext, SecretKey key, byte[] iv) throws Exception {
		Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
		cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
		return cipher.doFinal(plaintext);
	}

	private byte[] aesDecrypt(byte[] ciphertext, SecretKey key, byte[] iv) throws Exception {
		Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
		cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
		return cipher.doFinal(ciphertext);
	}

	private byte[] rsaWrap(byte[] aesKeyBytes) throws Exception {
		Cipher cipher = Cipher.getInstance("RSA/ECB/OAEPPadding");
		cipher.init(Cipher.ENCRYPT_MODE, publicKey,
				new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT));
		return cipher.doFinal(aesKeyBytes);
	}

	private byte[] flipBits(byte[] bytes) {
		byte[] flipped = new byte[bytes.length];
		for (int i = 0; i < bytes.length; i++) {
			flipped[i] = (byte) ~bytes[i];
		}
		return flipped;
	}

	private String hmacHex(String body) throws Exception {
		Mac mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec(APP_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
		byte[] digest = mac.doFinal(body.getBytes(StandardCharsets.UTF_8));
		StringBuilder hex = new StringBuilder(digest.length * 2);
		for (byte b : digest) {
			hex.append(String.format("%02x", b));
		}
		return hex.toString();
	}

	private String b64(byte[] bytes) {
		return Base64.getEncoder().encodeToString(bytes);
	}
}
