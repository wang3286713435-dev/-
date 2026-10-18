# IFC Viewer 语义高亮与深度冲突修复实施计划

## 1. 目标与基线

实现并真实验收 `2026-08-11-ifc-viewer-semantic-highlight-depth-conflict-design.md`：按 IFC 业务构件整体选择，用保留遮挡关系的独立黄色覆盖层消除黄蓝深度条纹，取消选择后不破坏分类色。

计划基线：

- 工作树：`/private/tmp/zhuoyu-bim-lw-viewer-main-integration-20260810`。
- 分支：`codex/bim-lw-viewer-main-integration-20260810`。
- 设计提交：`cf1b82f8`。
- 当前 Viewer：`workers/bim-fragments-worker/viewer-preview/`。
- 真实验收模型：DataHub 文件 18497 对应的隔离 IFC 轻量化包，5,667 个可拾取构件。
- 当前共享工作树存在 Windows Worker、V91 和网关脚本等其他未提交修改；本批禁止宽泛暂存，只能按精确文件路径提交 Viewer 变更。
- 本批不修改正式 `8080`、正式数据库、正式 MinIO、Windows Worker、远程网关或模型队列。

## 2. 预计文件范围

新增：

- `workers/bim-fragments-worker/viewer-preview/src/viewer-selection.mjs`
- `workers/bim-fragments-worker/viewer-preview/src/viewer-selection.node-test.mjs`
- `workers/bim-fragments-worker/viewer-preview/src/selection-overlay.mjs`
- `workers/bim-fragments-worker/viewer-preview/src/selection-overlay.node-test.mjs`

修改：

- `workers/bim-fragments-worker/viewer-preview/src/main.js`
- `workers/bim-fragments-worker/viewer-preview/src/viewer-ui.node-test.mjs`
- `workers/bim-fragments-worker/package.json`
- `workers/bim-fragments-worker/README.md`

本地真实验收时会把准确候选包的 `component-index.json` 放入被 Git 忽略的 `viewer-preview/public/assets/`；该文件不提交。

## 3. TDD 执行顺序

每项遵守 Red → Green → Refactor：先运行新增测试并记录预期失败，再写最小实现，再运行聚焦测试与完整 Viewer 测试。禁止先改生产代码后补测试。

### 阶段 A：语义构件索引

#### A1 失败测试

在 `viewer-selection.node-test.mjs` 建立以下失败用例：

1. 合法 `bim-lw-component-index/1` 生成 `localId → sourceStableId` 与 `sourceStableId → localId[]` 双向索引。
2. 同一稳定身份对应多个不同 `localId` 时，返回去重、稳定排序的完整几何集合。
3. 选择未知 `localId` 时降级为单 ID，并带 `LOCAL_ID_FALLBACK` 诊断。
4. 非整数 ID、空稳定身份、重复 ID 指向不同身份、未知 schema 和非几何 ID 被拒绝或忽略，不污染有效索引。
5. 当前 5,667 条一对一结构不扩大到相邻同类别构件。

运行：

```bash
cd workers/bim-fragments-worker
node --test viewer-preview/src/viewer-selection.node-test.mjs
```

#### A2 最小实现

在 `viewer-selection.mjs` 实现纯函数：

- `buildSemanticComponentIndex(rawIndex, geometryIds)`
- `resolveSemanticSelection(index, pickedLocalId)`
- `selectionLabel(selection, categoryIndex)`

模块不得依赖 DOM、网络、Three.js 或存储路径，便于 DataHub、Collab 和未来小程序 Viewer 共用相同选择语义。

#### A3 重构与全量回归

- 冻结只读 Map/数组边界，避免调用方修改缓存。
- 错误诊断只包含 schema、计数和本地几何 ID，不包含 object key 或存储信息。
- 运行新增测试和现有 `viewer-colors.node-test.mjs`。

### 阶段 B：独立覆盖层

#### B1 材质与资源失败测试

在 `selection-overlay.node-test.mjs` 使用最小 Three.js tile fixture 和 fake Fragments model，先覆盖：

1. 调用 `getItemDrawChunks(localIds)`，只为返回的 tile/index 区间建立 overlay group。
2. overlay 共享源 tile 的 position、normal 与 index BufferAttribute，不复制全模型缓冲。
3. 材质为当前高亮色，并固定：`depthTest=true`、`depthWrite=false`、`polygonOffset=true`。
4. 材质禁止 `depthTest=false`，避免穿墙。
5. overlay 挂到对应源 tile，并标记 `userData.zhuoyuSelectionOverlay=true`。
6. `clear()` 精确移除 overlay、清空 group 并释放自有 geometry/material；不得 dispose 共享 BufferAttribute。
7. 相同构件重复选择不重复建立资源；颜色变化只更新材质颜色。
8. 新选择准备失败时保留旧选择；新资源成功且请求仍最新时才原子替换。

#### B2 最小控制器

在 `selection-overlay.mjs` 实现 `SelectionOverlayController`：

- `select({ stableId, localIds, color, generation })`
- `setColor(color)`
- `clear()`
- `refreshLoadedTiles()`
- `dispose()`

每个 overlay 使用新的轻量 `THREE.BufferGeometry`，但复用源 tile 的 BufferAttribute；按 `getItemDrawChunks` 的 `position/size` 添加 group。黄色材质优先采用不受场景亮度削弱的 `MeshBasicMaterial`，初始固定 `polygonOffsetFactor=-1`、`polygonOffsetUnits=-1`，并设为 `source.renderOrder + 1`；仍保留正面渲染和真实深度遮挡。只有真实验收能证明偏移不足或过大时才允许调整，并必须重新执行无穿墙验收。

#### B3 tile 生命周期与降级

先补失败测试，再实现：

- 监听 `model.tiles.onItemSet` 与 `onBeforeDelete`，新 tile 到达时补建当前选择 overlay，源 tile 删除前先移除对应 overlay。
- `model.onViewUpdated` 仅作聚合复核，不在每帧无条件重建。
- 无法取得 tile 或 draw chunk 时返回 `OUTLINE_FALLBACK`；fallback 只绘制所选片段的黄色 wireframe/轮廓，仍保留 `depthTest=true`。
- 模型卸载后所有监听和资源均释放。

### 阶段 C：Viewer 运行时接线

#### C1 组件索引读取

在 `viewer-ui.node-test.mjs` 先增加失败合同：

- Viewer 请求 `/assets/component-index.json`。
- 索引异常不阻止 `model.frag` 加载。
- 页面暴露非敏感诊断：`semanticSelection=ready|fallback` 和映射数量。

随后修改 `main.js`：

1. 并行读取 `model.frag` 与 `component-index.json`，但几何包是唯一阻断加载的必需响应。
2. 模型建立后用 `getItemsIdsWithGeometry()` 校验构件索引。
3. 创建 `SelectionOverlayController`，不再用选中黄色覆盖分类色。

#### C2 选择状态替换

先用源码合同与纯控制器测试锁定，再改运行时：

- 把单个 `selectedId` 替换为 `{ stableId, localIds, pickedLocalId, mode }`。
- `applySelectionResult` 解析完整业务构件并调用 overlay controller。
- 同一业务构件的不同片段重复点击不重建高亮。
- 选择状态文字继续显示拾取 ID 与类别，并在身份降级时显示用户可读提示。
- 最新拾取代次继续保护 raycast、身份解析和 overlay 创建三个异步阶段。

#### C3 既有动作适配

补失败测试后逐项修改：

- “隐藏选中”对完整 `localIds[]` 调用 `setVisible(false)`，并清除 overlay。
- “恢复全部”清除 overlay 后恢复可见性，不重写分类色。
- 修改选中高亮色只调用 overlay `setColor`。
- 修改类别色和恢复默认色只更新基础分类色，不再重画黄色选择。
- 点击空白只清除 overlay。
- `captureTileTransforms` 与爆炸动画跳过 `zhuoyuSelectionOverlay` 子节点；overlay 作为源 tile 子节点自动跟随位移。

### 阶段 D：并发、性能与退化回归

新增并跑通以下测试：

1. 快速点击 A、B，A 的迟到 draw chunks 不覆盖 B。
2. 选择过程中切换颜色，最终 overlay 使用最新颜色。
3. 源 tile 卸载/重载后只存在一份当前构件 overlay。
4. 爆炸动画不重复位移 overlay。
5. 隐藏、恢复、清空、重载模型组合执行没有孤立资源。
6. 构件索引 5,667 条时只在启动建立一次双向 Map；每次点击不遍历全量索引。
7. overlay 失败后旋转、平移、缩放和下一次选择仍可使用。

更新 `package.json` 的 `viewer:test`，明确包含所有四个 Viewer 测试文件。

## 4. 本地构建门禁

在 `workers/bim-fragments-worker` 执行：

```bash
pnpm viewer:test
pnpm typecheck
pnpm build
pnpm exec vite build viewer-preview
```

并检查：

- 新模块进入 Vite 生产产物。
- 生产产物不包含绝对本机路径、MinIO object key、NAS 路径、临时凭据或真实证书。
- `git diff --check` 通过。
- Viewer 之外的 Windows Worker、V91、网关与正式配置差异保持原样，不被暂存。

## 5. 真实 IFC 验收

### E1 准备准确资产

1. 核对本地 `model.frag` 与对应候选包的 checksum/大小。
2. 从同一候选包挂载 `component-index.json`；禁止把另一个模型的索引与当前几何混用。
3. 保持资产位于被忽略的 `viewer-preview/public/assets/`，不提交真实模型。
4. 重新启动或热更新本地 `127.0.0.1:15443` Viewer，不修改正式 Viewer。

### E2 浏览器验收

在截图对应构件上完成并记录：

1. 点击后完整构件稳定显示默认 `#FFD400`。
2. 连续旋转、平移和缩放，原黄蓝高频条纹不再出现。
3. 将构件转到其他实体后方，黄色不穿墙。
4. 点击空白和切换构件后，旧构件恢复当前分类色。
5. 自定义高亮色、恢复黄色、隐藏、恢复全部与线性爆炸均正确。
6. 快速连续点击至少十次，最终只保留最后一个构件高亮。
7. 控制台没有新增错误；诊断模式为 `FACE_OVERLAY`，若退化必须明确记录 `OUTLINE_FALLBACK` 及原因。

保留验收截图和非敏感性能数据：首次索引耗时、P50/P95 选择耗时、overlay 数量与当前模式。不得将本地隔离验收表述为正式平台已发布。

## 6. 提交与回滚点

建议拆为三个窄提交：

1. `test/feat: add semantic IFC selection index`
2. `test/feat: add depth-safe Viewer selection overlay`
3. `feat: wire semantic highlight into IFC Viewer`

每次只暂存上述 Viewer 文件和对应 README；禁止 `git add -A`。

运行时回滚只需恢复旧选择路径并移除 overlay 模块，不修改几何包或业务数据。正式集成前保持 Viewer 新入口、Worker、Retry 和批量入队开关不变。

## 7. 完成定义与后续门禁

- `CODE_GREEN`：新增与既有 Viewer 测试、类型检查和生产构建通过。
- `VIEWER_HIGHLIGHT_ACCEPTED`：当前真实 IFC 完成无条纹、无穿墙、无残色的浏览器验收。
- `READY_FOR_MAIN_INTEGRATION / NOT_INTEGRATED`：形成干净提交链和交接报告，尚未进入 main。
- main 集成、正式 Viewer 发布、Worker 开启和模型批量入队仍需沿用既有独立门禁；本计划完成不会自动改变这些状态。
