# Collab 完整项目文件管理器接入实施计划

日期：2026-08-16

状态：待用户确认

权威规格：

- `docs/superpowers/specs/2026-07-23-collaboration-unified-file-manager-design.md`
- `docs/superpowers/specs/2026-08-16-collaboration-full-file-manager-integration-design.md`

规划基线：

- `main@0fc95dd6b2e09768530c2bd1330cd495899fc9f1`
- 规划分支：`codex/collab-full-file-manager`
- 规划工作树：`/private/tmp/zhuoyu-collab-full-file-manager-20260816`

实施开始时必须重新读取最新 main，不得把上述规划 SHA 当作长期冻结基线。

## 1. 总体目标和完成定义

本计划把 Collab 从旧的平铺文件页升级为与 DataHub 共用同一权威台账的完整项目文件管理器。

最终完成必须同时满足：

1. Collab 展示每个项目已经投影完成的真实目录树，支持懒加载、分页、搜索、详情、预览和下载。
2. 员工可在 Collab 新建目录、上传文件或新版本、改名、移动、复制、回收和恢复。
3. 普通文件版本、批量操作、目录复制和 ZIP 形成可恢复的后台任务闭环。
4. DataHub、Collab 和小程序读取同一目录、文件、版本、对象和变更事件，不生成 Collab 镜像台账。
5. 所有写操作由 main-owned 共享后端执行；Collab 前端不直连 `/api/data-steward/**`。
6. 每个批次经过真实用户路径与 fail-closed 路径验收后，由 main 独立裁决发布。

## 2. 总依赖图

```mermaid
flowchart TD
    B0["最新 main 与正式指纹"] --> R1["CFM-READ 前端红灯"]
    R1 --> R2["真实目录页面接线"]
    R2 --> R3["CFM-READ 候选验收"]
    R3 --> R4["main 静态发布裁决"]

    B0 --> M1["main 冻结 Collab 命令契约"]
    M1 --> M2["main 接共享上传和日常命令"]
    M2 --> U1["Collab 上传任务中心"]
    M2 --> C1["Collab 日常文件命令"]
    U1 --> C2["CFM-COMMAND 隔离验收"]
    C1 --> C2
    C2 --> C3["main 命令批发布裁决"]

    M2 --> M3["main 补版本/目录复制/ZIP/Outbox"]
    M3 --> A1["Collab 版本与批量界面"]
    M3 --> A2["Collab ZIP 与长任务界面"]
    A1 --> A3["CFM-ADVANCED 隔离验收"]
    A2 --> A3
    A3 --> A4["main 完整版发布裁决"]
```

## 3. 所有批次共同遵守的规则

### 3.1 工作树和提交

- 开始实施时，从最新、已验收的 main 建立新的干净 `codex/` 工作树。
- main 当前工作区中的 test-agent 报告、`.superpowers/` 和构建产物属于其他任务，不得修改或暂存。
- 每次提交只精确暂存所属文件，不使用 `git add -A`。
- 每个批次保持可独立回滚，不把前端、后端、迁移和发布证据塞入一个巨型提交。

### 3.2 TDD 顺序

每个行为严格执行：

1. 写一个能描述员工行为或安全边界的失败测试。
2. 运行测试，确认失败原因就是目标缺口。
3. 完成最小实现。
4. 运行聚焦测试转绿。
5. 重构并运行该端完整测试、类型检查和生产构建。

禁止先实现后补字符串扫描测试。布局合同、状态机、网络序列化和后端权限都必须有可执行行为测试。

### 3.3 权限和数据边界

- 客户端只传 opaque handle、用户输入、幂等键和并发版本。
- 后端每次重验账号、项目锁定、实时成员、动作权限和资源归属。
- 未对象化、回收、扫描未通过、对象不可读或版本漂移均 fail closed。
- 不返回 NAS 路径、bucket、object key、storage URI 或数据库内部 ID。
- 前端只显示后端 `allowedActions` 与本版本实际接口的交集。

## 4. 批次 0：开始前实时基线

### 任务 0.1：同步最新 main

执行：

```bash
git -C /Users/vc/Documents/数字化交付平台 rev-parse HEAD
git -C /Users/vc/Documents/数字化交付平台 status --short
git -C /Users/vc/Documents/数字化交付平台 log -12 --oneline
```

记录：

- main SHA、最高 Flyway、正式 PID/JAR SHA/health。
- 正式 Collab 静态版本和回滚制品。
- 正式 OpenAPI 中 `files-v2` 路由。
- C塔及至少两个大项目的目录、文件和未覆盖数量。
- `VITE_COLLAB_UNIFIED_FILE_MANAGER` 在正式构建中的实际状态。

退出门禁：若 main 已新增同类文件命令或迁移，先更新本计划的接口缺口和迁移判断，不能重复实现。

### 任务 0.2：建立干净实现工作树

从执行时最新 main 创建新的实现分支。规划工作树只保留文档，不直接承担长期功能开发；若 main 已前进，设计与计划提交先以文档窄提交同步到实现分支。

退出门禁：实现工作树 `git status --short` 为空，且基线与最新 main 一致。

## 5. CFM-READ：启用真实目录和内容访问

该批不新增 Flyway，不改共享后端业务，只完成已经存在的 Collab 查询、票据和页面接线。

### 任务 R1：把正式页面切换行为锁成失败测试

负责文件：

- 修改 `collaboration-frontend/src/components/files/project-files-view-contract.test.ts`
- 新增 `collaboration-frontend/src/components/files/file-manager-production-entry.test.ts`
- 修改 `scripts/dev/check-fm1-readonly-file-manager.sh`

失败测试要求：

- `ProjectFilesView.vue` 默认挂载 `UnifiedProjectFilesCandidate`，不依赖生产环境变量。
- 旧的全量 `listProjectFiles` 不再是正式文件页主路径。
- 生产构建产物包含 `files-v2/root`、目录加载和详情路径。
- 生产构建产物不能仅因没有环境变量而 tree-shake 新管理器。

红灯证据：当前代码仍判断 `VITE_COLLAB_UNIFIED_FILE_MANAGER === 'true'`，默认构建不满足合同。

### 任务 R2：默认启用统一文件管理器

负责文件：

- 修改 `collaboration-frontend/src/views/ProjectFilesView.vue`
- 修改 `collaboration-frontend/src/components/files/UnifiedProjectFilesCandidate.vue`
- 仅测试证明必要时修改 `collaboration-frontend/src/components/files/FileManagerWorkspace.vue`

实现：

- 移除正式运行对旧功能开关的依赖。
- 正式页面只挂载统一文件管理器。
- 保留 session invalid、项目切换、页面卸载和请求取消边界。
- 旧页面组件暂不物理删除，先证明没有运行时引用；确认无消费者后在独立清理提交移除。

### 任务 R3：目录、分页和搜索回归

负责文件：

- 扩展 `collaboration-frontend/src/components/files/file-browser-controller.test.ts`
- 扩展 `collaboration-frontend/src/components/files/file-browser-state.test.ts`
- 扩展 `collaboration-frontend/src/api/unified-file-browser-read-port.test.ts`
- 必要时修改对应 `.ts` 实现

测试：

- 根目录只加载一次。
- 展开目录只取直接子级，多页目录不会漏掉后续子目录。
- 当前目录、子树和项目搜索使用正确 scope。
- 页码只映射已知服务端 cursor，不下载全部文件分页。
- 旧项目、旧目录、旧搜索和旧详情响应全部丢弃。
- opaque handle 始终按字符串原样回传。
- 目录移动后的旧缓存不制造环路或多父级。

### 任务 R4：详情、版本、预览和下载

负责文件：

- 扩展 `collaboration-frontend/src/components/files/FileDetailPanel.vue`
- 扩展 `collaboration-frontend/src/components/files/FileBrowserList.vue`
- 扩展 `collaboration-frontend/src/components/files/UnifiedProjectFilesCandidate.vue`
- 扩展 `collaboration-frontend/src/api/unified-file-browser-read-port.ts`
- 添加或扩展对应测试

实现与测试：

- 详情响应的项目和文件 handle 必须与点击目标一致。
- 展示当前版本、历史版本、上传人、时间、说明和存储可用状态。
- 当前版本与固定历史版本分别签发票据。
- 图片、PDF、Office、普通下载和大文件受控下载使用真实返回的打开方式。
- NAS-only、对象修复态、回收态不显示内容动作。
- 新窗口预开失败、弹窗拦截、票据过期和成员撤权有可理解反馈。

### 任务 R5：桌面与降级窄屏体验

负责文件：

- `collaboration-frontend/src/components/files/FileManagerWorkspace.vue`
- `FileDirectoryNavigator.vue`
- `FileBrowserToolbar.vue`
- `FileBrowserList.vue`
- `FileDetailPanel.vue`
- `FileManagerDrawer.vue`
- `collaboration-frontend/src/styles/main.css`（仅共享页面布局必要时）
- 对应组件合同测试

门禁：

- 桌面三栏不出现横向页面滚动。
- 目录和详情栏可收起，主列表不会被压到不可用。
- 1180px 以下使用抽屉；390px 浏览、预览、下载仍可用。
- 键盘可进入目录、选择文件、打开详情、预览和下载。
- 焦点、加载、空态、错误态和选中态不仅依赖颜色。

### 任务 R6：CFM-READ 自动化与真实候选验收

命令：

```bash
corepack pnpm --dir packages/platform-contracts test
corepack pnpm --dir packages/platform-contracts typecheck
corepack pnpm --dir collaboration-frontend test
corepack pnpm --dir collaboration-frontend typecheck
corepack pnpm --dir collaboration-frontend build
bash scripts/dev/check-main-query1-unified-file-read.sh
git diff --check
```

真实候选：

- 使用 `18184` 统一候选，只读连接隔离或受控只读数据。
- 用已登录 Collab 会话打开 C塔项目。
- 验证项目根、至少三层目录、分页、搜索、详情、当前/历史版本预览和下载。
- 浏览器网络证明没有全量 5,757 文件响应。
- 浏览器控制台错误为 0，响应和日志敏感扫描为 0。

交付状态：`CFM_READ_GO_FOR_MAIN_STATIC_RELEASE / NOT_RELEASED`。

建议提交：

1. `test(collaboration): require unified project file manager in production`
2. `feat(collaboration): enable shared project directory browser`
3. `test(collaboration): verify real directory and file access`

## 6. main 后端窄任务 M1：Collab 统一命令门面

CFM-READ 开发可与 M1 并行，但 CFM-COMMAND 页面不得猜路由或 DTO。

### 任务 M1.1：冻结共享契约

main 负责文件方向：

- `backend/delivery-shared/src/main/java/com/zhuoyu/delivery/shared/contract/file/**`
- `backend/delivery-collaboration/src/main/java/com/zhuoyu/delivery/collaboration/file/**`
- `backend/delivery-app/src/main/java/com/zhuoyu/delivery/integration/collaboration/**`
- 对应测试与 OpenAPI 生成

要求：

- 增加 `UnifiedFileCommandController / Service / Gateway` 或等价命名。
- Collab controller 只接收 opaque handle，不接收 NAS 路径或底层数字 ID。
- app adapter 复用 `ControlledNasApplicationService`、`ResumableUploadFacade`、权限、审计和版本服务，不复制 Repository/SQL。
- 每次命令重新校验 workspace、成员、动作和资源项目归属。
- 错误码、动作、任务状态加入共享 OpenAPI 和 `platform-contracts`。

### 任务 M1.2：先交付现有能力适配

第一组后端能力：

- 目录 create / rename / move / trash。
- 文件 rename / move / copy / trash。
- 回收站 list / restore。
- resumable upload 全状态机。
- 项目变更游标。

main 必须补测：跨项目 handle、撤权、回收祖先、并发版本、幂等冲突、NAS-only、内部 ID 和存储定位泄漏。

### 任务 M1.3：权限核对

- 证明有效内部项目成员按已确认政策获得文件动作。
- 观察者和外部成员保持精确只读或无权。
- 若当前 V89/V90 角色迁移不能覆盖“所有有效内部项目成员”，由 main 领取下一空闲 Flyway 或实现明确的后端派生规则。
- 本任务不预占迁移编号。

退出门禁：main 返回干净提交链、OpenAPI、全后端测试、MySQL fresh/upgrade、18184 隔离结果和未发布声明。

## 7. CFM-COMMAND：上传和日常文件管理

依赖：M1.1–M1.3 全部完成并同步共享契约。

### 任务 C1：Collab 命令网络适配器

新增：

- `collaboration-frontend/src/api/unified-file-command-port.ts`
- `collaboration-frontend/src/api/unified-file-command-port.test.ts`
- `collaboration-frontend/src/types/file-command.ts`（仅生成契约不足以表达 UI 状态时）

测试：

- opaque handle 原样传输。
- `Idempotency-Key`、`expectedRowVersion` 和上传分片头准确。
- workspace token 只发给精确 Collab 同源路径。
- 401/403/409/410/412/413/423/429 映射为稳定中文动作。
- 不调用 `/api/data-steward/**`，不读取底层 storage 字段。

### 任务 C2：上传协调器与任务抽屉

新增：

- `collaboration-frontend/src/components/files/upload/file-upload-controller.ts`
- `file-upload-controller.test.ts`
- `FileUploadDialog.vue`
- `FileUploadTaskDrawer.vue`
- `FileUploadConflictDialog.vue`

修改：

- `FileManagerWorkspace.vue`
- `FileBrowserToolbar.vue`
- `UnifiedProjectFilesCandidate.vue`

能力：

- 多文件、文件夹和拖拽。
- 分片摘要、进度、暂停、继续、取消和失败重试。
- 同名普通文件选择跳过或新版本。
- 模型文件分流到既有模型身份流程，不按名称猜 modelId。
- 页面刷新后按安全指纹重新选择本地文件恢复。
- 上传完成后按项目变化游标刷新当前目录。

### 任务 C3：新建、改名、移动和复制

新增：

- `FileCreateDirectoryDialog.vue`
- `FileRenameDialog.vue`
- `FileMoveDialog.vue`
- `FileCopyDialog.vue`
- `file-command-controller.ts`
- `file-command-controller.test.ts`

修改：

- `FileBrowserToolbar.vue`
- `FileBrowserList.vue`
- `FileDirectoryNavigator.vue`
- `FileDetailPanel.vue`
- `UnifiedProjectFilesCandidate.vue`

规则：

- 动作只在 `allowedActions` 中显示。
- 目录选择器按需加载，不一次下载全树。
- 禁止选择自身、后代或其他项目。
- 冲突默认不覆盖；员工可取消、跳过或使用后端建议安全名称。
- 成功后只失效受影响目录和详情缓存。

### 任务 C4：回收站和恢复

新增：

- `FileRecycleBinDrawer.vue`
- `FileTrashConfirmDialog.vue`
- `FileRestoreConflictDialog.vue`
- 回收站状态/控制器及测试

能力：

- 文件与目录只进入逻辑回收站。
- 显示删除人、原位置、删除时间和剩余天数。
- 回收根生效后后代从普通列表、搜索和票据立即失效。
- 恢复冲突使用后端返回的安全名称，不由前端拼接路径。
- 不提供提前永久删除按钮。

### 任务 C5：命令批隔离 E2E

固定环境：

- `18184` 候选 JAR。
- 隔离 MySQL schema 与仅允许该 schema 的账号。
- 一次性 MinIO bucket/prefix。
- 隔离 ClamAV。
- 隔离项目和内部成员/观察者/外部成员账号。

业务闭环：

1. Collab 新建三层目录并上传普通文件。
2. DataHub 直接读到相同目录、文件、版本和对象。
3. Collab 改名、移动、复制、回收和恢复。
4. DataHub 再次读取完全相同结果。
5. DataHub 执行反向操作，Collab 在 10 秒内看到变化。
6. 撤权、跨项目、弱网重放、同名、扫描失败和 MinIO/DB 部分失败全部 fail closed。

交付状态：`CFM_COMMAND_GO_FOR_MAIN_RELEASE / NOT_RELEASED`。

## 8. main 后端窄任务 M2：高级命令和长任务

M2 在日常命令门面稳定后实施。

### 任务 M2.1：普通文件版本切换

- 列出不可变历史版本。
- 切换 `currentRevisionId` 时同步更新派生字段和 epoch。
- 固定历史票据不受普通 current 切换影响；旧 CURRENT 票据立即失效。
- BIM 继续走 READY/published 门禁，不套用普通文件 SQL。

### 任务 M2.2：目录复制与批量命令

- 冻结源树的 file/revision/rowVersion 快照。
- staging 期间目标不可见。
- 完成后一次性发布；失败或取消不留半棵目录。
- 批量命令返回逐项结果，不用一个 rowVersion 覆盖所有项。

### 任务 M2.3：ZIP 与变化事件

- 冻结 ZIP 中的 file/revision/checksum/内部相对路径。
- 未对象化、对象缺失和无权条目显式列出，不静默漏件。
- 任务可查询、取消和重试；下载重新检查成员和资源状态。
- 临时 ZIP 24 小时后清理。
- 项目事件至少保留 7 天，游标过期明确通知客户端刷新。

退出门禁与 M1 相同，并增加长任务 lease、恢复、配额、清理和敏感日志验证。

## 9. CFM-ADVANCED：版本、批量与 ZIP 前端

依赖：M2 完成。

### 任务 A1：版本时间线

新增/修改：

- `FileVersionTimeline.vue`
- `FileSwitchVersionDialog.vue`
- `FileDetailPanel.vue`
- `UnifiedProjectFilesCandidate.vue`
- 对应控制器、API 和测试

测试 V1–V5、固定版本预览/下载、V5→V2→V5、旧 CURRENT 票据失效、BIM READY 专用分流。

### 任务 A2：显式多选和批量操作

新增/修改：

- `FileSelectionToolbar.vue`
- `FileBrowserList.vue`
- `FileManagerWorkspace.vue`
- `file-selection-state.ts` 及测试

支持复选框、当前页全选、Ctrl/Command、Shift 连续选择、批量移动/复制/回收/ZIP。动作集合取全部选中项权限交集，不允许某一项越权。

### 任务 A3：后台任务中心

新增：

- `FileLongTaskDrawer.vue`
- `FileZipDialog.vue`
- `FileBatchResultDialog.vue`
- `file-long-task-controller.ts` 及测试

展示上传、目录复制、批量和 ZIP 的进度、可取消性、失败项、重试和过期时间。页面关闭后任务仍由服务端继续，重新进入可恢复显示。

### 任务 A4：完整 E2E

- 真实大目录复制不会出现半成品。
- 5,000 文件/20 GiB ZIP 边界在 prepare 阶段拒绝或接受，不先占满资源。
- 回收、撤权、对象失效会取消 ZIP 或拒绝下载。
- 三端在 10 秒内一致。
- 桌面、1180px、390px、键盘和辅助技术门禁通过。

交付状态：`COLLAB_FULL_FILE_MANAGER_GO_FOR_FORMAL_RELEASE / NOT_RELEASED`。

## 10. 项目编号后续窄任务

该任务不阻塞 CFM：

- Collab 项目大厅统一读取 DataHub 后端下发的 `displayProjectCode`。
- C塔显示 `3`，不再使用旧协同投影值 `101`。
- 项目概览标签统一为“项目编号”。
- 由 main 完成必要后端查询修正和正式发布。

文件管理器批次不得顺带混入该修改；待 main 空闲时单独提交和回滚。

## 11. 给 main 的窄任务交接模板

实施计划确认后，向 main 发送：

```text
【不中断当前任务｜Collab 文件管理器共享后端窄任务】

用户已确认 Collab 完整文件管理器规格与实施计划。目录投影已经 READY，
前端 CFM-READ 由本任务负责；请在当前检查点后完成 M1，不要打断正在进行的发布：

1. 在 /api/collaboration/projects/{projectId}/files-v2 下冻结统一命令 DTO；
2. 通过 Collab workspace 会话 + opaque handle 调用现有共享目录、上传、
   rename/move/copy/trash/restore 服务，禁止复制 SQL/Repository；
3. 每次重验账号、成员、动作权限、项目与资源归属；
4. 先交付新建目录、resumable upload、文件/目录改名移动、文件复制、
   回收站和恢复；
5. 核对有效内部项目成员权限，观察者/外部成员保持收窄；
6. 返回共享契约、OpenAPI、提交顺序、全后端/MySQL/18184 证据；
7. 不发布、不修改正式 8080/数据库/MinIO，不预先开启物理清理。

普通版本切换、目录复制任务、批量、ZIP 和 Outbox 作为 M2 后续窄批次，
不得用空路由或 Mock 冒充完成。
```

## 12. 全量自动化门禁

每个前端提交至少执行：

```bash
corepack pnpm --dir collaboration-frontend test
corepack pnpm --dir collaboration-frontend typecheck
corepack pnpm --dir collaboration-frontend build
git diff --check
```

共享契约变更增加：

```bash
corepack pnpm --dir packages/platform-contracts test
corepack pnpm --dir packages/platform-contracts typecheck
corepack pnpm --dir packages/platform-contracts check:generated
```

后端批次执行 Maven 全 Reactor、聚焦模块、MySQL fresh/upgrade、OpenAPI 生成一致性和隔离 E2E。具体 Maven 命令由 main 根据执行时模块和 wrapper 状态冻结，不能在规划阶段抄写可能失效的旧命令。

## 13. 发布与回滚

main 每批发布前必须：

1. 备份正式数据库和 Collab 静态站。
2. 记录 PID、JAR SHA、Flyway、OpenAPI SHA 和正式开关。
3. 先在隔离候选完成同版本验证。
4. 发布后使用真实员工、真实项目完成成功路径和越权拒绝路径。

回滚规则：

- CFM-READ 可单独回滚 Collab 静态站到旧平铺页，后端和数据库不回滚。
- CFM-COMMAND/ADVANCED 通过功能开关停止新命令和长任务领取，不能删除已经成功写入的业务文件或版本。
- 数据迁移只使用 main 提供的兼容回滚或前向修复，不能修改已执行 Flyway。
- 回滚后仍保留审计和已成功上传内容。

## 14. 最终交付物

- 书面规格和本实施计划。
- CFM-READ、CFM-COMMAND、CFM-ADVANCED 的干净提交链。
- main 后端 M1/M2 的契约和实现提交。
- 自动化测试、类型检查、构建、MySQL、OpenAPI 和隔离 E2E 证据。
- DataHub ↔ Collab ↔ 小程序同台账验证报告。
- 正式静态制品、统一 JAR、数据库备份、回滚脚本和真实浏览器报告。
- 项目编号独立后续窄提交。
