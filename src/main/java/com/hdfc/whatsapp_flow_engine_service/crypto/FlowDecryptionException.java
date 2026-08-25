package com.hdfc.whatsapp_flow_engine_service.crypto;

/**
 * Thrown when a Flow data-endpoint request can't be decrypted at all (bad key, corrupt
 * payload, wrong IV length, etc.) - distinct from a processing error once decryption succeeds,
 * which per Meta's contract gets encoded inside the encrypted response instead of surfacing as
 * an HTTP error. Only this exception (and a signature mismatch) should produce a non-200 status.
 */
public class FlowDecryptionException extends RuntimeException {
	public FlowDecryptionException(String message, Throwable cause) {
		super(message, cause);
	}
}
