# 测试 Agent 最新报告：PLM-3B 飞书直读与导入轻量验收

## 1. 测试结论

结论：通过。

本轮按用户要求只做轻量验收，重点覆盖：

- 飞书未配置时安全降级。
- 普通用户访问飞书直读接口返回 HTTP 403。
- CSV / XLSX 导入链路不回归。
- 响应不泄露 token / secret / raw path / storage 字段。

当前未发现 P0 / P1 / P2。建议主 agent 可进入 PLM-3B 收口判断。

说明：`handoff/test-agent/current-prompt.md` 当前仍停留在 PLM-2，开发交付报告已更新为 PLM-3B；本轮按用户最新口径和 `handoff/dev-agent/latest-report.md` 的 PLM-3B 范围执行。

## 2. 执行命令与结果

已执行：

```bash
cd /Users/vc/Documents/数字化交付平台/backend
./mvnw -pl delivery-app -am -DskipTests package

cd /Users/vc/Documents/数字化交付平台
corepack pnpm --dir frontend build
curl -fsS http://127.0.0.1:8080/actuator/health
bash scripts/dev/check-plm3b-feishu-bitable-direct-sync.sh
bash scripts/dev/check-feishu-project-business-profile-import.sh
git diff --check
git diff --cached --check
```

结果：

- 后端构建：PASS。
- 前端构建：PASS，仅保留既有 Vite chunk size warning。
- 后端健康检查：PASS，返回 `{"status":"UP"}`。
- `check-plm3b-feishu-bitable-direct-sync.sh`：PASS=7 FAIL=0。
- `check-feishu-project-business-profile-import.sh`：PASS=10 FAIL=0。
- `git diff --check`：PASS。
- `git diff --cached --check`：PASS。

## 3. 飞书未配置安全降级

验收结果：通过。

专项脚本确认：

- 超级管理员可查询飞书直读健康状态。
- 当前未配置飞书时，健康状态为 `DISABLED`。
- 未确认 apply 被拒绝，不会读取飞书，也不会写平台。
- 未配置飞书时 preview 返回受控业务错误 `FEISHU_BITABLE_NOT_CONFIGURED`，不是 500。
- 响应已脱敏，未返回飞书 App Secret、tenant token、access token、底层表格 token 等敏感信息。

## 4. 普通用户 403

验收结果：通过。

除专项脚本的非 OK 断言外，本轮额外抽查了 HTTP 状态码：

- 普通用户 `GET /api/data-steward/projects/business-profiles/feishu-sync/health`：HTTP 403。
- 普通用户 `POST /api/data-steward/projects/business-profiles/feishu-sync/preview`：HTTP 403。
- 普通用户 `POST /api/data-steward/projects/business-profiles/feishu-sync/apply`：HTTP 403。

响应均带 `traceId`，且未发现 token / secret / path 泄露。

## 5. CSV / XLSX 导入回归

验收结果：通过。

CSV：

- `check-feishu-project-business-profile-import.sh` 通过，PASS=10 FAIL=0。
- 覆盖临时项目创建、CSV 预览、预览阶段不写库、`confirmed=false` 拒绝、`confirmed=true` 只写匹配项目、普通用户导入被拒绝、审计日志存在、禁出字段扫描。

XLSX：

- 额外创建 `/tmp` 临时 XLSX 文件并通过 multipart 上传。
- `POST /api/data-steward/projects/business-profiles/import-preview`：PASS。
- `POST /api/data-steward/projects/business-profiles/import-apply` 且 `confirmed=true`：PASS。
- XLSX 导入后临时项目经营台账写入合同金额、已回款、回款状态、合同甲方和 `profileSource=FEISHU`。
- 测试结束后已归档临时项目，不污染真实项目。

## 6. 禁出字段检查

验收结果：通过。

本轮对飞书 health / preview / apply、普通用户 403 响应、CSV 导入响应、XLSX 导入响应做了禁出字段扫描，未发现：

- `/Volumes`
- `smb://`
- `nas://`
- `storage_path`
- `storage_uri`
- `storagePath`
- `storageUri`
- `object_key`
- `objectKey`
- `bucket`
- `SQL`
- `raw row`
- `tenant_access_token`
- `app_secret`
- `access_token`
- `Authorization`
- `Bearer`
- `token`
- `secret`
- `password`

## 7. 边界确认

- 未配置飞书时只返回安全降级结果，没有真实调用外部飞书。
- 前端没有直连飞书，本轮只验证后端受控接口。
- CSV / XLSX 导入只作用于临时项目，未修改真实项目数据。
- 未触碰 NAS 文件。
- 未引入 Hermes / BIM / parser / indexing。
- 未修改 `docs/**`。

## 8. P0 / P1 / P2

- P0：无。
- P1：无。
- P2：无。

## 9. 收口建议

建议主 agent 收口 PLM-3B。

收口前提醒：当前工作区仍存在其他批次 / 历史并行改动，提交时应按 PLM-3B 范围归类，避免混入无关 Glandar / 可视化等文件。
