# 开发 Agent 当前任务：BIM-LW1B Blender 隔离转换 Worker

工作目录：

`/Users/vc/Documents/数字化交付平台`

基线：`main @ 9eb0c1e`

批次计划：`handoff/main-agent/bim-lw1b-blender-worker-plan.md`

唯一任务图：`handoff/main-agent/bim-lw-multi-engine-task-graph.md`

## 0. 执行方式

你负责实现和自测。主 agent 只做范围、契约、Git 和验收审计。

开发前先读：

- `handoff/main-agent/bim-lw1b-blender-worker-plan.md`
- `handoff/main-agent/bim-lw1-native-gltf-blender-split-plan.md`
- `handoff/main-agent/bim-lw-multi-engine-task-graph.md`
- `handoff/main-agent/bim-lw1a-native-preview-closure.md`
- `handoff/dev-agent/latest-report.md`
- LW1A 的 `NativePreviewApplicationService`、`NativePreviewRepository`、Viewer 和专项脚本

本批必须复用 LW1A，不得创建第二套 conversion job、artifact ticket 或 Viewer。

## 1. 目标

对已对象化的 OBJ / FBX / STL 文件，由 Blender 后台 worker 真实生成：

- 低精度 GLB，复用 LW1A Three.js Viewer。
- PNG 缩略图，供模型列表或详情展示。

用户路径：

```text
对象化 OBJ / FBX / STL
-> 人工确认创建 QUICK_3D 任务
-> 请求立即返回 QUEUED
-> Blender worker 隔离执行
-> GLB + thumbnail 写入 MinIO
-> derivative / artifacts 可追溯
-> 受控 ticket
-> LW1A Viewer 打开低精度模型
```

## 2. Blender 配置与能力状态

本机已安装 Blender 5.1.2，但不在 `PATH`。

必须新增安全配置，变量名优先使用：

```bash
BIM_BLENDER_ENABLED=true
BIM_BLENDER_EXECUTABLE=<本机注入>
BIM_BLENDER_MAX_INPUT_BYTES=<可配置>
BIM_BLENDER_TIMEOUT_SECONDS=<可配置>
BIM_BLENDER_MAX_CONCURRENCY=1
BIM_BLENDER_MAX_ATTEMPTS=<可配置>
```

要求：

- 产品代码不得写死 `/Applications/Blender.app/...`。
- 默认 `enabled=false`，未配置时 provider 返回 `NOT_CONFIGURED`，不 500。
- 只有 enabled、可执行文件存在且 `--version` 探测通过时，`BLENDER` 才显示可用。
- API 和前端不得返回 Blender 路径、本机临时目录或子进程原始日志。
- 不需要重新下载或安装 Blender。使用本机安全配置注入现有安装。

## 3. 通用任务扩展

优先扩展现有接口：

- `POST /api/visualization-adapter/projects/{projectId}/files/{fileId}/conversion-jobs`
- `GET /api/visualization-adapter/projects/{projectId}/conversion-jobs/{jobId}`
- `POST /api/visualization-adapter/projects/{projectId}/artifacts/{artifactId}:viewer-ticket`

允许追加最小必要接口：

- `POST /api/visualization-adapter/projects/{projectId}/conversion-jobs/{jobId}:retry`
- 查询某文件预览任务/产物的只读接口（只在现有响应无法承载时追加）。

状态至少覆盖：

- `QUEUED`
- `RUNNING`
- `READY`
- `FAILED`

要求：

- 任务必须绑定当前 active object version。
- 相同文件、对象版本、profile 和 provider 并发提交保持幂等。
- 重试只新增 attempt，不制造重复 active artifact。
- 文件对象版本更新后，旧产物和旧 ticket 不得冒充新版本。
- 如需数据库字段，只能追加 `V44__...sql`，不得修改已执行 V43。

## 4. 隔离 Worker

- HTTP 请求只入队，不得等待 Blender 结束。
- worker 必须通过原子 claim / lease 防止多实例重复处理。
- 后端重启后过期 lease 可恢复。
- 单个失败任务不阻塞队列。
- 超时必须终止子进程并记录脱敏失败原因。
- 使用 `ProcessBuilder` 或等价结构化 API，文件名不得拼接进 shell 命令。
- 任务临时目录必须是平台管理的隔离目录；无论成功或失败都在 finally 清理。
- 输入只能通过 StorageService 读取授权对象副本，不扫描 NAS / MinIO 底层目录。

## 5. Blender 处理约定

- 支持 OBJ、FBX、STL，格式与真实内容不符时明确失败。
- 导入后对模型做基础归一化：居中、尺度安全、相机可见。
- 应用可配置的面数压缩，但不得将源对象改写。
- 输出必须为有效 GLB 2.0，使用与 LW1A 相同的基本 header 校验。
- 生成 PNG 缩略图；缩略图失败不得把已成功的 GLB 冒充为全部成功，必须反映部分失败或重试语义。
- 输出对象 key 采用不包含业务路径和文件名的 opaque 规则。

## 6. 产物与 Viewer

- GLB derivative / artifact 必须绑定 conversion job、attempt、source object version 和输出 storage object。
- 缩略图产物必须可追溯到同一 job / source version。
- 复用 LW1A artifact ticket 和 Viewer，不创建 Blender 专用 Viewer。
- Viewer 显示 `QUICK_3D · BLENDER` 和“快速预览 / 低精度”。
- 不展示构件属性、构件树、工程审查或 BIM 精度承诺。

## 7. 前端

- OBJ / FBX / STL 的 preview-options 推荐 `BLENDER -> QUICK_3D`。
- 只有 provider 可用且用户有权限时，显示“生成快速预览”。
- 提交后显示排队/转换中，可手动刷新状态；不做过度轮询。
- READY 后使用现有 Viewer 打开。
- FAILED 显示业务化原因和“重试”，不显示本地路径/堆栈/命令行。
- 缩略图优先用于模型列表/详情，失败时回到模型类型占位，不影响主表可用性。

## 8. 固定样本与测试脚本

当前真实项目台账中 OBJ / FBX / STL 数量为 0。不要伪造真实项目验收。

新增：

`scripts/dev/check-bim-lw1b-blender-worker.sh`

脚本使用隔离项目和许可边界明确的 CC0 固定样本，至少验证：

1. Blender 未配置时 fail-closed，不创建假 READY。
2. Blender 配置有效时 capability 显示可用，但不返回可执行路径。
3. OBJ、FBX、STL 都会真实排队，worker 会产生有效 GLB 和 PNG。
4. HTTP 创建任务在转换结束前快速返回 `QUEUED`。
5. 重复/并发提交幂等。
6. 无效格式、超大、超时和转换失败进入 `FAILED`，不阻塞下一任务。
7. 重试新增 attempt，成功后只有一个 active GLB 产物和一个 active thumbnail 产物。
8. 后端重启/过期 lease 恢复可验证。
9. GLB 经受控 ticket 在 LW1A Viewer 中真实非空白加载。
10. 缩略图是可解码 PNG，不是空文件。
11. 源对象的 checksum / size / 版本未被改写。
12. 临时目录已清理，测试元数据已清理。

## 9. 必跑回归

```bash
./backend/mvnw -f backend/pom.xml -pl delivery-app -am -DskipTests package
corepack pnpm --dir frontend build
curl -fsS http://127.0.0.1:8080/actuator/health

bash scripts/dev/check-bim-lw1b-blender-worker.sh
bash scripts/dev/check-bim-lw1a-native-gltf-preview.sh
bash scripts/dev/check-bim-lw0-multi-provider-contract.sh
bash scripts/dev/check-8b-gd1-glandar-adapter-skeleton.sh
bash scripts/dev/check-m3g8-object-first-read-fallback.sh
bash scripts/dev/check-phase2-batch4-file-access.sh http://127.0.0.1:8080 admin 123456 503 506

git diff --check
```

如新增 V44，必须验证当前数据库与临时干净数据库。

## 10. 严禁

- 不修改 V43，不修改旧 Flyway。
- 不开发 IFC / RVT / NWD / NWC 新转换。
- 不开发构件属性、空间树、爆炸或正式 BIM 审查能力。
- 不修改葛兰岱尔 READY 产物和主链路。
- 不改 Hermes、语义索引、工程主数据、下载链路或 NAS 写能力。
- 不移动、删除、重命名或覆盖真实 NAS / MinIO 原始文件。
- 不返回 NAS 路径、bucket、object key、storage URI、Blender 路径、token、secret、SQL 或 raw row。
- 不修改 `docs/**`。
- 不提交 commit；由主 agent 验收后提交。

## 11. 交付

完成后覆盖写入：

`handoff/dev-agent/latest-report.md`

报告必须说明：

- 实际 Blender 版本与配置状态（不输出路径）。
- 真实转换的格式、输出体积、耗时和 Viewer 证据。
- job / attempt / artifacts 追溯证据。
- 失败隔离、重试、lease 恢复和临时清理结果。
- 范围边界：当前是固定样本验证，不是真实项目全量推广。
- 改动文件、验证命令、结果和未做项。

新增运行期文件、V44 和专项脚本必须纳入 Git 跟踪；无关 Hermes 文档不得纳入。
