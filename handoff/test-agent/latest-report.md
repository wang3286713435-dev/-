# 测试 Agent 最新报告：MOBILE-1 手机 / iPad 端适配验收

## 1. 测试结论

结论：通过。

当前未发现 P0 / P1。仅保留既有非阻塞 P2：前端生产构建仍有 Vite chunk size warning。

本轮按 MOBILE-1 验收计划覆盖：

- 改动范围检查。
- 前端构建、后端健康检查、`git diff --check`。
- M3G-8 对象优先读取回归。
- Phase2 batch4 file-access 回归。
- 手机 / iPad / 桌面多视口浏览器冒烟。
- 文件管理移动端目录入口和目录抽屉。
- BIM 协同与 Viewer 移动端基础可用性。

建议主 agent 收口 MOBILE-1，并只提交本批前端与 handoff 报告改动；无关未跟踪 Hermes 文档不得混入提交。

## 2. 范围检查

当前 MOBILE-1 改动范围符合预期：

- `frontend/src/modules/core/layout/AppLayout.vue`
- `frontend/src/modules/data-steward/components/AssetProjectFileBrowser.vue`
- `frontend/src/modules/data-steward/pages/AssetCatalogPage.vue`
- `frontend/src/modules/data-steward/pages/AssetOverviewPage.vue`
- `frontend/src/modules/data-steward/pages/AssetProjectDetailPage.vue`
- `frontend/src/modules/visualization/bim-collab/BimCollaborationIsland.css`
- `frontend/src/modules/visualization/components/GlandarViewerCanvas.vue`
- `frontend/src/modules/visualization/pages/DigitalTwinDashboardPage.vue`
- `frontend/src/styles/index.css`
- `handoff/dev-agent/latest-report.md`
- `handoff/test-agent/latest-report.md`

未发现 `backend/**`、数据库迁移、`docs/**`、权限规则、Hermes、NAS 写入、对象存储、下载核心逻辑被纳入本批。

仍有无关未跟踪项：

- `handoff/main-agent/平台侧Hermes智能体适配研发文档.md`

该文件未纳入 MOBILE-1。

## 3. 必跑命令结果

已执行：

```bash
corepack pnpm --dir frontend build
curl -fsS http://127.0.0.1:8080/actuator/health
git diff --check
bash scripts/dev/check-m3g8-object-first-read-fallback.sh
bash scripts/dev/check-phase2-batch4-file-access.sh http://127.0.0.1:8080 admin 123456 503 506
```

结果：

- 前端构建：PASS，仅既有 Vite chunk size warning。
- 后端健康检查：PASS，返回 `{"status":"UP"}`。
- `git diff --check`：PASS。
- M3G-8 对象优先读取回归：PASS=7 FAIL=0。
- Phase2 batch4 file-access 回归：PASS=18 FAIL=0。

说明：`check-phase2-batch4-file-access.sh` 使用默认项目 `1/2` 会因当前库不存在或无权访问而失败；改用真实项目 `503/506` 后通过。

## 4. 浏览器验收结果

使用浏览器自动化覆盖以下视口：

- 手机：375x812、390x844、430x932。
- iPad：768x1024、820x1180、1024x1366。
- 桌面：1440x900。

覆盖页面：

- `/data-steward/catalog`
- `/data-steward/assets/503?tab=dashboard`
- `/data-steward/assets/503?tab=files`
- `/bim-collaboration`
- `/data-steward/assets/503?tab=bim`
- `/visualization/glandar-viewer?projectId=503&jobId=32&modelFileId=3813`

结果：

- 手机 / iPad / 桌面均未发现白屏。
- 手机 / iPad / 桌面均未发现横向溢出。
- 手机文件管理页存在“目录”入口，目录抽屉可打开。
- 项目管理、项目启动台、文件管理、BIM 协同页面均可打开。
- Viewer 页面在手机视口下无横向溢出，Viewer 页面/控件存在，未发现明显前端运行错误。
- 未发现 `timeout of 10000ms exceeded`、`Cannot read`、`undefined is not a function` 等错误文本。

## 5. P0 / P1 / P2

P0：无。

P1：无。

P2：

- 前端生产构建仍有既有 Vite chunk size warning。
- 本轮未做微信小程序开发，MOBILE-1 仅代表移动 Web 基线。
- Viewer 深度手势能力仍依赖葛兰岱尔引擎本身；本轮验收确认移动端布局、入口和基础页面可用。

## 6. 收口建议

建议收口 MOBILE-1。

收口提交时只纳入 MOBILE-1 范围文件和本测试报告，不纳入无关未跟踪 Hermes 文档。
