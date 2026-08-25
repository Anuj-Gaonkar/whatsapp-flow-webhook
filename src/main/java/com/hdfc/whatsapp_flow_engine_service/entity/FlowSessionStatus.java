package com.hdfc.whatsapp_flow_engine_service.entity;

/**
 * {@code OPENED} — a flow_token was minted and the trigger message sent, but Meta hasn't
 * called {@code INIT} yet. {@code IN_PROGRESS} — at least one {@code data_exchange} has
 * happened. {@code COMPLETED} — the plain webhook received the terminal screen's {@code
 * nfm_reply} (the authoritative "customer tapped Done" signal, not just "we routed them to a
 * TERMINAL node"). {@code EXPIRED} — reserved for a future idle-session sweep; nothing sets it
 * yet, same scaffolding-ahead-of-use pattern as a couple of unused statuses in chat-bot-service.
 */
public enum FlowSessionStatus {
	OPENED,
	IN_PROGRESS,
	COMPLETED,
	EXPIRED
}
