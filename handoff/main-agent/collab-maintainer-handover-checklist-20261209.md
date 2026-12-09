# 协同管理平台（Collab）维护方交接与契约协同清单

> **交接日期**：2026-12-09（Asia/Shanghai）
> **权威基线工作树**：`/Users/vc/.zhuoyu-delivery/worktrees/takeover-20261208`（分支 `work/datahub-collab-takeover-20261208`）
> **配套架构文档**：[`datahub-collab-e2e-architecture-realignment-20261209.md`](datahub-collab-e2e-architecture-realignment-20261209.md)
> **运行安全红线**：本交接基线严格隔离于 `takeover-20261208`；严禁改动主 checkout、`/Users/vc/.codex/worktrees/6119/数字化交付平台` 或 `/Users/vc/.codex/worktrees/collab-temp-formal-release-20261105/数字化交付平台`；严禁直接写入正式 MySQL / MinIO / NAS 或切换线上静态指针。

---

## 1. 权威基线与工作树同步说明

| 工作树 / 分支 | 状态与定位 | 维护方同步规则 |
| :--- | :--- | :--- |
| **`/Users/vc/.zhuoyu-delivery/worktrees/takeover-20261208`** (`work/datahub-collab-takeover-20261208`) | **唯一权威合入基线**（已包含后端 `4a10e8a7` / `V122` 对齐、Collab `0e8da5da` 对齐、`V123` 与本轮 M1–M4 前后端/共享包契约对齐） | 后续 Collab 前端、后端 `delivery-collaboration` 与共享包开发均应基于此分支切出工作树推进 |
| `/Users/vc/.codex/worktrees/collab-temp-formal-release-20261105/数字化交付平台` (`52f171e75` + 145 脏项，只读) | Collab 历史工作树（Flyway 停留在 `V109`，含未提交 `qa/paired-overlay-sender/`） | **已吸收**：除 `qa/paired-overlay-sender/` 测试夹具外，其余 145 项业务改动均已在 `aff002575` / `837fe623c` 并入权威基线。**注意排除 `collaboration-frontend/qa/paired-overlay-sender/`**，不要将其带入正式前端发布包或权威分支 |
| `/Users/vc/.codex/worktrees/6119/数字化交付平台` (`0920616f9`，只读) | 2026-12-08 归档快照（Flyway 停留在 `V118`，Collab 前端滞后 281 项改动） | 仅作历史只读对照，不再作为 Collab 合入来源 |

---

## 2. 后端模块归属与安全/事务规则矩阵

### 2.1 控制器归位与网关桥接矩阵

| 类别 | 类名与包路径 | 归属模块 | 跨模块端口 / 适配器 |
| :--- | :--- | :--- | :--- |
| **移入 `delivery-collaboration`** | `com.zhuoyu.delivery.collaboration.file.CurrentNasFileContentController` | `delivery-collaboration` | 通过 `CurrentNasFileContentGateway` → `delivery-app/.../DataHubCurrentNasFileContentGatewayAdapter` |
| **移入 `delivery-collaboration`** | `com.zhuoyu.delivery.collaboration.file.CollaborationUploadNotificationsController` | `delivery-collaboration` | 通过 `CollaborationUploadNotificationsGateway` → `delivery-app/.../CollaborationUploadNotifications` |
| **移入 `delivery-collaboration`** | `com.zhuoyu.delivery.collaboration.file.OfficeUploadController`（含 `OfficeUploadService`） | `delivery-collaboration` | 通过 `OfficeUploadGateway` → `UnifiedFileCommandGateway` |
| **移入 `delivery-collaboration`** | `com.zhuoyu.delivery.collaboration.model.CollaborationModelActivityController` | `delivery-collaboration` | 通过 `CollaborationModelActivityGateway` → `delivery-app/.../CollaborationModelActivity` |
| **新增 `delivery-collaboration`** | `com.zhuoyu.delivery.collaboration.file.CollaborationRelatedFilesController`（含 `CollaborationRelatedFilesService`） | `delivery-collaboration` | 通过 `RelatedFilesGateway` → `delivery-app/.../DataHubRelatedFilesGatewayAdapter`（读写 `V120 collab_related_files`） |
| **移入 `delivery-visualization-adapter`** | `DataHubBimLwV2ViewerController`（`viewer/`）、`DataHubBimLwPreviewShareController`、`PublicBimLwPreviewController`（`preview/`） | `delivery-visualization-adapter` | 直接同模块调用 `BimLwV2ViewerAccessService` / `BimLwPreviewShareStore`（`pom.xml` 已补充 `swagger-annotations-jakarta:2.2.22`） |
| **保留在 `delivery-app`（组合/编排）** | `DataHubFileDeliveryController`（`integration/filedelivery/`）、`BimLwV2FileSubmissionController`、`DataHubBimLwAutomationPolicyController`（`app/bimlw/`） | `delivery-app` | `DataHubFileDeliveryFacade` 双向协调 `delivery-data-steward` 与 `delivery-collaboration` 网关；`app/bimlw` 编排 Mac 单槽准入与全局策略 |

### 2.2 `@ConditionalOnProperty` 安全过滤链红线（严禁合并进 `SecurityConfig`）

以下 4 条安全配置已随控制器移入 `delivery-collaboration`，必须**保持各自的 `@ConditionalOnProperty` 与 `@Order(< 0)` 独立 `SecurityFilterChain`**，**严禁**合并到 `delivery-core` 的无条件 `SecurityConfig` 中，否则会在关闭对应特性开关时破坏安全门控或放宽权限：

| 配置类 | `@Order` | `@ConditionalOnProperty` 开关 | 保护路由范围 |
| :--- | :--- | :--- | :--- |
| `CollaborationModelActivityConfiguration` | `-3` | `delivery.collaboration.model-activity.enabled=true` | `GET /api/collaboration/projects/{projectId}/bim-lw/activity` |
| `CollaborationUploadNotificationsConfiguration` | `-3` | `delivery.collaboration.upload-notifications.enabled=true` | `GET .../files-v2/notifications`、`GET .../unread-count`、`PATCH .../{notificationId}:read` |
| `OfficeUploadConfiguration` | `-2` | `delivery.collaboration.office-upload.enabled=true` | `POST .../office-grants`、`PUT / OPTIONS /api/office-upload/v1/...`（精确 HTTPS CORS 校验） |
| `BimLwV2FileModelPreviewSecurityConfiguration` | `-1` | `delivery.bim-lw.viewer.enabled=true` | `POST :open-model-preview`、`GET /model-preview-status`、`POST :retry-model-preview`、`POST :prioritize-model-preview`、`GET .../bim-lw/dashboard`、`PATCH .../bim-lw/automation-policy` |

### 2.3 `CollaborationUploadNotifications` 同事务规则

- `backend/delivery-app/src/main/java/com/zhuoyu/delivery/integration/collaboration/uploadnotifications/CollaborationUploadNotifications.java` 中的 `recordAvailable(...)` 方法标记了 `@Transactional(propagation = Propagation.MANDATORY)`，并由 `DataHubUnifiedFileCommandGatewayAdapter` 在文件入库事务内调用。
- **维护约束**：`CollaborationUploadNotifications` 必须保持对 `delivery-app` 内 `DataHubUnifiedFileCommandGatewayAdapter` 的可见性与注入关系，确保 `COLLAB_FILE_UPLOAD_AVAILABLE` 通知与 `data_file_revisions` 入库原子提交/回滚。

---

## 3. HTTP API 与 DTO 前后契约对照表

### 3.1 新增、修复与纳入共享契约的端点

| 变更类别 | HTTP 端点与 `operationId` | 变更前 | 变更后（权威契约） |
| :--- | :--- | :--- | :--- |
| **补齐 `V120` 关联文件后端 + 契约** | `GET /api/collaboration/projects/{projectId}/files-v2/files/{fileId}/related-files` (`listCollaborationRelatedFiles`)<br>`POST .../related-files/{relatedFileId}/add` (`addCollaborationRelatedFile`)<br>`POST .../related-files/{relatedFileId}/remove` (`removeCollaborationRelatedFile`) | 前端 `FileRelationsPanel.vue` 已调用、`V120 collab_related_files` 已建表，但后端缺失控制器（恒 404/401） | 新增 `CollaborationRelatedFilesController`：返回 `RelatedFilesPage = { editable, files: RelatedFileLink[], nextCursor }`；读需 `FILE:VIEW`（`DataScope.PROJECT`），写与 `editable` 需 `INTERNAL` 成员且具备 `FILE:UPLOAD`（`DataScope.PROJECT`）；自关联返回 `400 FILE_ACCESS_CONTEXT_INVALID`；已接入 `SecurityConfig`、`UnifiedFileContractOpenApiConfiguration` 与 `@zhuoyu/platform-contracts` |
| **修复 `NAS_READ_ONLY` 守卫与前后端断链** | `GET /api/collaboration/projects/{projectId}/files-v2/files/{fileId}/nas-preview` (`previewCollaborationCurrentNasFile`)<br>`GET .../nas-download` (`downloadCollaborationCurrentNasFile`) | `UnifiedFileAccessService.java` 对 `NAS_READ_ONLY` 申请对象化票据时未拦 `412`；路由未入 `platform-contracts`；Collab 前端仅认 `OBJECT_STORED` / `NAS_ONLY`，禁用所有预览/下载 | `UnifiedFileAccessService.java:116-129` 对任意非 `OBJECT_STORED`（含 `NAS_ONLY` 与 `NAS_READ_ONLY`）统一返回 `412 FILE_NOT_OBJECTIFIED`（引导走 `/nas-preview` & `/nas-download`）；控制器归位 `delivery-collaboration` 并入契约；Collab 前端建模 `'NAS_READ_ONLY'` 仅开当前文件只读 `预览`/`下载`，保持批量/历史版本/分享/轻量化锁定 |
| **纳入活动/通知/内网上传/重试契约** | `GET .../bim-lw/activity` (`listCollaborationModelActivity`)<br>`GET .../files-v2/notifications` (`listCollaborationFileNotifications`)<br>`GET .../notifications/unread-count` (`countCollaborationUnreadFileNotifications`)<br>`PATCH .../notifications/{notificationId}:read` (`markCollaborationFileNotificationRead`)<br>`POST .../uploads/{sessionId}/office-grants` (`issueCollaborationOfficeUploadGrant`)<br>`PUT /api/office-upload/v1/projects/{projectId}/uploads/{sessionId}/entries/{ordinal}/parts/{number}` (`storeOfficeUploadPart`)<br>`POST .../revisions/{revisionId}/preview-tasks:retry` (`retryCollaborationRevisionOfficePreview`) | 前端各模块自建 Zod/类型与硬编码路径，未纳入 OpenAPI 与 `platform-contracts` | 全部冻结 `operationId` 纳入 `UnifiedFileContractOpenApiConfiguration`、`COLLABORATION_FILE_SUPPLEMENTAL_OPERATION_GATES` 与 `@zhuoyu/platform-contracts/src/paths.ts` |

### 3.2 DTO 与枚举契约收敛

| Schema / DTO | 变更前 | 变更后 |
| :--- | :--- | :--- |
| **`UnifiedFileStorageState`** | 在 Java 与 TS 中退化为裸 `string` | 显式枚举：`OBJECT_STORED \| NAS_ONLY \| NAS_READ_ONLY \| OBJECT_REPAIR_REQUIRED \| NOT_APPLICABLE`（`UnifiedFileContractOpenApiConfiguration` 绑定 `$ref`） |
| **`UnifiedFileBrowserEntry.bimPreviewReady`** | Java 已有字段但 OpenAPI/TS 缺失，Collab 前端用 `& { bimPreviewReady?: true }` 补丁 | `UnifiedFileContractOpenApiConfiguration` 与 `unified-file-contracts.ts` 显式声明可选 `bimPreviewReady?: boolean \| null` |
| **`ProjectBimLwDashboard.executionCapability`** | Collab 前端手写 `& { executionCapability?: unknown }` | `BimLwDtos.java` 新增 `ProjectBimLwExecutionCapability(route, availability, maxConcurrent)` 并作为 `ProjectBimLwDashboard` 第 9 组件（`@JsonInclude(NON_NULL)`，保留 5 参/8 参构造器重载）；同步入 OpenAPI 与 `bim-lw-viewer-contracts.ts` |
| **`paths.ts` 补充路径构造器** | 需手工拼接 URL | `collaborationBimLwActivityPath`、`collaborationFileNotificationsPath`、`collaborationFileNotificationsUnreadCountPath`、`collaborationFileNotificationReadPath`、`collaborationOfficeUploadGrantPath`、`officeUploadPartPath`、`collaborationCurrentNasPreviewPath`、`collaborationCurrentNasDownloadPath`、`collaborationRevisionOfficePreviewRetryPath`、`collaborationRelatedFilesPath`、`collaborationRelatedFileActionPath` |

### 3.3 `LEGACY_V1_DEPRECATED` 遗留端点清退边界

以下 4 处 v1 路由**当前保留运行态向后兼容**，但已在源码 Javadoc、OpenAPI `@Operation(deprecated = true)` 与 `@Deprecated` 显式标记为 `LEGACY_V1_DEPRECATED`——**禁止任何新功能或新调用方新增依赖**，供后续排期下线：

1. `CollaborationFileController`：`/api/collaboration/projects/{projectId}/files`
2. `AssetContentController`：`/api/collaboration/projects/{projectId}/files/{fileId}/preview-tickets`、`/download-tickets`、`/versions/{revisionId}/preview-tickets`、`/versions/{revisionId}/download-tickets`（替代路径：`files-v2` 对应票据端点或 `/nas-preview`、`/nas-download`）
3. `CollaborationController.createViewerSession`：`POST /api/collaboration/projects/{projectId}/viewer-sessions`（替代路径：`bim-lw` `viewer-launches` → `viewer-launches:exchange`）
4. `CollaborationModelController`：`/api/collaboration/projects/{projectId}/models*`（替代路径：`bim-lw` 模型清单与预览端点）

---

## 4. 增量数据库迁移 `V123` 与回退兼容性

- **迁移脚本**：`backend/delivery-app/src/main/resources/db/migration/V123__collab_activity_and_notification_indexes.sql`
- **变更内容**（纯增量覆盖索引，非破坏性）：
  1. `core_notifications`：`ADD INDEX idx_core_notifications_collab_project (recipient_user_id, notification_type, source_ref_type, source_ref_id, deleted, active, read_at, created_at) ALGORITHM = INPLACE, LOCK = NONE`（支撑 `CollaborationUploadNotifications` 高频列表与未读计数）。
  2. `visualization_bim_lw_jobs`：`ADD INDEX idx_bim_lw_job_collab_activity (project_id, requested_by_user_id, priority_class, request_origin, status, updated_at) ALGORITHM = INPLACE, LOCK = NONE`（支撑 `/bim-lw/activity` 8–25s 轮询）。
  3. 会话级 `lock_wait_timeout = 15` 并恢复原值。
- **回退兼容性**：严格遵守 Flyway **只升不降**原则；未改变任何表列与实体映射，执行 `V123` 后线上旧版 `4a10e8a7` JAR 仍可零风险并存或冷回退。

---

## 5. 共享包消费规范与密封通道校验

| 共享包 | 消费与构建规则 |
| :--- | :--- |
| **`@zhuoyu/platform-contracts`** | `collaboration-frontend` 与 `frontend` 禁止手写类型或硬编码已契约化 URL；统一从 `@zhuoyu/platform-contracts` 导入类型与 `*Path(...)` 函数。`collaboration-frontend/tsconfig.json` 与 `vite.config.ts` 已配置 `@zhuoyu/platform-contracts` 映射至 `../packages/platform-contracts/src/index.ts`。新增/变更后端 OpenAPI 端点时须同步更新 `PlatformContractOpenApiConfiguration` / `UnifiedFileContractOpenApiConfiguration`、`openapi-generator.ts`、`src/paths.ts` 与生成文件。 |
| **`@zhuoyu/file-manager-ui`** | 包根目录已补充 `package.json`（导出 `./content-safety` -> `./src/content-safety.ts`）。`collaboration-frontend` 与 `frontend` 均已在 `package.json`、`vite.config.ts`（`resolve.alias`）和 `tsconfig*.json`（`paths`）声明 `@zhuoyu/file-manager-ui/content-safety`，严禁再使用多级相对路径导入。包内测试脚本使用仓库本地 `../../frontend/node_modules/.bin/tsx`，禁止联网 `npx`。 |
| **`@zhuoyu/bim-viewer-runtime`** | DataHub 端与通用宿主统一通过 `@zhuoyu/bim-viewer-runtime/bootstrap-channel` 通信。**Collab 密封规则**：`collaboration-frontend/src/lib/employee-viewer-channel.mjs`（SHA-256 `42e8761fe73ce98c5900c708c855d964c5ee331a0282c75550bc4e6e3cb8f462`）与 `.d.mts` 锁定配对线上 `viewer-0.4.0-d54dde42b949209d`，由 `employee-viewer-release-input.ts` 与 `employee-viewer-release.test.ts` 校验，**任何改造均不得改写该文件字节哈希**，只有同步替换并实测新 Viewer 版本时才可另行升级配对清单。 |

---

## 6. 维护方交接核验清单

### 6.1 仓内离线门禁核验（在 `takeover-20261208` 执行，不触碰正式库/MinIO/NAS）

- [ ] **目录隔离核验**：确认主 checkout `/Users/vc/Documents/数字化交付平台`、`6119` 与 `collab-temp-formal-release-20261105` 零新增改动，未执行 `git push`。
- [ ] **契约包校验**：`cd packages/platform-contracts && pnpm typecheck && pnpm test` 全绿（0 失败）。
- [ ] **Viewer 运行时校验**：`cd packages/bim-viewer-runtime && pnpm test` 全绿（含 `fakeWindow` `parent`/`event.source` 与扩展能力/一致性测试）。
- [ ] **文件安全 UI 包校验**：`cd packages/file-manager-ui && pnpm test`（或使用 `./frontend/node_modules/.bin/tsx` 运行 `content-safety.test.ts` 与 `file-scan-indicator.test.mjs`）全绿。
- [ ] **Collab 前端校验**：`cd collaboration-frontend && pnpm typecheck && pnpm test && pnpm build:formal && pnpm check:entry` 全绿（`/launch` 首屏 JS 预算与 `employee-viewer-channel.mjs` SHA-256 校验通过）。
- [ ] **DataHub 前端校验**：`cd frontend && pnpm typecheck && pnpm test && pnpm build` 全绿。
- [ ] **后端全模块校验**：`cd backend && ./mvnw -pl delivery-app -am test`（Temurin JDK 21）10 模块全部 `BUILD SUCCESS`、0 失败、0 错误。

### 6.2 后续隔离环境与正式灰度前必核项（未获批准前禁止操作线上）

- [ ] **OpenAPI 生成一致校验**：在隔离后端实例启动后，执行 `PLATFORM_OPENAPI_URL=... pnpm --dir packages/platform-contracts check:generated` 验证运行期 `/v3/api-docs` 与仓库内生成契约 100% 一致（含所有 `LEGACY_V1_DEPRECATED` 标记与新增 `operationId`）。
- [ ] **`V123` 迁移隔离预演**：在隔离 MySQL 实例验证 `V123__collab_activity_and_notification_indexes.sql` 执行与 `flyway_schema_history` 记录，并验证回退旧版 `4a10e8a7` JAR 可无损启动与查询。
- [ ] **`NAS_READ_ONLY` 与关联文件隔离验收**：用普通项目成员会话验证 `NAS_READ_ONLY` 文件仅展示“NAS 只读（未对象化）”且 `/nas-preview`、`/nas-download` 可用，申请对象化票据返回 `412 FILE_NOT_OBJECTIFIED`；验证 `related-files` 添加/查询/移除及无 `FILE:UPLOAD` 权限成员只读 `editable = false`。
- [ ] **独立开关与端到端回归**：确认发布配置中 `delivery.collaboration.model-activity.enabled`、`delivery.collaboration.upload-notifications.enabled`、`delivery.collaboration.office-upload.enabled`、`delivery.bim-lw.viewer.enabled` 显式对齐预期值；`files-lan.zhuoyusmart.top` 与 `viewer-0.4.0-d54dde42b949209d` 走员工隔离浏览器验收。
