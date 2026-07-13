# BIM-LW1B Blender 隔离转换 Worker 验收报告

日期：2026-07-13

## 1. 测试结论

**通过。** BIM-LW1B 在固定 CC0 隔离样本范围内完成 OBJ / FBX / STL 真实 Blender 转换闭环，F1 生命周期与安全门禁通过，LW1A、LW0、葛兰岱尔、对象优先读取和文件访问链路无回归。

- P0：0
- P1：0
- P2：2 个已知非阻塞边界
  - 前端构建仍有既有 Vite / Three.js chunk size warning。
  - 当前真实项目台账没有 OBJ / FBX / STL 授权样本，本轮结论仅覆盖固定 CC0 样本，不代表真实项目全量推广或生产 rollout。

**建议主 agent 收口 BIM-LW1B。** 不能据此宣称 Open IFC、Revit Bridge、IFC / RVT 新转换或真实项目全量推广已经可用。

## 2. 构建与运行

| 检查项 | 结果 |
| --- | --- |
| `./backend/mvnw -f backend/pom.xml -pl delivery-app -am -DskipTests package` | PASS，8 个 Maven 模块均 SUCCESS |
| `corepack pnpm --dir frontend build` | PASS，保留既有 chunk warning |
| `curl -fsS http://127.0.0.1:8080/actuator/health` | PASS，`{"status":"UP"}` |
| `git diff --check` | PASS |
| `git diff --cached --check` | PASS |

## 3. BIM-LW1B 专项结果

执行：

```bash
BIM_BLENDER_EXECUTABLE='/Applications/Blender.app/Contents/MacOS/Blender' \
  bash scripts/dev/check-bim-lw1b-blender-worker.sh
```

结果：`PASS=24 FAIL=0`。

### 三种格式真实转换

| 格式 | HTTP 创建 | 终态 | 产物验证 |
| --- | --- | --- | --- |
| OBJ | 约 0.039 秒返回 `QUEUED` | `READY` | 有效 GLB 2.0 + 可解码非空 PNG |
| STL | 约 0.048 秒返回 `QUEUED` | `READY` | 有效 GLB 2.0 + 可解码非空 PNG |
| FBX | 约 0.065 秒返回 `QUEUED` | `READY` | 有效 GLB 2.0 + 可解码非空 PNG |

创建请求均在 Blender 完成前快速返回，确认转换不在 HTTP 请求线程内同步执行。

### Worker、lease、重试与清理

- 默认未启用时 capability 为 `NOT_CONFIGURED`，不创建假 `READY`。
- 配置后 capability 为 `AVAILABLE`，响应未暴露 Blender 可执行路径或本机配置。
- 无效模型进入脱敏 `FAILED`，不阻塞后续任务。
- 真实 1 秒超时返回 `BLENDER_TIMEOUT`，Blender 子进程被终止。
- 构造旧 `RUNNING attempt + 过期 lease` 后，旧 attempt 收束为 `FAILED / BLENDER_WORKER_LEASE_EXPIRED`，新 attempt 继续并进入 `READY`，终态 `RUNNING attempt=0`。
- 人工重试新增 attempt，active GLB / thumbnail 各保持 1 个，没有重复 active artifact。
- 独立后端在 Blender 运行中停止后，wrapper 与 Blender 子进程树均退出；任务记录为 `BLENDER_WORKER_INTERRUPTED`。
- 后端重启后任务可受控重试为 `READY`，没有遗留 `RUNNING attempt`。
- 成功、失败、超时和中断后的 `job-*` 临时目录均已清理。
- 测试结束后：可见 `BIM-LW1B-*` 项目 0、BLENDER `RUNNING` job 0、`RUNNING` attempt 0、临时 job 目录 0、隔离测试 Blender 进程 0。

### 安全隔离与源对象

- 静态确认使用 `ProcessBuilder` 参数数组，不拼接 shell 命令。
- Blender 带 `--disable-autoexec`。
- 子进程环境先清空，仅保留最小白名单；`HOME`、`TMPDIR`、`TMP`、`TEMP` 和工作目录均在单任务目录。
- 恶意 OBJ 的 `mtllib` 外部引用在 Blender 启动前被拒绝；目录外标记文件 checksum 不变，路径未泄露。
- 额外构造带绝对路径外部纹理的 FBX，并将外部纹理替换为 FIFO 探针：`FBX_EXTERNAL_READ=NO`，转换返回 0 且生成 GLB，证明本轮导入配置没有读取隔离目录外纹理。
- 转换前后源对象版本、size 和 checksum 一致；隔离 NAS 根目录没有新增、移动、删除或覆盖模型文件。
- job、attempt、derivative、artifact 均可追溯到同一 source object version。

## 4. Viewer 与前端轻验

- LW1A Three.js Viewer 已由专项 Playwright 实测真实非空白加载 Blender `QUICK_3D` 产物。
- 页面明确显示 `QUICK_3D · BLENDER`。
- GLB 与缩略图均通过短时受控 ticket 读取；PNG 可解码且非空。
- 旋转、缩放、重置、全屏和移动触控由 LW1A Viewer 回归覆盖并通过。
- 葛兰岱尔使用现有 READY 任务做只读短回归：project 503、job 27、file 1243，浏览器进入 `data-viewer-ready=true`，主视角和全屏按钮可用；未创建新葛兰岱尔转换任务。

## 5. 数据库与 Git 范围

- 当前库 `flyway_schema_history`：V44 `success=1`，7 个新增 job 字段存在。
- BIM-LW1B 专项在临时干净库完成 V1-V44 迁移并通过默认关闭验证。
- V43 及更早迁移无 diff；本批只追加 V44。
- BIM-LW1B 新增 Java、Python、V44 和专项脚本均为 Git 已暂存 `A`，相关修改文件为 `M`，无运行期 `??`。
- staged 范围未包含 `docs/**`、Hermes、OpenSearch、Qdrant、parser/indexing、IFC/RVT 新转换。
- 当前未暂存的主 agent 计划/状态文档及两个无关未跟踪 handoff 文档不属于本批运行交付，未纳入结论。

## 6. 历史回归

| 脚本 | 结果 |
| --- | --- |
| `check-bim-lw1a-native-gltf-preview.sh` | PASS=25 FAIL=0 |
| `check-bim-lw0-multi-provider-contract.sh` | PASS=9 FAIL=0 |
| `check-8b-gd1-glandar-adapter-skeleton.sh` | PASS=14 FAIL=0，job 数 36 -> 36 |
| `check-m3g8-object-first-read-fallback.sh` | PASS=7 FAIL=0 |
| `check-phase2-batch4-file-access.sh ... 503 506` | PASS=18 FAIL=0 |

## 7. 禁出字段与范围边界

- capability、任务失败、ticket、Viewer 和回归响应未发现 `/Volumes`、`smb://`、`nas://`、`storage_path`、`storage_uri`、bucket、object key、原始命令、Blender 路径、token、secret、password、SQL 或 raw row 泄露。
- 未触碰真实业务 NAS 原文件，未启用 Hermes、语义索引、parser、正文读取、IFC / RVT / NWD / NWC 新转换。
- 本轮证明的是 Blender 固定样本隔离转换能力，不是 Blender 生产沙箱或真实项目推广验收。

## 8. 收口建议

**建议主 agent 判定 BIM-LW1B 收口。** 当前无 P0 / P1；P2 仅为既有构建 warning 和“尚无真实项目授权样本”的范围限制。
