# Collab 文件管理器 M2 共享后端候选交接

## 裁决

- 结论：`GO_FOR_INTEGRATION / NOT_RELEASED`
- 基线：`40a933cd38c3014a7c49da8a910a7ae6d37ca155`
- 候选分支：`codex/collab-file-manager-m2-20260816`
- 本批没有修改正式 8080、正式数据库、正式 MinIO、ClamAV 或对象化队列。
- 后台文件任务调度器默认关闭，仅当 `delivery.file-task.worker-enabled=true` 时才领取任务。

## 可同步提交顺序

依赖 M1：

1. `09e1ec9c`：M1 文件权限迁移。
2. `4795e35f`：M1 共享命令。
3. `ebe5667b`：当前目录实时访问与 rowVersion。

M2：

1. `162794b1`：普通 Collab 上传关闭式拒绝 IFC/RVT/NWD/NWC 等模型文件。
2. `77ba3024`：普通文件不可变版本与 current 切换。
3. `1e74068e`：M2 任务、ZIP、批量、目录复制及 V98 后端。
4. `24c52053`：OpenAPI/TypeScript、MySQL、HTTP 和安全门禁。

前端 consumer 应按以上顺序回流，不应合并整条开发分支。共享 TypeScript 契约随
`24c52053` 提供。

## 能力边界

- 普通文件：版本列表、上传新版本、CAS 切换 current；历史 revision 保持不可变。
- 模型：普通 Collab 上传和普通版本切换均关闭失败，仍必须走明确 modelId/revision 的模型链。
- 目录复制：冻结源快照，后台任务在单一数据库事务中创建整棵逻辑目录和文件副本；失败整体回滚。
- 批量：move/copy/trash 返回逐项 `PENDING/SUCCEEDED/FAILED` 及稳定错误码。
- ZIP：固定 revision、最多 5000 项/20 GiB、24 小时保留、短时可撤销 Range 下载票据、到期幂等清理。
- 变化游标：最少保留 7 天；游标过期显式返回全量刷新信号。
- 每次请求重验 workspace、账号、有效内部成员、项目动作权限和资源项目归属。
- 所有客户端身份保持 opaque；响应不含 NAS 路径、bucket、object key、storage URI 或数据库主键。

## 路由与 DTO

新增路由位于 `/api/collaboration/projects/{projectId}/files-v2`：

- `GET /files/{fileId}/versions`
- `POST /files/{fileId}/versions/uploads`
- `POST /files/{fileId}/revisions/{revisionId}:switch-current`
- `POST /directories/{directoryId}:copy`
- `POST /batch`
- `POST /zip-tasks`
- `GET /tasks/{taskId}`
- `POST /tasks/{taskId}:cancel`
- `POST /zip-tasks/{taskId}/download-tickets`
- `GET|HEAD /zip-content/{ticket}`

冻结 DTO 包括 `UnifiedFileFileVersionPage`、`UnifiedFilePrepareVersionUploadRequest`、
`UnifiedFileSwitchCurrentVersionRequest`、`UnifiedFileBatchCommandRequest/Result`、
`UnifiedFileZipPrepareRequest`、`UnifiedFileFileTask`、`UnifiedFileZipDownloadTicket`。

新增或明确使用的稳定错误码：

- `FILE_MODEL_UPLOAD_REQUIRES_MODEL_CONTEXT`
- `FILE_VERSION_UPLOAD_TARGET_CHANGED`
- `FILE_REVISION_NOT_SWITCHABLE`
- `FILE_CONCURRENT_MODIFICATION`
- `FILE_TASK_NOT_FOUND`
- `FILE_TASK_STATE_INVALID`
- `FILE_TASK_QUOTA_EXCEEDED`
- `FILE_ZIP_SOURCE_INVALID`
- `FILE_ZIP_NOT_READY`
- `FILE_IDEMPOTENCY_CONFLICT`

## V98

- 文件：`backend/delivery-app/src/main/resources/db/migration/V98__collaboration_file_background_tasks.sql`
- SHA-256：`d54c4af9e2a47eacfc125102b82e030d381a497ecd4cb7cb61aa231cbf5bfd7d`
- 新表：`data_collaboration_file_tasks`、`data_collaboration_file_task_items`、
  `data_collaboration_file_task_artifacts`、`data_collaboration_file_task_download_tickets`、
  `data_project_change_retention_watermarks`。
- 追加字段用于文件生命周期 epoch、上传意图/目标版本、Collab session 的版本与任务绑定。
- 仅给既有六类有效内部系统角色追加 `SWITCH_CURRENT` 和 `ZIP`；观察者、外部成员、
  自定义角色和停用角色不自动扩权。

## 验收证据

- 全后端 `clean package`：3164 tests，0 failures，0 errors，134 environment-skipped。
- MySQL 8.4：fresh V1→V98 与带角色数据的 V97→V98，9/9，skipped=0。
- 18184 + 隔离 MySQL/MinIO/ClamAV：`PASS=33 / FAIL=0`。
- M2 真实 HTTP：`PASS=11 / FAIL=0`，覆盖模型上传拒绝、版本上传/切换、迟到版本、
  目录复制取消、批量逐项、ZIP 未就绪、7 天游标、跨项目与坐标泄露。
- platform-contracts：63/63，TypeScript typecheck 通过。
- 统一 JAR SHA-256：`428eb0fa40b344a4221df6e9f05d5174c5149f0f2fbfa1c738053771813f2840`。
- 生成统一文件契约 SHA-256：`150e6ffd55381bdb8e5e2bbda5ef7b7efb440207c6b82faf1d013c496a35d7c3`。

## 正式环境只读指纹

- 验收前后正式 8080 listener PID/JAR/SHA 均未变化，health `UP`。
- 正式 Flyway 保持 V96，failed=0；V97/V98 均未推进。
- 正式 JAR、正式 MinIO、业务文件和队列未修改。

## 后续正式门禁

正式发布前仍需由 main 单独执行：V96→V98 生产副本升级、数据库/JAR/LaunchAgent 备份、
正式权限正反路径、文件任务 Worker 小规模启用与回滚演练、ZIP 真实大文件和 Range 验收。
本交接不授权物理清理 Worker、正式迁移或正式发布。
