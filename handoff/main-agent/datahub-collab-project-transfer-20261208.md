# DataHub × Collab 项目归档与接手说明

更新时间：2026-12-08（Asia/Shanghai）
性质：开发源码归档与新 agent 接手基线；不是生产发布单或正式验收结论。

## 1. 接手结论

DataHub 与 Collab 是一套项目平台的两个工作界面，源码位于同一个 Git 仓库。DataHub 管项目主数据、成员授权和文件治理；Collab 承接项目内的协作、文件操作和模型查看。两端通过同一个后端、同一项目编号和同一权限事实源连接，不能各自复制项目或员工权限。

本次归档固定当前开发工作树的完整内容，包含 DataHub、Collab 前端、共享后端、NAS 只读文件读取、内网上传、通知、Mac IFC Worker 和 fragments Worker 相关改动。提交只代表代码快照已经存档；它不代表这批代码已经整体构建、发布或通过真实员工验收。

新接手者应先从归档分支进入，再核实生产环境和代码差异。不要从主 checkout 的未提交状态覆盖本归档。

## 2. 平台分工与连接关系

| 部分 | 主要职责 | 代码入口 | 权威边界 |
| --- | --- | --- | --- |
| DataHub | 项目目录、项目资料、成员与权限、文件治理和对象化状态 | `frontend/`；后端 `delivery-data-steward` 等模块 | 项目编号、员工身份、成员关系与治理台账的权威界面 |
| Collab | 单项目工作区、文件浏览/搜索/版本/上传、协作入口及模型查看入口 | `collaboration-frontend/`；后端 `delivery-collaboration` | 使用 DataHub 的项目编号和权限；不创建第二套项目或员工授权体系 |
| 共享后端 | 鉴权、项目权限、文件 API、上传/通知、治理和模型任务编排 | `backend/delivery-app/` 组装 `backend/delivery-*` 模块 | 当前部署形态为模块化单体；变更需按一个后端版本核对 |
| NAS | 公司项目源文件 | 由服务端受控挂载读取 | 原始文件是源数据；归档和应用开发不搬移、改名、覆盖或删除源文件 |
| MySQL | 项目、人员授权、文件目录/版本、任务及审计记录 | 共享后端访问 | 是平台业务台账；不可用全库清空代替项目范围治理 |
| MinIO | 文件版本和轻量化成果的对象副本 | 共享后端访问 | 是平台对象存储；浏览器不持有桶写凭据 |
| IFC Worker / Viewer | 将授权版本转换成可预览成果，并在 Collab 打开 | `backend/**/bimlw`、`backend/**/visualization`、`workers/**`、Viewer 静态资源 | Worker 健康、租约、转换结果和 Viewer 页面是不同验收点 |

典型员工流转如下：

```mermaid
flowchart LR
  A[DataHub 项目与成员授权] --> B[同一 projectId]
  B --> C[Collab 项目工作区]
  C --> D[files-v2 文件目录与版本]
  D --> E{当前版本位置}
  E -->|对象已就绪| F[MinIO 受控读取]
  E -->|尚未对象化| G[NAS 当前文件只读读取]
  C --> H[上传：同源签发 + 内网分片 + 服务端完成版本]
  H --> I[上传者通知]
  C --> J[选择固定 IFC 版本]
  J --> K[单槽 Mac Worker]
  K --> L[READY 成果绑定原文件版本]
  L --> M[Collab Viewer]
```

### 关键接口与状态语义

- Collab 的项目文件 API 位于 `/api/collaboration/projects/{projectId}/files-v2/...`，目录、搜索、详情、上传会话、分片、完成、版本和文件访问都由后端校验当前用户与项目权限。
- 办公室上传使用服务端签发短时 grant 的同源流程，再把分片发往 `files-lan.zhuoyusmart.top` 专用入口。该入口只承接受限上传/文件传输请求；浏览器不直写 MinIO，也不把授权失败静默降级为公网写入。
- 文件通知由上传完成后的后端状态触发；前端刷新通知不能伪造“已上传”或“已入库”。
- 未对象化文件的可用性来自当前 NAS 文件只读读取路径，不等于对象化完成。NAS 读取链路与 MinIO 对象链路必须分别展示和验收。
- 模型任务应绑定固定文件版本。转换任务完成、产生 READY 指针、Viewer 真正显示几何是三个不同状态；只看到“可预览”按钮或 READY 状态不足以证明真实 Viewer 验收通过。

## 3. 归档位置与 Git 基线

- 归档源码工作树：`/Users/vc/.codex/worktrees/datahub-maintenance-entry-20261104/数字化交付平台`
- 归档来源分支：`codex/datahub-maintenance-entry-20261104`
- 归档前 HEAD：`90dc9e8a702a9121931517131051d40a62e5092c`
- 新接手分支：`codex/datahub-transfer-20261208`
- 归档 tag：`archive/datahub-collab-20261208`
- 独立 Git bundle：`/Users/vc/.zhuoyu-delivery/archives/datahub-collab-20261208.bundle`，哈希保存在同名 `.sha256` 文件。
- 同期主 checkout：`/Users/vc/Documents/数字化交付平台`，当时在 `main`、HEAD `091b03d7b704b782f3937c444f0a3727d3c2b2e6`，且有本地未提交文件。
- 归档分支与该 `main` 共同祖先之后的提交数量分别是 `main` 634 个、归档分支 269 个。两线已经明显分叉，禁止直接把归档分支整体合并或重置到主 checkout；需要先做提交/文件级差异审查。
- 上述 tag、新接手分支和 Git bundle 均应指向本次最终归档提交；提交 SHA 以仓库实际 `git log` 为准。
- 本次只做本地 Git 归档，不推送远程仓库。

## 4. 当前代码快照包含什么

归档前 `git status` 显示 78 个已跟踪改动和 61 个未跟踪条目；未跟踪目录在状态输出中按目录合并显示。纳入两份本次交接文档后，暂存快照为 176 个文件路径，其中 80 个修改、96 个新增。主要分组如下：

1. **NAS 与文件可用性**：当前 NAS 文件只读访问、源文件身份/代次固定、目录读取、接入续租和故障重试、Office 预览处理。
2. **Collab 文件链路**：版本显示、整窗拖放/上传队列、流式校验、内网上传 grant/分片、上传通知、NAS-only 文件的预览与下载入口。
3. **模型协作链路**：文件版本预览 API、项目轻量化看板、READY/失败/重试状态表现、Mac 单槽执行所有权与租约/恢复、任务路由及终态证据。
4. **Worker 辅助工具**：`workers/mac-bim-node/` 的分阶段与容器缺席验证脚本，以及 `workers/bim-fragments-worker/` 的候选处理与探测调整。
5. **回归代码**：本批包含多处单元/契约测试文件，但归档操作本身没有重新运行测试或构建。接手者须按当前统一代码快照重新确认构建和隔离验收结果。

该清单描述 Git 工作树的内容，不说明每项已发布。每项能力在进入正式环境前，需重新对齐实际版本、配置开关、API 兼容性、权限和现场运行证据。

### 已发现的跨工作树 API 差异

Collab 会话在另一工作树 `/Users/vc/.codex/worktrees/collab-temp-formal-release-20261105/数字化交付平台` 检查时，报告 `CollaborationFileModelPreviewController` 尚未接收 `expectedSourceRevisionId`，并且未找到项目级 `/bim-lw/activity` 与上传通知 Controller。**本归档分支的当前源码不同**：预览 `open/status/retry` 已接收并传递固定源修订，`uploadnotifications/CollaborationUploadNotificationsController` 已加入；本分支源码检索仍未找到 `/bim-lw/activity` Controller。两份文档针对的分支快照不同，接手时先比对 commit，再核对 API 契约和生产 JAR，不要将一个工作树的源码结论套到另一工作树或线上。

## 5. 最新可引用的正式快照

以下是 Main 会话于 **2026-12-04** 回报的最后一次明确正式读回，不是本交接日现场探测：

- 共享后端 JAR 标识 `4a10e8a7`，监听 `8080`；数据库迁移为 `V122`，回报为 118 成功、0 失败。
- DataHub 登录页读回 200，匿名身份查询按预期返回 401。
- Collab 静态版本标识 `0e8da5da`，Viewer 静态版本标识 `d54…`。
- IFC 平台配置 `GENERAL 2026120301` 曾按当次批准开放；当时复核了 Mac 单槽。

现场当前状态必须重读。尤其应核对 8080 进程/JAR、DataHub 与 Collab 静态指针、Viewer 版本、配置开关、Flyway 状态、活动上传/Worker 租约、数据库与对象计数。这里不把 12 月 4 日快照标成“当前”。

## 6. 后续开发路线

### P0：接管并重新建立事实基线

1. 确认新 agent 使用归档 tag/分支及其独立工作树，运行 `git status` 并保留归档提交。
2. 先读本文件、配套 Collab 交接、`README.md`、`PRODUCT.md`、`docs/03-architecture-and-system-design.md`、`docs/12-api-contract-and-maintenance.md` 和本批代码。
3. 只读核实 DataHub/Collab/Viewer 的实际部署版本、共享后端、配置、数据库迁移、文件任务和对象状态；记录“读到的事实”与“历史回执”来源。
4. 对照当前正式源码和归档分支，形成差异清单。由于两分支已经分叉，先做小范围合并计划，不直接重置或全量合并。

**完成标准：** 新接手者能指出当前正式代码、归档代码和未发布候选各自的版本与边界，且基线核对没有写入正式数据。

### P1：收口文件可用性与统一权限

1. 以一名普通员工验证：只显示加入的项目；切项目后旧请求和旧文件句柄失效。
2. 覆盖全项目搜索、目录定位、对象化文件预览/下载、NAS-only 文件只读预览/下载、同名新版本上传、权限拒绝与通知已读。
3. 逐请求确认办公室上传使用内网入口；上传分片、校验、完成和版本写入使用同一会话/幂等语义。
4. 将 DataHub 的治理状态与 Collab 文件操作统一到同一项目/文件/版本事实，避免两端计数口径不一致。

**完成标准：** 普通员工真实会话可跑通读取与上传闭环，错误权限不能跨项目读取，未对象化状态清楚且不伪报已入库。

### P1：Worker 稳定性与独立故障边界

1. 审查本批 Mac Worker 代码与当前正式 JAR/启动配置的差异，优先验证机器身份、单槽、租约续期、fencing token、断点恢复和终态清理。
2. Worker 离线时只停止领取/转换并显示明确状态，不能拖垮登录、项目列表或普通文件访问。
3. 对“转换成功但 READY 尚未持久化”“旧租约迟到提交”“宿主身份变化”等状态加隔离回归，保证重启后可确定恢复而不重复提交副本。
4. 将 Worker 健康、活动任务、队列等待、最近心跳和最后错误做成可读的运行状态。

**完成标准：** 至少完成一次断点恢复和一次失效租约拒绝的隔离证据；正式任务不被重新导入，NAS 源文件不被修改。

### P2：IFC 轻量化到 Viewer 的真实闭环

1. 从 Collab 选中有权限的已入库 IFC 固定版本，提交一个任务并显示真实排队/转换进度。
2. Worker 完成后，将 READY 成果绑定到输入文件版本；再次打开同一版本时复用现有成果。
3. 双击进入 Viewer，确认实际模型几何、楼层/构件树和基础交互能够加载；静态页面、任务终态和真实模型出图分开记结论。
4. 先通过隔离/合成模型和正式样本只读验收，再考虑扩大范围；默认策略、批量重跑与新增 Worker 是独立变更。

**完成标准：** 一名普通项目成员能够从固定 IFC 版本走到 Viewer 中真实可见的模型；失败能保留输入与断点并明确恢复路径。

### P2：精简平台体验

- DataHub 首页聚焦项目新增/列表、项目进度和文件治理摘要。
- Collab 聚焦项目协同、文件工作区、通知/上传队列与模型入口。
- 不重复放置第二套文件管理器、项目权限菜单或后台 Worker 按钮；只有后端实际支持的动作才展示。

### P3：形成可交付的日常运营基线

- 建立最小可用的登录、文件、Worker、Viewer 健康/告警面板。
- 固化短维护、单实例发布、静态版本切换、读回和回退步骤。
- 按员工实际使用逐项决定是否保留经营数据、复杂治理菜单和自动化功能；先有明确场景再开发。

## 7. 交接操作约定

- 首选归档 tag/新接手分支创建独立工作树；不要在有未提交文件的 `main` checkout 上继续本项目。
- 不把“已编译”“候选生成”“静态入口可开”写成“正式可用”。分别记录本地、隔离、正式和员工浏览器验收。
- NAS 是原始项目文件源。代码归档或 Worker 故障排查不得移动、覆盖、改名、批量重扫或删除 NAS 文件。
- MySQL 和 MinIO 是共享正式数据边界。未经单独核实项目范围与备份，不清库、不清桶、不迁移、不重导入。
- 单 JVM 后端不能依赖并行启动第二个正式实例完成发布；所有正式切换都要先检查活动上传、任务租约和回退定义。
- 本次归档未运行构建、测试、正式浏览器操作、服务切换或数据库写入。

## 8. 代码导航

- DataHub 前端：`frontend/`
- Collab 前端：`collaboration-frontend/`
- 统一后端启动/组装：`backend/delivery-app/`
- 项目与文件治理：`backend/delivery-data-steward/`
- Collab 文件和权限入口：`backend/delivery-collaboration/`
- 核心账号、权限和通知：`backend/delivery-core/`
- 文件上传内网入口：`backend/delivery-app/src/main/java/com/zhuoyu/delivery/integration/collaboration/officeupload/`、`infra/office-file-ingress/`
- 上传通知入口：`backend/delivery-app/src/main/java/com/zhuoyu/delivery/integration/collaboration/uploadnotifications/`
- IFC 任务与存储适配：`backend/delivery-app/`、`backend/delivery-visualization-adapter/`
- fragments Worker：`workers/bim-fragments-worker/`
- Mac Worker 辅助程序：`workers/mac-bim-node/`

配套 Collab 交接文档：[`collab-platform-handoff-20261208.md`](collab-platform-handoff-20261208.md)。本次提交 SHA、归档 tag、Git bundle 校验值与新接手 thread ID 随归档交接结果提供；新 agent 的第一项工作是按 P0 建立只读现场基线。
