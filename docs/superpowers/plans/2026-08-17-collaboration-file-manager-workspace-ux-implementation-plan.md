# Collab 文件管理工作台交互优化实施计划

日期：2026-08-17

状态：待用户确认

权威规格：

- `docs/superpowers/specs/2026-08-17-collaboration-file-manager-workspace-ux-design.md`

规划基线：

- 正式 V98 源码：`75e955e643f31cd66909df863a9bf392f93fbb89`
- 规格提交：`eaeb5e12a2687db77f60ce14e03100cff30ea336`
- 规划分支：`codex/collab-file-manager-workspace-ux`
- 规划工作树：`/private/tmp/zhuoyu-collab-file-manager-workspace-ux-20260817`

用户已安排 main 更新统一文件 DTO。实施时必须以 main 返回的最终共享契约和精确提交为准，不手工编辑生成文件模拟完成。

## 1. 目标与完成定义

本计划把 V98 的常驻三栏文件页改为桌面资源管理器式工作台，同时保持所有已上线文件能力、权限和项目隔离不变。

完成必须同时满足：

1. 进入项目文件页后，Collab 主导航自动折叠为 72px 图标栏；离开后恢复普通导航。
2. 默认只渲染可调宽目录树和当前目录内容，不存在空详情栏。
3. 目录宽度支持指针拖动、键盘调整、双击复位、范围钳制和本地记忆。
4. 单击选择；左树双击展开、内容区目录双击进入、文件双击预览。
5. 桌面文件与目录动作改为统一右键菜单，行内“更多”按钮删除；触屏仍有显式动作入口。
6. 首屏、目录、分页、搜索、节点和后台刷新具有不同层级的加载反馈。
7. 详情面板仅在点击文件后出现，只展示当前版本真实绑定的对象化或 BIM V2 缩略图。
8. Collab 测试、类型检查、生产构建、真实浏览器和正式用户验收均通过，main 才能裁决发布。

## 2. 依赖关系

```mermaid
flowchart TD
    B0["B0 最新 main 与共享 DTO"] --> S1["S1 导航紧凑模式"]
    B0 --> L1["L1 双栏和目录拖拽"]
    L1 --> I1["I1 选择 双击 右键"]
    I1 --> F1["F1 按需详情和加载反馈"]
    B0 --> M1["M1 main 缩略图契约"]
    M1 --> T1["T1 缩略图安全接入"]
    F1 --> R1["R1 响应式与无障碍"]
    T1 --> R1
    S1 --> R1
    R1 --> A1["A1 自动化和浏览器验收"]
    A1 --> P1["P1 main 整合发布"]
```

可并行边界：

- S1、L1、I1、F1 不依赖缩略图 DTO，可先完成。
- T1 必须等待 main 提供生成契约、OpenAPI 和安全票据实现。
- 本任务不修改 main 后端文件；若 main DTO 尚未收口，T1 保持红灯而不猜字段。

## 3. 所有任务共同规则

### 3.1 干净工作树

- 实施前只读检查 `/Users/vc/Documents/数字化交付平台` 的最新 main、正式 V98/V99 状态和 main 返回的 DTO 提交。
- 不在保留测试报告、构建产物或他人冲突现场的脏 main 中开发。
- 将本规格和计划提交无损同步到基于最新 main 的干净 `codex/` 实现分支。
- 每次提交精确暂存所属文件，不使用 `git add -A`，不改写他人未提交文件。

### 3.2 严格 TDD

每个行为执行一个完整红绿循环：

1. 写一个失败测试。
2. 单独运行并确认失败原因是目标行为缺失。
3. 写最小实现让该测试通过。
4. 重构后再次运行聚焦测试。
5. 每个批次结束运行 Collab 全量测试、类型检查和生产构建。

禁止一次性先写多个行为再补测试，也禁止修改正确测试来迁就实现。

### 3.3 安全边界

- 所有目录、文件、版本和缩略图请求始终携带 Collab 当前项目工作区会话。
- `projectId`、opaque handle、row version 和 `allowedActions` 原样遵循共享契约。
- 右键菜单不创造权限；只展示后端允许动作与已实现能力的交集。
- 不读取或记录 NAS 路径、bucket、object key、storage URI、数据库内部 ID 或永久预签名地址。
- 项目切换、撤权、目录切换和 generation 变化使旧菜单、详情、缩略图和加载响应失效。

## 4. B0：开始前基线与 main DTO 门禁

### 任务 B0.1：读取最新主线

执行：

```bash
git -C /Users/vc/Documents/数字化交付平台 status --short --branch
git -C /Users/vc/Documents/数字化交付平台 rev-parse HEAD
git -C /Users/vc/Documents/数字化交付平台 log -12 --oneline
```

记录：

- 当前 main SHA、正式 PID、JAR SHA、health 和 Flyway。
- 正式 Collab 静态制品和回滚制品。
- main 统一文件 DTO 提交、生成 OpenAPI SHA 和是否新增迁移。
- `UnifiedFileDetail` 的最终可空视觉摘要字段。
- 缩略图票据路由、有效期、消费路由和错误码。

退出门禁：main 必须明确交付精确提交、测试结果和 `RELEASED / NOT_RELEASED` 状态；不能从脏工作树复制半成品。

### 任务 B0.2：同步生成契约

负责方向：

- `packages/platform-contracts/src/generated/unified-file-contracts.ts`
- `packages/platform-contracts/src/paths.ts`
- `packages/platform-contracts/src/generated-contracts.test.ts` 或实际生成门禁

要求：

- 只同步 main 生成结果，不手工编辑生成文件。
- 验证旧 V98 字段仍向后兼容。
- 新视觉摘要为可空字段；没有缩略产物的普通文件仍可读取详情。
- 前后端路径和 HTTP 方法由实时 OpenAPI 检查。

## 5. S1：文件路由的紧凑导航

### 任务 S1.1：先锁定导航行为

修改测试：

- `collaboration-frontend/src/components/workspace-shell.test.ts`
- `collaboration-frontend/src/styles/platform-shell-parity.test.ts`
- `collaboration-frontend/src/components/files/project-files-view-contract.test.ts`

依次建立红灯：

1. `WorkspaceShell` 接收显式 `layoutMode="file-workspace"`，而不是自己猜路由。
2. 文件工作台模式输出 72px 导航、图标提示和全宽 main 区。
3. 普通项目页面仍保持 DataHub 同步的 236px 导航。
4. 小于 1180px 的既有抽屉/顶部栏行为不回归。

### 任务 S1.2：实现紧凑壳层

负责文件：

- `collaboration-frontend/src/components/WorkspaceShell.vue`
- `collaboration-frontend/src/views/ProjectFilesView.vue`
- `collaboration-frontend/src/styles/main.css`

实现：

- 为文件页增加显式布局模式和对应 class。
- 紧凑栏保留 Logo、菜单图标、激活态、未读角标及返回入口。
- 文字通过 tooltip/可访问名称提供，不在 72px 布局占位。
- 文件页取消大型标题占位，保留可访问标题。
- 文件工作区使用剩余视口宽度；离开组件后无需修改任何全局持久状态。

提交建议：`feat(collaboration): add compact file workspace shell`

## 6. L1：默认双栏和目录拖拽

### 任务 L1.1：提取可测试的宽度状态

新增：

- `collaboration-frontend/src/components/files/file-workspace-layout-state.ts`
- `collaboration-frontend/src/components/files/file-workspace-layout-state.test.ts`

逐个红绿测试：

- 默认 320px。
- 最小 240px、最大 640px。
- 不能超过容器宽度 45%，且为文件列表保留最小可用宽度。
- 本地存储非法值回退默认。
- 左右键每次调整 24px。
- 双击复位。
- 窗口变化重新钳制。

状态模块只处理数值和安全存储，不直接访问文件业务数据。

### 任务 L1.2：接入拖拽分隔条

修改：

- `collaboration-frontend/src/components/files/FileManagerWorkspace.vue`
- `collaboration-frontend/src/components/files/file-manager-components-contract.test.ts`

实现：

- grid 改为 `var(--directory-pane-width) 10px minmax(0, 1fr)`。
- 删除默认常驻 `FileDetailPanel` 和 280px 网格列。
- 增加 `role="separator"`、`aria-valuemin/max/now`、pointer capture、键盘和双击事件。
- `pointerup`、`pointercancel`、组件卸载都清理全局监听。
- 拖拽完成保存宽度，拖动中只更新 CSS 变量。

提交建议：`feat(collaboration): add resizable two-pane file workspace`

## 7. I1：选择、双击和统一右键菜单

### 任务 I1.1：建立资源激活控制器

新增：

- `collaboration-frontend/src/components/files/file-resource-activation.ts`
- `collaboration-frontend/src/components/files/file-resource-activation.test.ts`

逐个红绿测试：

- 单击只选中资源。
- 左树双击展开或收起节点；正在加载时不重复请求。
- 内容区双击目录只进入一次。
- 双击文件只签发一次预览票据。
- 不支持预览的文件双击不触发下载。
- `Enter` 与双击主动作一致。
- 项目、目录或 generation 变化取消待执行激活动作。

### 任务 I1.2：建立上下文菜单状态机

新增：

- `collaboration-frontend/src/components/files/file-context-menu-state.ts`
- `collaboration-frontend/src/components/files/file-context-menu-state.test.ts`
- `collaboration-frontend/src/components/files/FileContextMenu.vue`

逐个红绿测试：

- 文件和目录都可打开菜单。
- 动作是 `allowedActions` 与前端能力的交集。
- 指针位置在视口边缘时向内钳制。
- 空白点击、Escape、滚动、resize、路由和目录变化关闭菜单。
- `Shift+F10` 和键盘菜单键从选中行打开。
- 项目变化后旧菜单动作无效。

### 任务 I1.3：替换列表交互

修改：

- `collaboration-frontend/src/components/files/FileBrowserList.vue`
- `collaboration-frontend/src/components/files/FileDirectoryNavigator.vue`
- `collaboration-frontend/src/components/files/UnifiedProjectFilesCandidate.vue`
- `collaboration-frontend/src/components/files/file-manager-components-contract.test.ts`

实现：

- 删除桌面行内“更多”按钮和局部 `menuKey`。
- 右键先同步选中行，再打开唯一工作台级菜单。
- 文件/目录双击与树节点双击使用激活控制器。
- 桌面预览、下载和管理动作进入上下文菜单或详情。
- 窄屏没有右键时保留名称为“操作”的显式触控入口，打开同一动作面板，不重新实现权限逻辑。

提交建议：`feat(collaboration): unify file context actions and activation`

## 8. F1：按需详情和分层加载反馈

### 任务 F1.1：详情生命周期

修改测试：

- `collaboration-frontend/src/components/files/file-detail-request-gate.test.ts`
- `collaboration-frontend/src/components/files/file-manager-components-contract.test.ts`
- 新增 `collaboration-frontend/src/components/files/file-detail-panel-state.test.ts`

红绿行为：

- 未选文件时 DOM 不存在详情面板。
- 单击文件后打开 360px 非模态面板。
- 选择另一个文件复用面板，不重复入场动画。
- 单击目录、切换目录、项目变化、撤权或关闭按钮清理详情。
- 旧详情或版本响应不能重新打开已关闭面板。
- 空间不足时使用现有 `FileManagerDrawer` 覆盖显示。

修改：

- `FileManagerWorkspace.vue`
- `FileDetailPanel.vue`
- `UnifiedProjectFilesCandidate.vue`
- `FileManagerDrawer.vue`（仅测试证明必要时）

### 任务 F1.2：分层加载模型

新增：

- `collaboration-frontend/src/components/files/file-loading-state.ts`
- `collaboration-frontend/src/components/files/file-loading-state.test.ts`

修改：

- `FileManagerWorkspace.vue`
- `FileDirectoryNavigator.vue`
- `UnifiedProjectFilesCandidate.vue`
- 对应组件测试

状态：

- `INITIAL`：树与列表骨架。
- `VIEW_CHANGE`：保留旧列表并显示轻遮罩。
- `NODE`：仅目录节点显示加载。
- `BACKGROUND`：顶部细进度，不阻塞操作。
- `SLOW`：8 秒后显示网络较慢和重试提示。
- `ERROR`：停止动画，进入可重试状态。

使用 generation 和计时器清理，组件卸载后不得继续更新页面。`prefers-reduced-motion` 下只保留静态骨架和文字。

提交建议：`feat(collaboration): add on-demand details and loading feedback`

## 9. M1/T1：main 缩略图契约与前端接入

### 任务 M1：main 交付门禁

main 负责并返回：

- 生成的共享 DTO 与 path helper。
- 可空视觉摘要，绑定当前 `fileId + revisionId + objectVersionId`。
- BIM V2 `THUMBNAIL_IMAGE` 与对象化缩略产物的安全解析优先级。
- 缩略图短时票据签发与内容读取路由。
- 项目、成员、PREVIEW 权限、当前版本、回收和票据消费复核。
- OpenAPI、后端测试、MySQL fresh/upgrade（若有迁移）、18184 隔离结果和未发布声明。

预期不需要数据库迁移；若 main 判断必须新增持久化字段，迁移版本和发布均由 main 裁决，本任务不预占版本号。

### 任务 T1.1：网络适配先红后绿

修改：

- `collaboration-frontend/src/api/unified-file-browser-read-port.test.ts`
- `collaboration-frontend/src/api/unified-file-browser-read-port.ts`
- `collaboration-frontend/src/types/file-manager.ts`

测试：

- 视觉摘要缺失或 null 时正常读取旧文件详情。
- 只在 READY 时申请票据。
- 项目 ID、文件 handle 和当前修订必须精确匹配详情。
- 票据 URL 只允许 Collab 受控同源路径。
- 过期、撤权、版本漂移和资源回收都返回无缩略图状态。
- 响应对象不包含存储定位字段。

### 任务 T1.2：缩略图加载器

新增：

- `collaboration-frontend/src/components/files/file-thumbnail-controller.ts`
- `collaboration-frontend/src/components/files/file-thumbnail-controller.test.ts`

行为：

- 打开详情后按需签发一次票据。
- 同一详情并发请求复用一个 promise。
- 文件或项目切换撤销旧结果。
- 图片加载失败释放对象引用并隐藏缩略图区域。
- 不缓存超过票据有效期，不把票据写入 localStorage/sessionStorage。

### 任务 T1.3：详情缩略图

修改：

- `FileDetailPanel.vue`
- `UnifiedProjectFilesCandidate.vue`
- `file-manager-components-contract.test.ts`

实现：

- 只在控制器返回可显示图片时渲染 `<img>`。
- 使用真实文件名生成准确 alt 文本。
- 没有缩略图时不渲染占位容器。
- 加载失败不阻塞元数据、版本和动作。

提交建议：`feat(collaboration): show controlled file thumbnails on demand`

## 10. R1：响应式、触屏和无障碍收口

修改与验证：

- `FileManagerWorkspace.vue`
- `FileBrowserList.vue`
- `FileContextMenu.vue`
- `FileDetailPanel.vue`
- `collaboration-frontend/src/styles/responsive-contract.test.ts`
- `collaboration-frontend/src/components/files/file-manager-components-contract.test.ts`

门禁：

- 1440px 与更宽屏：窄主导航、可调目录和文件列表无页面级横向滚动。
- 1180px 附近：主导航进入现有抽屉模式，文件列表仍可用。
- 760px 以下：目录与详情使用抽屉，触屏“操作”入口保留上传、预览、下载和合法管理动作。
- 右键菜单具有 `role="menu"`、方向键/Tab 焦点规则和焦点恢复。
- 拖拽 separator 有可访问值；加载、错误、空态和选中态不只依赖颜色。
- 所有主要触控目标不小于 44px。
- 减少动态效果时不播放滑入和骨架脉冲动画。

提交建议：`fix(collaboration): harden responsive file workspace access`

## 11. A1：组合验证与真实浏览器验收

### 任务 A1.1：自动化门禁

```bash
corepack pnpm --dir packages/platform-contracts test
corepack pnpm --dir packages/platform-contracts typecheck
corepack pnpm --dir collaboration-frontend test
corepack pnpm --dir collaboration-frontend typecheck
VITE_DATAHUB_BASE_URL=https://datahub.zhuoyusmart.top \
  corepack pnpm --dir collaboration-frontend build
git diff --check
```

若 main 提供实时 OpenAPI 生成门禁，还必须用 `18184` 候选服务重新生成并证明工作树无漂移。不能因为候选端口未启动而把连接拒绝写成通过。

### 任务 A1.2：隔离候选浏览器验收

环境：

- 统一候选后端 `18184`。
- 隔离数据库或 main 明确授权的只读正式数据 + 隔离写项目。
- 候选 Collab 静态站。
- 不切换正式 `8080` 和正式域名。

场景：

1. 打开真实多层目录项目，确认主导航折叠和列表全宽。
2. 拖动目录至最小、默认、最大，刷新后恢复偏好。
3. 双击三层目录，确认懒加载、无重复请求和正确面包屑。
4. 双击可预览文件一次只产生一次票据；不可预览文件不误下载。
5. 右键文件和目录，动作与权限一致；点击空白、滚动和 Escape 关闭。
6. 执行改名、移动、复制和回收，并从 DataHub 读取同一结果。
7. 打开有 BIM V2 缩略图、有对象化缩略图和无缩略图文件，确认展示规则。
8. 模拟慢网、错误和撤权，确认加载最终停止且旧结果不污染当前项目。
9. 验证 1440px、1180px、760px 和 390px 视口无关键操作丢失。
10. 浏览器控制台错误为 0；网络、日志和响应敏感字段命中为 0。

### 任务 A1.3：交付状态

候选通过后生成：

- 精确提交顺序。
- 共享 DTO/main 依赖 SHA。
- 自动化测试数量与命令。
- 浏览器截图、网络摘要和控制台报告。
- 与正式 V98 的静态差异和回滚边界。
- `GO_FOR_MAIN_INTEGRATION / NOT_RELEASED` 声明。

## 12. P1：main 整合与正式发布

main 负责：

1. 在干净主线整合共享 DTO/后端提交和本任务 Collab 前端提交。
2. 重跑后端、共享契约、DataHub、Collab、小程序和 Viewer 门禁。
3. 备份正式数据库、统一 JAR 和 Collab 静态站。
4. 若无数据库迁移，明确记录 Flyway 未变化；若有迁移，完成 fresh/upgrade/rollback 验证。
5. 发布统一 JAR 和 Collab 静态站，记录 PID、JAR SHA、dist SHA、health、Flyway 和 OpenAPI SHA。
6. 使用正式账号复验项目隔离、右键管理、预览下载和缩略图。
7. 失败时只回滚 JAR/静态站，不删除文件、版本、任务或 MinIO 产物。

正式完成口径：`RELEASED`。仅有提交、构建或候选浏览器通过时不得称为正式上线。

## 13. 建议提交序列

1. `docs(collab): confirm file workspace UX design`
2. `test(collaboration): define compact file workspace shell`
3. `feat(collaboration): add compact file workspace shell`
4. `test(collaboration): define resizable file workspace layout`
5. `feat(collaboration): add resizable two-pane file workspace`
6. `test(collaboration): define file activation and context menu`
7. `feat(collaboration): unify file context actions and activation`
8. `test(collaboration): define detail and loading lifecycle`
9. `feat(collaboration): add on-demand details and loading feedback`
10. main 共享 DTO/缩略图窄提交（由 main 单独提供）
11. `test(collaboration): define controlled file thumbnails`
12. `feat(collaboration): show controlled file thumbnails on demand`
13. `fix(collaboration): harden responsive file workspace access`
14. `test(collaboration): verify file workspace candidate`

每个功能提交都必须保持全量测试为绿。若实际红绿循环需要更小提交，可以继续拆分，不能合并成无法审查的巨型提交。
