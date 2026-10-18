# BIM-LW1B Blender 隔离转换 Worker 计划

日期：2026-07-13

状态：已批准启动

代码基线：`main @ 9eb0c1e`

## 1. 目标

对已对象化的 OBJ / FBX / STL 文件，使用 Blender 在隔离后台任务中生成：

- 低精度 GLB，供平台现有 `QUICK_3D` Viewer 打开。
- 模型缩略图，用于列表和详情快速识别。

Blender 不负责构件属性、空间树或正式工程审查。

## 2. 实现方式

1. 延续 LW1A 的 conversion job / attempt / derivative / artifact，不创建平行台账。
2. HTTP 接口只创建排队任务，Blender 绝不在请求线程中运行。
3. worker 领取带 lease 的任务，从 StorageService 获取当前 active object version 的授权副本。
4. 每个任务使用独立临时目录；通过 ProcessBuilder 传参，不拼接 shell 命令。
5. 输出 GLB 和缩略图上传到 MinIO，写入 derivative / artifact，前端只获得业务 ID 和受控 ticket。
6. 成功、失败、超时和重试都写 attempt；失败任务不阻塞其他任务。
7. 无论成功失败都清理临时副本。

## 3. 配置与安全

- 默认关闭 Blender provider。
- 通过本机安全环境变量注入 `BIM_BLENDER_ENABLED=true` 和 `BIM_BLENDER_EXECUTABLE`。
- 当前本机可用 Blender 5.1.2；产品代码不得写死 `/Applications/...`。
- 限制单件大小、单件超时、并发数和重试次数，且均可配置。
- 子进程日志必须脱敏，不返回本地临时路径、对象 key 或原始存储信息。

## 4. 前端结果

- OBJ / FBX / STL 显示“生成快速预览”。
- 显示排队、转换中、可预览、失败和重试状态。
- 可预览后复用 LW1A Viewer，且显著标注“快速预览 / 低精度”。
- 缩略图仅用于辅助识别，加载失败不能阻塞文件列表。

## 5. 验收边界

- 当前真实项目台账中没有 OBJ / FBX / STL 样本。本批先用隔离的 CC0 固定样本验证三种格式。
- 未获得真实项目授权样本前，只能宣称“转换能力通过固定样本验证”，不宣称已完成全项目推广。
- 不触碰真实 NAS 文件，不读取工程正文，不开发 IFC / RVT 新转换。
