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
    return plan(intent, input, input);
  }

  /**
   * 生成执行计划。
   *
   * @param promptInput 送给大模型的输入。追问场景下它拼接了上一轮对话上下文，用于解析"这个文件"之类的指代。
   * @param turnInput   **本轮用户原话**。所有确定性启发式（是否创建意图、是否提到桌面、抽取绝对路径等）
   *                    只能看这个参数——曾经用拼接后的文本做判断，导致"LS"因为上下文里出现过"删除"
   *                    而被判成破坏性意图，并被自动补上删除步骤。
   */
  public Map<String,Object> plan(Map<String,Object> intent, String promptInput, String turnInput) {
    String input = promptInput;
    String rawTurn = turnInput == null || turnInput.isBlank() ? promptInput : turnInput;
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
      // template 为空时回退到 input_schema，确保 LLM 能看到工具参数定义（如 os.config.apply 需要 path/content/dryRun），避免智能体发明参数
      String schema = t.get("input_schema") != null ? String.valueOf(t.get("input_schema")) : "";
      String params = !template.isBlank() ? template : schema;
      toolDefs.add(Map.of(
        "name", name,
        "category", category,
        "description", title,
        "risk_level", riskLevel,
        "approval_required", approvalReq,
        "params", params
      ));
    }

    // LLM 工具规划
    String systemPrompt = """
      你是一个运维工具规划助手。根据意图分析结果和可用工具列表，选择合适的工具并生成执行计划。
      输出JSON格式：
      {
        "steps": [
          {"id":"s1","type":"observe","tool":"os.file.locate","args":{"name":"a.txt","path":"/home,/root"},"reason":"定位真实文件"},
          {"id":"s2","type":"observe","tool":"os.file.info","args":{"path":{"$ref":"s1.path"}},"reason":"使用定位结果"}
        ],
        "riskLevel": "LOW|MEDIUM|HIGH|CRITICAL",
        "requiresApproval": true/false,
        "rollbackPlan": "回滚方案（如有变更操作）",
        "directReply": "无需执行工具时的直接回答（可选）"
      }
      规则：
      - type可以是observe(只读查询)或change(写操作)
      - 优先选择只读工具，避免**不必要的**破坏性操作；但**当用户明确要求执行变更（删除/修改/重启/安装/清理等）时，必须规划对应的变更工具（os.file.delete 删单文件 / os.file.rmtree 删目录 / os.config.replace 改配置 / os.service.restart 重启 / os.pkg.install 安装）实际执行**，禁止只做只读诊断+给建议而不执行；高危变更会走人工审批，审批通过后执行
      - 一个step可以包含多个工具
      - CHANGE类型意图需要额外添加change类型步骤并对args标记dryRun:true
      - 只选择列表中的工具名，不要编造
      - 区分"知识咨询"与"操作型定位请求"：
        * 纯知识/说明类咨询（如"XX配置文件在哪"、"XX是什么"、"怎么配置XX"，只是问通用约定/说明），steps 返回 []，把答案写入 directReply
        * 操作型请求（包含"定位/查找/找到/检测/确认本机/实际/绝对路径"等动作词，要求在本系统上实际定位对象并给出结果），必须选择工具实际执行，禁止只给知识性答案：
          - 定位文件/配置文件 → 用 os.file.locate（args: {"name":"文件名或关键词如settings.xml","path":"可搜索根目录逗号分隔，默认全白名单"}）实际查找绝对路径，必要时再用 os.file.read 读取确认
          - 定位安装目录/环境变量 → 用 os.env.get（args: {"name":"如MAVEN_HOME"}）
          - 定位命令路径 → 用 os.bin.which（args: {"cmd":"如mvn"}）
          - 最终答案必须以工具返回的真实路径为准，不要凭经验猜测路径
      - 本系统为国产化麒麟/统信桌面系统，用户名和桌面目录都必须从系统事实中取得，禁止硬编码 /home/user、/home/appuser 或 Desktop。用户只说“桌面”时，先用 os.file.locate（args: {"name":"{Desktop,桌面}","path":"/home,/root","kind":"directory"}）发现真实桌面目录
      - 创建新文件时，新文件本身尚不存在：只能定位它的父目录，再将 ${步骤ID.path}/新文件名 传给 os.file.write；禁止定位新文件本身，也禁止把 os.file.list 的结果当成新文件路径
      - 复制文件用 os.file.copy（args: {"src":"...","dst":"...","overwrite":false}）：src 用 ${定位步骤ID.path} 指向源文件，dst 必须写成 ${定位步骤ID.parentPath}/目标文件名，**严禁把 dst 也指向源文件**（那样 src 与 dst 相同，复制必然失败）；禁止用 os.file.write 模拟复制（它需要 content，拿不到源文件内容）
      - "复制后删除源文件"这类组合：复制步骤失败时删除步骤会被自动跳过，不要把删除写在复制之前
      - 用户要求精确数量、格式或内容时，os.file.write 的 content 必须逐项满足；例如“26个英文单词”必须恰好写入26个英文单词，不得添加标题或说明文字
      - 只有当需要读取系统实际状态（磁盘/进程/端口/日志/服务/文件内容等）时才选择工具
      - 后续步骤依赖前序工具结果时，必须使用结构化引用 {"$ref":"步骤ID.normalized.字段"}，例如 {"path":{"$ref":"s1.path"}}、{"pid":{"$ref":"s1.normalized.listeners[0].pid"}}；不要在计划阶段猜测结果值
      - 只要后续 path 依赖 os.file.locate、os.disk.find_large_files、os.file.info、os.env.get 或 os.bin.which 的发现结果，一律使用 {"path":{"$ref":"步骤ID.path"}}；禁止猜测 normalized.files、normalized.paths 等内部集合结构
      - os.disk.find_large_files 返回的是文件；后续若要 os.file.list 列其所在目录，或对所在目录做 os.file.du，必须使用 {"path":{"$ref":"步骤ID.parentPath"}}，不能把文件路径当目录
      - 配置文件类工具(os.file.read/os.file.diff/os.config.apply/os.config.restore)的 path 参数必须引用前面 observe 步骤(os.file.locate/os.file.info/os.env.get/os.bin.which)的结构化结果；只有用户在原始请求中明确写出绝对路径时才能直接使用该路径
      - 所有操作既有文件的工具（os.file.delete/os.file.list/os.file.info/os.file.read/os.config.* 等），未知 path 必须先定位再用 $ref；严禁简化目录层级、省略中间目录或按经验猜路径
      - 如果定位可能返回多个结果，不要自行选择；后端会阻止高风险操作并要求用户明确目标
      - 删除**目录**（整个文件夹）必须规划 os.file.rmtree（先 os.file.du + os.file.list 枚举确认真实路径和大小，再删）；删除**单个文件**才用 os.file.delete；严禁凭印象猜目录名（如 stable-1.0）或猜父目录
      - 删除"软件版本目录"（同一父目录下多版本并存，如 stable-*、v*.*）前必须先识别新旧：先 os.file.list 列出父目录全部版本，再 os.process.list 找出进程正在引用的版本，旧版本=列表中存在但未被任何进程 cmdline 引用的版本；只删旧版本，必须保留进程正在引用的版本（如 /root/trae-store/.trae-cn-server/bin/stable-1ef3be... 正被 20+ 个进程使用则保留）
      - 修改配置文件优先使用 os.config.replace（支持 oldText/newText 与 diff/SEARCH-REPLACE 两种模式，精确匹配失败时自动降级为忽略行首尾空白的宽松匹配），不要整体覆盖；除非必须整体替换才用 os.config.apply overlay
      - os.config.replace 的 oldText/SEARCH 必须逐字复制自 os.file.read 返回的实际文件内容（含缩进/换行），禁止用占位符、省略写法（如 <mirror>...</mirror>）或"需要根据XX结果确定"等描述性文字；**严禁凭训练知识或印象构造 URL/域名/标签**（如把 repo.huaweicloud.com 记成 mirrors.huaweicloud.com、把 <mirrorOf>*</mirrorOf> 写成 central）；若文件内容已被截断导致无法确定 oldText，必须先分段/换工具读取完整内容，再执行替换
      - 若对缩进/空白把握不准，优先使用 diff 模式（diff 参数含 SEARCH/REPLACE 块），其宽松匹配忽略行首尾空白，比 oldText/newText 更不易失败
      - 整块 <mirror>...</mirror> 等大段替换容易匹配失败时，优先改用唯一单行替换：SEARCH/REPLACE 各只含一行，该行必须在文件中唯一且为完整行（如 <url>https://maven.aliyun.com/repository/public</url>、<id>aliyun</id>、<name>阿里云公共仓库</name> 各一行，分别替换），逐行替换比整块替换可靠得多
      - Maven（settings.xml）等存在两级配置的场景：必须同时检查全局配置（安装目录/conf/settings.xml，如 /usr/local/maven3.8/conf/settings.xml）与用户级配置（~/.m2/settings.xml），用户级优先于全局；变更前先确认实际生效的是哪个文件，避免改错文件
      - 精确修改文件内容（改配置、改代码等）优先使用 os.file.edit（支持多文件一次提交、行号锚定 + expected 校验、批量原子化与自动备份回滚）：先用 os.file.read 拿到带行号的文件内容，再按 {files:[{path,edits:[{fromLine,toLine,expected,newText}]}]} 传参，expected 传行号处当前实际内容做防呆校验；不确定行号时用文本锚定 {oldText,newText}（oldText 强制唯一，必须逐字复制实际内容）。os.file.edit 比 os.config.replace 更可靠，任何一处编辑失败会整体中止，文件保持原样
      - 修改完成后追加 os.config.validate 校验 XML/JSON 合法性""";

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
    // 【已移除】曾经这里有一个"破坏性意图但计划里没有 delete 就自动补一个删除步骤"的兜底。
    // 它把"大模型偶尔漏掉删除步骤"这个小问题，换成了"系统会凭空造出用户没要求的删除动作"这个大问题：
    // 追问上下文里出现过删除字样时，连"LS""info 一下这个文件"都会被补上 os.file.delete，
    // 目标路径还可能从上下文里抓成一个目录。删除动作只能来自大模型对用户本轮请求的规划。
    steps = normalizeNewFileCreation(rawTurn, steps);
    steps = normalizeCopyTargets(rawTurn, steps);
    steps = normalizeDependencies(rawTurn, steps);
    steps = deduplicateEquivalentDeletes(steps);
    boolean approval = Boolean.TRUE.equals(result.get("requiresApproval"));
    String risk = String.valueOf(result.getOrDefault("riskLevel", "LOW"));
    String rollback = String.valueOf(result.getOrDefault("rollbackPlan", ""));
    String directReply = result.get("directReply") != null ? String.valueOf(result.get("directReply")) : "";

    return Map.of("goal", input, "steps", steps, "riskLevel", risk,
      "requiresApproval", approval, "rollbackPlan", rollback, "directReply", directReply);
  }

  /**
   * 创建新文件时，目标文件天然不存在，不能沿用“先定位既有目标”的规则。
   * 桌面等用户目录先作为 directory 发现，再把真实父目录与新文件名拼接；
   * 同时对可确定的精确英文单词数量做结果约束，避免模型附加标题导致数量失真。
   */
  @SuppressWarnings("unchecked")
  private List<Map<String,Object>> normalizeNewFileCreation(
      String input, List<Map<String,Object>> steps) {
    if (input == null || steps == null || steps.isEmpty()) return steps;
    boolean hasWrite = steps.stream().anyMatch(s ->
        "os.file.write".equals(String.valueOf(s.getOrDefault("tool", ""))));
    boolean createIntent = input.contains("创建") || input.contains("新建")
        || input.contains("生成") || input.contains("写入");
    boolean desktopTarget = input.contains("桌面") || input.toLowerCase(Locale.ROOT).contains("desktop");
    if (!hasWrite || !createIntent || !desktopTarget) return steps;

    List<Map<String,Object>> out = new ArrayList<>();
    String desktopStepId = null;
    for (Map<String,Object> original : steps) {
      Map<String,Object> current = new LinkedHashMap<>(original);
      String tool = String.valueOf(current.getOrDefault("tool", ""));
      String reason = String.valueOf(current.getOrDefault("reason", ""));
      if (desktopStepId == null && "os.file.locate".equals(tool)) {
        desktopStepId = String.valueOf(current.getOrDefault("id", "s_desktop"));
        current.put("args", new LinkedHashMap<>(Map.of(
            "name", "{Desktop,桌面}",
            "path", "/home,/root",
            "kind", "directory")));
        current.put("reason", "发现当前系统中已授权用户的真实桌面目录");
      }
      // “列一下桌面再猜路径”不能提供新文件目标；目录发现结果已经足够且更精确。
      if ("os.file.list".equals(tool) && reason.contains("桌面")) continue;
      out.add(current);
    }

    if (desktopStepId == null) {
      desktopStepId = uniqueStepId(out, "s_desktop");
      Map<String,Object> discover = step(desktopStepId, "observe", "os.file.locate",
          Map.of("name", "{Desktop,桌面}", "path", "/home,/root", "kind", "directory"),
          "发现当前系统中已授权用户的真实桌面目录");
      int writeIndex = 0;
      while (writeIndex < out.size()
          && !"os.file.write".equals(String.valueOf(out.get(writeIndex).getOrDefault("tool", "")))) {
        writeIndex++;
      }
      out.add(writeIndex, discover);
    }

    String filename = extractFilename(input);
    if (filename.equals("*")) filename = requestedEnglishWordCount(input) > 0
        ? "english_words.txt" : "新建文件.txt";
    for (Map<String,Object> current : out) {
      if (!"os.file.write".equals(String.valueOf(current.getOrDefault("tool", "")))) continue;
      Map<String,Object> args = current.get("args") instanceof Map<?,?> m
          ? new LinkedHashMap<>((Map<String,Object>) m) : new LinkedHashMap<>();
      args.put("path", "${" + desktopStepId + ".path}/" + filename);
      args.put("mode", String.valueOf(args.getOrDefault("mode", "overwrite")));
      args.put("dryRun", true);
      String literalContent = requestedLiteralContent(input);
      if (literalContent != null) args.put("content", literalContent);
      int requested = requestedEnglishWordCount(input);
      if (requested > 0 && requested <= STANDARD_ENGLISH_WORDS.size()) {
        String content = String.valueOf(args.getOrDefault("content", ""));
        if (countEnglishWords(content) != requested) {
          args.put("content", String.join(" ", STANDARD_ENGLISH_WORDS.subList(0, requested)));
        }
      }
      current.put("args", args);
      current.put("type", "change");
    }
    return deduplicateEquivalentWrites(out);
  }

  private List<Map<String,Object>> deduplicateEquivalentWrites(List<Map<String,Object>> steps) {
    Set<String> seen = new HashSet<>();
    List<Map<String,Object>> reversed = new ArrayList<>();
    for (int i = steps.size() - 1; i >= 0; i--) {
      Map<String,Object> current = steps.get(i);
      if ("os.file.write".equals(String.valueOf(current.getOrDefault("tool", "")))) {
        @SuppressWarnings("unchecked")
        Map<String,Object> args = current.get("args") instanceof Map<?,?> m
            ? new LinkedHashMap<>((Map<String,Object>) m) : new LinkedHashMap<>();
        args.remove("dryRun");
        if (!seen.add(Jsons.toJson(args))) continue;
      }
      reversed.add(current);
    }
    Collections.reverse(reversed);
    return reversed;
  }

  /**
   * 删除只保留一个审批动作。执行器在审批通过后会把 dryRun 切换为真实执行，
   * 因此“预演删除 + 正式删除”不是两次业务动作，保留两步反而会造成二次删除。
   */
  private List<Map<String,Object>> deduplicateEquivalentDeletes(List<Map<String,Object>> steps) {
    Set<String> seen = new HashSet<>();
    List<Map<String,Object>> reversed = new ArrayList<>();
    for (int i = steps.size() - 1; i >= 0; i--) {
      Map<String,Object> current = steps.get(i);
      String tool = String.valueOf(current.getOrDefault("tool", ""));
      if ("os.file.delete".equals(tool) || "os.file.rmtree".equals(tool)) {
        @SuppressWarnings("unchecked")
        Map<String,Object> args = current.get("args") instanceof Map<?,?> m
            ? new LinkedHashMap<>((Map<String,Object>) m) : new LinkedHashMap<>();
        args.remove("dryRun");
        if (!seen.add(tool + ":" + Jsons.toJson(args))) continue;
      }
      reversed.add(current);
    }
    Collections.reverse(reversed);
    return reversed;
  }

  private static final List<String> STANDARD_ENGLISH_WORDS = List.of(
      "apple", "book", "cat", "dog", "eagle", "flower", "grape", "house",
      "island", "jacket", "kite", "lemon", "moon", "notebook", "orange",
      "pencil", "queen", "river", "sun", "tree", "umbrella", "violin",
      "water", "xylophone", "yacht", "zebra");

  private int requestedEnglishWordCount(String input) {
    java.util.regex.Matcher matcher = java.util.regex.Pattern
        .compile("(\\d+)\\s*个\\s*(?:英文|英语)\\s*单词", java.util.regex.Pattern.CASE_INSENSITIVE)
        .matcher(input == null ? "" : input);
    if (!matcher.find()) return -1;
    try { return Integer.parseInt(matcher.group(1)); }
    catch (NumberFormatException ignored) { return -1; }
  }

  private int countEnglishWords(String content) {
    String value = content == null ? "" : content.trim();
    if (value.isEmpty()) return 0;
    String[] words = value.split("\\s+");
    for (String word : words) if (!word.matches("[A-Za-z]+")) return -1;
    return words.length;
  }

  private String uniqueStepId(List<Map<String,Object>> steps, String preferred) {
    Set<String> ids = new HashSet<>();
    for (Map<String,Object> item : steps) ids.add(String.valueOf(item.getOrDefault("id", "")));
    if (!ids.contains(preferred)) return preferred;
    int suffix = 2;
    while (ids.contains(preferred + suffix)) suffix++;
    return preferred + suffix;
  }

  /**
   * 将 LLM 猜测的既有文件路径改成显式数据依赖。规划阶段看不到 observe 输出，
   * 所以只允许直接使用用户原文里明确出现的绝对路径；其余路径由 Backend 在执行时绑定。
   */
  @SuppressWarnings("unchecked")
  private List<Map<String,Object>> normalizeDependencies(String input, List<Map<String,Object>> steps) {
    Set<String> existingPathTools = Set.of(
        "os.file.info","os.file.read","os.file.list","os.file.du","os.file.delete",
        "os.file.rmtree","os.file.compress","os.config.apply","os.config.replace",
        "os.config.validate","os.config.restore","os.config.diff");
    List<Map<String,Object>> out = new ArrayList<>();
    Set<String> pathDiscoveryTools = Set.of(
        "os.file.locate", "os.disk.find_large_files", "os.file.info",
        "os.env.get", "os.bin.which");
    String lastPathDiscovery = null;
    String lastPathDiscoveryTool = null;
    for (Map<String,Object> original : steps) {
      Map<String,Object> step = new LinkedHashMap<>(original);
      String tool = String.valueOf(step.getOrDefault("tool", ""));
      if (lastPathDiscovery != null && existingPathTools.contains(tool)) {
        Map<String,Object> args = step.get("args") instanceof Map<?,?> m
            ? new LinkedHashMap<>((Map<String,Object>) m) : new LinkedHashMap<>();
        Object path = args.get("path");
        boolean userSupplied = path instanceof String s && s.startsWith("/") && input != null && input.contains(s);
        if (!userSupplied) {
          String reason = String.valueOf(step.getOrDefault("reason", ""));
          boolean needsParent = "os.disk.find_large_files".equals(lastPathDiscoveryTool)
              && ("os.file.list".equals(tool) || ("os.file.du".equals(tool) && reason.contains("目录")));
          args.put("path", Map.of("$ref", lastPathDiscovery + (needsParent ? ".parentPath" : ".path")));
          step.put("args", args);
        }
      }
      if (pathDiscoveryTools.contains(tool)) {
        lastPathDiscovery = String.valueOf(step.getOrDefault("id", "s" + (out.size() + 1)));
        lastPathDiscoveryTool = tool;
      }
      out.add(step);
    }
    return out;
  }

  private String lastLocateStepId(List<Map<String,Object>> steps) {
    String id = null;
    for (Map<String,Object> step : steps) {
      if ("os.file.locate".equals(String.valueOf(step.getOrDefault("tool", "")))) {
        id = String.valueOf(step.getOrDefault("id", "s_locate"));
      }
    }
    return id;
  }

  /**
   * 从自然语言中抽取文件名，而不是把文件名前面的整句中文一起吞掉。
   * 优先级：引号中的文件名 -> ASCII/数字文件名 -> 明确动作后的中文文件名。
   */

  /**
   * 规范化文件复制的目标路径。
   *
   * 复制的目标文件天然不存在，模型没法用"定位既有文件"的方式表达它，实测它会把 dst 也写成
   * 指向源文件的引用（并在 reason 里写"目标路径需根据源路径推导，这里占位待后端处理"），
   * 结果 src == dst 复制必然失败。这里确定性地把 dst 改写成
   * ${发现步骤.parentPath}/目标文件名——目录来自系统事实，文件名来自用户本轮原话。
   */
  @SuppressWarnings("unchecked")
  private List<Map<String,Object>> normalizeCopyTargets(String input, List<Map<String,Object>> steps) {
    if (steps == null || steps.isEmpty()) return steps;
    boolean hasCopy = steps.stream()
        .anyMatch(s -> "os.file.copy".equals(String.valueOf(s.getOrDefault("tool", ""))));
    if (!hasCopy) return steps;

    List<Map<String,Object>> out = new ArrayList<>();
    String discovery = null;
    for (Map<String,Object> original : steps) {
      Map<String,Object> current = new LinkedHashMap<>(original);
      String tool = String.valueOf(current.getOrDefault("tool", ""));
      if ("os.file.locate".equals(tool) || "os.file.info".equals(tool)) {
        discovery = String.valueOf(current.getOrDefault("id", "s_locate"));
      }
      if ("os.file.copy".equals(tool)) {
        Map<String,Object> args = current.get("args") instanceof Map<?,?> m
            ? new LinkedHashMap<>((Map<String,Object>) m) : new LinkedHashMap<>();
        // copy 用 src/dst；混进来的 path 会被通用路径绑定改写成源路径，直接去掉
        args.remove("path");
        Object srcValue = args.get("src");
        Object dstValue = args.get("dst");
        String srcName = basenameOf(String.valueOf(srcValue));
        String dstName = copyTargetFilename(input, srcName);
        // 目标必须以"用户要的那个文件名"结尾。实测模型给出的 dst 有三种都不能直接用：
        // 指向源文件本身、指向父目录（少了文件名）、或者是个引用无法判断——统一重建成 目录/目标文件名。
        if (!dstName.isEmpty() && !dstName.equals(basenameOf(String.valueOf(dstValue)))) {
          String dir = copyDestinationDir(dstValue, srcValue, discovery);
          if (dir != null) args.put("dst", dir + "/" + dstName);
        }
        current.put("args", args);
        current.put("type", "change");
      }
      out.add(current);
    }
    return out;
  }

  /**
   * 从本轮原话里取"复制成什么名字"。
   *
   * 顺序：① "复制为/另存为/叫做 X" 这种带动词锚点的目标名最可靠；② 否则扫全句取第一个
   * 与源文件名不同的；③ 都取不到才退化成 源名.copy。
   * 惰性匹配和锚点都是必需的：宽松模式在"把桌面的1.txt复制为2.txt"上会把整句当成一个文件名。
   */
  private String copyTargetFilename(String input, String srcName) {
    if (input == null || input.isBlank()) return "";
    String anchored = firstMatchingFilename(input,
        "(?:复制|拷贝|另存|保存)?(?:为|成|到|叫做|叫|命名为)\\s*([\\p{IsHan}A-Za-z0-9][\\p{IsHan}A-Za-z0-9._-]*?\\.[A-Za-z0-9_-]{1,16})",
        srcName);
    if (!anchored.isEmpty()) return anchored;

    String strictPattern = "(?<![A-Za-z0-9._-])([A-Za-z0-9][A-Za-z0-9._-]*\\.[A-Za-z0-9_-]{1,16})(?![A-Za-z0-9._-])";
    String effectiveSrc = srcName.isEmpty() ? firstMatchingFilename(input, strictPattern, "") : srcName;
    String scanned = firstMatchingFilename(input, strictPattern, effectiveSrc);
    if (!scanned.isEmpty()) return scanned;
    return effectiveSrc.isEmpty() ? "" : effectiveSrc + ".copy";
  }

  /** 按给定正则取第一个合法且不等于 exclude 的文件名；取不到返回空串 */
  private String firstMatchingFilename(String input, String regex, String exclude) {
    java.util.regex.Matcher m = java.util.regex.Pattern.compile(regex).matcher(input);
    while (m.find()) {
      String candidate = m.group(1).trim();
      if (isSafeFilename(candidate) && !candidate.equals(exclude)) return candidate;
    }
    return "";
  }

  /**
   * 推导复制目标所在目录。优先用模型给出的 dst（它通常已经指向正确目录，只是漏了文件名），
   * 其次用发现步骤的父目录，最后退回源文件所在目录。
   */
  private String copyDestinationDir(Object dstValue, Object srcValue, String discovery) {
    String dstRef = refExpression(dstValue);
    String srcRefExpr = refExpression(srcValue);
    if (dstRef != null) {
      // dst 与 src 指向同一个引用时，说明模型把目标写成了源文件本身：改取它的父目录
      if (dstRef.equals(srcRefExpr) && dstRef.endsWith(".path}"))
        return dstRef.substring(0, dstRef.length() - ".path}".length()) + ".parentPath}";
      return dstRef;                                       // ${sX.parentPath} 之类：本身就是目录
    }
    String dst = dstValue == null ? "" : String.valueOf(dstValue).trim();
    if (dst.startsWith("/")) {
      String base = basenameOf(dst);
      if (!base.contains(".")) return stripTrailingSlash(dst);          // dst 就是目录
      int i = dst.lastIndexOf('/');
      if (i > 0) return dst.substring(0, i);                            // dst 是文件 → 取其目录
    }
    if (discovery != null) return "${" + discovery + ".parentPath}";
    String srcRef = refExpression(srcValue);
    if (srcRef != null) return srcRef.replace(".path}", ".parentPath}");
    String src = srcValue == null ? "" : String.valueOf(srcValue).trim();
    if (src.startsWith("/") && src.lastIndexOf('/') > 0) return src.substring(0, src.lastIndexOf('/'));
    return null;
  }

  /** 把 {"$ref":"sX.parentPath"} 或 "${sX.parentPath}" 统一表示成 ${sX.parentPath}；不是引用返回 null */
  @SuppressWarnings("unchecked")
  private String refExpression(Object value) {
    if (value instanceof Map<?,?> m && m.get("$ref") != null) return "${" + m.get("$ref") + "}";
    String text = value == null ? "" : String.valueOf(value).trim();
    if (text.startsWith("${") && text.endsWith("}")) return text;
    return null;
  }

  private String stripTrailingSlash(String path) {
    return path.length() > 1 && path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
  }

  /** 取 ${sX.path} / {"$ref":"sX.path"} 里的步骤 id；不是引用则返回 null */
  private String refStepOf(Object value) {
    String text = value instanceof Map<?,?> m && m.get("$ref") != null
        ? String.valueOf(m.get("$ref")) : String.valueOf(value);
    java.util.regex.Matcher m2 = java.util.regex.Pattern
        .compile("\\$\\{?([A-Za-z0-9_]+)\\.").matcher(text);
    return m2.find() ? m2.group(1) : null;
  }

  private String basenameOf(String path) {
    if (path == null) return "";
    String p = path.trim();
    if (p.endsWith("}")) return "";
    int i = p.lastIndexOf('/');
    return i >= 0 ? p.substring(i + 1) : p;
  }

  private String extractFilename(String input) {
    if (input == null || input.isBlank()) return "*";
    List<java.util.regex.Pattern> patterns = List.of(
        java.util.regex.Pattern.compile("[`\"“]([^`\"”/\\\r\n]+\\.[A-Za-z0-9_-]{1,16})[`\"”]"),
        java.util.regex.Pattern.compile("(?<![A-Za-z0-9._-])([A-Za-z0-9][A-Za-z0-9._-]*\\.[A-Za-z0-9_-]{1,16})(?![A-Za-z0-9._-])"),
        java.util.regex.Pattern.compile("(?:文件名(?:为|是|叫做)?|名为|叫做|创建(?:一个)?|新建(?:一个)?|生成(?:一个)?|删除(?:桌面上|桌面上的|桌面的)?|读取|查看|定位|查找|修改)(?:桌面上|桌面上的|桌面的)?\\s*([\\p{IsHan}A-Za-z0-9][\\p{IsHan}A-Za-z0-9._ -]*\\.[A-Za-z0-9_-]{1,16})"));
    for (java.util.regex.Pattern pattern : patterns) {
      java.util.regex.Matcher matcher = pattern.matcher(input);
      if (!matcher.find()) continue;
      String candidate = matcher.group(1).trim();
      if (isSafeFilename(candidate)) return candidate;
    }
    return "*";
  }

  private boolean isSafeFilename(String filename) {
    return filename != null && !filename.isBlank() && filename.length() <= 255
        && !filename.equals(".") && !filename.equals("..") && !filename.contains("..")
        && !filename.contains("/") && !filename.contains("\\")
        && !filename.contains("\u0000");
  }

  /** 明确的“写入...”尾句按原始 Unicode 文本逐字保留，不擅自转换全角/半角标点。 */
  private String requestedLiteralContent(String input) {
    if (input == null) return null;
    java.util.regex.Matcher matcher = java.util.regex.Pattern
        .compile("(?:写入|内容(?:为|是))\\s*(?:内容\\s*)?(?:为|是|[:：])?\\s*(.+)$")
        .matcher(input);
    if (!matcher.find()) return null;
    String content = matcher.group(1).trim();
    if (content.length() >= 2) {
      char first = content.charAt(0), last = content.charAt(content.length() - 1);
      if ((first == '`' && last == '`') || (first == '\"' && last == '\"')
          || (first == '“' && last == '”')) content = content.substring(1, content.length() - 1);
    }
    return content.isEmpty() ? null : content;
  }

  /** 从输入中提取以 / 开头的绝对路径（支持中文、字母数字、点、横线、下划线、斜杠） */
  private String extractPath(String input) {
    if (input == null) return null;
    java.util.regex.Matcher m = java.util.regex.Pattern.compile("(/[\\w\\u4e00-\\u9fa5./_-]+)").matcher(input);
    return m.find() ? m.group(1) : null;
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
    if (objs.contains("file")) {
      // 兜底计划只做定位，不自动补删除步骤：规划失败时凭空造一个破坏性动作，
      // 比让用户重说一遍危险得多（历史故障：只读请求被补上 os.file.delete）
      steps.add(step("s1","observe","os.file.locate", Map.of("name", ""), "定位文件绝对路径"));
    }
    if (objs.contains("system")) { steps.add(step("s1","observe","os.disk.usage", Map.of(), "概览-磁盘")); steps.add(step("s3","observe","os.process.zombie_scan", Map.of(), "概览-进程")); }
    // 操作型定位请求（定位/查找/绝对路径）：LLM 失败时兜底为实际定位工具
    if (steps.isEmpty() && (input.contains("定位") || input.contains("查找") || input.contains("找到")
        || input.contains("绝对路径") || input.contains("在哪") || input.contains("哪里"))) {
      if (input.toLowerCase().contains("maven") || input.toLowerCase().contains("mvn")) {
        steps.add(step("s1","observe","os.env.get", Map.of("name","MAVEN_HOME"), "定位 Maven 安装目录"));
        steps.add(step("s2","observe","os.bin.which", Map.of("cmd","mvn"), "定位 mvn 命令路径"));
        steps.add(step("s3","observe","os.file.locate", Map.of("name","settings.xml","path","/usr/local,/opt,/etc,/root,/home"), "定位 settings.xml 绝对路径"));
      } else {
        steps.add(step("s1","observe","os.file.locate", Map.of("name", objs.isEmpty() ? "" : String.join(",", objs)), "按名称定位文件绝对路径"));
      }
    }
    if ("CHANGE".equals(intentType)) { risk = "HIGH"; approval = true; steps.add(Map.of("id","s99","type","change","tool","os.file.compress","args",Map.of("path","/var/log/messages","dryRun",true),"reason","变更dry_run","requiresApproval",true)); }
    return Map.of("goal", input, "steps", steps, "riskLevel", risk, "requiresApproval", approval, "rollbackPlan", approval ? "先dry_run；变更前保留备份；失败后按审计记录人工回滚" : "只读诊断无需回滚");
  }

  private Map<String,Object> step(String id, String type, String tool, Map<String,Object> args, String reason) {
    return Map.of("id", id, "type", type, "tool", tool, "args", args, "reason", reason);
  }
}
