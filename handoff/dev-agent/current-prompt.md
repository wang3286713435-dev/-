# M3Y-2B 开发 Prompt：人工确认软退役

## 1. 批次定位

本批只实现 M3Y-2A 治理草案之后的“人工确认小批软退役与回滚”。不得把它扩成自动路径替换、真实 NAS 清理或全项目一键治理。

先阅读：

- `handoff/main-agent/m3y2b-ledger-soft-retirement-plan.md`
- `handoff/main-agent/m3y2-hong-kong-ledger-governance-plan.md`
- `handoff/main-agent/m3y-nas-ledger-objectification-closure-plan.md`
- `handoff/main-agent/m3-m5-storage-evidence-task-graph.md`
- `handoff/test-agent/latest-report.md`
- M3Y-2A 的 V47、Controller、ApplicationService、Repository、前端数据质量页和专项脚本

当前开发工作区保持 `main`，不要新建或切换长期分支。只提交本批文件，不能混入现有未跟踪 DB-BASE/Hermes 文档。

## 2. 允许修改范围

- `backend/delivery-data-steward/**` 内 M3Y 台账治理相关代码
- `backend/delivery-app/src/main/resources/db/migration/V49__m3y2b_reconciliation_soft_retirement.sql`
- `frontend/src/modules/data-steward/api/dataSteward.ts`
- `frontend/src/modules/data-steward/pages/AssetQualityOverviewPage.vue`
- 必要的现有同模块类型定义
- `scripts/dev/check-m3y2b-ledger-soft-retirement.sh`
- 必要的隔离候选 helper 或 INT-BE 回归脚本兼容调整
- `handoff/dev-agent/latest-report.md`

禁止修改 `docs/**`、V47 或其他已执行迁移、协同前端、权限模型、Hermes、BIM、对象化 worker 和真实 NAS/MinIO 文件。

## 3. 必须实现

### 3.1 V49 执行与回滚台账

新增独立 execution / execution item snapshot 表，并为 batch 增加必要的乐观锁版本。不要把回滚证据只写进通用审计文本。

至少保证：

- `requestId` 唯一并支持幂等重试。
- 每个执行项保存退役前可完整恢复的源状态快照。
- 执行记录能查询状态、操作者、条目数、时间和失败原因。

### 3.2 人工确认

扩展治理项复核，只有 `UNIQUE + candidateCount=1 + 无 blockCode + 无业务引用`，且源状态为 `SOURCE_MISSING_CONFIRMED` 或 `SOURCE_RELOCATED_CANDIDATE` 的条目可标记为 `APPROVED`。`SOURCE_MISSING_PENDING` 与 `SOURCE_UNREADABLE` 都不得批准。任何条件不满足必须由后端拒绝。

### 3.3 预览与执行

实现软退役预览和执行接口。请求至少包含：

- `itemIds`：1 至 100 条、不可重复
- `batchVersion`
- `requestId`：合法 UUID
- `confirmed=true`（执行接口）
- 可选短备注

执行前必须在同一事务中锁定并重新查询 batch、治理项、源文件和候选文件，重新核对来源状态、当前可读性、项目、文件名、大小、checksum、证据和所有业务引用。

采用全有或全无：任一条发生变化时整批 409/业务化拒绝，不允许部分成功。

成功时只把旧源记录设为 `SOURCE_RETIRED` 并软删除。不得修改 storage URI/path/key，不得修改候选记录，不得移动、删除、重命名或覆盖 NAS/MinIO 文件。

### 3.4 回滚

实现 execution 查询和回滚。回滚从 snapshot 恢复旧源记录；有新增业务引用、版本冲突或状态漂移时必须拒绝自动回滚。执行与回滚均须幂等并写审计。

### 3.5 权限和响应

- 所有 M3Y-2B 查询/写操作后端强制仅启用状态超级管理员 `admin` 可用。
- 普通用户、交付工程师和项目管理员均返回 403。
- API 不得返回 `/Volumes`、`smb://`、`nas://`、`storage_uri`、bucket、object key、SQL、raw row、token 或 secret。

### 3.6 前端

只在现有“资产治理 / 数据质量 / 历史台账治理”内增加：

- 勾选合规条目并标记“确认重复”
- 每批最多 100 条
- “预览软退役”和二次确认后的“执行软退役”
- 简洁的执行记录/回滚抽屉

不得新增一级菜单、独立页面或堆叠技术说明。歧义、无匹配、不可读源和引用阻塞项不能被勾选执行。

## 4. 隔离运行要求

正式 `8080` 不得替换、重启或停止。候选 JAR 必须运行在 `18185`，使用隔离 schema 和受限临时账号；验证完成后清理所有候选资源。

本批不得对真实项目 518 执行软退役，也不得为了脚本通过伪造扫描资格。真实 518 只允许只读检查。

## 5. 专项脚本

新增：

`scripts/dev/check-m3y2b-ledger-soft-retirement.sh`

脚本必须使用隔离夹具验证：

1. V49 当前库 validate 和临时空库迁移。
2. 只有 admin 可查/复核/预览/执行/回滚。
3. 空列表、重复 ID、101 条、`confirmed=false`、旧 batchVersion 被拒绝。
4. `SOURCE_MISSING_PENDING`、`SOURCE_UNREADABLE`、歧义、无匹配、业务引用和未批准条目均不能执行。
5. preview 不写业务状态。
6. 执行只软退役旧记录；候选记录、底层定位和 NAS 文件 `size/mtime` 不变。
7. requestId 重试幂等，不能重复生成执行或重复修改。
8. 回滚恢复旧状态；新增引用/版本冲突时回滚被拒绝。
9. 审计存在，响应禁出字段扫描通过。
10. 项目 518 batch/item/file 关键计数前后不变。

## 6. 必跑回归

- 后端 clean build、前端 build、健康检查
- M3Y-2B 专项
- M3Y-2A：`PASS=54 FAIL=0`
- M3Y-1：`PASS=47 FAIL=0`
- M3G-8：`PASS=7 FAIL=0`
- M3X-Q：`PASS=43 FAIL=0`
- file-access：`PASS=18 FAIL=0`
- INT-BE 统一候选/协同安全回归：登录、项目隔离、伪造 Viewer ticket、跨项目访问、logout 失效
- `git diff --check`、`git diff --cached --check`

先记录正式 `8080` PID/JAR/SHA 和正式库快照，结束时证明完全不变。候选端口/schema/账号/状态文件必须清理。

## 7. 报告和提交

完成后覆盖写入 `handoff/dev-agent/latest-report.md`，说明实现、迁移、接口、前端、隔离证据、脚本结果、真实 518 未修改证据和未做项。只暂存本批文件，不创建 commit，交给主 agent 与测试 agent 收口。
