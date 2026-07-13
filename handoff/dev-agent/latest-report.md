# BIM-LW1B-F1 Worker 生命周期收口开发报告

更新时间：2026-07-13

## 1. 本轮目标与结论

本报告保留 `BIM-LW1B` 原实现事实，并覆盖记录主 agent 审计后的
`BIM-LW1B-F1 Worker 生命周期收口`。本次返工只处理三项 P1：

1. 后端中断时收束 Blender 进程树。
2. 过期 lease 恢复时关闭旧 `RUNNING attempt`。
3. 增加最小外部引用防线。

原 `BIM-LW1B` 后台隔离转换链路为：

`对象化源文件 -> QUICK_3D 人工确认 -> QUEUED -> lease worker -> Blender -> GLB + PNG -> derivative/artifact -> 短时 ticket -> 复用 LW1A Three.js Viewer`

固定 CC0 隔离样本已真实通过 Blender 5.1.2 转换。HTTP 创建任务在转换结束前返回 `QUEUED`，没有同步等待 Blender。当前仍是固定样本验证，不代表真实项目全量推广或生产 rollout。

F1 专项脚本为 `PASS=24 FAIL=0`。本报告只说明开发返工及自测完成，是否进入正式测试或收口仍由主 agent 决定。

## 2. 读取与复用的关键基线

- `handoff/main-agent/bim-lw1b-blender-worker-plan.md`
- `handoff/main-agent/bim-lw1-native-gltf-blender-split-plan.md`
- `handoff/main-agent/bim-lw-multi-engine-task-graph.md`
- `handoff/main-agent/bim-lw1a-native-preview-closure.md`
- LW1A conversion job、attempt、artifact ticket 和 Three.js Viewer
- 葛兰岱尔 legacy 路线保持不变

## 3. 后端实现

- 新增安全配置 `bim.blender.*`，默认关闭；只有 enabled、可执行文件有效且版本探测通过时，BLENDER 才返回 `AVAILABLE`。
- 本机运行时已安全注入 Blender 5.1.2，API、前端、日志和本报告均未输出可执行文件路径。
- 新增隔离 worker，默认并发 1，使用原子 claim + lease；过期 lease 可恢复。
- 使用 `ProcessBuilder` 结构化参数调用 Blender，不拼 shell 命令，不把文件名带入命令字符串。
- 输入只通过 `StorageService` 读取当前 active object version，不扫描 NAS 或 MinIO 底层目录。
- 输出使用不含业务路径和文件名的 opaque key 写入对象存储。
- Blender 脚本支持 OBJ / FBX / STL，执行居中、尺度归一、可配置面数压缩、GLB 2.0 导出和 PNG 缩略图渲染。
- 增加 `--python-exit-code`，Python 脚本错误不会再被 Blender 的退出码 0 掩盖。
- 单个失败任务进入 `FAILED`，不阻塞下一任务；超时会终止子进程并记录脱敏错误。
- 超时、线程中断和应用关闭均会先温和终止 Blender 及其后代进程，有限等待后强制终止；日志 drain 线程也会限时收束。
- Worker 停止时执行 `shutdownNow()` 并等待运行任务完成清理；中断任务先写入脱敏 `BLENDER_WORKER_INTERRUPTED`，再恢复线程 interrupt flag。
- Blender 子进程的工作目录、`HOME`、`TMPDIR`、`TMP`、`TEMP` 均限制在单任务临时目录；环境变量使用最小白名单。
- Blender 启动增加 `--disable-autoexec`；FBX 导入关闭 image search。
- OBJ 在 Blender 启动前检查并拒绝 `mtllib` 等外部依赖指令，返回 `BLENDER_EXTERNAL_DEPENDENCY_UNSUPPORTED`。
- 原子 claim 成功后，旧 `RUNNING attempt` 会标记为 `FAILED / BLENDER_WORKER_LEASE_EXPIRED` 并填写完成时间；新 attempt 使用递增序号。
- 新增人工确认重试接口：`POST /api/visualization-adapter/projects/{projectId}/conversion-jobs/{jobId}:retry`。
- 复用 LW1A ticket。BLENDER 的转换产物绑定 job、attempt、source object version 和独立 output storage object；旧 source version 的产物/ticket 不能冒充当前版本。
- 修复并发输家事务快照看不到赢家 artifact 的问题，使用锁定产物列表读取保持 LW1A 并发幂等响应完整。

## 4. 数据库迁移

新增且只新增：

- `V44__bim_lw1b_blender_worker.sql`

迁移为 conversion job 增加 source extension、attempt 计数、最大次数、available time 和 lease 字段；为 attempt、derivative、artifact 增加输出对象及 attempt 追溯字段。

验证结果：

- 当前数据库：V44 成功。
- 临时干净数据库：V1 至 V44 启动迁移成功。
- 未修改 V43 或更早 Flyway migration。
- F1 没有新增迁移，也没有修改 V44、V43 或任何旧迁移。

## 5. 前端实现

- 文件管理器识别 OBJ / FBX / STL 的 BLENDER QUICK_3D 路线。
- 仅当 BLENDER capability 为 `AVAILABLE` 且当前账号有模型管理权限时显示“生成快速预览”。
- 状态覆盖：可生成、已排队、转换中、可用、失败、人工重试。
- 排队和运行状态只支持手动刷新，没有高频轮询。
- READY 后复用原 `native-model-preview` Viewer，不创建 Blender 专用 Viewer。
- Viewer 显示 `QUICK_3D · BLENDER` 和“快速预览 / 低精度”，明确不提供构件属性、构件树或 BIM 审查结论。
- PNG 缩略图通过短时 ticket 展示；缩略图不可用时回退到普通模型状态，不影响文件表。
- 右键“准备预览产物”与双击打开均进入同一 Blender 状态链路。

## 6. 真实转换证据

最近一次隔离样本结果：

| 格式 | 状态 | 耗时 | GLB | PNG |
| --- | --- | ---: | ---: | ---: |
| OBJ | READY | 1941 ms | 940 bytes | 139935 bytes |
| STL | READY | 1404 ms | 1104 bytes | 143491 bytes |
| FBX | READY | 1549 ms | 1732 bytes | 151739 bytes |

验证确认：

- 三种格式均先返回 `QUEUED`，创建接口耗时约 0.04 秒。
- 输出 GLB 通过 magic/version/declared length 校验。
- PNG 签名和宽高可解码，非空文件。
- Three.js Viewer canvas 非空白，页面显示 BLENDER provider 标识。
- job / attempt / derivative / artifact 可追溯至同一 source object version。

## 7. 失败、重试与恢复

- 无效 OBJ：`BLENDER_FORMAT_INVALID`，后续有效任务继续完成。
- 超大输入：`BLENDER_INPUT_TOO_LARGE`。
- 独立后端真实 1 秒超时：`BLENDER_TIMEOUT`，子进程终止，响应未包含命令、本机路径或原始日志。
- 人工重试：第一次超大失败后恢复测试元数据并重试，attempt 从 1 增至 2，最终 READY；active GLB 与 thumbnail 各保持一个。
- 过期 lease：人为构造已有 attempt 1 为 `RUNNING` 的过期任务；恢复后 attempt 1 为 `FAILED / BLENDER_WORKER_LEASE_EXPIRED`，新 attempt 2 为 `READY`，最终 `RUNNING attempt=0`。
- 应用关闭：独立后端在真实 Blender 仍运行时接收停止信号；wrapper 与 Blender 子进程均退出，任务临时目录清理，任务记录为 `FAILED / BLENDER_WORKER_INTERRUPTED`。
- 专项 trap 会按夹具记录的 PID 再做一次精准清理；最终进程扫描中隔离测试 wrapper / Blender 残留为 0。
- 中断恢复：独立后端重启后人工重试，中断任务恢复为 `READY`，未遗留 `RUNNING attempt`。
- 外部引用：恶意 OBJ 引用隔离目录外的标记文件时，在 Blender 启动前返回 `BLENDER_EXTERNAL_DEPENDENCY_UNSUPPORTED`；标记文件 checksum 不变，路径未进入响应。
- 成功、失败、超时后的 `job-*` 临时目录均已清理。

## 8. 安全与范围边界

- 未移动、删除、重命名或覆盖真实 NAS / MinIO 源文件。
- 源对象 version、size、checksum 在转换前后保持一致。
- API/前端未返回 NAS 路径、bucket、object key、storage URI、Blender 路径、临时目录、原始子进程日志、token、secret、SQL 或 raw row。
- 未新增 IFC / RVT / NWD / NWC 转换。
- 未新增构件属性、空间树、爆炸、BIM 审查、parser、indexing 或 Hermes 能力。
- 未修改葛兰岱尔 READY 产物与 legacy 主链路。
- 未修改 `docs/**`。
- F1 未修改前端业务交互，也未修改对象化队列。
- 当前真实项目台账没有 OBJ / FBX / STL，因此本轮只以许可边界清晰的固定 CC0 样本验收。
- 当前只是主机进程级隔离的最小防线；真实项目推广前仍需进一步容器/进程级沙箱加固。

## 9. 修改文件

后端与迁移：

- `backend/delivery-app/src/main/resources/db/migration/V44__bim_lw1b_blender_worker.sql`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageService.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/controller/VisualizationAdapterController.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/BlenderConversionExecutor.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/BlenderConversionWorker.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/BlenderProperties.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/BlenderProviderService.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/BlenderWorkerException.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/NativePreviewApplicationService.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/NativePreviewDtos.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/NativePreviewRepository.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/PreviewOptionAvailability.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/PreviewOrchestrationService.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/ProviderCapabilityRegistry.java`
- `backend/delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/orchestration/ProviderImplementationState.java`
- `backend/delivery-visualization-adapter/src/main/resources/blender/convert_model.py`

前端与脚本：

- `frontend/src/modules/data-steward/components/AssetProjectFileBrowser.vue`
- `frontend/src/modules/visualization/api/visualization.ts`
- `frontend/src/modules/visualization/components/NativeGltfViewerCanvas.vue`
- `frontend/src/modules/visualization/pages/NativeModelPreviewPage.vue`
- `scripts/dev/check-bim-lw1b-blender-worker.sh`
- `scripts/dev/check-bim-lw0-multi-provider-contract.sh`
- `handoff/dev-agent/latest-report.md`

F1 实际修改集中在：

- `BlenderConversionExecutor.java`
- `BlenderConversionWorker.java`
- `NativePreviewRepository.java`
- `convert_model.py`
- `check-bim-lw1b-blender-worker.sh`
- `handoff/dev-agent/latest-report.md`

## 10. 自测结果

- 后端构建：PASS。
- 前端构建：PASS。
- 健康检查：PASS，`status=UP`。
- `check-bim-lw1b-blender-worker.sh`：PASS=24 FAIL=0。
- `check-bim-lw1a-native-gltf-preview.sh`：PASS=25 FAIL=0。
- `check-bim-lw0-multi-provider-contract.sh`：PASS=9 FAIL=0。
- `check-8b-gd1-glandar-adapter-skeleton.sh`：PASS=14 FAIL=0。
- `check-m3g8-object-first-read-fallback.sh`：PASS=7 FAIL=0。
- `check-phase2-batch4-file-access.sh http://127.0.0.1:8080 admin 123456 503 506`：PASS=18 FAIL=0。
- 浏览器短验：文件管理页正常渲染，无控制台错误；固定样本 Viewer 非空白。
- `git diff --check`：PASS。

## 11. 运行状态与未完成项

- 后端继续运行在 `127.0.0.1:8080`，已注入本机 Blender 运行配置。
- 前端继续运行在 `127.0.0.1:5173`。
- 未做真实项目全量推广、生产部署、自动批处理或构件级 BIM 能力。
- 转换质量只承诺低精度几何预览；复杂材质、贴图、超大场景和真实业务样本仍需后续专项验证。
- 专项脚本的独立后端已改为默认使用当前 Maven 构建产物，避免再次误测 `tmp/run-logs` 中的旧运行副本。
- 无关未跟踪 Hermes 交接文档未修改、未纳入本批。
