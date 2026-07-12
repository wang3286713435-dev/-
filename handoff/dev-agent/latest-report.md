# 开发 Agent 最新报告：BIM-LW1A-F1 可靠性契约返工

## 0. F1 三个 P1 修复结果

### P1-1：无效 GLB 被错误登记为 READY

- 在登记 derivative / artifact 前，通过 `StorageService` 只读取对象副本前 12 字节。
- 校验 header 完整性、`glTF` magic、GLB version 2、声明长度与对象实际长度，且长度不小于 12。
- 不将大型 GLB 整体载入内存。校验失败稳定返回 `GLB_INVALID`，job / attempt 记录 `FAILED`，不登记 `AVAILABLE` artifact。
- 专项实测：错误 magic、version、length 三个 `.glb` 样本均 FAILED，结果为 `3 jobs FAILED / 3 attempts FAILED / 0 AVAILABLE artifacts`。

### P1-2：旧 ticket 在 artifact 更新后可能读到新版本

- `openArtifact()` 现在同时校验 ticket action、project、file、artifact、conversion job 的完整绑定。
- 同时要求 ticket job、当前 artifact 和 active object version 的 `source_object_version_id` 一致，artifact storage object 也必须对应当前版本。
- 任一不一致统一返回 HTTP 403 / `NATIVE_PREVIEW_TICKET_INVALID`，不打开对象流。
- 专项实测：v1 ticket 发放后切换 v2，重新准备并更新同一 artifact 台账；v1 旧 ticket 被 403 拒绝，v2 新 ticket 返回与 v2 fixture 完全一致的内容。非 `VIEW` action 票据也已实测拒绝。

### P1-3：并发重复提交唯一键 500

- 保留 `V43` 数据库唯一键作为最终仲裁，未使用 Java 全局锁，未删除唯一键。
- 仅捕获确定的 `DuplicateKeyException`；冲突后用 MySQL `FOR UPDATE` 当前读取唯一键选出的真实 job、attempt 和 artifact，不伪造成功结果。
- FAILED job 重试也使用条件更新抢占，避免并发新增重复 attempt。
- 专项实测：两个同时 POST 均 HTTP 200，指向同一 job / artifact，其中一条明确 `reused=true`；数据库最终为 `1 job / 1 attempt / 1 active QUICK_3D artifact`。

返工未新增迁移，未修改已执行的 `V43__bim_lw1a_native_preview_jobs.sql`。

## 1. 本轮结果

BIM-LW1A 已完成真实最小闭环：

```text
已对象化 GLB / 自包含 GLTF
-> 创建或复用 NATIVE_GLTF conversion job
-> 记录 conversion attempt
-> 登记现有 derivative / preview artifact
-> 发放受控 opaque artifact ticket
-> 平台 Three.js Viewer 读取真实模型对象
```

`NATIVE_GLTF` 已从 `PLANNED` 改为 `AVAILABLE`。`BLENDER`、`OPEN_IFC`、`REVIT_BRIDGE` 仍为 `PLANNED`，葛兰岱尔仍是独立 legacy 正式 BIM 主链路。

## 2. 数据库迁移与表

新增 Flyway：

- `V43__bim_lw1a_native_preview_jobs.sql`

新增：

- `visualization_conversion_jobs`：绑定项目、文件、asset UUID、active object version、profile、provider、幂等键、状态与脱敏错误。
- `visualization_conversion_attempts`：记录各 provider attempt 的顺序、状态、时间和脱敏失败原因。
- `visualization_artifact_tickets`：短时票据，绑定 user / project / file / artifact / action / expiry / traceId。

复用并扩展：

- `data_file_derivatives`、`data_preview_artifacts` 增加 `conversion_job_id` 和 `source_object_version_id`。
- 没有新建第二套 artifact 台账。

迁移验证：

- 当前数据库 `V43` 已成功执行。
- 临时干净数据库从零启动并执行到 `V43`，通过后已删除临时库。
- 未修改旧 Flyway migration。

## 3. 新增接口

- `POST /api/visualization-adapter/projects/{projectId}/files/{fileId}/conversion-jobs`
- `GET /api/visualization-adapter/projects/{projectId}/conversion-jobs/{jobId}`
- `POST /api/visualization-adapter/projects/{projectId}/artifacts/{artifactId}:viewer-ticket`
- `GET /api/visualization-adapter/artifact-access/{ticket}`

创建任务必须 `confirmed=true`，并复用 `DATA_STEWARD_MODEL_MANAGE` 权限。有项目查看与文件预览权限的用户，可为已就绪 artifact 申请短时 Viewer ticket。

## 4. Native job / artifact 数据流

1. 后端校验登录态、当前项目、文件归属、模型管理权限和人工确认。
2. 只查找文件的当前 active object version；`NAS_ONLY` 返回 `OBJECT_STORAGE_REQUIRED`。
3. GLB 先只读取 12 字节 header 验证 magic / version / 声明长度，通过后才将同一 storage object 登记为 `QUICK_3D` artifact，不复制、不转换、不覆盖源对象。
4. GLTF 只允许 data URI 自包含资源；外部 `.bin`、纹理或相对 URL 返回 `GLTF_EXTERNAL_DEPENDENCY_UNSUPPORTED`。
5. 以 project / file / source object version / profile / provider 生成幂等键，重复点击复用同一 job / attempt / artifact。
6. Viewer ticket 只暴露 opaque 访问路径；取流时再校验用户、项目、权限和 active object version。
7. active object version 变更后，重新准备前旧 artifact 返回 `NATIVE_PREVIEW_ARTIFACT_STALE`；重新准备并更新 artifact 后，旧 job 绑定的 ticket 返回 `NATIVE_PREVIEW_TICKET_INVALID`。

## 5. 前端与 Viewer

新增平台原生 Three.js Viewer：

- 路由：`/visualization/native-model-viewer`。
- 只从平台 artifact ticket 读取 GLB / GLTF，不加载葛兰岱尔脚本。
- 支持鼠标旋转、滚轮缩放、重置视角、自动旋转、全屏和移动端触控。
- 画布有稳定尺寸，页面显示项目 / BIM 协同 / 模型预览 / 文件名上下文。
- 明确显示 `QUICK_3D · NATIVE_GLTF`，不承诺构件属性、构件树或正式工程审查。
- 文件管理器中 GLB / GLTF 只在用户点击“准备 / 打开”后创建或复用任务，不批量自动处理。
- 未准备时使用中性信息态，不提前显示绿色“成功”。

浏览器实测截图：

- `/Users/vc/Documents/数字化交付平台/tmp/bim-lw1a-native-viewer.png`
- Playwright 已验证 canvas 非空白、模型真实显示、桌面旋转/缩放/重置/全屏、移动端触控和无横向溢出。

## 6. Fixture 来源与清理

- 使用专项脚本现场生成的最小蓝色三角 GLB，752 bytes。
- fixture 由项目自制，在脚本头部明确以 `CC0-1.0` 释放。
- fixture 仅进入唯一隔离测试项目和对象存储，隔离 NAS 目录未生成模型本体。
- 测试结束后数据库项目、文件、job、attempt、artifact、ticket 等测试记录已清理/软删除。
- 为避免脚本越权直接删除外部 MinIO 物理对象，测试对象使用唯一项目/运行前缀，物理对象可能保留；未返回或记录 bucket / object key。

## 7. 权限、幂等、版本与安全验证

专项脚本已验证：

- 未登录创建任务被 401 拒绝。
- 项目查看者不能创建 job，未人工确认的 job 被拒绝。
- 跨项目 fileId 和跨项目 artifact ticket 均被拒绝。
- 合法查看者可获得绑定 user / project / file / artifact / action / expiry / traceId 的短时票据。
- 重复提交不增加 attempt 或 active artifact。
- 两个并发请求均成功返回同一 job / artifact，数据库只保留一个首次 attempt。
- 错误 magic / version / length 的 GLB 均返回 `GLB_INVALID`，失败响应与数据库 failure message 禁出字段扫描通过。
- `NAS_ONLY`、对象不可读、外部依赖 GLTF 都返回明确业务错误。
- 原对象 size/checksum 与对象版本数不变，葛兰岱尔任务数不变。
- active object version 变更并重新准备后，v1 旧 ticket 不能读取 v2，v2 新 ticket 可受控读取 v2。
- 产品响应和头信息未暴露 NAS 路径、`storage_path`、`storage_uri`、bucket、object key、MinIO endpoint、token、secret、SQL 或 raw row。

## 8. 改动文件

后端：

- `backend/delivery-app/src/main/resources/db/migration/V43__bim_lw1a_native_preview_jobs.sql`
- `backend/delivery-core/src/main/java/com/zhuoyu/delivery/core/config/SecurityConfig.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/controller/VisualizationAdapterController.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/controller/VisualizationGlobalController.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/NativePreviewApplicationService.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/NativePreviewDtos.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/NativePreviewRepository.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/PreviewOptionAvailability.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/PreviewOrchestrationService.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/ProviderCapabilityRegistry.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/ProviderImplementationState.java`

前端：

- `frontend/src/modules/core/layout/AppLayout.vue`
- `frontend/src/modules/data-steward/components/AssetProjectFileBrowser.vue`
- `frontend/src/modules/visualization/api/visualization.ts`
- `frontend/src/modules/visualization/components/NativeGltfViewerCanvas.vue`
- `frontend/src/modules/visualization/pages/NativeModelPreviewPage.vue`
- `frontend/src/router/index.ts`

脚本与报告：

- `scripts/dev/check-bim-lw1a-native-gltf-preview.sh`
- `scripts/dev/check-bim-lw0-multi-provider-contract.sh`
- `handoff/dev-agent/latest-report.md`

## 9. 自测结果

```text
./backend/mvnw -f backend/pom.xml -pl delivery-app -am -DskipTests package
PASS

corepack pnpm --dir frontend build
PASS（仅既有 Vite chunk size warning）

curl -fsS http://127.0.0.1:8080/actuator/health
PASS {"status":"UP"}

bash scripts/dev/check-bim-lw1a-native-gltf-preview.sh
PASS=25 FAIL=0

bash scripts/dev/check-bim-lw0-multi-provider-contract.sh
PASS=9 FAIL=0

bash scripts/dev/check-8b-gd1-glandar-adapter-skeleton.sh
PASS=14 FAIL=0

bash scripts/dev/check-m3g8-object-first-read-fallback.sh
PASS=7 FAIL=0

bash scripts/dev/check-phase2-batch4-file-access.sh http://127.0.0.1:8080 admin 123456 503 506
PASS=18 FAIL=0

当前库 + 临时干净库 Flyway V43
PASS
```

## 10. 明确未做与边界

- 未安装或调用 Blender、IfcOpenShell、web-ifc、Revit Bridge。
- 未实现 LW1B 的 Blender 转换，未实现 LW2 IFC BIM，未实现 LW3 Revit Bridge。
- 未支持 OBJ / FBX / STL 转换。
- 未修改葛兰岱尔 READY Viewer、历史任务、Station 配置或 Glandar 任务数据。
- 未修改 Hermes、语义索引、工程主数据、交付判断或下载链路。
- 未修改 `docs/**`，未触碰无关 Hermes 文档。
- 未移动、删除、重命名或覆盖真实 NAS / MinIO 原文件。

## 11. 运行状态与风险

- 后端保持运行：`http://127.0.0.1:8080`。
- 前端保持运行：`http://127.0.0.1:5173`。
- 当前开发库存在已执行但当前分支未提供的 `V34`，本机运行时仍使用 Flyway `*:missing` 兼容参数；本轮未修改或伪造该历史。
- Three.js 包体产生 Vite chunk size warning，不影响构建或 Viewer 实测；后续可单独做包拆分优化。
- 当前原生 Viewer 只是几何预览，不是 BIM 构件语义或正式工程审查能力。
