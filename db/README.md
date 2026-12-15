# 历史 SQL

本目录保留早期表结构和样例数据，供对照旧版本时使用。当前应用在启动时执行 [Flyway 迁移](../backend/src/main/resources/db/migration/)，并由 [DataInitializer](../backend/src/main/java/com/osagent/backend/init/DataInitializer.java) 初始化账号、角色、工具和策略。

首次安装和旧库升级请按[部署指南](../docs/DEPLOYMENT.md)操作。
