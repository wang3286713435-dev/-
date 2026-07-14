# M3Y-2A-F1 开发报告：不可读源文件安全阻塞返工

## 1. 本轮目标与结论

本轮在 M3Y-2A 草案能力上完成 F1 安全返工：`SOURCE_UNREADABLE` 可以继续出现在管理员草案中，但不再作为普通历史缺失候选，必须先恢复源文件可读性。

修复后不可读条目固定为 `BLOCKED / SOURCE_UNREADABLE_REQUIRES_RECOVERY`，不能恢复 `PENDING`。本批没有执行软退役、删除、路径替换、来源状态修改、对象化或真实 NAS 写操作，M3Y-2B 未进入。

## 2. 已阅读材料

- `handoff/dev-agent/current-prompt.md`
- `handoff/main-agent/m3y-nas-ledger-objectification-closure-plan.md`
- `handoff/main-agent/m3y2-hong-kong-ledger-governance-plan.md`
- `handoff/main-agent/m3y1-nas-ledger-reconciliation-closure.md`
- 现有 storage reconciliation 后端实现
- `frontend/src/modules/data-steward/pages/AssetQualityOverviewPage.vue`

## 3. 改动文件

- `backend/delivery-app/src/main/resources/db/migration/V47__m3y2_reconciliation_governance_drafts.sql`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/reconciliation/StorageReconciliationApplicationService.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/reconciliation/StorageReconciliationGovernanceApplicationService.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/reconciliation/StorageReconciliationGovernanceController.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/reconciliation/StorageReconciliationGovernanceDtos.java`
- `frontend/src/modules/data-steward/api/dataSteward.ts`
- `frontend/src/modules/data-steward/pages/AssetQualityOverviewPage.vue`
- `scripts/dev/check-m3y2a-ledger-governance-draft.sh`
- `handoff/dev-agent/latest-report.md`

无关的 `handoff/main-agent/平台侧Hermes智能体适配研发文档.md` 未修改、未暂存。

## 4. 数据库迁移

新增两张追加表：

- `data_storage_reconciliation_batches`：保存项目、扫描门禁、证据摘要、草案状态和分类统计。
- `data_storage_reconciliation_items`：保存源文件安全业务字段、候选平台文件 ID、匹配/复核状态、四类引用计数、证据摘要和乐观锁版本。

prompt 建议使用 V46，但当前运行库已经有成功执行的 V46 `collaboration identity`，不能复用或覆盖。为避免破坏 Flyway 历史，本批实际使用 V47。当前库已确认 V46、V47 均为 success；临时干净库也已从零迁移到 V47 并成功启动，随后已停止临时应用并删除临时数据库。

新表不保存真实 NAS 路径、`storage_uri`、bucket、object key、SQL、raw row、token 或 secret。

## 5. 后端实现

M3Y-1 扫描门禁和匹配逻辑提取为同一套内部 evidence 计算，M3Y-1 dry-run 与 M3Y-2A 草案不再维护两份候选规则。

匹配规则：同项目、源记录为 NAS 缺失候选、候选记录为当前可读的 `SOURCE_ACTIVE`；文件名和大小相同；双方 checksum 都存在时必须相同。歧义项保留完整候选平台文件 ID 列表，不自动挑选。

逐文件检查四类业务引用：

- 文件工程树归属
- 交付挂接
- 模型集成
- active object version

任一引用存在时，条目直接进入 `BLOCKED / BLOCKED_BY_REFERENCE`。`SOURCE_UNREADABLE` 独立于普通历史缺失三态，即使存在唯一同名同大小候选，也固定为 `BLOCKED / SOURCE_UNREADABLE_REQUIRES_RECOVERY`。

如果不可读源文件同时存在业务引用，恢复可读性 block code 优先，四类引用计数仍完整保留。复核接口同时检查 `block_code` 和 `source_state_before`，可防止旧条目因 block code 缺失而恢复为 `PENDING`。同一项目、同一扫描证据的重复创建继续按 evidence hash 幂等复用。

新增接口：

- `POST /api/data-steward/projects/{projectId}/storage-reconciliation-batches:preview`
- `POST /api/data-steward/projects/{projectId}/storage-reconciliation-batches`
- `GET /api/data-steward/projects/{projectId}/storage-reconciliation-batches`
- `GET /api/data-steward/storage-reconciliation-batches/{batchId}`
- `GET /api/data-steward/storage-reconciliation-batches/{batchId}/items`
- `PUT /api/data-steward/storage-reconciliation-batches/{batchId}/items/{itemId}/review`
- `POST /api/data-steward/storage-reconciliation-batches/{batchId}:cancel`

创建、复核、取消均要求人工确认并写入 `core_audit_logs`。复核只允许 `REJECTED` 或恢复 `PENDING`；`APPLIED` 被明确拒绝。写接口使用 `rowVersion` 防止两个人同时操作时后提交覆盖先提交。

所有新接口沿用超级管理员门禁，只允许 `username=admin`。专项脚本已分别证明普通查看者、交付工程师、项目管理员对全部 7 个接口均被拒绝。

## 6. 前端实现

在现有“资产治理 / 数据质量”页面增加仅超级管理员可见的“历史台账治理”区域，没有新增一级菜单。

支持：

- 从项目质量概览动态选择项目，不写死 518。
- 预览草案、人工确认后生成草案、刷新、取消草案。
- 查看门禁与 unique / ambiguous / no-match / blocked 统计。
- 按匹配状态、复核状态、是否阻塞筛选并分页查看条目。
- 展示文件名、大小、安全路径提示、平台文件 ID、候选数量、四类引用和复核状态。
- 将条目标记为“不处理”或恢复“待复核”。

页面没有“执行软退役”按钮。物理核对接口单独使用 300 秒超时，未放大全局 Axios 10 秒超时。

## 7. 真实香港项目 518 只读预览

最新只读预览：

- projectCode：`114`
- 项目：香港项目
- scanGateStatus：`COMPLETE_SUCCESS`
- m3y2Eligible：`true`
- total / missing：`3800`
- unique：`3588`
- ambiguous：`212`
- noMatch：`0`
- blocked：`0`
- dryRun：`true`
- persisted：`false`

数量守恒：`3800 = 3588 + 212 + 0`。数据库确认 project 518 的治理 batch 数量仍为 0，专项脚本没有为真实项目创建草案。

## 8. 隔离测试与清理

专项脚本使用一次性项目、临时目录、测试台账和临时项目管理员，覆盖 unique、ambiguous、no-match、checksum 不一致、四类业务引用阻塞、不可读唯一候选、阻塞优先级、恢复拒绝、幂等、分页、筛选、复核、取消、审计和权限门禁。

脚本结束后已确认：

- 隔离项目数量为 0。
- 临时项目管理员数量为 0。
- 临时目录已删除。
- 测试前后 `data_file_resources` 和四类业务引用摘要一致。
- 测试文件 size / mtime 一致。

## 9. 验证结果

- `./mvnw -pl delivery-app -am -DskipTests package`：BUILD SUCCESS。
- `corepack pnpm --dir frontend build`：通过。
- `curl -fsS http://127.0.0.1:8080/actuator/health`：`UP`。
- `bash scripts/dev/check-m3y2a-ledger-governance-draft.sh`：`PASS=54 FAIL=0`。
- `bash scripts/dev/check-m3y1-nas-ledger-reconciliation.sh`：`PASS=47 FAIL=0`。
- `bash scripts/dev/check-m3g8-object-first-read-fallback.sh`：`PASS=7 FAIL=0`。
- `bash scripts/dev/check-m3xq-objectification-background-queue.sh`：`PASS=43 FAIL=0`。
- `bash scripts/dev/check-phase2-batch4-file-access.sh http://127.0.0.1:8080 admin 123456 503 506`：`PASS=18 FAIL=0`。
- 当前库 Flyway：V46、V47 与协作分支写入的 V48 均成功；运行 jar 已成功校验 48 条迁移。
- 临时干净库 Flyway：从零迁移至 V47 并健康启动，通过后已清理。
- `git diff --check`：通过。
- `git diff --cached --check`：通过。

M3X-Q 回归按其既有测试流程为 project 504 的 3 个测试样本补充对象副本，共 `8,470,787` bytes；三个 NAS 原文件 size/mtime 均未变化。该动作来自 prompt 明确要求的既有回归脚本，不是 M3Y-2A 接口行为，也未触碰香港 518。

运行环境观察：共享数据库在本次返工期间被另一已提交协作分支推进到 V48，而当前 M3Y-2A 工作区源码仍只包含 V47。为了保持 8080 可复验，部署 jar 仅补入 Git 提交 `829fd93` 中已执行的 V48 migration resource，没有把协作产品代码或迁移源文件混入本批暂存。后续主线合并协作分支后应由正式源码自然包含 V48。

## 10. 安全边界与未完成项

- 未软退役、删除或替换任何历史台账。
- 未修改 `data_file_resources.deleted / storage_uri / storage_key / logical_path / source_state`。
- 未修改文件归属、交付挂接、模型集成或 active object version。
- 未触发香港 518 的对象化、扫描或 NAS 写操作。
- 未移动、删除、重命名、覆盖或读取真实 NAS 文件正文。
- 接口禁出字段扫描通过，没有返回真实 NAS 路径或底层存储定位。
- 未修改 `docs/**`，未开发 Hermes、BIM、parser、indexing、Qdrant 或 OpenSearch。
- M3Y-2B 尚未开始；本批草案不代表可以自动处理 3,588 条唯一候选。
- 本次 F1 专门避免“NAS 暂时不可读”被误判为可软退役历史台账。

已知风险：518 物理只读预览需要逐条检查约 7,695 条历史台账，当前本机通常耗时数秒到数十秒；前端仅为该接口设置 300 秒超时，并保持明确 loading，不改变普通业务接口超时。

## 11. 运行状态

- 后端持续运行：`http://127.0.0.1:8080`
- 前端持续运行：`http://127.0.0.1:5173`

项目未关闭，可直接交给测试 agent 复验。是否正式收口由主 agent 和测试 agent 判断。
