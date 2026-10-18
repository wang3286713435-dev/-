# M3Y-5A-F1 开发 Prompt：正式零写入门禁与 M3Y-4 公平性回归修复

## 1. 批次定位

M3Y-5A 产品专项已通过 `PASS=29 FAIL=0`，V55 代码候选已提交为 `c3f90ef4`，但独立正式验收不通过：

- P0：M3Y-5A 验收脚本调用正式 `8080` 登录接口读取 Autopilot 状态，向正式 `core_audit_logs` 写入登录审计。
- P1：M3Y-4 公平性回归看到 3 个扫描任务 `SUCCEEDED` 后过早结束等待，此时映射完成标记仍为 `3:2`，未达到 `30/0`。

本批只修验收脚本和报告，不扩展产品能力。默认禁止修改 `backend/**`、`frontend/**`、数据库迁移和正式运行环境。

## 2. 允许范围

只允许修改：

- `scripts/dev/check-m3y5a-object-primary-logical-directory.sh`
- `scripts/dev/check-m3y4-auto-enqueue-coverage-closure.sh`
- 可选新增 `scripts/dev/check-m3y5a-f1-isolation-regression.sh`
- `handoff/dev-agent/latest-report.md`

如果隔离环境证明确有产品缺陷，必须停止并报告，不得自行修改 Java/Vue/Flyway。

## 3. P0 修复：正式环境快照必须零写入

删除 `formal_autopilot_status()` 对以下正式接口的调用：

- `POST http://127.0.0.1:8080/api/core/auth/login`
- 任何需要 token 的正式状态接口

改为只读 SQL 快照，至少读取：

```sql
SELECT autopilot_status
FROM delivery_platform.data_objectification_autopilot
WHERE id = 1;
```

要求：

1. 正式快照只能执行 `SELECT`，不得调用会产生审计、会话、更新时间或登录时间的 HTTP 接口。
2. 快照前后必须比较：
   - `core_audit_logs` 总数；
   - `MAX(id)`；
   - `AUTO_INCREMENT`；
   - 最后若干行的稳定摘要；
   - Autopilot 状态；
   - 原有正式 PID/JAR/SHA、Flyway、项目 518 和静态目录指纹。
3. 任一正式快照不可读时 fail-closed，不得退回正式登录接口。
4. 不删除、回退或清理已经生成的审计记录。
5. 增加静态门禁，证明 M3Y-5A/F1 脚本中不存在对正式 `8080/api/core/auth/login` 的请求。

## 4. P1 修复：等待完整巡检完成边界

M3Y-4 公平性用例必须在同一超时窗口内同时等待：

- `FAIR_SCAN_COUNT=3`；
- `FAIR_MAPPING_MARKS=3:3`；
- 前三个扫描项目集合等于预期三个项目。

不能只看到 `SUCCEEDED=3` 就结束轮询。建议每秒同时查询扫描数与映射标记，直到三项全部满足或超时。

要求：

1. 超时后打印 `expected_set`、`actual_first_three_set`、`succeeded_projects`、`mapping_marks`。
2. 超时仍为 `3:2` 才判失败，不得放宽断言或把 `3:2` 当 PASS。
3. 不通过增加 sleep 固定等待掩盖问题；必须轮询真实完成条件。
4. 使用两个全新隔离候选连续验证 M3Y-4 均为 `PASS=30 FAIL=0`。
5. 若 60 秒内完成标记始终不收敛，再停止并报告产品时序缺陷；不得擅自改 worker。

## 5. 隔离与正式红线

- 当前 `18185` 由 `/Users/vc/.codex/worktrees/549c/数字化交付平台` 的小程序候选占用，不得停止、复用或修改该进程。
- 本轮产品写操作使用空闲的 `18184 + 隔离 schema + 受限账号 + 一次性 MinIO + /tmp`；如端口状态变化必须 fail-closed 并报告，不得自行抢占其他端口。
- 在任何 trap、SQL、fixture 前继续执行候选数据库 fail-closed 绑定。
- 不停止、替换或重启正式 `8080`。
- 不修改正式数据库、正式 Autopilot、项目 518、NAS/MinIO 业务对象、静态站点或代理。
- 不修改 V52-V58，不执行 `flyway repair`。
- 不把 `core_audit_logs` 新增解释成可接受副作用。

## 6. 必跑验证

1. `bash -n` 检查所有修改脚本。
2. M3Y-5A：`PASS=29 FAIL=0`。
3. M3Y-4：在两个全新隔离候选中均为 `PASS=30 FAIL=0`。
4. M3Y-3：`27/0`。
5. M3Y-2B：`52/0`。
6. M3Y-1：`47/0`。
7. M3X-Q：`43/0`。
8. M3G-8：`7/0`。
9. file-access：`18/0`。
10. PLM-1：`11/0`。
11. INT-BE / collaboration：`34/0`，cleanup：`4/0`。
12. 正式 `core_audit_logs` 计数、MAX(id)、AUTO_INCREMENT、摘要及全部保护指纹前后完全一致。
13. 本轮 `18184`、隔离 schema/账号、一次性 MinIO、screen、state 文件和 `/tmp` 夹具全部清理；并行小程序 `18185` 的 PID/JAR/SHA 前后不变。
14. `git diff --check`、`git diff --cached --check` 通过。

## 7. 报告要求

写入 `handoff/dev-agent/latest-report.md`：

- 明确只修了哪两处脚本问题；
- 列出正式审计表前后证据；
- 列出两次全新候选的 M3Y-4 `30/0`；
- 列出 M3Y-5A `29/0` 和全部回归；
- 列出候选资源清理结果；
- 明确 V55 未发布到正式库，M3Y-5A 是否收口仍由测试 agent 与主 agent 判断。

完成后不要创建 commit，只精确暂存本批允许文件并报告。

当前工作区中的 `handoff/main-agent/**` 状态修正、`handoff/dev-agent/current-prompt.md` 和
`handoff/test-agent/latest-report.md` 属于主 agent / 测试 agent 交接证据。开发 agent 不得修改、暂存或覆盖这些文件；
本批只暂存两支脚本、可选 F1 专项脚本和 `handoff/dev-agent/latest-report.md`。
