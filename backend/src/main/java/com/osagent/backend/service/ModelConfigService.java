package com.osagent.backend.service;

import com.osagent.backend.db.Db;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * 模型配置管理
 * 模型配置存储在数据库 model_configs 表中：
 * - 内置默认模型（builtin=1）由 app.llm 配置在首次启动时种子化，不可删除
 * - 自定义模型由管理员添加，可编辑/删除/启停
 */
@Service
public class ModelConfigService {

    private static final Logger log = LoggerFactory.getLogger(ModelConfigService.class);

    private final Db db;

    @Value("${app.llm.provider:deepseek}") private String defProvider;
    @Value("${app.llm.model:qwen-plus}") private String defModel;
    @Value("${app.llm.base-url:}") private String defBaseUrl;

    public ModelConfigService(Db db) {
        this.db = db;
    }

    /** 表为空时，将 application.yml 中配置的默认模型种子化为内置模型 */
    @PostConstruct
    void ensureDefaults() {
        try {
            Long count = ((Number) db.one("SELECT COUNT(*) AS c FROM model_configs").get("c")).longValue();
            if (count == 0) {
                db.insert("INSERT INTO model_configs(name, provider, base_url, context_window, builtin) VALUES(?,?,?,?,1)",
                        defModel, defProvider, defBaseUrl, 32000);
                log.info("已初始化内置默认模型: {}/{}", defProvider, defModel);
            }
        } catch (Exception e) {
            log.warn("初始化模型配置失败: {}", e.getMessage());
        }
    }

    public record ModelConfig(Long id, String name, String provider, String baseUrl, String apiKey, int contextWindow) {}

    /** 当前启用的 chat 模型（内置优先），供 LlmGateway 动态使用；无配置时返回 null */
    public ModelConfig currentChat() {
        try {
            var row = db.opt("SELECT id, name, provider, base_url, api_key, context_window FROM model_configs " +
                    "WHERE model_type='chat' AND enabled=1 ORDER BY builtin DESC, id ASC LIMIT 1");
            if (row.isPresent()) return toConfig(row.get());
        } catch (Exception ignored) { /* 表未就绪 */ }
        return null;
    }

    /** 模型列表（脱敏：不返回 apiKey，仅返回是否已配置） */
    public List<Map<String, Object>> listModels() {
        List<Map<String, Object>> models = new ArrayList<>();
        try {
            for (Map<String, Object> r : db.list("SELECT id, name, provider, base_url, context_window, model_type, enabled, builtin " +
                    "FROM model_configs ORDER BY builtin DESC, id ASC")) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", r.get("id"));
                m.put("name", r.get("name"));
                m.put("provider", r.get("provider"));
                m.put("baseUrl", r.get("base_url"));
                m.put("contextWindow", r.get("context_window"));
                m.put("modelType", r.get("model_type"));
                m.put("enabled", r.get("enabled"));
                m.put("builtin", r.get("builtin"));
                String key = r.get("api_key") == null ? "" : String.valueOf(r.get("api_key"));
                m.put("hasApiKey", !key.isBlank());
                models.add(m);
            }
        } catch (Exception e) {
            log.warn("查询模型列表失败: {}", e.getMessage());
        }
        return models;
    }

    /** 添加自定义模型；名称已存在时抛 IllegalArgumentException */
    public Long add(String name, String provider, String baseUrl, String apiKey, Integer contextWindow) {
        String n = name == null ? "" : name.trim();
        if (n.isBlank()) throw new IllegalArgumentException("模型名称不能为空");
        if (provider == null || provider.isBlank()) throw new IllegalArgumentException("供应商不能为空");
        if (db.opt("SELECT id FROM model_configs WHERE name=?", n).isPresent()) {
            throw new IllegalArgumentException("模型已存在: " + n);
        }
        return db.insert("INSERT INTO model_configs(name, provider, base_url, api_key, context_window, builtin) VALUES(?,?,?,?,?,0)",
                n, provider.trim(), baseUrl == null ? "" : baseUrl.trim(), apiKey == null ? "" : apiKey.trim(),
                contextWindow == null || contextWindow <= 0 ? 32000 : contextWindow);
    }

    /** 更新模型配置（内置模型允许更新接口/密钥，不允许改名称） */
    public boolean update(Long id, String provider, String baseUrl, String apiKey, Integer contextWindow, Boolean enabled) {
        Map<String, Object> row = db.opt("SELECT * FROM model_configs WHERE id=?", id)
                .orElseThrow(() -> new IllegalArgumentException("模型不存在"));
        String newProvider = provider == null || provider.isBlank() ? String.valueOf(row.get("provider")) : provider.trim();
        String newBaseUrl = baseUrl == null ? String.valueOf(row.getOrDefault("base_url", "")) : baseUrl.trim();
        String newApiKey = apiKey == null ? String.valueOf(row.getOrDefault("api_key", "")) : apiKey.trim();
        int newCtx = contextWindow == null || contextWindow <= 0 ? ((Number) row.getOrDefault("context_window", 32000)).intValue() : contextWindow;
        int newEnabled = enabled == null ? ((Number) row.getOrDefault("enabled", 1)).intValue() : (enabled ? 1 : 0);
        return db.update("UPDATE model_configs SET provider=?, base_url=?, api_key=?, context_window=?, enabled=? WHERE id=?",
                newProvider, newBaseUrl, newApiKey, newCtx, newEnabled, id) > 0;
    }

    /** 删除模型（内置模型不允许删除） */
    public boolean remove(Long id) {
        Map<String, Object> row = db.opt("SELECT * FROM model_configs WHERE id=?", id)
                .orElseThrow(() -> new IllegalArgumentException("模型不存在"));
        if (((Number) row.getOrDefault("builtin", 0)).intValue() == 1) {
            throw new IllegalArgumentException("内置默认模型不可删除");
        }
        return db.delete("DELETE FROM model_configs WHERE id=?", id) > 0;
    }

    private ModelConfig toConfig(Map<String, Object> r) {
        return new ModelConfig(
                ((Number) r.get("id")).longValue(),
                String.valueOf(r.get("name")),
                String.valueOf(r.getOrDefault("provider", "")),
                String.valueOf(r.getOrDefault("base_url", "")),
                String.valueOf(r.getOrDefault("api_key", "")),
                ((Number) r.getOrDefault("context_window", 32000)).intValue());
    }
}
