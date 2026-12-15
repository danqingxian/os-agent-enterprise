package com.osagent.backend.service;

import com.osagent.backend.db.Db;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.Set;

/** The legacy client has one configured executor. Inventory rows do not create remote connections. */
@Component
public class LegacyNodeBinding {
    private final Db db;
    private final boolean localExecutor;

    public LegacyNodeBinding(Db db, @Value("${app.executor.base-url}") String baseUrl) {
        this.db = db;
        String host = URI.create(baseUrl).getHost();
        this.localExecutor = host != null && Set.of("localhost", "127.0.0.1", "[::1]").contains(host);
    }

    public long id() {
        return db.opt("select id from nodes where node_name='local-kylin-node' order by id limit 1")
            .map(row -> ((Number) row.get("id")).longValue())
            .orElseThrow(() -> new IllegalStateException("旧版单节点执行器尚未绑定"));
    }

    public void requireManaged(Long nodeId) {
        if (nodeId == null || id() != nodeId) {
            throw new IllegalArgumentException("旧工作台仅支持已绑定的单节点执行器，其他节点请使用新版工作台");
        }
    }

    public boolean localMetricsAvailable() {
        return localExecutor && java.nio.file.Files.isReadable(java.nio.file.Path.of("/proc/stat"))
            && java.nio.file.Files.isReadable(java.nio.file.Path.of("/proc/meminfo"));
    }
}
