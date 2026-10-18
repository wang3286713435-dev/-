# IFC Viewer 默认斜向下全貌主视图实施计划

## 1. 实施目标

依据已确认规格：

- 首次进入 Viewer 时以 45°斜向下方向显示完整模型。
- 取景同时适配桌面宽屏和手机竖屏，并保留固定 15% 安全边距。
- “重置视角”恢复稳定主视图；“适配窗口”按当前画布重新计算并保存主视图。
- 普通旋转、平移和缩放不覆盖主视图，也不持久化为下次默认位置。
- 不修改 IFC、Fragments 产物、DataHub、MinIO 或正式环境。

工作目录：

`/private/tmp/zhuoyu-bim-lw-viewer-main-integration-20260810`

共享工作树仍可能包含 Windows Worker、网关和迁移修改。本批只暂存本计划列出的 Viewer 文件，禁止 `git add -A`。

## 2. 依赖顺序

```text
VIEW-HOME-MATH-1
        ↓
VIEW-HOME-RUNTIME-1
        ↓
VIEW-HOME-AUTO-1
        ↓
VIEW-HOME-REAL-1
        ↓
VIEW-HOME-HANDOFF-1
```

每一项行为严格执行一次一条测试的 Red → Green → Refactor；未观察到预期失败前不写实现。

## 3. VIEW-HOME-MATH-1：纯主视图计算器

### 文件

- 新增 `workers/bim-fragments-worker/viewer-preview/src/viewer-home-view.mjs`
- 新增 `workers/bim-fragments-worker/viewer-preview/src/viewer-home-view.node-test.mjs`
- 修改 `workers/bim-fragments-worker/package.json`

### 输入与输出

输入为普通数值对象：

```text
bounds.min / bounds.max
verticalFovDegrees
viewportWidth / viewportHeight
padding = 0.15
```

输出为：

```text
position[3]
target[3]
near
far
distance
pitchDegrees = 45
padding = 0.15
```

模块不导入 DOM、Three.js 或 Fragments，避免把相机数学与页面生命周期耦合。

### 固定观察基向量

- 世界上方向：`+Y = (0, 1, 0)`。这是由真实 IFC 产物 X/Z 约 55×59 米、Y 约 4.6 米的包围盒和 Three.js 运行坐标共同确认的技术事实。
- 相机在 X/Z 平面的偏移方向：`(1, 0, -1)` 归一化。
- 相机垂直高度等于水平偏移距离，因此相机到目标的仰角为 45°，观察方向为 45°斜向下。
- 由观察方向和世界上方向计算相机 right/up 基向量；结果必须为有限、互相正交的单位向量。

### 距离计算

对包围盒 8 个角点逐一计算相对于模型中心的 right/up/forward 投影。对每个角点分别求横向和纵向视场所需距离：

```text
horizontalFov = 2 * atan(tan(verticalFov / 2) * aspect)
requiredHorizontal = abs(rightProjection) * 1.15 / tan(horizontalFov / 2) - forwardProjection
requiredVertical   = abs(upProjection)    * 1.15 / tan(verticalFov / 2)   - forwardProjection
distance = max(all requiredHorizontal, all requiredVertical, positive epsilon)
```

再由全部角点相对相机的最小/最大深度生成 `near/far`，必须满足 `0 < near < nearestCornerDepth <= farthestCornerDepth < far`。

### 红绿步骤

1. 红：模块不存在，合法包围盒不能生成主视图。
2. 绿：返回有限的 position、target、distance、near、far。
3. 红：相机方向不是精确 45°斜向下或水平偏移不是 `(1,-1)`。
4. 绿：固定并验证观察基向量。
5. 红：横向细长模型在桌面宽屏中有角点超出 15% 安全范围。
6. 绿：使用横向 FOV 和 8 角点投影确定距离。
7. 红：同一模型在 `390×844` 竖屏中被左右裁切。
8. 绿：以当前宽高比重新计算距离，所有角点保持在安全范围内。
9. 红：模型深度使近裁面切入或远裁面未覆盖全部角点。
10. 绿：根据实际角点深度设置 near/far。
11. 红：空包围盒、NaN/Infinity、零尺寸画布和非法 FOV 仍返回相机结果。
12. 绿：以上输入统一返回安全失败结果，不产生非有限数值。

## 4. VIEW-HOME-RUNTIME-1：Viewer 接线

### 文件

- 修改 `workers/bim-fragments-worker/viewer-preview/src/main.js`
- 修改 `workers/bim-fragments-worker/viewer-preview/src/viewer-ui.node-test.mjs`
- 修改 `workers/bim-fragments-worker/README.md`

### 实施步骤

1. 用 `computeDefaultHomeView` 替换当前仅基于 `maxSize * 0.95` 的距离算法。
2. 将 Three.js `Box3` 转换成纯数值 bounds；不把 Three 对象传入计算模块。
3. 首次模型加载完成后，以当前 `wrap.clientWidth/clientHeight` 计算、应用并保存 `homeView`。
4. `homeView` 保存 position、target、near、far；保存时复制数值，不能保留后续会被修改的向量引用。
5. “重置视角”恢复四组参数并调用相机投影更新、OrbitControls 更新、Fragments 更新及按需渲染重启。
6. “适配窗口”按当前画布重新计算、立即应用，并替换保存的 `homeView`。
7. 普通 `resize` 只更新 renderer 尺寸和相机 aspect，不自动改变用户正在探索的视角。
8. 计算失败时保留最后稳定相机；首次失败显示“主视图适配失败，请重试”，不能让模型加载失败。
9. 暴露只读诊断：
   - `homeViewState=ready|fallback`
   - `homeViewPitchDegrees=45`
   - `homeViewPaddingPercent=15`
   - `homeViewDistance=<finite number>`

### 页面合同测试

1. 红：`main.js` 仍直接使用 `maxSize` 固定系数。
2. 绿：首次进入、重置和适配窗口均走主视图计算器。
3. 红：重置只恢复 position/target，遗漏 near/far。
4. 绿：完整恢复并更新 projection matrix。
5. 红：“适配窗口”计算后未保存，下一次重置回到旧窗口视图。
6. 绿：适配结果成为新的 `homeView`。
7. 红：窗口 resize 强制覆盖用户探索视角。
8. 绿：resize 只更新画布和 aspect。

## 5. VIEW-HOME-AUTO-1：完整自动化门禁

### 命令

```bash
cd /private/tmp/zhuoyu-bim-lw-viewer-main-integration-20260810/workers/bim-fragments-worker
pnpm viewer:test
pnpm typecheck
pnpm build
pnpm exec vite build viewer-preview
```

### 必须成立

- 新增主视图测试与现有 Viewer 测试全部通过。
- 类型检查和两次生产构建通过；Vite 大包提示只能记录为非阻断警告。
- 原生选中、关系覆层深度、按需渲染和颜色合同不回退。
- 应用源码和生产包不存在候选绝对路径、凭据、MinIO key 或 NAS 路径。
- `git diff --check` 通过。

## 6. VIEW-HOME-REAL-1：真实模型浏览器验收

### 资产与边界

- 使用当前 5,667 构件真实 IFC Fragments 样本。
- 继续只读使用 git ignored 的 `model.frag`、`component-index.json` 和 `relations.json`。
- 不重新转换、不上传正式 MinIO、不创建正式 READY。

### 桌面宽屏验收

1. 新建或重新加载 `http://127.0.0.1:15443/`。
2. 首帧确认完整模型四周都有可见留白，不需要先滚轮缩小。
3. 读取诊断确认 `homeViewState=ready`、俯角 45°、边距 15%、distance 有限。
4. 旋转、平移和缩放到局部，再点击“重置视角”，截图应回到与首帧一致的全貌构图。
5. 点击“适配窗口”后再次重置，结果保持一致。

### 手机竖屏验收

1. 使用 `390×844` 视口重新加载页面。
2. 首帧完整模型不得左右裁切。
3. 切换到横屏尺寸后，不强制中断当前视角；点击“适配窗口”后完整显示并更新主视图。
4. 再次点击“重置视角”，返回横屏对应的新主视图。
5. 验收结束后恢复浏览器默认视口。

### 回归验收

- 旋转、右键平移、滚轮缩放可用。
- 构件原生黄色选中、取消、隐藏和恢复可用。
- 关系覆层深度控制器保持 `ready`。
- 颜色面板、自定义高亮与恢复 `#FFD400` 可用。
- 控制台 `error=0`、`warn=0`，无持续渲染错误。

## 7. VIEW-HOME-HANDOFF-1：提交与交接

1. 先提交纯计算器、测试和 Viewer 接线：
   - `feat(viewer): add stable full-model home view`
2. 真实验收通过后新增验收记录并单独提交：
   - `docs: record default viewer home view acceptance`
3. 每次只精确暂存本计划列出的文件；共享工作树中其他修改保持原样。
4. 不推送、不合入 main、不发布。
5. 交接分别报告：
   - 代码候选提交；
   - 自动化结果；
   - 桌面与手机竖屏真实验收；
   - main 集成和正式发布仍需独立批准。
