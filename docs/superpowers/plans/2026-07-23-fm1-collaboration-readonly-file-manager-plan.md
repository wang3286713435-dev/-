# FM-1 协同端只读文件管理器实施计划

日期：2026-07-23

状态：已获用户并行开发授权；仅实现内部技术候选，不发布

基线：

- `MAIN_BASE_SHA=bd73249a04d15268a6535058b1dd163b2891ba66`
- `MAIN_CONTRACT_SHA=9b9a96fb6973ea869d72bd779e27c5ae3e8ef5b2`
- 分支：`codex/fm1-readonly-file-manager`
- 独立工作树：`/Users/vc/.codex/worktrees/fm1-readonly/数字化交付平台`

## 1. 本批目标

在不修改后端、Flyway、DataHub 前端、对象化 Worker 或正式环境的前提下，
完成协同端文件管理器的只读交互候选：

- 桌面端目录树、文件列表和详情三栏布局。
- 移动端目录抽屉、文件卡片和详情抽屉。
- 面包屑、逐层目录展开、前进/后退和项目内位置记忆。
- 服务端分页与搜索的前端状态和只读端口。
- 当前目录、当前目录及子目录、全项目三种搜索范围。
- `NAS_ONLY` 淡灰显示且没有预览、下载或写操作。
- `OBJECT_STORED` 文件继续通过既有受控票据预览和下载。
- 请求竞态保护：旧目录、旧搜索或旧项目响应不能覆盖新状态。
- 390px 布局、44px 触控目标、键盘焦点和辅助技术状态。

## 2. 真实能力边界

当前 `GET /api/collaboration/projects/{projectId}/files` 仍一次性返回全部文件，
且没有目录、分页、搜索或 `storageState`。FM-1 禁止在浏览器中 `slice` 全量数组
伪装服务端分页，也禁止把 `currentRevisionId=null` 猜成 `NAS_ONLY`。

因此本批分两层交付：

1. 完成并测试与传输无关的文件浏览器组件、状态机和 `FileBrowserReadPort`。
2. 等 mainagent 冻结只读查询 DTO 与 Collab 路由后，只在 API adapter 中接线。

生产代码不得内置 Mock。契约夹具只进入测试；没有真实只读候选接口时，不把
本批称为“真实分页已接通”。

## 3. 允许与禁止修改

允许：

- `collaboration-frontend/src/**`
- `collaboration-frontend/package.json`
- `collaboration-frontend/pnpm-lock.yaml`
- FM-1 自有测试和本计划/交接文档

禁止：

- `backend/**`
- 所有 Flyway 文件
- DataHub `frontend/**`
- `StorageService`、`StorageMigrationApplicationService`
- staged upload、revision、文件命令、对象化 queue/worker/autopilot
- 正式配置、Nginx、launchd 和公网静态站点

## 4. 实现顺序（严格 TDD）

每项只写一个失败测试，确认失败原因正确，再完成最小实现并复跑：

1. 文件浏览查询规范化和项目隔离的状态键。
2. 面包屑与历史前进/后退。
3. 逐层目录展开去重和加载状态。
4. 页码、页大小、搜索条件变化规则。
5. 旧请求不能覆盖新请求。
6. `storageState + allowedActions` 驱动的资源可用性。
7. 目录树、面包屑、分页器和详情栏组件结构。
8. 桌面三栏与 390px 目录/详情抽屉。
9. 页面通过可注入 `FileBrowserReadPort` 编排请求。
10. mainagent 冻结只读路由后补 API 序列化测试与实际 adapter。

## 5. 设计规则

- 延续 `collaboration-frontend/PRODUCT.md` 和 `DESIGN.md` 的“清晰项目作业台”。
- 不复制 DataHub 的 4,000 行混合组件，只复用已验证的交互规律。
- 默认使用细边线分层，不做卡片墙、玻璃拟态、渐变文字或装饰动画。
- 文件名允许两行并可在详情栏完整查看。
- 蓝色只用于当前目录、焦点和可执行动作。
- 状态必须有文字，不能只靠颜色。
- 不显示 NAS 路径、bucket、object key、storage URI、checksum 或内部数据库字段。

## 6. 验证门禁

- Collab 现有测试全部通过。
- 新增文件管理器测试全部通过。
- `vue-tsc --noEmit` 通过。
- production build 通过。
- `git diff --check` 通过。
- 改动范围不包含任何禁止文件。
- 组件源码不存在全项目客户端分页或搜索。
- 测试覆盖 `NAS_ONLY` 无操作、跨项目状态隔离、旧响应丢弃和 390px 布局。
- 真正的服务端分页/目录/搜索只有在 mainagent 的只读接口提交接入并在
  `18184` 只读候选验证后才算通过。

## 7. 交接与发布

FM-1 完成后只提交技术候选，并向 mainagent 提供：

- 分支与提交 SHA。
- 改动范围。
- 测试/类型检查/构建结果。
- 尚未接通的只读接口清单。
- 禁止发布说明。

合并主线、FM-2 至 FM-6 排期、正式环境修改和员工发布均由 mainagent 裁决。
