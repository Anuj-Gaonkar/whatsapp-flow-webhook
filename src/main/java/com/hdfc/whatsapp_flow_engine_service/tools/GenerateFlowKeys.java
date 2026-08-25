package com.hdfc.whatsapp_flow_engine_service.tools;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;

/**
 * One-shot, JDK-only RSA keypair generator for the Flow data-endpoint's encryption - no OpenSSL
 * needed. Not a Spring component; run it directly (see below) whenever a fresh key pair is
 * needed, e.g. before the first "Sign public key" step in WhatsApp Manager's Flow endpoint
 * wizard.
 *
 * <p>Writes {@code keys/private_key.pem} (PKCS8 - what {@code whatsapp.rsa-private-key-path}
 * points at, this app's own FlowEncryptionService reads it) and {@code keys/public_key.pem}
 * (X.509 - paste this into WhatsApp Manager's "Sign public key" step, or upload it via
 * {@code POST /{phone-number-id}/whatsapp_business_encryption}). {@code keys/} is gitignored -
 * never commit either file.
 *
 * <p>Run from the project root (no exec-maven-plugin needed - just java against the already
 * -compiled classes):
 * <pre>
 * ./mvnw -q -o compile
 * java -cp target/classes com.hdfc.whatsapp_flow_engine_service.tools.GenerateFlowKeys
 * </pre>
 * (or just run this class's main() directly from the IDE).
 */
public final class GenerateFlowKeys {

	private static final int KEY_SIZE_BITS = 2048;
	private static final Path KEYS_DIR = Path.of("keys");

	private GenerateFlowKeys() {
	}

	public static void main(String[] args) throws Exception {
		Files.createDirectories(KEYS_DIR);

		Path privateKeyPath = KEYS_DIR.resolve("private_key.pem");
		Path publicKeyPath = KEYS_DIR.resolve("public_key.pem");

		if (Files.exists(privateKeyPath) || Files.exists(publicKeyPath)) {
			System.err.println("Refusing to overwrite existing key(s) at " + KEYS_DIR.toAbsolutePath()
					+ " - delete them first if you really want a fresh pair (any Flow already registered "
					+ "with the old public key will stop decrypting until re-registered with the new one).");
			System.exit(1);
		}

		KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
		generator.initialize(KEY_SIZE_BITS);
		KeyPair keyPair = generator.generateKeyPair();

		Files.writeString(privateKeyPath, toPem("PRIVATE KEY", keyPair.getPrivate().getEncoded()));
		Files.writeString(publicKeyPath, toPem("PUBLIC KEY", keyPair.getPublic().getEncoded()));

		System.out.println("Wrote " + privateKeyPath.toAbsolutePath() + " (PKCS8 - keep secret, never commit)");
		System.out.println("Wrote " + publicKeyPath.toAbsolutePath()
				+ " (X.509 - paste this into WhatsApp Manager's \"Sign public key\" step)");
	}

	private static String toPem(String label, byte[] derBytes) {
		String base64 = Base64.getMimeEncoder(64, System.lineSeparator().getBytes()).encodeToString(derBytes);
		return "-----BEGIN " + label + "-----" + System.lineSeparator()
				+ base64 + System.lineSeparator()
				+ "-----END " + label + "-----" + System.lineSeparator();
	}
}
