# Mac IFC 转换器

已领取的 IFC 任务通过 `MacIfcTerminalEvidence.forClaim(claim, leaseOwner, source, target, scope, site, host, clock)` 接入现有 `BimLwV2IfcWorkerRuntimePort`。领取方把这一轮的文件版本、材料化源身份和独占槽传给适配器。部署时用 `supportedTarget()` 核对镜像和转换参数。

`Site` 的 Node 和 Docker CLI 路径使用安装后的真实绝对路径。将发布版单文件 `stage.cjs` 的 SHA-256 固定在部署配置里。Docker socket、daemon 身份和后台进程 PID 来自同一窗口的实际测量。该次任务的 `attemptRoot` 对应材料化器登记的私有目录。来源大小、CPU 数量、内存和阶段时限由领取方按同一台主机实测可用资源填写。

Java 通过私有管道启动每一段转换。租约或槽失效时，父进程关闭管道。子进程核对 daemon、容器完整 ID 和标签，证实清理结束后返回收据。容器身份或清理结果不明确时，原有本地启动锁保留未完成状态。每段的 PID、进程出生时间、范围和已移除的完整容器 ID 写入独立持久目录。材料化工作区清除后，这些证据仍可读取。

标准发布器收到本次版本对应的八项产物、清单和独立探针。探针只读取发布器封存并重新验证的 Fragments 字节，随后由原发布器完成版本绑定和状态更新。

在本目录执行 `node --test stage.test.cjs` 可验证阶段合同。Java 的领取边界和资源上限用例在可视化适配模块的 `Mac*Runtime*Test` 中。真实宿主验收需由持槽者协调。

## 进程重启后的清场

部署方预建两个同用户拥有、权限 0700 的并列目录，分别存放转换临时文件与持久回执。通过 `MacIfcContainerAbsence.usingNode(node, verifier, verifierSha256, stageSha256)` 创建只读检查器。将 `MacIfcTerminalEvidence` 的 `requireTerminalAndClean` 方法同时交给原协调器和 JDBC 槽位恢复器。构造器还需要匹配同一 job、attempt、epoch 和 fence 的数据库终态读取器。校验器 `verify-absence.cjs` 和 `stage.cjs` 同目录部署，两个 SHA 均取自已审核的发布清单。

每次放行前重新查询数据库终态、原 Node 进程出生时间、已提交删除的临时目录、原 socket/daemon、精确容器 ID 和范围标签。检查失败会保留现场。恢复记录按 claim 独立保存。
