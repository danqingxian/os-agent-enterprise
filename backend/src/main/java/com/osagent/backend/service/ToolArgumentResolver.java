package com.osagent.backend.service;

import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves tool arguments from facts produced by previous tool calls.
 *
 * The LLM may suggest values, but values used by dependent or destructive
 * tools must come from the user or from structured executor evidence.
 */
@Service
public class ToolArgumentResolver {
  private static final Pattern TEMPLATE = Pattern.compile("\\$\\{([^}]+)}");
  private static final Set<String> DISCOVERY_TOOLS = Set.of(
      "os.file.locate", "os.disk.find_large_files");
  private static final Set<String> EXISTING_PATH_TOOLS = Set.of(
      "os.file.info", "os.file.read", "os.file.list", "os.file.du",
      "os.file.diff", "os.file.delete", "os.file.rmtree", "os.file.compress",
      "os.file.edit", "os.config.apply", "os.config.replace",
      "os.config.validate", "os.config.restore", "os.config.diff");
  private static final List<String> PATH_KEYS = List.of("path", "pathA", "pathB", "backup");

  public record Resolution(Map<String,Object> args, Map<String,String> sources) {}

  public static class ResolutionException extends IllegalArgumentException {
    public ResolutionException(String message) { super(message); }
  }

  @SuppressWarnings("unchecked")
  public Resolution resolve(Map<String,Object> step, List<Map<String,Object>> evidence, String userInput) {
    Map<String,Object> raw = step.get("args") instanceof Map<?,?> m
        ? new LinkedHashMap<>((Map<String,Object>) m) : new LinkedHashMap<>();
    Map<String,String> sources = new LinkedHashMap<>();
    Object expanded = resolveValue(raw, evidence, sources, "args");
    Map<String,Object> args = expanded instanceof Map<?,?> m
        ? new LinkedHashMap<>((Map<String,Object>) m) : new LinkedHashMap<>();
    String tool = String.valueOf(step.getOrDefault("tool", ""));
    boolean change = "change".equals(String.valueOf(step.getOrDefault("type", "")));

    reconcilePaths(tool, args, evidence, userInput == null ? "" : userInput, change, sources);
    reconcileScalar("serviceName", "services", "name", args, evidence, userInput, change, sources);
    reconcileScalar("pid", "processes", "pid", args, evidence, userInput, change, sources);
    reconcileScalar("port", "listeners", "port", args, evidence, userInput, change, sources);
    rejectUnresolvedReferences(args);
    return new Resolution(args, sources);
  }

  private Object resolveValue(Object value, List<Map<String,Object>> evidence,
                              Map<String,String> sources, String location) {
    if (value instanceof Map<?,?> map) {
      if (map.size() == 1 && map.containsKey("$ref")) {
        String ref = String.valueOf(map.get("$ref")).trim();
        Object resolved = lookupReference(ref, evidence);
        if (resolved == null) throw referenceFailure(ref, evidence);
        sources.put(location, "DISCOVERED:" + stepPart(ref));
        return deepCopy(resolved);
      }
      Map<String,Object> out = new LinkedHashMap<>();
      for (Map.Entry<?,?> e : map.entrySet()) {
        String key = String.valueOf(e.getKey());
        out.put(key, resolveValue(e.getValue(), evidence, sources, location + "." + key));
      }
      return out;
    }
    if (value instanceof List<?> list) {
      List<Object> out = new ArrayList<>();
      for (int i = 0; i < list.size(); i++) {
        out.add(resolveValue(list.get(i), evidence, sources, location + "[" + i + "]"));
      }
      return out;
    }
    if (value instanceof String text) {
      Matcher whole = TEMPLATE.matcher(text);
      if (whole.matches()) {
        String ref = whole.group(1).trim();
        Object resolved = lookupReference(ref, evidence);
        if (resolved == null) throw referenceFailure(ref, evidence);
        sources.put(location, "DISCOVERED:" + stepPart(ref));
        return deepCopy(resolved);
      }
      Matcher matcher = TEMPLATE.matcher(text);
      StringBuffer sb = new StringBuffer();
      while (matcher.find()) {
        String ref = matcher.group(1).trim();
        Object resolved = lookupReference(ref, evidence);
        if (resolved == null) throw referenceFailure(ref, evidence);
        matcher.appendReplacement(sb, Matcher.quoteReplacement(String.valueOf(resolved)));
        sources.put(location, "DISCOVERED:" + stepPart(ref));
      }
      matcher.appendTail(sb);
      return sb.toString();
    }
    return value;
  }

  @SuppressWarnings("unchecked")
  private Object lookupReference(String reference, List<Map<String,Object>> evidence) {
    int dot = reference.indexOf('.');
    if (dot <= 0) return null;
    String stepId = reference.substring(0, dot);
    String selector = reference.substring(dot + 1);
    Map<String,Object> item = evidence.stream()
        .filter(e -> stepId.equals(String.valueOf(e.get("step"))))
        .findFirst().orElse(null);
    if (item == null) return null;

    Map<String,Object> result = item.get("result") instanceof Map<?,?> m
        ? (Map<String,Object>) m : Map.of();
    Object normalized = result.get("normalized");

    // Shorthand references always prefer observed facts, never discovery input args.
    if (selector.equals("path")) return firstPath(normalized, result);
    if (selector.equals("parentPath")) return parentPath(normalized, result);
    // Backward compatibility: older plans used this over-specific shape. Some
    // executor versions return paths as strings, others as {path,...} objects.
    // Resolve both through the semantic path extractor instead of depending on
    // the serialized collection element type.
    if (selector.equals("normalized.paths[0].path")
        || selector.equals("normalized.files[0].path"))
      return firstPath(normalized, result);
    if (selector.equals("result")) {
      Object primary = firstPrimaryFact(normalized);
      return primary != null ? primary : result.get("stdout");
    }
    if (selector.equals("stdout")) return result.get("stdout");
    if (selector.startsWith("normalized.")) return select(normalized, selector.substring("normalized.".length()));
    if (selector.equals("normalized")) return normalized;

    Object fromFacts = select(normalized, selector);
    if (fromFacts != null) return fromFacts;
    return select(item, selector);
  }

  @SuppressWarnings("unchecked")
  private ResolutionException referenceFailure(String reference,
                                                List<Map<String,Object>> evidence) {
    int dot = reference.indexOf('.');
    String stepId = dot > 0 ? reference.substring(0, dot) : reference;
    String selector = dot > 0 ? reference.substring(dot + 1) : "";
    Map<String,Object> item = evidence.stream()
        .filter(e -> stepId.equals(String.valueOf(e.get("step"))))
        .findFirst().orElse(null);
    if (item == null) {
      return new ResolutionException("参数引用的前序步骤不存在: " + reference);
    }
    Map<String,Object> result = item.get("result") instanceof Map<?,?> m
        ? (Map<String,Object>) m : Map.of();
    String status = String.valueOf(result.getOrDefault("status", "UNKNOWN"));
    if (!"SUCCESS".equals(status)) {
      return new ResolutionException("前序工具 " + stepId + " 执行未成功（" + status
          + "），已停止后续操作: " + reference);
    }
    Object normalized = result.get("normalized");
    if ((selector.equals("path") || selector.equals("parentPath")
        || selector.contains("paths[") || selector.contains("files["))
        && firstPath(normalized, result) == null) {
      return new ResolutionException("前序发现工具 " + stepId
          + " 未发现任何匹配目标，已停止后续操作（不会猜测路径）");
    }
    return new ResolutionException("前序工具 " + stepId
        + " 未返回引用所需字段: " + reference);
  }

  private Object select(Object root, String selector) {
    if (root == null || selector == null || selector.isBlank()) return root;
    Object current = root;
    int cursor = 0;
    while (cursor < selector.length()) {
      if (selector.charAt(cursor) == '.') { cursor++; continue; }
      if (selector.charAt(cursor) == '[') {
        int end = selector.indexOf(']', cursor + 1);
        if (end < 0 || !(current instanceof List<?> list)) return null;
        int index;
        try { index = Integer.parseInt(selector.substring(cursor + 1, end)); }
        catch (NumberFormatException e) { return null; }
        if (index < 0 || index >= list.size()) return null;
        current = list.get(index);
        cursor = end + 1;
      } else {
        int end = cursor;
        while (end < selector.length() && selector.charAt(end) != '.' && selector.charAt(end) != '[') end++;
        String key = selector.substring(cursor, end);
        if (!(current instanceof Map<?,?> map)) return null;
        current = map.get(key);
        cursor = end;
      }
    }
    return current;
  }

  private void reconcilePaths(String tool, Map<String,Object> args,
                              List<Map<String,Object>> evidence, String userInput,
                              boolean change, Map<String,String> sources) {
    if (DISCOVERY_TOOLS.contains(tool)) return;
    boolean requiresExisting = EXISTING_PATH_TOOLS.contains(tool);
    List<PathFact> facts = pathFacts(evidence);
    for (String key : PATH_KEYS) {
      if (!args.containsKey(key) && !"path".equals(key)) continue;
      Object value = args.get(key);
      if (value != null && !(value instanceof String)) continue;
      String current = value == null ? "" : String.valueOf(value).trim();
      String sourceKey = "args." + key;
      if (sources.getOrDefault(sourceKey, "").startsWith("DISCOVERED")) continue;
      String resolved = resolvePathCandidate(current, facts, userInput, change && requiresExisting, tool, key);
      if (resolved != null && !resolved.equals(current)) {
        args.put(key, resolved);
        PathFact fact = facts.stream().filter(f -> f.path().equals(resolved)).findFirst().orElse(null);
        sources.put(sourceKey, fact == null ? "DISCOVERED" : "DISCOVERED:" + fact.step());
      } else if (isExplicitUserValue(current, userInput)) {
        sources.putIfAbsent(sourceKey, "USER_INPUT");
      }
    }

    Object filesObj = args.get("files");
    if (filesObj instanceof List<?> files) {
      for (int i = 0; i < files.size(); i++) {
        if (!(files.get(i) instanceof Map<?,?> rawFile)) continue;
        @SuppressWarnings("unchecked") Map<String,Object> file = new LinkedHashMap<>((Map<String,Object>) rawFile);
        String current = String.valueOf(file.getOrDefault("path", "")).trim();
        String sourceKey = "args.files[" + i + "].path";
        if (sources.getOrDefault(sourceKey, "").startsWith("DISCOVERED")) continue;
        String resolved = resolvePathCandidate(current, facts, userInput, change, tool, sourceKey);
        if (resolved != null) file.put("path", resolved);
        ((List<Object>) files).set(i, file);
        if (resolved != null && !resolved.equals(current)) {
          PathFact fact = facts.stream().filter(f -> f.path().equals(resolved)).findFirst().orElse(null);
          sources.put(sourceKey, fact == null ? "DISCOVERED" : "DISCOVERED:" + fact.step());
        }
      }
    }
  }

  private String resolvePathCandidate(String current, List<PathFact> facts, String userInput,
                                      boolean mustBeTrusted, String tool, String key) {
    if (isExplicitUserValue(current, userInput)) return current;
    List<PathFact> candidates = new ArrayList<>(facts);
    String basename = basename(current);
    if (!basename.isBlank()) {
      List<PathFact> matching = candidates.stream()
          .filter(f -> basename.equals(basename(f.path())))
          .toList();
      if (!matching.isEmpty()) candidates = matching;
    }
    List<String> unique = candidates.stream().map(PathFact::path).filter(this::isAbsolutePath).distinct().toList();
    if (unique.size() == 1) return unique.get(0);
    if (unique.size() > 1 && mustBeTrusted) {
      throw new ResolutionException("高风险工具 " + tool + " 的参数 " + key
          + " 对应多个真实目标，必须明确选择: " + unique);
    }
    if (mustBeTrusted) {
      throw new ResolutionException("高风险工具 " + tool + " 的参数 " + key
          + " 不是用户明确提供的绝对路径，也没有唯一的工具定位结果，已拒绝审批");
    }
    return current.isBlank() ? null : current;
  }

  private void reconcileScalar(String argName, String collection, String factField,
                               Map<String,Object> args, List<Map<String,Object>> evidence,
                               String userInput, boolean change, Map<String,String> sources) {
    if (!args.containsKey(argName)) return;
    Object current = args.get(argName);
    if (current != null && isExplicitUserValue(String.valueOf(current), userInput)) {
      sources.putIfAbsent("args." + argName, "USER_INPUT");
      return;
    }
    List<ScalarFact> facts = scalarFacts(evidence, collection, factField);
    List<Object> values = facts.stream().map(ScalarFact::value).distinct().toList();
    if (values.size() == 1) {
      args.put(argName, values.get(0));
      sources.put("args." + argName, "DISCOVERED:" + facts.get(0).step());
    } else if (change && values.size() > 1) {
      throw new ResolutionException("高风险参数 " + argName + " 对应多个真实目标，必须明确选择: " + values);
    }
  }

  @SuppressWarnings("unchecked")
  private List<PathFact> pathFacts(List<Map<String,Object>> evidence) {
    LinkedHashMap<String,PathFact> out = new LinkedHashMap<>();
    for (Map<String,Object> e : evidence) {
      Map<String,Object> result = e.get("result") instanceof Map<?,?> m ? (Map<String,Object>) m : Map.of();
      if (!"SUCCESS".equals(String.valueOf(result.get("status")))) continue;
      String step = String.valueOf(e.getOrDefault("step", "?"));
      Object normalized = result.get("normalized");
      collectPaths(normalized, step, out);
      if (out.isEmpty() || "os.file.locate".equals(String.valueOf(e.get("tool")))) {
        collectPathsFromText(String.valueOf(result.getOrDefault("stdout", "")), step, out);
      }
    }
    return new ArrayList<>(out.values());
  }

  private void collectPaths(Object normalized, String step, Map<String,PathFact> out) {
    if (!(normalized instanceof Map<?,?> map)) return;
    Object paths = map.get("paths");
    if (paths instanceof List<?> list) {
      for (Object item : list) {
        Object pathValue = item instanceof Map<?,?> m ? m.get("path") : item;
        String path = pathValue == null ? "" : String.valueOf(pathValue);
        if (isAbsolutePath(path)) out.putIfAbsent(path, new PathFact(path, step));
      }
    }
    Object path = map.get("path");
    if (path != null && isAbsolutePath(String.valueOf(path))) {
      String p = String.valueOf(path);
      out.putIfAbsent(p, new PathFact(p, step));
    }
  }

  private void collectPathsFromText(String stdout, String step, Map<String,PathFact> out) {
    if (stdout == null) return;
    for (String line : stdout.lines().toList()) {
      String candidate = line.trim();
      int tab = candidate.lastIndexOf('\t');
      if (tab >= 0) candidate = candidate.substring(tab + 1).trim();
      int equals = candidate.indexOf('=');
      if (equals >= 0 && candidate.substring(equals + 1).trim().startsWith("/")) {
        candidate = candidate.substring(equals + 1).trim();
      }
      int note = candidate.indexOf('（');
      if (note > 0) candidate = candidate.substring(0, note).trim();
      if (isAbsolutePath(candidate)) out.putIfAbsent(candidate, new PathFact(candidate, step));
    }
  }

  @SuppressWarnings("unchecked")
  private List<ScalarFact> scalarFacts(List<Map<String,Object>> evidence, String collection, String field) {
    List<ScalarFact> out = new ArrayList<>();
    for (Map<String,Object> e : evidence) {
      Map<String,Object> result = e.get("result") instanceof Map<?,?> m ? (Map<String,Object>) m : Map.of();
      if (!"SUCCESS".equals(String.valueOf(result.get("status")))) continue;
      if (!(result.get("normalized") instanceof Map<?,?> normalized)) continue;
      Object items = normalized.get(collection);
      if (!(items instanceof List<?> list)) continue;
      for (Object item : list) {
        if (item instanceof Map<?,?> fact && fact.get(field) != null) {
          out.add(new ScalarFact(fact.get(field), String.valueOf(e.getOrDefault("step", "?"))));
        }
      }
    }
    return out;
  }

  private Object firstPath(Object normalized, Map<String,Object> result) {
    LinkedHashMap<String,PathFact> found = new LinkedHashMap<>();
    collectPaths(normalized, "", found);
    if (found.isEmpty()) collectPathsFromText(String.valueOf(result.getOrDefault("stdout", "")), "", found);
    return found.isEmpty() ? null : found.keySet().iterator().next();
  }

  private Object parentPath(Object normalized, Map<String,Object> result) {
    Object first = firstPath(normalized, result);
    if (first == null) return null;
    try {
      Path parent = Path.of(String.valueOf(first)).getParent();
      // 入参是目标 Linux 主机上的路径，控制面在 Windows 上时也要保留 POSIX 分隔符。
      return parent == null ? null : parent.toString().replace(java.io.File.separatorChar, '/');
    } catch (Exception ignored) { return null; }
  }

  private Object firstPrimaryFact(Object normalized) {
    if (!(normalized instanceof Map<?,?> map)) return null;
    for (String key : List.of("paths", "services", "listeners", "processes")) {
      Object value = map.get(key);
      if (value instanceof List<?> list && !list.isEmpty()) return list.get(0);
    }
    return map.get("value");
  }

  private void rejectUnresolvedReferences(Object value) {
    if (value instanceof String text && text.contains("${")) {
      throw new ResolutionException("工具参数仍包含未解析引用: " + text);
    }
    if (value instanceof Map<?,?> map) {
      if (map.containsKey("$ref")) throw new ResolutionException("工具参数仍包含未解析 $ref: " + map.get("$ref"));
      map.values().forEach(this::rejectUnresolvedReferences);
    }
    if (value instanceof List<?> list) list.forEach(this::rejectUnresolvedReferences);
  }

  private boolean isExplicitUserValue(String value, String userInput) {
    if (value == null || value.isBlank() || userInput == null) return false;
    return userInput.contains(value);
  }

  private boolean isAbsolutePath(String value) {
    return value != null && value.startsWith("/") && !value.contains("\n") && !value.contains("\t");
  }

  private String basename(String value) {
    try {
      if (value == null || value.isBlank()) return "";
      Path name = Path.of(value).getFileName();
      return name == null ? "" : name.toString();
    } catch (Exception ignored) { return ""; }
  }

  private String stepPart(String ref) {
    int dot = ref.indexOf('.');
    return dot > 0 ? ref.substring(0, dot) : ref;
  }

  @SuppressWarnings("unchecked")
  private Object deepCopy(Object value) {
    if (value instanceof Map<?,?> map) {
      Map<String,Object> copy = new LinkedHashMap<>();
      map.forEach((k,v) -> copy.put(String.valueOf(k), deepCopy(v)));
      return copy;
    }
    if (value instanceof List<?> list) return list.stream().map(this::deepCopy).toList();
    return value;
  }

  private record PathFact(String path, String step) {}
  private record ScalarFact(Object value, String step) {}
}
