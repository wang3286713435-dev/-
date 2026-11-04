# DataHub / Collab 最简项目权限交接（2026-11-05）

## 生效规则

显式启用 `delivery.authorization.simple-project-membership=true`。默认保留旧模式，便于独立验收；最终交付必须由 main 在目标运行配置中启用并读回验证，不能把未启用的构建视作完成。

- 唯一后台管理身份为有效公司账号的 `SUPER_ADMIN`。普通员工有效身份返回 `EMPLOYEE`；旧 `COMPANY_MANAGEMENT` 不再产生系统权限或全项目权限。
- 普通员工必须存在活动项目成员关联；旧项目角色只证明加入关系，不决定权限大小。项目负责人信息字段不授予管理权。
- 成员可浏览、预览、下载、上传和整理项目文件；治理、项目创建/移除、成员管理和系统管理只授予管理员。未识别的能力不自动放行。
- Core 单条、批量、有效权限查询采用同一决策；Collab 有效权限从 Core 投影，不再叠加旧 Collab 自定义角色授予。
- 公司管理员可通过系统身份初始化/进入协同空间；旧普通 `PROJECT_OWNER` 不再成为协同团队管理员。
- 停用账号、失效项目/角色关联、移除成员和显式拒绝立即重新检查。旧协同/文件票据仍校验项目、账号与成员版本。simple 模式关闭历史归档成员的读取特例。
- 保留旧角色表、权限表与历史数据。已有显式拒绝保守生效；DataHub 与 Collab 的文件读/下载别名统一，Collab 预览直接受同一预览能力约束。

## 前端契约

- `GET /api/core/users/me`：`systemRoleCodes` 为 `["SUPER_ADMIN"]` 或 `["EMPLOYEE"]`。项目角色在 core 项目摘要、Collab 项目上下文/工作区响应中统一为 `SUPER_ADMIN` / `EMPLOYEE`。
- `GET /api/core/roles/project-assignable`：simple 模式只返回 `DELIVERY_MEMBER`（项目成员）。
- `PUT /api/core/users/{userId}/project-roles`：`{"assignments":[{"projectId":503}],"confirmed":true}`。服务端在 simple 模式固定保存 `DELIVERY_MEMBER`，无需选角色；这是全量项目加入列表，空数组代表移除该员工全部加入项目。
- 后端沿用授权变更锁、目标 `auth_version` 冲突检查、统一会话撤销。不要让前端隐藏菜单承担最终鉴权。
- `EmployeeDetail.directSystemRoleCodes` 和 `projectRoles` 中的历史角色记录仍保留；新 UI 使用有效身份和项目加入列表，不把历史记录渲染成可选的新身份。

## 实现边界

无数据库迁移、无生产数据修改、无 Docker/Worker/正式服务启动。未改 StorageService 或 Office 转换/AssetAccess 票据实现。旧 DataHub 文件票据只更换其权限判断来源。

收口点：core authorization / project access / system roles / employee memberships；Collab role projection、membership source、team guard、workspace read、portal/session display；旧 DataHub 文件权限、全局/项目文件查询和详情门禁；FieldUpload 与 NativePreview 遗留权限查询。

旧 DataHub BimAssetRepository 仍保留 SQL 候选查询及统计实现。普通员工列表/详情由中央权限进一步限制；无 projectId 的全局文件查询只允许管理员。已静态确认新项目入口经过 `upsertProjectAndGrantFrozenSuperAdmins` 产生系统管理员项目关联；正式导入仍需验证与既有 SQL 候选一致，不把 H2 授权测试视作旧统计 SQL 或真实文件链路已验收。

## 验证证据

耐久目录：`/Users/vc/.zhuoyu-delivery/acceptance/project-file-manager-20261102/simple-permissions-20261105/`。

- `verified.log`：209 项运行，208 通过，1 项原有环境条件测试跳过，0 失败/错误。包含 Core 63、文件 11、Native 1、Collab 134。
- `SimpleProjectPermissionsIntegrationTest`：6 项隔离 H2 数据库真实 SQL + Core 决策 + Collab 投影，覆盖移除成员、跨项目、管理员、旧公司管理层/旧项目所有者、外部账号、停用、归档、显式拒绝、预览下载一致性。
- `AssetFileAccessStreamHandoffTest`：旧票据在成员权限撤销或票据项目不符时，在读取存储前拒绝。
- `WorkspaceAccessServiceTest`：既有账号/成员版本撤权回归，并新增 simple 模式不能使用历史归档成员行绕过撤权。
- `legacy-read-gates.log`：追加 DataHub 旧文件列表/详情门禁回归，Core 5 项 + Data Steward 23 项全部通过，0 失败/错误。

以上均为隔离单元/H2 验证；未运行真实 MySQL、正式 HTTP、真实员工浏览器或 Office 实机验收。部署启用与真实员工项目内成功/项目外拒绝仍由 main 完成。

## 集成/零项目重置注意

保留公司账号、有效 SUPER_ADMIN 授予、Core 权限目录及 ACTIVE `DELIVERY_MEMBER` 角色模板；项目成员记录可随批准的项目重置清理。不要清空角色/能力种子，否则新项目导入后的员工加入将无法工作。

最终 main 必须启用上述配置，再完成：管理员新增空项目；员工加入前看不到、加入后能列树/预览下载上传、移除后旧票据失效；另一项目不能借 projectId/文件ID进入；管理员仍可创建/管理；普通员工不能直调治理/成员/清理接口。
