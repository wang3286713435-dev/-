# Windows IFC Worker 真实闭环集成交接（2026-08-10）

## 裁决

- 状态：`GO_FOR_INTEGRATION / NOT_RELEASED / WORKER_OFF`
- 本批证明 Windows 工作站可以作为平台 IFC 轻量化节点：从平台领取精确对象版本，转换后把完整轻量化包上传回平台 MinIO，发布 READY，再删除 Windows 临时工作区。
- 本批没有迁移正式数据库、没有切换正式 `8080`、没有开启正式 Worker 或 Retry。
- BitLocker 按项目负责人明确决定降为可选项，不再作为本地公司工作站的接入阻断；mTLS、专用服务 SID、受控 NTFS、Windows 时间同步和工作区终态清理仍为硬门禁。

## 真实源与执行结果

- 项目：`505`
- DataHub 文件：`18497`
- 对象版本：`11458`
- 文件类型：IFC
- 源文件大小：`34,639,036` bytes
- 源 SHA-256：`77d1872ecc1d...acf1`
- 第一次转换（attempt 25）：真实转换失败，按规则进入 `RETRYABLE_FAILED`，未生成假 READY，临时状态已终态清理。
- 第二次转换（attempt 26，retry 2）：`SUCCEEDED`；job 2、generation 2 发布为 `READY`。

## 8 槽产物与 manifest

| 槽位 | 大小（bytes） |
|---|---:|
| COMPONENT_INDEX | 695,619 |
| FRAGMENTS_MODEL | 4,656,833 |
| MODEL_METADATA | 375 |
| PREVIEW_IMAGE | 163,935 |
| PROPERTIES | 76,052,047 |
| QUALITY_REPORT | 3,466 |
| RELATIONS | 2,193,384 |
| THUMBNAIL_IMAGE | 69,758 |
| MANIFEST | 3,046 |

- manifest schema：`bim-lw-artifact-set/3`
- 8 个 payload 槽位和 1 个 manifest 均已从候选 MinIO 回读。
- 每个对象均完成全长、完整 SHA-256 与 Range 读取核对。
- READY 指针已原子切换到 generation 2 / artifact set 2，previous 指针保留 artifact set 1。
- cleanup authorization 为 `ACKNOWLEDGED`，cleanup acknowledgement 为 `DELETED`；发布绑定关闭为 `REVOKED / PUBLICATION_CLEANUP_ACKNOWLEDGED`。
- Windows workspace、quarantine、host state 均确认不存在。

## 可靠性修复

- 解决“发布已成功但 lease 拒绝迟到”的竞态：READY 成功优先，迟到的 lease 拒绝不会把已发布任务误判失败；清理仍继续执行。
- 支持进程在 `AWAITING_PUBLICATION` 中断后，依据精确 READY cleanup authorization 恢复，而不是重复发布。
- 清理回执成功后关闭 attempt binding；同一回执重放只在绑定由同一清理流程关闭时允许，其他 REVOKED 原因仍拒绝。
- Windows Service 使用专用虚拟账户、手动启动、默认关闭、IFC/RVT 槽位默认 0；失败恢复与卸载按精确 manifest 约束。
- 源文件、上传分片、发布决策、终态清理均支持进程重启后的幂等恢复。

## 验证证据

- Windows PowerShell 5.1 证书/服务脚本静态合同：通过。
- Windows SYSTEM 身份完整 .NET 测试：`416/416`。
  - Core `145`
  - Protocol `35`
  - TrustedClient `49`
  - ReleaseBoundary `2`
  - WindowsService `185`
- V89 MySQL 8.4 实库门禁：`6/6`。
  - fresh：`V1 -> V89`
  - upgrade：`V88 -> V89`
  - remote-worker 表：`16`
- Gateway provisioning contract：通过。
- 后端完整 Reactor：`2,783` 项，实际执行 `2,682`，跳过 `101`，失败 `0`，错误 `0`。
- 候选统一 JAR SHA-256：`c8f4d5ee4bd3e9fcb97e865e7b8e9a0fc6174a39c450f9c19da7a3ed6b62512b`。

## 精确清理

- Windows 服务 `ZhuoyuBimWorkerNode`：已删除。
- Windows 候选客户端证书与候选 CA：四个证书库残留 `0`，CNG 私钥随 manifest 精确清理。
- Windows 候选计划任务：已删除。
- Windows 候选根目录 `D:\Zhuoyu\BimWorkerCandidate-20260810a`：已删除。
- Mac 候选 gateway `18443`：已停止并释放。
- 候选 MySQL `13326`、MinIO `19010/19011`：一次性容器已停止并自动移除。
- 临时 CA、服务端私钥和运行目录已移入本机废纸篓，未进入 Git。

## 正式环境只读复核

- 复核时正式 `8080` 为 PID `74513`，健康状态 `UP`，仍运行正式 V87 JAR。
- 正式 MySQL 的 Flyway 最高版本为 `V87`，失败迁移 `0`；远程 Worker 台账表数量仍为 `0`。
- 正式 JAR SHA-256：`affa3890cb53b4c1a4961cc2ff04ae81a5fc1ed70a6cc0730b504bcc06152531`，与本候选 JAR 不同，证明候选未替换正式进程。
- 正式 main 工作树含其他任务的未提交文件；本候选必须进入新建的干净集成工作树，禁止直接在该目录合并。

## 主线集成与正式启用门禁

1. 从最新 main 创建干净集成工作树，按本候选提交链完整同步，不能在脏 main 目录直接摘取尾部提交。
2. 重新计算迁移号；本分支当前使用 V89，但若 main 已占用必须顺延，禁止覆盖已执行迁移。
3. 重跑 fresh 与正式当前版本到新版本的 MySQL 升级链、OpenAPI、后端和 Windows Worker 门禁。
4. 为正式 gateway 配发长期受控 CA/服务端证书/节点证书；gateway 必须独立 JVM、独立 `18443`、mTLS client-auth required，不能让 Windows 直连 `8080`。
5. 正式初始并发保持 IFC=1、RVT=0；先灰度 1 个 IFC，再按 `2 -> 20 -> 100 -> N` 扩大。
6. 平台 Viewer 对 BIM-LW V2 READY 包的消费路由仍须独立验收；本批证明产物、账本和 Range 正确，不把未验收的页面消费链路写成已上线。
