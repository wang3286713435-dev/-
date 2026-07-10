# 测试 Agent 当前任务：BIM-LW0 轻量验收

工作目录：

`/Users/vc/Documents/数字化交付平台`

本轮只验收 `BIM-LW0：引擎解耦与能力契约`。采用接口、代码范围和脚本为主的轻量测试，不做浏览器逐页点击，不执行真实模型转换。

## 一、先读

- `handoff/main-agent/bim-lw-multi-engine-task-graph.md`
- `handoff/dev-agent/current-prompt.md`
- `handoff/dev-agent/latest-report.md`
- 本轮 Git diff

## 二、范围门禁

允许：

- `backend/delivery-visualization-adapter/**`
- `scripts/dev/check-bim-lw0-multi-provider-contract.sh`
- `handoff/dev-agent/latest-report.md`

发现以下任一项直接记 P0：

- 修改 `frontend/**`。
- 新增数据库迁移。
- 安装/调用 Blender、IfcOpenShell、web-ifc 或 Revit Bridge。
- 创建真实转换任务或触碰 NAS / MinIO 原文件。
- 修改 Hermes、权限、下载、对象化队列或 `docs/**`。

## 三、功能验收

1. capability API 必须登录，返回五个 provider。
2. `GLANDAR_LEGACY` 必须是 legacy 角色且 `defaultForNewJobs=false`。
3. `NATIVE_GLTF`、`OPEN_IFC`、`BLENDER`、`REVIT_BRIDGE` 在 LW0 只能是 `PLANNED`。
4. preview-options 必须按文件真实扩展名返回路由，不读取正文。
5. RVT 推荐路线必须是 `REVIT_BRIDGE -> OPEN_IFC`，葛兰岱尔只能作为独立 `LEGACY_BIM` 选项。
6. NWD/NWC 不得伪造开源主路线；DWG/DXF 不得伪装成 BIM 可转换。
7. 跨项目 fileId 必须被后端拒绝。
8. 查询前后 `visualization_lightweight_jobs` 数量不变。
9. 旧 `/lightweight-jobs`、葛兰岱尔配置安全模式和 file-access 回归通过。
10. 新响应不得泄露 NAS 路径、对象存储内部字段、Station 地址或凭据。

## 四、必跑

```bash
cd /Users/vc/Documents/数字化交付平台/backend
./mvnw -pl delivery-app -am -DskipTests package

cd /Users/vc/Documents/数字化交付平台
corepack pnpm --dir frontend build
curl -fsS http://127.0.0.1:8080/actuator/health
bash scripts/dev/check-bim-lw0-multi-provider-contract.sh
bash scripts/dev/check-8b-gd1-glandar-adapter-skeleton.sh
bash scripts/dev/check-m3g8-object-first-read-fallback.sh
bash scripts/dev/check-phase2-batch4-file-access.sh http://127.0.0.1:8080 admin 123456 503 506
git diff --check
```

## 五、判定标准

P0：

- 破坏旧 READY Viewer / file-access。
- 新查询创建了转换任务或写入真实文件。
- 越权、跨项目可读或敏感信息泄露。
- 越出本批允许目录。

P1：

- 路由矩阵与冻结口径不一致。
- PLANNED 被展示成可用。
- 葛兰岱尔仍被标成新任务默认主引擎。
- 专项脚本未跟踪或 OpenAPI 缺接口。

完成后将报告写入 `handoff/test-agent/latest-report.md`，给出“通过 / 不通过”、P0/P1/P2 和是否建议收口 BIM-LW0。不要提交 commit。
