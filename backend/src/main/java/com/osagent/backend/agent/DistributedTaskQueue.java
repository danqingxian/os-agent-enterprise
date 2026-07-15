package com.osagent.backend.agent;

import com.osagent.backend.db.Db;
import com.osagent.backend.common.Jsons;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

import java.net.InetAddress;
import java.util.*;
import java.util.concurrent.*;

@Component
public class DistributedTaskQueue {

    private static final Logger log = LoggerFactory.getLogger(DistributedTaskQueue.class);

    private final Db db;
    private final String instanceId;

    /** 心跳线程 */
    private final ScheduledExecutorService heartbeatExecutor = Executors.newSingleThreadScheduledExecutor();

    public DistributedTaskQueue(Db db) {
        this.db = db;
        this.instanceId = UUID.randomUUID().toString().substring(0, 8);
    }

    @PostConstruct
    public void init() {
        log.info("DistributedTaskQueue 初始化, instanceId={}", instanceId);
        registerInstance();
        heartbeatExecutor.scheduleAtFixedRate(this::heartbeat, 5, 15, TimeUnit.SECONDS);
    }

    @PreDestroy
    public void shutdown() {
        heartbeatExecutor.shutdownNow();
        try {
            db.delete("DELETE FROM instance_heartbeats WHERE instance_id=?", instanceId);
        } catch (Exception ignored) {}
    }

    /** 提交任务 — 多实例安全 */
    public void submit(String taskType, Map<String, Object> taskData) {
        try {
            db.insert(
                "INSERT INTO distributed_tasks (task_type, task_data, status) VALUES (?,?,?)",
                taskType, Jsons.toJson(taskData), "PENDING"
            );
        } catch (Exception e) {
            log.warn("提交任务失败: {}", e.getMessage());
        }
    }

    /** 抢占一个待处理任务 — 原子 UPDATE + SELECT 确保多实例安全 */
    public Optional<Map<String, Object>> claim(String taskType) {
        try {
            // 原子抢占：先 UPDATE 认领，再 SELECT 获取
            int updated = db.update(
                "UPDATE distributed_tasks SET status='CLAIMED', instance_id=?, claimed_at=CURRENT_TIMESTAMP WHERE id=(SELECT id FROM (SELECT id FROM distributed_tasks WHERE task_type=? AND status='PENDING' ORDER BY created_at LIMIT 1) AS t)",
                instanceId, taskType
            );
            if (updated == 0) return Optional.empty();

            List<Map<String, Object>> rows = db.list(
                "SELECT id, task_data FROM distributed_tasks WHERE instance_id=? AND status='CLAIMED' AND task_type=? ORDER BY claimed_at DESC LIMIT 1",
                instanceId, taskType
            );
            if (rows.isEmpty()) return Optional.empty();

            Map<String, Object> row = rows.get(0);
            log.info("实例 {} 抢占任务 id={} type={}", instanceId, row.get("id"), taskType);
            return Optional.of(row);
        } catch (Exception e) {
            log.warn("抢占任务失败: {}", e.getMessage());
            return Optional.empty();
        }
    }

    /** 完成任务 */
    public void complete(long taskId, String result) {
        db.update(
            "UPDATE distributed_tasks SET status='COMPLETED', completed_at=CURRENT_TIMESTAMP, task_data=CONCAT(IFNULL(task_data,''),?) WHERE id=?",
            " result:" + (result != null && result.length() > 500 ? result.substring(0, 500) : result), taskId
        );
    }

    /** 任务失败 */
    public void fail(long taskId, String error) {
        db.update(
            "UPDATE distributed_tasks SET status='FAILED', retries=retries+1, error_msg=?, completed_at=CURRENT_TIMESTAMP WHERE id=?",
            error != null && error.length() > 500 ? error.substring(0, 500) : error, taskId
        );
    }

    /** 清理僵尸任务（超时未完成的CLAIMED任务回退为PENDING） */
    public int cleanupStaleTasks(int timeoutMinutes) {
        try {
            int cleaned = db.update(
                "UPDATE distributed_tasks SET status='PENDING', instance_id=NULL, claimed_at=NULL WHERE status='CLAIMED' AND claimed_at < DATE_SUB(NOW(), INTERVAL ? MINUTE)",
                timeoutMinutes
            );
            if (cleaned > 0) log.info("清理僵尸任务: {}条", cleaned);
            return cleaned;
        } catch (Exception e) {
            return 0;
        }
    }

    /** 获取活跃实例列表 */
    public List<Map<String, Object>> activeInstances() {
        try {
            return db.list(
                "SELECT * FROM instance_heartbeats WHERE last_heartbeat > DATE_SUB(NOW(), INTERVAL 30 SECOND)"
            );
        } catch (Exception e) {
            return List.of();
        }
    }

    public String instanceId() {
        return instanceId;
    }

    private void registerInstance() {
        try {
            String host = InetAddress.getLocalHost().getHostName();
            db.insert(
                "INSERT INTO instance_heartbeats (instance_id, host, started_at, last_heartbeat) VALUES (?,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP) ON DUPLICATE KEY UPDATE last_heartbeat=CURRENT_TIMESTAMP",
                instanceId, host
            );
            log.info("注册实例: id={} host={}", instanceId, host);
        } catch (Exception e) {
            log.warn("注册实例失败: {}", e.getMessage());
        }
    }

    private void heartbeat() {
        try {
            db.update("UPDATE instance_heartbeats SET last_heartbeat=CURRENT_TIMESTAMP WHERE instance_id=?", instanceId);
        } catch (Exception ignored) {}
    }
}
