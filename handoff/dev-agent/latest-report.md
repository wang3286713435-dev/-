# DB-BASE-F1-F2 开发报告：Maven 可重复构建门禁

## 1. 本轮目标与结论

本轮只修复 Maven 可重复构建。原问题不是业务代码不同，而是每次打包写入 JAR/ZIP 的时间戳不同，导致同一源码的两份 JAR 无法逐字节相等。

修复后，两次间隔至少 2 秒的 `clean package` 已产生完全相同的最终 Spring Boot JAR 和 6 个内部模块 JAR。第二次构建产物已部署到正式 8080，源码构建 JAR 与部署 JAR 逐字节一致。

DB-BASE-F1 专项和 M3Y-2A 回归均已恢复全绿。

## 2. 已阅读材料

- `handoff/dev-agent/current-prompt.md`
- `handoff/test-agent/latest-report.md`
- `handoff/dev-agent/latest-report.md`
- `handoff/main-agent/db-base-f1-migration-baseline-plan.md`

## 3. 可重复构建配置

在父工程 `backend/pom.xml` 的 `<properties>` 中增加：

```xml
<project.build.outputTimestamp>2026-01-01T00:00:00Z</project.build.outputTimestamp>
```

该属性由 Maven JAR 插件和 Spring Boot Maven 插件支持。它会把所有模块 JAR 内部条目的打包时间统一为稳定值，从而消除“构建时间不同导致整包字节不同”。

`mvn help:evaluate` 实际解析结果：`2026-01-01T00:00:00Z`。

## 4. 两次 clean build 字节级对比

验证步骤：

1. 执行第一次 `clean package`，复制最终 JAR 和全部本项目模块 JAR 到临时目录。
2. 等待至少 2 秒。
3. 执行第二次相同的 `clean package`。
4. 对两轮的每个 JAR 同时执行 SHA-256 和 `cmp` 逐字节比较。

对比结果，下列每个 JAR 的第一次与第二次 SHA-256 均完全相同：

- `delivery-shared`：`80f2895c8d37d4966ea82354e40d7a031c3e329a6bb52bdf749995ed111d2cc4`
- `delivery-core`：`09ff2a6e904f4d5d691b6c9475ecb049a5100900a45509a434b1af4b0f88dd7e`
- `delivery-master-data`：`59bbdf746f53b9974c7b8d68ac235a0e188f9df95363393cc225b3cebf5f36d2`
- `delivery-data-steward`：`2c92d5216a62f5beb6f32e677e89e4e385705133dff9ae110d477bded7cf2ce5`
- `delivery-work-center`：`0afbfdcf12ce686b3a60678c197d9700f845275434b3eb560489d4194a03287c`
- `delivery-visualization-adapter`：`0b7bcb2249a1393d9b0fffedd2b401b70695c341b07aff71f5563557b14fa7ce`
- `delivery-app` 最终 Spring Boot JAR：`be7e06de4eb82ff71f5f1b24b2331158f3621c57be56dd1184febf846f97ba7e`

两轮所有 JAR 的 `cmp` 均为相等，不是“内容大致一致”，而是整包逐字节一致。

## 5. 正式 8080 部署证据

- 正式部署使用第二次 clean build 产物。
- 源码构建 JAR SHA-256：`be7e06de4eb82ff71f5f1b24b2331158f3621c57be56dd1184febf846f97ba7e`
- 正式部署 JAR SHA-256：`be7e06de4eb82ff71f5f1b24b2331158f3621c57be56dd1184febf846f97ba7e`
- 两份 JAR `cmp` 结果：逐字节相等。
- launchd 配置中 `ignore-migration-patterns` / `*:missing` 计数：`0`。
- 实际 Java 进程参数中 `ignore-migration-patterns` / `*:missing` 计数：`0`。
- `http://127.0.0.1:8080/actuator/health`：`UP`。
- 部署 JAR 已恢复为只读且带 macOS `uchg` 保护标记。

部署过程中 launchd 第一次重新加载曾返回系统错误码 5，自动回滚后旧服务已恢复。在新 JAR 通过独立启动验证后，改为带 1 秒间隔和最多 5 次重试的 launchd 加载，正式切换成功。该问题属于 macOS 服务加载时序，不是新 JAR 启动或数据库校验失败。

## 6. 回归验证

- `./mvnw -pl delivery-app -am -DskipTests clean package`：两次均 `BUILD SUCCESS`。
- `bash scripts/dev/check-db-base-f1-migration-baseline.sh`：`PASS=15 FAIL=0`。
- 共享库在无 missing-migration 忽略参数时校验 48 条迁移成功。
- 一次性空库从零迁移到 V48，验证后已清理。
- `bash scripts/dev/check-m3y2a-ledger-governance-draft.sh`：`PASS=54 FAIL=0`。
- 真实项目 518 只进行只读 preview，active governance batch 保持 `0`。
- `curl -fsS http://127.0.0.1:8080/actuator/health`：`UP`。
- `git diff --check`：通过。
- `git diff --cached --check`：通过。

## 7. 临时资源清理

- 两次构建副本和构建日志的临时目录已删除。
- 部署回滚备份目录已删除。
- `/tmp` 中 `db-base-f1-f2-build.*` / `db-base-f1-f2-deploy.*` 残留数：`0`。
- DB-BASE-F1 临时应用、数据库、日志和文件已由专项脚本完整清理。

## 8. 安全与范围

- 未修改 Java/Vue 产品代码。
- 未修改数据库迁移 SQL 或 Flyway 历史。
- 未执行 `flyway repair`，未重新引入 `*:missing`。
- 未修改 NAS、MinIO 或真实项目数据。
- 未启动 M3Y-2B。
- 未修改 `frontend/**`、`docs/**`、Hermes、BIM 或权限功能。

## 9. 改动与实际暂存清单

F2 新增修改：

- `backend/pom.xml`
- `handoff/dev-agent/latest-report.md`

在现有 DB-BASE-F1 暂存基础上，实际只暂存：

- `backend/pom.xml`
- `backend/delivery-app/src/main/resources/db/migration/V34__m3xq_objectification_background_queue.sql`
- `backend/delivery-app/src/main/resources/db/migration/V46__collaboration_identity.sql`
- `backend/delivery-app/src/main/resources/db/migration/V48__collaboration_web_foundation.sql`
- `scripts/dev/check-db-base-f1-migration-baseline.sh`
- `handoff/dev-agent/latest-report.md`

未暂存 main-agent 文件、测试报告、prompt、Hermes 文档或 `tmp/**`。本批未创建 commit，最终是否收口由主 agent 和测试 agent 决定。
