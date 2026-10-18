# DataHub / Collaboration Gate B 主线集成裁决

记录时间：2026-07-29（Asia/Shanghai）

状态：`GO_FOR_FORMAL_RELEASE / NOT_RELEASED`

## 1. 范围与基线

- 主线父提交：`198a8a50429fcbba4071f789b2c83705802fe0bd`。
- 候选来源提交：`b7d56dcd8840b469dcd898bf04af5238a1e3c9d3`。
- 集成分支：`codex/gate-b-main-integration-20260729`。
- 本批只形成隔离发布候选；没有切换正式 `8080`，没有迁移或写入正式数据库、MinIO、NAS，也没有更新公网静态站点。
- Viewer 与 BIM-LW Worker/Retry 继续关闭；Gate C 不在本批范围内。

正式环境只读基线：

- PID：`9690`。
- JAR：`delivery-app-mobile-file-tree-v61-f4204b91-2cbbf810.jar`。
- JAR SHA-256：`2cbbf81005dc5097991937067db4112de6e01d35323a51466166dd5e00a7d673`。
- Flyway：`V61`，失败迁移数为 `0`。
- 健康：`UP`。

## 2. 迁移裁决

主线已有 `V72__lightweight_model_public_share.sql`，候选迁移不得覆盖。四笔 Gate A/B 迁移顺延并冻结为：

1. `V73__collaboration_unified_web_sessions.sql`
2. `V74__collaboration_workspace_session_uniqueness.sql`
3. `V75__collaboration_gate_a_role_permissions.sql`
4. `V76__collaboration_messaging_ledger.sql`

迁移及契约测试、MySQL 集成测试和交接文档已同步到新编号。没有改写任何已经执行或已冻结的迁移。

## 3. Gate B 能力与安全边界

- 项目讨论、一对一会话、纯文本消息、`@`、已读/未读、历史/增量游标、幂等和限流使用真实后端台账。
- 每次请求重新核验 Web 会话、账号、项目、成员资格周期和动作权限；客户端项目 ID 不作为授权事实源。
- 跨项目、一对一第三人、撤权、旧成员周期、错误 Origin/CSRF 均 fail-closed。
- `COLLAB_AUDIT:VIEW:PROJECT` 没有默认授予普通角色，也没有因本次集成扩大授权。
- 消息、Viewer 和 BIM-LW 分别保留独立开关；消息候选通过不会自动开启 Viewer、BIM-LW 或 Gate C。

## 4. 并发缺陷与修复

主线首次隔离验收发现：两个员工同时从相反方向打开同一一对一会话时，成员锁定后仍会执行一次历史授权漂移修复 `UPDATE`，MySQL 可能产生死锁并返回 HTTP 500。

修复采用固定锁顺序后的纯查询复核：

- 新增 `findLockedActiveInternalMember(projectId, memberId)`。
- 写入权限 Guard、目标成员和 mention 的最终复核都使用已经锁定身份的只读查询。
- 历史授权漂移仍只在原有非锁定兼容入口执行，不在写事务锁区内再次更新。
- 增加“不修改历史授权状态”的仓储测试，以及相反方向打开、消息发送和小连接池并发回归。

聚焦回归和修复后的真实并发 HTTP episode 已通过，未再出现死锁或 500。

## 5. 正式回退阻断关闭

上一版 V61 JAR 即使传入关闭参数，仍会实例化并运行旧 Asset/Objectification Worker，不能作为升级后的安全回滚包。本批从 V61 发布父基线制作了维护回滚制品：

- 提交：`a493ad2c5242eb8ff251c83b885446cf36d24fc5`。
- 制品：`delivery-app-v61-maintenance-a493ad2c5242.jar`。
- SHA-256：`84790badc2ba82a21e9ee0e057fb1c02367dd701596d0303ffbb60eba887e033`。
- Profile：`maintenance-rollback`。

该 profile 从 Bean 注册层关闭 Asset job、NAS patrol、对象化 Autopilot、对象化 Queue Worker、Blender 转换和过期上传清理 Worker。隔离 V61 数据库和已升级到 V76 的隔离库都预置了 PENDING/QUEUED 任务，分别运行 15 秒；两次健康均保持 `UP`，队列指纹完全不变，日志中没有 Worker 启动记录。因此回退期间不会由旧程序领取资产、对象化或 BIM-LW 任务。

## 6. 隔离验证

候选运行边界：

- API 仅监听 `127.0.0.1:18184`。
- MySQL 8.4 使用隔离 schema 和受限账号。
- Asset、对象化、模型清理、Viewer、BIM-LW Worker/Retry 全部关闭。
- 正式 `8080`、正式数据库、正式 MinIO、NAS 和网关均不参与。

已通过的功能门禁包括：

- 两项目、四员工的项目隔离与消息正向流程。
- 双向并发创建一对一会话收敛为同一会话。
- 撤权立即失效，重新加入后旧会话、旧消息和旧已读位置不复活。
- `@`、幂等、限流、历史/增量游标和项目审计权限边界。
- 运行时 OpenAPI 生成与 TypeScript 契约一致性检查。

最终证据：

- MySQL 8.4 真实迁移链：fresh `V1 -> V76`、正式 `V61 -> V76`副本、当前 main `V72 -> V76`，以及 `V71 -> V73 -> V74 -> V75`；共 `12` 项 MySQL 集成测试，`0` 失败。初始失败是临时 schema 误用 `utf8mb4_0900_ai_ci`，按正式库的 `utf8mb4_unicode_ci` 重建后全绿，没有修改产品迁移。
- 后端 clean test/package：`1175` 项执行，`0` 失败，`0` 错误，`36` 条依环境跳过。
- DataHub 前端：`54/54`，生产构建通过。
- Collaboration 前端：`346/346`，生产构建通过。
- 共享契约：`26/26`，TypeScript 类型检查通过；运行时 OpenAPI 生成一致性检查通过。
- 隔离功能与安全专项：`PASS=15 FAIL=0`，候选账号、夹具和一次性凭据已清理。
- 30 分钟负载：100 个并发会话、60,000 次读取、20 次写入；读取 P95 `0.425488s`，发送 P95 `0.678330s`，非法请求 P95 `0.120486s`，限流 P95 `0.160786s`。`401/403=0`、`5xx=0`、重复/丢失 `0`，连接池未耗尽，SENT/REJECTED/RATE_LIMITED 审计各增加 `20`。
- 候选统一 JAR SHA-256：`41cbe50a27cd989c7a83d1d303a3a3f6feb67a64f6db6fa254730d4a079556df`。
- 运行时 OpenAPI SHA-256：`498efff025eaee74e09407c8baa804947d35c3e4879960e7f02c21c36e661243`，共 418 条 path、455 个 operation。
- 敏感字段扫描未发现密钥、Cookie、凭据、消息正文、NAS 路径或存储定位泄漏。
- 候选资源已清理：`18184`、`18185`、`13326` 无监听，隔离 schema、账号、容器和一次性凭据已删除。
- 正式环境前后运行指纹一致：PID `9690`，JAR SHA-256 `2cbbf81005dc5097991937067db4112de6e01d35323a51466166dd5e00a7d673`，健康 `UP`，Flyway `61|61|0`，历史哈希 `d8d63d7d7636d3f1b4ada766464b8d0d2e41a55787422090cdaa6186ae1812a8`。候选运行时数据源被脚本强制绑定 `127.0.0.1:13326` 隔离库，不持有正式库凭据。
- 既有 P2：Vite 报告 DataHub 的大 chunk 警告；Flyway 对 MySQL 8.4 给出已支持版本上限提示，MySQL 警告 `VALUES()` 将弃用。均未造成测试、迁移或运行失败。

## 7. 当前裁决

当前裁决为 `GO_FOR_FORMAL_RELEASE / NOT_RELEASED`。这只表示候选包已具备进入正式发布审批的条件，不代表已合并 main、已迁移正式库或已上线。

正式发布仍须在用户再次批准后执行：备份 V61 JAR/LaunchAgent/数据库，暂停正式入队，迁移 `V61 -> V76`，切换统一 JAR，再按 DataHub/Collaboration/队列恢复门禁做灰度。Viewer、BIM-LW 和 Gate C 继续关闭，`COLLAB_AUDIT:VIEW:PROJECT` 继续不做默认授权。
