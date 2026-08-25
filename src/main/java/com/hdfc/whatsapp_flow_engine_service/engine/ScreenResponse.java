package com.hdfc.whatsapp_flow_engine_service.engine;

import java.util.Map;

/**
 * What every {@link FlowEngine} method resolves to - directly maps onto the {@code {screen,
 * data}} shape Meta's encrypted data-endpoint response expects for INIT/data_exchange/BACK.
 */
public record ScreenResponse(String screen, Map<String, Object> data) {
}
