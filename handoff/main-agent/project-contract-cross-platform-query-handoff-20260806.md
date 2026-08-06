# PROJECT-CONTRACT-1A 跨平台合同查询交接

## 结论

`PROJECT-CONTRACT-1A` 候选开发与隔离验证完成，可供 DataHub、Collaboration 和 Mobile/小程序前端消费同一权威合同查询契约。

当前状态：`GO_FOR_FRONTEND_CONSUMPTION / NOT_RELEASED`。本批未替换正式 `8080`，未迁移正式数据库，未修改正式 MinIO、NAS 或 Autopilot。

## 权威边界

- DataHub 继续是项目合同与六阶段回款的唯一写入方。
- Collaboration 和 Mobile 只调用共享 `ProjectContractQueryGateway`，没有新建合同 Repository、SQL 或副本表。
- 三端每次请求均重新检查账号、项目授权、`PROJECT_CONTRACT:VIEW`、资源归属和项目状态。
- `PROJECT_CONTRACT:MANAGE` 只决定 `editable` 和 `availableActions`；个人权限禁用始终优先。
- 外部协同账号在当前 Web 身份/工作区边界直接关闭失败，不返回合同金额。
- 响应统一使用 `Cache-Control: private, no-store`，不包含 NAS 路径、bucket、object key、storage URI、SQL 或凭据。

## 统一路由

- `GET /api/data-steward/projects/{projectId}/contract-profile`
- `GET /api/collaboration/projects/{projectId}/contract-profile`
- `GET /api/mobile/v1/projects/{projectId}/contract-profile`

Mobile 查询不要求请求项目等于客户端全局 `currentProjectId`，但仍须对请求项目做实时权限和归属复核。

## 提交顺序

1. `f5e195c1` - 跨平台合同查询书面规格。
2. `32aa4b37` - 实施计划。
3. `b6d784aa` - 共享 Java DTO/Gateway/Routes、OpenAPI、TypeScript 生成契约。
4. `04f9773b` - DataHub 适配器、Collaboration/Mobile 查询服务与三端路由。

## 验证证据

- 后端聚焦测试：`22/22`。
- 后端 `clean package`：10 个模块成功，`1416 tests`，0 failures，0 errors，64 skipped。
- 共享契约：`51/51`，TypeScript typecheck 通过。
- DataHub 前端：`79/79`，production build 通过。
- Collaboration 前端：`354/354`，typecheck 与 production build 通过。
- `18184 + 一次性 MySQL 8.4`：fresh `V1→V85`，三端 HTTP 门禁 `PASS=29 FAIL=0`。
- 隔离门禁覆盖：同一资料逐字段一致、默认六阶段零写入、更新立即可见、项目管理员/超级管理员、普通成员/观察者/外部账号、跨项目、个人禁用、撤权、项目停用、OpenAPI 生成一致和敏感字段扫描。
- 候选资源已清理：`18184`、一次性 MySQL、schema、账号和临时凭据无残留。
- 正式 `8080`、Flyway、合同台账、合同审计与 Autopilot 前后指纹一致。

## 制品

- 统一候选 JAR SHA-256：`54586b3c1f18e00ce7859e9f3a739d6e5ef2bd0953e6ca535d805567f3faf241`
- 生成 TypeScript 合同 SHA-256：`eb8a371f69c2c4d4fc40efed59cb7e82e23231a0477e1a3ceb0bbcd16bc5e2fb`
- 隔离脚本：`scripts/dev/check-project-contract-cross-platform-query-isolated.sh`

## 发布边界

本批只完成共享查询契约和三端后端候选。Collaboration 和小程序可在后续前端批次直接消费这些字段，不需要再新建合同后端接口。正式发布仍需独立批准和发布前备份/回滚门禁。
