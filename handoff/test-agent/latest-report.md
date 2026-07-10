# 测试 Agent 最新报告：MOBILE-1-F1 Viewer 真实触控返工验收

## 1. 测试结论

自动化手势、浏览器视口与桌面回归均通过，未发现代码层 P0 / P1。

但本机仅能验证浏览器模拟的 PointerEvent 和响应式视口，不能等同于 iPhone / Android / iPad 的真实硬件触控。根据本批验收要求，`待人工真机复验` 是正式收口前条件；因此本报告不把 MOBILE-1-F1 写成“全部通过并可直接正式收口”。

建议：可进入主 agent 的收口判断，但应在提交前或收口后立即补一台手机和一台 iPad 的人工真机手势确认。

## 2. 自动化手势状态机验证

已读取并检查：

- `handoff/main-agent/mobile1-f1-viewer-touch-fix-plan.md`
- `frontend/src/modules/visualization/components/GlandarViewerCanvas.vue`
- `frontend/src/modules/visualization/utils/viewerTouchGestures.ts`
- `scripts/dev/check-mobile1-f1-viewer-touch.sh`

静态实现符合验收要求：

- 触点状态使用 `Map<pointerId, TouchPoint>`，第二根手指不会覆盖第一根手指。
- 双指距离变化调用 `CameraControls.dolly`，双指中心位移调用 `CameraControls.truck`。
- 双指退回单指时以剩余手指当前位置重建单指基线。
- 单指短按才会拾取；拖动、双指和 `pointercancel` 不会拾取。
- 触摸事件在捕获阶段由平台接管，鼠标路径会跳过 touch 指针，避免平台与引擎重复处理。
- 未引入新的手势依赖。

执行：

```bash
bash scripts/dev/check-mobile1-f1-viewer-touch.sh
```

结果：PASS。

脚本以真实 READY 模型验证了 390x844 单指旋转、双指缩放、双指平移、短按拾取、拖动/双指/cancel 不误选、全屏切换与返回项目 BIM 上下文；同时验证 820x1180 iPad 视口和 1440x900 桌面鼠标操作。

## 3. 构建与回归

执行：

```bash
corepack pnpm --dir frontend build
curl -fsS http://127.0.0.1:8080/actuator/health
bash scripts/dev/check-m3g8-object-first-read-fallback.sh
bash scripts/dev/check-phase2-batch4-file-access.sh http://127.0.0.1:8080 admin 123456 503 506
git diff --check
git diff --cached --check
```

结果：

- 前端构建：PASS，仅有既有 Vite chunk size warning。
- 后端健康检查：PASS，返回 `{"status":"UP"}`。
- MOBILE-1-F1 专项脚本：PASS。
- M3G-8 对象优先读取回归：PASS=7 FAIL=0。
- Phase2 batch4 file-access 回归：PASS=18 FAIL=0。
- `git diff --check` 与 `git diff --cached --check`：PASS。

## 4. 浏览器视口与布局验证

使用项目 503 的真实 READY 模型：`宝安_启航华居_3栋_装配式.rvt`，`jobId=32`，`modelFileId=3813`。

### 手机 390x844

- Viewer 已加载，`data-viewer-ready=true`，未黑屏。
- 工具栏位于 Viewer 和视口内：主视角、爆炸、全屏、更多均为 `85x44px`。
- 页面宽度与 `scrollWidth` 均为 390，无全局横向溢出。
- 全局移动端底部导航在 Viewer 路由已隐藏。
- “更多模型工具”弹层位于视口内，尺寸 `388x236px`，无横向撑出。
- 全屏可进入、可退出。

### iPad

已复核 768x1024、820x1180、1024x1366，以及补充横屏 1024x768。

- 各尺寸 `scrollWidth` 未超过视口宽度。
- 竖屏侧边工具全部为至少 `64x44px`，符合核心触控区不小于 44px 的要求。
- 工具栏在视口内；全局移动底部导航未显示。
- 构件信息面板未处于打开状态，无法在本轮视口抽查中直接验证其与“退出全屏”按钮的重叠关系；专项脚本已验证短按后构件弹层可实际出现。

### 桌面 1440x900

- Viewer 已加载且无横向溢出。
- 专项脚本已实际验证左键旋转、右键平移、滚轮缩放、短按拾取、爆炸 -> 恢复 -> 再次爆炸，以及全屏进入/退出。
- 浏览器复核“返回当前项目 BIM 协同”后，地址为 `/bim-collaboration?projectId=503`，项目上下文未丢失。

## 5. Git 与安全边界

- `frontend/src/modules/visualization/utils/viewerTouchGestures.ts`：状态 `A`。
- `scripts/dev/check-mobile1-f1-viewer-touch.sh`：状态 `A`。
- 专项脚本存在且已纳入 Git 暂存范围，未触发“脚本不存在或未跟踪”的 P1。
- 本批改动只涉及 `frontend/**`、`scripts/dev/**` 与开发交接文件；未发现 `backend/**`、数据库迁移或 `docs/**` 改动。
- 未发现新增真实 NAS 路径、bucket、object key、storage URI、token、secret、SQL 或 raw row 向用户可见页面/API 响应泄露。
- 专项脚本内的 `ADMIN_PASSWORD` 只是本地测试环境变量名，并非接口或页面输出的密钥泄露。
- 未触碰 NAS、对象存储、下载、权限、Hermes、后端或数据库逻辑。
- 无关未跟踪文件 `handoff/main-agent/平台侧Hermes智能体适配研发文档.md` 未纳入本批，应继续排除在提交范围外。

## 6. P0 / P1 / P2

P0：无。

P1：无代码或自动化 P1。

P2：既有 Vite chunk size warning，未阻塞本批。

收口前人工条件：需在至少一台 iPhone / Android 真实设备和一台 iPad 真实设备上验证单指旋转、双指捏合、双指平移、短按构件、全屏进退与安全区表现。该条件不是已发现的实现缺陷，但真实触屏事件不能被当前浏览器视口模拟完全替代。

## 7. 收口建议

建议主 agent 认可本批自动化与视口验收结果，并在明确标注“待人工真机复验”后进入 MOBILE-1-F1 收口判断。若需要以“真机已通过”作为正式收口门槛，则应先完成上述两台实体设备复验。
