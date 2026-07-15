CREATE TABLE IF NOT EXISTS knowledge_bases (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  name VARCHAR(128) NOT NULL UNIQUE,
  type VARCHAR(64) DEFAULT 'manual',
  description TEXT,
  doc_count INT DEFAULT 0,
  vector_count BIGINT DEFAULT 0,
  hit_rate DECIMAL(5,2) DEFAULT 0.00,
  status VARCHAR(16) DEFAULT 'ENABLED',
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='知识库表';

CREATE TABLE IF NOT EXISTS system_backups (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  backup_name VARCHAR(255) NOT NULL,
  backup_type VARCHAR(32) NOT NULL COMMENT 'FULL/INCREMENTAL',
  backup_size DECIMAL(18,2) COMMENT '备份大小(MB)',
  status VARCHAR(32) DEFAULT 'RUNNING',
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  completed_at DATETIME
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='系统备份表';

CREATE TABLE IF NOT EXISTS notify_settings (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  setting_key VARCHAR(128) UNIQUE NOT NULL,
  setting_value VARCHAR(255),
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='通知设置表';

INSERT IGNORE INTO knowledge_bases (name, type, description, doc_count, vector_count, hit_rate, status) VALUES
('运维手册', 'manual', '系统运维操作指南', 0, 0, 0.00, 'ENABLED'),
('安全策略库', 'policy', '安全防护策略文档', 0, 0, 0.00, 'ENABLED'),
('故障处理SOP', 'sop', '常见故障处理标准流程', 0, 0, 0.00, 'ENABLED'),
('配置基线', 'baseline', '系统配置安全基线', 0, 0, 0.00, 'ENABLED');