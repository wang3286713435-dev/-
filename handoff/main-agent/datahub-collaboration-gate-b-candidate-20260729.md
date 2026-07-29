# DataHub 与协同平台 Gate B 集成候选交接

记录时间：2026-07-29（Asia/Shanghai）

实施分支：`codex/datahub-collaboration-launch`

当前状态：`GATE_B_CANDIDATE_PASS / FORMAL_RELEASE_BLOCKED / NOT_RELEASED`

> Gate B 的项目讨论、一对一、`@`、已读/未读、幂等、限流、撤权与重新加入周期已完成实现，并通过当前 JAR 的固定隔离功能 episode、30 分钟负载、全后端 reactor 和真实 MySQL 8.4 迁移门禁。这里的 `CANDIDATE_PASS` 只表示“隔离集成候选通过”；上一版正式 JAR 无法可验证地关闭旧 Worker，且本轮日志发生过一条非 Gate-B 本机请求，因此不授权 Gate C、合并 main、灰度或正式发布。

## 1. 当前结论分层

| 层级 | 状态 | 准确结论 |
|---|---|---|
| Gate B 代码与前端 | 已实现 | 项目讨论、一对一、`@`、已读/未读、历史/增量分页、幂等、限流和 3 秒增量拉取已接入真实后端 |
| 固定隔离功能 episode | 已通过 | 已在 `18184 + 13326` 完成两项目、四员工的正向与越权验证 |
| 自动化结果 | 已通过 | DataHub `54/54`、Collab `346/346`、共享契约 `26/26`、后端 `1160` 项零失败；三端类型检查与生产构建通过 |
| 30 分钟负载、全后端、真实迁移 | 待主线复验 | 原候选通过 V1→V75、V71→V75 与正式 V61→V75；合入主线后必须重新验证 V1/V61/V72→V76 |
| 上一版 JAR 回退 | 正式发布阻断 | V61 JAR 可在升级 schema 启动、登录和读取资料，但无法通过环境变量或命令行参数关闭旧 Asset/Objectification Worker |
| Viewer | 独立阻断 | `delivery.collaboration.viewer-enabled=false`；不属于 Gate B 消息缺陷，也不会被 Gate B 通过自动解除 |
| 正式环境 | 未发布、未改动 | 本批没有停止/替换正式 `8080`，没有迁移或写入正式数据库、MinIO |

## 2. 已实现范围

### 2.1 V76 消息台账

- 新增 `collab_conversations`、`collab_conversation_participants`、`collab_messages`、`collab_message_mentions` 和 `collab_conversation_read_positions`。
- 每个项目只有一个项目讨论；同项目、同员工对只有一个一对一会话。
- 消息使用项目内递增序号、不透明 public ID、签名游标和 `clientMessageKey + request_digest` 幂等校验。
- 成员增加 `messaging_episode` 和 `messaging_episode_auth_version`（可理解为“本次成员资格的世代号”及“已处理的授权版本”）。撤权后重新加入会进入新周期；即使回退到只会修改 `auth_version` 的旧 JAR，新 JAR 也会在首次读取时原子补偿新周期，旧 workspace、旧私聊、旧历史和旧已读位置不会“复活”。
- Gate B 只允许 `TEXT`，正文 1–4000 字符；资源卡片和附件仍属于 Gate C。

### 2.2 服务端权限与业务边界

- 每次请求重新校验服务端 Web session、账号版本、项目、成员周期和 DataHub 有效权限；前端 `projectId` 不是授权事实源。
- 一对一的查询、发送和已读同时使用 `project + conversation + participant + episode` 限定；第三人统一得到 404。
- `@` 候选只来自当前项目有效内部员工，服务端重新校验；一对一不接受 mention ID。
- 发送者不产生自己的未读；已读位置单调前进，未读数和“`@我的`”从台账计算。
- 限流默认为单员工每分钟 30 条、10 秒 10 条；触发时返回 429 和 `Retry-After`，不影响其他员工。
- 项目归档后仅保留已有内部成员的历史消息只读能力，不允许新建对话、发送或改写已读。

### 2.3 Collab Web

- 已接入项目讨论、一对一列表、历史上拉、纯文本时间线、`@` 选择器、已读/未读和“提及我的”。
- 发送失败重试复用同一 `clientMessageKey`，防止弱网重复发送。
- 页面可见时约每 3 秒增量拉取；隐藏时停止，恢复可见立即补拉。
- 项目/对话切换会中止旧请求，并用 generation 拒绝晚到响应；失败不推进游标。
- 401、会话失效或撤权后停止轮询并清除当前项目缓存；正文以纯文本渲染，不使用 `v-html`。

### 2.4 安全与集成修复

- `TraceIdFilter` 始终生成新的服务端 trace ID，不信任客户端 `X-Trace-Id`，避免外部文本进入长期审计台账。
- 消息审计只记录项目、不透明会话/消息 ID、操作结果和 trace ID，不记录消息正文、密码、Cookie 或 CSRF。
- CSRF nonce 校验与工作区进入事务已调整为 `READ_COMMITTED`，发送/撤权按固定顺序锁定 core user 和 member，启动票据交换复用同一原子事务；代码、小连接池测试和本轮 100 会话负载均确认 CSRF 并发争用、事务自锁/死锁和嵌套连接耗尽已关闭。
- Flyway 日志级别已降为 `WARN`，本轮指定启动/负载日志未出现 JDBC URL 或凭据值。

## 3. 固定隔离候选与 episode 证据

- 候选 API：`http://127.0.0.1:18184`，仅绑定隔离 MySQL `127.0.0.1:13326`，使用 `preprod` 配置。
- 主线集成候选迁移：V76。
- 完成本轮 30 分钟运行验收的候选 JAR SHA-256：`e87564da309346ee19087660b3bf034468ffb5ce66271a5832b5132445c1a270`。
- 运行中 OpenAPI SHA-256：`0cb0977f6c5a73403a216e06ee71ccee853fdcbe2b66fe91c004bc830bf1a7c5`。
- 未登录请求稳定 401；已认证但无动作权限的员工稳定 403；第三人访问一对一统一 404。
- 项目讨论不串项目；双向并发打开一对一收敛为同一会话。
- 跨项目 `@`、一对一 mention ID、无效 Origin 与缺失/错误 CSRF 均被拒绝且不产生消息。
- 提及收件箱历史/增量游标、未读计数和已读位置单调性已通过。
- 同内容同幂等键只返回原消息；同键不同内容返回冲突；限流返回 429 与 `Retry-After`。
- 撤权后旧 workspace 立即 401、新会话无法进入；重新授权后旧私聊/历史/已读位置不可复活，仅新周期消息可见。

## 4. 最终验收结果

### 4.1 30 分钟正式负载

门禁配置（不是实测结果）为 100 个已登录会话、600 轮三秒增量读取、20 并发发送、20 无效发送和 20 限流探针；候选 Hikari 上限不得超过 10。

- 最终状态：`PASS=13 FAIL=0`。
- 会话数：`100`。
- 实际轮询时长：`2048.186` 秒（约 34.1 分钟）。
- 实际增量读取数：`60000`。
- 增量读取 P95：`0.482055` 秒。
- 发送确认 P95：`0.734062` 秒。
- 无效发送 P95：`0.096748` 秒。
- 限流响应 P95：`0.177476` 秒。
- 401/403 数：`0`。
- Gate B 负载客户端观测的 5xx 数：`0`。候选进程全局日志在负载期间收到一条无法归因于 Gate B 脚本的本机 `share-status` 请求，未注册路由被旧全局异常处理器记录为 500；它未访问消息数据，但正式灰度仍需独占窗口复验。
- 重复/丢失数：`0`；100 个会话均且仅看到 20 条并发消息一次。
- MySQL 连接上限错误增量：`0`；Hikari 连接池未饱和。
- 候选日志脱敏与连接池扫描：`PASS`；本轮指定日志中未出现消息正文、密码、Cookie、CSRF、JDBC URL 或 NAS 地址。
- 正式 `8080` 前后指纹结论：`UNCHANGED`；PID 始终为 `70033`，健康状态始终为 `UP`，正式 JAR 哈希未变化。

### 4.2 全后端 reactor

- 最终状态：`PASS`。
- Tests run：`1160`。
- 实际执行通过：`1127`。
- Failures：`0`。
- Errors：`0`。
- Skipped：`33`（均为需要独立外部环境的条件测试）。

### 4.3 真实 MySQL 8.4 迁移

- 原候选 Fresh V1→V75、V71→V75、正式 V61→V75 均为 `PASS`。
- 主线集成后必须重新执行 Fresh V1→V76、当前主线 V72→V76、正式 V61→V76。
- 原候选 Tests run：`9`（旧编号 V75 迁移 3 项、统一会话撤权 6 项）。
- Failures：`0`。
- Errors：`0`。
- Skipped：`0`。
- 临时 schema 残留：`0`。

### 4.4 Gate B 最终结论

`GATE_B_CANDIDATE_PASS / FORMAL_RELEASE_BLOCKED / NOT_RELEASED`

该结论只允许主代理审阅和后续集成裁决；它不等于已经合并、部署、灰度或正式上线。

## 5. 已批准契约对齐结果

当前候选已经按 2026-07-28 批准规格完成路由对齐：

- `POST /api/collaboration/projects/{projectId}/direct-conversations` 已成为唯一一对一创建路由；旧 `/conversations/direct` 不再注册。
- `GET /api/collaboration/projects/{projectId}/unread-summary` 已提供项目级聚合，不依赖当前会话分页；Web 页面、隔离 episode 和负载脚本均调用该路由。
- `GET /api/collaboration/projects/{projectId}/mention-candidates` 作为辅助查询保留，不替代批准的 8 个业务操作。
- 运行中 `18184` 的 OpenAPI 共包含 9 个 Gate B HTTP 操作（批准的 8 个消息与审计操作，加 `mention-candidates`），共享 TypeScript 契约由该实时 OpenAPI 重新生成并通过 `26/26`。生成器还会递归检查响应 DTO，不允许密码、令牌、Cookie、CSRF、NAS 路径或 MinIO 定位字段进入公开契约。

项目审计查询继续采用显式权限 `COLLAB_AUDIT:VIEW:PROJECT`，没有默认授予任何生产角色。隔离候选仅创建专用审计角色验证正反路径；正式发布前由主中台和产品负责人决定哪一种管理员角色模板持有该权限，禁止为通过页面验收而扩大普通员工权限。

裁决：`APPROVED_ROUTE_CONTRACT_ALIGNED`。

## 6. Viewer 是独立阻断

- 当前真实配置键为 `delivery.collaboration.viewer-enabled=false`。
- Gate B 不签发 Viewer 票据、不开启模型预览、不创建 BIM-LW job/attempt/outbox/READY；BIM-LW Worker 和 Retry 继续关闭。
- Viewer 关闭不阻止对纯消息 Gate B 做独立候选验收，但它独立阻止任何“模型已可预览”或“Viewer 已上线”的结论。
- 后续 Gate C 即使开放模型引用卡片，Viewer 仍关闭时也只能显示元数据和“预览尚未开放”。

## 7. 回退验证与正式发布阻断

上一版正式 V61 JAR 已在原候选隔离 V75 schema 上完成兼容烟测；主线集成后需在 V76 再次验证：

- 验证制品：`delivery-app-object-file-ops-v61-d46bb5f8-76b4471b.jar`，SHA-256 为 `76b4471bbc91b7e15b0f849444ba9606d40deebe286cc9716ae685005297d85a`。
- 旧 JAR 能在原候选 V75 schema 启动，健康检查为 `UP`，登录和 `/api/core/users/me` 读取通过。
- 隔离数据库的资产、对象化和 BIM-LW 队列为空；验证前后 BIM job、attempt、outbox 和 READY 指针均为 `0`，未产生正式环境写入。
- 但是，即使同时设置环境变量和显式命令行参数 `--delivery.asset.job-worker.enabled=false`、`--delivery.storage.objectification.queue-worker.enabled=false`，旧 Asset Worker 与 Objectification Worker 仍会启动。

因此这只能证明“旧程序能够读取升级后的 schema”，不能证明“上一版制品可以安全回退”。正式发布前，主代理必须至少完成下列一种方案并独立验证：

1. 生成一个可验证关闭旧 Worker 的 V61 维护制品；或
2. 建立全局、故障关闭的队列暂停闸门，并证明回退前后不会领取新任务。

在该条件关闭前，状态保持 `FORMAL_RELEASE_BLOCKED`。不得把关闭 Gate B 消息开关当作完整回退，因为 `delivery.collaboration.messaging.enabled=false` 只关闭消息入口，不会关闭旧后台 Worker。

## 8. 正式环境与发布边界

本批只形成隔离集成候选，没有合并 main、没有发布、没有替换正式 JAR/前端静态包，也没有改动正式数据库、MinIO 或网关。

验收完成后，本任务专用候选 API、MySQL 与前端预览进程均已停止；`18184`、`13326`、`15173` 已释放，`zhuoyu-collab-launch-mysql` 临时容器已移除。测试员工、项目和 BIM-LW 台账残留均为 `0`。

正式基线指纹：

- 正式 `8080` PID：`70033`。
- 正式 JAR：`delivery-app-object-file-ops-v61-d46bb5f8-76b4471b.jar`。
- 正式 JAR SHA-256：`76b4471bbc91b7e15b0f849444ba9606d40deebe286cc9716ae685005297d85a`。

这些是候选验收的正式只读基线，不是 Gate B 已发布的证明。30 分钟负载前后，PID、JAR 哈希和健康状态均保持一致。

## 9. 主代理后续顺序

1. 审阅主线集成提交、V76 迁移、运行验收数据和独立 P0/P1 审计结论。
2. 先解决第 7 节的旧 Worker 回退阻断，并以隔离实跑证明回退期间不会领取资产、对象化或 BIM-LW 任务。
3. 安排独占的预发布或正式灰度窗口，避免其他本机请求混入候选日志；重新证明全进程 5xx 为零，而不仅是 Gate B 客户端观测为零。
4. 决定正式角色模板中谁持有 `COLLAB_AUDIT:VIEW:PROJECT`；默认保持无人拥有，属于安全的“关闭”状态。
5. 如决定合入 main，必须在 main 最新基线上重新核对迁移版本，并重跑统一 OpenAPI、三端构建、真实 MySQL 升级和正式环境只读指纹。
6. 通过两项目、四员工、两个工作日灰度后，再由用户单独批准正式发布。Gate C 与 Viewer 继续保持独立门禁，不会因 Gate B 候选通过自动开放。
