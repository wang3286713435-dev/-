# M3Y-3：队列连续推进与失败池实施计划

更新时间：2026-07-18

状态：`已批准，等待开发 agent 实施`

## 一、批次定位

M3Y-3 不新建一套对象化系统，而是在现有 M3X-Q 持久化队列上补齐生产级连续推进语义：单文件失败只进入失败池；一整批全部失败时，只要 `continueOnFailure=true`，仍然跳过该批失败文件并继续下一批；超大文件必须保持流式处理，不能因为 2GB 文件耗尽 JVM 内存或丢失 worker 租约。

本批不执行全项目全量对象化，不接入每小时扫描自动入队。前者属于 M3Y-4 的真实推进，后者同样属于 M3Y-4。

## 二、现状与真实缺口

现有 M3X-Q 已具备：

- 持久化 job / item；
- worker 定时轮询；
- 开始、暂停、继续、取消和失败重试；
- 超级管理员门禁；
- 基础失败列表和进度展示；
- NAS 原文件不移动、不删除、不重命名。

当前仍有三个阻塞缺口：

1. `finalizeQueueJobIfDone` 会把全失败 job 标记为 `FAILED`，而项目连续续批只接受 `COMPLETED`，导致 `continueOnFailure=true` 在全失败批次失效。
2. 失败记录只有文本和统一 `FAILED`，不能可靠区分临时故障、永久源缺失和人工治理项。
3. 单文件上限仍为 500MB；虽然上传和 checksum 已使用流式 API，但 60 秒 job lease 和 10 分钟 stale 恢复不适合 2GB 长任务。

## 三、已批准方案

采用“有限自动重试 + 终态失败池 + 连续批次 + 熔断”方案。

未采用：

- 全部失败都由管理员手工重试：可靠但会让 24 小时队列频繁停住。
- 所有失败无限自动重试：会让失联路径和坏文件永久占用 worker。

### 3.1 item 状态机

```text
PENDING -> RUNNING -> OBJECT_STORED
                   -> SKIPPED
                   -> RETRY_WAIT -> PENDING
                   -> FAILED
```

- `RETRY_WAIT`：可恢复失败，等待有限自动重试。
- `FAILED`：终态失败池，不再被普通连续批次选择。
- 已对象化和幂等跳过沿用既有语义。

失败至少保存：

- `failure_code`
- `failure_category`
- `retry_disposition`：`AUTO_RETRY / MANUAL_RETRY / GOVERNANCE_REQUIRED`
- `auto_retry_count`
- `next_retry_at`
- `last_failed_at`

自动重试最多 3 次，建议退避为 15 秒、60 秒、300 秒。测试可在隔离库把 `next_retry_at` 推进到到期，不要求真实等待 5 分钟。

### 3.2 失败分类

可恢复并自动重试：

- 对象存储临时不可用；
- 网络/连接超时；
- 临时写入失败；
- size/checksum 校验失败。

直接进入人工失败池：

- NAS 源文件缺失或不可读；
- 权限拒绝；
- 来源协议或存储提供方不支持；
- 超过本批允许上限；
- 台账需要 M3Y 治理；
- 无法安全归类的未知错误。

API 和前端只返回业务化分类，不返回底层异常栈、真实路径、bucket 或 object key。

### 3.3 job 终态与续批

job 最小终态：

- `COMPLETED`：无终态失败；
- `COMPLETED_WITH_FAILURES`：存在失败池项，但已处理完本批；
- `FAILED`：`continueOnFailure=false` 或 job 级不可恢复错误；
- `CIRCUIT_OPEN`：连续失败达到熔断门槛；
- 保留既有 `PAUSED / CANCELED`。

当 `continueOnFailure=true` 时，`COMPLETED` 和 `COMPLETED_WITH_FAILURES` 都允许创建下一批。下一批不得重新选择本链路已经进入终态失败池的文件。

为避免坏目录无限刷失败：同一项目连续 3 个全失败 batch 且主要失败分类相同，或同一链路连续产生 20 个同类终态失败项时，打开该项目熔断。首个全失败 batch 固定豁免熔断并至少尝试创建一次下一批；熔断判断从后续 batch 开始。熔断只停止当前项目链路，不得阻塞其他 job 和其他项目。

### 3.4 连续链路和租约

建议由 V50 为 job 补充：

- `parent_job_id`
- `continuation_root_id`
- `continuation_sequence`
- `consecutive_failed_batches`
- `circuit_state / terminal_reason`
- `worker_lease_owner`

大文件处理期间必须定时续租。stale recovery 只有在 lease 已过期且 item 长时间无心跳时才允许把 `RUNNING` 恢复为待处理，不能在合法 2GB 上传过程中抢回任务。

### 3.5 2GB 流式对象化

- 单文件能力提升到至少 2GiB；建议队列单 job 容量上限提升到 4GiB。
- checksum、NAS 读取、MinIO 上传和校验都必须使用流，不允许 `readAllBytes()` 或等价整文件入内存。
- 当单个大文件超过每 tick 字节预算时，允许该 tick 只处理这一个文件。
- MinIO SDK 可内部使用 multipart，但 M3Y-3 不实现用户上传断点续传；multipart upload session 属于 M3Y-5。
- 隔离专项使用临时 sparse 文件和一次性 MinIO 验证 2GiB 级链路，完成后删除对象、文件和容器；不得复制真实 518 大文件做测试。

## 四、接口与前端

保留现有接口兼容：

- `/storage-objectification-queue/overview`
- job 创建、暂停、继续、取消和 `retry-failed`

允许新增：

- 分页失败池查询，支持项目、失败分类和处置方式筛选；
- 选中失败项的人工重试接口；
- job 链路、熔断和下一次重试时间的只读字段。

旧 `retry-failed` 只重置允许重试的项，不得把 `GOVERNANCE_REQUIRED` 文件重新排队。

前端继续复用“资产治理 / 对象存储”：

- 主卡片仍只保留开始、暂停、继续和失败项；
- 失败分类、重试时间、链路和熔断状态放进现有失败抽屉或高级诊断；
- 不新增一级菜单、独立页面或大段说明文字。

所有队列管理继续仅允许启用状态的超级管理员 `admin`，以后端 403 为准。

## 五、迁移与版本边界

M3Y-3 独占下一迁移：

`V50__m3y3_queue_continuation_failure_pool.sql`

不得修改 V34、V36、V45、V47、V49，不得执行 `flyway repair`。V50 必须同时通过当前源码迁移校验和临时空库全量迁移。

当前 V49 尚未正式发布到正式 8080，因此 M3Y-3 开发和测试必须运行统一候选 JAR、隔离 schema 与隔离 MinIO，不得直接对正式库应用 V49/V50。

## 六、验收标准

1. 单文件失败不会停止同 job 后续 item。
2. 第一批 100% 失败且 `continueOnFailure=true` 时，失败项进入失败池，第二批健康文件仍被创建并对象化成功。
3. `continueOnFailure=false` 时保持明确停止语义。
4. 临时 MinIO 故障按 15/60/300 秒策略最多自动重试 3 次；恢复后可成功。
5. 源缺失、权限和治理项不自动重试，人工重试接口也不能绕过分类门禁。
6. 熔断只停止当前项目链路；其他项目 job 继续推进。
7. worker 重启和 lease 过期可恢复，不重复创建 active object version。
8. 2GiB 级隔离文件可流式对象化，JVM 不整文件入内存，对象 size/checksum 正确。
9. NAS 临时文件 size/mtime 不变；真实 NAS、正式 MinIO 和项目 518 不被修改。
10. 超级管理员门禁、审计、幂等和禁出字段扫描通过。
11. M3Y-2B、M3Y-1、M3X-Q、M3G-8、file-access、协同安全回归通过。
12. 正式 8080 PID/JAR/SHA、正式库关键计数和 Flyway 摘要前后完全一致；候选资源全部清理。

## 七、禁止事项

- 不自动入队每小时巡检新文件，该能力属于 M3Y-4。
- 不在本批执行真实全项目对象化或真实 518 软退役。
- 不移动、删除、重命名或覆盖 NAS 文件。
- 不实现用户上传 multipart 断点续传，该能力属于 M3Y-5。
- 不开发 Open IFC、正文解析、向量索引、Hermes 问答或新的展示壳层。
- 不替换、停止或重启正式 8080，不修改正式数据库或正式静态站点。
