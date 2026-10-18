# 卓羽 Windows 一站式 BIM Worker 闭环设计

**日期：** 2026-08-07

**状态：** `USER_APPROVED`

**适用系统：** DataHub、Collaboration、微信小程序、BIM-LW V2、公司 MinIO

**目标宿主：** 公司内网 Windows 工作站

## 1. 决策与目标

公司当前不以租用高性能 Linux 服务器作为轻量化上线前置条件。正式主 Worker
改为公司内网 Windows 工作站，同一物理节点承载两条能力：

1. 原生 Windows Revit Bridge：`RVT → IFC`；
2. WSL2 受限容器：`IFC → BIM-LW V2 8+1 轻量化包`。

DataHub 继续作为唯一控制面和数据事实源：创建任务、锁定精确源版本、签发短时传输
会话、维护租约和心跳、校验产物并原子发布 READY。Windows 不直连 MySQL，不持有
永久 MinIO 凭据，不根据文件名或目录路径自行推断模型身份。

本规格的验收终点是一个可重复的真实闭环：

```text
DataHub 精确模型版本
→ 公司内网下载
→ Windows 转换
→ 8+1 语义校验
→ 公司内网上传
→ MinIO 不可变产物
→ READY 原子发布
→ DataHub / Collab / 小程序共用 Viewer
→ Windows 收到清理回执后删除本地工作区
```

## 2. 本批范围

### 2.1 必须完成

- Windows 节点注册、能力上报、租约、心跳、取消、恢复和节点暂停。
- DataHub 内网精确源传输网关，不暴露 bucket、object key、NAS 路径或永久 URL。
- IFC 的 IfcOpenShell 证据阶段、BIM Fragments 转换和完整 8+1 产物。
- RVT 经合法 Revit 导出 IFC，中间 IFC 回传 MinIO，再复用同一 IFC 管线。
- 分片上传、服务端校验、候选发布、READY CAS、outbox 和跨端刷新。
- 本地工作区隔离、重启恢复、失败清理和磁盘水位保护。
- SSH 密钥运维、Windows 自动启动、健康检查和证据导出。
- 至少两份真实已对象化 IFC 和两份真实已对象化 RVT 的端到端验收。

### 2.2 不在本批实现

- 不把 Windows 改造成 MySQL、MinIO 或 DataHub 服务器。
- 不向公网开放 Worker、Revit、Docker、WSL2 或 MinIO 端口。
- 不让 SSH 会话承担任务领取、租约或文件传输。
- 不允许 Worker 自行扫描 DataHub 文件、复制 SQL 或创建第二套模型台账。
- 不启用葛兰岱尔作为正常 Provider；它只保留既有兼容记录，不消耗试用额度。
- 不因 Windows 闭环通过而自动批量入队全平台模型；灰度放量另行审批。

## 3. 总体架构

```mermaid
flowchart LR
    U["DataHub / Collab / 小程序"] --> C["BIM-LW V2 控制面"]
    C --> Q["job / attempt / lease / admission"]
    C --> X["内网源文件传输网关"]
    X --> O["ObjectificationReadPort"]
    O --> M["公司 MinIO"]

    W["Windows Node Service"] -->|"主动 HTTPS 领取、心跳"| C
    W -->|"短时会话分段下载"| X
    W --> R["Revit Bridge Agent"]
    W --> I["WSL2 IFC Worker"]
    R -->|"RVT 导出"| F["中间 IFC"]
    F --> I
    I --> P["8+1 轻量化包"]
    P -->|"短时分片上传"| A["DataHub 产物上传网关"]
    A --> M
    C -->|"服务端复核后发布"| V["READY Viewer"]
```

控制面与执行面分离。可以把 DataHub 理解为“调度员和保管员”，Windows 是“加工
车间”。车间只能加工调度员明确交给它的那一个版本，不能自行翻阅整个仓库。

## 4. Windows 节点组成

### 4.1 Zhuoyu BIM Node Service

以专用本地服务账户运行，职责为：

- 向 DataHub 主动注册和续约节点；
- 报告操作系统、Agent 构建、CPU、内存、磁盘、Revit、IFC Engine 和容器镜像摘要；
- 长轮询领取已获准任务并维护 lease/heartbeat/fencing token；
- 创建 attempt 私有工作区；
- 调用 Revit Bridge 或 WSL2 IFC Worker；
- 上传产物、等待发布/清理回执并执行本地清理；
- 开机后对残留工作区逐一向 DataHub 对账，不凭本地状态自行续跑或发布。

### 4.2 Revit Bridge Agent

Windows Service 运行在 Session 0，不能假装具备交互式 Revit 桌面。RVT 能力采用两
进程结构：

- Node Service 保持无人值守的任务、租约和安全控制；
- Revit Bridge Agent 由任务计划程序在专用 Worker 用户登录后启动，通过 ACL 限定的
  本地命名管道与 Node Service 通信。

专用桌面会话或合法 Revit 授权不可用时，节点只上报 `IFC_OPEN_SOURCE`，明确将
`REVIT_BRIDGE` 标记为离线，不阻塞 IFC 任务。

### 4.3 WSL2 IFC Worker

- 使用专用 WSL2 发行版和非 root `bimworker` 用户；
- 固定摘要的 IfcOpenShell 与 BIM Fragments 镜像；
- 容器无网络、只读根文件系统、`cap-drop=ALL`、禁止提权，并限制 CPU、内存、PID 和
  输出大小；
- 源目录只读挂载，产物目录单独可写；
- 任何迟到、丢失租约或 fencing token 漂移的结果都不能上传或发布。

IFC attempt 的源和工作目录保存在 WSL2 专用 ext4 VHDX，不直接在 `/mnt/c`、`/mnt/d`
或 `\\wsl$` 上运行容器。Node Service 通过受控 WSL helper 启动作业，短时传输票据只经
继承管道/标准输入进入 helper，不出现在进程参数、环境变量或 PowerShell 历史中。

RVT attempt 使用 BitLocker NTFS 私有目录交给 Revit。导出的 IFC 先上传并由 DataHub 登记
为不可变派生对象；后续 IFC child job 再通过内网精确源网关把它下载到 WSL2。虽然多一次
内网传输，但避免把未经平台登记的 Windows 临时文件直接当作轻量化权威源。

现有 Linux `/proc + pidfd + rootless Podman` launcher 继续作为未来 Linux Provider 的
验收实现，不作为 Windows 主节点的硬门禁。Windows 另行使用 Job Object、进程树句柄、
NTFS ACL 和 WSL2 容器生命周期形成等价保护，不能把 Linux PASS 冒充 Windows PASS。

## 5. 精确源下载

### 5.1 唯一事实源

DataHub 按 job/attempt 从权威台账解析并冻结：

- project、model、file、revision；
- source revision object、source object version；
- storage object、physical object version；
- size、SHA-256、MIME、RVT/IFC 格式；
- lease epoch、fencing token 摘要和 Worker node identity。

Windows 不能上传上述身份后要求 DataHub“相信它”，也不能用文件名或路径代替 ID。
DataHub 内部继续复用 `ObjectificationReadPort.describe/openRange`，不复制对象化 SQL。
传输网关使用独立的受限 I/O 线程池和并发额度，逐段流式转发，不把完整 RVT/IFC 读入
JVM 内存，也不占用普通员工页面请求的无限连接。达到带宽或并发上限时返回可重试的
背压响应，由 Worker 延迟重试而不是继续挤压 DataHub。

### 5.2 传输票据

采用两级不透明凭据：

1. 一次性 export ticket 只负责兑换；
2. 兑换后生成短时 transfer session，允许多个顺序 Range 请求。

票据原文只返回一次，服务端只保存摘要。它绑定 attempt、node、精确物理对象版本、
动作 `MODEL_SOURCE_READ`、过期时间和最大字节数。每次 Range 都重新检查任务仍 RUNNING、
租约仍有效、节点仍匹配且精确源没有漂移。接口只在公司内网 HTTPS/VPN 暴露。

节点使用独立设备证书完成双向 TLS 或等价的强设备认证，不能拿员工 access token 代替。
transfer session 由签发它的服务实例持有 exact-source grant；服务重启、实例漂移或节点证书
撤销时 session 立即失效，Windows 必须向控制面重新申请，不能把 raw grant 序列化到接口、
数据库或另一台主机。

单段最大 64 MiB。Windows 写入 `<attempt>\\source\\*.part`，从 offset 0 严格顺序读取，
完成后校验大小、SHA-256 和 IFC/RVT 文件头，再 `fsync` 并原子改名。断流、少读、乱序
或身份变化会使本次 session 作废；重新签发后从头读取，禁止把两个不同 session 的片段
拼成一个来源不明的文件。

## 6. 转换与产物

### 6.1 IFC 路线

```text
精确 IFC
→ IfcOpenShell 解析与证据
→ BIM Fragments 几何转换
→ 构件投影、属性、关系和语义校验
→ 8+1 包
```

8 个业务槽位为：

1. `model.frag`
2. `properties.json`
3. `relations.json`
4. `component-index.json`
5. `model-metadata.json`
6. `quality-report.json`
7. `thumbnail.png`
8. `preview.png`

另有独立 manifest，记录每个槽位的大小、SHA-256、MIME、Provider、引擎版本、源版本和
构件统计。任何槽位缺失、越界或相互统计不一致，整包失败，禁止残缺 READY。

### 6.2 RVT 路线

```text
精确 RVT
→ 合法 Revit + 固定导出配置
→ 中间 IFC
→ 上传并绑定为该 RVT revision 的派生版本
→ 同一 IFC 路线生成 8+1
```

中间 IFC 必须保存到公司 MinIO，并记录 Revit 版本、IFC Exporter 版本、设置摘要、大小、
checksum 和源 RVT revision。员工在模型详情中可按权限下载原始 RVT 或派生 IFC。
RVT 更新为新 revision 后，旧 IFC/READY 保持历史不可变，新 revision 自动创建新任务，
不得覆盖旧产物。

现有 BIM-LW job 的精确源在创建后不可变化，因此不能让同一个 job 先绑定 RVT、随后
偷偷改绑中间 IFC。RVT 闭环使用一个用户可见 workflow 串联两个不可变 job：

1. `REVIT_BRIDGE` job 精确绑定原始 RVT revision，发布不可变派生 IFC；
2. DataHub 在同一事务/幂等事件中登记 `RVT revision → derived IFC object version` 关系；
3. `IFC_OPEN_SOURCE` child job 精确绑定该派生 IFC，再生成 8+1；
4. 最终 READY 同时证明原始 RVT revision、派生 IFC 版本和 8+1 来源链。

两个 job 各自拥有 lease、attempt 和 fencing token；上游被取消、替换或漂移时，下游不得
创建或发布。新增关联结构使用当时 main 的下一个空闲迁移版本，不改写 V67–V86 既有
job/attempt 的不可变源语义。

## 7. 产物上传、发布与本地清理

Windows 使用绑定 attempt/node 的短时 multipart upload session，把 8+1 和 manifest 上传到
DataHub 内网产物网关。网关通过 MinIO SDK 写入 run-owned staging，不向 Windows 返回
bucket、object key 或永久凭据。

本地工作区不能在“转换进程退出为 0”时立即删除，必须依次获得：

1. `UPLOAD_COMPLETE`：所有分片到齐；
2. `ARTIFACT_SET_VERIFIED`：服务端重新读取并核对 8+1 和 manifest；
3. `READY_PUBLISHED` 或明确的候选发布回执：CAS 成功且 outbox 已登记；
4. `CLEANUP_ALLOWED`：绑定 attempt、lease epoch 和 node 的清理许可。

收到清理许可后，只删除本 attempt 工作区中的源副本、中间文件、产物副本和临时日志；
不删除 MinIO 中的中间 IFC、不可变 8+1 或 READY 对象。清理必须可重试并回报结果。

若 Windows 重启或确认响应丢失，Node Service 先向 DataHub 查询 attempt 最终状态：

- 服务端确认已发布并允许清理：继续清理；
- 服务端确认可恢复：恢复上传或转换；
- 所有权、租约或版本无法证明：停止执行，隔离目录并请求服务端裁决；
- 磁盘使用达到 80%：暂停领取新任务并告警，绝不模糊删除未知目录。

默认要求工作盘启用 BitLocker。2026-08-10 项目负责人明确接受公司固定内网节点的短期
本地缓存风险，因此该节点允许通过显式 `riskaccept_...` 标识豁免磁盘加密；未配置标识时
仍然失败关闭，探测异常也不能被豁免。无论是否加密，attempt 目录都只能由专用 Worker
Service SID 和本机管理员访问，首批并发保持 1，收到平台清理许可后立即删除源副本、
中间文件和本地产物。成功任务不长期保留日志；失败任务只保留脱敏摘要，单任务上限
10 MiB、最长 7 天。

## 8. 并发与资源调度

首个正式闭环采用安全默认值：

| 能力 | 初始并发 |
| --- | ---: |
| RVT→IFC | 1 |
| IFC→8+1 | 1 |
| 源文件 Range 传输 | 2 |
| 产物 multipart 上传 | 2 |

RVT 与 IFC 可以流水执行，但同一台机器的总资源必须由统一 Slot Manager 管理。节点保留
至少 20% 物理内存和 20% 工作盘空间；低于任一水位即不领取新任务。

只有完成“两份不同模型同时转换”压力验收，并同时满足以下条件，IFC 并发才允许从 1
升到 2：无 OOM/崩溃、没有租约丢失、无残留容器、无重复/迟到发布、内存余量不少于
20%、工作盘余量不少于 20%。更高并发需要新的容量报告和审批。RVT 首版始终为 1，
不因 CPU 空闲自动增加 Revit 实例。

## 9. SSH 与自动运行

SSH 是运维面，不是任务数据面：

- Windows OpenSSH 仅允许公司内网/VPN 管理地址访问；
- 使用专用维护账户和密钥，关闭密码登录；
- SSH 用于安装、升级、健康检查、读脱敏日志、暂停节点和紧急恢复；
- 不通过 SSH 命令行传输源文件、上传包、票据、fencing token 或 MinIO 凭据；
- SSH 断开后，已领取任务继续由 Windows Service 运行；
- Node Service 和 WSL2 Worker 必须开机自动启动，启动失败时节点保持离线而不是误领任务；
- Revit Bridge Agent 仅在专用 Worker 桌面会话和授权均有效时声明 RVT 能力。

计划执行 Windows 更新、重启或 Revit 升级前，节点先进入 `DRAINING`：停止领取新任务，
等待活动任务完成或由 DataHub 明确取消，再允许维护。直接重启仍必须安全恢复，但不能把
“能恢复”当作跳过排空流程的理由。

## 10. 平台接入

- DataHub 模型列表显示源格式、当前 revision、派生 IFC、轻量化状态、失败摘要、缩略图、
  预览图和 Viewer 入口。
- 模型详情按权限提供“下载 RVT”“下载 IFC”；不存在派生 IFC 时不显示假按钮。
- Collaboration 和微信小程序不复制任务或产物台账，只读取 DataHub 同一 READY 指针和
  同一 Viewer 会话。
- READY Viewer 首批继续支持旋转、右键平移、缩放、重置视角、构件拾取/属性、隐藏、
  线性爆炸和构件清单。
- 文件改名、移动不影响绑定；新 revision 必须生成新派生 IFC 和新轻量化包。

## 11. 失败恢复与安全边界

- 每个 attempt 只有一个有效 lease epoch 和 fencing token；迟到节点不能发布。
- 取消、超时或失租后使用 Windows Job Object 终止对应进程树，并停止上传。
- 传输重试、转换重试和发布重试使用同一幂等 attempt，不创建重复 READY。
- Node Service 不保存平台员工密码、数据库连接、永久 MinIO 凭据或 NAS 路径。
- 节点私钥和服务密钥保存在 Windows 证书存储、Credential Manager/DPAPI；日志不得输出
  原文，私钥不得通过 SSH、环境变量或配置文件导出。
- Worker 只发起出站 DataHub HTTPS；除受限 SSH 外，不开放入站业务端口。
- Worker 被撤销、证书过期、时钟漂移、版本过旧或硬件水位不合格时，DataHub 拒绝领取。
- 设备证书支持独立轮换和撤销；新证书启用前后存在受控短重叠期，但同一 attempt 始终只
  允许一个 node identity/lease epoch 获得数据和发布权限。

## 12. 验收顺序

### Gate W0：Windows 只读基线

通过 SSH 采集但不修改：Windows build、CPU、RAM、GPU/VRAM、磁盘/BitLocker、OpenSSH、
WSL2、容器运行时、Revit/IFC Exporter、自动启动、休眠和时间同步。生成节点能力报告。

### Gate W1：内网传输闭环

使用隔离 ticket 和 MinIO 前缀验证：精确源、Range、断流、过期、重放、跨项目、checksum、
multipart 上传和确认后清理。Windows 不出现 bucket/key/数据库凭据。

### Gate W2：两份真实 IFC

固定使用已核验的 file `18497/18498` 对应精确对象版本重新生成两套 8+1，完成隔离
MinIO 回传、服务端复读、Viewer 和构件清单验收。历史产物不能替代本次重新生成。

### Gate W3：两份真实 RVT

从 DataHub 中选择两份 active、已对象化、具备 SHA/size/physical version 的 RVT：一份较小
模型验证功能，一份较大模型验证租约、超时和资源上限。冻结精确 ID 到 run receipt，完成
RVT→IFC→8+1、派生 IFC 下载和本地零长期副本。

### Gate W4：三端真实接入

DataHub、Collab 和微信小程序使用同一模型/revision/READY 打开 Viewer；撤权、更新 revision、
文件移动改名和 Worker 重启均不串项目、不误读旧版本。

### Gate W5：容量与灰度

先完成并发 1 的 24 小时稳定运行，再执行 IFC 并发 2 压力测试。只有 MainAgent 审核证据
并另行批准后，才按 `2 → 20 → 100 → N` 入队。Windows 闭环完成不自动开启全平台 Worker。

## 13. 发布与回滚

- 所有新数据库结构采用最新 main 的下一个空闲 Flyway 版本，禁止预先固定或改写已执行版本。
- 节点、传输网关、RVT Bridge 和 IFC Worker 均有独立功能开关；默认关闭。
- 发布前冻结 Agent、镜像、JAR、OpenAPI 和迁移 SHA，并保存节点能力和真实 E2E 回执。
- 回滚时先停止新领取，再等待或取消活动 attempt，最后关闭 Windows 节点；不删除已经发布的
  READY、中间 IFC 或员工可访问的历史版本。
- 正式发布和灰度放量仍由 MainAgent 裁决；本分支只交付实现、候选制品与验收证据。

## 14. 对既有方案的影响

本规格不推翻 BIM-LW V2 的 provider-neutral job/attempt、精确源绑定、8+1、READY CAS、
Viewer 和 MinIO 规则，只替换“必须先购买 Linux 节点才能把 Worker 接入平台”的前提。

- Windows 是当前正式主执行节点；
- Mac 仅用于开发、协议验证和临时备用 IFC 候选；
- Linux Provider 保留为未来扩容选项，届时继续通过其独立 rootless Podman 门禁；
- 三种宿主最终都必须遵守相同任务、源身份、产物和发布契约。
