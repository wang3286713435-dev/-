# M3Y-2A-F1 极短返工 Prompt：不可读源文件必须阻塞

## 问题

主 agent 审计发现：

`StorageReconciliationGovernanceApplicationService` 当前把 `SOURCE_UNREADABLE` 与历史缺失候选一起放入 `GOVERNABLE_SOURCE_STATES`，生成 item 时又只根据四类业务引用决定 `BLOCKED`。

`SOURCE_UNREADABLE` 的含义是“路径存在但暂时不可读”，常见原因是 NAS 挂载、权限或瞬时 I/O 问题。它不等于历史重复台账，不能成为后续 M3Y-2B 的普通待复核软退役候选。

## 必须修复

1. `SOURCE_UNREADABLE` 可以保留在治理草案中用于管理员看见问题，但必须始终：
   - `review_status=BLOCKED`
   - `block_code=SOURCE_UNREADABLE_REQUIRES_RECOVERY`（或等价稳定业务码）
   - 不得恢复为 `PENDING`
2. 四类业务引用阻塞仍保持 `BLOCKED_BY_REFERENCE`；如果同时存在源不可读和业务引用，返回可稳定解释的优先 block code，且引用计数不能丢。
3. 普通历史缺失状态继续只允许：
   - `SOURCE_MISSING_PENDING`
   - `SOURCE_MISSING_CONFIRMED`
   - `SOURCE_RELOCATED_CANDIDATE`
4. 不要让单条 `SOURCE_UNREADABLE` 导致整个项目草案预览失败；它应作为阻塞项出现。
5. 增强 `scripts/dev/check-m3y2a-ledger-governance-draft.sh`：
   - 增加一个路径存在但不可读或等价数据库状态的隔离 fixture。
   - 即使存在唯一同名同大小候选，也必须断言该 item 为 `BLOCKED`。
   - 尝试恢复 `PENDING` 必须被拒绝。
   - 仍断言文件台账、业务引用和 fixture 文件 size/mtime 不变。
6. 更新 `handoff/dev-agent/latest-report.md`，明确这是一项避免误退役真实文件的安全修复。

## V47 口径

- 本批继续使用现有 `V47__m3y2_reconciliation_governance_drafts.sql`。
- 不修改已执行的 V45/V47，不补写、不覆盖当前数据库里的历史 V46。
- 当前仓库没有 V46 源文件属于独立历史基线观察项，不在本极短返工中擅自补迁移或删除数据库表。

## 禁止事项

- 不创建真实 518 governance batch。
- 不软退役、删除、改路径或修改任何真实项目文件台账。
- 不触发 518 扫描、对象化或 NAS 写操作。
- 不修改 `docs/**`、BIM、Hermes、parser、indexing。
- 不提交 commit；不要暂存无关 Hermes 文档、prompt 或 `tmp/**`。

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
```

只精确暂存 M3Y-2A/F1 产品、脚本和开发报告文件；保持前后端运行。
