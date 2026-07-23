# 微信小程序最小上线版 BASE-0 集成裁决

日期：2026-07-23

状态：`BASE-0 COMPLETE / PRODUCT CODE NOT INTEGRATED / NOT RELEASED`

## 1. 固定基线

- `BASE_0_MAIN_SHA=375a5651ab1d1ed5b0994f042931768170ba7811`
- 小程序候选：`codex/miniapp-v1@586a7fde7a9ae1b4fb7a8ef5008e662e26e3afa2`
- 两者共同祖先：`5be2c6bf498fabf7f2841e4da540b8aa3100abdf`
- 本次只完成裁决、只读盘点和当前 main 父 reactor 编译，不合入小程序产品代码。
- 当前 main 父 reactor 9 个模块 `./mvnw -DskipTests package` 通过；`delivery-mobile` 尚未进入 main 和父 reactor，因此这不是小程序统一 JAR 验收。产品重放后必须从父 reactor 重新编译和测试。

## 2. Flyway 迁移裁决

当前 main 的迁移 V1-V58 连续、无重复、无空洞：

| 版本 | 归属 |
|---|---|
| V52 | 小程序移动基础，已在 main，候选 blob 与 main 一致 |
| V53 | 小程序上传加固，已在 main，候选 blob 与 main 一致 |
| V54 | 小程序 BIM 源对象版本，已在 main，候选 blob 与 main 一致 |
| V55 | M3Y-5A 对象主存与逻辑目录 |
| V56-V58 | 协同 BIM V1A |
| **V59** | **本批唯一新迁移：`miniapp_minimum_launch_hardening`，已预留，尚未创建、尚未执行** |

禁止修改 V52-V58。若 Viewer 多文件产物不能由现有表表达，停止任务并重新裁决，不得把第二个迁移偷偷并入 V59。

## 3. 唯一 owner

| 共享热点 | 唯一编辑 owner | 合并规则 |
|---|---|---|
| `StorageService` 与上传对象生命周期 | DataHub 存储/上传 owner（B） | Viewer/移动端只提交冻结接口需求，不直接改实现 |
| `SecurityConfig` | DataHub main agent | 所有移动、协同和运维路由由 main 串行合并 |
| `CollaborationApplicationService` | Collab/Viewer owner（D） | 以当前 main 新 revision/asset/model 结构为底，禁止候选旧实现覆盖 |
| `LightweightJobRepository` | 轻量化/Viewer owner（D） | 移动 API 只消费冻结接口 |
| `collaboration-frontend/**` Viewer | Collab/Viewer owner（D） | 只移植 `/preprod` 和 mobile Viewer 缺失行为 |
| `miniapp/**` | 小程序 UI owner（A） | 不修改 Web Viewer 和共享后端热点 |
| `delivery-mobile/**`、移动契约 | 移动 API owner（C） | Storage/Viewer 通过冻结 Gateway 调用 |
| Flyway 迁移与 V59 | DataHub main agent | 版本分配、空库升级和正式发布均由 main 裁决 |

任何任务需要编辑其他 owner 文件时必须停止并交接，不能通过覆盖或恢复旧文件解决冲突。

## 4. 候选重放白名单

不机械 rebase，不合并整条 `codex/miniapp-v1`，不直接 cherry-pick 大提交。

允许从下列提交按路径提取并重新形成小提交：

| 来源提交 | 允许路径/用途 |
|---|---|
| `9578a13` | `miniapp/**`、`backend/delivery-mobile/**`、`packages/platform-contracts/**`；父 POM、app POM 和 OpenAPI 仅手工窄整合 |
| `06e8adf` | `miniapp/**` 的域名与构建安全配置；正式值必须改为固定 `/preprod` 契约 |
| `26be0c1` | `miniapp/**`、`delivery-mobile/**`、`scripts/dev/check-miniapp*`；V53/V54 已在 main，不再重放 |
| `f7c8fef` | `miniapp/**` 开发身份加载，仅 development 可用 |
| `a87e0d0` | `miniapp/**`、`delivery-mobile/**`、`platform-contracts/**` 的开发密码隔离能力；preprod/production 构建必须移除 |
| `3b478d5`、`0b8709b`、`b53d4c5`、`586a7fd` | 已确认的设计、产品上下文和实施计划文档 |

`4d20779` 不直接摘取；其“上传对象晋升一致性”行为由 Storage owner 按当前 main 重新实现和测试。

以下路径明确禁止从候选覆盖或恢复：

- `backend/delivery-collaboration/**/projectfile/**`
- main 的 `collaboration/file/**`、`assetaccess/**`、`model/**`、`modelupload/**`
- main 的 revision、staged-upload、固定对象版本链
- `collaboration-frontend/**` 整体覆盖
- `backend/delivery-collaboration/pom.xml` 整体覆盖
- 候选版本的 `StorageService`、`SecurityConfig`、`CollaborationApplicationService`、`LightweightJobRepository`
- 候选对 DataHub Web 前端的宽改动

集成落点：后续从本文件固定的 `BASE_0_MAIN_SHA` 建立一次性隔离 worktree，按任务依赖逐个重放白名单路径；每个窄提交验收后再合入 main。不得把旧候选分支重基后整体合入。

## 5. DEAD 清理重放裁决

**批准复用现有 `StorageReconciliationGovernanceController` 作为 DataHub 内网运维入口。** 不新增 `/api/mobile/v1` 清理接口，也不加入微信网关 allowlist。

批准条件：

- 精确路由为 `GET /api/data-steward/storage-reconciliation/mobile-upload-cleanup/dead` 和 `POST /api/data-steward/storage-reconciliation/mobile-upload-cleanup/dead/{artifactId}:replay`。
- 仅核心超级管理员可访问；后端强制 `confirmed=true` 和非空 `reason`。
- `DEAD -> CLEANUP_PENDING` 使用 CAS，清除 lease，并发只能成功一次。
- 返回只含脱敏摘要，不含 bucket、object key、真实路径或凭据。
- 每次操作写审计；摘要或角色路径不一致时拒绝重放。
- 存在 DEAD 时只产生一个去重告警，清理完成后恢复。

若实现不满足任一条件，CLEANUP-1 与小程序上线保持阻断，禁止直接改库。

## 6. 正式环境只读指纹

本次未登录业务账号、未写正式库、未切服务：

- 正式 `8080`：PID `91558`，健康 `UP`。
- 正式 JAR：`delivery-app-unified-m3y4-e753224-530a54a426da.jar`。
- JAR SHA-256：`530a54a426da3c2adebdbacd71ea157402a5527d709e66670935a4ee93f17dc9`。
- 正式数据库：`delivery_platform`，Flyway `51/51 success`，91 张表。
- 正式 MinIO 配置 SHA-256：`b6f88f4b4ed61ac67c1a39a10c16641f0ca5b4063176d6f6da126e995c2c9272`。
- 正式 MinIO 目标指纹：`1dc9a11985a547537dcfc5fc7eca1618b4574990927feca05733990c91f4e8df`，ready HTTP 200；未输出 endpoint、bucket 或凭据。
- 发现旧隔离 schema `delivery_miniapp_v1_candidate_20260720`，不是固定预发布库；BASE-0 只读阶段未删除，后续由环境 owner 单独清理。

## 7. 外部条件盘点

| 条件 | 当前结论 | 责任人/后续 |
|---|---|---|
| 最终企业 AppID 与体验版权限 | **缺失/未验收** | 微信管理员提供，DataHub main agent 只做受控注入 |
| `datahub`、`collab` 双域名 | 根域可达，但 `/preprod` 当前只是与根站相同的 SPA fallback，不是真实隔离路由 | 云端网关 owner 配置并做黑盒验证 |
| `delivery_preprod` | **不存在** | DB owner 建立独立预发布副本，不得复用正式库 |
| `delivery-preprod` | 本机没有该 bucket 的受控配置或存在性证据 | Storage/infra owner 创建并验证隔离；不得使用正式 bucket |
| ClamAV | **不可用**，本机无容器、无 3310 listener | Infra owner 部署；preprod 上传开启时必须 fail-closed |
| Web READY 多文件 MinIO 产物契约 | **部分存在**：已有 derivative/preview、source object version、revision 绑定；尚无 root.glt/分片/纹理完整包的正式 MinIO 清单与 Range 验收 | Viewer owner 冻结契约，Storage owner 实现 Range；完成前阻断 VIEWER-2/真实验收 |

HTTP 200 不能作为 `/preprod` 已部署证据：只读内容哈希显示两个域名的 `/preprod` 与各自根站完全相同。

## 8. 可开工与阻断

BASE-0 完成后可依次开工：

1. `CONTRACT-0`：冻结移动文件可用性和动作契约。
2. `DB-0`：由 main agent 创建唯一 V59，并只在 18184 + 隔离数据库验证。
3. `AUTH-1` 的单元测试、项目隔离和 release build 门禁；真实微信换码仍阻断。
4. `UI-0`：移动视觉令牌和通用状态。
5. `FILE-1`、`FILE-2` 的 MinIO-only 契约与受控票据。
6. `CLEANUP-1`：按本裁决复用治理控制器。

继续阻断：正式发布、真实微信登录验收、真实预发布上传、VIEWER-2、双真机验收。解除条件分别为 AppID、真实 `/preprod`、`delivery_preprod`、`delivery-preprod`、ClamAV 和完整 READY MinIO 产物契约到位。

## 9. 后续统一门禁

- 产品代码只在 `18184` 和隔离数据库验证，不切正式 `8080`。
- V59 必须同时通过 fresh V1-V59 与 V58-V59 升级。
- 父 reactor 必须加入 `delivery-mobile` 后运行测试，不接受子模块旧 SNAPSHOT 假绿。
- 断言 main 中不存在 `collaboration/projectfile/**`。
- DataHub Web、Collab Web、小程序、M3Y、对象优先读取和 file-access 均需回归。
- 每个窄任务独立提交；候选测试通过不等于预发布或正式上线。
