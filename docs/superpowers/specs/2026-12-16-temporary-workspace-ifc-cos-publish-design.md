# 临时项目工作区 IFC 轻量化 → COS 上传 → Viewer 版本校验自动发布设计

日期：2026-12-16
分支：`work/collab-dev-baseline-20261210`

## 1. 背景与目标

将当前已成熟的单步能力固化为面向**临时项目工作区（`TEMPORARY`）**的一体化自动发布流程：

```text
Collab 文件上传（内网快速通道直写 MinIO，暂禁外网）
  → 文件管理可见该 IFC 模型
  → 右键「模型轻量化」弹窗（选择链接期限 1~30 天 + 是否生成 QR 码）
  → 后台自动流水线：
      1. 本机 Mac 轻量化转换（或复用同版本已有 READY 成果）
      2. 轻量化产物分片上传腾讯 COS（SHA-256 + HEAD 校验）
      3. 校验 `viewer.zhuoyusmart.top` Viewer 版本匹配预期 `buildId`
      4. 签发固定有效期公开预览链接（`visualization_bim_lw_preview_shares`）
  → 平台顶栏「队列」菜单实时展示各阶段进度与终态
  → 「轻量化模型」菜单展示有效期内模型（清晰剩余有效期、双击直开公开预览、复制链接、QR 码展示/下载、续期）与底部标灰已过期模型（宽限期内快速续期，超期后自动清理 COS）
```

## 2. 复用边界

- **文件上传与内网快速通道**：复用 `UnifiedProjectFilesCandidate.vue`、`FileUploadDialog.vue`、`office-upload.ts`、`OfficeUploadController`、`OfficeUploadService` 与 MinIO 分片落盘链路；仅在临时项目上传 IFC 时阻断外网回退，并保留后端配置开关 `delivery.collaboration.temporary-ifc-intranet-only`（默认 `true`）。
- **本机轻量化转换**：复用 `BimLwV2FilePreviewApplicationService.open(...)` 与既有 Mac Worker 调度（不修改 `workers/mac-bim-node` 与独占转换槽）。
- **COS SDK 与公开预览分享**：复用 `delivery-data-steward` 中既有的 `CloudCacheGateway`（`TencentCosCacheGateway` / `com.qcloud.cos`）和 `delivery-visualization-adapter` 中的 `BimLwPreviewShareService`（`visualization_bim_lw_preview_shares`）。
- **队列菜单**：复用顶栏 `WorkspaceIfcActivity.vue` 与 `/api/collaboration/projects/{projectId}/bim-lw/activity`，通过聚合投影展示临时项目发布阶段。
- **独立边界**：普通项目工作区的文件上传、右键菜单、轻量化模型列表、员工 Viewer（含受封文件 `employee-viewer-channel.mjs`）保持完全不变。

## 3. 数据库设计（V124）

新增 `V124__temporary_model_publish_pipeline.sql`，创建表 `visualization_temp_model_publications`：
- 绑定精确源身份：`project_id`, `file_id`, `revision_id`, `source_object_version_id`, `model_id`, `model_name`, `version_label`
- 关联既有记录：`bim_lw_job_id`, `artifact_set_id`, `artifact_set_digest`, `share_handle`
- 发布配置：`expiry_days`（1~30），`generate_qr`
- 流水线阶段：`stage`（`QUEUED` / `CONVERTING` / `UPLOADING_COS` / `VERIFYING_VIEWER` / `PUBLISHED` / `FAILED` / `EXPIRED`）、`stage_message`、`failure_code`
- COS 元数据：`cos_object_prefix`, `cos_manifest_json`, `cos_uploaded_at`, `cos_cleanup_after`, `cos_cleaned_at`
- Viewer 校验与链接：`expected_viewer_build_id`, `verified_viewer_build_id`, `viewer_verified_at`, `viewer_url`
- 有效期与并发控制：`expires_at`, `created_by`, `row_version`, `created_at`, `updated_at`

## 4. 后台流水线与 COS/Viewer 校验

1. **入队 / 复用**：提交后校验项目确为 `TEMPORARY` 且目标文件为 `.ifc`、`expiryDays` 在 `1..30` 之间；调用 `BimLwV2FilePreviewApplicationService.open(...)`。若同固定版本已有 `READY` 成果，直接进入 `UPLOADING_COS`，否则进入 `QUEUED`/`CONVERTING`。同版本已有未终结流水线时幂等返回。
2. **上传 COS（`BimLwCosArtifactPublisher`）**：读取 `FRAGMENTS_MODEL`、`THUMBNAIL_IMAGE`、`PREVIEW_IMAGE`，对象路径 `{prefix}/v1/temp-bim/{projectId}/{artifactSetDigest}/{artifactCode}`。上传前校验源对象并按 `CloudCacheGateway` 分片上传、写入 `source-sha256` 元数据并 `head` 复核。若 COS 已存在相同大小与 SHA-256 对象则直接复用；若 `requireCosUpload=true` 且 COS 未配置/失败则阻塞进入下一步，明确报错。
3. **校验 Viewer 版本（`BimLwViewerVersionVerifier`）**：请求 `viewerCheckUrl`（默认 `https://viewer.zhuoyusmart.top/employee-viewer/{expectedViewerBuildId}/bim-viewer.html`），校验 HTTP 200 及响应中存在 `expectedViewerBuildId`；失败或版本不匹配时 fail-closed 记为 `FAILED` 并阻断签发链接。
4. **签发链接与 COS 优先读取**：校验通过后调用 `BimLwPreviewShareService.createOrReuse(...)` 签发有效期为 `expiryDays` 的公开链接并写入 `viewer_url`。`BimLwPreviewShareService` 在提供公开资源时优先从激活状态 COS 镜像读取，若 COS 暂不可用自动平滑回退到 MinIO。
5. **过期与宽限期清理**：`TemporaryModelPublicationScheduler` 定时扫描已到期记录标记 `EXPIRED`；保留 `cos_grace_period`（默认 7 天），宽限期内支持一键续期并直接复用 COS 产物；超期未续期则通过 `CloudCacheGateway.delete(...)` 清理 COS 对象并记录 `cos_cleaned_at`，清理后仍可通过「重新发布」复用 MinIO 已有成果重新传 COS 并发布。

## 5. 前端交互契约

- **内网上传门禁**：`office-upload.ts` 新增 `requireOfficeRoute`；临时项目上传 `.ifc` 时若内网路由 `files-lan.zhuoyusmart.top` 探测失败或中途断开，直接提示「临时项目 IFC 模型当前仅支持公司内网快速通道上传，暂不支持外网上传」，禁止静默切回公网分片上传。
- **文件右键菜单 & 轻量化弹窗**：在 `FileBrowserList.vue` 为临时项目可用 `.ifc` 文件增加「模型轻量化」右键菜单项，打开 `TemporaryModelLightweightDialog.vue`，支持 `1/3/7/30 天` 及 `1~30` 自定义天数与 `生成 QR 码` 勾选，提交后刷新顶栏队列菜单。
- **轻量化模型菜单**：`ProjectModelsView.vue` 在临时项目下渲染 `TemporaryProjectPublicationsPanel.vue`：
  - 进行中/失败任务展示精确阶段与重试入口；
  - 有效期内模型主列表展示模型名、版本、已校验 Viewer 版本号、实时倒计时剩余有效期（`剩余 X 天 Y 小时` / 临期高亮）与精准过期时间；
  - **双击行**直接在新标签页打开回传的 `viewerUrl`，行内提供打开预览、复制链接、本地纯前端生成 QR 码预览与 SVG/PNG 下载、续期；
  - 已过期模型保留在底部标灰分组，清晰显示 COS 保留/清理状态，支持一键续期或重新发布。
