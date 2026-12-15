package com.osagent.backend.agent;

import com.osagent.backend.service.ModelConfigService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class LlmGatewayFailureTest {
    private final LlmGateway gateway = new LlmGateway(mock(ModelConfigService.class));

    @Test void failedProviderNeverProducesMockDiagnosis() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                exchange.sendResponseHeaders(503, -1);
            }
        });
        server.start();
        try {
            gateway.baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            gateway.apiKey = UUID.randomUUID().toString();
            gateway.provider = "test";
            gateway.model = "test";
            gateway.timeoutSeconds = 5;
            assertThrows(IllegalStateException.class, () -> gateway.chat("", "磁盘占用"));
            assertThrows(IllegalStateException.class, () -> gateway.chatForJson("意图识别", "磁盘占用"));
            assertThrows(IllegalStateException.class,
                () -> gateway.chatStream("", "磁盘占用").collectList().block(Duration.ofSeconds(8)));
        } finally { server.stop(0); }
    }

    @Test void missingModelAndMockModeCannotInventEvidence() {
        gateway.apiKey = "";
        gateway.provider = "test";
        assertThrows(IllegalStateException.class, () -> gateway.chat("", "磁盘占用"));
        gateway.provider = "mock";
        assertThrows(IllegalStateException.class, () -> gateway.chat("", "磁盘占用"));
        assertThrows(IllegalStateException.class, () -> gateway.chatStream("", "磁盘占用").blockFirst());
    }
}
