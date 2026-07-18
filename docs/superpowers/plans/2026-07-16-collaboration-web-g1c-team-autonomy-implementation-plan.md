# 卓羽项目协同 WEB-G1C 团队自治实施计划

更新时间：2026-07-16

状态：`IN_PROGRESS / USER_CONFIRMED`

依据规格：`docs/superpowers/specs/2026-07-16-collaboration-web-g1c-team-autonomy-design.md`

结构化任务图：`handoff/main-agent/卓羽项目协同WEB-G1C任务图.yaml`

## 1. 交付目标

本批完成项目团队自治，不提前开发计划、设计、公文、现场等后续业务：

- 项目管理平台授权的内部员工自动进入相应协同团队。
- 项目管理平台 `PROJECT_ADMIN` 与受保护的协同 `PROJECT_OWNER` 实时对齐。
- 项目负责人管理当前项目成员的可配置角色、项目单位和外部邀请。
- 自定义角色、项目单位和外部成员具备完整的创建、编辑、停用闭环。
- 所有变更写入项目审计；权限变化立即撤销旧工作区和 Viewer 会话。
- 四标签团队页在桌面和手机浏览器真实可用，前端只保留必要文案。

当前仓库已具备成员/角色/单位读取、部分成员角色服务、外部邀请后端和一次性链接，因此本批采用增量补齐，不重写 WEB-G1 安全底座。

## 2. 不可突破的边界

- 协同分支只修改 `backend/delivery-collaboration/**`、`collaboration-frontend/**` 和唯一命名的协同文档、测试脚本、报告。
- 不修改 `frontend/**`、`backend/delivery-core/**`、`backend/delivery-app/**`、现有 Flyway 文件或统一发布文件。
- 后端开发与联调只使用 `18081`；正式 `8080` 不替换、不重启、不占用。
- 使用独立 MySQL `13316`，数据库名必须匹配 `delivery_platform_collab_g1c_%`。
- `18081` 固定 `SPRING_FLYWAY_ENABLED=false`；本批不申请迁移、不新增 SQL 候选、不修改 V48。
- 项目管理平台与协同后端最终合包、`18184` 验证和正式发布由 main Agent 负责。
- 企业微信、小程序和 BIM 模型版本链继续延期。

## 3. 研发周期

| 范围 | 预计连续 AI 工时 | 说明 |
|---|---:|---|
| 基线、隔离环境与契约红测 | 1.5–2 小时 | 先建立禁止误连正式环境的门禁 |
| 后端同步、团队 API、审计与单测 | 8–13 小时 | 按 `BE-2 → BE-4 → BE-3 → BE-5` 串行，避免仓储与安全校验冲突 |
| 前端四标签、交互与测试 | 7–9 小时 | 与后端按冻结契约并行 |
| `18081` 接口、浏览器和安全联调 | 2.5–3.5 小时 | 前后端汇合后的关键路径 |
| 独立测试 Agent 黑盒验收 | 2–3 小时 | 不参与实现，不直接修代码 |
| main Agent `18184` 合包回归 | 3–4 小时 | 不属于协同 Agent 的开发操作 |

前后端并行后的预计关键路径：

- 协同开发并完成 `18081` 自测：约 **12–18 小时**。
- 加独立测试 Agent：约 **14–21 小时**。
- 再加 main Agent `18184` 统一合包：端到端约 **17–25 小时**。
- 正常可在 **2–3 个自然日**完成协同开发和独立验收；main Agent 合包时间单独计算。

该估算只针对 WEB-G1C，不代表整个协同 V1 已完成。

## 4. 任务依赖图

```mermaid
flowchart TD
  SPEC["SPEC-G1C<br/>设计规格已确认"] --> BASE["BASE-0<br/>基线与隔离环境门禁"]

  BASE --> BE1["BE-1<br/>项目锁、审计与会话失效"]
  BASE --> FE1["FE-1<br/>类型与 API 契约红测"]

  BE1 --> BE2["BE-2<br/>内部成员同步与负责人对齐"]
  BE2 --> BE4["BE-4<br/>实时安全校验与大厅读取"]
  BE4 --> BE3["BE-3<br/>成员、角色、单位生命周期"]
  BE3 --> BE5["BE-5<br/>外部邀请加固与团队控制器"]

  FE1 --> FE2["FE-2<br/>成员与单位标签"]
  FE1 --> FE3["FE-3<br/>角色与邀请标签"]
  FE2 --> FE4["FE-4<br/>团队页集成、响应式与无障碍"]
  FE3 --> FE4

  BE5 --> INT1["INT-1<br/>18081 API 与隔离安全联调"]
  FE4 --> INT1
  INT1 --> INT2["INT-2<br/>真实浏览器与两条用户链路"]
  INT2 --> QA["QA-1<br/>独立测试 Agent 黑盒验收"]
  QA --> HO["HO-1<br/>交给 main Agent 在 18184 合包"]
```

## 5. 执行方式

采用 Red → Green → Refactor：

1. 每个节点先补失败测试或契约断言。
2. 只实现让当前节点转绿的最小代码。
3. 当前节点测试通过后再重构和提交。
4. 每个提交只包含一个可回退的业务主题。
5. 跨节点汇合后运行完整后端、前端和黑盒回归。

长任务按三个 loop 运行：

- Loop A（4–6 小时）：BASE-0、BE-1、BE-2、FE-1。
- Loop B（4–7 小时）：后端按 BE-4、BE-3、BE-5 串行，前端 FE-2、FE-3、FE-4 可与后端并行。
- Loop C（3–5 小时）：INT-1、INT-2，持续修复到门禁通过。
- 完成后另开未参与开发的测试 Agent 执行 QA-1。

## 6. BASE-0：基线与隔离环境门禁

目标：在写业务代码前证明不会误伤正式环境。

步骤：

1. 记录分支、HEAD、工作区既有改动和允许修改路径。
2. 运行当前后端模块测试、前端测试、类型检查和构建，记录基线。
3. 启动独立 MySQL 容器：宿主端口 `13316`，库名 `delivery_platform_collab_g1c_<runId>`。
4. 从批准的只读快照导入 V48 后结构；清理旧 `collab_*_sessions`、测试邀请和测试外部账号。
5. 创建只对隔离库具有 DML 权限的应用账号，不授予 `CREATE/ALTER/DROP`。
6. 新增唯一测试脚本 `scripts/dev/check-collaboration-web-g1c-team.sh`，开头强制检查：
   - 后端端口必须是 `18081`
   - MySQL 端口必须是 `13316`
   - `SELECT DATABASE()` 必须匹配 `delivery_platform_collab_g1c_%`
   - Flyway 必须关闭
7. 只读记录正式 `8080` 的 PID、JAR 路径和 SHA-256。

基线命令：

```bash
cd /Users/vc/.codex/worktrees/a31f/数字化交付平台/backend
./mvnw -pl delivery-collaboration -am test
./mvnw -pl delivery-app -am package -DskipTests

cd /Users/vc/.codex/worktrees/a31f/数字化交付平台/collaboration-frontend
pnpm test
pnpm typecheck
pnpm build
```

`delivery-collaboration` 不是独立可启动 JAR，因此联调时构建 `delivery-app` 作为组装外壳。允许产生 Git 忽略的 `backend/delivery-app/target/**`，但 `backend/delivery-app/**` 和 `backend/delivery-core/**` 的源码 diff 必须为空。

验收：

- 当前基线测试通过；若已有失败，先记录并裁决，不把旧失败算成本批完成。
- 隔离库不满足端口或命名规则时脚本立即失败。
- `backend/delivery-app/**` 和 `backend/delivery-core/**` 源码无本批 diff，仅允许本地忽略的构建产物。
- 正式 `8080` 未发生任何状态变化。

## 7. BE-1：项目锁、审计与会话失效底座

生产文件：

- 修改 `project/repository/ProjectSpaceRepository.java`
- 修改 `project/repository/JdbcProjectSpaceRepository.java`
- 修改 `audit/ProjectAuditService.java`
- 修改 `audit/ProjectAuditRepository.java`
- 修改 `audit/JdbcProjectAuditRepository.java`
- 新增 `session/application/ProjectSessionInvalidationService.java`

测试文件：

- 修改 `project/repository/JdbcProjectSpaceRepositoryTest.java`
- 修改 `audit/ProjectAuditServiceTest.java`
- 修改 `audit/JdbcProjectAuditRepositoryTest.java`
- 新增 `session/application/ProjectSessionInvalidationServiceTest.java`

Red：

- 自动同步审计允许 `actor_user_id = NULL`。
- 审计记录必要的前后状态与变更原因，但不记录令牌和完整手机号。
- 团队写事务可以先对项目空间执行 `SELECT ... FOR UPDATE`。
- 一次成员权限变化同时撤销 Workspace 与 Viewer 会话。

Green：

- 实现项目级互斥锁、扩展审计载荷和统一会话失效服务。
- 后续同步和团队写操作只能复用这些能力，不各自实现失效逻辑。

目标提交：

`feat(collaboration): add project team transaction and invalidation foundation`

## 8. BE-2：内部成员同步与负责人对齐

生产文件：

- 新增 `project/application/CoreProjectRoleMapper.java`
- 新增 `membership/application/ProjectTeamReconciliationService.java`
- 修改 `project/application/ProjectSpaceInitializationService.java`
- 修改 `project/gateway/CoreProjectMembershipSource.java`
- 修改 `project/gateway/JdbcCoreProjectMembershipSource.java`
- 修改 `membership/repository/ProjectMembershipRepository.java`
- 修改 `membership/repository/JdbcProjectMembershipRepository.java`
- 修改 `membership/repository/ProjectRoleRepository.java`
- 修改 `membership/repository/JdbcProjectRoleRepository.java`

测试文件：

- 新增 `project/application/CoreProjectRoleMapperTest.java`
- 新增 `membership/application/ProjectTeamReconciliationServiceTest.java`
- 修改 `project/application/ProjectSpaceInitializationServiceTest.java`
- 修改 `project/gateway/JdbcCoreProjectMembershipSourceTest.java`
- 修改 `membership/repository/JdbcProjectMembershipRepositoryTest.java`
- 修改 `membership/repository/JdbcProjectRoleRepositoryTest.java`

Red：

- 任一具有项目管理平台项目访问权的内部员工可触发空间初始化。
- `PROJECT_ADMIN → PROJECT_OWNER`、`DELIVERY_ENGINEER → PARTICIPANT`、`PROJECT_VIEWER → OBSERVER`。
- 未知角色只映射观察者并写异常审计。
- 持续有效的成员保留项目内自定义角色，仅对齐受保护负责人角色。
- 撤权停用成员并撤销会话；恢复时清除旧高权限并恢复默认角色。
- 数据库中的 `PROJECT_OWNER` 不能脱离项目管理平台 `PROJECT_ADMIN` 存在。
- 真实 V48 表结构下，系统自动角色分配不违反 `collab_member_roles.assigned_by NOT NULL`。

Green：

- 明确实现首次创建、保持有效、撤权停用、恢复重置四种状态。
- 不继续使用只能插入、不能恢复的单一 `INSERT IGNORE` 流程。
- 自动角色分配的技术字段 `assigned_by` 使用项目空间的 `initialized_by`；审计仍使用 `actor_user_id = NULL`，`details_json` 标记 `source=SYSTEM_RECONCILIATION`。
- 用真实 V48 Repository 测试覆盖自动分配、撤权和恢复。

目标提交：

`feat(collaboration): reconcile internal project team membership`

## 9. BE-3：成员、角色和单位生命周期

执行前置：BE-4 已完成，所有生命周期写操作复用实时 `ProjectTeamWriteGuard`。

生产文件：

- 新增 `membership/domain/ProjectUnit.java`
- 新增 `membership/repository/ProjectUnitRepository.java`
- 新增 `membership/repository/JdbcProjectUnitRepository.java`
- 修改 `membership/application/ProjectTeamManagementService.java`
- 修改成员与角色仓储

测试文件：

- 新增 `membership/repository/JdbcProjectUnitRepositoryTest.java`
- 修改 `membership/application/ProjectTeamManagementServiceTest.java`
- 修改成员与角色仓储测试

Red：

- 修改成员单位后增加 `authVersion` 并撤销会话。
- 替换可配置角色时请求不得包含 `PROJECT_OWNER`；服务端自动保留受保护负责人角色。
- 内部员工不能在协同端停用；外部员工可以停用。
- 系统角色不能编辑或停用。
- 自定义角色自动生成编码，不允许 `TEAM:MANAGE`，编辑和停用写审计。
- 使用中的角色或单位不能停用。
- 有外部成员或有效邀请使用的角色不能被编辑为越界范围。
- 单位类型只接受 `OWNER` / `CONSULTING` / `DESIGN` / `SUPERVISION` / `CONSTRUCTION` / `OTHER`，分别对应建设、咨询、设计、监理、施工、其他。

Green：

- 完成成员单位、角色分配、外部成员停用。
- 完成自定义角色和项目单位创建、编辑、停用。
- 角色权限变化后使全部关联成员旧会话失效。

目标提交：

`feat(collaboration): complete project team lifecycle`

## 10. BE-4：实时安全校验与大厅读取

生产文件：

- 新增 `membership/application/ProjectTeamWriteGuard.java`
- 修改 `application/CollaborationApplicationService.java`
- 修改 `portal/CollaborationPortalService.java`
- 修改 `portal/JdbcCollaborationPortalRepository.java`
- 修改 `portal/PortalDtos.java`

测试文件：

- 新增 `membership/application/ProjectTeamWriteGuardTest.java`
- 修改 `application/CollaborationApplicationServiceTest.java`
- 修改 Portal Controller、Service、Repository 测试

Red：

- 团队写操作必须同时满足当前项目管理平台 `PROJECT_ADMIN`、有效成员、`PROJECT_OWNER`、`TEAM:MANAGE`。
- 工作区或 Viewer 发现负责人身份漂移时立即对齐成员、增加 `authVersion`、撤销会话并返回 `COLLAB_SESSION_STALE`。
- 内部账号大厅以项目管理平台授权项目为准；外部账号仍只看已激活邀请项目。
- 团队页读取前完成当前项目完整同步。
- 成员响应包含 `authVersion`；角色响应包含说明、类型和状态。

Green：

- 不再用角色名称作为前端管理权猜测依据。
- 跨项目成员、角色、单位继续按不存在处理。

目标提交：

`feat(collaboration): enforce live project owner authority`

## 11. BE-5：外部邀请加固与团队控制器

生产文件：

- 新增 `membership/controller/ProjectTeamController.java`
- 新增 `membership/controller/ProjectTeamDtos.java`
- 修改 `webinvitation/WebInvitationApplicationService.java`
- 修改 WebInvitation Repository 与 Controller

测试文件：

- 新增 `membership/controller/ProjectTeamControllerTest.java`
- 修改 WebInvitation Application、Repository、Controller 测试

冻结接口：

- `PATCH /api/collaboration/projects/{projectId}/members/{memberId}`
- `PUT /api/collaboration/projects/{projectId}/members/{memberId}/roles`
- `POST /api/collaboration/projects/{projectId}/members/{memberId}:disable`
- `POST /api/collaboration/projects/{projectId}/roles`
- `PATCH /api/collaboration/projects/{projectId}/roles/{roleId}`
- `POST /api/collaboration/projects/{projectId}/roles/{roleId}:disable`
- `POST /api/collaboration/projects/{projectId}/units`
- `PATCH /api/collaboration/projects/{projectId}/units/{unitId}`
- `POST /api/collaboration/projects/{projectId}/units/{unitId}:disable`

邀请加固：

- 创建、列表和撤销复用实时团队写校验。
- 创建、撤销和激活都先锁定项目空间，再处理邀请，与角色/单位编辑使用同一项目锁顺序。
- 激活先只读解析邀请所属 `projectId`，执行 `collab_project_spaces ... FOR UPDATE`，再锁定邀请并重新校验状态、有效期、角色、单位和外部权限范围。
- 有效邀请视为角色和单位占用。
- 邀请明文仍只在创建响应中返回一次。
- 增加“角色/单位编辑与邀请激活并发时只有一个合法结果”的仓储集成测试。

目标提交：

`feat(collaboration): expose secured project team APIs`

## 12. FE-1：类型、请求与错误契约

文件：

- 修改 `collaboration-frontend/src/types/collaboration.ts`
- 修改 `src/api/client.ts` 与测试，支持 `PUT`
- 修改 `src/api/team.ts` 与测试，替换旧草案路径
- 修改 `src/api/collaboration.ts` 与测试
- 修改 `src/lib/session.ts` 与测试
- 修改 `src/lib/project-roles.ts` 与测试

Red：

- 成员具有 `authVersion`。
- 角色具有说明、类型和状态。
- 成员、角色、单位和邀请接口严格匹配冻结路径。
- `COLLAB_SESSION_STALE` 清理当前标签页会话并返回项目大厅。
- 错误提示与可见文案统一使用“项目管理平台”。
- 管理按钮只依据服务器 `TEAM:MANAGE`，不根据角色名称猜测。

目标提交：

`feat(collaboration-web): freeze G1C team API contracts`

## 13. FE-2：成员与单位标签

文件：

- 新增 `src/components/team/TeamTabs.vue`
- 新增 `src/components/team/TeamMembersPanel.vue`
- 新增 `src/components/team/TeamUnitsPanel.vue`

本节只实现可独立测试的组件，不修改 `ProjectTeamView.vue`；页面接线统一由 FE-4 完成。

成员：

- 只显示姓名、内部/外部、单位、角色和状态。
- “调整单位”和“调整角色”分开提交，避免角色变化使旧会话失效后继续提交第二项。
- 内部员工不显示停用；外部员工填写简短原因后停用。
- `PROJECT_OWNER` 不出现在可配置角色选项。

单位：

- 新建、编辑、停用。
- 用户只填写名称和类型，不显示内部编码。
- 使用中的单位显示简短错误，不展示底层约束说明。

目标提交：

`feat(collaboration-web): add member and unit management`

## 14. FE-3：角色与外部邀请标签

文件：

- 新增 `src/components/team/TeamRolesPanel.vue`
- 新增 `src/components/team/TeamInvitationsPanel.vue`
- 新增 `src/lib/team-catalog.ts` 与测试

角色：

- 系统角色只读；自定义角色可创建、编辑和停用。
- 权限表单显示中文模块、动作和范围，不显示服务端代码。
- 隐藏 `TEAM:MANAGE` 和尚未具备业务归属的 `DISCIPLINE`。
- 编辑和停用要求一行简短原因。

邀请：

- 仅有 `TEAM:MANAGE` 的负责人加载和看到邀请管理。
- 列表显示人员、角色、单位、状态和到期时间。
- 只有未激活、未撤销、未过期邀请可撤销。
- 明文激活链接只在创建成功弹窗显示一次，关闭即清除。

目标提交：

`feat(collaboration-web): add role and invitation management`

## 15. FE-4：页面集成、响应式和无障碍

文件：

- 修改 `src/views/ProjectTeamView.vue`
- 新增 `src/styles/team.css`
- 修改 `src/main.ts`
- 新增团队组件、响应式和运行边界测试
- 修改 `vite.config.ts`，开发代理默认指向 `18081`，开发端口固定为 `15174` 并开启 `strictPort`
- 修改协同前端 `README.md` 和所有现存可见“数据中台”文案

要求：

- 四标签使用 `tablist/tab/tabpanel`，支持方向键、Home、End。
- 桌面 `1440/1024` 使用列表，`390` 使用卡片。
- 控件高度至少 44px；弹窗支持 Esc、首字段聚焦和关闭后焦点返回。
- 表单错误有 `aria-describedby` 和 `role="alert"`。
- 不新增前端测试框架依赖。
- 页面不显示同步机制、权限算法或长篇架构说明。

前端验收：

```bash
cd /Users/vc/.codex/worktrees/a31f/数字化交付平台/collaboration-frontend
pnpm test
pnpm typecheck
pnpm build
rg -n '数据中台|127\.0\.0\.1:8080' src README.md vite.config.ts
git diff --check
```

目标提交：

`feat(collaboration-web): finish responsive team workspace`

## 16. INT-1：18081 API 与隔离安全联调

运行：

- 后端：`http://127.0.0.1:18081`
- 前端：`http://127.0.0.1:15174`
- MySQL：`127.0.0.1:13316`
- 数据库：`delivery_platform_collab_g1c_<runId>`

启动前：

- 记录正式 `8080` PID、JAR 和 SHA。
- 确认 `18081` 空闲，JDBC 只指向 `13316`。
- 确认 Flyway 关闭，V48 结构已存在。
- 检查 Git 改动未进入禁止路径。

可执行构建与启动命令：

```bash
cd /Users/vc/.codex/worktrees/a31f/数字化交付平台/backend
./mvnw -pl delivery-collaboration -am test
./mvnw -pl delivery-app -am package -DskipTests

SERVER_PORT=18081 \
DELIVERY_DB_URL='jdbc:mysql://127.0.0.1:13316/delivery_platform_collab_g1c_<runId>?useSSL=false&serverTimezone=UTC' \
DELIVERY_DB_USERNAME='<isolated-user>' \
DELIVERY_DB_PASSWORD='<isolated-password>' \
SPRING_FLYWAY_ENABLED=false \
java -jar delivery-app/target/delivery-app-1.0.0-SNAPSHOT.jar

cd /Users/vc/.codex/worktrees/a31f/数字化交付平台/collaboration-frontend
VITE_API_PROXY_TARGET=http://127.0.0.1:18081 pnpm dev -- --host 127.0.0.1 --port 15174 --strictPort
```

必测 API：

- 内部员工新增权限、自动加入、撤权、恢复。
- 项目负责人升降级与受保护角色对齐。
- 成员单位、角色、外部成员停用。
- 角色、单位完整生命周期。
- 邀请列表、创建、撤销和激活状态校验。
- 甲项目会话猜乙项目成员、角色、单位、邀请 ID。
- 普通参与人、观察者和外部成员的所有团队写操作被拒绝。
- 匿名访问旧 `/Tools` 模型输出路径和旧 adapter 模型路径被拒绝。
- 伪造 Viewer ticket、handle 或 Cookie 被拒绝。
- 甲项目 Viewer 票据不能读取乙项目模型。
- 角色或成员变化后旧 Workspace、Viewer 失效；退出登录后两类会话也同时失效。

运行门禁：

- `/actuator/health` 连续五次 `UP`。
- 前端必须稳定监听 `15174`；端口被占用时立即失败，不允许自动漂移。
- 验收期间 `18081` PID 不变化、无未分类 `ERROR`。
- 正式 `8080` PID、JAR 和 SHA 前后不变。

## 17. INT-2：真实浏览器与两条用户链路

内部员工链：

1. 在隔离项目管理平台给测试员工增加项目 503 的 `DELIVERY_ENGINEER`。调用全量替换项目角色接口前必须先读取并保留该员工其他项目分配，不能为测试误清空无关权限。
2. 员工登录协同，大厅出现项目并自动成为参与人。
3. 负责人分配自定义角色，刷新后不被普通同步覆盖。
4. 项目管理平台撤权，旧工作区与 Viewer 立即失败。
5. 恢复为 `PROJECT_VIEWER`，重新进入只获得观察者。
6. 再验证 `PROJECT_ADMIN` 升降级。

外部邀请链：

1. 负责人创建单位和受限角色，创建邀请。
2. 无痕浏览器使用真实外部访客手机号预览、激活和登录。
3. 外部访客只看到项目 503，进入项目 504 和团队写操作均被拒绝。
4. 负责人停用外部成员，旧工作区与 Viewer 立即失败。
5. 另建邀请并在激活前撤销，旧链接不能激活。

浏览器：

- `1440 / 1024 / 390` 三档截图。
- Console 无新增错误。
- 键盘完成标签切换、弹窗打开/关闭、表单提交和危险操作确认。
- 内部成员无停用按钮，系统角色无编辑按钮。

QA 候选清单：

- INT-2 完成后生成 `handoff/test-agent/卓羽项目协同WEB-G1C-QA候选清单-20260716.yaml`。
- 固定记录 Git commit SHA、JAR SHA-256、`18081` PID、前端构建 SHA-256、隔离库名、测试样例 `projectId=503/504`、`readyModelJobId=32`。
- 同时记录正式 `8080` 的基线 PID、JAR 路径和 SHA-256。
- 清单生成后不再重建或替换候选包；若必须修复，回到 INT-1/INT-2 并重新生成清单。

## 18. QA-1：独立测试 Agent

测试 Agent：

- 不修改源码、不修复缺陷、不覆盖 `handoff/test-agent/latest-report.md`。
- 使用 `18081 / 15174 / 13316` 真实黑盒环境。
- 开测前核对 QA 候选清单中的 commit、JAR、PID、前端构建、数据库和 fixture；任一不一致即判 `BLOCKED`。
- 后端、前端自动化、专项脚本、两条真实链路和浏览器全部执行。
- 重复 INT-1 全部安全矩阵：旧 `/Tools`/旧 adapter 匿名路径、伪造 Viewer、跨项目 Viewer、logout 会话失效、普通成员/观察者/外部成员写操作拒绝。
- P0/P1 必须为 0 才能判 PASS。
- 浏览器工具不可用时判 BLOCKED，不能用静态构建代替。

报告：

`handoff/test-agent/卓羽项目协同WEB-G1C独立验收-20260716.md`

## 19. HO-1：交给 main Agent

交付：

1. 分支名、基线 SHA、实施提交 SHA 和提交顺序。
2. 修改文件清单及禁止路径零改动证明。
3. 后端 JAR、前端构建产物 SHA。
4. API、请求响应、固定错误码和配置键清单。
5. `18081` 隔离数据库、接口、浏览器和安全报告。
6. 自动化命令、用例数和结果。
7. 审计动作与脱敏证据。
8. 明确声明：不申请 Flyway、不新增 SQL 候选、不修改 V48。
9. 项目管理平台与协同端双端回归清单。

main Agent：

- 合入 main 后构建唯一统一 JAR。
- 只先部署到 `18184` 和另一套隔离数据库，不复用 `18081` 的隔离库。
- `18184` 显式启用 Flyway，不得沿用 `SPRING_FLYWAY_ENABLED=false`；分别完成空库 fresh migrate 和已有快照库 snapshot validate。
- 同时回归项目管理平台账号/项目权限、文件票据、模型票据和本批 G1C。
- 在 HTTPS 候选入口复核 Viewer Cookie。
- 双端 P0/P1 为 0 后才能提出正式 `8080` 切换。

## 20. 完成定义

只有以下全部满足，WEB-G1C 才能报告完成：

1. 内部员工同步、负责人对齐、团队写链和外部邀请均为真实实现。
2. 甲乙项目 ID、URL、Viewer、成员、角色、单位和邀请均不能串项目。
3. 权限变化后旧 Workspace 和 Viewer 立即失效。
4. 四标签在桌面和手机真实浏览器可操作。
5. 后端、前端、专项脚本和独立测试 Agent 全部通过。
6. 正式 `8080` 和共享正式数据库完全未被协同 Agent 触碰。
7. 已形成 main Agent 可直接使用的 `18184` 合包交接物。
