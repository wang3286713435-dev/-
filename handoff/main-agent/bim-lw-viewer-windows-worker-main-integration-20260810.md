# BIM-LW Viewer 与 Windows Worker 主线集成证据（2026-08-10）

## 裁决

`GO_FOR_MAIN_REVIEW / NOT_DEPLOYED / WORKER_OFF / RETRY_OFF`

本批已在 `main@2363d54b` 的干净集成工作树中合并 Viewer 交互增强、IFC
轻量化模块、Windows Worker、独立 mTLS 网关和远程节点台账。未修改正式
`8080`、正式数据库、正式 MinIO，也未创建正式 READY 或批量任务。

## 集成内容

- Viewer 默认高亮色为鲜艳黄色 `#FFD400`，员工可自定义并恢复默认值。
- 按 IFC 构件类型显示稳定颜色，取消选中恢复类型色，不再变白。
- 选中只更新必要材质状态；真实 5,667 构件样本的选中耗时约 4–5 ms，取消约 1 ms。
- Windows 节点通过独立 `18443` mTLS 网关领取精确版本任务、Range 下载源文件、
  上传 8+1 产物并等待平台校验/发布/清理许可。
- V92 新增远程节点、证书、上传、请求重放和控制台账；V88–V91 现有迁移未改写。
- BitLocker 可由项目负责人书面风险接受编号豁免；专用 Service SID、NTFS ACL、
  mTLS、校时、并发 1 和终态清理仍为硬门禁。
- 修复容器身份检查受负载影响时覆盖 Worker 明确失败码的竞态；身份篡改与成功路径
  仍按原规则核验。

## 验证证据

- MySQL 8.4：原候选曾通过 `V1→V91`、`V90→V91`；因最新 main 已占用 V91，正式集成必须复跑 `V1→V92`、`V91→V92`；16 张远程 Worker 表存在；专项 `6/6`。
- 后端完整 Reactor：`2,808` 项，失败 `0`，错误 `0`，条件跳过 `103`，实际执行 `2,705`。
- 容器进程竞态专项：`55/55`。
- `bim-fragments-worker`：核心 `84/84`；Viewer `16/16`；TypeScript 通过。
- `ifc-open-shell-worker`：Python 3.11，`90/90`。
- Collaboration Web：`429/429` 且生产构建通过。
- 共享契约：`54/54` 且类型检查通过。
- DataHub Web：测试与生产构建通过。
- 独立网关 provision/seed/cleanup 合同通过。
- 统一候选 JAR SHA-256：
  `461b4efb6d49d02de24b23166c5d26008cee5ab250eaaf00a83afd7431a3c5dd`。

## 正式启用前剩余门禁

1. 在 Windows PowerShell 5.1 / .NET 环境重新执行本提交中的证书、服务安装和
   `dotnet test`；Mac 没有 `dotnet`，不能用静态检查代替该证据。
2. 在隔离数据库和候选 MinIO 为一份当前 revision 的已对象化 IFC 建立精确绑定，
   完成 DataHub→Windows→8+1→MinIO→READY→Viewer→清理 ACK 的单模型闭环。
3. 单模型闭环通过后，另行批准正式 V92 迁移、18443 网关和 Worker 并发 1；
   再按 `2→20→100→N` 灰度，不直接全量入队。
