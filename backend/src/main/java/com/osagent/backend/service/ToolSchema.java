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
        } else if (name.contains("file.rmtree")) {
            props.put("path", Map.of("type","string","description","要递归删除的目录绝对路径（白名单内，禁止系统关键目录）"));
            props.put("dryRun", Map.of("type","boolean","description","预演模式，仅列出将删除的文件数和总大小不实际删除"));
        } else if (name.contains("file.du")) {
            props.put("path", Map.of("type","string","description","要统计大小的目录/文件绝对路径"));
        } else if (name.contains("nginx.test_config")) {
            // nginx -t: 无参数
        } else if (name.contains("config.diff")) {
            props.put("path", Map.of("type","string","description","配置文件路径"));
        } else if (name.contains("config.replace")) {
            props.put("path", Map.of("type","string","description","配置文件绝对路径（白名单内）"));
            props.put("oldText", Map.of("type","string","description","要替换/删除的原文，必须逐字精确匹配文件实际内容（含缩进/换行）"));
            props.put("newText", Map.of("type","string","description","替换后的新内容；传空字符串表示删除该片段"));
            props.put("diff", Map.of("type","string","description","可选：SEARCH/REPLACE 多块批量替换（与 oldText/newText 二选一）"));
            props.put("occurrence", Map.of("type","integer","description","第几次出现，默认1"));
            props.put("dryRun", Map.of("type","boolean","description","预演模式，仅展示变更不落盘"));
        } else if (name.contains("config.validate")) {
            props.put("path", Map.of("type","string","description","配置文件绝对路径（白名单内）"));
        } else if (name.contains("file.locate")) {
            props.put("name", Map.of("type","string","description","要定位的文件名或通配符，如 settings.xml"));
            props.put("path", Map.of("type","string","description","搜索根目录(逗号分隔)，默认白名单根目录 /etc,/opt,/root,/home,/usr/local 等"));
        } else if (name.contains("bin.which")) {
            props.put("cmd", Map.of("type","string","description","命令名，如 mvn/java/nginx"));
        } else if (name.contains("file.info")) {
            props.put("path", Map.of("type","string","description","文件路径"));
        } else if (name.contains("file.list")) {
            props.put("path", Map.of("type","string","description","目录路径"));
        } else if (name.contains("env.get")) {
            props.put("name", Map.of("type","string","description","环境变量名，如 JAVA_HOME/M2_HOME"));
        } else if (name.contains("file.read")) {
            props.put("path", Map.of("type","string","description","配置文件路径（配置白名单内）"));
        } else if (name.contains("file.diff")) {
            props.put("path", Map.of("type","string","description","配置文件路径（配置白名单内）"));
            props.put("content", Map.of("type","string","description","拟写入的新内容，用于与当前文件做增量比对"));
        } else if (name.contains("config.apply")) {
            props.put("path", Map.of("type","string","description","配置文件路径（配置白名单内）"));
            props.put("content", Map.of("type","string","description","修改后的完整新内容"));
            props.put("dryRun", Map.of("type","boolean","description","预演模式，仅展示变更不落盘"));
        } else if (name.contains("config.restore")) {
            props.put("path", Map.of("type","string","description","配置文件路径（配置白名单内）"));
            props.put("backup", Map.of("type","string","description","指定备份文件路径，缺省自动找最新备份"));
        } else if (name.contains("pkg.install")) {
            props.put("pkg", Map.of("type","string","description","要安装的软件包名，多个用空格分隔，如 'nginx'"));
            props.put("dryRun", Map.of("type","boolean","description","预演模式，仅展示安装命令不实际执行"));
        }

        return props;
    }

    /** 生成工具选择提示词（供LLM理解可用工具） */
    public String buildToolPrompt(List<Map<String,Object>> tools) {
        StringBuilder sb = new StringBuilder("可用工具列表：\n");
        for (Map<String,Object> t : tools) {
            sb.append("- **").append(t.get("name")).append("**: ")
              .append(t.getOrDefault("title", "")).append(" (")
              .append(t.getOrDefault("category", "")).append(")");
            // 附带实际命令模板/参数 schema，让 LLM 看清工具的真实行为（读内容/查状态/定位文件等），避免意图与工具错配
            Object template = t.getOrDefault("template", "");
            if (template != null && !String.valueOf(template).isBlank()) {
                sb.append("，命令: `").append(template).append("`");
            } else {
                // template 为空时展示 input_schema，让 LLM 能按参数定义构造调用（如 os.config.apply 的 path/content/dryRun）
                Object schema = t.getOrDefault("input_schema", "");
                if (schema != null && !String.valueOf(schema).isBlank()) {
                    sb.append("，参数: ").append(String.valueOf(schema));
                }
            }
            sb.append("\n");
        }
        return sb.toString();
    }
}
