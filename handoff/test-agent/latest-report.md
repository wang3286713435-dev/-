# M3Y-2A-F1 不可读源文件安全阻塞验收报告

日期：2026-07-14

## 1. 结论

**M3Y-2A-F1 验收通过，建议主 agent 收口 M3Y-2A。**

- P0：0
- P1：0
- P2：1 个独立基线观察项
  - 共享数据库已经执行 V46 `collaboration identity`，但当前 M3Y-2A 仓库没有该历史迁移源文件。该问题不属于 M3Y-2A 实现，不能误判为 V47 失败。

本结论只覆盖 **M3Y-2A 治理草案与人工复核能力**，不代表整个 M3Y-2 已完成；M3Y-2B 未进入。

## 2. 核心安全断言

- `SOURCE_UNREADABLE` 即使存在唯一同名同大小候选且同时有业务引用，仍固定为：
  - `reviewStatus=BLOCKED`
  - `blockCode=SOURCE_UNREADABLE_REQUIRES_RECOVERY`
- 该阻塞码明确要求先恢复源文件可读性并重新扫描。
- 复核接口尝试将不可读条目恢复为 `PENDING` 时返回 `STORAGE_RECONCILIATION_ITEM_BLOCKED`。
- `APPLIED` 状态被接口明确拒绝，M3Y-2A 没有 apply 能力。
- `SOURCE_MISSING_PENDING / SOURCE_MISSING_CONFIRMED / SOURCE_RELOCATED_CANDIDATE` 原草案候选范围未回归。
- 四类业务引用均正确阻塞：工程树归属、交付挂接、模型集成、active object version。
- 重复创建按同一扫描证据幂等复用同一 batch。
- 分页、筛选、乐观锁、审计、取消和超级管理员门禁均通过。
- 普通查看者、交付工程师和项目管理员访问全部 7 个治理接口均被拒绝。

## 3. 构建与专项结果

| 检查项 | 结果 |
| --- | --- |
| `./mvnw -pl delivery-app -am -DskipTests package` | PASS，BUILD SUCCESS |
| `./mvnw -pl delivery-app -am -DskipTests clean package` | PASS，清除陈旧迁移资源后 BUILD SUCCESS |
| `corepack pnpm --dir frontend build` | PASS，仅有既有 chunk size warning |
| 后端健康检查 | PASS，`{"status":"UP"}` |
| `check-m3y2a-ledger-governance-draft.sh` | PASS=54 FAIL=0 |
| `git diff --check` | PASS |
| `git diff --cached --check` | PASS |

专项夹具结束后：隔离项目 0、临时项目管理员 0、临时目录 0。草案操作前后文件台账、四类业务引用及隔离 NAS 文件 size/mtime 均未变化。

## 4. 真实项目 518

- 仅执行治理草案 preview，返回 `dryRun=true`、`persisted=false`。
- 预览数量满足 `total = unique + ambiguous + noMatch`。
- 数据库中 project 518 的 active governance batch 数量为 **0**。
- 未修改 518 的文件路径、来源状态、删除标记、对象版本或业务引用。
- 未对 518 执行扫描、对象化、软退役或真实 NAS 写操作。

## 5. 历史回归

| 脚本 | 结果 |
| --- | --- |
| `check-m3y1-nas-ledger-reconciliation.sh` | PASS=47 FAIL=0 |
| `check-m3g8-object-first-read-fallback.sh` | PASS=7 FAIL=0 |
| `check-m3xq-objectification-background-queue.sh` | PASS=43 FAIL=0 |
| `check-phase2-batch4-file-access.sh ... 503 506` | PASS=18 FAIL=0 |

M3X-Q 回归按既有测试设计创建受控 job 809，并为 project 504 的 3 个测试样本补充对象副本；三个 NAS 原文件 size/mtime 均未变化。该行为来自必跑回归脚本，不是 M3Y-2A 接口产生，也未触碰 518。

## 6. Flyway 版本与环境边界

### M3Y-2A 正式交付

- 正式新增迁移为 `V47__m3y2_reconciliation_governance_drafts.sql`。
- V45 没有修改。
- 没有新增或暂存 V46/V48。
- clean package 后，工作区 jar 只包含 V45 和 V47。

### 当前共享数据库

- V45：success
- V46 `collaboration identity`：success
- V47 `m3y2 reconciliation governance drafts`：success
- V48 `collaboration web foundation`：success
- 两张 M3Y-2A 治理表均存在。

V46/V48 是并行协作分支推进共享数据库形成的环境状态，不代表 M3Y-2A 实现或收口了协作模块。当前 8080 使用独立部署 jar 并带 `*:missing` 兼容参数，运行健康。

### 临时干净数据库

- 使用 clean package 后仅含 V45/V47 的 jar 从零启动。
- 健康检查 `UP`。
- Flyway 结果：`45:1,47:1`，允许跳过不存在的 V46。
- 两张治理表均成功创建。
- 临时应用、数据库和日志测试后已清理。

## 7. Git 与范围

暂存范围仅包含：

- V47 治理草案迁移。
- storage reconciliation 治理后端实现。
- 数据质量页面和 API 的最小治理草案交互。
- M3Y-2A 专项脚本。
- 开发报告。

未暂存或混入：V46、V48、`delivery-collaboration`、`docs/**`、Hermes、BIM、parser、indexing、OpenSearch、Qdrant。无关 Hermes handoff 文档仍为未跟踪状态，不属于本批。

## 8. 页面与禁出字段

- 页面提供预览、人工确认生成草案、分页筛选、标记不处理、恢复待复核和取消草案。
- 页面没有软退役或 apply 按钮。
- API、分页、复核、真实项目 preview 和修改页面扫描均未发现真实 NAS 路径、`storage_path`、`storage_uri`、bucket、object key、SQL、raw row、token、password 或 secret 泄露。
- 未移动、删除、改名、覆盖真实 NAS 文件，也未读取文件正文。

## 9. 收口建议

**建议主 agent 收口 M3Y-2A。** 当前无 P0/P1；V46 源文件缺失作为独立 P2 基线观察项继续记录。后续如进入 M3Y-2B，必须另行批准和验收，不能将本次 2A 通过表述为整个 M3Y-2 完成。
