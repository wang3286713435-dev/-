# 项目合同额跨平台统一查询实施计划

日期：2026-08-06

批次：`PROJECT-CONTRACT-1A`

状态：书面规格已确认，实施计划待确认；尚未修改产品代码或发布

设计基线：`f5e195c1fcf45d4b567da6ddfdce2b8f35de8091`

设计文档：`docs/superpowers/specs/2026-08-06-project-contract-cross-platform-query-design.md`

父能力提交：`c53fff3cf014b2308fdc039b76b16c711c7efd1f`

## 1. 交付目标

本批把 DataHub 已实现的合同额只读能力冻结为三端共享后端契约：

1. DataHub、Collaboration 和移动端读取同一份合同与六阶段快照；
2. 三端分别使用自己的会话，业务权限统一由 `AuthorizationGateway` 判断；
3. 共享 Java DTO、OpenAPI、生成 TypeScript 类型和路径生成器；
4. Collaboration 与移动端预先具备稳定 GET 路由，后续只开发前端即可展示；
5. 不复制 SQL、Repository、合同台账或金额计算；
6. 不增加 Collaboration 或移动端合同写接口。

本批不修改 Flyway，不发布 V85，不切换正式 `8080`，不修改正式数据库、MinIO、NAS、对象化 Worker 或 BIM-LW 队列。

## 2. 基线、所有权与禁区

开始实施时必须重新核对最新 main、工作区和并行任务。当前已知无关现场：

- `handoff/test-agent/current-prompt.md`；
- `handoff/test-agent/latest-report.md`；
- `.superpowers/`；
- `scripts/dev/check-project-contract-receivables-isolated 2.sh` 旧副本。

这些文件不得清理、覆盖或纳入提交，不使用 `git add -A`。

| 范围 | 唯一 owner |
| --- | --- |
| Java 共享 DTO/Gateway | `delivery-shared` |
| 合同 SQL、计算和历史兼容 | `delivery-data-steward` |
| DataHub Web 会话入口 | `delivery-data-steward` |
| Collaboration 工作区入口 | `delivery-collaboration` |
| 移动会话入口 | `delivery-mobile` |
| OpenAPI 组装 | `delivery-app` |
| TypeScript 生成契约 | `packages/platform-contracts` |
| 三端隔离门禁与发布裁决 | main owner |

严格禁区：

- 不在 Collaboration 或移动模块新增 JDBC 合同查询；
- 不让 Collaboration 本地角色投影替代 `PROJECT_CONTRACT:VIEW`；
- 不让移动端依赖用户名、菜单或客户端 `currentProjectId` 判断权限；
- 不新增合同镜像表、缓存表或同步任务；
- 不手写与 OpenAPI 生成类型并行的 TypeScript DTO；
- 不向普通成员、观察者或外部成员暴露金额、备注或项目存在性；
- 不执行正式 Flyway、正式写入或静态站发布。

## 3. 依赖与提交顺序

```mermaid
flowchart LR
  P0["PLAN-0<br/>计划确认"] --> C0["PCON-X-CONTRACT<br/>共享契约"]
  C0 --> D0["PCON-X-DATAHUB<br/>权威查询适配"]
  D0 --> C1["PCON-X-COLLAB<br/>工作区门面"]
  D0 --> M1["PCON-X-MOBILE<br/>移动门面"]
  C1 --> G0["PCON-X-GATE<br/>三端隔离验收"]
  M1 --> G0
  G0 --> R0["PCON-X-REL<br/>发布裁决"]
```

固定提交顺序：

1. `PROJECT-CONTRACT-CONTRACT`：共享 Java/OpenAPI/TypeScript 契约；
2. `PROJECT-CONTRACT-CONSUMERS`：DataHub 权威适配与 Collaboration/移动只读入口；
3. `PROJECT-CONTRACT-GATE`：18184 三端隔离门禁和交接文档。

第二笔必须基于第一笔；第三笔必须基于前两笔。禁止把未完成实现塞入契约提交。

## 4. PCON-X-CONTRACT：共享契约

### 4.1 TDD 起点

先新增失败测试：

- `ProjectContractQueryContractTest`：Java DTO 字段、契约版本、枚举和 nullability；
- `PlatformContractOpenApiConfigurationTest`：三条 GET 路由和 schema；
- `packages/platform-contracts/test/project-contract-query-contract.test.ts`：生成类型、operationId 和路径编码；
- 生成一致性检查：工作区生成文件与 OpenAPI 不一致时失败。

测试必须先证明当前状态缺少 Collaboration/移动路由、共享 DTO 和生成 TypeScript 契约。

### 4.2 Java 共享 DTO

新增：

- `backend/delivery-shared/src/main/java/com/zhuoyu/delivery/shared/contract/project/ProjectContractQueryDtos.java`；
- `backend/delivery-shared/src/main/java/com/zhuoyu/delivery/shared/contract/project/ProjectContractQueryGateway.java`。

共享 DTO 只包含读取响应：

- `ProjectContractProfile`；
- `ProjectContractStage`；
- `ProjectContractLegacySummary`。

共享 Gateway 只按 `projectId` 读取权威快照，不接收用户、令牌或角色。鉴权由各端门面在调用前完成，Gateway 不把安全上下文与 SQL 混在一起。

`ProjectContractProfile` 必须包含 `contractVersion=PROJECT_CONTRACT_QUERY_V1`。比例、金额和历史摘要按设计文档精确标记 nullable，修复现有前端类型把默认阶段 `null` 误写为必填 number 的问题。

### 4.3 OpenAPI 与 TypeScript

修改：

- `backend/delivery-app/src/main/java/com/zhuoyu/delivery/PlatformContractOpenApiConfiguration.java`；
- 对应 OpenAPI 测试；
- `packages/platform-contracts/scripts/openapi-generator.ts`；
- `packages/platform-contracts/src/paths.ts`；
- 生成目录与导出入口。

冻结 operationId：

- `getDataHubProjectContractProfile`；
- `getCollaborationProjectContractProfile`；
- `getMobileProjectContractProfile`。

冻结路径生成器：

- `dataHubProjectContractPath(projectId)`；
- `collaborationProjectContractPath(projectId)`；
- `mobileProjectContractPath(projectId)`。

三条路由 200 响应必须引用同一个 schema，不能复制三份近似 schema。

### 4.4 契约退出门禁

- Java 聚焦测试通过；
- OpenAPI 路由与 schema 通过；
- TypeScript 生成器、契约测试和 typecheck 通过；
- `git diff --check` 通过；
- 该提交不包含 Controller、SQL、Flyway 或前端页面。

## 5. PCON-X-DATAHUB：权威查询适配

### 5.1 重构边界

将现有 DataHub GET 响应构造抽到固定的 Data Steward-owned Gateway adapter：

`backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/project/contract/query/DataStewardProjectContractQueryGateway.java`

它复用现有：

- `ProjectContractRepository`；
- `ProjectContractCalculator`；
- 六阶段默认名称；
- 历史 `legacySummary` 规则。

不得在 adapter 新写第二组相同 SQL。需要的读取方法继续由现有 `ProjectContractRepository` 唯一持有。

### 5.2 DataHub 服务接线

现有 `ProjectContractApplicationService.getContract`：

1. 复核 DataHub 当前账号、项目和 `PROJECT_CONTRACT:VIEW`；
2. 调用共享 Gateway；
3. 根据 `PROJECT_CONTRACT:MANAGE` 填充 `editable/availableActions`；
4. 返回共享 DTO。

更新接口继续使用 Data Steward request DTO 和同一事务。更新成功或 409 最新值均通过共享 Gateway 重新投影，确保 GET、PUT 成功响应和版本冲突响应字段一致。

### 5.3 DataHub 测试

扩展现有合同测试：

- 未保存六阶段的 nullability；
- 已保存六阶段金额；
- `contractVersion`；
- GET/PUT/409 使用同一响应 schema；
- 无查看权限时响应不含合同字段；
- Gateway 返回项目 ID 不一致时关闭失败；
- 原有 11 项合同聚焦测试不回归。

## 6. PCON-X-COLLAB：Collaboration 安全门面

### 6.1 新增代码

在 `delivery-collaboration` 新增聚焦包：

- `projectcontract/CollaborationProjectContractQueryService.java`；
- `projectcontract/CollaborationProjectContractController.java`；
- 对应 service/controller tests。

Controller 复用 Collaboration 现有工作区会话头和 `Cache-Control: private, no-store`。

### 6.2 请求流程

`GET /api/collaboration/projects/{projectId}/contract-profile`：

1. `WorkspaceAccessService.requireProjectAccess(projectId, workspaceToken)`；
2. 要求成员类型为内部公司成员；
3. 取得实时 `userId/projectId`；
4. `AuthorizationGateway.requireAllowed(userId, projectId, "PROJECT_CONTRACT:VIEW", "PROJECT")`；
5. 调用共享 Gateway；
6. 核对返回 `projectId`；
7. 使用同一 Gateway/AuthorizationGateway 计算 `editable`，但不提供本地写路由。

外部成员、本地角色误授权、跨项目 token、撤权、成员版本变化、项目停用和账号停用全部关闭失败。

### 6.3 Collaboration 测试

- 正确内部项目负责人读取成功；
- `PROJECT_CONTRACT:VIEW` 个人禁用后 403；
- 普通成员和观察者 403；
- 外部成员 403；
- 工作区项目 A 查询项目 B 拒绝；
- 账号、成员或项目失效后旧会话拒绝；
- 返回快照归属错配拒绝；
- 200 响应 `no-store`；
- 无错误日志包含金额、备注或令牌。

## 7. PCON-X-MOBILE：移动安全门面

### 7.1 新增代码

在 `delivery-mobile` 新增聚焦包：

- `projectcontract/MobileProjectContractQueryService.java`；
- `projectcontract/MobileProjectContractController.java`；
- 对应 service/controller tests。

复用：

- `MobilePrincipalAccessor`；
- `ProjectAccessApplicationService`；
- `AuthorizationGateway`；
- 共享 `ProjectContractQueryGateway`。

禁止新增 Mobile Repository 或合同 SQL。

### 7.2 请求流程

`GET /api/mobile/v1/projects/{projectId}/contract-profile`：

1. `MobilePrincipalAccessor.requireCurrent()` 复核移动会话、账号 ACTIVE、公司账号类型和 authVersion；
2. `ProjectAccessApplicationService.requireAccessibleProject(userId, projectId)`；
3. `AuthorizationGateway.requireAllowed(userId, projectId, "PROJECT_CONTRACT:VIEW", "PROJECT")`；
4. 调用共享 Gateway；
5. 核对返回 `projectId`；
6. 返回 `private, no-store` 响应。

路由不要求请求项目必须等于客户端全局 `currentProjectId`，但请求项目必须是用户当前仍有权访问且具备合同查看权限的项目。

### 7.3 移动测试

- 有权限员工读取成功；
- 另一个已授权项目可按明确 projectId 查询；
- 无 DataHub 项目授权拒绝；
- 有项目授权但无合同查看权拒绝；
- 普通成员、观察者拒绝；
- 账号停用、authVersion 变化、项目停用和撤权拒绝；
- 匿名 401；
- 返回快照归属错配拒绝；
- 200 响应 `no-store`；
- 不接受 Web workspace token 代替移动会话。

## 8. PCON-X-GATE：18184 三端隔离验收

新增专项脚本：

`scripts/dev/check-project-contract-cross-platform-query-isolated.sh`

### 8.1 环境

- clean build 统一 JAR；
- 端口 `18184`；
- 一次性 MySQL 8.4；
- fresh V1 到 V85 候选结构；
- 隔离受限数据库账号；
- 本机 0600 临时凭据；
- 所有 Worker、Retry、Autopilot、消息投递、MinIO 写入和定时任务关闭；
- cleanup 对空 PID 和 PID=0 安全。

### 8.2 夹具

准备两个项目和至少五类身份：

- 项目负责人；
- 项目管理员；
- 公司管理层或超级管理员；
- 普通项目成员；
- 外部 Collaboration 成员。

项目 A 保存完整六阶段，项目 B 保持未保存默认阶段。至少为一个账号设置项目级 `PROJECT_CONTRACT:VIEW` 个人禁用。

### 8.3 HTTP 验收

必须通过：

1. DataHub、Collaboration、移动端读取项目 A，业务字段逐项相等；
2. 三端读取项目 B，六默认阶段、nullability 和 `legacySummary` 一致；
3. DataHub 更新项目 A 后，三个 GET 立即返回相同新 `rowVersion` 和金额；
4. 项目负责人、管理员、公司管理层/超级管理员正向路径；
5. 普通成员、观察者、外部成员和个人禁用负向路径；
6. Collaboration 跨工作区项目拒绝；
7. 移动端未授权项目拒绝；
8. 账号停用、成员撤权、项目停用后旧会话拒绝；
9. 响应和日志敏感字段扫描；
10. OpenAPI 三路由与生成 TypeScript 契约一致。

### 8.4 正式零改动证明

脚本前后只读核对：

- 正式 `8080` managed PID、listener PID、JAR 路径与 SHA；
- health；
- Flyway 版本；
- 正式合同台账计数和审计计数；
- Autopilot 状态。

不登录正式平台，不调用正式写接口。候选端口、容器、schema、账号和临时凭据必须全部清理。

## 9. 全量验证矩阵

按以下顺序执行：

1. 共享 Java 契约测试；
2. Data Steward 合同聚焦测试；
3. Collaboration 聚焦测试；
4. Mobile 聚焦测试；
5. OpenAPI 测试；
6. `packages/platform-contracts` 测试与生成一致性；
7. 后端 `./mvnw clean package`；
8. DataHub 前端测试、typecheck、生产构建；
9. Collaboration 前端契约测试、typecheck、生产构建；
10. 小程序消费契约 typecheck/生产构建仅在源码已位于当前工作区时执行；不存在时明确记录为后续消费者验证，不复制小程序历史；
11. 18184 三端 HTTP 专项；
12. `git diff --check`、暂存区边界和敏感字段扫描。

## 10. 完成与发布边界

本批完成标准：

- 三条 GET 路由已进入统一 JAR；
- 三端使用同一个 Gateway、DTO 和权限码；
- OpenAPI/TypeScript 已生成并有固定 SHA；
- 三端隔离 HTTP 验收全绿；
- 后续 Collaboration 与小程序只需前端接线；
- 正式环境前后完全不变。

完成后返回：

- 新 main SHA；
- 三笔窄提交 SHA；
- 允许 Collaboration 和小程序同步的契约提交顺序；
- 统一 JAR/OpenAPI/TypeScript 哈希；
- 测试计数和 18184 报告；
- 明确 `GO_FOR_FRONTEND_CONSUMPTION / NOT_RELEASED`。

V85 以及本批接口的正式发布仍依赖 V82-V84 连续迁移与独立发布批准。本计划不授权正式迁移、切换 `8080`、发布 Collaboration 静态包或上传小程序。
