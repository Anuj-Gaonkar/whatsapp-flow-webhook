package com.hdfc.whatsapp_flow_engine_service.crypto;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import java.security.spec.MGF1ParameterSpec;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * No live Meta account exists to test against, so this verifies the encryption contract by
 * playing Meta's side: generates its own RSA keypair, registers only the private half with
 * this service (via whatsapp.rsa-private-key-path, overridden for this test run), then
 * RSA-OAEP-wraps a fake AES key and AES-GCM-encrypts a fake request exactly as Meta's client
 * would - if FlowEncryptionService.decrypt() recovers it, the unwrap+decrypt side is correct.
 * Then confirms encrypt()'s response really is flipped-IV: it decrypts with the flipped IV and
 * fails with the original one, so the flip isn't an accidental no-op.
 */
@SpringBootTest
class FlowEncryptionServiceTest {

	private static PublicKey publicKey;

	@DynamicPropertySource
	static void registerRsaKey(DynamicPropertyRegistry registry) throws Exception {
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
	}

	@Autowired
	private FlowEncryptionService encryptionService;

	@Test
	void decryptsAWellFormedRequestAndEncryptsAResponseWithATrulyFlippedIv() throws Exception {
		byte[] aesKeyBytes = new byte[16];
		new SecureRandom().nextBytes(aesKeyBytes);
		SecretKey aesKey = new SecretKeySpec(aesKeyBytes, "AES");
		byte[] iv = new byte[16];
		new SecureRandom().nextBytes(iv);

		String requestJson = "{\"version\":\"3.0\",\"action\":\"INIT\",\"flow_token\":\"TEST-TOKEN\"}";
		Cipher aesCipher = Cipher.getInstance("AES/GCM/NoPadding");
		aesCipher.init(Cipher.ENCRYPT_MODE, aesKey, new GCMParameterSpec(128, iv));
		byte[] encryptedFlowData = aesCipher.doFinal(requestJson.getBytes(StandardCharsets.UTF_8));

		// Explicit SHA-256/SHA-256 spec - matches Meta's real Node.js client (oaepHash: "sha256"
		// sets mgf1Hash to match). The named transformation "RSA/ECB/OAEPWithSHA-256AndMGF1Padding"
		// looks equivalent but is NOT - it silently leaves MGF1 at the JDK's SHA-1 default, which
		// self-consistently passed this test before while failing against every real Meta request.
		Cipher rsaCipher = Cipher.getInstance("RSA/ECB/OAEPPadding");
		rsaCipher.init(Cipher.ENCRYPT_MODE, publicKey,
				new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT));
		byte[] encryptedAesKey = rsaCipher.doFinal(aesKeyBytes);

		FlowEncryptionService.DecryptedRequest decrypted = encryptionService.decrypt(
				Base64.getEncoder().encodeToString(encryptedFlowData),
				Base64.getEncoder().encodeToString(encryptedAesKey),
				Base64.getEncoder().encodeToString(iv));

		assertEquals("INIT", decrypted.body().path("action").asText());
		assertEquals("TEST-TOKEN", decrypted.body().path("flow_token").asText());

		String encryptedResponseB64 = encryptionService.encrypt(
				Map.of("screen", "WELCOME_SCREEN", "data", Map.of()), decrypted.aesKey(), decrypted.originalIv());
		byte[] responseBytes = Base64.getDecoder().decode(encryptedResponseB64);

		byte[] flippedIv = new byte[iv.length];
		for (int i = 0; i < iv.length; i++) {
			flippedIv[i] = (byte) ~iv[i];
		}
		Cipher decryptWithFlippedIv = Cipher.getInstance("AES/GCM/NoPadding");
		decryptWithFlippedIv.init(Cipher.DECRYPT_MODE, aesKey, new GCMParameterSpec(128, flippedIv));
		String decryptedResponseJson =
				new String(decryptWithFlippedIv.doFinal(responseBytes), StandardCharsets.UTF_8);
		assertTrue(decryptedResponseJson.contains("WELCOME_SCREEN"),
				"the response should decrypt correctly using the FLIPPED iv");

		Cipher decryptWithOriginalIv = Cipher.getInstance("AES/GCM/NoPadding");
		decryptWithOriginalIv.init(Cipher.DECRYPT_MODE, aesKey, new GCMParameterSpec(128, iv));
		assertThrows(AEADBadTagException.class, () -> decryptWithOriginalIv.doFinal(responseBytes),
				"the response must NOT decrypt with the original (non-flipped) iv");
	}

	@Test
	void garbageInputIsRejectedAsAFlowDecryptionExceptionNotSomeOtherError() {
		assertThrows(FlowDecryptionException.class,
				() -> encryptionService.decrypt("not-base64-!!", "not-base64-!!", "not-base64-!!"));
	}
}
