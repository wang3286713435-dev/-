# M3Y-2B：人工确认软退役实施计划

更新时间：2026-07-18

状态：`已通过 M3Y-2B-F1 隔离复验并收口；真实 518 未执行，V49 未正式发布`

## 一、这批要解决什么

M3Y-2A 已经能把历史失联台账整理成可审核草案，但还不会修改台账。M3Y-2B 只补最后一步：超级管理员人工确认某条记录确实是“已经由另一条当前可读记录替代的历史重复记录”后，把旧记录退出业务有效集合。

这里的“软退役”不是删文件：

- 旧台账仍保留在 MySQL，审计和回滚证据仍可查。
- 不移动、删除、重命名或覆盖 NAS 文件。
- 不删除 MinIO 对象，也不修改当前可读候选记录。
- 不把旧记录改指向新的真实路径。

## 二、固定处理范围

只有同时满足以下条件的条目才可进入软退役：

1. M3Y-2A 匹配结果为 `UNIQUE`，且只有一个候选。
2. 源记录必须是 `SOURCE_MISSING_CONFIRMED` 或 `SOURCE_RELOCATED_CANDIDATE`；`SOURCE_MISSING_PENDING` 和 `SOURCE_UNREADABLE` 均不可执行。
3. 候选记录与源记录属于同一项目，当前可读且仍为 `SOURCE_ACTIVE`。
4. 文件名、大小、checksum 和草案证据仍满足既定匹配条件。
5. 文件归属、交付、模型、active object version 等业务引用重新查询后均为 0。
6. 超级管理员已将条目标记为 `APPROVED`。
7. 执行请求携带 `confirmed=true`、当前 batch version 和幂等 `requestId`。

`AMBIGUOUS`、`NO_MATCH`、`BLOCKED`、`SOURCE_UNREADABLE` 或存在业务引用的记录只能留在治理池，不能靠前端绕过。

## 三、状态机与数据记录

### 3.1 Flyway 版本

M3Y-2B 预留并独占：

`V49__m3y2b_reconciliation_soft_retirement.sql`

不得修改已经执行的 V47，也不得执行 `flyway repair`。

### 3.2 新增执行记录

V49 应新增独立的执行与执行项快照表，建议命名：

- `data_storage_reconciliation_executions`
- `data_storage_reconciliation_execution_items`

执行记录至少保存：batch、requestId、操作者、状态、条目数、执行时间、回滚时间和失败原因。执行项必须保存旧记录退役前的 `source_state`、`deleted`、`delete_token`、缺失计数、版本及必要证据，使回滚不依赖猜测。

治理 batch 增加乐观锁版本时也必须在 V49 中完成。

### 3.3 最小状态流

```text
PENDING -> APPROVED -> RETIRED -> ROLLED_BACK
        \-> REJECTED
        \-> BLOCKED
```

执行前复核失败时保持原业务记录不变，并返回明确阻塞原因。

## 四、执行和回滚规则

### 4.1 原子执行

- 一次选择 1 至 100 条，不允许空列表或重复 ID。
- 预览只返回可执行项和阻塞原因，不写业务状态。
- 执行时锁定 batch、治理项、源记录和候选记录并重新校验。
- 所选条目只要有一条不再满足条件，整批拒绝，不产生部分软退役。
- `requestId` 重试必须幂等，只能返回同一执行结果。

执行成功只修改旧源记录：

- `source_state = SOURCE_RETIRED`
- `deleted = 1`
- 写入软删除标识、操作者和更新时间

不得修改其底层路径字段，不得修改候选记录，不得执行物理存储操作。

### 4.2 回滚

- 回滚只恢复该次执行保存的旧源记录状态。
- 回滚前再次校验执行版本、当前退役状态和新增业务引用。
- 如果退役后产生了新引用、版本冲突或状态被其他动作修改，自动回滚必须拒绝并进入人工处理。
- 重复回滚必须幂等。

## 五、接口与前端

接口命名按现有 Controller 风格落地，最小能力为：

- 扩展现有复核接口支持合规条目标记 `APPROVED`。
- `POST /api/data-steward/storage-reconciliation-batches/{batchId}:retire-preview`
- `POST /api/data-steward/storage-reconciliation-batches/{batchId}:retire`
- `GET /api/data-steward/storage-reconciliation-batches/{batchId}/executions`
- `GET /api/data-steward/storage-reconciliation-executions/{executionId}`
- `POST /api/data-steward/storage-reconciliation-executions/{executionId}:rollback`

所有查询和操作均由后端强制限制为启用状态的超级管理员 `admin`。

前端只复用“资产治理 / 数据质量 / 历史台账治理”，不新增菜单或页面。允许增加：选择、确认重复、预览软退役、执行软退役、执行记录和回滚抽屉。页面不展示真实路径、SQL 或大段技术说明。

## 六、共享后端隔离门禁

数据中台和项目协同共用正式后端，因此开发和验收必须：

- 正式 `8080` 不替换、不重启、不停止。
- 使用隔离端口 `18185`、隔离 schema 和受限临时账号验证候选 JAR。
- 开始和结束都记录正式 `8080` PID、JAR、SHA 与正式库关键计数，必须完全不变。
- 候选验证后清理端口、schema、账号、凭据和状态文件。
- 同时回归数据中台对象读取/file-access，以及协同登录、项目隔离、Viewer ticket、退出失效安全链路。

## 七、真实项目执行边界

本批开发与测试只在隔离夹具中证明能力，不对真实项目 518 执行软退役。允许只读检查 518 的草案和门禁状态。

产品能力验收通过后，真实 518 的第一批执行仍需主 agent 生成只读预览，由用户单独确认条目范围后再执行。M3Y-2B 未经验收前，任务图不得勾选。

## 八、完成条件

- V49 在当前库 validate 和临时空库迁移均通过。
- 超级管理员门禁、100 条上限、版本锁、幂等和原子执行通过。
- 歧义、无匹配、不可读源和业务引用不能退役。
- 软退役不改 NAS/MinIO、不改候选记录、不泄露底层定位。
- 回滚可恢复，冲突时 fail-closed。
- M3Y-2A、M3Y-1、M3G-8、M3X-Q、file-access 和协同安全回归通过。
- 测试 agent 正式验收无 P0/P1。
