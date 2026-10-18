# BIM-LW0 多引擎预览契约收口记录

收口日期：2026-07-11

产品提交：`37bd2ac`

## 结论

`BIM-LW0：引擎解耦与能力契约` 正式收口，当前无 P0 / P1。

本批完成：

- 建立五类 provider 的只读能力 Registry。
- 新增 provider capability API。
- 新增项目文件 preview-options API。
- RVT 新主路线固定为 `REVIT_BRIDGE -> OPEN_IFC`。
- 葛兰岱尔对外降为 `GLANDAR_LEGACY`，且 `defaultForNewJobs=false`。
- 新引擎统一保持 `PLANNED`，没有伪造可用状态。

## 验收证据

- BIM-LW0 专项：`PASS=9 FAIL=0`。
- 8B-GD1 双模式回归：`PASS=14 FAIL=0`。
- M3G-8：`PASS=7 FAIL=0`。
- file-access：`PASS=18 FAIL=0`。
- GLANDAR 环境任务数：`36 -> 36`。
- 测试 file resource / model integration 活跃残留：`0 / 0`。
- 后端构建、前端构建、健康检查和 Git 格式检查通过。

## F1 关闭项

旧 8B-GD1 脚本曾硬编码 `engineMode=MOCK`。修复后：

- MOCK 环境继续验证安全 skeleton。
- GLANDAR 环境只做 status、plan 和 OpenAPI 只读检查。
- GLANDAR 分支不调用 job create、job detail 或 viewer-ticket。
- 两个分支都验证 lightweight job 数量不变并清理测试元数据。

## 明确未完成

- Blender 未安装、未调用。
- Open IFC / IfcOpenShell / web-ifc 未安装、未调用。
- Revit Bridge 未开发。
- 通用 conversion job / attempt / artifact 尚未建立。
- 通用 GLB Viewer 和真实转换 worker 尚未实现。

因此当前只能对外说明“平台已建立多引擎接入与路由契约”，不能说明“平台已具备多引擎真实轻量化能力”。

## 下一候选

`BIM-LW1：原生 GLB 与 Blender 辅助预览`

LW1 必须重新生成独立 prompt、独立验收并形成独立提交，不得回写 LW0 范围。
