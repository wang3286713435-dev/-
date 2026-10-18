# DataHub 与协同平台真实绑定及员工基础协同上线实施计划

更新时间：2026-07-28

文档状态：`APPROVED / IMPLEMENTATION_STARTED`

来源规格：`docs/superpowers/specs/2026-07-28-datahub-collaboration-real-binding-launch-design.md`

规格状态：`USER_APPROVED`

规划时观测主线：`main@01478cbaddee3506d5607e2d69002ac7e00b970e`

规划分支：`codex/collaboration-g0-real-poc@9ba2e214`

正式发布状态：`NOT_STARTED`；本计划只授权形成隔离候选和验收证据，正式发布需要用户再次明确批准

## 1. 本计划完成后的真实结果

本批完成后，公司内部员工可以使用同一套 DataHub 公司账号和项目权限进入卓羽项目协同 Web，并在本人有权访问的项目内完成：

- 查看项目概览和有效成员。
- 使用唯一的项目讨论区发送纯文字消息。
- 发起一对一员工对话。
- 在项目讨论中 `@` 当前项目员工。
- 查看未读消息和“@我的”。
- 分享已有 DataHub 文件或模型的只读引用卡片。
- 从卡片跳回 DataHub 受控页面；卡片本身不复制文件，也不授予新权限。

本批不开放完整文件管理器、聊天附件上传、外部成员、在线状态、语音视频、任意群聊、协同移动 Web 专属复杂交互、BIM Viewer 或 BIM-LW Worker。

### 用简单的话理解三个交付门禁

| 门禁 | 解决的问题 | 通过后能做什么 |
|---|---|---|
| Gate A：身份与项目隔离 | “你是谁、还能否进入这个项目、退出后旧会话是否失效” | 使用同一账号安全进入协同平台 |
| Gate B：员工消息协同 | “消息发给谁、能否串项目、弱网会不会重复发送” | 项目讨论、一对一、@、未读 |
| Gate C：资源引用 | “聊天中引用哪个文件/模型、当前是否仍有权查看” | 分享只读卡片并受控跳回 DataHub |

只有 A、B、C 全部通过，才称为“员工基础协同发布候选”；仍不等于正式上线。

## 2. 不可突破的产品和安全边界

1. DataHub 的 `core_users`、项目成员关系、角色模板和有效权限是唯一权威。
2. Collab 只保存协同业务数据，不建立第二套员工、项目、权限或文件台账。
3. 每次协同请求由后端重新检查账号、Web 会话、项目成员、项目状态和动作权限；前端传来的 `projectId` 不能单独作为授权依据。
4. 一对一对话的全部读取、发送、已读和搜索操作都必须同时验证当前用户是参与者；无权访问统一返回 404，避免泄露对话存在性。
5. 文件和模型卡片只是引用。发送卡片不会给接收者新增权限，读取卡片时必须重新检查当前权限。
6. `viewer.enabled=false` 时，模型卡片只显示元数据和“预览尚未开放”，不能调用旧 Viewer 票据。
7. BIM-LW Worker、Retry、灰度准入和正式任务消费保持关闭；不得创建正式 job、attempt、outbox 或 READY。
8. 微信小程序仍是主要移动终端；本批只保证桌面 Web，协同移动 Web 是降级入口，不投入长按、多选等专属开发。
9. 正式 `8080`、正式数据库、正式 MinIO 和公网网关在候选阶段只读；不得停止、替换、迁移或写入。

## 3. 基线、分支和迁移策略

### 3.1 开工基线

实施不能继续使用当前已经长期分叉的规划工作树。用户批准本计划后按以下顺序创建干净实施分支：

1. 只读确认 `/Users/vc/Documents/数字化交付平台` 的最新、已验收 `main`。
2. 记录 main SHA、最高 Flyway 版本、正式 `8080` PID/JAR SHA、正式数据库 Flyway 摘要和功能开关。
3. 从最新 main 创建独立工作树和分支 `codex/datahub-collaboration-launch`。
4. 按顺序摘取三笔已确认规格提交：
   - `3731931f`
   - `5fd37e0b`
   - `9ba2e214`
5. 摘取本实施计划提交。
6. 运行现有后端、DataHub、Collab 和契约基线检查；基线不绿则先报告，不把既有失败归因于本批。

### 3.2 迁移号规则

主线集成时最高迁移为 V72，实际分配为：

- Gate A：V73（统一 Web 会话）、V74（工作区唯一性）、V75（项目角色权限）
- Gate B：V76（消息台账）
- Gate C：V77 之后另行领取，不在本批实现

迁移编号来自开工时最新 main 的连续空闲号。禁止修改 V72 及更早迁移，也禁止把旧候选中的同号迁移带入主线。

迁移依赖必须写入 contract test：

| 迁移 | 前置底座 |
|---|---|
| Gate A / V73–V75 | V48 协同会话、V52 移动基础、V65 账号版本、V66 DataHub 角色模板 |
| Gate B / V76 | Gate A、V48 协同项目成员 |
| Gate C / V77+ | Gate B、V56 文件版本、V71 对象优先统一文件能力 |

升级验证除 fresh 和 V72 起点外，还必须从开工时实际读取的正式 Flyway V61 结构/数据快照升级；缺少任一前置表、列或索引时 preflight 立即中止。

### 3.3 环境规则

| 环境 | 用途 | 约束 |
|---|---|---|
| 本地单元测试 | 红灯/绿灯、小模块回归 | 不访问正式服务 |
| 固定隔离候选 `18184` | 统一 JAR、OpenAPI、DataHub/Collab 联调 | 仅在端口空闲时使用；不得终止其他任务占用的进程 |
| 隔离 MySQL `13326` | fresh migration、V61/V72 升级、并发和回滚验证 | 数据库前缀 `delivery_platform_collab_launch_` |
| 前端本地端口 | DataHub、Collab 页面联调 | 只指向 `18184` 候选 |
| 正式 `8080` | 正式服务 | 候选阶段只读取指纹和健康状态 |

隔离候选不写正式 MinIO。资源卡片联调使用已登记的只读资源夹具或隔离前缀，不能生成或修改正式 BIM-LW 产物。

## 4. 技术依赖图

```mermaid
flowchart TD
  P0["PLAN-0 用户批准实施计划"] --> B0["BASE-0 最新 main 与隔离环境冻结"]
  B0 --> A0["A-0 OpenAPI、DDL、权限与错误码冻结"]

  A0 --> A1["A-1 统一 Web 会话台账"]
  A1 --> A2["A-2 DataHub JWT 绑定 sid 与 authVersion"]
  A2 --> A3["A-3 DataHub/Collab 统一撤销"]
  A3 --> A4["A-4 Collab Cookie、CSRF 与一次性启动票据"]
  A4 --> A5["A-5 统一项目权限拦截器"]
  A5 --> A6["A-6 协同审计写入与受权查询"]
  A6 --> CA["CONTRACT-A 生成身份与权限契约"]
  CA --> A7["A-7 DataHub 与 Collab 前端接线"]
  A7 --> GA["GATE-A 身份与隔离验收"]

  GA --> B1["B-1 消息台账"]
  B1 --> B2["B-2 项目讨论与一对一对话"]
  B2 --> B3["B-3 消息、幂等、游标与限流"]
  B3 --> B4["B-4 @、已读与未读"]
  B4 --> CB["CONTRACT-B 生成消息契约"]
  CB --> B5["B-5 Collab 消息界面与三秒增量拉取"]
  B5 --> GB["GATE-B 消息协同验收"]

  GB --> C1["C-1 资源引用与访问会话台账"]
  C1 --> C2["C-2 文件/模型只读选择和动态脱敏"]
  C2 --> C3["C-3 两阶段受控跳转"]
  C3 --> CC["CONTRACT-C 生成资源契约"]
  CC --> C4["C-4 资源卡片界面"]
  C4 --> GC["GATE-C 资源引用验收"]

  GC --> I0["INT-0 fresh/V61/V72 升级与三端统一候选"]
  I0 --> Q0["QA-0 安全、性能、回滚和零 BIM-LW 写入"]
  Q0 --> U0["UAT-0 两项目四员工两工作日灰度"]
  U0 --> R0["CANDIDATE-DONE 只报告"]
  R0 -.用户单独批准.-> REL["正式发布"]
```

## 5. 文件所有权与并行开发规则

为避免多个开发任务同时编辑同一个安全核心文件，所有权按下表冻结：

| Owner | 负责范围 | 独占热点文件 |
|---|---|---|
| CORE-AUTH | 核心 Web 会话、JWT、退出和账号版本 | `delivery-core/**/auth/**`、`SecurityConfig.java` |
| COLLAB-SECURITY | 启动票据、Cookie、工作区门禁、CSRF、功能开关 | `delivery-collaboration/**/webauth/**`、`session/**`、新 `security/**` |
| COLLAB-MESSAGING | 对话、消息、@、已读与未读 | 新 `delivery-collaboration/**/messaging/**` |
| COLLAB-RESOURCE | 资源引用、访问票据和共享 Gateway 适配 | 新 `delivery-collaboration/**/resource/**`、对应 `delivery-app` adapter |
| CONTRACTS | OpenAPI 与生成 TypeScript 契约 | `delivery-shared/**/contract/**`、`packages/platform-contracts/**` |
| DATAHUB-FE | DataHub 退出、进入协同、权限管理深链 | `frontend/**` |
| COLLAB-FE | Collab 导航、成员、消息、资源页面 | `collaboration-frontend/**` |
| INTEGRATOR | Flyway、统一配置、统一 JAR、冲突收口 | `delivery-app/**/migration/**`、`application.yml`、最终接线热点 |

规则：

- 一个任务需要修改其他 Owner 的文件时，先通过窄接口或交接提交，不直接并行改同一文件。
- Flyway 和共享 OpenAPI 只能由 INTEGRATOR/CONTRACTS 单点修改。
- 每笔提交只包含一个任务范围；不夹带测试代理报告、旧 PoC 或无关工作树脏文件。
- 当前规划工作树中已有的 `.impeccable/`、PoC、旧规格和测试报告修改全部视为他人资产，不得纳入实施提交。

### 5.1 计划中的主要文件地图

Gate A 主要修改或新增：

- `backend/delivery-core/src/main/java/com/zhuoyu/delivery/core/auth/**`
- `backend/delivery-core/src/main/java/com/zhuoyu/delivery/core/config/SecurityConfig.java`
- `backend/delivery-collaboration/src/main/java/com/zhuoyu/delivery/collaboration/webauth/**`
- `backend/delivery-collaboration/src/main/java/com/zhuoyu/delivery/collaboration/session/**`
- 新增 `backend/delivery-collaboration/src/main/java/com/zhuoyu/delivery/collaboration/security/**`
- `frontend/src/modules/auth/**`
- `frontend/src/modules/core/api/collaboration.ts`
- `frontend/src/modules/core/pages/AdminEmployeesPage.vue`
- `collaboration-frontend/src/api/client.ts`
- `collaboration-frontend/src/lib/session.ts`
- `collaboration-frontend/src/composables/useProjectWorkspace.ts`
- `collaboration-frontend/src/views/ProjectTeamView.vue`

Gate B 主要新增：

- `backend/delivery-collaboration/src/main/java/com/zhuoyu/delivery/collaboration/messaging/**`
- `collaboration-frontend/src/api/messaging.ts`
- `collaboration-frontend/src/composables/useProjectMessages.ts`
- `collaboration-frontend/src/components/messages/**`
- `collaboration-frontend/src/views/ProjectMessagesView.vue`

Gate C 主要新增：

- `backend/delivery-collaboration/src/main/java/com/zhuoyu/delivery/collaboration/resource/**`
- `backend/delivery-app/src/main/java/com/zhuoyu/delivery/app/integration/collaboration/**`
- `collaboration-frontend/src/api/resources.ts`
- `collaboration-frontend/src/components/resources/**`
- `collaboration-frontend/src/views/ProjectResourcesView.vue`

三批共同修改：

- `backend/delivery-shared/**/contract/**`
- `packages/platform-contracts/**`
- `collaboration-frontend/src/router/**`
- `collaboration-frontend/src/components/WorkspaceShell.vue`

## 6. TDD 与提交纪律

每个任务严格采用：

1. 写一个能复现缺口的失败测试。
2. 运行目标测试并保存红灯原因。
3. 实现刚好使测试通过的最小代码。
4. 运行聚焦测试、模块测试和必要的 MySQL 集成测试。
5. 重构，但不改变已经冻结的外部契约。
6. 做敏感信息、跨项目和功能开关负向检查。
7. 独立提交，提交说明使用 `feat/fix/test/docs(scope): ...`。

不允许用 Mock 页面、测试数据或构建成功替代真实后端闭环；也不允许为了让测试通过而放宽项目门禁。

## 7. Gate A：统一身份、会话与项目隔离

### Task A-0：冻结契约和安全响应

责任：CORE-AUTH、COLLAB-SECURITY、CONTRACTS、INTEGRATOR

交付：

- 冻结 `sid`、`authVersion`、CSRF、Cookie、启动票据和错误码字段。
- 冻结首批权限码：`COLLAB:ENTER:PROJECT`、`TEAM:VIEW:PROJECT`、`TEAM:MANAGE:PROJECT`、`CHAT:VIEW:PROJECT`、`CHAT:SEND:PROJECT`、`CHAT:MENTION:PROJECT`、`FILE:LIST:PROJECT`、`FILE:VIEW:PROJECT`、`FILE:DOWNLOAD:PROJECT`、`FILE:SHARE:PROJECT`、`BIM:LIST:PROJECT`、`BIM:VIEW_METADATA:PROJECT`、`BIM:SHARE:PROJECT`、`DRAWING:VIEW:PROJECT`、`DRAWING:DOWNLOAD:PROJECT`、`BIM:VIEW_LIGHTWEIGHT:PROJECT`、`BIM:DOWNLOAD_IFC:PROJECT`、`BIM:DOWNLOAD_RVT:PROJECT`、`COLLAB_AUDIT:VIEW:PROJECT`。
- 明确 401、403 和隐蔽资源 404 的使用边界。
- 普通业务 DTO、日志和 OpenAPI 示例不返回令牌、Cookie、NAS 路径、bucket、object key 或底层数据库主键；认证接口只按冻结契约返回必要的访问令牌、刷新令牌或一次性交付的 CSRF 原值。
- DataHub Web、Collab Web 和生成契约统一使用不可推断的 conversation、message、member、file、model、version public ID；解析责任由后端统一 opaque-ID codec 承担，解析后仍必须按项目和参与者查询，opaque ID 不能代替授权。

验收：OpenAPI 契约测试先红后绿；DataHub、Collab 和生成 TypeScript 使用同一字段。

### Task A-1：统一 Web 会话台账（V73）

责任：CORE-AUTH、INTEGRATOR

新增：

- `core_user_web_sessions`：保存 `sid`、用户、刷新令牌摘要、签发/过期/撤销时间、设备摘要和最后活动时间。
- `core_user_web_session_csrf_nonces`：保存同一 `sid` 下最多 8 个带过期时间的 CSRF nonce 摘要，支持多项目标签页；只保存摘要，sid 撤销时统一失效。
- Collab 启动票据、大厅会话和工作区会话的 `web_session_id`、`account_auth_version`、`audience` 等绑定字段。

要求：

- 只保存刷新令牌和 CSRF 的不可逆摘要。
- 复用现有 `core_users.auth_version`，禁止第二套账号版本表。
- 刷新令牌轮换使用数据库条件更新，两个并发刷新最多一个成功。
- 所有对既有表新增的列首发必须 nullable 或具有向后兼容默认值，以保证上一版 JAR 能在新 schema 上完成只读和回滚烟测。
- V73 数据处理必须撤销升级前全部 `ISSUED` 启动票据，以及全部 `ACTIVE` 大厅、工作区、Viewer 和文件访问会话；新代码发现 `web_session_id`、`account_auth_version` 或 `audience` 任一为空时强制 fail closed。

测试：fresh MySQL、V61/V72→当前版本升级、带活动旧会话升级后全部失效、唯一约束、并发轮换、事务回滚。

### Task A-2：DataHub JWT 绑定真实会话

责任：CORE-AUTH

修改核心认证服务、JWT provider/filter、principal、claims、登录/刷新/退出 DTO 与 Controller：

- 访问令牌约 15 分钟，携带 `sid + authVersion`。
- 每次请求校验签名、过期、Web 会话未撤销和账号版本未漂移。
- 刷新只接受当前有效刷新令牌，成功后轮换并撤销旧摘要。
- 手机移动会话维持现有独立令牌机制，但账号版本失效时同步拒绝。
- DataHub 账号密码登录在同一事务创建核心 Web session 后签发绑定该 `sid` 的访问/刷新令牌；不得签发无服务端会话的孤立 JWT。

测试：正确/错误密码、停用账号、改密后旧令牌、并发刷新、重放、过期、当前终端退出。

### Task A-3：统一撤销和全部终端退出

责任：CORE-AUTH、COLLAB-SECURITY

实现：

- 当前终端退出：仅撤销当前 `sid` 下的 DataHub、Collab 大厅和工作区会话。
- 全部终端退出、改密、停用、删除和管理员强制下线：原子增加 `core_users.auth_version`，撤销 Web、移动端和 Collab 会话。
- 新增 `POST /api/core/me/sessions:revoke-all`。
- 审计记录操作者、目标员工、原因和结果，不记录令牌。
- DataHub 项目成员、项目角色分配变化只增加受影响协同成员的 `authVersion` 并撤销对应工作区；账号级事件才增加 `core_users.auth_version`。
- DataHub 角色模板权限变化必须 fan-out 到所有受影响项目成员，增加成员版本并撤销其工作区，不能等待员工下次登录才生效。

测试：其他设备是否保留/失效、事务失败回滚、旧工作区与旧资源会话即时拒绝。

### Task A-4：Collab 启动、Cookie 与 CSRF

责任：COLLAB-SECURITY

实现：

- DataHub 启动票据至少 256 位随机值，只保存摘要，默认 60 秒、单次消费。
- 启动码放 URL fragment，Collab 前端读取后立即清除，并通过 POST 兑换。
- Collab 使用一个 Host-only、HttpOnly、Secure、SameSite=Lax 的账号级会话 Cookie，只标识 `sid + authVersion`；前端不保存工作区秘密。
- 大厅会话绑定 `sid + authVersion`，可以列出本人多个有效项目；服务端按 `(sid, projectId)` 保存多个工作区记录，每条额外绑定 `memberId + memberAuthVersion`，因此同一浏览器可以安全打开多个项目标签页。
- 协同域名直接登录继续使用同一个 `core_users` 公司账号校验，成功后创建同样的核心 Web 会话和 Collab Cookie；不得创建协同专属密码或账号。
- 三条原子链固定为：DataHub 登录创建 Web session 后签发 JWT；Collab 直接登录创建 Web session 和大厅会话；DataHub 启动票据兑换复用签发者 `sid`，原子消费票据并创建/更新大厅和工作区会话。
- `projectId` 只用于从当前 `sid` 下选择工作区记录，不能单独授权；不存在该工作区、成员版本漂移或项目不匹配时立即拒绝。
- `password-login`、`auth/exchange` 在尚无 CSRF 时只接受精确 Collab Origin；成功后设置 Cookie，并一次返回 CSRF 原值，服务端只保存摘要。
- 新增 `POST /api/collaboration/auth/csrf:bootstrap`：页面刷新丢失内存 nonce 时，以有效 Cookie 加精确 Origin新增一个短时 CSRF nonce，不立即撤销其他活动标签的 nonce；超过 8 个时只淘汰最旧且最少使用的记录。其余所有写请求必须同时校验 Origin 和任一当前 sid 下有效 CSRF。
- 前端始终使用 `credentials: include`，CORS 只对精确来源启用 `allowCredentials=true`。

测试：重放、过期、错误 audience、错误项目、Origin/CSRF 缺失、Cookie 属性、Referer/日志不含启动码，以及 A/B 两项目标签分别 bootstrap 后交替写入仍互不失效。

### Task A-5：统一项目权限拦截器

责任：COLLAB-SECURITY

新增中央拦截器和请求上下文，统一执行：

1. 账号仍有效。
2. Web 会话未撤销且账号版本一致。
3. 项目仍存在且员工仍是有效成员；ACTIVE 项目按权限执行，归档项目只允许档案策略批准的历史只读动作，所有写操作拒绝。
4. 协同空间与成员投影一致。
5. 项目成员权限版本一致。
6. 当前动作拥有 DataHub 有效权限。
7. 资源属于当前项目。

新 Controller 必须声明动作权限，禁止各自复制安全判断。内部员工角色只允许 DataHub 修改，Collab 成员页只读展示；外部邀请开关保持关闭。

权限计算每次调用核心 `ProjectAuthorizationApplicationService`；Collab 本地角色与权限只作为兼容投影，不能成为内部员工授权事实源。工作区路由项目必须命中当前 `sid` 下相同项目的服务端工作区记录，否则立即拒绝。

同一阶段增加服务端功能闸门：旧 Viewer 会话、模型上传、retry-processing、轻量化申请/重试、旧 Collab 文件预览/下载、经营写入、外部邀请/激活和对应直接 URL，在 `viewer.enabled=false` 或各自开关关闭时于业务调用前统一返回 `FEATURE_DISABLED`；应用启动时断言 BIM-LW Worker/Retry 均为 false。

测试：跨项目、撤权、归档、角色变化、成员投影过期、资源错项目和未知权限码全部 fail closed；直接请求每个关闭的旧 Controller 都返回稳定 `FEATURE_DISABLED`，对应数据库零写入、文件内容零返回。

### Task A-6：协同审计写入与受权查询

责任：COLLAB-SECURITY

实现：

- 新增或扩展 `GET /api/collaboration/projects/{projectId}/audit-events`。
- 仅拥有 `COLLAB_AUDIT:VIEW:PROJECT` 的当前项目员工可读取。
- 记录登录、进入项目、退出、会话撤销、发消息、读取/分享资源和权限拒绝等动作。
- 审计只保存 trace ID、项目、员工、动作、目标不透明 ID、结果和服务器时间；不保存密码、令牌、Cookie、消息正文或存储定位。
- 普通项目管理员默认不能读取一对一消息正文；审计接口也不返回正文。

测试：跨项目、无审计权限、游标篡改、敏感字段扫描和分页稳定性。

### Task A-7：DataHub 与 Collab 前端接线

责任：DATAHUB-FE、COLLAB-FE、CONTRACTS

DataHub：

- 支持当前终端退出和全部终端退出。
- 实现刷新单航班：多个并发 401 只触发一次刷新，其余请求排队；新访问/刷新令牌原子替换，原请求最多重放一次，会话撤销或刷新重放后立即清空本地状态并回登录。
- “进入协同”只按服务端权限显示并签发真实启动票据。
- 权限管理支持按项目/员工深链定位，但 URL 参数只用于定位，不能授权。
- `frontend/package.json` 和锁文件显式接入 `@zhuoyu/platform-contracts`，不得手抄协同 DTO。

Collab：

- 移除 `sessionStorage` 和 `X-Collaboration-Session` 工作区凭据。
- 改用 HttpOnly Cookie 和内存 CSRF。
- 内部成员页改为只读权威视图，管理入口跳 DataHub。
- 首版导航固定为概览、成员、消息、资源；页面能力只读取服务端 context 功能开关，构建变量只能进一步关闭、不能自行开启。
- 文件、模型上传、经营写入、Viewer 和外部邀请在开关关闭时隐藏且直达拒绝，并验证对应后端接口调用数为 0。

DataHub 与 Collab 前端分别形成窄提交；只有 `CONTRACT-A` 生成结果冻结后才能接线。

### Gate A 验收

必须通过：

- 同一员工从 DataHub 进入本人两个项目，不串项目。
- 无项目、归档项目、成员撤权、账号停用和角色变化即时拒绝。
- 当前终端退出不影响其他设备；全部终端退出全部失效。
- 启动票据和刷新令牌不能重放。
- Cookie、CSRF、CORS、Origin 和日志脱敏通过。
- Viewer、BIM-LW Worker、Retry、外部成员仍关闭且无调用。

Gate A 不通过，禁止进入消息开发。

## 8. Gate B：项目讨论、一对一、@ 与未读

### Task B-1：消息台账（V76）

责任：COLLAB-MESSAGING、INTEGRATOR

创建：

- `collab_conversations`
- `collab_conversation_participants`
- `collab_messages`
- `collab_message_mentions`
- `collab_conversation_read_positions`

约束：

- 每项目只有一个项目讨论。
- 同一项目、同一员工对只有一个一对一对话。
- `(conversation_id, sequence)` 唯一并按事务锁递增。
- `(sender, conversation, client_message_key)` 幂等唯一。
- 消息正文上限 4000 字；Gate B 只启用纯文本，`collab_message_asset_refs` 和资源消息类型由 Gate C/V77+ 创建并启用，避免两笔迁移争抢同一表。

### Task B-2：对话服务

责任：COLLAB-MESSAGING

实现：

- 获取/创建唯一项目讨论。
- 获取/创建唯一一对一对话。
- 列出当前员工可见对话。
- 项目讨论按项目成员权限；一对一所有操作同时验证参与者身份。
- 一对一无权访问统一返回 404。
- 项目归档后不再允许新建对话或发送消息；历史消息按核心项目档案策略保持只读，不产生新的未读。
- Repository 的详情、消息读取、发送、历史分页和已读更新必须直接以 `project_id + conversation_public_id + participant_member_id` 查询；零行统一映射同一 404，禁止先按全局 ID 查出对象再鉴权。
- 中央项目拦截器只负责项目门禁，不能替代上述一对一对象级参与者门禁。

测试：并发创建唯一性、跨项目、第三人猜测对话 ID、成员移除和对方停用。

### Task B-3：消息、游标、幂等和限流

责任：COLLAB-MESSAGING

实现：

- 每页最多 50 条，使用带签名的不透明游标。
- 弱网重试复用 `clientMessageKey`，不得重复生成消息。
- 发送限流：每员工每分钟 30 条、10 秒内 10 条；具体值配置化。
- 日志和审计只记录消息 ID、项目、对话、动作与结果，不保存正文。

测试：并发序号、游标篡改、游标错对话、重复幂等键、限流、事务失败和正文脱敏。

### Task B-4：@、已读与未读

责任：COLLAB-MESSAGING

实现：

- `@` 候选只来自当前项目有效员工。
- 服务端验证每个被提及成员，不能相信前端名称。
- `@` 只在项目讨论中生效；一对一对话中的 `@` 字符只是普通文字。
- 发送消息、提及记录和未读事件同事务完成。
- 按最后已读序号计算对话未读和“@我的”。
- 发送者不产生自己的未读。

测试：无效成员、跨项目 mention、重复 mention、已读竞争、重新加入项目和发送者自身未读。

### Task B-5：Collab 消息界面和三秒增量读取

责任：COLLAB-FE、CONTRACTS

实现：

- 项目讨论、一对一列表、历史上拉、消息时间线、纯文本输入框、发送中/失败/重试。
- `@` 选择器、未读角标、“@我的”列表。
- 页面可见时约 3 秒增量拉取；隐藏时暂停，回到前台立即补拉。
- 只有成功处理响应后才推进游标。
- 项目或对话切换后，旧请求晚到不能污染新页面。
- 每个对话和读取方向最多一个在途请求；项目、对话、历史方向和增量方向使用独立游标。
- 切换项目/对话或卸载页面时使用 AbortController 中止旧请求；失败有限退避但不推进游标。
- 收到 401、账号版本漂移或成员撤权时立即停止轮询并清除当前项目缓存，禁止无限刷新/重试。
- 消息正文只做纯文本渲染，禁止 `v-html`。

### Gate B 验收

使用至少两个项目、四个内部员工验证：

- 项目讨论只对本项目员工可见。
- 一对一第三人无法知道其存在。
- @、已读、未读和弱网重试正确。
- 页面隐藏不轮询，恢复后不丢消息。
- 撤权、停用和角色变化后旧页面下一次请求立即退出。
- 消息正文不进入服务器日志、审计或错误响应。

Gate B 不通过，禁止开放资源卡片。

## 9. Gate C：DataHub 文件与模型只读引用

### Task C-1：资源引用和访问会话台账（V77+，本批不实现）

责任：COLLAB-RESOURCE、INTEGRATOR

创建 `collab_message_asset_refs`、资源引用显示快照、一次性启动票据和短时访问会话表。票据和会话只保存摘要，并绑定：

- `sid`
- 账号版本和项目成员版本
- 项目
- 文件/模型
- 精确文件版本或模型版本
- 动作
- 过期和单次消费状态

不得写 BIM-LW job、attempt、outbox 或 READY。

### Task C-2：资源选择与动态脱敏

责任：COLLAB-RESOURCE

实现：

- 复用 DataHub 统一文件查询服务和不透明文件 ID，不复制 SQL、不新建文件 Repository。
- 复用现有模型查询 Gateway，只读取元数据。
- 卡片 DTO 明确分成不可变的 `shared*` 分享快照和动态的 `current*` 当前状态；发送时冻结分享版本、名称和类型。
- 展示时重新检查当前员工、项目、动作权限、文件/模型状态。
- 文件改名可更新当前显示名；文件归档、删除、撤权或版本不可用时动态灰化。
- 无权时只返回“资源当前不可用”，`shared*` 和 `current*` 两组名称/版本都不返回，也不暴露路径或存在性。

### Task C-3：两阶段受控跳转

责任：COLLAB-RESOURCE、DATAHUB-FE、COLLAB-FE

实现：

- 第一步签发默认 60 秒、单次消费的启动码，只保存摘要。
- 启动码放 URL fragment，DataHub 页面读取后立即清除并通过 POST 兑换。
- DataHub 使用 `POST /api/core/collaboration-resource-access/exchange` 原子消费启动码，并创建默认 5 分钟、绑定 `sid + authVersion + memberAuthVersion + project + resource + version + action` 的单资源、单版本、单动作访问会话。
- 兑换成功设置 DataHub 域 Host-only、HttpOnly、Secure、SameSite=Lax 的短时“资源网关浏览器会话”Cookie，并返回非凭据型 opaque `accessId`；同一 Cookie 下可并存多个独立 accessId，每个仍严格绑定单资源、单版本、单动作，且不能升级成完整 DataHub 登录。
- 详情和内容路由固定为 `GET /api/core/collaboration-resource-access/{accessId}/metadata` 与 `GET /api/core/collaboration-resource-access/{accessId}/content`，只接受精确 DataHub HTTPS origin/path。
- 一次性码消费和访问会话创建处于同一事务；Collab 直接登录的员工也通过同一兑换链使用。
- 每次详情、下载以及每一个 Range 请求都重新校验 Cookie、`sid`、账号版本、成员版本、项目、资源、精确版本和动作，不能只在签发时检查。
- 文件只进入上述 DataHub 受控详情/内容路由；模型在 Viewer 关闭时不签发预览票据，也不得出现“预览”动作。

测试同时打开两张不同资源卡片，证明两个 accessId 互不覆盖、互不串权，撤销其中一个不会使另一个扩大权限。

### Task C-4：资源页、选择器和消息卡片

责任：COLLAB-FE、CONTRACTS

实现：

- 新增只读“资源”页和资源选择器。
- 只复用统一文件浏览的查询/分页模式，不带移动、改名、删除、上传等写操作。
- 消息卡片展示分享时版本、当前状态、发送者和动态可用性。
- 每条消息最多关联一个资源卡片，可带不超过 500 个 Unicode 字符的纯文本说明。
- 无权/归档/删除/版本不可用使用统一灰化状态。
- 模型 Viewer 关闭时固定显示“预览尚未开放”。

### Gate C 验收

- A 项目员工不能引用或打开 B 项目资源。
- 分享后撤权、停用、文件归档或资源删除立即失效。
- 文件改名和新版本不会把旧引用错误指向新内容。
- 启动码过期、重放、动作不匹配、版本不匹配全部拒绝。
- 响应、URL、日志和 OpenAPI 不含 NAS 路径、MinIO key/bucket 或永久下载地址。
- Viewer 和 BIM-LW 全程无调用、无任务和无 READY 写入。

## 10. 共享契约与 API 事实源

后端 OpenAPI 是唯一接口事实源。每个 Gate 的后端契约稳定后：

1. 扩展 `delivery-shared` 中的协同 DTO。
2. 从隔离候选实时 OpenAPI 生成 `packages/platform-contracts/src/generated/collaboration-contracts.ts`。
3. DataHub 与 Collab 只引用生成类型，不手抄 DTO。
4. 运行 `pnpm generate` 和 `pnpm check:generated`，保证生成结果无漂移。
5. 接口只做向后兼容字段增加；破坏性变化必须新开版本。

稳定错误码至少覆盖：会话无效、账号版本漂移、项目不可用、权限不足、对话不可见、游标无效、消息限流、资源不可用、票据过期/重放和功能未开放。

### 10.1 冻结的公共路由

身份与项目：

- `POST /api/core/projects/{projectId}/collaboration-launch-tickets`
- `POST /api/core/me/sessions:revoke-all`
- `POST /api/collaboration/auth/exchange`
- `POST /api/collaboration/auth/password-login`
- `POST /api/collaboration/auth/csrf:bootstrap`
- `GET /api/collaboration/me/projects`
- `POST /api/collaboration/projects/{projectId}:enter`
- `GET /api/collaboration/projects/{projectId}/context`

消息与审计：

- `GET /api/collaboration/projects/{projectId}/conversations`
- `POST /api/collaboration/projects/{projectId}/direct-conversations`
- `GET /api/collaboration/projects/{projectId}/conversations/{conversationId}/messages`
- `POST /api/collaboration/projects/{projectId}/conversations/{conversationId}/messages`
- `PUT /api/collaboration/projects/{projectId}/conversations/{conversationId}/read-position`
- `GET /api/collaboration/projects/{projectId}/unread-summary`
- `GET /api/collaboration/projects/{projectId}/mentions/me`
- `GET /api/collaboration/projects/{projectId}/audit-events`

资源：

- `GET /api/collaboration/projects/{projectId}/shareable-resources`
- `POST /api/collaboration/projects/{projectId}/resource-access-tickets`
- `POST /api/core/collaboration-resource-access/exchange`
- `GET /api/core/collaboration-resource-access/{accessId}/metadata`
- `GET /api/core/collaboration-resource-access/{accessId}/content`

前端不得猜测或复用 Viewer/Web 工作区票据；所有路由、audience、Origin、Cookie 和 Range 行为由 `CONTRACT-C` 固定并生成类型。

## 11. 自动化验证顺序

以下命令按当前仓库脚本实际名称核对后执行；如果 main 调整脚本，只更新计划中的命令，不绕过检查。

### 11.1 后端

```bash
./backend/mvnw -f backend/pom.xml clean test
./backend/mvnw -f backend/pom.xml -pl delivery-app -am clean package -DskipTests
```

额外执行：

- fresh MySQL 从 V1 升到当前版本。
- V61 正式受控快照和 V72 主线快照升级到当前版本。
- 会话轮换、消息序号和幂等键的真实 MySQL 并发测试。
- 隔离 JAR 的健康检查、实时 OpenAPI 与敏感日志扫描。

### 11.2 共享契约

```bash
corepack pnpm --dir packages/platform-contracts test
corepack pnpm --dir packages/platform-contracts typecheck
PLATFORM_OPENAPI_URL=http://127.0.0.1:18184/v3/api-docs corepack pnpm --dir packages/platform-contracts generate
PLATFORM_OPENAPI_URL=http://127.0.0.1:18184/v3/api-docs corepack pnpm --dir packages/platform-contracts check:generated
```

### 11.3 DataHub Web

```bash
corepack pnpm --dir frontend test
corepack pnpm --dir frontend typecheck
corepack pnpm --dir frontend build
```

如果规划时缺少 `test` 脚本，先用 Node/TypeScript 建立最小单元测试入口，不能以只有生产构建代替行为测试。

### 11.4 Collab Web

```bash
corepack pnpm --dir collaboration-frontend test
corepack pnpm --dir collaboration-frontend typecheck
corepack pnpm --dir collaboration-frontend build
```

### 11.5 运行态扫描

- 未登录稳定返回 JSON 401，不返回静态资源 500。
- 有身份但无动作权限返回 403；隐蔽资源返回 404。
- 日志和响应不含密码、令牌、Cookie、消息正文、NAS 路径、bucket、object key、数据库连接和引擎密钥。
- 生产构建不包含 localhost、开发登录、Mock 会话或测试账号。
- `viewer.enabled=false`、`bim-lw.worker.enabled=false`、`bim-lw.retry.enabled=false` 通过配置绑定测试；旧 Viewer/Worker/Retry 直达接口硬拒绝。
- 按项目和 BIM-LW 事件类型保存 job、attempt、outbox、READY 前后主键集合并比对，不能只用可能被并发写入干扰的总数。

## 12. 性能与稳定性门禁

在固定隔离候选中执行：

- 两个项目、四类权限身份，至少 100 个并发已登录会话。
- 3 秒消息轮询持续 30 分钟，页面隐藏时请求数降为 0。
- 100 个并发增量读取和 20 个并发消息发送，数据库连接池无耗尽。
- 正常负载下消息增量查询 P95 低于 1 秒、发送确认 P95 低于 2 秒。
- 单员工快速发送触发限流但不影响其他员工。
- 后端重启、网络中断、刷新令牌并发、项目切换和浏览器前后台恢复后不串项目、不重消息、不丢已确认消息。

如果门禁未达标，先优化查询、索引和轮询退避；V1 不临时切 WebSocket 扩大范围。

以下任一条件触发暂停扩大并回滚对应开关：出现一次跨项目/跨私聊成功、消息丢失或不可解释重复；连续 10 分钟 5xx 超过 1%；连续 15 分钟消息查询 P95 超过 2 秒；数据库连接池连续 5 分钟使用率超过 80%；发现 BIM-LW 队列或 READY 指针被本批修改。

## 13. 固定隔离候选与真实灰度

### 13.1 隔离统一候选

1. 仅在 `18184` 空闲时启动统一 JAR。
2. 使用 fresh 库和一份去敏项目/员工快照分别验证。
3. DataHub 和 Collab 前端都指向同一个 `18184`。
4. 实际完成登录、进入项目、发送消息、@、未读、资源引用和受控跳转。
5. 生成 JAR SHA、OpenAPI SHA、迁移摘要、测试统计和正式环境前后指纹。
6. 精确 PID/容器标签清理隔离资源，不处理其他任务进程。

### 13.2 真实灰度候选

隔离候选全绿后，仍需用户批准进入灰度准备；正式切换由 main agent 或用户明确授权的发布代理执行。灰度至少覆盖：

- 两个不同项目。
- 四类真实内部员工：仅属于项目 A、仅属于项目 B、同时属于 A+B、项目管理员；仅单项目账号同时作为跨项目攻击测试身份。
- 连续两个工作日。
- 真实 DataHub 进入 Collab、同账号登录、项目讨论、一对一、@、未读、资源卡片和撤权即时失效。
- 无 P0/P1；消息错误率、轮询延迟和会话失效率满足门禁。

灰度不能开启 Viewer、BIM-LW Worker、Retry 或外部成员。

## 14. 功能开关和回滚

至少保留：

- `collaboration.enabled`
- `collaboration.messaging.enabled`
- `collaboration.asset-share.enabled`
- `collaboration.external-members.enabled=false`
- `viewer.enabled=false`
- `bim-lw.worker.enabled=false`
- `bim-lw.retry.enabled=false`

所有开关增加配置绑定测试，防止“写错配置键但旧功能实际仍开启”。

回滚顺序：

1. 先关闭资源分享，再关闭消息，再关闭协同入口。
2. 网关/Nginx 先硬封锁 `/api/collaboration/**`、协同启动票据和 `/api/core/collaboration-resource-access/**`，从外部回读确认拒绝；回滚期间 Collab 保持关闭，只恢复 DataHub。
3. 撤销全部本批新 Web/Collab 会话和启动票据，对受影响账号增加 `auth_version`，强制重新登录，避免旧 JWT 在回滚后复活。
4. DataHub 隐藏“进入协同”。
5. 只有“上一版 JAR + 新 schema”兼容烟测通过后，才能恢复上一版已验证 JAR 和前端静态包。
6. 不删除已写入的消息、已读位置或资源引用数据；Flyway 结构不做破坏性回滚。
7. 复核账号登录、DataHub 项目管理和对象优先文件管理未受影响。

触发自动停止/回滚的条件包括：跨项目或跨私聊读取、撤权不生效、统一登录大面积失败、消息重复/丢失、数据库连接池持续耗尽、敏感信息进入日志，或任何 BIM-LW 正式任务/READY 意外增加。

## 15. 计划提交顺序

推荐提交序列：

1. `docs(collab): approve real binding launch plan`
2. `test(auth): define unified web session contracts`
3. `feat(auth): add revocable unified web sessions`
4. `feat(collab): bind launch and workspace sessions`
5. `feat(collab): enforce central project permissions`
6. `feat(web): adopt cookie and unified logout sessions`
7. `test(collab): define employee messaging contracts`
8. `feat(collab): add project and direct messaging`
9. `feat(web): add project messaging experience`
10. `test(collab): define resource reference contracts`
11. `feat(collab): add permission-safe resource references`
12. `feat(web): add resource picker and reference cards`
13. `test(integration): verify isolated collaboration candidate`
14. `docs(handoff): record candidate evidence and release gates`

任何步骤都不自动推送、合并 main 或发布。

## 16. 完成定义

### Gate A 完成

- 同账号、同项目权限和统一会话撤销端到端通过。
- DataHub 是内部员工权限唯一管理入口。
- 跨项目、撤权、停用、改密和票据重放均有自动化与运行态证据。

### Gate B 完成

- 项目讨论、一对一、@、未读和弱网重试端到端通过。
- 私聊参与者边界、项目隔离、幂等、限流和正文脱敏通过。

### Gate C 完成

- 文件/模型只读引用、动态脱敏和受控 DataHub 跳转通过。
- 资源卡片不授予权限，Viewer 关闭时绝不打开模型。

### 技术候选完成

- A/B/C 全部完成。
- fresh、V61 与 V72 升级、全后端、两套 Web、共享契约和隔离运行门禁全绿。
- 正式 `8080`、正式数据库和 BIM-LW 运行数据在候选期间未被改动。
- 交接报告列明准确 SHA、JAR/OpenAPI 哈希、测试统计、已知限制和回滚步骤。

### 正式上线完成

只有以下条件同时满足才可称正式上线：

- 两项目、四员工、两个工作日灰度通过。
- 无未解决 P0/P1。
- 用户再次明确批准正式发布。
- main agent 或获授权发布代理完成合并、迁移备份、灰度、监控和回滚演练。
- 发布后回读 DataHub 登录、项目权限、协同消息、资源引用和正式环境零 BIM-LW 写入。

## 17. 粗略工期与并行方式

在共享契约和主线无新增冲突的前提下，代码技术候选关键路径预计 3–5 个开发日：

- Gate A：1.5–2.5 日。
- Gate B：1–1.5 日。
- Gate C：1–1.5 日。
- 统一回归、隔离运行和修复：0.5–1 日。

真实灰度另需两个工作日，不能压缩进“代码开发日”。如果主线迁移号、统一认证或项目权限契约在实施期间变化，先重基和重新验证，不把等待时间伪装成已完成开发。
