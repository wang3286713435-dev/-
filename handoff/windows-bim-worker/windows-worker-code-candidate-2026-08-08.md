# Windows BIM Worker 代码候选交接

- 日期：2026-08-08（Asia/Shanghai）
- 分支：`codex/bim-lw2-e1-exporter-20260807`
- 代码提交：`26d87d74`
- 状态：`CODE_CANDIDATE / IFC_ONLY / WORKER_OFF / NOT_RELEASED`
- 集成与发布责任：MainAgent

## 1. 本批完成范围

本候选把 Windows 工作站实现为临时算力节点，而不是第二个文件服务器：

```text
DataHub 精确授权一个已对象化 IFC 版本
→ Windows 通过 mTLS/受控 Range 下载到 attempt 私有目录
→ WSL2 受限容器生成 8 个标准产物和 1 个独立 manifest
→ Windows 通过 DataHub 上传
→ DataHub 在公司 MinIO seal 并发布 READY
→ DataHub 签发精确清理授权
→ Windows/WSL 删除本地临时文件并提交删除证据
→ DataHub ACK 后 attempt 才完成
```

代码实现包括：严格 node/job/attempt/lease/fence 身份、精确 MinIO 源版本
绑定、分段下载和摘要校验、固定并发 1、Windows Service、资源探针、单航班
drain、重启恢复、DPAPI 状态、NTFS 身份检查、Job Object 子进程收容、9 槽
产物导出、multipart 上传、READY/cleanup/ACK 以及失败和取消的终态清理。

RVT/Revit Bridge 本批仍为 fail-closed：`MaxRvtSlots=0`，节点不会发布
`REVIT_BRIDGE` 能力。后续 RVT 转换应先生成与源 RVT 版本绑定的派生 IFC，
再复用本 IFC 管线。

## 2. 两阶段容器启动

为关闭“容器已创建或已启动，但 Windows 还没来得及保存身份”的断电窗口，
启动分为两步：

1. WSL 只创建并 full-inspect 容器，不启动；返回容器规格摘要和不可变容器
   ID 摘要。
2. Windows 将 proof 写入 DPAPI 保护的持久状态后，第二次携带同一 proof；
   WSL 复核容器、三个 FD keeper 句柄、源/配置摘要和挂载来源后才启动。

无 proof 只能删除仍处于 `created` 的精确容器，不能停止或接管运行负载。
有 proof 时可以在响应丢失后收容 `running / paused / restarting / exited`，
并在删除后使用 inspect 与精确名称查询双重证明不存在。重启后的
`status → run` 可恢复 `RUNNING/SUCCEEDED`，不会第二次 start。

## 3. 自动化证据

- .NET：`357/357`
  - Protocol V1 `35/35`
  - Core `131/131`
  - Trusted client `45/45`
  - Release boundary `2/2`
  - Windows Service `144/144`
- Python WSL helper：64 个唯一用例
  - macOS：全部适用用例通过，1 个 Linux-only `/proc` 用例跳过
  - 非 root Linux Python 3.12：`64/64`，无跳过
- 唯一自动化用例总数：`421`
- Release build：0 warning / 0 error
- `dotnet format --verify-no-changes`、`py_compile`、`git diff --check`：通过
- 真实 Docker 行为：paused 容器按 immutable ID `rm --force` 后，inspect
  与 exact-name list 均确认不存在
- 独立终审：`P0=0 / P1=0`

完整命令和证据边界见
[TDD-EVIDENCE.md](../../workers/windows-bim-node/TDD-EVIDENCE.md)。

## 4. W0 与外部门禁

W0 只读检查确认 i9-12900KF、64 GiB、RTX 4060 足以进入并发 1 候选，
但没有运行真实转换。目标工作站仍需：

1. 启用 WSL2 与 VirtualMachinePlatform，并在维护窗口重启；
2. 安装摘要固定的受限 Docker/Podman 运行时与专用非 root WSL 用户；
3. 启用 D: BitLocker、专用 Service SID ACL、时间同步、禁用工作时睡眠；
4. 证明 SSH 服务端 key-only，安装签名服务和 mTLS 证书；
5. 在 Windows 原生执行 NTFS ACL/DPAPI/Job Object/Windows Service 测试；
6. 使用隔离 DataHub、数据库和 MinIO 完成 W1；
7. 使用下面两份 exact-source IFC 完成 W2 全闭环、Range 复读、断网/断电
   恢复和清理 ACK。

W2 锁定样本：

- file `18497` / object version `11458` / 34,639,036 bytes /
  SHA-256 `77d1872ecc1def057afc3c73e873d65eb8429d8b64b272fa96094cbb3dc3acf1`
- file `18498` / object version `11459` / 35,589,609 bytes /
  SHA-256 `c6a4ead6127e60df880434907865dda11441e03565645f0f9c9d3e99d1e25de9`

## 5. 已知 P2 与发布边界

- Linux SDK 测试不能替代 Windows 原生 NTFS/DPAPI/Job Object 验收。
- WSL FD keeper 有 15 分钟安全 TTL；超时后不会错误启动，精确创建容器会
  被移除并由平台重试。W1 必须实测该恢复路径。
- startup probe 尚未单独验证 WSL 默认 UID 非 root，但 Helper 执行时会
  fail-closed 拒绝 root。
- ReleaseBoundary 测试尚未覆盖 WindowsService 程序集；WindowsService 仍有
  test-only `InternalsVisibleTo`。
- 递归删除仍需 Windows 原生 junction/reparse 并发压力测试。
- heartbeat 连续安全错误、完整 DesiredProfile/Provider/Package admission 等
  策略仍应在 W1 与平台集成时复核。

这些项目不影响继续准备 W1，但阻止启用正式 Worker。MainAgent 合入前必须
从最新 main 重算迁移/契约、重新构建同一制品，并保持 Worker/Retry 默认关闭。

## 6. 正式环境声明

本批未修改正式数据库、MinIO、对象化队列或 Worker 开关；未创建正式任务、
READY 或发布记录。正式 `8080` 只允许在交接时做 health/PID 只读复核。
