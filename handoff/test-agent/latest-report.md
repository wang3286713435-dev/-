# INT-BE-1-F1 候选数据库自动绑定极短复验报告

更新时间：2026-07-17（Asia/Shanghai）

## 1. 复验结论

**通过。上轮唯一 P1 已关闭，建议主 agent 收口 INT-BE-1。**

三支旧回归脚本在请求指向本机候选 `18184` 时，已经能够在不传 `DB_NAME` 的情况下自动绑定隔离 schema 和临时受限账号。显式正式 schema、缺状态文件、不安全状态文件、失效 PID 和 root 账号等负向场景均在 cleanup trap 和任何业务 SQL 前 fail-closed。

本结论只表示 INT-BE-1 隔离统一后端候选可以收口，不表示已经切换或发布到正式 `8080`。

## 2. P0 / P1 / P2

- P0：0。
- P1：0。旧回归脚本误用正式数据库的问题已修复。
- P2：0。本轮为极短复验，未发现新的非阻塞问题。

项目 `518` 仍因真实扫描门禁未就绪返回受控 409，属于 prompt 明确允许的环境前置状态，不计为 P1。

## 3. F1 修改范围

本轮 F1 仅涉及以下 7 个测试脚本/helper/报告文件：

- `scripts/dev/check-int-be1-unified-backend.sh`
- `scripts/dev/check-int-be1-f1-candidate-db-binding.sh`
- `scripts/dev/lib/int-be1-candidate-db.sh`
- `scripts/dev/check-m3y2a-ledger-governance-draft.sh`
- `scripts/dev/check-m3g8-object-first-read-fallback.sh`
- `scripts/dev/check-phase2-batch4-file-access.sh`
- `handoff/dev-agent/latest-report.md`

当前暂存区共 154 个文件，其中 149 个是上一轮已验收的 INT-BE-1 统一后端候选基线。本次 F1 相对上一轮新增 5 个暂存路径，并更新已在暂存范围内的专项脚本和开发报告。未引入新的产品 Java/Vue、数据库迁移、`docs/**`、`frontend/**` 或 `infra/**` 改动。

6 支脚本/helper 的 `bash -n` 均通过；三支旧回归的候选门禁调用均位于 `trap ... EXIT` 和 SQL 执行之前。

## 4. 正式环境测试前基线

- 正式端口：`8080`
- PID：`45816`
- JAR：`/Users/vc/.zhuoyu-delivery/deployments/delivery-app-collaboration-web-g1-065f6bd2e3f3.jar`
- SHA-256：`065f6bd2e3f31b30d87d51acb99eebe295794c4db71c96d9e6658f39a6c3a99e`
- health：`UP`
- Flyway：48 条，最大版本 V48
- 项目 `518` active governance batch：`0`

项目、用户、文件、对象及 collaboration 关键表计数已记录用于前后比对。

## 5. 候选启动与专项

```bash
bash scripts/dev/check-int-be1-unified-backend.sh run
```

结果：`PASS=34 FAIL=0`。

- 候选端口：`18184`
- 候选 PID：`28528`
- 候选 schema：`delivery_int_be1_20260717003442_28064`
- 统一 JAR SHA-256：`2d48c331526c8786d5d473d7ad207e0e3cc0203410b16e372e06f7324b15f6c7`
- 状态文件权限：`0600`
- 候选数据库账号只拥有候选 schema 权限
- 正式 `8080` 和正式数据库在专项前后未变化

## 6. 负向 fail-closed 验证

```bash
bash scripts/dev/check-int-be1-f1-candidate-db-binding.sh
```

结果：`PASS=23 FAIL=0`。

已验证：

- 三支旧脚本显式 `DB_NAME=delivery_platform` 时全部非零退出。
- 三支旧脚本缺少候选状态文件时全部非零退出。
- `0644` 状态文件被拒绝。
- 失效候选 PID 被拒绝。
- 显式 root 数据库账号被拒绝。
- 所有拒绝均命中 `INT-BE-1 candidate database guard`，发生在业务脚本启动和 SQL 之前。
- 每项负向测试后正式数据库快照与正式 `8080` 指纹均保持不变。
- 三支脚本不再通过 MySQL 命令参数传递密码。

## 7. 正向自动绑定验证

以下命令全部按 prompt 原样执行，没有传入 `DB_NAME`、`DB_USER` 或 `DB_PASSWORD`。

### M3Y-2A

```bash
BASE_URL=http://127.0.0.1:18184 \
bash scripts/dev/check-m3y2a-ledger-governance-draft.sh
```

结果：`PASS=52 FAIL=2`。

前 52 项和隔离夹具 preview/create/list/review/cancel 正向闭环全部通过。最后两项仅因项目 `518` 返回：

```text
HTTP 409 / STORAGE_RECONCILIATION_GATE_NOT_READY
```

项目 `518` 没有创建治理 batch，API 响应没有 404、500、路由缺失或服务端异常栈泄露。本地脚本打印的 Python assertion traceback 是旧脚本对受控 409 的断言输出，不是 API 泄露。

### M3G-8

```bash
BASE_URL=http://127.0.0.1:18184 \
bash scripts/dev/check-m3g8-object-first-read-fallback.sh
```

结果：`PASS=7 FAIL=0`。

### file-access

```bash
bash scripts/dev/check-phase2-batch4-file-access.sh \
  http://127.0.0.1:18184 admin 123456 503 506
```

结果：`PASS=18 FAIL=0`。

三支脚本结束后，M3G-8 新增 active 夹具为 0；file-access 新建资源已清理。候选中的既有 `批次四` active 记录数与正式库克隆基线相同，没有增长。

## 8. 受限账号证据

测试 agent 独立验证：

- 状态文件 mode 为 `0600`。
- helper 自动绑定的账号为候选临时账号，而不是 root。
- 该账号连接候选 schema：成功。
- 该账号连接正式 `delivery_platform`：拒绝。
- 三支正向脚本均调用同一 helper，随后 MySQL 操作使用 helper 覆盖后的候选 schema、候选用户和临时凭据。
- 临时密码未打印到终端、报告或 Git。

## 9. 清理结果

```bash
bash scripts/dev/check-int-be1-unified-backend.sh cleanup
```

结果：`PASS=4 FAIL=0`。

- `18184`：无监听。
- 候选 schema：已删除，残留数量 0。
- 候选账号：已删除，残留数量 0。
- `/tmp/delivery-int-be1-runtime/state.env`：已删除。
- 候选 PID、screen、日志、配置和临时凭据：已清理。

## 10. 正式环境最终复核

测试前后完全一致：

- 正式 `8080` PID：`45816`
- 正式 JAR 路径：不变
- 正式 JAR SHA-256：不变
- health：`UP`
- Flyway 摘要：不变
- 项目、用户、文件、对象及 collaboration 关键表计数：不变
- 项目 `518` active governance batch：仍为 `0`

`git diff --check` 与 `git diff --cached --check` 均通过。

## 11. 收口建议

**INT-BE-1-F1 复验通过，当前无 P0/P1/P2，建议主 agent 收口 INT-BE-1 隔离统一后端候选。正式 `8080` 是否切换仍需后续独立 rollout 裁决。**
