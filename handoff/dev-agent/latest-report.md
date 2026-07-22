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
