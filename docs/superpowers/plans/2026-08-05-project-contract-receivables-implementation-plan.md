# 项目合同额与回款维护实施计划

日期：2026-08-05

批次：`PROJECT-CONTRACT-1`

状态：书面规格已确认，实施计划待确认；尚未开发、迁移或发布

设计基线：`ec02f5d1cad9ec7aa6dc5cab0b72d861574bdb26`

设计文档：`docs/superpowers/specs/2026-08-05-project-contract-receivables-design.md`

## 1. 交付目标

本批在 DataHub 现有项目经营档案上增加六阶段合同回款台账，并完成项目首页和项目详情入口收敛：

1. 项目详情新增“合同额”工作区；
2. 维护权威项目名称、甲方、合同总额、六阶段比例、下次收款时间、提醒提前量和备注；
3. 后端统一计算已回款、未回款和回款进度；
4. 复用现有通知中心提醒当前项目管理员；
5. 项目首页单击卡片进入文件管理，右键或“更多”进入项目详情，并移除右侧重复详情栏；
6. DataHub 继续作为项目名称、权限和经营台账的唯一权威，协同平台和小程序只消费同一项目名称与受控摘要。

本批不处理对象化、NAS、MinIO、BIM-LW、文件管理器命令、发票、收款流水、合同附件或财务核销。

## 2. 基线、所有权与禁区

计划编制时主线为 `ec02f5d1`，迁移目录最高为 V81；V82 目录映射和 BIM-LW 后续迁移仍有并行候选，因此本计划不提前占用具体 Flyway 版本。

`PCON-0` 开始时必须重新读取最新 main 和迁移目录，取得当时下一个未分配、未预留的连续版本。不得抢占 V82、BIM-LW 或其他已冻结候选的版本，不得改写任何既有迁移。

| 范围 | 唯一 owner |
| --- | --- |
| Flyway、阶段表、提醒字段和权限种子 | main / DB owner |
| 合同聚合、并发、审计和兼容写保护 | `delivery-data-steward` |
| 统一权限裁决 | 现有 `delivery-core` `AuthorizationGateway` |
| 回款提醒 | 现有 `DataStewardNotificationApplicationService` |
| DataHub 项目首页和合同额页面 | `frontend/src/modules/data-steward/**` |
| 隔离门禁和正式零改动证明 | main / test owner |

候选开发和验收阶段禁止：

- 切换或重启正式 `8080`；
- 执行正式 Flyway 或写正式数据库；
- 修改正式 MinIO、NAS、对象化队列或 BIM-LW 队列；
- 在协同平台或小程序复制合同台账；
- 使用用户名猜测超级管理员或管理层；
- 让旧 `/business-profile` 覆盖阶段台账派生值；
- 混入 `handoff/test-agent/**`、`.superpowers/**` 或其他并行现场。

## 3. 批次依赖

```mermaid
flowchart LR
  P0["PLAN-0<br/>实施计划确认"] --> B0["PCON-0<br/>基线与迁移裁决"]
  B0 --> DB["PCON-DB<br/>迁移与权限种子"]
  DB --> BE["PCON-BE<br/>合同聚合与接口"]
  BE --> NT["PCON-NOTIFY<br/>回款提醒"]
  BE --> FE["PCON-FE<br/>合同页面与首页交互"]
  NT --> QA["PCON-QA<br/>18184 联合验收"]
  FE --> QA
  QA --> REL["PCON-REL<br/>正式发布裁决"]
```

`PCON-NOTIFY` 与 `PCON-FE` 可在 `PCON-BE` 契约冻结后并行，但共享 DTO、迁移和经营档案 SQL 只能由 main owner 修改。

## 4. PCON-0：基线与迁移裁决

### 4.1 开始门禁

1. 重新读取最新 main SHA、工作区、迁移目录和未合入候选的迁移预留；
2. 保护现有未提交文件，不使用 `git add -A`；
3. 只读记录正式 `8080` PID、JAR SHA、health、Flyway 和 Autopilot 状态；
4. 检查现有经营档案数据分布：总记录、非零合同额、非零已回款、已有阶段 JSON、预计收款日；
5. 不读取或输出备注正文、客户敏感信息和操作人身份；
6. 冻结 `PROJECT_CONTRACT:VIEW`、`PROJECT_CONTRACT:MANAGE`、接口 DTO 和稳定错误码。

### 4.2 历史数据兼容裁决

迁移不得根据旧 JSON 或总金额猜测六阶段分配：

- 没有阶段台账的项目，GET 返回六个默认名称和空白比例，不因读取写库；
- 旧经营档案的合同额、已回款和回款进度作为 `legacySummary` 只读返回，直至第一次阶段化保存；
- 第一次保存时，六阶段计划比例必须合计 100%，且阶段已回款计算总额必须与旧 `received_amount` 一致到人民币分；
- 如不一致，返回 `PROJECT_CONTRACT_LEGACY_SUMMARY_MISMATCH`，由管理员调整阶段分配，不弹重复确认框，也不静默覆盖历史汇总；
- 第一次阶段化保存成功后，阶段明细成为唯一事实，旧摘要在同一事务内更新为派生值；
- 已建立阶段台账的项目，旧 PUT 只能更新非派生兼容字段。客户端传入的 `receivedAmount`、总体回款进度或阶段 JSON 与派生值不一致时，返回 `PROJECT_CONTRACT_DERIVED_FIELD_READ_ONLY`。

如果正式只读预检发现无法用上述规则无损承接的历史形态，`PCON-0` 必须暂停并形成匿名计数报告，不允许带歧义进入迁移。

## 5. PCON-DB：迁移、约束与权限种子

### 5.1 TDD 顺序

先新增失败测试：

- `ProjectContractMigrationContractTest`：检查字段、表、索引、约束和权限种子；
- `ProjectContractMigrationMysqlIntegrationTest`：覆盖 MySQL 8.4 fresh 和前一版本升级；
- 历史 profile 保持原值，迁移不创建六阶段、不解析 JSON；
- 非法提醒天数、阶段序号、比例范围和 `received > planned` 被数据库拒绝；
- 同一项目同一阶段只能存在一条有效记录；
- 权限只授予约定角色，不扩大观察者、参与者、BIM 负责人和交付人员权限。

### 5.2 追加迁移

实施时以实时裁决的 `V_NEXT` 新增一笔迁移，建议语义名：

`V_NEXT__project_contract_receivables.sql`

迁移内容：

1. 为 `core_project_business_profiles` 增加 `payment_reminder_lead_days`，默认 3，只允许 0、3、7；
2. 创建 `core_project_payment_stages`：
   - `project_id`、`stage_no`、`stage_name`；
   - `planned_percent DECIMAL(5,2)`；
   - `received_percent DECIMAL(5,2)`；
   - `row_version`、创建/更新人与时间、`deleted`；
3. 添加项目外键、范围检查、有效唯一键和按项目读取索引；
4. 添加权限 `PROJECT_CONTRACT:VIEW` 与 `PROJECT_CONTRACT:MANAGE`；
5. 将两项权限以 `PROJECT` scope 授予 `PROJECT_OWNER` 与兼容角色 `PROJECT_ADMIN`；
6. 超级管理员和公司管理层继续由现有统一 Gateway 的全局角色语义获取权限，个人禁用仍优先，不额外扇出项目授权行。

不在迁移中创建六条默认阶段，不批量改写经营档案，也不修改旧迁移 checksum。

### 5.3 迁移验证

- MySQL 8.4 fresh V1 到 `V_NEXT`；
- 当前 main 最高版本到 `V_NEXT`；
- 正式当前 Flyway 结构副本到 `V_NEXT`；
- Flyway validate、版本唯一性和 checksum 通过；
- 失败迁移完整回滚，不留下半张表、半个权限或部分阶段。

退出门禁：迁移专项全绿，正式数据库和正式 Flyway 指纹不变。

## 6. PCON-BE：合同聚合、接口与兼容保护

### 6.1 代码边界

不要继续扩大已有千行级 `ProjectBusinessProfileApplicationService`。新增聚焦模块：

- `project/contract/dto/ProjectContractDtos.java`；
- `project/contract/repository/ProjectContractRepository.java`；
- `project/contract/application/ProjectContractApplicationService.java`；
- `project/contract/controller/ProjectContractController.java`。

现有 `ProjectBusinessProfileApplicationService` 只增加窄兼容保护和必要委托，不复制合同计算。

### 6.2 查询流程

`GET /api/data-steward/projects/{projectId}/contract-profile`：

1. 检查账号和项目 ACTIVE；
2. 调用 `AuthorizationGateway.requireAllowed(userId, projectId, "PROJECT_CONTRACT:VIEW", "PROJECT")`；
3. 查询权威项目名、经营档案和有效阶段；
4. 无阶段时返回六个默认名称、空比例和可选 `legacySummary`，不写数据库；
5. 有阶段时重新计算金额和进度，不信任缓存摘要；
6. 返回 `editable`、`availableActions`、经营档案 `rowVersion` 和阶段版本摘要；
7. 不返回无权字段、SQL、内部数据库键或备注审计内容。

### 6.3 更新事务

`PUT /api/data-steward/projects/{projectId}/contract-profile`：

1. 调用 `PROJECT_CONTRACT:MANAGE` 权限；
2. 以固定顺序锁定项目、经营档案和六阶段，避免死锁；
3. 校验 `expectedVersion`、项目状态、六阶段数量和序号；
4. 校验 `sum(planned)=100.00`、`0 <= received <= planned <= 100`；
5. 以 `BigDecimal` 和人民币分舍入计算派生金额；
6. 首次阶段化时执行历史汇总无损核对；
7. 更新 `core_projects.name`，但不移动、重命名或改写 NAS/MinIO/逻辑目录；
8. upsert 六阶段并软关闭不存在的旧行；
9. 更新经营档案中的合同摘要、提醒和兼容 JSON 投影；
10. 经营档案 `row_version + 1`，阶段行版本同步递增；
11. 记录一次聚合审计后提交事务。

任一步失败必须整体回滚，不能出现项目名已改但阶段未保存的半完成状态。

### 6.4 计算与状态

- `receivedAmount = contractAmount * sum(receivedPercent) / 100`；
- `outstandingAmount = contractAmount - receivedAmount`；
- `paymentProgressPercent = sum(receivedPercent)`；
- `paymentStatus` 自动计算为 `NOT_STARTED / PARTIAL / COMPLETED / OVERDUE`；
- 下一未完成阶段为按 `stage_no` 排序后第一条 `receivedPercent < plannedPercent` 的阶段；
- 合同总额为空或小于等于 0 时禁止阶段化保存；
- 金额和比例均由后端返回最终值，客户端派生值不入库。

### 6.5 审计与错误

审计记录：变更字段名、前后金额摘要、六阶段前后比例、提醒日期、版本和操作者。备注只记录“是否变化”和长度，不记录正文。

除设计规格错误码外新增兼容错误：

- `PROJECT_CONTRACT_LEGACY_SUMMARY_MISMATCH`；
- `PROJECT_CONTRACT_DERIVED_FIELD_READ_ONLY`；
- `PROJECT_CONTRACT_NAME_INVALID`；
- `PROJECT_CONTRACT_REMINDER_LEAD_INVALID`。

版本冲突使用 HTTP 409，并返回最新只读合同结果；权限和项目状态错误关闭失败，不返回裸 500。

### 6.6 后端测试

先写失败测试，至少覆盖：

- 无阶段 GET 不写库；
- 六默认名称和空比例；
- 六阶段完整保存与派生金额；
- 合计 99.99、100.01、重复序号、缺阶段、已回超应收拒绝；
- 合同总额变化重新计算；
- 项目名称与合同台账同事务；
- 首次阶段化历史金额一致/不一致；
- 两名管理员并发，后提交者 409；
- 超级管理员、公司管理层、项目管理员和个人禁用；
- 普通成员、观察者、跨项目、停用账号、停用项目拒绝；
- 旧接口不能覆盖派生汇总；
- 审计无备注正文。

建议测试：

- `ProjectContractApplicationServiceTest`；
- `ProjectContractControllerTest`；
- `ProjectBusinessProfileApplicationServiceTest` 兼容回归。

## 7. PCON-NOTIFY：回款提醒闭环

### 7.1 实现

复用 `DataStewardNotificationApplicationService` 和 `core_notifications`：

- 读取 `payment_reminder_lead_days`，不再固定 3 天；
- 提前 7 天、3 天、当天和逾期均按项目配置判定；
- 仅通知当前有效 `PROJECT_ADMIN` / `PROJECT_OWNER` 项目管理员；
- 公司管理层和超级管理员未兼任项目管理员时不接收日常催款；
- 通知幂等键绑定项目和预计收款日期；
- 日期变化、全部回清、项目停用、管理员撤权时关闭旧通知；
- 内容包含项目名、日期、剩余天数、总进度和下一未完成阶段，不含备注；
- 跳转到 `/data-steward/assets/{projectId}?tab=contract`。

### 7.2 测试

扩展 `DataStewardNotificationApplicationServiceTest`：

- 0/3/7 三种提前量；
- 逾期；
- 同周期重复刷新不重复；
- 日期变化和全部回清关闭；
- 只通知项目管理员；
- 下一未完成阶段正确；
- 跳转地址正确；
- 对象化和其他既有通知回归不受影响。

## 8. PCON-FE：合同页面与项目入口收敛

### 8.1 API 与纯逻辑

在 `frontend/src/modules/data-steward/api/dataSteward.ts` 增加合同 DTO 和 GET/PUT。新增可独立测试的纯逻辑文件：

- `utils/projectContract.ts`：默认阶段、比例校验、预估计算和错误映射；
- `utils/projectCardNavigation.ts`：单击、右键、键盘和更多按钮的路由意图。

更新前端测试脚本，使 Data Steward 的 API/纯逻辑测试进入默认 `pnpm test`，避免新增测试成为无人执行的孤岛。

### 8.2 项目首页

修改 `AssetCatalogPage.vue`：

- 删除右侧项目详情卡和相关选中状态；
- 卡片区全宽，桌面三列、平板两列、手机单列；
- 单击与 Enter 进入 `tab=files`；
- 右键阻止浏览器菜单并进入 `tab=dashboard`；
- “更多”图标按钮进入项目详情，阻止事件冒泡；
- 移除首页旧经营档案编辑弹窗；
- 长项目名、加载态和权限隐藏不改变卡片尺寸。

### 8.3 项目合同页面

修改 `AssetProjectDetailPage.vue`：

- 新增 `contract` 一级 tab；
- 仅对具备 `PROJECT_CONTRACT:VIEW` 的用户显示；
- 进入该 tab 时再请求合同数据，不在普通文件浏览时加载财务数据；
- 顶部四项摘要：合同总额、已回款、未回款、总进度；
- 中部项目级字段；
- 下部六阶段表，手机端逐阶段折叠；
- 未保存变更离开页面时使用普通未保存提示；
- 保存不增加重复输入确认或额外二次确认；
- 409 显示“数据已被他人更新”，并提供刷新最新结果；
- 无权限、空状态、保存失败和网络恢复路径完整。

原“维护属性”经营编辑入口改为跳转 `tab=contract`。无权用户仍能使用项目概况和文件管理，不会看到合同金额或合同菜单。

### 8.4 前端验证

- `pnpm test`；
- `pnpm typecheck`；
- `pnpm build`；
- 390、820、1440 三档视口；
- 单击/右键/Enter/更多按钮无重复导航；
- 长项目名、六阶段长名称和大金额不溢出；
- 普通成员无合同菜单且不会预加载合同 API；
- 手机阶段表可编辑、可校验、可保存。

## 9. PCON-QA：18184 联合隔离验收

新增专项脚本：

`scripts/dev/check-project-contract-receivables-isolated.sh`

脚本必须 fail-closed，并使用：

- 统一 clean build JAR；
- `18184`；
- MySQL 8.4 隔离数据库和受限账号；
- 不连接正式 MinIO/NAS；
- 本机 0600 临时凭据；
- 幂等 cleanup，PID 为空或 0 时安全跳过。

必须验证：

1. fresh 与 upgrade Flyway；
2. 六阶段计算、历史无损转换和并发冲突；
3. 超管、管理层、项目管理员、普通成员、观察者和个人禁用；
4. 项目名称在 DataHub、Collab 读接口和移动项目列表读取同一 `core_projects.name`；
5. 提醒 0/3/7、逾期、去重、解决和跳转；
6. 首页卡片与合同页浏览器路径；
7. DataHub、Collab、移动登录/项目列表、文件、消息的规定回归；
8. 对象化 Worker、MinIO、NAS 和文件台账完全未触碰；
9. API/日志不泄露备注正文、SQL、凭据或存储坐标；
10. 正式 PID/JAR/Flyway/数据库只读指纹前后不变，候选资源全部清理。

完整门禁：

```text
迁移契约与 MySQL 集成
-> delivery-data-steward 聚焦测试
-> backend 全 reactor clean package
-> frontend test/typecheck/build
-> 18184 HTTP 专项
-> 三端规定回归
-> diff-check / staged-file-check / 敏感信息扫描
```

任何 P0/P1、正式漂移、Flyway 冲突或历史数据无法无损承接均为 `NO-GO`。

## 10. 提交顺序

建议保持窄提交、可独立评审：

1. `docs: plan project contract receivables delivery`；
2. `feat(db): add project payment stage ledger`；
3. `feat(data-steward): add project contract aggregate`；
4. `feat(data-steward): schedule contract payment reminders`；
5. `feat(frontend): add project contract workspace`；
6. `feat(frontend): simplify project catalog navigation`；
7. `test: verify project contract isolation`。

不得用 `git add -A`，每笔提交只暂存 owner 路径。迁移、共享 DTO 和统一权限代码由 main 单一 owner 修改。

## 11. PCON-REL：正式发布边界

隔离候选通过后只返回：

- main SHA 和窄提交顺序；
- 实际 Flyway 版本和迁移 SHA；
- 统一 JAR 与 DataHub dist SHA；
- 测试数量、18184 结果、历史兼容统计；
- 正式前后只读指纹；
- 数据库、JAR、LaunchAgent 和 DataHub 静态包回滚方案；
- `GO/NO-GO_FOR_FORMAL_RELEASE`。

开发完成不等于正式发布。只有用户再次明确批准正式发布，才允许：暂停必要后台写入、备份、迁移正式数据库、切换 `8080` 和原子替换 DataHub 静态包。正式发布不包含协同静态包、小程序、对象化或 BIM-LW 变更。

## 12. 完成定义

`PROJECT-CONTRACT-1` 只有同时满足以下条件才可收口：

- 六阶段事实台账和经营摘要始终一致；
- 历史经营汇总没有被自动猜测或静默覆盖；
- 项目名称仍只有一份权威数据；
- 权限、个人禁用、跨项目和停用边界均关闭失败；
- 提醒准确、幂等、可关闭且只到项目管理员；
- 首页单击进入文件、右键/更多进入详情，无右侧重复详情栏；
- 无权用户看不到合同金额且不会预加载合同接口；
- 后端、前端、迁移和 18184 联合门禁 P0/P1 为零；
- 正式环境在正式发布批准前完全未变。
