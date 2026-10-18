# BIM-LW2 E1 离线生命周期候选交接

- 日期：2026-08-06
- 状态：`E1_OFFLINE_LIFECYCLE_CANDIDATE_PASS / WORKER_OFF / NOT_RELEASED`
- 实施分支：`codex/bim-lw2-e1-offline-20260805`
- 对齐 main：`beb847d885a4ce4ea0ff087ff17dc07978d0459f`
- 代码证据 HEAD：`e3070c68c4c41765314bd139d6ab889bb2bc1675`
- 生命周期安全提交：`ba665c86`
- V86 组合门禁提交：`e3070c68`
- 候选 JAR SHA-256：
  `577f3f0bcc78e0e1a9237925503d66db142e7f1a5161b84081017824d735c9fe`

## 1. 本批完成内容

### 1.1 跨进程启动与恢复栅栏

每个本地 attempt 使用 root 之外的稳定 fence 文件，并同时持有 JVM 锁与操作系统
`FileLock`。持久化状态为：

```text
PRELAUNCH -> LAUNCHING -> VISIBLE -> QUIESCENT -> DELETING
```

`DELETING` 是不可逆终态。清理首次失败后，迟到 launcher 仍会被拒绝；后续恢复
只能继续删除，不能把同一 attempt 重新交给转换器。

### 1.2 安全清理

- prelaunch 证据缺失但仍存在 armed、descriptor 或 CID 时拒绝删除。
- launch/recovery/cleanup 均绑定 exact attempt root、cleanup marker 和 file identity。
- 清理先在可信父目录中原子移动到确定性 quarantine，再复核 root/marker 身份，
  最后删除 marker；部分删除失败可在下一轮从同一 quarantine 恢复。
- `LAUNCHING` 且容器暂不可见时返回重试，不将“暂时查不到”解释成“安全可删”。

### 1.3 V82/V86 组合兼容

- V82 HTTP 候选固定 `spring.flyway.target=82`；两份 V85 历史候选固定到 V85。
- V81-V86 每版要求恰好一条 `type=SQL`、精确脚本名、`success=1` 的记录。
- `BASELINE`、别名/错名脚本、失败记录、缺版和断链均 fail-closed。
- 目录候选 bean 白名单同时绑定 bean 名、返回类型与配置所有者，避免同名伪装。

## 2. 验证证据

| 门禁 | 结果 |
| --- | --- |
| 后端最终 `./mvnw -o -B clean package` | 2504 项；2407 执行通过，97 条件跳过；0 failure/error |
| 稳定 fence/runner/recovery/materializer 聚焦 | 163/163 |
| V86/V82 聚焦 | 52 项；50 执行通过、2 个实库条件跳过；0 failure/error |
| V82 HTTP 脚本 self-test | PASS=26 FAIL=0 |
| 128MB 下 10 万构件清单 | 1/1 |
| 正式最终状态守卫 self-test | 5/5，`TEST_ONLY / NOT_RELEASED` |
| E1 离线生命周期 self-test | PASS=16 FAIL=0，`externalResourcesTouched=false` |
| 独立增量终审 | P0=0，P1=0，P2=1 |

P2 是容量维护项：当前每个历史 attempt 会保留一个 JVM lock map 项和约 1KB
稳定 fence 文件。它不造成越权、重新启动或误删，但在全平台放量前必须增加只针对
数据库已确认完成清理的 `DELETING` 记录的安全压缩机制。

## 3. 明确未执行

本批没有连接、启动、修改或清理正式 `8080`、正式数据库、正式 MinIO、对象化
Worker、BIM-LW Worker、容器或真实模型任务，也没有创建正式 READY。

下列门禁尚未获得本轮签名授权，因此保持未执行：

1. 一次性 MySQL 8.4 的 `V1->V86` 与 `V81->V86`；现有两个实库测试必须在该门禁
   中达到 `tests=2 / skipped=0`。
2. 目标 Linux rootless Podman 上两份 exact-source IFC 的重新生成、隔离 MinIO
   发布和 Range 复读。

因此当前不能称为 `IFC_PACKAGE_CANDIDATE`、不能开启 Worker、不能发布。

## 4. MainAgent 接入注意事项

- 最后两笔提交依赖本分支此前的 V82、G1、V83-V86 和 E1 运行时提交，不能脱离
  前置链单独摘取。
- 接入时先重新计算 main 的最高 Flyway 版本；若 V86 已被占用，新增迁移必须顺延，
  不得改写已经执行的迁移。
- 必须继续使用 Main-owned ObjectificationReadPort/MinIO SDK；禁止手拼 raw object URL，
  也不得在引擎中复制 DataHub SQL 或 Repository。
- 真实 E1 只能通过带 run-id、工具链回执、MainAgent 签名 IAM 回执和正式最终状态
  before/after 的统一 wrapper 执行。
