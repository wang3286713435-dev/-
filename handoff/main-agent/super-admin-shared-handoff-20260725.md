# SUPER_ADMIN 共享授权接线交接

日期：2026-07-25

## 结论

DataHub、Collab 和移动端现已共用持久化的 `SUPER_ADMIN` 权限事实，不再在运行期通过用户名 `admin` 猜测超级管理员。候选已在 `18184` 与隔离 MySQL 完成三端联调，正式 `8080`、正式数据库、正式对象存储和对象化 Worker 均未变更。

本批可以合入 `main` 作为共享后端候选，但不能据此发布正式环境。迁移 `V65` 前仍保留 `V62`–`V64` 给 M3Y/FM owner；这三个迁移未落地前，禁止向正式数据库推进 `V65`。

## 实现范围

- 新增持久化系统角色与用户系统角色关系。
- 项目授权增加 `MANUAL` 与 `SYSTEM_SUPER_ADMIN` 来源。
- 授予 `SUPER_ADMIN` 时自动覆盖全部现有有效项目。
- 新建或接入项目时，自动给全部有效 `SUPER_ADMIN` 建立系统来源项目授权。
- 撤销 `SUPER_ADMIN` 时只撤系统来源项目授权，保留人工项目授权。
- 最后一名有效超级管理员不可撤销；校验在事务内锁定角色分配，防止并发双撤权。
- 角色或人工项目授权变化后递增 `authVersion`，并撤销 DataHub、移动端与 Collab 旧会话及未完成模型上传会话。
- DataHub `CurrentUserResponse` 与移动端 `EmployeeProfileDto` 均返回 `systemRoleCodes`。
- 移动项目列表复用 DataHub 的项目访问结论；文件和上传动作仍逐次检查项目、成员、动作权限及资源归属。
- 原先依赖用户名判断超级管理员的对象化、对账、通知、项目生命周期等服务已改为持久化角色判断。

## 稳定契约

系统角色管理：

```text
PUT /api/core/users/{userId}/system-roles
request: { "superAdmin": true|false, "confirmed": true }
```

移动个人信息：

```text
GET /api/mobile/v1/me
EmployeeProfileDto.systemRoleCodes: string[]
```

系统角色错误码：

```text
CORE_SYSTEM_ROLE_MANAGE_FORBIDDEN
CORE_SYSTEM_ROLE_CONFIRMATION_REQUIRED
CORE_SYSTEM_ROLE_TARGET_INVALID
CORE_SUPER_ADMIN_LAST_ROLE_FORBIDDEN
CORE_AUTH_SESSION_EXPIRED
```

移动端稳定错误码：

```text
MOBILE_AUTH_SESSION_EXPIRED
MOBILE_AUTH_ACCOUNT_DISABLED
MOBILE_PROJECT_ACCESS_REVOKED
MOBILE_UPLOAD_PERMISSION_REVOKED
MOBILE_PROJECT_INACTIVE
```

## 隔离验收

```text
18184 + 隔离 MySQL：PASS=24 FAIL=0
统一后端全量测试：709 tests / 0 failures / 0 errors / 11 skipped
统一 JAR 构建：PASS
真实 MySQL fresh V1-V65：PASS
git diff --check：PASS
运行期用户名 SUPER_ADMIN 推断扫描：PASS
```

联调覆盖：

- 超级管理员看到全部现有项目。
- 普通员工只能看到人工授权项目。
- 新增超级管理员自动获得全部有效项目。
- 新项目自动对全部超级管理员可见。
- 撤销系统角色后，DataHub、移动端和 Collab 旧会话立即失效。
- 撤销系统角色后，人工项目授权仍保留。
- 普通员工不能管理员工或系统角色。
- API/OpenAPI 返回系统角色字段且不泄露存储定位或凭据。
- `18184`、隔离 schema 和受限账号均已清理。

## 正式环境零改动证据

隔离验收前后：

- 正式 `8080` 健康状态保持 `UP`。
- 正式 PID、运行 JAR 与 SHA-256 保持一致。
- 正式 Flyway 保持 `V58`。
- 正式 Autopilot 保持 `RUNNING`。
- 未修改正式数据库、MinIO、NAS 文件或对象化队列。

磁盘空间：

- 任务接手时 `/System/Volumes/Data` 约剩 1 GB。
- 清理仅涉及可再生成缓存、废弃隔离资源和临时产物。
- 当前可用空间约 101 GiB。
- 正式 JAR、数据库、MinIO/NAS 对象、Worker 状态、用户文件和未提交开发现场均保留。

## 小程序同步边界

小程序可在本批合入 `main` 后消费：

- `EmployeeProfileDto.systemRoleCodes`
- `GET /api/mobile/v1/me`
- 上述五个移动授权错误码
- DataHub 与移动端一致的项目列表结论

小程序候选 `fedbb88deaf8b5f72a615a93a441f34855b44d0f` 不在本批修改范围内。本批未修改 `miniapp/**`，也未提供正式 AppID、正式双域名配置或发布授权。

## 发布门禁

正式发布前仍必须：

1. 由 main owner 落地并验收 `V62`–`V64`，确认 `V65` 不冲突。
2. 用届时最新干净 `main` 重建统一 JAR。
3. 在隔离环境复跑 fresh migration、三端授权及对象化 Worker 回归。
4. 另行批准正式数据库迁移和 `8080` 切换。
