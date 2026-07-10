# Dev Agent 当前任务：MOBILE-1-F1 Viewer 真实触控返工

你是卓羽智能平台 v1 的开发 agent。工作目录：

`/Users/vc/Documents/数字化交付平台`

请先阅读：

- `handoff/main-agent/mobile1-f1-viewer-touch-fix-plan.md`
- `handoff/dev-agent/latest-report.md`
- `handoff/test-agent/latest-report.md`
- `frontend/src/modules/visualization/components/GlandarViewerCanvas.vue`
- `frontend/src/modules/visualization/pages/GlandarModelPreviewPage.vue`
- `frontend/src/modules/core/layout/AppLayout.vue`

## 0. 批次定位

本批名称：

`MOBILE-1-F1：Viewer 真实触控返工`

上一轮 MOBILE-1 已完成移动壳层，但 Viewer 仍有两个 P1：

1. 只管理单一 `pointerId`，双指会互相覆盖，没有实现双指缩放 / 平移。
2. 手机工具栏在屏幕外，又受全局底部导航干扰，全屏、爆炸等核心操作不可触达。

本批只修这一组问题，不扩成 MOBILE-2，不重做整个移动端。

## 1. 允许修改范围

允许：

- `frontend/src/modules/visualization/components/GlandarViewerCanvas.vue`
- `frontend/src/modules/visualization/pages/GlandarModelPreviewPage.vue`
- `frontend/src/modules/core/layout/AppLayout.vue`
- 与上述组件直接相关的前端样式或纯函数辅助文件
- `scripts/dev/**` 中必要的本批专项检查
- `handoff/dev-agent/latest-report.md`

禁止：

- `backend/**`
- 数据库迁移
- `docs/**`
- 葛兰岱尔 Station 配置和后端契约
- 文件、NAS、MinIO、对象化、下载和缓存逻辑
- Hermes / Agent 能力
- 权限规则
- 微信小程序工程

如认为必须修改禁止范围，停止开发并在报告中说明，不得自行越界。

## 2. 必做：触控状态机

不得只加 CSS，也不得只将 `PINCH` 常量写进代码便宣称完成。

必须真正支持：

- 单指拖动：旋转。
- 双指距离变化：缩放。
- 双指中心点变化：平移。
- 单指短按：构件拾取。
- 单指拖动、双指手势、`pointercancel`：不拾取。
- 双指退回单指时重置手势基线，不让模型突然跳动。

实现要求：

- 使用 `pointerId -> 坐标` 集合跟踪多指，不再只保存一个 `navigationDrag.pointerId`。
- 触屏和葛兰岱尔引擎不能同时重复驱动摄像机；触控事件必须只有一个主处理方。
- 平台必须明确调用现有 CameraControls 的 `rotate / dolly / truck / update`，移动端不再将多指手势交给未验证的引擎默认事件。
- 不引入新手势库。
- 鼠标旋转、右键平移、滚轮缩放不得回归。

## 3. 必做：拾取与手势冲突分离

- 单指触摸开始时只记录“可能是点击”。
- 移动超过触屏阈值后标记为拖动，后续不得拾取。
- 曾经进入双指模式的手势不得在抬指时拾取。
- 触屏拾取阈值应高于鼠标当前的 4px，但需保留拖动防误选。
- 拾取成功后构件信息在手机底部弹层展示，不覆盖工具栏的核心退出操作。

## 4. 必做：Viewer 工具栏和全屏

- 手机下给 `.glandar-viewer` 建立明确定位 / 网格上下文。
- 工具栏收入 Viewer 内部布局，不得出现在 Viewer 或视口外。
- 模型预览路由下隐藏 `.app-layout__mobile-bottom-nav`，其他路由不受影响。
- 手机常驻工具只保留：主视角、爆炸、全屏、更多。
- 定位、显示 / 隐藏、距离、面积、清除等收入“更多”弹层。
- 工具按钮触控区域不小于 `44px x 44px`。
- 考虑 `safe-area-inset-bottom`，不与 iPhone 底部手势条重叠。
- 全屏进入 / 退出后重新连接 CameraControls，但不得重复 `connect` 导致多重监听。
- 退出 Viewer 必须回到当前项目 BIM 协同上下文。

## 5. iPad 与桌面回归

- 768 / 820 / 1024 宽度所有 Viewer 按钮不小于 44px。
- iPad 竖屏和横屏的工具栏不遮挡模型主体。
- 1440px 桌面端保持：
  - 左键旋转。
  - 右键平移。
  - 滚轮缩放。
  - 短按拾取。
  - 爆炸可开启、恢复、再次开启。
  - 全屏可进入和退出。

## 6. 专项验证

建议新增：

`scripts/dev/check-mobile1-f1-viewer-touch.sh`

至少检查：

1. 多指状态不再由单一 `pointerId` 覆盖。
2. 双指距离变化会触发缩放。
3. 双指中心点变化会触发平移。
4. 双指和拖动不会触发构件拾取。
5. 手机工具栏的包围矩形在视口内。
6. 手机 Viewer 路由不显示全局底部导航。
7. iPad 核心按钮高度不小于 44px。
8. 手机 / iPad 无横向溢出。
9. 返回后仍在原项目 BIM 协同上下文。

不允许用“页面能打开”替代上述手势验证。

## 7. 必跑命令

```bash
cd /Users/vc/Documents/数字化交付平台
corepack pnpm --dir frontend build
curl -fsS http://127.0.0.1:8080/actuator/health
bash scripts/dev/check-mobile1-f1-viewer-touch.sh
bash scripts/dev/check-m3g8-object-first-read-fallback.sh
bash scripts/dev/check-phase2-batch4-file-access.sh http://127.0.0.1:8080 admin 123456 503 506
git diff --check
```

如未新增专项脚本，必须在报告中说明为什么，且不得声称多指状态已被自动验证。

## 8. 浏览器和真机验收

至少验证：

- 390x844：真实 READY 模型 Viewer。
- 820x1180：iPad Viewer。
- 1440x900：桌面 Viewer 回归。

需留下明确证据：

- 手机工具栏的实际位置。
- 单指拖动前后模型视角变化。
- 双指缩放前后摄像机距离或模型屏占比变化。
- 拾取后构件信息弹层。
- 拖动和双指后未出现误选。
- 全屏进入和退出。

注意：视口缩放不等于真机手势。如开发环境没有真实触屏，报告必须标记“待人工真机复验”。

## 9. 报告要求

完成后写入：

`handoff/dev-agent/latest-report.md`

报告必须写清：

1. 多指状态机如何实现。
2. 如何避免平台和葛兰岱尔重复处理手势。
3. 拾取与拖动如何分离。
4. 手机工具栏和全屏如何修复。
5. iPad 触控尺寸如何达标。
6. 桌面端是否回归。
7. 自动化验证和真机验证分别覆盖了什么。
8. 未完成项或风险。

不得再用“依赖葛兰岱尔引擎自身支持”替代多指手势实现和验证。
