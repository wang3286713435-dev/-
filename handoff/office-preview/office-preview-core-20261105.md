# Office 本机预览核心交接（2026-11-05）

## 实现边界

本分支仅新增 Office 预览核心。未操作正式服务、正式数据库、NAS 或 MinIO，未上传公司文档。测试文档全部自造。未修改员工权限规则，沿用协同 WorkspaceAccess 的每次访问校验及撤权守卫。

支持 doc/docx/xls/xlsx/ppt/pptx，按需生成。首次通过 files-v2 PREVIEW 请求时：授权固定源 revision → 持久 artifact/任务意图 → OFFICE_PREVIEW 任务 → 本机受限 LibreOffice → PDF → 持久对象写入意图 → MinIO 精确对象版本校验 → 绑定 PDF artifact 的短时票据。DOWNLOAD 继续使用原文件。

不是将源文件直接标记为 PDF 可用。AVAILABLE 只在 PDF 已转换、精确对象版本写入及校验完毕后发布。

## 前端契约

- 首次及轮询应固定点击行 `access.identity.revisionId`，调用现有 `issueUnifiedFileRevisionAccessTicket`，禁止轮询期间自动改成 current revision。
- `OFFICE_PREVIEW_PROCESSING` / HTTP 202：正在生成，`data=null`，可有界轮询。
- `OFFICE_PREVIEW_FAILED` / HTTP 409：终态失败，停止自动轮询。
- `OFFICE_PREVIEW_UNAVAILABLE` / HTTP 503：预览服务未启用，停止自动轮询。
- 现有权限、版本变化、资源不存在错误仍停止访问。产物 URL 为现有受控 `/api/collaboration/asset-content/{handle}`，无公开 MinIO URL，无外网 Office 服务。

## 手动重试契约

`POST /api/collaboration/projects/{projectId}/files-v2/files/{fileId}/revisions/{revisionId}/preview-tasks:retry`，沿用协同 workspace 请求头和 opaque file/revision ID，成功 HTTP 202、`ApiResponse.success(null)`、no-store。只有当前有 PREVIEW 权限的成员可请求，重试与审计在同一事务内。

FAILED/CANCELLED 任务重置为 PENDING；保留同一个 task UUID 和已有 attempt 台账，下一次领取增加 lease epoch。PENDING/RUNNING/SUCCEEDED 或已有 AVAILABLE 结果重复请求幂等。不自动重试终态错误。未开始的任务返回 `OFFICE_PREVIEW_NOT_STARTED` / 409，非 Office 文件返回 `OFFICE_PREVIEW_UNSUPPORTED` / 409。前端显式按钮由主会话接入；成功后继续用同一 revision 请求原预览票据。

## 部署参数（只供审核，未启用正式服务）

- `delivery.office-preview.enabled=true`
- `delivery.office-preview.executable=/Users/vc/.zhuoyu-delivery/tools/office-preview-26.8.2/LibreOffice.app/Contents/MacOS/soffice`
- `delivery.office-preview.work-root=<受控本机临时工作目录>`
- `delivery.office-preview.engine-profile=libreoffice-26.8.2/pdf-v1`
- 依赖既有 `delivery.file-task.worker-enabled=true`。
- MinIO 默认 bucket 必须已启用完整版本控制；本实现只检查，不修改 bucket 配置。
- V118 已在隔离 MySQL 8.0.39 上验证 V1..V115 + V118 完整迁移及约束。V116 不属于此功能；与主分支 metadata V117 的组合启动仍由主会话验收，本分支不将独立迁移结果计为组合通过。
- 本次重试补丁无新增配置或迁移。V118 不依赖 V117 metadata 字段。

固定边界：源文件 200 MB、PDF 100 MB、工作目录 500 MB/20000项、单转换3分钟、最多2000页、单实例串行转换，CPU/单文件硬限制。输入完整 SHA-256/字节数检查，禁宏、禁网络、禁任意文件读取。仅随机0700短目录内 Unix socket 放行，用于 LibreOffice IPC；不允许无沙箱 fallback。取消或失败只清理本次自有临时目录和进程。

## 持久性与清理关系

V118 为 `data_preview_artifacts` 增加 Office 精确源/引擎/对象身份，增加 `data_office_preview_object_intents` 保存每次租约的 planned/verified/published 对象写入记录，票据表增加 artifact FK。对象 key 为 `office-preview/{sourceIdentityDigest}/{leaseEpoch}.pdf`。

artifact+入队意图用独立事务提交，即使202异常导致上层请求回滚也保留。发布持有对应 task 租约行锁并核对 token/epoch/有效期。过期执行者不能发布；写后丢失租约的物理对象仍可由 attempt 台账定位。

最终空平台 reset 顺序须考虑：票据表、`data_office_preview_object_intents` 均先于 `data_preview_artifacts`。不删除 NAS 源文件。

## 已验证证据

耐久目录：`/Users/vc/.zhuoyu-delivery/acceptance/office-preview-core-20261105/`

- `office-chain-tests-2.log`：38项测试 PASS；含六格式真实受限转换、源身份、事务意图、协同原权限/票据回归。
- `six-formats/`：六种真实格式的自造源文件、转换 PDF、PDF SHA-256/页数。中文文本断言通过；doc/docx各1页，xls/xlsx/ppt/pptx各2页。
- `sandbox-network-proof.json`：自造本机HTTP服务，正常请求成功，沙箱请求失败且服务未收到请求。
- `sandbox-denials.json`：自造沙箱外文件读取 Operation not permitted。
- `office-final-contract-tests-2.log`：最终47项测试PASS、完整app模块编译通过；含5项H2持久意图/租约竞争测试、files-v2能力分类及票据权限回归。上一轮app穷尽TaskType switch编译失败已补OFFICE_PREVIEW→PREVIEW并通过重跑。

- `office-retry-regression.log`：新增授权重试后窄回归42项PASS（Office意图6项、协同36项），BUILD SUCCESS。
- `isolated-20261105-021459/acceptance.json`、`maven.log`：MySQL **8.0.39** + 自有 MinIO 整链测试 PASS；真实 V118 迁移、AVAILABLE 缺物理版本约束拒绝、files-v2 HTTP 200 PDF / 206 Range；同 key 新错误 latest 不替代绑定版本；物理写成功而 ACK 未知保留 PLANNED 意图，受权 HTTP 手动重试同 task epoch2 成功；实际重启自有 MySQL/MinIO 后新 worker 恢复超时 RUNNING 租约；真实成员 auth_version 改变后旧 PDF 票据401、workspace撤销；删除精确绑定版本后 fail closed。
- 同目录 `cleanup.json`：两个精确自有容器 stopExit 均为0；随机测试凭证文件已清理；无残留自有测试进程或容器。正式服务未触碰。
- 可复现隔离入口：`scripts/dev/check-office-preview-isolated.py`。只创建随机名称、自有动态回环端口容器，不挂宿主数据卷。初次 MySQL8.4 默认 collation 在历史V66失败，后续按历史 utf8mb4_unicode_ci 用8.0.39完成验证；不将8.4试验算通过，不修改历史迁移。

整链测试实际执行 WorkspaceAccess、成员/角色/票据/审计 JDBC 仓库及 HTTP 服务；根 ProjectAccess、team reconciliation 和文件查询投影使用隔离桩。因此它不替代主分支简单权限组合验收或真实员工浏览器验收。

## 尚未验收/未宣称交付

1. 主分支 V117 + V118 和其他开发分支的组合启动与整体验收。
2. 浏览器固定 revision 轮询及 PDF 实际排版验收；本轮验证 PDF 可解析、文本和页数，不等于视觉排版验收。
3. 终态失败 Office 预览的前端显式重试按钮，由主会话接入上述已验证 API。
4. 正式配置、发布和真实员工会话验收交由主会话按整体授权协调。
