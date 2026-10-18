# Collab 完整文件管理器前后端集成候选交接

日期：2026-08-16

状态：`GO_FOR_MAIN_ISOLATED_INTEGRATION / NOT_RELEASED`

## 1. 候选身份

- 候选工作树：`/private/tmp/zhuoyu-collab-file-manager-m2-ui-20260816`
- 候选分支：`codex/collab-file-manager-m2-ui-20260816`
- 共同主线基线：`40a933cd38c3014a7c49da8a910a7ae6d37ca155`
- 候选 HEAD：`51f47b1f1ce9b4c9d8cc40198521e872013736dd`
- M2 后端基线：`30c2cff50ae0b53838e1f1deef4074aceee446bb`
- 高级领域/API：`d8d741c16d082c5b3bf132748168643804b0bfac`
- 高级页面接线：`51f47b1f1ce9b4c9d8cc40198521e872013736dd`
- 数据库迁移：`V97`（M1）与 `V98`（M2）；main 集成时必须重新计算空闲版本，禁止覆盖已经进入 main 或正式库的迁移。

截至交接生成时，候选是共同基线之后的完整直线后继（`main...candidate = 0/25`）。不得只摘取最后两笔前端提交；必须在干净集成工作树中同步完整候选，或逐项证明 main 已拥有其 M1/M2 前置提交。

## 2. 已完成能力

Collab 正式项目文件页已接入 DataHub 同一套目录、文件、版本、对象和权限契约，不建立第二套台账：

- 任意深度目录树、当前层分页、项目搜索、详情、预览和下载。
- 新建目录、普通文件上传、改名、移动、复制、回收和恢复。
- 普通文件历史版本时间线、固定版本预览/下载、上传新版本及切换当前版本。
- BIM 源文件继续 fail closed，并引导到模型模块绑定稳定模型身份后上传。
- 显式多选、当前页全选、Ctrl/Command 与 Shift 连续选择。
- 批量移动、复制、回收和 ZIP；动作只取全部选中项 `allowedActions` 的交集。
- 目录复制、批量、ZIP 后台任务的进度、失败项、取消、刷新和受控 ZIP 下载。
- 项目切换、迟到响应、旧 rowVersion、跨项目资源和不可用对象全部 fail closed。

本批复核并修正了两个会阻断真实使用的状态映射：

- 文件版本可读状态使用后端当前 `READY`，同时兼容既有 `AVAILABLE`。
- 后台任务成功状态使用后端当前 `SUCCEEDED`；ZIP 只有在 `SUCCEEDED` 后才允许签发下载票据。

## 3. 已完成本地门禁

- Collab：`496` 项通过，失败 `0`。
- 共享契约：`63` 项通过，失败 `0`。
- Collab `vue-tsc --noEmit`：通过。
- 共享契约 `tsc --noEmit`：通过。
- Collab 生产构建：通过；明确使用 `VITE_DATAHUB_BASE_URL=https://datahub.zhuoyusmart.top/`。
- 生产 app bundle 精确扫描：未发现 JDBC、MySQL/MinIO URL、bucket/object key、协同会话头、占位域名或构建凭据。
- `git diff --check`：通过。
- 候选工作树：干净。

本地生产构建仍有既有 BIM Viewer 大 chunk 告警；不是本批文件管理器错误，也未扩大 Viewer 代码。

## 4. main 必须完成的集成与隔离验收

main 当前工作树在本交接生成时存在未完成的合并冲突；不得在该 dirty 工作树直接集成。请在当前任务自然收口后：

1. 从最新、干净 main 创建独立集成工作树。
2. 同步完整候选 `51f47b1f...`；若 main 已前进，先重算提交重叠、迁移版本及 OpenAPI 差异。
3. 若 `V97/V98` 已占用，将本候选迁移顺延到新的空闲版本，禁止改写正式已执行迁移。
4. 运行 MySQL 8.4 `fresh -> 最新版本` 与 `正式当前版本 -> 最新版本` 两条迁移链。
5. 运行完整后端 reactor、共享契约生成一致性、DataHub、Collab、小程序测试与生产构建。
6. 在 `18184 + 隔离 schema + 一次性 MinIO bucket/prefix + 隔离项目` 启动统一候选；不得操作正式 `8080`、正式库或正式 MinIO 数据。
7. 在真实浏览器完成正向与 fail-closed 路径：
   - 至少三层目录、分页、搜索、详情、当前/固定历史版本预览下载。
   - 新建、上传、上传新版本、改名、移动、复制、回收、恢复。
   - V1-V5 切到 V2 再切回 V5，旧版本保持不变，旧 CURRENT 票据失效。
   - 显式多选、权限交集、批量逐项结果、目录复制原子发布。
   - ZIP 成功、取消、失败项、受控下载；5,000 文件/20 GiB 边界在 prepare 阶段处理。
   - 撤权、回收、对象失效、跨项目 handle、旧 rowVersion 和幂等冲突全部拒绝。
   - DataHub、Collab、小程序在 10 秒内读到同一变化。
   - 1440px、1180px、390px、键盘焦点与基础辅助技术门禁。
8. 只有隔离验收全部通过，才能给出 `GO_FOR_FORMAL_RELEASE / NOT_RELEASED`。

## 5. 正式发布要求

正式发布由 main 单独裁决并执行：

- 发布前备份数据库、当前统一 JAR 与 Collab 静态站。
- 先迁移数据库和部署统一 JAR，再部署本候选 Collab 静态包，避免前端先暴露后端尚未存在的 M2 操作。
- 复核正式 health、Flyway、JAR SHA、OpenAPI SHA、Collab 静态 SHA 和真实员工会话。
- BIM Worker、Retry、Remote Gateway、Submission、Activation 等模型转换开关保持原状态；本批不因文件管理器发布而开启。
- 失败时先回退 Collab 静态站并关闭高级入口，再按 main 的统一 JAR/数据库兼容策略回退；不得删除已经成功上传的文件、版本或任务台账。

发布后请返回：最终 main SHA、PID、JAR SHA、Flyway 版本/成功/失败数、OpenAPI SHA、Collab 静态 SHA、正向/拒绝路径结果、正式环境开关和回滚制品路径。

## 6. 明确未完成事项

当前候选没有在正式环境发布，也没有把本地单元/构建测试冒充真实 E2E。大目录复制、20 GiB ZIP、三端 10 秒一致性和正式员工会话必须由 main 的隔离统一候选实际验证后，才允许宣称“Collab 完整文件管理器可正式发布”。
