package com.osagent.backend.controller;

import com.osagent.backend.db.Db;
import com.osagent.backend.service.*;
import com.osagent.backend.security.JwtFilter;
import org.springframework.boot.test.mock.mockito.MockBean;
import com.osagent.backend.security.JwtService;
import com.osagent.backend.security.SecurityConfig;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import static org.mockito.Mockito.*;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest({RuntimeController.class, McpController.class})
@Import({SecurityConfig.class, JwtFilter.class, JwtService.class})
class RuntimeControllerTest {
    private static final String PREFIX = "/api/v1/runtime";
    private static final String RUNTIME_TOKEN = UUID.randomUUID().toString();
    private static final String JWT_KEY = UUID.randomUUID().toString();
    private static final AtomicReference<Forwarded> last = new AtomicReference<>();
    private static HttpServer stub;
    private static final String MCP_TOKEN = UUID.randomUUID().toString();
    @MockBean Db db;
    @MockBean ToolRegistryService registry;
    @MockBean SafetyGatewayService safety;
    @MockBean ExecutorClient executor;
    @MockBean AuditService audit;
    @MockBean LegacyNodeBinding binding;
    @Autowired MockMvc mvc;
    @Autowired JwtService jwt;
    private String authorization;

    private record Forwarded(String method, String path, String body, String auth, String user, String permissions) {}

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) throws IOException {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/", exchange -> {
            try (exchange) {
                var headers = exchange.getRequestHeaders();
                String path = exchange.getRequestURI().toString();
                last.set(new Forwarded(exchange.getRequestMethod(), path,
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8),
                    headers.getFirst("Authorization"), headers.getFirst("X-Aegis-User"),
                    headers.getFirst("X-Aegis-Permissions")));
                int status = 200;
                String type = "application/json";
                String body = "{\"ok\":true}";
                if (path.contains("/bad-service-auth/")) {
                    status = 401;
                    body = "{\"detail\":\"private upstream diagnostic\"}";
                } else if (path.contains("/denied/")) {
                    status = 403;
                    body = "{\"detail\":\"forbidden\"}";
                } else if (path.contains("/redirect/")) {
                    status = 307;
                    exchange.getResponseHeaders().set("Location", "/not-allowed");
                } else if (path.contains("/events")) {
                    type = "text/event-stream";
                    body = "id: 9\ndata: {\"seq\":9}\n\n";
                } else if (path.endsWith("/report")) {
                    type = "text/markdown";
                    body = "# 巡检报告";
                } else if (path.equals("/v2/workflows")) {
                    status = 201;
                }
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", type);
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        stub.start();
        properties.add("AGENT_RUNTIME_URL", () -> "http://127.0.0.1:" + stub.getAddress().getPort() + "/");
        properties.add("AGENT_RUNTIME_TOKEN", () -> RUNTIME_TOKEN);
        properties.add("app.mcp.access-token", () -> MCP_TOKEN);
        properties.add("app.jwt.secret", () -> JWT_KEY);
        properties.add("logging.level.org.springframework.boot.autoconfigure.security", () -> "ERROR");
        properties.add("app.jwt.ttl-minutes", () -> "5");
    }

    @BeforeEach void prepare() {
        last.set(null);
        authorization = "Bearer " + jwt.issue(27L, "tester", List.of("OPERATOR"),
            List.of("tool:manage", "tool:exec:read", "approval:approve"));
    }

    @AfterAll static void stop() {
        if (stub != null) stub.stop(0);
    }

    private MockHttpServletRequestBuilder loggedIn(MockHttpServletRequestBuilder request) {
        return request.contextPath("/api/v1").header("Authorization", authorization);
    }

    @Test void identitiesComeFromJwtAndClientCannotSelectUpstream() throws Exception {
        String body = "{\"nodeId\":\"local\",\"input\":\"检查磁盘\"}";
        mvc.perform(loggedIn(post(PREFIX + "/runs?url=ignored"))
                .header("X-Aegis-User", "1").header("X-Aegis-Permissions", "forged")
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isOk()).andExpect(content().string("{\"ok\":true}"));
        var sent = last.get();
        assertEquals("POST", sent.method);
        assertEquals("/v2/runs", sent.path);
        assertEquals(body, sent.body);
        assertEquals("Bearer " + RUNTIME_TOKEN, sent.auth);
        assertEquals("27", sent.user);
        assertEquals("approval:approve,tool:exec:read,tool:manage", sent.permissions);
    }

    @Test void rejectsUnknownRoutesAndMalformedCursorsWithoutForwarding() throws Exception {
        mvc.perform(get(PREFIX + "/catalog").contextPath("/api/v1").header("X-Aegis-User", "1"))
            .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.detail").isString());
        mvc.perform(loggedIn(get(PREFIX + "/config"))).andExpect(status().isNotFound());
        mvc.perform(loggedIn(delete(PREFIX + "/runs/aaa"))).andExpect(status().isNotFound());
        mvc.perform(loggedIn(get(PREFIX + "/runs/abc/events?after=-1"))).andExpect(status().isBadRequest());
        assertNull(last.get());
    }

    @Test void runtimeAuthenticationFailureDoesNotInvalidateUserSession() throws Exception {
        for (var request : List.of(get(PREFIX + "/runs/bad-service-auth/report"),
                                   post(PREFIX + "/servers/bad-service-auth/refresh"))) {
            mvc.perform(loggedIn(request))
                .andExpect(status().isBadGateway())
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(jsonPath("$.detail").value("巡检运行时服务身份校验失败，请检查服务令牌配置"));
        }
        mvc.perform(loggedIn(get(PREFIX + "/catalog"))).andExpect(status().isOk());
    }

    @Test void passesStatusAndStreamOnlyAfterCheckingUpstreamResponse() throws Exception {
        mvc.perform(loggedIn(get(PREFIX + "/runs/denied/events")))
            .andExpect(status().isForbidden()).andExpect(content().contentTypeCompatibleWith("application/json"))
            .andExpect(jsonPath("$.detail").value("forbidden"));
        mvc.perform(loggedIn(get(PREFIX + "/runs/abc/events?after=8&token=ignored")))
            .andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("text/event-stream"))
            .andExpect(content().string("id: 9\ndata: {\"seq\":9}\n\n"));
        assertEquals("/v2/runs/abc/events?after=8", last.get().path);
        mvc.perform(loggedIn(get(PREFIX + "/runs/abc/report")))
            .andExpect(content().contentTypeCompatibleWith("text/markdown"))
            .andExpect(content().string("# 巡检报告"));
        mvc.perform(loggedIn(get(PREFIX + "/runs/redirect/report")))
            .andExpect(status().isBadGateway()).andExpect(jsonPath("$.detail").isString());
        assertEquals("/v2/runs/redirect/report", last.get().path);
    }

    @Test void handlesWorkflowMutationsAndEmptyServerActions() throws Exception {
        mvc.perform(loggedIn(post(PREFIX + "/workflows")).contentType("application/json").content("{}"))
            .andExpect(status().isCreated());
        assertEquals("/v2/workflows", last.get().path);
        mvc.perform(loggedIn(delete(PREFIX + "/workflows/disk:report-2"))).andExpect(status().isOk());
        assertEquals("DELETE", last.get().method);
        assertEquals("/v2/workflows/disk:report-2", last.get().path);
        mvc.perform(loggedIn(post(PREFIX + "/servers/local/refresh"))).andExpect(status().isOk());
        assertEquals("/v2/servers/local/refresh", last.get().path);
    }

    private MockHttpServletRequestBuilder rpc(String token, String tool) {
        return post("/api/v1/mcp").contextPath("/api/v1").header("Authorization", token)
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"%s"}}
                """.formatted(tool));
    }

    @Test void dedicatedMcpCredentialIsScopedAndReadAccessIsRequired() throws Exception {
        String mcp = "Bearer " + MCP_TOKEN;
        mvc.perform(get(PREFIX + "/catalog").contextPath("/api/v1").header("Authorization", mcp))
            .andExpect(status().isUnauthorized());
        String noRead = "Bearer " + jwt.issue(32L, "viewer", List.of(), List.of("tool:view"));
        mvc.perform(rpc(noRead, "restricted")).andExpect(status().isForbidden());
        when(registry.get("restricted")).thenReturn(Map.of("mode", "READ_ONLY", "executor_account", "agent_ops"));
        mvc.perform(rpc(mcp, "restricted")).andExpect(status().isOk()).andExpect(jsonPath("$.result.isError").value(true));
        when(registry.get("read")).thenReturn(Map.of("mode", "READ_ONLY", "executor_account", "agent_ro"));
        when(safety.validateToolCall(eq(0L), anyMap(), anyMap())).thenReturn(Map.of("decision", "APPROVAL_REQUIRED"));
        mvc.perform(rpc(mcp, "read")).andExpect(status().isOk()).andExpect(jsonPath("$.result.isError").value(true));
        verifyNoInteractions(executor);
    }
}
