# API 契约与文档维护说明

更新时间：2026-12-09

## 1. 文档定位

本文档说明卓羽智能数据中台（DataHub × Collab 统一后端与共享前端契约）API 文档如何保留、查看和维护。

重点：

- API 运行期文档继续由 Springdoc/OpenAPI（叠加 `PlatformContractOpenApiConfiguration` 与 `UnifiedFileContractOpenApiConfiguration`）生成。
- 跨端 TypeScript 契约与路径构造器统一收敛在 `packages/platform-contracts`（`@zhuoyu/platform-contracts`），不再在各前端手写重复类型或硬编码 URL。
- 本文档不逐字段复制所有接口，避免和代码生成文档不一致；本文档维护模块与接口分组、共享包契约边界、`LEGACY_V1_DEPRECATED` 淘汰边界、增量迁移兼容约束及禁出字段规则。

## 2. 运行期 API 文档入口

后端启动后可访问：

- Swagger UI：`http://127.0.0.1:8080/swagger-ui.html`
- OpenAPI JSON：`http://127.0.0.1:8080/v3/api-docs`

说明：

- 这两个入口是接口字段、路径参数、请求体、响应体的最终运行期依据。
- 如果新增接口没有出现在 OpenAPI 中，测试 agent 应按 P1 或 P0 判定，具体级别取决于该接口是否为当前批次核心接口。

## 3. 当前稳定 API 分组

### 3.1 core

用途：

- 登录、注册、当前用户、项目列表、员工管理、项目授权、角色权限、审计。

当前边界：

- 员工注册和项目授权已可用于局域网试运行。
- 普通员工只能访问授权项目。
- 停用账号不可继续使用。

### 3.2 data-steward

用途：

- 项目资产、文件管理、真实 NAS 接管、对象存储、file-access、文件归属、工程树、质量治理。

关键能力：

- 文件目录和项目全局搜索。
- 受控 NAS 写操作。
- 回收站。
- 对象存储状态查询。
- 对象化任务、覆盖率报告和 file-access。
- 文件归属和工程树映射。

关键接口族：

- `/api/data-steward/assets/**`
- `/api/data-steward/catalog/**`
- `/api/data-steward/projects/{projectId}/file-ownership/**`
- `/api/data-steward/storage/**`
- `/api/data-steward/storage-objectification-coverage`
- `/api/data-steward/assets/file-access/**`

### 3.3 work-center

用途：

- 文档交付、图纸交付、缺失项、批量挂接、审核整改、交付包 dry-run、档案目录。

关键接口族：

- `/api/work-center/projects/{projectId}/delivery/**`
- `/api/work-center/projects/{projectId}/delivery-package/**`
- `/api/work-center/projects/{projectId}/delivery-candidates/**`

### 3.4 visualization-adapter

用途：

- BIM 协同、轻量化作业与远端/Mac 单槽 Worker 控制面、Viewer 短会话（`launch -> exchange -> catalog -> artifact`）、公开分享与综合驾驶舱。

关键接口族：

- `/api/visualization-adapter/projects/{projectId}/digital-twin-dashboard`
- `/api/visualization-adapter/projects/{projectId}/glandar/model-files`
- `/api/visualization-adapter/projects/{projectId}/lightweight-jobs/**`
- `/api/data-steward/projects/{projectId}/bim-lw/**`（`DataHubBimLwV2ViewerController`、`DataHubBimLwPreviewShareController`，已收归 `delivery-visualization-adapter`）
- `/api/public/bim-lw/model-preview/**`（`PublicBimLwPreviewController`，已收归 `delivery-visualization-adapter`）

当前边界：

- READY 模型可签发绑定固定 `modelId`、`revisionId` 与 `artifactSetDigest` 的受控短会话（通过 `X-Zhuoyu-BIM-Viewer-Session` 请求头校验 `allowedActions`）。
- 仅在 `allowedActions` 允许时开放构件目录与属性读取；`ProjectBimLwDashboard` 可通过可选字段 `executionCapability`（`ProjectBimLwExecutionCapability`）暴露执行路由与并发上限。
- 全局自动化策略（`/api/core/admin/bim-lw/automation-policy`）与 Mac 准入提交（`/api/visualization-adapter/projects/{projectId}/files/{fileId}/bim-lw-v2-jobs`）由组装壳 `delivery-app/app/bimlw/` 统一编排。

### 3.5 collaboration（Collab 项目工作区与统一文件）

用途：

- 项目工作区进入与成员/角色管理、统一文件浏览/搜索/版本/批量任务（`files-v2`）、NAS 只读当前文件读取、办公室 LAN 分片上传、项目上传通知、关联文件（`collab_related_files`）以及 Collab 模型预览/活动投影。

模块归属与安全门控边界：

- 全部 `/api/collaboration/**` 与 Collab 专用 `/api/office-upload/v1/**` 控制器统一收归 `backend/delivery-collaboration/`（历史既定 `/api/core/projects/{projectId}/collaboration-launch-tickets` 与 `/api/core/collaboration/messages/*` 除外），下游存储与治理能力通过 Gateway 接口由 `delivery-app` 适配器实现。
- 四条 `@ConditionalOnProperty` + `@Order(< 0)` `SecurityFilterChain`（`CollaborationModelActivityConfiguration` `@Order(-3)`、`CollaborationUploadNotificationsConfiguration` `@Order(-3)`、`OfficeUploadConfiguration` `@Order(-2)`、`BimLwV2FileModelPreviewSecurityConfiguration` `@Order(-1)`）保持条件门控，**严禁**合并进无条件 `SecurityConfig`。
- `CollaborationUploadNotifications.recordAvailable(...)` 保持 `@Transactional(propagation = Propagation.MANDATORY)`，确保 `COLLAB_FILE_UPLOAD_AVAILABLE` 通知与上传入库事务同提交。

关键接口族与新增/收敛 `operationId`：

- `files-v2` 核心浏览器、命令、版本与票据：`/api/collaboration/projects/{projectId}/files-v2/**`（`UnifiedFileStorageState` 显式约束为 `OBJECT_STORED | NAS_ONLY | NAS_READ_ONLY | OBJECT_REPAIR_REQUIRED | NOT_APPLICABLE`；`UnifiedFileBrowserEntry` 包含可选 `bimPreviewReady`）。
- 未对象化 NAS 只读读取：`GET .../files-v2/files/{fileId}/nas-preview`（`previewCollaborationCurrentNasFile`）、`GET .../nas-download`（`downloadCollaborationCurrentNasFile`）；对非 `OBJECT_STORED` 资源申请对象化票据时，`UnifiedFileAccessService` 统一返回 `412 FILE_NOT_OBJECTIFIED`。
- 关联文件（`V120 collab_related_files`）：`GET .../files-v2/files/{fileId}/related-files`（`listCollaborationRelatedFiles`）、`POST .../related-files/{relatedFileId}/add`（`addCollaborationRelatedFile`）、`POST .../related-files/{relatedFileId}/remove`（`removeCollaborationRelatedFile`），读需 `FILE:VIEW`、写需 `INTERNAL` 成员且具备 `FILE:UPLOAD`，拒绝自关联（`400 FILE_ACCESS_CONTEXT_INVALID`）。
- 办公室 LAN 上传：`POST .../files-v2/uploads/{sessionId}/office-grants`（`issueCollaborationOfficeUploadGrant`）、`PUT /api/office-upload/v1/projects/{projectId}/uploads/{sessionId}/entries/{ordinal}/parts/{number}`（`storeOfficeUploadPart`）。
- 项目文件通知与 Office 预览重试：`GET .../files-v2/notifications`（`listCollaborationFileNotifications`）、`GET .../notifications/unread-count`（`countCollaborationUnreadFileNotifications`）、`PATCH .../notifications/{notificationId}:read`（`markCollaborationFileNotificationRead`）、`POST .../files-v2/files/{fileId}/revisions/{revisionId}/preview-tasks:retry`（`retryCollaborationRevisionOfficePreview`）。
- 模型活动与预览：`GET .../bim-lw/activity`（`listCollaborationModelActivity`）、`POST .../files/{fileId}:open-model-preview`、`GET .../model-preview-status`、`POST ...:retry-model-preview`、`POST ...:prioritize-model-preview`、`GET .../bim-lw/dashboard`、`PATCH .../bim-lw/automation-policy` 及 `bim-lw` 短会话接口族。

`LEGACY_V1_DEPRECATED` 遗留边界（仅保留运行态向后兼容，禁止新增调用方）：

- `CollaborationFileController`：`/api/collaboration/projects/{projectId}/files`
- `AssetContentController`：`/api/collaboration/projects/{projectId}/files/{fileId}/preview-tickets`、`/download-tickets`、`/versions/{revisionId}/preview-tickets`、`/versions/{revisionId}/download-tickets`
- `CollaborationController.createViewerSession`：`POST /api/collaboration/projects/{projectId}/viewer-sessions`
- `CollaborationModelController`：`/api/collaboration/projects/{projectId}/models*`

### 3.6 共享契约与运行时包边界（`packages/*`）

- **`@zhuoyu/platform-contracts`**（`packages/platform-contracts`）：平台唯一 OpenAPI 生成契约与 `src/paths.ts` 路径构造器来源；`frontend` 与 `collaboration-frontend` 禁止手写重复接口类型或硬编码已契约化 URI。变更后端 OpenAPI 端点或记录类 DTO 时，必须同步维护 `PlatformContractOpenApiConfiguration`、`UnifiedFileContractOpenApiConfiguration` 与 `scripts/openapi-generator.ts`（含 `COLLABORATION_FILE_SUPPLEMENTAL_OPERATION_GATES`），并在隔离后端启动后执行 `PLATFORM_OPENAPI_URL=... pnpm --dir packages/platform-contracts check:generated`。
- **`@zhuoyu/bim-viewer-runtime`**（`packages/bim-viewer-runtime`）：跨宿主（DataHub 等）Viewer `MessageChannel` 引导通道标准包（`./bootstrap-channel`）。Collab 前端 `collaboration-frontend/src/lib/employee-viewer-channel.mjs` 与 `.d.mts` 锁定配对线上密封 Viewer（`viewer-0.4.0-d54dde42b949209d`），受 `employee-viewer-release-input.ts` SHA-256 校验保护，在未同步升级并实测新 Viewer 版本前必须保持字节级原样。
- **`@zhuoyu/file-manager-ui`**（`packages/file-manager-ui`）：提供 `./content-safety` 扫描与内容安全状态纯逻辑；`frontend` 与 `collaboration-frontend` 均通过包名与 Vite/TSConfig 映射消费，禁止使用多级相对路径。

### 3.7 Hermes / Agent Gateway

用途：

- 只读 catalog 辅助、权限证明、后续 Evidence API 预留。

当前边界：

- Hermes 不能直连 MySQL、NAS、MinIO、Qdrant、OpenSearch。
- 当前不能把 catalog-only 元数据当成正文 evidence。
- M5 前不应宣称 Hermes 已具备正文问答。

## 4. 禁止返回字段

以下字段或内容不得返回给普通前端、Hermes 或未授权调用方：

- 真实 NAS 路径：`/Volumes`、`smb://`、`nas://`
- `storage_uri`
- bucket 名和 object key
- raw row
- SQL
- token、secret、password
- 未授权文件正文、chunk、图纸解析内容、模型解析内容

例外：

- 高权限运维接口若必须展示诊断信息，应使用脱敏值、摘要值、hash 或诊断编号，不展示原始路径和密钥。

## 5. API 变更与数据库演进维护规则

新增或修改接口时，开发 agent 必须：

1. 确认接口出现在 `/v3/api-docs`，并在 `PlatformContractOpenApiConfiguration` / `UnifiedFileContractOpenApiConfiguration` 中显式维护 record 必填、可空字段与 `$ref` 枚举（禁止退化为裸 `string`）。
2. 同步更新 `packages/platform-contracts/src/paths.ts`、`scripts/openapi-generator.ts` 与生成的 TypeScript 契约，并更新 DataHub/Collab 前端调用方。
3. 保持统一响应结构 `ApiResponse` 与 `traceId`；明确权限校验位置（如 `WorkspaceAccessService`、`FILE:VIEW`/`FILE:UPLOAD`、`SecurityPrincipalAccessor`）。
4. 保持 Flyway **只升不降**原则：任何索引或增量表结构变更必须通过 `V123+` 非破坏性增量迁移脚本（如 `V123__collab_activity_and_notification_indexes.sql` 使用 `ALGORITHM = INPLACE, LOCK = NONE`）追加，确保与线上现行 JAR（如 `4a10e8a7`）向后兼容。
5. 明确是否写审计、是否可能返回敏感字段，严禁向未授权调用方返回禁出字段。
6. 更新专项脚本、契约回归测试（含 `PlatformContractOpenApiConfigurationTest`、`UnifiedFileContractOpenApiConfigurationTest`、`packages/platform-contracts` 测试）及 `handoff/dev-agent/latest-report.md`。

主 agent 必须判断是否同步：

- `docs/12-api-contract-and-maintenance.md`
- `docs/11-current-baseline-and-next-roadmap.md`
- `docs/03-architecture-and-system-design.md`
- `docs/07-complete-delivery-prd.md`
- `handoff/main-agent/status.md`

## 6. 批次验收 API 要求

每个涉及接口的批次至少验证：

- 后端构建通过。
- 后端健康检查通过。
- OpenAPI 可访问。
- 核心接口响应包含 `traceId`。
- 权限越权请求被拒绝或不可见。
- 禁出字段扫描通过。
- 写操作有人工确认或受控条件。
- 高风险写操作有审计。

## 7. 后续 API 规划

### M3X 全项目对象化

需要继续维护：

- 覆盖率报告。
- 对象化 dry-run。
- 分批执行。
- 失败治理。
- 对象优先读取状态。

### M4 语义证据层

预计新增：

- semantic documents 查询。
- semantic chunks 查询。
- evidence hash 查询。
- evidence extraction task。

这些接口必须严格区分 catalog metadata 和正文 evidence。

### M5 Hermes Evidence API

预计新增：

- evidence search。
- evidence answer context。
- Missing Evidence reason。
- permission proof。

Hermes 只能通过平台 Gateway 调用这些接口，不得直连底层系统。
