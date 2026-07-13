# M3Y-1-F2 动态扫描门禁验收口径纠偏报告

更新时间：2026-07-13

## 1. 本轮目标与结论

M3Y-1-F1 已完成以下三个产品 P1 修复：

1. 防止同一轮扫描已经看到但不可读的文件又被覆盖成“未见”。
2. 防止 `OBJECT_STORAGE` 原生文件和 `METADATA` 记录进入 NAS 失联及 relocation 候选。
3. 防止 V45 前的旧 `SUCCEEDED` 扫描误开启 M3Y-2 资格。

三个产品 P1 均已修复。本次 F2 不是第四项产品逻辑修复，只纠正专项脚本和开发报告对动态巡检状态的验收口径。

专项脚本使用隔离项目和临时目录验证状态机，完成后硬删除全部夹具。香港项目 `projectId=518` 只做只读 dry-run，当前基线为：

- 总台账：`7,695`
- 当前可读：`3,895`
- 失联候选：`3,800`
- 唯一 relocation 候选：`3,588`
- 歧义候选：`212`
- 无匹配：`0`
- `scan.status=COMPLETE_SUCCESS`
- `sourceStateGateVerifiedMappingCount=1`
- `sourceStateGateVersion=M3Y1_F1`
- `m3y2Eligible=true`

后台每小时巡检已形成一轮带新门禁标记的完整成功证据，所以资格变为 true 是产品按设计工作的结果。它只表示允许进入后续人工对账阶段，不表示已经执行 M3Y-2，更不表示 `3,800` 条路径已经替换。

本轮未进入 M3Y-2，未替换路径、合并台账、软退役或修改真实 NAS 文件。上述数量是时间点结果，会随后续巡检变化。

## 2. P1-1 不可读与 missing 状态机

修复内容：

- `recordSeen(..., readable=false)` 继续写入 `SOURCE_UNREADABLE`、清零 missing，并刷新 `source_state_updated_at`。
- 完整扫描判断“本轮未见”时改用 `source_state_updated_at`，不再只看 `last_verified_at`。
- `last_verified_at` 仍只表示最近一次成功可读验证；`source_state_updated_at` 表示最近一次来源状态观察。
- 扫描发现文件不可读后停止该文件后续候选入库/元数据 upsert，避免状态被重新写回 `SOURCE_ACTIVE`。
- 不可读文件不会让整次目录扫描失败，因此同一轮其他真正未见文件仍可进入 missing 状态机。
- 修正 MySQL `SET` 从左到右赋值造成的阈值提前问题：先根据旧计数计算状态，再递增 `source_missing_count`。

隔离夹具结果：

- 同轮看到但不可读：`SOURCE_UNREADABLE:0`
- 后续第 1 次完整未见：`SOURCE_MISSING_PENDING:1`
- 第 2 次完整未见：`SOURCE_MISSING_PENDING:2`
- 第 3 次完整未见：`SOURCE_MISSING_CONFIRMED:3`
- 取消、非递归部分扫描、目录不可达失败扫描：missing 均不增加。

## 3. P1-2 NAS 来源分类

只对以下记录执行本机 NAS 可达性检查和 relocation 匹配：

- `storage_provider=NAS`
- 且 `source_type` 不是 `METADATA`

以下记录明确排除：

- `storage_provider=OBJECT_STORAGE`
- `storage_provider=METADATA`
- `source_type=METADATA`

只读响应新增兼容字段：

- `nasSourceCount`
- `nonNasExcludedCount`
- `objectStorageNativeCount`
- `metadataOnlyCount`

数量守恒口径：

```text
totalCount = nasSourceCount + nonNasExcludedCount
nasSourceCount = currentReadableCount + missingCandidateCount
```

隔离夹具包含 1 条 NAS、1 条对象存储原生、1 条 METADATA。结果为 `total=3 / nas=1 / excluded=2 / objectNative=1 / metadata=1`。对象原生记录的 active `OBJECT_STORED` version 正常计入 `objectifiedCount`，但不进入 NAS missing 或 relocation 候选。

来源状态统计现在只统计 NAS 来源；排除项通过单独字段解释，不再伪装成 NAS 状态。

## 4. P1-3 新扫描门禁证明

完整扫描报告新增非敏感标记：

- `sourceStateGateVersion=M3Y1_F1`
- `sourceStateGateApplied=true|false`

只有同时满足以下条件才算通过 M3Y-2 来源状态门禁：

1. 最新扫描是完整成功扫描。
2. 报告版本等于 `M3Y1_F1`。
3. `sourceStateGateApplied=true`。
4. 所有启用映射均可达且均有上述证明。

扫描状态新增可解释字段：

- `sourceStateGateVerifiedMappingCount`
- `sourceStateGateVersion`

旧 `SUCCEEDED` 扫描虽然仍计入 `completeSuccessfulMappingCount`，但没有新标记，状态为 `SOURCE_STATE_GATE_PENDING`，不会让 `m3y2Eligible` 变成 true。隔离夹具已验证“旧成功=false、新标记完整成功=true”。

香港 518 的后台巡检任务 `5304` 已于 `2026-07-13 14:46:41 +08:00` 完成，报告包含 `sourceStateGateVersion=M3Y1_F1` 和 `sourceStateGateApplied=true`。当前唯一启用映射可达且已验证，因此 `m3y2Eligible=true`。

F2 专项脚本不硬编码任务号、完成时间或当前 exact count，而是每次按以下关系计算期望资格并与接口结果比较：

```text
expectedEligible =
  enabledMappingCount > 0
  && status == COMPLETE_SUCCESS
  && reachableMappingCount == enabledMappingCount
  && sourceStateGateVerifiedMappingCount == enabledMappingCount
  && sourceStateGateVersion == M3Y1_F1
```

无新门禁完整扫描时必须为 false；后台巡检完成后必须为 true。断言失败只输出门禁摘要和 `traceId`，不会打印候选列表。

## 5. 数据库迁移

- 未修改已经执行的 `V45__m3y1_nas_source_state.sql`。
- 未新增 V46。
- 本次返工不需要新增表或字段。

## 6. 接口与安全边界

继续复用 M3Y-1 三个超级管理员只读接口：

- `GET /api/data-steward/storage-reconciliation/overview`
- `GET /api/data-steward/projects/{projectId}/storage-reconciliation`
- `POST /api/data-steward/projects/{projectId}/storage-reconciliation:dry-run`

专项扫描确认响应未出现：

- 真实 NAS 路径、`nas://`、`/Volumes`、`storage_path`、`storage_uri`
- bucket、object key
- SQL、raw row
- token、secret、password

未读取 PDF、Office、DWG、RVT、IFC 正文；未修改 Hermes、BIM、parser、indexing、documents/chunks、Qdrant 或 OpenSearch；未修改 `frontend/**` 或 `docs/**`。

## 7. 隔离测试与清理

专项脚本临时创建：

- 1 个 `M3Y1_F1_FIXTURE_*` 项目
- 1 个 `/tmp` 临时 NAS 根目录
- NAS、OBJECT_STORAGE、METADATA 各 1 条文件记录
- 1 条 active 对象版本
- 旧扫描、新完整扫描、取消、部分和失败扫描记录

测试结束后依次删除对象版本、对象元数据、候选、扫描任务、文件台账、映射、审计、事件、项目角色和项目，并删除临时目录。复核结果：夹具项目 `0`、夹具对象记录 `0`、临时目录不存在。

真实项目未用于状态机写测试。

## 8. F2 修改范围

F2 只修改并暂存：

- `scripts/dev/check-m3y1-nas-ledger-reconciliation.sh`
- `handoff/dev-agent/latest-report.md`

F1 的产品 Java、V45 和控制器/DTO 仍保持原暂存内容，本轮没有改动。未纳入 `handoff/dev-agent/current-prompt.md`、`handoff/test-agent/current-prompt.md`、未跟踪 Hermes 文档或 `tmp/**`。

## 9. 验证结果

- 后端完整构建：PASS。
- 前端构建：PASS；仅有既有 chunk size warning。
- 健康检查：PASS，`status=UP`。
- `check-m3y1-nas-ledger-reconciliation.sh`：`PASS=47 FAIL=0`。
- `check-m3g8-object-first-read-fallback.sh`：`PASS=7 FAIL=0`。
- `check-m3xq-objectification-background-queue.sh`：`PASS=43 FAIL=0`。
- `check-phase2-batch4-file-access.sh http://127.0.0.1:8080 admin 123456 503 506`：`PASS=18 FAIL=0`。
- `git diff --check`：PASS。
- `git diff --cached --check`：PASS。

M3X-Q 回归按既有脚本创建 job `805`，状态 `COMPLETED`，为 project 504 的 3 个既有小样本补充对象副本，共 `8,470,787` bytes。该回归验证三个 NAS 原文件的 size/mtime 均未变化；此行为不是 M3Y-1/F2 接口产生，也不是 M3Y-2。

## 10. 风险与未完成项

- `source_state_updated_at` 是现有秒级时间字段。极短时间内连续触发多次小目录扫描时，状态推进可能保守延后一轮，但不会提前误判缺失；正常巡检和专项脚本均满足时间分隔。
- 香港 518 当前 `m3y2Eligible=true` 只代表来源状态安全门禁已满足，可以进入后续人工对账；未执行路径替换、台账退役或其他 M3Y-2 写动作。
- `3,588` 条唯一 relocation 结果仍只是后续人工确认输入，不能自动替换；`212` 条歧义必须人工复核。
- 本轮未软停用、删除、移动、改名或覆盖任何真实 NAS 文件，未执行台账替换或对象化迁移。

## 11. 运行状态

- 后端由 launchd `com.zhuoyu.datahub.backend` 持续运行于 `http://127.0.0.1:8080`，当前加载本次构建产物。
- 前端持续运行于 `http://127.0.0.1:5173`。
- 项目未关闭，测试 agent 和用户可以直接复验。
