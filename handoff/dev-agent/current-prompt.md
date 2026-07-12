# 开发 Agent 当前任务：BIM-LW1A 通用任务台账与原生 GLB 预览

工作目录：

`/Users/vc/Documents/数字化交付平台`

当前分支：`main`

代码基线：`8d815e0`

主任务图：

`handoff/main-agent/bim-lw-multi-engine-task-graph.md`

切分设计：

`handoff/main-agent/bim-lw1-native-gltf-blender-split-plan.md`

## 一、本批目标

本批必须交付一个真实可用的最小闭环：

```text
已对象化 GLB / 自包含 GLTF
-> 创建或复用通用预览任务
-> 记录 NATIVE_GLTF attempt
-> 登记 derivative / preview artifact
-> 发放受控 artifact ticket
-> 平台 Three.js Viewer 打开真实模型
```

LW1A 不是 Blender 批次。不要安装或调用 Blender、IfcOpenShell、web-ifc、Revit Bridge。

## 二、现有基础必须复用

- 复用 LW0 的 provider、profile 和 preview-options 契约。
- 复用 `data_file_derivatives`、`data_preview_artifacts`、`data_storage_objects` 与 `data_file_object_versions`。
- 复用 StorageService、项目权限、审计、短时 ticket 和现有 Three.js 依赖。
- 参考现有后台任务状态和仓储风格，但原生 GLB 登记不得制造无意义的重型 worker。
- 不修改旧 Flyway 文件，只追加下一可用版本迁移。

## 三、后端实现要求

### 1. 通用任务与 attempt

追加最小通用持久化，建议为：

- `visualization_conversion_jobs`
- `visualization_conversion_attempts`

任务至少绑定：

- `project_id`
- `file_id`
- `asset_uuid`
- `source_object_version_id`
- `preview_profile`
- `selected_provider`
- `status / progress_percent`
- `idempotency_key`
- 脱敏错误码与错误说明
- 请求人和时间

attempt 至少绑定 job、provider、顺序、状态、开始/完成时间和脱敏失败原因。

不要新增第二套 artifact 表。产物继续写已有 derivative / preview artifact 台账；可通过追加迁移为现有表补充 `conversion_job_id`、`source_object_version_id` 或等价追踪字段，确保 artifact 能回溯任务与源对象版本。

### 2. 原生模型登记

- 只处理 `.glb` 与自包含 `.gltf`。
- 必须使用当前 active object version；`NAS_ONLY` 或对象副本不可读时明确返回 `OBJECT_STORAGE_REQUIRED` / 等价业务错误。
- `NATIVE_GLTF` 不做模型转换，不复制或覆盖原始对象。
- GLB 可直接将源 storage object 登记为 `QUICK_3D` 可预览产物。
- GLTF 只支持资源通过 data URI 内嵌的自包含文件；发现外部 `.bin`、纹理或相对 URL 时明确返回 `GLTF_EXTERNAL_DEPENDENCY_UNSUPPORTED`，不得假成功。
- 重复提交同一项目、文件、源对象版本、profile、provider 时复用已有 active/completed job 与 artifact。
- 文件 active object version 变化后，旧 artifact 不得冒充新版本预览。

### 3. 接口

按现有代码风格实现或补齐：

- `POST /api/visualization-adapter/projects/{projectId}/files/{fileId}/conversion-jobs`
- `GET /api/visualization-adapter/projects/{projectId}/conversion-jobs/{jobId}`
- `POST /api/visualization-adapter/projects/{projectId}/artifacts/{artifactId}:viewer-ticket`
- 受控 artifact 内容读取入口，路径必须是 opaque ticket，不得包含对象 key。

创建任务必须显式确认并复用现有轻量化任务提交权限；有项目查看权限的用户可为已有可用 artifact 创建 Viewer ticket。

接口不得返回：

- 真实 NAS 路径
- bucket / object key / storage URI
- MinIO endpoint
- token / secret
- SQL / raw row

### 4. Provider 状态

只有真实闭环通过后，`NATIVE_GLTF` 才能从 `PLANNED` 改为可用状态。

以下状态保持不变：

- `BLENDER = PLANNED`
- `OPEN_IFC = PLANNED`
- `REVIT_BRIDGE = PLANNED`
- `GLANDAR_LEGACY.defaultForNewJobs = false`

## 四、前端与 Viewer

- 在 visualization 模块新增原生 GLB/GLTF Viewer，复用现有 `three`，不得加载葛兰岱尔脚本。
- Viewer 只读取平台 artifact ticket。
- 支持旋转、缩放、主视角/重置、全屏和基础移动端触控。
- Viewer 必须稳定占据明确画布尺寸，不能空白、塌陷或被工具栏遮挡。
- 页面上下文显示当前项目、BIM 协同/模型预览和文件名；返回时回到正确来源上下文。
- 用户界面只显示业务状态：`原生三维预览可用`、`准备预览`、`预览失败`。
- 明确显示 `QUICK_3D`，不展示构件属性、构件树、正式审查或 IFC BIM 承诺。
- 不自动为项目全部模型创建任务；只有用户明确点击准备/打开时才执行。

## 五、真实样本与专项脚本

当前平台没有已登记 GLB / GLTF / OBJ / FBX / STL 样本。本批必须新增一个小型、有效、许可证清楚且可重复验证的 GLB fixture；允许再补一个自包含 GLTF fixture。

fixture 只能通过隔离测试项目或测试资源进入平台，不得污染 105 或其他真实项目。测试完成后清理数据库测试记录；如对象清理存在风险，可使用唯一测试前缀并在报告中记录。

新增：

`scripts/dev/check-bim-lw1a-native-gltf-preview.sh`

专项至少验证：

1. 未登录和跨项目访问被拒绝。
2. 有效 GLB 能创建并完成 NATIVE_GLTF job / attempt / artifact。
3. 重复提交保持幂等，不重复 active artifact。
4. Viewer ticket 绑定用户、项目、artifact、动作和过期时间。
5. ticket 可读取有效模型内容，响应不暴露底层存储字段。
6. NAS_ONLY / 对象不可读 / 外部依赖 GLTF 返回明确失败。
7. 调用不会创建葛兰岱尔任务，不会改变原始对象 size/checksum。
8. Viewer 真实加载 fixture，canvas 像素非空白。
9. 桌面与移动视口可旋转、缩放、重置和全屏，无横向溢出。

## 六、禁止事项

- 不安装或调用 Blender、IfcOpenShell、web-ifc、Revit Bridge。
- 不支持 OBJ / FBX / STL 转换。
- 不修改葛兰岱尔 READY Viewer 和历史任务。
- 不在 HTTP 请求线程执行外部模型转换。
- 不移动、删除、重命名或覆盖 NAS / MinIO 原始文件。
- 不修改 Hermes、语义索引、工程主数据、交付判断或下载链路。
- 不修改 `docs/**`。
- 不触碰或纳入无关未跟踪 Hermes 文档。

## 七、必跑验证

```bash
cd /Users/vc/Documents/数字化交付平台

./backend/mvnw -f backend/pom.xml -pl delivery-app -am -DskipTests package
corepack pnpm --dir frontend build
curl -fsS http://127.0.0.1:8080/actuator/health

bash scripts/dev/check-bim-lw1a-native-gltf-preview.sh
bash scripts/dev/check-bim-lw0-multi-provider-contract.sh
bash scripts/dev/check-8b-gd1-glandar-adapter-skeleton.sh
bash scripts/dev/check-m3g8-object-first-read-fallback.sh
bash scripts/dev/check-phase2-batch4-file-access.sh http://127.0.0.1:8080 admin 123456 503 506

git diff --check
git diff --cached --check
```

迁移还必须在当前数据库和临时干净数据库验证通过。

## 八、交付要求

完成后写入：

`handoff/dev-agent/latest-report.md`

报告必须列出：

- 数据表与接口
- native job / artifact 数据流
- fixture 来源与许可证
- Viewer 实测结果和截图/画布检查
- 幂等、权限、对象版本和禁出字段结果
- 明确未做的 LW1B / LW2 / LW3 内容
- 全部验证结果

将本批新增运行期文件和专项脚本纳入 Git 暂存，但不要提交 commit。不得暂存无关文件。
