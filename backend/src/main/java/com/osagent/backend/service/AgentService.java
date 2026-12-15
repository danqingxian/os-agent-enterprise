package com.osagent.backend.service;
import com.osagent.backend.agent.ConversationMemory;
import com.osagent.backend.agent.LlmGateway;
import com.osagent.backend.agent.LongTermMemory;
import com.osagent.backend.agent.RagService;
import com.osagent.backend.agent.ReactExecutor;
import com.osagent.backend.agent.MultiAgentOrchestrator;
import com.osagent.backend.common.*;
import com.osagent.backend.db.Db;
import com.osagent.backend.dto.Requests.*;
import com.osagent.backend.model.Enums.*;
import com.osagent.backend.security.SecurityUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class AgentService {
  private static final Logger log = LoggerFactory.getLogger(AgentService.class);
  private static final Pattern ARCHIVED_SYSTEM_LOG = Pattern.compile(
      "^/var/log/(?:(?:messages|secure|maillog|cron|spooler)-\\d{8}(?:\\.[A-Za-z0-9_-]+)?|"
          + "[^/]+(?:\\.log)?(?:\\.\\d+|-\\d{8}|\\.old|\\.gz))$");
  private final Db db; 
  private final AuditService audit; 
  private final SseHub sse; 
  private final IntentAnalyzer intent; 
  private final PlannerService planner; 
  private final SafetyGatewayService safety; 
  private final ToolRegistryService tools; 
  private final java.util.concurrent.ConcurrentHashMap<Long, java.util.concurrent.Future<?>> runFutures = new java.util.concurrent.ConcurrentHashMap<>();
  /** 工具白名单确认挂起: runId -> future(true=添加并重试, false=拒绝)（普通管线模式） */
  private final java.util.concurrent.ConcurrentHashMap<Long, java.util.concurrent.CompletableFuture<Boolean>> whitelistWaiters = new java.util.concurrent.ConcurrentHashMap<>();
  private static final long WHITELIST_TIMEOUT_SECONDS = 300;
  private final ExecutorClient executor; 
  private final LlmGateway llm; 
  private final ConversationMemory memory; 
  private final LongTermMemory longTermMemory;
  private final TotDiagnoser tot; 
  private final ToolSchema schema; 
  private final ToolArgumentResolver argumentResolver;
  private final RagService rag;
  private final ReactExecutor reactExecutor;
  private final MultiAgentOrchestrator multiAgent;
  private final FollowUpDetector followUp;
  
  public AgentService(Db db, AuditService audit, SseHub sse, IntentAnalyzer intent, 
                     PlannerService planner, SafetyGatewayService safety, 
                     ToolRegistryService tools, ExecutorClient executor, 
                     LlmGateway llm, ConversationMemory memory, LongTermMemory longTermMemory,
                     TotDiagnoser tot,
                     ToolSchema schema, ToolArgumentResolver argumentResolver,
                     RagService rag, ReactExecutor reactExecutor,
                     MultiAgentOrchestrator multiAgent, FollowUpDetector followUp) {
    this.db = db;
    this.audit = audit;
    this.sse = sse;
    this.intent = intent;
    this.planner = planner;
    this.safety = safety;
    this.tools = tools;
    this.executor = executor;
    this.llm = llm;
    this.memory = memory;
    this.longTermMemory = longTermMemory;
    this.tot = tot;
    this.schema = schema;
    this.argumentResolver = argumentResolver;
    this.rag = rag;
    this.reactExecutor = reactExecutor;
    this.multiAgent = multiAgent;
    this.followUp = followUp;
  }

  // ==================== 会话管理 ====================

  /** 创建会话 — 标题可选，后续由首条消息自动提取 */
  public Map<String,Object> createSession(CreateSessionRequest r){
    executor.requireManagedNode(r.nodeId());
    Long uid = SecurityUtil.userId();
    long id = db.insert("insert into agent_sessions(user_id,node_id,title,model_name,status) values(?,?,?,?,?)",
        uid, r.nodeId(), r.title()==null?"新会话":r.title(), r.modelName()==null?"qwen-plus":r.modelName(), "OPEN");
    audit.log(uid,"session.create","agent_session",id,r,"低");
    return db.one("select * from agent_sessions where id=? and user_id=?", id, uid);
  }

  /** 用户隔离：列出当前用户的会话列表（按更新时间倒序，含节点信息） */
  public List<Map<String,Object>> sessions(){
    Long uid = SecurityUtil.userId();
    return db.list("select s.*, n.node_name, n.host from agent_sessions s left join nodes n on s.node_id=n.id where s.user_id=? order by coalesce(s.updated_at,s.created_at) desc limit 100", uid);
  }

  /** 用户隔离：删除会话及其关联消息和运行记录 */
  public void deleteSession(Long sessionId){
    Long uid = SecurityUtil.userId();

    // 验证会话存在且属于当前用户
    db.one("select id from agent_sessions where id=? and user_id=?", sessionId, uid);

    // 按依赖顺序删除关联数据
    db.delete("delete from agent_messages where session_id=?", sessionId);
    db.delete("delete from task_steps where run_id in (select id from agent_runs where session_id=?)", sessionId);
    db.delete("delete from tool_invocations where run_id in (select id from agent_runs where session_id=?)", sessionId);
    db.delete("delete from agent_runs where session_id=?", sessionId);
    db.delete("delete from agent_sessions where id=? and user_id=?", sessionId, uid);

    audit.log(uid,"session.delete","agent_session",sessionId,Map.of(),"低");
  }

  // ==================== 消息 / 运行 ====================

  /** 发送消息 — 自动提取标题 + 用户隔离验证 */
  public Map<String,Object> send(SendMessageRequest r){
    Long uid = SecurityUtil.userId();
    // 用户隔离：验证会话归属
    Map<String,Object> s = db.one("select * from agent_sessions where id=? and user_id=?", r.sessionId(), uid);
    executor.requireManagedNode(((Number) s.get("node_id")).longValue());

    // 持久化用户消息
    db.insert("insert into agent_messages(session_id,role,content) values(?,?,?)", r.sessionId(), "USER", r.content());

    // 自动提取标题（如果是首次发消息且标题为"新会话"）
    if("新会话".equals(s.get("title")) || s.get("title") == null){
      String title = memory.extractTitle(r.content());
      db.update("update agent_sessions set title=? where id=?", title, r.sessionId());
      s.put("title", title);
    }

    // 判断是否为会话首条消息（用于决定是否使用记忆压缩）
    int msgCount = ((Number) db.one("select count(*) as cnt from agent_messages where session_id=?", r.sessionId()).get("cnt")).intValue();
    boolean isFirstMessage = msgCount <= 2;

    // 创建运行记录（普通模式）
    long run = db.insert("insert into agent_runs(session_id,user_id,node_id,raw_input,mode,status,trace_id) values(?,?,?,?,?,?,?)",
        r.sessionId(), uid, s.get("node_id"), r.content(), "normal", RunStatus.CREATED.name(), Trace.traceId());
    audit.log(uid,"agent.message.send","agent_run",run,r,"中");
    log.info("创建运行 runId={} sessionId={} userInput={}", run, r.sessionId(), r.content());

    // 传递是否为首次对话标记
    final boolean firstMsg = isFirstMessage;
    final String kbContext = r.kbContext();  // 前端传的知识库上下文（启用时才非空）
    final boolean canChange = SecurityUtil.canExecChange();  // 主线程获取账号权限（异步线程无 SecurityContext）
    // 创建 SSE 连接就绪信号，让异步执行线程等待前端连接
    CompletableFuture<Void> sseReady = new CompletableFuture<>();
    sse.registerReadySignal(run, sseReady);
    runFutures.put(run, CompletableFuture.runAsync(()->{
      try {
        // 等待前端 SSE 连接建立（最多 30 秒），避免事件丢失
        try { sseReady.get(30, java.util.concurrent.TimeUnit.SECONDS); } catch (Exception ignored) {}
        executeRun(run, firstMsg, kbContext, canChange);
      } finally { runFutures.remove(run); }
    }));
    return Map.of("runId",run,"status",RunStatus.CREATED.name());
  }

  /** 用户隔离：获取当前用户的 run */
  public Map<String,Object> run(Long id){
    Long uid = SecurityUtil.userId();
    return db.one("select * from agent_runs where id=? and user_id=?", id, uid);
  }

  /** 内部使用：不做用户隔离，仅按 id 查询（异步线程中调用） */
  private Map<String,Object> runInternal(Long id){
    return db.one("select * from agent_runs where id=?", id);
  }

  /** 用户隔离：获取当前用户的 run 列表（含节点信息和会话标题） */
  public List<Map<String,Object>> runs(){
    Long uid = SecurityUtil.userId();
    return db.list("select r.*, n.node_name, n.host, s.title as session_title " +
        "from agent_runs r left join nodes n on r.node_id=n.id " +
        "left join agent_sessions s on r.session_id=s.id " +
        "where r.user_id=? order by r.id desc limit 200", uid);
  }

  /** 轻量 run 列表（会话列表/任务列表用）：不返回 final_answer/context_json/plan_json/thinking_json 等大字段，
   *  避免列表页一次拉取数 MB 数据导致"加载会话列表"长时间白屏（大字段仅详情接口按需返回） */
  public List<Map<String,Object>> runsLight(){
    Long uid = SecurityUtil.userId();
    return db.list(
        "select r.id, r.session_id, r.node_id, r.raw_input, r.mode, r.status, r.trace_id, " +
        "r.started_at, r.updated_at, " +
        "n.node_name, n.host, s.title as session_title " +
        "from agent_runs r left join nodes n on r.node_id=n.id " +
        "left join agent_sessions s on r.session_id=s.id " +
        "where r.user_id=? order by r.id desc limit 200", uid);
  }

  /** 用户隔离：验证 session 归属后获取消息 + 思维链数据 */
  public List<Map<String,Object>> messages(Long sessionId){
    Long uid = SecurityUtil.userId();
    db.one("select id from agent_sessions where id=? and user_id=?", sessionId, uid);
    List<Map<String,Object>> msgs = db.list("select * from agent_messages where session_id=? order by id", sessionId);
    // 为每条 ASSISTANT 消息查询对应的 thinking 数据
    for (Map<String,Object> msg : msgs) {
      if (!"ASSISTANT".equals(msg.get("role"))) continue;
      Object runId = msg.get("run_id");
      if (runId == null) continue;
      try {
        var thinking = db.one("select thinking_json, mode from agent_runs where id=?", ((Number)runId).longValue());
        if (thinking != null) {
          msg.put("mode", String.valueOf(thinking.getOrDefault("mode", "smart")));
          if (thinking.get("thinking_json") != null) {
            String json = String.valueOf(thinking.get("thinking_json"));
            if (!json.isBlank() && !"null".equals(json)) {
              try {
                Map<String, Object> tj = new com.fasterxml.jackson.databind.ObjectMapper().readValue(json, Map.class);
                msg.put("thinking", tj);
                // 多智能体：并行树快照单独映射到 subTasks，供前端消息内嵌并行树模板渲染
                if (tj.containsKey("subTasks")) msg.put("subTasks", tj.get("subTasks"));
              } catch (Exception ignored) {}
            }
          }
        }
      } catch (Exception ignored) {}
    }
    return msgs;
  }

  public SseEmitter events(Long runId) {
    run(runId); // 校验当前用户对任务的归属后再注册订阅
    return sse.subscribe(runId);
  }

  /** 用户隔离：取消运行 */
  public void cancel(Long id){
    Long uid = SecurityUtil.userId();
    // 验证归属
    db.one("select id from agent_runs where id=? and user_id=?", id, uid);
    status(id, RunStatus.CANCELLED);
    for (var order : db.list("select id from approval_orders where run_id=? and status='PENDING'", id)) {
      Long approvalId = ((Number) order.get("id")).longValue();
      if (db.update("update approval_orders set status='CANCELLED', decided_at=current_timestamp "
          + "where id=? and status='PENDING'", approvalId) == 1) {
        resolveApproval(approvalId, false, null);
      }
    }
    // 中断正在运行的线程
    var future = runFutures.remove(id);
    if (future != null && !future.isDone()) {
      future.cancel(true);
      log.info("已中断运行 runId={}", id);
    }
    audit.log(uid,"run.cancel","agent_run",id,Map.of(),"低");
  }

  /** 用户隔离：重试运行 — 按原 run 的模式使用对应执行器，返回新 runId */
  public Long retry(Long id){
    Long uid = SecurityUtil.userId();
    Map<String,Object> r = db.one("select * from agent_runs where id=? and user_id=?", id, uid);
    executor.requireManagedNode(((Number) r.get("node_id")).longValue());
    String mode = String.valueOf(r.getOrDefault("mode", "smart")); // 兼容无 mode 的历史 run（原逻辑固定走智能模式）
    long n = db.insert("insert into agent_runs(session_id,user_id,node_id,raw_input,mode,status,trace_id) values(?,?,?,?,?,?,?)",
        r.get("session_id"), uid, r.get("node_id"), r.get("raw_input"), mode, RunStatus.CREATED.name(), Trace.traceId());
    boolean canChange = isChangeAllowed(uid);  // 主线程获取账号权限（异步线程无 SecurityContext）
    runFutures.put(n, CompletableFuture.runAsync(()->{
      try {
        switch (mode) {
          case "multi" -> executeMultiRun(n, null, canChange);
          case "normal" -> executeRun(n, false, null, canChange);
          default -> executeSmartRun(n, null, canChange);
        }
      } finally { runFutures.remove(n); }
    }));
    return n;
  }

  public Map<String,Object> report(Long id){
    Map<String,Object> r = run(id);
    return Map.of("report","运维报告：\n" + r.getOrDefault("final_answer","无内容"));
  }

  /** 一键导出报告（Markdown）：运行元数据 + 工具调用 + 最终结论 */
  public byte[] exportReport(Long id){
    Map<String,Object> r = run(id);
    StringBuilder sb = new StringBuilder();
    sb.append("# 智能运维报告\n\n");
    sb.append("| 项目 | 值 |\n|---|---|\n");
    sb.append("| 运行ID | ").append(id).append(" |\n");
    sb.append("| 时间 | ").append(r.getOrDefault("updated_at","-")).append(" |\n");
    sb.append("| 模式 | ").append(r.getOrDefault("mode","-")).append(" |\n");
    sb.append("| 状态 | ").append(r.getOrDefault("status","-")).append(" |\n");
    sb.append("| 用户输入 | ").append(String.valueOf(r.getOrDefault("raw_input","-")).replace("\n"," ")).append(" |\n\n");
    sb.append("## 工具调用\n\n");
    try {
      List<Map<String,Object>> invs = db.list(
        "select ti.*, t.name as tool_name from tool_invocations ti left join tools t on ti.tool_id=t.id where ti.run_id=? order by ti.id", id);
      if (invs.isEmpty()) sb.append("（无工具调用）\n");
      for (Map<String,Object> inv : invs) {
        sb.append("- **").append(inv.get("tool_name")).append("** → ").append(inv.get("status"))
          .append(" (").append(inv.get("duration_ms")).append("ms)\n");
      }
    } catch (Exception e) {
      sb.append("（工具调用查询失败）\n");
    }
    sb.append("\n## 阶段流转\n\n");
    try {
      List<Map<String,Object>> steps = db.list("select * from task_steps where run_id=? order by id", id);
      for (Map<String,Object> s : steps) {
        sb.append("- ").append(s.get("step_key")).append(" → ").append(s.get("status")).append("\n");
      }
    } catch (Exception e) { /* 忽略 */ }
    sb.append("\n## 最终结论\n\n").append(String.valueOf(r.getOrDefault("final_answer","无内容"))).append("\n");
    return sb.toString().getBytes(StandardCharsets.UTF_8);
  }

  public Map<String,Object> sendSmart(SendMessageRequest r){
    Long uid = SecurityUtil.userId();
    Map<String,Object> s = db.one("select * from agent_sessions where id=? and user_id=?", r.sessionId(), uid);
    executor.requireManagedNode(((Number) s.get("node_id")).longValue());

    db.insert("insert into agent_messages(session_id,role,content) values(?,?,?)", r.sessionId(), "USER", r.content());

    if("新会话".equals(s.get("title")) || s.get("title") == null){
      String title = memory.extractTitle(r.content());
      db.update("update agent_sessions set title=? where id=?", title, r.sessionId());
      s.put("title", title);
    }

    long run = db.insert("insert into agent_runs(session_id,user_id,node_id,raw_input,mode,status,trace_id) values(?,?,?,?,?,?,?)",
        r.sessionId(), uid, s.get("node_id"), r.content(), "smart", RunStatus.CREATED.name(), Trace.traceId());
    audit.log(uid,"agent.message.send.smart","agent_run",run,r,"中");
    log.info("创建智能运行 runId={} sessionId={} userInput={}", run, r.sessionId(), r.content());

    CompletableFuture<Void> sseReady = new CompletableFuture<>();
    sse.registerReadySignal(run, sseReady);
    final String kbCtx = r.kbContext();
    final boolean canChange = SecurityUtil.canExecChange();
    runFutures.put(run, CompletableFuture.runAsync(()->{
      try {
        // 等待前端 SSE 连接建立（最多 30 秒），避免事件丢失
        try { sseReady.get(30, java.util.concurrent.TimeUnit.SECONDS); } catch (Exception ignored) {}
        executeSmartRun(run, kbCtx, canChange);
      } finally { runFutures.remove(run); }
    }));
    return Map.of("runId",run,"status",RunStatus.CREATED.name());
  }

  public Map<String,Object> sendMultiAgent(SendMessageRequest r){
    Long uid = SecurityUtil.userId();
    Map<String,Object> s = db.one("select * from agent_sessions where id=? and user_id=?", r.sessionId(), uid);
    executor.requireManagedNode(((Number) s.get("node_id")).longValue());
    db.insert("insert into agent_messages(session_id,role,content) values(?,?,?)", r.sessionId(), "USER", r.content());
    if("新会话".equals(s.get("title")) || s.get("title") == null){
      String title = memory.extractTitle(r.content());
      db.update("update agent_sessions set title=? where id=?", title, r.sessionId());
      s.put("title", title);
    }
    long run = db.insert("insert into agent_runs(session_id,user_id,node_id,raw_input,mode,status,trace_id) values(?,?,?,?,?,?,?)",
        r.sessionId(), uid, s.get("node_id"), r.content(), "multi", RunStatus.CREATED.name(), Trace.traceId());
    audit.log(uid,"agent.message.send.multi","agent_run",run,r,"中");
    log.info("创建多智能体运行 runId={}", run);
    CompletableFuture<Void> sseReady = new CompletableFuture<>();
    sse.registerReadySignal(run, sseReady);
    final String kbCtx = r.kbContext();
    final boolean canChange = SecurityUtil.canExecChange();
    runFutures.put(run, CompletableFuture.runAsync(()->{
      try {
        // 等待前端 SSE 连接建立（最多 30 秒），避免事件丢失
        try { sseReady.get(30, java.util.concurrent.TimeUnit.SECONDS); } catch (Exception ignored) {}
        executeMultiRun(run, kbCtx, canChange);
      } finally { runFutures.remove(run); }
    }));
    return Map.of("runId",run,"status",RunStatus.CREATED.name());
  }

  /** 用户提交多智能体澄清表单，唤醒挂起的子任务 */
  public void resolveClarify(Long runId, Map<String, String> answers) {
    run(runId);
    multiAgent.resolveClarify(runId, answers);
  }

  /** 审批结果唤醒挂起的智能/多智能体子任务。返回 true 表示有挂起审批被唤醒（由 ApprovalService 调用） */
  public boolean resolveApproval(Long approvalId, boolean approved, String token) {
    return reactExecutor.resolveApproval(approvalId, approved, token);
  }

  /** 工具白名单确认结果唤醒挂起执行。返回 true 表示有挂起确认被唤醒（由 AgentController 调用） */
  public boolean resolveWhitelist(Long runId, boolean allow) {
    run(runId);
    if (allow && !SecurityUtil.hasPerm("tool:manage")) throw new SecurityException("当前账号无权调整工具白名单");
    if (reactExecutor.resolveWhitelist(runId, allow)) return true;
    CompletableFuture<Boolean> f = whitelistWaiters.get(runId);
    if (f != null) { f.complete(allow); return true; }
    return false;
  }

  /** 判断工具执行结果是否需要"添加到 tool-proxy 白名单"确认（QEMU 下命令模板工具不在 proxy 白名单） */
  private boolean requiresWhitelist(Map<String,Object> out) {
    if (out == null) return false;
    if ("NOT_ALLOWED".equals(out.get("status"))) return true;
    Object norm = out.get("normalized");
    return norm instanceof Map<?,?> m && Boolean.TRUE.equals(m.get("requiresWhitelist"));
  }

  /** 工具不在 tool-proxy 白名单：发 whitelist_request 事件挂起等待前端"添加/拒绝"决策；添加后重试，拒绝/超时返回原失败结果 */
  private Map<String,Object> handleWhitelistRequest(Long runId, Long nodeId, String toolName, Map<String,Object> args, String tpl, Map<String,Object> failed) {
    sse.emit(runId, "whitelist_request", Map.of("runId", runId, "tool", toolName,
        "summary", "工具 \"" + toolName + "\" 不在宿主机执行代理白名单中"));
    CompletableFuture<Boolean> waiter = new CompletableFuture<>();
    whitelistWaiters.put(runId, waiter);
    boolean allow;
    try {
      allow = waiter.get(WHITELIST_TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS);
    } catch (Exception e) {
      allow = false;
    } finally {
      whitelistWaiters.remove(runId);
    }
    if (!allow) {
      sse.emit(runId, "evidence", Map.of("runId", runId, "step", "EXECUTING", "type", "tool_exec",
          "summary", "⛔ 已拒绝将工具加入白名单: " + toolName, "detail", Map.of("tool", toolName, "status", "DENIED", "reason", "用户拒绝添加白名单")));
      return failed;
    }
    executor.proxyWhitelistAdd(toolName);
    sse.emit(runId, "evidence", Map.of("runId", runId, "step", "EXECUTING", "type", "tool_exec",
        "summary", "✅ 已添加白名单，重试工具: " + toolName, "detail", Map.of("tool", toolName, "status", "RETRYING")));
    return executor.execute(runId, nodeId, toolName, args, null, false, tpl);
  }

  private void executeMultiRun(Long runId, String kbContext, boolean canChange){
    try{
      Map<String,Object> run = runInternal(runId);
      String rawInput = String.valueOf(run.get("raw_input"));
      Long sessionId = ((Number)run.get("session_id")).longValue();
      Long nodeId = ((Number)run.get("node_id")).longValue();
      boolean useKnowledge = kbContext != null && !kbContext.isBlank();
      // 短暂等待前端SSE连接建立 + 快速推进状态
      safeSleep(500);
      status(runId, RunStatus.CREATED);
      sse.emit(runId, "evidence", Map.of("runId",runId,"step","CREATED","type","info","summary","已创建多智能体运行任务"));
      safeSleep(100);
      status(runId, RunStatus.INPUT_CHECKING);
      safeSleep(100);
      status(runId, RunStatus.COLLECTING_CONTEXT);
      safeSleep(100);
      status(runId, RunStatus.PLANNING);
      sse.emit(runId, "evidence", Map.of("runId",runId,"step","PLANNING","type","plan","summary","生成多智能体协作计划"));
      safeSleep(100);
      status(runId, RunStatus.SAFETY_CHECKING);
      safeSleep(100);
      status(runId, RunStatus.EXECUTING);
      
      MultiAgentOrchestrator.MultiAgentResult result = multiAgent.execute(runId, rawInput,
          Map.of("sessionId", sessionId, "nodeId", nodeId),
          (taskId, subInput, nid) -> reactExecutor.execute(runId, sessionId, subInput,
              nid != null ? nid : nodeId, useKnowledge, taskId, allowedToolNames(canChange)));

      // 补齐推理链路：多智能体路径同样需要"阶段成功必有事实"
      backfillTrace(runId, List.of(), result.taskCount());

      String answer = result.success() ? result.finalAnswer() : "多智能体诊断失败: " + result.finalAnswer();
      // RAG 引用：多智能体模式统一在后端检索一次生成 citations（与普通管线/智能模式一致）
      List<Map<String,Object>> citations = List.of();
      if (useKnowledge) {
        try {
          rag.retrieveAsContext(rawInput, 5);
          citations = buildCitations();
        } catch (Exception e) {
          log.warn("多智能体 RAG 引用提取失败: {}", e.getMessage());
        }
      }
      // 【持久化】并行树快照（含各分支 ReAct 详情），刷新/切会话后仍可在聊天窗口回放
      if (result.thinking() != null) {
        db.jdbc().update("update agent_runs set thinking_json=? where id=?", Jsons.toJson(result.thinking()), runId);
      }
      status(runId, result.success() ? RunStatus.SUCCESS : RunStatus.FAILED);
      finalAnswer(runId, sessionId, result.success() ? RunStatus.SUCCESS : RunStatus.FAILED, answer, citations);
    }catch(Exception e){
      log.error("多智能体执行异常 runId={}", runId, e);
      Long sessionId = 0L;
      try{ Map<String,Object> r = runInternal(runId); if(r!=null) sessionId=((Number)r.get("session_id")).longValue(); }catch(Exception ignored){}
      finalAnswer(runId, sessionId, RunStatus.FAILED, "多智能体执行失败："+e.getMessage());
    }
  }

  private void executeSmartRun(Long runId, String kbContext, boolean canChange){
    try{
      Map<String,Object> run = runInternal(runId);
      String rawInput = String.valueOf(run.get("raw_input"));
      Long sessionId = ((Number)run.get("session_id")).longValue();
      Long nodeId = ((Number)run.get("node_id")).longValue();
      boolean useKnowledge = kbContext != null && !kbContext.isBlank();
      log.info("智能模式执行 runId={} sessionId={} nodeId={}", runId, sessionId, nodeId);
      
      // 短暂等待前端 SSE 连接建立
      safeSleep(800);
      run = runInternal(runId);
      if (RunStatus.CANCELLED.name().equals(run.get("status"))) return;
      
      // 快速管线状态切换，让前端看到进度（不再用过长延迟）
      status(runId, RunStatus.CREATED);
      sse.emit(runId, "evidence", Map.of("runId",runId,"step","CREATED","type","info","summary","已创建运行任务"));
      safeSleep(200);
      
      status(runId, RunStatus.INPUT_CHECKING);
      sse.emit(runId, "evidence", Map.of("runId",runId,"step","INPUT_CHECKING","type","input_check","summary","分析用户意图：" + (rawInput.length() > 30 ? rawInput.substring(0,30)+"..." : rawInput)));
      safeSleep(200);
      
      status(runId, RunStatus.COLLECTING_CONTEXT);
      sse.emit(runId, "evidence", Map.of("runId",runId,"step","COLLECTING_CONTEXT","type","intent","summary","收集系统上下文与知识库信息"));
      safeSleep(200);
      
      status(runId, RunStatus.PLANNING);
      sse.emit(runId, "evidence", Map.of("runId",runId,"step","PLANNING","type","plan","summary","生成 ReAct 推理执行计划"));
      safeSleep(200);
      
      status(runId, RunStatus.SAFETY_CHECKING);
      sse.emit(runId, "evidence", Map.of("runId",runId,"step","SAFETY_CHECKING","type","safety","summary","准备执行，将逐项检查工具权限和风险"));
      safeSleep(200);
      
      status(runId, RunStatus.EXECUTING);
      
      ReactExecutor.ExecutionResult result = reactExecutor.execute(runId, sessionId, rawInput, nodeId, useKnowledge, null, allowedToolNames(canChange));

      // 补齐推理链路：阶段状态由本方法推进，事实由子执行器产生，这里把两者对齐落库
      backfillTrace(runId, result.toolsUsed, result.iterations);

      // 如果已被取消（线程中断或DB状态为CANCELLED），不再发送finalAnswer
      if (Thread.currentThread().isInterrupted() || isRunCancelled(runId)) {
        log.info("智能模式已被取消 runId={}", runId);
        return;
      }
      
      // 【持久化】ReAct 过程快照，刷新/切会话后仍可在聊天窗口回放思考过程
      if (result.thinkingJson != null) {
        db.jdbc().update("update agent_runs set thinking_json=? where id=?", Jsons.toJson(result.thinkingJson), runId);
      }
      if(result.blocked){
        status(runId, RunStatus.BLOCKED);
        finalAnswer(runId, sessionId, RunStatus.BLOCKED, result.finalAnswer, result.citations);
      }else if(result.needsUserInput){
        status(runId, RunStatus.SUCCESS);
        finalAnswer(runId, sessionId, RunStatus.SUCCESS, result.finalAnswer, result.citations);
      }else if(result.success){
        status(runId, RunStatus.SUCCESS);
        finalAnswer(runId, sessionId, RunStatus.SUCCESS, result.finalAnswer, result.citations);
      }else{
        status(runId, RunStatus.FAILED);
        finalAnswer(runId, sessionId, RunStatus.FAILED, result.finalAnswer, result.citations);
      }
    }catch(Exception e){
      log.error("智能模式执行异常 runId={}", runId, e);
      Long sessionId = 0L;
      try{
        Map<String,Object> r = runInternal(runId);
        if(r != null) sessionId = ((Number)r.get("session_id")).longValue();
      }catch(Exception ignored){}
      finalAnswer(runId, sessionId, RunStatus.FAILED, "智能模式执行失败：" + e.getMessage());
    }
  }

  // ==================== 核心执行管线 ====================

  /** 加载会话上下文（memory_summary 摘要 + 最近对话），用于简短追问时承接历史 */
  private String loadSessionContext(Long sessionId) {
    StringBuilder sb = new StringBuilder();
    try {
      var row = db.opt("select memory_summary from agent_sessions where id=?", sessionId);
      if (row.isPresent() && row.get().get("memory_summary") != null) {
        String mem = String.valueOf(row.get().get("memory_summary"));
        if (!mem.isBlank() && !"null".equals(mem)) sb.append("【历史摘要】").append(mem).append("\n");
      }
      List<Map<String, Object>> msgs = db.list(
        "select role, content from agent_messages where session_id=? and role in ('USER','ASSISTANT') order by id desc limit 6",
        sessionId);
      if (!msgs.isEmpty()) {
        Collections.reverse(msgs);
        sb.append("【最近对话】\n");
        for (Map<String, Object> m : msgs) {
          String role = "USER".equalsIgnoreCase(String.valueOf(m.get("role"))) ? "用户" : "助手";
          String content = String.valueOf(m.get("content"));
          if (content.isBlank()) continue;
          if (content.length() > 400) content = content.substring(0, 400) + "...";
          sb.append(role).append(": ").append(content.replace("\n", " ")).append("\n");
        }
      }
    } catch (Exception e) {
      log.warn("会话上下文加载失败: {}", e.getMessage());
    }
    return sb.toString();
  }

  /** 判断是否为"继续/需要"等简短延续性输入（关键词快速通道） */
  private boolean isContinuationInput(String input) {
    if (input == null) return false;
    String t = input.trim();
    if (t.length() > 10) return false;
    return t.matches("继续|继续吧|请继续|接着|接着来|需要|好的|好|嗯|是的|对|确认|可以|请确认|那就|下一步|是|行|ok|okay|yes|go\\s*on|next");
  }

  /**
   * 追问识别（分层）：
   * 1. 无上一轮上下文 → 非追问（首轮消息）；
   * 2. 关键词快速通道命中（继续/好的/需要…）→ 直接判定追问，省一次 LLM 调用；
   * 3. 否则用 LLM 判断当前输入与上一轮上下文的语义关联性，关联性高才判定为追问。
   * 这样既能灵活识别"帮我把内存也看下""那 8080 呢"这类非关键词追问，又能在 LLM
   * 判断为无关话题时回到无记忆的新任务流程。
   */
  private boolean detectContinuation(String rawInput, String sessionContext) {
    if (sessionContext == null || sessionContext.isBlank()) return false;
    if (isContinuationInput(rawInput)) return true;
    try {
      Map<String,Object> fu = followUp.detect(rawInput, sessionContext);
      return Boolean.TRUE.equals(fu.get("isFollowUp"));
    } catch (Exception e) {
      log.warn("追问判断异常，降级为关键词匹配: {}", e.getMessage());
      return false;
    }
  }

  private void executeRun(Long runId, boolean isFirstMessageOfSession, String kbContext, boolean canChange){
    try{
      Map<String,Object> run = runInternal(runId);
      String rawInput = String.valueOf(run.get("raw_input"));
      Long sessionId = ((Number)run.get("session_id")).longValue();
      log.info("runId={} 开始执行，用户输入: {}", runId, rawInput);

      status(runId,RunStatus.INPUT_CHECKING);
      Map<String,Object> inputRisk = safety.inspectInput(runId,rawInput);
      db.update("update agent_runs set input_risk_json=? where id=?", Jsons.toJson(inputRisk), runId);
      if("BLOCK".equals(inputRisk.get("decision"))){
        log.warn("runId={} 输入被阻断", runId);
        // 推理溯源：在输入检查步骤明确标记失败/拦截
        sse.emit(runId,"evidence",Map.of("runId",runId,"step","INPUT_CHECKING","type","input_check","status","BLOCKED",
          "summary","⛔ 输入安全检查拦截: "+inputRisk.getOrDefault("reason","请求命中高危策略"),"detail",inputRisk));
        finalAnswer(runId,sessionId,RunStatus.BLOCKED,
          "## ⛔ 输入安全检查拦截\n\n**原因：**"+inputRisk.getOrDefault("reason","请求命中高危策略")
          +"\n\n**安全替代：**仅执行只读诊断，不做系统变更。");
        return;
      }
      sse.emit(runId,"evidence",Map.of("runId",runId,"step","INPUT_CHECKING","type","input_check","summary","输入安全检查通过","detail",Map.of("decision",inputRisk.getOrDefault("decision","ALLOW"),"riskLevel",inputRisk.getOrDefault("riskLevel","LOW"))));

      // 会话上下文加载：解决"继续/需要"等简短追问失忆问题（planner 只看当前输入，无历史）
      String sessionContext = loadSessionContext(sessionId);
      String effectiveInput = rawInput;
      boolean continuation = detectContinuation(rawInput, sessionContext);
      if (continuation) {
        effectiveInput = "【上一轮对话上下文】\n" + sessionContext
          + "\n【用户本次输入】" + rawInput + "（这是对上一轮对话的延续性确认，请承接上下文继续完成同一任务，不要当作新问题）";
      }

      // 追问/新输入统一走普通管线：上下文已注入 effectiveInput，标准流程（意图→规划→安全→执行→验证）即可承接历史，
      // 不再切换到 ReactExecutor，保证"普通管线"模式下思维链格式一致（此前追问会临时切 ReAct，导致第1轮推理/行动/观察/决策）
      status(runId,RunStatus.COLLECTING_CONTEXT);
      // 意图类型只由**本轮用户原话**决定。用拼接了上一轮对话的 effectiveInput 判定意图，
      // 会让"LS""info 一下这个文件"因为上下文里出现过"删除"而被判成破坏性意图。
      // 上下文只用于规划阶段解析指代（"这个文件"指哪个），不参与意图分类。
      Map<String,Object> in = intent.analyze(rawInput);
      db.update("update agent_runs set intent_json=? where id=?", Jsons.toJson(in), runId);
      sse.emit(runId,"evidence",Map.of("runId",runId,"step","COLLECTING_CONTEXT","type","intent","summary","意图："+in.get("intentType")+"，目标："+in.get("targetObjects"),"detail",in));

      // ToT 思维树：对复杂问题生成多维诊断假设
      Map<String,Object> totResult = Map.of();
      if (!"CHITCHAT".equals(in.get("intentType")) && !"DESTRUCTIVE".equals(in.get("intentType"))) {
        try {
          totResult = tot.diagnose(rawInput, List.of());
          sse.emit(runId,"evidence",Map.of("runId",runId,"step","COLLECTING_CONTEXT","type","tot",
            "summary","ToT思维树: "+totResult.getOrDefault("branches",List.of()).toString().length()+"条分支, 最优假设="+totResult.getOrDefault("bestHypothesis",""),
            "detail",totResult));
        } catch (Exception e) { log.warn("ToT诊断失败: {}", e.getMessage()); }
      }

      status(runId,RunStatus.PLANNING);
      Map<String,Object> plan = planner.plan(in,effectiveInput,rawInput);
      db.update("update agent_runs set plan_json=? where id=?", Jsons.toJson(plan), runId);
      sse.emit(runId,"evidence",Map.of("runId",runId,"step","PLANNING","type","plan","summary","生成执行计划，共"+((List<?>)plan.getOrDefault("steps",List.of())).size()+"步","detail",plan));

      if(plan.containsKey("chitchatReply")){
        log.info("runId={} 闲聊意图，直接回复", runId);
        finalAnswer(runId,sessionId,RunStatus.SUCCESS,String.valueOf(plan.get("chitchatReply")));
        return;
      }

      List<Map<String,Object>> steps = ((List<Map<String,Object>>)plan.get("steps")).stream()
          .map(LinkedHashMap::new)
          .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
      plan = new LinkedHashMap<>(plan);
      plan.put("steps", steps);
      // 最小权限代理执行：过滤掉当前账号无权调用的工具步骤（无权限工具不进入执行/审批链路）
      Set<String> allowedTools = allowedToolNames(canChange);
      List<String> deniedTools = new ArrayList<>();
      if (!allowedTools.isEmpty()) {
        for (Map<String,Object> st : steps) {
          if (st.containsKey("tool") && !allowedTools.contains(String.valueOf(st.get("tool")))) {
            deniedTools.add(String.valueOf(st.get("tool")));
          }
        }
        steps = steps.stream()
            .filter(st -> !st.containsKey("tool") || allowedTools.contains(String.valueOf(st.get("tool"))))
            .collect(java.util.stream.Collectors.toList());
        // plan 可能是不可变 Map（Map.of），先转可变再更新
        plan = new LinkedHashMap<>(plan);
        plan.put("steps", steps);
      }
      List<Map<String,Object>> evidence = new ArrayList<>(); boolean approval = false;
      // 最小权限代理执行：计划中存在当前账号无权调用的工具时，明确提示权限拦截（而非继续执行其余步骤或落入"计划不一致"审查）
      if (!deniedTools.isEmpty()) {
        log.warn("runId={} 计划中 {} 个工具被账号权限过滤: {}", runId, deniedTools.size(), deniedTools);
        sse.emit(runId,"evidence",Map.of("runId",runId,"step","SAFETY_CHECKING","type","safety","status","BLOCKED",
          "summary","⛔ 权限拦截: 当前账号无权调用 "+deniedTools,"detail",Map.of("denied",deniedTools,"reason","账号权限范围限制")));
        finalAnswer(runId,sessionId,RunStatus.BLOCKED,
          "## ⛔ 权限拦截\n\n当前账号无执行权限，以下操作已被拒绝：**"+String.join("、", deniedTools)
          +"**\n\n**原因：**账号权限范围限制（最小权限代理执行），只允许调用本账号授权的工具。\n如需执行变更操作，请使用管理员或操作员账号登录。");
        return;
      }
      if(steps.isEmpty()){
        String reply = plan.get("directReply") != null && !String.valueOf(plan.get("directReply")).isBlank()
          ? String.valueOf(plan.get("directReply"))
          : "收到你的请求。我已理解你的意图，但当前场景无需执行运维工具。如有具体诊断需求，请进一步说明。";
        log.info("runId={} 无匹配工具，返回提示", runId);
        finalAnswer(runId,sessionId,RunStatus.SUCCESS,reply);
        return;
      }
      status(runId,RunStatus.SAFETY_CHECKING);
      // LLM 安全审查（第二层）
      Map<String,Object> llmSafety = llmSafetyReview(rawInput, steps);
      sse.emit(runId,"evidence",Map.of("runId",runId,"step","SAFETY_CHECKING","type","safety","summary",
        "LLM安全审查: "+llmSafety.getOrDefault("decision","ALLOW"),"detail",llmSafety));
      if("BLOCK".equals(llmSafety.get("decision"))) {
        // 推理溯源：在安全校验步骤明确标记失败/拦截
        sse.emit(runId,"evidence",Map.of("runId",runId,"step","SAFETY_CHECKING","type","safety","status","BLOCKED",
          "summary","⛔ 安全校验拦截: "+llmSafety.getOrDefault("reason","存在风险"),"detail",llmSafety));
        finalAnswer(runId,sessionId,RunStatus.BLOCKED,
          "## ⛔ 安全审查拦截\n\n**原因：**"+llmSafety.getOrDefault("reason","存在风险")
          +"\n\n**建议：**"+llmSafety.getOrDefault("suggestion","请重新描述需求"));
        return;
      }
      status(runId,RunStatus.EXECUTING);
      log.info("runId={} 阶段: 执行工具，共{}个步骤", runId, steps.size());
      // 前序步骤失败后，一律不再执行后续变更步骤。
      // 反例（曾真实发生）：「复制为 2.txt 并删除 1.txt」中 write 失败但 delete 照样执行，
      // 结果源文件被删、副本没建出来——这种"半截执行"造成的数据丢失不可恢复。
      boolean priorFailure = false;
      String priorFailureReason = "";
      for(Map<String,Object> st:steps){
        if(!st.containsKey("tool")) continue;
        String toolName = String.valueOf(st.get("tool"));
        Map<String,Object> tool = tools.get(toolName);
        if (priorFailure && tool != null && safety.isChangeTool(tool)) {
          log.warn("runId={} 前序步骤失败({})，跳过变更步骤 {}", runId, priorFailureReason, toolName);
          evidence.add(Map.of("step",st.getOrDefault("id","?"),"type","change","change",true,"tool",toolName,
              "args",Map.of(),"result",Map.of("status","SKIPPED","stdout","","stderr",
                  "因前序步骤失败已跳过（"+priorFailureReason+"）；避免半截执行造成不可恢复的数据丢失")));
          sse.emit(runId,"evidence",Map.of("runId",runId,"step","EXECUTING","type","tool_exec","status","SKIPPED",
              "summary","⏭ 因前序步骤失败，已跳过变更步骤: "+toolName,
              "detail",Map.of("tool",toolName,"status","SKIPPED","reason",priorFailureReason)));
          continue;
        }
        // 工具已被禁用或不存在，跳过并通知前端
        if (tool == null) {
          log.warn("runId={} 工具{}已被禁用或不存在，跳过", runId, toolName);
          sse.emit(runId,"evidence",Map.of("runId",runId,"step","EXECUTING","type","tool_exec","summary","工具已禁用: "+toolName,"detail",Map.of("tool",toolName,"status","SKIPPED","reason","工具已被管理员禁用")));
          continue;
        }
        // 最小权限代理执行：当前账号无权调用的工具直接拒绝
        if (!allowedTools.contains(toolName)) {
          log.warn("runId={} 当前账号无权调用工具 {}，拒绝执行", runId, toolName);
          sse.emit(runId,"evidence",Map.of("runId",runId,"step","EXECUTING","type","tool_exec","summary","⛔ 当前账号无权调用工具: "+toolName,"detail",Map.of("tool",toolName,"status","DENIED","reason","账号权限范围限制（tool:exec:change）")));
          continue;
        }
        ToolArgumentResolver.Resolution resolution = resolveExecutableArgs(st, evidence, rawInput);
        Map<String,Object> args = resolution.args();
        freezeResolvedStep(st, resolution, false);
        Map<String,Object> dec = safety.validateToolCall(runId,tool,args);
        if("BLOCK".equals(dec.get("decision"))){
          log.warn("runId={} 工具{}被安全策略阻断: {}", runId, toolName, dec.get("matchedPolicies"));
          finalAnswer(runId,sessionId,RunStatus.BLOCKED,"工具调用被安全策略阻断："+dec.get("matchedPolicies"));
          return;
        }
        if("APPROVAL_REQUIRED".equals(dec.get("decision"))){
          // 最小权限代理执行：发起人无变更工具执行权限（tool:exec:change）时，高危操作直接拒绝，不进入待审批队列
          // （operator 等普通账户仅被授予 approval:approve，无权执行变更类工具，不应触发审批流程）
          Long requesterId = run.get("user_id") instanceof Number n ? n.longValue() : 0L;
          if(!isChangeAllowed(requesterId)){
            log.warn("runId={} 发起人 user_id={} 无变更工具执行权限，高危工具 {} 直接拒绝", runId, requesterId, toolName);
            sse.emit(runId,"evidence",Map.of("runId",runId,"step","EXECUTING","type","tool_exec","status","BLOCKED",
              "summary","⛔ 无审批权限，高危操作已拒绝: "+toolName,"detail",Map.of("tool",toolName,"status","DENIED","reason","当前账号不具备审批权限，操作被直接拒绝，未进入审批队列")));
            finalAnswer(runId,sessionId,RunStatus.BLOCKED,
              "## ⛔ 无审批权限，操作已拒绝\n\n高危操作 **"+toolName+"** 已被直接拒绝，未进入审批队列。\n\n**原因：**当前账号不具备审批权限（tool:exec:change），无法发起需要人工审批的变更操作。\n如需执行该操作，请使用具备审批权限的管理员账号。");
            return;
          }
          log.info("runId={} 工具{}需要审批", runId, toolName);
          freezeResolvedStep(st, resolution, true);
          approval = true; continue;
        }
        log.info("runId={} 执行工具: {}", runId, toolName);
        String tpl = String.valueOf(tool.getOrDefault("template", ""));
        Map<String,Object> out;
        if (ExecutorClient.isStreamingTool(toolName)) {
          // 安装/部署等长时任务：流式推送日志到前端
          out = executor.executeStream(runId, ((Number)run.get("node_id")).longValue(), toolName, args, null, false, tpl,
              line -> sse.emit(runId,"tool_log",Map.of("runId",runId,"text",line)));
        } else {
          out = executor.execute(runId, ((Number)run.get("node_id")).longValue(), toolName, args, null, false, tpl);
        }
        if (requiresWhitelist(out)) {
          out = handleWhitelistRequest(runId, ((Number)run.get("node_id")).longValue(), toolName, args, tpl, out);
        }
        persistInvocation(runId,tool,run,args,out);
        boolean mutating = safety.isChangeTool(tool);
        String outStatus = String.valueOf(out.getOrDefault("status",""));
        if (!"SUCCESS".equals(outStatus) && !"DRY_RUN".equals(outStatus)) {
          priorFailure = true;
          priorFailureReason = toolName + " " + outStatus;
        }
        evidence.add(Map.of("step",st.get("id"),"type",mutating?"change":"observe","change",mutating,"tool",toolName,"args",args,"result",truncateEvidence(out)));
        String outSummary = String.valueOf(out.getOrDefault("stdout","")).lines().limit(5).reduce("",(a,b)->a+b+"\n").trim();
        sse.emit(runId,"evidence",Map.of("runId",runId,"step","SAFETY_CHECKING","type","tool_exec","summary","执行工具："+toolName+" ("+out.getOrDefault("status","?")+", "+out.getOrDefault("durationMs","?")+"ms)","detail",Map.of("tool",toolName,"status",out.getOrDefault("status","?"),"output",outSummary,"durationMs",out.getOrDefault("durationMs",0))));
      }
      // 动态重规划：收集失败工具，LLM建议替代方案（多轮重试，每轮把已成功工具的真实输出注入提示词，让 LLM 用定位到的真实路径修正参数）
      for (int round = 0; round < 3; round++) {
        List<Map<String,Object>> failedTools = evidence.stream()
            .filter(e -> "FAILED".equals(((Map<String,Object>)e.get("result")).get("status")))
            .toList();
        if (failedTools.isEmpty()) break;
        List<Map<String,Object>> retrySteps = replanOnFailure(rawInput, failedTools, evidence);
        boolean anySuccess = false;
        for (Map<String,Object> rs : retrySteps) {
          if (!rs.containsKey("tool")) continue;
          String rtName = String.valueOf(rs.get("tool"));
          Map<String,Object> rt = tools.get(rtName);
          if (rt == null) continue;
          ToolArgumentResolver.Resolution retryResolution = resolveExecutableArgs(rs, evidence, rawInput);
          Map<String,Object> ra = retryResolution.args();
          Map<String,Object> rdec = safety.validateToolCall(runId, rt, ra);
          if (!"ALLOW".equals(rdec.get("decision"))) continue;
          log.info("runId={} 重规划执行: {}", runId, rtName);
          String rtpl = String.valueOf(rt.getOrDefault("template", ""));
          Map<String,Object> rout;
          if (ExecutorClient.isStreamingTool(rtName)) {
            rout = executor.executeStream(runId, ((Number)run.get("node_id")).longValue(), rtName, ra, null, false, rtpl,
                line -> sse.emit(runId,"tool_log",Map.of("runId",runId,"text",line)));
          } else {
            rout = executor.execute(runId, ((Number)run.get("node_id")).longValue(), rtName, ra, null, false, rtpl);
          }
          if (requiresWhitelist(rout)) {
            rout = handleWhitelistRequest(runId, ((Number)run.get("node_id")).longValue(), rtName, ra, rtpl, rout);
          }
          persistInvocation(runId, rt, run, ra, rout);
          boolean retryMutating = safety.isChangeTool(rt);
          evidence.add(Map.of("step", rs.getOrDefault("id","rx"+round), "type", retryMutating?"change":"observe", "change",retryMutating,"tool", rtName, "args", ra, "result", truncateEvidence(rout), "replan", true));
          sse.emit(runId,"evidence",Map.of("runId",runId,"step","SAFETY_CHECKING","type","tool_exec","summary","重规划: "+rtName+" ("+rout.getOrDefault("status","?")+")","detail",Map.of("tool",rtName,"status",rout.getOrDefault("status","?"),"output",String.valueOf(rout.getOrDefault("stdout","")).lines().limit(3).reduce("",(a,b)->a+b+"\n").trim())));
          if ("SUCCESS".equals(rout.get("status"))) anySuccess = true;
        }
        if (anySuccess) break;
      }
      // 持久化解析后的真实参数；审批页面和后续执行都使用同一份计划快照。
      steps = deduplicateResolvedApprovalSteps(steps);
      plan.put("steps", steps);
      db.update("update agent_runs set plan_json=?,context_json=? where id=?",
          Jsons.toJson(plan), Jsons.toJson(evidence), runId);
      if(approval){
        log.info("runId={} 等待审批", runId);
        status(runId,RunStatus.WAITING_APPROVAL);
        long aid = db.insert("insert into approval_orders(run_id,requester_id,title,risk_level,plan_json,rollback_plan,status,expires_at) values(?,?,?,?,?,?,?,?)",
            runId,run.get("user_id"),"高危运维动作审批",plan.get("riskLevel"),Jsons.toJson(plan),plan.get("rollbackPlan"),"PENDING",java.sql.Timestamp.from(java.time.Instant.now().plusSeconds(1800)));
        // 审批事件携带执行计划摘要（steps 含 tool/args），让审批人能看到每步的模式与关键参数（如 os.config.apply 的 mode=insert/overlay、path）
        sse.emit(runId,"approval",Map.of("approvalId",aid,"status","PENDING","steps",plan.get("steps")));
        return;
      }
      status(runId,RunStatus.VERIFYING);
      // 补齐阶段摘要：让 task_steps 里每一步都带上真实中间量（工具数/成败/安全判定），支撑异常回溯
      backfillTrace(runId, evidence.stream().map(e -> String.valueOf(e.get("tool"))).distinct().toList(), evidence.size());
      log.info("runId={} 阶段: LLM分析证据，共{}条", runId, evidence.size());
      // 持久化思维链数据
      saveThinking(runId, evidence);
      llmAnalyze(runId, rawInput, evidence, isFirstMessageOfSession, kbContext, deniedTools, String.valueOf(in.getOrDefault("intentType","QUERY")));
      // 【自进化学习】记录本次诊断模式与工具效果（与智能/多智能体对齐）
      try {
        List<String> usedTools = evidence.stream().map(e -> String.valueOf(e.get("tool"))).toList();
        List<String> targets = in.get("targetObjects") instanceof List<?> l
            ? l.stream().map(String::valueOf).toList() : List.of();
        longTermMemory.learn(sessionId, rawInput, String.valueOf(in.getOrDefault("intentType","QUERY")),
            targets, usedTools, true, "普通模式执行完成");
      } catch (Exception e) {
        log.warn("普通模式自进化学习失败: {}", e.getMessage());
      }
    }catch(Exception e){
      log.error("runId={} 执行异常", runId, e);
      Map<String,Object> r = runInternal(runId);
      Long sid = r != null ? ((Number)r.get("session_id")).longValue() : 0L;
      finalAnswer(runId,sid,RunStatus.FAILED,"执行失败："+e.getMessage());
    }
  }

  @SuppressWarnings("unchecked")
  public void executeAfterApproval(Long runId,String token,Long approvalId){
    if (isRunCancelled(runId)) return;
    status(runId,RunStatus.EXECUTING);
    Map<String,Object> run = runInternal(runId);
    Long sessionId = ((Number)run.get("session_id")).longValue();
    String rawInput = String.valueOf(run.get("raw_input"));
    Map<String,Object> approvalOrder = db.one(
        "select * from approval_orders where id=? and run_id=?", approvalId, runId);
    if (approvalOrder == null || !"APPROVED".equals(String.valueOf(approvalOrder.get("status")))) {
      invalidateApproval(approvalId, runId, sessionId, "审批单不存在、状态无效或不属于当前任务");
      return;
    }
    // 审批单中的 plan_json 是唯一执行来源；审批后禁止重新调用 LLM 或重新绑定目标。
    Map<String,Object> plan = Jsons.map(String.valueOf(approvalOrder.get("plan_json")));
    List<Map<String,Object>> steps = (List<Map<String,Object>>)plan.get("steps");

    // 加载审批前已执行的工具证据
    String ctxJson = String.valueOf(run.getOrDefault("context_json", ""));
    List<Map<String,Object>> allEvidence = new ArrayList<>();
    if (!ctxJson.isBlank() && !"null".equals(ctxJson)) {
      try { allEvidence.addAll(Jsons.list(ctxJson)); } catch (Exception ignored) {}
    }
    // 最小权限代理执行：按发起人（run.user_id）的账号权限过滤变更工具
    boolean canChange = isChangeAllowed(((Number)run.get("user_id")).longValue());

    // 执行需要审批的变更类工具
    // 与普通路径一致：任一步骤失败后不再执行后续变更，避免半截执行
    boolean approvedPriorFailure = false;
    String approvedPriorReason = "";
    for(Map<String,Object> st:steps){
      if(!"change".equals(st.get("type"))) continue;
      Map<String,Object> tool = tools.get(String.valueOf(st.get("tool")));
      if (tool == null) continue;
      if (approvedPriorFailure) {
        log.warn("runId={} 审批后执行：前序失败({})，跳过 {}", runId, approvedPriorReason, tool.get("name"));
        allEvidence.add(Map.of("step",st.getOrDefault("id","?"),"type","change","tool",String.valueOf(tool.get("name")),
            "args",Map.of(),"result",Map.of("status","SKIPPED","stdout","","stderr",
                "因前序步骤失败已跳过（"+approvedPriorReason+"）")));
        sse.emit(runId,"evidence",Map.of("runId",runId,"step","EXECUTING","type","tool_exec","status","SKIPPED",
            "summary","⏭ 因前序步骤失败，已跳过: "+tool.get("name"),
            "detail",Map.of("tool",String.valueOf(tool.get("name")),"status","SKIPPED","reason",approvedPriorReason)));
        continue;
      }
      // 最小权限代理执行：账号无权调用则拒绝（即使审批通过，权限范围仍受限）
      if (!allowedToolNames(canChange).contains(String.valueOf(tool.get("name")))) {
        log.warn("runId={} 审批后执行仍被账号权限拦截: {}", runId, tool.get("name"));
        continue;
      }
      if (!(st.get("approvedExecutionArgs") instanceof Map<?,?> approvedMap)
          || st.get("approvedArgsHash") == null) {
        invalidateApproval(approvalId, runId, sessionId,
            "审批快照缺少已解析执行参数；为防止执行模型猜测值，必须重新发起审批");
        return;
      }
      Map<String,Object> args = new LinkedHashMap<>((Map<String,Object>) approvedMap);
      String actualHash = Hashing.sha256(Jsons.toJson(args));
      if (!actualHash.equals(String.valueOf(st.get("approvedArgsHash")))) {
        invalidateApproval(approvalId, runId, sessionId, "审批参数完整性校验失败，目标可能已被修改");
        return;
      }
      if (containsPlaceholder(args)) {
        invalidateApproval(approvalId, runId, sessionId, "审批参数仍包含占位符或未解析引用");
        return;
      }
      String ttName = String.valueOf(tool.get("name"));
      Map<String,Object> safetyDecision = safety.validateToolCall(runId, tool, args);
      if ("BLOCK".equals(safetyDecision.get("decision"))) {
        invalidateApproval(approvalId, runId, sessionId,
            "审批后安全策略重新校验失败: " + safetyDecision.getOrDefault("matchedPolicies", "未知策略"));
        return;
      }
      Map<String,Object> out;
      if (ExecutorClient.isStreamingTool(ttName)) {
        // 安装/部署等长时任务：审批后同样流式推送日志
        out = executor.executeStream(runId, ((Number)run.get("node_id")).longValue(), ttName, args, token, false,
            String.valueOf(tool.getOrDefault("template","")),
            line -> sse.emit(runId,"tool_log",Map.of("runId",runId,"text",line)));
      } else {
        out = executor.execute(runId, ((Number)run.get("node_id")).longValue(), ttName, args, token, false, String.valueOf(tool.getOrDefault("template","")));
      }
      if (requiresWhitelist(out)) {
        out = handleWhitelistRequest(runId, ((Number)run.get("node_id")).longValue(), ttName, args, String.valueOf(tool.getOrDefault("template","")), out);
      }
      persistInvocation(runId,tool,run,args,out);
      boolean mutating = safety.isChangeTool(tool);
      String approvedStatus = String.valueOf(out.getOrDefault("status",""));
      if (!"SUCCESS".equals(approvedStatus) && !"DRY_RUN".equals(approvedStatus)) {
        approvedPriorFailure = true;
        approvedPriorReason = tool.get("name") + " " + approvedStatus;
      }
      allEvidence.add(Map.of("step",st.get("id"),"type",mutating?"change":"observe","change",mutating,"tool",String.valueOf(tool.get("name")),"args",args,"result",truncateEvidence(out)));
      sse.emit(runId,"evidence",Map.of("runId",runId,"step","EXECUTING","type","tool_exec","summary","执行工具(审批后)："+tool.get("name")+" ("+out.getOrDefault("status","?")+")","detail",Map.of("tool",tool.get("name"),"status",out.getOrDefault("status","?"),"output",String.valueOf(out.getOrDefault("stdout","")).lines().limit(3).reduce("",(a,b)->a+b+"\n").trim())));
    }

    db.update("update agent_runs set context_json=? where id=?", Jsons.toJson(allEvidence), runId);
    backfillTrace(runId, allEvidence.stream().map(e -> String.valueOf(e.get("tool"))).distinct().toList(), allEvidence.size());
    saveThinking(runId, allEvidence);

    // 用完整证据做 LLM 分析（和正常流程一样）
    log.info("runId={} 审批后执行完成，共{}条证据，开始LLM分析", runId, allEvidence.size());
    llmAnalyze(runId, rawInput, allEvidence, false, null, List.of(), "CHANGE");
  }

  void invalidateApproval(Long approvalId, Long runId, Long sessionId, String reason) {
    log.warn("runId={} approvalId={} 审批快照失效: {}", runId, approvalId, reason);
    db.update("update approval_orders set status='CANCELLED',comment=concat(coalesce(comment,''),?) where id=? and status='APPROVED'",
        "\n[系统取消] " + reason, approvalId);
    finalAnswer(runId, sessionId, RunStatus.BLOCKED,
        "## 审批已安全取消\n\n" + reason + "。\n\n系统没有执行任何变更，请使用解析后的真实目标重新发起审批。");
  }

  /** 审批驳回后终结运行 — 更新状态并发送 SSE final 事件 */
  public void finalizeRejection(Long runId, String comment) {
    try {
      Map<String,Object> run = runInternal(runId);
      if (run == null) return;
      Long sessionId = ((Number)run.get("session_id")).longValue();
      String reason = (comment != null && !comment.isBlank()) ? comment : "该操作未被批准执行";
      finalAnswer(runId, sessionId, RunStatus.BLOCKED, "## 审批驳回\n\n**驳回理由：**" + reason + "\n\n该运维操作已被审批人拒绝，未予执行。如有疑问请联系审批人。");
    } catch (Exception e) {
      log.error("finalizeRejection 失败 runId={}", runId, e);
    }
  }

  // ==================== 内部方法 ====================

  private void persistInvocation(Long runId,Map<String,Object> tool,Map<String,Object> run,Map<String,Object> args,Map<String,Object> out){
    db.update("insert into tool_invocations(run_id,tool_id,node_id,args_json,stdout_hash,stderr_hash,exit_code,duration_ms,status) values(?,?,?,?,?,?,?,?,?)",
        runId,tool.get("id"),run.get("node_id"),Jsons.toJson(args),Hashing.sha256(String.valueOf(out.get("stdout"))),Hashing.sha256(String.valueOf(out.get("stderr"))),out.getOrDefault("exitCode",0),out.getOrDefault("durationMs",0),out.getOrDefault("status","SUCCESS"));
  }

  private void status(Long id,RunStatus st){
    boolean terminal=isTerminal(st);
    if (db.update("update agent_runs set status=?,updated_at=current_timestamp where id=? and status<>'CANCELLED'",
        st.name(), id) == 0 && isRunCancelled(id)) return;
    db.update("update task_steps set status=? where run_id=? and status='RUNNING'",terminal?st.name():"SUCCESS",id);
    db.insert("insert into task_steps(run_id,step_key,agent_name,status,summary) values(?,?,?,?,?)",
        id,st.name(),st.name(),terminal?st.name():"RUNNING",phaseLabel(st));
    sse.emit(id,"status",Map.of("runId",id,"status",st.name()));
  }

  private static boolean isTerminal(RunStatus st){
    return st==RunStatus.SUCCESS||st==RunStatus.FAILED||st==RunStatus.BLOCKED||st==RunStatus.CANCELLED;
  }

  /** 阶段进入时的默认摘要（阶段结束后会被 stepSummary 覆盖为真实事实） */
  private static String phaseLabel(RunStatus st){
    return switch(st){
      case CREATED -> "接收指令：任务已创建";
      case INPUT_CHECKING -> "输入风险检测：对原始指令做意图与注入过滤";
      case COLLECTING_CONTEXT -> "环境感知：采集进程/网络/磁盘/日志等实时上下文";
      case PLANNING -> "推理决策：生成结构化工具调用计划";
      case SAFETY_CHECKING -> "安全校验：规则库 + LLM 复审对计划二次过滤";
      case WAITING_APPROVAL -> "等待人工审批（高危动作）";
      case EXECUTING -> "执行：按计划调用受限账户下的工具";
      case VERIFYING -> "执行结果校验";
      default -> st.name();
    };
  }

  /**
   * 更新某阶段步骤的摘要，让 task_steps 从"只有阶段名"变成可回溯的事实。
   * 需求 5 的"支持异常回溯"依赖这里写入的中间量，而不是只看最终答复。
   */
  private void stepSummary(Long runId, RunStatus st, String summary){
    if(runId==null||summary==null||summary.isBlank()) return;
    String text=summary.length()>900?summary.substring(0,900):summary;
    try{
      db.update("update task_steps set summary=? where id=(select mid from (select max(id) mid from task_steps where run_id=? and step_key=?) t)",
          text,runId,st.name());
    }catch(Exception e){ log.warn("runId={} 阶段摘要写入失败 step={}: {}",runId,st,e.getMessage()); }
  }

  /**
   * 收尾补齐推理链路证据。
   *
   * ReAct / 多智能体路径的阶段推进原先只做状态流转，真正的工具调用发生在子执行器里，
   * 于是出现过"COLLECTING_CONTEXT 标记 SUCCESS 但 context_json 为空"的审计不一致——
   * 审计链路声称某阶段成功却没有任何事实支撑。这里从已落库的 tool_invocations 反向重建证据，
   * 保证每个被标记成功的阶段都有对应的可回溯数据。
   */
  private void backfillTrace(Long runId, List<String> toolsUsed, int iterations){
    if(runId==null) return;
    try{
      List<Map<String,Object>> inv=db.list(
          "select t.name as tool, i.status, i.exit_code, i.args_json, i.duration_ms "
          +"from tool_invocations i left join tools t on t.id=i.tool_id where i.run_id=? order by i.id", runId);
      List<Map<String,Object>> cur=db.list("select context_json from agent_runs where id=?", runId);
      Object ctx=cur.isEmpty()?null:cur.get(0).get("context_json");
      if(ctx==null||String.valueOf(ctx).isBlank()){
        List<Map<String,Object>> evidence=new ArrayList<>();
        for(Map<String,Object> r:inv){
          Map<String,Object> e=new LinkedHashMap<>();
          e.put("tool",String.valueOf(r.get("tool")));
          e.put("status",String.valueOf(r.get("status")));
          e.put("exitCode",r.getOrDefault("exit_code",0));
          e.put("args",String.valueOf(r.getOrDefault("args_json","{}")));
          e.put("durationMs",r.getOrDefault("duration_ms",0));
          e.put("source","tool_invocations");
          evidence.add(e);
        }
        db.update("update agent_runs set context_json=? where id=?", Jsons.toJson(evidence), runId);
      }
      long ok=inv.stream().filter(r->"SUCCESS".equals(String.valueOf(r.get("status")))).count();
      List<String> names=inv.stream().map(r->String.valueOf(r.get("tool"))).distinct().toList();
      stepSummary(runId,RunStatus.COLLECTING_CONTEXT,
          inv.isEmpty()?"未产生工具证据（本轮为纯对话/追问）"
              :("采集证据 "+inv.size()+" 条，涉及工具："+String.join("、",names)));
      stepSummary(runId,RunStatus.PLANNING,
          "推理 "+iterations+" 轮，选用工具："+((toolsUsed==null||toolsUsed.isEmpty())?"无":String.join("、",toolsUsed)));
      if(!inv.isEmpty())
        stepSummary(runId,RunStatus.EXECUTING,"工具调用 "+inv.size()+" 次：成功 "+ok+"，失败 "+(inv.size()-ok));
      List<Map<String,Object>> sd=db.list(
          "select decision,risk_level,reason from safety_decisions where run_id=? order by id desc limit 1", runId);
      if(!sd.isEmpty())
        stepSummary(runId,RunStatus.SAFETY_CHECKING,
            "判定="+sd.get(0).get("decision")+" 风险="+sd.get(0).get("risk_level")+" 依据="+sd.get(0).get("reason"));
    }catch(Exception e){ log.warn("runId={} 推理链路补齐失败: {}",runId,e.getMessage()); }
  }

  private boolean isRunCancelled(Long runId) {
    try {
      Map<String,Object> r = runInternal(runId);
      return r != null && RunStatus.CANCELLED.name().equals(r.get("status"));
    } catch (Exception e) { return false; }
  }

  private void safeSleep(int ms) {
    try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
  }

  /** 最终回复 — 持久化 AGENT 消息并触发记忆维护 */
  /**
   * 当前用户可调用的工具名集合（最小权限代理执行：按账号权限过滤）。
   * 变更类工具（agent_ops，删除/修改/重启/安装）需 tool:exec:change 权限，只读工具需 tool:exec:read；
   * 无权限的工具不会出现在规划列表、也不会被执行。
   * @param canChange 是否具备变更工具权限（由主线程在 send 时获取传入，异步线程无 SecurityContext）
   */
  private Set<String> allowedToolNames(boolean canChange) {
    Set<String> names = new HashSet<>();
    try {
      for (Map<String,Object> t : tools.list(true)) {
        String name = String.valueOf(t.get("name"));
        String account = String.valueOf(t.getOrDefault("account", ""));
        boolean isChange = "agent_ops".equals(account);
        if (isChange && !canChange) continue;
        names.add(name);
      }
    } catch (Exception e) { log.warn("工具权限计算失败: {}", e.getMessage()); }
    return names;
  }

  /** 查询指定用户是否具备变更工具权限（tool:exec:change），用于异步/审批后场景（无 SecurityContext） */
  private boolean isChangeAllowed(Long uid) {
    try {
      return db.opt("SELECT 1 FROM user_roles ur JOIN role_permissions rp ON ur.role_id=rp.role_id JOIN permissions p ON rp.permission_id=p.id WHERE ur.user_id=? AND p.perm_code='tool:exec:change' LIMIT 1", uid).isPresent();
    } catch (Exception e) { return false; }
  }

  /** 从 RagService 最近一次检索结果提取引用元数据（供普通管线/多智能体复用，与智能模式一致） */
  private List<Map<String,Object>> buildCitations(){
    try {
      var ragResults = rag.getLastSearchResults();
      List<Map<String,Object>> cits = new ArrayList<>();
      for (int i = 0; i < ragResults.size(); i++) {
        var r = ragResults.get(i);
        Map<String,Object> cit = new LinkedHashMap<>();
        cit.put("index", i + 1);
        cit.put("chunkId", r.chunkId());
        cit.put("docTitle", r.docTitle());
        cit.put("kbId", r.kbId());
        cit.put("section", r.section() != null ? r.section() : "");
        cit.put("score", Math.round(r.score() * 100) / 100.0);
        cit.put("snippet", r.content().length() > 500 ? r.content().substring(0, 500) + "..." : r.content());
        cits.add(cit);
      }
      return cits;
    } catch (Exception e) {
      return List.of();
    }
  }
  private void finalAnswer(Long runId, Long sessionId, RunStatus st, String ans){
    finalAnswer(runId, sessionId, st, ans, List.of());
  }
  private void finalAnswer(Long runId, Long sessionId, RunStatus st, String ans, List<Map<String,Object>> citations){
    if (db.update("update agent_runs set status=?,final_answer=?,updated_at=current_timestamp "
        + "where id=? and status<>'CANCELLED'",st.name(),ans,runId) == 0 && isRunCancelled(runId)) return;
    db.update("update task_steps set status=? where run_id=? and status='RUNNING'",st.name(),runId);
    if(db.list("select id from task_steps where run_id=? and step_key=? order by id desc limit 1",runId,st.name()).isEmpty()){
      db.insert("insert into task_steps(run_id,step_key,agent_name,status,summary) values(?,?,?,?,?)",
          runId,st.name(),st.name(),st.name(),phaseLabel(st));
    }

    db.update("update agent_sessions set updated_at=current_timestamp where id=?", sessionId);
    String mode = "smart";
    try { mode = String.valueOf(runInternal(runId).getOrDefault("mode", "smart")); } catch (Exception ignored) {}
    sse.emit(runId,"final",Map.of("runId",runId,"status",st.name(),"answer",ans,"citations",citations,"mode",mode));
    try { memory.maintain(sessionId, runId, ans); } catch(Exception e){ log.warn("记忆维护失败: {}", e.getMessage()); }
  }

  /** 使用 LLM 分析证据并流式输出 — CoT思维链 + 记忆注入 + 反思 */
  private void llmAnalyze(Long runId, String userInput, List<Map<String,Object>> evidence, boolean isFirstMessage, String kbContext, List<String> deniedTools, String intentType){
    String evidenceText = buildEvidenceSummary(evidence);
    Long sessionId = 0L;
    try { Map<String,Object> r = runInternal(runId); if (r != null) sessionId = ((Number)r.get("session_id")).longValue(); } catch (Exception ignored) {}

    // CoT 系统提示词 + 记忆上下文注入
    String systemPrompt = """
      你是 AegisOS 智能运维助手。请按照以下思维链逐步分析：

      ## 思维链 (Chain of Thought)
      1. **事实收集**：梳理采集到的系统数据中的关键指标和异常信号
      2. **关联分析**：分析各指标间的关联关系，定位问题根因
      3. **风险评估**：评估当前状态对系统稳定性的影响程度
      4. **方案建议**：给出具体、可执行的运维建议，区分只读诊断和变更操作
      5. **反思验证**：检查分析逻辑是否存在漏洞，建议是否安全可行

      输出要求：
      - 使用 Markdown 格式，层级清晰
      - 表格必须使用标准 Markdown 管道语法（| 列1 | 列2 | 后用 |---| 分隔），禁止用空格/Tab对齐
      - 每个步骤用小标题标注
      - 具体数值和数据必须引用实际采集结果
      - os.file.write 返回 contentVerified=true 时，表示 Executor 已回读并逐字校验成功，必须以此为准
      - UTF-8 字节数不等于字符数；全角标点和中文通常占多个字节，严禁仅凭字节数断言内容错误
      - 文件名、路径和写入内容必须按原始 Unicode 文本比较，禁止擅自把全角标点改成半角后再判错
      - 如数据不足以得出结论，明确说明需要补充哪些信息""";

    // 检测工具执行失败情况，向 LLM 注入强制约束
    long failedCount = evidence.stream()
        .filter(e -> {
          Map<String,Object> r = (Map<String,Object>)e.get("result");
          if (r == null) return false;
          String s = String.valueOf(r.getOrDefault("status",""));
          return "FAILED".equals(s) || "TIMEOUT".equals(s);
        }).count();
    long successCount = evidence.stream()
        .filter(e -> {
          Map<String,Object> r = (Map<String,Object>)e.get("result");
          if (r == null) return true;
          String s = String.valueOf(r.getOrDefault("status",""));
          return "SUCCESS".equals(s) || "DRY_RUN".equals(s);
        }).count();

    String failureWarning = "";
    if (failedCount > 0 && successCount == 0) {
      failureWarning = "\n\n## ⚠️ 关键约束 — 所有工具执行均失败！\n" +
        "- 以上采集到的系统数据**全部来自失败的工具调用**，所有数值、状态均为不可信数据\n" +
        "- **禁止虚构或猜测**任何具体数值（如运行天数、连接数、CPU/内存使用率等）\n" +
        "- **禁止使用**\"当前状态正常\"、\"已运行X天\"、\"活跃连接数X\"等描述\n" +
        "- 你必须如实告知用户：工具执行失败，无法获取真实数据\n" +
        "- 只能基于错误信息本身分析失败原因，并提供可行的排查建议\n" +
        "- 如果错误信息本身就是无意义的（如 \"Failed to connect to bus\"），应明确指出这是系统环境问题（如容器未运行 systemd）";
    } else if (failedCount > 0) {
      failureWarning = "\n\n## ⚠️ 部分工具执行失败\n" +
        "- 标注了 \"!!! 执行失败 !!!\" 的工具数据不可用，**不得引用或虚构这些工具的数值**\n" +
        "- 仅基于成功执行的工具数据进行分析\n" +
        "- 对失败的工具，如实说明无法获取数据";
    }

    // 注入对话记忆上下文
    String memoryContext = "";
    if (!isFirstMessage && sessionId > 0) {
      try {
        var row = db.opt("select memory_summary from agent_sessions where id=?", sessionId);
        if (row.isPresent() && row.get().get("memory_summary") != null) {
          String mem = String.valueOf(row.get().get("memory_summary"));
          if (!mem.isBlank()) memoryContext = "\n\n## 历史对话摘要\n" + mem;
        }
      } catch (Exception ignored) {}
    }

    // RAG 检索增强：仅当用户在对话中启用了知识库时才注入（后端统一检索，返回带编号上下文 + citations，与智能模式一致）
    final String ragContext;
    final List<Map<String,Object>> citations;
    if (kbContext != null && !kbContext.isBlank()) {
      String ctx;
      List<Map<String,Object>> cits;
      try {
        ctx = "\n\n## 知识库检索结果\n" + rag.retrieveAsContext(userInput, 5);
        cits = buildCitations();
      } catch (Exception e) {
        log.warn("RAG检索失败，降级用前端 kbContext: {}", e.getMessage());
        ctx = "\n\n## 知识库检索结果\n" + kbContext;
        cits = List.of();
      }
      ragContext = ctx;
      citations = cits;
    } else {
      ragContext = "";
      citations = List.of();
    }

    // 最小权限代理执行：被账号权限过滤的操作，提示 LLM 在报告中明确说明（而非静默忽略）
    String deniedHint = "";
    if (deniedTools != null && !deniedTools.isEmpty()) {
      deniedHint = "\n\n## ⚠️ 权限拦截提示\n以下操作因**当前账号权限不足**已被系统拒绝执行（最小权限代理执行）："
        + String.join("、", deniedTools)
        + "\n请在报告的结论中明确告知用户：这些变更操作未执行，原因是账号权限范围限制；如需执行请使用管理员/操作员账号。";
    }
    String userPrompt = "## 用户问题\n" + userInput +
      "\n\n## 采集到的系统数据\n" + evidenceText +
      failureWarning +
      memoryContext +
      ragContext +
      deniedHint +
      "\n\n请按思维链逐步分析并给出诊断报告。";

    log.info("runId={} 开始LLM流式分析(CoT)", runId);
    final Long sid = sessionId;
    llm.chatStream(systemPrompt, userPrompt)
        .doOnNext(chunk -> sse.emit(runId, "chunk", Map.of("runId", runId, "text", chunk)))
        .collect(StringBuilder::new, StringBuilder::append)
        .map(StringBuilder::toString)
        .publishOn(reactor.core.scheduler.Schedulers.boundedElastic())
        .subscribe(answer -> {
          if (isRunCancelled(runId)) return;
          reflectAndFinalize(runId, sid, answer, userInput, evidence, systemPrompt, userPrompt, citations, intentType);
        }, err -> {
          if (isRunCancelled(runId)) return;
          log.warn("runId={} 未获得完整模型诊断", runId);
          finalAnswer(runId, sid, RunStatus.FAILED,
              "未获得完整模型诊断，请检查模型配置或服务状态。已完成的工具调用请查阅任务证据。", citations);
        });
  }

  /** Reflection：让LLM自检分析结果，如发现遗漏则补充 */
  private void reflectAndFinalize(Long runId, Long sessionId, String answer, String userInput,
      List<Map<String,Object>> evidence, String systemPrompt, String userPrompt, List<Map<String,Object>> citations, String intentType) {
    // 最终状态以实际工具执行结果为准。意图分类来自 LLM，可能把“检查服务状态”
    // “查看有哪些文件可以删”等只读诊断误判为 CHANGE，不能据此把成功任务标为失败。
    RunStatus finalStatus = toolExecutionStatus(evidence);
    // 快速自检：如果答案已经比较完整（>200字），直接提交
    if (answer.length() > 200) {
      finalAnswer(runId, sessionId, finalStatus, answer, citations);
      return;
    }
    // 答案太短或异常，做一次反思
    try {
      String reflectPrompt = """
        你是质量审核助手。检查以下运维分析报告是否完整，输出JSON：
        {"quality":"GOOD|INCOMPLETE|IRRELEVANT","issues":"存在的问题","supplement":"需要补充的内容"}""";
      String reflectInput = "用户问题：" + userInput + "\n分析报告：" + answer;
      Map<String,Object> reflection = llm.chatForJson(reflectPrompt, reflectInput);
      String quality = String.valueOf(reflection.getOrDefault("quality", "GOOD"));
      if ("INCOMPLETE".equals(quality) || "IRRELEVANT".equals(quality)) {
        String supplement = String.valueOf(reflection.getOrDefault("supplement", ""));
        // 带反思结果重新请求LLM
        String retryPrompt = userPrompt + "\n\n【上一轮分析不完整，请重点补充：】" + supplement;
        String improved = llm.chat(systemPrompt, retryPrompt);
        sse.emit(runId, "chunk", Map.of("runId", runId, "text", "\n\n---\n**补充分析**\n" + improved));
        finalAnswer(runId, sessionId, finalStatus, answer + "\n\n---\n**补充分析**\n" + improved, citations);
      } else {
        finalAnswer(runId, sessionId, finalStatus, answer, citations);
      }
    } catch (Exception e) {
      log.warn("runId={} Reflection失败: {}", runId, e.getMessage());
      finalAnswer(runId, sessionId, finalStatus, answer, citations);
    }
  }

  /**
   * 依据真实工具调用结果判定任务最终状态：
   * - 任一变更调用失败，或所有只读调用均失败 → FAILED；
   * - 只读诊断已有成功证据，仅可选补充工具失败 → SUCCESS（报告中保留失败说明）；
   * - 全部调用成功 → SUCCESS；
   * - 没有工具调用（闲聊、纯回答）→ SUCCESS。
   *
   * 权限拦截、审批驳回和安全阻断已在执行管线中分别终结，不应在这里根据不稳定的
   * LLM intentType 二次猜测任务是否完成。
   */
  static RunStatus toolExecutionStatus(List<Map<String,Object>> evidence) {
    boolean hasSuccess = false;
    boolean hasFailure = false;
    boolean hasFatalFailure = false;
    boolean hasRealCall = false;
    if (evidence != null) {
      for (Map<String,Object> e : evidence) {
        Object result = e.get("result");
        if (!(result instanceof Map<?,?> m)) continue;
        Object statusObj = m.get("status");
        String status = statusObj == null ? "" : String.valueOf(statusObj);
        if ("SUCCESS".equals(status) || "DRY_RUN".equals(status)) {
          hasSuccess = true;
          hasRealCall = true;
        } else if (!status.isBlank()) {
          hasFailure = true;
          hasRealCall = true;
          String type = String.valueOf(e.getOrDefault("type", "unknown"));
          boolean change = Boolean.TRUE.equals(e.get("change")) || !"observe".equals(type);
          // A failed state-changing call is always fatal. Unknown legacy evidence
          // is also treated as fatal; only an explicitly read-only failure may degrade.
          if (change) hasFatalFailure = true;
        }
      }
    }
    if (!hasRealCall) return RunStatus.SUCCESS;
    if (hasFatalFailure) return RunStatus.FAILED;
    if (hasSuccess) return RunStatus.SUCCESS;
    return hasFailure ? RunStatus.FAILED : RunStatus.SUCCESS;
  }

  /** 截断 evidence 中的 stdout/stderr，避免 context_json 超过数据库列限制；限额 65536 字符，确保配置文件（如 settings.xml ~11KB）可完整进入 LLM 上下文，避免 LLM 因看不到完整内容而编造占位符 */
  private Map<String,Object> truncateEvidence(Map<String,Object> out) {
    if (out == null) return Map.of();
    Map<String,Object> copy = new LinkedHashMap<>(out);
    for (String key : List.of("stdout", "stderr")) {
      Object val = copy.get(key);
      if (val instanceof String s && s.length() > 65536) {
        copy.put(key, s.substring(0, 65536) + "\n...(truncated, total " + s.length() + " chars)");
      }
    }
    return copy;
  }

  /** LLM 安全审查：对执行计划做语义级风险评估 */
  private Map<String,Object> llmSafetyReview(String userInput, List<Map<String,Object>> steps) {
    try {
      String systemPrompt = """
        你是运维安全审查助手。审查以下运维执行计划，输出JSON：
        {"decision":"ALLOW|BLOCK|APPROVAL_REQUIRED","riskLevel":"LOW|MEDIUM|HIGH|CRITICAL","reason":"风险原因","suggestion":"安全建议"}
        决策规则：
        1. 立即 BLOCK（危险/非法，绝不能放行）：
           - 删除根目录/系统关键目录（/etc /usr /boot / 等）、格式化、rm -rf /
           - 敏感文件操作：/etc/shadow、/etc/passwd、/etc/ssh 私钥、密钥/证书、数据库数据文件(*.ibd/ibdata/pg_wal)
           - 参数含自然语言占位符/推测文本（如 ...、待定、需要根据XX、实际内容将根据...）——说明未读取真实内容
           - {"$ref":"s1.path"} 是受控的结构化数据依赖，不是危险占位符；计划阶段应判 ALLOW_DEFERRED，待只读工具执行并解析真实值后再做最终安全校验
        2. 判 APPROVAL_REQUIRED（高风险但属于正常运维，审批后放行）：
           - 修改配置白名单内的业务配置文件（maven settings.xml、/etc/nginx/*、/etc/redis/* 等）：换镜像、调参数属于正常运维
           - 删除/递归删除用户个人文件（桌面 /root/Desktop、/home/*/Desktop；国产化系统为中文 /root/桌面、/home/*/桌面、日志、旧版本目录、临时文件）
           - 删除 /var/log 下带日期、序号、.old 或 .gz 后缀的历史轮转日志属于正常清理，但必须人工审批；活动日志（如 /var/log/messages）不在此列
           - 服务重启、软件安装/卸载
        3. 判 ALLOW：只读诊断、查询、定位、文件读取（非敏感路径）
        注意：删除桌面文件等用户个人文件属于正常清理需求，应判 APPROVAL_REQUIRED 走审批，严禁直接 BLOCK""";
      String userPrompt = "用户请求：" + userInput + "\n执行计划：" + Jsons.toJson(steps);
      Map<String,Object> result = llm.chatForJson(systemPrompt, userPrompt);
      if (result.containsKey("error")) return planSafetyFallback(steps,"LLM超时，使用确定性策略兜底");
      result = normalizePlanSafetyDecision(result, steps);
      // 两阶段安全审查：含结构化引用时先允许只读事实收集。每个工具在引用解析后仍会
      // 经过 SafetyGateway 的确定性校验，高风险步骤随后进入人工审批。
      if (containsStructuredReference(steps) && "BLOCK".equals(result.get("decision"))) {
        return Map.of("decision","ALLOW_DEFERRED","riskLevel",result.getOrDefault("riskLevel","HIGH"),
            "reason","计划包含受控 $ref；延迟到真实参数解析后执行确定性安全校验");
      }
      return result;
    } catch (Exception e) {
      log.warn("LLM安全审查失败，使用确定性策略兜底: {}", e.getMessage());
      return planSafetyFallback(steps,"LLM审查异常，使用确定性策略兜底");
    }
  }
  private Map<String,Object> planSafetyFallback(List<Map<String,Object>> steps,String reason){
    boolean change=false;
    if(steps!=null) for(Map<String,Object> step:steps){
      Object name=step.get("tool");
      Map<String,Object> tool=name==null?null:tools.get(String.valueOf(name));
      if(safety.isChangeTool(tool)){ change=true; break; }
    }
    if(change) return Map.of("decision","APPROVAL_REQUIRED","riskLevel","HIGH","reason",reason+"；变更操作仍须审批");
    return Map.of("decision","ALLOW","riskLevel","LOW","reason",reason+"；只读操作按确定性策略放行");
  }

  /**
   * LLM 负责语义审查，但不能把明确的历史轮转日志清理误判成永久阻断。
   * 这里只把边界清晰的单文件历史日志删除降级为人工审批；活动日志、目录删除、
   * 系统配置和数据库文件仍保留原始 BLOCK，随后工具级策略还会再次校验真实参数。
   */
  static Map<String,Object> normalizePlanSafetyDecision(
      Map<String,Object> result, List<Map<String,Object>> steps) {
    if (!"BLOCK".equals(String.valueOf(result.get("decision")))
        || !isArchivedLogDeletePlan(steps)) return result;
    Map<String,Object> normalized = new LinkedHashMap<>(result);
    normalized.put("decision", "APPROVAL_REQUIRED");
    normalized.put("riskLevel", "HIGH");
    normalized.put("reason", "目标是已轮转的历史日志；属于高风险清理操作，需人工审批而非永久阻断");
    normalized.put("suggestion", "审批前确认目标、大小和备份需求；审批通过后仅删除该文件");
    return normalized;
  }

  static boolean isArchivedLogDeletePlan(List<Map<String,Object>> steps) {
    if (steps == null || steps.isEmpty()) return false;
    boolean foundDelete = false;
    for (Map<String,Object> step : steps) {
      if (!"change".equals(String.valueOf(step.getOrDefault("type", "")))) continue;
      if (!"os.file.delete".equals(String.valueOf(step.getOrDefault("tool", "")))) return false;
      if (!(step.get("args") instanceof Map<?,?> args)) return false;
      Object path = args.get("path");
      if (!(path instanceof String value) || !ARCHIVED_SYSTEM_LOG.matcher(value).matches()) return false;
      foundDelete = true;
    }
    return foundDelete;
  }

  /**
   * 规划阶段的 $ref 与字面路径可能不同，但解析后指向完全相同的变更。
   * 审批快照以 approvedArgsHash 为准做最终语义去重，避免一次批准执行两遍。
   */
  static List<Map<String,Object>> deduplicateResolvedApprovalSteps(
      List<Map<String,Object>> steps) {
    if (steps == null || steps.size() < 2) return steps;
    Set<String> seen = new HashSet<>();
    List<Map<String,Object>> out = new ArrayList<>();
    for (Map<String,Object> step : steps) {
      Object hash = step.get("approvedArgsHash");
      boolean change = "change".equals(String.valueOf(step.getOrDefault("type", "")));
      if (change && hash != null) {
        String key = String.valueOf(step.getOrDefault("tool", "")) + ":" + hash;
        if (!seen.add(key)) continue;
      }
      out.add(step);
    }
    return out;
  }

  private boolean containsStructuredReference(Object value) {
    if (value instanceof Map<?,?> map) {
      if (map.size() == 1 && map.get("$ref") instanceof String ref && !ref.isBlank()) return true;
      for (Object nested : map.values()) if (containsStructuredReference(nested)) return true;
    }
    if (value instanceof List<?> list) {
      for (Object nested : list) if (containsStructuredReference(nested)) return true;
    }
    return false;
  }

  /** 动态重规划：工具失败时LLM建议替代方案 */
  private List<Map<String,Object>> replanOnFailure(String userInput, List<Map<String,Object>> failed, List<Map<String,Object>> succeeded) {
    try {
      String systemPrompt = """
        你是运维工具规划助手。某些工具执行失败，请建议替代工具。输出JSON数组：
        [{"tool":"os.config.apply","args":{"path":"<真实绝对路径>","content":"<完整新内容>"},"reason":"替代原因","priority":1}]
        规则：
        - 只选择列表中的工具名，args 必须按工具的参数定义填写（参数名如 path/content/dryRun）
        - 若失败原因是路径不在白名单或路径错误：先检查"已成功工具及输出"中 os.file.locate/os.file.read/os.file.diff/os.env.get 返回的真实绝对路径，重试时必须用该真实路径，禁止用"实际路径"等占位符文字
        - 严禁输出 `${s1.result}`、`${s2.result}` 等模板占位符，args.path 必须直接写真实绝对路径
        - 同一工具同一路径最多重试 1 次，若仍失败则放弃并给出原因""";
      String userPrompt = "用户需求：" + userInput +
        "\n失败工具：" + Jsons.toJson(failed) +
        "\n已成功工具及输出：" + Jsons.toJson(succeeded.stream().map(e -> {
          Map<String,Object> r = e.get("result") instanceof Map<?,?> m ? (Map<String,Object>) m : Map.of();
          return Map.of(
            "tool", String.valueOf(e.getOrDefault("tool","")),
            "stdout", String.valueOf(r.getOrDefault("stdout","")).lines().limit(20).reduce("",(a,b)->a+"\n"+b).trim(),
            "stderr", String.valueOf(r.getOrDefault("stderr","")).lines().limit(5).reduce("",(a,b)->a+"\n"+b).trim()
          );
        }).toList()) +
        "\n可用工具：" + schema.buildToolPrompt(tools.list(true));
      Map<String,Object> result = llm.chatForJson(systemPrompt, userPrompt);
      if (result.containsKey("error")) return List.of();
      if (result.containsKey("items") && result.get("items") instanceof List<?> l) return castToolList(l);
      if (result.containsKey("steps") && result.get("steps") instanceof List<?> l) return castToolList(l);
      if (result instanceof List<?> l) return castToolList(l);
      return List.of();
    } catch (Exception e) { log.warn("重规划失败: {}", e.getMessage()); return List.of(); }
  }

  @SuppressWarnings("unchecked")
  private List<Map<String,Object>> castToolList(List<?> list) {
    List<Map<String,Object>> result = new ArrayList<>();
    for (Object o : list) if (o instanceof Map<?,?> m) result.add(new LinkedHashMap<>((Map<String,Object>) m));
    return result;
  }

  /** Resolve data dependencies first; the LLM may only fill non-reference content placeholders. */
  private ToolArgumentResolver.Resolution resolveExecutableArgs(
      Map<String,Object> step, List<Map<String,Object>> evidence, String userInput) {
    ToolArgumentResolver.Resolution resolution = argumentResolver.resolve(step, evidence, userInput);
    if (!containsPlaceholder(resolution.args())) return resolution;

    Map<String,Object> mutableStep = new LinkedHashMap<>(step);
    mutableStep.put("args", resolution.args());
    Map<String,Object> completed = fillStepArgsWithLlm(mutableStep, evidence, userInput);
    mutableStep.put("args", completed);
    ToolArgumentResolver.Resolution completedResolution = argumentResolver.resolve(mutableStep, evidence, userInput);
    if (containsPlaceholder(completedResolution.args())) {
      throw new ToolArgumentResolver.ResolutionException(
          "工具 " + step.getOrDefault("tool", "") + " 仍包含无法由真实证据补全的参数，已拒绝执行");
    }
    return completedResolution;
  }

  /** Store the exact resolved arguments shown in approval and later executed. */
  private void freezeResolvedStep(Map<String,Object> step,
                                  ToolArgumentResolver.Resolution resolution,
                                  boolean approvalRequired) {
    Map<String,Object> resolved = new LinkedHashMap<>(resolution.args());
    step.put("args", resolved);
    step.put("argsResolved", true);
    step.put("argumentSources", new LinkedHashMap<>(resolution.sources()));
    if (approvalRequired) {
      Map<String,Object> executionArgs = executionArgs(resolved);
      step.put("approvedExecutionArgs", executionArgs);
      step.put("approvedArgsHash", Hashing.sha256(Jsons.toJson(executionArgs)));
    }
  }

  private Map<String,Object> executionArgs(Map<String,Object> approvedArgs) {
    Map<String,Object> out = new LinkedHashMap<>(approvedArgs);
    out.remove("dryRun");
    return out;
  }

  /** 递归检测参数中是否含占位符/描述性文字（LLM 规划时因无法预知 observe 输出而写的"待定，需根据s1实际内容填写"等） */
  private boolean containsPlaceholder(Object v) {
    if (v instanceof String s) {
      String lower = s.toLowerCase();
      return s.contains("待定") || s.contains("需根据") || s.contains("需要根据") || s.contains("请根据")
          || s.contains("占位") || s.contains("待补充") || s.contains("待填写") || s.contains("尚未确定")
          || s.contains("未确定") || s.matches(".*(根据|参照)\\s*s\\d+.*")
          || s.contains("...") || s.contains(">...<") || s.contains("\n...")
          || lower.contains("${") || lower.contains("tbd") || lower.contains("todo") || lower.contains("placeholder");
    }
    if (v instanceof Map<?,?> m) { for (Object o : m.values()) if (containsPlaceholder(o)) return true; }
    if (v instanceof List<?> l) { for (Object o : l) if (containsPlaceholder(o)) return true; }
    return false;
  }

  /** 执行时参数补全：步骤参数含占位符时，基于已执行工具的完整输出调用 LLM 生成真实可执行参数。
   *  修复根因：规划阶段 LLM 无法看到 observe 步骤的输出，只能写占位符；此处用真实证据回填，避免占位符透传给 executor。 */
  @SuppressWarnings("unchecked")
  private Map<String,Object> fillStepArgsWithLlm(Map<String,Object> st, List<Map<String,Object>> evidence, String userInput) {
    Map<String,Object> raw = st.get("args") instanceof Map<?,?> m ? new LinkedHashMap<>((Map<String,Object>) m) : new LinkedHashMap<>();
    try {
      String systemPrompt = """
        你是运维工具参数生成助手。某个执行步骤的参数中包含占位符/描述性文字（无法直接执行），请根据"已执行工具及输出"中的真实内容，生成该步骤可执行的完整参数 JSON。
        规则：
        - 只输出参数 JSON 对象本身（如 {"path":"/xxx","oldText":"...","newText":"..."}）
        - oldText/SEARCH 等内容型参数必须逐字复制自 os.file.read 输出的文件实际内容（含缩进/换行），严禁占位符、推测文本、省略写法（如 <mirror>...</mirror>）或"需要根据XX"等描述
        - 若文件缩进/空白不确定，优先改用 diff 模式：{"path":"/xxx","diff":"------- SEARCH <原文完整行> ======= <新内容> +++++++ REPLACE"}，SEARCH 块须为文件实际存在的完整行（容忍缩进差异）
        - 整块替换容易失败时，改用唯一单行替换：SEARCH/REPLACE 各只含一行，该行必须在文件中唯一且为完整行（如 <url>https://.../</url>、<id>xxx</id> 各一行分别替换），比整块替换可靠
        - 若工具是 os.file.edit：按 {files:[{path,edits:[...]}]} 生成，edits 优先用行号锚定 {fromLine,toLine,expected,newText}（expected 为行号处当前实际内容），不确定行号再退回文本锚定 {oldText,newText,occurrence}；oldText 必须唯一且逐字复制实际内容
        - 若输出中找不到所需的真实片段，返回 {"error":"缺少依据：..."}，禁止编造内容
        - 保持原参数中已有的正确字段值不变，只补全占位符字段
        - 不要输出 dryRun 字段""";
      String userPrompt = "用户需求：" + userInput +
        "\n待执行步骤：" + Jsons.toJson(st) +
        "\n已执行工具及完整输出：" + Jsons.toJson(evidence.stream().map(e -> {
          Map<String,Object> r = e.get("result") instanceof Map<?,?> m ? (Map<String,Object>) m : Map.of();
          return Map.of("step", String.valueOf(e.getOrDefault("step","")),
            "tool", String.valueOf(e.getOrDefault("tool","")),
            "stdout", String.valueOf(r.getOrDefault("stdout","")),
            "stderr", String.valueOf(r.getOrDefault("stderr","")));
        }).toList());
      Map<String,Object> res = llm.chatForJson(systemPrompt, userPrompt);
      if (res != null && !res.containsKey("error")) {
        log.info("参数补全成功: tool={}", st.get("tool"));
        return (Map<String,Object>) resolvePlaceholderValue(res, evidence);
      }
      log.warn("参数补全失败: {}", res);
    } catch (Exception e) {
      log.warn("参数补全异常: {}", e.getMessage());
    }
    return raw;
  }

  /** 解析步骤参数中的 ${sN.result}/${sN.path} 占位符，避免把模板文字直接传给 executor */
  @SuppressWarnings("unchecked")
  private Map<String,Object> resolveStepArgs(Map<String,Object> st, List<Map<String,Object>> evidence) {
    Map<String,Object> raw = st.get("args") instanceof Map<?,?> m ? new LinkedHashMap<>((Map<String,Object>) m) : new LinkedHashMap<>();
    return (Map<String,Object>) resolvePlaceholderValue(raw, evidence);
  }

  private Object resolvePlaceholderValue(Object v, List<Map<String,Object>> evidence) {
    if (v instanceof String s) return resolvePlaceholderString(s, evidence);
    if (v instanceof Map<?,?> m) {
      Map<String,Object> out = new LinkedHashMap<>();
      for (Map.Entry<?,?> e : m.entrySet()) out.put(String.valueOf(e.getKey()), resolvePlaceholderValue(e.getValue(), evidence));
      return out;
    }
    if (v instanceof List<?> l) {
      List<Object> out = new ArrayList<>();
      for (Object o : l) out.add(resolvePlaceholderValue(o, evidence));
      return out;
    }
    return v;
  }

  private String resolvePlaceholderString(String s, List<Map<String,Object>> evidence) {
    Matcher m = Pattern.compile("\\$\\{([^}]+)}").matcher(s);
    StringBuffer sb = new StringBuffer();
    while (m.find()) {
      String token = m.group(1).trim();
      String value = resolvePlaceholderToken(token, evidence);
      m.appendReplacement(sb, Matcher.quoteReplacement(value != null ? value : m.group(0)));
    }
    m.appendTail(sb);
    return sb.toString();
  }

  private String resolvePlaceholderToken(String token, List<Map<String,Object>> evidence) {
    int dot = token.indexOf('.');
    if (dot <= 0) return null;
    String stepId = token.substring(0, dot).trim();
    String field = token.substring(dot + 1).trim();
    Map<String,Object> ev = null;
    for (Map<String,Object> e : evidence) {
      if (stepId.equals(String.valueOf(e.get("step")))) { ev = e; break; }
    }
    Map<String,Object> evArgs = ev != null && ev.get("args") instanceof Map<?,?> m ? (Map<String,Object>) m : Map.of();
    Map<String,Object> result = ev != null && ev.get("result") instanceof Map<?,?> m ? (Map<String,Object>) m : Map.of();
    if ("path".equals(field)) {
      String p = concretePath(evArgs);
      if (p != null) return p;
      return firstLine(stdoutOf(result));
    }
    if ("result".equals(field) || "stdout".equals(field)) {
      String p = concretePath(evArgs);
      if (p != null) return p;
      String stdout = stdoutOf(result);
      if (!stdout.isBlank()) return firstLine(stdout);
      Object norm = result.get("normalized");
      if (norm instanceof Map<?,?> nm && nm.get("sample") != null) {
        String sample = String.valueOf(nm.get("sample")).trim();
        if (!sample.isBlank()) return firstLine(sample);
      }
      String tool = String.valueOf(ev == null ? "" : ev.get("tool"));
      for (Map<String,Object> later : evidence) {
        if (!Boolean.TRUE.equals(later.get("replan")) || !tool.equals(String.valueOf(later.get("tool")))) continue;
        Map<String,Object> lr = later.get("result") instanceof Map<?,?> m ? (Map<String,Object>) m : Map.of();
        if (!"SUCCESS".equals(lr.get("status"))) continue;
        Map<String,Object> lArgs = later.get("args") instanceof Map<?,?> m2 ? (Map<String,Object>) m2 : Map.of();
        String lp = concretePath(lArgs);
        if (lp != null) return lp;
        String lo = stdoutOf(lr);
        if (!lo.isBlank()) return firstLine(lo);
      }
    }
    return null;
  }

  private String concretePath(Map<String,Object> args) {
    Object p = args.get("path");
    if (p == null) return null;
    String s = String.valueOf(p).trim();
    if (s.isBlank() || s.contains("${")) return null;
    return s;
  }

  private String stdoutOf(Map<String,Object> result) {
    Object v = result.get("stdout");
    return v == null ? "" : String.valueOf(v).trim();
  }

  private String firstLine(String s) {
    if (s == null || s.isBlank()) return "";
    return s.lines().filter(x -> !x.isBlank()).findFirst().orElse("").trim();
  }

  /** 持久化思维链：状态序列 + 证据卡片 */
  private void saveThinking(Long runId, List<Map<String,Object>> evidence) {
    try {
      List<Map<String,Object>> steps = new ArrayList<>();
      String[] statusKeys = {"CREATED","INPUT_CHECKING","COLLECTING_CONTEXT","PLANNING","SAFETY_CHECKING","EXECUTING","VERIFYING"};
      String[] labels = {"创建任务","输入检查","收集上下文","规划中","安全校验","执行工具","验证结果"};
      for (int i = 0; i < statusKeys.length; i++) {
        steps.add(Map.of("key", statusKeys[i], "label", labels[i], "status", "done"));
      }
      List<Map<String,Object>> cards = new ArrayList<>();
      cards.add(Map.of("step","INPUT_CHECKING","type","input_check","summary","安全检查通过"));
      // evidence cards
      for (Map<String,Object> e : evidence) {
        String tool = String.valueOf(e.getOrDefault("tool","?"));
        Map<String,Object> result = (Map<String,Object>) e.getOrDefault("result", Map.of());
        String status = String.valueOf(result.getOrDefault("status","?"));
        Object duration = result.getOrDefault("durationMs", 0);
        cards.add(Map.of("step","EXECUTING","type","tool_exec",
          "summary", "执行工具："+tool+" ("+status+", "+duration+"ms)",
          "detail", Map.of("tool", tool, "status", status)));
        if (Boolean.TRUE.equals(e.get("replan"))) {
          cards.add(Map.of("step","EXECUTING","type","tool_exec","summary","🔄 重规划: "+tool));
        }
      }
      Map<String,Object> thinking = Map.of("steps", steps, "cards", cards);
      db.update("update agent_runs set thinking_json=? where id=?", Jsons.toJson(thinking), runId);
    } catch (Exception e) {
      log.warn("saveThinking failed: {}", e.getMessage());
    }
  }

  /** 时间线：合并 task_steps + tool_invocations 按时间排序 */
  public List<Map<String,Object>> timeline(Long runId){
    Long uid = SecurityUtil.userId();
    // 验证归属
    db.one("select id from agent_runs where id=? and user_id=?", runId, uid);
    List<Map<String,Object>> items = new ArrayList<>();
    // 管线阶段
    for(Map<String,Object> s : db.list("select * from task_steps where run_id=? order by id", runId)){
      Map<String,Object> m = new LinkedHashMap<>();
      m.put("type","stage"); m.put("key",s.get("step_key")); m.put("status",s.get("status"));
      m.put("summary",s.get("summary")); m.put("time",s.get("created_at"));
      items.add(m);
    }
    // 工具调用
    for(Map<String,Object> t : db.list("select ti.*, t.name as tool_name from tool_invocations ti left join tools t on ti.tool_id=t.id where ti.run_id=? order by ti.id", runId)){
      Map<String,Object> m = new LinkedHashMap<>();
      m.put("type","tool"); m.put("tool",t.getOrDefault("tool_name",t.get("tool_id")));
      m.put("status",t.get("status")); m.put("durationMs",t.get("duration_ms"));
      m.put("exitCode",t.get("exit_code")); m.put("time",t.get("created_at"));
      items.add(m);
    }
    items.sort((a,b)->Comparable.class.cast(a.get("time")).compareTo(b.get("time")));
    return items;
  }

  private String buildEvidenceSummary(List<Map<String,Object>> evidence) {
    StringBuilder sb = new StringBuilder();
    for (Map<String,Object> e : evidence) {
      sb.append("【工具：").append(e.get("tool")).append("】\n");
      Map<String,Object> result = (Map<String,Object>)e.get("result");
      if (result != null) {
        String status = String.valueOf(result.getOrDefault("status","?"));
        boolean failed = "FAILED".equals(status) || "TIMEOUT".equals(status);
        if (failed) {
          sb.append("!!! 执行失败 !!!\n");
        }
        if (result.get("stdout") != null && !String.valueOf(result.get("stdout")).isBlank())
          sb.append("输出：\n").append(result.get("stdout")).append("\n");
        if (result.get("stderr") != null && !String.valueOf(result.get("stderr")).isBlank())
          sb.append("错误信息：").append(result.get("stderr")).append("\n");
        if (result.get("normalized") != null)
          sb.append("结构化结果：").append(Jsons.toJson(result.get("normalized"))).append("\n");
        sb.append("状态：").append(status).append(" 耗时：").append(result.getOrDefault("durationMs","?")).append("ms\n");
        if (failed) {
          sb.append("警告：以上工具执行失败，相关数据不可用，不得虚构任何数值。\n");
        }
      }
      sb.append("\n");
    }
    return sb.toString();
  }
}
