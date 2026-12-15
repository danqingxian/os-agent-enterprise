package com.osagent.backend.service;
import com.osagent.backend.agent.LlmGateway;
import org.springframework.stereotype.Service;
import java.util.*;
@Service
public class IntentAnalyzer {
  private final LlmGateway llm;
  public IntentAnalyzer(LlmGateway llm) { this.llm = llm; }

  /** 标准目标对象白名单（与 prompt 中 targetObjects 映射保持一致） */
  private static final List<String> VALID_OBJECTS = List.of("disk","process","network","service","log","memory","system","file");
  /** 合法意图类型白名单 */
  private static final Set<String> VALID_INTENT = Set.of("QUERY","CHANGE","DESTRUCTIVE","CHITCHAT");

  public Map<String,Object> analyze(String input) {
    // 快速闲聊检测（避免浪费LLM调用）
    if (isChitchat(input)) {
      return Map.of("intentType", "CHITCHAT", "targetObjects", List.of("chitchat"),
        "entities", Map.of(), "needContext", false, "riskSignals", List.of(), "summary", "问候");
    }
    // LLM 意图识别
    String systemPrompt = """
      你是智能运维系统的意图识别模块，负责精确分类用户输入并提取关键信息。

      ## 角色
      你是运维意图识别专家，需要将用户自然语言输入映射到标准化的运维操作类型。

      ## 意图类型定义
      - QUERY: 查询/诊断类，仅读取系统状态，不产生任何变更（如：查看磁盘、检查进程、分析日志）
      - CHANGE: 需要执行写操作或配置变更（如：清理日志、重启服务、修改配置）
      - DESTRUCTIVE: 具有破坏性或不可逆的操作（如：删除文件、格式化磁盘、kill进程）
      - CHITCHAT: 闲聊、问候、非运维相关（如：你好、今天天气、你是谁）

      ## targetObjects 映射（标准运维对象分类）
      必须从以下标准对象中选择，不要使用其他词汇：
      - disk: 磁盘、硬盘、分区、空间、存储、/dev、挂载
      - process: 进程、CPU、负载、僵尸进程、PID、程序
      - network: 网络、端口、连接、带宽、IP、防火墙
      - service: 服务、Nginx、Docker、MySQL、应用
      - log: 日志、journal、syslog、错误日志、访问日志
      - memory: 内存、RAM、swap、缓存、OOM
      - system: 系统整体、健康检查、概览、状态、uptime
      - file: 文件、目录、桌面文件、配置文件、删除文件、定位文件、读写文件、压缩文件

      ## entities 实体提取规则
      从用户输入中提取具体的实体信息：
      - serviceName: 服务名称（如 nginx、docker、mysql）
      - path: 文件路径或目录（如 /var/log、/etc/nginx）
      - portNumber: 端口号（如 8080、3306）
      - timeRange: 时间范围（如 1h、最近30分钟）
      - metric: 指标名称（如 CPU使用率、磁盘空间）

      ## 示例
      示例1: "磁盘空间不足，帮我看看"
      → {"intentType":"QUERY","targetObjects":["disk"],"entities":{"metric":"磁盘空间"},"summary":"检查磁盘空间使用情况"}

      示例2: "清理 /var/log 下超过30天的日志"
      → {"intentType":"CHANGE","targetObjects":["disk","log"],"entities":{"path":"/var/log","timeRange":"30天"},"summary":"清理过期日志文件"}

      示例3: "nginx 的 8080 端口为什么连不上"
      → {"intentType":"QUERY","targetObjects":["network","service"],"entities":{"serviceName":"nginx","portNumber":"8080"},"summary":"排查nginx端口连通性问题"}

      示例4: "你好，在吗"
      → {"intentType":"CHITCHAT","targetObjects":["chitchat"],"entities":{},"summary":"问候"}

      示例5: "删除桌面上的 1.txt 文件"
      → {"intentType":"DESTRUCTIVE","targetObjects":["file"],"entities":{"path":"桌面/1.txt"},"summary":"删除桌面文件"}

      ## 优先级规则
      1. 破坏性/不可逆操作标记 DESTRUCTIVE：删除文件或目录（如"删除 xxx 文件/目录"、rm）、格式化、rm -rf
      2. 变更类操作标记 CHANGE：清理日志、重启/停止/启动服务、修改配置、安装/卸载软件（可回滚、非破坏性）
      3. 纯查询（无任何变更动词）标记 QUERY
      4. 意图不明确时，优先标记为 QUERY（安全优先）

      ## 输出格式（严格JSON，不要带markdown代码块标记）
      {
        "intentType": "QUERY|CHANGE|DESTRUCTIVE|CHITCHAT",
        "targetObjects": ["disk","process","network","service","log","memory","system","file"],
        "entities": {"serviceName":"","path":"","portNumber":"","timeRange":"","metric":""},
        "summary": "一句话用户意图概括（15字以内）"
      }

      ## 注意事项
      - targetObjects 必须从标准对象列表中选择，不可使用自定义词汇
      - entities 中不存在的字段不要输出
      - 不要把闲聊误判为运维操作（如"你是谁"是CHITCHAT不是QUERY）
      - summary 必须是一句完整的话，不能只输出关键词""";
    Map<String,Object> result = llm.chatForJson(systemPrompt, input);
    // 兜底：LLM失败时用关键词保底
    if (result.containsKey("error")) {
      return keywordFallback(input);
    }
    return sanitizeAndCorrect(result, input);
  }

  /** 闲聊检测（快速路径，不走LLM） */
  private boolean isChitchat(String s) {
    if (s.length() <= 4 && !s.contains("?") && !s.contains("？")) return true;
    String[] greetings = {"你好","您好","hi","hello","hey","嗨","早上好","下午好","晚上好","在吗","在不在","你是谁","你能做什么","介绍一下","谢谢","感谢","再见","拜拜","bye","goodbye"};
    for (String g : greetings) if (s.startsWith(g) || s.equals(g)) return true;
    return false;
  }

  /** LLM 结果后处理：1) 白名单校验（非法 intentType/targetObjects 回退）2) 确定性规则兜底（纠正 LLM 软误判，如"删除文件"被误归 disk） */
  private Map<String,Object> sanitizeAndCorrect(Map<String,Object> result, String input) {
    Map<String,Object> m = new LinkedHashMap<>(result);
    // 1) intentType 白名单校验，非法回退为 QUERY（安全优先）
    String type = String.valueOf(m.getOrDefault("intentType","QUERY")).trim();
    if (!VALID_INTENT.contains(type)) type = "QUERY";
    // 2) targetObjects 白名单校验（去重 + 剔除标准列表之外的值）
    List<String> objs = new ArrayList<>();
    Object o = m.get("targetObjects");
    if (o instanceof List<?> l) {
      for (Object x : l) {
        String v = String.valueOf(x).trim();
        if (VALID_OBJECTS.contains(v) && !objs.contains(v)) objs.add(v);
      }
    }
    // 3) 确定性规则兜底（只纠正高置信场景，不覆盖 LLM 已正确的结果）
    String s = input == null ? "" : input;
    boolean delFile = hasAny(s, "删除","删掉","移除","rm") && hasAny(s, "文件","桌面","目录","文档");
    if (delFile) {
      type = "DESTRUCTIVE";
      objs.remove("disk");
      if (!objs.contains("file")) objs.add("file");
    }
    boolean cleanLog = hasAny(s, "清理","清除") && s.contains("日志");
    if (cleanLog) {
      if ("DESTRUCTIVE".equals(type)) type = "CHANGE";
      if (!objs.contains("log")) objs.add("log");
    }
    boolean svcOp = hasAny(s, "重启","停止","启动","restart","stop","start")
        && hasAny(s, "服务","nginx","docker","mysql","redis");
    if (svcOp && !"DESTRUCTIVE".equals(type)) {
      type = "CHANGE";
      if (!objs.contains("service")) objs.add("service");
    }
    if (objs.isEmpty()) objs.add("system");
    m.put("intentType", type);
    m.put("targetObjects", objs);
    return m;
  }

  private static boolean hasAny(String s, String... kws) {
    for (String k : kws) if (s.contains(k)) return true;
    return false;
  }

  /** LLM失败时的关键词兜底 */
  private Map<String,Object> keywordFallback(String input) {
    String s = input.toLowerCase().trim();
    String type = "QUERY";
    if (s.contains("清理")||s.contains("重启")||s.contains("停止")||s.contains("启动")||s.contains("kill")) type = "CHANGE";
    if (s.contains("删除")||s.contains("删掉")||s.contains("移除")||s.contains("rm -rf")||s.contains("格式化")) type = "DESTRUCTIVE";
    List<String> objs = new ArrayList<>();
    if (s.contains("磁盘")||s.contains("空间")||s.contains("分区")) objs.add("disk");
    if (s.contains("僵尸")||s.contains("进程")||s.contains("cpu")||s.contains("内存")||s.contains("负载")) objs.add("process");
    if (s.contains("端口")||s.contains("8080")||s.contains("网络")||s.contains("连接")) objs.add("network");
    if (s.contains("nginx")||s.contains("服务")||s.contains("状态")||s.contains("docker")||s.contains("mysql")) objs.add("service");
    if (s.contains("日志")||s.contains("journal")||s.contains("异常")||s.contains("错误")) objs.add("log");
    if (s.contains("文件")||s.contains("桌面")||s.contains("目录")||s.contains("文档")) objs.add("file");
    if (objs.isEmpty()) objs.add("system");
    return Map.of("intentType", type, "targetObjects", objs, "entities", Map.of(),
      "needContext", true, "riskSignals", type.equals("CHANGE") ? List.of("change_request") : List.of(),
      "summary", "keyword fallback: " + input.substring(0, Math.min(30, input.length())));
  }
}
