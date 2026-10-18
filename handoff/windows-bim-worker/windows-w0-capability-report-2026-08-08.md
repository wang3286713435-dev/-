# Windows BIM Worker Gate W0 只读能力报告

- 采集时间：2026-08-08 00:13–00:16 +08:00
- 目标：公司内网 BIM/Revit 工作站
- 方式：现有专用 SSH 密钥、严格 known_hosts、禁止密码回退、只读 PowerShell/CIM 查询
- W0 采集时代码基线：`4d9e1269`
- 当前代码候选：`26d87d74`（W0 主机观察结果未重跑、未改写）
- 总结：`W0_READONLY_BASELINE_PASS / NODE_PREPARATION_REQUIRED / WORKER_OFF / NOT_RELEASED`

## 1. 裁决

工作站硬件规格达到首批并发 1 的候选门槛；实际 IFC/RVT 转换容量仍需分别通过 W1/W2
和 W3/W5 验收，W0 没有运行真实转换或压力测试。当前主要问题不是已观察到的 CPU、内存
或 GPU 不足，而是安全运行环境尚未准备。
当前阻塞是安全运行环境尚未准备：WSL2/Virtual Machine Platform 未启用、容器运行时未安装、
磁盘未启用 BitLocker、Windows 时间服务未运行、SSH 密码策略未证明已关闭、正式 Bridge
Agent 尚未安装。

本 Gate 只完成识别和测量，没有安装软件、启用 Windows 功能、修改电源/SSH/时间策略、
创建服务/任务/证书，也没有启动 Revit 或转换模型。

Gate 结束后只读复核本机正式 `8080`：PID `12774`、health `UP`。本次未对正式进程、
数据库、MinIO、Worker 或 Retry 执行写操作。

## 2. 主机身份与操作系统

| 项目 | 结果 | 裁决 |
| --- | --- | --- |
| SSH 端口/主机指纹 | 22 可达，严格匹配本机既有 known_hosts | PASS |
| SSH 登录 | 专用密钥、BatchMode、禁用客户端密码/交互回退 | PASS |
| 主机名 | `ZhuoyuSmart` | PASS |
| 操作系统 | Windows 11 专业版，64 位，build `10.0.26200.8875` | OBSERVED |
| OpenSSH 服务 | Running / Automatic | PASS |
| 服务端密码登录策略 | 配置中未发现显式 `PasswordAuthentication no` | NOT_PROVEN |
| 时间服务 | `W32Time` Stopped / Manual；`w32tm` 无可用状态 | BLOCKED |
| 睡眠能力 | S3、休眠和快速启动可用 | NEEDS_WORKER_POWER_POLICY |

说明：本次密钥登录成功只证明“密钥可用”，不等于服务端已经禁止密码登录。正式节点必须
通过有效配置复核后才能标记 `SSH_KEY_ONLY_READY`。

## 3. 硬件与容量

| 项目 | 实测 | 首批裁决 |
| --- | --- | --- |
| CPU | Intel Core i9-12900KF，16 核 / 24 线程 | PASS |
| 内存 | 约 63.8 GiB，总采样空闲约 54.9 GiB | PASS |
| GPU | NVIDIA GeForce RTX 4060，8188 MiB，driver 610.74 | PASS |
| C: | NTFS，约 299.0 GiB，总空闲约 129.2 GiB | CANDIDATE |
| D: | NTFS，约 316.0 GiB，总空闲约 152.6 GiB | PREFERRED_AFTER_ENCRYPTION |
| E: | NTFS，约 315.2 GiB，总空闲约 55.0 GiB | BELOW_20_PERCENT_FLOOR |

D: 是初始 RVT 工作区的优先候选，但必须先启用 BitLocker、设置专用 ACL，并在 W3/W5
验证峰值空间。E: 当前空闲量低于设计要求的 20% 保留水位，不能用于 Worker attempt。

## 4. Windows 安全与执行环境

| 项目 | 实测 | 裁决 |
| --- | --- | --- |
| BitLocker C:/D:/E: | 全部 FullyDecrypted / Protection Off | BLOCKED |
| WSL optional feature | Disabled | NEEDS_INSTALL |
| VirtualMachinePlatform | Disabled | NEEDS_INSTALL |
| Hypervisor | Present | HARDWARE_READY |
| Docker | 未发现 | NEEDS_INSTALL_OR_NOT_SELECTED |
| Podman | 未发现 | NEEDS_INSTALL |
| .NET 8 runtime | 8.0.10、8.0.27 | PASS |
| .NET 9 SDK | 9.0.314 | OBSERVED |
| .NET Framework | 4.8.09221 | PASS_FOR_REVIT2020_BUILD |

WSL2 与 Virtual Machine Platform 的启用通常需要管理员权限和重启。本次没有执行；后续必须
安排维护窗口，不能在员工使用工作站时直接重启。

## 5. Revit 与旧候选

| 项目 | 实测 | 裁决 |
| --- | --- | --- |
| Revit | 2020 build `20.0.0.377` | INSTALLED |
| Revit.exe | 已存在；SHA-256 `acfb6113d0b24537ab844000d72423242c2388b9504b6c5d33ccb2f2cf29151d` | IDENTITY_OBSERVED |
| 当前 Revit 进程 | 0 | SAFE_FOR_READONLY_BASELINE |
| Revit Addins/2020 | 只看到 `ExportViewSelectorAddin` 目录 | BRIDGE_NOT_INSTALLED |
| 葛兰岱尔插件 | 安装清单中存在 | DO_NOT_USE |
| 正式 IFC Exporter 版本/设置 | 尚未冻结 | BLOCKED |
| Revit 授权与专用桌面会话 | 未启动 Revit，未测量 | NOT_MEASURED |

Revit 可执行文件身份与既有转换记录一致，但这不能证明无人值守授权、正式 IFC Exporter、
Bridge Agent 或真实 RVT 链路可用。

## 6. 现有计划任务

发现 12 个历史 `Zhuoyu-*` Revit/Exact3846 探测任务。它们当前为 Enabled/Ready，均无
`NextRunTime`，最近结果多为失败码；没有触发或运行它们。本批正式安装前必须：

1. 只读导出动作、触发器和 principal 清单；
2. 证明它们不属于仍在进行的验收；
3. 在新的 Task Scheduler Agent 安装前由独立变更安全禁用或删除；
4. 禁止复用其中硬编码的模型 ID、路径、用户或一次性凭据。

## 7. W0 能力状态

| 能力 | 状态 |
| --- | --- |
| 主机与密钥身份 | `PASS` |
| 首批硬件容量 | `PASS_FOR_CONCURRENCY_1` |
| `IFC_OPEN_SOURCE` | `NEEDS_WSL2_AND_ROOTLESS_RUNTIME` |
| `REVIT_BRIDGE` | `NEEDS_BRIDGE_INSTALL_EXPORTER_AND_LICENSE_CHECK` |
| `BITLOCKER_READY` | `BLOCKED` |
| `WSL2_READY` | `BLOCKED` |
| `SSH_KEY_ONLY_READY` | `NOT_PROVEN` |
| `TIME_SYNC_READY` | `BLOCKED` |
| 工作盘 | `D_CANDIDATE_AFTER_ENCRYPTION` |
| 正式 Worker | `OFF` |

## 8. 下一步

不等待 Windows 重启也可并行完成平台代码：节点/mTLS 合同、精确源 transfer gateway、
multipart upload、READY/cleanup receipt 和 Windows Service 纯状态机。

Windows 侧下一道变更门禁在执行前需确认维护窗口，按顺序完成：

1. 记录并安全处理旧 `Zhuoyu-*` 计划任务；
2. 启用 WSL2/VirtualMachinePlatform 并重启；
3. 在 WSL2 内安装摘要固定的 rootless runtime；
4. 启用 D: BitLocker 并设置专用工作区 ACL；
5. 启用时间同步、禁用工作时睡眠、验证 SSH 服务端 key-only；
6. 安装签名的 Node Service，再进入 IFC Gate W1/W2；Bridge Agent、正式 IFC Exporter
   与 Revit 无人值守授权属于后续 RVT Gate W3/W5，不阻塞 IFC 验收。

上述任一步未完成都不影响继续写候选代码，但阻止真实 Windows 转换和正式启用。
