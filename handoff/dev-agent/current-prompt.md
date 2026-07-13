# 开发 Agent Prompt：M3Y-1 NAS 台账只读对账与来源状态

工作目录：`/Users/vc/Documents/数字化交付平台`

## 1. 批次定位

当前 active 批次为 `M3Y-1`。本批只建立安全、可解释的 NAS 台账对账基线，为后续 M3Y-2 人工确认修复提供依据。

用户已批准 M3Y 的最终目标为全项目对象化、MinIO 文件主存、MySQL 单可写主库与 Mac/NAS 双份可恢复备份、新文件对象优先、断点续传、衍生产物复用和原 NAS 目录退役门禁。完整设计见 `handoff/main-agent/m3y-object-storage-primary-foundation-design.md`。

该终态不会扩大 M3Y-1：本批仍然只能只读对账和记录来源状态，不得提前迁移文件、切换主存、创建上传会话或配置备份任务。

本批不得软停用、删除或合并任何 `data_file_resources`，不得创建历史对象化任务，不得触碰 NAS 原文件。

## 2. 已确认问题

- 香港项目 `projectId=518` 当前约有 7,695 条有效台账。
- 物理审计约 3,895 条当前可读、约 3,800 条旧路径失联；主要由历史目录增加编号前缀后，新路径被再次入库、旧路径没有退出造成。
- 约 3,588 条旧记录可通过同项目文件名 + 大小唯一匹配到当前记录，其余存在歧义。
- 旧失联记录当前没有文件归属、交付挂接、模型集成或对象版本引用，但本批仍不得自动退役。
- NAS 巡检每小时执行；映射不可达或扫描失败时绝不能把整个项目误判为缺失。

## 3. 必须实现

### 3.1 来源状态模型

追加新的 Flyway migration，禁止修改 V44 或更早迁移。复用 `data_file_resources.last_verified_at` 作为最后成功看见时间，并补齐最小来源治理字段：

- `source_state`：至少支持 `SOURCE_ACTIVE`、`SOURCE_UNREADABLE`、`SOURCE_MISSING_PENDING`、`SOURCE_MISSING_CONFIRMED`、`SOURCE_RELOCATED_CANDIDATE`、`SOURCE_RETIRED`。
- `source_missing_count`：连续成功巡检未见次数。
- `source_state_updated_at`。

历史数据迁移必须保守：已有 active NAS 台账默认保持 `SOURCE_ACTIVE`，不得在 migration 中批量判失联。

### 3.2 巡检状态更新

在现有 `AssetNasScanPatrolWorker` / 扫描入库链路上最小扩展：

- 成功看到且可读的当前文件：更新 `last_verified_at`、重置 missing count、状态回到 `SOURCE_ACTIVE`。
- 只有某个路径映射完成一次完整且成功的扫描后，才允许给“本次未见”的该映射历史台账增加 missing count。
- 第一次未见进入 `SOURCE_MISSING_PENDING`；连续 3 次成功扫描未见才进入 `SOURCE_MISSING_CONFIRMED`。
- 映射不可达、NAS 未挂载、任务取消、扫描失败或只完成部分扫描时，不得增加 missing count，不得改变未见文件状态。
- M3Y-1 只记录状态，不修改 `deleted`，不改项目归属，不改 `storage_uri`。

### 3.3 只读对账 API

新增超级管理员专属只读接口，命名遵循现有 data-steward 风格，可参考：

- `GET /api/data-steward/storage-reconciliation/overview`
- `GET /api/data-steward/projects/{projectId}/storage-reconciliation`
- `POST /api/data-steward/projects/{projectId}/storage-reconciliation:dry-run`

接口至少返回：

- 台账总数、当前可读、对象化、NAS_ONLY。
- 各 source state 数量。
- 旧失联候选数、唯一 relocation 候选数、歧义候选数、无匹配数。
- 有业务引用数：ownership、delivery binding、model integration、active object version。
- dry-run 时间、扫描结果状态和是否具备进入 M3Y-2 的条件。

匹配规则只做建议：同项目、文件名、大小；可加入扩展名和相对目录线索提高置信度。不得自动改库或自动合并。

API 不得返回真实 NAS 绝对路径、`storage_uri`、bucket、object key、SQL、raw row、token 或 secret。可返回 fileId、assetUuid、脱敏相对路径提示和摘要哈希。

### 3.4 香港项目 dry-run 与回滚材料

- 新增 `scripts/dev/check-m3y1-nas-ledger-reconciliation.sh`。
- 脚本默认只读，不执行 UPDATE / DELETE，不创建对象化 job。
- 对香港项目 518 输出数量摘要；精确数字允许随巡检变化，但必须能区分当前可读、失联、唯一匹配、歧义和业务引用。
- 生成后续 M3Y-2 所需的本地回滚清单到 `tmp/m3y/`，不得纳入 Git；清单可以保存 fileId、assetUuid、摘要和必要的本机审计字段，但报告与 API 不得泄露真实路径。
- 脚本执行前后断言：有效台账数、deleted 数、对象化 job 数、active object version 数均未因 dry-run 改变。

### 3.5 前端边界

本批不新增独立页面。若需要展示，只允许在超级管理员的“资产治理 / 对象存储 / 高级诊断”中增加紧凑的只读“台账健康”摘要，不堆说明文字，不增加修复按钮。

## 4. 禁止事项

- 不软停用、删除、移动、重命名或覆盖任何 NAS 文件和台账。
- 不执行路径自动替换，不自动合并唯一或歧义候选。
- 不创建对象化队列任务，不修改失败池和续批逻辑；这些属于 M3Y-2 / M3Y-3。
- 不修改 `docs/**`。
- 不开发 BIM-LW2、Hermes、正文解析、documents/chunks、Qdrant、OpenSearch。
- 不把一次 NAS 断挂或扫描失败判成文件永久缺失。

## 5. 验证

必须通过：

```bash
./backend/mvnw -f backend/pom.xml -pl delivery-app -am -DskipTests package
corepack pnpm --dir frontend build
curl -fsS http://127.0.0.1:8080/actuator/health
bash scripts/dev/check-m3y1-nas-ledger-reconciliation.sh
bash scripts/dev/check-m3g8-object-first-read-fallback.sh
bash scripts/dev/check-m3xq-objectification-background-queue.sh
bash scripts/dev/check-phase2-batch4-file-access.sh http://127.0.0.1:8080 admin 123456 503 506
git diff --check
```

如新增 migration，必须验证当前库和临时干净库。

## 6. 交付

- 只暂存本批文件，不纳入无关 Hermes 文档或历史脏改动。
- 覆盖写入 `handoff/dev-agent/latest-report.md`。
- 报告明确：字段、接口、香港项目 dry-run 数量、零破坏断言、测试结果、未完成项和 M3Y-2 输入。
- 不提交 commit，由主 agent 收口。
