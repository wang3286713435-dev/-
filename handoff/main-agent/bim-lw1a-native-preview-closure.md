# BIM-LW1A 收口记录

收口日期：2026-07-13

产品提交：`0d4141c feat: add native GLB preview pipeline`

## 收口结论

`BIM-LW1A：通用任务台账与原生 GLB 预览` 通过测试 agent 正式验收，当前无 P0 / P1，予以收口。

## 已完成

- 通用 conversion job / attempt 台账，绑定文件、平台资产 UUID 和 active object version。
- 对象化 GLB 与自包含 GLTF 的 `NATIVE_GLTF -> QUICK_3D` 闭环。
- derivative / preview artifact 可追溯到任务和源对象版本。
- 受项目权限保护的短时 artifact Viewer ticket。
- 平台内 Three.js Viewer，支持旋转、缩放、重置、全屏与基础移动触控。
- GLB magic / version / declared length 头部验证。
- 数据库唯一键并发仲裁，相同请求只保留 `1 job / 1 attempt / 1 artifact`。
- ticket 与 job、artifact、file 和对象版本完整绑定，旧 ticket 不能读取新版本。

## 验收证据

- BIM-LW1A 专项：`PASS=25 FAIL=0`。
- BIM-LW0 回归：`PASS=9 FAIL=0`。
- 葛兰岱尔兼容回归：`PASS=14 FAIL=0`，任务数 `36 -> 36`。
- M3G-8 对象优先读取：`PASS=7 FAIL=0`。
- file-access：`PASS=18 FAIL=0`。
- V43 当前库与临时干净库迁移通过。
- Three.js Viewer 真实加载与 WebGL 非空画布检查通过。
- `git diff --check` 与 `git diff --cached --check` 通过。

## 非阻塞项

- 既有 Vite chunk size warning，Three.js 独立 chunk 约 725 KB。
- 隔离测试 MinIO 对象可能按唯一前缀保留，后续应由测试桶生命周期策略统一回收。

## 能力边界

本批只证明 GLB / 自包含 GLTF 的 `QUICK_3D` 预览可用。Blender、Open IFC / IfcOpenShell / web-ifc、Revit Bridge 以及 OBJ / FBX / STL 转换仍未实现。

## 下一步

`BIM-LW1B：Blender 隔离转换 Worker` 只是下一候选批次。未获用户批准前，不安装 Blender，不提交 OBJ / FBX / STL 转换任务。
