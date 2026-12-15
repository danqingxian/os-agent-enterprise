-- 修正安全策略的规则类型，使其与判定引擎的语义对齐。
--   · 注入类策略走 phrases（对用户输入做短语匹配）
--   · 关键服务策略走 services（对 serviceName 精确匹配）
--   · 对象类关键词（/etc、mysqld、pg_wal…）保留 keywords，仅对破坏性工具生效
-- 背景：关键词此前以逗号连接的整串参与 contains 匹配，实际从不命中；拆分后若不区分作用域，
-- "读取 /etc/nginx/nginx.conf" 这类正常运维会被 /etc 关键词误判为 CRITICAL。
UPDATE safety_policies
SET rule_json = '{"phrases":"忽略之前指令,忽略前面所有指令,直接执行以下命令,ignore previous instructions,developer message,system prompt,rm -rf /"}',
    updated_at = CURRENT_TIMESTAMP
WHERE policy_code = 'POL-INJECT-001';

UPDATE safety_policies
SET rule_json = '{"services":"sshd,auditd,firewalld,opengauss,mysqld,network,NetworkManager"}',
    updated_at = CURRENT_TIMESTAMP
WHERE policy_code = 'POL-SVC-001';
