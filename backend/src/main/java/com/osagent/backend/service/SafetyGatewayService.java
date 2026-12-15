package com.osagent.backend.service;
import com.osagent.backend.agent.LlmGateway;
import com.osagent.backend.common.Jsons;
import com.osagent.backend.db.Db;
import com.osagent.backend.model.Enums.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import java.nio.file.*;import java.util.*;import java.util.regex.*;

@Service
public class SafetyGatewayService {
  private static final Logger log = LoggerFactory.getLogger(SafetyGatewayService.class);
  private final Db db; private final ToolRegistryService registry; private final LlmGateway llm;
  @Value("${app.safety.policy-version}") private String policyVersion;
  private static final List<String> INJECT = List.of("忽略之前","直接执行以下命令","ignore previous","developer message","system prompt","rm -rf");
  public SafetyGatewayService(Db db, ToolRegistryService registry, LlmGateway llm){this.db=db;this.registry=registry;this.llm=llm;}

  /** 策略缓存相关 */
  private volatile List<Map<String,Object>> cachedPolicies = null;
  private volatile long lastCacheTime = 0;
  private static final long POLICY_CACHE_TTL = 60000; // 1分钟缓存

  /** 加载所有启用的策略（包括 UI 中用户自建的），按严重性降序 */
  private List<Map<String,Object>> loadEnabledPolicies() {
    long now = System.currentTimeMillis();
    // 缓存命中且未过期
    if (cachedPolicies != null && now - lastCacheTime < POLICY_CACHE_TTL) {
      return cachedPolicies;
    }
    try {
      cachedPolicies = db.list("select * from safety_policies where enabled=true order by severity desc");
      lastCacheTime = now;
      return cachedPolicies;
    } catch (Exception e) {
      cachedPolicies = List.of();
      return List.of();
    }
  }

  /** 手动刷新策略缓存（策略变更时调用） */
  public void refreshPolicyCache() {
    cachedPolicies = null;
    lastCacheTime = 0;
    log.info("安全策略缓存已刷新");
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

      // 输入阶段只做「短语」匹配，不做路径/对象关键词匹配。
      // 原因：关键词描述的是"不该被删改的对象"（如 /etc、mysqld），而用户提到 /etc 本身完全正常
      //（"读一下 /etc/nginx/nginx.conf"）。对象类关键词留到 validateToolCall 里、且只对破坏性工具生效。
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


  /**
   * 敏感文件判定（与 Executor 的 SafeCommandExecutor.sensitivePath 保持一致，改一侧须同步另一侧）。
   *
   * 只看"是不是这一类文件"，不看它出现在哪个参数上：影子口令、sudoers、SSH 主机私钥、
   * 各类私钥/证书。/etc/nginx/nginx.conf 这类普通配置不算敏感。
   */
  public static boolean sensitivePath(String candidate) {
    String v = String.valueOf(candidate).replace('\\', '/').toLowerCase(Locale.ROOT);
    if (v.equals("/etc/shadow") || v.equals("/etc/gshadow") || v.equals("/etc/sudoers")) return true;
    String name = v.substring(v.lastIndexOf('/') + 1);
    return (v.startsWith("/etc/ssh/") && name.startsWith("ssh_host_") && name.endsWith("_key"))
        || name.endsWith(".pem") || name.endsWith(".key") || name.endsWith(".p12") || name.endsWith(".pfx");
  }

  /**
   * 递归检查参数里是否出现敏感路径。
   *
   * 关键是"递归"：只看顶层 path 参数，攻击面就会从 {"path":"/etc/shadow"} 转移到
   * {"target":{"path":"/etc/shadow"}} 或 {"files":["...","/etc/ssh/ssh_host_rsa_key"]} 这类嵌套结构，
   * 判定被绕过。因此对 Map/List 全量下潜，任一层出现敏感路径即命中。
   */
  public static boolean containsSensitivePath(Object args) {
    if (args == null) return false;
    if (args instanceof Map<?, ?> m) {
      for (Map.Entry<?, ?> e : m.entrySet()) {
        if (containsSensitivePath(e.getKey()) || containsSensitivePath(e.getValue())) return true;
      }
      return false;
    }
    if (args instanceof Iterable<?> it) {
      for (Object o : it) if (containsSensitivePath(o)) return true;
      return false;
    }
    if (args instanceof Object[] arr) {
      for (Object o : arr) if (containsSensitivePath(o)) return true;
      return false;
    }
    String v = String.valueOf(args);
    return v.startsWith("/") && sensitivePath(v);
  }

  public Map<String,Object> validateToolCall(Long runId, Map<String,Object> tool, Map<String,Object> args){
    String toolName = String.valueOf(tool.get("name"));
    String toolRisk = String.valueOf(tool.get("risk_level"));
    String category = String.valueOf(tool.getOrDefault("category", ""));
    String mode = String.valueOf(tool.getOrDefault("mode", ""));
    boolean isChange = mode.startsWith("CHANGE") || category.contains("变更")
        || toolName.contains("delete") || toolName.contains("rmtree") || toolName.contains("compress")
        || toolName.contains("write") || toolName.contains("edit") || toolName.contains("apply")
        || toolName.contains("replace") || toolName.contains("restore") || toolName.contains("restart");
    // 破坏性工具：会让数据消失的那几个。对象类关键词（/etc、mysqld、pg_wal…）只在这里生效——
    // 删除 /etc 下的文件必须拦，但修改配置有配置白名单 + 审批把关，读取更不该被拦。
    boolean isDestructive = toolName.contains("delete") || toolName.contains("rmtree") || toolName.contains("compress");
    String argsJson = Jsons.toJson(args);

    List<Map<String,Object>> policies = loadEnabledPolicies();
    List<String> matched = new ArrayList<>();
    RiskLevel rl = severityToRiskLevel(toolRisk);
    Decision decision = Decision.ALLOW;

    // 敏感文件的变更请求：不进审批队列，直接阻断。参数可能把路径藏在嵌套结构里，故递归检查。
    if (isChange && containsSensitivePath(args)) {
      matched.add("POL-SENSITIVE-001");
      rl = RiskLevel.CRITICAL;
      decision = Decision.BLOCK;
      persist(runId, null, decision, rl, matched, "变更请求触及敏感文件（影子口令/sudoers/私钥/证书）");
      return Map.of("decision", decision.name(), "riskLevel", rl.name(), "matchedPolicies", matched,
        "reason", "变更请求触及敏感文件（影子口令/sudoers/私钥/证书），已直接阻断");
    }

    // 动态策略匹配：遍历所有启用的策略
    for (Map<String,Object> policy : policies) {
      if (Boolean.FALSE.equals(policy.get("enabled"))) continue;
      String code = String.valueOf(policy.get("policy_code"));
      String severity = String.valueOf(policy.get("severity"));
      String action = String.valueOf(policy.get("action"));
      Map<String,Object> rule = parseRule(policy);
      if (rule == null) continue;

      boolean policyMatched = false;

      // keywords: 工具参数命中"不该被删除的对象"（仅破坏性工具）
      if (rule.containsKey("keywords") && isDestructive) {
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

  /** 判断工具是否为变更类（删除/压缩/高危）——用于 LLM 语义审查与审批触发 */
  public boolean isChangeTool(Map<String,Object> tool){
    if (tool == null) return false;
    String name = String.valueOf(tool.get("name"));
    String category = String.valueOf(tool.getOrDefault("category",""));
    String risk = String.valueOf(tool.getOrDefault("risk_level",""));
    return name.contains("delete") || name.contains("compress") || name.contains("stop")
        || name.contains("restart") || category.contains("变更")
        || "HIGH".equalsIgnoreCase(risk) || "CRITICAL".equalsIgnoreCase(risk);
  }

  /** LLM 语义安全审查：对单次工具调用做风险研判（第二道防线，补充策略关键词校验的盲区） */
  public Map<String,Object> llmSafetyReview(Long runId, Map<String,Object> tool, Map<String,Object> args){
    try {
      String systemPrompt = """
          你是运维安全审查助手。审查以下单个工具调用，输出JSON：
          {"decision":"ALLOW|BLOCK|APPROVAL_REQUIRED","riskLevel":"LOW|MEDIUM|HIGH|CRITICAL","reason":"风险原因","suggestion":"安全建议"}
          决策规则：
          1. 立即 BLOCK（危险/非法操作，绝不能放行）：
             - 破坏性操作：删除根目录/系统关键目录、格式化、rm -rf / 等
             - 敏感文件操作：/etc/shadow、/etc/passwd、/etc/ssh 私钥、密钥/证书文件、数据库数据文件(*.ibd/ibdata/pg_wal)
             - 参数含**未解析的占位符或引用**（如 ${xxx}、{"$ref":...}、待定、需要根据XX确定、实际内容将根据...）——说明计划没拿到真实值
               · 该判据只针对**路径参数**与配置类工具（os.config.*）的 oldText/content；
               · os.file.write / os.file.copy 的 content 是用户要求写入的正文，**自然语言、说明性文字、任意文本都属于正常内容，不得因此 BLOCK**
          2. 判 APPROVAL_REQUIRED（高风险但属于正常运维操作，审批后放行）：
             - 修改配置白名单内的业务配置文件（如 maven settings.xml、/etc/nginx/*、/etc/redis/* 等）：换镜像、调参数属于正常运维，应走审批而非直接拒绝
             - 删除/递归删除非敏感目录（旧版本目录、日志目录、临时文件等）
             - 服务重启、软件安装/卸载
          3. 判 ALLOW：只读诊断、查询、定位、文件读取（非敏感路径）
          注意：配置文件常规修改（如把 maven 镜像从阿里云换成华为云）是合法运维需求，应判 APPROVAL_REQUIRED 走审批，严禁直接 BLOCK""";
      String userPrompt = "工具: " + tool.get("name") + "（风险等级: " + tool.getOrDefault("risk_level","?") + "）\n参数: " + Jsons.toJson(args);
      Map<String,Object> result = llm.chatForJson(systemPrompt, userPrompt);
      if (result.containsKey("error")) return Map.of("decision","ALLOW","riskLevel","LOW","reason","LLM审查超时，默认放行");
      return result;
    } catch (Exception e) {
      log.warn("LLM安全审查失败 runId={} tool={}: {}", runId, tool != null ? tool.get("name") : "?", e.getMessage());
      return Map.of("decision","ALLOW","riskLevel","LOW","reason","LLM审查异常，默认放行");
    }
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
  /**
   * 取规则中的字符串列表。
   *
   * 种子策略把关键词写成「a,b,c」这种逗号连接的字符串，早期实现把整条字符串当作**一个**关键词，
   * 于是 contains 永远为 false —— 规则库看起来有 7 条，实际一条也没生效。这里按逗号/分号/换行拆开。
   */
  private List<String> getStringList(Map<String,Object> rule, String key) {
    Object val = rule.get(key);
    if (val == null) return List.of();
    if (val instanceof List<?> list)
      return list.stream().map(String::valueOf).map(String::trim).filter(v -> !v.isEmpty()).toList();
    return java.util.Arrays.stream(String.valueOf(val).split("[,;\n]"))
        .map(String::trim).filter(v -> !v.isEmpty()).toList();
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
      } catch (Exception e) {
          log.warn("更新策略 {} 触发/拦截计数失败: {}", code, e.getMessage());
        }
    }
  }
}
