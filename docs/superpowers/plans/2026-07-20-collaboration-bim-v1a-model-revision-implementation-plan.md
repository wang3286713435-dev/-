# 卓羽项目协同 BIM-V1A 模型版本与经营边界实施计划

更新时间：2026-07-21

文档状态：`APPROVED`；用户已确认任务图并授权启动 Loop A，合包与正式发布仍按独立门禁执行

来源规格：`docs/superpowers/specs/2026-07-20-collaboration-model-revision-business-boundary-design.md`

用户确认时的规格提交：`618c8cbcd158d52bbae16383464fcb9039ce682d`；确认状态和上传头澄清随本计划一并提交

规划时观测主线：`33e1293bf4e3f19d1823582dd4826f6aa1a4dbde`

实施基线：`main@65be324ce2a6de49459cec1d1bd85d55c53df2b3`，已由 2026-07-21 多分支集成门禁冻结

正式发布状态：`NOT_STARTED`；本计划固定“先报告，不直接发布”

## 1. 本批完成后用户能做什么

本批代号为 `COLLAB-BIM-V1A`。完成后，卓羽项目协同 Web 将具备四个真实业务入口：项目文件、模型协同、模型版本历史和项目经营。

- 项目员工可以访问当前项目的普通文件，完成预览和下载。
- 项目员工可以明确选择“新增模型”或“上传新版本”，每次上传都会留下版本、上传人、时间、备注和处理状态。
- 新版本处理失败时，旧的可用版本仍然可以查看；旧版本不会被覆盖。
- 项目有工程树业务节点时，新模型可以选择挂入节点；只有自动 ROOT 或没有节点时不显示选择器。
- 项目负责人可以维护预算、合同额、已回款等现有经营台账；普通员工的接口响应中不包含这些字段。
- 模型 Viewer、下载票据和历史版本都绑定明确的 `revisionId`，成员撤权后旧票据立即失效。

本批不做质量问题页面、构件差异对比、小程序、企业微信和新财务系统。质量问题将在稳定的 `revisionId` 形成后另开 `COLLAB-ISSUE-Q1`，避免先做假页面或把问题错误地绑在文件名上。

## 2. 用最简单的话理解底层关系

| 名词 | 简单解释 |
|---|---|
| 逻辑模型 `modelId` | 员工眼里的“同一个模型”，例如“B2 结构模型” |
| 业务版本 `revisionId` | 这个模型某一次真实上传形成的不可变记录，例如 V1、V2 |
| 物理对象 `objectVersionId` | 文件实际存放在对象存储中的副本；搬存储不等于员工上传了新版本 |
| Viewer 任务 | 把某一个明确版本处理成浏览器能看的三维数据 |
| 工作区会话 | 当前浏览器标签页进入某个项目后取得的单项目通行证 |
| 四道闸门 | 同项目会话、仍是成员、有动作权限、资源也属于同项目，四项缺一不可 |
| Flyway | 统一管理数据库结构升级的版本工具；编号只能由 main agent 分配 |

## 3. 平台使用流程图

```mermaid
flowchart TD
  ENTER["从项目管理平台进入当前项目协同"] --> LOCK["工作区锁定一个 projectId"]
  LOCK --> CHOICE{"员工要做什么"}
  CHOICE --> FILES["查看项目文件"]
  CHOICE --> NEW["新增模型"]
  CHOICE --> REV["给已有模型上传新版本"]
  CHOICE --> BIZ{"进入项目经营"}

  FILES --> FTICKET["签发当前项目的短时预览或下载票据"]
  FTICKET --> FREAD["每次读取重新校验成员和权限"]

  NEW --> TREE{"存在 ACTIVE 且非 ROOT 的工程节点"}
  TREE -->|是| NODE["可选挂入工程节点"]
  TREE -->|否| NONODE["隐藏节点选择器"]
  NODE --> PREPARE["prepare 创建单次上传会话"]
  NONODE --> PREPARE
  REV --> PREPARE
  PREPARE --> CONTENT["流式上传文件到暂存区"]
  CONTENT --> FINALIZE["finalize 再次校验并生成不可变版本"]
  FINALIZE --> PROCESS["按 revisionId 创建 Viewer 处理任务"]
  PROCESS --> RESULT{"处理结果"}
  RESULT -->|成功且版本更高| CURRENT["成为当前版本"]
  RESULT -->|失败| KEEP["保留失败记录，旧当前版本继续可用"]

  BIZ -->|项目负责人| EDIT["读取或维护同一份经营台账"]
  BIZ -->|普通员工| DENY["页面不展示，接口不返回经营字段"]
```

## 4. 研发与发布边界

### 4.1 谁负责什么

| 责任方 | 只负责 | 不允许 |
|---|---|---|
| 协同 agent | `backend/delivery-collaboration/**`、`collaboration-frontend/**`、本批文档和隔离脚本 | 修改 `frontend/**`、占用正式 Flyway 号、碰正式 `8080` 或正式库 |
| main agent | 共享版本、存储、Viewer、经营、工程树、Core 路由白名单、统一迁移和统一 JAR | 未经用户批准切换正式 `8080` |
| 测试 agent | 对冻结候选做自动、浏览器、真实模型黑盒验收 | 一边改候选一边宣称原候选通过 |
| 用户 | 确认任务图、查看阶段演示、做 UAT、单独批准正式发布 | 无需处理底层合包和迁移细节 |

### 4.2 环境固定规则

| 环境 | 用途 | 数据库 | Flyway | 裁决 |
|---|---|---|---|---|
| `18081` | 协同功能联调 | `delivery_platform_collab_bim_v1a_%`，建议 MySQL `13317` | 运行时关闭 | 协同 agent 使用 |
| `15174` | 协同前端开发 | 不直接连接数据库 | 不适用 | 只发布 `collaboration-frontend/**` |
| `18184` | main 统一 JAR 合包验证 | fresh 库 + 正式结构受控快照库 | 候选库开启 | main agent 独占 |
| `8080` | 正式统一后端 | 共享正式库 | 本批禁止推进 | 不停止、不重启、不替换 |

候选失败时只清理 `18081/18184`、临时库、受限账号、状态文件、日志和本批隔离对象前缀；不对正式库做破坏性回滚。

### 4.3 与 M3Y-5A 和小程序候选的关系

规划时 main 正在修改 V51、存储和 Viewer 共享文件。2026-07-21 多分支集成门禁已将基线冻结为 `65be324`，后续固定规则为：

1. 协同端从新 main 建立干净分支，不再续写旧协同工作区。
2. M3Y-5A 只使用 V55，并继续独占 `StorageService.java`、对象主存和逻辑目录热点。
3. 本批只使用 V56-V58，协同 agent 只提交 SQL 候选，正式 Flyway 由 main 生成。
4. 新的共享 API、Viewer、Storage 和 Core 改动由 main 形成窄提交后加入协同白名单。

`codex/miniapp-v1` 产品代码因历史 READY 模型回归问题暂缓合入；main 只保留了 V52-V54 结构。因此协同分支仍不应修改小程序候选占用过的 `CollaborationApplicationService.java`、`delivery-collaboration/pom.xml`、Viewer 和存储文件；新门面优先直接复用 `WorkspaceAccessService`。

截至 2026-07-21，Loop A 的不冲突候选已完成：后端协同模块 273 项测试通过（2 项既有环境跳过），其中统一门禁 11 项、角色目录 4 项；前端 178 项测试、类型检查和生产构建通过；SQL 与安全复审为 P0=0、P1=0。main@65be324 已冻结分支、owner 和迁移号，但准确 Java DTO、BigDecimal 金额序列化、V56-V58 与共享底座仍未完成；`COLLAB-ACCESS`、`COLLAB-PERM`、`FE-CONTRACT` 仍只是候选状态。

## 5. 开工前必须冻结的契约

`CONTRACT-0` 只做一次，随后各 agent 按同一契约并行，避免前后端反复猜字段。

### 5.1 身份、票据和内容读取

- `X-Collaboration-Session` 是唯一用户身份和工作区认证头。
- content PUT 额外使用 `X-Collaboration-Upload-Ticket`；它只是 prepare 返回的短时单次能力，不能当登录凭证，必须在日志中脱敏。
- 预览和下载接口返回 opaque handle，不返回 `storageUri`、对象存储密钥或内部调试头。
- 普通文件实际字节读取固定为同源 `GET /api/collaboration/asset-content/{handle}`，每次请求和 Range 请求都通过服务端读取 `collab_asset_access_sessions`，重新校验工作区、成员状态、`authVersion`、动作和具体版本。
- Viewer 保留 `/api/collaboration/viewer-assets/{handle}/...` 同源代理，但会话目标改为 `revisionId + viewerTaskId`，不能继续把 `jobId` 当模型身份。

本计划将普通文件内容路径冻结为 `GET /api/collaboration/asset-content/{handle}`。`handle` 是随机不透明值，项目和资源关系只在服务端会话中解析，URL 不返回真实文件 ID、对象地址或存储桶信息。

### 5.2 经营并发响应

- 请求必须带 `expectedVersion`，服务端使用数据库 `row_version` 防止两个人互相覆盖。
- 成功返回新版本和经营数据。
- 冲突固定为 HTTP 409、`code=COLLAB_BUSINESS_VERSION_CONFLICT`，响应 `data` 携带最新数据。
- 当前通用异常处理会丢掉错误响应的 `data`；main 必须裁决由共享 `ApiResponse` 支持 error-with-data，或由协同 Controller 显式返回带最新数据的 409。
- 协同前端的 `ApiError` 必须能保留可选 `data`，不能靠无提示二次 GET 伪装成原子冲突响应。

### 5.3 权限目录和存量角色回填

- 内部 `PARTICIPANT` 获得当前项目范围的普通文件查看、预览、下载和模型查看、下载、新增、上传版本能力。
- `PROJECT_OWNER` 额外拥有经营编辑、模型移节点、归档和恢复。
- 外部成员本批对文件和模型默认拒绝；观察者只读。
- 受保护的经营、模型移动和归档能力必须在服务层再次拒绝非负责人，不能只信角色表。
- 仅修改 `DefaultProjectRoleCatalog` 不会更新既有项目空间。迁移或显式 role reconcile 必须回填既有 `collab_roles`，并验证旧空间和新空间权限一致。

### 5.4 Core 路由边界

- 新协同 API 必须由 main 在 `SecurityConfig.java` 中逐条加入精确白名单。
- 禁止把整个 `/api/collaboration/**` 粗放放开。
- 上传头要同步进入精确 CORS 契约；上传票据不能出现在公开 allow-expose 响应头中。

### 5.5 工程树响应

- 返回隐藏自动 ROOT 后的嵌套树，节点字段固定为 `id`、`parentId`、`code`、`name`、`pathLabel`、`children`。
- 仅返回当前项目 ACTIVE、非 ROOT 节点；仅有 ROOT 时返回空数组，前端据此完全隐藏选择器。
- `pathLabel` 只用于展示，保存关系只能提交稳定的节点 `id`。

## 6. 技术依赖任务图

```mermaid
flowchart TD
  S0["SPEC-0 书面规格已确认"] --> M0["MAIN-M3Y4-GATE 主线文件冻结"]
  M0 --> B0["BASE-0 基线、环境、Flyway 与 fixture 冻结"]
  B0 --> A1["AUD-DATA 存量数据审计"]
  B0 --> A2["AUD-AUTH 权限与零暴露审计"]
  B0 --> A3["AUD-QA 真实账号与模型 fixture"]
  A1 --> C0["CONTRACT-0 DDL、API、错误码冻结"]
  A2 --> C0
  A3 --> C0

  C0 --> R1["SHARED-REV 版本账本"]
  R1 --> O1["SHARED-OBJECT-BIND 物理副本绑定"]
  C0 --> B1["SHARED-BIZ 经营并发"]
  C0 --> T1["SHARED-TREE 工程树保护"]
  O1 --> FG["FOUNDATION-GATE main 合并与迁移验证"]
  B1 --> FG
  T1 --> FG

  C0 --> CA["COLLAB-ACCESS 工作区公共门禁"]
  C0 --> CP["COLLAB-PERM 权限与旧角色对齐"]
  FG --> U2["SHARED-UPLOAD 暂存与 finalize"]
  FG --> V2["SHARED-VIEWER 按版本处理"]
  FG --> X2["SHARED-ACCESS 固定版本票据"]
  CA --> CB["COLLAB-FACADE 工程树、文件、经营门面"]
  CP --> CB
  U2 --> CM["COLLAB-MODEL 上传会话与模型 API"]
  V2 --> CM
  X2 --> CM

  C0 --> F0["FE-CONTRACT 公共工作区与 API 契约"]
  F0 --> FF["FE-FILES 文件页"]
  F0 --> FM["FE-MODELS 模型列表与上传"]
  F0 --> FB["FE-BUSINESS 负责人经营页"]
  CM --> FD["FE-DETAIL 版本历史与 Viewer"]
  FF --> FR["FE-ROUTES 路由与导航集成"]
  FM --> FR
  FB --> FR
  FD --> FR
  FR --> INT["INT-18081 隔离联调"]
  CB --> INT
  INT --> HO["HO-18184 统一 JAR 双端回归"]
  HO --> QA["独立 QA：自动、浏览器、真实模型"]
  QA --> UAT["USER-UAT 用户验收"]
  UAT --> CAND["CANDIDATE-DONE 只报告"]
  CAND -.单独批准.-> REL["REL-1 正式发布"]
```

## 7. 分任务实施清单

每个任务采用“先写失败测试、实现最小能力、跑目标测试、再跑模块回归”的节奏。公共 DTO、Flyway、SecurityConfig 和 Viewer 核心文件只能有一个 owner。

协同后端的 `ProjectSessionInvalidationService`、`ProjectAuditService` 和路由汇总属于中央热点：统一交给 `COLLAB-ASSET-TICKET` 的集成人修改；`COLLAB-UPLOAD` 和 `COLLAB-MODEL` 只能调用其新增接口，不能并行编辑这些热点文件。

### Task SPEC-0：记录用户确认并冻结本计划

状态：`DONE`（规格和任务图均已确认，Loop A 已获开发授权）

文件：

- 修改 `docs/superpowers/specs/2026-07-20-collaboration-model-revision-business-boundary-design.md`
- 新建本实施计划
- 新建 `handoff/main-agent/卓羽项目协同BIM-V1A任务图.yaml`

验收：文档状态、上传票据语义、主线漂移和正式发布边界写清；无功能代码和部署动作。

### Task MAIN-M3Y4-GATE / BASE-0：main 冻结共享起点

责任方：main agent

输出：

- M3Y-4 合入后的准确 main SHA。
- V51 和存储/Viewer 在途文件的最终 owner 与状态。
- 本批 Flyway expand/contract 版本号；协同 agent 不预占编号。
- `18081` 隔离库名、受限 DML 账号、隔离对象前缀。
- 真实测试项目、负责人、员工、外部成员、观察者和真实可转换模型 fixture ID。
- 开工前 `8080` PID/JAR/SHA/health 与正式库 Flyway 摘要、关键数据指纹。

门禁：候选账号必须不能访问正式 schema；正式 `8080` 和正式部署目录无写操作。

### Task AUD-DATA / AUD-AUTH / AUD-QA：三项只读审计

三项可由三个子 agent 并行，不修改代码。

`AUD-DATA` 检查：

- 有效 `data_model_integrations.model_file_id` 是否重复。
- `file/model/revision/object/job/section_node` 是否存在跨项目脏关系。
- 每个存量模型是否能证明当前物理对象和 READY Viewer 来源。
- 不能证明的数据进入治理清单，不自动合并或伪造 V1。

`AUD-AUTH` 检查：

- 新旧项目空间默认角色差异。
- 普通员工 DTO、错误响应和浏览器网络响应是否包含经营字段。
- 新路由在 `SecurityConfig`、CORS、workspace session 和服务层四道闸门中的位置。

`AUD-QA` 检查：

- 四种真实身份能否进入同一测试项目。
- 真实模型能否在隔离对象前缀完成转换。
- 旧 job 32 只作为安全夹具，不作为真实三维渲染证据。

### Task CONTRACT-0：冻结共享契约

责任方：main agent 主持，协同 agent 提交候选

输出：

- 无 Flyway 编号的 SQL 候选和存量扫描 SQL。
- DDL：`data_file_revisions`、`data_file_revision_notes`、`data_file_revision_objects`、`collab_model_upload_sessions`、`collab_asset_access_sessions`，以及现有表新增字段与组合约束。
- OpenAPI/Java DTO：模型、版本、上传会话、票据、工程树、文件、经营 409。
- 权限目录、旧角色 reconcile 规则、错误码目录。
- 内容读取 URL、Range、缓存头、最大上传大小、允许 MIME 和校验值规则。

门禁：契约测试先失败；后续任务不得自行改名或增加另一套语义。

当前协同侧已经提交无编号 SQL、前端 TypeScript 类型和 API 路径候选；金额字段的 BigDecimal 精确序列化、Java DTO 和存量数据处置仍由 main 在 `CONTRACT-0` 冻结。候选 SQL 没有写入 Flyway，也没有对任何数据库执行。

### Task SHARED-REV：共享业务版本账本

责任方：main 共享底座 owner

候选文件区：

- `backend/delivery-app/src/main/resources/db/migration/V__COLLAB_BIM_V1A_EXPAND.sql`（计划占位名；正式 Vxx 由 main 分配）
- 新建 `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/revision/**`
- 修改 `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/file/FileResourceRepository.java`
- 修改 `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/model/ModelIntegrationRepository.java`
- 修改 `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/model/ModelIntegrationApplicationService.java`

实现：

- 服务端锁定逻辑文件后分配唯一递增版本号。
- `source_upload_session_id` finalize 幂等；同 ID 同摘要返回原结果，不同摘要 409。
- READY 的更高版本才原子更新 `current_revision_id`；V2 晚于 V3 完成不能回退。
- 初始备注不可覆盖，补充说明追加写。
- 存储副本通过 revision-object 关联，不把物理迁移当业务版本。
- 存量可证明模型回填 V1；不可证明模型标记待治理。

目标测试：并发两个上传不出现两个 V2；重复 finalize 不重复；FAILED 不替换当前；物理迁移不新增 revision。

### Task SHARED-OBJECT-BIND：版本与物理副本绑定

责任方：main 共享存储 owner

候选文件区在 M3Y-4 合入后冻结，预计涉及：

- 新建 `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/revision/RevisionObjectRepository.java`
- 新建 `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/revision/RevisionObjectBindingService.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageService.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageMigrationApplicationService.java`

实现：

- 一个物理 `objectVersionId` 只能绑定一个业务版本。
- 同一业务版本可以有多个副本，但只能有一个当前读取副本。
- 存储迁移先复制并校验 checksum，再原子切换当前副本；校验失败时保留旧副本为当前。
- 迁移不改变 revision 编号、上传人、上传时间、备注或版本状态，也不新增业务版本。
- 票据仍指向同一 revision 内容；切换后解析新副本，但 checksum 不变。

目标测试：迁移成功只切换 revision-object 当前标记；checksum 不一致失败关闭；并发迁移不能产生两个当前副本；迁移前签发的 revision 票据内容不漂移。

### Task SHARED-BIZ：经营并发与零字段暴露

责任方：main 共享服务 owner

候选文件区：

- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/project/application/ProjectBusinessProfileApplicationService.java`
- `backend/delivery-data-steward/src/test/**/ProjectBusinessProfile*Test.java`
- 必要时由 main 独占 `backend/delivery-shared/src/main/java/com/zhuoyu/delivery/shared/api/ApiResponse.java`
- 必要时由 main 独占 `backend/delivery-shared/src/main/java/com/zhuoyu/delivery/shared/exception/GlobalExceptionHandler.java`

实现：

- 增加/使用 `row_version` 与 `expectedVersion`。
- 更新时在同一事务写经营台账及前后值审计。
- 负责人返回完整 DTO；普通员工返回专用非经营 DTO，不是字段置空。
- 409 响应携带最新经营数据。

目标测试：两个相同 expectedVersion 只有一个成功；员工原始 JSON 不出现预算、合同额、回款、甲方、经营备注字段。

### Task SHARED-TREE：工程节点校验和删除阻断

责任方：main 工程树 owner

候选文件区：

- `backend/delivery-master-data/src/main/java/com/zhuoyu/delivery/masterdata/section/application/SectionNodeApplicationService.java`
- `backend/delivery-master-data/src/main/java/com/zhuoyu/delivery/masterdata/section/repository/SectionNodeRepository.java`
- 对应测试文件

实现：

- 对协同只返回同项目、ACTIVE、非 ROOT 的可选节点。
- 模型绑定使用稳定 node ID；改名/移动不破坏关系。
- 绑定模型的节点或其祖先子树禁止删除。
- DISABLED 节点保留历史显示，但阻止新增模型和新版本；负责人必须先迁移模型节点。

目标测试：A 项目模型不能挂 B 项目节点；仅 ROOT 返回空选择列表；停用/删除阻断；移动节点后模型关系不变。

### Task FOUNDATION-GATE：main 完成 expand 迁移验证

责任方：main agent

步骤：

1. 给 SQL 候选分配正式 Vxx 文件名。
2. 在 fresh 空库执行全量 migrate。
3. 在正式结构受控快照执行 validate/migrate 候选。
4. 执行重复模型、组合外键、旧角色 reconcile 和 V1 回填门禁。
5. 报告 schema diff 和待治理清单；不触碰正式库。

退出标准：共享契约和迁移 PASS 后，上传、Viewer、票据任务才能接入真实表。

### Task COLLAB-ACCESS：抽取统一工作区门禁

责任方：协同后端 agent

新建：

- `backend/delivery-collaboration/src/main/java/com/zhuoyu/delivery/collaboration/session/application/WorkspaceAccessService.java`
- `backend/delivery-collaboration/src/main/java/com/zhuoyu/delivery/collaboration/session/application/WorkspaceAccessContext.java`
- `backend/delivery-collaboration/src/test/java/com/zhuoyu/delivery/collaboration/session/application/WorkspaceAccessServiceTest.java`

修改：

- `backend/delivery-collaboration/src/main/java/com/zhuoyu/delivery/collaboration/application/CollaborationApplicationService.java`
- `backend/delivery-collaboration/src/main/java/com/zhuoyu/delivery/collaboration/portal/CollaborationPortalService.java`
- `backend/delivery-collaboration/src/main/java/com/zhuoyu/delivery/collaboration/membership/controller/ProjectTeamController.java`

实现：所有新门面复用同一处门禁，依次实时检查公司账号仍为 ACTIVE、Core 项目访问仍有效、协同空间仍为 ACTIVE、内部成员已按权威项目授权 reconcile、成员与 `authVersion` 未变化、角色允许当前动作，最后确认目标资源也属于当前项目。这样避免各页面复制不同门禁。

当前 Loop A 预门禁小步只新增 `WorkspaceAccessService`、`WorkspaceAccessContext` 和 11 项独立测试，不修改已被 miniapp 候选占用的 `CollaborationApplicationService.java`。安全复审确认该候选类 P0=0、P1=0，但仓库生产 Controller 尚无调用点；本任务只有在冻结基线完成真实路由接线、旧入口委托和路由级负向测试后才能标记 DONE。

### Task COLLAB-PERM：权限目录、旧空间对齐和服务层保护

责任方：协同后端 agent；正式角色回填 SQL 由 main owner

修改：

- `backend/delivery-collaboration/src/main/java/com/zhuoyu/delivery/collaboration/membership/domain/DefaultProjectRoleCatalog.java`
- `backend/delivery-collaboration/src/main/java/com/zhuoyu/delivery/collaboration/membership/application/ProjectTeamManagementService.java`
- 对应角色、同步和既有空间测试

实现：更新系统角色模板；补显式 reconcile 调用或迁移候选；受保护动作在服务层再次校验 `PROJECT_OWNER`。

当前预门禁已完成系统角色目录和测试，并在无编号 SQL 中把历史 `PARTICIPANT` 的 FILE/BIM 旧权限精确收敛为七项项目级白名单；正式回填仍需 main 分配 Flyway、在隔离快照验证，因此本任务仍未 DONE。

截至 2026-07-21，协同专属候选又补了两层负责人保护：自定义角色在创建、更新或分配时都不能获得 `BUSINESS:VIEW/EDIT` 和 `BIM:MOVE_NODE/ARCHIVE/RESTORE`；`ProjectOwnerActionGuard` 要求协同 `PROJECT_OWNER` 与 Core `PROJECT_ADMIN` 同时仍有效。历史脏角色清理仍属于 V57，所以 `COLLAB-PERM` 仍是候选而非 DONE。

### Task COLLAB-FACADE：工程树、文件和经营协同门面

责任方：协同后端 agent

新建候选文件：

- `engineering/{CollaborationEngineeringTreeController,CollaborationEngineeringTreeService,EngineeringTreeGateway,MasterDataEngineeringTreeGateway,EngineeringTreeDtos}.java`
- `file/{CollaborationFileController,CollaborationFileService,SharedFileGateway,FileDtos}.java`
- `business/{CollaborationBusinessController,CollaborationBusinessService,BusinessDtos}.java`
- 以上文件位于 `backend/delivery-collaboration/src/main/java/com/zhuoyu/delivery/collaboration/**`

实现：协同前端只调用协同网关；网关验证 workspace 后通过 application gateway 调共享服务。经营接口非负责人统一不可见，不能把共享经营完整 DTO 先取回再在前端隐藏。若 adapter 需要直接调用 `delivery-data-steward` 或 `delivery-master-data`，由本任务的单一集成人修改 `backend/delivery-collaboration/pom.xml` 增加显式依赖，禁止依赖偶然的传递依赖，也禁止共享模块反向依赖协同模块。

当前已完成工程树的协同端 port/service/controller 候选：固定 `GET /api/collaboration/projects/{projectId}/engineering-tree`，先执行 `WorkspaceAccessService` 的 `BIM:VIEW:PROJECT`，再对 gateway 返回的每个节点执行项目归属校验，最后只输出 ACTIVE、未删除、非 ROOT 的嵌套树。共享 MasterData adapter 尚未冻结，因此没有 Gateway Bean 时该候选条件关闭，不会导致现有应用启动失败，也不宣称真实工程树已接通。

### Task SHARED-UPLOAD：暂存、finalize 和孤儿清理

责任方：main 共享存储 owner

候选文件区在 M3Y-4 合入后冻结，预计涉及：

- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageService.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageMigrationApplicationService.java`
- 新建共享 staged-upload/finalize 服务与测试

实现：流式写入隔离暂存对象；成功 finalize 才调用 SHARED-REV；失败对象入清理队列；重试幂等；校验大小、类型和 checksum；不把整个模型缓存在 JVM 内存。

### Task SHARED-VIEWER：Viewer 全链路绑定 revision

责任方：main Viewer owner

候选文件区在 M3Y-4 合入后冻结，预计涉及：

- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/application/VisualizationAdapterApplicationService.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/NativePreviewApplicationService.java`
- Viewer Repository/DTO 和对应测试

实现：GLANDAR/Native 任务写 `source_revision_id`；任务复用键包含 revision；READY 查询不能把旧版本产物冒充新当前版本；发布冻结 `published_revision_id`。

### Task SHARED-ACCESS / COLLAB-ASSET-TICKET：固定版本访问票据

责任方：共享读取能力由 main；工作区可撤销票据由协同后端

协同新建候选文件：

- `assetaccess/domain/AssetAccessSession.java`
- `assetaccess/repository/JdbcAssetAccessSessionRepository.java`
- `assetaccess/application/AssetAccessService.java`
- `assetaccess/controller/AssetContentController.java`
- 上述路径位于 `backend/delivery-collaboration/src/main/java/com/zhuoyu/delivery/collaboration/**`

修改：

- `backend/delivery-collaboration/src/main/java/com/zhuoyu/delivery/collaboration/controller/ViewerAssetController.java`
- `backend/delivery-collaboration/src/main/java/com/zhuoyu/delivery/collaboration/session/application/ProjectSessionInvalidationService.java`
- 项目审计服务和对应撤权、Range、跨项目测试

实现：票据只存摘要；每次读取重新校验；版本化资产绑定 revision+checksum，存量普通文件绑定 legacy file+object version+checksum；撤权立即失效。

### Task COLLAB-UPLOAD / COLLAB-MODEL：上传会话和模型 API

责任方：协同后端 agent

新建候选文件：

- `upload/domain/ModelUploadSession.java`
- `upload/repository/{ModelUploadSessionRepository,JdbcModelUploadSessionRepository}.java`
- `upload/application/{ModelUploadService,ExpiredModelUploadCleanupWorker}.java`
- `upload/controller/{ModelUploadController,ModelUploadDtos}.java`
- `model/{CollaborationModelController,CollaborationModelService,SharedModelRevisionGateway,ModelDtos}.java`
- 上述路径位于 `backend/delivery-collaboration/src/main/java/com/zhuoyu/delivery/collaboration/**`

实现顺序：

1. prepare 幂等与单次票据。
2. content PUT 流式上传与状态机。
3. finalize 撤权复验、同项目节点/模型校验。
4. 模型列表、详情、版本历史、补充说明、重试、移节点、归档/恢复。
5. 旧 `/bim` Viewer 会话冻结 revisionId 或委托新服务，不能继续只绑 jobId。

### Task CORE-ROUTES：精确安全白名单和 CORS

责任方：main agent 独占 core 文件

修改：

- `backend/delivery-core/src/main/java/com/zhuoyu/delivery/core/config/SecurityConfig.java`
- `backend/delivery-core/src/test/java/com/zhuoyu/delivery/core/config/SecurityConfigViewerBoundaryContractTest.java`
- `backend/delivery-collaboration/src/test/java/com/zhuoyu/delivery/collaboration/security/CollaborationCorsContractTest.java`

实现：逐条允许经过协同自己 session 门禁的新路由；禁止 `/api/collaboration/**` 通配；CORS 仅增加需要的 upload header。

### Task FE-CONTRACT：前端公共工作区和 API 契约

责任方：协同前端 agent

新建：

- `collaboration-frontend/src/composables/useProjectWorkspace.ts`
- `collaboration-frontend/src/composables/useProjectWorkspace.test.ts`
- `collaboration-frontend/src/types/assets.ts`
- `collaboration-frontend/src/types/business.ts`
- `collaboration-frontend/src/api/files.ts`
- `collaboration-frontend/src/api/models.ts`
- `collaboration-frontend/src/api/business.ts`
- 对应 API contract tests

修改：

- `collaboration-frontend/src/lib/api.ts`，保留 409 error data
- `collaboration-frontend/src/api/client.ts`，支持 DELETE 和独立 raw PUT
- Overview、Team、Bim 迁移到公共 workspace composable

目标测试：路由 projectId 变化、session stale、project mismatch、raw PUT 上传头、409 最新数据均只有一套行为。

当前候选已完成公共 composable、raw PUT、DELETE、409 `data` 保留和 files/models/business API，并新增工程树 workspace API 契约；前端 180 项测试、类型检查和生产构建通过。公共工作区同时处理服务端过期码、组件卸载后的旧请求以及同项目 token 被新会话替换的竞态；旧页面不能清掉新页面的标签页凭证，旧 token 的成功响应也不会覆盖新会话。为避免与现有页面和 miniapp 热点并发冲突，本小步没有接业务 View，也没有改路由或 `WorkspaceShell`；文件/模型精确 DTO、校验值格式、部分请求字段和 BigDecimal 金额序列化仍标记为 `CONTRACT-0` 待定。

### Task FE-ROUTES / FE-FILES / FE-MODELS / FE-BUSINESS

责任方：协同前端 agent，可按互不重叠组件目录并行

路由与壳：

- `FE-ROUTES` 在四个业务 View 已存在后执行，只修改 router、route helpers、`WorkspaceShell.vue` 和对应测试，不创建或编辑业务 View
- `ProjectFilesView.vue` 只归 `FE-FILES`，`ProjectModelsView.vue` 只归 `FE-MODELS`，`ProjectModelDetailView.vue` 只归 `FE-DETAIL`，`ProjectBusinessView.vue` 只归 `FE-BUSINESS`
- 路径固定 `/p/:projectId/files`、`/models`、`/models/:modelId`、`/business`
- `/bim` 保持兼容；没有 READY 模型时仍显示“模型协同”，不能隐藏入口

文件组件：

- `components/files/{FileFilters,FileList}.vue`

模型组件：

- `components/models/{ModelFilters,ModelList,ModelUploadDialog,EngineeringNodeSelect}.vue`
- `components/models/{ModelViewerPanel,ModelVersionTimeline,ModelVersionActions}.vue`
- Viewer key/tag 使用 `revisionId`，不是 jobId

并行文件责任进一步固定：模型列表任务只修改 `ModelFilters.vue`、`ModelList.vue`、`ModelUploadDialog.vue`、`EngineeringNodeSelect.vue` 和 `ProjectModelsView.vue`；模型详情任务只修改 `ModelViewerPanel.vue`、`ModelVersionTimeline.vue`、`ModelVersionActions.vue`、`ProjectModelDetailView.vue` 和 `GlandarCollaborationViewer.vue`。

经营组件：

- `components/business/BusinessProfileForm.vue`
- 非负责人不渲染导航、页面或字段；直接 URL 仍由后端拒绝

样式与响应式：

- 复用现有设计令牌，新建最少的 `styles/assets.css`
- 验收宽度 1440、1024、390；手机浏览器可以上传、看进度、查看版本和维护经营信息
- 前端只放用户完成任务所需文案，不放长篇架构说明

### Task INT-18081：隔离联调和候选冻结

责任方：root 协同 agent

main 先给出已冻结的共享底座提交 SHA，协同分支只按交接清单同步这些提交后构建 `18081` 候选；协同 agent 不手工重写共享文件，也不承担 `18184` 统一 JAR 合包。

新建本批专用脚本，不原样复制写死 V48/14 表的旧 G1C 脚本。脚本应复用现有候选机制并包含：

- `state.env` 权限 0600，绑定 PID/JAR/SHA/schema/dist/fixture。
- 数据库名模式和正式 schema 负向拒绝。
- `18081` Flyway=false、应用账号 DML-only。
- trap 清理端口、进程、临时库、日志和隔离对象清单。
- 断言必需表、列、组合约束存在，不断言数据库总表数。

自动联调：

- 两项目交叉猜 file/model/revision/node/job/ticket 全部拒绝。
- 重复 prepare/finalize、并发版本、V3/V2 完成乱序、FAILED、清理队列。
- 撤权后 finalize、文件读取、Viewer Range 全部失效。
- 负责人经营并发和员工经营字段零暴露。
- 旧 Viewer 安全入口兼容。

### Task HO-18184：main 统一 JAR 合包

责任方：main agent

步骤：fresh migrate、snapshot validate、项目管理平台回归、协同回归、统一 JAR 指纹冻结。任何源码、JAR、dist、迁移或 fixture 变化都使后续 QA 清单失效并退回本门禁。

结果只报告“候选通过/不通过”；不得自动替换正式 `8080`。

### Task QA-AUTO / QA-BROWSER / QA-REAL：独立测试 agent

`QA-AUTO`：复跑迁移、并发、幂等、权限、跨项目、撤权、零字段和双端回归。

`QA-BROWSER`：用负责人、员工、外部成员、观察者四种身份，检查文件、V1/V2 历史、失败版本、工程节点、经营页、直接 URL、网络响应、Console、键盘、1440/1024/390。

`QA-REAL`：必须证明：

```text
真实测试模型 -> revisionId -> Viewer job -> READY -> 浏览器实际三维渲染
```

若 GLANDAR 隔离处理空间或真实 fixture 暂不可用，标记 `WAITING_EXTERNAL`，不能写 PASS。

### Task USER-UAT / CANDIDATE-DONE / REL-1

用户只需完成三次短确认：

1. 确认模型新增/新版本/工程节点操作是否符合习惯。
2. 确认负责人经营页和员工不可见是否符合边界。
3. 确认真实模型 Viewer 和版本追溯是否可用。

全部通过后状态只能到 `CANDIDATE-DONE`。`REL-1` 固定 `WAITING_USER_APPROVAL`；正式发布时间、备份和切换由用户另行批准。

## 8. 开发循环与周期预估

这不是传统团队按“人天相加”的估算，而是按 Codex 长循环、最多三个互不抢文件的子 agent 并行后的墙钟关键路径估算。

| 循环 | 主要内容 | 预计墙钟 |
|---|---|---:|
| Loop A | M3Y-4/BASE 门禁、三项审计、契约、workspace/权限、前端 API 骨架 | 4–6 小时 |
| Loop B | 版本表、物理副本、经营和工程树；协同门面与前端路由/经营表单并行 | 8–12 小时 |
| Loop C | 暂存/finalize、版本票据、Viewer revision 链；文件、模型上传和模型详情并行 | 8–12 小时 |
| Loop D | 18081 全链联调、响应式浏览器修复、候选冻结 | 4–6 小时 |
| 独立 QA | 自动、四身份浏览器、真实模型链 | 3–4 小时 |
| main 18184 | fresh/snapshot、统一 JAR、双端回归 | 3–5 小时 |

部分 main 工作、协同页面和测试准备可以重叠。预计：

- **协同候选开发到独立 QA：约 3–5 个自然日。**
- **main 统一 JAR 收口：通常再需要 0.5 个自然日，可与后半段测试部分重叠。**
- **用户总投入：约 30–60 分钟，分三次确认。**
- M3Y-4 文件冻结等待、GLANDAR 真实模型处理排队和正式发布窗口单独计算，不把外部等待伪装成研发工时。

顺利情况下，第 1 天能看到文件/模型页面和真实契约，第 2–3 天完成上传与版本链，第 3–5 天完成 Viewer、权限、独立 QA 和 18184 候选收口。若存量模型存在重复绑定或跨项目脏数据，先出治理清单，不能用自动修数据换速度。

## 9. 完成定义

只有以下各项同时满足，`COLLAB-BIM-V1A` 才能标记候选完成：

- 项目员工能查看、预览、下载当前项目文件，并新增模型、上传 V2、查看 V1/V2 历史。
- 失败版本不替换旧当前版本，上传人、时间、备注和状态可追溯。
- 工程树仅在存在 ACTIVE 非 ROOT 节点时展示；跨项目节点和停用节点被拒绝。
- 负责人可维护经营台账；普通员工原始响应没有经营字段。
- 文件、版本、Viewer、票据和撤权全部通过四道闸门。
- 真实模型实际三维渲染通过，不使用旧安全夹具冒充。
- 项目管理平台和协同端共享能力双端回归通过。
- `8080`、正式数据库、正式部署目录、两套正式静态目录和 Nginx 均有未变化证据。
- 独立 QA 为 P0=0、P1=0。
- 最终报告写明 `formalRelease: NOT_STARTED` 和“先报告，不直接发布”。
