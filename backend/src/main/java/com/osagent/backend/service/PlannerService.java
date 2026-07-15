package com.osagent.backend.service;
import com.osagent.backend.agent.LlmGateway;
import com.osagent.backend.common.Jsons;
import org.springframework.stereotype.Service;
import java.util.*;
@Service
public class PlannerService {
  private final LlmGateway llm;
  private final ToolRegistryService registry;
  public PlannerService(LlmGateway llm, ToolRegistryService registry) { this.llm = llm; this.registry = registry; }

  public Map<String,Object> plan(Map<String,Object> intent, String input) {
    String intentType = String.valueOf(intent.getOrDefault("intentType", "QUERY"));

    // 闲聊：无需工具
    if ("CHITCHAT".equals(intentType)) {
      return Map.of("goal", input, "steps", List.of(), "riskLevel", "NONE",
        "requiresApproval", false, "rollbackPlan", "", "chitchatReply",
        "你好！我是 AegisOS 智能运维助手，可以帮你诊断系统问题、检查服务状态、分析日志异常等。有什么可以帮你的？");
    }

    // 获取可用工具列表
    List<Map<String,Object>> tools = registry.list(true);
    List<Map<String,Object>> toolDefs = new ArrayList<>();
    for (Map<String,Object> t : tools) {
      String name = t.get("name") != null ? String.valueOf(t.get("name")) : "";
      String category = t.get("category") != null ? String.valueOf(t.get("category")) : "";
      String title = t.get("title") != null ? String.valueOf(t.get("title")) : "";
      String riskLevel = t.get("risk") != null ? String.valueOf(t.get("risk")) : "低";
      String approval = t.get("approval") != null ? String.valueOf(t.get("approval")) : "";
      boolean approvalReq = "需审批".equals(approval) || "高".equals(riskLevel);
      String template = t.get("template") != null ? String.valueOf(t.get("template")) : "";
      toolDefs.add(Map.of(
        "name", name,
        "category", category,
        "description", title,
        "risk_level", riskLevel,
        "approval_required", approvalReq,
        "params", template
      ));
    }

    // LLM 工具规划
    String systemPrompt = """
      你是一个运维工具规划助手。根据意图分析结果和可用工具列表，选择合适的工具并生成执行计划。
      输出JSON格式：
      {
        "steps": [
          {"id":"s1","type":"observe","tool":"os.disk.usage","args":{"path":"/"}, "reason":"检查磁盘使用率"}
        ],
        "riskLevel": "LOW|MEDIUM|HIGH|CRITICAL",
        "requiresApproval": true/false,
        "rollbackPlan": "回滚方案（如有变更操作）"
      }
      规则：
      - type可以是observe(只读查询)或change(写操作)
      - 优先选择只读工具，避免破坏性操作
      - 一个step可以包含多个工具
      - CHANGE类型意图需要额外添加change类型步骤并对args标记dryRun:true
      - 只选择列表中的工具名，不要编造""";

    String userPrompt = "意图分析结果：" + Jsons.toJson(intent) +
      "\n用户原始输入：" + input +
      "\n可用工具列表：" + Jsons.toJson(toolDefs);

    Map<String,Object> result = llm.chatForJson(systemPrompt, userPrompt);
    if (result == null || result.containsKey("error")) {
      return ruleFallback(intent, input);
    }

    // 处理数组返回 → {"items": [...]} 包装
    List<Map<String,Object>> steps = new ArrayList<>();
    Object stepsObj = result.getOrDefault("items", result.get("steps"));
    if (stepsObj == null && result instanceof List<?> list) stepsObj = list;
    if (stepsObj instanceof List<?> list) {
      for (Object s : list) {
        if (s instanceof Map<?,?> sm) steps.add(new LinkedHashMap<>((Map<String,Object>) sm));
      }
    }
    boolean approval = Boolean.TRUE.equals(result.get("requiresApproval"));
    String risk = String.valueOf(result.getOrDefault("riskLevel", "LOW"));
    String rollback = String.valueOf(result.getOrDefault("rollbackPlan", ""));

    return Map.of("goal", input, "steps", steps, "riskLevel", risk,
      "requiresApproval", approval, "rollbackPlan", rollback);
  }

  /** LLM失败时的规则兜底 */
  private Map<String,Object> ruleFallback(Map<String,Object> intent, String input) {
    String intentType = String.valueOf(intent.get("intentType"));
    List<String> objs = (List<String>) intent.getOrDefault("targetObjects", List.of());
    List<Map<String,Object>> steps = new ArrayList<>();
    String risk = "LOW";
    boolean approval = false;
    if (objs.contains("disk")) {
      steps.add(step("s1","observe","os.disk.usage", Map.of(), "各挂载点使用率"));
      steps.add(step("s2","observe","os.disk.find_large_files", Map.of("path","/var/log","minSizeMb",100,"maxDepth",4), "大日志文件列表"));
    }
    if (objs.contains("process")) steps.add(step("s3","observe","os.process.zombie_scan", Map.of(), "僵尸进程与父进程"));
    if (objs.contains("network")) steps.add(step("s4","observe","os.net.ports", Map.of(), "监听端口和占用进程"));
    if (objs.contains("service")) steps.add(step("s5","observe","os.service.status", Map.of("serviceName","nginx"), "服务状态"));
    if (objs.contains("log")) steps.add(step("s6","observe","os.log.journal_query", Map.of("limit",50), "系统日志"));
    if (objs.contains("system")) { steps.add(step("s1","observe","os.disk.usage", Map.of(), "概览-磁盘")); steps.add(step("s3","observe","os.process.zombie_scan", Map.of(), "概览-进程")); }
    if ("CHANGE".equals(intentType)) { risk = "HIGH"; approval = true; steps.add(Map.of("id","s99","type","change","tool","os.file.compress","args",Map.of("path","/var/log/messages","dryRun",true),"reason","变更dry_run","requiresApproval",true)); }
    return Map.of("goal", input, "steps", steps, "riskLevel", risk, "requiresApproval", approval, "rollbackPlan", approval ? "先dry_run；变更前保留备份；失败后按审计记录人工回滚" : "只读诊断无需回滚");
  }

  private Map<String,Object> step(String id, String type, String tool, Map<String,Object> args, String reason) {
    return Map.of("id", id, "type", type, "tool", tool, "args", args, "reason", reason);
  }
}
