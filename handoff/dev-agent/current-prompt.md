# 开发 Agent 当前任务：BIM-LW0 引擎解耦与能力契约

你是卓羽智能平台 v1 的开发 agent。工作目录：

`/Users/vc/Documents/数字化交付平台`

当前分支为 `main`，运行期代码基线为 `9296a52`，其后只追加 BIM-LW0 交接文档。不要创建新分支，不要提交 commit；完成后由主 agent 验收并提交。

## 一、批次定位

本轮只做 `BIM-LW0`，目标是把平台的“预览档位”和“具体引擎”解耦，让后续 Blender、Open IFC、Revit Bridge 能按同一契约接入。

本轮不是引擎安装批次，也不是转换执行批次：

- 不安装、不调用 Blender。
- 不安装、不调用 IfcOpenShell / web-ifc。
- 不开发 Revit Bridge。
- 不提交新的葛兰岱尔转换任务。
- 不新增数据库迁移、worker、job 表或 artifact 表。
- 不修改现有 Viewer 行为。

## 二、必须先读

- `handoff/main-agent/bim-lw-multi-engine-task-graph.md`
- `handoff/main-agent/blender-model-conversion-provider-plan.md`
- `handoff/main-agent/lightweight-engine-integration-guide.md`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/controller/VisualizationAdapterController.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/controller/VisualizationGlobalController.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/application/VisualizationAdapterApplicationService.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/engine/GlandarEngineSettings.java`

## 三、必须实现

### 1. Provider-neutral 类型

在 `delivery-visualization-adapter` 内新增清晰的小型 `orchestration` 或等价包，定义：

- Preview profile：`THUMBNAIL`、`QUICK_3D`、`IFC_BIM`、`LEGACY_BIM`。
- Provider ID：`NATIVE_GLTF`、`OPEN_IFC`、`BLENDER`、`REVIT_BRIDGE`、`GLANDAR_LEGACY`。
- Provider role：`NATIVE`、`PRIMARY`、`AUXILIARY`、`BRIDGE`、`LEGACY`。
- Implementation state：`PLANNED`、`LEGACY_CONFIGURED`、`LEGACY_NOT_CONFIGURED`。
- Preview option availability：`PLANNED`、`LEGACY_AVAILABLE`、`LEGACY_UNAVAILABLE`、`UNSUPPORTED`。

不要把 `PLANNED` 返回成 `AVAILABLE` 或 `READY`。

### 2. Provider capability registry

新增只读 registry，固定登记五个 provider：

- `NATIVE_GLTF`：输入 GLB/GLTF；目标 `QUICK_3D`；LW0 状态为 `PLANNED`。
- `OPEN_IFC`：输入 IFC；目标 `QUICK_3D` / `IFC_BIM`；LW0 状态为 `PLANNED`。
- `BLENDER`：输入 GLB/GLTF/OBJ/FBX/STL；目标 `THUMBNAIL` / `QUICK_3D`；LW0 状态为 `PLANNED`。
- `REVIT_BRIDGE`：输入 RVT；输出 IFC 中间产物；LW0 状态为 `PLANNED`。
- `GLANDAR_LEGACY`：输入 RVT/IFC/NWD/NWC；目标 `LEGACY_BIM`；根据现有 `GlandarEngineSettings.readyForHandshake()` 返回 `LEGACY_CONFIGURED` 或 `LEGACY_NOT_CONFIGURED`。

LW0 不对 Station 发网络健康请求，避免 capability 查询被外部服务拖慢。这里只表达“配置是否齐全”，不是远端实时健康。

### 3. 只读 capability API

新增：

`GET /api/visualization-adapter/providers/capabilities`

要求：

- 必须登录后访问。
- 返回五个 provider 的 ID、角色、实现状态、支持输入、目标 profile、是否是新任务默认路线、简短业务说明。
- `GLANDAR_LEGACY.defaultForNewJobs=false`。
- 不返回 endpoint、Station 地址、token、环境变量值或本机配置路径。

### 4. 文件 preview options API

新增：

`GET /api/visualization-adapter/projects/{projectId}/files/{fileId}/preview-options`

要求：

- 复用现有登录、项目权限和文件归属校验，跨项目文件必须拒绝。
- 只读取项目、文件扩展名和已有轻量化状态，不读取文件正文，不打开 StorageService 文件流。
- 返回 `sourceExtension` 和可选 preview profiles。
- 每个 option 至少包含：`profile`、`availability`、`recommended`、`pipelineProviders`、`fallbackProfile`、`componentDataExpected`、`reason`。

固定路由口径：

- GLB/GLTF：推荐 `QUICK_3D`，pipeline 为 `NATIVE_GLTF`，当前为 `PLANNED`；缩略图可列 `BLENDER`，当前为 `PLANNED`。
- IFC：推荐 `IFC_BIM`，pipeline 为 `OPEN_IFC`，当前为 `PLANNED`；另列 `LEGACY_BIM -> GLANDAR_LEGACY`，按配置返回 legacy 状态。
- OBJ/FBX/STL：推荐 `QUICK_3D -> BLENDER`，当前为 `PLANNED`，`componentDataExpected=false`。
- RVT：推荐 `IFC_BIM`，pipeline 为 `REVIT_BRIDGE, OPEN_IFC`，当前为 `PLANNED`；另列 `LEGACY_BIM -> GLANDAR_LEGACY`。
- NWD/NWC：只列 `LEGACY_BIM -> GLANDAR_LEGACY`，不得伪造开源主路线。
- DWG/DXF 和其他格式：返回 `UNSUPPORTED`，说明二维 CAD 预览另行规划。

有历史 READY 葛兰岱尔 job 时，可在 legacy option 中说明历史产物可用，但不得改变推荐新路线。

### 5. 兼容边界

- 保留现有 `/lightweight-jobs`、`/glandar/**`、Viewer ticket、构件属性接口和响应契约。
- 不重命名数据库中的历史 `engine_provider=GLANDAR`。
- 新 API 才使用对外口径 `GLANDAR_LEGACY`。
- 不修改 `BIM_ENGINE_PROVIDER` 的旧兼容读取逻辑。
- 不修改前端页面；LW1 再接新任务与通用 Viewer。

## 四、专项脚本

新增并纳入 Git 跟踪：

`scripts/dev/check-bim-lw0-multi-provider-contract.sh`

至少验证：

1. 未登录 capability API 被拒绝。
2. 登录后返回五个 provider。
3. `GLANDAR_LEGACY` 不是新任务默认 provider。
4. PLANNED provider 不被写成 AVAILABLE / READY。
5. 503 项目真实 RVT 文件返回 `REVIT_BRIDGE -> OPEN_IFC` 推荐路线和独立 legacy option。
6. 跨项目 fileId 被拒绝。
7. 调用前后 `visualization_lightweight_jobs` 数量不变，证明只读查询没有创建转换任务。
8. 响应禁出 `/Volumes`、`smb://`、`nas://`、`storage_uri`、bucket、object key、Station URL、token、secret、SQL、raw row。
9. OpenAPI 包含两个新接口。

脚本不得提交葛兰岱尔转换，不得写真实 NAS，不得依赖远端 Station 当前在线。

## 五、允许修改

- `backend/delivery-visualization-adapter/**`
- 必要的 `scripts/dev/**`
- `handoff/dev-agent/latest-report.md`

禁止修改：

- `frontend/**`
- `backend/delivery-app/src/main/resources/db/migration/**`
- `docs/**`
- NAS / MinIO 原文件
- Hermes、语义索引、下载、对象化队列和权限模型
- `handoff/main-agent/平台侧Hermes智能体适配研发文档.md`

## 六、必跑验证

```bash
cd /Users/vc/Documents/数字化交付平台/backend
./mvnw -pl delivery-app -am -DskipTests package

cd /Users/vc/Documents/数字化交付平台
corepack pnpm --dir frontend build
curl -fsS http://127.0.0.1:8080/actuator/health
bash scripts/dev/check-bim-lw0-multi-provider-contract.sh
bash scripts/dev/check-8b-gd1-glandar-adapter-skeleton.sh
bash scripts/dev/check-m3g8-object-first-read-fallback.sh
bash scripts/dev/check-phase2-batch4-file-access.sh http://127.0.0.1:8080 admin 123456 503 506
git diff --check
```

## 七、交付报告

完成后写入 `handoff/dev-agent/latest-report.md`，至少说明：

- 新增的 provider-neutral 类型和两个 API。
- 每种格式返回的推荐 pipeline。
- 为什么 LW0 没有安装或调用真实新引擎。
- 旧葛兰岱尔接口如何保持兼容。
- 全部验证结果。
- 改动文件清单和未做事项。

不要提交 commit；交给主 agent 和测试 agent 收口。
