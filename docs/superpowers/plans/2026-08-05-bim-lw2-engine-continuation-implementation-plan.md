# BIM-LW V2 轻量化引擎继续开发实施计划

- 日期：2026-08-05
- 状态：`E1_OFFLINE_LIFECYCLE_CANDIDATE_PASS / WORKER_OFF / NOT_RELEASED`
- 来源规格：`docs/superpowers/specs/2026-08-05-bim-lw-engine-ownership-transfer-and-objectification-binding-addendum.md`
- 规格状态：`USER_APPROVED`
- 当前实施分支：`codex/bim-lw2-e1-offline-20260805`
- 计划起点：`b9ec12a9`
- 创建时 main：`bb80d66627a68fc51aa760c37b69997252d0e3bf`
- 正式发布：未授权；本计划只形成干净引擎候选、隔离验收和 MainAgent 交接包

## 0. 2026-08-06 执行检查点

当前只完成 E1 的离线生命周期、安全恢复和组合迁移门禁，尚未取得
`IFC_PACKAGE_CANDIDATE`：

- 已完成跨 JVM/跨进程 launch fence，状态为
  `PRELAUNCH -> LAUNCHING -> VISIBLE -> QUIESCENT -> DELETING`；
  `DELETING` 不可逆，删除失败后只能继续恢复删除，不能重新启动转换器。
- 已完成启动证据缺失时的 fail-closed、attempt root/cleanup marker 身份绑定、
  原子 quarantine 隔离和二次清理恢复，避免检查后目录被替换而误删。
- 已完成 V86 组合历史检查：V81-V86 每版必须恰好存在一条精确脚本名的
  成功 `SQL` 迁移；Flyway `BASELINE` 不能冒充真实迁移。
- 历史 V82/V85 隔离门禁分别固定 `spring.flyway.target=82/85`，不会被当前
  含 V86 的 JAR 越级迁移。
- 后端最终 `clean package` 共发现 2504 项测试，2407 项实际执行通过、
  97 项外部环境条件跳过，失败与错误均为 0；128MB 下 10 万构件清单验证通过。
- 两套离线自检分别为 `5/5` 与 `16/16`，后者明确输出
  `externalResourcesTouched=false`；独立终审为 `P0=0 / P1=0`。

仍保留两道独立外部门禁：

1. 获得签名授权后，在一次性 MySQL 8.4 中执行 `V1->V86` 与
   `V81->V86`，要求两个实库测试 `skipped=0`。
2. 在目标 Linux rootless Podman 上对两份 exact-source IFC 重新生成并完成
   隔离 MinIO 发布/Range 复读；此前保持 `WORKER_OFF / NOT_RELEASED`，不输出
   `BIM_LW2_E1_TWO_IFC_PACKAGE_PASS`。

长期运行前还需设计已完成 `DELETING` attempt 的 fence/JVM lock 安全压缩；
它是容量维护项，不改变本检查点的权限和误删安全结论。

## 1. 计划完成后的真实结果

本计划分两级交付：先形成不依赖 Windows 工作站的 `IFC_ENGINE_CANDIDATE_READY`，再在两份真实 RVT 验收通过后形成 `FULL_ENGINE_CANDIDATE_READY`。两级候选都与 DataHub 对象化内部实现解耦：

- 两份真实、已对象化 IFC 可重复生成完整 8+1 包。
- 产物写入隔离 MinIO，与精确 source object version 和 revision 绑定。
- 通过项目锁定的短时票据打开统一 Viewer，不暴露 bucket、object key 或 NAS 路径。
- Viewer 真实支持旋转、右键平移、缩放、重置、拾取、属性、隐藏和线性爆炸。
- 构件清单可分页、检索，并与 Viewer 选中相互定位。
- Provider 路由、熔断、重试和同能力回退使用统一 attempt 语义；没有等价回退时诚实返回 `NO_EQUIVALENT_FALLBACK`。
- Windows Revit Bridge 可在受控工作站执行 `RVT → IFC → 同一 IFC 轻量化管线`，中间 IFC 与轻量化产物回传 MinIO，不长期留在 Windows。
- 向 MainAgent 交付固定 SHA、OpenAPI、迁移候选、镜像 digest、验收与回滚证据。

“候选已完成”仍不等于已绑定正式平台、已开启 Worker 或已上线。

## 2. 实施原则

1. 一切功能使用 TDD：先写能证明缺口的失败测试，再做最小实现，最后重构。
2. 不在脏工作树上开发，不覆盖他人改动。
3. 每笔提交只完成一个可独立回滚的任务。
4. 只有窄接口穿越引擎与 DataHub 对象化边界；禁止复制 SQL、表结构、NAS 路径或 MinIO 物理地址。
5. 开发和验收只使用隔离端口、数据库和 MinIO 前缀；不启停或替换正式 `8080`。
6. 真实激活键 `delivery.bim-lw.activation.worker=false` 与 `delivery.bim-lw.activation.retry=false` 是默认和候选强制状态；环境变量为 `DELIVERY_BIM_LW_ACTIVATION_WORKER=false` 与 `DELIVERY_BIM_LW_ACTIVATION_RETRY=false`。旧 `*.worker.enabled` / `*.retry.enabled` 及旧环境变量不再能激活 Worker/Retry，也不得冒充关闭证据。
7. 每个阶段先形成证据包，再解锁下一阶段；不以代码存在、编译通过或 Mock 数据替代真实验收。

## 3. 环境与命名

| 环境 | 用途 | 固定边界 |
| --- | --- | --- |
| 当前独立工作树 | 规格、计划和引擎候选实现 | `/Users/vc/.codex/worktrees/bim-lw2-e1-offline-20260805` |
| 本地单元测试 | 红灯/绿灯和模块回归 | 不访问正式服务 |
| 隔离 MySQL 8.4 | fresh、V81→V82、V82→候选 V83 与并发验收 | G1 历史脚本默认 `13383`；实际使用前检查端口，被占用时不抢占，改用本次 run-id 专用端口 |
| 隔离 MinIO | 候选源读取适配与产物写入 | CANARY-2 每轮建立 run-owned source/artifact 独立 bucket；共享候选 MinIO 时才使用 `bim-lw-candidate/{runId}/` 前缀，两者都不写正式产物空间 |
| 隔离统一 JAR | OpenAPI、Viewer API 与真实 E2E | 优先 `18184`；端口被占用时不中断他人验收，使用 run-id 专用备用端口 |
| 浏览器候选 | Viewer 操作、内存与外部请求验收 | 只连接隔离 JAR 和候选 Viewer |
| Windows Revit 工作站 | RVT→IFC 真实转换 | 只在设备在线、Revit 授权合法、节点身份与传输票据验收后使用 |

所有临时容器、进程、schema、账号和密钥必须带 run-id。清理时只按该 run-id 和精确 PID/容器标签处理，禁止按端口范围或模糊名称批量删除。

## 4. 依赖图

```mermaid
flowchart TD
  S0["SPEC 书面增补已确认"] --> E00["E0-0 重新核对 main/V82/G1"]
  E00 --> E01["E0-1 集成并验收 V82"]
  E01 --> E02["E0-2 重放 G1"]
  E02 --> E03["E0-3 Storage/权限/开关加固"]
  E03 --> E04["E0-4 组合基线冻结"]
  E04 --> E05["E0-5 冻结对象化源读取 Port"]

  E05 --> E10["E1-0 两份 IFC 固定源预检"]
  E10 --> E11["E1-1 8+1 包与语义校验"]
  E11 --> E12["E1-2 MinIO 发布与 Range 复读"]
  E12 --> E13["E1-3 构件投影与幂等重放"]
  E13 --> E14["E1-4 Linux rootless Podman 运行门禁"]
  E14 --> E1G["GATE-E1 IFC_PACKAGE_CANDIDATE"]

  E1G --> E20["E2-0 Viewer 共享合同"]
  E20 --> E21["E2-1 启动票据与 session"]
  E21 --> E22["E2-2 产物目录与 Range API"]
  E22 --> E23["E2-3 Viewer Core 与能力探测"]
  E23 --> E24["E2-4 构件清单和双向定位"]
  E24 --> E25["E2-5 两份 IFC 真实浏览器验收"]
  E25 --> E2G["GATE-E2 IFC_VIEWER_CANDIDATE"]

  E2G --> E30["E3-0 Provider 能力与路由"]
  E30 --> E31["E3-1 熔断、重试与诚实回退"]
  E31 --> E3A["GATE-E3A PROVIDER_ROUTING_READY"]
  E3A --> E32["E3-2 第二同能力 Provider 资格验证"]
  E32 --> E3B["GATE-E3B MULTI_PROVIDER_READY"]

  E3A --> E40["E4-0 Revit Bridge 合同和节点身份"]
  E40 --> E41["E4-1 Windows 任务执行与中间 IFC"]
  E41 --> E42["E4-2 IFC 管线复用与回传清理"]
  E42 --> E4G["GATE-E4 RVT_BRIDGE_CANDIDATE"]

  E3A --> E5I["E5-I IFC 候选冻结"]
  E5I --> IFC_DONE["IFC_ENGINE_CANDIDATE_READY / NOT_RELEASED"]
  IFC_DONE --> E5HI["E5-H IFC 交接包"]
  IFC_DONE --> E5F["E5-F 完整引擎候选冻结"]
  E4G --> E5F
  E5F --> FULL_DONE["FULL_ENGINE_CANDIDATE_READY / NOT_RELEASED"]
  FULL_DONE --> E5HF["E5-H FULL 交接包"]
  E5HI -. MainAgent 独立集成 IFC .-> BOUND["PLATFORM_BOUND"]
  E5HF -. MainAgent 独立集成完整引擎 .-> BOUND
  BOUND -. 用户和 MainAgent 单独批准 .-> LIVE["FORMALLY_ENABLED"]
```

E3A 先冻结 Provider 合同与路由提交，E4 才开始接入该合同；两者不得并行修改 `CONTRACTS` 或 `ENGINE-RUNTIME` 共享文件。E4 的 REVIT-BRIDGE Owner 只新增 `workers/revit-bridge/**` 和 `.../bimlw/revit/**`，跨模块接线由 INTEGRATOR 串行完成。IFC 候选只依赖 E3A，不等待 Windows 工作站；完整引擎候选才依赖 E4。没有第二个合格 `BIM_VIEW` Provider 时，E3B 保持未完成，IFC/完整候选都必须显示 `NO_EQUIVALENT_FALLBACK`，不能把路由架构完成冒充真实多引擎回退。

## 5. 文件所有权与并行规则

| Owner | 责任 | 主要目录/热点 |
| --- | --- | --- |
| INTEGRATOR | V82/G1 重放、迁移、统一 JAR、开关和最终冲突 | `backend/delivery-app/**`、`application.yml`、Flyway |
| ENGINE-CORE | job/attempt、lease、fencing、恢复、发布和构件投影 | `backend/delivery-visualization-adapter/**/bimlw/application/**`、`domain/**`、`persistence/**` |
| ENGINE-RUNTIME | IFC 容器、源物化、产物存储与语义校验 | `.../bimlw/runtime/**`、`source/**`、`storage/**`、`validation/**` |
| VIEWER-BACKEND | ticket/session、READY 解析、目录和 Range API | 新 `.../bimlw/viewer/**`、对应 `delivery-app` Controller |
| VIEWER-WEB | 统一 Viewer 路由、操作、构件表和资源释放 | `collaboration-frontend/src/modules/bimlw/**` 及对应路由/测试 |
| PROVIDER-ROUTING | 能力矩阵、健康、熔断和回退 | 新 `.../bimlw/provider/**` |
| REVIT-BRIDGE | Windows 节点代理、签名、RVT→IFC 和本地清理 | 新 `workers/revit-bridge/**`、对应后端 `.../bimlw/revit/**` |
| CONTRACTS | 稳定 Java/OpenAPI/TypeScript 合同和错误码 | `backend/delivery-shared/**/bimlw/**`、`packages/platform-contracts/**` |

共享高冲突文件 `StorageService.java`、`SecurityConfig.java`、`application.yml`、Flyway 只由 INTEGRATOR 在明确检查点编辑。其他 Owner 通过 Port 交付，不直接并行改动。

### 5.1 机器可读证据规则

计划中出现的 PASS 名称不能由人员手写。每个 Gate 脚本必须：

1. 在权限为 0700 的 run-owned 证据目录中，按第 5.2 节的 `0600 + no-clobber + fsync + 不可覆盖原子建立` 规则发布 `summary.json`；禁止使用可覆盖旧证据的普通 rename。
2. 至少记录 gate schema、run-id、Git SHA、被测 JAR/前端制品/镜像摘要、开始与结束时间、实际测试数、跳过数、失败数、资源清理结果和 `releaseState=NOT_RELEASED`。
3. stdout/stderr 通过 `tee` 保存到同一目录，但在写入前执行敏感信息过滤；日志不得包含凭据或物理存储坐标。
4. 生成 `SHA256SUMS`，覆盖 summary、日志、OpenAPI、构建 manifest、镜像/SBOM 摘要和浏览器证据。
5. 只在全部机器断言通过后输出对应 PASS；任一断言未知、缺失或无法解析时 fail-closed。
6. 每个使用 MySQL、MinIO、统一 JAR、浏览器或 Windows 节点的重型 `--run`，必须由对应阶段的统一 wrapper 先调用正式最终状态守卫的 `--before`，结束后调用同一 state 的 `--after`；子脚本不得脱离 wrapper 单独执行。阶段 summary 只能在 `--after`、资源清理和必需 manifest 全部通过后原子发布，并必须引用这些回执的绝对路径与 SHA-256。未执行 `--after`、state 不属于当前 run-id 或指纹出现差异时，阶段不得 PASS；差异来源只能记为 `UNKNOWN_ORIGIN`，不得归因给任何任务或具体进程。

新增统一脚本：

- `scripts/dev/check-bim-lw2-e0-combined.sh`
- `scripts/dev/check-bim-lw2-e1-ifc-regeneration.sh`
- `scripts/dev/check-bim-lw2-e2-viewer.sh`
- `scripts/dev/check-bim-lw2-e3-provider-routing.sh`
- `scripts/dev/check-bim-lw2-e4-revit-bridge.sh`
- `scripts/dev/check-bim-lw2-engine-candidate.sh`
- `scripts/dev/create-bim-lw2-engine-build-manifest.sh`
- `scripts/dev/check-bim-lw2-formal-zero-change.sh`
- `scripts/dev/check-bim-lw2-audited-toolchain.sh`

每个脚本先编写契约测试和反向 self-test；历史脚本的终端文案不能直接替代新的 summary JSON。`check-bim-lw2-formal-zero-change.sh` 和 `formal-zero-change-state.json` 是为了不破坏已有调用而保留的历史兼容名称；它们的真实证据语义仅为 `FINAL_STATE_UNCHANGED`，绝不表示运行期间零写入。

### 5.2 正式只读快照的凭据合同

E0 的正式快照只证明两次采样的最终状态一致，回执必须固定 `evidenceMeaning=FINAL_STATE_UNCHANGED`、`provesNoTransientWrites=false`、`eligible=false` 和 `releaseState=NOT_RELEASED`。`status=PASS` 只允许同时写出 `integrityCheckPassed=true`，不得解释为期间零写入、可发布或可开启 Worker。

正式 MySQL 与 MinIO 不得使用 root、管理员或长期密钥：

1. MainAgent 预先在正式 MySQL 容器内挂载一份权限 `0600`、只读挂载的 MySQL option file；文件只包含专用只读账号，该账号必须只有目标 schema 的 `SELECT` 权限。宿主控制文件只记容器内绝对路径、预期 SHA-256、预期 principal 和必要的非敏感容器身份，不记录数据库密码。每次采样前后均必须在容器内复核 option file 的设备、inode、`0600` 模式与 SHA-256，并使用 `--defaults-extra-file=<container-path>` 调用 `mysql`/`mysqldump`。
2. MinIO 使用 MainAgent 临时签发的短时只读 STS，必须包含 session token、明确到期时间和精确 bucket 范围的策略文档摘要。当前快照守卫无法仅凭 STS token 独立验证颁发方签名与策略绑定，因此回执必须写明 `credentialClaimSource=CONFIG_DECLARED`、`privilegeCoverage=NOT_ASSERTED` 和 `runtimeWriteProof=NOT_ASSERTED`；不得把配置中的策略摘要描述成已证明的只读权限。真正重型门禁要放行，还必须由 MainAgent 另附颁发方签名的策略证明或独立 IAM 只读验证回执。策略目标仍只允许该 bucket 的 `ListBucket` 与 `GetObject`，明确不允许 Put/Delete/Admin；过期或剩余时间不足时 fail-closed。
3. 宿主控制文件本身也必须是当前用户所有的 `0600` 常规文件，以不跟随符号链接的固定文件描述符传给快照帮手；快照前后校验内容 SHA、device、inode 和 mode。控制文件可包含短时 STS，不得包含 MySQL 长期密码。
4. 重型门禁只允许 `EXIT` trap 执行未完成的 `--after`；`INT`、`TERM`、`HUP` trap 只分别执行 `exit 130`、`exit 143`、`exit 129`，再由 `EXIT` trap 收尾。不得把信号和 `EXIT` 绑定到同一处理函数，也不得在信号中断后返回 0。
5. 所有读取正式配置或正式指纹的守卫入口必须使用绝对解释器 `/bin/bash -p`；不允许用 `bash`、`env bash` 或受用户 `PATH` 影响的等价写法。正式守卫、run-id、证据目录和回执解析使用固定 `SYSTEM_PATH=/usr/bin:/bin:/usr/sbin:/sbin` 及绝对工具路径，但不把该 PATH 全局导出给需要 Docker/Java/Node 的重型门禁。正式只读快照只执行 `/usr/local/libexec/zhuoyu-audited/docker`：该文件必须由 root 持有、模式 `0755`、不是符号链接，SHA-256 还必须与仓库中独立固定的批准值一致；当前 Docker Desktop 用户态二进制不能直接成为正式证据工具。其他重型门禁的 Docker、Java、Node 和 pnpm 必须从已批准工具清单取得绝对路径，先复核 realpath、owner、mode 和 SHA-256，再通过 `DOCKER_BIN`、`FORMAL_READONLY_EXPECTED_DOCKER_BIN`、`JAVA_HOME`、`NODE_BIN`、`PNPM_BIN` 显式传入；禁止把 `/usr/local/bin` 或用户可写目录整体加入守卫 PATH。反向契约测试必须注入伪造 `PATH`，正向契约测试必须证明固定 SYSTEM_PATH 下显式传入已审核 Docker 仍能启动，且伪造的同名 Docker 不会被执行。
6. 数据库摘要覆盖 Flyway 成功/失败历史、全表数据台账以及当前只读账号可见的 `TABLES/COLUMNS/STATISTICS/TABLE_CONSTRAINTS/VIEWS/TRIGGERS/ROUTINES/EVENTS/KEY_COLUMN_USAGE/REFERENTIAL_CONSTRAINTS/CHECK_CONSTRAINTS/PARTITIONS` 中明确选定的字段。由于快照既不枚举所有 INFORMATION_SCHEMA 字段，仅有 `SELECT` 的账号也不能证明所有隐藏对象定义，回执必须固定 `schemaDefinitionCoverage=SELECTED_INFORMATION_SCHEMA_FIELDS_PLUS_FLYWAY`、`unselectedVisibleSchemaFieldCoverage=NOT_ASSERTED` 与 `hiddenSchemaObjectCoverage=NOT_ASSERTED`；`FINAL_STATE_UNCHANGED` 只描述两次已观察字段与台账状态一致，不声称未选字段或不可见对象绝对未变化。
7. 每个重型 wrapper 还必须接收 `BIM_LW2_FORMAL_IAM_RECEIPT`、`BIM_LW2_FORMAL_IAM_RECEIPT_SHA256` 和预先由 MainAgent 保留的 `BIM_LW2_RUN_ID`。IAM 回执必须是当前用户可读、`0600`、非符号链接的常规文件，由 MainAgent 的发放方签名；wrapper 必须在开始 `--before` 前核对文件 SHA-256、`runId`、STS principal、bucket 范围摘要、到期时间、`signatureVerified=true`、`credentialClaimSource=MAIN_AGENT_SIGNED_ISSUER_RECEIPT` 和 `privilegeCoverage=ISSUER_ATTESTED_READ_ONLY`。允许动作必须精确等于 `ListBucket + GetObject`，且回执必须明确否定 Put/Delete/Admin。任一字段缺失、过期、run-id 不匹配或签名未验证时 fail-closed。该独立签名回执仅补足 STS 权限声明的发放方证据，不改变快照回执中 `runtimeWriteProof=NOT_ASSERTED`。
8. 工具链回执、before/after 回执、子门禁回执、manifest 和最终 summary 都必须在 wrapper 创建的 run-owned `0700` 目录内以 `0600`、no-clobber 和“同目录临时文件写入并 fsync → 原子建立不可覆盖目标 → fsync 目录”的方式发布。MainAgent 预签的 IAM 回执保留在 MainAgent-owned `0700` 证据目录中，本身必须是 `0600`、no-clobber 且原子发布；wrapper 在验签后于本次证据目录原子写入一份只含原回执绝对路径、SHA-256、run-id 与验签结果的引用回执，不复制 STS token。发布函数必须单独检查写入、JSON 解析、原子发布和摘要比较每一步的返回值，禁止用后一条命令的状态覆盖前一步失败。回执必须同时保存绝对路径和 SHA-256，后续阶段逐级传递并重新校验。

## 6. E0：干净组合基线

### Task E0-0：冻结实时基线

责任：INTEGRATOR

操作：

1. 重新读取本地 main SHA、工作区状态、最高 Flyway 编号和当前共享文件。
2. 核对 V82 `8977a4ca` 和 G1 `6bb201a0` 仍是干净且可寻址的 Git 对象。
3. 如 main 已前进，先将文档提交重放到新 main，再重新计算 V82/G1 的文件交集和迁移编号。
4. 记录正式 `8080` 的只读 PID/JAR/health 基线；不读取或输出凭据。
5. 在任何 MySQL、MinIO、统一 JAR、浏览器或 Windows 重型门禁之前，先以 TDD 实现 `scripts/dev/check-bim-lw2-formal-zero-change.sh`：支持创建本次 state、只读 `--before/--after` 比较、no-clobber、差异识别与 `UNKNOWN_ORIGIN` 标记、反向 self-test。后续阶段不得自行复制正式指纹逻辑。

门禁：当前引擎分支必须干净，main 工作树中的用户改动不得被携带；正式最终状态守卫的 self-test 必须先通过，才允许执行第一个重型 `--run`。E0 的正式完整性回执只能证明 `FINAL_STATE_UNCHANGED`，`eligible` 必须恒为 `false`。

### Task E0-1：集成 V82 目录台账底座

责任：INTEGRATOR

实施：

- 使用可审计的非快进集成，保留 V82 原始候选 SHA 和父子关系。
- 不改写 `V82__legacy_directory_projection.sql`。
- 集成后先不加入 G1，独立验证 V82。

计划文档提交并恢复干净工作树后，使用以下可追溯步骤：

```bash
PLAN_HEAD=$(/usr/bin/git rev-parse HEAD)
test -z "$(/usr/bin/git branch --list codex/backup/bim-lw2-pre-v82-20260805)" || {
  echo "backup branch already exists; inspect it instead of overwriting" >&2
  exit 1
}
test -z "$(/usr/bin/git branch --list codex/bim-lw2-post-v82-main-integration-20260805)" || {
  echo "implementation branch already exists; inspect it instead of overwriting" >&2
  exit 1
}
/usr/bin/git branch codex/backup/bim-lw2-pre-v82-20260805 "$PLAN_HEAD"
/usr/bin/git switch -c codex/bim-lw2-post-v82-main-integration-20260805
/usr/bin/git merge --no-ff --no-commit 8977a4ca09a304dbc7f11c12970e51c16a79f1eb
/usr/bin/git diff --cached --check
# 人工确认只有预期 V82 及目录候选内容后再提交。
```

任何异常使用 `/usr/bin/git merge --abort`；不使用 `-X ours`、`-X theirs` 或任何沉默覆盖。合并提交后必须断言第二父提交仍为原始 V82 SHA。

验收：

- `PATH=/usr/bin:/bin:/usr/sbin:/sbin /bin/bash -p "$REPO_ROOT/scripts/dev/check-main-directory-v82-isolated.sh" --self-test`
- `PATH=/usr/bin:/bin:/usr/sbin:/sbin /bin/bash -p "$REPO_ROOT/scripts/dev/check-main-directory-v82-http-isolated.sh" --self-test`
- 新增 `scripts/dev/check-bim-lw2-v82-v83-combined-mysql.sh` 及脚本契约测试。脚本使用带 run-id 标签、cidfile 和固定 digest 的一次性 MySQL 8.4；`--phase v82` 验证 fresh 和 V81→V82，`--phase combined` 再验证 fresh V1→V83 与 V81→V82→V83，并原子写出仅供统一 wrapper 消费的 component receipt JSON；阶段最终 summary 只能由 wrapper 生成。
- 不得直接执行 `check-bim-lw2-v82-v83-combined-mysql.sh --phase v82 --run`。真实 V82 MySQL 验收只能由 `check-bim-lw2-e0-combined.sh --phase v82 --run` 统一 wrapper 调用；wrapper 必须在任何容器启动前验证当前 run-id 的工具链回执和 MainAgent 签名 IAM 回执，执行同一 state 的 `--before`，再调用 V82 子脚本，完成清理和 `--after`，最后才原子发布 V82 阶段 summary。
- 唯一允许的重型入口格式为：`PATH=/usr/bin:/bin:/usr/sbin:/sbin /bin/bash -p "$REPO_ROOT/scripts/dev/check-bim-lw2-e0-combined.sh" --phase v82 --run-id "$BIM_LW2_RUN_ID" --toolchain-manifest "$BIM_LW2_AUDITED_TOOLCHAIN_MANIFEST" --iam-receipt "$BIM_LW2_FORMAL_IAM_RECEIPT" --iam-receipt-sha256 "$BIM_LW2_FORMAL_IAM_RECEIPT_SHA256" --formal-config "$BIM_LW2_FORMAL_SNAPSHOT_CONFIG" --run`。这些参数都必须是绝对路径或固定摘要，禁止 wrapper 从 `PATH`、当前目录或隐式环境中猜测。
- 在该脚本创建的数据库上运行 `LegacyDirectoryProjectionV82MysqlIntegrationTest` 及 V82 migration/worker-isolation 契约测试。两个 `--self-test` 只证明脚本自身，不得被记录为真实迁移通过。
- 结果仍必须是 `NOT_RELEASED`；不执行任何正式迁移、入队、Worker 启用或发布命令。

提交边界：`chore(bim-lw): integrate frozen V82 foundation`。

### Task E0-2：重放 G1 候选

责任：INTEGRATOR

实施：

- 在已验收 V82 之后引入 G1 `6bb201a0`。
- 进入功能修改前，先用原始状态运行聚焦和模块回归，建立“组合后未修改”基线。
- 证明 V83 只依赖 V82 之后的对象，不重新定义 V82 资源。

V82 独立门禁全部通过后，先为 V82 合并 HEAD 创建本地备份分支，再执行：

```bash
V82_HEAD=$(/usr/bin/git rev-parse HEAD)
test -z "$(/usr/bin/git branch --list codex/backup/bim-lw2-post-v82-pre-g1-20260805)" || {
  echo "pre-G1 backup already exists; inspect it instead of overwriting" >&2
  exit 1
}
/usr/bin/git branch codex/backup/bim-lw2-post-v82-pre-g1-20260805 "$V82_HEAD"
/usr/bin/git merge --no-ff --no-commit 6bb201a06412e817d51d7118fe2bb44babe29cce
/usr/bin/git diff --cached --check
# 人工确认新增迁移在 V82 之后，再创建合并提交。
```

合并提交的第二父提交必须精确为 `6bb201a0`。未共享的开发分支回退时切回备份分支，不使用 `reset --hard`；若未来已共享，使用 `/usr/bin/git revert -m 1`。

不可凭“Git 无冲突”放行；G1 体量很大，必须做存储与权限复审。

### Task E0-3：存储、权限和开关加固

责任：INTEGRATOR、ENGINE-RUNTIME

红灯测试先覆盖：

1. 超级管理员现有对象文件读取/移动/改名语义在 G1 后不得回退。
2. BIM-LW 只能根据精确 source object version 读取，不能用文件名、路径、active 指针或裸 object key 猜测。
3. 中文 object key 必须通过 Main-owned SDK/Port 读取，不允许手拼 raw URL。
4. Worker/Retry 关闭时不实例化 scheduler、不 claim、不写 job/attempt/outbox。
5. 隔离候选配置不包含正式 bucket、object key、数据库地址或凭据。

实现优先将 G1 对 `StorageService.java` 的 BIM-LW 直接依赖收敛到新 Adapter；不做与 BIM-LW 无关的存储重构。

### Task E0-4：组合迁移与统一 JAR 门禁

责任：INTEGRATOR

必须通过：

- MySQL 8.4 fresh `V1→V83`候选。
- 隔离 V81→V82→V83 升级。
- V82 目录历史数据与 V83 BIM-LW 灰度台账都存在且无覆盖。
- 后端全 Reactor `clean test`。
- 统一 JAR `clean package`。
- 隔离 JAR 启动健康，Worker/Retry 返回关闭状态。
- OpenAPI 和日志敏感信息扫描。

基础命令只允许从 `check-bim-lw2-e0-combined.sh` 统一 wrapper 进入，不再向操作者暴露可被逐条运行的重型子命令。执行前由 MainAgent 预留 `BIM_LW2_RUN_ID`，为该 run-id 签发 IAM 只读回执，再用唯一入口：

```bash
set -Eeuo pipefail
readonly SYSTEM_PATH="/usr/bin:/bin:/usr/sbin:/sbin"
readonly REPO_ROOT="$(PATH="$SYSTEM_PATH" /usr/bin/git rev-parse --show-toplevel)"
PATH="$SYSTEM_PATH" /bin/bash -p "$REPO_ROOT/scripts/dev/check-bim-lw2-e0-combined.sh" \
  --phase combined \
  --run-id "${BIM_LW2_RUN_ID:?}" \
  --toolchain-manifest "${BIM_LW2_AUDITED_TOOLCHAIN_MANIFEST:?}" \
  --iam-receipt "${BIM_LW2_FORMAL_IAM_RECEIPT:?}" \
  --iam-receipt-sha256 "${BIM_LW2_FORMAL_IAM_RECEIPT_SHA256:?}" \
  --formal-config "${BIM_LW2_FORMAL_SNAPSHOT_CONFIG:?}" \
  --run
```

wrapper 的契约测试必须固定以下执行顺序，任一子命令不得自行输出 E0 最终 PASS：

1. 使用传入的 run-id 创建 `0700` 证据目录，并以 `PATH="$SYSTEM_PATH" /bin/bash -p "$REPO_ROOT/scripts/dev/check-bim-lw2-audited-toolchain.sh"` 生成 `0600` no-clobber 工具链回执。回执必须包含并通过摘要校验的 Docker、Java/JAVA_HOME、Node、pnpm、Maven wrapper、Git 和 Python 绝对路径；提取后只能使用这些路径。
2. 在任何正式快照或容器启动前，按第 5.2 节逐字段校验 IAM 回执的路径、SHA-256、run-id、签名、权限和到期时间。工具链和 IAM 回执的绝对路径与 SHA-256 都要传入每个子门禁。
3. 使用 `PATH="$SYSTEM_PATH" /bin/bash -p "$REPO_ROOT/scripts/dev/check-bim-lw2-formal-zero-change.sh" --before ... --receipt <absolute-path>` 原子发布 before 回执和 state；只有文件模式、stdout/文件 SHA-256、run-id、state device/inode/SHA 和 `NOT_RELEASED` 全部通过后才进入子门禁。
4. self-test 、V82/V83 MySQL、持久化、V69/V70、准入、统一 JAR 与 G1 只能由 wrapper 用 `/bin/bash -p "$REPO_ROOT/<script>"` 调用；Docker 子门禁必须收到审核 Docker 绝对路径、工具链回执路径/SHA 和 IAM 回执路径/SHA。后端回归使用回执中的 Maven wrapper 绝对路径与 `JAVA_HOME`，禁止 `./mvnw`；任何子脚本禁止使用 `command -v`、`env bash`、未审核 `docker`、`java`、`node` 或 `pnpm`。
5. 子门禁只原子发布各自的 component receipt。wrapper 完成 run-id 资源清理并验证清理回执后，使用同一 state 执行 `--after --receipt <absolute-path>`；该命令、JSON 校验、stdout/文件摘要校验或持久化任一失败时，wrapper 必须非零退出。
6. 最后调用 wrapper 的 finalize 逻辑，将全部 component receipt、cleanup receipt、before/after receipt、工具链回执和 IAM 回执的绝对路径与 SHA-256 绑定到一份 `0600` no-clobber 原子 summary。只有这一步可输出 `BIM_LW2_E0_COMBINED_BASELINE_PASS`。
7. wrapper 必须按第 5.2 节分离信号 trap 与 `EXIT` trap；`EXIT` 收尾内每一步单独保留失败状态，禁止后续 JSON 校验覆盖原子写入或摘要检查失败。

`check-bim-lw-v2-rollout-admission.sh` 必须先新增显式 `V82→V83` 升级测试；历史报告中的 `V81→V83` 不足以证明新组合顺序。

运行 G1 隔离门禁前，先用失败契约测试加固 `check-bim-lw2-g1-isolated.sh`：

- 所有容器必须带本次 run-id 标签并写 cidfile。
- 清理前校验精确 container ID、标签、创建时间和本次 state 文件；不允许只凭名称或端口删除。
- trap 完成后写出容器、端口、schema、临时目录和账号的逐项清理回执。
- Worker/Retry 必须同时证明真实配置值为 false、相关 scheduler bean 不存在、观察窗口内 job/attempt/outbox 零增量。

统一 JAR/G1 也是上述 E0 wrapper 内部的 component gate，不再提供可脱离守卫单独复制执行的命令块。wrapper 必须用审核 Docker 绝对路径、当前工具链回执路径/SHA 和 IAM 回执路径/SHA 调用 `/bin/bash -p "$REPO_ROOT/scripts/dev/check-bim-lw2-g1-isolated.sh"`，并要求 G1 子脚本只产生 component receipt。子脚本或清理失败时由 wrapper 的 `EXIT` trap 尝试未完成的 `--after`，但不得生成 E0 summary。

端口在执行前必须检查，脚本必须按 run-id 清理。预期尾行为 `status=PASS health=UP flyway=83:0 ledger=0:0:0 worker=false retry=false cleanup=PASS`；如迁移编号经 MainAgent 重算，先更新契约测试，不修改已执行迁移。

门禁输出：只有 wrapper 在 cleanup 与 `--after` 回执均已原子落盘并被最终 summary 逐一绑定后，才可输出 `BIM_LW2_E0_COMBINED_BASELINE_PASS`。

### Task E0-5：冻结对象化源读取 Port

责任：CONTRACTS、ENGINE-RUNTIME；正式 DataHub Adapter 后续由 MainAgent 接入

这一任务把“对象化文件台账”与“轻量化引擎”之间的接口固定成一只窄插座。引擎只能拿到业务身份和受控字节流，不能知道 MySQL 表名、bucket、object key 或 NAS 路径。

合同输入至少包含：

- `projectId`、`modelFileId`、`fileRevisionId`。
- 精确 `sourceObjectVersionId`、预期 checksum、预期 size 和 MIME。
- 短时、单项目、单源版本、只读用途的 opaque source ticket。

Port 只允许：读取不含物理地址的源元数据，以及按单 Range 打开精确版本字节流。不得提供“按文件名找最新”“读取 active 指针”“返回 object key”或数据库连接能力。

先写失败测试覆盖：跨项目 ticket、过期或重放 ticket、revision/object version 漂移、checksum/size 漂移、中文 object key、合法 206、越界 416，以及响应/日志/OpenAPI 不泄露物理存储坐标。

隔离开发提供只读 fixture Adapter 或候选票据签发器；它必须实现同一个 Port，不能在引擎中加入第二套 SQL。MainAgent 后续只需把正式 `ObjectificationReadPort` 适配到这只插座，不改变 E1–E4 的业务代码。

门禁输出：`BIM_LW2_E0_SOURCE_READ_PORT_PASS`。E1 必须依赖该门禁，不再使用“SELECT-only 或票据任选其一”的未决方案。

## 7. E1：真实 IFC 8+1 包闭环

### Task E1-0：固定两份源模型

责任：ENGINE-RUNTIME

- 只从已确认对象化的 IFC 中选两份不同规模样本。
- 只记录 opaque 源引用、checksum、size、IFC 头和候选 run-id，不写物理存储坐标到报告。
- 用相同的精确 object version 进行两次 Range 复读，确认源未漂移。

禁止运行历史 `RUN_REAL_SOURCE_READ=1 scripts/dev/check-bim-lw-objectification-read-port.sh`：该路径会提取正式数据库 root 凭据，与本计划的 Main-owned 只读 Port 边界冲突。真实源验收只能使用 E0-5 冻结的受控对象读取票据与 Port。

源模型只读授权失效或 checksum/size 变化时立即停止，不自动改选“最新版本”。

### Task E1-1：包合同和语义验证

责任：ENGINE-CORE、ENGINE-RUNTIME、CONTRACTS

优先复用并加固：

- `BimArtifactManifestV2`、`BimArtifactPayloadSlot`、`BimArtifactSemanticValidator`。
- `BimArtifactPackageReader`、`ExactStagedV2PayloadReader`、`ComponentProjectionBuilder`。

红灯测试至少包含：缺槽、重复槽、未知槽、checksum/size/MIME 错误、图片尺寸错误、manifest 源绑定错误、构件 localId 重复、关系引用不存在、包围盒与几何不一致。

### Task E1-1A：从精确 IFC 源重新生成产物

责任：ENGINE-RUNTIME

`scripts/dev/check-bim-lw-v2-two-ifc-e2e.sh` 目前只读取已经生成的固定 package 并验证发布，而且强制历史 `candidate-v4` 路径；`RestrictedBimLwV2LiveIfcRuntimeIntegrationTest` 也只覆盖一份硬编码 IFC。它们都不能证明两个 exact source 可重新生成。先按 TDD 完成以下改造：

- 将 live runtime 测试参数化为两个 source fixture（或新增等价双源测试），分别冻结 18497/18498 的 opaque source、checksum 和 size；每一行参数都必须启动本轮转换并产生独立的新 package。
- 修改 CANARY-2 脚本及 Java 契约测试：只接受当前 0700 run-owned 根目录内的新 package 与 source，验证 exact source digest，拒绝历史 `candidate-v4`、符号链接逃逸、`..` 路径逃逸和 run-id 不匹配。
- 先运行反向测试证明旧固定包不能再被当作“本轮生成”，再实现受控参数输入；不得仅由 wrapper 绕过原脚本的路径校验。

随后新增 `scripts/dev/check-bim-lw2-e1-ifc-regeneration.sh`：

1. 通过 Main-owned 只读 Port 把两个固定 source object version 物化到 run-owned 只读输入目录。
2. 使用固定 digest 的 IfcOpenShell 与 Fragments 镜像运行参数化双源 live runtime 测试，并断言两个 source 都产生本 run-id 的新输出。
3. 输出必须是本次 run-id 新生成的 8+1 包；禁止引用历史 package v4 作为“生成成功”证据。
4. 将新包交给现有 CANARY-2 发布/复读链；转换生成证据和发布证据必须引用同一个 package digest。
5. 第二次执行应产生相同业务摘要；如转换器存在允许的非确定字段，必须在 manifest schema 中显式排除，不能事后忽略 checksum 漂移。
6. 非特权执行器必须在最终两套 package 稳定后，为每个模型的固定 8 个槽位文件和独立 manifest 记录文件名、size 与 SHA-256；特权 launcher 在清理 run root 前独立复算并逐项比对，将同一规范 JSON 复制为 root-owned `0400` 回执，并把回执 SHA-256 写入最终 summary。回执不得记录 bucket、object key、数据库连接或任何凭据。

### Task E1-2：隔离 MinIO 发布与复读

责任：ENGINE-RUNTIME

- attempt 先写 staging，全部检查通过后才生成不可变 artifactRef。
- 每个产物上传后用精确 versionId 做 HEAD 与 Range 复读。
- 数据库发布失败不删除他人或旧 READY 对象；只保留/清理本 attempt 的精确对象。
- 重放相同 job/attempt 不产生第二套逻辑 READY。

现有底线脚本：

- `scripts/dev/check-bim-lw-v2-persistence.sh`
- `scripts/dev/check-bim-lw-v2-rollout-admission.sh`
- `scripts/dev/check-bim-lw-v2-two-ifc-e2e.sh`
- `scripts/dev/check-bim-lw2-g1-isolated.sh`

为避免人工配置约 29 个 `BIM_LW_CANARY2_*` 变量，新增受控 wrapper。wrapper 必须：

- 接受两个 opaque source fixture 和固定绝对 package/source 路径，拒绝相对路径。
- 要求绝对 Docker/Podman-compatible CLI 和三个 digest-pinned 镜像。
- 自动生成随机测试密码、两个空闲 loopback 端口、run-owned HOME/tmp/state/cidfile。
- 为本轮创建独立 source bucket 与 artifact bucket；证据只记录 bucket 名称哈希，不记录正式存储坐标。
- 把全部强制环境变量逐项映射给原 CANARY-2 脚本，缺一项即失败。
- trap 后核对容器、bucket、schema、账号、端口和临时目录均已按 run-id 清理。

### Task E1-3：构件投影与幂等重放

责任：ENGINE-CORE

- `COMPONENT_INDEX + PROPERTIES + RELATIONS` 生成的服务端投影必须覆盖全部可拾取 localId，且没有重复或悬空关系。
- 同一 package digest 重放不新增 artifact set、READY、outbox 或第二套构件投影。
- package digest 变化但 source binding 不变时必须拒绝静默覆盖，进入显式新 attempt。

### Task E1-4：目标 Linux rootless Podman 门禁

责任：ENGINE-RUNTIME、INTEGRATOR

本地 Docker 可以用于开发，但 E1 最终门禁必须在目标 Linux rootless Podman 上对两个 exact-source IFC 重新运行：

- 非 root UID/GID，无 privileged、无宿主网络、无 Docker socket。
- 使用专用、不可交互登录的 Worker UID/GID；该 UID 不承载平台 Web、SSH 会话、常驻服务、定时任务或其他作业。门禁必须在启动前 fail-closed 核对 `/proc` 同 UID 进程，只允许本次受控 launcher 进程树；执行中只允许其已登记子进程和 rootless runtime 进程树，清理后再次核对，避免同 UID 进程在源文件复核与只读挂载之间替换文件。root 仅作为受信运维边界，不计入该 UID 白名单。
- attempt 根目录必须仅由该专用 UID 持有且模式为 `0700`，源文件为 `0400`；任何属主、模式、设备、inode、大小或 SHA-256 漂移都在启动下一阶段前拒绝。
- 输入只读，输出仅限 run-owned 工作目录；CPU、内存、进程数和超时均有硬限制。
- IfcOpenShell、Fragments、MySQL 和 MinIO 镜像全部固定 digest。
- 三个原生辅助程序必须由绝对路径 clang 在 `env -i` 的显式 `PATH/TMPDIR` 中构建，拒绝继承 `CPATH`、`SDKROOT`、`CCC_OVERRIDE_OPTIONS` 等编译器注入变量；污染环境与干净环境应生成相同行为的二进制。
- 超时、取消和故障注入后，容器、挂载、网络、临时文件和凭据全部按 run-id 清理。
- 新生成的两套 8+1 包继续通过 CANARY-2、构件投影和 Viewer 前置语义校验。

若目标 Linux 节点尚不可用，状态保持 `LOCAL_DOCKER_PASS / LINUX_RUNTIME_GATE_PENDING`，不能输出 E1 最终 PASS。

`check-bim-lw2-e1-ifc-regeneration.sh --run` 必须通过 `PATH="$SYSTEM_PATH" /bin/bash -p "$REPO_ROOT/scripts/dev/check-bim-lw2-e1-ifc-regeneration.sh"` 调用，显式接收 run-id、工具链清单、MainAgent 签名 IAM 回执路径/SHA 和正式快照配置。wrapper 必须要求当前 run-id 的正式最终状态 `--before` state，并在容器、临时票据、bucket、schema 和本地目录清理完成后执行同一 state 的 `--after`；任一步失败都不能生成 E1 PASS。

门禁脚本原子生成 `BIM_LW2_E1_TWO_IFC_PACKAGE_PASS` summary JSON；该状态同时要求“从源重新生成”“发布复读”“构件投影”“Linux rootless Podman”四部分通过。

## 8. E2：授权 Viewer 闭环

### Task E2-0：冻结 Viewer 合同

责任：CONTRACTS、VIEWER-BACKEND

新合同只暴露：

- 一次性启动码交换、Viewer session 状态、真实能力字段。
- 授权产物目录：槽位、MIME、size、checksum、Range 支持。
- 构件清单分页、搜索和单构件属性。
- 统一错误：无 READY、源版本漂移、票据过期、票据重放、会话撤销、跨项目、能力不可用、Range 不可满足。

合同不包含数据库 ID、NAS 路径、bucket、object key、MinIO versionId、永久签名地址或 Provider 密钥。

### Task E2-1：一次性启动码和 Viewer session

责任：VIEWER-BACKEND

红灯测试：

- 启动码只能消费一次，默认 60 秒过期。
- 必须同时绑定员工、项目、模型、file、revision、source object version 和 READY artifact set。
- 兑换与每次产物读取都重验账号、项目成员和 `BIM:VIEW_LIGHTWEIGHT:PROJECT`。
- 新 revision 发布或权限撤销后，旧 session 不得为当前版本继续签发资源。

启动码放在 URL fragment，Viewer 读取后立即从地址栏清除。

### Task E2-2：产物目录与 Range 读取

责任：VIEWER-BACKEND、ENGINE-RUNTIME

- 服务端根据逻辑 artifactRef 解析精确 MinIO 对象版本。
- Range 必须下推到存储，禁止先读整份 Fragments 再切片。
- 正常单区间返回 206；越界或多区间返回 416 及正确 `Content-Range`。
- 每个请求限定单个 session、artifact set、槽位和动作。

### Task E2-3：统一 Viewer Core

责任：VIEWER-WEB

实现：

- 浅色背景、保留公司 Logo 的窄竖栏、展开/收起动画。
- 旋转、右键平移、滚轮/手势缩放、重置视角。
- 构件拾取、属性、隐藏/恢复、线性爆炸/复原。
- 能力来自包内索引和运行时探测；缺槽位时相关按钮不渲染。
- 模型切换和页面离开时释放 GPU buffer、Web Worker、定时器、事件监听和网络请求。

首批只保留一个规范 Fragments 几何包，不做未定义 schema 的隐形 LOD。

### Task E2-4：构件清单

责任：VIEWER-BACKEND、VIEWER-WEB

- 服务端分页和搜索，前端使用虚拟滚动。
- 前两列固定为平台编码、构件名称。
- DataHub 未下发文件编码时，平台编码留空，不用 `componentUuid`、IFC GlobalId 或 localId 填充。
- Viewer 选中构件时表格定位；点击表格行时 Viewer 聚焦高亮。

### Task E2-5：真实 Viewer 验收

两份 IFC 分别验收：

1. 启动码消费、地址栏清除和 session 绑定。
2. 首屏不强制下载完整属性、质量报告和静态图。
3. 旋转、右键平移、缩放、重置、拾取、属性、隐藏、恢复、爆炸和复原。
4. 构件表分页、搜索和双向定位。
5. 无未授权外部网络请求。
6. 退出后资源释放，再次进入不复用已撤销 session。

前端基础门禁只能作为 `check-bim-lw2-e2-viewer.sh` 统一 wrapper 的子步骤，必须使用当前 run-id 工具链回执中的 Node 和 pnpm 绝对路径，并继续传入工具链与 IAM 回执路径/SHA：

```bash
cd "$REPO_ROOT/collaboration-frontend"
PATH="$SYSTEM_PATH" NODE_BIN="$AUDITED_NODE_BIN" \
BIM_LW2_AUDITED_TOOLCHAIN_RECEIPT="$TOOLCHAIN_RECEIPT_PATH" \
BIM_LW2_AUDITED_TOOLCHAIN_RECEIPT_SHA256="$TOOLCHAIN_RECEIPT_SHA256" \
BIM_LW2_FORMAL_IAM_RECEIPT="$FORMAL_IAM_RECEIPT_PATH" \
BIM_LW2_FORMAL_IAM_RECEIPT_SHA256="$FORMAL_IAM_RECEIPT_SHA256" \
"$AUDITED_PNPM_BIN" test
PATH="$SYSTEM_PATH" NODE_BIN="$AUDITED_NODE_BIN" \
BIM_LW2_AUDITED_TOOLCHAIN_RECEIPT="$TOOLCHAIN_RECEIPT_PATH" \
BIM_LW2_AUDITED_TOOLCHAIN_RECEIPT_SHA256="$TOOLCHAIN_RECEIPT_SHA256" \
BIM_LW2_FORMAL_IAM_RECEIPT="$FORMAL_IAM_RECEIPT_PATH" \
BIM_LW2_FORMAL_IAM_RECEIPT_SHA256="$FORMAL_IAM_RECEIPT_SHA256" \
"$AUDITED_PNPM_BIN" typecheck
PATH="$SYSTEM_PATH" NODE_BIN="$AUDITED_NODE_BIN" \
BIM_LW2_AUDITED_TOOLCHAIN_RECEIPT="$TOOLCHAIN_RECEIPT_PATH" \
BIM_LW2_AUDITED_TOOLCHAIN_RECEIPT_SHA256="$TOOLCHAIN_RECEIPT_SHA256" \
BIM_LW2_FORMAL_IAM_RECEIPT="$FORMAL_IAM_RECEIPT_PATH" \
BIM_LW2_FORMAL_IAM_RECEIPT_SHA256="$FORMAL_IAM_RECEIPT_SHA256" \
"$AUDITED_PNPM_BIN" build
test -n "${BIM_LW_EVIDENCE_DIR:-}"
test -d "$BIM_LW_EVIDENCE_DIR"
PATH="$SYSTEM_PATH" NODE_BIN="$AUDITED_NODE_BIN" \
BIM_LW2_AUDITED_TOOLCHAIN_RECEIPT="$TOOLCHAIN_RECEIPT_PATH" \
BIM_LW2_AUDITED_TOOLCHAIN_RECEIPT_SHA256="$TOOLCHAIN_RECEIPT_SHA256" \
BIM_LW2_FORMAL_IAM_RECEIPT="$FORMAL_IAM_RECEIPT_PATH" \
BIM_LW2_FORMAL_IAM_RECEIPT_SHA256="$FORMAL_IAM_RECEIPT_SHA256" \
"$AUDITED_PNPM_BIN" exec playwright test e2e/bim-lw-viewer.spec.ts \
  --trace on \
  --output "$BIM_LW_EVIDENCE_DIR/playwright"
```

新增 `@playwright/test` 开发依赖和 `e2e/bim-lw-viewer.spec.ts`，使用隔离统一 JAR 与本次新生成的两套 8+1 包执行浏览器验收。Playwright 必须保存 trace、HAR 和关键步骤截图，并用自动断言证明：

- 页面没有向允许清单之外的域名发请求；启动码只存在于 URL fragment 且兑换后被清除。
- 几何 Range 返回 206，越界与多区间返回 416，首屏没有预取全部大产物。
- 旋转、右键平移、缩放、重置、拾取、隐藏/恢复和线性爆炸的状态真实变化，而不是只检查按钮存在。
- 退出后 Web Worker、定时器、事件监听、未完成请求与 WebGL 资源均被清理；重复进入退出不会持续增长。

浏览器证据写入本次 0700 run-owned 目录并加入 `SHA256SUMS`；仅有人工截图不能替代自动断言。

`check-bim-lw2-e2-viewer.sh --run` 必须通过 `PATH="$SYSTEM_PATH" /bin/bash -p "$REPO_ROOT/scripts/dev/check-bim-lw2-e2-viewer.sh"` 调用，显式接收 run-id、工具链清单、MainAgent 签名 IAM 回执路径/SHA 和正式快照配置。wrapper 必须复用当前 run-id 的正式最终状态守卫，完整覆盖隔离 JAR 启动、浏览器执行、资源回收和清理后的 `--after`，再原子发布 E2 summary。

门禁输出：`BIM_LW2_E2_IFC_VIEWER_PASS`。

## 9. E3：Provider 路由与回退

### Task E3-0：能力矩阵

责任：PROVIDER-ROUTING、CONTRACTS

每个 Provider 显式声明：支持格式、profile、必需输出、转换器版本、配置摘要、运行环境、健康和是否获得候选资格。

未声明完整 `BIM_VIEW` 槽位的 Provider 不进入该 profile 路由。

### Task E3-1：路由、熔断和失败分类

责任：PROVIDER-ROUTING、ENGINE-CORE

先用失败测试固化：

- provider 不进入业务 job 幂等键，只产生新 attempt。
- 只对可重试基础设施失败自动重试；语义失败、源损坏、不支持格式和安全拒绝不自动重试。
- 熔断状态按 provider/build/profile 隔离，不使用一个全局开关误伤所有引擎。
- attempt 切换不改变源绑定和 expected READY 指针。

门禁输出：`BIM_LW2_E3_PROVIDER_ROUTING_READY`。该状态只证明能力驱动路由、熔断和诚实失败语义已经完成，不证明已有第二个等价 Provider。

### Task E3-2：等价 Provider 资格

责任：PROVIDER-ROUTING、ENGINE-RUNTIME

- 用两份真实 IFC 分别验证主 Provider 和第二 Provider。
- 两者都必须生成完整同级 8+1 包并通过同一 Viewer 验收，才可开启自动回退。
- 若尚无第二个合格 Provider，保留完整路由架构，但候选状态明确为 `NO_EQUIVALENT_FALLBACK`，不消耗 GLANDAR 额度，不把该门禁标记通过。

门禁输出：仅当第二合格 Provider 存在时输出 `BIM_LW2_E3_MULTI_PROVIDER_PASS`。否则保留 E3A 的 `PROVIDER_ROUTING_READY`，并将 `fallbackState=NO_EQUIVALENT_FALLBACK` 写入候选与交接证据。

## 10. E4：Windows Revit Bridge

### Task E4-0：协议和节点身份

责任：REVIT-BRIDGE、CONTRACTS

合同包含：

- 设备注册、签名 Host ID、agent/build/Revit 版本和能力。
- 任务租约、心跳、fencing token、超时、取消和恢复。
- 短时源下载票据和精确产物上传票据。
- 中间 IFC 的 checksum、size、IFC schema、导出器版本和与 RVT revision 的绑定。

节点不持有永久 MinIO 凭据，也不直连 MySQL。

### Task E4-1：Windows 节点执行器

责任：REVIT-BRIDGE

实现：

- 受控下载精确 RVT source object version。
- 在合法 Revit 环境中导出 IFC，收集可追溯日志和导出摘要。
- 检查中间 IFC 头、大小、checksum 和基本语义后回传。
- 超时、取消或丢失租约时终止 Revit 子进程树，不上传迟到产物。
- 不在日志中输出密码、票据、本地完整路径或 MinIO 定位。

### Task E4-2：RVT→IFC→Viewer 闭环

责任：REVIT-BRIDGE、ENGINE-RUNTIME、VIEWER-WEB

- 中间 IFC 回传 MinIO 后作为精确派生版本进入同一 E1/E2 管线。
- 不为 RVT 单独编写第二套 Fragments 或 Viewer 逻辑。
- 工作站成功回传并完成服务端校验后，只清理本 run-id 在 Windows/容器中的 RVT、IFC、产物本地副本、临时日志和 staging 工作目录；不得删除已经回传 MinIO 的中间 IFC、不可变 8+1 包或 READY 对象。
- 使用两份真实 RVT：较小模型验证功能，较大模型验证超时、心跳和资源上限。

门禁输出：`BIM_LW2_E4_RVT_BRIDGE_PASS`。

`check-bim-lw2-e4-revit-bridge.sh --run` 必须通过 `PATH="$SYSTEM_PATH" /bin/bash -p "$REPO_ROOT/scripts/dev/check-bim-lw2-e4-revit-bridge.sh"` 调用，显式接收 run-id、工具链清单、MainAgent 签名 IAM 回执路径/SHA 和正式快照配置。wrapper 必须在连接 Windows 节点前创建正式最终状态 `--before` state，并在节点、临时票据和本地 staging 清理后执行 `--after`；缺少最终比较时不得输出 E4 PASS。

## 11. E5：候选冻结与交接

### Task E5-0：正式环境最终状态守卫

责任：INTEGRATOR

复用 E0-0 已按 TDD 新增的 `scripts/dev/check-bim-lw2-formal-zero-change.sh`。它在每个会启动容器、数据库、JAR、浏览器或 Windows 节点的重型门禁前后，只读采集并比较：

该守卫的 PASS 语义只是 `FINAL_STATE_UNCHANGED`：前后两个可观测状态相同。回执必须固定 `provesNoTransientWrites=false`，不声称运行期间从未发生过短暂写入；如果出现差异，来源统一标记为 `UNKNOWN_ORIGIN`，不归因给任何任务或具体进程。
即使守卫返回 PASS，`eligible` 也必须恒为 `false`；另用 `integrityCheckPassed=true` 表示本次最终状态对比通过。这份回执不能代替正式备份、迁移、发布审批或上线验收。

- 正式 `8080` PID、可执行 JAR SHA、health 响应摘要。
- 正式数据库 Flyway 最高版本/成功数/失败数和只读 schema 指纹；不得执行迁移或业务写入。
- 正式 MinIO 服务身份和只读对象清单摘要；不得创建 bucket、prefix 或测试对象。
- 正式 Worker/Retry 开关及任务领取计数摘要。

脚本必须明确区分“相同”“发生差异”“无法读取”。只有相同才输出 PASS；发生差异时要记录新旧指纹、固定标记 `UNKNOWN_ORIGIN` 并停止本轮，不得归因给候选、其他任务或任何具体进程，也不得擅自回滚。任何无法读取也 fail-closed。

### Task E5-I：冻结 IFC 引擎候选

责任：INTEGRATOR

该门禁不依赖 Windows 工作站，只要求 E0、E1、E2 和 E3A：

- 后端全 Reactor、共享契约、Collab Viewer 单元测试、类型检查和生产构建通过。
- MySQL fresh、V81→V82→V83 候选通过，并重新核对当时 main 的最高迁移编号。
- 两份 exact-source IFC 在目标 Linux rootless Podman 重新生成 8+1，完成 MinIO 发布/Range 复读、Viewer 和构件清单 E2E。
- 失败注入覆盖容器超时、MinIO 部分失败、DB 发布失败、迟到上传、新 revision 超越、撤权和 ticket 重放。
- 候选 JAR 在观察窗内保持 Worker/Retry 关闭，无 claim、无新 job、无新 attempt、无 READY 写入。
- 没有第二个同级 Provider 时，在能力响应和报告中固定 `fallbackState=NO_EQUIVALENT_FALLBACK`；E3B 不作为 IFC 候选的虚假前置条件。

新增 `scripts/dev/create-bim-lw2-engine-build-manifest.sh`，从干净 Git HEAD 生成不可变构建清单，至少包含：

- Git SHA、父提交、工作树状态和构建时间。
- 统一 JAR SHA-256、实时 OpenAPI SHA-256、共享 TypeScript 契约 SHA-256。
- Collab Viewer 生产构建的确定性文件清单及总摘要。
- 所有转换/验证 OCI 镜像的精确 digest 与 SBOM 摘要。
- E0/E1/E2/E3A evidence summary、浏览器 trace/HAR/截图和 `SHA256SUMS` 的摘要。
- `releaseState=NOT_RELEASED`、`worker=false`、`retry=false` 和真实 fallback 状态。

构建清单只能引用本次 run-id 的已存在制品，遇到缺项、未提交改动、浮动镜像 tag 或无法解析的摘要时失败。候选冻结只允许由 `check-bim-lw2-engine-candidate.sh` 统一 wrapper 执行；MainAgent 必须先为预留 run-id 签发 IAM 只读回执：

```bash
set -Eeuo pipefail
readonly SYSTEM_PATH="/usr/bin:/bin:/usr/sbin:/sbin"
readonly REPO_ROOT="$(PATH="$SYSTEM_PATH" /usr/bin/git rev-parse --show-toplevel)"
PATH="$SYSTEM_PATH" /bin/bash -p "$REPO_ROOT/scripts/dev/check-bim-lw2-engine-candidate.sh" \
  --profile ifc \
  --run-id "${BIM_LW2_RUN_ID:?}" \
  --toolchain-manifest "${BIM_LW2_AUDITED_TOOLCHAIN_MANIFEST:?}" \
  --iam-receipt "${BIM_LW2_FORMAL_IAM_RECEIPT:?}" \
  --iam-receipt-sha256 "${BIM_LW2_FORMAL_IAM_RECEIPT_SHA256:?}" \
  --formal-config "${BIM_LW2_FORMAL_SNAPSHOT_CONFIG:?}" \
  --evidence-parent "${BIM_LW2_EVIDENCE_PARENT:?}" \
  --run
```

统一 wrapper 内部只有在 before state 已经原子发布并复核后，才允许按下列固定形式注册收尾。`INT/TERM/HUP` 只负责返回非零退出码，唯一的 `EXIT` trap 负责按当前 state 尝试 `--after`；它不得生成候选 READY summary：

```bash
FORMAL_BEFORE_READY=true
finalize_formal_integrity() {
  # 使用已经冻结的 state 与本次绝对 receipt 路径执行 --after；失败保持非零。
  :
}
trap finalize_formal_integrity EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
trap 'exit 129' HUP
```

该 wrapper 必须按下列不可交换的顺序执行，并用契约测试证明在每一个中断点都不会生成 READY summary：

1. 创建 run-owned `0700` 证据目录，生成并原子持久化工具链回执，再按第 5.2 节验证 MainAgent 签名 IAM 回执。两份回执的绝对路径/SHA 必须传给后续所有子步骤。
2. 原子发布 before 回执和 state，验证 state 身份后设置 `FORMAL_BEFORE_READY=true`；注册分离的 `INT/TERM/HUP` 非零退出 trap 与唯一 `EXIT` 收尾 trap。
3. 用回执中的 Docker、Java/JAVA_HOME、Node、pnpm、Maven wrapper 绝对路径运行 E0/E1/E2/E3A 和候选组合回归。这一步只能原子生成 `candidate-execution-receipt.json`，禁止输出 `BIM_LW2_IFC_ENGINE_CANDIDATE_READY`。
4. 清理当前 run-id 的容器、数据库、bucket、临时票据、JAR 进程、浏览器与目录，原子发布 cleanup receipt。
5. 执行同一 state 的 `--after --receipt <absolute-path>`；单独验证命令返回值、JSON 语义、stdout/文件 SHA-256、run-id、state 身份、`FINAL_STATE_UNCHANGED`、`provesNoTransientWrites=false`、`eligible=false` 和 `NOT_RELEASED`。原子持久化或任一校验失败必须使整个 wrapper 失败，不得被后续命令的状态覆盖。
6. 只在 `--after` 已落盘并通过后，才使用 `/bin/bash -p "$REPO_ROOT/scripts/dev/create-bim-lw2-engine-build-manifest.sh"` 产生 `0600` no-clobber 原子 build manifest；manifest 必须绑定 execution、cleanup、before/after、工具链和 IAM 回执的绝对路径/SHA。
7. 最后再进入 finalize：重新计算 execution receipt、after receipt 和 build manifest 的 SHA-256，与调用参数比较，然后以 `0600` no-clobber 原子发布 `summary.json`。summary 必须同时记录 `candidateExecutionReceiptPath/Sha256`、`formalAfterReceiptPath/Sha256`、`buildManifestPath/Sha256`、`iamReceiptPath/Sha256`、`toolchainReceiptPath/Sha256`、`releaseState=NOT_RELEASED`、`eligible=false` 和 `provesNoTransientWrites=false`。只有这一步可输出候选 READY。
8. 若 2–5 之间发生信号或失败，只由 `EXIT` trap 尝试未完成的 `--after`；任何收尾路径都不生成 manifest 或最终 summary。如果 `--after` 已完成但 manifest/finalize 失败，保留已持久化回执用于审计，但状态仍是 `NOT_READY / NOT_RELEASED`。

门禁输出：`BIM_LW2_IFC_ENGINE_CANDIDATE_READY / NOT_RELEASED`。Windows 离线或未验收不阻塞这个状态，但报告必须明确 `rvtBridgeState=NOT_VALIDATED`。

### Task E5-F：冻结完整引擎候选

责任：INTEGRATOR、REVIT-BRIDGE

在已冻结 IFC 候选基础上，额外要求 E4 使用两份真实 RVT 通过：节点身份、租约/心跳、RVT→IFC、同一 IFC 管线、MinIO 回传、失败清理和 Windows 本地零长期副本。重新运行全组合回归、失败注入、正式环境最终状态守卫，并以 `--profile full` 生成新的构建清单。E3B 仍是独立的多 Provider 资格门禁，不因 RVT Bridge 完成而自动通过。

门禁输出：`BIM_LW2_FULL_ENGINE_CANDIDATE_READY / NOT_RELEASED`。

### Task E5-H：交付 MainAgent 的窄包

IFC 候选和完整引擎候选分别生成独立交接包，不允许用后一阶段未完成阻塞前一阶段已经真实完成的交付。每个交付包包含：

1. 干净分支、固定提交顺序和 build manifest。
2. 每笔提交的文件所有权和可回滚边界。
3. 候选 Flyway 与交接时 main 编号重算方法；绝不改写已执行迁移。
4. OpenAPI/TypeScript 生成结果和差异说明。
5. OCI 镜像 digest、SBOM；完整候选另含 Windows agent 制品哈希和签名信息。
6. 对应 IFC 或 RVT/Viewer/失败注入/性能/安全证据。
7. 对象化 Port、项目权限、DataHub 业务编码和三端接入说明。
8. 所有功能开关默认关闭、灰度规则、监控、回滚和候选数据清理步骤。
9. 正式环境前后已观察指纹的机器比较证据：只可声明两次已观察最终状态一致、当前未发布且 Worker 仍关闭；必须同时记录 `transientQueueActivity=NOT_ASSERTED`、`transientMinioWrites=NOT_ASSERTED` 和 `provesNoTransientWrites=false`，不得声称期间绝对“未入队”或“未修改正式 MinIO”。

MainAgent 只负责重新计算迁移编号、实现正式对象化 Adapter、合入 main 和独立发布裁决；交接动作本身不得开启 Worker 或写正式环境。

## 12. 建议提交顺序

| 顺序 | 建议提交 | 不应夹带 |
| ---: | --- | --- |
| 1 | `docs: plan BIM-LW2 engine continuation` | 功能代码 |
| 2 | `chore(bim-lw): integrate frozen V82 foundation` | G1、Viewer |
| 3 | `chore(bim-lw): replay G1 candidate with workers off` | 新功能 |
| 4 | `fix(bim-lw): isolate exact object storage access` | Viewer UI |
| 5 | `test(bim-lw): revalidate two IFC artifact packages` | 正式入队 |
| 6 | `feat(bim-lw): add secured Viewer session and assets` | Provider 回退 |
| 7 | `feat(bim-lw): deliver unified IFC Viewer core` | Revit Bridge |
| 8 | `feat(bim-lw): add capability-based provider routing` | 正式开关 |
| 9 | `feat(bim-lw): add controlled Revit Bridge` | 正式 Windows 凭据 |
| 10 | `docs(bim-lw): hand off engine candidate for platform binding` | 未提交报告、临时密钥 |

任何一笔提交未通过它自己的聚焦测试时，不得进入下一笔。

## 13. 停止与回滚条件

出现以下任一情况立即停止当前批次：

- 候选访问或修改了正式数据库、正式 MinIO 产物前缀或正式 `8080`。
- Worker/Retry 在未批准时实例化、claim 或写入任务台账。
- 源 revision/object version/checksum 不一致，但 attempt 仍继续转换或发布。
- 任一 8+1 槽位缺失或校验错误，但系统仍显示 READY。
- Viewer 绕过项目成员、BIM 权限、当前 revision 或 READY 指针验证。
- 浏览器、日志或 OpenAPI 暴露物理存储坐标或凭据。
- 中间 IFC 或轻量化产物在 Windows 本地超过保留时间且无可追溯清理状态。
- 候选引擎只有一个合格 Provider，却宣称已完成多引擎回退。

回滚时优先回退当前窄提交或关闭候选入口。不删除已验证的不可变候选产物，只根据 run-id 清理明确的 staging、临时容器和临时账号。

## 14. 每日状态报告口径

每次状态更新必须分开：

- 已写入代码。
- 聚焦测试通过。
- 全模块/全 Reactor 通过。
- 真实 IFC/RVT/Viewer E2E 通过。
- 引擎候选已完成。
- 已绑定正式平台。
- 已灰度或已正式发布。

前一级证据不能冒充后一级。候选阶段所有报告必须保留 `WORKER_OFF / NOT_RELEASED`。
