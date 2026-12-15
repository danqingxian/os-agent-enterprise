-- V23 起的工具更新依赖这些列。部分早期部署已手动补列，保留其定义和数据。
SET @changes = (
    SELECT CONCAT_WS(', ',
        IF(MAX(column_name = 'template'), NULL, 'ADD COLUMN template TEXT'),
        IF(MAX(column_name = 'approval_policy'), NULL, 'ADD COLUMN approval_policy VARCHAR(64)'),
        IF(MAX(column_name = 'call_count'), NULL, 'ADD COLUMN call_count BIGINT NOT NULL DEFAULT 0'),
        IF(MAX(column_name = 'timeout'), NULL, 'ADD COLUMN timeout VARCHAR(32) DEFAULT ''10s'''),
        IF(MAX(column_name = 'constraints'), NULL, 'ADD COLUMN `constraints` TEXT')
    )
    FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'tools'
);
SET @sql = IF(@changes = '', 'SELECT 1', CONCAT('ALTER TABLE tools ', @changes));
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

UPDATE tools SET approval_policy = IF(approval_required, '需审批', '无需审批')
WHERE approval_policy IS NULL;
