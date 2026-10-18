# 卓羽项目协同通讯录与 DataHub 式导航设计规格

日期：2026-07-30

文档状态：产品与视觉方向已确认；2026-08-15 导航节奏增量已确认

设计基线：`main@875e6506`
适用范围：`collaboration-frontend`、`delivery-collaboration`、`delivery-core` 中央项目授权服务、共享 Collaboration OpenAPI / TypeScript 契约

## 1. 目标

将卓羽项目协同的“项目成员”升级为当前项目通讯录，让员工可以从成员页直接进入一对一消息；同时将桌面左侧导航收敛为 DataHub 视觉语言下的单项目协同导航。

本批交付：

- 项目成员页同时承担通讯录和已有成员管理入口。
- 有效内部员工可从成员卡片直接创建或复用一对一会话，然后进入对应消息窗口。
- 左侧栏采用已确认的 A2 分组导航，并在“卓羽项目协同”前复用公司正式 Logo。
- 导航、通讯录和消息始终复用 DataHub 的账号、项目成员和细分权限事实，不复制第二套数据。

## 2. 已确认的产品决策

### 2.1 导航方案

采用 **A2 分组主导航**：

1. 项目工作台
   - 项目概览
   - 项目成员
   - 消息
2. 交付资料
   - 项目文件
   - BIM 模型

这里的“与 DataHub 统一”指共享品牌、色彩、字号层级、选中态、桌面侧栏和窄屏抽屉行为；不把 DataHub 的跨项目、资产治理和管理端菜单复制到单项目协同中。

导航项只在同时满足“真实页面已接线、功能开关已开启、员工具有服务端权限”时显示。禁止用占位页面冒充已可用的项目文件或 BIM 能力。

本批冻结的可见性矩阵：

| 导航 | 真实路由 | 构建/服务端能力 | 权限 | 本批状态 |
|---|---|---|---|---|
| 项目概览 | `project-overview` | 有效工作区 | `COLLAB:ENTER:PROJECT` | 显示 |
| 项目成员 | `project-team` | 成员真实接口 | `TEAM:VIEW:PROJECT` | 有权时显示 |
| 消息 | `project-messages` | 消息开关与真实消息接口 | `CHAT:VIEW:PROJECT` | 有权时显示 |
| 项目文件 | 待正式注册 `project-files` | `VITE_COLLAB_UNIFIED_FILE_MANAGER=true` 且后端必须投影真实文件 capability | `FILE:VIEW:PROJECT` | 本批只保留位置，缺任一门禁则不注册、不显示 |
| BIM 模型 | 待正式注册 `project-bim` | 后端 `viewerEnabled`、真实 READY 模型与前端 capability 全部有效 | `BIM:VIEW_METADATA:PROJECT`；打开还需 `BIM:VIEW_LIGHTWEIGHT:PROJECT` | 本批只保留位置，缺任一门禁则不注册、不显示 |

- `/p/:projectId/resources` 当前的占位路由不得被重命名后冒充“项目文件”或“BIM 模型”。
- “交付资料”没有任何真实可见子项时，整个分组标题隐藏。
- 文件与 BIM 的前端 capability 字段尚未冻结；本批不伪造字段。后续只能由后端 OpenAPI 正式增加，缺失必须失败关闭。

### 2.2 品牌头

- 桌面左侧栏宽度冻结为 `236px`，避免 DataHub 实际宽度与旧变量继续漂移。
- 桌面工作区骨架为 `236px minmax(0, 1fr)`；左侧栏使用 `position: sticky; top: 0; height: 100dvh`，内部固定为 `auto minmax(0, 1fr) auto` 三行。导航区独立 `overflow-y: auto`，品牌头和“返回 DataHub”不随长菜单滚走。旧的桌面 `72px` 顶部品牌头删除并迁入侧栏，主内容同步取消 `calc(100dvh - 72px)` 假设。
- 品牌头最小高度 `72px`，正式 Logo 容器为 `40px × 40px`。
- 复用 `collaboration-frontend/src/components/ZhuoyuBrandMark.vue` 及 `/zhuoyusmart/logo-mark.png`；不使用 DataHub 现有的 CSS 伪元素仿制标记。
- Logo 位于“卓羽项目协同”前，标题不换行；可保留低强度英文副标 `ZHUOYU COLLAB`。
- 当前项目名和“已锁定当前项目”状态在侧栏中可见；页面不再重复显示第二个 Logo。
- 底部保留“返回 DataHub”，统一使用 `VITE_DATAHUB_BASE_URL` 与 URL API 拼接 `/data-steward/catalog`，不在组件内散落硬编码。生产构建只接受受控 allowlist 中的完整 origin，首个正式值冻结为 `https://datahub.zhuoyusmart.top`；拒绝用户名、密码、query、hash 和非根路径。开发构建仅额外允许 loopback `http://127.0.0.1` / `http://localhost`。缺失或非法时构建契约失败，页面也失败关闭地隐藏链接。

### 2.3 视觉和可达性

- 限制性蓝色只用于当前页、主操作、焦点和状态，非活动菜单使用带品牌色偏移的中性色。
- 当前页使用完整浅蓝底、字重和图标色区分，不只依靠一条色带。
- 菜单的点击区高度不小于 `42px`，所有交互项有可见键盘焦点。
- 导航图标统一使用本地 Lucide 线性 SVG，映射冻结为 `layout-dashboard / users-round / message-square / folder-open / boxes / arrow-left / menu`。本批不新增运行时图标依赖，而是将以上 SVG 固化为仓库内源码，并保留 Lucide 来源与许可证说明；由单一 `CollaborationIcon` 组件封装，不运行时请求 CDN，不使用汉字缩写、Emoji 或混合图标库。SVG 本身 `aria-hidden="true"`，导航文字提供可访问名称。
- 展开、抽屉和选中态过渡为 `150–250ms`，只表达状态变化；尊重 `prefers-reduced-motion`。
- 状态不只靠颜色表达；未读、停用、外部、无权限和断网都同时有文字或语义标签。

### 2.4 导航节奏增量（2026-08-15）

本节补充原 A2 方案的实现约束，不改变导航内容、权限或响应式边界：

- DataHub 与 Collaboration 共用侧栏尺寸合同：桌面宽度 `236px`、品牌区最小高度 `72px`、菜单点击区高度 `42px`、菜单项纵向外间距 `3px`、圆角 `8px`。
- 导航滚动区必须从顶部自然排列。CSS Grid/Flex 容器必须使用等效于 `align-content: start`、`grid-auto-rows: max-content` 的非拉伸规则；禁止把剩余视口高度分配给菜单分组或组内行。
- 分组标题与首个菜单项间距为 `8px`；同一分组内菜单项保持 `3px` 纵向间距；两个可见分组之间保持 `16px`，不得用空白占满可用高度。
- 空分组继续完全不渲染。分组只剩一个菜单项时，该项紧跟分组标题，不得沉到底部或居中分布。
- 品牌区固定在顶部；“返回项目大厅”“返回项目管理平台”和“已锁定当前项目”固定在底部；只有中间导航区滚动。
- 本节所称“与 DataHub 一致”是共享视觉尺寸和交互状态，不把 DataHub 的跨项目菜单、全局搜索或管理入口带入单项目 Collaboration。

## 3. 项目成员即通讯录

### 3.1 页面结构

项目成员页保留已有的成员、单位、角色和外部邀请业务边界，但首屏的“成员”标签同时是项目通讯录：

- 页面标题为“项目通讯录”，副标说明“当前项目内的员工”。
- 首版只使用当前权威成员接口真实已有的字段：姓名、项目单位、协同角色和状态。提供对这四类信息的当前项目搜索。
- 桌面端使用高密度成员列表或自适应卡片；未有真实头像时使用姓名首字占位，不伪造头像、部门或岗位。
- 若后续需要公司头像、部门和岗位，必须由 DataHub 核心账号 OpenAPI 追加可空字段后再显示，不由协同端复制资料。
- 卡片的头像、姓名与资料区构成一个大的键盘可访问主操作；独立“发消息”按钮与主操作执行同一逻辑。
- 成员管理操作保留为独立按钮或菜单，不嵌套进可点击按钮；点击管理操作不得触发聊天跳转。

### 3.2 不同成员的行为

| 成员类型 | 主区域点击 | “发消息” | 提示 |
|---|---|---|---|
| 本人 | 打开“我的项目资料” | 不显示 | 不创建自身私聊 |
| 有效内部员工，双方当前可聊天 | 创建或复用一对一对话并跳转 | 显示且可用 | 第一次点击显示行内加载状态 |
| 有效内部员工，当前用户无 `CHAT:SEND` | 打开最小成员资料，不跳转 | 隐藏或禁用 | “当前角色无发起对话权限” |
| 有效内部员工，目标无 `CHAT:VIEW` | 打开最小成员资料，不跳转 | 禁用 | “该成员当前未开通项目消息” |
| 外部成员 | 打开最小成员资料 | 禁用 | “外部成员暂不支持项目聊天” |
| 停用或已撤权成员 | 打开只读历史资料 | 禁用 | “该成员当前不可联系” |

通讯录不伪造在线状态。若未建立真实心跳或在线会话事实，首版不显示“在线/离线”。

## 4. 从成员到一对一对话

### 4.0 TEAM 权限事实源

内部员工的 `TEAM:VIEW:PROJECT` 与 CHAT 一样，以 DataHub 中央有效权限为权威事实。

- Collaboration `/context` 对内部员工投影中央 `TEAM:VIEW:PROJECT`，不再使用可能过期的本地 TEAM 结果决定成员导航。
- `GET /api/collaboration/projects/{projectId}/members` 每次请求都先使用工作区中已验证的员工与项目查询中央 `TEAM:VIEW:PROJECT`。内部员工路径必须以中央结果替换本地 `TEAM` action gate；随后第二道校验只验证工作区、URL 与锁定项目一致、有效内部成员和项目隔离，不再要求本地角色同时包含 `TEAM:VIEW`。
- 中央权限查询失败时失败关闭；不回退为本地 TEAM 权限。
- DataHub 撤销 `TEAM:VIEW:PROJECT` 后，下一次 context 与成员请求立即隐藏入口并拒绝数据；不等待定时同步。
- 外部成员继续遵守已有邀请和本地角色边界，不因本批获得 CHAT 能力。

### 4.1 身份桥接

现有成员 DTO 中的 `memberId` 是数据库数字主键，现有消息服务使用持久化在 `collab_project_members.public_id` 的不可猜测公开成员编号。两者不得混用。

成员响应追加向后兼容字段：

```ts
type DirectConversationState =
  | 'AVAILABLE'
  | 'SELF'
  | 'REQUESTER_CHAT_FORBIDDEN'
  | 'TARGET_CHAT_UNAVAILABLE'
  | 'EXTERNAL'
  | 'MEMBER_DISABLED';

interface CollaborationProjectMemberDirectoryEntry {
  // 现有字段保持不变
  directConversationState: DirectConversationState;
  directConversationTargetId: string | null; // 不可猜测的消息成员编号
  isCurrentUser: boolean;
}
```

服务端只在以下条件全部满足时返回 `directConversationTargetId`：

1. 查询者具有 `TEAM:VIEW:PROJECT`、`CHAT:VIEW:PROJECT` 和 `CHAT:SEND:PROJECT`。
2. 查询者与目标均是当前项目的有效内部成员。
3. 目标成员至少具有当前项目的 `CHAT:VIEW:PROJECT`；若目标已被收回消息查看权，不能创建一个其无法读取的新会话。
4. 目标不是查询者本人。
5. 公开编号直接读取现有 `collab_project_members.public_id`，不从数字主键计算，不在 DTO 映射时临时生成，也不新建第二套身份表。

其他状态的 `directConversationTargetId` 必须为 `null`。成员列表查询必须批量读取当前项目成员的中央 CHAT 权限，禁止每个卡片单独查询数据库或循环调用单用户授权接口。`delivery-core` 在中央项目授权服务中提供批量能力 `listAllowedUserIds(projectId, userIds, permission, scope)`（命名可按现有 Java 约定微调，但输入、输出与单次批量语义不得改变），Collaboration 只调用该能力，不复制中央 RBAC SQL。即使前端伪造了目标编号，消息写接口仍必须完成实时项目、成员、目标 `CHAT:VIEW`、操作者 `CHAT:SEND` 和内外部类型复核。

- `directConversationTargetId` 必须读取已持久化的 `public_id`，禁止 DTO mapper 临时调用随机 ID 生成器。
- 历史兼容行中 `public_id` 为空时，在项目成员对账后使用单次项目级批量更新分配并回读；禁止一张卡片一次更新的 N+1 写入。
- 后续创建内部成员时必须在成员创建事务内同时分配 `public_id`，不将空值带到常规查询。
- 通讯录中的聊天动作是“相对当前查询者”的结果，`GET /members` 必须使用 `Cache-Control: no-store`，禁止 CDN 或共享浏览器缓存将 A 员工的动作状态返给 B 员工。

状态判定优先级冻结为：`SELF → EXTERNAL → MEMBER_DISABLED → REQUESTER_CHAT_FORBIDDEN → TARGET_CHAT_UNAVAILABLE → AVAILABLE`。目标需要 `CHAT:VIEW:PROJECT`，不强制需要 `CHAT:SEND:PROJECT`；因此被授予只读消息权的员工可以接收并阅读会话，但不能发送。

### 4.2 打开流程

```text
点击可联系的成员
→ 成员页对该 directConversationTargetId 执行单航班打开
→ POST /api/collaboration/projects/{projectId}/direct-conversations
→ 服务端重新验证工作区、项目、双方成员和 CHAT:SEND
→ 数据库唯一约束保证同项目同成员对复用同一会话
→ 返回不可猜测的 conversationId 及会话摘要
→ 最新一次点击成功后，将会话摘要写入一次性内存 handoff
→ 跳转 /p/{projectId}/messages?directTarget={directConversationTargetId}
→ 消息页消费 handoff，将会话并入当前列表并直接打开
```

成员页在 POST 成功前不离开，因此行内加载、行内错误和“先点 A 再点 B，只有 B 最终跳转”能够真实成立。A 的迟到成功可以在后端幂等地留下已创建会话，但不得写入 handoff、导航或覆盖 B 的状态。一次性 handoff 只保存当前运行期的公开会话摘要，不持久化到 localStorage，也不是授权凭证。

`directTarget` 是可公开传递但不可猜测的成员路由标识，不是通行凭证。它不包含数据库主键、账号信息或权限。用户复制他人的 `directTarget` 网址时，后端仍必须重新审核当前用户与目标的项目成员和 CHAT 权限，不符合时安全拒绝。

`openDirectConversation()` 的写事务必须在加锁后完成第二次权威复核：

1. 遵守下面冻结的 DIRECT 全局锁层级，锁定当前项目空间、发起者成员与目标成员，避免并发死锁。
2. 从 DataHub 核心项目授权实时确认双方仍是当前项目有效内部成员，不只相信 `collab_project_members.status`。
3. 重新确认发起者具有 `CHAT:VIEW + CHAT:SEND`，目标具有 `CHAT:VIEW`。
4. 重新确认双方 `authVersion` / `messagingEpisode` 与当前工作区和成员记录一致。
5. 目标不存在、跨项目、已撤权、已停用、外部成员或目标无 `CHAT:VIEW` 统一返回 404，不暴露具体原因。发起者自身无权仍按现有工作区权限规则返回 401/403。
6. 全部复核通过后才创建或复用会话；撤权对账与会话写入不得出现“先创建、后发现无权”的半成功。

控制器与外层服务保持非事务授权编排，再委托单个写事务完成加锁复核和会话写入。该链路不得在持有外层锁的事务内调用 `REQUIRES_NEW` 会话对账，避免同一请求自我等待或连接池饥饿。

消息页对 `directTarget` query 参数的处理：

- 只接受现有公开 ID 规则允许的 `8–160` 位安全字符。
- 优先消费与 `projectId + directTarget` 精确匹配的一次性 handoff；匹配时直接合并摘要，不重复 POST。
- 页面刷新、外部深链或 handoff 不存在时，消息页才对同一项目、同一 `directTarget` 单航班执行 POST，幂等复用同一会话。
- 打开结果直接并入当前会话列表，不依赖该会话是否刚好出现在首页分页中。
- 无效、跨项目、外部、停用或已撤权目标显示“暂时无法打开该对话”，并移除无效 query；不显示目标是否存在的差异错误。
- 项目切换、工作区过期或请求迟到时，旧 `directTarget` 结果不得覆盖新项目当前会话。
- 用户在消息页手工选择另一会话后，移除 `directTarget` query，防止刷新时又跳回原目标。

所有 DIRECT 写入（打开/复用会话、发送消息、撤权对账）共用同一个全局锁层级：

1. 先用无锁只读解析 `projectId` 和预期成员对；发送路径从会话读取不可变成员 ID，但此时不据此授权。
2. 锁定项目空间，再按核心用户 ID 升序锁定需要参与一致性判断的 DataHub 项目成员/授权行，然后按协同成员 ID 升序锁定 `collab_project_members`。
3. 随后锁定 DIRECT 会话行，再按成员 ID 升序锁定会话参与者行。
4. 加锁后重新读取并确认项目、会话类型和成员对仍与第一步一致，再执行中央权限与 episode 复核。
5. 最后才分配 sequence，并写入消息、未读和 outbox。打开路径在同一成员锁之后创建或复用会话。

任何 DIRECT 代码不得采用“先锁会话、后锁成员”的反向顺序。若无锁预读与加锁后结果不一致，事务安全失败并重试或返回不可用，不得沿用旧成员对。

既有一对一会话不因“已经创建过”而绕过目标复核。每一次向 `DIRECT` 会话发送消息时，写事务都必须在插入消息和分配 sequence 前：

1. 按上述全局层级锁定项目、双方成员、会话及双方参与者。
2. 重新确认对端仍是当前 DataHub 项目的有效内部成员，未停用且成员 episode 与当前授权一致。
3. 重新确认发送者具有 `CHAT:VIEW + CHAT:SEND`，对端具有 `CHAT:VIEW`。
4. 对端已撤权、已停用、变为外部成员或失去 `CHAT:VIEW` 时统一返回 404；消息行、sequence、未读与 outbox 均不得增长。

该复核只扩展 `DIRECT` 写入；项目讨论与 @ 仍按各自既有参与者和提及权限规则执行。授权编排继续遵守“外层非事务、单个写事务完成锁定与写入”，不得为了复核引入嵌套 `REQUIRES_NEW`。

## 5. 导航未读和状态

- “消息”导航使用已有 `GET /api/collaboration/projects/{projectId}/unread-summary`。
- 未读状态由项目工作区级唯一 `useProjectUnreadStore` 持有，store 自身唯一持有 timer、`AbortController`、single-flight Promise 和 `project/session generation`。`WorkspaceShell` 只调用幂等的 `start(projectContext)` / `stop()`，`ProjectMessagesView` 只消费状态，禁止启动第二套轮询。
- 只在用户具有 `CHAT:VIEW:PROJECT` 时请求和显示未读数。
- `0` 不显示角标，`1–99` 显示数字，超过 99 显示 `99+`。
- 链接的可访问名称包含稳定文案，例如“消息，12 条未读”；角标刷新不使用会持续打断屏幕阅读器的 `aria-live` 宣告。
- 页面可见时按服务端已有节奏刷新；页面隐藏时暂停，回到前台立即补拉。
- 未读摘要失败时只隐藏或保留上一个可靠角标，不隐藏“消息”导航，也不阻断其他页面。
- 撤权、停用或项目切换后立即清空旧项目未读状态。

## 6. 窄屏和移动 Web 边界

- `>1180px`：固定左侧栏，不显示抽屉与底部导航。
- `761–1180px`：隐藏固定侧栏，显示 `64px` 顶栏与抽屉触发器；抽屉宽 `320px`、最大 `88vw`，不显示底部导航。
- `≤760px`：保留 `64px` 顶栏、抽屉和基础底部快捷导航。底部只显示真实、已获权、高频入口，数量变化时可水平滚动，不压缩文字。
- 窄屏抽屉重用同一 Logo、A2 分组、真实路由和权限过滤，不生成第二份导航数据。
- 不为移动 Web 开发长按、多选、复杂管理或第二套聊天交互。
- 微信小程序继续作为员工主移动终端；本规格不修改小程序页面。
- 抽屉触发器带 `aria-expanded` 和 `aria-controls`。抽屉使用 `role="dialog"`、`aria-modal="true"` 和由标题提供的明确可访问名称；首屏提供可聚焦的“关闭导航”按钮。打开后背景使用 `inert` 或等效隔离，Tab 焦点限定在抽屉中，焦点顺序必须包含关闭按钮并进入当前导航项。
- `Esc`、遮罩或选中叶子导航都关闭抽屉并将焦点返回触发器；路由变化、跨越 `1180px` 断点和组件卸载均重置抽屉及页面滚动锁。

## 7. 错误、并发与弱网

- 点击成员后仅锁定该成员行，其他通讯录阅读不受影响。
- 同一成员的并发打开复用同一个 Promise；后端唯一键再次保证不产生重复会话。
- 不同成员的快速连续点击采用“最新意图胜出”：每次目标变化增加 `intentGeneration`，旧请求即使在服务端幂等地创建了会话，也不得选中对话或显示迟到错误。
- 接受打开结果前同时核对 `projectId + workspace/session generation + directTarget + intentGeneration`。项目切换、工作区过期、组件卸载和用户手动切换会话时中止可中止请求并递增 generation。
- `finally` 只能清理自己所属 target/generation 的行内加载状态，不能清除后续点击的新状态。
- 网络失败不跳转，在成员行附近显示“暂时无法打开对话，请重试”。
- 目标被停用或撤权时，服务端安全返回不可用；前端刷新当前通讯录，不保留虚假可点状态。
- 仅撤销当前用户 `CHAT:SEND` 时，403 留在成员页，清除本次打开状态，刷新 context 与通讯录为 `REQUESTER_CHAT_FORBIDDEN`，并显示“当前角色无发起对话权限”。
- 工作区/登录会话失效的 401，或当前用户项目成员身份已撤销时，才清理项目工作区、未读、正在打开的目标和页面内容并返回项目大厅。
- 目标不存在、跨项目、停用、撤权或失去 `CHAT:VIEW` 的统一 404 留在成员页，只刷新目标状态，不清空当前用户工作区。
- 网络错误和 5xx 保留当前可靠授权状态与页面内容，在原成员行提供重试，不推断为撤权。
- 项目切换后，旧项目成员、会话打开结果、未读和迟到错误不得覆盖新项目页面。
- 服务端错误不向用户或日志暴露 Cookie、工作区令牌、数据库主键、成员编码算法或消息游标密钥。

## 8. 后端与前端改动边界

### 8.1 后端

- 为 `GET /members` 的统一成员目录响应追加消息动作状态、已持久化的不可猜测目标编号和 `isCurrentUser`。
- 在 `delivery-core` 中增加单项目、多用户、单权限的批量授权查询，供成员目录一次性判定目标 `CHAT:VIEW`；不得在 Collaboration 重写 RBAC 查询。
- 复用 `collab_project_members.public_id`、`openDirectConversation()`、项目锁定工作区和中央 `TEAM` / `CHAT` 权限校验；不把随机 ID 生成器误当为可计算的编码器。
- 改造 `openDirectConversation()` 的目标 DataHub 项目成员与 `CHAT:VIEW` 实时复核，不只查本地成员投影。
- 改造 `DIRECT` 会话消息写事务，对既有会话的对端重新执行 DataHub 项目成员、内部类型、状态、episode 和 `CHAT:VIEW` 复核；失败时不得分配 sequence 或写入消息、未读和 outbox。
- 不新建会话表、成员镜像表或第二套通讯录。
- 不需要 Flyway 迁移；若实现期发现必须变更表结构，必须停止本批并重新提交迁移设计审批。

### 8.2 前端

- 重构 `WorkspaceShell` 的品牌头、导航分组、权限过滤、未读角标和窄屏抽屉。
- 扩展 `TeamMembersPanel` 为通讯录，保留现有成员管理能力；由成员页先创建/复用会话、维护最新点击 generation，并通过一次性内存 handoff 跳转。
- 扩展 `ProjectMessagesView` 消费 handoff；刷新或外部深链时再识别、校验和幂等打开 `directTarget` query，并将返回会话并入当前列表。
- 所有三处共用同一个项目工作区和权限事实，不在路由 query 或组件状态中复制授权。

### 8.3 契约

- 后端 OpenAPI 是唯一事实源，共享 TypeScript 契约从后端重新生成。
- 将 `DirectConversationState` 与 `CollaborationProjectMemberDirectoryEntry` 加入 OpenAPI 定制契约清单，代替前端继续手写通讯录类型。
- `GET /members` 的新字段只做向后兼容增加，不删除或改名旧字段。既有数字 `memberId/userId` 仅保留给成员管理兼容，聊天、路由与日志不得使用它们。
- 现有成员修改接口可保持 `MemberResponse`，但修改成功后前端必须重新读取 `GET /members`，不能用缺少“相对当前操作者”聊天字段的写响应覆盖通讯录卡片。
- `DirectConversationState` 穷举校验；未知枚举值在前端失败关闭，不默认当成可聊天。

## 9. 非目标

本批不做：

- 不为协同平台新建员工账号、联系人、项目成员或权限台账。
- 不开放外部成员聊天，不建任意私人群组。
- 不伪造在线状态，不新增音视频通话、语音消息或附件直传。
- 不重构 DataHub 自身菜单、公司权限编辑器或小程序。
- 不为移动 Web 开发长按、多选、重命名等重交互。
- 不在未接线的项目文件或 BIM 路由上显示可点入的假能力。
- 不在本批执行正式发布。

## 10. 测试与验收门禁

### 10.1 前端单元与构建

1. A2 导航分组、顺序和权限过滤符合契约；未满足门禁时，`/resources` 占位、`project-files`、`project-bim` 和空“交付资料”分组均不可见。
2. 正式 Logo 资产及共享组件 SHA 契约继续通过，不引入 CSS 假 Logo。
3. 成员本人、可联系内部员工、发起者无发送权限、目标无查看权限、外部和停用六种状态的优先级、操作及文案正确。
4. 同成员连续点击不产生重复请求；先点 A 再点 B 只能由 B 最终选中，A 的迟到结果不导航、不报错、不清除 B 的加载状态。
5. `directTarget` query 只能幂等打开当前项目内的有效内部成员，伪造值不泄露信息，老会话不受首页分页位置影响。
6. 项目切换、请求迟到、断网、重试、撤权和停用得到一致处理。
7. 桌面侧栏独立滚动、抽屉显式关闭、底部导航、键盘、焦点、对比度和减少动效检查通过。
8. 图标依赖与源码检查证明无运行时 CDN、无汉字/Emoji 标记、无第二图标库，并保留 Lucide 来源与许可证。
9. Collaboration 全量测试、类型检查和生产构建通过。
10. 在 `768px` 高桌面视口中，“成员”“消息”和“模型预览”均从顶部按上述固定节奏排列；增减权限或隐藏空分组不会产生可伸展的大块空白。

### 10.2 后端与契约

1. `directConversationTargetId` 只对满足全部条件的内部员工返回，且值必须等于已持久化的 `collab_project_members.public_id`。
2. 伪造数字成员主键、跨项目公开 ID、外部成员、停用成员和撤权后旧工作区全部被拒绝。
3. 目标的 DataHub 项目成员资格或 `CHAT:VIEW` 在列表返回后、创建私聊前被撤销时，加锁后的二次复核必须拒绝且不留下新会话。
4. 既有一对一会话中，目标撤权、停用或失去 `CHAT:VIEW` 后，下一次发送统一失败，消息行数、sequence、未读与 outbox 均不增长。
5. 同成员对并发打开只返回同一会话，不产生重复行。
6. 同一成员对并发执行 open、send 和 revoke 时遵守统一锁层级，无死锁、无 5xx、无半写入；真实 MySQL 与受限连接池测试通过。
7. 中央允许 `TEAM:VIEW`、本地角色不含 TEAM 时，内部员工仍可读取通讯录；中央撤权后则立即拒绝。
8. 中央 CHAT 批量授权对一个项目的一组成员只执行一次批量读取，不发生 N+1 单用户查询。
9. 中央 `TEAM` / `CHAT` 权限变化后，下一次 context、成员查询、打开会话和 DIRECT 消息写入立即使用新结果。
10. 一对一参与者隔离、项目隔离、限流、审计、幂等和 404 抗枚举的既有消息回归保持绿色。
11. 实时 OpenAPI 与共享 TypeScript 契约一致，GET 成员查询及写后重载不丢失操作者相对聊天状态。
12. 后端聚焦测试、全 reactor 和 clean package 通过。

### 10.3 隔离候选

使用固定隔离候选环境验证，不绕过发布裁决：

- 真实内部项目与至少三名员工：本人、可聊天目标、不可聊天目标。
- 通讯录搜索、成员资料、创建/复用私聊、消息跳转、未读角标和项目切换真实通过。
- 撤回项目成员或 `CHAT:SEND` 后，不需重启服务即时失效。
- 日志、错误详情和网页产物不包含 Cookie、工作区令牌或公开 ID 生成内部信息。新增聊天请求和 `directTarget` 路由不得使用数字数据库主键；既有受权成员管理 DTO 中为向后兼容保留的 `memberId/userId` 不纳入这一“新聊天路由”负向扫描。

## 11. 发布与回滚边界

本规格授权书面设计和后续实施规划，不授权正式发布。

实现完成后必须单独形成候选证据包，由 main agent 重新核对当时的 main SHA、PID/JAR、Flyway、公网静态资源、回滚制品和隔离验收。只有用户再次明确批准，才能执行正式切换。

本批无数据库迁移，回滚优先恢复上一份后端 JAR 和 Collaboration 静态站点；不删除既有消息、会话或成员数据。
