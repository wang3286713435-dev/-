# M3Y-1-F2 动态扫描门禁极短复验报告

日期：2026-07-13

## 1. 结论

**复验通过，建议主 agent 收口 M3Y-1。**

- P0：0
- P1：0
- P2：0
- 当前 518 已有 `M3Y1_F1 + COMPLETE_SUCCESS + 全映射验证` 的完整扫描证据，`m3y2Eligible=true` 与动态计算结果一致。
- `true` 只表示具备进入后续人工对账阶段的资格。本轮没有执行路径替换、台账合并、软退役、真实 NAS 写操作或 M3Y-2。

## 2. 动态门禁复验

专项脚本不再硬断言 518 为 `false`，而是按以下当前证据动态计算期望值：

```text
enabledMappingCount > 0
&& scan.status == COMPLETE_SUCCESS
&& reachableMappingCount == enabledMappingCount
&& sourceStateGateVerifiedMappingCount == enabledMappingCount
&& sourceStateGateVersion == M3Y1_F1
```

实测结果：

- 旧 `SUCCEEDED` 且没有新门禁标记的隔离扫描：`m3y2Eligible=false`。
- 新 `M3Y1_F1` 完整成功且全映射验证的隔离扫描：`m3y2Eligible=true`。
- 香港项目 518：动态断言通过，当前 `m3y2Eligible=true`。
- 518 只读 dry-run 前后，台账数量、删除标记、对象化 job 和 active object version 均未变化。
- 开发报告已明确写明 518 当前存在新门禁完整扫描，不再保留“518 尚无新门禁扫描”的旧表述。

## 3. 必跑结果

| 命令 | 结果 |
| --- | --- |
| `check-m3y1-nas-ledger-reconciliation.sh` | PASS=47 FAIL=0 |
| `check-m3g8-object-first-read-fallback.sh` | PASS=7 FAIL=0 |
| `check-m3xq-objectification-background-queue.sh` | PASS=43 FAIL=0 |
| `check-phase2-batch4-file-access.sh ... 503 506` | PASS=18 FAIL=0 |
| `git diff --check` | PASS |
| `git diff --cached --check` | PASS |
| 后端健康检查 | PASS，`{"status":"UP"}` |

M3Y-1 专项输出的 518 时间点摘要为：总台账 7,695、可读 3,895、missing 3,800、唯一候选 3,588、歧义候选 212、无匹配 0。上述是只读时间点结果，不表示候选已被自动处理。

## 4. 写操作与安全边界

- M3Y-1 专项只对隔离项目和 `/tmp` 夹具执行扫描；真实项目 518 只执行只读查询和 physical dry-run，没有触发真实扫描任务。
- 隔离夹具已清理：可见夹具项目 0、临时目录 0。
- M3X-Q 回归按其既有测试设计创建受控 job 806，处理 project 504 的 3 个既有小样本；三个 NAS 原文件 size/mtime 均未变化。该行为来自必跑回归脚本，不是 518 的 M3Y-1 门禁触发，也不是 M3Y-2。
- 响应扫描未发现 raw NAS 路径、`storage_path`、`storage_uri`、bucket、object key、SQL、raw row、token、secret 或 password 泄露。
- 未移动、删除、改名或覆盖真实 NAS 文件。

## 5. F2 范围与 Git

- F2 专项变更口径为 `scripts/dev/check-m3y1-nas-ledger-reconciliation.sh` 和 `handoff/dev-agent/latest-report.md`。
- 当前索引中仍包含上一阶段 F1 已暂存的 V45 与产品实现文件；本轮未发现新的 V46、前端、`docs/**`、Hermes、parser、indexing 或其他产品范围扩展。
- 当前未暂存内容仅为 agent prompt；另有一个无关 Hermes handoff 文档处于未跟踪状态，未纳入本批。

## 6. 收口建议

**建议收口 M3Y-1。** 动态门禁与当前扫描证据一致，原错误硬断言已关闭；当前无 P0 / P1 / P2。进入 M3Y-2 仍需主 agent 单独批准，不能把 `m3y2Eligible=true` 解释为已经执行任何路径替换或对象化动作。
