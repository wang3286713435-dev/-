# 卓羽项目协同模型版本底座与经营权限设计规格

更新时间：2026-07-20

文档状态：书面规格与实施任务图均已由用户确认，`COLLAB-BIM-V1A` Loop A 已获开发授权

实施进度：Loop A 不冲突预门禁候选已通过单元/前端构建与安全复审；统一门禁尚未接入生产 Controller，正式 DDL、Java DTO、共享底座和 18184 合包仍等待 main 门禁，因此不代表可上线。

规格审计基线：统一主线 Git 对象 `cb4c6e4378a8c88047837e9c77d24a4ce0795c2a`

实施基线：规划时观测到本地 `main` 为 `33e1293bf4e3f19d1823582dd4826f6aa1a4dbde`，且 M3Y-4 正在修改共享存储、Viewer 和 V51 迁移；实际开发必须等待 M3Y-4 文件冻结或合入后，由 main agent 重新确认 SHA、共享文件责任区和 Flyway 版本号。

适用范围：项目管理平台共享资产底座、`delivery-collaboration`、`collaboration-frontend` 及隔离验证环境

## 1. 背景与裁决

卓羽项目协同是独立于项目管理平台的单项目协作终端。项目管理平台继续管理多项目、公司员工、项目授权、工程树、文件资产、模型资产和项目经营信息；协同平台围绕当前项目为负责人和参与员工提供文件、模型、问题和协作入口。

本规格冻结以下产品裁决：

- 项目管理平台中的员工及项目授权是内部成员身份的唯一权威来源。
- 项目负责人管理预算、合同额、回款等项目经营属性。
- 项目参与员工可查看、预览和下载当前项目全部普通文件，可新增模型并上传模型新版本。
- 普通员工不能看到预算、合同额、回款等经营字段；保护必须在后端完成，不能只隐藏页面。
- 同一逻辑模型多次上传必须保留不可覆盖的版本历史、上传人、上传时间和备注。
- 新增模型时可以关联项目管理平台已有的工程树节点。
- 项目管理平台没有可用业务节点时，协同端不显示工程节点选择器。
- 模型版本底座先于质量问题等上层协同业务建设，质量问题最终关联不可变的具体模型版本。

## 2. 目标与非目标

### 2.1 本设计目标

1. 建立“逻辑模型—业务版本—物理文件—Viewer 产物”的清晰关系。
2. 保证旧版本不被覆盖，失败版本不替代当前可用版本。
3. 让协同员工完成新增模型、上传新版本、查看、预览、下载和追溯。
4. 复用项目管理平台工程树，并保证节点和模型始终属于同一项目。
5. 在协同端提供仅项目负责人可见、可维护的项目经营页面。
6. 保持协同端单项目隔离、成员撤权即时失效和全链路项目审计。
7. 将共享底座与协同页面分成明确文件责任区，避免与项目管理平台开发互相覆盖。

### 2.2 本设计不包含

- 不建设成本、发票、供应商付款、应付账款或收付款流水系统。
- 不进行模型几何差异对比、构件增删改分析或 Revit 在线编辑。
- 不建设微信小程序或企业微信入口；相关入口继续隐藏。
- 不复制第二份项目、工程树、文件、模型或经营数据库。
- 不允许普通用户删除任何历史模型版本。
- 不修改正式 `8080`，不推进共享正式数据库，不直接发布统一 JAR。
- 不在本规格阶段实施代码；书面规格确认后另行编制实施计划和任务图。

## 3. 产品与系统边界

| 数据或能力 | 唯一权威来源 | 协同平台职责 | 协同平台禁止事项 |
|---|---|---|---|
| 公司员工 | 项目管理平台 `core_users` | 显示当前项目成员 | 创建或修改公司账号 |
| 员工项目访问权 | 项目管理平台项目权限 | 自动形成内部协同成员 | 自行授予公司级项目访问权 |
| 项目负责人 | 项目管理平台 `PROJECT_ADMIN` | 映射为 `PROJECT_OWNER` | 按负责人姓名猜测权限 |
| 项目经营台账 | `core_project_business_profiles` | 负责人读取和维护同一份数据 | 为协同端复制第二份台账 |
| 工程树 | `masterdata_section_nodes` | 只读选择、显示模型归属 | 在协同端维护第二棵树 |
| 文件与模型 | 项目管理平台文件服务 | 申请受控上传、预览和下载 | 保存第二份真实文件 |
| 模型业务版本 | 共享资产底座 | 通过协同网关消费 | 用物理迁移记录冒充业务版本 |
| 质量问题 | 协同内核 | 关联明确模型版本 | 只保存易漂移的文件名或当前版本字符串 |

```mermaid
flowchart LR
  PM["项目管理平台<br/>员工、项目、工程树、文件、经营台账"] --> GW["协同项目网关<br/>会话、成员、动作、资源校验"]
  GW --> WEB["卓羽项目协同 Web<br/>固定当前项目"]
  PM --> REV["共享模型版本底座<br/>逻辑模型、版本、物理对象、Viewer"]
  REV --> GW
  WEB --> MODEL["模型协同"]
  WEB --> FILE["项目文件"]
  WEB --> ISSUE["质量问题"]
  WEB --> BIZ["项目经营<br/>仅项目负责人"]
```

协同前端不能直接调用依赖项目管理平台 JWT 的业务接口。所有协同请求必须先经过协同工作区会话校验，再由后端适配共享服务。

## 4. 角色与权限

### 4.1 角色口径

- **项目负责人**：项目管理平台中的有效 `PROJECT_ADMIN`，在协同端映射为受保护的 `PROJECT_OWNER`。
- **项目员工**：项目管理平台授权参与当前项目并在协同端承担 `PARTICIPANT` 或更高业务角色的内部员工。
- **外部受邀成员**：通过当前项目邀请加入的外部身份，不自动获得全部项目文件。
- **只读观察者**：明确分配只读角色的成员，不属于“可上传模型的项目员工”口径。

### 4.2 权限矩阵

| 能力 | 项目负责人 | 项目员工 | 外部受邀成员 | 只读观察者 |
|---|---:|---:|---:|---:|
| 查看项目普通文件 | 全部 | 全部 | 本批默认禁止 | 按只读范围 |
| 预览、下载普通文件 | 是 | 是 | 本批默认禁止 | 按只读范围 |
| 查看、下载模型 | 是 | 是 | 本批默认禁止 | 只读 |
| 新增模型、上传新版本 | 是 | 是 | 默认禁止 | 禁止 |
| 查看模型版本历史 | 是 | 是 | 本批默认禁止 | 只读 |
| 新增模型时选择工程节点 | 是 | 是 | 默认禁止 | 禁止 |
| 调整已有模型节点 | 是 | 否 | 否 | 否 |
| 归档、恢复模型 | 是 | 否 | 否 | 否 |
| 删除历史版本 | 否 | 否 | 否 | 否 |
| 查看、维护预算和回款 | 是 | 否 | 否 | 否 |
| 管理团队与角色 | 是 | 否 | 否 | 否 |

项目角色是在成员基础身份上增加职责。普通员工和外部成员的接口响应都不得包含预算、合同额、已回款、预计回款日、经营备注或阶段回款数据。

本规格按已确认裁决把“经营字段权限”和“项目文件权限”分开：项目员工可以访问项目文件，系统不会仅因文件名包含“合同”或“预算”就自动封禁文件。若未来需要保护合同原件或财务附件，应另建文件密级和授权范围，不能把内容识别假装成当前能力。

权限目录必须按资源单独扩展，不能把 `PARTICIPANT` 的所有业务模块整体提升到项目范围：

- 内部 `PARTICIPANT` 固定获得当前项目的 `FILE:VIEW`、`FILE:PREVIEW`、`FILE:DOWNLOAD`。
- 内部 `PARTICIPANT` 固定获得当前项目的 `BIM:VIEW`、`BIM:DOWNLOAD`、`BIM:CREATE`、`BIM:UPLOAD_VERSION`。
- 质量问题、任务、评论等协同记录继续使用其各自的 `SELF`、`SHARED` 或责任关系范围，不因文件权限扩展为全项目可写。
- `PROJECT_OWNER` 额外获得 `BUSINESS:VIEW`、`BUSINESS:EDIT`、`BIM:MOVE_NODE`、`BIM:ARCHIVE` 和团队管理能力。
- `BUSINESS:VIEW`、`BUSINESS:EDIT` 是受保护权限，只能由项目管理平台 `PROJECT_ADMIN` 映射的 `PROJECT_OWNER` 获得，自定义角色不能选择或授予。

当前仓库还没有可验证的模型和文件资源级外部分享账本，因此本批对外部成员默认拒绝文件和模型访问。后续只有在显式分享记录、撤销和审计能力落地后，才能按邀请范围开放；不能仅凭“已加入项目”放开资产。

### 4.3 四道安全闸门

每个协同请求都必须依次校验：

1. 工作区会话锁定的 `projectId` 与 URL 项目一致。
2. 当前用户仍是该项目的有效成员，且身份版本没有变化。
3. 当前角色拥有请求动作，例如 `BIM:CREATE`、`FILE:DOWNLOAD` 或 `BUSINESS:EDIT`。
4. 文件、模型、版本、Viewer 任务和工程节点全部属于同一项目且处于允许状态。

跨项目资源统一按不可见处理。前端传入的 `projectId`、`sectionNodeId`、`fileId` 或 `revisionId` 均不能作为可信依据。

## 5. 模型与版本数据设计

### 5.1 现有数据语义

- `data_file_resources` 是文件资产主记录，可作为逻辑文件身份，但其 `version_no` 只是当前标签，不是历史账本。
- `data_file_object_versions` 表达 `file -> storage object` 的物理读取绑定，也会被对象存储迁移使用，不能直接冒充员工上传的业务版本。
- `data_model_integrations` 当前只指向一个模型文件，没有完整修订关系。
- GLANDAR READY 任务当前主要绑定文件或集成记录；READY 代表 Viewer 产物可用，不代表业务版本链已经成立。

### 5.2 逻辑模型

一个逻辑模型代表员工认识的“同一个模型”，即使后续文件名改变，仍保持同一模型身份。

首次使用“新增模型”创建逻辑模型。后续必须从模型详情选择“上传新版本”，平台不得仅凭同名文件自动合并模型。

API 中的 `modelId` 冻结为 `data_model_integrations.id`。一个有效模型集成必须且只能绑定一个 `data_file_resources` 主记录：

- `data_model_integrations.id` 是协同端使用的稳定模型 ID。
- `data_model_integrations.model_file_id` 指向模型的稳定逻辑文件主记录。
- `data_file_resources.asset_uuid` 是文件资产的稳定外部身份。
- 同一有效 `model_file_id` 只能属于一个有效模型集成，数据库必须增加项目内一对一唯一约束。
- `data_model_integrations.version_no` 仅保留为兼容展示字段，不能再作为版本事实来源。

逻辑模型必须保存：

- `project_id`
- 稳定模型 ID
- 稳定文件资产 ID / `asset_uuid`
- 模型名称
- 可选 `section_node_id`
- 冻结发布版本 `published_revision_id`
- 归档状态、归档人和归档时间
- 创建人、创建时间、更新人、更新时间

当前成功版本只保存在 `data_file_resources.current_revision_id`。已有 `data_model_integrations` 继续承担逻辑模型、集成与发布元数据，并增加工程节点和冻结发布版本的明确关联；不把工程节点塞入不受约束的 JSON。

### 5.3 业务版本账本

新增独立的业务版本表 `data_file_revisions`。该表必须包含以下字段：

| 字段 | 含义 |
|---|---|
| `id` | 不可变版本 ID |
| `project_id` | 服务端确认的项目 ID |
| `file_id` | 所属逻辑文件/模型 |
| `revision_no` | 服务端生成的递增整数 |
| `version_label` | 展示标签，如 `V1`、`V2` |
| `supersedes_revision_id` | 上一个业务版本 |
| `source_upload_session_id` | 创建该业务版本的全局唯一上传会话 ID |
| `original_name` | 本次上传原文件名 |
| `mime_type`、`size_bytes`、`checksum` | 本次文件证据 |
| `remark` | 上传时填写的备注 |
| `status` | `PROCESSING`、`READY` 或 `FAILED` |
| `failure_code`、`failure_message` | 处理失败证据 |
| `uploaded_by`、`uploaded_at` | 上传人和上传时间 |
| `processed_at` | 完成处理时间 |

约束：

- `(project_id, file_id, revision_no)` 唯一。
- `source_upload_session_id` 全局唯一；共享版本服务重复收到同一 finalize 时必须返回已创建的原 `modelId + revisionId`，不能再次创建版本。
- `revision_no` 只能由服务端在锁定逻辑文件后生成。
- 版本记录、上传人、上传时间、校验值和初始备注不可原地覆盖。
- `data_file_resources.current_revision_id` 只指向当前最高的成功版本。
- 物理对象迁移不得创建业务版本。
- 版本补充说明保存到追加式 `data_file_revision_notes`，至少包含 `project_id`、`revision_id`、说明内容、创建人和创建时间；补充说明不得修改原始备注。

`data_model_integrations` 增加 `section_node_id` 和 `published_revision_id`：前者保存逻辑模型的工程节点，后者在模型发布时冻结具体版本。当前可用版本仍以 `data_file_resources.current_revision_id` 为准。

业务版本与物理存储副本通过 `data_file_revision_objects` 关联，而不是把一个可变化的物理地址写死在版本记录上。关联表至少包含 `project_id`、`revision_id`、`object_version_id`、绑定类型、是否为当前读取副本、绑定时间和退役时间，并满足：

- 一个物理 `object_version_id` 只能属于一个业务版本。
- 一个业务版本可因存储迁移或镜像拥有多个物理副本，但同一时刻只有一个当前读取副本。
- 存储迁移只给原业务版本增加或切换物理副本，不创建员工业务版本，也不改变版本号、上传人、上传时间、备注或内容校验值。
- 切换物理副本前必须验证其内容校验值与业务版本 `checksum` 一致。

数据库完整性必须同时约束：

- `data_file_revisions(project_id, file_id)` 必须指向同项目的 `data_file_resources`。
- `supersedes_revision_id` 必须指向同一 `project_id + file_id` 的较低版本。
- `current_revision_id` 必须指向同一项目、同一文件且状态为 READY 的版本；READY 条件由原子切换服务校验并以集成测试保护。
- `published_revision_id` 必须属于该模型的 `model_file_id`，不能冻结其他模型版本。
- `section_node_id` 必须属于同一项目。
- 上述同项目关系优先使用组合唯一键和组合外键约束，不能只依赖前端或单列 ID。

### 5.4 Viewer 与访问票据

- GLANDAR、Native 或其他 Viewer 处理任务必须绑定不可变的 `source_revision_id`；任务执行时再解析该版本的当前可读物理副本。
- 任务复用键、READY 列表和 Viewer 授权都必须包含具体源版本。
- 当前模型入口只打开当前最高成功版本。
- 历史版本只能从版本历史明确选择后再签发票据。
- 下载票据绑定项目、用户、文件、具体版本、允许动作和过期时间。
- Viewer 票据绑定项目、用户、具体版本和对应处理任务。
- 当前别名票据在当前版本变化后不能漂移到新内容；版本明确票据始终只能读取签发时的版本。
- 协同侧 `collab_asset_access_sessions` 必须保存 `projectId`、`userId`、`memberId`、`memberAuthVersion`、`workspaceSessionId`、允许动作、过期时间和随机票据摘要。版本化资产保存 `revisionId + 版本内容校验值`；尚无业务版本的存量普通文件保存 `legacyFileId + 签发时的 objectVersionId + 内容校验值`，两种目标必须二选一。
- 每次打开文件、Range 分段读取或请求 Viewer 资源时，受控网关都重新检查工作区、成员状态、`authVersion` 和动作权限；不能用无法即时撤销的长期直连对象存储 URL 替代。
- 对版本化资产，网关按 `revisionId` 解析该版本当前可读的物理副本并再次比对内容校验值；存储迁移后旧票据仍指向同一业务内容。对无业务版本的存量普通文件，网关只允许读取票据中固定的 `objectVersionId`，对象失效或校验值变化时失败关闭，不自动切换到其他内容。

### 5.5 上传会话与孤儿清理

模型上传不得直接复用受 NAS 灰度、目录和根映射限制的现有 Controlled NAS 前端入口。共享底座新增受控模型上传服务，按协同 `BIM:CREATE` 或 `BIM:UPLOAD_VERSION` 权限写入统一文件服务。

协同后端新增 `collab_model_upload_sessions`，负责身份、幂等和上传编排；共享文件服务只负责暂存对象和最终文件写入，不能反向依赖协同成员表。上传会话至少保存：

- 上传会话 ID、`project_id`、可选 `model_id`；
- `member_id`、`member_auth_version`、`workspace_session_id`；
- 幂等键、请求内容摘要、模型名称、节点 ID、备注、声明文件名、内容类型、文件大小和可选客户端校验值；
- 单次上传票据摘要及票据过期时间；
- 暂存对象标识、状态、过期时间、创建和完成时间；
- `PREPARED`、`UPLOADED`、`FINALIZED`、`ABORTED` 或 `EXPIRED` 状态。

流程固定为：

1. 通过四道闸门后创建上传会话，同一项目、成员和幂等键只能对应同一请求摘要。prepare 响应返回 `uploadSessionId`、短时单次 `uploadTicket`、固定 `uploadUrl`、过期时间、最大字节数和允许内容类型。
2. 浏览器向冻结的 content 接口流式 PUT 文件。网关校验上传票据、项目、上传会话、成员 `authVersion`、声明大小和服务端计算的校验值，再把字节流写入统一文件服务暂存区；此时不生成业务版本号，也不把整个文件缓存在应用内存。
3. finalize 时重新校验工作区、成员、`authVersion`、动作权限、模型和节点归属。
4. 校验通过后，协同后端以 `source_upload_session_id` 调用共享版本服务；共享服务在事务中创建物理对象绑定并分配业务版本号，协同上传会话随后标记为 FINALIZED。
5. 同一上传会话重复 finalize 时，共享服务按唯一 `source_upload_session_id` 查回原 `modelId + revisionId`，协同端补记 FINALIZED 并返回原结果；请求摘要不一致或当前成员已撤权时拒绝。
6. 定时清理 ABORTED、EXPIRED 和超过时限未 finalize 的暂存对象；清理动作写审计并可重试。

## 6. 模型版本生命周期

### 6.1 新增模型

1. 员工进入“模型协同”，点击“新增模型”。
2. 填写模型名称、选择文件、填写可选备注。
3. 若当前项目存在可选择工程节点，显示工程节点选择器；否则完全不显示。
4. 员工可不选择节点，模型进入“未归属模型”。
5. 文件服务成功保存文件后，平台创建逻辑模型及 `V1` 业务版本。
6. Viewer 处理成功后，`V1` 成为当前版本；失败则保留失败记录和原因。

### 6.2 上传新版本

1. 员工进入已有模型详情，点击“上传新版本”。
2. 选择新文件并填写可选备注。
3. 模型名称和工程节点从逻辑模型继承，不重复选择。
4. 文件保存成功后，由服务端分配下一个版本号。
5. 新版本进入处理中，旧版本继续作为当前可用版本。
6. 新版本处理成功后，仅当其版本号高于当前版本时自动成为当前版本。
7. 处理失败时保留失败版本，当前版本不变。

```mermaid
flowchart TD
  START["进入模型协同"] --> ACTION{"新增模型或上传新版本"}
  ACTION -->|新增模型| TREE{"存在 ACTIVE 业务节点"}
  TREE -->|是| PICK["可选工程节点"]
  TREE -->|否| HIDE["不显示节点字段"]
  ACTION -->|上传新版本| INHERIT["继承模型名称和工程节点"]
  PICK --> SAVE["文件服务保存"]
  HIDE --> SAVE
  INHERIT --> SAVE
  SAVE --> REV["服务端生成不可变版本"]
  REV --> PROCESS["按版本处理 Viewer"]
  PROCESS --> RESULT{"处理结果"}
  RESULT -->|成功且版本更高| CURRENT["切换为当前版本"]
  RESULT -->|成功但版本较低| HISTORY["保留为可用历史版本"]
  RESULT -->|失败| FAILED["保留失败记录，旧版本继续可用"]
```

### 6.3 并发与幂等

- 上传请求使用幂等键，重复点击和网络重试不能重复创建版本。
- 服务端锁定逻辑文件并分配版本号，不能出现两个 `V2`。
- `V3` 先处理成功、`V2` 后处理成功时，当前版本保持 `V3`。
- 文件尚未保存成功时不消耗正式业务版本号。
- 文件已保存但业务事务失败时，物理对象进入清理队列，不产生不可见孤儿资产。
- 对处理失败的同一物理文件可以重试处理；重新上传修正文件则创建新业务版本。

### 6.4 归档

- 只有项目负责人可以归档或恢复模型。
- 归档不删除任何版本或物理证据。
- 归档后不允许上传新版本，也不进入默认模型列表。
- 历史记录、审计和已有关联问题仍可按权限查看。

## 7. 工程树联动

### 7.1 可选择节点判断

协同端通过专用只读适配接口读取 `masterdata_section_nodes`，不直接复用项目管理平台前端接口或 JWT。

节点选择器只返回：

- 属于当前项目；
- `deleted=0`；
- `status=ACTIVE`；
- `code` 不是自动初始化根节点使用的 `ROOT`。

现有工程树没有节点类型字段，因此第一版允许选择任意 ACTIVE、非 `ROOT` 节点，不伪装成已经识别楼层或专业类型。仅有自动根节点不算“工程树已维护”；历史项目若存在顶层非 `ROOT` 的有效节点，仍可正常选择。

### 7.2 绑定规则

- 一个逻辑模型第一版最多绑定一个工程节点。
- 工程节点绑定在逻辑模型层，所有版本自动继承。
- 节点 ID 是稳定关系；节点改名或移动后，模型继续关联同一节点，展示路径随工程树更新。
- 新增模型时节点为可选项；未选择时进入“未归属模型”。
- 只有项目负责人可以调整已有模型节点，调整必须记录旧节点、新节点、操作人、时间和原因。

### 7.3 停用与删除

- 停用节点保留历史显示，但不能接收新模型。
- 已绑定停用节点的模型不能上传新版本，必须先由负责人移动到有效节点。
- 节点或其任意子节点存在模型绑定时，项目管理平台必须阻止删除整棵子树。
- 负责人先移动或解除全部模型关联后，才允许删除节点。
- A 项目模型永远不能绑定 B 项目节点。

## 8. 项目经营页面

### 8.1 数据复用

协同经营页面读写现有 `core_project_business_profiles`，不创建 `collab_business_profiles` 或其他副本。

第一版支持：

- 预算金额
- 合同金额
- 已回款金额
- 自动计算的未回款金额和回款进度
- 回款状态和预计回款日期
- 合同甲方
- 项目进度和计划交付日期
- 经营备注

第一版不包含成本、发票、供应商付款、应付、已付款或收付款流水。

### 8.2 权限与响应

- 只有有效 `PROJECT_OWNER` 且仍是项目管理平台 `PROJECT_ADMIN` 的用户可以读取或修改经营页面。
- 普通员工的导航和路由契约中不返回“项目经营”入口。
- 员工直接访问经营接口时由后端拒绝。
- 普通员工使用的项目 DTO 不包含经营字段，不能采用返回空值后前端隐藏的方式作为最终边界。
- `core_project_business_profiles` 增加 `row_version BIGINT NOT NULL DEFAULT 0`。
- GET 返回 `rowVersion`，PUT 必须提交 `expectedVersion`。
- 更新使用 `WHERE project_id = ? AND row_version = expectedVersion` 原子递增；影响行数为零时返回 HTTP 409 和最新版本，不允许无条件覆盖。
- 首次创建使用 `expectedVersion=0` 和项目唯一键保证并发下只创建一行。
- 共享经营服务在同一事务中读取修改前值、写入新值并记录前后差异、操作者、项目和时间；协同适配层不能只记录修改后的结果。

## 9. 页面与交互

### 9.1 主导航

- 项目概览
- 项目文件
- 模型协同
- 质量问题
- 项目经营：仅负责人显示
- 团队设置：仅具有团队管理权限的负责人显示

### 9.2 模型列表

每个模型显示：

- 模型名称
- 工程节点路径或“未归属”
- 当前版本
- 当前处理状态
- 最近上传人和上传时间
- 查看、下载、版本历史和上传新版本动作

支持按模型名称、工程节点、状态和上传人筛选。归档模型通过单独筛选查看。

### 9.3 模型详情

- 页面上部展示当前版本 Viewer。
- 页面下部使用版本时间线展示版本号、上传人、上传时间、备注、补充说明、处理状态和文件大小。
- 文件已完成落盘的 PROCESSING、READY 和 FAILED 历史版本都可下载源模型文件。
- 只有对应 Viewer 任务 READY 的版本可以三维预览；FAILED 历史版本显示失败原因并允许有权限人员重试处理。
- 质量问题显示其绑定的具体版本，不能自动漂移到当前版本。

### 9.4 项目文件

- 项目员工可以搜索、预览和下载当前项目全部普通文件。
- 模型文件展示当前版本，并提供“进入模型协同”入口。
- 普通文档继续使用项目管理平台文件服务，不在协同端复制文件。
- 有业务版本的普通文件按当前 `revisionId` 签发票据；尚无业务版本的存量普通文件使用只读兼容票据，固定到签发时的物理对象和校验值，不显示虚假版本历史。
- 外部成员本批不显示项目文件；显式资产分享账本落地后再开放明确分享的文件。

### 9.5 响应式范围

桌面 Web 和手机浏览器使用同一套响应式页面。手机端必须支持模型列表、版本历史、上传、下载和经营信息维护；完整三维 Viewer 可继续使用受控 Web Viewer。小程序和企业微信入口不属于本批。

## 10. 接口契约方向

协同网关接口路径冻结如下；实施计划只能补充请求和响应字段，不能改变项目作用域或资源层级：

### 10.1 协同网关

- `GET /api/collaboration/projects/{projectId}/engineering-tree`
- `GET /api/collaboration/projects/{projectId}/files`
- `POST /api/collaboration/projects/{projectId}/files/{fileId}/preview-tickets`
- `POST /api/collaboration/projects/{projectId}/files/{fileId}/download-tickets`
- `POST /api/collaboration/projects/{projectId}/files/{fileId}/versions/{revisionId}/preview-tickets`
- `POST /api/collaboration/projects/{projectId}/files/{fileId}/versions/{revisionId}/download-tickets`
- `GET /api/collaboration/projects/{projectId}/models`
- `POST /api/collaboration/projects/{projectId}/models:prepare-upload`
- `GET /api/collaboration/projects/{projectId}/models/{modelId}`
- `POST /api/collaboration/projects/{projectId}/models/{modelId}/versions:prepare-upload`
- `GET /api/collaboration/projects/{projectId}/model-uploads/{uploadSessionId}`
- `PUT /api/collaboration/projects/{projectId}/model-uploads/{uploadSessionId}/content`
- `POST /api/collaboration/projects/{projectId}/model-uploads/{uploadSessionId}:finalize`
- `DELETE /api/collaboration/projects/{projectId}/model-uploads/{uploadSessionId}`
- `GET /api/collaboration/projects/{projectId}/models/{modelId}/versions`
- `POST /api/collaboration/projects/{projectId}/models/{modelId}/versions/{revisionId}:retry-processing`
- `POST /api/collaboration/projects/{projectId}/models/{modelId}/versions/{revisionId}/notes`
- `POST /api/collaboration/projects/{projectId}/models/{modelId}/versions/{revisionId}/viewer-tickets`
- `POST /api/collaboration/projects/{projectId}/models/{modelId}/versions/{revisionId}/download-tickets`
- `PATCH /api/collaboration/projects/{projectId}/models/{modelId}/engineering-node`
- `POST /api/collaboration/projects/{projectId}/models/{modelId}:archive`
- `POST /api/collaboration/projects/{projectId}/models/{modelId}:restore`
- `GET /api/collaboration/projects/{projectId}/business-profile`
- `PUT /api/collaboration/projects/{projectId}/business-profile`

所有接口继续使用 `X-Collaboration-Session` 作为用户身份与工作区认证方式，不新增第三种身份认证头。仅 content PUT 额外携带 `X-Collaboration-Upload-Ticket`：它是 prepare 签发的短时、单次上传操作能力，不代表用户身份，使用后立即失效，并且必须从访问日志、错误信息和监控标签中脱敏。

### 10.2 共享资产服务

共享资产服务必须提供：

- 原子创建逻辑模型和首个业务版本；
- 向稳定模型追加版本；
- 按版本查询元数据；
- 按版本签发文件访问能力；
- 按版本创建、查询和重试 Viewer 任务；
- 按不可变版本冻结发布或交付引用；
- 校验模型、版本、节点和项目归属。

协同网关使用共享服务，不允许直接拼接原始对象存储路径。

## 11. 异常处理

| 场景 | 处理 |
|---|---|
| 文件上传未完成 | 不生成正式版本，可安全重试 |
| 文件保存成功、业务事务失败 | 标记物理对象待清理，不产生业务版本 |
| 同一幂等键携带不同请求内容 | 返回 409，不复用旧上传会话 |
| finalize 前成员被移除或权限变化 | 中止会话，不创建模型或版本，暂存对象进入清理 |
| Viewer 处理失败 | 保留 FAILED 版本和原因，旧当前版本继续可用 |
| 工程节点提交前被停用 | 拒绝提交并要求刷新节点 |
| 模型节点停用后上传新版本 | 拒绝，负责人先迁移节点 |
| 并发上传版本冲突 | 服务端重新读取并分配唯一版本号 |
| 重复请求 | 幂等返回原结果，不重复创建 |
| 当前版本被更高版本抢先更新 | 较低版本保留历史，不回退当前指针 |
| 模型已归档 | 拒绝新增版本，允许受控读取历史 |
| 经营数据并发修改 | 返回冲突，展示最新数据后重新确认 |
| 会话过期或成员移除 | 返回会话失效并回到项目大厅 |
| 跨项目猜测 ID | 统一不可见，不泄露目标资源信息 |

前端错误提示必须告诉用户下一步操作，不展示数据库、对象存储路径或内部异常堆栈。

## 12. 存量数据接入

存量接入原则是“能证明才登记，不能证明就待治理”：

1. 对能找到当前有效物理对象的现有模型，创建 `V1` 业务版本并指向该对象。
2. 已有 READY Viewer 任务只有在能证明源文件关系时才绑定到对应 `V1`。
3. 无法证明文件、对象或 Viewer 关系的模型标记为“历史数据待治理”。
4. 待治理模型可以继续按现有安全能力读取，但不得显示虚假的完整版本历史。
5. 无业务版本的存量普通文档继续通过当前文件兼容票据读取；票据固定签发时的物理对象和校验值，物理对象变化后旧票据失败关闭而不能漂移到新内容。
6. 存量接入不覆盖、不重新上传、不删除现有文件和 Viewer 产物。
7. 唯一约束上线前必须扫描重复 `model_file_id`；发现一个文件被多个有效模型集成使用时停止迁移并形成治理清单，不能自动合并。
8. 新 Flyway 版本号由 main agent 统一分配；协同侧只提交迁移申请、数据检查和 SQL 候选。

## 13. 研发责任区与集成顺序

### 13.1 文件责任区

| 批次责任方 | 文件范围 | 责任 |
|---|---|---|
| 共享底座／main 集成批次 | 共享资产、存储、Viewer、迁移相关模块 | 版本账本、对象绑定、版本票据、按版本 Viewer、存量接入 |
| 共享工程树／main 集成批次 | `backend/delivery-master-data/**` 中冻结的最小文件清单 | 同项目节点校验、绑定节点和子树删除阻断 |
| 协同开发批次 | `backend/delivery-collaboration/**` | 工作区门面、项目隔离、角色动作、经营适配、协同审计 |
| 协同前端批次 | `collaboration-frontend/**` | 文件、模型、版本、经营和质量问题页面 |
| 项目管理前端责任方 | `frontend/**` | 共享能力回归及后续项目管理端版本展示 |

任何批次启动前必须冻结具体文件清单。协同开发不得修改项目管理平台 agent 正在修改的同一文件；确需调整共享文件时，必须转入共享底座／main 集成批次。

### 13.2 环境边界

- 协同候选后端：`18081`。
- 协同候选数据库：独立临时库或正式库快照。
- 统一 JAR 候选验证：main agent 在 `18184` 完成。
- 正式后端：`8080`，未经单独批准不得切换。
- 正式数据库：功能分支不得执行 Flyway。
- 项目管理平台前端和协同前端继续独立构建、独立发布。

### 13.3 实施依赖顺序

1. 冻结共享数据契约、迁移申请、存量检查和安全权限。
2. 建立业务版本账本、原子上传、版本历史和版本绑定下载票据。
3. 让模型集成、GLANDAR 和 Viewer 全链路绑定具体版本。
4. 开发协同工程树、项目文件、模型列表、模型详情和版本上传页面。
5. 开发负责人项目经营页面及员工经营字段零暴露门禁。
6. 在稳定版本 ID 上开发质量问题，并关联具体版本。
7. main agent 在 `18184` 合包，双端回归后先报告，不直接发布。
8. 单开测试 agent 做真实项目、真实账号和真实 READY 模型验收。

## 14. 验收门禁

### 14.1 项目隔离与权限

- 同一用户拥有甲、乙项目时，甲项目会话不能访问乙项目文件、模型、版本、节点、经营数据或票据。
- 内部 PARTICIPANT 可以查看、预览、下载当前项目文件并上传模型，但不会因此获得全项目质量问题或任务写权限。
- 普通员工的接口响应和浏览器网络数据中没有预算、合同额和回款字段。
- 没有业务 revision 的存量普通文档仍可通过当前文件票据预览和下载，票据不能漂移到后续替换对象。
- 项目负责人可以在协同端维护经营信息，并回写项目管理平台同一份台账。
- 两名负责人基于同一经营 `rowVersion` 修改时，只能一人成功，另一人收到 409 和最新数据。
- 外部成员在本批默认不能访问项目文件或模型；不存在显式分享账本时不能通过猜 ID 绕过。
- 成员被移除或角色变化后，旧工作区、下载票据和 Viewer 票据立即失效。

### 14.2 工程树

- 仅有自动 ROOT 时不显示节点选择器。
- 只返回当前项目的 ACTIVE 业务节点。
- A 项目模型不能选择 B 项目节点。
- 节点改名或移动后，模型仍通过稳定 ID 保持关联。
- 有模型绑定的节点或子树不能直接删除。
- 停用节点不能接收新模型或新版本。

### 14.3 模型版本

- 首次新增模型生成 `V1`，后续通过模型详情生成 `V2、V3……`。
- 修改文件名不会断开版本链，同名不同模型不会被自动合并。
- 多人并发上传不能产生重复版本号。
- 重复 prepare/finalize 不会产生重复版本；同一幂等键更换文件或备注时返回冲突。
- finalize 前撤回成员权限时不创建版本，暂存对象最终被清理。
- `V3` 先成功、`V2` 后成功时，当前版本不回退。
- 新版本处理失败时，旧版本仍可预览和下载。
- Viewer 处理失败的版本仍可下载其已落盘源模型文件，但不能伪装成可三维预览。
- 历史预览和下载只能读取明确选择的版本。
- 任一前序版本、当前版本、发布版本、物理对象版本或工程节点的跨项目/跨模型组合都会被数据库约束或服务端门禁拒绝。
- 物理对象迁移不会出现在员工版本历史中。
- 上传人、上传时间、备注、校验值和处理结果均可追溯。

### 14.4 双端与真实环境

- 项目管理平台现有文件、READY Viewer、项目权限和经营台账回归通过。
- 协同 Web 在桌面宽度和手机宽度下无横向溢出，核心动作可完成。
- 使用真实测试项目、真实项目负责人、真实员工和真实 READY 模型完成浏览器验收。
- 统一 JAR 只在 `18184` 验证；没有明确发布批准时，正式 `8080` 保持不变。

## 15. 成功标准

本设计完成后，员工可以在固定项目协同空间中可靠地新增模型、追加版本、选择工程节点、追溯上传历史并访问项目全部文件；项目负责人可以维护同一份项目经营台账；普通员工和外部成员无法读取经营数据；每个文件、模型、版本、节点、Viewer 和经营动作都受到当前项目边界约束。

上层质量问题随后使用稳定的 `modelId + revisionId` 关联模型证据，避免未来版本升级造成问题记录漂移。
