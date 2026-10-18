# IFC Viewer 原生选中材质与覆层深度优先实施计划

## 1. 实施目标

依据已确认规格：

- 用 Fragments 原生材质状态替代会引用动态顶点缓冲的独立高亮 Mesh。
- 从同一轻量化产物集的 `component-index.json` 与 `relations.json` 建立关系确认的覆层优先规则。
- 不修改 IFC、`model.frag`、Worker 转换结果、DataHub、MinIO 或正式环境。
- 在真实 `127.0.0.1:15443` 样本通过连续选择和覆层/主体显示验收后，只提交 Viewer 候选。

工作目录：

`/private/tmp/zhuoyu-bim-lw-viewer-main-integration-20260810`

共享工作树同时存在 Windows Worker、网关和迁移修改。每次提交只暂存本计划列出的 Viewer 文件；禁止 `git add -A`。

## 2. 依赖与顺序

```text
VIEW-RELATION-1
      ↓
VIEW-LAYER-1 ─────┐
                  ├→ VIEW-RUNTIME-1 → VIEW-AUTO-1 → VIEW-REAL-1 → VIEW-HANDOFF-1
VIEW-SELECT-1 ────┤
                  │
VIEW-RENDER-1 ────┘
```

每个实现任务遵循严格的 Red → Green → Refactor：一次只增加一条失败测试，确认失败原因正确后才增加最小实现。

## 3. VIEW-RELATION-1：关系索引

### 文件

- 新增 `workers/bim-fragments-worker/viewer-preview/src/viewer-relations.mjs`
- 新增 `workers/bim-fragments-worker/viewer-preview/src/viewer-relations.node-test.mjs`
- 修改 `workers/bim-fragments-worker/package.json`

### 红绿步骤

1. 红：`bim-lw-relations/1` 中 `IfcCovering → 主体` 的双向关系尚不能形成稳定集合。
2. 绿：输出 `prioritizedCoveringIds`、`coveredByCovering` 和诊断列表。
3. 红：未知 schema、非法 ID、当前模型不存在的 ID、关系方向不一致会被错误接受。
4. 绿：逐项拒绝无效记录，保留其他有效关系。
5. 红：仅有包围盒相似但没有 IFC 关系的构件会被误判。
6. 绿：只有 `component-index` 类型为 `IfcCovering` 且同时存在 `DECOMPOSES / IS_DECOMPOSED_BY` 的配对可进入优先集合。

### 验收

- 关系文件缺失或损坏时返回安全空索引，不阻断模型加载。
- 不暴露或解析 MinIO key、NAS 路径和数据库 ID。

## 4. VIEW-SELECT-1：原生选中控制器

### 文件

- 新增 `workers/bim-fragments-worker/viewer-preview/src/native-selection-controller.mjs`
- 新增 `workers/bim-fragments-worker/viewer-preview/src/native-selection-controller.node-test.mjs`
- 删除 `workers/bim-fragments-worker/viewer-preview/src/selection-overlay.mjs`
- 删除 `workers/bim-fragments-worker/viewer-preview/src/selection-overlay.node-test.mjs`

### 红绿步骤

1. 红：选择构件仍创建或保留 `THREE.Mesh`/动态 `BufferAttribute`。
2. 绿：只调用 Fragments 原生 `model.setColor(localIds, color)`。
3. 红：从构件 A 快速切换到 B 时，A 的迟到操作可能覆盖 B。
4. 绿：使用单一串行队列与版本号，只有最新目标可成为当前选择。
5. 红：取消选择只恢复一个 picked local ID。
6. 绿：按完整语义 `localIds[]` 分组恢复每个构件的当前分类色。
7. 红：同一次选择执行多次 `fragments.update(true)`。
8. 绿：一次选择、切换或取消最多进行一次必要更新。
9. 红：原生调用失败会丢失上一个稳定选择。
10. 绿：失败保持上一稳定状态并返回可显示错误，不制造渲染循环错误。

### 约束

- 默认和自定义高亮色继续读取现有 `viewerStyle.selectionColor`。
- 覆层选中/取消后必须通知覆层控制器重新确认材质参数，防止原生材质更新丢失深度策略。

## 5. VIEW-LAYER-1：关系驱动的覆层深度优先

### 文件

- 新增 `workers/bim-fragments-worker/viewer-preview/src/covering-depth-priority.mjs`
- 新增 `workers/bim-fragments-worker/viewer-preview/src/covering-depth-priority.node-test.mjs`

### 实现边界

- 对 `prioritizedCoveringIds` 使用 Fragments 原生 `model.highlight` 建立带固定 `customId` 的覆层材质定义。
- 材质保持不透明、`depthTest=true`、`depthWrite=true` 和单面渲染。
- 当前分片生成后，只对 `customId` 精确匹配的材质设置：
  - `polygonOffset=true`
  - `polygonOffsetFactor=-2`
  - `polygonOffsetUnits=-2`
- 不保存几何、索引、Mesh 或旧分片引用；每次只扫描当前 tile 的当前材质。

### 红绿步骤

1. 红：普通墙、风管或无关系的 `IfcCovering` 被统一偏移。
2. 绿：仅关系索引确认的覆层获得专用材质。
3. 红：新 tile 或更新 tile 使用新材质后失去深度策略。
4. 绿：在 `onItemSet`、`onItemUpdated` 和 `onViewUpdated` 后幂等扫描当前材质；扫描不触发新的 Fragments 更新。
5. 红：选中、取消或修改覆层颜色后 `customId`/深度参数丢失。
6. 绿：重新声明覆层材质并只提交一次必要更新。
7. 红：`dispose()` 后仍保留事件监听器。
8. 绿：精确注销所有监听，不处理已释放模型。

### 安全降级

- 关系索引为空时不创建专用材质。
- Fragments 拒绝材质定义时继续使用分类色，并在页面诊断中标记 `fallback`。

## 6. VIEW-RENDER-1：渲染错误风暴保护

### 文件

- 新增 `workers/bim-fragments-worker/viewer-preview/src/viewer-render-loop.mjs`
- 新增 `workers/bim-fragments-worker/viewer-preview/src/viewer-render-loop.node-test.mjs`

### 红绿步骤

1. 红：一次 `renderer.render()` 异常仍会在后续帧重复抛错。
2. 绿：首个异常后停止调度，只通知一次错误状态。
3. 红：空闲页面永久占用连续 `requestAnimationFrame`。
4. 绿：改成按需调度；控制器阻尼、模型更新、窗口变化和用户操作期间继续渲染，稳定后停止。
5. 红：恢复操作不能重新启动已经暂停的渲染器。
6. 绿：重置视角或“恢复全部”可显式重新启动一次；若底层错误仍存在则再次安全停止。

## 7. VIEW-RUNTIME-1：Viewer 接线

### 文件

- 修改 `workers/bim-fragments-worker/viewer-preview/src/main.js`
- 修改 `workers/bim-fragments-worker/viewer-preview/src/viewer-ui.node-test.mjs`
- 修改 `workers/bim-fragments-worker/README.md`
- 修改 `workers/bim-fragments-worker/package.json`

### 步骤

1. 与 `component-index.json` 并行、非阻塞读取 `/assets/relations.json`。
2. 建立语义构件索引和关系索引，并把诊断写入只读页面 dataset。
3. 分类着色时将关系确认的覆层交给覆层控制器，其他构件继续使用现有分类色。
4. 用原生选中控制器替换 `SelectionOverlayController`。
5. 删除爆炸逻辑中只为旧 overlay 添加的特殊分支。
6. 颜色修改、隐藏、恢复和取消选择统一走新控制器。
7. 接入按需渲染循环和单次错误提示。
8. 增加最多 100 个选择耗时样本，并暴露 `selectionP50Ms`、`selectionP95Ms` 和 `selectionSampleCount` 诊断值，不包含人员或文件敏感信息。

## 8. VIEW-AUTO-1：完整自动化门禁

### 命令

```bash
cd /private/tmp/zhuoyu-bim-lw-viewer-main-integration-20260810/workers/bim-fragments-worker
pnpm viewer:test
pnpm typecheck
pnpm build
pnpm exec vite build viewer-preview
```

### 必须成立

- 所有测试通过。
- 生产构建中不存在 `SelectionOverlayController`、`getItemDrawChunks` 或 `zhuoyuSelectionOverlay`。
- 新代码不存在候选目录绝对路径、凭据、MinIO key 或 NAS 路径。
- Vite 大包告警可以记录但不能掩盖构建失败。

## 9. VIEW-REAL-1：真实 Viewer 验收

### 资产

- 继续使用当前真实 `model.frag`。
- 本地只读挂载同一产物集的 `component-index.json` 和 `relations.json`；挂载文件保持 git ignored。
- 不重新转换模型，不上传正式 MinIO。

### 验收步骤

1. 重新打开 `http://127.0.0.1:15443/`，确认 5,667 个构件与关系诊断。
2. 连续选择/取消至少 100 次，记录 P50/P95。
3. 旋转、平移和缩放期间持续选择构件。
4. 重点检查 38052/4878、39568/7953、68994/55750 三组覆层与主体。
5. 修改高亮色后恢复默认 `#FFD400`。
6. 修改覆层分类色，再选择、取消并旋转。
7. 隐藏覆层后确认内部主体仍存在；恢复全部后深度策略重新生效。
8. 检查构件级爆炸、重置视角和颜色面板。
9. 控制台错误为 0，页面不得出现渲染错误风暴。

### 通过门槛

- 100 次选择不冻结。
- P95 不超过 100ms。
- 三组关系样本不再出现持续分类色条纹闪烁。
- 覆层与主体仍可分别选择和隐藏。

## 10. VIEW-HANDOFF-1：提交与交接

1. `git diff --check` 和敏感信息扫描通过。
2. 精确暂存本计划列出的 Viewer 文件。
3. 建议提交顺序：
   - `fix(viewer): use native semantic selection material`
   - `fix(viewer): prioritize relation-backed covering depth`
   - `docs: record viewer overlap acceptance`
4. 不推送、不合入 main、不发布。
5. 交接中分别报告代码候选、真实 Viewer 验收和剩余 main/正式发布门禁。
