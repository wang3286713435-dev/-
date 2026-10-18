# BIM-LW2-G1 Main 集成交接

日期：2026-08-04
状态：`GO_FOR_INTEGRATION / NOT_RELEASED / WORKER_OFF`

## 1. 固定基线

- Main 基线：`bf56d8ad90453210bb93171a2613ddb82ce4a352`
- 集成分支：`codex/bim-lw2-g1-main-integration`
- Worker 候选依赖来源：`b04739926904f6860f143ab522c50f304c697965`
- 正式数据库当前为 `V81`；`MAIN-DIRECTORY` 已预留 `V82`，本批
  rollout admission 只使用追加的 `V83`。

本批未改写任何已有迁移，也没有操作正式 `8080`、MySQL、
MinIO、NAS 或对象化 Worker。

## 2. 本批完成的底座

1. 完整整合 BIM-LW V2 任务、attempt、8 个业务产物槽位、独立
   manifest、构件投影、READY CAS、previous 回退指针和 outbox 发布链。
2. 复用 DataHub 现有文件、revision、`data_file_revision_objects` 和
   `data_storage_objects`，没有建第二套模型或对象台账。
3. 完成受限容器运行时、exact source 物化、claim、lease heartbeat、
   超时恢复、幂等重试和 PUBLISHING 未知结果的权威对账。
4. `V83` 新增 provider-neutral rollout cohort、项目 allowlist、精确
   admission 和只追加 decision 台账。
5. PENDING claim 和 Retry 在同一锁顺序内复核 cohort、project、job、
   revision/object version、desired target 与 `rowVersion`；暂停、撤销、
   旧 fence 或跨项目任一情况均关闭失败。
6. Worker 和 Retry 配置默认均为 `false`；仅合入代码不会自动转换模型。

## 3. 验证结果

### 后端与迁移

- 完整 `./mvnw clean test`：`1988` 项，`1905` 实际执行，`83` 项外部
  环境条件跳过，`0 failures / 0 errors`。
- 统一 JAR 构建通过，SHA-256：
  `0aee47fa76becee8c5174d9abc950a1b5fef49a703f0e8ec1eb23fc921b4a474`。
- `V83` 迁移 SHA-256：
  `d316de0131079792ab14ebf29c3b2f1c3687425f84f066fef78e3ceb435297fb`。
- Rollout admission：`tests=6`，覆盖 fresh `V1 -> V83`、upgrade
  `V81 -> V83`、双 Worker 单赢家、旧 fence 拒绝、暂停竞态和 Retry 准入。
- V67-V70 持久化/发布门禁、对象读取端口和迁移回归均通过。

### 两份真实 IFC 隔离 E2E

- 源文件：已对象化的 file `18497` 和 `18498`，仅通过 exact object
  version 读取，不回退 NAS。
- 构件投影：`5667 + 5749 = 11416` 行。
- 发布结果：`2` 个隔离 READY 指针、`2` 个 artifact sets、`2` 条
  outbox，每套严格为 `8` 个业务槽位加 `1` 份 out-of-band manifest。
- 对象复核：`18` 个派生对象全部通过 checksum、size 和 Range 重读；
  源对象前后 full/Range 也保持可读。
- 图像：缩略图 `512x512`，预览图 `1600x900`。
- 幂等重放未新增对象；候选 MySQL/MinIO/临时源已全部清理。

### 两份真实 RVT 候选包与 Viewer

- Commercial 和 Residential 两套不可变包均通过独立验证：
  `BIM_VIEW / CANDIDATE_UNBOUND / artifactCount=8`。
- 几何覆盖：Commercial `644/644`，Residential `201/201`。
- 真浏览器证据通过旋转、右键平移、缩放、重置、拾取、隐藏、
  爆炸和资源释放；外部请求为 `0`。
- 这是已在 Windows/Revit 2020 工作站生成的候选证据复核，本批没有
  在 Mac 上伪造或宣称重新运行 Revit。

### `18184` 统一 JAR 隔离启动

- 一次性 MySQL 8.4 和 `18184` 启动：`health=UP`。
- Flyway：`83:0`；job/attempt/admission：`0:0:0`。
- Worker/Retry：`false/false`，未生成任务或产物。
- 候选进程、MySQL 容器、临时文件、`18184` 和 `13383` 均已清理。

## 4. 正式环境零变更证据

- `8080` PID：`42046`，健康：`UP`。
- 正式 JAR SHA-256：
  `8fa2f417ed3ced47865d4c4781723390de14fd603c2b55caf7054ca29cc73990`。
- Flyway：`V81`，失败记录 `0`。
- 正式 BIM-LW job/attempt/artifact set/READY pointer：`0/0/0/0`。
- `BIM_LW_WORKER_ENABLED=false`，`BIM_LW_RETRY_ENABLED=false`。

## 5. 正式启用前仍必须关闭的门禁

1. `MAIN-DIRECTORY V82` 必须先完成真实规模/HTTP 验收、合入并由 Main
   正式裁决发布；禁止在缺 V82 的正式库上单独执行 V83。
2. V82 所需的专用正式 SELECT-only 指纹账号尚未创建。仓库已有
   fail-closed 工具包，最小授权仅为以下七表 `SELECT`：
   `flyway_schema_history`、`core_audit_logs`、`core_projects`、
   `core_users`、`data_file_resources`、`data_nas_directory_records`、
   `data_project_storage_workspaces`。创建和撤销均需用户另行批准。
3. 目标 Linux 工作站必须再完成 rootless Podman、固定 OCI digest 的
   `2 IFC` exact source E2E；当前 Mac Docker 结果只是集成候选证据。
4. RVT 需要正式签名的 Revit Bridge/Host、受控设备注册和正式传输控制面。
5. 需为首个 cohort 审批精确 model/revision/revisionObject/objectVersion 绑定与
   desired target，再按 `2 -> 20 -> 100 -> N` 独立灰度。

## 6. 裁决

本批可作为独立窄提交供 Main 评审与后续合入，结论为
`GO_FOR_INTEGRATION`。

当前仍是 `NO-GO_FOR_FORMAL_ENABLEMENT`：不得迁移正式 V83、不得打开
Worker/Retry、不得批量入队、不得把隔离 READY 或 RVT 候选包宣称为
正式平台能力。
