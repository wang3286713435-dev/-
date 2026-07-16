# INT-BE-1-F1 旧回归脚本隔离数据库自动绑定开发报告

更新时间：2026-07-17（Asia/Shanghai）

## 1. 本轮结论

INT-BE-1-F1 已完成开发和自测。三支旧回归脚本在请求指向本机 `18184` 或显式开启候选模式时，会自动绑定 INT-BE-1 隔离 schema 和临时受限账号，不再回落到正式 `delivery_platform`。

本轮没有修改产品 Java/Vue 代码、数据库迁移、`docs/**` 或正式部署配置，没有停止、替换或重载正式 `8080`。

## 2. 根因

三支旧回归脚本原来将 API 地址和 SQL 数据库分别配置：

- `BASE_URL=18184` 只会让 HTTP 请求进入候选后端。
- `DB_NAME` / `DB_USER` 仍默认为 `delivery_platform` / `root`。
- M3G-8 还在候选安全校验前注册了可执行 SQL 的 `EXIT` 清理 trap。

因此可能出现“API 在隔离库，测试夹具却写正式库”的错位。

## 3. 实现内容

### 3.1 候选状态文件

`check-int-be1-unified-backend.sh run` 现在将后续回归所需的信息写入受控状态文件：

- 候选端口、PID、schema 和受限账号。
- 临时数据库凭据。
- 数据库容器和正式 schema 名称。
- 正式 `8080` 与数据库启动前指纹。

默认文件为 `/tmp/delivery-int-be1-runtime/state.env`，支持 `INT_BE1_STATE_DIR` / `INT_BE1_STATE_FILE` 覆盖。运行时状态文件权限为 `0600`，临时凭据没有打印到终端、报告或 Git。

### 3.2 共享 fail-closed 门禁

新增 `scripts/dev/lib/int-be1-candidate-db.sh`，三支旧回归在任何可能写数据库的 trap、夹具或 SQL 之前执行它。它会：

1. 识别本机 `18184` 或 `INT_BE1_CANDIDATE_MODE=1`。
2. 拒绝缺失、不可读、符号链接或非当前用户 `0600` 的状态文件。
3. 校验 schema 名称必须符合 `delivery_int_be1_*`。
4. 校验候选 PID 存活且确实占用状态文件中的端口。
5. 拒绝显式 `DB_NAME=delivery_platform`、schema 不匹配、root/其他账号或凭据不匹配。
6. 动态确认受限账号能访问候选 schema，且不能访问正式 schema。
7. 通过后才覆盖旧脚本的 `DB_NAME` / `DB_USER` / `DB_PASSWORD`。

旧脚本的 MySQL 调用同时改为 `MYSQL_PWD` 环境变量传递，不再使用 `-p<password>` 命令参数。普通 `8080` 回归未进入候选模式时，仍保持原有默认用法。

### 3.3 专项负向验证

新增 `scripts/dev/check-int-be1-f1-candidate-db-binding.sh`，覆盖：

- 三支脚本显式指向正式 schema 时全部拒绝。
- 三支脚本缺少状态文件时全部拒绝。
- `0644` 状态文件、失效 PID 和显式 root 账号全部拒绝。
- 每次负向测试后重新校验正式数据库与 `8080` 指纹。
- 静态确认候选门禁早于三支脚本的 `EXIT` trap。

## 4. 修改文件

1. `scripts/dev/check-int-be1-unified-backend.sh`
2. `scripts/dev/check-int-be1-f1-candidate-db-binding.sh`
3. `scripts/dev/lib/int-be1-candidate-db.sh`
4. `scripts/dev/check-m3y2a-ledger-governance-draft.sh`
5. `scripts/dev/check-m3g8-object-first-read-fallback.sh`
6. `scripts/dev/check-phase2-batch4-file-access.sh`
7. `handoff/dev-agent/latest-report.md`

## 5. 自测结果

### 5.1 后端测试

```bash
cd backend
./mvnw -pl delivery-app -am -DskipTests=false test
```

结果：9 模块 `BUILD SUCCESS`，共 210 项测试，Failures=0、Errors=0、Skipped=0。

### 5.2 INT-BE-1 候选与 F1 门禁

- `bash scripts/dev/check-int-be1-unified-backend.sh run`：`PASS=34 FAIL=0`。
- `bash scripts/dev/check-int-be1-f1-candidate-db-binding.sh`：`PASS=23 FAIL=0`。
- 只设置 `INT_BE1_CANDIDATE_MODE=1` 且缺少状态文件时：立即拒绝，证明显式候选模式生效。
- 普通 `BASE_URL=8080` 时：不进入候选绑定，历史用法保持。

### 5.3 三支旧回归原样执行

```bash
BASE_URL=http://127.0.0.1:18184 bash scripts/dev/check-m3y2a-ledger-governance-draft.sh
BASE_URL=http://127.0.0.1:18184 bash scripts/dev/check-m3g8-object-first-read-fallback.sh
bash scripts/dev/check-phase2-batch4-file-access.sh http://127.0.0.1:18184 admin 123456 503 506
```

结果：

- M3Y-2A：`PASS=52 FAIL=2`。前 52 项与隔离夹具闭环全部通过；仅真实项目 518 因完整扫描证据未就绪返回 `STORAGE_RECONCILIATION_GATE_NOT_READY`，batch 保持 0，符合 prompt 允许口径。
- M3G-8：`PASS=7 FAIL=0`。
- file-access：`PASS=18 FAIL=0`。
- 三支命令均未显式传入 `DB_NAME` / `DB_USER` / `DB_PASSWORD`。
- 候选中的 M3Y-2A、M3G-8 和 file-access 活跃夹具数最终均为 0。

### 5.4 清理与正式环境不变性

`bash scripts/dev/check-int-be1-unified-backend.sh cleanup`：`PASS=4 FAIL=0`。

清理后：

- `18184` 无监听。
- `delivery_int_be1_*` schema 数量为 0。
- `intbe1_*` 临时数据库账号数量为 0。
- `/tmp/delivery-int-be1-runtime/state.env` 不存在，临时凭据一并删除。
- 正式 `8080` 仍为 PID `45816`。
- 正式 JAR 仍为 `/Users/vc/.zhuoyu-delivery/deployments/delivery-app-collaboration-web-g1-065f6bd2e3f3.jar`。
- 正式 JAR SHA-256 仍为 `065f6bd2e3f31b30d87d51acb99eebe295794c4db71c96d9e6658f39a6c3a99e`。
- `curl http://127.0.0.1:8080/actuator/health` 返回 `UP`。
- 正式库 Flyway 摘要和关键业务计数与候选启动前完全一致。

### 5.5 Git 检查

- `bash -n`：6 支修改/新增脚本和 helper 全部通过。
- `shellcheck`：当前机器未安装，未执行。
- `git diff --check`：通过。
- `git diff --cached --check`：通过。

## 6. 安全边界

- 没有对正式 schema 创建或清理任何测试夹具。
- 没有执行 Flyway repair 或正式迁移推进。
- 没有停止、替换或重载正式 `8080`。
- 没有修改、移动、删除或覆盖真实 NAS/MinIO 文件。
- 没有在输出、报告或 Git 中写入临时数据库密码真值。

## 7. 暂存范围

本轮只应新增或更新第 4 节列出的 7 个脚本/报告文件。原已暂存的 INT-BE-1 产品代码继续保留；未将 main-agent/test-agent 文档、Hermes 文档、`tmp/**`、前端或新的数据库迁移混入本轮暂存。

## 8. 未完成项与风险

- 项目 518 完整扫描门禁仍未就绪，M3Y-2A 真实项目预览保持受控阻塞。这是 prompt 允许的真实数据前置状态，不是 F1 隔离绑定失败。
- 本轮仅完成开发 agent 自测，是否收口由主 agent 与测试 agent 裁决。
