package com.osagent.backend.service;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class PlannerServiceTest {
  @Test
  @SuppressWarnings("unchecked")
  void rewritesLargeFileInternalShapeToSemanticPathReference() {
    PlannerService planner = new PlannerService(null, null);
    Map<String,Object> s1 = new LinkedHashMap<>(Map.of(
        "id", "s2", "type", "observe", "tool", "os.disk.find_large_files",
        "args", Map.of("path", "/", "minSizeMb", 100)));
    Map<String,Object> s2 = new LinkedHashMap<>(Map.of(
        "id", "s3", "type", "observe", "tool", "os.file.du",
        "args", Map.of("path", Map.of("$ref", "s2.normalized.files[0].path"))));

    List<Map<String,Object>> out = ReflectionTestUtils.invokeMethod(
        planner, "normalizeDependencies", "分析磁盘", List.of(s1, s2));
    assertEquals(Map.of("$ref", "s2.path"), ((Map<String,Object>) out.get(1).get("args")).get("path"));
  }

  @Test
  @SuppressWarnings("unchecked")
  void bindsDirectoryConsumersToParentOfLargeFile() {
    PlannerService planner = new PlannerService(null, null);
    Map<String,Object> discovery = new LinkedHashMap<>(Map.of(
        "id", "s2", "type", "observe", "tool", "os.disk.find_large_files", "args", Map.of("path", "/")));
    Map<String,Object> du = new LinkedHashMap<>(Map.of(
        "id", "s3", "type", "observe", "tool", "os.file.du", "args", Map.of("path", "/guessed"), "reason", "统计大文件所在目录大小"));
    Map<String,Object> list = new LinkedHashMap<>(Map.of(
        "id", "s4", "type", "observe", "tool", "os.file.list", "args", Map.of("path", "/guessed"), "reason", "列出所在目录"));

    List<Map<String,Object>> out = ReflectionTestUtils.invokeMethod(
        planner, "normalizeDependencies", "分析磁盘", List.of(discovery, du, list));
    assertEquals(Map.of("$ref", "s2.parentPath"), ((Map<String,Object>) out.get(1).get("args")).get("path"));
    assertEquals(Map.of("$ref", "s2.parentPath"), ((Map<String,Object>) out.get(2).get("args")).get("path"));
  }
  @Test
  @SuppressWarnings("unchecked")
  void createsNewDesktopFileFromDiscoveredParentDirectory() {
    PlannerService planner = new PlannerService(null, null);
    Map<String,Object> locate = new LinkedHashMap<>(Map.of(
        "id", "s1", "type", "observe", "tool", "os.file.locate",
        "args", Map.of("name", "*.desktop", "path", "/home,/root"),
        "reason", "定位桌面目录的实际路径"));
    Map<String,Object> list = new LinkedHashMap<>(Map.of(
        "id", "s2", "type", "observe", "tool", "os.file.list",
        "args", Map.of("path", Map.of("$ref", "s1.path")),
        "reason", "列出桌面目录内容确认真实路径"));
    Map<String,Object> write = new LinkedHashMap<>(Map.of(
        "id", "s3", "type", "change", "tool", "os.file.write",
        "args", Map.of("path", Map.of("$ref", "s2.path"),
            "content", "word1 word2 word3 word4 word5 word6 word7 word8 word9 word10 word11 word12 word13 word14 word15 word16 word17 word18 word19 word20 word21 word22 word23 word24 word25 word26", "dryRun", true)));

    Map<String,Object> duplicateWrite = new LinkedHashMap<>(Map.of(
        "id", "s4", "type", "change", "tool", "os.file.write",
        "args", Map.of("path", "/home/user/桌面/english_words.txt",
            "content", "word1 word2 word3 word4 word5 word6 word7 word8 word9 word10 word11 word12 word13 word14 word15 word16 word17 word18 word19 word20 word21 word22 word23 word24 word25 word26", "dryRun", true)));

    List<Map<String,Object>> out = ReflectionTestUtils.invokeMethod(
        planner, "normalizeNewFileCreation",
        "在桌面创建一个txt文件，并在里面写入26个英文单词",
        List.of(locate, list, write, duplicateWrite));

    assertEquals(2, out.size(), "redundant directory listing must be removed");
    Map<String,Object> locateArgs = (Map<String,Object>) out.get(0).get("args");
    assertEquals("directory", locateArgs.get("kind"));
    assertEquals("{Desktop,桌面}", locateArgs.get("name"));
    Map<String,Object> writeArgs = (Map<String,Object>) out.get(1).get("args");
    assertEquals("${s1.path}/english_words.txt", writeArgs.get("path"));
    String content = String.valueOf(writeArgs.get("content"));
    assertEquals(26, content.trim().split("\\s+").length);
    assertFalse(content.contains(":"), "content must not include a heading");
    assertFalse(content.matches(".*\\d.*"), "numbered placeholders are not English words");
  }

  @Test
  void extractsFilenameTokenWithoutChineseInstructionPrefix() {
    PlannerService planner = new PlannerService(null, null);
    assertEquals("1.txt", ReflectionTestUtils.invokeMethod(
        planner, "extractFilename", "在桌面上创建一个1.txt文件，写入hello world！"));
    assertEquals("settings.xml", ReflectionTestUtils.invokeMethod(
        planner, "extractFilename", "读取Maven配置settings.xml"));
    assertEquals("新建文件.txt", ReflectionTestUtils.invokeMethod(
        planner, "extractFilename", "删除桌面的新建文件.txt文件"));
    assertEquals("测试 报告.txt", ReflectionTestUtils.invokeMethod(
        planner, "extractFilename", "创建名为“测试 报告.txt”的文件"));
  }

  @Test
  @SuppressWarnings("unchecked")
  void preservesLiteralUnicodeContentForNamedDesktopFile() {
    PlannerService planner = new PlannerService(null, null);
    Map<String,Object> locate = new LinkedHashMap<>(Map.of(
        "id", "s1", "type", "observe", "tool", "os.file.locate",
        "args", Map.of("name", "*.desktop", "path", "/home,/root")));
    Map<String,Object> write = new LinkedHashMap<>(Map.of(
        "id", "s2", "type", "change", "tool", "os.file.write",
        "args", Map.of("path", "/home/user/桌面/猜测.txt",
            "content", "model guessed", "dryRun", true)));

    List<Map<String,Object>> out = ReflectionTestUtils.invokeMethod(
        planner, "normalizeNewFileCreation",
        "在桌面上创建一个1.txt文件，写入hello world！", List.of(locate, write));
    Map<String,Object> args = (Map<String,Object>) out.get(1).get("args");
    assertEquals("${s1.path}/1.txt", args.get("path"));
    assertEquals("hello world！", args.get("content"));
  }

  @Test
  @SuppressWarnings("unchecked")
  void collapsesDryRunAndActualDeleteIntoOneApprovalAction() {
    PlannerService planner = new PlannerService(null, null);
    Map<String,Object> dryRun = new LinkedHashMap<>(Map.of(
        "id", "s3", "type", "change", "tool", "os.file.delete",
        "args", Map.of("path", Map.of("$ref", "s2.path"), "dryRun", true)));
    Map<String,Object> actual = new LinkedHashMap<>(Map.of(
        "id", "s4", "type", "change", "tool", "os.file.delete",
        "args", Map.of("path", Map.of("$ref", "s2.path"), "dryRun", false)));

    List<Map<String,Object>> out = ReflectionTestUtils.invokeMethod(
        planner, "deduplicateEquivalentDeletes", List.of(dryRun, actual));

    assertEquals(1, out.size());
    assertEquals("s4", out.get(0).get("id"));
    Map<String,Object> args = (Map<String,Object>) out.get(0).get("args");
    assertEquals(false, args.get("dryRun"));
  }

  /**
   * 回归：规划兜底不得凭空产生删除步骤。
   *
   * 历史故障——只读请求（"LS"、"info 一下这个文件"）因为追问上下文里出现过"删除"，
   * 被判成破坏性意图并被自动补上 os.file.delete，目标还可能是一个目录。
   */
  @Test
  @SuppressWarnings("unchecked")
  void fallbackPlanNeverInjectsDestructiveStep() {
    PlannerService planner = new PlannerService(null, null);
    Map<String,Object> intent = Map.of(
        "intentType", "DESTRUCTIVE",
        "targetObjects", List.of("file"),
        "entities", Map.of("path", "/home/appuser/桌面"));

    Map<String,Object> plan = ReflectionTestUtils.invokeMethod(
        planner, "ruleFallback", intent, "复制这个文件为2.txt文件，并删除1.txt文件");

    List<Map<String,Object>> steps = (List<Map<String,Object>>) plan.get("steps");
    assertFalse(steps.stream().anyMatch(s -> "change".equals(String.valueOf(s.get("type")))),
        "兜底计划不得包含变更步骤：" + steps);
    assertFalse(steps.stream().anyMatch(s -> String.valueOf(s.get("tool")).contains("delete")),
        "兜底计划不得包含删除工具：" + steps);
  }

  /** 回归：确定性启发式只看本轮原话，不看拼接了上一轮对话的文本。 */
  @Test
  @SuppressWarnings("unchecked")
  void deterministicHeuristicsReadTurnInputNotConversationContext() {
    PlannerService planner = new PlannerService(null, null);
    Map<String,Object> list = new LinkedHashMap<>(Map.of(
        "id", "s2", "type", "observe", "tool", "os.file.list", "args", Map.of("path", "/home/appuser/桌面")));

    // 上一轮上下文里带"创建/写入"，本轮只是 LS：不得因此被改写成新建文件的计划
    List<Map<String,Object>> out = ReflectionTestUtils.invokeMethod(
        planner, "normalizeNewFileCreation", "LS", List.of(list));

    assertEquals(1, out.size());
    assertEquals("os.file.list", out.get(0).get("tool"));
  }

  /** 回归：复制的目标路径必须落在源文件的父目录下、用用户要求的新文件名，绝不能等于源路径。 */
  @Test
  @SuppressWarnings("unchecked")
  void copyTargetIsRewrittenToParentDirectoryWithRequestedName() {
    PlannerService planner = new PlannerService(null, null);
    Map<String,Object> locate = new LinkedHashMap<>(Map.of(
        "id","s1","type","observe","tool","os.file.locate","args",Map.of("name","1.txt")));
    Map<String,Object> copy = new LinkedHashMap<>(Map.of(
        "id","s2","type","change","tool","os.file.copy",
        "args", new LinkedHashMap<>(Map.of(
            "src","${s1.path}", "dst","${s1.path}", "path","${s1.path}"))));

    List<Map<String,Object>> out = ReflectionTestUtils.invokeMethod(
        planner, "normalizeCopyTargets", "把桌面的1.txt复制为2.txt，然后删除1.txt", List.of(locate, copy));

    Map<String,Object> args = (Map<String,Object>) out.get(1).get("args");
    assertEquals("${s1.parentPath}/2.txt", args.get("dst"));
    assertEquals("${s1.path}", args.get("src"));
    assertFalse(args.containsKey("path"), "copy 只用 src/dst，残留的 path 会被通用绑定改写成源路径");
  }

  /** 回归：模型把 dst 写成父目录引用（少了文件名）时，也必须补齐成 目录/目标文件名。 */
  @Test
  @SuppressWarnings("unchecked")
  void copyTargetIsCompletedWhenModelOnlyGivesParentDirectory() {
    PlannerService planner = new PlannerService(null, null);
    Map<String,Object> desktop = new LinkedHashMap<>(Map.of(
        "id","s1","type","observe","tool","os.file.locate","args",Map.of("name","{Desktop,桌面}","kind","directory")));
    Map<String,Object> locate = new LinkedHashMap<>(Map.of(
        "id","s2","type","observe","tool","os.file.locate","args",Map.of("name","1.txt")));
    Map<String,Object> copy = new LinkedHashMap<>(Map.of(
        "id","s3","type","change","tool","os.file.copy",
        "args", new LinkedHashMap<>(Map.of(
            "src", Map.of("$ref","s2.path"),
            "dst", Map.of("$ref","s2.parentPath")))));

    List<Map<String,Object>> out = ReflectionTestUtils.invokeMethod(
        planner, "normalizeCopyTargets", "把桌面的1.txt复制为2.txt，然后删除1.txt", List.of(desktop, locate, copy));

    Map<String,Object> args = (Map<String,Object>) out.get(2).get("args");
    assertEquals("${s2.parentPath}/2.txt", args.get("dst"));
  }

  /** 回归：dst 给成一个纯目录绝对路径时同样补齐文件名。 */
  @Test
  @SuppressWarnings("unchecked")
  void copyTargetIsCompletedWhenDestinationIsALiteralDirectory() {
    PlannerService planner = new PlannerService(null, null);
    Map<String,Object> copy = new LinkedHashMap<>(Map.of(
        "id","s3","type","change","tool","os.file.copy",
        "args", new LinkedHashMap<>(Map.of(
            "src","/home/appuser/桌面/1.txt", "dst","/home/appuser/桌面"))));

    List<Map<String,Object>> out = ReflectionTestUtils.invokeMethod(
        planner, "normalizeCopyTargets", "复制 1.txt 为 2.txt", List.of(copy));

    assertEquals("/home/appuser/桌面/2.txt", ((Map<String,Object>) out.get(0).get("args")).get("dst"));
  }
}
