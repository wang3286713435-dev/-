# M3Y-2A 开发 Prompt：香港项目历史台账治理草案

## 1. 批次定位

M3Y-1 已正式收口。香港项目 `projectId=518` 当前满足 `m3y2Eligible=true`，只表示具备进入人工治理阶段的资格。

本批只实现 **M3Y-2A：可审核治理草案**。不要直接软退役历史台账，不要把约 `3,588` 条唯一候选一键处理。M3Y-2B 会在本批验收后单独启动。

先阅读：

- `handoff/main-agent/m3y-nas-ledger-objectification-closure-plan.md`
- `handoff/main-agent/m3y2-hong-kong-ledger-governance-plan.md`
- `handoff/main-agent/m3y1-nas-ledger-reconciliation-closure.md`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/reconciliation/**`
- `frontend/src/modules/data-steward/pages/AssetQualityOverviewPage.vue`

## 2. 开发目标

建立一个可复核、可分页、可审计的历史台账治理草案：管理员能看清旧记录建议对应哪条当前记录、为什么匹配、是否存在业务引用、哪些记录必须人工处理。

本批完成后仍然不得修改任何历史文件台账的有效状态。

## 3. 后端实现

### 3.1 数据模型

新增 Flyway `V46__m3y2_reconciliation_governance_drafts.sql`，不要修改已执行的 `V45`。

建议新增：

- `data_storage_reconciliation_batches`
  - `project_id`
  - `scan_gate_version`
  - `scan_completed_at`
  - `evidence_hash`
  - `status`：`DRAFT / REVIEWING / CANCELED`
  - total / unique / ambiguous / no-match / blocked 统计
  - created/updated/operator/deleted 通用字段
- `data_storage_reconciliation_items`
  - `batch_id / project_id`
  - `source_file_id`
  - `candidate_file_id`（歧义或无匹配时可空）
  - `match_status`：`UNIQUE / AMBIGUOUS / NO_MATCH`
  - `review_status`：`PENDING / REJECTED / BLOCKED`
  - `block_code`
  - 四类业务引用计数
  - `source_state_before`
  - `evidence_hash`
  - `row_version`
  - created/updated/operator/deleted 通用字段

要求：

- 同一项目、同一扫描证据重复生成必须幂等复用。
- 同一 batch 的 source file 只能有一条治理 item。
- 不在新表保存真实 NAS 路径、`storage_uri`、bucket、object key、SQL 或 raw row。
- 外键和索引应支持按 project、batch、match/review status 分页查询。

### 3.2 草案生成规则

复用 M3Y-1 的扫描门禁与候选识别，不在 controller/service 复制两套互相漂移的匹配逻辑。必要时先提取内部组件。

生成前必须逐项复核：

1. `m3y2Eligible=true`，否则返回业务错误 `STORAGE_RECONCILIATION_GATE_NOT_READY`。
2. source file 属于当前项目、未删除、NAS 来源、处于缺失候选状态。
3. candidate file 属于当前项目、未删除、当前可读且 `SOURCE_ACTIVE`。
4. 唯一匹配至少满足文件名和大小；双方 checksum 都存在时必须相同。
5. 检查 source file 的文件归属、交付挂接、模型集成和 active object version 引用。
6. 任一业务引用存在时 item 必须为 `BLOCKED`，不得伪装成可直接处理。
7. 歧义匹配保留完整候选 ID 列表的安全摘要，但不得自动选中一个 candidate。

### 3.3 接口

沿用现有 `/api/data-steward` 风格，建议：

- `POST /api/data-steward/projects/{projectId}/storage-reconciliation-batches:preview`
  - 只读计算，不持久化，不修改台账。
- `POST /api/data-steward/projects/{projectId}/storage-reconciliation-batches`
  - body 必须包含 `confirmed=true`。
  - 持久化或幂等复用当前扫描证据对应草案。
- `GET /api/data-steward/projects/{projectId}/storage-reconciliation-batches`
- `GET /api/data-steward/storage-reconciliation-batches/{batchId}`
- `GET /api/data-steward/storage-reconciliation-batches/{batchId}/items`
  - 支持分页以及 `matchStatus / reviewStatus / blockedOnly` 筛选。
- `PUT /api/data-steward/storage-reconciliation-batches/{batchId}/items/{itemId}/review`
  - M3Y-2A 只允许 `REJECTED` 或恢复 `PENDING`，不得执行软退役。

响应只返回业务字段、平台文件 ID/asset UUID、文件名、大小、路径提示和 digest，不得返回底层路径或存储定位。

所有接口必须复用现有超级管理员 `admin` 门禁；普通用户、项目管理员和交付工程师均返回 403。草案创建、取消、复核写入 `core_audit_logs`。

### 3.4 明确禁止的写入

专项测试必须证明 M3Y-2A 前后以下内容不变：

- `data_file_resources.deleted`
- `data_file_resources.storage_uri / storage_key / logical_path`
- `data_file_resources.source_state`（草案操作不得改）
- 文件归属、交付挂接、模型集成和 active object version
- NAS 文件的 size / mtime

## 4. 前端实现

复用 `资产治理 / 数据质量` 页面，不新增一级菜单或新壳层。

增加仅超级管理员可见的“历史台账治理”区域：

- 项目选择，默认可选择香港项目，但不得把产品逻辑写死为 518。
- 扫描门禁状态和 unique / ambiguous / blocked / no-match 数量。
- `预览草案`、`生成治理草案`、`刷新`。
- 分页、筛选的治理项列表。
- 列表优先展示文件名、大小、匹配状态、业务引用、复核状态和候选数量。
- 技术摘要按需折叠；不要堆积大段说明。
- M3Y-2A 不出现“执行软退役”按钮。

普通用户不展示该区域，但安全边界以后端 403 为准。

## 5. 专项脚本

新增并纳入 Git：

`scripts/dev/check-m3y2a-ledger-governance-draft.sh`

必须使用隔离测试项目/测试文件验证写入契约；对真实项目 518 只允许 read-only preview，不得在脚本中创建真实治理 batch 或修改历史台账。

至少验证：

1. 未满足扫描门禁时拒绝生成。
2. `confirmed=false` 拒绝持久化草案。
3. 相同 evidence 重复提交幂等复用。
4. unique / ambiguous / no-match 分类正确。
5. 有四类业务引用的 source item 均被标记 blocked。
6. 普通用户对全部新接口 403。
7. 分页和筛选契约正确。
8. review 只能 reject / restore pending，不能 apply。
9. `data_file_resources` 和业务引用前后不变。
10. 禁出字段扫描通过。
11. 518 preview 数量守恒：`missing = unique + ambiguous + noMatch`，但不硬编码实时 exact count。

## 6. 必跑验证

```bash
./mvnw -pl delivery-app -am -DskipTests package
corepack pnpm --dir frontend build
curl -fsS http://127.0.0.1:8080/actuator/health
bash scripts/dev/check-m3y2a-ledger-governance-draft.sh
bash scripts/dev/check-m3y1-nas-ledger-reconciliation.sh
bash scripts/dev/check-m3g8-object-first-read-fallback.sh
bash scripts/dev/check-m3xq-objectification-background-queue.sh
bash scripts/dev/check-phase2-batch4-file-access.sh http://127.0.0.1:8080 admin 123456 503 506
git diff --check
git diff --cached --check
```

Flyway 必须同时验证当前库和临时干净库。

## 7. 禁止事项

- 不执行 M3Y-2B，不软退役、删除或替换历史台账路径。
- 不触发真实项目 518 的对象化、扫描或 NAS 写操作。
- 不移动、删除、重命名或覆盖真实 NAS 文件。
- 不修改 `docs/**`。
- 不开发 BIM-LW2、Hermes、正文解析、documents/chunks、Qdrant 或 OpenSearch。
- 不修改 M3G-8 对象优先读取语义。
- 不提交 commit，由主 agent 在测试通过后收口。
- 不暂存无关 Hermes 文档、其他 agent prompt 草稿或 `tmp/**`。

## 8. 交付

完成后覆盖写入 `handoff/dev-agent/latest-report.md`，说明：

- 实际改动文件和接口。
- 数据表、幂等与权限设计。
- 真实 518 只读预览结果。
- 隔离测试数据及清理结果。
- 所有验证命令和结果。
- 明确本批没有软退役任何历史台账。

保持前后端运行，供测试 agent 复验。
