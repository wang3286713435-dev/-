# Collab Viewer 进度、会话恢复与全项目搜索实施计划

日期：2026-08-20  
状态：待用户确认  
权威规格：`docs/superpowers/specs/2026-08-20-collab-viewer-progress-session-global-search-design.md`  
规格提交：`9edd082ce012e5b8614d08322e688aee76302e51`

## 1. 当前基线与已知根因

规划时只读核对到：

- 正式源码主线为 `/Users/vc/Documents/数字化交付平台`，规划快照 SHA 为 `d1d367fc7d400b18a1a8508b4187e3febecd117a`。
- 正式主线工作树保留 test-agent 报告及未跟踪构建目录，实施不得在该脏工作树直接开发。
- 现有 IFC 文件预览候选位于 `/private/tmp/zhuoyu-collab-ifc-preview-integration-20260819`，HEAD 为 `a3efc5e99016bb1a85a1fd0d53a9014fe6ca1728`；它只能作为行为参考，不能直接替换较新的 main。
- `packages/bim-viewer-runtime/src/viewer-bootstrap-channel.mjs` 当前只接受数字 `modelId/revisionId`，会拒绝后端已经下发的 `bmm_.../bmr_...` 不透明标识。
- 文件预览候选的 `BimLwV2Viewer.vue` 在重试时继续使用 `initialLaunch`，导致一次性启动码被重复兑换。
- Viewer 运行时已经有几何包下载和 Fragments 解析过程，但仍使用 `response.arrayBuffer()` 整体读取，页面只有文字和 spinner，没有统一的底部真实进度。
- Collab 搜索前端默认 `CURRENT`；统一后端 `projectedFileSearchPredicate` 当前只匹配 `original_name`，不能按数字 ID、稳定 UUID、不透明 ID 或平台编码查找。
- BIM-LW V2 当前任务投影能返回状态，但 `FileModelPreviewResult` 尚未暴露统一进度对象；若没有可靠持久进度，接口必须返回阶段而不是伪造百分比。

所有 SHA、正式 PID、JAR、Flyway 和运行开关在开始实施时必须重新读取。本节只是规划快照，不作为发布证据。

## 2. 完成定义

本批完成必须同时满足：

1. 文件管理器固定进行当前项目全局搜索，支持文件名、数字 ID、稳定 UUID、`lfh_...` 和 DataHub 权威平台编码。
2. 搜索结果携带命中信息和完整目录面包屑，点击能展开目录树并定位文件。
3. 双击 READY IFC 能使用不透明模型/修订标识进入 Viewer，不再报“Viewer 会话信息无效”。
4. 一次性启动码失败时，只重新申请并兑换一次新码，绝不重放旧码。
5. 转换阶段和 Viewer 加载阶段共用底部进度组件，但文案、数据来源和状态明确区分。
6. 有真实分母时展示百分比或数量；没有真实分母时展示不确定进度。
7. `CTXM-CD-ZJAZ-1#-MEP-11F.ifc`、数字 ID `18497` 和对应不透明文件标识完成真实浏览器验收。
8. 未经新批准不开启 Worker、Retry、Gateway、Submission 或 Activation，不扩展第二个模型。

## 3. 依赖与职责

```mermaid
flowchart TD
    B0["B0 干净最新 main 基线"] --> M1["M1 main 搜索和转换进度契约"]
    B0 --> V1["V1 Viewer 不透明标识"]
    V1 --> V2["V2 Viewer 加载进度"]
    B0 --> C1["C1 一次性启动码恢复"]
    M1 --> C2["C2 转换进度与轮询"]
    M1 --> S1["S1 全项目搜索"]
    V2 --> I1["I1 三端联合接线"]
    C1 --> I1
    C2 --> I1
    S1 --> I1
    I1 --> A1["A1 隔离与真实浏览器验收"]
    A1 --> R1["R1 main 正式发布裁决"]
```

职责：

- main：统一后端 DTO、查询实现、OpenAPI、可能的追加迁移、统一 JAR 集成和正式发布。
- 本任务：Viewer Runtime、Collab、共享前端适配和小程序兼容验证。
- 禁止双方同时修改同一生成契约；OpenAPI 生成结果由 main 的运行中候选后端产生，本任务只同步。

## 4. 所有任务共同规则

### 4.1 干净工作树

- 从实施时最新、已验收 main 创建新的 `codex/` 干净工作树。
- 先确认旧 IFC 预览候选中哪些提交已进入 main，再按 patch 内容移植剩余前端，不整段覆盖。
- 不在当前 `a31f` 脏工作树或 `/Users/vc/Documents/数字化交付平台` 脏 main 中写功能代码。
- 每次只暂存本批明确文件，禁止 `git add -A`、stash、clean、reset 或覆盖他人现场。

### 4.2 TDD

每一项行为按 `tdd-red-green-refactor` 执行：

1. 写一个能准确复现缺口的失败测试。
2. 单独运行，确认红灯来自目标缺口。
3. 写最小实现转绿。
4. 重构并再次运行聚焦测试。
5. 批次结束运行所属模块全量测试、类型检查和生产构建。

### 4.3 安全

- 每个请求重新检查员工、项目、文件、模型和修订绑定。
- 不透明 ID 只由后端编解码，前端原样传递。
- 一次性启动码、Viewer session 和产物 handle 不写入长期 URL、普通日志或本地持久存储。
- Viewer 消息必须校验精确 `targetOrigin`、会话标识和当前加载 generation。
- 搜索 SQL 参数化，并限制在当前项目。

## 5. B0：实施基线

### B0.1 只读复核最新状态

执行并记录：

```bash
git -C /Users/vc/Documents/数字化交付平台 status --short --branch
git -C /Users/vc/Documents/数字化交付平台 rev-parse HEAD
git -C /Users/vc/Documents/数字化交付平台 log -12 --oneline
```

同时只读记录正式 PID、JAR SHA、health、Flyway、Collab dist、Viewer 静态站 SHA，以及所有 BIM 转换开关。

退出门禁：最新 main、正式运行版本和 IFC 候选差异已明确；任何进行中的合并、冲突或版本迁移必须先由 owner 收口。

### B0.2 建立干净候选

- 基于最新 main 创建独立工作树和 `codex/collab-viewer-progress-global-search` 分支。
- 无损同步本规格与计划提交。
- 记录基线 SHA 和工作树初始 `git status`。

## 6. M1：main 后端窄契约

### M1.1 转换进度 DTO

main 负责修改：

- `backend/delivery-shared/.../bimlw/BimLwDtos.java`
- `backend/delivery-visualization-adapter/.../BimLwV2FilePreviewJobReader.java`
- `backend/delivery-app/.../BimLwV2FilePreviewApplicationService.java`
- 对应 OpenAPI 配置与测试
- `packages/platform-contracts` 的生成契约

先红后绿验证：

- `QUEUED/RUNNING` 返回阶段和最近更新时间。
- 只有持久化真实进度时返回 `progressBasisPoints/completedUnits/totalUnits`。
- `progressBasisPoints` 范围为 0–10000。
- READY、FAILED 和非活动状态不携带矛盾进度。
- 项目、模型、修订、job handle 必须保持精确绑定。

若 V2 台账没有持久进度字段，main 可使用实施时下一个空闲迁移给最新 attempt 增加最小进度快照；版本号必须由 main 重新计算。本任务不预占迁移版本，也不能用进程内缓存冒充可靠进度。

### M1.2 全项目搜索

main 负责修改：

- `backend/delivery-app/.../DataHubUnifiedFileQueryGatewayAdapter.java`
- 统一文件 DTO/OpenAPI 及相关测试

红绿用例：

- `scope=PROJECT` 不附带目录限制。
- 文件名模糊匹配。
- 纯数字精确匹配 `data_file_resources.id`，但必须同时校验 project。
- UUID 精确匹配 `asset_uuid`。
- `lfh_...` 先安全解码，再在当前项目精确匹配；伪造或跨项目句柄返回不可见。
- 平台编码由 DataHub 权威编码 resolver 查询；未分配编码的文件不生成假值。
- 搜索结果携带 `matchType/matchedValue/breadcrumbs`，不返回底层路径或对象定位。

若当前 DataHub 尚未落地文件级平台编码台账，先交付名称、ID、UUID 和 opaque ID 搜索；平台编码字段保持可空，并由 main 明确返回独立后续依赖，不能把项目编码或构件编码当文件编码。

### M1.3 main 交接门禁

main 返回：精确提交顺序、OpenAPI SHA、生成契约、后端测试、MySQL fresh/upgrade（若有迁移）、18184 隔离结果和 `NOT_RELEASED` 状态。所有 BIM 转换开关保持关闭。

## 7. V1：Viewer 不透明标识兼容

修改：

- `packages/bim-viewer-runtime/src/viewer-bootstrap-channel.mjs`
- `packages/bim-viewer-runtime/src/viewer-bootstrap-channel.d.ts`
- `packages/bim-viewer-runtime/test/viewer-bootstrap-channel.test.mjs`

红绿顺序：

1. 当前合法 `bmm_<64hex>`、`bmr_<64hex>` bootstrap 先失败。
2. 允许契约定义的数字或严格前缀不透明 ID。
3. 拒绝错误前缀、非法字符、空值、跨字段互换和超长标识。
4. 保持项目 ID、session 和 8+1 产物 handle 原有严格校验。

提交建议：`fix(viewer): accept contract-bound opaque model identities`

## 8. V2：Viewer 真实加载进度

### V2.1 提取进度状态机

新增：

- `packages/bim-viewer-runtime/src/viewer-load-progress.mjs`
- `packages/bim-viewer-runtime/test/viewer-load-progress.test.mjs`

红绿行为：阶段只能向前推进；百分比钳制；未知总量使用不确定状态；旧 generation 事件丢弃；READY/FAILED 为终态。

### V2.2 流式下载与运行时事件

修改：

- `packages/bim-viewer-runtime/src/main.js`
- Viewer 页面模板或样式文件
- Viewer 运行时测试

实现：

- `response.body` 可用时按 chunk 读取几何包，并结合 `Content-Length` 计算真实下载比例。
- 无流或无总长度时兼容回退 `arrayBuffer()`，只展示阶段和已读字节。
- Fragments `onProgress` 映射为解析进度。
- 构件索引、关系、颜色和最终渲染分别上报阶段，不伪造百分比。
- 页面底部渲染进度条、阶段、字节或构件数量；支持窄屏和 `prefers-reduced-motion`。

### V2.3 向父页面报告

扩展受控 MessagePort 协议：bootstrap 被接受后不立即关闭端口，而是返回一个可显式关闭的 Viewer connection；Viewer 只通过该端口发送带会话与 generation 的 `PROGRESS/READY/FAILED` 事件。页面切换、终态或组件卸载时双方关闭端口。父页面拒绝旧会话、旧 generation 和未协商端口的消息。

提交建议：`feat(viewer): report measurable model loading progress`

## 9. C1：一次性启动码恢复

修改候选中的：

- `collaboration-frontend/src/components/models/BimLwV2Viewer.vue`
- `collaboration-frontend/src/components/models/bim-lw-v2-viewer-file-launch.test.ts`
- `collaboration-frontend/src/views/ProjectFileModelPreviewView.vue`
- `collaboration-frontend/src/api/file-model-preview.ts`

设计为“启动码提供器”而不是固定 `initialLaunch`：

- 首次可消费父页面刚取得的启动码。
- 一旦兑换或 bootstrap 失败，该码立即从内存清除。
- 仅对明确的过期/已消费错误重新调用 `open-model-preview` 一次，取得新码。
- 权限撤销、项目会话失效、绑定不一致和产物缺失不自动重试。
- 第二次失败显示手动“重新打开”，点击时开启新的用户动作周期。

红绿用例必须证明旧码从不被第二次发送、自动重试最多一次、切换文件后旧请求无效。

提交建议：`fix(collaboration): reacquire consumed viewer launch once`

## 10. C2：转换进度页面

修改：

- `collaboration-frontend/src/components/models/file-model-preview-controller.ts`
- `collaboration-frontend/src/components/models/file-model-preview-controller.test.ts`
- `collaboration-frontend/src/views/ProjectFileModelPreviewView.vue`
- 新增共享展示组件 `BimProgressStrip.vue` 及测试

实现：

- 后端 `QUEUED/RUNNING` 继续使用现有可见时轮询；隐藏页面暂停，恢复立即补拉。
- 底部组件区分 `CONVERSION` 与 `VIEWER_LOAD`。
- 真实百分比显示 determinate progress；无分母显示 indeterminate progress。
- 8 秒无更新显示“仍在处理”；超过后端定义的陈旧门槛才显示“进度暂未更新”，不擅自判失败。
- READY 后停止转换轮询，申请新启动码并切换为 Viewer 加载进度。

## 11. S1：Collab 全项目搜索

修改：

- `collaboration-frontend/src/components/files/FileBrowserToolbar.vue`
- `collaboration-frontend/src/components/files/UnifiedProjectFilesCandidate.vue`
- `collaboration-frontend/src/api/unified-file-browser-read-port.ts`
- 文件状态、控制器和组件测试

红绿行为：

- 默认且固定 `PROJECT`，搜索请求不发送当前目录 ID。
- placeholder 为“搜索文件名、文件 ID 或平台编码”。
- 搜索结果展示命中类型、命中值和完整面包屑。
- 点击结果按面包屑逐层加载并展开树，再定位当前文件。
- 双击搜索结果复用同一 IFC 预览流程。
- 搜索清空后恢复此前目录，不把搜索路径写成当前目录。
- 项目切换和迟到搜索响应不能污染新项目。

提交建议：`feat(collaboration): search project files by name id and code`

## 12. I1：三端契约与界面适配

- 共享 TypeScript 契约只能从 main 候选的实时 OpenAPI 重新生成。
- DataHub 现有 Viewer 入口回归验证不透明 ID、一次性码和进度协议。
- 小程序只做契约兼容和窄屏进度展示；不复制搜索或 Viewer 业务规则。
- Collab 是本批首要真实验收终端。

门禁：共享契约、DataHub、Collab、小程序和 Viewer 的测试、类型检查与生产构建全部通过。

## 13. A1：隔离候选与真实验收

### A1.1 隔离后端

- 使用 18184 和独立候选数据库；若有迁移，验证正式当前版本到新版本及 fresh 全链。
- 不切换正式 8080，不写正式数据库，不修改正式 MinIO。
- 通过实时 OpenAPI 生成契约，并做敏感字段扫描。

### A1.2 真实浏览器

使用真实账号和项目 505 验证：

1. 以名称搜索 `CTXM-CD-ZJAZ-1#-MEP-11F.ifc`。
2. 以数字 ID `18497` 和实际 `lfh_...` 标识搜索。
3. 点击结果展开完整左侧目录链并定位文件。
4. 双击进入 Viewer；不再出现“Viewer 会话信息无效”。
5. 底部依次显示会话、下载、解析、索引、渲染和 READY。
6. 滚轮放大至单个构件，近裁剪不切掉目标。
7. 人工制造一次启动码过期，证明只重新申请一次新码。
8. 桌面与移动窄屏控制台错误均为 0。

### A1.3 清理

只按本轮 run-id 清理候选 PID、数据库、临时凭据和静态预览目录。正式 READY 和 MinIO 产物不在清理范围。

## 14. R1：正式发布

只有 A1 全绿后才交 main：

- 精确提交顺序和 clean worktree。
- 后端、OpenAPI、三端和 Viewer 测试计数。
- 候选 JAR、Collab dist、Viewer 静态站 SHA。
- 数据库迁移与回滚证据（若有）。
- 正式开关仍关闭的证据。

main 负责统一后端、Flyway、JAR 和 8080 的正式裁决；本任务可在后端发布完成后按已授权范围发布 Collab/Viewer 静态制品。发布后必须重新验证正式 PID、JAR SHA、health、Flyway、静态 SHA、搜索和首模型 Viewer。

## 15. 停止条件

出现以下任一情况立即停止并报告：

- main 基线发生未审计的迁移或接口漂移。
- 数字 ID、opaque ID 或平台编码跨项目命中。
- 启动码可能被重放或出现在日志、Referer、长期 URL。
- Viewer 进度来自估算或假数据却以确定百分比显示。
- 候选测试需要开启正式 Worker、写正式 MinIO 或扩展第二个模型。
- 正式发布后 PID、JAR、Flyway、健康状态或静态制品与清单不一致。
