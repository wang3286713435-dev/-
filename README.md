# 卓羽智能数据中台

本仓库用于承载卓羽智能数据中台的需求文档、工程源码、测试资产和多 agent 交接文件。

## 当前阶段

项目已经从早期 `v1 MVP` 升级为三期路线：

1. 一期：公司内部 BIM 资产管理试点。
2. 二期：可给客户交付的卓羽智能数据中台完整版。
3. 三期：增值服务和客户持续服务。

下一步业务开发重点是一期：

- 几百个 BIM 项目统一建档。
- NAS 原地接管，不搬迁大文件。
- 通过项目清单和 NAS 路径映射建立项目资产台账。
- 扫描 `.rvt`、`.dwg`、`.ifc`、`.nwd`、`.nwc`、`.dxf`、`.pdf` 等建模和图纸文件。
- 高置信文件自动入库，低置信文件进入待审核队列。
- 模型/图纸文件元数据、路径、版本、专业、checksum 可检索。
- 提供容量看板、SQL View、事件流和 REST/OpenAPI。
- 为企业内核级 agent 提供 API Key、项目范围授权和稳定读模型。
- 物理删除 NAS 文件必须申请、审核、隔离 30 天后再永久删除。

## 目录说明

- `docs/`：需求、架构、验收、实施路线和 Windows 迁移文档。
- `backend/`：Java + Spring Boot 模块化单体后端。
- `frontend/`：Vue 3 + TypeScript + Element Plus 前端。
- `infra/`：MySQL、Redis、MinIO、Nginx 和部署辅助配置。
- `scripts/`：macOS/Linux Bash 与 Windows PowerShell 开发脚本。
- `handoff/`：主 agent、开发 agent、测试 agent、Windows agent 交接文件。

## 关键文档

- 当前 DataHub × Collab 归档和接手路线：[handoff/main-agent/datahub-collab-project-transfer-20261208.md](handoff/main-agent/datahub-collab-project-transfer-20261208.md)
- 最新 PRD：[docs/07-complete-delivery-prd.md](/Users/vc/Documents/数字化交付平台/docs/07-complete-delivery-prd.md)
- 验收与企业 agent 对接：[docs/08-acceptance-and-agent-integration.md](/Users/vc/Documents/数字化交付平台/docs/08-acceptance-and-agent-integration.md)
- 架构设计：[docs/03-architecture-and-system-design.md](/Users/vc/Documents/数字化交付平台/docs/03-architecture-and-system-design.md)
- Windows 迁移：[docs/09-windows-dev-migration.md](/Users/vc/Documents/数字化交付平台/docs/09-windows-dev-migration.md)
- Windows Codex 接手入口：[handoff/windows-agent/current-prompt.md](/Users/vc/Documents/数字化交付平台/handoff/windows-agent/current-prompt.md)

## 本地启动

macOS / Linux：

```bash
bash scripts/dev/bootstrap-infra.sh
bash scripts/dev/start-backend.sh
bash scripts/dev/start-frontend.sh
```

Hermes 分支本地预览默认使用后端 `18080`、前端 `5174`，前端 `/api` 会代理到当前分支后端，避免误连平台主线 `8080` / `5173`。

Windows PowerShell：

```powershell
.\scripts\dev\bootstrap-infra.ps1
.\scripts\dev\start-backend.ps1
.\scripts\dev\start-frontend.ps1
```

样板账号：

- 用户名：`platform.admin`
- 密码：`Admin@123`

## 协作方式

- 主 agent：负责需求冻结、架构守门、任务拆分、prompt 编写、验收裁决。
- 开发 agent：负责按授权目录实现代码。
- 测试 agent：负责按验收口径执行测试、记录缺陷和回归结论。
- Windows agent：负责接收项目、验证 Windows 环境和回写迁移报告。

Agent 协作细则见 [docs/agents/00-session-governance.md](/Users/vc/Documents/数字化交付平台/docs/agents/00-session-governance.md)。
