# 卓羽项目协同通讯录与 DataHub 式导航实施计划

日期：2026-07-31

文档状态：`READY_FOR_USER_REVIEW`

来源规格：`docs/superpowers/specs/2026-07-30-collaboration-project-contacts-datahub-sidebar-design.md`

规格状态：`USER_APPROVED`

规划基线：`main@c20f349f7d7a4c69e34477e107fcaac4b0c4ac49`

正式发布状态：`NOT_AUTHORIZED`

## 1. 完成后的真实结果

本计划完成并通过隔离验收后：

- 协同平台左侧使用 A2 分组导航和公司正式 Logo，视觉与 DataHub 主平台一致。
- “项目成员”同时是当前项目通讯录，可搜索姓名、项目单位、协同角色和状态。
- 有权限的内部员工可从成员页创建或复用一对一会话，并直接进入消息窗口。
- 本人、无发送权、目标无查看权、外部成员和停用成员均显示真实状态，不出现假按钮。
- DataHub 中央 `TEAM` / `CHAT` 权限是内部员工的唯一权限事实；撤权后下一次请求立即生效。
- 目标员工被撤权后，既有一对一会话也不能继续写入新消息。
- 项目文件和 BIM 没有真实页面、后端能力或权限时不显示，`/resources` 占位页不冒充正式功能。

本计划只形成可发布候选和证据包，不授权修改正式 `8080`、正式数据库、公网站点或执行发布。

### 用简单的话理解三个关键技术词

| 名词 | 作用 |
|---|---|
| 批量判权 | 后端一次检查一批员工是否能查看消息，避免成员越多页面越慢 |
| opaque ID | 不可猜测的公开编号；页面可传递，但不能从中推断数据库主键 |
| 一次性 handoff | 成员页打开会话后，把结果在浏览器内存中交给消息页一次，不写入本地长期缓存 |

## 2. 开工基线与分支规则

### 2.1 当前基线

- 本地 `main` 精确停在 `c20f349f`，包含最新正式热修源码和已批准规格。
- 本地 `main` 比 `origin/main` 领先，不能从过期的 `origin/main` 创建实施分支。
- 当前工作区已有两份用户/测试代理修改：
  - `handoff/test-agent/current-prompt.md`
  - `handoff/test-agent/latest-report.md`
- `.superpowers/` 是已确认设计的本地视觉预览，不纳入产品提交，也不删除。

### 2.2 实施分支

用户批准本计划后：

1. 本计划先作为独立文档提交，且只暂存本文件；该提交实际 SHA 记为
   `PLAN_BASE_SHA`，并验证它直接继承或包含 `c20f349f`。
2. 用户确认实施计划后，先从 `PLAN_BASE_SHA` 创建干净独立工作树与分支
   `codex/collaboration-contacts-nav-20260731`，再安装依赖或运行基线测试。
3. 若本地 main 在此后前进，先只读审查新增提交与本计划热点文件的重叠；只有形成一笔
   明确、可复核的基线同步提交后，才将其 SHA 更新为 `IMPLEMENTATION_BASE_SHA`。
4. 不从过期 `origin/main` 开工，也不在当前带用户脏文件的 main 工作区直接开发。
5. 每个任务形成一笔窄提交；契约生成必须在后端 DTO 冻结之后串行执行。

## 3. 不可突破的边界

1. DataHub 的账号、项目成员和中央权限仍是唯一事实源，不新建通讯录或权限镜像表。
2. 所有项目、成员、会话和消息请求都由服务端重新验证项目范围，前端 `projectId` 不是授权。
3. 新聊天动作只使用 `collab_project_members.public_id`，不使用数字 `memberId/userId`。
4. 本批不修改 V77 及更早 Flyway，也不新增迁移；若发现必须改表，停止并重新审批迁移设计。
5. 外部成员继续沿用原邀请与本地角色边界，不开放项目私聊。
6. 不伪造在线状态、头像、部门、职位、项目文件或 BIM 能力。
7. 移动 Web 只做基础响应式抽屉和快捷导航，不开发长按、多选等重交互。
8. 微信小程序仍是主要移动终端，本计划不修改小程序代码。
9. 候选只允许 `18184 + 13326` 隔离环境；端口被其他任务占用时立即报告占用 PID/命令并
   停止本次脚本，待外部确认空闲后重跑，不终止未知进程或在脚本内无限等待。
10. 正式发布必须另行获得用户明确批准。

## 4. 技术依赖图

```mermaid
flowchart TD
  P0["PLAN-0<br/>实施计划获批"] --> B0["BASE-0<br/>最新 main 与基线冻结"]

  B0 --> C1["CORE-1<br/>单项目多员工批量判权"]
  C1 --> MID["MSG-ID<br/>公开成员 ID 批量补齐"]
  MID --> D1["DIR-1<br/>中央 TEAM 与通讯录 DTO"]
  D1 --> M1["MSG-1<br/>DIRECT 统一锁与撤权零写入"]
  M1 --> K1["CONTRACT-1<br/>OpenAPI 与 TypeScript 契约"]

  K1 --> F1["FE-1<br/>A2 导航、Logo 与未读 Store"]
  K1 --> F2["FE-2<br/>项目通讯录与成员动作"]
  F1 --> F3["FE-3<br/>handoff、未读消费与消息深链"]
  F2 --> F3
  F1 --> I1["INT-1<br/>三端构建与隔离候选"]
  F3 --> I1

  I1 --> Q1["QA-1<br/>并发、撤权、无障碍与安全验收"]
  Q1 --> H1["HANDOFF-1<br/>候选证据包，仅报告"]
  H1 -.用户单独批准.-> R1["正式发布"]
```

## 5. 文件所有权与并行规则

| Owner | 范围 | 独占热点 |
|---|---|---|
| CORE-RBAC | 中央批量授权 | `ProjectAuthorizationApplicationService.java`、`PermissionRepository.java` |
| COLLAB-DIRECTORY | 中央 TEAM、成员目录与上下文投影 | `CollaborationPortal*`、`PortalDtos.java`、`JdbcCollaborationPortalRepository.java`、`CollaborationApplicationService.java` |
| COLLAB-MESSAGING | 公开成员 ID、DIRECT 打开/发送、锁顺序和撤权 | `messaging/**`、`CoreProjectMembershipSource*`、`ProjectTeamReconciliationService.java` |
| CONTRACTS | OpenAPI 和生成 TypeScript | `PlatformContractOpenApiConfiguration.java`、`packages/platform-contracts/**` |
| COLLAB-SHELL | A2 导航、Logo、图标、未读 Store 和响应式壳层 | `WorkspaceShell.vue`、`main.css`、新图标/Store、`router/routes.test.ts` |
| COLLAB-CONTACTS | 通讯录、handoff、未读消费与消息深链 | `ProjectTeamView.vue`、`TeamMembersPanel.vue`、`ProjectMessagesView.vue`、team/messages API |
| INTEGRATOR | 合并、统一测试、隔离候选与证据 | 新候选脚本和交接报告 |

规则：

- 同一热点文件同一时间只有一个 Owner 修改。
- CORE-RBAC 先提交，COLLAB-MESSAGING 先完成 MSG-ID，COLLAB-DIRECTORY 再接；
  CONTRACTS 只能在后端 DTO 与 DIRECT 行为稳定后生成。
- FE-1 与 FE-2 可在契约生成后并行；FE-3 必须等待两者完成，并独占
  `ProjectMessagesView.vue` 及其测试，最后由 INTEGRATOR 收口。
- 不暂存 `.superpowers/`、`handoff/test-agent/**` 既有修改或无关构建产物。

## 6. TDD 与提交纪律

每个任务严格执行 Red → Green → Refactor：

1. 先写能复现缺口的失败测试。
2. 保存红灯原因，确认不是旧环境失败。
3. 只实现使当前测试转绿的最小代码。
4. 运行聚焦测试、所属模块测试及必要的真实 MySQL 测试。
5. 重构时不改变已冻结的外部契约。
6. 做跨项目、撤权、数字主键、敏感信息和功能开关负向检查。
7. 每个业务主题独立提交，方便精确回退。

## 7. BASE-0：最新 main 与开发门禁

目标：证明开发起点正确且不会误触正式环境。

步骤：

1. 核对本计划独立提交的 `PLAN_BASE_SHA`，从该 SHA 创建干净新工作树和实施分支；记录
   分支、HEAD、工作区状态和本批允许路径。
2. 在候选启动前记录正式环境只读指纹：
   - LaunchAgent managed PID 与 `8080` listener PID 必须一致；
   - JAR 路径/SHA、健康响应、Flyway 全历史摘要；
   - Autopilot、对象化、资产、BIM-LW 和其他 Worker 开关/运行状态；
   - DataHub 与 Collaboration 公网静态入口及本地发布目录 SHA；
   - Collaboration 项目成员、会话、消息、未读、outbox 和相关审计的时间戳/主键高水位。
3. 高水位只用于证明候选身份没有写入正式库；正常 Worker 或真实员工产生的合法变化必须通过
   时间窗、执行主体和审计关联解释，不能简单要求全库逐字不变。缺少任一前置快照时禁止启动候选。
4. 在新工作树中先按锁文件安装本地依赖，确保 `@zhuoyu/platform-contracts` 的 file link 正确；`node_modules` 仍为 Git 忽略产物：

```bash
corepack pnpm --dir packages/platform-contracts install --frozen-lockfile
corepack pnpm --dir collaboration-frontend install --frozen-lockfile
```

5. 运行当前基线：

```bash
cd backend
./mvnw -pl delivery-core,delivery-collaboration -am test

cd ../packages/platform-contracts
corepack pnpm test
corepack pnpm typecheck

cd ../../collaboration-frontend
corepack pnpm test
corepack pnpm typecheck
corepack pnpm build
```

6. 若存在基线失败，先记录并裁决，不把旧失败算成本批问题。当前只读取证为 Contracts
   `26/26`、Collaboration `346/346`；在依赖未链接前出现的模块解析错误不计为生产构建通过，
   必须安装后重跑。

目标提交：无产品提交，只生成本地基线记录。

## 8. CORE-1：单项目多员工批量判权

目标：一次查询一批项目员工是否具有指定中央权限，避免通讯录 N+1。

生产文件：

- 修改 `backend/delivery-core/src/main/java/com/zhuoyu/delivery/core/rbac/application/ProjectAuthorizationApplicationService.java`
- 修改 `backend/delivery-core/src/main/java/com/zhuoyu/delivery/core/rbac/repository/PermissionRepository.java`

测试文件：

- 修改 `backend/delivery-core/src/test/java/com/zhuoyu/delivery/core/rbac/application/ProjectAuthorizationApplicationServiceTest.java`
- 新增或扩展 `PermissionRepository` 的真实 JDBC 测试

Red：

- 空列表、重复 ID、空 ID 和非法 scope 安全返回空结果。
- 一个项目的一批用户只执行一次批量权限查询。
- 只返回账号有效、项目有效、角色有效、授权未删除且 scope 覆盖 `PROJECT` 的用户。
- SUPER_ADMIN 与普通项目角色语义保持一致且批量处理，不逐用户调用 `isAllowed()`。
- 输入顺序去重，输出不可修改。

Green：

- 增加 `listAllowedUserIds(projectId, userIds, permissionCode, requestedScope)`。
- 在 Core Repository 内完成中央 RBAC SQL；Collaboration 不复制该 SQL。
- 保留现有单用户和“单用户多项目”接口行为。

聚焦命令：

```bash
cd backend
./mvnw -pl delivery-core -am \
  -Dtest=ProjectAuthorizationApplicationServiceTest,PermissionRepositoryTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

目标提交：

`feat(core-rbac): add project member batch authorization`

## 9. MSG-ID 与 DIR-1：公开成员 ID、中央 TEAM 与项目通讯录 DTO

### 9.1 MSG-ID：公开成员 ID 批量补齐

目标：让成员目录只读取已持久化的 opaque `public_id`，并消除现有逐成员补写。

生产文件（仅由 COLLAB-MESSAGING 修改）：

- 修改 `.../messaging/MessagingRepository.java`
- 修改 `.../messaging/JdbcMessagingRepository.java`

测试文件：

- 修改 `.../messaging/JdbcMessagingRepositoryTest.java`

Red：

- 一个项目存在多条历史空 `public_id` 时，只执行一次项目级集合更新，再一次回读结果。
- 已有 `public_id` 永不改写；新值唯一、不可预测且不由数字主键计算。
- 跨项目、停用或不存在成员不被错误补写。
- 并发两次对账不产生重复值、部分可见结果或 N+1 写入。

Green：

- 将现有逐成员 `assignMissingPublicIds()` 改为项目级集合更新与回读接口。
- 新内部成员继续在其创建事务内分配 `public_id`；常规目录读取只消费持久化结果。

目标提交：

`fix(collaboration): batch assign member public ids`

### 9.2 DIR-1：中央 TEAM 与项目通讯录 DTO

目标：成员接口由中央 TEAM 权限授权，并一次返回当前操作者可执行的聊天动作。

生产文件：

- 修改 `backend/delivery-collaboration/src/main/java/com/zhuoyu/delivery/collaboration/portal/PortalDtos.java`
- 修改 `.../portal/CollaborationPortalService.java`
- 修改 `.../portal/CollaborationPortalController.java`
- 修改 `.../portal/JdbcCollaborationPortalRepository.java`
- 必要时修改 `.../application/CollaborationApplicationService.java`

测试文件：

- 修改 `.../portal/CollaborationPortalServiceTest.java`
- 修改 `.../portal/CollaborationPortalControllerTest.java`
- 修改 `.../portal/JdbcCollaborationPortalRepositoryTest.java`
- 修改 `.../application/CollaborationApplicationServiceTest.java`

Red：

- 内部员工中央 `TEAM:VIEW` 允许、本地角色无 TEAM 时仍可读取成员。
- 中央 TEAM 撤权后下一次 context 和成员请求立即拒绝；查询失败不回退本地权限。
- 外部成员仍使用已有本地邀请/角色边界。
- 请求者只有同时具有中央 `TEAM:VIEW:PROJECT`、`CHAT:VIEW:PROJECT` 和
  `CHAT:SEND:PROJECT`，才可能获得可用的私聊目标；缺少任一 CHAT 权限均为
  `REQUESTER_CHAT_FORBIDDEN`，`directConversationTargetId` 必须为 `null`。
- 目标只要求中央 `CHAT:VIEW:PROJECT`，不强制要求 `CHAT:SEND:PROJECT`；内部 CHAT
  判断不得回退到本地角色。
- 六种 `DirectConversationState` 按冻结优先级返回：
  `SELF → EXTERNAL → MEMBER_DISABLED → REQUESTER_CHAT_FORBIDDEN → TARGET_CHAT_UNAVAILABLE → AVAILABLE`。
- `directConversationTargetId` 只对可聊天内部目标返回，且等于持久化 `public_id`。
- 历史空 `public_id` 在项目级单次批量补齐并回读，不逐成员写入。
- 成员响应 `Cache-Control: no-store`，未知状态失败关闭。

Green：

- 内部路径用中央 `TEAM:VIEW:PROJECT` 替换本地 TEAM action gate；第二道只校验工作区、项目绑定、成员有效性和项目隔离。
- Repository 查询返回现有真实字段与持久化 `public_id`。
- 目录服务只调用 MSG-ID 已冻结的项目级接口，不修改 `messaging/**` 或复制公开 ID 生成逻辑。
- 使用当前请求的中央 CHAT 权限判定请求者，并使用 CORE-1 一次批量查询目标
  `CHAT:VIEW:PROJECT`；只有双方条件同时满足才返回持久化 `public_id`。
- 写接口成功后前端仍重新 GET 成员目录，不用旧 `MemberResponse` 覆盖操作者相对状态。

目标提交：

`feat(collaboration): expose authorized project contacts`

## 10. MSG-1：DIRECT 统一锁与撤权零写入

目标：打开会话和发送消息使用同一锁层级，目标撤权后旧私聊立即停止。

生产文件：

- 修改 `backend/delivery-collaboration/src/main/java/com/zhuoyu/delivery/collaboration/messaging/MessagingRepository.java`
- 修改 `.../messaging/JdbcMessagingRepository.java`
- 修改 `.../messaging/MessagingWriteAccessGuard.java`
- 修改 `.../messaging/CollaborationConversationWriteService.java`
- 修改 `.../messaging/CollaborationMessageWriteService.java`
- 修改 `.../messaging/CollaborationMessagingService.java`
- 修改 `.../project/gateway/CoreProjectMembershipSource.java`
- 修改 `.../project/gateway/JdbcCoreProjectMembershipSource.java`
- 修改 `.../membership/application/ProjectTeamReconciliationService.java`
- 复用 `.../project/repository/ProjectSpaceRepository.java`
- 复用 `.../project/repository/JdbcProjectSpaceRepository.java`

测试文件：

- 修改 `CollaborationConversationWriteServiceTest.java`
- 修改 `CollaborationMessageWriteServiceTest.java`
- 修改 `CollaborationMessagingServiceTest.java`
- 修改 `JdbcMessagingRepositoryTest.java`
- 扩展 `CollaborationMessagingLockOrderConcurrencyTest.java`
- 扩展 `CollaborationMessagingTransactionPoolTest.java`
- 修改 `CollaborationMessagingTransactionBoundaryTest.java`

Red：

- DIRECT open、send、revoke 统一使用：
  `项目空间 → 核心用户/项目授权 → 协同成员 → 会话 → 参与者 → sequence`。
- 不允许 send 先锁会话再锁成员。
- 加锁后重新确认项目、双方成员、会话成员对、`authVersion`、`messagingEpisode`。
- 发起者需 `CHAT:VIEW + CHAT:SEND`；目标需 `CHAT:VIEW` 和有效 DataHub 项目成员资格。
- 目标撤权、停用、外部化或失去 CHAT:VIEW 时统一 404。
- 被拒绝时 conversation（打开失败时）、participant、消息、sequence、已读/未读、
  mention 和 outbox 均不增长。
- 既有独立、opaque 的 `REJECTED` 安全审计可以保留，但不得包含目标是否存在的差异原因、
  Cookie、workspace token、数据库主键、原始 `public_id` 或其生成算法。
- 仅撤销发起者 CHAT:SEND 返回 403；工作区失效返回 401。
- 自聊统一返回 `400 COLLAB_DIRECT_SELF_NOT_ALLOWED`。
- 打开会话时，不存在、跨项目、外部、停用、撤权或缺少目标 CHAT:VIEW 的目标统一返回
  `404 COLLAB_MEMBER_NOT_FOUND` 和同一公开文案。
- 向既有 DIRECT 会话发送时，对端发生上述失效统一返回
  `404 COLLAB_CONVERSATION_NOT_FOUND` 和同一公开文案。
- 请求者权限不足统一返回 `403 COLLAB_ACTION_FORBIDDEN`；工作区失效继续保持既有 401
  代码边界，目标失效不得映射为 401。
- 同成员对并发 open/send/revoke 无死锁、无 5xx、无重复会话。
- Hikari `maximumPoolSize=1` 和“并发数等于池大小”时不发生嵌套事务饥饿。

Green：

- 外层服务先用无锁只读解析 conversation type、projectId 与
  `direct_member_low_id/high_id`，只形成预期成员对快照，不据此授权；打开会话也先形成
  相同格式的预期成员对。
- 将预期成员对传入 writer；单个短写事务依次锁定项目空间、按核心 user ID 升序锁定
  DataHub 项目成员/授权行、按协同 member ID 升序锁定协同成员、锁定 DIRECT conversation，
  再按 member ID 升序锁定 participants。
- 锁后重读并核对项目、DIRECT 类型、成员对、双方有效 DataHub 项目成员资格、
  `authVersion` 和 `messagingEpisode`；任一不一致即整体回滚。
- open、send 和撤权对账使用相同锁前缀与复核规则，再创建/复用会话或写消息。
- 不在持锁事务中调用 `REQUIRES_NEW` 对账。
- 复用 V76 唯一成员对与参与者约束，不新增表。

目标提交：

`fix(collaboration): revalidate direct messaging participants`

## 11. CONTRACT-1：OpenAPI 与共享 TypeScript

目标：成员目录和聊天动作由后端 OpenAPI 生成，不再由前端手写。

生产文件：

- 修改 `backend/delivery-app/src/main/java/com/zhuoyu/delivery/PlatformContractOpenApiConfiguration.java`
- 修改 `packages/platform-contracts/scripts/openapi-generator.ts`
- 重新生成 `packages/platform-contracts/src/generated/collaboration-contracts.ts`
- 必要时修改 `packages/platform-contracts/src/index.ts`

测试文件：

- 修改 `packages/platform-contracts/test/collaboration-contract.test.ts`
- 修改后端 OpenAPI 组件/路由契约测试

Red：

- OpenAPI 包含 `DirectConversationState` 与完整成员目录 DTO。
- `GET /members` 响应的新字段均有必填/可空定义。
- 数字 `memberId/userId` 只保留成员管理兼容，聊天目标字段必须为 opaque string。
- 生成器当前对所有 `memberId` 有字符串保护；只能为 `CollaborationProjectMemberDirectoryEntry.memberId/userId` 增加窄范围数字兼容，不能放宽其他消息 DTO 的 opaque-ID 约束。
- 生成物不包含数据库键、Cookie、workspace token 或成员编号算法。
- 生成物与运行中候选 OpenAPI 不一致时门禁失败。

Green：

- 生成并导出新的成员目录类型。
- Collaboration 前端删除相同字段的手写定义。
- API 路径和现有字段保持向后兼容。

隔离 OpenAPI 前置步骤：

1. 先在 `127.0.0.1:13326` 的隔离数据库启动统一候选后端
   `127.0.0.1:18184`；复用 INT-1 的受限账号、schema 前缀和 `0600` 状态文件门禁。
   端口已被其他任务占用时报告 PID/命令并退出，不终止未知进程或无限等待。
2. 等候健康检查为 `UP` 且 Flyway 停在 V77；不得读取正式 `8080` 的 OpenAPI 生成契约。
3. 显式设置
   `PLATFORM_OPENAPI_URL=http://127.0.0.1:18184/v3/api-docs` 后运行生成与一致性检查。
4. 保存 OpenAPI SHA 与生成差异证据，再按精确 PID 停止候选；临时数据库和账号由
   CONTRACTS Owner 精确清理。INT-1 后续使用同一套脚本重新启动完整候选验收。

聚焦命令：

```bash
corepack pnpm --dir packages/platform-contracts test
corepack pnpm --dir packages/platform-contracts typecheck
PLATFORM_OPENAPI_URL=http://127.0.0.1:18184/v3/api-docs \
  corepack pnpm --dir packages/platform-contracts generate
PLATFORM_OPENAPI_URL=http://127.0.0.1:18184/v3/api-docs \
  corepack pnpm --dir packages/platform-contracts check:generated
```

目标提交：

`feat(contracts): generate collaboration contact directory`

## 12. FE-1：A2 导航、Logo 与唯一未读 Store

目标：建立 DataHub 式协同壳层，不显示未接通功能。

生产文件：

- 修改 `collaboration-frontend/src/components/WorkspaceShell.vue`
- 修改 `collaboration-frontend/src/styles/main.css`
- 新增 `collaboration-frontend/src/components/CollaborationIcon.vue`
- 新增 `collaboration-frontend/src/components/workspace-navigation.ts`
- 新增 `collaboration-frontend/src/components/workspace-drawer-controller.ts`
- 新增本地 Lucide SVG 与来源/许可证说明
- 新增 `collaboration-frontend/src/lib/datahub-link.ts`
- 修改 `collaboration-frontend/src/composables/useProjectWorkspace.ts`
- 新增 `collaboration-frontend/src/stores/useProjectWorkspaceLifecycleStore.ts`
- 新增 `collaboration-frontend/src/stores/useProjectUnreadStore.ts`
- 修改 `collaboration-frontend/vite.config.ts`

测试文件：

- 修改 `collaboration-frontend/src/components/workspace-shell.test.ts`
- 修改 `collaboration-frontend/src/components/branding-contract.test.ts`
- 新增 `datahub-url.test.ts`
- 新增 `workspace-navigation.test.ts`
- 新增 `workspace-drawer-controller.test.ts`
- 修改 `useProjectWorkspace.test.ts`
- 新增 `useProjectWorkspaceLifecycleStore.test.ts`
- 新增 `useProjectUnreadStore.test.ts`
- 修改 `router/routes.test.ts`
- 修改 `responsive-contract.test.ts` 与 `runtime-boundary.test.ts`

Red：

- `>1180px` 只显示固定 `236px` A2 侧栏；`761–1180px` 只显示 `64px`
  顶栏与 `320px / max-width: 88vw` 抽屉；`≤760px` 才增加可横向滚动的底部快捷导航。
- 公司正式 Logo 复用 `ZhuoyuBrandMark.vue` 与 `/zhuoyusmart/logo-mark.png`，`40×40px`，
  位于“卓羽项目协同”前；保留既有资产 SHA 契约，旧 72px 双品牌头消失。
- overview 只认 `COLLAB:ENTER:PROJECT`，team 只认 `TEAM:VIEW:PROJECT`，messages
  只认 `CHAT:VIEW:PROJECT`；桌面、抽屉和底栏只消费同一个过滤结果。
- `/resources`、未注册 `project-files/project-bim` 永不进入注册表；过滤后没有真实子项时，
  整个“交付资料”分组隐藏。TEAM/CHAT 撤权后的下一次 context 必须立即更新导航。
- DataHub production origin 只允许 `https://datahub.zhuoyusmart.top` 根路径，拒绝
  credentials、query、hash 和非根路径；开发仅额外允许 loopback。缺失或非法时生产构建失败，
  运行期也失败关闭地隐藏链接。
- 图标只固化
  `layout-dashboard/users-round/message-square/folder-open/boxes/arrow-left/menu`
  七个本地 Lucide SVG；SVG `aria-hidden`，无 Emoji、汉字缩写、CDN、第二图标库或新增运行时依赖，
  并提交 Lucide 来源与许可证。
- 抽屉入口具有 `aria-expanded/aria-controls`；抽屉具有 dialog/modal/标题语义、首个关闭按钮、
  背景 inert、焦点圈闭和页面滚动锁。Esc、遮罩、叶子导航、route change、跨断点和卸载均关闭，
  并将焦点恢复到原入口。
- 展开、抽屉和选中态只使用 `150–250ms` 状态过渡，并尊重 `prefers-reduced-motion`。
- 所有导航与抽屉交互点击区不小于 `42px`。
- `useProjectWorkspace` 只用已验证的公开项目会话字段形成非秘密 `sessionKey`，并通过生命周期 Store
  发布；不得读取或暴露 Cookie/workspace token。
- 唯一未读 Store 接受 `start({projectId, sessionKey, canViewChat})`，内部持有单调 generation、
  timer、AbortController 和 single-flight；无 CHAT:VIEW 时不请求。
- 页面隐藏时 abort/pause 但保留上次可靠角标，恢复时立即单航班补拉；只有项目切换、sessionKey
  变化、撤权或停用才 stop+clear。瞬时错误不隐藏消息导航；角标覆盖 `0 / 1–99 / 99+` 且不使用
  持续打断屏幕阅读器的 `aria-live`。

Green：

- 用单一导航注册表生成桌面、抽屉和底部入口。
- `WorkspaceShell` 只根据生命周期 Store 调用未读 Store 的幂等 start/stop。
- FE-1 只建立唯一未读所有者；删除 `ProjectMessagesView` 页面自有轮询和消费 Store 由 FE-3
  在独占该文件时完成。

目标提交：

`feat(collaboration): align workspace navigation with DataHub`

## 13. FE-2：项目通讯录与成员动作

目标：把成员页变成可搜索、可联系且不误导的项目通讯录。

生产文件：

- 修改 `collaboration-frontend/src/views/ProjectTeamView.vue`
- 修改 `collaboration-frontend/src/components/team/TeamMembersPanel.vue`
- 修改 `collaboration-frontend/src/styles/team.css`
- 修改 `collaboration-frontend/src/api/team.ts`
- 修改 `collaboration-frontend/src/api/messages.ts`
- 修改 `collaboration-frontend/src/types/collaboration.ts`
- 新增 `components/team/member-directory-state.ts`
- 新增 `components/team/member-direct-conversation-controller.ts`
- 新增共享的 `stores/direct-conversation-handoff.ts`

测试文件：

- 修改 `components/team/team-components.test.ts`
- 修改 `api/team.test.ts`
- 修改 `api/messages.test.ts`
- 为 `startDirectConversation` 增加 `AbortSignal`，项目切换或组件卸载时可中止请求
- 新增上述纯状态模块测试
- 修改 `views/web-g1-pages.test.ts`

Red：

- 页面标题改为“项目通讯录”，副标为“当前项目内的员工”，同时保留单位、角色标签页和既有成员管理边界。
- 搜索只匹配真实姓名、项目单位、协同角色和状态。
- 本人打开最小“我的项目资料”，不创建自聊。
- AVAILABLE 行与“发消息”按钮执行同一动作，管理按钮不冒泡。
- `SELF` 打开本人最小资料；`EXTERNAL`、`MEMBER_DISABLED`、
  `REQUESTER_CHAT_FORBIDDEN`、`TARGET_CHAT_UNAVAILABLE` 显示各自冻结文案且不发送 POST；
  只有 `AVAILABLE` 可创建或复用私聊。
- `member-directory-state` 按
  `SELF → EXTERNAL → MEMBER_DISABLED → REQUESTER_CHAT_FORBIDDEN → TARGET_CHAT_UNAVAILABLE → AVAILABLE`
  穷举按钮、主区域动作和文案；未知枚举只读、无 POST、显示“暂时无法联系”，不得默认 AVAILABLE。
- 同一成员重复点击复用一个 Promise。
- 接受结果必须同时匹配
  `projectId + sessionGeneration + directTarget + intentGeneration`；先点 A 再点 B 只允许 B 跳转，
  A 的迟到结果和 `finally` 都不得覆盖 B 或清除 B 的 loading。
- 项目切换、workspace/session 变化和组件卸载时 abort 并递增 generation；不同目标只锁各自行，
  不阻断通讯录其他阅读。
- CHAT:SEND 403 留在成员页，先刷新 context 再重新 GET 通讯录；两次响应都必须匹配当前
  `projectId + sessionGeneration`。只有 context 证明 workspace 或当前成员失效时才清理并返回大厅。
  目标 404 留页；401 才直接回项目大厅；网络/5xx 可原行重试。
- 成员管理写成功后重新 GET 通讯录。

Green：

- 成员页先 POST 创建/复用会话。
- 最新成功结果写入一次性内存 handoff，再跳消息页。
- 不持久化 handoff，不把 opaque target 当权限凭证。

目标提交：

`feat(collaboration): turn project members into contacts`

## 14. FE-3：消息 handoff 与 directTarget 深链

目标：成员页跳转立即打开会话，刷新或外部深链仍可幂等恢复。

生产文件：

- 修改 `collaboration-frontend/src/views/ProjectMessagesView.vue`
- 保持现有 `collaboration-frontend/src/components/messages/message-workspace-controller.ts`，直接复用其 `upsertConversation()` 与 `openConversation()`
- 保持现有路由记录；`directTarget` 只是 query，不新增路由
- 复用 `api/messages.ts` 与一次性 handoff

测试文件：

- 修改 `views/project-messages-view.test.ts`

Red：

- 精确匹配 `projectId + directTarget` 的 handoff 直接并入会话列表，不重复 POST。
- 刷新、外部链接或 handoff 缺失时，才单航班 POST。
- 返回会话即使不在首屏 50 条中也可 upsert 并打开。
- query 只接受现有 opaque ID 格式；无效目标统一错误且移除 query。
- 项目切换、workspace 过期、组件卸载和用户手动选择会话后，旧结果不能覆盖当前页。
- directTarget POST 返回 CHAT:SEND 403 时，停止本次目标、移除 query 并刷新 context；若
  CHAT:VIEW 仍有效则保留消息页，不能沿用现有“所有 403 都清除消息查看权”的全局分支。
- 目标 404 统一显示“暂时无法打开该对话”、移除 query 且不清 workspace；401/session invalid
  才清 workspace、handoff、未读并返回项目大厅。
- 网络/5xx 保留可靠页面和授权状态，提供同目标重试，不推断撤权。
- 所有成功、错误和 finally 分支继续核对
  `projectId + sessionGeneration + directTarget + intentGeneration`。

Green：

- 复用现有 `controller.upsertConversation()` 和 `openConversation()`。
- 删除页面自有未读轮询，只消费 FE-1 的唯一未读 Store。
- 手动选择其他会话后清除 `directTarget`。
- 不在 URL 中放 conversation 数据或任何令牌。

目标提交：

`feat(collaboration): open direct messages from project contacts`

## 15. INT-1：统一构建与隔离候选

新增：

- `scripts/dev/check-collaboration-project-contacts-isolated.sh`
- `scripts/dev/check-collaboration-project-contacts-contract.sh`
- 候选证据报告 `handoff/main-agent/collaboration-project-contacts-candidate-<date>.md`

环境：

- 后端：`127.0.0.1:18184`
- MySQL 8.4：`127.0.0.1:13326`
- 数据库前缀：`delivery_platform_collab_contacts_`
- 数据库账号：本批专用、非 root、仅授权上述前缀 schema；负向验证其不能读取或写入正式 schema
- profile：`preprod`
- Viewer、BIM-LW、对象化写入及无关 Worker：关闭

门禁：

1. 在创建容器、执行 SQL 或启动 JAR 之前，同时确认 `18184/13326` 空闲；占用时打印
   PID/命令并立即退出，不内部杀进程或无限等待。
2. 强制 JDBC 只允许 `127.0.0.1:13326 + delivery_platform_collab_contacts_* + 本批受限账号`；
   禁止候选使用正式 `8080` 登录/API 或任何正式数据库凭据，缺少/不匹配环境变量时启动失败。
3. 候选状态文件权限固定 `0600`；cleanup 只停止状态文件中精确匹配的 PID、容器、schema 和账号，
   任一身份不匹配时停止并人工裁决。
4. fresh `V1→V77` 和 V77 数据副本启动通过；迁移目录相对基线零变化。
5. 本人、可聊天、无发送权、目标无查看权、外部、停用六种状态通过。
6. 伪造数字主键、跨项目 public ID、旧 workspace、撤权后发送全部失败关闭。
7. open/send/revoke 并发无死锁、无 5xx、无重复会话；拒绝时业务表零增长，允许既有 opaque
   REJECTED 安全审计。
8. 批量权限查询无 N+1。
9. DataHub URL、Logo、A2 导航、抽屉、键盘和窄屏真浏览器检查通过。
10. 日志和响应不包含 Cookie、workspace token、数据库主键或 public ID 生成细节。
11. 候选 PID、数据库、账号、容器和临时凭据在验收后精确清理。
12. 将 BASE-0 的正式指纹与验收后快照逐项比较；对合法 Worker/员工并发变化提供可归因说明，
    并证明候选身份未写入正式成员、会话、消息、未读、outbox 或审计。缺少前置快照即本门禁失败。

完整命令：

```bash
cd backend
./mvnw -pl delivery-app -am clean test
./mvnw -pl delivery-app -am package -DskipTests

cd ../packages/platform-contracts
corepack pnpm test
corepack pnpm typecheck
PLATFORM_OPENAPI_URL=http://127.0.0.1:18184/v3/api-docs \
  corepack pnpm generate
PLATFORM_OPENAPI_URL=http://127.0.0.1:18184/v3/api-docs \
  corepack pnpm check:generated

cd ../../collaboration-frontend
corepack pnpm test
corepack pnpm typecheck
VITE_DATAHUB_BASE_URL=https://datahub.zhuoyusmart.top corepack pnpm build
```

此外必须：

- 比较运行中候选 OpenAPI SHA、生成输入 SHA 和提交后生成文件，除预期成员目录字段外零意外 diff。
- 分别以缺失 URL、带 credentials/query/hash/子路径的 URL 执行生产构建负向测试，均必须失败。

## 16. QA-1 与交接

由未参与实现的测试代理执行：

- 服务端项目隔离、成员枚举、权限撤销和错误码黑盒测试。
- 真实 MySQL 锁顺序、连接池为 1、池大小等并发和事务回滚。
- 屏幕阅读器语义、键盘、焦点、对比度和减少动效。
- 桌面、平板、手机浏览器三档互斥布局。
- 生产构建敏感信息和假入口扫描。

只有以下条件全部成立，才标记 `GO_FOR_RELEASE_REVIEW / NOT_RELEASED`：

- P0=0、P1=0。
- 后端、契约和 Collaboration 全量门禁为绿。
- 隔离候选真实员工链路通过。
- 无 Flyway 变化。
- 正式环境 PID/JAR/Flyway/静态制品不变，且所有正式数据库并发变化均可归因、无候选身份写入。
- 回滚制品和正式发布步骤已由 main agent 复核。

## 17. 正式发布与回滚边界

本计划不授权正式发布。

若用户后续单独批准：

1. 先备份并冻结当时正式 JAR、Collaboration 静态目录、LaunchAgent 和 Nginx root。
2. 后端先灰度切换，只读验证健康、匿名 401、项目隔离、context、通讯录和消息历史。
   若确需发送 canary 消息，必须另行批准专用 canary 项目/账号、幂等标识和保留审计，
   禁止向真实员工项目写测试消息。
3. 再原子切换 Collaboration 静态站。
4. 不迁移数据库、不停止 DataHub、MinIO、NAS 或对象化队列。

回滚顺序：

1. 先恢复旧 Collaboration 静态目录。
2. 再恢复旧 JAR 和 LaunchAgent。
3. 不删除消息、会话或成员数据，不降 Flyway。
