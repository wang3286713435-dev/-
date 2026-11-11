# 可复用项目管理器首版：配置、停止生产者与回退核对

日期：2026-11-05。代码基线：`77c3cd6b165faba067c5dd74c276a8a76a74a128`。

这是发布前核对文档，不是执行脚本，也不表示已经发布、迁移、清空或验收正式环境。本次仅核对源码和既有本地归档，未修改正式配置、数据库、NAS 或 MinIO。后续集成改变源码时，应重新确认下面引用的契约。

## 1. 首版边界与维护模式

用户要求零项目、无项目对象副本的平台，然后自行导入一个项目；员工仅访问已加入项目，管理员管理全部项目。NAS `/Volumes/zyzn/卓羽智能项目` 是业务源，原文件不得因平台清空被删除。共享服务中的非项目数据、账号与操作记录不属于“清空项目”的默认删除范围。

首版可维持 `delivery.file-maintenance.enabled=false`（缺失也不启用），把新增持久全局 maintenance 留作未启用候选。**仅在正式从未启用该新增协议、没有待恢复的正式持久状态时成立。** 发布执行者必须核实当前生效配置和既有运行证据；发现曾启用、状态不明或 `RECOVERY_REQUIRED` 时停在核对环节，保留状态与操作记录，不能通过改 false、换状态目录、删除状态文件或重启绕过。

源码事实：

- `FileMaintenanceConfiguration` 17–37：缺失/false 创建内存 `OPEN` gate；不创建持久 runtime、`FileWorkAdvisor`。维护 controller/filter/MVC 配置也条件启用。因此默认模式不是完整在线全局停写机制。
- `FileMaintenanceRuntime` 20–30、42–51：新目录或此前 QUIESCENT 启动为 QUIESCENT；此前 OPEN/DRAINING/RECOVERY_REQUIRED 启动为 RECOVERY_REQUIRED；正常退出 drain，不安排自动 reopen。
- `FileWorkGate` 42–43、148–162、363–380：内存 gate 无持久提交/所有权回调，进程内仍可 drain/resume，并可因事务结果未知或资源关闭失败进入 RECOVERY_REQUIRED；重启创建 OPEN 不等于未知操作已核实。resume 仅接受 QUIESCENT，现有接口没有完整 recovery 流程。
- `FileMaintenanceControlService` 120–126 明确要求先核对持久操作记录，活动任务数为零不是恢复证明。

上述文件均位于 `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/maintenance/`。Worker 各自的任务租约、代际、对象意图和数据库记录仍需保留；未启用全局持久模式不撤销这些保护。若首版改为承诺在线全局维护和跨重启恢复，则必须先补完持久模式恢复设计与验收。

旧正式归档实物核查：

- JAR：`/Users/vc/.zhuoyu-delivery/releases/nas-read-repair-v109-20261031-002851/staged/delivery-app-v109-read-repair-57073f5.jar`
- 本次重算 SHA-256：`b350cc3422a399f6fdee8c51c0d933165dc9e77838517a1dee379669aa873b70`。
- 其内嵌 `delivery-data-steward-1.0.0-SNAPSHOT.jar` 没有新增的全局 FileMaintenanceRuntime/FileWorkGate，但已有 `storage/reconciliation/ExactFileMaintenanceJournal` 及 Pointer/Receipt。既有精确文件修复日志必须保留，不可把“没有新增全局协议”理解为“没有既有安全机制”。
- 归档核验不是当前正式 PID/JAR/配置身份的证明；执行前还须重读当前托管服务、监听进程、实际 JAR 哈希及生效配置。

## 2. 配置清单：逐项绑定发布产物

下表是目标首版的配置契约，不是可直接覆盖正式环境的配置文件。路径、桶、凭证和哈希必须来自最终冻结发布清单；不得使用示例默认桶/凭证，不在报告中输出凭证。

| 属性 | 首版要求 / 源码默认 | 代码依据 |
| --- | --- | --- |
| `delivery.file-maintenance.enabled` | 首版维持 false/未启用，受第 1 节前提限制 | FileMaintenanceConfiguration |
| `delivery.nas.initialization.enabled` | true；默认 false | NasInitializationApplicationService、NasProjectRootScanner |
| `delivery.nas.initialization.worker.enabled` | true；不配置不创建 intake Worker | NasProjectIntakeWorkerConfiguration:19 |
| `delivery.nas.initialization.authority-root` | `/Volumes/zyzn/卓羽智能项目`，以实际挂载及 root identity 核对 | NasProjectRootScanner:38–62 |
| `delivery.nas.initialization.expected-store-name`、`expected-store-type` | 实机读取并固定，两者不能留空或猜测 | NasProjectRootScanner |
| `delivery.nas.initialization.read-timeout-ms` | 默认 5000；源码接受 1–5000 | NasProjectRootScanner |
| `delivery.nas.initialization.inventory.helper`、`inventory.helper-sha256` | 冻结后的 `scripts/ops/native/nas-project-inventory.py` 实际路径和内容 SHA-256 | NasProjectIntakeWorkerConfiguration、PythonPinnedDirectoryPort |
| `delivery.nas.initialization.inventory.python`、`inventory.python-sha256` | 实际 Python 可执行文件及哈希，需与隔离验收匹配 | 同上 |
| `delivery.nas.initialization.metadata.helper`、`metadata.helper-sha256` | 冻结后的 `scripts/ops/native/nas-project-metadata.py` 实际路径和哈希 | ProjectMetadataBoundary:19–25 |
| `delivery.nas.initialization.inventory.timeout-ms` | 默认 5000 | NasProjectIntakeWorkerConfiguration |
| `delivery.nas.initialization.worker.page-size` | 默认 100 | 同上 |
| `delivery.nas.initialization.worker.temporary-directory` | 设置自有私有可写目录；默认 Java tmp 下 zhuoyu-nas-intake | 同上 |
| `delivery.nas.initialization.worker.poll-ms` | 默认 1000 | 同上:60 |
| `delivery.nas.initialization.worker.source-refresh.enabled` | 为当前 NAS 内容刷新目标配置 true；默认 false，不能与持续同步开关混为一项 | 同上:33、NasProjectIntakeProcessor |
| `delivery.nas.initialization.sync.enabled` | true；默认 false，否则完成的项目没有定时持续同步 | NasProjectIntakeWorkerConfiguration:34、45 |
| `delivery.nas.initialization.sync.poll-ms`、`sync.cooldown-seconds` | 默认 30000 毫秒 / 300 秒；同步是轮询，不是即时文件监听 | NasContinuousSyncScheduler、NasProjectIntakeWorkerConfiguration |
| `delivery.file-task.worker-enabled` | true；缺失不启用；Office 持久任务需要它消费 | FileTaskWorkerScheduler、FileTaskWorkerBoundary |
| `delivery.file-task.poll-delay-ms` | 默认 1000 | FileTaskWorkerScheduler:27 |
| `delivery.office-preview.enabled` | true；缺失不启用 | OfficePreviewService:22 |
| `delivery.office-preview.executable` | `/Users/vc/.zhuoyu-delivery/tools/office-preview-26.8.2/LibreOffice.app/Contents/MacOS/soffice` | OfficePreviewService；本次确认路径存在且可执行 |
| `delivery.office-preview.work-root` | 明确配置进程私有可写目录，不使用 NAS 项目目录；无可用默认值 | OfficePreviewService:37–40 |
| `delivery.office-preview.engine-profile` | `libreoffice-26.8.2/pdf-v1`，也是源码默认；它参与 artifact 身份，不能换引擎后仍沿用旧标识 | OfficePreviewService:39、prepare |
| `delivery.authorization.simple-project-membership` | true；默认 false；须由统一后端生效配置确认，而不只是前端隐藏旧权限项 | ProjectAuthorizationApplicationService、EmployeeManagementApplicationService、SystemRoleApplicationService、WorkspaceAccessService |
| `delivery.storage.minio.enabled`、`endpoint`、`default-bucket` | 核验真实目标与既有受控凭证；Office 使用 `defaultBucket("MINIO")`，不是独立 Office bucket 属性 | application.yml、StorageService.officePreviewBucket |
| `delivery.storage.objectification.queue-worker.enabled` | 现有 application.yml 默认 true；需记录最终有效值及其生产者身份，不能只盘点新 intake Worker | StorageObjectificationQueueWorker、application.yml |

短类名目录：NAS 类位于 data-steward `nas/initialization/`；metadata 类位于 `nas/metadata/`；FileTask 位于 `filetask/`；Office 位于 `officepreview/`。simple 权限源码分别位于 core/collaboration 模块。不得顺带开启与本次首版无关的 BIM、模型上传、分享、移动端或旧协同写入开关。

浏览器请求还须核对实际 Origin、反向代理 Host/转发头和 `delivery.cors.allowed-origins`；配置 `delivery.collaboration.public-base-url` 不会自动把该地址加入 CORS。隔离真实 HTTP 验收曾因测试专用 loopback Origin 未允许而被安全过滤器拒绝，应仅加入该次 fixture 的精确 Origin，不能关闭 CORS/CSRF 或将其搬到正式配置。正式协同入口仍须 HTTPS、`viewer-cookie-secure=true`，保留真实 Cookie/CSRF 流程；loopback 测试通过不代替公网反向代理及浏览器验收。相关依据：core `config/SecurityConfig`、collaboration `config/CollaborationProductionSafetyValidator`。

冻结 MinIO 配置时，还须绑定 JVM 参数 `-Ddelivery.local-minio-env-file` 到本次发布明确的私有文件（可为空文件，由受控配置提供连接参数）。`StorageProperties` 会优先读此系统属性，否则依次搜索工作目录相邻的 `nas-minio.env` 及用户目录下 `.zhuoyu-delivery/minio.env` 并覆盖配置。不能只核对 properties 文件而漏掉该覆盖来源；不要改动其他服务正在使用的共享文件。

Office 引擎实际边界：仅支持 doc/docx/xls/xlsx/ppt/pptx，当前实现要求 macOS `/usr/bin/sandbox-exec`，每次转换创建独立 profile，禁止外部网络与宏，仅放行自有目录内的 Unix socket IPC，沙箱失败直接失败，不能降级无沙箱。`BoundedOfficeConverter` 配合服务固定限制源文件 200,000,000 字节、PDF 100,000,000 字节、工作目录 500,000,000 字节、单次 3 分钟。这些是代码限制，不存在本表之外可随意扩大的运行参数。安装路径存在不代替最终运行账号下六格式及沙箱验收；保留先前隔离证据并核对引擎字节和系统环境是否改变。

### 已验证组合的旧生产者关闭清单

以下配置用于 backend tree `5555b64345797f89ffe7b1a2de9a6de96b07c2bd`，不是不区分版本的通用 Spring 配置建议：

```properties
delivery.asset.nas-scan-patrol.enabled=false
delivery.asset.job-worker.enabled=false
delivery.storage.objectification.queue-worker.enabled=false
delivery.directory.projection.enabled=false
spring.task.scheduling.enabled=false
delivery.storage.high-confidence-governance.auto-apply-enabled=false
delivery.storage.objectification.integrity-sweep.enabled=false
delivery.storage.governance.read-repair.enabled=false
delivery.bim-lw.automation.discovery-enabled=false
```

继续保留上表的新 NAS intake/source-refresh/sync、FileTask 与 Office 开关为 true。不要虚构 `delivery.storage.objectification.autopilot.enabled`：当前旧 autopilot scheduler 直接消费 `spring.task.scheduling.enabled`，而 `DeliverySchedulingConfiguration` 仍显式启用所需调度。最终 N 的脱敏配置已是 scheduling=false，自动 intake 和 Office 实际成功；该组合有真实运行证据。FileDelivery 缓存 Worker 属于交付链，不能当作旧 NAS queue 无差别关闭。

`NasLegacyExecutionFence` 只在 QUEUED/RUNNING/PAUSING/PAUSED 活跃 run 期间互斥，COMPLETED 后会释放；它不是永久阻止旧扫描/校验和/队列的项目归属锁。仅设置旧 autopilot 为 STOPPED 也不够，scheduler 中仍有校验和补算入口。因此必须显式关闭旧生产者，并在清空计划中保留 autopilot 单例的非 RUNNING 状态。

旧 `nas-projects:discover`、`projects:import`、`path-mappings:import` API 仍可能显式创建项目；尤其旧 discovery 未传 dryRun 不能作为只读探针。未发现启动任务自动调用这些入口，不代表已经排除外部旧脚本。停写盘点必须覆盖它们；正式重启后再核实零项目/root/mapping 状态不会被旧调用重建。沿用原 Flyway 历史，不以换空库重跑 V2 代替清空（V2 会创建示例项目）。

## 3. MinIO 版本与受控访问前置

`StorageService.writeOfficePreview` 1646–1677 在写 PDF 之前调用 `GetBucketVersioning`，要求目标默认桶状态 **ENABLED**；写入返回非空 versionId，再对精确 versionId stat 和全量读回校验 SHA-256。读取预览也必须使用固定版本，不能退回“当前对象同名文件”。

发布前须以应用实际身份核对：能调用 GetBucketVersioning（对应 S3 `s3:GetBucketVersioning` 权限）、具备目标范围写入和精确版本 stat/get 所需权限，桶已启用版本控制。仅有 PutObject/GetObject 或仅检查管理员控制台不够。不得为通过预检静默更改共享桶版本策略；需要变更时纳入明确的部署变更清单及验收。不得把整个桶/全部对象的删除权限作为预览必要权限。

隔离验证需覆盖非空版本、固定 revision 票据、PDF 读取、撤权、缺失精确版本、202 等待和失败显式重试。源版本被改动时不得漂移到新 revision；新授权结果须由后端重新判定。浏览器模拟 fixture 不能替代真实后端/MinIO 验收。

## 4. 清空前必须停止生产者并防止自动拉起

清空是独立、不可与发布验收混报的执行阶段。本文件不附任何全库 DELETE、桶递归删除或批量 kill 命令。

1. 先冻结候选 JAR、前端、迁移、helper、引擎清单及哈希；保存当前发布身份、业务数据备份、操作记录和恢复材料。确认当前没有需先处理的 maintenance 恢复保护。
2. 重新盘点所有连接目标 DB/桶并可能写入项目的生产者：统一后端 HTTP 写入口、NAS intake/持续同步、旧扫描/迁移/对象化队列、FileTask/Office、完整性/投影/清理任务、上传/协同/移动入口、独立 Worker、远程 gateway、计划脚本及运维进程。记录服务管理器、主机、PID/进程启动身份、实际 JAR、监听口与调度来源。不能沿用历史 PID。
3. 在执行清空前停止上述目标生产者的整套应用服务，并阻止 launchd/systemd/容器 restart policy/定时任务或另一台主机自动拉起。只停止同名进程或只关闭 intake 开关不足以形成停写边界。只对已确认属于本目标的服务操作；共享 DB、MinIO、NAS、P6 和非项目服务保持保护。
4. 确认目标服务无监听、无残留子进程/外部生产者、无重新启动迹象；对未知正在完成的事务/对象请求核实结果。进程消失或任务计数为零本身不是结果已知的证明。只读核对不能写入正式审计接口冒充查询。
5. **在停写之后生成 fresh 清单**：项目/成员关系/目录/文件/版本/任务/artifact/意图引用、对象 bucket/key/versionId、非当前版本/delete markers、待完成上传，以及所有保留引用；记录生成时间和输入指纹。早先清单只作线索，不能直接成为删除清单。
6. 对每个拟移除对象确认项目归属和全部引用：同 key 的不同 version、跨项目引用、共享/非项目对象必须区分。目标是清除授权范围内的平台项目副本，包括可确认归属的历史版本；不是清空共享桶。未能证明归属或仍由保留数据引用时暂停该项。NAS 原文件、项目属性文本、用户/系统角色、审计与维护证据不随平台重置被删除。
7. 按经核验的引用顺序执行项目级清理并记录精确结果、失败与未知结果；不靠关闭外键、删 Flyway 历史、全库重建或清空共享桶消除约束。保留操作记录可采用经明确验证的归档/保留方案，不能因为外键困难丢弃审计。
8. 停写期间复核平台目标项目数为 0，目标文件/版本/任务/artifact/项目副本清理结果一致；检查未预期写入。若有残留或归属不明，报告实际残留，不能宣称完全为空。
9. 仅在清理回执、候选迁移/配置验收均通过后按批准顺序恢复目标服务。观察空平台不会自动重建旧项目或消费遗留任务；随后由用户导入首个项目。导入后的属性、编号、目录树、对象化进度、Office 预览、员工范围与持续同步是另一组验收，不以“服务健康”代替。

## 5. 迁移与回退

基线源码迁移链包含 V110、V111、V112、V113、V114、V115、V117、V118；**该基线没有 V116**。不得为连续编号补造 V116，也不得引入其他分支的 V116、修改已执行校验和、baseline 掩盖历史或开启 out-of-order 逃避冲突。最终冻结的迁移清单与正式 Flyway 历史逐项比对后才决定可执行顺序。MySQL 正式兼容基准为 8.0.39，8.4 扩展验证不替代它。

- V117 `data_nas_project_metadata_intents` 保存 NAS 属性文件写入意图、状态和 may_have_written；数据库与 NAS 可能有已发生的外部写入，回退不得覆盖/删除原项目属性文本来“同步旧库”。
- V118 扩展 FileTask 类型加入 OFFICE_PREVIEW，并给 preview artifact 增加精确源 revision、引擎 profile、对象版本、task/epoch 和约束。旧应用不认识新任务类型或未完成意图，不能假定可安全接管。
- **V117/V118 后回退不能只换旧 JAR。** 先停止/防拉起新生产者，记录任务、租约、意图与精确对象结果；用最终 schema 与真实类型数据验证旧 JAR 兼容性。未验证则保持受控停写，优先修复候选或采用经验证的恢复路径，不启动旧写入进程试运气。
- 保留成功追加的 schema、合法后续写入和审计；不执行向下删表/删列来使旧 JAR 启动。备份恢复需要匹配数据库、对象版本和外部 NAS 已发生效果，不能只恢复某一边。旧/新写入 JVM 不得同时连接目标库。
- 旧 V109 没有新增全局 gate，不能期待它读取该状态文件阻止工作；已有 ExactFileMaintenanceJournal 及未完成记录必须继续保留并核实。

## 6. 发布回执最小内容

回执分别写清：候选已构建、隔离已验证、正式已迁移、正式已部署、项目清空已执行、用户首项目已验收，未达到的阶段明确留空/待执行。至少附冻结 SHA 清单、迁移与配置差异（脱敏）、生产者停止和防拉起证据、fresh 清理清单及逐项结果、受保护数据不变核对、MinIO 版本能力、失败/未知项、恢复的服务身份及首项目验收结果。当前本文件完成仅代表文档已准备，不代表其中任何正式动作已经完成。

## 7. 2026-11-05 05:14 实机配置候选

已建立独立私有候选目录 `/Users/vc/.zhuoyu-delivery/releases/project-manager-config-candidate-20261105-051435/`，不修改原冻结代码包。`preparation-manifest.json` 记录 45 项属性、实际 Java 读回、真实 SMB FileStore、Python/LibreOffice/helper 哈希及现有配置引用。没有复制凭证值、创建或加载 LaunchAgent，也没有给出自动启动命令。

`application-project-manager.properties` 固定新 intake/source-refresh/sync、FileTask、Office、简化成员权限及旧生产者关闭组合。安全扫描资格保持 false，不将未扫描文件标为已扫描。协同 public-base 取自当前正式配置的 `https://collab.zhuoyusmart.top`；候选 CORS 仅包含该域名与 DataHub 正式域名，公网代理/浏览器仍待实测。

三个 helper 均放入该目录，避免发布时依赖可变工作树。原冻结包只有 inventory/metadata 两个 helper，本次额外固定了最终 N 使用的 `nas-objectification-pinned-read.py`，SHA256 为 `506b97409eb47521a3197bc1e063bbf9f0b9237a7f44ab17d29225194362e289`。候选空 MinIO env 文件须由显式 JVM 属性引用，原共享配置文件未改。

这只是可复核的配置准备：属性文件能被 Java 正确解析，不等于最终 Spring 环境优先级、运行账号或公网访问已验收。正式迁移、清空、桶版本能力、维护状态、配置覆盖顺序和用户首次项目导入仍是未完成项。原冻结后端仍为 tree `5555b64345797f89ffe7b1a2de9a6de96b07c2bd` / JAR SHA256 `8a24c43fb661f2f1cdc43f8e230fdf438b93f1be61e8337a6f92a3a48e8f7679`，没有激活新版本。


### 05:18 启动覆盖审查补充

随后生成了同一候选目录内的 `candidate-launchagent.plist`，仅为未注册的启动模板；`RunAtLoad=false`、`KeepAlive=false`。没有调用 launchctl 或启动候选服务。模板 SHA256：`73286b53f48b4b0c67cc41cd152164e78953d1a8bf5d6c4da1b34bf73e3caffe`。详细回执为 `launch-shadow-review.json`。

旧启动参数和环境变量有 9 处会覆盖候选属性，其中目录投影、旧对象化队列、旧 NAS 扫描、旧资产 Worker 和旧调度值会重新启用旧生产者。已仅在候选模板移除对应覆盖，45 项候选属性不再被这些继承项遮盖；最终 Spring 解析值仍须在激活前核验。原正式启动文件 SHA256 仍为 `3006b92f81b1d95063020bb15498ff1657f97d42966158b322ee826c89633230`。

用户再次确认挂载后，实读 `/Volumes/zyzn/卓羽智能项目` 可访问，包含 35 个直属目录；这证明挂载恢复，不代表全部文件已经完成导入验收。当前账户实际用量 77%，仍按 79% 暂停线收尾。正式环境未清空、未迁移、未切换。


### 05:24 Spring 配置解析实测

使用冻结 JAR 自带的 Spring Boot 3.3.5 / Spring 6.1.14 依赖、application.yml、候选 LaunchAgent 的完整应用参数与环境，以及原有私有配置引用，直接运行 `ConfigDataEnvironmentPostProcessor.applyTo`。45 项候选属性逐一比对：45 检查、0 不一致、退出码 0。没有创建应用上下文、连接数据库、调用 launchctl 或启动服务。回执：候选配置目录 `spring-resolution-probe/summary.json`；探针源码与私有日志同目录保留。

该结果补上配置来源优先级检查，仍不代替实际服务启动、迁移、正式清理或公网验收。正式激活时仍须重新验证配置文件哈希和实际服务环境，防止期间变更。


### 当前本地启动任务盘点（UTC 2026-11-04 21:29）

只读回执位于正式清理证据目录 `local-producer-inventory-corrected-20261105-0532.json`。76 个相关用户级 plist 中，69 个旧任务明确禁用，7 个已注册；没有发现未注册且未明确禁用的遗留相关 plist。本机 `launchctl print-disabled` 返回 enabled/disabled，初版按 true/false 解析造成未知状态，已更正；以 corrected 回执为准。

当前正式后端 PID 7454 / 8080 与远程网关 PID 3955 / 18443 均为 RunAtLoad=true、KeepAlive=true，实际 JAR 哈希与既有正式身份一致。网关虽关闭多种 Worker，但 remote-gateway=true；停写计划仍必须覆盖其写入入口。PID 仅为该时点观察，实际停止前须重新核身份，不能据此直接发信号。

两条 `bim.worker.crl` 任务实际上都是 `python -m http.server` 证书撤销列表服务，不是数据库对象化 Worker，不因名称包含 worker 而停止。前端、协同代理和远程隧道已纳入入口盘点，未作变更。相关系统级 LaunchAgent/Daemon 文件匹配为空；当前用户 crontab 查询退出 1 且无条目，未把它当作所有主机/用户调度均不存在的证明。

此次是本地快照，不证明远程或临时 CLI 写入已被阻断，也不构成持续停写屏障。正式数据库、共享 MinIO、P6 和 NAS 原文件均未停止、迁移或删除。


### 正式 Flyway 历史校验（UTC 2026-11-04 21:31）

固定正式数据库 UUID/容器身份，执行有界只读事务查询 `flyway_schema_history`，读取 106 行，2.169 秒完成并回滚。使用冻结候选 JAR 自带 Flyway 10.10.0 的 `ChecksumCalculator` 对 114 个 SQL 资源计算校验值；已执行 106 个的脚本名、SQL 类型、成功标记和校验值全部匹配，未发现历史校验冲突。

待执行 8 个脚本为 V110、V111、V112、V113、V114、V115、V117、V118；没有补造 V116，也没有执行 repair、baseline 或迁移。回执为正式清理证据目录 `migration-history-20261105-0533-receipt.json` 与 `migration-checksum-comparison-20261105.json`。

文本级 DDL 清单另存 `pending-migration-ddl-inventory-20261105.json`：8 个脚本新增 13 张表，V115 含 56 个 CREATE TRIGGER 与 8 个 CREATE PROCEDURE。这只是升级文件盘点，不是执行效果证明。现有正式 195 表/16 触发器清理策略绑定升级前 V109；按该策略清空须在新迁移前完成。若改变顺序先升级，必须重新捕获结构、引用和触发器并重新审查计划，不得沿用旧清单。该历史检查不代替备份恢复、数据兼容和实际升级验收。


## 2026-11-11 联合发布：V116 不纳入且禁止低号补入

当前共同产品 4d31d141a6715253805eba04849571a248c2f42a 保留已验收的八份待执行迁移 V110、111、112、113、114、115、117、118，不增加或改写其内容。只读文件盘点确认 V116__nas_current_content_bindings.sql 存在于独立原型工作树 /Users/vc/.codex/worktrees/nas-current-retirement-20261104/数字化交付平台/backend/delivery-app/src/main/resources/db/migration/；它属于旧 R 内容退休方案，未纳入管理器冻结基线或本轮共同候选，正式现网历史仍为 V109/106成功/0失败。

本轮保留该原型文件作为历史成果，不将它带入发布，也不为编号连续性补造 V116。V116 作为未发布的历史原型编号不再补入本轮执行链；以后若需要该能力，必须根据届时正式schema重作增量迁移并使用高于正式最大版本的新编号（本轮V118成功后至少V119），不得重新启用低号V116、out-of-order、repair或修改已执行校验和。
