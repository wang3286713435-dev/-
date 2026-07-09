# 开发 Agent 最新报告：MOBILE-1 手机 / iPad 端适配与微信小程序前置基线

## 1. 本轮目标

本批目标是让员工在手机和 iPad 浏览器上能完成核心路径：

`登录 -> 项目管理 -> 选择项目 -> 项目启动台 -> 文件管理 / BIM 协同 / 项目详情 -> 文件详情 / 预览 / 下载`

本批不是微信小程序开发，只做移动 Web 基线和后续小程序迁移前置梳理。

## 2. 改动文件列表

- `frontend/src/modules/core/layout/AppLayout.vue`
- `frontend/src/styles/index.css`
- `frontend/src/modules/data-steward/pages/AssetCatalogPage.vue`
- `frontend/src/modules/data-steward/pages/AssetOverviewPage.vue`
- `frontend/src/modules/data-steward/pages/AssetProjectDetailPage.vue`
- `frontend/src/modules/data-steward/components/AssetProjectFileBrowser.vue`
- `frontend/src/modules/visualization/pages/DigitalTwinDashboardPage.vue`
- `frontend/src/modules/visualization/components/GlandarViewerCanvas.vue`
- `frontend/src/modules/visualization/bim-collab/BimCollaborationIsland.css`
- `handoff/dev-agent/latest-report.md`

未修改 `backend/**`、数据库迁移、`docs/**`。

## 3. 完成内容

- 全局壳层增加移动端菜单按钮、抽屉导航和底部主导航；桌面 UX4 左侧栏保持不变。
- 登录页增加 375px 手机宽度适配，保持无演示账号密码展示。
- 真实项目入口 `AssetCatalogPage` 手机端优化：
  - 项目卡片单列展示。
  - 卡片增加文件数、模型数、交付/治理阶段摘要。
  - 手机点击项目卡直接进入项目工作台，桌面仍保留“点击选中、双击进入”的管理体验。
- 项目启动台移动摘要调整为：登记文件、对象化比例、BIM READY、交付缺失。
- 文件管理器移动端改为文件列表优先：
  - 常驻目录树在手机/平板隐藏。
  - 新增“目录”按钮，打开目录抽屉。
  - 手机端压缩表格列，保留文件名和打开/更多操作。
  - 文件详情浮窗在手机上变成底部大弹层，不挤占文件列表主视觉。
- BIM 协同移动端补强：
  - 全局 BIM 入口可展示 READY 轻量化模型目录。
  - 项目级 Viewer 增加手机底部工具栏、构件信息底部弹层、触控区域 44px 规则。
  - iPad/小屏 BIM React 窗口增加按钮触控尺寸和舞台高度保护。

## 4. 小程序迁移清单

已具备移动 Web 基线的页面：

- 登录 / 注册入口
- 项目管理
- 项目工作台启动台
- 文件管理基础浏览、搜索、详情、受控预览/下载入口
- BIM 协同 READY 模型目录和 Viewer 基础触控布局
- 通知 / 个人中心入口

适合第一版小程序迁移的业务路径：

- 登录后查看授权项目
- 查看项目摘要和项目状态
- 搜索/浏览文件目录
- 打开文件详情
- 查看可预览文件和 READY 模型入口

不建议第一版小程序承载：

- 大文件下载和高速下载
- 复杂 BIM Viewer 深度工具
- 桌面三栏文件管理
- 工程主数据复杂编辑
- 批量交付挂接、批量 NAS 写入、后台对象化高级诊断

当前较稳定的 API：

- 登录 / 当前用户
- 项目列表与项目切换
- 项目资产统计
- 文件目录和文件列表
- file-access 受控预览/下载
- READY 轻量化模型目录

建议后续：

- `MINIAPP-0`：确认小程序登录、权限、路由与接口白名单。
- `MINIAPP-1`：只做项目列表、文件列表、文件详情、轻量化模型入口，不做复杂编辑。

## 5. 自测结果

```text
corepack pnpm --dir frontend build
结果：PASS（仅既有 Vite chunk size warning）

curl -fsS http://127.0.0.1:8080/actuator/health
结果：PASS {"status":"UP"}

git diff --check
结果：PASS
```

浏览器短验：

- 375x812 登录后进入 `/data-steward/catalog`：无横向溢出，移动菜单和底部导航可见。
- 375x812 `/data-steward/catalog`：项目卡片和移动项目摘要可见。
- 手机点击项目卡：进入项目工作台成功。
- 375x812 `/data-steward/assets/503?tab=files`：无横向溢出，“目录”按钮可见。
- 手机点击“目录”：目录抽屉可打开。
- 375x812 `/bim-collaboration`：全局 READY 模型目录可见，无横向溢出。
- 820x1180 `/data-steward/assets/503?tab=dashboard`：无横向溢出，平板导航可用。

## 6. 边界确认

- 未修改后端。
- 未新增数据库迁移。
- 未修改 `docs/**`。
- 未修改权限规则。
- 未改 Hermes / Agent。
- 未改 NAS 写入、对象存储、下载加速核心逻辑。
- 未读取文件正文。
- 未暴露真实 NAS 路径、bucket、object key、storage_uri、token、secret、SQL、raw row。

## 7. 已知风险和未完成

- 本批是移动 Web 基线，不是完整小程序。
- BIM Viewer 的真实手势能力仍依赖葛兰岱尔引擎自身支持；本批主要完成前端触控布局和工具承载。
- 桌面复杂功能在手机端仍以查看/入口为主，复杂编辑建议继续在桌面端完成。
- 工作区存在一个无关未跟踪文件：`handoff/main-agent/平台侧Hermes智能体适配研发文档.md`，本批未触碰。
