# M3Y-3 开发 Prompt：队列连续推进与失败池

## 1. 批次定位

本批在现有 M3X-Q 持久化对象化队列上补齐连续推进能力，不重做对象化系统。核心目标：单文件失败进入失败池；整批全部失败时，只要 `continueOnFailure=true`，仍继续下一批；支持至少 2GiB 单文件流式对象化。

先阅读：

- `handoff/main-agent/m3y3-queue-continuation-failure-pool-plan.md`
- `handoff/main-agent/m3y-nas-ledger-objectification-closure-plan.md`
- `handoff/main-agent/m3-m5-storage-evidence-task-graph.md`
- `handoff/test-agent/latest-report.md`
- V34 / V36 的对象化队列表
- `StorageMigrationApplicationService`
- `StorageObjectificationQueueWorker`
- `StorageService`
- `check-m3xq-objectification-background-queue.sh`
- INT-BE 候选数据库隔离 helper

保持当前 `main`，不要新建或切换长期分支。不得重置或提交当前工作区中无关的测试 prompt、测试报告、DB-BASE 或 Hermes 草稿。

## 2. 允许修改范围

- `backend/delivery-data-steward/**` 内对象化 queue / storage 相关代码和 DTO
- `backend/delivery-app/src/main/resources/db/migration/V50__m3y3_queue_continuation_failure_pool.sql`
- `frontend/src/modules/data-steward/api/dataSteward.ts`
- `frontend/src/modules/data-steward/pages/DataStewardFileServicePage.vue`
- 必要的同模块测试
- `scripts/dev/check-m3y3-queue-continuation-failure-pool.sh`
- 必要的 M3X-Q / INT-BE 隔离回归兼容调整
- `handoff/dev-agent/latest-report.md`

禁止修改：V34/V36/V45/V47/V49、`docs/**`、协同产品代码、权限模型、Hermes、BIM、扫描自动入队、真实部署配置和正式静态站点。

## 3. 必须实现

### 3.1 V50 状态字段

为 job/item 增加满足以下语义的最小字段与索引：

- item：失败 code/category、retry disposition、自动重试次数、next retry time、last failed time；
- job：父 job、连续链路 root/sequence、连续全失败批次数、熔断/终止原因、lease owner；
- 状态查询能高效找到到期重试项、失败池和可租赁 job。

字段名可按代码风格调整，但不得只把分类继续塞进 `failure_reason` 文本。

### 3.2 item 失败状态机

最小状态：

```text
PENDING -> RUNNING -> OBJECT_STORED / SKIPPED
                   -> RETRY_WAIT -> PENDING
                   -> FAILED
```

批准的重试策略：

- 对象存储临时不可用、连接超时、临时写失败、size/checksum 校验失败：`AUTO_RETRY`，最多 3 次，15/60/300 秒退避。
- 源缺失/不可读、权限拒绝、不支持来源、超过安全上限、M3Y 治理项、未知错误：`GOVERNANCE_REQUIRED` 或 `MANUAL_RETRY`，不得自动循环。
- 不得向 API、日志和前端返回底层异常栈或真实路径。

轮询时先提升已经到期的 `RETRY_WAIT`。尚未到期的重试项不能让 job 被误判完成，也不能导致 worker 忙循环。

### 3.3 全失败批次续批

修正现有 `finalizeQueueJobIfDone / autoContinueProjectQueueIfNeeded`：

- 无失败：`COMPLETED`；
- 存在终态失败且 `continueOnFailure=true`：`COMPLETED_WITH_FAILURES`；
- 存在失败且 `continueOnFailure=false`：`FAILED`；
- `COMPLETED` 与 `COMPLETED_WITH_FAILURES` 均可触发 `PROJECT_CONTINUOUS` 下一批；
- 下一批不得重新选择当前链路已进入失败池的 file；
- 保持 active object version 幂等。

必须用隔离夹具证明“第一批 100% 失败，第二批健康文件仍成功”，不能只测混合成功批次。

### 3.4 熔断

同一项目链路满足任一条件时进入 `CIRCUIT_OPEN`：

- 连续 3 个全失败 batch，且主要失败分类相同；
- 连续 20 个同类终态失败项。

第一批全失败固定豁免熔断并必须至少尝试创建一次下一批；熔断判断从后续 batch 开始。熔断只停止当前项目连续链路，不阻塞其他 queue job。解除熔断必须由超级管理员在原因修复后走受控继续/重试，不允许自动无限恢复。

### 3.5 2GiB 流式对象化与 lease 心跳

- 单文件上限提升到至少 `2 * 1024^3` bytes；队列单 job 总容量建议至少 4GiB。
- checksum、NAS 读取、MinIO 上传和校验全程流式；产品路径禁止 `readAllBytes()` 或等价整文件缓存。
- 一个文件大于 tick 字节预算时，该 tick 只处理这个文件，不能永久跳过。
- 长任务必须定时续租，并记录 lease owner；stale recovery 只能回收 lease 已过期且长时间无心跳的 RUNNING item。
- worker 崩溃后可以恢复，不得生成重复 active object version。

MinIO SDK 的内部 multipart 可以复用；不要实现用户上传断点续传，后者属于 M3Y-5。

### 3.6 失败池 API 和前端

保留现有 queue API。允许新增分页失败池查询和选中失败项重试接口，至少支持项目、failure category、retry disposition 筛选。

旧 job 级 `retry-failed` 保持兼容，但只能重新排队允许重试的项，不能把 `GOVERNANCE_REQUIRED` 项重新排队。

前端仅复用“资产治理 / 对象存储”：

- 主卡片仍保持开始、暂停、继续、查看失败项；
- 分类、下次重试、链路和熔断状态放在现有失败抽屉/高级诊断；
- 不新增菜单、页面或大段说明。

所有队列读写继续由后端强制限制为启用状态超级管理员 `admin`，普通用户全部 403。

## 4. 严格边界

- 不实现 M3Y-4 的每小时扫描自动入队和真实全项目推进。
- 不对真实项目 518 执行软退役或对象化写入。
- 不移动、删除、重命名或覆盖真实 NAS 文件。
- 不修改或发布正式 8080、正式数据库、正式 MinIO 数据和静态站点。
- 不读取正文，不写 documents/chunks、Qdrant/OpenSearch，不触发 Hermes 或 BIM。
- 不泄露 `/Volumes`、`smb://`、`nas://`、`storage_uri`、bucket、object key、SQL、raw row、token、secret。

## 5. 隔离候选要求

当前 V49 尚未正式发布。M3Y-3 必须从最新 main 生成统一候选 JAR，在 `18185 + 隔离 schema + 受限账号 + 一次性 MinIO` 验证 V49/V50。

开始和结束均记录并比较：

- 正式 8080 PID、JAR 路径和 SHA；
- 正式库关键行数、AUTO_INCREMENT、Flyway 版本/摘要；
- 真实 518 的 file/batch/item 关键计数；
- 正式静态站点未部署。

候选脚本必须先 fail-closed 绑定隔离库，再注册 cleanup trap 或执行任何 SQL。结束后清理端口、schema、账号、状态文件、MinIO、对象和 `/tmp` 夹具。

## 6. M3Y-3 专项脚本

新增：

`scripts/dev/check-m3y3-queue-continuation-failure-pool.sh`

至少验证：

1. V50 当前源码 validate 与临时空库迁移通过；不得修改旧迁移。
2. 普通用户查看/操作失败池、重试和熔断均为 403。
3. 单文件失败后同 job 后续健康文件继续处理。
4. 全失败第一批在 `continueOnFailure=true` 下形成 `COMPLETED_WITH_FAILURES`，并创建下一批；下一批健康文件成功。
5. `continueOnFailure=false` 明确停止且不续批。
6. 临时 MinIO 故障进入 `RETRY_WAIT`，最多 3 次；恢复后成功；超过次数进入终态失败池。
7. 源缺失/不可读直接进入治理失败池，不自动重试，旧 job 级重试也不能绕过。
8. 连续失败达到阈值后当前项目 `CIRCUIT_OPEN`；另一项目 job 仍成功。
9. 暂停、继续、取消、重启恢复和 lease 过期恢复不回归。
10. 2GiB 级临时 sparse 文件可流式上传到一次性 MinIO，size/checksum 校验正确，JVM 不整文件入内存；测试后完整清理。
11. active object version 幂等，重复执行不新增第二个 active 版本。
12. 临时 NAS 文件 size/mtime 不变，禁出字段扫描通过。

## 7. 必跑回归

- 后端 clean test/package、前端 build、候选健康检查
- M3Y-3 专项
- M3Y-2B：`52/0`
- M3Y-1：`47/0`
- M3X-Q：`43/0`
- M3G-8：`7/0`
- file-access：`18/0`
- INT-BE / HO-1 双端安全回归：数据中台 OpenAPI、协同登录、项目隔离、Viewer ticket、logout 失效
- `git diff --check`、`git diff --cached --check`

若旧脚本在候选 BASE_URL 下运行，必须继续自动绑定隔离 schema；不得访问正式库。

## 8. 报告与交付

完成后覆盖 `handoff/dev-agent/latest-report.md`，说明：迁移、状态机、失败分类、续批证据、熔断、2GiB 流式内存证据、权限、隔离库、正式环境不变与资源清理结果。

只暂存本批文件，不创建 commit；不得混入测试报告、prompt 草稿、DB-BASE/Hermes 文档或其他并行改动。M3Y-3 只有测试 agent 无 P0/P1 后才允许任务图打勾。
