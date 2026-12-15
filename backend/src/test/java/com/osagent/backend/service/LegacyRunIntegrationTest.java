package com.osagent.backend.service;

import com.osagent.backend.db.Db;
import com.osagent.backend.security.UserPrincipal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LegacyRunIntegrationTest {
    private final AgentService agent = mock(AgentService.class);
    private final ExecutionTokenService tokens = mock(ExecutionTokenService.class);
    private final Db db = new Db(new JdbcTemplate(new DriverManagerDataSource(
        "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")));
    private final ApprovalService approvals = new ApprovalService(db, agent, tokens);

    @BeforeEach void setup() {
        db.update("create table agent_runs(id bigint primary key, session_id bigint, status varchar(32))");
        db.update("create table approval_orders(id bigint primary key, run_id bigint, status varchar(32), "
            + "plan_json varchar(2048), expires_at timestamp, approver_id bigint, comment varchar(1024), "
            + "execution_token_hash varchar(128), decided_at timestamp)");
        db.update("insert into agent_runs values (1, 3, 'WAITING_APPROVAL')");
        db.update("insert into approval_orders(id, run_id, status, plan_json, expires_at) values "
            + "(7, 1, 'PENDING', ?, ?)", "{\"steps\":[{\"tool\":\"example\"}]}",
            Timestamp.from(Instant.now().plusSeconds(3600)));
        when(tokens.issue(1L, 7L)).thenReturn(UUID.randomUUID().toString());
        authorize("approval:approve", "approval:reject");
    }

    private void authorize(String... codes) {
        UserPrincipal p = UserPrincipal.of(Map.of("sub", 27, "username", "tester", "perms", List.of(codes)));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(p, null, p.authorities()));
    }

    @AfterEach void clear() {
        SecurityContextHolder.clearContext();
        db.jdbc().execute("shutdown");
    }

    @Test void concurrentApprovalsResumeExactlyOnce() throws Exception {
        CyclicBarrier bothReadPending = new CyclicBarrier(2);
        when(tokens.issue(1L, 7L)).thenAnswer(invocation -> {
            bothReadPending.await(5, TimeUnit.SECONDS);
            return UUID.randomUUID().toString();
        });
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Callable<Map<String,Object>> task = () -> {
            authorize("approval:approve");
            try { return approvals.approve(7L, "ok"); }
            finally { SecurityContextHolder.clearContext(); }
        };
        try {
            var a = pool.submit(task);
            var b = pool.submit(task);
            var first = a.get(10, TimeUnit.SECONDS);
            var second = b.get(10, TimeUnit.SECONDS);
            assertEquals("APPROVED", first.get("status"));
            assertEquals("APPROVED", second.get("status"));
            assertNotEquals(first.containsKey("alreadyDecided"), second.containsKey("alreadyDecided"));
            verify(agent, times(1)).executeAfterApproval(eq(1L), anyString(), eq(7L));
            assertEquals("APPROVED", approvals.reject(7L, "late").get("status"));
            verify(agent, never()).finalizeRejection(anyLong(), any());
        } finally { pool.shutdownNow(); }
    }

    @Test void expiredAndUnauthorizedDecisionsCannotStartExecution() {
        authorize("approval:view");
        assertThrows(SecurityException.class, () -> approvals.approve(7L, ""));
        assertThrows(SecurityException.class, () -> approvals.reject(7L, ""));
        authorize("approval:approve");
        db.update("update approval_orders set expires_at=?", Timestamp.from(Instant.now().minusSeconds(60)));
        assertEquals("EXPIRED", approvals.approve(7L, "").get("status"));
        verify(agent, never()).executeAfterApproval(anyLong(), anyString(), anyLong());
    }

    @Test void lostReActWaiterCannotBeReplayedAsNormalPlan() {
        db.update("update approval_orders set plan_json=?", "{\"tool\":\"example\",\"args\":{}}");
        assertEquals("CANCELLED", approvals.approve(7L, "").get("status"));
        verify(agent).invalidateApproval(eq(7L), eq(1L), eq(3L), anyString());
        verify(agent, never()).executeAfterApproval(anyLong(), anyString(), anyLong());
    }

    @Test void onlyBoundNodeCanProbeExecutorAndRemoteMetricsNeverReadLocalHost() {
        db.update("create table nodes(id bigint primary key, node_name varchar(64), status varchar(32))");
        db.update("insert into nodes values(3,'local-kylin-node','ONLINE'),(4,'other','ONLINE')");
        var binding = new LegacyNodeBinding(db, "http://executor.invalid:8090");
        var metrics = new NodeMetricsService(db, binding);
        var executor = mock(ExecutorClient.class);
        var admin = new AdminQueryService(db, metrics, binding, executor);
        assertThrows(IllegalArgumentException.class, () -> admin.testNode(4L));
        assertThrows(IllegalStateException.class, () -> metrics.collectMetricsForNode(3L));
        assertThrows(IllegalArgumentException.class, () -> metrics.collectMetricsForNode(4L));
        verifyNoInteractions(executor);
        when(executor.getSandboxStatus()).thenReturn(Map.of("error", "offline"), Map.of("sandboxMode", "local"));
        assertEquals("OFFLINE", admin.testNode(3L).get("status"));
        assertEquals("OK", admin.testNode(3L).get("status"));
        var nodes = admin.nodes();
        assertEquals("UNMANAGED", nodes.get(1).get("status"));
        assertTrue(nodes.stream().noneMatch(node -> node.containsKey("cpu")));
    }
}
