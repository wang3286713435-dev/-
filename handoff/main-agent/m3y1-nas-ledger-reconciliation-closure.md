# M3Y-1：NAS 台账只读对账与来源状态收口

更新时间：2026-07-13

状态：`已收口`

## 收口结论

M3Y-1 已完成全项目只读对账、NAS 来源状态机、香港项目 physical dry-run、回滚清单和新扫描门禁。测试 agent 复验结论为 P0/P1/P2 均为 0。

本批只回答三个问题：MySQL 台账指向的源文件现在是否可读、历史路径是否可能已迁移、后续人工修复是否具备安全证据。它没有替换路径、合并台账、软退役文件或启动历史对象化。

## 关键结果

- 香港项目 `projectId=518`：总台账 `7,695`，当前可读 `3,895`，失联候选 `3,800`。
- 唯一路径变更候选 `3,588`，歧义候选 `212`，无匹配 `0`。
- 当前来源状态为 `SOURCE_ACTIVE=3,895`、`SOURCE_MISSING_PENDING=3,800`。
- 后台巡检已完成带 `M3Y1_F1` 标记的完整成功扫描，因此 `m3y2Eligible=true`。
- `m3y2Eligible=true` 只代表 M3Y-2 可以开始人工确认，不代表任何候选已经被处理。

这些数字是巡检时间点快照，后续会随 NAS 状态和扫描结果变化。

## 安全门禁

- 只有 NAS 来源记录参与物理路径可达性和 relocation 匹配。
- `OBJECT_STORAGE` 原生文件与 `METADATA` 记录不会被误列为 NAS 失联。
- 文件连续三次完整扫描未见后才进入 `SOURCE_MISSING_CONFIRMED`；失败、取消、部分扫描和映射不可达不会增加缺失次数。
- 旧扫描记录不能开启 M3Y-2；必须存在 `M3Y1_F1 + COMPLETE_SUCCESS + 全启用映射验证` 的新证据。
- 接口不返回真实 NAS 路径、bucket、object key、storage URI、SQL、raw row、token 或 secret。

## 验证证据

- M3Y-1 专项：`PASS=47 FAIL=0`
- M3G-8：`PASS=7 FAIL=0`
- M3X-Q：`PASS=43 FAIL=0`
- file-access：`PASS=18 FAIL=0`
- 后端健康检查：`UP`
- `git diff --check` 与 `git diff --cached --check`：通过

## 下一步

M3Y-2 只能处理人工确认后的历史重复台账：唯一候选先预览差异并确认，歧义候选进入治理池。仍不得删除、移动、重命名或覆盖真实 NAS 文件。M3Y-2 启动前不得把本批资格状态解释为已完成修复。
