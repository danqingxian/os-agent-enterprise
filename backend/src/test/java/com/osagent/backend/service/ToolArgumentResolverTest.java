package com.osagent.backend.service;

import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class ToolArgumentResolverTest {
  private final ToolArgumentResolver resolver = new ToolArgumentResolver();

  @Test
  void replacesModelGuessedHomeWithUniqueLocatedPath() {
    Map<String,Object> step = step("change", "os.file.delete", Map.of("path", "/home/user/桌面/新建文件.txt"));
    ToolArgumentResolver.Resolution result = resolver.resolve(step, List.of(locateEvidence(
        List.of(Map.of("path", "/home/appuser/桌面/新建文件.txt", "size", 0)))), "帮我删除桌面的新建文件.txt");
    assertEquals("/home/appuser/桌面/新建文件.txt", result.args().get("path"));
    assertEquals("DISCOVERED:s1", result.sources().get("args.path"));
  }

  @Test
  void legacyPathReferenceUsesObservedPathNotLocateSearchRoot() {
    Map<String,Object> step = step("observe", "os.file.info", Map.of("path", "${s1.path}"));
    ToolArgumentResolver.Resolution result = resolver.resolve(step, List.of(locateEvidence(
        List.of(Map.of("path", "/home/appuser/桌面/a.txt")))), "查看 a.txt");
    assertEquals("/home/appuser/桌面/a.txt", result.args().get("path"));
  }

  @Test
  void resolvesTypedRefFromNormalizedEvidence() {
    Map<String,Object> normalized = Map.of("listeners", List.of(Map.of("port", 9090, "pid", 55184)));
    Map<String,Object> evidence = evidence("s1", "os.net.ports", Map.of(), normalized, "tcp 0.0.0.0:9090 pid=55184");
    Map<String,Object> step = step("change", "os.process.kill", Map.of("pid", Map.of("$ref", "s1.normalized.listeners[0].pid")));
    ToolArgumentResolver.Resolution result = resolver.resolve(step, List.of(evidence), "关闭占用9090的进程");
    assertEquals(55184, result.args().get("pid"));
  }

  @Test
  void refusesAmbiguousDestructiveTarget() {
    Map<String,Object> step = step("change", "os.file.delete", Map.of("path", "/home/user/a.txt"));
    List<Map<String,Object>> paths = List.of(
        Map.of("path", "/home/appuser/a.txt"), Map.of("path", "/home/deployer/a.txt"));
    ToolArgumentResolver.ResolutionException error = assertThrows(
        ToolArgumentResolver.ResolutionException.class,
        () -> resolver.resolve(step, List.of(locateEvidence(paths)), "删除 a.txt"));
    assertTrue(error.getMessage().contains("多个真实目标"));
  }

  @Test
  void preservesAbsolutePathExplicitlyProvidedByUser() {
    String path = "/home/appuser/桌面/a.txt";
    Map<String,Object> step = step("change", "os.file.delete", Map.of("path", path));
    ToolArgumentResolver.Resolution result = resolver.resolve(step, List.of(), "请删除 " + path);
    assertEquals(path, result.args().get("path"));
    assertEquals("USER_INPUT", result.sources().get("args.path"));
  }

  @Test
  void refusesUnprovenModelPathForDestructiveTool() {
    Map<String,Object> step = step("change", "os.file.delete", Map.of("path", "/home/user/a.txt"));
    assertThrows(ToolArgumentResolver.ResolutionException.class,
        () -> resolver.resolve(step, List.of(), "删除桌面 a.txt"));
  }

  @Test
  void oldTypedPathReferenceStillResolvesObjectShape() {
    Map<String,Object> step = step("observe", "os.file.info", Map.of("path", Map.of("$ref", "s1.normalized.paths[0].path")));
    ToolArgumentResolver.Resolution result = resolver.resolve(
        step, List.of(locateEvidence(List.of(Map.of("path", "/home/appuser/桌面/a.txt")))), "查看 a.txt");
    assertEquals("/home/appuser/桌面/a.txt", result.args().get("path"));
  }

  @Test
  void oldTypedPathReferenceAlsoResolvesStringShape() {
    Map<String,Object> evidence = evidence("s1", "os.file.locate", Map.of(),
        Map.of("paths", List.of("/home/appuser/桌面/a.txt"), "count", 1),
        "/home/appuser/桌面/a.txt");
    Map<String,Object> step = step("observe", "os.file.info", Map.of("path", Map.of("$ref", "s1.normalized.paths[0].path")));
    ToolArgumentResolver.Resolution result = resolver.resolve(step, List.of(evidence), "查看 a.txt");
    assertEquals("/home/appuser/桌面/a.txt", result.args().get("path"));
  }

  @Test
  void emptyLocateResultReportsNoMatchInsteadOfReferenceSyntaxError() {
    Map<String,Object> step = step("change", "os.file.delete", Map.of("path", Map.of("$ref", "s1.path")));
    ToolArgumentResolver.ResolutionException error = assertThrows(
        ToolArgumentResolver.ResolutionException.class, () -> resolver.resolve(step, List.of(locateEvidence(List.of())), "删除 a.txt"));
    assertTrue(error.getMessage().contains("未发现任何匹配目标"));
  }

  @Test
  void oldLargeFileReferenceResolvesFromStructuredFiles() {
    Map<String,Object> evidence = evidence("s2", "os.disk.find_large_files", Map.of(),
        Map.of("files", List.of(Map.of("path", "/opt/archive.zip", "size", 123L))),
        "123\t/opt/archive.zip");
    Map<String,Object> step = step("observe", "os.file.du", Map.of("path",
        Map.of("$ref", "s2.normalized.files[0].path")));
    ToolArgumentResolver.Resolution result = resolver.resolve(step, List.of(evidence), "分析大文件");
    assertEquals("/opt/archive.zip", result.args().get("path"));
  }

  @Test
  void oldLargeFileReferenceFallsBackToExecutorStdout() {
    Map<String,Object> evidence = evidence("s2", "os.disk.find_large_files", Map.of(),
        Map.of("sample", "456\t/opt/legacy.zip"), "456\t/opt/legacy.zip");
    Map<String,Object> step = step("observe", "os.file.du", Map.of("path",
        Map.of("$ref", "s2.normalized.files[0].path")));
    ToolArgumentResolver.Resolution result = resolver.resolve(step, List.of(evidence), "分析大文件");
    assertEquals("/opt/legacy.zip", result.args().get("path"));
  }

  @Test
  void emptyLargeFileResultReportsNoMatch() {
    Map<String,Object> evidence = evidence("s2", "os.disk.find_large_files", Map.of(),
        Map.of("files", List.of(), "paths", List.of(), "count", 0), "(no large files found)");
    Map<String,Object> step = step("observe", "os.file.du", Map.of("path",
        Map.of("$ref", "s2.normalized.files[0].path")));
    ToolArgumentResolver.ResolutionException error = assertThrows(
        ToolArgumentResolver.ResolutionException.class,
        () -> resolver.resolve(step, List.of(evidence), "分析大文件"));
    assertTrue(error.getMessage().contains("未发现任何匹配目标"));
  }

  @Test
  void resolvesParentDirectoryOfDiscoveredLargeFile() {
    Map<String,Object> evidence = evidence("s2", "os.disk.find_large_files", Map.of(),
        Map.of("files", List.of(Map.of("path", "/opt/cx/archive.zip"))),
        "123\t/opt/cx/archive.zip");
    Map<String,Object> step = step("observe", "os.file.list", Map.of("path",
        Map.of("$ref", "s2.parentPath")));
    ToolArgumentResolver.Resolution result = resolver.resolve(step, List.of(evidence), "分析大文件所在目录");
    assertEquals("/opt/cx", result.args().get("path"));
  }

  @Test
  void appendsNewFilenameToDiscoveredParentDirectory() {
    Map<String,Object> step = step("change", "os.file.write",
        Map.of("path", "${s1.path}/english_words.txt", "content", "apple"));
    ToolArgumentResolver.Resolution result = resolver.resolve(step, List.of(locateEvidence(
        List.of(Map.of("path", "/home/appuser/桌面")))), "在桌面创建文件");
    assertEquals("/home/appuser/桌面/english_words.txt", result.args().get("path"));
    assertEquals("DISCOVERED:s1", result.sources().get("args.path"));
  }

  private Map<String,Object> locateEvidence(List<Map<String,Object>> paths) {
    return evidence("s1", "os.file.locate", Map.of("name", "a.txt", "path", "/home,/root"),
        Map.of("paths", paths, "count", paths.size()), "");
  }

  private Map<String,Object> evidence(String id, String tool, Map<String,Object> args,
                                      Map<String,Object> normalized, String stdout) {
    return Map.of("step", id, "tool", tool, "args", args,
        "result", Map.of("status", "SUCCESS", "stdout", stdout, "normalized", normalized));
  }

  private Map<String,Object> step(String type, String tool, Map<String,Object> args) {
    return new LinkedHashMap<>(Map.of("id", "s2", "type", type, "tool", tool, "args", args));
  }
}
