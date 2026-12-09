# DataHub × Collab 端到端边界梳理与架构对齐方案

> **日期**：2026-12-09（Asia/Shanghai）
> **权威工作树**：`/Users/vc/.zhuoyu-delivery/worktrees/takeover-20261208`（分支 `work/datahub-collab-takeover-20261208`，基于提交 `837fe623c` 并落地 M1–M4 重构）
> **只读对照工作树（未改动）**：
> - `/Users/vc/.codex/worktrees/6119/数字化交付平台`（`codex/datahub-transfer-20261208@0920616f9`，干净）
> - `/Users/vc/.codex/worktrees/collab-temp-formal-release-20261105/数字化交付平台`（`codex/collab-temp-formal-release-20261105@52f171e75` + 145 项未提交修改）
> - `/Users/vc/Documents/数字化交付平台`（主 checkout `main@091b03d7b`，禁止修改）

---

## 1. 背景与本次对齐目标

DataHub 与 Collab 属于同一 Git 仓库、同一模块化单体后端（`backend/delivery-app` 组装 9 个 `delivery-*` 模块）与同一套 MySQL / MinIO / NAS 基础设施的两个工作界面：DataHub 面向项目主数据、授权与存储治理；Collab 面向项目成员协作、文件版本工作区、通知与模型轻量化预览。

此前在阶段 0.1（提交 `a41d15f8d` / `3b394586a`，后端对齐线上 `4a10e8a7` / `V122`）与阶段 0.2（提交 `aff002575` / `837fe623c`，`collaboration-frontend` 与共享包对齐线上 `0e8da5da`）完成后，三方基线虽已收口到统一工作树，但仓内仍存在**跨模块控制器泄漏、前端绕过 `@zhuoyu/platform-contracts`、`@zhuoyu/bim-viewer-runtime` 协议分叉、`packages/file-manager-ui` 缺少包定义、`NAS_READ_ONLY` 前后端断链、以及 `V120 collab_related_files` 缺少控制器**等端到端边界问题。

本文档基于 `takeover-20261208` 源码及对 `6119`、`collab-temp-formal-release-20261105` 的只读对照，完整记录模块职责矩阵、五大核心域流程收敛、以及已在 `takeover-20261208` 落地的契约与模块对齐重构。

---

## 2. 三方工作树基线与源码差异对照

> 以下对照事实均取自三方工作树的只读 Git 状态、目录与源码核对。

| 对比维度 | `takeover-20261208`（权威基线，含 M1–M4） | `6119`（只读，`0920616f9`） | `collab-temp-formal-release-20261105`（只读，`52f171e75` + 145 项未提交） |
| :--- | :--- | :--- | :--- |
| **Git 分支与状态** | `work/datahub-collab-takeover-20261208`（基线 `837fe623c` + 本轮 M1–M4 对齐改造） | `codex/datahub-transfer-20261208@0920616f9`（干净，0 项未提交） | `codex/collab-temp-formal-release-20261105@52f171e75`（含 145 项未提交改动） |
| **Flyway 最高迁移版本** | `V123`（`a41d15f8d` 对齐 `V119`–`V122` + 本轮新增 `V123__collab_activity_and_notification_indexes.sql`） | `V118`（`V118__office_preview_exact_artifacts.sql`，缺 `V119`–`V123`） | `V109`（`V109__asset_event_project_time_lookup_index.sql`，缺 `V110`–`V123`） |
| **后端增量特性覆盖** | 含 `CollaborationModelActivity`（`/bim-lw/activity`）、`CollaborationUploadNotifications`、`OfficeUpload`、`CurrentNasFileContent`、`CollaborationRelatedFiles`（`V120`）、Mac legacy `text/plain` IFC（`V121`）、`PinnedResumableIfcScan`（`V122`）、4 参 `expectedSourceRevisionId` | 含 `uploadnotifications/` 与 `officeupload/`；缺 `modelevents/`（`/bim-lw/activity`）、`V119`–`V122`、`MacLegacyIfcAdmission*` 与 `PinnedResumableIfcScan` | 缺 `uploadnotifications/`、`modelevents/`、`V110`–`V122` 及 4 参 `expectedSourceRevisionId`（`CollaborationFileModelPreviewController` 仍为 3 参签名） |
| **Collab 前端 (`collaboration-frontend/`)** | 已对齐线上 `0e8da5da` 能力（排除 `qa/paired-overlay-sender/` 夹具），并完成 `@zhuoyu/platform-contracts`、`@zhuoyu/file-manager-ui` 与 `NAS_READ_ONLY` 对齐 | 滞后 281 项改动（缺 `BimLwProjectDashboard`、`ProjectModelsView` 改版、overlay、流式校验、`office-upload` 迁移） | 含 `collaboration-frontend/qa/paired-overlay-sender/` 测试夹具与 145 项未提交改动；未包含本轮 `NAS_READ_ONLY` 前端修复与共享包收敛 |
| **DataHub 前端 (`frontend/`)** | 含 `nasInitialization`、`fileMaintenance`、`fileReadRepair`、`simpleProjectMembership`、`ProjectIngestion*`，并完成 `@zhuoyu/platform-contracts`、`@zhuoyu/bim-viewer-runtime` 与 `@zhuoyu/file-manager-ui` 收敛 | 与阶段 0.2 前 `takeover` 的 `frontend/` 一致 | 缺少 2026-11/12 期间 DataHub 的 `nasInitialization`、`fileMaintenance`、`fileReadRepair`、`simpleProjectMembership` 等增量 |
| **共享包 (`packages/*`)** | 联合合并 9 份契约生成文件、`paths.ts` 补齐、升级 `@zhuoyu/bim-viewer-runtime/bootstrap-channel`、补充 `packages/file-manager-ui/package.json` | 缺少 `temporary-workspace-contracts.ts`（在 `aff002575` 合并）及本轮 M1 收敛 | 缺少 `nas-initialization-contracts.ts`、`nas-copy-cleanup-contracts.ts`、`file-scan-indicator.test.mjs` 及本轮 M1 收敛 |
| **密封 Viewer 通道校验** | `collaboration-frontend/src/lib/employee-viewer-channel.mjs` 保持字节级一致（SHA-256 `42e8761fe73ce98c5900c708c855d964c5ee331a0282c75550bc4e6e3cb8f462`） | 无 `employee-viewer-channel.mjs` | 同为 SHA-256 `42e8761fe73ce98c5900c708c855d964c5ee331a0282c75550bc4e6e3cb8f462` |

---

## 3. 全平台模块职责与边界矩阵

### 3.1 后端 9 模块依赖 DAG 与职责矩阵

Maven 模块遵循严格单向有向无环依赖：`delivery-shared` ← `delivery-core` ← `delivery-data-steward` / `delivery-master-data` ← `delivery-work-center` ← `delivery-visualization-adapter` ← `delivery-collaboration` / `delivery-mobile` ← `delivery-app`。

| 模块 | 核心职责 | 权威 HTTP 路由前缀 / 代表控制器 | 对外 Port / 跨模块边界 |
| :--- | :--- | :--- | :--- |
| **`delivery-shared`** | 跨模块契约 DTO、统一响应封装 `ApiResponse`、全局异常处理、只读端口接口（如 `CurrentNasFileReadPort`） | `shared/exception/GlobalExceptionHandler` | 仅定义不可变 DTO（`BimLwDtos`、`UnifiedFileDtos` 等）与共享异常，不持有数据库或 Spring Security 状态 |
| **`delivery-core`** | 认证、WebSession、用户/组织/角色模板、项目主数据与成员授权单一事实源、`core_notifications` 全局通知、审计日志 | `/api/core/**`：`AuthController`、`CurrentUserController`、`EmployeeManagementController`、`ProjectRoleTemplateController`、`AuthorizationAdministrationController`、`AuthorizationChangeController`、`OrganizationAuthorizationController`、`NotificationController`、`AuditLogController` | `SecurityConfig`（主过滤链）；项目与成员授权变化实时同步并吊销失权会话，禁止下游复制第二套项目/人员权限 |
| **`delivery-master-data`** | 工程部位树、节点类型、交付物定义/类型/属性、目录模板、标准状态、项目初始化 | `/api/master-data/**`：`SectionNodeController`、`NodeTypeController`、`DeliverableDefinitionController`、`DeliverableTypeController`、`DeliverableAttributeController`、`DirectoryTemplateController`、`StandardStatusController`、`ProjectInitializationController` | 向 `delivery-work-center` 与 `delivery-visualization-adapter` 提供标准工程树与交付物模型 |
| **`delivery-data-steward`** | 项目资产台账、NAS 初始化/接管/清理、分片上传、存储对象化与一致性修复、公开文件分享、Agent/Hermes 只读视图、系统通知刷新 | `/api/data-steward/**`、`AgentGatewayController`、`HermesDataStewardGatewayController`、`ResumableUploadController`、`ControlledNasController`、`FileResourceController`、`CatalogController`、`StorageMigrationController`、`NasInitializationController`、`NasProjectIntakeController`、`NasCopyCleanupController`、`SameContentReadRepairController`、`DataStewardNotificationController`、`/api/public/file-shares/**`（`PublicFileShareController`） | `data_file_resources` / `data_file_revisions` 台账权威拥有者；NAS 源文件只读约束；向 `delivery-app` 桥接层提供底层存储与上传能力 |
| **`delivery-work-center`** | 交付单/交付包、文档与图纸交付绑定、整改任务、报表、工作台概览、Agent 治理 | `/api/work-center/**`：`DeliveryController`、`HomeOverviewController`、`RectificationController`、`ReportController`、`AgentGovernanceController` | 消费 `delivery-master-data` 与 `delivery-data-steward` 读模型 |
| **`delivery-visualization-adapter`** | 轻量化作业账本、远端/Mac Worker 控制面与传输网关、Viewer 短会话访问服务（`BimLwV2ViewerAccessService`）、DataHub 与公开模型预览/分享控制器 | `/api/visualization/**`、`/api/visualization-adapter/**`、`BimWorkerRemoteControlController`、`BimWorkerRemoteGatewayController`、`ModelShareController`、`PublicModelShareController`；**本轮收归**：`DataHubBimLwV2ViewerController`（`/api/data-steward/projects/{projectId}/bim-lw/**`）、`DataHubBimLwPreviewShareController`、以及 `PublicBimLwPreviewController`（`/api/public/bim-lw/model-preview/**`） | 依靠 `pom.xml` 新增 `io.swagger.core.v3:swagger-annotations-jakarta:2.2.22` 注解化；通过 `BimLwV2ViewerAccessService` 与 `JdbcBimLwV2ViewerStore` 统一维护短会话安全与模型/版本校验 |
| **`delivery-collaboration`** | **全部 `/api/collaboration/**` 与 Collab 专用 `/api/office-upload/v1/**` HTTP 控制器的唯一归属模块**；工作区会话/Cookie/CSRF/Origin 校验、统一文件浏览器、项目文件通知、NAS 只读读取、关联文件、模型预览与活动投影 | `CollaborationPortalController`、`ProjectTeamController`、`WebInvitationController`、`TemporaryWorkspaceController`、`UnifiedFileQueryController`、`UnifiedFileCommandController`、`UnifiedFileAccessController`、`UnifiedFileThumbnailAccessController`、`CollaborationFileDeliveryController`、`CollaborationFileModelPreviewController`、`CollaborationBimLwV2ViewerController`、`CollaborationBimLwPreviewShareController`、**本轮移入/新增**：`CurrentNasFileContentController`、`CollaborationUploadNotificationsController`、`OfficeUploadController`、`CollaborationModelActivityController`、`CollaborationRelatedFilesController`；并显式标记 4 处 `LEGACY_V1_DEPRECATED` 遗留路由 | 下游能力严格通过 Gateway 接口抽象（`CurrentNasFileContentGateway`、`CollaborationUploadNotificationsGateway`、`OfficeUploadGateway`、`CollaborationModelActivityGateway`、`RelatedFilesGateway` 等）；4 条 `@ConditionalOnProperty` `@Order(< 0)` 安全链与控制开关保留独立门控，不并入 `SecurityConfig`。<br>*注*：`CollaborationController` 与 `DataHubMessagingController` 仍各自保留历史既定 `/api/core/projects/{projectId}/collaboration-launch-tickets` 与 `/api/core/collaboration/messages/*` 入口以保持线上兼容。 |
| **`delivery-mobile`** | 微信小程序认证/注册、移动端项目/文件/轻量化预览、移动消息与上传 | `/api/mobile/v1/**`：`MobileAuthController`、`MobileProjectController`、`MobileUnifiedFileQueryController`、`MobileUnifiedFileAccessController`、`MobileUnifiedFileThumbnailAccessController`、`MobileFileDeliveryController`、`MobileBimLwV2ViewerController`、`MobileBimLwPreviewShareController`、`MobileMessagingController`、`MobileUploadController` | 与 DataHub / Collab 共享 `BimLwV2ViewerAccessService` 与 `UnifiedFileDtos` 契约 |
| **`delivery-app`** | 模块化单体组装壳、跨模块 Gateway Adapter 实现、Mac 单槽 Worker 调度与准入事务、Flyway 迁移、OpenAPI Customizer | 仅保留 3 个编排/跨模块组合控制器：`DataHubFileDeliveryController`（组合 `DataHubFileDeliveryFacade` 与 `delivery-collaboration` 网关）、`BimLwV2FileSubmissionController`、`DataHubBimLwAutomationPolicyController`；其余适配器：`DataHubCurrentNasFileContentGatewayAdapter`、`DataHubRelatedFilesGatewayAdapter`、`CollaborationModelActivity`、`CollaborationUploadNotifications` | 负责 `PlatformContractOpenApiConfiguration`、`UnifiedFileContractOpenApiConfiguration` 及 Flyway `V1`–`V123`；不再承载面向 `/api/collaboration/**` 或 `/api/public/bim-lw/**` 或 `/api/data-steward/.../bim-lw/**` 的 HTTP Controller |

### 3.2 前端、共享包与 Viewer 宿主边界矩阵

| 组件 / 包 | 职责边界 | 本轮收敛规则与现状依据 |
| :--- | :--- | :--- |
| **`packages/platform-contracts`** | 平台唯一 HTTP 路径与 DTO TypeScript 契约源（9 份 `src/generated/*.ts` + `src/paths.ts`） | 补齐 11 个 Collab 补充路径构造器及 `collaborationBimLwActivityPath`；补齐 `UnifiedFileStorageState`（含 `'NOT_APPLICABLE'`）、`UnifiedFileBrowserEntry.bimPreviewReady`、`ProjectBimLwExecutionCapability` 及通知/内网上传/模型活动/关联文件 DTO；`openapi-generator.ts` 与 `check-generated.ts`/`generate.ts` 同步增加 `COLLABORATION_FILE_SUPPLEMENTAL_OPERATION_GATES` 门禁 |
| **`packages/bim-viewer-runtime`** | 跨宿主（DataHub / Mobile / 通用宿主）Viewer `MessageChannel` 引导通道与核心渲染运行时 | 将 `employee-viewer-channel.mjs` 验证过的能力（`allowedActions`、`fragmentSizeBytes`、`fragmentSha256`、`properties`、`propertiesSizeBytes`、`metadata`、`propertyRecordProof`、`modelSources` 叠图、`AbortSignal`、`canOmitDirectory`、`parent` + `event.source` 严格源校验）上收至 `src/viewer-bootstrap-channel.mjs` 与 `.d.ts`，同时向后兼容 DataHub 默认 3 槽校验 |
| **`packages/file-manager-ui`** | 跨前端共用的文件扫描与内容安全状态纯逻辑包 | 新增 `packages/file-manager-ui/package.json`（导出 `./content-safety` -> `./src/content-safety.ts`）；更新 `file-scan-indicator.test.mjs` 同时支持 `@zhuoyu/file-manager-ui/content-safety` 与相对路径解析；消除脆弱多级相对路径 |
| **`frontend/`（DataHub 前端）** | 项目主数据、成员授权、NAS 初始化/清理、对象化治理、公开文件分享与 DataHub 端 Viewer | 消除 `dataSteward.ts`、`nasInitialization.ts`、`publicFileDelivery.ts` 中的重复类型与手写 URL，改为复用 `@zhuoyu/platform-contracts`；`FileScanIndicator.vue` 改用 `@zhuoyu/file-manager-ui/content-safety`（同步配置 `vite.config.ts` alias 与 `tsconfig.app.json` paths）；`bimLwV2Viewer.ts` 与 `BimLwV2Viewer.vue` 升级使用 `buildDataHubBimLwViewerBootstrap` 并在省略 `allowedActions` 时保留默认 3 槽强制校验 |
| **`collaboration-frontend/`（Collab 前端）** | 单项目工作区、文件浏览器、版本与关联文件、内网高速上传、通知/活动菜单与 Collab 端 Viewer | 全面切换 `assets.ts`、`models.ts`、`ifc-activity.ts`、`file-notifications.ts`、`office-upload.ts`、`unified-file-browser-read-port.ts`、`unified-file-command-port.ts`、`FileRelationsPanel.vue` 至 `@zhuoyu/platform-contracts`；`FileScanIndicator.vue` 改用 `@zhuoyu/file-manager-ui/content-safety`；修复 `NAS_READ_ONLY` 只读预览/下载能力 |
| **Viewer 宿主与密封通道** | 独立跨域 Viewer 静态宿主（线上员工已验证版本 `viewer-0.4.0-d54dde42b949209d`） | **密封规则**：`collaboration-frontend/src/lib/employee-viewer-channel.mjs` 字节 SHA-256（`42e8761fe73ce98c5900c708c855d964c5ee331a0282c75550bc4e6e3cb8f462`）受 `employee-viewer-release-input.ts` 与 `employee-viewer-release.test.ts` 锁定，与线上 `viewer-0.4.0-d54dde42b949209d` 实时配对，**保持字节级原样不变**，不改为 re-export stub |

---

## 4. 五大核心域流转与所有权收敛

### 4.1 域一：项目与成员权限

- **单一事实源**：`delivery-core` 维护用户、项目及角色模板；`delivery-collaboration` 通过 `WorkspaceAccessService` 与 `ProjectRoleRepository`（`ProjectAccessApplicationService` + `ProjectTeamReconciliationService`）实施按项目隔离的工作区访问控制。
- **权限矩阵收口**：
  - 项目只读进入与文件浏览：`FILE:VIEW`（`DataScope.PROJECT`）；
  - 目录创建、文件上传、改名/移动/删除与关联文件编辑：`FILE:UPLOAD`（`DataScope.PROJECT` 且必须为 `MemberType.INTERNAL` 活跃成员）；
  - 模型轻量化提交/重试/置顶：`BIM` 对应预览权限与项目准入资格。
- **遗留隔离**：`CollaborationController.createViewerSession`（`/api/collaboration/projects/{projectId}/viewer-sessions`）仅保留运行态兼容并标记 `LEGACY_V1_DEPRECATED`，禁止新调用方接入。

### 4.2 域二：文件 / NAS / MinIO 与办公室 LAN 上传

```mermaid
flowchart LR
  U[Collab 文件操作] --> S{storageState}
  S -->|OBJECT_STORED| OBJ[UnifiedFileAccessController / Service<br/>MinIO 对象副本受控票据 + Range + 批量 + 历史版本]
  S -->|NAS_READ_ONLY| NAS[CurrentNasFileContentController<br/>仅当前文件 /nas-preview & /nas-download 只读流/Office快照]
  S -->|NAS_ONLY / OBJECT_REPAIR_REQUIRED / NOT_APPLICABLE| DENY[412 FILE_NOT_OBJECTIFIED / 412 FILE_OBJECT_REPAIR_REQUIRED / 禁用操作]
  UP[上传会话] --> LAN{办公室 LAN 探测}
  LAN -->|可用| GRANT[POST .../office-grants<br/>PUT /api/office-upload/v1/... + X-Zhuoyu-Upload-Grant]
  LAN -->|回退| PUB[PUT .../files-v2/uploads/.../parts/...]
  GRANT --> FIN[服务端校验 + 写入 data_file_revisions]
  PUB --> FIN
```

1. **`NAS_READ_ONLY` 端到端闭环修复**：
   - **后端守卫修复**：`UnifiedFileAccessService.java:116-129` 修正为：当 `storageState` 为 `OBJECT_REPAIR_REQUIRED` 时抛出 `412 FILE_OBJECT_REPAIR_REQUIRED`；当 `storageState` 为**任意非 `OBJECT_STORED`**（含 `NAS_ONLY` 与 `NAS_READ_ONLY`）时，统一在对象化 `preview-tickets`/`download-tickets` 链路抛出 `412 FILE_NOT_OBJECTIFIED`（不再漏判为 `404`）。`MobileUnifiedFileAccessService` 同步保持语义一致。
   - **控制器归位与契约入库**：`CurrentNasFileContentController`（`previewCollaborationCurrentNasFile`、`downloadCollaborationCurrentNasFile`）从 `delivery-app` 移入 `delivery-collaboration/file/`，通过 `CurrentNasFileContentGateway`（`DataHubCurrentNasFileContentGatewayAdapter`）调用 `CurrentNasFileReadPort` 与 `OfficePreviewService`，并保留并发槽 `Semaphore(4)` 与周期权限复核。
   - **前端三态建模**：`collaboration-frontend/src/components/files/file-browser-resource.ts` 将 `FileBrowserAvailability` 明确建模为 `'AVAILABLE' | 'NAS_READ_ONLY' | 'UNAVAILABLE'`。仅 `OBJECT_STORED` 为 `'AVAILABLE'`（开放批量选择 `selectableActions`、历史版本 `FileVersionTimeline`、移动/复制/删除、分享与 BIM 轻量化）；`NAS_READ_ONLY` 仅通过 `fileBrowserReadOnlyNasActions` 放开当前文件只读 `预览`（`/nas-preview`）与 `下载`（`/nas-download`），界面明确展示 `"NAS 只读（未对象化）"`。
2. **办公室 LAN 上传收敛**：
   - `OfficeUploadController`、`OfficeUploadService` 与 `@Order(-2)` `OfficeUploadConfiguration`（受 `delivery.collaboration.office-upload.enabled` 门控）移入 `delivery-collaboration/file/`，通过 `OfficeUploadGateway` 桥接至 `UnifiedFileCommandGateway`。
   - 前端 `office-upload.ts` 改用 `collaborationOfficeUploadGrantPath` 与 `officeUploadPartPath` 及 `OfficeUploadGrant` 类型。
3. **`V120 collab_related_files` 断链补齐**：
   - `delivery-collaboration/file/` 新增 `CollaborationRelatedFilesController`、`CollaborationRelatedFilesService` 与 `RelatedFilesGateway`，并在 `delivery-app` 新增 `DataHubRelatedFilesGatewayAdapter` 读写 `collab_related_files` 与 `data_file_resources`。
   - 实现 `GET .../related-files`（默认每页 20、上限 50、不透明 keyset cursor）、`POST .../related-files/{relatedFileId}/add`、`POST .../related-files/{relatedFileId}/remove`；拒绝自关联（`400 FILE_ACCESS_CONTEXT_INVALID`），按 `min(id), max(id)` 无向去重写入，校验 `FILE:VIEW` / `FILE:UPLOAD` + `INTERNAL` 成员身份。
4. **跨模块组合保留**：`DataHubFileDeliveryController`（依赖 `DataHubFileDeliveryFacade` 双向协调 `delivery-data-steward` 与 `delivery-collaboration` 网关）显式保留在 `delivery-app/integration/filedelivery/`。

### 4.3 域三：轻量化 / Mac 单槽 Worker 与 `/bim-lw/activity`

- **控制面与活动投影收敛**：
  - `CollaborationFileModelPreviewController` 保持 4 参数（接收 `expectedSourceRevisionId`）在 `delivery-collaboration/file/`，其安全配置 `BimLwV2FileModelPreviewSecurityConfiguration`（`@Order(-1)`，受 `delivery.bim-lw.viewer.enabled=true` 门控）由 `delivery-app` 移入 `delivery-collaboration/file/`。
  - `CollaborationModelActivityController`（`listCollaborationModelActivity`）及 `@Order(-3)` `CollaborationModelActivityConfiguration`（受 `delivery.collaboration.model-activity.enabled=true` 门控）由 `delivery-app` 移入 `delivery-collaboration/model/`，通过 `CollaborationModelActivityGateway` 调用 `delivery-app` 的只读作业投影实现 `CollaborationModelActivity`。
  - `BimLwV2FileSubmissionController` 与 `DataHubBimLwAutomationPolicyController` 保留在 `delivery-app/app/bimlw/`，统筹 Mac 单槽准入事务（`BimLwMacSingleClaimCoordinator`、`MacLegacyIfcAdmission*`、`PinnedResumableIfcScan`）与全局自动化策略。
- **DTO 与索引补齐**：
  - `BimLwDtos.ProjectBimLwDashboard` 新增可选第 9 组件 `ProjectBimLwExecutionCapability executionCapability`（`@JsonInclude(NON_NULL)`，保留 5 参/8 参构造器重载向后兼容），前端 `bim-lw-dashboard.ts` 移除 `& { executionCapability?: unknown }` 本地扩展。
  - 新增 `V123__collab_activity_and_notification_indexes.sql`，为 `visualization_bim_lw_jobs` 添加 `idx_bim_lw_job_collab_activity (project_id, requested_by_user_id, priority_class, request_origin, status, updated_at)` 覆盖 `/bim-lw/activity` 高频轮询。

### 4.4 域四：通知体系

平台严格区分三类通知/活动语义，不混合存储：
1. **全局用户通知（`delivery-core`）**：`NotificationController`（`/api/core/notifications*`）读写 `core_notifications` 全局视图。
2. **Collab 项目文件上传通知（`delivery-collaboration` + `delivery-app`）**：
   - `CollaborationUploadNotificationsController`（`listCollaborationFileNotifications`、`countCollaborationUnreadFileNotifications`、`markCollaborationFileNotificationRead`）与 `@Order(-3)` `CollaborationUploadNotificationsConfiguration`（受 `delivery.collaboration.upload-notifications.enabled=true` 门控）移入 `delivery-collaboration/file/`，通过 `CollaborationUploadNotificationsGateway` 读取通知。
   - **关键事务红线**：实现类 `CollaborationUploadNotifications` 保留在 `delivery-app/integration/collaboration/uploadnotifications/` 并对 `DataHubUnifiedFileCommandGatewayAdapter` 保持同模块可见性，其 `recordAvailable` 方法保留 `@Transactional(propagation = Propagation.MANDATORY)`，确保 `COLLAB_FILE_UPLOAD_AVAILABLE` 通知与上传入库事务同提交/同回滚。
   - `V123` 为 `core_notifications` 新增 `idx_core_notifications_collab_project (recipient_user_id, notification_type, source_ref_type, source_ref_id, deleted, active, read_at, created_at)`。
3. **轻量化活动投影（`/bim-lw/activity`）**：只读投影 `visualization_bim_lw_jobs` 状态，不写入 `core_notifications`。

### 4.5 域五：Viewer 宿主与短会话契约

- **后端统一归位**：`DataHubBimLwV2ViewerController`、`DataHubBimLwPreviewShareController`、`PublicBimLwPreviewController` 从 `delivery-app/integration/bimlw/` 移入 `delivery-visualization-adapter`（`visualization/bimlw/viewer/` 与 `visualization/bimlw/preview/`），与 `BimLwV2ViewerAccessService`、`JdbcBimLwV2ViewerStore`、`BimLwPreviewShareStore` 处于同一模块。三端（DataHub / Collab / Mobile）统一执行 `launch -> exchange -> catalog -> artifact` 短会话协议，并通过 `X-Zhuoyu-BIM-Viewer-Session` 传递短会话句柄。
- **前端协议对齐与密封保护**：
  - `@zhuoyu/bim-viewer-runtime/bootstrap-channel` 升级为完整能力超集（含 `allowedActions`、`fragmentSizeBytes`、`fragmentSha256`、`properties`、`propertiesSizeBytes`、`metadata`、`propertyRecordProof`、`modelSources`、`AbortSignal`、`canOmitDirectory`、`parent` + `event.source` 校验）。
  - DataHub `frontend/src/modules/visualization/api/bimLwV2Viewer.ts` 与 `BimLwV2Viewer.vue` 收敛至 `buildDataHubBimLwViewerBootstrap` 与 `BIM_LW_VIEWER_ACTIONS`：省略 `allowedActions` 时保持默认 3 槽强制校验（`FRAGMENTS_MODEL` + `COMPONENT_INDEX` + `RELATIONS`）；显式传递 `allowedActions` 时按 `VIEW_MODEL` / `VIEW_COMPONENT_LIST` / `VIEW_COMPONENT_PROPERTIES` 精准校验并透传可选 `properties` 与 `metadata`。
  - Collab 密封通道 `collaboration-frontend/src/lib/employee-viewer-channel.mjs` 与 `.d.mts` **字节级保持不变**，维持线上 `viewer-0.4.0-d54dde42b949209d` 校验指纹。

---

## 5. `takeover-20261208` 落地改动前后全景清单

### 5.1 共享契约与公共包（M1）

| 文件路径 | 改动前 | 改动后 |
| :--- | :--- | :--- |
| `packages/platform-contracts/src/paths.ts` | 缺失 Collab 活动、文件通知、内网上传、NAS 读取、Office 重试与关联文件共 12 个路径构造器与 operation 映射 | 补齐 `COLLABORATION_FILE_SUPPLEMENTAL_OPERATIONS`、`collaborationBimLwActivityPath` 及全部 11 个补充路径函数 |
| `packages/platform-contracts/scripts/openapi-generator.ts`, `generate.ts`, `check-generated.ts` | 未校验补充端点与新增 DTO schema | 纳入 `COLLABORATION_FILE_SUPPLEMENTAL_OPERATION_GATES`、活动/通知/内网上传/关联文件/executionCapability schema 及 `UnifiedFileStorageState` 枚举检查 |
| `packages/platform-contracts/src/generated/unified-file-contracts.ts` | `storageState` 为裸 `string`；缺 `bimPreviewReady`；缺通知/内网上传/关联文件类型 | 绑定 `UnifiedFileStorageState`（含 `NOT_APPLICABLE`）、`bimPreviewReady?: boolean \| null`、`CollaborationFileNotification*`、`OfficeUploadGrant`、`RelatedFileLink`、`RelatedFilesPage` |
| `packages/platform-contracts/src/generated/bim-lw-viewer-contracts.ts` | 缺 `ProjectBimLwExecutionCapability` 与 `/bim-lw/activity` 类型 | 新增 `ProjectBimLwExecutionCapability`、`ProjectBimLwDashboard.executionCapability`、`CollaborationModelActivity*` |
| `packages/bim-viewer-runtime/src/viewer-bootstrap-channel.mjs` & `.d.ts` | 仅支持 8 字段基础 `ViewerBootstrap` | 上收 `employee-viewer-channel.mjs` 完整协议与安全校验，兼容旧调用方 |
| `packages/file-manager-ui/package.json` & `src/file-scan-indicator.test.mjs` | 无 `package.json`，仅支持相对路径引用 | 新增 `@zhuoyu/file-manager-ui` 包导出 `./content-safety` 与离线 test 脚本，测试兼容包名解析 |

### 5.2 后端模块收敛、接口补齐与 `V123`（M2）

| 文件路径 | 变更动作 | 说明 |
| :--- | :--- | :--- |
| `backend/delivery-visualization-adapter/pom.xml` | 修改 | 新增 `io.swagger.core.v3:swagger-annotations-jakarta:2.2.22` |
| `backend/delivery-visualization-adapter/.../DataHubBimLwV2ViewerController.java`, `DataHubBimLwPreviewShareController.java`, `PublicBimLwPreviewController.java` (+ 测试 `PublicBimLwPreviewControllerTest.java`) | 由 `delivery-app/integration/bimlw/` 移入 | 收归 DataHub 与 Public BIM-LW Viewer 控制器；同步更新 `delivery-app/.../BimLwV2ViewerRouteContractTest.java` |
| `backend/delivery-collaboration/.../file/CurrentNasFileContentController.java` + `CurrentNasFileContentGateway.java` (+ 测试) | 由 `delivery-app` 移入 + 新增接口 | Collab NAS 只读预览/下载控制器归位 `delivery-collaboration`，由 `delivery-app/.../DataHubCurrentNasFileContentGatewayAdapter.java` 实现网关 |
| `backend/delivery-collaboration/.../file/CollaborationUploadNotificationsController.java` + `CollaborationUploadNotificationsConfiguration.java` + `CollaborationUploadNotificationsGateway.java` (+ 测试) | 由 `delivery-app` 移入 + 新增接口 | 保持 `@ConditionalOnProperty` + `@Order(-3)` 独立安全链；`delivery-app/.../CollaborationUploadNotifications.java` 保留 `Propagation.MANDATORY` 写端口可见性 |
| `backend/delivery-collaboration/.../file/OfficeUploadController.java` + `OfficeUploadService.java` + `OfficeUploadConfiguration.java` + `OfficeUploadGateway.java` (+ 测试) | 由 `delivery-app` 移入 + 新增接口 | 保持 `@ConditionalOnProperty` + `@Order(-2)` 独立安全链与精确 HTTPS CORS 校验 |
| `backend/delivery-collaboration/.../file/BimLwV2FileModelPreviewSecurityConfiguration.java` (+ 测试) | 由 `delivery-app/app/bimlw/` 移入 | 保持 `@ConditionalOnProperty(name = "delivery.bim-lw.viewer.enabled")` + `@Order(-1)` 独立安全链 |
| `backend/delivery-collaboration/.../model/CollaborationModelActivityController.java` + `CollaborationModelActivityConfiguration.java` + `CollaborationModelActivityGateway.java` (+ 测试) | 由 `delivery-app` 移入 + 新增接口 | 保持 `@ConditionalOnProperty` + `@Order(-3)` 独立安全链；`delivery-app/.../CollaborationModelActivity.java` 实现网关 |
| `backend/delivery-collaboration/.../file/CollaborationRelatedFilesController.java` + `CollaborationRelatedFilesService.java` + `RelatedFilesGateway.java` + `delivery-app/.../DataHubRelatedFilesGatewayAdapter.java` (+ 测试) | 新增 | 补齐 `V120 collab_related_files` 前后端断链；同步更新 `delivery-core/.../SecurityConfig.java` |
| `backend/delivery-collaboration/.../file/UnifiedFileAccessService.java` & `delivery-mobile/.../MobileUnifiedFileAccessService.java` | 修改 | 修正 `storageState != OBJECT_STORED`（含 `NAS_READ_ONLY`）统一返回 `412 FILE_NOT_OBJECTIFIED` |
| `backend/delivery-collaboration/.../file/CollaborationFileController.java`, `AssetContentController.java`, `CollaborationController.java`, `CollaborationModelController.java` | 修改 | 添加 `@Deprecated`、`@Operation(deprecated = true)` 与 `LEGACY_V1_DEPRECATED` Javadoc 边界说明 |
| `backend/delivery-shared/.../BimLwDtos.java` | 修改 | 新增 `ProjectBimLwExecutionCapability` 与 `ProjectBimLwDashboard` 9 参定义（保留 5/8 参重载） |
| `backend/delivery-app/.../PlatformContractOpenApiConfiguration.java` & `UnifiedFileContractOpenApiConfiguration.java` | 修改 | 注册 `UnifiedFileStorageState`、`bimPreviewReady`、`ProjectBimLwExecutionCapability` 及全部补充 Collab OpenAPI schema |
| `backend/delivery-app/src/main/resources/db/migration/V123__collab_activity_and_notification_indexes.sql` | 新增 | 使用 `ALGORITHM = INPLACE, LOCK = NONE` 为 `core_notifications` 与 `visualization_bim_lw_jobs` 补充非破坏性覆盖索引 |

### 5.3 DataHub 与 Collab 前端对齐（M3 / M4）

| 范围 | 改动文件 | 对齐结果 |
| :--- | :--- | :--- |
| **DataHub `frontend/`** | `package.json`, `vite.config.ts`, `tsconfig.app.json`, `src/modules/data-steward/api/dataSteward.ts`, `nasInitialization.ts`, `publicFileDelivery.ts`, `resumableUpload.ts`, `components/FileScanIndicator.vue`, `modules/visualization/api/bimLwV2Viewer.ts`, `components/BimLwV2Viewer.vue`（及对应单测） | 消除本地重复类型与硬编码路径；接入 `@zhuoyu/file-manager-ui/content-safety` 与 `@zhuoyu/platform-contracts`；升级 `buildDataHubBimLwViewerBootstrap` 并保留缺省 3 槽校验 |
| **Collab `collaboration-frontend/`** | `package.json`, `vite.config.ts`, `tsconfig.json`, `src/types/assets.ts`, `src/api/models.ts`, `bim-lw-dashboard.ts`, `ifc-activity.ts`, `file-notifications.ts`, `office-upload.ts`, `unified-file-browser-read-port.ts`, `unified-file-command-port.ts`, `src/components/files/file-browser-resource.ts`, `file-browser-controller.ts`, `FileBrowserList.vue`, `FileDetailPanel.vue`, `FileRelationsPanel.vue`, `FileScanIndicator.vue`, `UnifiedProjectFilesCandidate.vue`（及对应单测） | 全量接入 `@zhuoyu/platform-contracts` 与 `@zhuoyu/file-manager-ui/content-safety`；修复 `NAS_READ_ONLY` 只读预览/下载；**保持 `src/lib/employee-viewer-channel.mjs` 与 `.d.mts` 字节级不变** |
