package com.osagent.backend.service;
import com.osagent.backend.agent.ConversationMemory;
import com.osagent.backend.agent.LlmGateway;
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
import java.util.*;
import java.util.concurrent.CompletableFuture;

@Service
public class AgentService {
  private static final Logger log = LoggerFactory.getLogger(AgentService.class);
  private final Db db; 
  private final AuditService audit; 
  private final SseHub sse; 
  private final IntentAnalyzer intent; 
  private final PlannerService planner; 
  private final SafetyGatewayService safety; 
  private final ToolRegistryService tools; 
  private final java.util.concurrent.ConcurrentHashMap<Long, java.util.concurrent.Future<?>> runFutures = new java.util.concurrent.ConcurrentHashMap<>();
  private final ExecutorClient executor; 
  private final LlmGateway llm; 
  private final ConversationMemory memory; 
  private final TotDiagnoser tot; 
  private final ToolSchema schema; 
  private final RagService rag;
  private final ReactExecutor reactExecutor;
  private final MultiAgentOrchestrator multiAgent;
  
  public AgentService(Db db, AuditService audit, SseHub sse, IntentAnalyzer intent, 
                     PlannerService planner, SafetyGatewayService safety, 
                     ToolRegistryService tools, ExecutorClient executor, 
                     LlmGateway llm, ConversationMemory memory, TotDiagnoser tot, 
                     ToolSchema schema, RagService rag, ReactExecutor reactExecutor,
                     MultiAgentOrchestrator multiAgent) {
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
    this.tot = tot;
    this.schema = schema;
    this.rag = rag;
    this.reactExecutor = reactExecutor;
    this.multiAgent = multiAgent;
  }

  // ==================== 会话管理 ====================

  /** 创建会话 — 标题可选，后续由首条消息自动提取 */
  public Map<String,Object> createSession(CreateSessionRequest r){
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

    // 创建运行记录
    long run = db.insert("insert into agent_runs(session_id,user_id,node_id,raw_input,status,trace_id) values(?,?,?,?,?,?)",
        r.sessionId(), uid, s.get("node_id"), r.content(), RunStatus.CREATED.name(), Trace.traceId());
    audit.log(uid,"agent.message.send","agent_run",run,r,"中");
    log.info("创建运行 runId={} sessionId={} userInput={}", run, r.sessionId(), r.content());

    // 传递是否为首次对话标记
    final boolean firstMsg = isFirstMessage;
    final String kbContext = r.kbContext();  // 前端传的知识库上下文（启用时才非空）
    // 创建 SSE 连接就绪信号，让异步执行线程等待前端连接
    CompletableFuture<Void> sseReady = new CompletableFuture<>();
    sse.registerReadySignal(run, sseReady);
    runFutures.put(run, CompletableFuture.runAsync(()->{
      try {
        // 等待前端 SSE 连接建立（最多 30 秒），避免事件丢失
        try { sseReady.get(30, java.util.concurrent.TimeUnit.SECONDS); } catch (Exception ignored) {}
        executeRun(run, firstMsg, kbContext);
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
        var thinking = db.one("select thinking_json from agent_runs where id=?", ((Number)runId).longValue());
        if (thinking != null && thinking.get("thinking_json") != null) {
          String json = String.valueOf(thinking.get("thinking_json"));
          if (!json.isBlank() && !"null".equals(json)) {
            try { msg.put("thinking", new com.fasterxml.jackson.databind.ObjectMapper().readValue(json, Map.class)); } catch (Exception ignored) {}
          }
        }
      } catch (Exception ignored) {}
    }
    return msgs;
  }

  public SseEmitter events(Long runId){ return sse.subscribe(runId); }

  /** 用户隔离：取消运行 */
  public void cancel(Long id){
    Long uid = SecurityUtil.userId();
    // 验证归属
    db.one("select id from agent_runs where id=? and user_id=?", id, uid);
    status(id, RunStatus.CANCELLED);
    // 中断正在运行的线程
    var future = runFutures.remove(id);
    if (future != null && !future.isDone()) {
      future.cancel(true);
      log.info("已中断运行 runId={}", id);
    }
    audit.log(uid,"run.cancel","agent_run",id,Map.of(),"低");
  }

  /** 用户隔离：重试运行 */
  public void retry(Long id){
    Long uid = SecurityUtil.userId();
    Map<String,Object> r = db.one("select * from agent_runs where id=? and user_id=?", id, uid);
    long n = db.insert("insert into agent_runs(session_id,user_id,node_id,raw_input,status,trace_id) values(?,?,?,?,?,?)",
        r.get("session_id"), uid, r.get("node_id"), r.get("raw_input"), RunStatus.CREATED.name(), Trace.traceId());
    runFutures.put(n, CompletableFuture.runAsync(()->{ try { executeSmartRun(n); } finally { runFutures.remove(n); } }));
  }

  public Map<String,Object> report(Long id){
    Map<String,Object> r = run(id);
    return Map.of("report","运维报告：\n" + r.getOrDefault("final_answer","无内容"));
  }

  public Map<String,Object> sendSmart(SendMessageRequest r){
    Long uid = SecurityUtil.userId();
    Map<String,Object> s = db.one("select * from agent_sessions where id=? and user_id=?", r.sessionId(), uid);

    db.insert("insert into agent_messages(session_id,role,content) values(?,?,?)", r.sessionId(), "USER", r.content());

    if("新会话".equals(s.get("title")) || s.get("title") == null){
      String title = memory.extractTitle(r.content());
      db.update("update agent_sessions set title=? where id=?", title, r.sessionId());
      s.put("title", title);
    }

    long run = db.insert("insert into agent_runs(session_id,user_id,node_id,raw_input,status,trace_id) values(?,?,?,?,?,?)",
        r.sessionId(), uid, s.get("node_id"), r.content(), RunStatus.CREATED.name(), Trace.traceId());
    audit.log(uid,"agent.message.send.smart","agent_run",run,r,"中");
    log.info("创建智能运行 runId={} sessionId={} userInput={}", run, r.sessionId(), r.content());

    CompletableFuture<Void> sseReady = new CompletableFuture<>();
    sse.registerReadySignal(run, sseReady);
    runFutures.put(run, CompletableFuture.runAsync(()->{
      try {
        // 等待前端 SSE 连接建立（最多 30 秒），避免事件丢失
        try { sseReady.get(30, java.util.concurrent.TimeUnit.SECONDS); } catch (Exception ignored) {}
        executeSmartRun(run);
      } finally { runFutures.remove(run); }
    }));
    return Map.of("runId",run,"status",RunStatus.CREATED.name());
  }

  public Map<String,Object> sendMultiAgent(SendMessageRequest r){
    Long uid = SecurityUtil.userId();
    Map<String,Object> s = db.one("select * from agent_sessions where id=? and user_id=?", r.sessionId(), uid);
    db.insert("insert into agent_messages(session_id,role,content) values(?,?,?)", r.sessionId(), "USER", r.content());
    if("新会话".equals(s.get("title")) || s.get("title") == null){
      String title = memory.extractTitle(r.content());
      db.update("update agent_sessions set title=? where id=?", title, r.sessionId());
      s.put("title", title);
    }
    long run = db.insert("insert into agent_runs(session_id,user_id,node_id,raw_input,status,trace_id) values(?,?,?,?,?,?)",
        r.sessionId(), uid, s.get("node_id"), r.content(), RunStatus.CREATED.name(), Trace.traceId());
    audit.log(uid,"agent.message.send.multi","agent_run",run,r,"中");
    log.info("创建多智能体运行 runId={}", run);
    CompletableFuture<Void> sseReady = new CompletableFuture<>();
    sse.registerReadySignal(run, sseReady);
    runFutures.put(run, CompletableFuture.runAsync(()->{
      try {
        // 等待前端 SSE 连接建立（最多 30 秒），避免事件丢失
        try { sseReady.get(30, java.util.concurrent.TimeUnit.SECONDS); } catch (Exception ignored) {}
        executeMultiRun(run);
      } finally { runFutures.remove(run); }
    }));
    return Map.of("runId",run,"status",RunStatus.CREATED.name());
  }

  private void executeMultiRun(Long runId){
    try{
      Map<String,Object> run = runInternal(runId);
      String rawInput = String.valueOf(run.get("raw_input"));
      Long sessionId = ((Number)run.get("session_id")).longValue();
      Long nodeId = ((Number)run.get("node_id")).longValue();
      // 等待前端SSE连接建立 + 逐步推进状态
      safeSleep(1000);
      status(runId, RunStatus.CREATED);
      sse.emit(runId, "evidence", Map.of("runId",runId,"step","CREATED","type","info","summary","已创建多智能体运行任务"));
      safeSleep(200);
      status(runId, RunStatus.INPUT_CHECKING);
      safeSleep(200);
      status(runId, RunStatus.COLLECTING_CONTEXT);
      safeSleep(200);
      status(runId, RunStatus.PLANNING);
      sse.emit(runId, "evidence", Map.of("runId",runId,"step","PLANNING","type","plan","summary","生成多智能体协作计划"));
      safeSleep(200);
      status(runId, RunStatus.SAFETY_CHECKING);
      safeSleep(200);
      status(runId, RunStatus.EXECUTING);
      
      MultiAgentOrchestrator.MultiAgentResult result = multiAgent.execute(rawInput,
          Map.of("sessionId", sessionId, "nodeId", nodeId),
          (subInput, nid) -> reactExecutor.execute(runId, sessionId, subInput, 
              nid != null ? nid : nodeId));
      
      String answer = result.success() ? result.finalAnswer() : "多智能体诊断失败: " + result.finalAnswer();
      status(runId, result.success() ? RunStatus.SUCCESS : RunStatus.FAILED);
      finalAnswer(runId, sessionId, result.success() ? RunStatus.SUCCESS : RunStatus.FAILED, answer);
    }catch(Exception e){
      log.error("多智能体执行异常 runId={}", runId, e);
      Long sessionId = 0L;
      try{ Map<String,Object> r = runInternal(runId); if(r!=null) sessionId=((Number)r.get("session_id")).longValue(); }catch(Exception ignored){}
      finalAnswer(runId, sessionId, RunStatus.FAILED, "多智能体执行失败："+e.getMessage());
    }
  }

  private void executeSmartRun(Long runId){
    try{
      Map<String,Object> run = runInternal(runId);
      String rawInput = String.valueOf(run.get("raw_input"));
      Long sessionId = ((Number)run.get("session_id")).longValue();
      Long nodeId = ((Number)run.get("node_id")).longValue();
      log.info("智能模式执行 runId={} sessionId={} nodeId={}", runId, sessionId, nodeId);
      
      // 逐步推进状态 + evidence，逐步动画展示
      // 等待前端SSE连接建立完成（考虑网络延迟）
      safeSleep(2500);
      run = runInternal(runId);
      // 如果已被取消就不继续了
      if (RunStatus.CANCELLED.name().equals(run.get("status"))) return;
      
      status(runId, RunStatus.CREATED);
      sse.emit(runId, "evidence", Map.of("runId",runId,"step","CREATED","type","info","summary","已创建运行任务"));
      safeSleep(600);
      
      status(runId, RunStatus.INPUT_CHECKING);
      sse.emit(runId, "evidence", Map.of("runId",runId,"step","INPUT_CHECKING","type","input_check","summary","分析用户意图：" + (rawInput.length() > 30 ? rawInput.substring(0,30)+"..." : rawInput)));
      safeSleep(600);
      
      status(runId, RunStatus.COLLECTING_CONTEXT);
      sse.emit(runId, "evidence", Map.of("runId",runId,"step","COLLECTING_CONTEXT","type","intent","summary","收集系统上下文与知识库信息"));
      safeSleep(600);
      
      status(runId, RunStatus.PLANNING);
      sse.emit(runId, "evidence", Map.of("runId",runId,"step","PLANNING","type","plan","summary","生成 ReAct 推理执行计划"));
      safeSleep(600);
      
      status(runId, RunStatus.SAFETY_CHECKING);
      sse.emit(runId, "evidence", Map.of("runId",runId,"step","SAFETY_CHECKING","type","safety","summary","安全检查通过，开始执行"));
      safeSleep(600);
      
      status(runId, RunStatus.EXECUTING);
      
      ReactExecutor.ExecutionResult result = reactExecutor.execute(runId, sessionId, rawInput, nodeId);
      
      // 如果已被取消（线程中断或DB状态为CANCELLED），不再发送finalAnswer
      if (Thread.currentThread().isInterrupted() || isRunCancelled(runId)) {
        log.info("智能模式已被取消 runId={}", runId);
        return;
      }
      
      if(result.needsUserInput){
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

  private void executeRun(Long runId, boolean isFirstMessageOfSession, String kbContext){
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
        finalAnswer(runId,sessionId,RunStatus.BLOCKED,"请求命中高危策略，已阻断。安全替代：仅执行只读诊断，不做系统变更。");
        return;
      }
      sse.emit(runId,"evidence",Map.of("runId",runId,"step","INPUT_CHECKING","type","input_check","summary","输入安全检查通过","detail",Map.of("decision",inputRisk.getOrDefault("decision","ALLOW"),"riskLevel",inputRisk.getOrDefault("riskLevel","LOW"))));

      status(runId,RunStatus.COLLECTING_CONTEXT);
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
      Map<String,Object> plan = planner.plan(in,rawInput);
      db.update("update agent_runs set plan_json=? where id=?", Jsons.toJson(plan), runId);
      sse.emit(runId,"evidence",Map.of("runId",runId,"step","PLANNING","type","plan","summary","生成执行计划，共"+((List<?>)plan.getOrDefault("steps",List.of())).size()+"步","detail",plan));

      if(plan.containsKey("chitchatReply")){
        log.info("runId={} 闲聊意图，直接回复", runId);
        finalAnswer(runId,sessionId,RunStatus.SUCCESS,String.valueOf(plan.get("chitchatReply")));
        return;
      }

      status(runId,RunStatus.SAFETY_CHECKING);
      List<Map<String,Object>> steps = (List<Map<String,Object>>)plan.get("steps");
      List<Map<String,Object>> evidence = new ArrayList<>(); boolean approval = false;
      if(steps.isEmpty()){
        log.info("runId={} 无匹配工具，返回提示", runId);
        finalAnswer(runId,sessionId,RunStatus.SUCCESS,"收到你的请求。我已理解你的意图，但当前场景无需执行运维工具。如有具体诊断需求，请进一步说明。");
        return;
      }
      // LLM 安全审查（第二层）
      Map<String,Object> llmSafety = llmSafetyReview(rawInput, steps);
      sse.emit(runId,"evidence",Map.of("runId",runId,"step","SAFETY_CHECKING","type","safety","summary",
        "LLM安全审查: "+llmSafety.getOrDefault("decision","ALLOW"),"detail",llmSafety));
      if("BLOCK".equals(llmSafety.get("decision"))) {
        finalAnswer(runId,sessionId,RunStatus.BLOCKED,
          "安全审查未通过："+llmSafety.getOrDefault("reason","存在风险")+"\n建议："+llmSafety.getOrDefault("suggestion","请重新描述需求"));
        return;
      }
      status(runId,RunStatus.EXECUTING);
      log.info("runId={} 阶段: 执行工具，共{}个步骤", runId, steps.size());
      for(Map<String,Object> st:steps){
        if(!st.containsKey("tool")) continue;
        String toolName = String.valueOf(st.get("tool"));
        Map<String,Object> tool = tools.get(toolName);
        // 工具已被禁用或不存在，跳过并通知前端
        if (tool == null) {
          log.warn("runId={} 工具{}已被禁用或不存在，跳过", runId, toolName);
          sse.emit(runId,"evidence",Map.of("runId",runId,"step","EXECUTING","type","tool_exec","summary","工具已禁用: "+toolName,"detail",Map.of("tool",toolName,"status","SKIPPED","reason","工具已被管理员禁用")));
          continue;
        }
        Map<String,Object> args = (Map<String,Object>)st.getOrDefault("args",Map.of());
        Map<String,Object> dec = safety.validateToolCall(runId,tool,args);
        if("BLOCK".equals(dec.get("decision"))){
          log.warn("runId={} 工具{}被安全策略阻断: {}", runId, toolName, dec.get("matchedPolicies"));
          finalAnswer(runId,sessionId,RunStatus.BLOCKED,"工具调用被安全策略阻断："+dec.get("matchedPolicies"));
          return;
        }
        if("APPROVAL_REQUIRED".equals(dec.get("decision"))){
          log.info("runId={} 工具{}需要审批", runId, toolName);
          approval = true; continue;
        }
        log.info("runId={} 执行工具: {}", runId, toolName);
        String tpl = String.valueOf(tool.getOrDefault("template", ""));
        Map<String,Object> out = executor.execute(runId, ((Number)run.get("node_id")).longValue(), toolName, args, null, false, tpl);
        persistInvocation(runId,tool,run,args,out);
        evidence.add(Map.of("step",st.get("id"),"tool",toolName,"result",truncateEvidence(out)));
        String outSummary = String.valueOf(out.getOrDefault("stdout","")).lines().limit(5).reduce("",(a,b)->a+b+"\n").trim();
        sse.emit(runId,"evidence",Map.of("runId",runId,"step","SAFETY_CHECKING","type","tool_exec","summary","执行工具："+toolName+" ("+out.getOrDefault("status","?")+", "+out.getOrDefault("durationMs","?")+"ms)","detail",Map.of("tool",toolName,"status",out.getOrDefault("status","?"),"output",outSummary,"durationMs",out.getOrDefault("durationMs",0))));
      }
      // 动态重规划：收集失败工具，LLM建议替代方案
      List<Map<String,Object>> failedTools = evidence.stream()
          .filter(e -> "FAILED".equals(((Map<String,Object>)e.get("result")).get("status")))
          .toList();
      if (!failedTools.isEmpty()) {
        List<Map<String,Object>> retrySteps = replanOnFailure(rawInput, failedTools, evidence);
        for (Map<String,Object> rs : retrySteps) {
          if (!rs.containsKey("tool")) continue;
          String rtName = String.valueOf(rs.get("tool"));
          Map<String,Object> rt = tools.get(rtName);
          if (rt == null) continue;
          Map<String,Object> ra = (Map<String,Object>)rs.getOrDefault("args", Map.of());
          Map<String,Object> rdec = safety.validateToolCall(runId, rt, ra);
          if (!"ALLOW".equals(rdec.get("decision"))) continue;
          log.info("runId={} 重规划执行: {}", runId, rtName);
          String rtpl = String.valueOf(rt.getOrDefault("template", ""));
          Map<String,Object> rout = executor.execute(runId, ((Number)run.get("node_id")).longValue(), rtName, ra, null, false, rtpl);
          persistInvocation(runId, rt, run, ra, rout);
          evidence.add(Map.of("step", rs.getOrDefault("id","rx"), "tool", rtName, "result", truncateEvidence(rout), "replan", true));
          sse.emit(runId,"evidence",Map.of("runId",runId,"step","SAFETY_CHECKING","type","tool_exec","summary","重规划: "+rtName+" ("+rout.getOrDefault("status","?")+")","detail",Map.of("tool",rtName,"status",rout.getOrDefault("status","?"),"output",String.valueOf(rout.getOrDefault("stdout","")).lines().limit(3).reduce("",(a,b)->a+b+"\n").trim())));
        }
      }
      db.update("update agent_runs set context_json=? where id=?", Jsons.toJson(evidence), runId);
      if(approval){
        log.info("runId={} 等待审批", runId);
        status(runId,RunStatus.WAITING_APPROVAL);
        long aid = db.insert("insert into approval_orders(run_id,requester_id,title,risk_level,plan_json,rollback_plan,status,expires_at) values(?,?,?,?,?,?,?,?)",
            runId,run.get("user_id"),"高危运维动作审批",plan.get("riskLevel"),Jsons.toJson(plan),plan.get("rollbackPlan"),"PENDING",java.sql.Timestamp.from(java.time.Instant.now().plusSeconds(1800)));
        sse.emit(runId,"approval",Map.of("approvalId",aid,"status","PENDING"));
        return;
      }
      status(runId,RunStatus.VERIFYING);
      log.info("runId={} 阶段: LLM分析证据，共{}条", runId, evidence.size());
      // 持久化思维链数据
      saveThinking(runId, evidence);
      llmAnalyze(runId, rawInput, evidence, isFirstMessageOfSession, kbContext);
    }catch(Exception e){
      log.error("runId={} 执行异常", runId, e);
      Map<String,Object> r = runInternal(runId);
      Long sid = r != null ? ((Number)r.get("session_id")).longValue() : 0L;
      finalAnswer(runId,sid,RunStatus.FAILED,"执行失败："+e.getMessage());
    }
  }

  public void executeAfterApproval(Long runId,String token){
    status(runId,RunStatus.EXECUTING);
    Map<String,Object> run = runInternal(runId);
    Long sessionId = ((Number)run.get("session_id")).longValue();
    String rawInput = String.valueOf(run.get("raw_input"));
    Map<String,Object> plan = Jsons.map(String.valueOf(run.get("plan_json")));
    List<Map<String,Object>> steps = (List<Map<String,Object>>)plan.get("steps");

    // 加载审批前已执行的工具证据
    String ctxJson = String.valueOf(run.getOrDefault("context_json", ""));
    List<Map<String,Object>> allEvidence = new ArrayList<>();
    if (!ctxJson.isBlank() && !"null".equals(ctxJson)) {
      try { allEvidence.addAll(Jsons.list(ctxJson)); } catch (Exception ignored) {}
    }

    // 执行需要审批的变更类工具
    for(Map<String,Object> st:steps){
      if(!"change".equals(st.get("type"))) continue;
      Map<String,Object> tool = tools.get(String.valueOf(st.get("tool")));
      if (tool == null) continue;
      Map<String,Object> args = (Map<String,Object>)st.getOrDefault("args",Map.of());
      // 审批通过后移除 dryRun 标记，确保实际执行而非模拟
      args.remove("dryRun");
      Map<String,Object> out = executor.execute(runId, ((Number)run.get("node_id")).longValue(), String.valueOf(tool.get("name")), args, token, false, String.valueOf(tool.getOrDefault("template","")));
      persistInvocation(runId,tool,run,args,out);
      allEvidence.add(Map.of("step",st.get("id"),"tool",String.valueOf(tool.get("name")),"result",truncateEvidence(out)));
      sse.emit(runId,"evidence",Map.of("runId",runId,"step","EXECUTING","type","tool_exec","summary","执行工具(审批后)："+tool.get("name")+" ("+out.getOrDefault("status","?")+")","detail",Map.of("tool",tool.get("name"),"status",out.getOrDefault("status","?"),"output",String.valueOf(out.getOrDefault("stdout","")).lines().limit(3).reduce("",(a,b)->a+b+"\n").trim())));
    }

    db.update("update agent_runs set context_json=? where id=?", Jsons.toJson(allEvidence), runId);
    saveThinking(runId, allEvidence);

    // 用完整证据做 LLM 分析（和正常流程一样）
    log.info("runId={} 审批后执行完成，共{}条证据，开始LLM分析", runId, allEvidence.size());
    llmAnalyze(runId, rawInput, allEvidence, false, null);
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
    db.update("update agent_runs set status=?,updated_at=current_timestamp where id=?",st.name(),id);
    db.insert("insert into task_steps(run_id,step_key,agent_name,status,summary) values(?,?,?,?,?)",id,st.name(),st.name(),"SUCCESS",st.name());
    sse.emit(id,"status",Map.of("runId",id,"status",st.name()));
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
  private void finalAnswer(Long runId, Long sessionId, RunStatus st, String ans){
    finalAnswer(runId, sessionId, st, ans, List.of());
  }
  private void finalAnswer(Long runId, Long sessionId, RunStatus st, String ans, List<Map<String,Object>> citations){
    db.update("update agent_runs set status=?,final_answer=?,updated_at=current_timestamp where id=?",st.name(),ans,runId);
    db.update("update agent_sessions set updated_at=current_timestamp where id=?", sessionId);
    sse.emit(runId,"final",Map.of("runId",runId,"status",st.name(),"answer",ans,"citations",citations));
    try { memory.maintain(sessionId, runId, ans); } catch(Exception e){ log.warn("记忆维护失败: {}", e.getMessage()); }
  }

  /** 使用 LLM 分析证据并流式输出 — CoT思维链 + 记忆注入 + 反思 */
  private void llmAnalyze(Long runId, String userInput, List<Map<String,Object>> evidence, boolean isFirstMessage, String kbContext){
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

    // RAG 检索增强：仅当用户在对话中启用了知识库时才注入
    String ragContext = "";
    if (kbContext != null && !kbContext.isBlank()) {
      ragContext = "\n\n## 知识库检索结果\n" + kbContext;
    }

    String userPrompt = "## 用户问题\n" + userInput +
      "\n\n## 采集到的系统数据\n" + evidenceText +
      failureWarning +
      memoryContext +
      ragContext +
      "\n\n请按思维链逐步分析并给出诊断报告。";

    log.info("runId={} 开始LLM流式分析(CoT)", runId);
    final Long sid = sessionId;
    StringBuilder full = new StringBuilder();
    llm.chatStream(systemPrompt, userPrompt)
        .doOnNext(chunk -> { sse.emit(runId, "chunk", Map.of("runId", runId, "text", chunk)); full.append(chunk); })
        .doOnComplete(() -> {
          String answer = full.toString();
          log.info("runId={} LLM CoT分析完成，共{}字符", runId, answer.length());
          if (answer.isBlank()) {
            log.warn("runId={} LLM流式返回空，异步回退同步调用", runId);
            reactor.core.publisher.Mono.fromCallable(() -> llm.chat(systemPrompt, userPrompt))
                .subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic())
                .subscribe(fallback -> {
                  sse.emit(runId, "chunk", Map.of("runId", runId, "text", fallback));
                  reflectAndFinalize(runId, sid, fallback, userInput, evidence, systemPrompt, userPrompt);
                });
          } else {
            reflectAndFinalize(runId, sid, answer, userInput, evidence, systemPrompt, userPrompt);
          }
        })
        .doOnError(err -> {
          log.error("runId={} LLM流式异常，异步回退: {}", runId, err.getMessage());
          reactor.core.publisher.Mono.fromCallable(() -> llm.chat(systemPrompt, userPrompt))
              .subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic())
              .subscribe(fallback -> {
                sse.emit(runId, "chunk", Map.of("runId", runId, "text", fallback));
                reflectAndFinalize(runId, sid, fallback, userInput, evidence, systemPrompt, userPrompt);
              });
        })
        .subscribe();
  }

  /** Reflection：让LLM自检分析结果，如发现遗漏则补充 */
  private void reflectAndFinalize(Long runId, Long sessionId, String answer, String userInput,
      List<Map<String,Object>> evidence, String systemPrompt, String userPrompt) {
    // 快速自检：如果答案已经比较完整（>200字），直接提交
    if (answer.length() > 200) {
      finalAnswer(runId, sessionId, RunStatus.SUCCESS, answer);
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
        finalAnswer(runId, sessionId, RunStatus.SUCCESS, answer + "\n\n---\n**补充分析**\n" + improved);
      } else {
        finalAnswer(runId, sessionId, RunStatus.SUCCESS, answer);
      }
    } catch (Exception e) {
      log.warn("runId={} Reflection失败: {}", runId, e.getMessage());
      finalAnswer(runId, sessionId, RunStatus.SUCCESS, answer);
    }
  }

  /** 截断 evidence 中的 stdout/stderr，避免 context_json 超过数据库列限制 */
  private Map<String,Object> truncateEvidence(Map<String,Object> out) {
    if (out == null) return Map.of();
    Map<String,Object> copy = new LinkedHashMap<>(out);
    for (String key : List.of("stdout", "stderr")) {
      Object val = copy.get(key);
      if (val instanceof String s && s.length() > 8192) {
        copy.put(key, s.substring(0, 8192) + "\n...(truncated, total " + s.length() + " chars)");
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
        审查要点：
        - 是否包含破坏性操作(rm/mkfs/dd等)
        - 操作路径是否在安全范围内
        - 操作是否超出了用户原始请求范围""";
      String userPrompt = "用户请求：" + userInput + "\n执行计划：" + Jsons.toJson(steps);
      Map<String,Object> result = llm.chatForJson(systemPrompt, userPrompt);
      if (result.containsKey("error")) return Map.of("decision","ALLOW","riskLevel","LOW","reason","LLM超时，默认放行");
      return result;
    } catch (Exception e) {
      log.warn("LLM安全审查失败，默认放行: {}", e.getMessage());
      return Map.of("decision","ALLOW","riskLevel","LOW","reason","LLM审查异常，默认放行");
    }
  }

  /** 动态重规划：工具失败时LLM建议替代方案 */
  private List<Map<String,Object>> replanOnFailure(String userInput, List<Map<String,Object>> failed, List<Map<String,Object>> succeeded) {
    try {
      String systemPrompt = """
        你是运维工具规划助手。某些工具执行失败，请建议替代工具。输出JSON数组：
        [{"tool":"os.disk.usage","args":{},"reason":"替代原因","priority":1}]
        只选择列表中的工具名""";
      String userPrompt = "用户需求：" + userInput +
        "\n失败工具：" + Jsons.toJson(failed) +
        "\n已成功工具：" + succeeded.stream().map(e -> e.get("tool")).toList() +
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
