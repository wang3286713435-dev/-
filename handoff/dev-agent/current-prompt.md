# Dev Agent 当前任务：MOBILE-1-F1 验收脚本稳定性返工

你是卓羽智能平台 v1 的开发 agent。工作目录：

`/Users/vc/Documents/数字化交付平台`

本轮不是继续开发 Viewer 功能，只修复收口前的验收脚本和 Git 跟踪问题。

## 已确认现状

- 多指状态机、手机工具栏、全屏和上下文返回实现已存在。
- 主 agent 已确认真实 105 READY 模型可被触摸短按拾取。
- 但 `bash scripts/dev/check-mobile1-f1-viewer-touch.sh` 当前连续两次失败：脚本固定点击 `(190, 450)`，该点落在当前模型空洞，导致 `.glandar-viewer__feature-popover` 超时。
- 主 agent 在同一真实模型上扫描可见实体区域后，确认其他坐标可成功拾取。因此这是脚本脆弱，不是把产品拾取链路判成失败。
- `frontend/src/modules/visualization/utils/viewerTouchGestures.ts` 和 `scripts/dev/check-mobile1-f1-viewer-touch.sh` 当前仍是 `??` 未跟踪。

## 必做

1. 修改 `check-mobile1-f1-viewer-touch.sh` 的拾取验证，不得依赖单个写死坐标。
2. 推荐在 Viewer 可见模型区域使用一小组有限候选点，找到首个真实命中后断言：
   - `data-touch-pick-count` 只增加一次；
   - 构件信息弹层真实出现；
   - 不得无限扫描，不得把“触发 pick 调用”冒充“实际拾取成功”。
3. 保留原有拖动、双指、`pointercancel` 不误选断言。
4. 增加摄像机实际变化证据：双指缩放后 `data-camera-distance` 或模型屏占比必须发生变化，不能只检查 `dolly` 调用计数。
5. 将本批新增运行期文件和专项脚本纳入 Git 跟踪；不要纳入无关文件：
   - `frontend/src/modules/visualization/utils/viewerTouchGestures.ts`
   - `scripts/dev/check-mobile1-f1-viewer-touch.sh`
6. 不要修改 `backend/**`、数据库迁移、`docs/**`、权限、存储或 Hermes。
7. 不要纳入既有无关文件 `handoff/main-agent/平台侧Hermes智能体适配研发文档.md`。

## 必跑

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

完成后更新 `handoff/dev-agent/latest-report.md`，明确说明脚本如何避免固定坐标误报，并列出已纳入 Git 跟踪的文件。不要提交 commit，交给主 agent 和测试 agent 收口。
