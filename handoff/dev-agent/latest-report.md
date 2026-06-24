# 开发 Agent 最新报告：PLM-3B 飞书多维表格 API 只读直连同步

## 1. 结论

PLM-3B 已完成开发与自测。平台现在支持通过后端受控接口直接读取飞书多维表格，生成项目属性导入预览；人工确认后才会把匹配成功的项目属性写入平台。当前本机未注入飞书应用凭证时，接口会安全返回“未配置”，不会 500，也不会影响已有 CSV / XLSX 导入能力。

## 2. 完成内容

- 新增飞书多维表格配置与后端 Client：
  - `delivery.feishu.bitable.*`
  - 通过飞书开放平台获取租户访问凭证并读取 Bitable records。
  - 凭证、访问令牌、表格底层标识不返回前端。
- 新增受控同步接口：
  - `GET /api/data-steward/projects/business-profiles/feishu-sync/health`
  - `POST /api/data-steward/projects/business-profiles/feishu-sync/preview`
  - `POST /api/data-steward/projects/business-profiles/feishu-sync/apply`
- 同步接口权限边界：
  - 仅超级管理员 `admin` 可查看配置状态、读取飞书、确认写入。
  - 普通用户、项目成员、项目管理员均不能触发飞书表读取。
  - 写入必须 `confirmed=true`，未确认时不会读取飞书，也不会写平台。
- 前端项目管理页补充“直接读取飞书多维表格”入口：
  - 已配置时可直接读取预览。
  - 未配置时显示业务化未配置状态。
  - 手工 CSV / XLSX 导入入口保留。
- 新增专项脚本：
  - `scripts/dev/check-plm3b-feishu-bitable-direct-sync.sh`

## 3. 验证结果

```text
后端构建                                  PASS
前端构建                                  PASS（仅既有 Vite chunk warning）
后端健康检查                              PASS
PLM-3B 飞书直读专项                        PASS=7 FAIL=0
PLM-3A 飞书文件导入回归                    PASS=10 FAIL=0
PLM-2 项目经营台账回归                     PASS=12 FAIL=0
```

## 4. 边界确认

- 未把飞书 App Secret、访问凭证或任何 token 写入仓库。
- 未让前端直连飞书。
- 未自动创建项目。
- 未自动覆盖未匹配项目。
- 未触碰 NAS 文件、对象存储文件、BIM、Hermes 或语义索引。
- 响应禁出字段扫描通过：未发现真实 NAS 路径、bucket、object key、SQL、raw row、token、secret、password。

## 5. 后续建议

- 由管理员在本机安全配置中注入飞书 App ID / Secret / app_token / table_id 后，可开启 live 预览。
- 下一批 `PLM-3C` 再考虑平台回写飞书、定时同步、Webhook 或员工每日任务下发。

# 开发 Agent 最新报告：PLM-3A 飞书项目台账双向同步字段基线

## 1. 本轮目标

本轮承接“飞书项目统计表要和平台项目属性双端互通”的需求，先完成平台侧字段与同步契约基线。

本批不是直接上线飞书实时 API 定时同步；它先解决两个基础问题：

- 飞书表里的项目属性不再只能塞进备注，而是进入平台结构化字段。
- 平台具备后续和飞书记录做绑定、同步审计、双向同步状态追踪的数据表。

后续 PLM-3B 可以在此基础上接入飞书开放平台应用凭证、定时拉取、Webhook 或机器人通知。

## 2. 完成内容

- 扩展项目经营台账字段：
  - 合同甲方
  - 项目进度
  - 飞书回款进度
  - 阶段回款明细
  - 飞书记录 ID
  - 飞书最后修改时间
  - 数据来源
  - 最近同步方向
  - 最近同步时间
- 新增飞书同步绑定与同步事件表：
  - `core_project_feishu_sync_bindings`
  - `core_project_feishu_sync_events`
- 飞书 CSV / Excel 导入支持更多字段：
  - `飞书记录ID`
  - `合同甲方`
  - `项目进度`
  - `回款进度`
  - `第一阶段 / 第二阶段` 等阶段字段
- 项目管理页的项目属性维护弹窗补充上述字段。
- 项目列表摘要响应补充合同甲方、项目进度、飞书回款进度、数据来源和最近同步时间。
- 修复同步方向字段长度，避免 `FEISHU_TO_PLATFORM` 写入被截断。

## 3. 边界说明

- 当前仍未保存飞书 App Secret、Tenant Token 或机器人 Webhook。
- 当前没有让平台直接调用飞书 API。
- 当前没有自动回写飞书表格。
- 当前没有自动下发员工每日任务。
- 本批只完成平台侧字段、导入契约和同步表结构，为后续真实双向同步做底座。

## 4. 验证结果

已执行：

```text
后端构建 PASS
前端构建 PASS（仅既有 Vite chunk warning）
后端健康检查 PASS {"status":"UP"}
飞书导入专项脚本 PASS=10 FAIL=0
PLM-2 项目经营台账回归 PASS=12 FAIL=0
git diff --check PASS
git diff --cached --check PASS
```

专项脚本已验证：

- 超级管理员可创建临时项目并执行导入预览。
- 预览阶段不写入项目属性。
- `confirmed=false` 被拒绝。
- `confirmed=true` 后只写入匹配项目，不自动创建未匹配项目。
- 合同甲方、项目进度、飞书回款进度、阶段回款、飞书记录 ID、计划交付、同步来源均写入平台。
- 普通用户无法执行导入预览和确认写入。
- 导入审计日志存在。
- 响应未泄露真实路径、bucket、object key、SQL、token、secret。

## 5. 下一步建议

建议下一批进入 `PLM-3B：飞书开放平台只读同步接入`：

- 在平台安全配置中注入飞书 App ID / Secret，不写入 Git。
- 通过飞书 API 读取项目统计表记录。
- 先做只读 dry-run，对比飞书记录与平台项目属性差异。
- 人工确认后写入平台。
- 再进入 `PLM-3C` 做平台回写飞书和员工每日任务下发。

# 开发 Agent 最新报告：飞书项目统计表 → 平台项目属性导入预案

## 1. 本轮目标

本轮实现“飞书项目统计表导入项目属性”的最小闭环：先预览，不直接写库；人工确认后，只更新平台已存在且匹配成功的项目经营台账。

本轮不自动创建项目，不导入项目员工，不覆盖工程主数据，不读取 NAS 文件，不修改 `docs/**`。

## 2. 完成内容

- 新增导入预览 / 确认导入接口：
  - `POST /api/data-steward/projects/business-profiles/import-preview`
  - `POST /api/data-steward/projects/business-profiles/import-apply`
- 支持两类输入：
  - JSON 粘贴 CSV 文本
  - 上传 `.csv` / `.xlsx`
- 飞书字段映射到平台经营台账：
  - `项目编号` 优先匹配平台 `projectCode`
  - `项目名称` 作为辅助匹配
  - `合同总额` -> `contractAmount`
  - `币种` -> `currencyCode`
  - `回款进度` -> 推算 `receivedAmount`
  - `回款状态` -> 自动生成 `NOT_STARTED / PARTIAL / COMPLETED / OVERDUE / UNSET`
  - `合同甲方`、`项目进度`、`回款进度` -> 写入经营备注
- 项目管理页新增 `飞书导入` 入口，可生成导入预览表。
- 预览表显示：
  - 已匹配项目
  - 未匹配项目
  - 字段异常
  - 将要创建 / 更新 / 跳过
  - 变更字段摘要
- 确认导入时要求二次确认，且只有超级管理员可执行。

## 3. 改动文件

本轮相关文件：

- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/dto/AssetDtos.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/project/application/ProjectBusinessProfileApplicationService.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/project/controller/ProjectBusinessProfileImportController.java`
- `frontend/src/modules/data-steward/api/dataSteward.ts`
- `frontend/src/modules/data-steward/pages/AssetCatalogPage.vue`
- `scripts/dev/check-feishu-project-business-profile-import.sh`
- `handoff/dev-agent/latest-report.md`

注意：当前工作区仍有其他历史 / 并行批次改动，本轮没有回退或处理。

## 4. 权限与边界

- 超级管理员可预览和确认导入。
- 普通用户导入预览和确认导入均被拒绝。
- 未匹配项目不会自动创建。
- 预览阶段不写入项目属性。
- 确认导入后写审计日志：`project.business-profile.import`。
- 响应不返回真实 NAS 路径、bucket、object key、`storage_uri`、SQL、raw row、token、secret。

## 5. 验证结果

已执行：

```text
后端构建 PASS
前端构建 PASS（仅既有 Vite chunk warning）
健康检查 PASS {"status":"UP"}
飞书导入专项脚本 PASS=10 FAIL=0
git diff --check PASS
git diff --cached --check PASS
```

专项脚本覆盖：

- 临时项目创建。
- 飞书 CSV 预览：1 条匹配，1 条未匹配。
- 预览阶段不写库。
- `confirmed=false` 被拒绝。
- `confirmed=true` 后只写入匹配项目。
- 合同额、已回款、回款状态、计划交付、备注写入正确。
- 普通用户无权导入。
- 审计日志存在。
- 禁出字段扫描通过。

## 6. 当前建议

功能可进入测试 agent 轻量验收。正式导入真实飞书表前，建议优先让你从飞书导出 Excel / CSV，再用页面的 `飞书导入` 入口先看预览差异，确认后再导入。

# 开发 Agent 最新报告：PLM-2 项目属性与经营台账 MVP

## 1. 本轮目标

本轮执行 `PLM-2：项目属性与经营台账 MVP`。

目标是在现有项目生命周期、项目权限和项目工作台基础上，补齐项目级经营台账，让项目管理员维护预算、合同金额、已回款、回款状态、计划交付时间和经营备注，并在项目启动台 / 项目工作台展示关键摘要。

本轮没有做完整财务系统，没有做合同附件、发票、收款流水或利润计算。

## 2. 改动文件列表

本轮 PLM-2 相关改动：

- `backend/delivery-app/src/main/resources/db/migration/V35__plm2_project_business_profile.sql`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/project/application/ProjectBusinessProfileApplicationService.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/project/controller/ProjectBusinessProfileController.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/dto/AssetDtos.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/repository/BimAssetRepository.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/application/AgentApplicationService.java`
- `frontend/src/modules/data-steward/api/dataSteward.ts`
- `frontend/src/modules/data-steward/pages/AssetOverviewPage.vue`
- `frontend/src/modules/data-steward/pages/AssetProjectDetailPage.vue`
- `scripts/dev/check-plm2-project-business-profile.sh`
- `handoff/dev-agent/latest-report.md`

未修改：

- `docs/**`
- Hermes / Agent 能力
- BIM / 葛兰岱尔能力
- 对象化后台队列执行逻辑
- NAS 文件真实增删改查逻辑
- 交付标准、审核整改、交付包核心逻辑

## 3. 数据库迁移

新增 Flyway 迁移：

- `V35__plm2_project_business_profile.sql`

新增表：

- `core_project_business_profiles`

字段覆盖：

- `project_id`
- `budget_amount`
- `contract_amount`
- `received_amount`
- `payment_status`
- `expected_payment_date`
- `planned_start_date`
- `planned_delivery_date`
- `actual_delivery_date`
- `currency_code`
- `business_remark`
- `created_by / updated_by / created_at / updated_at / deleted`

回款比例没有落库，由后端按 `received_amount / contract_amount` 动态计算。

## 4. 新增接口

新增项目经营台账接口：

- `GET /api/data-steward/projects/{projectId}/business-profile`
- `PUT /api/data-steward/projects/{projectId}/business-profile`
- `GET /api/data-steward/projects/{projectId}/members-summary`

同时增强项目启动台已有接口：

- `GET /api/data-steward/assets/projects`

该接口现在在项目响应中返回：

- `businessProfile`
- `membersSummary`

用于启动台展示少量关键指标。

## 5. 权限规则

后端规则：

- 有项目访问权限的用户可以读取经营台账。
- `PROJECT_ADMIN` 可以编辑自己项目的经营台账。
- 超级管理员 `admin` 可以读取 / 编辑所有项目经营台账。
- `DELIVERY_ENGINEER` / `PROJECT_VIEWER` 只读。
- 未授权项目读取 / 更新均拒绝。
- 更新项目属性写入 `core_audit_logs`，action 为 `project.business-profile.update`。

校验规则：

- 金额不能为负。
- 已回款金额不能大于合同金额。
- 回款状态限定为 `UNSET / NOT_STARTED / PARTIAL / COMPLETED / OVERDUE`。
- 币种默认 `CNY`。

## 6. 前端展示与编辑入口

项目启动台：

- 推荐项目卡片展示：
  - 计划交付时间
  - 回款进度
- 项目列表展示：
  - 计划交付
  - 回款进度
  - 合同金额摘要
  - 项目成员数

项目工作台：

- 概览页新增 `项目属性 / 经营信息` 卡片。
- 展示合同金额、预算金额、已回款 / 回款比例、计划交付、预计回款、成员摘要、经营备注。
- 项目管理员 / 超级管理员可点击 `编辑项目属性`。
- 编辑使用弹窗，不新增一级页面。
- 普通成员只读，前端不显示可执行编辑入口；后端仍做最终权限校验。

## 7. 项目成员摘要

本批没有新增员工关系表。

成员摘要复用现有：

- `core_user_project_roles`
- `core_users`
- `core_roles`

统计：

- 成员总数
- 项目管理员数量
- 交付工程师数量
- 查看者数量

## 8. 自测结果

- 后端构建：通过
  - `cd backend && ./mvnw -pl delivery-app -am -DskipTests package`
- 前端构建：通过
  - `corepack pnpm --dir frontend build`
  - 仅保留既有 Vite chunk size warning。
- 后端健康检查：通过
  - `curl -fsS http://127.0.0.1:8080/actuator/health`
  - 返回 `{"status":"UP"}`
- PLM-2 专项脚本：通过
  - `bash scripts/dev/check-plm2-project-business-profile.sh`
  - `PASS=12 FAIL=0`
- PLM-1 项目生命周期回归：通过
  - `bash scripts/dev/check-plm1-project-lifecycle.sh`
  - `PASS=11 FAIL=0`
- M3G-8 对象优先读取回归：通过
  - `bash scripts/dev/check-m3g8-object-first-read-fallback.sh`
  - `PASS=7 FAIL=0`
- Phase2 file-access 安全回归：通过
  - `bash scripts/dev/check-phase2-batch4-file-access.sh http://localhost:8080 admin 123456 503 506`
  - `PASS=18 FAIL=0`
- `git diff --check`：通过
- `git diff --cached --check`：通过

## 9. 安全边界

本轮保持：

- 未触碰真实 NAS 文件。
- 未移动、删除、重命名、覆盖任何 NAS 原文件。
- 未读取 PDF / Office / DWG / RVT / IFC 正文。
- 未新增 parser / indexing / 向量库能力。
- 未写 Hermes memory、OpenSearch、Qdrant 或 documents/chunks。
- 响应未包含 raw NAS path、bucket、object key、`storage_uri`、SQL、raw row、token、secret。

PLM-2 专项脚本已做禁出字段扫描。

## 10. 服务状态

由于新增后端迁移和接口，本轮已重启后端服务并确认健康：

- 后端：`127.0.0.1:8080`，健康检查通过。
- 前端：`127.0.0.1:5173`，保持运行，未关闭。

## 11. 未完成事项与合并前提醒

- 本轮只做项目经营台账 MVP，不做完整财务系统。
- 项目成员只做摘要展示，不做成员列表、添加 / 移除、权限变更历史。
- 当前工作区仍存在多批历史未提交 / 未跟踪改动，包括对象化、葛兰岱尔、全局搜索和 handoff 草稿。主 agent 合并 PLM-2 前需要按文件范围隔离确认，不要把非 PLM-2 历史脏改动混入本批提交。
