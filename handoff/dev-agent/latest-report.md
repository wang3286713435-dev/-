# M3Y-3 队列连续推进与失败池开发报告

更新时间：2026-07-20（Asia/Shanghai）

## 1. 本轮目标与结论

本轮在现有 M3X-Q 持久化对象化队列上补齐：

- 单文件失败隔离到结构化失败池，不阻塞后续文件。
- `continueOnFailure=true` 时，首批 100% 失败仍可续批。
- 同项目链路按阈值熔断，不影响其他项目任务。
- 临时对象存储故障自动退避重试，治理类失败不自动循环。
- 单文件 2 GiB、单 job 4 GiB 的流式对象化、checksum 校验、lease owner 和心跳续租。
- 现有“资产治理 / 对象存储”页面增加链路、重试、失败池和熔断诊断，未新增菜单。

开发自测已通过，但不自行宣布 M3Y-3 收口；仍需测试 agent 进行正式复验。

## 2. 修改文件

### 数据库与后端

- `backend/delivery-app/src/main/resources/db/migration/V50__m3y3_queue_continuation_failure_pool.sql`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/dto/AssetDtos.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageMigrationApplicationService.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageMigrationController.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageObjectificationQueuePolicy.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageObjectificationQueueWorker.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageService.java`
- `backend/delivery-data-steward/src/test/java/com/zhuoyu/delivery/datasteward/storage/StorageObjectificationQueuePolicyTest.java`

### 前端

- `frontend/src/modules/data-steward/api/dataSteward.ts`
- `frontend/src/modules/data-steward/pages/DataStewardFileServicePage.vue`

### 验收与报告

- `scripts/dev/check-int-be1-unified-backend.sh`
- `scripts/dev/check-m3y3-queue-continuation-failure-pool.sh`
- `handoff/dev-agent/latest-report.md`

未修改 `docs/**`，未修改旧迁移 V34/V36/V45/V47/V49。

## 3. V50 迁移

V50 为队列 job 新增：

- `parent_job_id`、`continuation_root_id`、`continuation_sequence`：连续批次链路。
- `consecutive_failed_batches`、`dominant_failure_category`、`circuit_state`、`terminal_reason`：熔断证据。
- `max_total_files`、`max_total_bytes`：保证续批继承父任务硬上限，不会在子批次变成全量处理。
- `worker_lease_owner`、`worker_heartbeat_at`：工作者归属与心跳。

V50 为 item 新增：

- `failure_code`、`failure_category`、`retry_disposition`。
- `auto_retry_count`、`next_retry_at`、`last_failed_at`、`last_heartbeat_at`。
- 到期重试、失败池、心跳回收对应索引。

V50 只在 18185 隔离 schema 及临时空库验证，未迁移正式数据库。

## 4. 状态机、分类与重试

item 状态链路：

`PENDING -> RUNNING -> OBJECT_STORED / SKIPPED / RETRY_WAIT / FAILED`

- 对象存储临时不可用、连接/写入超时、size/checksum 校验失败：`AUTO_RETRY`。
- 退避为 15 / 60 / 300 秒，最多三次自动重试；用尽后进入终态失败池。
- 源缺失/不可读、权限拒绝、不支持来源、超过安全上限、M3Y 治理项：`GOVERNANCE_REQUIRED`，不自动重试。
- 未知可恢复错误：`MANUAL_RETRY`，仅允许超级管理员选中重试。
- 返回失败只包含业务 code/category/disposition 和脱敏文案，不返回底层异常栈或路径。

job 终态：

- 无失败：`COMPLETED`。
- 有失败且继续：`COMPLETED_WITH_FAILURES`。
- 有失败且不继续：`FAILED`。
- 命中链路阈值：`CIRCUIT_OPEN`。

## 5. 续批、熔断与 worker

- `COMPLETED` 和 `COMPLETED_WITH_FAILURES` 都可继续 `PROJECT_CONTINUOUS` 下一批。
- 同链路已进入失败池的 fileId 不会再被自动选中。
- 续批继承 `maxTotalFiles/maxTotalBytes/maxFilesPerTick/maxBytesPerTick/maxFileSizeBytes`，不扩大处理范围。
- 首批 100% 失败豁免熔断，至少尝试一次下一批。
- 同主要分类连续 3 个全失败批次，或连续 20 个同类终态失败项时熔断。
- 熔断只影响当前项目链路；其他项目 job 仍可完成。
- 解除熔断要求超级管理员 `confirmed=true`，并写审计。
- worker 使用不可猜 UUID lease owner，处理长文件时定时续租并写 item 心跳。
- stale recovery 只回收 lease 已过期且心跳超时的 `RUNNING` 项，避免抢占正在执行的长任务。

给非技术同学的简化理解：“失败池”是把有问题的文件单独放到待处理清单，不让它卡住整队；“熔断”是同一项目连续出现同类问题时主动停下该项目，防止无限重试；“lease 心跳”是 worker 定期告诉平台“这个大文件还在处理”，避免另一个 worker 重复执行。

## 6. API 与前端

新增管理 API：

- `GET /api/data-steward/storage-objectification-queue/failures`
- `POST /api/data-steward/storage-objectification-queue/failures:retry`
- `POST /api/data-steward/storage-objectification-queue/jobs/{jobId}:reset-circuit`

边界：

- 三个 API 均由后端强制超级管理员门禁；普通用户实测全部 403。
- 失败池支持项目、failure category、retry disposition 筛选和分页。
- 选中重试不能绕过 `GOVERNANCE_REQUIRED`，旧 job 级 `retry-failed` 也保持同一门禁。
- 前端在现有对象存储页面显示 `RETRY_WAIT`、`COMPLETED_WITH_FAILURES`、`CIRCUIT_OPEN`、链路批次、下次重试时间和脱敏失败原因。
- 失败池抽屉支持筛选、分页、选中可重试项和受控熔断重置。

## 7. 2 GiB 流式证据

- 单文件上限：2 GiB。
- 单 job 总容量上限：4 GiB。
- 使用 2 GiB sparse 临时文件在一次性 MinIO 上执行真实流式上传。
- 上传后通过流式读取对象再计算 SHA-256，同时校验 size 和源 checksum。
- 产品路径静态扫描无 `readAllBytes()` 或等价整文件缓存。
- 上传期间持续采样 JVM RSS，增量低于专项脚本的 768 MiB 安全上限。
- 对象化后通过受控 file-access `Range: bytes=0-31` 返回 206/32 bytes。
- 重复执行后仍只有一个 active object version。
- 临时源文件 size/mtime 保持不变，临时文件和对象验收后已清理。

## 8. 验证结果

### 构建与单测

- `./mvnw clean test`：通过。
  - data-steward：9 个测试通过，其中新增队列策略测试 7 个。
  - collaboration：259 个测试，0 失败，2 跳过。
  - 全 reactor `BUILD SUCCESS`。
- `./mvnw -pl delivery-app -am -DskipTests package`：通过。
- `corepack pnpm --dir frontend build`：通过。
- `curl http://127.0.0.1:8080/actuator/health`：`UP`。

### 隔离候选与回归

- INT-BE 统一候选启动：`PASS=34 FAIL=0`。
  - 覆盖 OpenAPI、数据中台登录/项目切换、协同登录/项目隔离、Viewer ticket/Range、logout 后会话失效。
- M3Y-3 专项：`PASS=27 FAIL=0`。
- M3Y-2B：`PASS=52 FAIL=0`。
- M3Y-1：`PASS=47 FAIL=0`。
- M3Y-2B-F1 候选库门禁：`PASS=39 FAIL=0`；其内 M3X-Q 正向回归为 `PASS=43 FAIL=0`。
- M3G-8：`PASS=7 FAIL=0`。
- Phase2 file-access（隔离库项目 503/506）：`PASS=18 FAIL=0`。
- `git diff --check`、`git diff --cached --check`、两个 shell 脚本 `bash -n`：通过。

## 9. 隔离与安全边界

本轮候选运行：

- 候选端口：`18185`。
- 候选 JAR SHA-256：`ac7a7db345abedcad3856f69d7cda41fb276094c2bc480b5f40448e62020de62`。
- 候选使用隔离 schema、受限数据库账号和一次性 MinIO。
- 验收后 18185 进程、schema、账号、状态文件、临时 MinIO/对象和 `/tmp` 专项夹具已清理。

正式环境前后一致：

- 8080 PID：`11085`。
- JAR：`/Users/vc/.zhuoyu-delivery/deployments/delivery-app-glandar-viewer-lan-fix-6097aa82e1c5.jar`。
- JAR SHA-256：`6097aa82e1c5f0527e0778418896a5098fdc40cc8a34aeab11ea829d23dba0a7`。
- 正式库关键行数、AUTO_INCREMENT、Flyway 版本/摘要前后一致。
- 真实项目 518 的 file/batch/item 关键计数前后一致。
- 未发布正式 JAR、正式静态站点或 V50。

严格保持：

- 未对真实项目 518 执行对象化、软退役或 NAS 写入。
- 未移动、删除、重命名、覆盖真实 NAS 文件。
- 未读取 PDF/Office/DWG/RVT 正文，未触发 Hermes、BIM、parser、indexing 或 documents/chunks 写入。
- API 禁出扫描未发现 `/Volumes`、`smb://`、`nas://`、`storage_uri`、bucket、object key、SQL、raw row、token 或 secret 真值泄露。

## 10. 过程问题、风险与未完成项

过程中定位并修复两个验收问题：

1. `unzip | grep -q` 在 `pipefail` 下因管道提前关闭误报 V50 未打包；已改为完整读取 JAR 清单后匹配。
2. 续批未持久化 `maxTotalFiles/maxTotalBytes`，会让子批次扩大。V50 已增加两个硬上限字段并让续批完整继承，熔断三批阈值实测通过。

环境中断：Docker Desktop 曾退出，导致 MySQL/MinIO 暂时不可达、正式后端连库失败。恢复 Docker 后 8080 自动恢复；此为环境问题，不计为代码失败。专项故障注入后续改为临时 stop/start 一次性 MinIO，避免 `docker pause` 形成无响应 TCP 黑洞。

旧回归脚本调用说明：M3X-Q 在当前候选快照没有可读 NAS_ONLY 小样本时，直跑会被产品门禁以 `PROJECT_NOT_EXECUTABLE` 受控拒绝；改用 M3Y-2B-F1 一次性 MinIO 与隔离文件夹具后通过 `43/0`。file-access 脚本默认项目 `1/2` 在候选快照中不存在，改用候选库存在的 `503/506` 后通过 `18/0`。两次都是脚本夹具/参数条件，没有放宽产品权限或写入正式库。

剩余风险与未完成项：

- V50 尚未正式发布，仅完成隔离候选验证。
- 前端已通过类型检查和生产构建，本轮未执行测试 agent 的正式浏览器人工验收。
- 本轮只完成 M3Y-3，未实现 M3Y-4 每小时扫描自动入队或真实全项目推进。
- 当前正式后端与前端仍分别运行于 `127.0.0.1:8080` 和 `*:5173`，未为验收关闭项目。

待测试 agent 确认无 P0/P1 后，再由主 agent 判断是否收口。
