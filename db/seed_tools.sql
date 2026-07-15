-- 核心工具清单：与 MCP-like Tool Registry 对齐
INSERT INTO tools(name,version,title,description,category,risk_level,mode,input_schema,output_schema,executor_account,approval_required,enabled)
VALUES
('os.process.list','1.0.0','进程列表','ps 进程采集','process','LOW','READ_ONLY','{}','{}','agent_ro',false,true),
('os.process.zombie_scan','1.0.0','僵尸进程扫描','ps + pstree','process','LOW','READ_ONLY','{}','{}','agent_ro',false,true),
('os.net.ports','1.0.0','端口占用','ss/netstat/lsof','network','LOW','READ_ONLY','{}','{}','agent_ro',false,true),
('os.disk.usage','1.0.0','磁盘使用率','df -h / df -i','disk','LOW','READ_ONLY','{}','{}','agent_ro',false,true),
('os.disk.find_large_files','1.0.0','大文件定位','find + stat','disk','LOW','READ_ONLY','{"path":"^/(var|tmp|home|opt)(/.*)?$"}','{}','agent_ro',false,true),
('os.service.restart','1.0.0','服务重启','systemctl restart allowlist','service','HIGH','CHANGE_RISKY','{"serviceName":"allowlist","dryRun":"boolean"}','{}','agent_ops',true,true);
