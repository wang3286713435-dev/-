# Test Agent 当前任务：MOBILE-1-F1 Viewer 真实触控复验

你是卓羽智能平台 v1 的测试 agent。工作目录：

`/Users/vc/Documents/数字化交付平台`

先阅读：

- `handoff/main-agent/mobile1-f1-viewer-touch-fix-plan.md`
- `handoff/dev-agent/latest-report.md`
- `frontend/src/modules/visualization/components/GlandarViewerCanvas.vue`

不修改业务代码，不修改 `docs/**`。

## 0. 验收裁决

本轮只验收：

`MOBILE-1-F1：Viewer 真实触控返工`

不要因为页面能打开、无横向溢出就判定通过。Viewer 必须有可验证的手势行为。

## 1. 必跑

```bash
cd /Users/vc/Documents/数字化交付平台
corepack pnpm --dir frontend build
curl -fsS http://127.0.0.1:8080/actuator/health
bash scripts/dev/check-mobile1-f1-viewer-touch.sh
bash scripts/dev/check-m3g8-object-first-read-fallback.sh
bash scripts/dev/check-phase2-batch4-file-access.sh http://127.0.0.1:8080 admin 123456 503 506
git diff --check
git diff --cached --check
```

如专项脚本不存在或未跟踪，判为 P1。

## 2. 代码与状态机检查

确认：

- 多指使用 `pointerId -> 坐标` 集合管理，不再由单一 `navigationDrag.pointerId` 覆盖。
- 双指距离变化驱动缩放。
- 双指中心变化驱动平移。
- 双指退回单指时会重置基线。
- 双指和拖动不会拾取构件。
- 平台与引擎不重复处理同一触控事件。
- 没有引入新手势依赖。

## 3. 手机 Viewer 验收

至少在 `390x844` 打开一个真实 READY 模型。

确认：

- 模型非黑屏。
- 单指拖动可旋转。
- 双指捏合可连续放大 / 缩小。
- 双指同向移动可平移。
- 点击构件显示构件 ID / Revit ID / 属性状态。
- 拖动和双指不误选。
- 工具栏包围矩形在视口内。
- 全局底部导航在 Viewer 路由不遮挡模型和工具栏。
- 主视角、爆炸、全屏可触达。
- 全屏可进入、可退出。
- 返回后仍在原项目 BIM 协同上下文。

## 4. iPad 验收

视口：

- 768x1024
- 820x1180
- 1024x1366

确认：

- 核心工具触控区域均不小于 44px。
- 工具栏不遮挡模型主体。
- 构件信息面板可关闭，不遮挡全屏退出。
- 竖屏和横屏无横向溢出。

## 5. 桌面回归

在 `1440x900` 确认：

- 左键旋转。
- 右键平移。
- 滚轮缩放。
- 短按拾取。
- 爆炸开启 -> 恢复 -> 再次开启可用。
- 全屏进入 / 退出可用。

## 6. 真机说明

视口模拟不等于真实触屏。

- 如有 iPhone / Android / iPad 真机环境，至少复验一台手机和一台 iPad。
- 如没有真机，测试报告必须将“待人工真机复验”单独列为收口前条件，不得写成全部通过。

## 7. P0 / P1

P0：

- Viewer 白屏 / 黑屏。
- 桌面 Viewer 核心操作回归。
- 修改后端、数据库、权限或存储逻辑。
- 泄露 NAS 路径、bucket、object key、token 或 secret。

P1：

- 双指缩放或双指平移不可用。
- 点击无法拾取构件。
- 拖动 / 双指会误选。
- 手机工具栏不可触达。
- 全屏无法进入或退出。
- iPad 核心按钮小于 44px。
- 专项脚本未纳入 Git。

## 8. 报告

写入：

`handoff/test-agent/latest-report.md`

报告必须分开说明：

- 自动化手势状态机验证。
- 视口 / 布局验证。
- 真机触控验证。
- 桌面回归。
- 未完成项与收口建议。
