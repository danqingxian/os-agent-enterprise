package com.osagent.backend.service;
import com.osagent.backend.agent.LlmGateway;
import org.springframework.stereotype.Service;
import java.util.*;
@Service
public class IntentAnalyzer {
  private final LlmGateway llm;
  public IntentAnalyzer(LlmGateway llm) { this.llm = llm; }

  public Map<String,Object> analyze(String input) {
    // 快速闲聊检测（避免浪费LLM调用）
    if (isChitchat(input)) {
      return Map.of("intentType", "CHITCHAT", "targetObjects", List.of("chitchat"),
        "entities", Map.of(), "needContext", false, "riskSignals", List.of(), "summary", "问候");
    }
    // LLM 意图识别
    String systemPrompt = """
      你是一个运维意图识别助手。分析用户输入，输出JSON：
      {
        "intentType": "QUERY|CHANGE|CHITCHAT|DESTRUCTIVE",
        "targetObjects": ["disk","process","network","service","log","system"],
        "entities": {"serviceName":"nginx","path":"/var/log","timeRange":"1h"},
        "summary": "一句话概括用户意图"
      }
      规则：
      - QUERY=查询诊断，CHANGE=需要执行写操作，DESTRUCTIVE=破坏性操作
      - targetObjects根据上下文推断，可为空数组
      - 日志相关映射到log，所有系统相关映射到对应对象""";
    Map<String,Object> result = llm.chatForJson(systemPrompt, input);
    // 兜底：LLM失败时用关键词保底
    if (result.containsKey("error")) {
      return keywordFallback(input);
    }
    return result;
  }

  /** 闲聊检测（快速路径，不走LLM） */
  private boolean isChitchat(String s) {
    if (s.length() <= 4 && !s.contains("?") && !s.contains("？")) return true;
    String[] greetings = {"你好","您好","hi","hello","hey","嗨","早上好","下午好","晚上好","在吗","在不在","你是谁","你能做什么","介绍一下","谢谢","感谢","再见","拜拜","bye","goodbye"};
    for (String g : greetings) if (s.startsWith(g) || s.equals(g)) return true;
    return false;
  }

  /** LLM失败时的关键词兜底 */
  private Map<String,Object> keywordFallback(String input) {
    String s = input.toLowerCase().trim();
    String type = "QUERY";
    if (s.contains("清理")||s.contains("删除")||s.contains("重启")||s.contains("kill")) type = "CHANGE";
    if (s.contains("rm -rf")||s.contains("格式化")) type = "DESTRUCTIVE";
    List<String> objs = new ArrayList<>();
    if (s.contains("磁盘")||s.contains("空间")||s.contains("分区")) objs.add("disk");
    if (s.contains("僵尸")||s.contains("进程")||s.contains("cpu")||s.contains("内存")||s.contains("负载")) objs.add("process");
    if (s.contains("端口")||s.contains("8080")||s.contains("网络")||s.contains("连接")) objs.add("network");
    if (s.contains("nginx")||s.contains("服务")||s.contains("状态")) objs.add("service");
    if (s.contains("日志")||s.contains("journal")||s.contains("异常")||s.contains("错误")) objs.add("log");
    if (objs.isEmpty()) objs.add("system");
    return Map.of("intentType", type, "targetObjects", objs, "entities", Map.of(),
      "needContext", true, "riskSignals", type.equals("CHANGE") ? List.of("change_request") : List.of(),
      "summary", "keyword fallback: " + input.substring(0, Math.min(30, input.length())));
  }
}
