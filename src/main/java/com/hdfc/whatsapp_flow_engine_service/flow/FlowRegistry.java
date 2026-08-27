package com.hdfc.whatsapp_flow_engine_service.flow;

import com.hdfc.whatsapp_flow_engine_service.config.WhatsAppProperties;
import java.util.Map;
import java.util.function.Function;
import org.springframework.stereotype.Component;

/**
 * flow_code -> config lookup, replacing what used to be hardcoded {@code ENTRY_SCREEN_ID_V1}/
 * {@code V2} constants duplicated across {@code WhatsAppFlowController}, {@code
 * FlowMessageSenderService}, and {@code TriggerController}. Adding a new flow (v3, v4, ...) means
 * adding one entry to {@link #FLOWS} - no new controller methods, no new constants scattered
 * across classes.
 *
 * <p>Deliberately a plain Java {@link Map} literal, not a YAML-bound {@code
 * @ConfigurationProperties} list - with only a couple of flows today, that's not worth the extra
 * ceremony yet. Revisit if this grows past a handful of entries (a {@code whatsapp.flows: [...]}
 * list would then let a new flow be pure config, no code change at all).
 */
@Component
public class FlowRegistry {

	public record FlowDefinition(String entryScreenId, Function<WhatsAppProperties, String> metaFlowId,
			String metaFlowIdEnvVarName, Function<WhatsAppProperties, String> mode) {
	}

	private static final Map<String, FlowDefinition> FLOWS = Map.of(
			"v1", new FlowDefinition("WELCOME_SCREEN", WhatsAppProperties::flowId, "WA_FLOW_ID",
					WhatsAppProperties::flowMode),
			"v2", new FlowDefinition("FULL_WELCOME_SCREEN", WhatsAppProperties::flowIdV2, "WA_FLOW_ID_V2",
					WhatsAppProperties::flowModeV2),
			"v3", new FlowDefinition("PRO_WELCOME_SCREEN", WhatsAppProperties::flowIdV3, "WA_FLOW_ID_V3",
					WhatsAppProperties::flowModeV3));

	private final WhatsAppProperties properties;

	public FlowRegistry(WhatsAppProperties properties) {
		this.properties = properties;
	}

	/** The default entry screen to fall back to on INIT when no {@code flow_session} row exists yet. */
	public String entryScreenId(String flowCode) {
		return definition(flowCode).entryScreenId();
	}

	/** The Meta Flow object ID configured for this flow_code (e.g. via {@code WA_FLOW_ID_V2}). */
	public String metaFlowId(String flowCode) {
		return definition(flowCode).metaFlowId().apply(properties);
	}

	/** The env var name backing {@link #metaFlowId}, for missing-config error messages. */
	public String metaFlowIdEnvVarName(String flowCode) {
		return definition(flowCode).metaFlowIdEnvVarName();
	}

	/**
	 * {@code "draft"} or {@code "published"} - which version of this flow_code's Meta Flow object
	 * to send. Meta rejects the trigger call outright (131009: "Sending a flow in a draft state
	 * requires setting the mode to 'draft'") if this doesn't match the Flow's actual state in
	 * WhatsApp Manager, so flip the relevant env var while iterating on a not-yet-published Flow,
	 * then back to {@code published} (or unset - that's the default) once you actually publish it.
	 */
	public String mode(String flowCode) {
		return definition(flowCode).mode().apply(properties);
	}

	private FlowDefinition definition(String flowCode) {
		FlowDefinition definition = FLOWS.get(flowCode);
		if (definition == null) {
			throw new IllegalArgumentException("Unknown flow code: " + flowCode);
		}
		return definition;
	}
}
