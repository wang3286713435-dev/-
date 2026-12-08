# Collab 平台交接说明

日期：2026-12-08（Asia/Shanghai）
接手对象：负责 Collab 平台的下一位工程 agent
工作树：`/Users/vc/.codex/worktrees/collab-temp-formal-release-20261105/数字化交付平台`
分支：`codex/collab-temp-formal-release-20261105`

## 先读这段：状态口径

本文根据当前本地源码与已归档的正式回执整理。**本次没有连接生产环境；文中最后一次有凭据的正式运行状态截至 2026-12-04 02:00 左右，不代表 12-08 的实时状态。** 开始任何改动、验收或发布前，重新核对正式 Collab 静态指针、Viewer 入口、后端进程/JAR、队列及 GENERAL 批次。不要从本地候选、旧对话、页面截图或历史 SHA 推断今天仍在运行。

本工作树原本已有大量未提交修改。本交接只新增本文档；不要清理、覆盖、重置、暂存或提交其它改动。`collaboration-frontend/README.md` 中的旧 Gate A / Viewer 关闭描述已过时，不能代替下面的代码和正式回执。

## Collab 与 DataHub 的边界

- **DataHub** 负责项目/空间管理、资产目录和进入项目协作的上游入口；**Collab** 提供员工项目工作区、项目成员权限、文件/版本管理、协作页面和轻量化预览入口。Collab 不应另造一套项目授权，也不应把 DataHub 的登录态、数据库、文件票据或模型会话直接混为一谈。
- 归档仓库本身同时包含 `collaboration-frontend/` 与 `backend/delivery-collaboration/`；DataHub 与 Collab 是同一 Git 仓库的不同工作树/分支，不是两个独立 Git 仓库。静态前端仍有各自发布指针。后端和生产切换由 Main 统筹；Collab 前端负责消费固定项目/版本接口并呈现工作流。交接时应写明工作树、分支和文件责任，不要称作“跨仓复制代码”。
- Collab 工作区按**当前项目**显示队列与结果，不把多个项目拼成一个员工全局队列。任何跨项目搜索或队列聚合都需要新的、明确的服务端契约，不可由前端拼接。

## 产品目标与页面行为

员工在当前项目中，只能看到其有权限访问的模型文件。双击行为由该文件的当前固定源修订和服务端权限决定：

1. 当前版本已有完整 `READY` 轻量化成果：在新标签打开只读 Viewer，绑定精确源修订；原文件列表继续可用。
2. 尚未轻量化且该员工/项目确有 `SUBMIT_LIGHTWEIGHT` 权限：显式提交一次；已排队/运行的同版本不得重复提交。提交以服务端返回的结果为准，不能仅凭前端显示“已加入队列”。
3. 无权限、源修订漂移、文件未形成可读的固定源版本、状态未知或服务端拒绝：显示准确状态，不擅自入队、不降级到旧 Viewer、不把普通文件 `AVAILABLE` 当作轻量化 `READY`。

当前模型列表是项目范围、支持服务端关键词/分页；列表入口见 `collaboration-frontend/src/components/models/ProjectModelFilesInventory.vue` 与 `project-model-file-inventory-controller.ts`。文件管理器入口还会检查 `bimPreviewReadyRevisionId` 与当前文件修订一致。详情/固定版本预览也必须保留 `expectedSourceRevisionId`，不可指向“最新版本”替代用户选中的版本。

## 顶栏队列与通知

`collaboration-frontend/src/components/WorkspaceShell.vue` 在项目公共顶栏挂载一次 `WorkspaceIfcActivity`，因此切换同一项目内的页面仍可看队列入口。组件依据当前工作区、登录代次和 FILE/BIM 权限显示内容，项目切换或会话失效时清理旧状态。

- 轻量化活动：`GET /api/collaboration/projects/{projectId}/bim-lw/activity?limit=20`。响应项目标识必须匹配；状态为 `QUEUED`、`RUNNING`、`READY`、`FAILED` 或 `CANCELLED`。缺少真实持久进度时显示空值，不造百分比。队列轮询：活跃时约 8 秒、无活跃任务时约 25 秒；页面隐藏时暂停。
- 文件通知：`GET /api/collaboration/projects/{projectId}/files-v2/notifications?limit=20`、`GET .../notifications/unread-count`、`PATCH .../notifications/{id}:read`。已读状态由服务端持久化，写操作使用既有 CSRF。文件通知菜单和轻量化队列/结果菜单在 `FileActivityMenus.vue` 中组合。
- 转换成功/失败的提示以活动接口确认的真实终态为依据；不以源站请求、前端 Promise 完成或上传完成事件冒充转换成功。接口不可用时显示不可用/重试，不保留旧项目的数据。
- 顶栏队列/通知按当前项目和本人权限读取，不等于跨项目队列。消息列表与轻量化活动是两个服务端数据来源，不能假造统一未读数。

相关前端：`collaboration-frontend/src/components/models/WorkspaceIfcActivity.vue`、`ifc-activity-feed.ts`、`collaboration-frontend/src/api/ifc-activity.ts`、`collaboration-frontend/src/api/file-notifications.ts`。

**当前工作树的后端源码对照缺口：**本次 Collab 工作树搜索没有定位到项目级 `/bim-lw/activity` 与 `/files-v2/notifications` 的对应 Controller。DataHub 归档工作树另有跨分支候选 `backend/delivery-app/src/main/java/com/zhuoyu/delivery/integration/collaboration/uploadnotifications/CollaborationUploadNotificationsController.java`，可作为文件通知来源线索；它不是本工作树已核实的源码，也不证明当前运行 JAR 已包含它。接手时需分别核对文件通知 Controller 和轻量化 `/bim-lw/activity` 的实现/权限/实际运行 JAR，不能把两者视为同一个端点或因此新增重复通知存储。

## 轻量化与 Viewer 接口

### 提交和状态

- 文件预览状态只读：`GET /api/collaboration/projects/{projectId}/files-v2/files/{fileId}/model-preview-status?expectedSourceRevisionId=...`。
- 显式提交：`POST /api/collaboration/projects/{projectId}/files-v2/files/{fileId}:open-model-preview`，带选定的 `expectedSourceRevisionId`。重试是独立的显式动作，必须绑定预期源修订及失败任务，不能把普通双击重放成无限重试。
- 模型页现有列表/激活动作还使用 `/api/collaboration/projects/{projectId}/bim-lw/ready-models`、dashboard 和项目模型清单接口。所有动作由服务端返回的 `allowedActions` 决定。
- 文件上传 `AVAILABLE` 只代表上传链结束；只有当前文件修订和对应物理对象都通过轻量化服务校验后，才能展示转换 `READY`。普通新 IFC 上传、版本晋升和轻量化提交是不同事务/状态机，不要把新上传成功当作已有可预览成果。

当前工作树里的 `CollaborationFileModelPreviewController` 的 `status/open/retry` 方法签名没有接收 `expectedSourceRevisionId`，而前端调用会带该字段。本地服务层可能仍按当前文件状态工作，但不能仅凭 URL 带了这个字段就声称后端绑定了所选修订。发布或改这条链前，应以 Main 指认的运行 JAR/API 契约核实；如后端未真正检查，先补固定版本服务端校验与冲突测试。

### Viewer 短会话

Collab 员工 Viewer 通过固定模型/修订的 launch → exchange → catalog → artifact 读取链路：

```text
POST /api/collaboration/projects/{projectId}/bim-lw/models/{modelId}/revisions/{revisionId}/viewer-launches
POST /api/collaboration/projects/{projectId}/bim-lw/viewer-launches:exchange
GET  /api/collaboration/projects/{projectId}/bim-lw/viewer-session/artifacts
GET|HEAD /api/collaboration/projects/{projectId}/bim-lw/viewer-session/artifacts/{artifactHandle}/content
```

短会话固定员工、项目、模型、修订、成果集摘要及权限；内容读取通过 `X-Zhuoyu-BIM-Viewer-Session` 传递短会话，Viewer 内容请求不带 Collab Cookie。不得把会话、句柄、权限或 API origin 放 URL。权限由服务端重新核验，不能只靠前端隐藏按钮。

`VIEW_MODEL` 只允许读取几何槽。`VIEW_COMPONENT_LIST` 才允许目录所需的真实 `COMPONENT_INDEX` 与 `RELATIONS` 两槽；`VIEW_COMPONENT_PROPERTIES` 控制属性读取。不能自行拼造缺失槽句柄或将一种会话的句柄用于另一项目/修订。原始 IFC 文件下载票据也不是 Viewer 成果票据。

常见入口源码：`collaboration-frontend/src/api/models.ts`、`project-single-viewer-bootstrap.ts`、`project-overlay-source.ts`、`project-overlay-bootstrap.ts`、`collaboration-frontend/src/views/ProjectFileModelPreviewView.vue`；后端路由在 `backend/delivery-collaboration/src/main/java/com/zhuoyu/delivery/collaboration/model/CollaborationBimLwV2ViewerController.java` 和 `.../file/CollaborationFileModelPreviewController.java`。代码在当前工作树可见，不代表与线上 JAR 相同。

### 统一 Viewer 的实际范围

用户的目标是全平台共用 Viewer 核心，但“全平台已统一”并没有被 Collab 这份回执证明。最后可定位的 Collab 正式员工配对是 Viewer `viewer-0.4.0-d54dde42b949209d`；Collab 单模型及已验的福城南叠图配对到该员工接收器。DataHub 数字孪生、小程序、标准公开分享、独立 COS 分享分别有各自宿主和身份/访问协议，必须由对应维护方逐入口配对和验收；员工会话与公开分享/COS 会话不可互换。若更换核心，要核 build ID、共同 ESM/CSS/Worker 摘要与各宿主实际请求，不可只看页面显示版本或本地构建目录。

员工版几何慢、构件目录超时、属性加载等已出现过多轮诊断。只可引用具体单轮浏览器回执，不把历史 HTTP 200 或源站已发送字节数说成浏览器已完整读取/模型已就绪。没有同一修订、同一几何 SHA、同一设备和冷/热缓存条件下的实测，也没有经验证的 Viewer 内网通路；“内网一定比 COS 快”目前不是验收结论。

## 轻量化运行与普通 IFC 入库

- 正式业务约定是已批准项目中有权限员工显式提交，共用一台 Mac、全局并发 1。Mac 转换、槽位、真实 attempt、成果集和发布流程由 Main 后端维护；Collab 只提交固定源并读取服务端活动。不得另造前端锁，也不得以排队 UI 绕过服务端准入。
- 最后记录的全项目显式提交批次为 `2026120301`，但 2026-12-08 的实时批次、项目成员、准入、Mac 槽状态均须现场读取。项目批次不是永久权限，也不允许使用福城南/ C 塔白名单替代当前正式判定。
- C 塔历史 IFC 的 `text/plain` 处理曾通过**精确版本/物理对象 pin、受限头部探测、事务内核验及转换资格**，并对 66F 原版本成功验收；这不等于所有 `.ifc`/`text/plain` 自动通过。不得手改 MIME、文件版本或存储对象，不得凭扩展名开放转换。
- 新入库 IFC 的扫描、固定对象校验、当前源修订、提交及版本晋升各自需通过服务端流程。已存在转换成果应复用；禁止为验证重传/重转已有成果，禁止启动 Windows Worker。

## 最近一次有凭据的正式状态

以下是**历史快照，不是当前运行状态**：

- 2026-12-04 01:58:53 北京：正式 Collab 保留，静态首页摘要 `0e8da5da09809a797a7e5c95e9a9b7ecad02befae4eae3857ac2b0fe89c52dca`，Viewer 为 `viewer-0.4.0-d54dde42b949209d`，后端 JAR `4a10e8a7f4f2bc6e68608ecb759e28f668ecf3c1b2686da80f3bcb41d8b67d20`，当时 V122、118 次迁移成功/0 失败。正式发布回执：`/Users/vc/.zhuoyu-delivery/candidates/mac-ifc-platform-20261202-7ZBqFb/formal-preparation-20261202/integrated-0e8da5da-v122/launch-plan/final-live-readback.json`，SHA-256 `4606d9fcb20566b84391d60ac4f95c7b54812a9ddc44aedf213d65960a6fc051`。
- 对应普通员工验收：`handoff/main-agent/all-project-ifc-formal-acceptance-20261204.md`，SHA-256 `2d884aed60e6b98d2caf3563fcaef8ad5b5ebbc07d148adca12f7df7e2f3862a`。福城南 B2 原修订 `116068`/成果集 `5`，以及 C 塔 66F 原修订 `125107`/成果集 `7`，均只读验收；实际新标签、几何、构件树、同一选中构件属性和顶栏跨页队列/完成通知通过。66F 的一次转换是之前唯一提交；验收未重提/重转。该回执也记录了当时观察到的渲染耗时，但不是统一设备基准。
- 上述发布/验收只证明当时的 Collab 员工路径及两项样本，不证明 12-08 仍指向同一版本，不证明所有项目已核验，也不证明 DataHub、小程序、标准分享或 COS 同版。

## 改动、构建与检查入口

当前分支和工作树见本文头部。前端目录为 `collaboration-frontend/`；常用命令：

```bash
cd collaboration-frontend
pnpm test
pnpm typecheck
pnpm build
pnpm check:entry
```

发布候选应走 `pnpm build:formal` 和既有封包/资产保护流程；不能拿普通本地 `dist` 覆盖服务器目录。有关上传/版本、队列、Viewer 会话、文件状态和顶栏的定向测试可按同名 `src/**/*.test.ts` 文件运行。前端当前 Vite 代理和端口以 `collaboration-frontend/vite.config.ts` 现场为准。

共享后端位于 `backend/` 多模块 Maven 工程；服务源码测试入口通常为 `cd backend && mvn -pl delivery-app -am test`。这只是开发验证命令，运行/部署 JAR、数据库迁移和 Mac Worker 都归 Main。不要为前端问题启动正式服务或更改正式数据库。

## 接手优先顺序

1. **建立今天的基线**：只读确认当前 Collab 根页/项目页静态摘要和 vhost 指针、Viewer 版本化入口与 Worker、8080 PID/JAR/健康与迁移、GENERAL 批次、权限边界、队列/lease/cleanup 和成果集 5/6/7。与最后回执有差异就以当前实况为准，并记录新鲜回执。
2. **保全用户工作树**：先看 `git status` 与 diff，当前已有大量未提交文件。定位需要改的具体模块；不得整体 reset、覆盖或提交其它人的工作。优先接手一个明确文件/模块并跑其定向测试。
3. **遇到 Viewer 或慢加载问题**：固定源修订和成果摘要；分开记录 HTML/JS/Worker 导航、资源状态与字节、客户端 EOF/错误分类、画布出画、目录、点选、属性。源站 HTTP 200 和 body_bytes_sent 不是浏览器完整读取证据。先复用原 5/6/7，再决定是否需要任何新样本。
4. **改顶栏/搜索/双击**：跨页面队列必须保持当前项目隔离、真实服务端进度和终态；双击只允许当前版本 READY 打开新标签，未 READY 时只走显式且幂等的提交；保留原页面、权限和现有文件/上传/Office/通知能力。
5. **发布**：Main 负责后端、数据库、转换槽、跨端/静态指针和回退守卫；Collab 维护者仅提供经审核的前端候选及精确 delta。发布前现场封存当前指针和回退目标，逐项保留历史哈希静态资源、Office/上传 Worker 与其它入口。发布后需真实员工页面验收并由 Main 出正式读回；本地测试/静态 HEAD/匿名首页都不算正式验收。

## 必须保持的边界

- 本次交接没有提交 Git。Collab 原工作树已有的其它改动不属于本文档这次新增范围，也不要混入本文档变更。后续若新 agent 收到针对 Collab 工作树的明确提交任务，应按当次授权和具体文件范围处理；生产发布、数据库/对象存储写入与静态切换仍由当轮职责人统筹。
- 不重传/重转已经有成果的 B2、66F 或其它模型，不启动 Windows，不复用过期发布守卫、旧 6d5/52167 回滚脚本或历史 GENERAL 授权状态。
- 不在交接文档、浏览器回执、命令输出中记录密码、Cookie、CSRF、短会话头、artifact handle、原始 IFC 或构件属性值。
- 若 DataHub、Viewer 或本地候选的内容需要更新，以各自维护者给出的新鲜文件/摘要和当轮正式回执为准；不要把本文件里的候选路径当作线上入口。

## 依据

- `handoff/main-agent/all-project-ifc-release-20261202.md`：全项目 IFC 范围、双击/队列/Viewer契约及历史决策。
- `handoff/main-agent/all-project-ifc-formal-acceptance-20261204.md`：最后一轮有凭据的 Collab 员工正式浏览器验收。
- `docs/superpowers/specs/2026-11-25-unified-viewer-platform-design.md`：全平台 Viewer 统一目标及各宿主身份/分享/性能验收要求；是设计，不是完成证明。
- 本工作树中的当前实现：`collaboration-frontend/src/components/WorkspaceShell.vue`、`components/models/WorkspaceIfcActivity.vue`、`components/files/FileActivityMenus.vue`、`api/ifc-activity.ts`、`api/file-notifications.ts`、`api/file-model-preview.ts`、`api/models.ts`，以及对应后端 Controller。开发者必须在开始改动时复核这些文件与线上基线的差异。

**无需在 DataHub 工作树中复制 Collab 源码。** 两份工作树属于同一 Git 仓库但可能位于不同分支；配对总交接应互相引用文档，并按新任务指定的集成方式同步分支变更。文件通知候选 Controller 与 `/bim-lw/activity` 需分别核对实际运行包。
