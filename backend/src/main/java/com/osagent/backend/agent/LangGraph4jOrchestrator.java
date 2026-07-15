package com.osagent.backend.agent;

import com.osagent.backend.model.Enums.RunStatus;
import org.springframework.stereotype.Component;
import java.util.*;

/**
 * LangGraph4j-style 状态图适配边界。
 * 节点：InputGuard -> Intent -> ContextCollector -> Planner -> ToolSelector -> SafetyGateway -> Approval/Executor -> Verifier -> Explainer -> Audit。
 * 这里用显式状态机保证可审计、可恢复；生产引入 LangGraph4j 时只需把 transition 表映射为 StateGraph。
 */
@Component
public class LangGraph4jOrchestrator {
    private static final Map<RunStatus, List<RunStatus>> NEXT = Map.ofEntries(
        Map.entry(RunStatus.CREATED, List.of(RunStatus.INPUT_CHECKING)),
        Map.entry(RunStatus.INPUT_CHECKING, List.of(RunStatus.COLLECTING_CONTEXT, RunStatus.BLOCKED, RunStatus.FAILED)),
        Map.entry(RunStatus.COLLECTING_CONTEXT, List.of(RunStatus.PLANNING, RunStatus.FAILED)),
        Map.entry(RunStatus.PLANNING, List.of(RunStatus.SAFETY_CHECKING, RunStatus.FAILED)),
        Map.entry(RunStatus.SAFETY_CHECKING, List.of(RunStatus.EXECUTING, RunStatus.WAITING_APPROVAL, RunStatus.BLOCKED, RunStatus.FAILED)),
        Map.entry(RunStatus.WAITING_APPROVAL, List.of(RunStatus.APPROVED, RunStatus.CANCELLED, RunStatus.TIMEOUT)),
        Map.entry(RunStatus.APPROVED, List.of(RunStatus.EXECUTING)),
        Map.entry(RunStatus.EXECUTING, List.of(RunStatus.VERIFYING, RunStatus.FAILED, RunStatus.ROLLBACK_REQUIRED)),
        Map.entry(RunStatus.VERIFYING, List.of(RunStatus.SUCCESS, RunStatus.FAILED, RunStatus.ROLLBACK_REQUIRED))
    );
    public boolean canTransit(RunStatus from, RunStatus to) { return NEXT.getOrDefault(from, List.of()).contains(to); }
    public List<RunStatus> next(RunStatus from) { return NEXT.getOrDefault(from, List.of()); }
}
