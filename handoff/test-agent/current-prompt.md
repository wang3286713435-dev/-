# M3Y-2B 测试 Prompt：人工确认软退役

只验收 M3Y-2B 的“人工确认、小批原子软退役、回滚和共享后端隔离安全”。不得在真实项目 518 执行软退役。

## 1. 范围与前置

1. 阅读 `handoff/main-agent/m3y2b-ledger-soft-retirement-plan.md`、开发 prompt 和开发报告。
2. 检查改动只涉及 M3Y-2B 后端、V49、既有数据质量页/API、专项/隔离脚本和报告。
3. V47 或更早迁移被修改、真实 8080 被替换、真实 518 被写入，直接判 P0。
4. 记录正式 `8080` PID/JAR/SHA、正式库 Flyway 和 518 batch/item/file 关键计数。

## 2. 隔离候选

- 使用候选端口 `18185`、隔离 schema 和受限临时账号。
- 验证候选账号不能访问正式 schema。
- 测试结束清理端口、schema、账号、凭据和状态文件。
- 测试前后正式 `8080` 与正式库快照必须一致。

## 3. 功能与安全必验

1. V49 在当前库 validate；临时干净库可从零迁移。
2. 普通用户、交付工程师、项目管理员访问 M3Y-2B 查询和写接口均为 403。
3. 只有合规 `UNIQUE` 条目可标记 `APPROVED`。
4. `SOURCE_MISSING_PENDING`、`SOURCE_UNREADABLE`、`AMBIGUOUS`、`NO_MATCH`、存在任一业务引用或 blockCode 的条目无法批准和执行。
5. 空选择、重复 itemId、101 条、`confirmed=false`、过期 batchVersion、非法 requestId 被拒绝。
6. retire-preview 不修改 batch/item/file/execution 业务状态。
7. 执行采用全有或全无；一条状态漂移时整批不产生部分退役。
8. 成功执行仅将旧源记录标记 `SOURCE_RETIRED` 并软删除；候选记录、storage 定位、NAS 文件 size/mtime 和 MinIO 对象不变。
9. 相同 requestId 重试幂等，只保留一条 execution 和一组 execution items。
10. 正常回滚恢复执行前状态；新增业务引用、版本冲突或状态漂移时自动回滚被拒绝。
11. 执行、拒绝和回滚都有审计；API/页面无真实路径、bucket、object key、SQL、raw row、token、secret。
12. 数据质量页不新增菜单，合规项可选择，阻塞项不可选择，二次确认和回滚入口可用。

## 4. 必跑

- 后端 clean build
- 前端 build
- 候选健康检查
- `scripts/dev/check-m3y2b-ledger-soft-retirement.sh`
- M3Y-2A `54/0`
- M3Y-1 `47/0`
- M3G-8 `7/0`
- M3X-Q `43/0`
- file-access `18/0`
- INT-BE 数据中台/协同安全回归：登录、项目隔离、跨项目拒绝、伪造 Viewer ticket 拒绝、logout 后票据失效
- `git diff --check`
- `git diff --cached --check`

## 5. 判定

- P0：真实 518/正式库被写入；正式 8080 被替换或停止；NAS/MinIO 物理文件被改变；越权软退役；敏感定位泄露。
- P1：原子性、幂等、100 条上限、乐观锁、回滚、审计、隔离库或任一必跑回归失败；阻塞项可被执行；候选资源未清理。
- P2：不影响闭环的既有构建 warning 或局部视觉问题。

完成后覆盖写入 `handoff/test-agent/latest-report.md`，给出 P0/P1/P2、真实 518 未修改证据，并明确“M3Y-2B 是否可收口”。
