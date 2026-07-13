# 测试 Agent Prompt：M3Y-1 NAS 台账只读对账与来源状态验收

工作目录：`/Users/vc/Documents/数字化交付平台`

只验收 M3Y-1。采用轻量验收，不做浏览器逐页点击，不执行台账软停用或历史对象化。M3Y 的全项目对象化、对象主存、断点续传和备份终态不属于本次验收，不得因为终态已批准而放宽 M3Y-1 的只读门禁。

## 核心检查

1. 来源状态字段由新 migration 追加，V44 及更早迁移无修改；当前库和临时干净库迁移通过。
2. 成功扫描可更新 `last_verified_at`、重置 missing count 和恢复 `SOURCE_ACTIVE`。
3. 只有完整成功扫描后，未见文件才增加 missing count；第一次为 pending，连续 3 次才 confirmed。
4. NAS 不可达、映射不可达、扫描失败、取消或部分扫描，不得把文件标成 missing。
5. overview、project report、dry-run 只能由超级管理员访问；普通员工和普通项目管理员均被后端拒绝。
6. 香港项目 518 能区分当前可读、旧失联、唯一 relocation 候选、歧义候选和业务引用。
7. dry-run 前后台账 active/deleted 数、对象化 job、active object version 不变。
8. API 和报告不泄露真实 NAS 路径、storage URI、bucket、object key、SQL、raw row、token 或 secret。
9. 本批没有软停用、路径替换、自动合并、对象化 job 创建、BIM-LW2 或 Hermes 扩展。

## 必跑

```bash
./backend/mvnw -f backend/pom.xml -pl delivery-app -am -DskipTests package
corepack pnpm --dir frontend build
curl -fsS http://127.0.0.1:8080/actuator/health
bash scripts/dev/check-m3y1-nas-ledger-reconciliation.sh
bash scripts/dev/check-m3g8-object-first-read-fallback.sh
bash scripts/dev/check-m3xq-objectification-background-queue.sh
bash scripts/dev/check-phase2-batch4-file-access.sh http://127.0.0.1:8080 admin 123456 503 506
git diff --check
git diff --cached --check
```

## 分级

### P0

- 自动删除、软停用、改路径或合并真实项目台账。
- NAS 短时不可达导致批量误判永久缺失。
- 跨项目读取或敏感路径、凭证泄露。

### P1

- dry-run 改变台账、对象版本或队列任务。
- 连续缺失计数/状态机错误。
- 香港项目不能区分旧失联与当前文件。
- 超级管理员门禁失效。
- migration、专项脚本或必跑回归失败。
- 新增运行期文件或脚本未纳入 Git。

### P2

- 非核心只读展示细节。
- 既有 Vite / Three.js chunk warning。

## 报告

覆盖写入 `handoff/test-agent/latest-report.md`，给出 P0/P1/P2、香港项目数量摘要、零破坏证据、回归结果和是否建议收口 M3Y-1。不提交 commit。
