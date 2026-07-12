# BIM-LW1 原生 GLB 与 Blender 辅助预览切分计划

更新时间：2026-07-13

状态：`BIM-LW1A 已收口；BIM-LW1B 已批准并启动`

代码基线：`main @ 0d4141c`

## 1. 切分原因

原 BIM-LW1 同时包含任务台账、对象存储产物、通用 Viewer、Blender 安装、后台转换和五种格式支持，单批实现容易出现“接口很多但没有真实模型可用”的空壳。

现拆分为：

1. `BIM-LW1A` 先让已是 GLB / 自包含 GLTF 的文件真实可预览。
2. `BIM-LW1B` 再让 OBJ / FBX / STL 通过 Blender 转成低精度 GLB。

两批共用同一套任务、产物、权限和 Viewer 契约。LW1B 只能复用 LW1A，不得再建第二套平行系统。

## 2. BIM-LW1A 交付设计

### 2.1 用户可见结果

- 有权限员工可为 GLB 或自包含 GLTF 文件准备 `QUICK_3D` 预览。
- 平台创建可审计、可查询、幂等的任务记录。
- 预览入口在平台内打开 Three.js Viewer。
- Viewer 支持旋转、缩放、主视角、全屏和移动端基础触控。
- 页面明确说明这是快速三维预览，不承诺构件属性或正式工程审查。

### 2.2 后端边界

- 追加通用 conversion job / attempt 表，不修改旧迁移。
- 产物复用已有 `data_file_derivatives`、`data_preview_artifacts` 与 `data_storage_objects`，不再创建重复 artifact 台账；允许用追加迁移补充 `conversion_job_id` / `source_object_version_id` 等追踪字段。
- 任务必须绑定源文件 active object version；文件版本变化后不能继续复用旧产物。
- `NATIVE_GLTF` 不做几何转换：GLB 可直接登记为可预览产物，不复制 MinIO 对象。
- GLTF 只支持资源内嵌的自包含文件；存在外部 `.bin`、纹理或相对 URL 时返回明确不支持原因。
- artifact ticket 必须绑定用户、项目、文件、产物、动作和过期时间。
- 所有对象读取继续经过 StorageService；前端不得取得 bucket、object key、storage URI 或真实路径。

### 2.3 前端边界

- 使用项目已有 `three` 依赖实现独立原生 Viewer，不加载葛兰岱尔脚本。
- Viewer 只消费平台发放的短时 artifact ticket。
- 不复制葛兰岱尔构件属性、爆炸或专业 BIM 工具到本批。
- Viewer 加载失败时显示业务化原因，不展示底层 URL、堆栈或对象存储信息。

### 2.4 数据与样本

当前平台台账中没有已登记的 GLB / GLTF / OBJ / FBX / STL 文件。因此 LW1A 必须提供一个体积小、许可证明确、可重复验证的有效 GLB 测试样本，并通过平台受控上传或隔离测试数据流程登记。

测试样本不能成为演示能力声明。LW1A 收口前还需确认：

- Viewer 画布不是空白。
- 模型可旋转、缩放和重置。
- 任务、attempt、derivative 和 preview artifact 能追踪到同一源对象版本。
- 测试数据可清理，不污染真实 105 项目。

## 3. BIM-LW1B 交付设计

LW1B 仅在 LW1A 收口后启动：

- 安装并健康检查 Blender CLI。
- 后台 worker 从 StorageService 获取授权对象副本。
- OBJ / FBX / STL 转换为低精度 GLB，并生成缩略图。
- 转换结果写入 MinIO，复用 LW1A artifact ticket 和 Viewer。
- 临时目录按任务隔离并自动清理。
- 失败进入失败状态，不阻塞其他任务；重试生成新的 attempt，不重复 active artifact。

Blender 始终是 `THUMBNAIL / QUICK_3D` 辅助 provider，不承担 IFC 构件身份、属性、空间树或工程审查。

## 4. 禁止事项

- 不在 LW1A 安装或调用 Blender、IfcOpenShell、web-ifc、Revit Bridge。
- 不在 HTTP 请求线程执行模型转换。
- 不直接读取 NAS / MinIO 底层目录。
- 不移动、删除或覆盖原始模型。
- 不把 `QUICK_3D` 说成 `IFC_BIM`。
- 不改 Hermes、语义索引、工程主数据或交付判断。
- 不修改 `docs/**`。

## 5. LW1A 收口门槛

- 后端、前端构建和健康检查通过。
- 新迁移可在当前库与干净库执行。
- 有效 GLB 通过平台权限、对象存储、任务、artifact ticket 与 Viewer 完成端到端预览。
- 重复提交幂等；跨项目、无权限、对象版本失效均被拒绝或明确阻断。
- Viewer 桌面和移动视口均非空白、无横向溢出，旋转、缩放、重置和全屏可用。
- 葛兰岱尔 READY Viewer、BIM-LW0、M3G-8、file-access 回归通过。
- 响应和页面禁出真实路径、bucket、object key、token、secret、SQL 和 raw row。
- 测试 agent 通过后，由主 agent 独立提交并勾选 LW1A；之后才能启动 LW1B。

## 6. LW1A 收口结果

- 产品提交：`0d4141c feat: add native GLB preview pipeline`。
- 专项验收：`PASS=25 FAIL=0`。
- 真实 Three.js Viewer 非空白，桌面和手机视口的基础交互通过。
- 无效 GLB、并发重复提交、旧版本 ticket 均有明确防线。
- V43 当前库和临时干净库通过；葛兰岱尔、M3G-8、file-access 回归通过。
- 仅收口 GLB / 自包含 GLTF 的 `QUICK_3D`；不包含 Blender、Open IFC、Revit Bridge 或 OBJ / FBX / STL 转换。
