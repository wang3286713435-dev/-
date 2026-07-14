# M3Y-2A-F1 验收 Prompt

## 核心安全断言

1. `SOURCE_UNREADABLE` 即使找到唯一同名同大小候选，也必须是 `BLOCKED`，不能是普通 `PENDING`。
2. `SOURCE_UNREADABLE` 的 block code 必须明确表示需要先恢复源文件可读性。
3. 该条目不能通过 review 接口恢复为 `PENDING`，更不能 apply。
4. `SOURCE_MISSING_PENDING / SOURCE_MISSING_CONFIRMED / SOURCE_RELOCATED_CANDIDATE` 的原草案行为不回归。
5. 四类业务引用阻塞、幂等、分页、审计和超级管理员门禁不回归。
6. 真实项目 518 只能 preview：数据库中不得新增 518 governance batch，不得软退役或改路径。
7. 接口、页面和日志不泄露真实 NAS 路径、storage URI、bucket、object key、SQL、token 或 secret。

## 版本检查

- M3Y-2A 实际迁移应为 `V47`；不得修改已执行的 V45/V47。
- 当前数据库存在但仓库缺少的历史 `V46 collaboration identity` 记录为独立 P2 基线观察项，不因版本号误判 M3Y-2A 迁移失败。
- 共享数据库已被并行协作分支推进到 `V48 collaboration web foundation`。本机运行 jar 可临时包含该已执行迁移资源以保持 8080 可复验，但 `V48` 源文件、`delivery-collaboration` 产品代码及其他协作实现不得进入 M3Y-2A 暂存或提交范围。
- 验收报告需明确区分：M3Y-2A 的正式交付迁移是 `V47`；`V46/V48` 属于并行分支造成的共享数据库环境状态，不代表 M3Y-2A 实现或收口了协作模块。
- 当前库和临时干净库必须均能迁移/启动；干净库允许从 V45 直接进入 V47。

## 必跑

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
git diff --cached --name-only
```

完成后覆盖写入 `handoff/test-agent/latest-report.md`，明确 P0/P1/P2，以及是否可收口 **M3Y-2A**。不得把 2A 通过表述为整个 M3Y-2 已完成。
