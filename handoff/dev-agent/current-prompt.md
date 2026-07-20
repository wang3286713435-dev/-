# M3Y-4 开发 Prompt：巡检自动入队与全项目收口

## 1. 批次定位

本批承接 M3Y-3 的失败池、续批、熔断和 2GiB 流式对象化能力，目标是让平台具备“巡检后自动入队 + 按项目顺序持续对象化 + 覆盖率和失败池可解释”的能力。

先阅读：

- `handoff/main-agent/m3y4-auto-enqueue-coverage-closure-plan.md`
- `handoff/main-agent/m3y-nas-ledger-objectification-closure-plan.md`
- `handoff/main-agent/m3-m5-storage-evidence-task-graph.md`
- `handoff/test-agent/latest-report.md`
- `StorageMigrationApplicationService`
- `StorageObjectificationQueueWorker`
- `StorageService`
- `scripts/dev/check-m3y3-queue-continuation-failure-pool.sh`
- `scripts/dev/check-m3xq-objectification-background-queue.sh`
- INT-BE 候选数据库隔离 helper

保持当前 `main`，不要新建或切换长期分支。不得重置或提交当前工作区中无关的 Viewer、测试报告、DB-BASE 或 Hermes 草稿。

## 2. 允许修改范围

- `backend/delivery-data-steward/**` 中 NAS scan、source state、storage queue、autopilot 相关代码和 DTO
- `backend/delivery-app/src/main/resources/db/migration/V51__m3y4_auto_enqueue_autopilot.sql`（仅在确实需要持久化 autopilot 状态时新增）
- `frontend/src/modules/data-steward/api/dataSteward.ts`
- `frontend/src/modules/data-steward/pages/DataStewardFileServicePage.vue`
- 必要的同模块测试
- `scripts/dev/check-m3y4-auto-enqueue-coverage-closure.sh`
- 必要的 M3Y-3 / M3X-Q / INT-BE 隔离回归兼容调整
- `handoff/dev-agent/latest-report.md`

禁止修改：V34/V36/V45/V47/V49/V50、`docs/**`、协同产品代码、权限模型、Hermes、BIM、M3Y-5 断点续传、M3Y-6 备份/NAS 退役、正式部署配置和正式静态站点。

## 3. 必须实现

### 3.1 自动候选规则

巡检后可以自动入队的文件必须同时满足：

- 有效台账，未删除；
- 所属项目未归档；
- 来源状态当前可读，例如 `SOURCE_ACTIVE` 或现有等价状态；
- 当前仍为 `NAS_ONLY` 或没有 active object version；
- 不在终态失败池的 `GOVERNANCE_REQUIRED`；
- 不属于 `SOURCE_UNREADABLE`、`SOURCE_MISSING_PENDING`、`SOURCE_MISSING_CONFIRMED`、`SOURCE_RELOCATED_CANDIDATE`、`SOURCE_RETIRED`；
- 不是歧义治理项；
- size / mtime 在本次巡检中稳定；
- 文件大小不超过 M3Y-3 安全上限。

已有 active object version 的文件不得重复上传。

### 3.2 巡检后自动入队

每小时 NAS 巡检完成后：

- 更新来源状态和 `last_seen_at`；
- 统计可自动对象化候选；
- 如果 autopilot 开启，则触发一次调度 tick；
- 如果 autopilot 暂停或对象存储不可用，只更新报告，不创建 job。

开发和验收不需要等待真实 1 小时；允许新增受控测试 hook 或管理接口触发一次“巡检完成后的调度 tick”。

### 3.3 全项目按项目顺序推进

- 默认同一时间只推进 1 个项目的连续对象化链路，除非已有配置明确允许更高并发。
- 当前项目完成后自动选择下一个可执行项目。
- `COMPLETED_WITH_FAILURES` 不阻塞下一个项目；失败项留在失败池。
- `CIRCUIT_OPEN` 只阻塞当前项目，不阻塞其他项目。
- 重复 tick 必须幂等，不能创建重复 active job。
- 续批继承 M3Y-3 的批大小、容量上限、单文件大小、失败后继续策略。

### 3.4 Autopilot 管理接口

复用现有 queue API；如需新增，建议：

- `GET /api/data-steward/storage-objectification-autopilot/status`
- `POST /api/data-steward/storage-objectification-autopilot:start`
- `POST /api/data-steward/storage-objectification-autopilot:pause`
- `POST /api/data-steward/storage-objectification-autopilot:resume`
- `POST /api/data-steward/storage-objectification-autopilot:tick`

所有写接口必须：

- 后端强制超级管理员；
- 要求 `confirmed=true`；
- 写审计；
- 不返回真实 NAS 路径、bucket、object key、storage URI、SQL、raw row、token 或 secret。

### 3.5 前端对象存储控制台

只在现有“资产治理 / 对象存储”页面增强，不新增菜单。

主视图保留高信号信息：

- 全平台对象化率；
- 当前正在处理项目；
- 下一个项目；
- 已对象化、仍在 NAS、失败池、治理项；
- 开始 / 暂停 / 继续 / 查看失败项。

项目表显示：

- 项目；
- 总文件；
- 已对象化；
- NAS_ONLY；
- 失败池；
- 治理项；
- 状态。

不要新增大段说明文案，不把诊断信息铺在主视图；高级参数和调度细节放入折叠诊断。

## 4. 严格边界

- 不直接执行正式全项目对象化。
- 不对真实项目 518 执行软退役或对象化写入。
- 不移动、删除、重命名或覆盖真实 NAS 文件。
- 不修改或发布正式 8080、正式数据库、正式 MinIO 数据和静态站点。
- 不实现 M3Y-5 的对象主存切换、逻辑目录重构或 multipart 上传会话。
- 不实现 M3Y-6 的备份恢复、NAS 退役或物理清理。
- 不读取正文，不写 documents/chunks、Qdrant/OpenSearch，不触发 Hermes 或 BIM。
- 不泄露 `/Volumes`、`smb://`、`nas://`、`storage_uri`、bucket、object key、SQL、raw row、token、secret。

## 5. 隔离候选要求

M3Y-4 必须从最新 main 生成统一候选 JAR，在 `18185 + 隔离 schema + 受限账号 + 一次性 MinIO` 验证 V49/V50/可选 V51。

开始和结束均记录并比较：

- 正式 8080 PID、JAR 路径和 SHA；
- 正式库关键行数、AUTO_INCREMENT、Flyway 版本/摘要；
- 真实 518 的 file/batch/item 关键计数；
- 正式静态站点未部署。

候选脚本必须先 fail-closed 绑定隔离库，再注册 cleanup trap 或执行任何 SQL。结束后清理端口、schema、账号、状态文件、MinIO、对象和 `/tmp` 夹具。

## 6. M3Y-4 专项脚本

新增：

`scripts/dev/check-m3y4-auto-enqueue-coverage-closure.sh`

至少验证：

1. 普通用户查看/启动/暂停/继续 autopilot 均为 403。
2. 对象存储不可用时不创建 job，不假成功。
3. 巡检发现新可读 NAS_ONLY 文件后，自动候选数增加。
4. 自动 tick 为第一个可执行项目创建连续对象化 job。
5. 重复 tick 不创建重复 active job。
6. 当前项目完成后，自动进入下一个项目。
7. 当前项目失败池或熔断不阻塞其他项目。
8. 已有 active object version 的文件不重复上传。
9. `SOURCE_UNREADABLE`、`SOURCE_MISSING_CONFIRMED`、`SOURCE_RETIRED`、歧义治理项不会自动入队。
10. 失败池、M3Y-3 续批和 2GiB 流式能力不回归。
11. 覆盖率报告能区分：已对象化、NAS_ONLY、失败池、源缺失/不可读、治理歧义。
12. 禁出字段扫描通过。
13. 18185 候选资源、隔离 schema、临时账号、临时 MinIO 和 `/tmp` 夹具全部清理。
14. 正式 8080、正式数据库、项目 518 快照前后一致。

## 7. 必跑回归

- 后端 clean test / package；
- 前端 build；
- 候选健康检查；
- M3Y-4 专项；
- M3Y-3：`27/0`；
- M3Y-2B：`52/0`；
- M3Y-1：`47/0`；
- M3X-Q：`43/0`；
- M3G-8：`7/0`；
- file-access：`18/0`；
- INT-BE / HO-1 双端安全回归；
- `git diff --check`、`git diff --cached --check`。

若旧脚本在候选 BASE_URL 下运行，必须继续自动绑定隔离 schema；不得访问正式库。

## 8. 报告与交付

完成后覆盖 `handoff/dev-agent/latest-report.md`，说明：自动候选规则、巡检触发、项目调度顺序、幂等、防重复 active object version、覆盖率口径、权限、隔离库、正式环境不变与资源清理结果。

只暂存本批文件，不创建 commit；不得混入测试报告、Viewer 改动、DB-BASE/Hermes 文档或其他并行改动。M3Y-4 只有测试 agent 无 P0/P1 后才允许任务图打勾。
