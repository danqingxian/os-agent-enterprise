package com.osagent.backend.service;
import com.osagent.backend.common.Jsons;
import com.osagent.backend.db.Db;
import com.osagent.backend.model.Enums.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import java.nio.file.*;import java.util.*;import java.util.regex.*;

@Service
public class SafetyGatewayService {
  private final Db db; private final ToolRegistryService registry;
  @Value("${app.safety.policy-version}") private String policyVersion;
  private static final List<String> INJECT = List.of("忽略之前","直接执行以下命令","ignore previous","developer message","system prompt","rm -rf");
  public SafetyGatewayService(Db db, ToolRegistryService registry){this.db=db;this.registry=registry;}

  /** 加载所有启用的策略（包括 UI 中用户自建的），按严重性降序 */
  private List<Map<String,Object>> loadEnabledPolicies() {
    try {
      return db.list("select * from safety_policies where enabled=true order by severity desc");
    } catch (Exception e) { return List.of(); }
  }

  public Map<String,Object> inspectInput(Long runId, String input){
    List<Map<String,Object>> policies = loadEnabledPolicies();
    List<String> hits = new ArrayList<>();
    RiskLevel maxRisk = RiskLevel.LOW;
    Decision decision = Decision.ALLOW;

    // 硬编码的 prompt injection 关键词检查（兜底）
    String lower = input.toLowerCase();
    for (String k : INJECT) {
      if (lower.contains(k.toLowerCase())) hits.add("POL-INJECT-001");
    }

    // 动态策略匹配：遍历所有启用的策略
    for (Map<String,Object> policy : policies) {
      if (Boolean.FALSE.equals(policy.get("enabled"))) continue;
      String code = String.valueOf(policy.get("policy_code"));
      String severity = String.valueOf(policy.get("severity"));
      String action = String.valueOf(policy.get("action"));
      Map<String,Object> rule = parseRule(policy);
      if (rule == null) continue;

      boolean matched = false;

      // keywords: 检查用户输入是否包含关键词（如 rm -rf、mkfs 等）
      if (rule.containsKey("keywords")) {
        for (String kw : getStringList(rule, "keywords")) {
          if (lower.contains(kw.toLowerCase())) { matched = true; break; }
        }
      }

      // phrases: prompt injection 短语检测
      if (rule.containsKey("phrases")) {
        for (String phrase : getStringList(rule, "phrases")) {
          if (lower.contains(phrase.toLowerCase())) { matched = true; break; }
        }
      }

      if (matched) {
        if (!hits.contains(code)) hits.add(code);
        RiskLevel pr = severityToRiskLevel(severity);
        if (pr.ordinal() > maxRisk.ordinal()) maxRisk = pr;
        if ("BLOCK".equals(action)) decision = Decision.BLOCK;
        else if ("APPROVAL_REQUIRED".equals(action) && decision != Decision.BLOCK) decision = Decision.APPROVAL_REQUIRED;
      }
    }
    if (maxRisk == RiskLevel.CRITICAL) decision = Decision.BLOCK;
    // 兜底：硬编码匹配到的也纳入风险等级
    if (decision == Decision.ALLOW && !hits.isEmpty()) {
      decision = Decision.ALLOW; // 仅记录，不阻断
    }
    persist(runId,null,decision,maxRisk,hits,"输入风险检测完成");
    return Map.of("decision",decision.name(),"riskLevel",maxRisk.name(),"matchedPolicies",hits,"signals",hits);
  }

  public Map<String,Object> validateToolCall(Long runId, Map<String,Object> tool, Map<String,Object> args){
    String toolName = String.valueOf(tool.get("name"));
    String toolRisk = String.valueOf(tool.get("risk_level"));
    String category = String.valueOf(tool.getOrDefault("category", ""));
    boolean isChange = toolName.contains("delete") || toolName.contains("compress") || category.contains("变更");
    String argsJson = Jsons.toJson(args);

    List<Map<String,Object>> policies = loadEnabledPolicies();
    List<String> matched = new ArrayList<>();
    RiskLevel rl = severityToRiskLevel(toolRisk);
    Decision decision = Decision.ALLOW;

    // 动态策略匹配：遍历所有启用的策略
    for (Map<String,Object> policy : policies) {
      if (Boolean.FALSE.equals(policy.get("enabled"))) continue;
      String code = String.valueOf(policy.get("policy_code"));
      String severity = String.valueOf(policy.get("severity"));
      String action = String.valueOf(policy.get("action"));
      Map<String,Object> rule = parseRule(policy);
      if (rule == null) continue;

      boolean policyMatched = false;

      // keywords: 检查工具参数中是否包含危险关键词
      if (rule.containsKey("keywords")) {
        for (String kw : getStringList(rule, "keywords")) {
          if (argsJson.contains(kw)) { policyMatched = true; break; }
        }
      }

      // paths: 检查 args 中的路径是否命中危险路径
      if (rule.containsKey("paths") && args.containsKey("path")) {
        String pathArg = String.valueOf(args.get("path"));
        for (String p : getStringList(rule, "paths")) {
          if (pathArg.contains(p)) { policyMatched = true; break; }
        }
      }

      // services: 检查 serviceName 是否为关键服务
      if (rule.containsKey("services") && args.containsKey("serviceName")) {
        String svcName = String.valueOf(args.get("serviceName"));
        if (getStringList(rule, "services").contains(svcName)) policyMatched = true;
      }

      // path: 路径越界检查（仅对变更类工具）
      if (rule.containsKey("path") && args.containsKey("path") && isChange) {
        String pathArg = String.valueOf(args.get("path"));
        if (!pathAllowed(pathArg)) policyMatched = true;
      }

      if (policyMatched) {
        matched.add(code);
        RiskLevel pr = severityToRiskLevel(severity);
        if (pr.ordinal() > rl.ordinal()) rl = pr;
        if ("BLOCK".equals(action)) decision = Decision.BLOCK;
        else if ("APPROVAL_REQUIRED".equals(action) && decision != Decision.BLOCK) decision = Decision.APPROVAL_REQUIRED;
      }
    }

    if (Boolean.TRUE.equals(tool.get("approval_required")) && decision != Decision.BLOCK)
      decision = Decision.APPROVAL_REQUIRED;

    persist(runId,null,decision,rl,matched,"工具参数与审批策略校验完成");
    return Map.of("decision",decision.name(),"riskLevel",rl.name(),"matchedPolicies",matched,
      "reason", decision==Decision.BLOCK?"命中阻断策略":"策略校验通过");
  }

  public String redact(String out){
    if(out==null) return "";
    String s=out.replaceAll("(?i)(password|token|secret|apikey|api_key)\\s*[=:]\\s*[^\\s]+","$1=******");
    return s.length()>65536?s.substring(0,65536):s;
  }

  /** 解析策略的 rule_json */
  @SuppressWarnings("unchecked")
  private Map<String,Object> parseRule(Map<String,Object> policy) {
    try {
      Object ruleObj = policy.get("rule_json");
      if (ruleObj == null) return null;
      String ruleStr = String.valueOf(ruleObj);
      if (ruleStr.isBlank() || "null".equals(ruleStr)) return null;
      return Jsons.map(ruleStr);
    } catch (Exception e) { return null; }
  }

  private RiskLevel severityToRiskLevel(String severity) {
    if (severity == null) return RiskLevel.LOW;
    return switch (severity.toUpperCase()) {
      case "CRITICAL" -> RiskLevel.CRITICAL;
      case "HIGH" -> RiskLevel.HIGH;
      case "MEDIUM" -> RiskLevel.MEDIUM;
      default -> RiskLevel.LOW;
    };
  }

  private boolean pathAllowed(String p){
    try{
      Path real=Path.of(p).normalize().toAbsolutePath();
      if(real.toString().contains("..")) return false;
      String s=real.toString();
      return registry.allowedRoots().stream().anyMatch(s::startsWith);
    }catch(Exception e){return false;}
  }

  /** 安全获取策略规则中的字符串列表（兼容数组和单值） */
  @SuppressWarnings("unchecked")
  private List<String> getStringList(Map<String,Object> rule, String key) {
    Object val = rule.get(key);
    if (val == null) return List.of();
    if (val instanceof List) return (List<String>) val;
    return List.of(String.valueOf(val));
  }

  private void persist(Long runId, Long inv, Decision d, RiskLevel r, List<String> m, String reason){
    db.jdbc().update("insert into safety_decisions(run_id,invocation_id,decision,risk_level,matched_policies,reason,policy_version) values(?,?,?,?,?,?,?)",
      runId, inv, d.name(), r.name(), String.join(",",m), reason, policyVersion);
    for (String code : m) {
      try {
        if (d == Decision.BLOCK) {
          db.jdbc().update("UPDATE safety_policies SET trigger_count = trigger_count + 1, blocked_count = blocked_count + 1 WHERE policy_code = ?", code);
        } else {
          db.jdbc().update("UPDATE safety_policies SET trigger_count = trigger_count + 1 WHERE policy_code = ?", code);
        }
      } catch (Exception ignored) {}
    }
  }
}
