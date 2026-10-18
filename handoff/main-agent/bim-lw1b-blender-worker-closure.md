# BIM-LW1B Blender 隔离转换 Worker 收口记录

日期：2026-07-13

结论：`正式收口`

产品提交：`960c837 feat: add isolated Blender preview worker`

## 完成能力

- OBJ / FBX / STL 经异步 Blender worker 生成低精度 GLB 与 PNG 缩略图。
- 转换任务复用 LW1A job / attempt / artifact / ticket / Viewer，不建立平行系统。
- 默认关闭；只有安全注入 Blender 配置且健康检查通过时才显示可用。
- HTTP 创建任务快速返回 `QUEUED`，Blender 不在请求线程运行。
- 失败隔离、过期 lease 恢复、人工重试、active artifact 唯一和源对象版本追溯通过。
- 后端停止或线程中断时会终止 Blender 进程树并清理任务目录。
- OBJ 外部依赖被拒绝；FBX 关闭外部图片搜索；运行环境使用任务独立 HOME / TMPDIR。
- 产物继续写入对象存储并通过短时受控 ticket 访问。

## 验收证据

- BIM-LW1B 专项：`PASS=24 FAIL=0`。
- BIM-LW1A：`PASS=25 FAIL=0`。
- BIM-LW0：`PASS=9 FAIL=0`。
- Glandar legacy：`PASS=14 FAIL=0`，没有创建新厂商任务。
- M3G-8：`PASS=7 FAIL=0`。
- file-access：`PASS=18 FAIL=0`。
- 前后端构建、健康检查、V44 当前库/干净库和 Git 检查通过。
- 测试 agent 报告：`handoff/test-agent/latest-report.md`。

## 保留边界

- 当前真实项目台账没有授权 OBJ / FBX / STL 样本，本批使用固定 CC0 样本验收。
- 当前是主机进程级最小隔离，不是完整生产容器沙箱。
- Blender 产物只属于 `QUICK_3D / 低精度预览`，不提供构件身份、属性、空间树或正式审查结论。
- Open IFC、Revit Bridge、IFC / RVT 新转换仍未实现。

## 下一步

按已冻结路线进入 `M3Y-1：NAS 台账只读对账与来源状态`。M3Y 整体收口前，不启动 BIM-LW2。
