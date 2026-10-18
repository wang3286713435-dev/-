# 卓羽项目协同 WEB-G1C 团队自治设计规格

更新时间：2026-07-16

文档状态：产品与技术规格已确认，尚未开始本批次实现

适用范围：`delivery-collaboration`、`collaboration-frontend` 以及隔离的协同测试环境

## 1. 本批次目标

WEB-G1C 只完成“团队自治与真实验收收口”，不提前开发计划、设计、公文、现场等协同业务。

本批次交付：

- 内部员工依据项目管理平台的项目权限自动进入对应协同团队。
- 项目负责人管理当前项目成员的协同角色和项目单位。
- 自定义角色支持创建、编辑、停用。
- 外部成员继续通过 Web 邀请加入，并支持邀请查看、撤销和成员停用。
- 成员、角色、单位和邀请变化都写入项目审计。
- 权限变化后，旧工作区会话和旧 BIM Viewer 会话立即失效。
- 在 `18081` 和隔离数据库完成真实接口、浏览器与跨项目验收。

本批次不做：

- 不修改项目管理平台的员工账号、项目权限、文件资产或模型资产。
- 不修改 `frontend/**`、正式 `8080`、共享正式数据库或现有正式 Flyway 文件。
- 不新增正式 Flyway 版本；当前 V48 表结构足以支持本批次。
- 不开发微信小程序、企业微信入口和完整 BIM 模型版本协同。
- 不修改主 Agent 正在使用的统一后端任务图和共同发布文件。

## 2. 数据与管理边界

| 对象 | 权威来源 | 协同平台可以做什么 | 协同平台不能做什么 |
|---|---|---|---|
| 公司员工 | 项目管理平台 `core_users` | 显示姓名和账号状态 | 创建、删除或修改公司账号 |
| 员工项目访问权 | 项目管理平台中的项目权限 | 自动同步为内部协同成员 | 授予或撤回公司级项目访问权 |
| 项目协同角色 | `collab_roles`、`collab_member_roles` | 项目负责人按当前项目配置 | 影响其他项目或公司级权限 |
| 项目单位 | `collab_units` | 当前项目内新建、编辑、停用和分配 | 反向修改项目管理平台组织架构 |
| 外部参与方 | 项目 Web 邀请 | 邀请、分配受限角色、停用 | 自由注册、跨项目复用未授权权限 |
| 文件与 BIM 模型 | 项目管理平台文件与模型服务 | 保存引用并申请受控票据 | 复制第二份真实资产 |

内部员工的“能否进入项目”和“谁是项目负责人”永远以项目管理平台为准；除受保护的项目负责人角色外，协同平台决定员工进入后在该项目中承担什么协同角色。

## 3. 完整流程图

```mermaid
flowchart TD
  subgraph hub["项目管理平台：权威数据"]
    employee["公司员工"]
    projectAccess["员工项目权限"]
    projectAdmin["项目负责人权限"]
    modelAsset["模型与版本资产"]
  end

  subgraph sync["协同同步与安全闸门"]
    lobbySync["打开项目大厅：读取授权项目"]
    initialize["首次进入：自动初始化协同空间"]
    teamSync["同步内部成员"]
    ownerSync["对齐受保护的项目负责人"]
    defaultRole["首次加入或恢复：分配默认角色"]
    workspaceGate{"工作区、成员、动作、资源四道校验"}
    invalidate["撤销旧工作区与 Viewer 会话"]
  end

  subgraph team["当前项目团队自治"]
    memberList["成员"]
    unitManage["项目单位"]
    roleManage["系统角色与自定义角色"]
    externalInvite["外部邀请"]
    audit["项目审计"]
  end

  subgraph workspace["单项目协同空间"]
    projectHome["项目首页"]
    bimWorkspace["BIM 工作区"]
    futureVersion["后续：模型版本与修改记录"]
  end

  employee --> projectAccess
  projectAccess --> lobbySync
  lobbySync --> initialize
  projectAdmin --> initialize
  initialize --> teamSync
  teamSync --> ownerSync
  projectAdmin --> ownerSync
  ownerSync --> defaultRole
  defaultRole --> workspaceGate
  workspaceGate -->|"通过"| projectHome
  workspaceGate -->|"通过 BIM 权限"| bimWorkspace

  projectAccess -->|"被撤回"| invalidate
  ownerSync -->|"负责人变化"| invalidate
  roleManage -->|"角色变化"| invalidate
  memberList -->|"外部成员停用"| invalidate
  invalidate --> workspaceGate

  projectAdmin --> memberList
  projectAdmin --> unitManage
  projectAdmin --> roleManage
  projectAdmin --> externalInvite
  memberList --> audit
  unitManage --> audit
  roleManage --> audit
  externalInvite --> audit

  modelAsset --> bimWorkspace
  bimWorkspace -.-> futureVersion
```

用户侧可以把这张图理解为：

1. 项目管理平台决定“谁可以参加哪个项目”。
2. 协同平台自动把这些员工加入相应团队。
3. 项目负责人只管理当前项目中的分工。
4. 每次进入页面或 BIM 都重新验证当前项目权限。
5. 人员或角色变化后，旧访问凭证立即失效。

## 4. 内部员工自动同步

### 4.1 同步时机

协同模块新增独立的 `ProjectTeamReconciliationService`，不要求项目管理平台修改同一份业务文件。同步在以下入口执行：

1. 公司员工打开协同项目大厅时，先读取项目管理平台授权项目，再补全当前用户在已初始化项目中的成员关系，最后返回大厅；外部账号仍只读取已经激活邀请的项目。
2. 从项目管理平台跳转或从大厅进入项目时，先确保项目空间存在，再同步该项目内部成员。
3. 项目负责人打开团队页时，再同步一次完整团队，保证管理页面展示当前结果。
4. 每次工作区和 Viewer 请求仍实时检查项目管理平台中的项目权限，并检查内部成员的 `PROJECT_OWNER` 与项目管理平台 `PROJECT_ADMIN` 是否一致；项目管理平台撤权或负责人升降级后，旧会话不等待大厅或团队页同步即可被拒绝。

不新增定时任务和消息中间件。当前阶段采用“进入时同步 + 每次访问实时校验”，以最小复杂度保证权限结果正确。

成员同步必须明确处理四种状态，不能只依赖现有 `INSERT IGNORE`：

1. 首次出现：创建内部成员并分配默认角色。
2. 持续有效：保留项目内角色，只对齐受保护的 `PROJECT_OWNER`。
3. 权限撤回：停用成员、增加 `authVersion` 并撤销会话。
4. 权限恢复：重新激活，清除撤权前角色并按当前项目管理平台角色恢复默认角色。

### 4.2 首次初始化

- 任一拥有项目管理平台中该项目访问权的内部员工首次进入时，可以触发协同空间的系统初始化。
- 初始化必须确认该项目仍有效；即使暂时没有项目管理平台 `PROJECT_ADMIN`，也允许创建空间并让普通成员按授权角色进入，但团队写操作保持锁定。
- 初始化会创建系统角色，并按最小权限映射默认角色：
  - `PROJECT_ADMIN → PROJECT_OWNER`
  - `DELIVERY_ENGINEER → PARTICIPANT`
  - `PROJECT_VIEWER → OBSERVER`
  - 未识别的项目管理平台角色暂时映射为只读 `OBSERVER`，同时写入同步异常审计，不自动授予写权限。
- 同一员工拥有多个项目管理平台角色时，首次默认映射优先级为 `PROJECT_OWNER > PARTICIPANT > OBSERVER`。
- 初始化过程使用事务和唯一键保证并发进入时只创建一个项目空间。
- 若项目管理平台没有项目负责人，协同端不猜测负责人；团队管理保持锁定，并用一句提示引导到项目管理平台补充负责人。

### 4.3 后续增减与恢复

- 新增项目管理平台中的项目权限：员工下次打开大厅时立即看到项目，进入项目时自动创建内部成员关系，无需项目负责人再次邀请。
- `PROJECT_OWNER` 是受保护角色，只能由项目管理平台 `PROJECT_ADMIN` 自动授予或收回，协同页面不能手工增删。
- 项目管理平台负责人升降级时，同步必须对齐 `PROJECT_OWNER`、增加成员 `authVersion` 并撤销旧会话。移除负责人角色后若成员没有其他角色，则按当前项目管理平台角色补充 `PARTICIPANT` 或 `OBSERVER`。
- 工作区、Viewer 或团队写请求发现受保护角色与项目管理平台负责人身份不一致时，必须立即执行单成员对齐、增加 `authVersion`、撤销其工作区和 Viewer 会话，并返回 `COLLAB_SESSION_STALE`；不能等到下一次打开大厅或团队页。
- 除 `PROJECT_OWNER` 外，已有内部员工保持项目负责人后来配置的协同角色；项目管理平台角色只用于首次加入或恢复时选择默认值，不反复覆盖项目内分工。
- 撤回项目管理平台中的项目权限：所有请求立即被项目访问校验拒绝；同步时将内部成员标记为 `DISABLED`、增加 `authVersion` 并撤销旧工作区和 Viewer 会话。
- 恢复项目管理平台中的项目权限：成员重新激活，但只恢复默认角色；仍按 `PROJECT_ADMIN / DELIVERY_ENGINEER / PROJECT_VIEWER` 分别映射为负责人、参与人、观察者，不继承撤权前的高权限角色。
- 内部员工不能在协同端停用；成员列表不显示该操作。
- 项目管理平台撤回最后一名负责人时，项目管理平台裁决优先。协同端停止团队写操作，直到项目管理平台重新指定负责人。
- 每次团队写操作都重新检查操作者仍是项目管理平台 `PROJECT_ADMIN`、有效协同成员、`PROJECT_OWNER` 且拥有 `TEAM:MANAGE`，不能只依赖旧会话中的角色。

## 5. 项目团队管理

### 5.1 成员

成员列表只显示业务操作需要的信息：

- 姓名
- “内部”或“外部”来源标记
- 项目单位
- 协同角色
- 当前状态

项目负责人可以：

- 修改内部或外部成员的项目单位。
- 调整成员除 `PROJECT_OWNER` 外的协同角色。
- 停用外部成员。

限制：

- 每名有效成员至少保留一个角色。
- `PROJECT_OWNER` 不出现在可分配角色选项中，也不能通过成员编辑接口移除。
- 外部成员不能成为项目负责人、不能获得 `TEAM:MANAGE`，数据范围只能为本人或明确共享。
- 操作者不能授予超过自身权限上限的角色。
- 修改成员角色或单位后增加其 `authVersion`，并显式撤销其活动工作区和 Viewer 会话。

### 5.2 角色

- 系统角色只读，不能编辑或停用。
- 自定义角色支持创建、编辑名称、说明和权限，以及停用。
- 自定义角色的内部编码由服务端自动生成，前端不要求用户理解或填写。
- `TEAM:MANAGE` 为系统保护权限，不允许放入自定义角色。
- 自定义角色仍被成员或未过期、未激活邀请使用时不能停用，必须先调整成员或撤销邀请。
- 更新角色权限前锁定其关联成员和有效邀请。若关联任何外部成员或外部邀请，新权限必须继续满足：不含 `TEAM:MANAGE`，数据范围仅为 `SELF` 或 `SHARED`。
- 编辑角色权限后，所有使用该角色的成员都增加 `authVersion` 并撤销旧会话。

角色权限按“模块、动作、数据范围”配置，数据范围沿用：

- `SELF`：本人
- `UNIT`：本单位
- `DISCIPLINE`：本专业；系统模板保留，但 G1C 自定义角色界面暂不开放，待后续建立成员与业务记录的专业归属后启用
- `SHARED`：明确共享
- `PROJECT`：当前项目

多角色权限在 G1C 冻结为以下算法：

- 模块和动作权限取所有有效角色的并集。
- 对同一模块和动作，只要任一角色的数据范围谓词覆盖目标记录即可访问；`PROJECT` 覆盖当前项目全部记录，`SELF`、`UNIT`、`DISCIPLINE`、`SHARED` 是可以并列合并的不同范围。
- V48 没有显式拒绝字段，本批次不宣称支持 deny 规则。

### 5.3 项目单位

- 单位支持新建、编辑和停用。
- 单位内部编码由服务端生成，前端只填写单位名称和类型。
- V1 单位类型为建设、咨询、设计、监理、施工、其他；服务端固定代码分别为 `OWNER` / `CONSULTING` / `DESIGN` / `SUPERVISION` / `CONSTRUCTION` / `OTHER`，前端只展示中文。
- 仍有关联有效成员或未失效邀请时不能停用单位。
- 停用只改变状态，不物理删除历史数据。

### 5.4 外部邀请

沿用现有 Web 邀请和激活机制，并在团队页补全：

- 查看邀请列表和状态。
- 创建成功时展示激活链接并允许复制一次。
- 撤销尚未激活的邀请。
- 外部人员激活、登录并进入指定项目。
- 停用已加入的外部成员。

外部身份只对邀请项目生效，不因手机号相同而自动获得其他项目权限。

V48 只保存邀请随机码的摘要，不能还原原始链接。邀请列表只显示人员、角色、单位、状态、到期时间和撤销操作；链接遗失时撤销旧邀请并重新创建，不保存明文激活码。激活时必须再次校验角色和单位仍为 `ACTIVE`，并重新检查外部权限范围。

## 6. 前端交互

团队页保持一个页面，分为四个标签：

1. 成员
2. 项目单位
3. 角色
4. 外部邀请

交互约束：

- 页面不展示架构、同步机制和长篇权限说明。
- 只使用简短状态、确认弹窗和可执行错误提示。
- 内部成员不显示“停用”按钮；外部成员显示。
- 系统角色不显示“编辑”和“停用”；自定义角色显示。
- 表单使用抽屉或对话框，不跳离当前团队页。
- 桌面端使用列表或表格；手机宽度下改为卡片，不压缩成横向大表格。
- 权限表单只显示可选择的业务权限，不显示服务端编码和保护权限。
- 成员角色调整、角色权限编辑、角色停用和外部成员停用只要求填写一行简短变更原因，不展示额外说明页。

必要反馈示例：

- “请至少保留一名项目负责人”
- “该角色仍有成员使用”
- “该单位仍有关联成员”
- “内部员工请在项目管理平台调整项目权限”
- “权限已变化，请重新进入项目”

## 7. API 契约

所有接口必须携带当前标签页的工作区令牌；服务端从令牌取得可信项目，URL 中的 `projectId` 只用于一致性比较。

### 7.1 成员

| 方法 | 路径 | 请求重点 | 结果 |
|---|---|---|---|
| GET | `/api/collaboration/projects/{projectId}/members` | 无 | 同步后返回项目成员 |
| PATCH | `/api/collaboration/projects/{projectId}/members/{memberId}` | `unitId`，可为 null | 返回更新后的成员和新 `authVersion` |
| PUT | `/api/collaboration/projects/{projectId}/members/{memberId}/roles` | 可配置角色的 `roleIds`、`changeReason`；不得包含 `PROJECT_OWNER` | 返回包含受保护角色在内的新角色和新 `authVersion` |
| POST | `/api/collaboration/projects/{projectId}/members/{memberId}:disable` | `changeReason` | 仅停用外部成员 |

### 7.2 角色

| 方法 | 路径 | 请求重点 | 结果 |
|---|---|---|---|
| GET | `/api/collaboration/projects/{projectId}/roles` | 无 | 返回系统角色与有效自定义角色 |
| POST | `/api/collaboration/projects/{projectId}/roles` | 名称、说明、权限 | 创建自定义角色 |
| PATCH | `/api/collaboration/projects/{projectId}/roles/{roleId}` | 名称、说明、权限、`changeReason` | 更新自定义角色 |
| POST | `/api/collaboration/projects/{projectId}/roles/{roleId}:disable` | `changeReason` | 停用未使用的自定义角色 |

### 7.3 单位

| 方法 | 路径 | 请求重点 | 结果 |
|---|---|---|---|
| GET | `/api/collaboration/projects/{projectId}/units` | 无 | 返回项目单位 |
| POST | `/api/collaboration/projects/{projectId}/units` | 名称、类型 | 创建项目单位 |
| PATCH | `/api/collaboration/projects/{projectId}/units/{unitId}` | 名称、类型 | 更新项目单位 |
| POST | `/api/collaboration/projects/{projectId}/units/{unitId}:disable` | 无 | 停用未使用单位 |

### 7.4 外部邀请

沿用：

- `GET /api/collaboration/projects/{projectId}/web-invitations`
- `POST /api/collaboration/projects/{projectId}/web-invitations`
- `POST /api/collaboration/projects/{projectId}/web-invitations/{invitationId}:revoke`
- `POST /api/collaboration/auth/web-invitations/preview`
- `POST /api/collaboration/auth/web-invitations/activate`

所有响应继续使用现有 `ApiResponse<T>` 包装。团队写接口同时要求操作者当前仍是项目管理平台 `PROJECT_ADMIN`、有效协同成员、`PROJECT_OWNER` 且具有 `TEAM:MANAGE`。

`PUT /members/{memberId}/roles` 只替换可配置角色。服务端必须根据目标员工当前的项目管理平台 `PROJECT_ADMIN` 状态自动合并或保留 `PROJECT_OWNER`，不得把请求数组直接当成成员全部角色执行全量删除重建。

## 8. 一致性、审计与错误处理

### 8.1 并发与事务

- 成员、角色和单位写入都在单个数据库事务内完成。
- 所有团队写事务与自动同步都先使用 `SELECT ... FOR UPDATE` 锁定项目空间作为项目级互斥锁，再按固定顺序锁定：操作者成员 → 目标成员或资源 → 受影响成员和邀请集合。
- 获锁后重新检查操作者的项目管理平台负责人身份、协同角色和 `TEAM:MANAGE`，再检查“角色仍被使用”“单位仍被使用”和外部权限边界。
- 事务行锁用于让授权与占用约束按顺序检查，不把它描述成乐观锁。V48 没有数值版本字段，本批次接受同一资源的最后一次有效提交生效，不提供“旧页面覆盖”冲突提示。
- 如果后续需要识别旧页面覆盖，必须另行向主 Agent 申请数值版本字段迁移，不能在本批次私自新增 Flyway。
- 所有查询和更新条件都同时包含 `project_id` 和资源 ID。

### 8.2 审计动作

至少记录：

- 内部成员首次同步、停用和恢复
- 成员单位调整
- 成员角色调整
- 自定义角色创建、编辑和停用
- 单位创建、编辑和停用
- 外部邀请创建、激活、撤销
- 外部成员停用

成员角色、角色权限和成员停用审计必须包含变更前内容、变更后内容、操作者、简短原因和时间。系统自动同步的 `actor_user_id` 写 `NULL`，不能记成恰好打开页面的员工。

审计详情只记录必要的前后状态标识，不记录邀请原文、密码、完整手机号或会话令牌。G1C 负责可靠写入审计，审计查询页面留到后续项目设置/审计批次。

### 8.3 固定错误

后端返回稳定错误码，前端展示简短中文：

- `COLLAB_INTERNAL_MEMBER_MANAGED_BY_PROJECT_PLATFORM`
- `COLLAB_PROJECT_OWNER_MANAGED_BY_PROJECT_PLATFORM`
- `COLLAB_SYSTEM_ROLE_IMMUTABLE`
- `COLLAB_ROLE_IN_USE`
- `COLLAB_UNIT_IN_USE`
- `COLLAB_PERMISSION_ESCALATION_FORBIDDEN`
- `COLLAB_EXTERNAL_OWNER_FORBIDDEN`
- `COLLAB_EXTERNAL_DATA_SCOPE_FORBIDDEN`
- `COLLAB_EXTERNAL_ROLE_PERMISSION_FORBIDDEN`
- `COLLAB_PROJECT_OWNER_REQUIRED_FROM_PROJECT_PLATFORM`
- `COLLAB_SESSION_STALE`

跨项目资源继续按不存在处理，不能通过错误信息判断其他项目的数据是否存在。

## 9. 验收方案

### 9.1 自动同步

1. 项目管理平台给员工增加甲项目权限后，员工无需协同邀请即可在大厅立即看到甲项目。
2. 员工进入甲项目时自动创建或补全内部成员，并分配默认角色。
3. 项目负责人配置员工为自定义角色后，普通同步不覆盖该角色。
4. 项目管理平台撤回权限后，旧工作区、旧链接和旧 Viewer 会话立即拒绝。
5. 恢复权限后员工重新进入，但不恢复此前高权限角色。
6. `PROJECT_VIEWER` 首次加入只获得 `OBSERVER`，不能被默认提升为可写参与人。
7. 项目管理平台新增或移除 `PROJECT_ADMIN` 后，`PROJECT_OWNER` 自动对齐且旧会话失效。
8. 暂无项目管理平台负责人的项目允许授权员工进入，但所有团队写操作被锁定。

### 9.2 团队自治

1. 项目负责人可以调整成员单位和角色。
2. 普通成员和自定义角色不能调用团队写接口；团队写入还必须实时通过项目管理平台负责人校验。
3. `PROJECT_OWNER` 不能通过协同端分配或移除。
4. 编辑项目管理平台负责人的其他协同角色时，服务端仍自动保留其 `PROJECT_OWNER`。
5. 系统角色不能编辑；自定义角色可创建、编辑和停用。
6. 使用中的角色或单位不能停用。
7. 内部员工不能在协同端停用，外部员工可以。

### 9.3 外部真实链路

1. 项目负责人创建邀请并复制链接。
2. 体验外部成员预览邀请、使用匹配手机号激活、登录并进入指定项目。
3. 外部成员不能进入其他项目、不能成为负责人、不能获得项目全量数据范围。
4. 邀请撤销或成员停用后旧链接、旧会话和旧 Viewer 访问失效。
5. 角色或单位停用后，旧邀请不能绕过状态检查完成激活。
6. 已关联外部成员或有效邀请的角色不能被编辑成项目级或团队管理权限。

### 9.4 安全与浏览器

- 使用两个项目验证改 URL、猜成员 ID、猜角色 ID、猜单位 ID 均不能串项目。
- 验证匿名旧模型路径、伪造 Viewer 票据、跨项目 Viewer 和退出登录后的 Viewer 访问均被拒绝。
- 验证 1440、1024 和 390 像素宽度下的成员、角色、单位和邀请操作。
- 验证键盘焦点、对话框关闭、表单错误和危险操作二次确认。
- 独立测试 Agent 使用真实 `18081`、隔离数据库和浏览器完成黑盒复核。

## 10. 开发与发布边界

协同 Agent：

- 只在协同分支修改 `backend/delivery-collaboration/**`、`collaboration-frontend/**` 和本批次独立文档、测试。
- 后端只运行在 `18081`，使用隔离数据库。
- 不触碰正式 `8080`、共享正式库、`frontend/**` 和正式迁移。

主 Agent：

- 接收协同提交、接口清单和测试报告。
- 合入统一 main JAR 后先在 `18184` 同时验证项目管理平台与协同接口。
- 只有双端回归通过后，才决定是否切换正式 `8080`。

两套前端继续独立发布：

- `datahub.zhuoyusmart.top`：项目管理平台
- `collab.zhuoyusmart.top`：项目协同

本批次迁移结论：不申请新的 Flyway 版本，不修改 V48。

## 11. 后续 BIM 深化预留

WEB-G1C 只保证当前项目成员能安全进入当前项目的 BIM 工作区。后续 BIZ-BIM 批次再实现：

- 当前模型的迭代版本链。
- 每个版本的提交人、提交时间和说明。
- 员工修改了哪些模型、构件、专业或问题。
- 模型版本与问题、任务、审批和交付物的关联。

模型文件、轻量化产物和正式版本号仍由项目管理平台管理；协同端只保存 `assetId`、`versionId`、`jobId` 和协同记录关联。系统只展示真实上传或变更记录提供的修改信息，不根据角色或操作痕迹猜测“谁修改了什么”。
