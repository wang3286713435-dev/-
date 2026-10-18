# DataHub 统一角色与权限系统 V2 实施计划

日期：2026-08-01

状态：设计已确认，进入分批候选开发

设计基线：`108a8ee6`

权威平台：DataHub

## 1. 交付目标

在不扰动正式对象化 Worker、正式文件台账和正式对象存储的前提下，先关闭
“修改项目角色需要明确确认”的保存阻断，再把现有未完成的多角色升级收敛成
DataHub 权威授权系统。

实施顺序固定为：

1. `AUTH-RBAC-F0`：当前保存阻断修复；
2. `AUTH-RBAC-2A`：统一授权底座、部门继承和个人禁用；
3. `AUTH-RBAC-3`：DataHub 管理中心重做；
4. `AUTH-RBAC-4`：Collab 和微信小程序统一接入；
5. `AUTH-RBAC-REL`：统一候选与正式发布。

每批独立提交、独立验收。候选通过不代表正式发布。

## 2. 共享所有权与禁区

| 范围 | 唯一 owner |
| --- | --- |
| Flyway 与授权关系表 | main / DB owner |
| 系统角色、项目角色、禁用项和授权裁决 | `delivery-core` |
| DataHub 管理中心 | `frontend/src/modules/core/**` |
| Collab 权限适配 | `delivery-collaboration` |
| 移动权限适配 | `delivery-mobile` |
| OpenAPI / 共享 DTO | main / contract owner |

整个候选开发阶段禁止：

- 替换或重启正式 `8080`；
- 执行正式 Flyway；
- 修改正式 MySQL、MinIO、NAS、对象化队列或 BIM-LW 队列；
- 使用用户名 `admin` 猜测系统角色；
- 让 Collab 或小程序复制权限 SQL；
- 把前端隐藏按钮当作安全边界；
- 混入 `handoff/test-agent/**`、`.superpowers/**` 或其他并行现场。

## 3. AUTH-RBAC-F0：保存阻断修复

### 3.1 目标

不改数据库、不改变现有角色语义，只修复前后端确认契约错位，使当前员工项目
授权页面可以可靠保存。

### 3.2 Red 测试

新增前端纯逻辑测试，先证明以下行为当前失败：

- 保存请求必须包含 `confirmed: true`；
- 用户取消确认时不得调用写接口；
- 确认摘要准确显示新增、变更和移除的项目数量；
- 空授权保存也必须经过明确确认；
- 后端仍拒绝 `confirmed=false`，不能移除服务端门禁。

建议文件：

- `frontend/src/modules/core/utils/projectAuthorizationChange.ts`；
- `frontend/src/modules/core/utils/projectAuthorizationChange.test.ts`；
- 复用
  `backend/delivery-core/src/test/java/com/zhuoyu/delivery/core/user/application/EmployeeManagementMultiRoleApplicationServiceTest.java`。

### 3.3 实现

修改：

- `frontend/src/modules/core/api/types.ts`：为
  `EmployeeProjectRoleUpdatePayload` 增加必填 `confirmed: true`；
- `frontend/src/modules/core/pages/AdminEmployeesPage.vue`：保存前计算简短影响摘要，
  用户确认后才提交；取消不显示错误；
- `frontend/src/modules/core/api/employees.ts`：保持单一写入口，不在 API 层偷偷
  补默认值。

本批不把页面改成最终多角色 UI，避免把止血修复与大范围重做绑在一起。

### 3.4 验证与退出门禁

- 前端单元测试通过；
- 前端 typecheck 和 production build 通过；
- `EmployeeManagementMultiRoleApplicationServiceTest` 通过；
- `git diff --check` 通过；
- 普通保存、取消、清空全部项目三个浏览器路径通过；
- 正式环境指纹不变。

## 4. AUTH-RBAC-2A：统一授权底座

### 4.1 迁移

实施时重新扫描迁移目录。若最高版本仍是 V78，则领取：

- `V79__unified_authorization_inheritance_and_denials.sql`。

V79 只追加：

- `core_organization_unit_system_roles`；
- `core_user_permission_denials`；
- `core_user_project_denials`；
- 为并发确认所需的授权版本或授权变更台账字段；
- 必要唯一键、外键、状态约束和审计索引。

不得修改 V65、V66 或任何已执行迁移。部门继承只针对员工当前启用的直接
`organization_unit_id`，不自动扩散到组织树。

### 4.2 TDD 顺序

先写：

1. fresh 迁移契约测试；
2. V78 到新版本升级测试；
3. 部门管理角色直接成员继承测试；
4. 直接授予与部门继承并存测试；
5. 项目多角色权限并集测试；
6. 全局/项目功能禁用和项目禁用优先测试；
7. 最后一名 `SUPER_ADMIN` 保护测试；
8. 管理层不能修改自己或同级管理层测试；
9. 新项目动态进入管理层项目列表测试；
10. 账号停用、调岗、模板停用后的失效测试。

### 4.3 统一 Gateway

在 `delivery-core` 建立：

```text
AuthorizationGateway.authorize(
  userId,
  projectId?,
  permissionCode,
  requestedDataScope
)
```

返回至少包含：允许/拒绝、稳定原因码、有效数据范围、当前 `authVersion` 和来源
摘要。来源摘要只供受控管理接口使用，普通业务响应不返回内部角色明细。

计算顺序必须是：账号/项目有效性 → 系统角色与部门继承 → 项目角色并集 →
个人禁用 → 数据范围。具体文件、模型和消息的归属与生命周期仍由资源服务复核。

### 4.4 两步确认契约

新增预览和提交命令：

```text
POST /api/core/authorization-changes:preview
POST /api/core/authorization-changes:commit
```

预览只返回影响摘要和短时签名 `changeToken`。提交必须绑定操作者、目标、请求
摘要、授权版本和过期时间，并在一个事务中写入。并发变化返回
`409 CORE_AUTHORIZATION_VERSION_CONFLICT`。

### 4.5 失效机制

系统角色、部门继承、项目角色、模板权限和个人禁用变化后：

- 递增受影响用户 `authVersion`；
- 撤销 DataHub、Collab 和移动会话；
- 让绑定旧授权版本的文件、Viewer、下载和分享管理票据失效；
- 不撤销已经签发的公开匿名分享本体，但创建、暂停、撤销动作重新授权。

### 4.6 隔离验收

- MySQL 8.4 fresh 全迁移；
- V78 到新版本升级；
- `delivery-core`、`delivery-app` clean test/package；
- `18184 + 隔离数据库 + 受限账号` 动态验收；
- 正式 `8080`、正式库、MinIO 和 Worker 指纹前后不变；
- API 与日志敏感字段扫描通过。

## 5. AUTH-RBAC-3：DataHub 管理中心

### 5.1 员工授权

重做 `AdminEmployeesPage.vue`，拆分为可测试组件和 composable：

- 员工列表；
- 员工授权抽屉；
- 项目多角色矩阵；
- 个人功能禁用和项目禁用；
- 有效权限摘要；
- 变更预览确认。

项目角色使用多选，不再展示旧“只读、参与、管理”单选。管理层显示动态
“全项目系统授权”，人工项目角色放入兼容折叠区。

### 5.2 角色模板

- 默认五角色只读且可复制；
- 自定义模板按模块配置权限和数据范围；
- 有引用时禁止删除；
- 停用前展示影响人数和项目数；
- 页面展示业务名称，不展示权限代码墙。

### 5.3 部门与管理层

- 组织部门列表和管理部门标记；
- 只允许 `SUPER_ADMIN` 修改管理部门；
- 显示直接继承人数；
- 直接授予和部门继承来源分开展示；
- 管理层个人禁用仅允许 `SUPER_ADMIN` 编辑。

### 5.4 前端门禁

- 375、820、1440 三档视口无溢出；
- 键盘与焦点路径可用；
- 长项目名、长角色名不挤坏控件；
- 普通用户不显示入口且 API 返回 403；
- 加载、空状态、并发冲突和保存失败均有可恢复路径；
- 前端测试、typecheck、production build 通过。

## 6. AUTH-RBAC-4：Collab 与小程序统一接入

### 6.1 Collab

- 项目进入、团队、文件、BIM、消息、经营和分享统一调用
  `AuthorizationGateway`；
- `collab_roles/collab_member_roles` 仅保留为兼容读模型和协作分工；
- 本地角色不能扩大 DataHub 授权；
- 每次请求继续检查工作区锁定、实时成员和资源项目归属。

### 6.2 微信小程序

- 保持移动会话，不复用 Web Cookie；
- 项目列表、上传、文件、预览、下载、消息和后续 BIM 动作复用统一 Gateway；
- 不新增移动权限 Repository 或复制 SQL；
- 旧 `authVersion` 会话关闭式失效，并映射稳定移动错误码。

### 6.3 联合验收

- 同一账号在三端看到相同项目集合；
- 同一动作在三端得到一致授权结果；
- 多角色并集、个人禁用、调岗、撤权、模板停用即时生效；
- 跨项目 URL、opaque ID 和旧票据拒绝；
- DataHub、Collab、移动端全量回归通过。

## 7. AUTH-RBAC-REL：候选与发布

候选必须从干净 main 构建：

- 唯一统一后端 JAR；
- DataHub 静态包；
- Collab 静态包；
- 共享 OpenAPI/TypeScript 契约。

先在 `18184 + 隔离数据库` 完成 fresh、upgrade 和三端联合验收，再输出 GO/NO-GO。
正式发布前必须备份数据库、JAR、LaunchAgent 和两套静态包，验证一键回滚。

正式发布仍需用户单独批准。未经批准不得迁移正式数据库、切换 `8080` 或发布
任何静态包。

## 8. 提交顺序

建议保持以下窄提交：

1. `docs(auth): plan unified authorization v2 rollout`；
2. `fix(auth): complete project role confirmation flow`；
3. `feat(auth): add inheritance and personal denials`；
4. `feat(auth): centralize authorization decisions`；
5. `feat(frontend): rebuild employee authorization center`；
6. `feat(auth): reuse DataHub authorization across clients`；
7. `test(auth): verify unified three-client authorization`。

每次只暂存 owned 文件，不使用 `git add -A`。
