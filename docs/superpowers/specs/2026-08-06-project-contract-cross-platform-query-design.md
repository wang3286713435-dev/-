# 项目合同额跨平台统一查询设计

日期：2026-08-06

批次：`PROJECT-CONTRACT-1A`

父批次：`PROJECT-CONTRACT-1`，产品提交 `c53fff3cf014b2308fdc039b76b16c711c7efd1f`

## 1. 背景与目标

`PROJECT-CONTRACT-1` 已在 DataHub 建立项目合同额、六阶段回款台账、自动计算、提醒和项目详情页面。当前查询 DTO 与路由仍由 Data Steward 模块持有，协同平台和小程序若直接接入，将面临三类风险：

1. DataHub Web 会话、Collaboration 工作区会话和移动会话不同，不能直接共用登录态；
2. 三端分别实现查询会复制 SQL、金额计算和权限判断；
3. 字段、空值和错误码容易在后续开发中漂移。

本批目标是一次性冻结并实现统一只读合同查询，使后续 Collaboration 和小程序只需实现前端展示，不再修改后端查询能力。

具体目标：

- MySQL 合同与六阶段台账保持 DataHub 唯一权威；
- 三端返回同一版本的合同只读快照；
- 三端分别使用自己的安全会话，但统一通过 `AuthorizationGateway` 判断 `PROJECT_CONTRACT:VIEW`；
- Collaboration 和移动端本批只查询，不提供写接口；
- OpenAPI、Java DTO、TypeScript DTO 和路径生成器同步冻结；
- 不新增 Flyway，不复制合同表、文件表或权限表。

## 2. 方案裁决

采用“共享查询 Gateway + 三端会话门面”的方案。

不采用以下方案：

- 不让 Collaboration 或小程序直接携带自己的令牌调用 DataHub Web 路由。三端登录态不同，强行复用会造成会话混用或放宽安全边界。
- 不在 Collaboration 和移动模块复制合同 SQL、Repository 或金额计算。复制后会形成多套事实来源。
- 不让前端根据角色名称、用户名或菜单可见性推断合同权限。权限结论必须由后端逐次返回。

## 3. 模块与依赖方向

### 3.1 共享契约

`delivery-shared` 持有 provider-neutral 的只读契约：

- `ProjectContractQueryDtos`；
- `ProjectContractQueryGateway`；
- 合同状态、动作和契约版本常量。

共享模块不依赖 Data Steward、Collaboration、移动端或 JDBC，不包含 SQL。

### 3.2 DataHub 权威实现

`delivery-data-steward` 继续拥有：

- `core_project_business_profiles` 和 `core_project_payment_stages` 的读取；
- 六阶段默认视图；
- 已回款、未回款、进度、状态和下一阶段的计算；
- 历史经营摘要兼容；
- DataHub 的合同修改服务。

Data Steward 实现 `ProjectContractQueryGateway`。现有 DataHub GET 路由也改为消费这一个 Gateway 结果，确保三端不是“看起来一样”，而是真正使用同一份快照生成逻辑。

### 3.3 Collaboration 门面

`delivery-collaboration` 新增只读门面：

1. 校验当前 Collaboration 工作区会话；
2. 校验工作区锁定项目与请求 `projectId` 一致；
3. 实时复核账号仍为有效公司账号、项目有效、内部成员关系仍有效；
4. 通过 `AuthorizationGateway` 检查 `PROJECT_CONTRACT:VIEW`；
5. 调用共享 `ProjectContractQueryGateway`；
6. 再次核对返回快照的 `projectId` 与请求项目一致。

Collaboration 本地角色投影不能替代 DataHub 权威权限。外部成员即使存在 Collaboration 角色，也不得查询公司合同金额。

### 3.4 移动端门面

`delivery-mobile` 新增只读门面：

1. 使用移动登录会话，不接受 Web workspace token；
2. 实时复核账号有效、账号类型为公司员工、项目有效且用户仍有 DataHub 项目访问权；
3. 通过 `AuthorizationGateway` 检查 `PROJECT_CONTRACT:VIEW`；
4. 调用共享 `ProjectContractQueryGateway`；
5. 核对返回资源归属。

移动端查询以路由中的明确 `projectId` 为资源上下文，不把客户端保存的 `currentProjectId` 当作权限依据。用户必须对请求项目拥有当前有效授权。

## 4. 稳定路由

冻结三个 GET 路由：

- DataHub：`GET /api/data-steward/projects/{projectId}/contract-profile`
- Collaboration：`GET /api/collaboration/projects/{projectId}/contract-profile`
- 移动端：`GET /api/mobile/v1/projects/{projectId}/contract-profile`

本批不新增 Collaboration 或移动端 PUT、PATCH、POST、DELETE 路由。合同维护继续只允许 DataHub 的：

- `PUT /api/data-steward/projects/{projectId}/contract-profile`

未来 Collaboration 或小程序若需要提供“去维护”入口，应跳转 DataHub，不得自行新增写台账。

## 5. 统一 DTO

顶层响应固定为 `ProjectContractProfile`：

| 字段 | 类型 | 语义 |
| --- | --- | --- |
| `contractVersion` | string | 固定为 `PROJECT_CONTRACT_QUERY_V1` |
| `projectId` | number | 权威项目 ID |
| `projectCode` | string | 权威项目编号 |
| `projectName` | string | `core_projects.name` |
| `contractClientName` | string/null | 甲方 |
| `contractAmount` | decimal/null | 合同总额，未配置时为 null |
| `receivedAmount` | decimal | 已回款，未配置时为 0 |
| `outstandingAmount` | decimal/null | 未回款；合同额未配置时为 null |
| `paymentProgressPercent` | decimal | 总回款进度，未配置时为 0 |
| `paymentStatus` | enum | `UNSET/NOT_STARTED/PARTIAL/COMPLETED/OVERDUE` |
| `expectedPaymentDate` | date/null | 下次收款日期 |
| `paymentReminderLeadDays` | integer | `0/3/7` |
| `businessRemark` | string/null | 合同备注，仅授权用户可见 |
| `stages` | array | 固定六个阶段，按 `stageNo` 升序 |
| `nextIncompleteStageNo` | integer/null | 下一待收阶段序号 |
| `nextIncompleteStageName` | string/null | 下一待收阶段名称 |
| `legacySummary` | object/null | 尚未拆分六阶段的历史摘要 |
| `editable` | boolean | 当前账号是否拥有 `PROJECT_CONTRACT:MANAGE` |
| `availableActions` | string[] | 只允许 `VIEW`、`MANAGE` |
| `rowVersion` | integer | 经营档案版本；未持久化时为 0 |

每个 `ProjectContractStage` 固定包含：

- `stageNo`；
- `stageName`；
- `plannedPercent`；
- `receivedPercent`；
- `plannedAmount`；
- `receivedAmount`；
- `outstandingAmount`；
- `rowVersion`。

空值规则必须由 Java、OpenAPI 和 TypeScript 一致表达：

- 首次读取尚未保存的六阶段中，比例和派生金额为 `null`，前端可显示为空白或本地转为 0 进行草稿计算；
- 已持久化阶段的比例和金额不为 `null`；
- 没有合同总额时，顶层 `outstandingAmount` 为 `null`，不能伪装为合同已经结清；
- JSON 金额仅用于展示和客户端草稿，后端 `DECIMAL` 结果仍是权威值。

`editable=true` 只表示当前账号有权在 DataHub 维护合同。Collaboration 和移动端不得据此显示本地编辑表单，只能显示“前往 DataHub 维护”之类的导航入口。

## 6. OpenAPI 与 TypeScript 契约

统一 OpenAPI 必须包含：

- `ProjectContractProfile`；
- `ProjectContractStage`；
- `ProjectContractLegacySummary`；
- 三条 GET 路由；
- 每条路由的 operationId、200、401、403、404 响应。

`packages/platform-contracts` 通过现有生成流程产出 TypeScript 类型，禁止手写一份同名平行 DTO。

路径生成器至少提供：

- `dataHubProjectContractPath(projectId)`；
- `collaborationProjectContractPath(projectId)`；
- `mobileProjectContractPath(projectId)`。

所有路径参数统一 URL 编码。前端只消费生成契约和路径生成器，不拼接 SQL ID、存储 URI 或底层表主键。

## 7. 权限与安全边界

统一权限为：

- 查看：`PROJECT_CONTRACT:VIEW`；
- 维护：`PROJECT_CONTRACT:MANAGE`。

查看默认范围保持已确认规则：

| 身份 | 查看 |
| --- | --- |
| 超级管理员 | 是 |
| 公司管理层 | 是，个人禁用优先 |
| 当前项目负责人/管理员 | 是，个人禁用优先 |
| 普通参与者、交付人员、观察者 | 否 |
| 外部 Collaboration 成员 | 否 |

安全要求：

- 每次请求重新检查账号、项目、项目访问和逐项权限；
- 不能仅在登录时缓存权限结论；
- 撤权、账号停用、项目停用后，旧会话不能继续读取合同；
- 跨项目 URL、工作区项目不一致和返回快照归属不一致全部关闭失败；
- 401/403/404 响应不得包含合同金额、备注或项目存在性细节；
- API、日志和审计不得返回 NAS 路径、bucket、object key、storage URI、密钥或 SQL。

## 8. 错误码

业务错误码三端统一：

- `PROJECT_CONTRACT_FORBIDDEN`：没有合同查看权限；
- `PROJECT_CONTRACT_NOT_FOUND`：项目不存在或资源归属不匹配；
- `PROJECT_CONTRACT_PROJECT_INACTIVE`：项目已停用；
- `PROJECT_CONTRACT_QUERY_UNAVAILABLE`：权威查询暂时不可用，不能返回部分旧数据。

会话错误保持各平台既有稳定错误码：

- DataHub 使用 Core Web 会话错误；
- Collaboration 使用 `COLLAB_SESSION_EXPIRED`、`COLLAB_SESSION_STALE`、`COLLAB_PROJECT_CONTEXT_MISMATCH`；
- 移动端使用现有移动会话过期、账号停用和项目撤权错误码。

前端不得把 401/403/404/503 统一映射为裸 500。

## 9. 一致性与缓存

- 本批不增加跨端业务缓存；
- 三端每次读取都从同一数据库快照生成结果；
- HTTP 返回 `Cache-Control: private, no-store`，避免财务信息被共享缓存；
- 客户端只使用响应内的 `rowVersion` 判断内容是否变化；本批不新增 ETag，也不能借 `rowVersion` 跳过权限复核；
- 更新后新查询必须立即看到最新六阶段和金额；
- 任何一端不得在本地保存第二份合同台账。

## 10. 验收标准

### 10.1 契约

- Java DTO、OpenAPI 和生成 TypeScript 字段、类型、枚举和 nullability 完全一致；
- 三条 GET 路由返回同一项目时业务字段逐项一致；
- 六个默认阶段名称、顺序和空值语义一致；
- OpenAPI operation gate 和路径生成器测试通过；
- 未来 Collaboration 和小程序前端可只添加 API 调用与页面，不修改 Java 后端。

### 10.2 权限

- 项目负责人、项目管理员、公司管理层和超级管理员可在三端查询；
- 对个人禁用 `PROJECT_CONTRACT:VIEW` 后三端立即拒绝；
- 普通成员、观察者和外部成员返回稳定 403，响应不含合同字段；
- 跨项目、停用账号、停用项目、撤权后的旧会话均关闭失败；
- Collaboration 工作区锁定项目 A 时不能查询项目 B；
- 移动会话只能查询当前仍有 DataHub 授权和合同查看权限的项目。

### 10.3 数据一致性

- 三端读取同一权威项目名称、金额、备注、六阶段和版本；
- DataHub 保存后，Collaboration 和移动端下一次读取立即得到新结果；
- 未建立六阶段的历史项目继续返回 `legacySummary`，不能丢失历史已回款；
- 不新增合同镜像表、同步任务、跨端复制 SQL 或重复 Repository。

### 10.4 隔离门禁

- 后端全量测试与统一 JAR 构建通过；
- `packages/platform-contracts` 测试、生成一致性和类型检查通过；
- 仅在 `18184`、隔离 MySQL 和受限账号验证；
- 覆盖 DataHub、Collaboration、移动端三个真实 HTTP 会话；
- 敏感字段扫描通过；
- 正式 `8080`、正式数据库、MinIO、NAS 和对象化 Worker 前后不变；
- 本批没有 Flyway，不推进 V85 或其他候选迁移。

## 11. 提交与发布边界

实施固定拆分为三笔窄提交：

1. `PROJECT-CONTRACT-CONTRACT`：共享 Java DTO/Gateway、OpenAPI、TypeScript 契约和路径；
2. `PROJECT-CONTRACT-CONSUMERS`：DataHub 权威适配、Collaboration 与移动只读门面及安全测试；
3. `PROJECT-CONTRACT-GATE`：18184 隔离三端 HTTP 门禁和交接证据。

本批完成只代表“后端查询能力已为三端准备好”，不代表 Collaboration 或小程序页面已经展示合同额，也不代表 V85 已正式发布。正式发布仍需在 V82-V84 合入后完成连续迁移验证，并由用户另行批准。
