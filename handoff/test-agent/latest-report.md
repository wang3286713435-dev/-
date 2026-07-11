# 测试 Agent 最新报告：BIM-LW0-F1 极短复验

## 1. 复验结论

通过。上一轮 P1 已关闭，未发现新的 P0 / P1。

默认真实 `GLANDAR` 运行环境下，旧 8B-GD1 回归脚本不再要求临时切换为 MOCK 或重启后端，已直接通过。BIM-LW0 可以进入主 agent 的收口判断。

本结论只代表“引擎解耦与能力契约”已验证，不代表 Blender、Open IFC / IfcOpenShell / web-ifc 或 Revit Bridge 已经安装、接通或可以执行真实转换。

## 2. P1 关闭验证

执行：

```bash
bash scripts/dev/check-8b-gd1-glandar-adapter-skeleton.sh
```

结果：`PASS=14 FAIL=0`。

当前为 `GLANDAR` 时，脚本实际验证：

- `lightweight-status` 为 GLANDAR 未创建任务口径。
- `viewerAvailable=false`、`taskStatus=NOT_CREATED`。
- `lightweight-plan` 保持 dry-run，`taskCreated=false`、`realConversionExecuted=false`。
- GLANDAR 分支只做状态、计划和 OpenAPI 的只读验证，不调用 lightweight job 创建、job 详情或 Viewer ticket 接口。
- `visualization_lightweight_jobs` 总数保持 `36 -> 36`。
- 测试 file resource 和 model integration 活跃残留均为 `0`。

静态复核：

- 脚本不含 `|| true`。
- GLANDAR 分支没有 `api_post` 调用。
- 任务数、未创建任务、未读取正文和禁止真实转换的断言均存在。
- 本次 F1 仅修改旧 8B-GD1 脚本和开发报告；BIM-LW0 产品代码没有因 F1 再次扩大。

## 3. 其余必跑回归

执行：

```bash
bash scripts/dev/check-bim-lw0-multi-provider-contract.sh
bash scripts/dev/check-m3g8-object-first-read-fallback.sh
bash scripts/dev/check-phase2-batch4-file-access.sh http://127.0.0.1:8080 admin 123456 503 506
git diff --check
git diff --cached --check
```

结果：

- BIM-LW0 provider / 路由专项：`PASS=9 FAIL=0`。
- M3G-8 对象优先读取回归：`PASS=7 FAIL=0`。
- Phase2 batch4 file-access：`PASS=18 FAIL=0`。
- `git diff --check`：PASS。
- `git diff --cached --check`：PASS。

专项继续确认：四个新 provider 均为 `PLANNED`，`GLANDAR_LEGACY.defaultForNewJobs=false`，RVT 仅返回计划中的 `REVIT_BRIDGE -> OPEN_IFC` 路线，跨项目 fileId 被拒绝，查询不创建轻量化任务，响应无路径、对象存储内部字段、Station 地址或凭据泄露。

## 4. 边界与未做事项

- 没有启动 Blender、Open IFC / IfcOpenShell / web-ifc 或 Revit Bridge。
- 没有提交真实转换、上传模型、读取模型正文或触碰 NAS / MinIO 原文件。
- 没有新增数据库迁移、前端、`docs/**`、Hermes、下载、对象化队列或权限变更。
- 无关未跟踪文件 `handoff/main-agent/平台侧Hermes智能体适配研发文档.md` 未纳入本批。

P0：无。

P1：无，上一轮旧 8B-GD1 脚本环境不兼容问题已关闭。

P2：无本轮新增问题；此前已知的 Vite chunk size warning 不在本次极短复验范围内，仍为非阻塞项。

## 5. 收口建议

建议主 agent 勾选 BIM-LW0 任务图并提交本批。

提交和收口说明必须保留边界：BIM-LW0 是只读的能力登记、格式路由和安全契约；Blender、Open IFC 与 Revit Bridge 仍是后续 LW1 / LW2 / LW3 批次的真实引擎工作，不得表述为当前已可用。
