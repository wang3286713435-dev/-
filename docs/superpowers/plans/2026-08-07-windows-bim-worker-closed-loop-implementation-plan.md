# 卓羽 Windows 一站式 BIM Worker 闭环实施计划

- 日期：2026-08-07
- 来源规格：`docs/superpowers/specs/2026-08-07-windows-bim-worker-closed-loop-design.md`
- 规格状态：`USER_APPROVED`
- 计划分支：`codex/bim-lw2-e1-exporter-20260807`
- 计划起点：`142bce3a`
- formal V86 基线：`1f0c79c47138fe82d83939d3b2046c9bf28db554`
- 当前状态：`IMPLEMENTATION_PLANNED / WINDOWS_W0_OBSERVED / NODE_PREPARATION_REQUIRED / WORKER_OFF / NOT_RELEASED`
- 发布裁决：本分支只交付实现、候选制品和验收证据；MainAgent 仍负责合入 main、迁移和正式灰度

## 1. 本计划完成后的真实结果

本计划的终点不是“Windows 上能运行一个转换脚本”，而是平台可控制、可恢复、可审计的
完整闭环：

```text
DataHub 冻结精确 RVT/IFC 版本
→ Windows 主动领取任务
→ 公司内网分段下载
→ Revit 或 WSL2 转换
→ 8+1 产物上传公司 MinIO
→ 服务端复读并原子发布 READY
→ DataHub / Collab / 小程序共用 Viewer
→ 服务端允许后 Windows 才清理本地副本
```

Windows 的“Node Service”是工作站节点服务，不是 Node.js。首版建议使用 .NET Worker
Service 作为 Windows Service，因为它能稳定管理 Windows Job Object、证书存储、任务计划
和 WSL2；Revit Bridge 继续使用与目标 Revit 版本兼容的 .NET Framework 插件。

本计划完成后应同时具备：

- 两份指定 IFC `18497/18498` 从 DataHub 精确源重新生成并发布完整 8+1；
- 两份真实 RVT 完成 `RVT job → 派生 IFC → IFC child job → 8+1`；
- 中间 IFC 与 8+1 都只以 MinIO 不可变对象为正式副本；
- Windows 断网、重启、SSH 断开、租约丢失或进程崩溃后不会重复或迟到发布；
- 三端只读取同一 READY 指针，文件改名/移动不破坏绑定，新 revision 自动产生新链路；
- Worker、Retry、RVT Bridge、传输和上传功能默认关闭，不能因构建通过自动上线。

## 2. 不变约束

1. DataHub 是唯一控制面和台账事实源；Windows 不直连 MySQL，也不复制对象化 SQL。
2. Windows 不得到 bucket、object key、NAS 路径、永久 MinIO 凭据或员工登录令牌。
3. job 创建后源版本不可改变；RVT 和派生 IFC 必须是两个不可变 job。
4. 传输、转换、上传、发布和清理都绑定 `attempt + node + leaseEpoch + fencingToken`。
5. 8 个业务槽位加 1 个 manifest 缺一不可；残缺包不得 READY。
6. 工作区清理必须等服务端明确返回 `CLEANUP_ALLOWED`，不能把“进程退出 0”当发布成功。
7. 一切功能按 Red → Green → Refactor 小步实现：一次只写一个失败测试和最小修复。
8. 每笔提交只覆盖一个可独立回滚的能力；禁止把迁移、Windows 安装和正式开关混成一笔。
9. Gate W0/W1 使用隔离或只读资源；W2/W3 真实源的选择与读取必须生成精确身份回执。
10. MainAgent 未另行批准前，正式 `8080`、正式数据库和正式 Worker/Retry 保持不变。

## 3. 环境与资源边界

| 环境 | 用途 | 边界 |
| --- | --- | --- |
| 当前干净 worktree | 计划与候选实现 | `/private/tmp/zhuoyu-bim-lw2-e1-exporter-20260807` |
| Windows 工作站 | 正式目标节点的 W0-W5 验收 | 只通过密钥 SSH 运维；业务文件走 DataHub HTTPS |
| 隔离 MySQL 8.4 | fresh/upgrade/并发/恢复验证 | 使用 run-id 独立 schema，结束后精确清理 |
| 隔离 MinIO 前缀 | 传输和产物候选 | run-owned staging，禁止写正式 READY 前缀 |
| 隔离统一 JAR | OpenAPI、票据、领取和发布联调 | 优先 18184；占用时不抢占，换 run-id 备用端口 |
| 正式 8080/数据库/MinIO | 只读最终状态复核 | 不启停、不迁移、不写入、不借正式凭据跑候选 |

每次重型 Gate 都必须生成 run-id、精确 PID/容器/工作目录清单。清理只能使用该清单，不能按
端口或模糊名称批量停止其他任务。

## 4. 任务依赖图

```mermaid
flowchart TD
  S["书面规格 USER_APPROVED"] --> W0["W0 Windows 只读能力基线"]
  W0 --> B0["B0 冻结 main 与迁移基线"]
  B0 --> C0["C0 跨主机合同和节点身份"]
  C0 --> D0["D0 精确源票据与 Range 网关"]
  C0 --> N0["N0 Windows Node Service 安全内核"]
  D0 --> W1["W1 内网下载闭环"]
  N0 --> W1
  W1 --> U0["U0 分片上传与服务端复读"]
  N0 --> I0["I0 WSL2 IFC Worker 适配"]
  I0 --> I1["I1 8+1 产物与语义门禁"]
  U0 --> P0["P0 READY CAS、outbox 与清理回执"]
  I1 --> P0
  P0 --> W2["W2 两份真实 IFC"]
  W2 --> R0["R0 Revit Bridge 合同与安全代理"]
  R0 --> R1["R1 派生 IFC 台账与 child job"]
  R1 --> W3["W3 两份真实 RVT"]
  W2 --> V0["V0 三端 READY/Viewer 接入"]
  W3 --> V0
  V0 --> W4["W4 三端真实验收"]
  W4 --> W5["W5 24h、并发与灰度证据"]
  W5 -. "MainAgent 单独批准" .-> LIVE["正式开启 Worker"]
```

## 5. 文件所有权与并行规则

| Owner | 责任 | 主要目录 |
| --- | --- | --- |
| INTEGRATOR | main 重基、Flyway、统一 JAR、开关、最终冲突 | `backend/delivery-app/**`、迁移、`application.yml` |
| CONTROL-PLANE | node/job/attempt/lease/领取/恢复/准入 | `backend/delivery-visualization-adapter/**/bimlw/node/**`、`application/**` |
| TRANSFER | 精确源 ticket/session/Range 和受限 I/O | 新 `.../bimlw/transfer/**`、对应 Controller |
| ARTIFACT | multipart、staging、复读、READY、清理许可 | 新 `.../bimlw/artifact/**`、既有 publication Port |
| WINDOWS-NODE | Windows Service、Job Object、DPAPI、工作区、WSL helper | 新 `workers/windows-bim-node/**` |
| REVIT-BRIDGE | Revit 插件、命名管道、IFC 导出证据 | 新 `workers/revit-bridge/**` |
| IFC-RUNTIME | WSL2 容器封装与现有 IFC 8+1 管线复用 | `.../bimlw/runtime/**`、`workers/windows-bim-node/wsl/**` |
| CONTRACTS | Java/OpenAPI/Windows DTO 和错误码 | `delivery-shared/**/bimlw/**`、`packages/platform-contracts/**` |
| VIEWER/CLIENTS | DataHub、Collab、小程序同一 READY 接入 | 三端现有 BIM 模块，不复制任务台账 |

`application.yml`、`SecurityConfig`、Flyway 和公共 OpenAPI 是高冲突文件，只由 INTEGRATOR
在检查点串行修改。其他 Owner 先通过 Port 交付，禁止为了并行直接改高冲突文件。

建议的新模块边界为：

- `backend/delivery-shared/**/contract/bimlw/worker/**`：跨主机合同；
- `backend/delivery-visualization-adapter/**/bimlw/node/**`：节点、领取和心跳；
- `.../bimlw/transfer/**`：ticket、session 与 Range；
- `.../bimlw/artifact/upload/**`：远程 multipart staging；
- `.../bimlw/cleanup/**`：远程清理许可与 ACK；
- `.../bimlw/workflow/**`：RVT workflow、派生 IFC 与 child job；
- `workers/windows-bim-node/**`：Windows .NET Worker Service；
- `workers/revit-bridge/**`：Revit Agent/Add-in/Exporter。

V86 的 `visualization_bim_lw_local_attempt_cleanup` 只描述“DataHub 服务器本机目录”的清理
义务，不能复用成 Windows 远程清理协议。Windows 必须使用新建的 node/attempt 绑定清理许可和
ACK 台账，避免服务端把自己的本地路径语义错误套到另一台机器。

## 6. Gate W0：Windows 只读能力基线

责任：INTEGRATOR + WINDOWS-NODE

### Task W0-1：确认目标主机与 SSH 身份

1. 从现有 SSH config、known_hosts 和设备交接记录确认目标别名/IP，不能凭旧记忆误连 SmartBI。
2. 只允许 `BatchMode=yes` 的密钥登录；不尝试聊天中出现过的密码，不枚举账号。
3. 记录主机指纹、目标账户类型和网络位置；不输出用户名、home 路径或密钥内容到公开日志。

门禁：能证明连接的是 BIM/Revit 工作站，而不是其他 Windows 服务器。

### Task W0-2：只读采集硬件与系统

采集 Windows build、CPU、RAM、GPU/VRAM、磁盘容量/文件系统/BitLocker、时钟同步、可用电源状态、
OpenSSH、WSL2 发行版、Docker/Podman、Revit 与 IFC Exporter 版本、任务计划和现有服务。所有命令
均为只读；本阶段不安装、不启用 Windows 功能、不创建用户/证书/服务/任务。

输出：`handoff/windows-bim-worker/windows-w0-capability-report-<date>.md` 与脱敏 JSON 摘要。

### Task W0-3：W0 裁决

按能力分别标记：

- `IFC_OPEN_SOURCE_READY / NEEDS_INSTALL / BLOCKED`；
- `REVIT_BRIDGE_READY / NEEDS_LOGIN_OR_LICENSE / BLOCKED`；
- `BITLOCKER_READY` 或带负责人书面决定编号的 `BITLOCKER_RISK_ACCEPTED`、
  `WSL2_READY`、`SSH_KEY_ONLY_READY`；未配置决定编号时仍失败关闭；
- 可安全使用的工作盘、RAM/CPU/GPU 水位和首版并发。

未知项必须保留 `NOT_MEASURED`，不能用 Mac/Linux 的结果代替 Windows 证据。

## 7. B0：集成基线与迁移

### Task B0-1：重核 main

1. 读取开始实施时最新已验收 main、正式 release manifest 和最高 Flyway。
2. 比较 V86 候选与 main 的 job/attempt/READY/准入/清理/Viewer 文件交集。
3. 创建本地可恢复备份指针，再把本分支重放到最新 main。
4. 若迁移号已变化，使用最新空闲版本；绝不预占或改写已执行 V67-V86。

### Task B0-2：新增 provider-neutral 结构

先以 MySQL 集成测试锁定，预计只追加：

- worker node、node certificate/rotation、capability snapshot；
- transfer ticket/session 摘要和消费台账；
- artifact upload session/part/verification；
- RVT workflow、derived IFC 与 child job 关联；
- cleanup authorization/ack；
- 必要的 outbox 事件和唯一约束。

每张表必须带项目/模型/revision/job/attempt 身份和状态机约束；设备证书、票据和 fencing token
只存摘要。fresh 与“正式当前版本 → 新版本”两条 MySQL 8.4 升级链都必须通过。

迁移建议拆成三个追加批次：节点/证书/claim/transfer，multipart/cleanup，RVT workflow/
derived IFC/outbox。编号只在重基最新 main 后确定，不在计划中预占 V87。

### Task B0-3：选择性迁移旧 Revit 候选

以干净历史副本
`/Users/vc/.codex/worktrees/bim-lw-v67/数字化交付平台/workers/revit-bridge` 作为只读取材源，
不整体 cherry-pick 旧分支。可移植 Job Object、ACL/重解析点/路径越界、原子文件、Revit
打开/导出/关闭和 IFC 映射校验；必须重写旧 `REVIT_LOCAL_V1`、内存控制面、文件轮询、本地
Path 上传和 Linux `openat/unlinkat` 假设。每段复用代码都先用现行 V84/V86 身份合同写迁移测试。

## 8. C0：跨主机合同与节点身份

### Task C0-1：冻结合同

按 TDD 逐一新增：

- node registration、capability、heartbeat、drain；
- claim/renew/cancel/final-status；
- export ticket exchange、Range session；
- multipart create/part complete/finalize；
- publication status、cleanup authorization/ack；
- RVT workflow 与 derived IFC 状态。

合同不得包含 bucket、object key、NAS 路径、数据库 ID、员工 token 或可重放明文凭据。

### Task C0-2：mTLS 与证书轮换

1. 节点只接受设备身份，不复用员工会话。
2. 证书绑定 nodeId、允许能力和短重叠轮换窗口。
3. 吊销、过期、时钟漂移、Agent 版本过旧或硬件水位不合格时拒绝 claim/transfer/upload。
4. 所有日志只记录 nodeId、attemptId 和凭据摘要。

门禁：跨节点、跨 attempt、过期、重放、吊销和旧 lease 均返回稳定错误码。

## 9. D0/N0/W1：内网源文件传输闭环

### Task D0-1：服务端 exact-source transfer facade

在 DataHub 内部复用 `ObjectificationReadPort.describe/openRange` 与既有 exact-source grant：

1. 一次性 ticket 只能兑换一次；
2. session 绑定签发实例、attempt/node/精确 physical version；
3. 每段最多 64 MiB，只支持从 0 开始的严格顺序单 Range；
4. 每段重验 RUNNING、lease、node、fencing 和源漂移；
5. 使用独立有界 I/O 池和并发额度，超限返回可重试背压；
6. 传输流式转发，禁止把完整模型载入 JVM 内存。

session 不可在负载均衡实例间漂移；请求若没有回到签发实例、该实例重启或设备证书被撤销，
session 必须失效并由 Worker 重新申请，不能序列化 JVM 内的 raw exact-source grant。

### Task N0-1：Windows Node Service 安全内核

新增 .NET Worker Service：

- 配置和设备证书从 Windows Certificate Store/DPAPI 读取；
- claim/heartbeat 使用单飞控制，租约丢失立即取消本地进程树；
- 工作区按 attempt 私有化，使用 NTFS ACL 与原子状态文件；
- Windows Job Object 负责子进程树终止；
- Slot Manager 初始 RVT=1、IFC=1、download=2、upload=2；
- 内存或工作盘剩余低于 20% 时自动 DRAINING；
- 开机恢复时先问 DataHub，不依赖本地“上次成功”判断。

### Task N0-2：顺序 Range 下载

1. ticket 通过 stdin/继承管道进入下载器，不出现在 argv/env/PowerShell history。
2. 写入 `.part`，校验总大小、SHA-256、RVT/IFC 头，再 fsync/FlushFileBuffers 和原子改名。
3. 中断、少读、乱序、session 变化后丢弃 `.part` 并从头重新签发；禁止拼接不同 session。

### Gate W1

在隔离 JAR/MinIO 上覆盖：正常、断流、过期、重放、跨项目、撤权、租约漂移、checksum 错、
64 MiB 边界、I/O 背压、服务重启和 Windows 重启。Windows 配置、日志和进程列表中不得出现
bucket/key/数据库凭据/明文 ticket。

## 10. U0/I0/I1/P0：IFC 8+1 与发布

### Task I0-1：WSL2 helper

- 在专用 WSL2 ext4 目录创建 attempt；不在 `/mnt/c`、`/mnt/d` 或 `\\wsl$` 上转换；
- 固定 digest 的 IfcOpenShell/BIM Fragments 容器，无网络、只读根、非 root、cap-drop、资源限制；
- helper 只接收白名单结构化输入，不能执行任意命令；
- Windows Job Object 与 WSL helper 共同处理取消、超时和孤儿进程。

### Task I0-2：复用现有 IFC runtime

将 Windows host adapter 接到既有 provider-neutral Port，不复制 Linux `/proc/pidfd` 实现。
Linux 与 Windows 共享 manifest、语义校验和发布合同，但分别提供宿主生命周期证明。

### Task I1-1：8+1 生成与验证

逐项验证：`model.frag`、properties、relations、component-index、model-metadata、quality-report、
thumbnail、preview 与 manifest。构件数量、GlobalId/sourceNativeId、bbox、单位、关系和摘要必须
交叉一致；JSON 设深度/条目/字节上限，图片和 fragment 也设硬上限。

### Task U0-1：multipart 上传

- session 绑定 attempt/node/lease/slot；
- 每一 part 校验编号、大小和摘要，重复完成幂等；
- 写入 run-owned staging，Windows 不知道 MinIO 坐标；
- finalize 前再次验证所有槽位和总量，失租后停止接收。

### Task P0-1：服务端复读与 READY

1. 服务端从 MinIO 重新读取并验证，不相信 Windows manifest 声明。
2. 复用既有 publication repository 的 READY CAS/current-previous/outbox 事务。
3. 迟到 attempt、旧 revision、旧 fencing 或已取消 workflow 均不能覆盖 READY。
4. 只有 CAS/outbox 成功后创建 `CLEANUP_ALLOWED`；cleanup ack 幂等且可追踪。

### Gate W2

冻结并使用：

- file 18497 / object version 11458 / 34,639,036 bytes /
  `77d1872ecc1def057afc3c73e873d65eb8429d8b64b272fa96094cbb3dc3acf1`；
- file 18498 / object version 11459 / 35,589,609 bytes /
  `c6a4ead6127e60df880434907865dda11441e03565645f0f9c9d3e99d1e25de9`。

两份必须在本次 Windows run 重新下载、重新生成、上传隔离 MinIO、服务端复读、发布候选、
Range 打开 Viewer 并导出构件清单；历史产物不计。Gate 结束后按 run-id 清理隔离资源。

## 11. R0/R1/W3：RVT 两作业链

### Task R0-1：Revit Bridge 合同

1. Node Service 通过 ACL 限定命名管道向交互式 Bridge Agent 发任务。
2. Agent 只接受签名且绑定 attempt 的固定导出请求，不能接受任意路径/命令。
3. 使用 W0 实机确认后冻结的 Revit/.NET Framework、合法授权和固定 Autodesk IFC Exporter
   版本/设置；旧候选的 Revit 2020 build 与默认 `Document.Export` 不能直接当正式版本。
4. 首批 RVT fail-closed 拒绝包含 Revit Link 的模型；先挑两份无链接真实样本跑通，不能为
   通过验收而放宽链接模型安全门禁。
5. 输出 Revit/Exporter 版本、设置摘要、源 SHA、IFC SHA/size/header 和脱敏失败摘要。
6. Bridge Agent 由通用、可安装/卸载的 Task Scheduler 配置在专用 Worker 桌面会话启动；
   不硬编码用户、模型 ID、路径或密码。Node Service 与 Agent 通过具备 ACL/身份握手的命名
   管道通信，不复用旧候选的 inbox/result 文件轮询。

### Task R1-1：派生 IFC 与 child job

- 上游 `REVIT_BRIDGE` job 精确绑定 RVT revision；
- 导出 IFC 先经 upload gateway 写入 MinIO 并登记 immutable derived object；
- 一个幂等 outbox 事件创建精确绑定 derived IFC 的 `IFC_OPEN_SOURCE` child job；
- 两个 job 独立 lease/attempt/fencing，workflow 只负责用户可见聚合；
- 取消、RVT revision 漂移或派生对象校验失败时不创建/不发布 child READY。

### Gate W3

由 DataHub 台账选择一小一大两份 active、已对象化 RVT，冻结 file/revision/object version/
size/SHA 到 run receipt。完整验证 RVT→派生 IFC→child IFC job→8+1→READY、IFC 下载、
RVT 更新重新生成、Windows 重启恢复和本地零长期副本。

## 12. V0/W4：三端接入

### Task V0-1：DataHub 模型详情

显示源 revision、派生 IFC、任务阶段、失败摘要、缩略图、预览图、下载 RVT/IFC 和 Viewer；
不存在或无权限时不显示假按钮。文件改名/移动后通过 file/revision/object identity 继续绑定。

### Task V0-2：Collab 与小程序

两端只消费同一模型 DTO、READY 指针和 Viewer ticket；不复制 job/产物台账。微信端继续使用
安全 web-view，移动 Web 只作为 Viewer/大文件回退，不另建轻量化业务。

### Gate W4

覆盖三端同一模型打开、构件清单、旋转/平移/缩放/重置/隐藏/拾取/线性爆炸、撤权、跨项目、
新 revision、文件改名移动、节点重启、启动码重放以及 iPhone/Android 真机。

## 13. W5：容量、运行与灰度

1. 并发 1 连续运行 24 小时，记录 CPU/RAM/磁盘/下载/上传/转换耗时、租约和孤儿进程。
2. 两份不同 IFC 并发，满足无 OOM、无租约丢失、无重复 READY、无残留容器、资源余量≥20%。
3. 只有并发测试通过才允许 IFC slot 从 1 调到 2；RVT 首版始终为 1。
4. 演练节点 DRAINING、证书轮换、DataHub 重启、Windows 重启、WSL 崩溃、Revit 崩溃、
   上传确认丢失和 cleanup ack 重放。
5. MainAgent 核对证据后再单独批准 `2 → 20 → 100 → N`；本计划不会自动入队全平台。

## 14. 测试矩阵

| 层级 | 必测内容 |
| --- | --- |
| Java 单元 | ticket/session、node/lease/fencing、RVT workflow、upload、READY、cleanup |
| MySQL 8.4 | fresh/upgrade、唯一约束、并发 claim、迟到发布、outbox、派生 IFC child job |
| .NET 单元 | 状态机、DPAPI 配置、Range 下载、checksum、Slot Manager、恢复、清理 |
| Revit Bridge | 管道 ACL、签名请求、固定导出配置、链接模型拒绝、Agent 断线 |
| WSL2 | ext4 路径、无网络/非 root/资源限制、取消、超时、孤儿清理、8+1 |
| 安全 | 跨项目/节点/attempt、重放、泄露扫描、旧 lease、证书吊销、路径穿越 |
| 真实 E2E | W1 传输、W2 两 IFC、W3 两 RVT、W4 三端、W5 24h/并发 |

每次 Red-Green-Refactor 必须保留测试名称和失败原因；不能批量先写所有实现再补测试。

## 15. 建议提交顺序

1. `docs: plan Windows BIM worker closed loop`
2. `test: define Windows worker and transfer contracts`（RED）
3. `feat: add node identity and control-plane contracts`（GREEN）
4. `feat: add exact-source transfer gateway`
5. `feat: add Windows node service safety core`
6. `feat: add Windows WSL2 IFC host adapter`
7. `feat: add multipart artifact gateway and cleanup receipt`
8. `test: verify two exact IFC Windows E2E`
9. `feat: add Revit bridge and derived IFC workflow`
10. `test: verify two exact RVT Windows E2E`
11. `feat: expose shared model status and downloads to three clients`
12. `docs: record W0-W5 evidence and MainAgent handoff`

每笔提交在创建前只暂存其明确文件，不使用 `git add -A`。

## 16. 证据与最终交接

每个 Gate 的机器可读 summary 至少记录：run-id、Git/JAR/Agent/Bridge/镜像摘要、节点能力、
精确源身份、实际测试数、跳过/失败数、MinIO staging、最终 READY、清理结果、开始/结束时间、
正式最终状态 before/after 以及 `releaseState=NOT_RELEASED`。

最终交接给 MainAgent：

- 固定 Git SHA 与提交顺序；
- Flyway/OpenAPI/Windows Agent/Revit Bridge/WSL 镜像摘要；
- W0-W5 summary、日志脱敏扫描、SHA256SUMS；
- 安装/升级/排空/证书轮换/回滚手册；
- 未完成项和 `NOT_MEASURED` 指标；
- 明确的 Worker/Retry/Bridge/transfer/upload 默认关闭证据。

只有 MainAgent 完成最新 main 重放、正式备份、迁移、制品一致性和灰度裁决后，状态才可从
`FULL_WINDOWS_WORKER_CANDIDATE / NOT_RELEASED` 变为正式可用。
