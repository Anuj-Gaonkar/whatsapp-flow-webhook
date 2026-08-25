package com.hdfc.whatsapp_flow_engine_service.entity;

/**
 * A {@code flow_node} row is either a screen the customer has to make a choice on
 * ({@link #SCREEN} — includes single-option "Continue" screens like WELCOME_SCREEN, not just
 * multi-option ones) or a screen that ends the Flow ({@link #TERMINAL} — completion still goes
 * through the plain webhook, not through this engine, once a customer reaches one).
 */
public enum NodeType {
	SCREEN,
	TERMINAL
}
