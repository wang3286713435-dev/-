# DataHub 统一角色与项目权限实施计划

日期：2026-07-26

状态：设计已确认，进入分批候选开发

权威平台：DataHub

## 1. 总体目标

在不改动正式 `8080`、正式数据库、正式对象存储和对象化 Worker 的前提下，
把现有“只读、参与、管理”三个粗角色升级为 DataHub 统一管理的可复用角色
模板，并支持同一员工在同一项目拥有多个角色。

本功能拆成四个独立、可回滚批次：

1. `AUTH-RBAC-1`：全局角色模板与旧角色兼容基线。
2. `AUTH-RBAC-2`：多角色分配、权限并集和统一授权裁决。
3. `AUTH-RBAC-3`：DataHub 管理中心的员工授权与模板管理界面。
4. `AUTH-RBAC-4`：Collab、小程序和 Agent 复用统一授权结论。

每批独立提交、独立隔离验收。候选通过不代表正式上线。

## 2. 迁移与所有权

- `V65` 已归属持久化 `SUPER_ADMIN` 基线，不得修改。
- 当前 main 未发现 `V66` 已分配或已存在，因此 `AUTH-RBAC-1` 独占：
  `V66__datahub_global_project_role_templates.sql`。
- `V66` 只允许在 fresh 隔离库和从 `V65` 升级的隔离库执行。
- 正式数据库仍停留在既有版本；本计划不执行正式 Flyway。

共享文件 owner：

| 范围 | 唯一 owner |
| --- | --- |
| `core_roles/core_role_permissions` 迁移 | main / Flyway owner |
| 角色模板领域、查询和命令接口 | `delivery-core` |
| 员工项目多角色分配 | `delivery-core` |
| DataHub 管理中心 | `frontend` management 模块 |
| Collab / mobile / Agent 适配 | 各消费端，但只能调用共享授权服务 |

## 3. AUTH-RBAC-1：模板与兼容基线

### 3.1 数据库

扩展现有 `core_roles`，不创建第二套角色权威表：

- `description`
- `role_type`：`SYSTEM_DEFAULT`、`CUSTOM`、`LEGACY`
- `status`：`ACTIVE`、`DISABLED`
- `protected`
- `sort_order`

扩展 `core_role_permissions`：

- `data_scope`：`SELF`、`UNIT`、`DISCIPLINE`、`SHARED`、`PROJECT`

新增兼容别名表，明确旧代码到新模板的稳定映射：

- `PROJECT_ADMIN -> PROJECT_OWNER`
- `DELIVERY_ENGINEER -> DELIVERY_MEMBER`
- `PROJECT_VIEWER -> OBSERVER`
- `DOCUMENT_CONTROLLER -> DELIVERY_MEMBER`

建立五个系统默认模板：

- `PROJECT_OWNER`
- `BIM_LEAD`
- `DELIVERY_MEMBER`
- `PARTICIPANT`
- `OBSERVER`

迁移不得删除、改写或软删除既有用户项目授权。新模板的初始权限复用既有
稳定权限目录；旧角色继续可用，直到 `AUTH-RBAC-2` 完成事务性授权迁移。

### 3.2 后端只读契约

新增 DataHub 权威只读接口：

```text
GET /api/core/project-role-templates
GET /api/core/project-role-templates/{roleCode}
GET /api/core/project-permissions
```

本批只读，不开放模板新增、编辑、停用或删除。所有接口只允许启用中的
`SUPER_ADMIN` 调用。

角色模板响应至少包含：代码、名称、描述、类型、状态、保护标记、排序、
逐项权限和当前分配数。响应不得包含 SQL、数据库原始行或任何存储定位。

### 3.3 测试顺序

1. 先写 V66 契约测试，验证列、约束、五模板、四别名和零删除语义。
2. 先写角色模板仓储/服务测试，再实现查询。
3. `delivery-core` 单元测试通过。
4. `delivery-app` 迁移契约测试通过。
5. fresh V1-V66 和 V65-V66 两条隔离 MySQL 迁移通过。
6. 后端 clean package 通过。
7. 正式 `8080`、Flyway、Worker PID/JAR 指纹前后不变。

退出门禁：P0/P1 为零，且既有员工授权记录数量与内容在隔离升级前后保持
不变。

## 4. AUTH-RBAC-2：多角色与统一裁决

### 4.1 多角色分配

将员工项目角色请求改为：

```json
{
  "assignments": [
    {
      "projectId": 503,
      "roleCodes": ["BIM_LEAD", "DELIVERY_MEMBER"]
    }
  ],
  "confirmed": true
}
```

- 允许同一项目多个不同角色。
- 拒绝同一项目重复角色代码。
- 只允许分配 `ACTIVE` 模板。
- 整个员工的人工项目角色事务性替换，全成或全败。
- 系统来源 `SUPER_ADMIN` 授权不被人工替换删除。

### 4.2 统一授权

建立共享授权服务，输入：

```text
userId + projectId + moduleCode + actionCode + requestedDataScope
```

有效权限为全部启用模板的权限并集。角色、权限或项目授权变化后递增
`auth_version/member_auth_version`，使旧会话和票据失效。

退出门禁：多角色并集、角色停用、撤权、项目隔离、最后一名超级管理员
保护和审计全部通过。

## 5. AUTH-RBAC-3：DataHub 管理中心

在现有管理中心内完成，不新增一级页面：

- 员工权限抽屉按项目多选角色。
- 显示系统角色、项目角色标签和简洁有效权限摘要。
- 新增“角色模板”标签页。
- 默认模板只读且可复制。
- 自定义模板可创建、编辑、停用；有引用时禁止删除。
- 保存前显示影响人数和项目数并二次确认。

不得用用户名判断超级管理员，不显示权限代码墙，不依赖前端隐藏作为安全
边界。

退出门禁：桌面与移动端可用，普通用户看不到管理入口且后端返回 403，
DataHub 现有员工管理和项目访问不回归。

## 6. AUTH-RBAC-4：多端统一消费

- Collab 停止独立创建全局角色模板。
- 小程序项目列表与上传/预览/下载使用 DataHub 同一授权结论。
- Agent 只通过服务端授权 Gateway 获取项目与动作权限。
- 旧 `collab_roles/collab_member_roles` 保留为兼容读模型，逐步停止写入。
- 三端每次资源操作仍复核项目归属、生命周期和对象可读性。

退出门禁：统一 JAR 在 `18184 + 隔离数据库` 同时通过 DataHub、Collab、
小程序和 Agent 权限回归。未经用户单独批准，不切正式环境。

## 7. 禁改与运行边界

整个 AUTH-RBAC 候选阶段禁止：

- 停止、重启或替换正式 `8080`。
- 暂停或修改正式对象化 Worker / Autopilot。
- 执行正式 Flyway。
- 修改正式 MySQL、MinIO、NAS 文件或对象化队列。
- 将对象存在性、文件生命周期或项目归属错误误判为“权限允许”。
- 混入测试 agent 报告、M3Y 热点改动或其他未跟踪现场。

候选验证只使用 `18184 + 隔离数据库 + 受限账号`；若需要对象存储，只能
使用一次性隔离对象存储。

## 8. 提交策略

建议提交顺序：

1. `docs(auth): plan unified role authorization rollout`
2. `feat(auth): add global project role template baseline`
3. `feat(auth): support multi-role project authorization`
4. `feat(frontend): manage reusable project role templates`
5. `feat(auth): reuse DataHub authorization across clients`

每次只暂存本批 owned 文件，不使用 `git add -A`。
