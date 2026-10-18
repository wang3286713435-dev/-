# IFC Viewer 默认全貌主视图候选验收记录

## 1. 裁决

- 结论：`VIEWER_HOME_VIEW_CANDIDATE_PASS / NOT_MERGED / NOT_RELEASED`。
- 范围：本地 IFC Fragments Viewer 的首次取景、重置视角和适配窗口。
- 未执行：合入 main、切换正式 Viewer、上传正式 MinIO、创建正式 READY、启动全平台轻量化 Worker。

## 2. 坐标事实修正

真实 5,667 构件 IFC 样本的模型包围盒为：

```text
X: -20.166734208 → 34.433333863
Y:  -3.616572310 →  0.964068997
Z:  -8.984861206 → 49.555708314
```

X/Z 是约 55×59 米的平面范围，Y 是约 4.6 米的建筑高度；同时 Three.js 的相机和 GridHelper 使用 Y-up。因此实现按 `+Y` 上方、X/Z 固定对角方向计算 45°斜向下主视图。书面规格中原 `+Z` 上方的技术假设已经同步纠正，产品视觉目标未改变。

## 3. 自动化结果

在 `workers/bim-fragments-worker` 执行：

```text
pnpm viewer:test                    PASS 43/43
pnpm typecheck                      PASS
pnpm build                          PASS
pnpm test                           PASS 84/84（15 个测试文件）
pnpm exec vite build viewer-preview PASS
git diff --check                    PASS
```

Vite 仍报告既有的大型 Three.js/Fragments Worker 分包提示；它不影响本批功能正确性，但后续正式平台整合仍可独立做首屏和缓存优化。

## 4. 真实 Viewer 验收

验收地址：`http://127.0.0.1:15443/`。

### 桌面宽屏

- 浏览器视口：`1440×900`；实际三维画布：`1322×709`。
- 首次加载：`viewerReady=true`、`homeViewState=ready`。
- 主视图：45°斜向下、15% 计算边距、模型完整且四周可见留白。
- 旋转后点击“重置视角”：状态变为“已恢复模型全貌主视图”。
- 真实点击构件 `#166024`：`selectionMode=NATIVE_COLOR`，识别为“管道与管件”。
- 关系覆层：`coveringDepthState=ready`，优先覆层构件数 `1349`。

### 手机竖屏

- 浏览器视口：`390×844`；实际三维画布：`310×516`。
- 点击“适配窗口”：重新计算并保存当前竖屏主视图，模型未发生左右裁切。
- 诊断保持：`homeViewState=ready`、俯角 `45`、边距 `15%`。
- 验收结束后已恢复浏览器默认视口，并再次执行“适配窗口”。

### 稳定性

- Viewer 控制台 `error=0`。
- 原生构件选中、关系覆层深度、分类颜色和按需渲染未回退。
- 空包围盒、非法 FOV、无效画布和数值溢出均安全拒绝，不应用非有限相机参数。
- `homeView` 同时保存 position、target、near、far；普通旋转、平移、缩放和 resize 不覆盖它。

## 5. 后续门禁

本提交只允许交给 main 做干净集成评审。正式平台接入前仍需：

1. 在 main 干净工作树重新运行 Viewer 与后端组合门禁。
2. 用平台正式 READY 票据打开同一 Viewer 路由，复验资源 Range 和项目权限。
3. 独立批准正式发布；本候选不得自动触发 Worker 或批量轻量化。
