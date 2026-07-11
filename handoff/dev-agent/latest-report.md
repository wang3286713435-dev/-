# 开发 Agent 最新报告：BIM-LW0-F1 旧葛兰岱尔回归脚本环境适配

## 0. F1 返工结论

测试 agent 指出的 P1 已修复。`check-8b-gd1-glandar-adapter-skeleton.sh` 不再把 `engineMode=MOCK` 写死，也不再通过临时重启后端制造 MOCK 环境。

脚本现在从 `lightweight-status` 识别当前模式，并且只接受 `MOCK` 或 `GLANDAR`：

- `MOCK`：保留旧 skeleton 验证，执行 status、plan、job create、job detail、viewer ticket，并继续断言没有真实上传、转换、正文读取、NAS 触碰或 Viewer ticket。
- `GLANDAR`：只执行 status、plan 和 OpenAPI 等只读检查；从控制流上跳过 lightweight job create、job detail 和 viewer ticket，不提交测试模型，不要求 Station 在线。
- 两种模式都会在运行前后查询 `visualization_lightweight_jobs`，数量不同即失败；都会清理临时 file resource 和 model integration。
- 脚本不修改、暂停或覆盖 `BIM_ENGINE_PROVIDER`、GLANDAR 配置或后端运行模式。

当前真实 GLANDAR 环境实测：

```text
bash scripts/dev/check-8b-gd1-glandar-adapter-skeleton.sh
PASS=14 FAIL=0
engineMode=GLANDAR
lightweight jobs=36 -> 36
测试 file resource / model integration 活跃残留=0 / 0
```

本次 F1 只修改：

- `scripts/dev/check-8b-gd1-glandar-adapter-skeleton.sh`
- `handoff/dev-agent/latest-report.md`

未修改 BIM-LW0 Java 产品代码、前端、迁移、`docs/**`、Viewer、StorageService、NAS、MinIO、Hermes 或权限配置。

# BIM-LW0 引擎解耦与能力契约

## 1. 本轮目标与结论

完成 provider-neutral 的预览档位、引擎能力登记和文件预览路线查询。BIM-LW0 只建立只读契约，没有安装、调用或伪装任何新引擎为可用状态。

## 2. 新增类型与 Registry

- Preview profile：`THUMBNAIL`、`QUICK_3D`、`IFC_BIM`、`LEGACY_BIM`。
- Provider ID：`NATIVE_GLTF`、`OPEN_IFC`、`BLENDER`、`REVIT_BRIDGE`、`GLANDAR_LEGACY`。
- Provider role：`NATIVE`、`PRIMARY`、`AUXILIARY`、`BRIDGE`、`LEGACY`。
- Implementation state：`PLANNED`、`LEGACY_CONFIGURED`、`LEGACY_NOT_CONFIGURED`。
- Option availability：`PLANNED`、`LEGACY_AVAILABLE`、`LEGACY_UNAVAILABLE`、`UNSUPPORTED`。
- Registry 固定登记五个 provider；四个新路线只返回 `PLANNED`，葛兰岱尔只根据本机配置完整性返回 legacy 状态，不对 Station 发健康请求。

## 3. 新增只读 API

### `GET /api/visualization-adapter/providers/capabilities`

- 必须登录。
- 返回五个 provider 的角色、状态、输入格式、目标 profile、默认路线标记和业务说明。
- `GLANDAR_LEGACY.defaultForNewJobs=false`。
- 不返回 endpoint、Station 地址、token、环境变量或配置路径。

### `GET /api/visualization-adapter/projects/{projectId}/files/{fileId}/preview-options`

- 复用现有登录、当前项目权限和 `requireFile(projectId, fileId)` 文件归属校验。
- 只使用文件名扩展名和已有 lightweight job 状态，不打开 StorageService 文件流，不读取模型正文，不创建任务。
- 返回安全的 `projectId`、`fileId`、`sourceExtension` 和 preview options。

## 4. 格式路由

- GLB/GLTF：推荐 `QUICK_3D -> NATIVE_GLTF`；可选 `THUMBNAIL -> BLENDER`，均为 `PLANNED`。
- IFC：推荐 `IFC_BIM -> OPEN_IFC`；另列 `LEGACY_BIM -> GLANDAR_LEGACY`。
- OBJ/FBX/STL：推荐 `QUICK_3D -> BLENDER`，不承诺构件数据。
- RVT：推荐 `IFC_BIM -> REVIT_BRIDGE -> OPEN_IFC`；另列独立 legacy option。
- NWD/NWC：只列 `LEGACY_BIM -> GLANDAR_LEGACY`，不伪造开源主路线。
- DWG/DXF：`UNSUPPORTED`，说明二维 CAD 另行规划。
- 其他格式：`UNSUPPORTED`。
- 文件已有 READY 葛兰岱尔历史产物时，仅在 legacy option 中说明可继续兼容，不改变新路线推荐。

## 5. 旧能力兼容

- 未修改 `/lightweight-jobs`、`/glandar/**`、Viewer ticket 或构件属性接口。
- 未修改数据库历史值 `engine_provider=GLANDAR`。
- 未修改 `BIM_ENGINE_PROVIDER` 兼容读取逻辑。
- 新 API 对外才使用 `GLANDAR_LEGACY`。
- 未修改前端和现有 Viewer 行为。

## 6. 改动文件

- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/controller/VisualizationAdapterController.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/controller/VisualizationGlobalController.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/PreviewOption.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/PreviewOptionAvailability.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/PreviewOptionsResponse.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/PreviewOrchestrationService.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/PreviewProfile.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/PreviewProviderId.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/PreviewProviderRole.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/ProviderCapability.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/ProviderCapabilityRegistry.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/ProviderImplementationState.java`
- `scripts/dev/check-bim-lw0-multi-provider-contract.sh`
- `handoff/dev-agent/latest-report.md`

工作区原有未跟踪文件 `handoff/main-agent/平台侧Hermes智能体适配研发文档.md` 未触碰、未纳入本批。

## 7. 自动化验证

```text
./mvnw -pl delivery-app -am -DskipTests package
PASS

corepack pnpm --dir frontend build
PASS（仅既有 Vite chunk warning）

curl -fsS http://127.0.0.1:8080/actuator/health
PASS {"status":"UP"}

bash scripts/dev/check-bim-lw0-multi-provider-contract.sh
PASS=9 FAIL=0

bash scripts/dev/check-8b-gd1-glandar-adapter-skeleton.sh
PASS=14 FAIL=0（当前真实 GLANDAR 配置，只读兼容分支；任务数 36 -> 36）

bash scripts/dev/check-m3g8-object-first-read-fallback.sh
PASS=7 FAIL=0

bash scripts/dev/check-phase2-batch4-file-access.sh http://127.0.0.1:8080 admin 123456 503 506
PASS=18 FAIL=0

git diff --check
PASS
```

BIM-LW0 专项还验证：未登录拒绝、503 真实 RVT 路由、跨项目 fileId 拒绝、调用前后 `visualization_lightweight_jobs` 均为 36、两个 OpenAPI path 存在、禁出字段扫描通过。

## 8. 边界确认

- 未安装或调用 Blender、Open IFC、IfcOpenShell、web-ifc、Revit Bridge。
- 未提交新的葛兰岱尔转换任务。
- 未新增迁移、worker、job 表或 artifact 表。
- 未读取文件正文，未打开 StorageService 文件流。
- 未修改或触碰 NAS / MinIO 原文件。
- 响应未暴露真实路径、storage URI、bucket、object key、Station URL、token、secret、SQL 或 raw row。
- 未修改 `frontend/**`、迁移、`docs/**`、Hermes、下载、对象化队列或权限模型。

## 9. 运行状态、风险与未做事项

- 后端保持运行：`http://127.0.0.1:8080`。
- 前端保持运行：`http://127.0.0.1:5173`。
- 本机数据库存在已执行但当前分支未提供的 `V34`；运行时使用 Flyway 的 `*:missing` 本地兼容参数，未修复、删除或改写数据库历史。
- 旧 8B-GD1 脚本已支持 MOCK / GLANDAR 双分支；GLANDAR 分支不会调用创建任务或 Viewer ticket 接口。
- LW1/LW2/LW3 才实现真实引擎、任务和通用 Viewer；本轮没有这些能力。
