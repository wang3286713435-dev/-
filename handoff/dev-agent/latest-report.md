# M3Y-4-F1 巡检公平轮转与完整证据门禁返工报告

更新时间：2026-07-20（Asia/Shanghai）

## 1. 返工目标与结论

本轮只修复主 agent 静态审计发现的两个 M3Y-4 P1：

1. 每小时巡检固定按项目 ID 排序，单轮上限小于映射数时，后续项目可能长期饥饿。
2. observation 在逐文件扫描时就写入，旧候选 SQL 没有证明它来自一次完整成功且已应用 source-state gate 的映射扫描。

两项问题均已修复，新增单测、M3Y-4-F1 隔离专项和全部指定回归均通过。本报告不自行宣布收口，仍交由主 agent 复核后决定是否进入测试 agent。

## 2. P1-1 巡检公平轮转

### 根因

- `listEnabledPatrolMappings()` 固定 `ORDER BY p.id, m.sort_order, m.id`。
- worker 每次只允许处理 `max-mappings-per-run` 个映射。
- 前一批在下一小时又变成可执行，可以重复抢占最前的固定位置。

### 修复

- V51 为 `data_asset_project_path_mappings` 增加：
  - `last_patrol_attempt_at`
  - `last_patrol_completed_at`
  - 公平轮转索引
- 映射查询改为：
  - 先排除正在运行或最近已运行的同路径扫描。
  - 从未巡检的映射优先。
  - 其余按最早 `last_patrol_attempt_at` 优先，同时间再按项目/映射 ID 稳定排序。
- worker 在检查可达性前即记录 attempt；因此不可达映射也不会每轮占据最前位置。
- 巡检返回终态后记录 completed。
- `max-mappings-per-run` 硬上限保持不变，没有改成一次全量 NAS 扫描。
- 归档、删除、测试/样例/模板项目和不可达目录的原有排除/跳过边界保持。

单测与运行时专项均证明：在 3 个启用映射、单轮上限为 1 时，连续三轮依次巡检甲、乙、丙，没有重复饥饿后续项目。

## 3. P1-2 完整成功扫描证据门禁

### 根因

- observation 在单文件 `finally` 中会即时写入。
- 如果扫描之后失败、取消、非递归或因跳目录而不完整，仅凭 `readable/stable/size` 不能证明整个映射已完整巡检。
- 管理员手动 start/resume/tick 也调用同一候选 SQL，因此必须由 SQL 自身 fail-closed，不能只依赖扫描完成事件。

### 修复

V51 为 `data_objectification_scan_observations` 增加：

- `complete_mapping_scan`
- `source_state_gate_applied`

数据流程：

1. 逐文件扫描写 observation 时，两个确认位均强制重置为 0，会立即使本轮不完整证据失效。
2. 只有单映射、路径一致、递归、未取消、无文件失败、无跳过目录且已应用 source-state gate 时，扫描才符合完整条件。
3. 扫描任务先落库为 `SUCCEEDED`，然后由仓储以二次条件 SQL 确认 observation。
4. 统计 SQL 和真正入队 SQL 均同时要求：
   - observation 两个确认位为 1。
   - 关联任务是 `SUCCEEDED` / recursive / 未取消 / `failed_count=0` / 已完成。
   - `scan_report_json.sourceStateGateApplied=true`。
5. 策略层再次检查完整证据和 source-state gate，形成 SQL + policy 双层防线。

上述候选查询被 status/start/resume/tick 共享，所以手动控制不能绕过。完整成功重扫会重新确认证据，使当前稳定可读的 `NAS_ONLY` 文件恢复候选。

## 4. 修改文件

F1 在已暂存 M3Y-4 基线上新增或调整：

- `backend/delivery-app/src/main/resources/db/migration/V51__m3y4_auto_enqueue_autopilot.sql`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/application/AssetApplicationService.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/application/AssetNasScanPatrolWorker.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/repository/AssetPathMappingRepository.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/repository/NasSourceStateRepository.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageMigrationApplicationService.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageObjectificationAutopilotPolicy.java`
- `backend/delivery-data-steward/src/test/java/com/zhuoyu/delivery/datasteward/asset/application/AssetNasScanPatrolWorkerTest.java`
- `backend/delivery-data-steward/src/test/java/com/zhuoyu/delivery/datasteward/storage/StorageObjectificationAutopilotPolicyTest.java`
- `scripts/dev/check-m3y4-auto-enqueue-coverage-closure.sh`
- `handoff/dev-agent/latest-report.md`

暂存区仍包含上一轮已审计的 M3Y-4 后端、前端、V51 和兼容脚本。未修改 `docs/**`、旧 Flyway、Hermes、BIM、协同产品代码、权限模型或正式部署配置。

## 5. 测试证据

### 单测与构建

- 新增测试先在旧实现上因缺少公平查询/证据字段而编译失败，实现后转绿。
- data-steward 模块：15 个测试通过，0 失败。
- `./mvnw clean test`：在 `HEAD + staged M3Y-4/F1` 的临时 detached worktree 通过，全 reactor `BUILD SUCCESS`。
- collaboration：259 个测试，0 失败，2 个按环境条件跳过。
- `./mvnw -pl delivery-app -am -DskipTests package`：通过。
- `corepack pnpm --dir frontend build`：通过，仅有既有 Vite 大 chunk 警告。
- 正式 `8080 /actuator/health`：`UP`。

### 隔离候选与回归

- INT-BE 统一候选：`PASS=34 FAIL=0`。
- M3Y-4-F1 增强专项：`PASS=30 FAIL=0`。
  - 3 映射、单轮 1 的公平轮转通过。
  - 非递归 observation 为 `0:0`，管理员 start/tick 不创建 job。
  - 完整成功重扫后为 `1:1`，暂停时只恢复候选，resume 后才受控入队。
  - 重复 tick 仍幂等，active job / active object version 未重复。
- M3Y-3：`PASS=27 FAIL=0`，包含 2 GiB 流式对象化、Range 读取和单一 active object version。
- M3Y-2B：`PASS=52 FAIL=0`。
- M3Y-1：`PASS=47 FAIL=0`。
- M3X-Q：`PASS=43 FAIL=0`。
- M3G-8：`PASS=7 FAIL=0`。
- Phase2 file-access：`PASS=18 FAIL=0`。
- HO-1 空库/双端安全回归：`PASS=13 FAIL=0`。
- INT-BE 候选清理：`PASS=4 FAIL=0`。
- shell 语法、`git diff --check`、`git diff --cached --check`：通过。

### 专项过程问题

F1 专项首次执行时，公平性测试把巡检周期缩短为 1 秒，但公平性断言后未关闭候选 scheduler。scheduler 后续对“非递归证据夹具”又做了一次合法的完整巡检，使它正常恢复为候选。这是测试场景串扰，不是产品门禁绕过。

修复后，公平性场景结束即重启同一隔离候选并关闭 patrol scheduler，再运行证据场景，最终完整通过 `30/0`。

## 6. 隔离、正式环境与安全边界

候选证据：

- 候选 JAR 来自 `HEAD + staged M3Y-4/F1` 的临时 detached worktree，未包含未暂存 Viewer 改动。
- JAR SHA-256：`8c2ffe3da4b7fd3b093990aa7f64bdacbc991332a399f28f512e9fee9b4bf79d`。
- 候选只使用 `18185 + 隔离 schema + 受限账号 + 一次性 MinIO + /tmp 夹具`。
- 最终 `18185`、隔离 schema/账号、状态文件、一次性 MinIO/对象和临时夹具已清理。

正式环境保持不变：

- `8080` PID：`11085`。
- JAR：`/Users/vc/.zhuoyu-delivery/deployments/delivery-app-glandar-viewer-lan-fix-6097aa82e1c5.jar`。
- JAR SHA-256：`6097aa82e1c5f0527e0778418896a5098fdc40cc8a34aeab11ea829d23dba0a7`。
- 正式库关键行数、AUTO_INCREMENT、Flyway 版本/摘要、真实项目 518 file/batch/item 计数与正式静态输出在候选前后一致。
- V51 未应用到正式库，没有替换或重启正式 `8080`。
- 正式后端与前端仍保持运行，本轮不关闭项目。

继续保持：

- 未对正式项目执行全量对象化或 NAS 写操作。
- 未移动、删除、重命名、覆盖真实 NAS 原文件。
- 未读取 PDF/Office/DWG/RVT 正文，未触发 Hermes、BIM、parser、indexing 或 documents/chunks 写入。
- 候选 API 禁出扫描未发现 NAS 原始路径、`storage_uri`、bucket、object key、SQL、raw row、token 或 secret 真值泄露。

## 7. 未完成项

- V51 和 M3Y-4/F1 仍只是隔离候选验证，尚未正式发布。
- 本轮未代替测试 agent 的正式验收。
- 本轮不包含 M3Y-5 对象主存切换或 M3Y-6 NAS 退役/物理清理。
- 未创建 commit。暂存区不包含 Viewer、测试 agent 报告、DB-BASE 或 Hermes 并行改动。
