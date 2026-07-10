# 开发 Agent 最新报告：MOBILE-1-F2 手机视口横向锁定

## 0.2 MOBILE-1-F3 Viewer 来源上下文与面包屑

本轮修正 Viewer 返回目标与实际入口不一致的问题：

- 从全局“已轻量化模型”列表打开时，路由携带 `origin=ready-model-catalog`。
- Viewer 页面返回按钮、顶部左上返回和面包屑共用同一来源判定。
- 全局入口面包屑：`BIM 协同 / 已轻量化模型 / 模型文件名`，返回后回到无 `projectId` 的全局列表。
- 项目入口面包屑：`项目名 / BIM 协同 / 模型文件名`，返回后保留当前 `projectId`。
- 不使用 `router.back()` 或 sessionStorage，刷新 Viewer 页面后返回规则仍可解释。

新增专项脚本：

- `scripts/dev/check-mobile1-f3-viewer-origin-context.sh`

验证结果：

```text
本地 Viewer 来源上下文：PASS
公网 Viewer 来源上下文：PASS
MOBILE-1-F1 Viewer 手势：PASS
MOBILE-1-F2 375 / 390 / 430 视口：PASS
前端构建：PASS（仅既有 Vite chunk warning）
后端健康：UP
公网远程演示检查：PASS=3 FAIL=0
git diff --check：PASS
```

已部署至 `https://datahub.zhuoyusmart.top`。云端回滚包：

`/opt/zhuoyu-datahub/backups/frontend-before-mobile1-f3-context-20260711-001837.tar.gz`

## 0.1 锁定后右侧信息裁切修复

真机反馈页面已无法左右滑动，但部分仍按桌面单行排版的内容被视口右侧裁切。本轮保留页面级宽度锁定，仅修正越界子组件：

- 项目负责人、角色和阶段改为手机端自动换行，不再依赖隐藏的横向滚动。
- 项目内六个主功能标签改为三列两行，项目启动台、文件管理、工程主数据、交付闭环、BIM 协同和档案目录全部可见。
- 文件操作按钮和搜索区改为手机端自动换行。
- 手机文件列表收口为“名称 / 扩展名 / 操作”，表格宽度稳定在可见区域内，桌面端完整列不受影响。
- 专项脚本增加核心可见内容边界断言，不再只检查 `document.scrollWidth`。

验证结果：

```text
本地 375 / 390 / 430 视口：PASS
公网 375 / 390 / 430 视口：PASS
MOBILE-1-F1 Viewer 手势：PASS
前端构建：PASS（仅既有 Vite chunk warning）
后端健康：UP
公网远程演示检查：PASS=3 FAIL=0
git diff --check：PASS
```

已部署至 `https://datahub.zhuoyusmart.top`。云端回滚包：

`/opt/zhuoyu-datahub/backups/frontend-before-mobile1-f2-content-fit-20260710-213948.tar.gz`

## 0. MOBILE-1-F2 极短修复

真机复验发现 iPhone 页面仍可左右回弹。Chrome 响应式视口下页面宽度虽然等于设备宽度，但 `html / body / #app` 的 `overflow-x` 均为 `visible`，移动 AppLayout 也未明确限制宽度，iOS Safari 因此仍允许页面级横向回弹。

本轮只做页面外壳收口：

- `html / body / #app` 固定为 `width: 100% / max-width: 100%`，并禁用页面级横向溢出和横向 overscroll。
- 针对 iOS Safari 进一步固定手机端 `body`，将 `#app` 设为唯一的 `100dvh` 纵向滚动容器并限制为 `touch-action: pan-y`，从滚动根节点上消除左右弹性位移。
- 移动端 AppLayout、主区域和内容区域明确限制在父容器宽度内。
- 全局搜索移动浮层由 `100vw` 改为 `100%`，避免视口单位与浏览器安全区产生额外宽度。
- Viewer 画布继续保持 `touch-action: none`，单指旋转、双指缩放、双指平移和构件拾取没有被页面锁定影响。

新增专项脚本：

- `scripts/dev/check-mobile1-f2-viewport-lock.sh`

验证结果：

```text
MOBILE-1-F2 视口锁定：PASS（375 / 390 / 430）
MOBILE-1-F1 Viewer 手势：PASS
前端构建：PASS（仅既有 Vite chunk warning）
M3G-8：PASS=7 FAIL=0
文件访问安全：PASS=18 FAIL=0
后端健康：UP
git diff --check：PASS
```

本轮未修改后端、数据库、权限、存储、下载、Hermes 或葛兰岱尔接口。

# MOBILE-1-F1 Viewer 真实触控返工

## 1. 本轮目标

关闭 MOBILE-1 遗留的两个 Viewer P1：真实双指缩放/平移未实现，以及手机工具栏位于屏幕外并受全局底部导航干扰。

本轮只修改 Viewer 触控、模型预览页、移动壳层、专项检查和本报告，未扩大到 MOBILE-2。

## 2. 已读取资料

- `handoff/dev-agent/current-prompt.md`
- `handoff/main-agent/mobile1-f1-viewer-touch-fix-plan.md`
- `handoff/dev-agent/latest-report.md`（MOBILE-1 基线）
- `handoff/test-agent/latest-report.md`（MOBILE-1 验收基线）
- `frontend/src/modules/visualization/components/GlandarViewerCanvas.vue`
- `frontend/src/modules/visualization/pages/GlandarModelPreviewPage.vue`
- `frontend/src/modules/core/layout/AppLayout.vue`

## 3. 改动文件

- `frontend/src/modules/visualization/components/GlandarViewerCanvas.vue`
- `frontend/src/modules/visualization/pages/GlandarModelPreviewPage.vue`
- `frontend/src/modules/visualization/utils/viewerTouchGestures.ts`
- `frontend/src/modules/core/layout/AppLayout.vue`
- `scripts/dev/check-mobile1-f1-viewer-touch.sh`
- `handoff/dev-agent/latest-report.md`

## 4. 多指状态机

- 使用 `Map<pointerId, 坐标>` 同时保存每根手指，不再让第二根手指覆盖第一根手指。
- 单指移动超过 10px 后调用 CameraControls `rotate`，短按候选同时失效。
- 双指距离变化通过 `dolly` 驱动缩放；双指中心点变化通过 `truck` 驱动平移；每帧调用 `update` 和 Viewer render。
- 双指抬起一根后，用剩余手指当前位置重新建立单指基线；后续移动不会从旧坐标计算，因此不会突然跳动。
- 手势计算拆到纯函数 `viewerTouchGestures.ts`，专项脚本直接验证距离、中心点、缩放量、平移量和短按判定。

## 5. 平台与引擎触控边界

- 触摸手势使用捕获阶段统一接管，并阻止同一 PointerEvent 继续传给引擎默认触控监听。
- 触摸期间暂时将 CameraControls 的事件输入设为禁用，但平台仍明确调用 `rotate / dolly / truck / update`；所有触点结束后恢复原状态。
- 鼠标继续使用原有左键旋转、右键平移、滚轮缩放路径，没有改为触屏逻辑。

## 6. 拾取与手势隔离

- 单指按下只记录“可能是点击”，不立即拾取。
- 只有 650ms 内、位移不超过 10px、未拖动、未进入双指、未取消的触摸才调用构件拾取。
- 单指拖动、任何双指手势和 `pointercancel` 均不会拾取。
- 构件信息继续使用手机底部弹层，并位于 Viewer 工具栏上方。

## 7. 手机工具栏与全屏

- 手机常驻工具收口为：主视角、爆炸/复原、全屏/退出、更多。
- 模型显示、构件隐藏、定位、距离、面积、清除收入 Viewer 内部“更多模型工具”弹层。
- Viewer 根节点建立明确定位上下文，工具栏固定在 Viewer 内部并考虑 `safe-area-inset-bottom`。
- 模型预览路由隐藏全局移动底部导航；其他路由不受影响。
- 手机预览页使用全视口 Viewer 布局，并保留“返回 BIM 协同”按钮。
- 全屏进入/退出使用 120ms 去抖重连；重连前先 `disconnect`，并记录当前控件和 DOM，避免重复 `connect` 叠加监听。
- 返回动作保留 `projectId`，会回到当前项目 BIM 协同上下文。

## 8. iPad 与桌面回归

- 820x1180：所有可见 Viewer 工具按钮宽高均不小于 44px，无横向溢出，全局底部导航隐藏。
- 1440x900：自动化真实驱动左键旋转、右键平移、滚轮缩放、短按拾取，以及爆炸 -> 复原 -> 再次可爆炸。

## 9. 自动化验证

执行结果：

```text
corepack pnpm --dir frontend build
PASS（仅既有 Vite chunk size warning）

curl -fsS http://127.0.0.1:8080/actuator/health
PASS {"status":"UP"}

bash scripts/dev/check-mobile1-f1-viewer-touch.sh
PASS
- 390x844 单指旋转、双指缩放/平移、短按拾取、拖动/双指/cancel 不误选
- 短按真实模型实体后，构件信息底部弹层实际出现
- 手机工具栏实际矩形位于 Viewer 和视口内，四个按钮均为 44px 高
- 全屏进入/退出通过
- 820x1180 iPad 无溢出且按钮不小于 44px
- 1440x900 桌面鼠标与爆炸回归通过
- 返回项目 BIM 协同上下文通过

bash scripts/dev/check-m3g8-object-first-read-fallback.sh
PASS=7 FAIL=0

bash scripts/dev/check-phase2-batch4-file-access.sh http://127.0.0.1:8080 admin 123456 503 506
PASS=18 FAIL=0

git diff --check
PASS
```

专项脚本使用真实 READY 模型，不以“页面能打开”代替手势验收；浏览器中对真实 Viewer 派发多 PointerEvent，并读取实际 CameraControls 调用计数和工具栏矩形。

## 10. 真机验收边界

已完成手机、iPad、桌面视口和多 PointerEvent 自动化，但这仍不等于手指在真实触摸屏上的硬件事件。

待人工真机复验：

- iPhone Safari 或 Android Chrome：单指旋转、双指捏合缩放、双指平移、短按拾取。
- iPad Safari：竖屏/横屏工具栏、全屏进入/退出和底部安全区。

## 11. 边界确认

- 未修改 `backend/**`。
- 未修改数据库迁移、`docs/**`、权限、葛兰岱尔后端契约或 Station 配置。
- 未修改 NAS、MinIO、对象化、下载、缓存、Hermes 或 Agent 能力。
- 未读取文件正文，未触碰真实 NAS 文件。
- 无真实 NAS 路径、bucket、object key、storage_uri、token、secret、SQL 或 raw row 泄露。
- 工作区原有未跟踪文件 `handoff/main-agent/平台侧Hermes智能体适配研发文档.md` 未触碰、未纳入本批。

## 12. 运行状态与风险

- 后端保持运行：`http://127.0.0.1:8080`。
- 前端保持运行：`http://127.0.0.1:5173`。
- 已知非阻塞风险：生产构建仍有既有 Vite 大 chunk warning。
- 收口前仍需测试 agent 或用户补一轮真实手机/iPad 手势复验。

## 13. 主 Agent 极短返工

主 Agent 审计发现专项脚本使用固定坐标 `(190, 450)`，在部分 Viewer 构图中会落入模型空洞。现已调整为：

- 使用 12 个有上限的画布比例候选点，不使用单一绝对坐标，也不无限扫描。
- 每个候选点在独立的 Viewer 重载轮次中探测，只有构件信息弹层真实出现才视为命中。
- 找到命中比例后再次重载 Viewer，正式验收只执行一次触摸短按，并断言 `data-touch-pick-count` 精确增加 1。
- 拖动、双指和 `pointercancel` 不误选断言保持不变。
- 双指缩放除 `dolly` 调用计数外，新增 `data-camera-distance` 实际变化断言。
- 修复后专项脚本连续运行 3 次均通过。

已加入 Git 跟踪但未提交 commit：

- `frontend/src/modules/visualization/utils/viewerTouchGestures.ts`：状态 `A`
- `scripts/dev/check-mobile1-f1-viewer-touch.sh`：状态 `A`

未暂存、未纳入本批：

- `handoff/main-agent/平台侧Hermes智能体适配研发文档.md`
