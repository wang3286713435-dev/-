# Collaboration 侧栏节奏与纯 Viewer 嵌入实施计划

日期：2026-08-15

计划状态：待用户确认

适用基线：`main@06a296444ea11b8ebe7dec384b0361f5310b0c2e`

权威规格：

- `docs/superpowers/specs/2026-07-30-collaboration-project-contacts-datahub-sidebar-design.md`
- `docs/superpowers/specs/2026-08-13-bim-lw-v2-viewer-bridge-design.md`
- 修订规格提交：`25defebec9aa5fe66ec55f3ab237db546248dc37`

## 1. 目标和非目标

本批是 V96 发布后的纯前端窄修复，只完成两项：

1. Collaboration 桌面侧栏继续使用已经确认的 A2 菜单，但消除截图中由 CSS Grid 拉伸造成的大块空白，使品牌、分组、菜单和底部入口遵守 DataHub 的统一尺寸合同。
2. DataHub、Collaboration 和小程序嵌入 BIM Viewer 时，iframe 内只呈现 Viewer 工具栏、三维画布和必要状态，不再带 Viewer 自己的 Logo 竖栏、标题头、模型统计头或页脚。平台外壳始终只出现一层。

本批明确不做：

- 不改变 Collaboration 导航内容、路由、项目权限、消息或通讯录。
- 不改数据库、Flyway、MinIO、对象化、BIM-LW Worker、Retry、Submission 或 READY 数据。
- 不重写 Viewer 渲染、选中、颜色、爆炸、缩放、裁剪面和模型产物协议。
- 不顺带处理独立的 Viewer 会话请求头或登录问题；若真实浏览器验收仍遇到会话错误，该问题单独修复，不能用静态页面绕过。
- 不在本批直接发布正式环境。完成标准先是 `GO_FOR_MAIN_INTEGRATION / NOT_RELEASED`。

## 2. 实施原则

### 2.1 只保留一层平台外壳

```text
DataHub 页面外壳       Collaboration 页面外壳      小程序原生页面
        │                         │                       │
        └──────────────┬──────────┴───────────────┬───────┘
                       ▼                          ▼
              viewer.zhuoyusmart.top/bim-viewer.html
              工具栏 + 三维画布 + 必要状态
```

父平台负责 Logo、侧栏、面包屑、页面标题和返回入口；Viewer 只负责模型交互。独立打开 Viewer 也保持同一纯 Viewer 结构，不额外恢复平台导航。

### 2.2 视觉一致不等于复制菜单

DataHub 与 Collaboration 共享的是宽度、高度、间距、圆角、焦点和选中态尺寸；Collaboration 仍只显示当前项目有权访问的 A2 菜单。不得把 DataHub 的跨项目或管理菜单复制进 Collaboration。

### 2.3 测试先行和最小改动

先增加会失败的布局合同，再修改 CSS/HTML。已经正确的跨域 `targetOrigin + MessageChannel`、V2 READY、8+1 产物和 Viewer 会话协议只补防回归测试，不改接口。

## 3. 批次与提交边界

### 批次 0：干净基线与红灯

执行时从最新、已验收的 `main` 建立新的 `codex/` 工作树；不得在含 test-agent 报告或构建产物的脏 `main` 工作区直接开发。

开始前记录：

- 最新 main SHA。
- DataHub、Collaboration、Viewer 的当前测试与生产构建结果。
- 正式 Viewer 静态站版本和回滚制品，仅只读记录。
- 正式后端 PID、JAR SHA、Flyway 和 BIM 开关，仅只读记录；本批不应改变这些指纹。

随后先增加红灯测试，证明当前实现存在两个问题：

- Collaboration 导航滚动区和分组缺少非拉伸约束。
- 两份 `bim-viewer.html` 仍包含 `.rail`、`.topbar`、`.facts`、`.footnote` 等 Viewer 自带外壳。

### 批次 1：SHELL-RHYTHM——侧栏节奏修复

负责文件：

- `collaboration-frontend/src/styles/main.css`
- `collaboration-frontend/src/styles/responsive-contract.test.ts`
- 新增 `collaboration-frontend/src/styles/platform-shell-parity.test.ts`

先补测试：

1. `.project-navigation` 必须包含 `align-content: start`、`grid-auto-rows: max-content`，并保持独立纵向滚动。
2. `.project-navigation__group` 必须使用顶部自然排列和内容高度行，不得分配剩余视口高度。
3. 同组菜单项为 `42px` 点击高度、`3px` 纵向间距、`8px` 圆角；组标题到首项 `8px`，可见组间 `16px`。
4. 新的跨前端合同测试同时读取 DataHub `frontend/src/styles/index.css` 与 Collaboration `main.css`，锁定 `236px / 72px / 42px / 3px / 8px` 五个共享尺寸，防止以后两端再次漂移。
5. 继续证明底部返回入口和项目锁定状态位于固定 footer，导航过长时只滚动中间区域。

再做最小 CSS 修改：

- 移除导致分组被拉伸的通用大 `gap`。
- 为导航区和分组增加明确的非拉伸规则。
- 使用相邻可见分组选择器控制 `16px` 组间距，不插入占位分组或空白元素。
- 不改 `WorkspaceShell.vue` 的导航注册、权限过滤、路由和未读逻辑，除非合同测试证明 HTML 结构不足。

本批提交建议：`fix(collaboration): align project sidebar rhythm with DataHub`

### 批次 2：VIEWER-SHELL——移除 Viewer 自带平台外壳

负责文件：

- `frontend/bim-viewer.html`
- `collaboration-frontend/bim-viewer.html`
- `packages/bim-viewer-runtime/src/style.css`
- 新增 `packages/bim-viewer-runtime/test/viewer-shell-isolation.test.mjs`
- 扩展 `packages/bim-viewer-runtime/test/viewer-responsive-layout.test.mjs`

先补合同测试，要求两份 Viewer HTML：

- 只保留 `#app`、`.viewer-card`、`.toolbar`、`.stage-wrap`、画布、加载态、状态、操作提示和颜色面板。
- 不得出现 `.rail`、`.logo`、`.rail-label`、`.topbar`、`.facts`、页面级 `<h1>`、`.footnote`、项目导航或返回平台入口。
- Viewer 内不能导入 `WorkspaceShell`、DataHub Layout 或 Collaboration 路由。
- DataHub 与 Collaboration 的 Viewer HTML 结构必须一致，避免两套 Viewer 外壳再次分叉。

再调整 HTML 与样式：

- `#app` 改为单列、全尺寸 Viewer 容器。
- `.viewer-card` 占满 iframe 可用高度；嵌入时不再因页面级 padding、标题头和页脚缩小画布。
- 工具栏、三维画布、手势提示、状态、颜色面板原样保留。
- 宽屏、窄屏继续保证工具按钮换行而非裁切；安全区和触控尺寸继续有效。
- 不改变工具按钮功能、不改变 Viewer bootstrap 协议、不把模型 ID、会话或产物句柄写入 URL。

本批提交建议：`fix(viewer): render a pure embeddable model surface`

### 批次 3：HOST-ISOLATION——三端宿主防重复嵌套

负责文件：

- `frontend/src/modules/visualization/api/bimLwV2Viewer.test.ts`
- `frontend/src/modules/visualization/components/BimLwV2Viewer.vue`（仅测试暴露问题时修改）
- `collaboration-frontend/src/components/models/model-detail.test.ts`
- `collaboration-frontend/src/components/models/BimLwV2Viewer.vue`（仅测试暴露问题时修改）

合同要求：

- 两端 iframe 均只指向 `https://viewer.zhuoyusmart.top/bim-viewer.html`，不得指向整个 DataHub 页面或 Collaboration 模型详情页。
- URL 不含 query、fragment、token、项目号、模型号、修订号、bucket 或 object key。
- 继续使用精确 `targetOrigin + MessageChannel` 传入能力，不退回 URL fragment 或 Web workspace token。
- 父页面各自只挂载一份平台外壳和一个 Viewer iframe；Viewer iframe 文档中不得再出现平台外壳。
- 小程序继续通过同一专用 Viewer 地址打开，不新增小程序专用 Viewer HTML。

若当前实现已经满足上述合同，本批只提交测试，不为“有代码改动”而重写正确实现。

本批提交建议：`test(viewer): prevent nested platform shells`

### 批次 4：真实浏览器验收

代码门禁通过后，使用已登录的真实父页面完成以下验收，不能只打开静态 Viewer 页面：

1. DataHub：从真实 READY 模型进入 Viewer，页面只出现一层 DataHub 导航；iframe 内只有 Viewer 工具栏和画布。
2. Collaboration：从真实模型详情进入 Viewer，页面只出现一层 Collaboration 导航；iframe 内没有第二个 Logo 竖栏或标题头。
3. 独立 Viewer：通过合法父页面会话启动后，只显示 Viewer 工具栏和画布。
4. 桌面 `1440×768`：测量侧栏中相邻菜单和分组的实际 bounding box，确认同组节奏一致、分组只多出规定的 `16px`，不存在视口级大空白。
5. `1180px` 与 `760px` 两个断点：桌面侧栏正确切换为抽屉/底部入口，不出现重复导航。
6. Viewer 宽屏和移动窄屏：旋转、右键平移、滚轮指向缩放、重置、隐藏/恢复、颜色和爆炸仍可用；画布尺寸变化后相机与裁剪面正常。
7. 浏览器控制台错误为 0；网络面板中没有 token、对象键或平台内部路径泄漏。

若真实入口仍因 Viewer 会话请求头或授权失败而无法进入，状态保持 `UI_CODE_GREEN / REAL_BROWSER_BLOCKED`，不得把静态 Viewer 截图算作真实验收。

## 4. 自动化验证命令

```bash
pnpm --dir packages/bim-viewer-runtime test
pnpm --dir frontend test
pnpm --dir frontend typecheck
pnpm --dir frontend build
pnpm --dir collaboration-frontend test
pnpm --dir collaboration-frontend typecheck
pnpm --dir collaboration-frontend build
```

补充检查：

```bash
rg -n 'class="(?:rail|topbar|facts|footnote)"|WorkspaceShell|project-sidebar' \
  frontend/bim-viewer.html \
  collaboration-frontend/bim-viewer.html \
  packages/bim-viewer-runtime

git diff --check
git status --short
```

第一条扫描必须无 Viewer 外壳命中；运行时代码中与模型工具同名但不属于平台外壳的内容需由合同测试精确判定，不能用粗暴字符串替换。

## 5. 集成、发布和回滚

完成后交付一个干净、可按顺序同步的窄提交链和浏览器证据，状态为 `GO_FOR_MAIN_INTEGRATION / NOT_RELEASED`。由 main 负责：

1. 复核最新主线和冲突。
2. 集成 DataHub、Collaboration 与 Viewer 静态构建。
3. 先发布 Viewer 静态站，再发布两端宿主前端。
4. 保持后端 JAR、Flyway V96、MinIO、READY 和所有 BIM 转换开关不变。
5. 发布后重跑三端真实浏览器门禁。

回滚只回退 Viewer、DataHub、Collaboration 三份静态制品到 V96 发布前快照；不回滚数据库，不删除 READY 或产物。若只发生侧栏问题，可单独回滚 Collaboration 静态制品；若只发生 Viewer 外壳问题，可单独回滚 Viewer 静态站。

## 6. 完成定义

只有以下条件全部成立，本批才可称为完成：

- Collaboration 侧栏不再出现截图中的拉伸大空白，且 A2 菜单、权限和路由未改变。
- Viewer iframe 内没有 Logo 竖栏、平台侧栏、标题头、模型统计头、页脚或返回入口。
- DataHub、Collaboration、小程序三端复用同一个专用 Viewer 页面和同一套 V2 READY 会话协议。
- 自动化测试、类型检查和生产构建全绿。
- DataHub 与 Collaboration 真实入口各自只出现一层平台导航，浏览器控制台错误为 0。
- Viewer 原有模型交互无回归。
- main 完成受控静态发布并返回正式制品、回滚和浏览器证据。

任一真实父页面会话、权限或 Viewer 加载失败时，不得将本批标记为正式验收通过。
