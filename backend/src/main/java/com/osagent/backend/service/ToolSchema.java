package com.osagent.backend.service;

import java.util.*;
import org.springframework.stereotype.Component;

/**
 * OpenAI Function Call 兼容的工具 Schema 定义。
 * 标准化工具接口，供 LLM 进行 tool_choice 自动选择。
 */
@Component
public class ToolSchema {

    /** 生成 OpenAI 兼容的 tools 定义数组 */
    public List<Map<String,Object>> buildFunctionDefs(List<Map<String,Object>> tools) {
        List<Map<String,Object>> defs = new ArrayList<>();
        for (Map<String,Object> t : tools) {
            String name = String.valueOf(t.get("name"));
            String desc = String.valueOf(t.getOrDefault("title", name));
            String category = String.valueOf(t.getOrDefault("category", ""));
            Map<String,Object> props = buildParams(t);

            defs.add(Map.of(
                "type", "function",
                "function", Map.of(
                    "name", name,
                    "description", desc + " (分类:" + category + ")",
                    "parameters", Map.of(
                        "type", "object",
                        "properties", props,
                        "required", List.of()
                    )
                )
            ));
        }
        return defs;
    }

    /** 根据工具模板推断参数 schema */
    private Map<String,Object> buildParams(Map<String,Object> tool) {
        Map<String,Object> props = new LinkedHashMap<>();
        String template = String.valueOf(tool.getOrDefault("template", ""));
        String name = String.valueOf(tool.get("name"));

        // 常见工具参数
        if (name.contains("disk.usage")) {
            // df -h: 无参数
        } else if (name.contains("disk.find_large_files")) {
            props.put("path", Map.of("type","string","description","搜索路径，默认 /var/log"));
            props.put("minSizeMb", Map.of("type","integer","description","最小文件大小(MB)，默认 100"));
            props.put("maxDepth", Map.of("type","integer","description","最大搜索深度，默认 4"));
        } else if (name.contains("process")) {
            // ps: 无参数
        } else if (name.contains("net.ports")) {
            // ss/netstat: 无参数
        } else if (name.contains("service.status")) {
            props.put("serviceName", Map.of("type","string","description","服务名，如 nginx/redis/opengauss"));
        } else if (name.contains("service.restart")) {
            props.put("serviceName", Map.of("type","string","description","服务名，如 nginx/redis/opengauss"));
        } else if (name.contains("log.journal_query")) {
            props.put("limit", Map.of("type","integer","description","返回条数，默认 50"));
            props.put("unit", Map.of("type","string","description","过滤服务名，如 nginx.service"));
        } else if (name.contains("file.compress")) {
            props.put("path", Map.of("type","string","description","要压缩的文件路径"));
        } else if (name.contains("file.delete")) {
            props.put("path", Map.of("type","string","description","要删除的文件路径"));
        } else if (name.contains("nginx.test_config")) {
            // nginx -t: 无参数
        } else if (name.contains("config.diff")) {
            props.put("path", Map.of("type","string","description","配置文件路径"));
        }

        return props;
    }

    /** 生成工具选择提示词（供LLM理解可用工具） */
    public String buildToolPrompt(List<Map<String,Object>> tools) {
        StringBuilder sb = new StringBuilder("可用工具列表：\n");
        for (Map<String,Object> t : tools) {
            sb.append("- **").append(t.get("name")).append("**: ")
              .append(t.getOrDefault("title", "")).append(" (")
              .append(t.getOrDefault("category", "")).append(")\n");
        }
        return sb.toString();
    }
}
