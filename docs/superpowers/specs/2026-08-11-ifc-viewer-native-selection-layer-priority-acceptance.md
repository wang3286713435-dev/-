# IFC Viewer 原生选中与覆层深度优先验收记录

## 1. 裁决

- 状态：`VIEWER_CANDIDATE_ACCEPTED / NOT_INTEGRATED / NOT_RELEASED`
- 日期：2026-08-11
- 样本：`CTXM-CD-ZJAZ-1#-MEP-11F.ifc`
- 本地入口：`http://127.0.0.1:15443/`
- 边界：只读取同一隔离产物集的 `model.frag`、`component-index.json` 和 `relations.json`；未写 DataHub、正式 MinIO、正式数据库或正式 Viewer。

## 2. 自动化证据

在 `workers/bim-fragments-worker` 执行：

```text
pnpm viewer:test                     PASS 35/35
pnpm typecheck                       PASS
pnpm build                           PASS
pnpm exec vite build viewer-preview PASS
```

生产包中已不存在 `SelectionOverlayController` 和
`zhuoyuSelectionOverlay`。Viewer 应用源码也不再调用
`getItemDrawChunks`；该字符串仍存在于固定版本
`@thatopen/fragments` 自身的 vendor bundle 中，因此不能把扫描整个 vendor
依赖是否含该 API 名称作为应用移除旧覆层的判断依据。

## 3. 真实模型与关系证据

页面运行诊断：

| 指标 | 结果 |
|---|---:|
| 可选构件 | 5,667 |
| 分类着色构件 | 5,667 |
| 语义诊断 | 0 |
| 关系确认的 `IfcCovering` | 1,349 |
| 关系诊断 | 0 |
| 覆层深度控制器 | `ready` |

同一 `relations.json` 已确认以下双向关系：

| 外层覆层 | 内部主体 | 关系 |
|---:|---:|---|
| 38052 | 4878 | `DECOMPOSES / IS_DECOMPOSED_BY` |
| 39568 | 7953 | `DECOMPOSES / IS_DECOMPOSED_BY` |
| 68994 | 55750 | `DECOMPOSES / IS_DECOMPOSED_BY` |

三组对象保留为独立构件；本批只调整关系确认覆层的 Viewer 材质深度参数，未删除、合并或改写几何。

## 4. 浏览器真实交互

使用当前真实 Fragments 几何包完成：

- 连续选择与取消 100 次，页面无冻结。
- 最终快速交替压力轮次的选择耗时：P50 `32ms`，P95 `46ms`，通过 `P95 <= 100ms` 门槛。
- 左键旋转、滚轮缩放后继续选择，Viewer 保持 `ready`。
- 单构件使用原生材质选中，状态为 `NATIVE_COLOR`。
- 隐藏选中、恢复全部均成功；恢复后分类色和覆层深度控制器仍为 `ready`。
- 自定义选中高亮色成功，恢复后为默认 `#FFD400`。
- 覆层分类色从默认色改为 `#FF8800` 后，关系优先和深度控制器仍为 `ready`；恢复后回到 `#A89983`。
- 浏览器控制台 `error=0`、`warn=0`，没有再次出现 `BufferAttribute.getX` 或 `computeBoundingSphere` 错误风暴。

## 5. 实现边界

- 选中不再创建或缓存独立 `THREE.Mesh`、`BufferGeometry` 或动态 `BufferAttribute`。
- 关系缺失或材质声明失败时安全降级为分类色，不阻断模型浏览。
- 渲染改为按需调度；首次渲染异常会停止该错误轮次并只报告一次，重置视角或恢复全部才显式重启。
- 本结果只允许交给 main 做干净集成评审；没有授权合入、发布、启动全平台 Worker 或批量生成正式 `READY`。
