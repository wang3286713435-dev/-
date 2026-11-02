# MinIO 旧副本清理实施方案

日期：2026-11-02。状态：只读代码发现及实施交接，尚无现行正式候选清单，未执行清理。

## 目标与边界

用户已授权清除以前长期搁置的平台 MinIO 副本以释放空间，NAS 原文件绝不删除。清理应成为可复用项目管理器的受控维护能力，与新增项目、目录初始化、对象化 Worker 分开调度；不再逐个追查旧文件异常。

授权不等于整桶清空：只删除清单中证明可再生、无业务引用、无在途发布的精确对象。当前及历史版本、回收站保留版本、分享/BIM/下载引用、平台独有上传原件均保留。不存在预先确认的可删除对象数或可回收字节数；旧证据不能替代当前盘点。

本文件只依据维护树源码及既有公开证据编写。没有访问正式数据库、MinIO 或 NAS 正文，没有删除、写正式 SQL、启用 Worker 或修改运行配置。

## 已有能力与不能直接复用的部分

代码定位根目录：`/Users/vc/.codex/worktrees/existing-project-usability-20261029/数字化交付平台`。以下行号为本次只读检查位置，集成时按符号复核。

| 现有实现 | 可复用内容 | 限制 |
| --- | --- | --- |
| `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/stagedupload/ResumableUploadCleanupApplicationService.java:35` | 有界领取、逐对象执行、失败重试 | 仅上传暂存清理，不是 NAS 副本管理入口 |
| 同目录 `ResumableUploadCleanupRepository.java:23` | 清理任务、lease、领取 CAS | 只选 `RESUMABLE_UPLOAD`，业务引用只查 `data_file_object_versions.deleted=0`；不能覆盖全部历史和其他功能引用 |
| 同目录 `ResumableUploadSessionRepository.java:744` | 取消时拒绝正在验证、扫描或提交的会话；为暂存对象/分片建立清理任务 | 不能把任意上传对象当成 NAS 可再生副本 |
| 同目录 `StagedUploadApplicationService.java:92` | 仅处理 `ABORTED/EXPIRED` 且未绑定业务版本的模型暂存上传 | 不适用于已发布模型或历史 BIM 资产 |
| `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageService.java:4558` | 现有上传删除辅助方法 | 只按 bucket/key 删除，没有传 versionId，不能作为精确版本删除和空间回收的验收依据 |
| 同目录 `StorageMigrationController.java:389` | `jobs/{jobId}:cancel` 任务控制入口 | 不是物理对象清理接口；本次未发现通用旧 NAS 副本清理管理 API |

另外两项必须修正后才能复用：上传清理的 `CLEANED + UPLOAD_OBJECT_REFERENCED` 实际表示对象被保留，不应计入释放空间；删除后再查引用不能代替删除前阻止新引用发布。

NAS 镜像在 `StorageMigrationApplicationService.java:6655` 直接入账为 `OBJECT_STORED/COMPLETED`，该 INSERT 没有写入 `object_version`。不能用 `STAGED/FAILED` 状态覆盖全部 NAS 残留；失败或旧 RUNNING 任务也不能直接变成删除名单。

## 候选分组与保留界限

| 分组 | 进入精确候选的条件 | 本轮处理 |
| --- | --- | --- |
| A：NAS 未发布残留副本 | 确认平台所有；`provider=MINIO、source_provider=NAS`；写入时间早于冻结截止时间；旧迁移已终止且无在途执行者；全部业务引用为零；当前 NAS 对应文件内容校验值一致且可重新对象化 | 优先盘点和实现 |
| B：已取消/过期上传暂存及已消费分片 | 有确定的上传所有权及既有清理任务；会话已终止；没有正在提交的 entry；没有任何业务版本引用 | 单独列出，不混入 A；没有 NAS 再生证明的平台独有上传不按本轮副本授权删除 |
| C：MinIO 中没有账本的对象 | 仅有 key 前缀、年龄或对象列表，尚不能证明平台所有权和来源 | 保留并报告未知对象数量；不据此扩大删除范围 |
| 保留对象 | 当前/历史/回收站版本、有效分享或下载、BIM 源/产物、平台独有上传、工作区标记、头像、有效任务依赖，或无法确认执行者/来源 | 明确标记保留原因，不清零账本、不伪造终态 |

“长期搁置”须落为清单内固定的截止时间及终止证据，不能只凭 `updated_at` 老旧。源文件同名、同大小或 HEAD 成功不等于内容可再生；历史版本不得用当前 NAS 新内容替代。有效 lease 为零的单次取样也不能证明所有执行者已经退出。

## 引用检查图

以 `data_storage_objects.id` 和物理 `(provider, bucket, key, versionId)` 两种身份聚合，防止同一物理对象存在多条账本记录。先查全部逻辑版本，再查其下游引用；对保留期限未明确的软删除数据按保留处理。

1. **版本主链：** `data_file_object_versions`，包括 inactive、软删除及历史记录 → `data_file_revision_objects` → 文件当前 revision、历史 revision、复制来源 `data_file_copy_origins`。
2. **直接对象引用：** `data_file_derivatives`、`data_preview_artifacts`、`mobile_employee_avatars`、`data_project_storage_workspaces.marker_storage_object_id`、thumbnail bindings/tickets。
3. **BIM：** 旧转换/lightweight jobs、`visualization_bim_lw_jobs`、artifact sets、artifact slots、ready pointers、model shares、preview shares。V84 的 `source_storage_object_id + source_physical_object_version_id` 是精确物理源绑定，必须直接检查。
4. **访问与分发：** `data_file_access_tickets`、`collab_asset_access_sessions`、delivery cache entries、internal download sessions；share grants、share access/download sessions通过文件、revision 或 cache 关系追溯。
5. **上传及执行中依赖：** upload entries/parts/cleanup tasks、collaboration file tasks/items/artifacts、migration tasks 的 `target_object_id`、objectification job items 的 `storage_object_id`，以及对应会话、任务状态和 lease。

上面是源码确认的检查起点，不是可直接宣称完整的生产白名单。main 须按实际部署 schema 的外键和非外键字段补齐引用图。终止任务、清理任务本身的所有权关联可以留作审计，但必须与禁止删除的业务引用/在途依赖分别计数，不能为了得到零引用而先删记录。

## main 的只读盘点输出

采用同一批次的一致性数据库快照，配套 MinIO 精确对象元数据检查。输出保存在受限证据目录；产品页面只显示项目、文件、原因、数量及容量，不暴露 bucket/key、内部路径或凭据。

| 字段组 | 必需字段 |
| --- | --- |
| 批次 | inventoryId、采样时间、部署版本/schema版本、冻结截止时间、范围摘要、清单 SHA256 |
| 业务归属 | projectId、fileId、storageObjectId、来源 provider、来源映射/路径摘要、候选分组 |
| 物理身份 | provider、bucket、key、实际 versionId、bucket versioning 状态、delete marker、size、checksum、ETag、最后写入时间；标记账本与实物不一致 |
| 引用与执行 | 各类引用计数及引用身份摘要、回收站/历史保留结论、所属迁移/上传任务、终态证据、lease/在途确认、候选预期行版本 |
| NAS 再生 | 当前规范化来源映射、路径边界确认、存在性/可读性、稳定观察、size、完整 SHA256、验证时间；缺项即保留 |
| 判定与容量 | eligible/retained/unknown、原因码、按唯一精确物理版本去重的候选数与逻辑字节，不把多个账本引用重复相加 |

分片暂存属于普通对象还是 MinIO multipart upload 必须区分；后者使用 uploadId/part 清单单独盘点，不能套用普通对象 version 删除。旧 key 下未入账的历史物理版本也不能自动视为候选。

## 最小执行与验收闭环

1. **计划：** 管理入口生成只读 dry-run 清单及保留理由，冻结清单摘要、上限和对象身份；执行只接受该清单，不现场扩大 scope。
2. **领取：** 应用级维护任务按 ID 小批领取，保留删除意图和幂等键。对候选建立发布屏障，所有可新增版本/引用的写入方必须遵守；领取时复查状态、引用、来源证明和物理身份。变化即跳过，不强制终止正常工作。
3. **删除：** 已确认 versioning 的对象以精确 versionId 删除，并验证该版本确实不存在。无 versionId 或版本状态未知的对象先保留；若确属未版本化存储，必须另行实现阻止该 key 重写的互斥与身份复查，不能伪造版本号或直接套用旧 helper。删除流程无 NAS 写入/删除能力。
4. **回执：** 每项记录 attempted/deleted/already-absent/skipped/retrying/failed、精确身份摘要、执行时间、删除结果、复查结果；保留账本与审计证据，再更新清理终态。被引用而保留不得标记为已释放空间。
5. **故障收敛：** 删除失败保持可重试；删除成功而数据库写回失败，凭预先持久化意图和精确版本查询补记，不换成删除当前 key。暂停后不再领取新项；已领取项完成回执后退出。
6. **空间验收：** 分别报告确认删除的精确版本数、去重逻辑字节、剩余候选、失败/保留原因，以及同一口径的存储实际使用量前后值。仅新增 delete marker、请求成功、对象账本软删除均不算空间释放；有并发写入时，整体容量变化不能独归因于本批。

精确物理版本删除不能承诺原样回滚。A 组可通过已验证 NAS 内容重新对象化，但会得到新的对象/版本身份；恢复操作必须单独记账，不能声称恢复旧 versionId。若再生证明不足，该项继续保留。

## main 交付项

- 增加受权限控制的候选盘点/计划查看/有界执行/暂停/重试/回执入口，并呈现本批清理进度及保留原因。
- 实现完整引用检查、候选发布屏障、精确物理版本删除与删除意图恢复；复用现有任务租约结构，不直接扩大上传 helper 的权限。
- 隔离验证：历史/分享/BIM/回收站引用阻止删除，新引用竞争阻止删除，身份变化跳过，删除后写回失败可收敛，多版本对象只删除指定版本，NAS 无任何写入。
- 先提交现行只读候选清单与容量估计，再执行用户已授权范围内的精确批次；未能证明可删的对象只报告保留，不阻塞新增项目 Worker 的独立开发与验收。
