# 数据中台与项目协同互不干扰的共同开发方案

更新时间：2026-07-17

状态：`方案已执行；统一后端已正式发布，两套前端继续独立发布`

## 一、产品边界

```text
数据中台：公司总档案室
项目协同：单个项目作战室
```

两套前端保持独立域名、独立导航和独立发布：

- `datahub.zhuoyusmart.top`：数据中台前端。
- `collab.zhuoyusmart.top`：项目协同前端。

两套产品共用一个统一后端发布包和同一套 MySQL/对象存储业务底座，但只能由一个受控发布流程更新正式后端。

## 二、为什么当前发生覆盖

当前数据中台 main 与 collaboration worktree 分别构建了不同 JAR，却共用：

- 端口 `8080`
- launchd 标签 `com.zhuoyu.datahub.backend`
- 同一个共享数据库

因此一条开发线部署后会覆盖另一条线。健康检查只能证明“某个 JAR活着”，无法证明两边能力同时存在。

## 三、目标结构

```text
datahub.zhuoyusmart.top ── 数据中台静态前端 ─┐
                                              ├─ 统一后端 JAR :8080 ─ MySQL / MinIO / Station
collab.zhuoyusmart.top  ── 协同静态前端 ─────┘
```

统一后端 JAR必须同时包含：

- 数据中台的 core、master-data、data-steward、work-center、visualization-adapter。
- 项目协同的 delivery-collaboration 模块与安全会话接口。
- 完整 Flyway V1-V48 迁移档案。

两个前端不复制项目、文件或模型，只通过各自命名空间的 API使用同一业务底座。

## 四、Git 与分支规则

1. `main` 是唯一生产发布基线。
2. 数据中台与协同功能都必须从最新 main 拉短期 `codex/*` 分支。
3. 功能分支不得直接部署正式 8080，也不得修改正式 launchd。
4. 后端改动必须先通过 PR/受控合并进入 main，才能生成正式统一 JAR。
5. `collaboration-frontend/**` 与 `frontend/**` 可独立构建和发布，但后端 API契约必须先在统一 JAR中存在。
6. 长期 collaboration worktree 只作为历史开发来源，完成整合后不再独立占用生产运行包。

## 五、本地端口与数据库隔离

| 用途 | 端口 | 数据库 | 是否允许覆盖正式服务 |
| --- | --- | --- | --- |
| 正式统一后端 | 8080 | 共享正式库 | 仅 main 发布流程 |
| 数据中台功能分支 | 18080 | 临时/克隆库 | 否 |
| 项目协同功能分支 | 18081 | 临时/克隆库 | 否 |
| 葛兰岱尔 Station | 18086/18087 | 独立服务 | 不变 |

功能分支默认使用临时数据库或正式库快照，不得让 Flyway 自动推进共享正式库。需要验证正式库时只做无副作用 validate/只读检查。

## 六、数据库迁移规则

1. 新迁移版本由主 agent 在任务图中集中预留，禁止不同分支自行抢同一 V 编号。
2. 已在共享库执行的迁移文件不得修改、改名或删除。
3. PR 合并前必须同时验证：当前共享库 validate、临时空库从零迁移。
4. 数据中台与协同模块共用一条 Flyway 历史，不再各自维护一份不完整迁移目录。

## 七、统一后端基线：INT-BE-1

`INT-BE-1：数据中台与项目协同统一后端基线`

交付步骤：

1. 从当前 main 创建短期集成分支。
2. 只整合 collaboration 后端模块、必要父 POM/配置和 API契约，不混入未验收业务功能。
3. 保留 main 的 M3Y-2A、对象存储、文件访问和 BIM 能力。
4. 在隔离端口 18080 和临时数据库启动统一 JAR。
5. 同时验证数据中台与协同 OpenAPI、登录、单项目会话、M3Y-2A、file-access、BIM票据。
6. 生成统一 release manifest，记录 Git commit、JAR SHA-256、两套前端 commit 和迁移最高版本。
7. 隔离候选已于 2026-07-17 验收通过；同日经用户单独批准执行 INT-BE-R1，统一 JAR 已切换到正式 `8080`，旧 collaboration G1 JAR 与 launchd 配置已保留用于回滚。

## 十、正式运行基线

- 正式后端唯一来源：`main`。
- 正式 JAR：`delivery-app-unified-int-be-r1-f38a255-2d48c331526c.jar`。
- 正式 JAR SHA-256：`2d48c331526c8786d5d473d7ad207e0e3cc0203410b16e372e06f7324b15f6c7`。
- 正式端口：`8080`；Flyway 最高版本：`V48`。
- `datahub.zhuoyusmart.top` 与 `collab.zhuoyusmart.top` 仍使用各自独立静态前端，但共同访问该统一后端。
- 后续任何共享后端变更都必须先合入 `main`，在隔离端口和隔离库完成双端回归，再由主 agent 执行正式 rollout。

## 八、前端发布顺序

协同后端安全底座已上线，因此最新协同前端和数据中台入口可以作为独立静态发布批次处理，但必须满足：

1. 先备份两套当前静态包。
2. 分别发布 `frontend` 与 `collaboration-frontend`，禁止互相覆盖目录。
3. 使用真实内部员工和隔离外部测试账号验证登录、项目大厅、项目锁定、团队、BIM。
4. 不宣传尚未实现的任务、审批、问题整改和完整团队管理。

## 九、完成后的开发方式

每个功能批次只负责一个模块：

- 数据中台功能：改对应 datahub 模块和 datahub 前端。
- 协同功能：改 `delivery-collaboration` 和 collaboration 前端。
- 共享身份、文件票据、模型票据：作为共享契约批次，必须同时回归两端。

这样两套产品视觉和流程可以独立演进，但数据库、文件、模型和权限底座始终只有一份。
