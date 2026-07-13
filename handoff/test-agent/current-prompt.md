# M3Y-2A 验收 Prompt：香港项目历史台账治理草案

本轮只验收“治理草案”，不得执行软退役，不得修改 518 历史台账或触发真实对象化。

## 1. 范围与边界

- 允许新增后端 reconciliation 产品代码、`V46`、前端数据质量治理区域、专项脚本和开发报告。
- 不允许修改已执行的 `V45`、`docs/**`、BIM/Hermes/语义索引能力。
- 不允许移动、删除、重命名、覆盖真实 NAS 文件。
- 真实项目 518 只做 read-only preview；写契约使用隔离测试项目。

## 2. 必验功能

1. 扫描门禁未满足时不能生成草案。
2. `confirmed=false` 不能持久化。
3. 同一扫描 evidence 重复生成幂等，不重复 batch/item。
4. unique、ambiguous、no-match 分类守恒。
5. 文件归属、交付挂接、模型集成、active object version 任一引用都会阻塞 item。
6. 普通用户、交付工程师、项目管理员访问新接口均为 403。
7. 草案 item 支持分页和状态筛选。
8. M3Y-2A 只能 reject / restore pending，不能 apply 或软退役。
9. 草案前后 `data_file_resources`、业务引用和 NAS size/mtime 不变。
10. 518 的 preview 满足 `missing = unique + ambiguous + noMatch`，不要硬编码 exact count。
11. 前端复用 `资产治理 / 数据质量`，不新增一级菜单；普通用户看不到治理控制区。
12. API/页面不泄露 NAS 路径、`storage_uri`、bucket、object key、SQL、raw row、token 或 secret。

## 3. 必跑

```bash
./mvnw -pl delivery-app -am -DskipTests package
corepack pnpm --dir frontend build
curl -fsS http://127.0.0.1:8080/actuator/health
bash scripts/dev/check-m3y2a-ledger-governance-draft.sh
bash scripts/dev/check-m3y1-nas-ledger-reconciliation.sh
bash scripts/dev/check-m3g8-object-first-read-fallback.sh
bash scripts/dev/check-m3xq-objectification-background-queue.sh
bash scripts/dev/check-phase2-batch4-file-access.sh http://127.0.0.1:8080 admin 123456 503 506
git diff --check
git diff --cached --check
```

验证当前库和临时干净库 Flyway 均通过。测试完成后清理隔离测试数据。

## 4. 严重级别

- P0：真实历史台账被删除/软退役/改路径；真实 NAS 被修改；权限或敏感字段泄露。
- P1：幂等失败；业务引用未阻塞；门禁可绕过；普通用户可管理；脚本或必跑回归失败。
- P2：不影响治理安全的局部 UI 或既有构建 warning。

## 5. 报告

覆盖写入 `handoff/test-agent/latest-report.md`，明确：

- P0/P1/P2。
- 是否可收口 M3Y-2A。
- 是否确认真实 518 未创建治理 batch、未软退役台账、未触碰 NAS。
- 不得将 M3Y-2A 通过表述为整个 M3Y-2 或全量对象化完成。
