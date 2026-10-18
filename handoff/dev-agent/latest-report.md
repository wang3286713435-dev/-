# UX4-USABILITY-1 前端可用性收口报告

更新时间：2026-07-27（Asia/Shanghai）

## 结论

- 数据质量默认页改为真实治理工作清单，不再把请求失败展示成“全部为零”；当前可见口径为项目 `16`、待治理 `303`、治理中 `0`、源不可用 `10`。
- 对象存储默认页收敛为状态、覆盖率、核心数量、当前任务与项目进度；当前覆盖率按有效文件口径显示为 `95.17%`，旧 Wave、历史跑批和底层诊断保留在超级管理员诊断路由。
- 登录在凭据通过后先进入平台壳层，用户资料异步补齐；一级页面预取、路由进度条和按用户隔离的页面快照已接入。
- 数据质量操作改为业务语义：确认移动、独立副本、软退役重复台账、源恢复复查和暂缓处理；“重新检查”不再冒充治理完成。
- 本批只修改前端、专项脚本和本报告；未修改或重启后端、数据库、MinIO、NAS、对象化队列或 Worker。

## 浏览器证据

- 登录至项目管理路由：`1151ms`；平台壳层可见：`1224ms`。
- 数据质量壳层：`353ms`；真实治理数据：`1139ms`。
- 对象存储壳层：`971ms`；项目进度数据：`3264ms`。
- 从其他菜单返回对象存储并恢复快照：`94ms`。
- 桌面与 `390px` 手机视口横向溢出均为 `0px`；对象存储展示 `16` 个项目。
- 冷态复验曾出现一次约 `30s` 的后端鉴权抖动，立即热态复验恢复上述结果；前端已避免以空白页等待，并未把该后端抖动包装成前端完成。

## 验证

- `corepack pnpm --dir frontend build`：通过；仅保留既有大 chunk 警告。
- `bash scripts/dev/check-ux4-frontend-usability.sh`：通过。
- Playwright 桌面/手机浏览器专项：通过。
- `bash scripts/dev/check-m3g8-object-first-read-fallback.sh`：`PASS=7 FAIL=0`。
- `git diff --check`：通过。
- Phase2 file-access 旧脚本未纳入通过结论：共享环境中的 `delivery.engineer` 测试凭据已漂移，脚本在登录阶段失败；本批未重置正式账号。

---

# MINIAPP-V1统一登录与移动上传隔离候选报告

更新时间：2026-07-26（Asia/Shanghai）

## 结论

- 已将微信已核验手机号收紧为“只匹配已有公司员工账号”；未匹配时返回
  `MOBILE_IDENTITY_PHONE_NOT_FOUND`，不自动注册新账号。
- 已将照片 / PDF 移动上传接入现有 DataHub 项目权限、文件台账、active object
  version、MinIO、事件与审计链路，没有建第二套文件库。
- `FIELD_UPLOAD_INBOX` 界面名统一为“移动端上传”：旧“现场上传”原地改名并保留
  目录 ID / 文件；仅路径与显示名均精确匹配的唯一普通同名目录可安全绑定；
  重名、多候选或名称不一致均失败关闭。
- 保留 `field_upload.available` + `source=MOBILE` + `mobile.file.upload`
  三项跨端可追溯语义。
- 隔离候选已验证通过，但本报告不代表正式发布或微信真机验收完成。

## 主线窄提交

- `acb6d3cf`：已确认的小程序 V1.0 设计规格。
- `d93f8a26`：已确认的小程序 V1.0 实施计划。
- `4c5d9807`：正式登录与上传交接报告。
- `a25d94d1`：微信手机号只绑定已有员工账号的后端收紧。
- 候选 `f478d074` 已评审；由于 DataHub `main` 不承载 `miniapp/**`
  产品树，未把整个小程序目录加入 DataHub，后端等价窄修正已落为 `a25d94d1`；
  小程序消费侧仍应在其自身分支精确同步 `f478d074`。

## 隔离真实验收

统一 JAR 只运行于 `18187 + fresh MySQL + 一次性 MinIO + ClamAV`：

- 统一 JAR SHA-256：
  `373fc55c76b020c74ce76a049d0de1325a57c637f3ab79c7250039179536bece`。
- fresh 隔离库迁移到当前源码最高 `V66`，共 `63` 条成功迁移。
- 一张 PNG 和一份 PDF 均进入 `AVAILABLE`，并生成唯一“移动端上传”目录。
- 重复同一 `Idempotency-Key` 复用原 `uploadId/fileId`，不重复创建文件或对象。
- 普通员工跨项目上传被隐藏式拒绝，无跨项目写入。
- 两个文件均有 active `OBJECT_STORED / COMPLETED` 对象版本，文件与对象的
  size/checksum 一致，MinIO 实际字节和 offset Range 均可读。
- EICAR 安全测试文件经 ClamAV 返回 `422`；只留拒绝状态，没有文件台账、
  active 对象或可用隔离对象残留。
- OpenAPI 已包含 multipart 移动上传路由，API / 响应不返回 NAS 路径、bucket、
  object key、storage URI、密钥或 SQL。

## 重要修复

首次隔离运行暴露出 `StorageProperties` 会无条件用本机私密 MinIO 文件覆盖显式
候选配置。两个隔离测试对象曾被误写到 NAS 侧 MinIO，已依候选台账定位并精确
删除，未修改正式文件台账或 NAS 文件。现已改为“JVM 系统参数 / 环境变量优先，
本机私密文件只提供缺省值”，并新增回归测试。修复后重建 fresh 候选，所有候选对象
只存在于一次性 MinIO，正式 MinIO 中不存在候选对象。

## 工程验证

- 后端完整 Reactor：`805` 项，`0` 失败，`0` 错误，`13` 条件跳过。
- 移动上传聚焦测试：`25/0`，另有目录与配置末轮安全门禁 `10/0`。
- `StorageProperties` 显式配置优先级回归：`2/0`。
- 正式 `8080` PID/JAR/SHA 和正式 Flyway 指纹在验收前后一致；对象化 Worker
  未停止、未替换。
- `18187`、fresh MySQL、一次性 MinIO / ClamAV、候选凭据和夹具均已清理。

## 发布裁决

当前是 **隔离候选 GO，正式发布 NO-GO**：

1. `V62`、`V63`、`V64` 仍分别保留给 M3Y-5C、M3Y-6 和 FM shared ledger，源码未落地；
   Flyway 技术上允许 fresh 候选跳号迁移，但正式发布不应带着预留缺口前进。
2. 微信真实 AppID / 后端 AppSecret、`datahub.zhuoyusmart.top` 合法域名、正式 ClamAV
   和真机体验版门禁仍未完成。
3. V1.0 已确认范围为现场照片与 PDF；Office / CAD / 任意普通文件类型尚未经安全
   白名单和真机验收，不在本候选中冒充可用。

---

# M3Y-5B-F2 超大历史文件自动对象化窄补丁

更新时间：2026-07-24（Asia/Shanghai）

## 结论

- 已将后台队列单文件业务安全上限明确为 `16 GiB`，可覆盖当前约
  `13.9 GB` 的最大历史文件，同时不采用 MinIO `5 TiB` 理论上限作为业务额度。
- 普通任务总容量仍受 `4 GiB` 上限约束。
- 单个文件超过普通任务容量、但未超过 `16 GiB` 时，可以作为唯一文件单独入队；
  选中后立即停止本批规划，不与其他文件混排。
- Autopilot 与管理员后台队列复用同一批次准入策略。
- 实际上传继续复用现有 `StorageMultipartUploadPolicy`、流式 checksum、上传后
  size/checksum 校验、lease 心跳、失败池和 active object version 幂等逻辑。
- 未启动、停止或替换正式 `8080`；未访问或修改正式数据库、MinIO、NAS；
  未执行任何真实超大文件迁移。

## 变更范围

- `StorageMigrationApplicationService.java`
- `StorageObjectificationQueueCapacityPolicy.java`
- `StorageObjectificationQueueCapacityPolicyTest.java`
- `scripts/dev/check-m3y5b-f2-large-history-objectification.sh`
- 本开发报告

未修改 `frontend/**`、Flyway、`docs/**` 或 `handoff/test-agent/**`。

## 验证

- M3Y-5B-F2 专项：`PASS=7 FAIL=0`
- `delivery-data-steward` 全部单元测试：`64` 项通过，`0` 失败
- 后端统一 Reactor 构建：`10/10` 模块 `BUILD SUCCESS`
- `git diff --check`：通过

本提交只解决“超大文件永远无法入队”的代码缺口，不代表这 19 个真实文件已经完成
对象化；真实迁移仍需由主 agent 在正式 Worker 灰度和运行门禁下执行。

---

# FM-0 / MAIN-DETAIL-CONTRACT 裁决补充报告

更新时间：2026-07-24（Asia/Shanghai）

## 结论

- 新增安全文件详情契约：
  `df19fa5ec755bffb4a22d49e005269b0f86de1c8`
- 固定同步顺序：
  `9b9a96fb -> ae795770 -> df19fa5e`
- 已冻结只读文件详情端点：
  `GET /api/collaboration/projects/{projectId}/files-v2/files/{fileId}`
- `UnifiedFileDetail` 只包含业务可用字段和当前项目资源权限，不包含真实 NAS 路径、
  bucket、object key、storage URI、checksum、数据库行、token、secret 或 SQL。
- FM-1 仍只允许修改 `collaboration-frontend/**`。真实 endpoint 和
  `LEGACY_HYBRID` 句柄解析等待 main-owned `MAIN-QUERY-1`；当前只能做 typed read port
  与内部 mock，不能表述为真实联调完成。

验证：

- Java 窄契约：`6` 项通过。
- TypeScript 契约：`4` 项通过。
- TypeScript typecheck：通过。
- 后端 9 模块完整 Reactor：通过，零失败。
- `git diff --check`：通过。
- 正式 `8080`：`UP`。
- launchd `com.zhuoyu.datahub.backend` PID：`7320`，未重启。

边界：

- 未切换或重启正式 `8080`。
- 未推进 Flyway、正式数据库或 MinIO。
- 未修改对象化 Worker、Storage、前端产品代码或公网。
- 未纳入并行测试 agent 文件。

详细裁决：

- `handoff/main-agent/fm0-unified-file-manager-adjudication.md`
- `handoff/main-agent/miniapp-main-base-contract-adjudication.md`

---

# FM / MINIAPP MAIN-QUERY-CONTRACT 只读查询契约报告

更新时间：2026-07-24（Asia/Shanghai）

## 结论

- 基础契约：`9b9a96fb6973ea869d72bd779e27c5ae3e8ef5b2`
- 只读查询契约：`ae7957700736c2e9076975b82dd896dc6681786b`
- 同步顺序固定为：`9b9a96fb -> ae795770`
- 已冻结目录懒加载、当前目录/子树/全项目搜索、不透明 cursor 分页、
  `CANONICAL / LEGACY_HYBRID` 身份模式和浏览条目 DTO。
- FM-1 仍只改 `collaboration-frontend/**`；真实只读 endpoint 及旧台账句柄解析
  由 main-owned `MAIN-QUERY-1` 独立实现。

验证：

- 后端 9 模块完整 Reactor 测试通过。
- `delivery-shared` 契约测试：4 项通过。
- `delivery-app` OpenAPI 契约测试：1 项通过。
- TypeScript 契约测试：3 项通过。
- TypeScript typecheck：通过。

边界：

- 未切换正式 `8080`。
- 未推进正式数据库或 MinIO。
- 未修改对象化 Worker、Storage、Flyway 或前端产品代码。
- 契约存在不代表 endpoint 已经实现或可发布。

---

# MINIAPP MAIN-BASE / MAIN-CONTRACT 共享契约冻结报告

更新时间：2026-07-23（Asia/Shanghai）

## 结论

- `MAIN_BASE_SHA`：`bd73249a04d15268a6535058b1dd163b2891ba66`
- `MAIN_CONTRACT_SHA`：`9b9a96fb6973ea869d72bd779e27c5ae3e8ef5b2`
- 小程序分支只允许同步 `9b9a96fb`，禁止整体合并历史。
- 已冻结 8 个不透明稳定资源 ID、13 个文件动作、`FILE:<ACTION>` 权限码和 11 个不泄露资源存在性的错误码。
- Java 共享 DTO 位于 `delivery-shared`，OpenAPI 位于 `delivery-app`，TypeScript 生成契约位于 `packages/platform-contracts`。
- 本批不新增迁移；V59 保留给 miniapp DB-0，V60-V64 继续按 M3Y/FM 裁决分配。

验证：

- `delivery-shared` 契约测试：3 项通过。
- `delivery-app` OpenAPI 契约测试：1 项通过。
- TypeScript 契约测试：2 项通过。
- TypeScript typecheck：通过。
- 正式 `8080` 健康为 `UP`，launchd PID 仍为 `7320`。

详细裁决：

- `handoff/main-agent/miniapp-main-base-contract-adjudication.md`

边界：

- 未切换正式 `8080`。
- 未推进正式数据库或 MinIO。
- 未发布公网。
- 未修改正在运行的 M3Y Worker 文件。
- 未纳入并行测试报告改动。

---

# M3Y-4R 正式 24h Worker 与 FM-0 裁决报告

更新时间：2026-07-23（Asia/Shanghai）

## 1. M3Y-4R 结论

正式平台已进入安全、可观察的 24h 自动对象化运行状态，但尚未全量对象化完成。

- 正式产品提交：`848b5247`
- Flyway：`V58`
- JAR SHA-256：`8cbdc7c111dff760e7ecc9460215b651e68d8bbd539f769847f2d1b934c2f01b`
- 运行方式：launchd `com.zhuoyu.datahub.backend`
- 一小时观察结束 PID：`7320`
- 受控灰度：新增 `111` 个对象，失败 `0`
- 一小时观察：新增 `124` 个对象，失败增量 `0`
- 一小时处理：`9,444,054,732` bytes，约 `2.50 MiB/s`
- Range、checksum、active object version、幂等和 NAS 原文件不变抽检通过
- MySQL、NAS 挂载、NAS 侧 MinIO 和容量门禁正常

观察期 Worker 持续续批，lease 和心跳正常，项目熔断保持关闭。Autopilot 保持 `RUNNING`，已建立每天 09:00 的只读夜间复查。

正式运行记录：

- `handoff/main-agent/m3y4r-24h-worker-formal-rollout.md`

## 2. 当前快照

2026-07-23 22:49 左右，Autopilot 权限范围内：

- 有效分母：`78,903`
- 已对象化：`55,908`
- NAS_ONLY：`22,995`
- 覆盖率：`70.86%`
- 可继续候选：`2,335`
- 失败池：`89`
- 源不可用：`3,989`

有效状态可能因历史失败池和治理项显示 `DEGRADED`，但配置状态、当前任务和心跳仍为正常运行。不得把这一状态表述为全平台已经完成。

## 3. FM-0 裁决

- 已以单提交方式纳入确认规格 `093d42e6`，未合并旧协同分支历史。
- 已纳入 DataHub 安全进入 Collab 的窄提交 `a2cf00f5`。
- 已纳入 Collab 返回 DataHub 的窄提交 `17311923`。
- 统一文件管理器共用 DataHub 的目录、文件、revision、回收站和 MinIO 对象，不建立 Collab 第二套台账。
- FM-1 只读前端允许并行；上传、canonical 目录、逻辑写命令和物理清理继续分别受 M3Y-5B、5C 和 6 阻塞。
- `NAS_ONLY` 统一为台账可见、用户内容和写操作拒绝；对象缺失进入 `OBJECT_REPAIR_REQUIRED`，不静默回退 NAS。
- V59 保留给小程序；V60-V63 分配给 M3Y-5A2/5B/5C/6，V64 分配给 FM shared ledger。

详细裁决：

- `handoff/main-agent/fm0-unified-file-manager-adjudication.md`

## 4. 边界

- Worker 未中断，正式 8080 未因 FM 裁决再次切换。
- 未修改正式数据库迁移、正式 MinIO 对象或 NAS 原文件。
- 未把小程序产品代码、V59 或旧协同分支宽历史混入本次 FM-0。
- `handoff/test-agent/current-prompt.md` 和 `handoff/test-agent/latest-report.md` 的并行改动未纳入本批。

---

# COLLAB-BIM-V1A 主线窄合入与统一 JAR 候选报告

更新时间：2026-07-23（Asia/Shanghai）

## 1. 结论

已按批准白名单完成协同 BIM-V1A 主线集成，未合并协同旧分支全量历史：

- 已保留主线共享前置：`82fe2732` / `97d300c3` / `c92cab3c`；
- 第四项对象 key 前置已由主线等价或更新实现覆盖，未重复摘取宽改动；
- 已摘取协同候选 `4cf494ddb0a0f7883108b87e4a8095a0535f6a7d`，主线落点为 `dc0feda7`；
- 已补齐模型查询 Gateway、上传目标 Gateway、上传完成 Gateway；
- 上传完成现在于单个事务中生成逻辑文件、模型、不可变版本、对象版本绑定和审计；
- 模型下载在签发与真实打开时都重新校验 `FILE:DOWNLOAD + BIM:DOWNLOAD`；
- 模型版本返回真实上传人显示名，不使用过时前端文案。

本结论仅表示主线候选已通过隔离验证，**不代表已发布**；正式 `8080`、正式数据库与静态站点均未切换。

## 2. 真实集成验证

统一 JAR 只运行于 `18184 + 隔离 schema + 受限数据库账号 + 一次性 MinIO`。

| 验证项 | 结果 |
| --- | --- |
| INT-BE-1 统一候选 | `PASS=34 FAIL=0` |
| V55-V58 共享基础契约 | `PASS=14 FAIL=0` |
| 协同 BIM 主线真实集成 | `PASS=19 FAIL=0` |
| 后端完整 Reactor 测试 | 9 模块全部通过；collaboration `412` 项，app `15` 项 |
| 数据中台前端 | 构建通过，仅既有 chunk warning |
| 协同前端 | 构建通过 |
| M3G-8 对象优先读取 | `PASS=7 FAIL=0` |
| Phase2 file-access | `PASS=18 FAIL=0` |
| 差异格式检查 | 通过 |

真实上传验证使用极小 IFC 测试文件，已确认：

1. `prepare -> content -> finalize` 真实落库和对象存储；
2. 重复 finalize 返回同一 `modelId/revisionId`；
3. 一次上传只生成 `1 file / 1 model / 1 revision / 1 active object version`；
4. 新版本保持 `PROCESSING`，不会冒充 `READY`；
5. 隔离库中临时撤掉 `BIM:DOWNLOAD` 后，旧票据与新票据均返回 `403`；
6. 恢复权限后，固定版本对象受控 `Range` 读取返回 `206`；
7. API 未返回 NAS 路径、bucket、object key、token 或 secret。

## 3. 额外发现与修复

真实 SQL 验证发现三处文本块拼接缺少空格，会产生 `WHEREproject_id` / `WHEREr...` 非法 SQL。已在以下仓储中修复，并由真实上传链路复验：

- `JdbcModelUploadSessionRepository`
- `FileRevisionRepository`
- `RevisionObjectRepository`

INT-BE-1 中 518 治理预览在 NAS 冷响应时可超过 120 秒，候选等待上限调整为 300 秒；依然超时时仍 fail-closed，未放宽业务门禁。

## 4. 正式环境保护与清理

验证前后正式运行指纹保持不变：

```text
8080 PID: 91558
JAR: /Users/vc/.zhuoyu-delivery/deployments/delivery-app-unified-m3y4-e753224-530a54a426da.jar
SHA-256: 530a54a426da3c2adebdbacd71ea157402a5527d709e66670935a4ee93f17dc9
health: UP
formal Flyway max: V51
project 518 reconciliation batch: 0
```

清理结果：

- `18184` 候选监听：0；
- `delivery_int_be1_*` schema：0；
- `intbe1_*` 候选账号：0；
- 一次性 MinIO 容器：0；
- 临时上传、session、权限夹具：随隔离环境销毁；
- 正式数据库、正式 MinIO、NAS、正式静态站点：未修改。

## 5. 提交边界

只应提交本批后端适配、共享 DTO、权限、单元测试、INT 等待修正、新隔离集成脚本和本报告。

不得纳入：

- `handoff/main-agent/m3y-nas-ledger-objectification-closure-plan.md`
- `handoff/main-agent/m3y5a2-dynamic-nas-source-objectification-plan.md`
- `handoff/test-agent/current-prompt.md`
- `handoff/test-agent/latest-report.md`

---

# M3Y-5A-F2 验收门禁收口报告

更新时间：2026-07-22（Asia/Shanghai）

## 1. 结论

M3Y-5A-F2 已完成。两支验收脚本现能在正式对象化 worker 持续运行时，准确区分后台正常推进与验收越界：

- 正式登录审计在完整复验窗口内保持不变；
- 后台 worker 的 `storage.migration.*` 等正常审计不再被误判为候选写入；
- M3Y-4 公平巡检在隔离候选中稳定达到 `mapping_marks=3:3`；
- 候选环境和全部临时资源已清理；
- 未修改 Java、Vue、Flyway、正式部署或产品业务逻辑。

本报告用于 M3Y-5A 验收收口，不代表 V55 已发布到正式数据库。

## 2. 门禁修复

### M3Y-5A 正式审计边界

`check-m3y5a-object-primary-logical-directory.sh` 的正式审计指纹改为只覆盖 `action_code='core.auth.login'`：

- 最近 100 条登录审计数量；
- 登录审计最大 ID；
- 登录审计稳定字段摘要。

原因是正式对象化 worker 正在持续运行，会合法写入迁移任务和迁移审计。比较整个审计表或对象化业务表会把正常后台推进误判为候选污染。候选脚本仍禁止调用正式登录接口，正式 Flyway、518 保护数据、8080 运行指纹和登录审计均必须保持不变。

### M3Y-4 隔离候选稳定性

`check-m3y4-auto-enqueue-coverage-closure.sh` 增加以下隔离测试约束：

- 正式快照只比较稳定控制数据，不比较 worker 正在推进的全局对象数量和自增值；
- 候选 cleanup 以端口、schema、账号、状态文件真实清理结果为准；
- 恢复巡检证据后显式触发候选 Autopilot tick；
- 运行公平性夹具前，只在隔离 schema 清理克隆得到的活动 job/lease，防止其占用测试队列；
- 三个预期项目、前三个项目集合及 `mapping_marks=3:3` 必须在同一轮询窗口内同时满足。

## 3. 动态验证

所有写测试只运行于 `18184 + 隔离 schema + 受限数据库账号 + 一次性 MinIO + /tmp`。

| 验证项 | 结果 |
| --- | --- |
| INT-BE-1 隔离候选 | 每次 `PASS=34 FAIL=0` |
| M3Y-5A | `PASS=29 FAIL=0` |
| M3Y-4 全新候选 A | `PASS=30 FAIL=0` |
| M3Y-4 全新候选 B | `PASS=30 FAIL=0` |
| M3Y-3 | `PASS=27 FAIL=0` |
| M3Y-2B | `PASS=52 FAIL=0` |
| M3Y-1 | `PASS=47 FAIL=0` |
| M3X-Q | `PASS=43 FAIL=0` |
| M3G-8 | `PASS=7 FAIL=0` |
| Phase2 file-access | `PASS=18 FAIL=0` |
| 候选 cleanup | 每次 `PASS=4 FAIL=0` |

M3Y-3 同时通过 2 GiB 流式对象化、失败池、有限重试、项目级熔断、幂等 active object version 和受控 Range 读取。

## 4. 正式环境保护证据

复验前后以下指纹保持一致：

```text
8080 PID: 91558
JAR: /Users/vc/.zhuoyu-delivery/deployments/delivery-app-unified-m3y4-e753224-530a54a426da.jar
SHA-256: 530a54a426da3c2adebdbacd71ea157402a5527d709e66670935a4ee93f17dc9
Flyway: V51 / success=1
core.auth.login max id: 10925436
core.auth.login digest: e7d4dbf9db43084368704ab11f0246c7ec22dbe45d81fba452ed1245f3fc73b1
project 518 files: 7695 active / 7695 total
project 518 reconciliation batches: 0
```

正式后端健康检查为 `UP`，正式前端 `5173` 返回 HTTP 200。未暂停、继续、tick、取消或修改正式 Autopilot。

## 5. 清理结果

- `18184`、`18185`：无候选监听；
- `delivery_int_be1_*` schema：0；
- `int_be1_*` 受限账号：0；
- M3Y/INT-BE 一次性容器：0；
- 候选状态目录、screen 和 `/tmp` 夹具：0；
- 正式 NAS、MinIO 业务对象、静态站点和部署配置未修改。

## 6. 修改范围

本批只修改并暂存：

- `scripts/dev/check-m3y5a-object-primary-logical-directory.sh`
- `scripts/dev/check-m3y4-auto-enqueue-coverage-closure.sh`
- `handoff/dev-agent/latest-report.md`

未纳入主 agent 草稿、测试 agent 交接文件、Hermes 文档或 `tmp/**`。
