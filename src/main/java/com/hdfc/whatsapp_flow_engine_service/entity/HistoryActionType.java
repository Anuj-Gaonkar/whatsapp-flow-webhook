package com.hdfc.whatsapp_flow_engine_service.entity;

/**
 * What kind of journey event a {@code flow_node_history} row is recording. {@code
 * WELCOME_CONTINUE}/{@code AMB_REASON_SELECTED} are per-screen rather than one generic
 * "data_exchange" value, so the log reads as a business journey, not just a mechanical
 * step-through - matches the two data_exchange screens the v1 Flow has (see
 * FlowEngine.journeyEventTypeFor). {@code DATA_EXCHANGE} is the generic fallback for every other
 * screen - added for the v2 Flow's ~11 data_exchange screens, which aren't each worth their own
 * named constant (the history row's own {@code screenId}/{@code selectedValue} columns already
 * carry that detail). {@code COMPLETED} arrives via the plain webhook, not this engine. No
 * {@code PING} value - Meta's health check isn't tied to a session, so it's never persisted (see
 * FlowEngine.ping()).
 */
public enum HistoryActionType {
	INIT,
	WELCOME_CONTINUE,
	AMB_REASON_SELECTED,
	DATA_EXCHANGE,
	BACK,
	COMPLETED
}
