# 验收清单

## 构建与单元测试

在仓库根目录执行。Java 测试覆盖规划、参数解析、审批票据与执行器边界，Python 测试覆盖 `actiond` 票据绑定和重放检查。

```bash
mvn test
(cd deploy && python3 -m unittest -v test_actiond)
(cd frontend && pnpm install --frozen-lockfile && pnpm run build)
```

## 本地联调

按 [README](../README.md) 启动依赖、后端、执行器和前端。以下检查需要运行中的服务。

```bash
curl -fsS http://127.0.0.1:19090/api/v1/actuator/health
curl -fsS http://127.0.0.1:8090/actuator/health
```

- [ ] 两个服务都返回 `"status":"UP"`。若后端返回异常，检查数据库迁移和 Redis 连接。
- [ ] 空库首次使用 `admin` 与 `INITIAL_ADMIN_PASSWORD` 指定的密码登录。刷新后能查询当前账号和节点列表。
- [ ] 按[接口速查](API.md)运行 [Postman 集合](../tests/postman/os-agent.postman_collection.json)，检查登录、工具预检与 MCP 工具发现。预检会记录策略判定，不会调用操作系统工具。
- [ ] 在工作台询问“查看磁盘空间使用率”，确认 SSE 持续返回进度。在任务详情中核对工具记录、结果和导出的 Markdown 报告。使用模拟模型时，依据实际工具记录判断是否执行。
- [ ] 如需验证知识库，上传一份无敏感信息的小文档，检查处理进度，再检索文档中独有的关键词。

## 变更审批

仅在隔离测试环境中进行。使用允许目录中的临时文件，选择明确配置为需要审批的复制操作。

- [ ] 发起复制后，审批单显示目标路径和参数。审批前目标文件不存在。
- [ ] 驳回审批，核对原文件未变且目标文件没有生成。
- [ ] 重新发起并批准，核对源文件保留、复制内容一致，审计记录可追溯到本次操作。

需要核验 Linux 账号、服务单元和 sudoers 时，继续查看[最小权限部署与验收](../deploy/LEAST_PRIVILEGE.md)。
