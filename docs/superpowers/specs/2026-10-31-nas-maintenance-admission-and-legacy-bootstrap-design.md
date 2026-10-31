# NAS 文件处理升级维护与旧版本过渡设计

日期：2026-10-31。

状态：**G_CANDIDATE_IMPLEMENTED / LEGACY_BRIDGE_NOT_VALIDATED / NOT_RELEASED**。
G 已在独立分支实现并进行隔离验证；不代表旧版本过渡桥、防火墙/网关、锁表、停服
或正式正文修复已获准/完成。开发授权审计以
`handoff/main-agent/nas-maintenance-g-implementation-boundary-20261031.md` 为准。

实现差异：当前 G 的维护窗口统一拒绝新业务 API（包括纯元数据 API），保留精确登录、
健康与管理员维护路由；不是逐个页面猜测是否可能读正文。正常状态仍保留原权限规则。
控制代次由进程 runId、构建指纹和状态 rowVersion 共同绑定。当前实现提供 drain/status/
resume，未提供自动恢复或独立 abort 别名。默认关闭，不新增 Flyway。旧 I/L 桥未实现。

## 1. 给使用者的说明

本批要补的是一个小型“升级维护模式”，不是重新开发平台：

1. 升级前暂时不接收新的文件处理操作。
2. 已开始的处理正常完成，不强行打断，不把状态改成失败来凑空闲。
3. 确认没有在途处理后切换程序，新程序先保持维护状态。
4. 健康和数据核对通过后恢复入口，再继续已批准的文件修复。

现有程序缺少统一维护入口；单看“队列为空”不能证明所有处理都结束。
因此第一次安装该能力需要独立的、可撤销的短维护窗口。NAS 员工共享不下线，
不改 NAS 权限，不删除文件，不启动 BIM/Windows Worker，不改18443/18444。

## 2. 固定事实和不能混用的结论

- 正式来源基线为 A `57073f5f`，本轮只读监听观察仍为 PID72572、`*:8080`。
  通配监听不等于已测试所有内网接口可达。
- 已审核 C2 产品为 `d358ba01`，交接 `978c5aa1`，JAR68f3；本设计若实现，
  会形成新的组合候选和 JAR，不能继续拿旧68f3的测试或批准直接发布新制品。
- ops 改进链：`47db8727 -> 50155c1 -> db989d1`。18项本地测试通过，
  但三表 READ 锁并不覆盖下述旁路，当前仍 **NO_FORMAL_GO**。
- 固定屏障独审报告最终 SHA：
  `98f0dd85c0b80de42fccd478a2609c248f6db25fd30aec837794587892616edb`。
- 当前入口只读收据：
  `/Users/vc/.zhuoyu-delivery/acceptance/nas-generation-recovery-20261031/evidence/c2-maintenance-ingress-readonly.json`，
  SHA `96142b225653d9ecf8cc34c2ab390ca1de5b262343a0f8fbc2c4f36e25e8efdd`。
  三站点已见 API 回源18080；download503是错误兜底，不是维护开关。
  没有据此声称全部入口已发现或封闭。
- Spring Boot 来源版本3.3.5，未在仓库配置中找到明确启用的 graceful shutdown。
  不能把框架“支持平滑关闭”说成当前旧程序已启用。
- 本机有 `/sbin/pfctl`，磁盘 `/etc/pf.conf` 有 Apple 动态 anchor 挂钩。
  **没有查询/修改生效规则，也没有验证管理员权限、loopback/IPv6重定向或可用挂钩。**

## 3. 选择与推荐

| 方案 | 判断 |
| --- | --- |
| 仅三表READ锁、管理员约定、Thread.print取样 | 不采用为最终发布屏障。能缩小标准任务竞态，不能阻止随后进入的手工修复或全部后台正文读取。 |
| 新程序统一应用准入；首次升级使用独立、短时、可撤销的旧版过渡桥 | **推荐进入开发与隔离验证。** 正常后续发布只用应用维护模式；首次桥接能力另设硬门禁，未验证不得正式使用。 |
| 全库锁、修改NAS权限/挂载、注入旧JVM、强杀在途线程 | 不采用。影响面或恢复边界超过本批。 |

推荐方案包含两层：应用准入 G 是长期小功能；旧版过渡桥 I/L 只解决旧包不认识 G
的首次安装问题。不能用 G 的隔离成功证明旧版本已经具备它。

## 4. 新程序的统一准入 G

### 4.1 状态、范围和权限

状态为 `OPEN -> DRAINING -> QUIESCENT -> OPEN`；异常为 `RECOVERY_REQUIRED`。

- DRAINING开始后，新文件处理返回503、稳定码 `PLATFORM_FILE_MAINTENANCE`、
  `Retry-After` 和脱敏traceId，不返回假成功或假任务。元数据页面可保留只读。
- 不停止已取得工作许可的处理；active计数为0并核对持久任务台账后才是QUIESCENT。
- 超时不自动变OPEN，不强杀处理；保持受控状态并明确报告未结束的操作类别和数量。
- 不改变业务角色。只有实时有效SUPER_ADMIN可申请、查询和结束维护；不向普通员工
  返回文件主键、路径、对象键、栈或维护控制材料。
- 控制动作使用requestId、维护代次、expectedVersion和现有审计服务；相同请求重放返回
  原收据。不同代次、过期收据和错误进程身份不得复用旧批准。
- 不新增通用“绕过权限”或自动激活入口；维护结束不调用旧bulk resume去复活历史PAUSED任务。
- G只在主8080的NAS/文件处理角色加载；独立BIM Worker Gateway不加载/不读取该控制
  文件，不与主应用争抢维护文件锁。现有网关角色隔离必须保持。

拟定控制路由（设计，不是已存在契约）：

`POST /api/data-steward/file-maintenance:drain`

`GET /api/data-steward/file-maintenance`

`POST /api/data-steward/file-maintenance:resume`

`POST /api/data-steward/file-maintenance:abort`

drain请求绑定目的、runId、当前build、范围和期限；resume/abort必须匹配原代次，
复核账号、当前进程、配置和恢复条件。abort只能取消本次维护，不修改业务任务状态。

### 4.2 必须封闭的入口矩阵

| 入口 | 许可必须取得的位置 | 许可持有到何时 |
| --- | --- | --- |
| 手工/巡检NAS扫描 | 创建PENDING任务、markRunning和首次NAS访问之前 | 递归扫描、同步/异步完成监听及校验和富化实际结束 |
| objectification queue | 领取/推进工作和正文访问之前 | 子任务扫描、镜像、发布与审计结束 |
| Autopilot scheduler | tick最外层，覆盖sweep/reclassification/enrichment/governance/migration | 本次tick及其受托异步子工作结束 |
| `storage-objectification-integrity:repair` | 探测/选择/启动并发修复之前 | 全部repair futures结束，不只等HTTP方法提交线程池 |
| `AssetJobWorker` checksum | markRunning和首次正文读取之前 | 正文读取、checksum提交和审计结束 |
| `enrichPendingChecksumBatch`及维护富化入口 | 候选选择和首次全文SHA之前 | 全文SHA及证据写入事务完成 |
| ZIP/批量/目录复制的`FileTaskWorkerScheduler` | claim或维护恢复/过期/清理之前 | 全部工作、产物和cleanup资源关闭；不能以创建任务HTTP返回为结束 |
| `FileDeliveryCacheWorker`云缓存 | `claimNext`及来源打开之前 | source stream、全部part futures、完成/失败/重试及发布结束 |
| 文件任务cleanup、云缓存quota cleanup/分享deadline | 任何清理、状态推进或外部存储调用之前 | 本轮清理/状态事务及通知结束 |
| 受控单文件修复、同步命令、上传完成/版本发布 | 任何正文/存储副作用前，不能只包Controller | 全部存储和当前版本事务结束 |
| 正文预览/下载和异步HTTP资源 | 真正打开资源之前 | response/stream关闭或失败后的finally |
| 低层NAS读取/镜像/发布公共端口 | 增量防漏检查及工作上下文验证 | 实际资源关闭/发布完成 |

HTTP过滤器只能提供一致503，不能替代服务/Worker层准入。GET也可能读正文，不按HTTP
方法简单判断安全。固定MinIO读取可单独分类，但升级关闭HTTP前仍须等待已有响应完成。
外部已签发COS直传不经过本JVM，不伪装成可由本计数终止。

“元数据页面可保留只读”不等于打开页面零存储副作用：固定旧A的DataHub目录/搜索
结果可条件预加载download-strategy，权限/生命周期通过后可能stat+GET1B，失败时还可能
置repair；Collab列表是另一条metadata链，选文件则可能自动取缩略图。G必须在这些
实际探测/开流/隐式repair前生效，页面自动请求也计数，不只管用户点击的下载按钮。
维护期间拒绝这些请求不应阻塞纯目录SQL结果；DataHub须能显示受控维护状态。

实现采用共享的显式工作许可/计数器，不用逐个业务模块各造一套锁。DRAINING和许可
取得必须在同一同步边界内决定，防止“看见OPEN之后、实际入场之前”穿越。
父任务向异步子线程交接时先登记子工作再释放父许可；不只依赖ThreadLocal，不能在
`Executor.submit`返回时就减少active数。嵌套调用复用上下文，避免自身排空死锁。
已经准入的父工作可以把许可交给相同范围的内部子工作以正常结束，但不能借此扩大
项目/文件范围或接受新的外部请求。所有业务权限、固定版本、lease/fencing检查照旧。

事务方法不能在方法finally里过早释放许可：若外层Spring事务尚未完成，必须等
`afterCompletion`或等价实际事务终结点。流式响应/异步Servlet也必须等真实资源关闭，
不是Controller返回即结束；完成事件派生的子工作要先登记后结束父工作。
`StorageRelocationAmbiguityScanListener`这类TaskExecutor监听亦须在提交前登记并传递
许可；不能把发布完成事件或HTTP返回当作监听已完成。

“自然结束”指已处理中的请求、已领取工作和已打开的资源，不强迫空闲的分片上传会话
在窗口内完成。未开始的块请求可收到503后续传，既有会话和排队记录不改成失败。
若已有会话/租约会在维护预算内到期，须在预检中明确处理边界，不能偷偷续租或宣称
所有会话均无影响。

### 4.3 持久状态和冷启动

优先不新增Flyway：维护状态保存在应用专用0700目录的0600、原子替换、追加快照的
控制日志，审计写入现有core审计服务；不建立第二套文件台账。进程内许可是运行状态，
不能拿新进程active=0推断旧进程没有未完成工作。

- 正式候选显式启用维护控制，并在启动任何文件Worker前读取固定QUIESCENT状态。
- 文件缺失/损坏、未知版本、错误runId、前次未干净完成或审计不可用时不开放文件处理。
- 维护控制文件由一个应用进程持有独占文件锁，绑定进程启动身份、构建指纹与代次。
- 不宣称文件与DB是一个原子事务：关闭入口先落安全状态；开启前必须有审计意图成功
  回执，再做受控状态切换。任一步失败留下可恢复收据并保持/回到拒新状态，不悄悄放行。
- 意外重启或失去协调者后保持QUIESCENT/RECOVERY_REQUIRED；恢复须检查原工作和
  原进程，不能凭TTL结束自动开放。
- 如果实现阶段证明无法用现有审计与本机控制日志安全满足幂等/恢复，停在候选设计复核，
  由main重新裁决下一迁移号；本文件不预占V110，也不偷偷改V109。

控制目录中的锁对象与状态对象必须分开：

```text
maintenance/                 # 本机私密0700目录，非NAS/共享目录
  owner.lock                 # 0600固定inode；持有期不替换、删除或重建
  state.json                 # 0600；同文件系统原子替换
  journal/                   # 0700；追加阶段快照，不覆盖旧收据
```

应用先安全打开`owner.lock`并持有FileChannel/FileLock，再读取/更改`state.json`。
`owner.lock`从不作为原子rename的目标；新进程不能通过替换锁文件获得另一把“有效锁”。
父目录、锁文件身份或权限变化、路径变成symlink、锁无效均关闭新准入并进入恢复状态。
第二进程拿不到原稳定锁时不得启动文件Worker或根据state内容宣称自己是owner。

状态写入只用同目录唯一临时文件，完整写入、验证并按本机已验证方式持久化后执行
atomic move，再确认代次/owner关联；不支持原子替换或持久化保证时不降级为原地截断。
状态文件可以变化，锁文件的句柄/inode必须持续不变。锁释放只发生在owner正常退出/
受控交接，不能为“清理临时文件”删除`owner.lock`。隔离需验证替换state后第二进程
仍拿不到锁，以及异常重启、状态回退和控制文件替换均不能打开准入。

新程序显式配置 `server.shutdown=graceful` 和有界关闭等待，作为第二道HTTP保护，
但不能用它代替后台许可计数。

## 5. 第一次旧版过渡桥：具体方案和限制

这一节是**需单独批准并通过隔离演练的提议**，不是现有能力或执行授权。
不在正式机器上边试规则边决定能否用。

### 5.1 网络拒新 I

1. 新建独立本机维护响应器，只返回统一503/no-store，不提供修复、转发任意URL、
   账号或文件能力。云端三站点仅临时API维护规则，静态包不替换。
   不记录URL、分享token、提取码、Cookie或请求体；只留runId、类别和统计。
2. 云端Nginx使用备份后的独立配置版本切换；新worker拒绝相关API，等待旧worker
   自然退出。不能仅凭reload成功判断旧请求结束。
   必须以执行时最新配置为父版本做窄补丁，配置指纹漂移即停止，不能用旧A配置覆盖
   Collab或其他会话的新站点配置。
3. Mac使用本机管理员授权的**专用、单次runId anchor**，仅将所有已知接口上新建的
   TCP8080连接导向维护响应器；覆盖IPv4、IPv6和loopback。既有连接不重置，允许完成。
   不flush全局PF/state，不改NAS/MySQL/18443/18444端口，不改默认网络路由。
4. 原生PF挂钩、现有动态规则、接口集和root能力须先只读核对。若只能通过重写/flush
   全局规则才能生效，或有一类直连无法覆盖，就**不采用此桥，NO-GO**，不得弱化为
   “估计没有其他人访问”。当前磁盘pf.conf不是生效规则证明。
   只能使用已验证的现有动态hook及本run专用anchor；不新增或重载系统root规则。
   如需PF enable引用，只持有/释放本run引用，禁止全局disable或回收其他组件引用。
5. 管理健康检查使用0700目录内的Unix socket控制通道。响应器仅允许固定的只读
   health请求，由固定本地源端口/五元组的私密探针访问旧/新后端；不能把整个loopback
   或所有本机客户端列为例外。此例外及源端口占用/代理递归必须在隔离实机验证。
   做不到就不发正式切换命令，不临时扩大白名单。

### 5.2 已在途HTTP自然结束

- I区分`CONNECTION_ADMISSION_REDIRECTED`和`REQUESTS_CLOSED_AND_DRAINED`两阶段：
  前者仅证明新建TCP被重定向；旧keepalive/H2连接仍可能发新请求，不能提前说全部
  新HTTP已经503。只有下面网络与服务器工作条件均满足，才能进入后一阶段。
- 记录原Nginx worker、旧应用PID和其已接受8080连接；待旧worker与非探针旧连接
  自然结束，探针最后一次只读health完成后自身也关闭。
- 无法分类的长连接也保持待排空，不按“看起来是聊天/空闲”擅自排除。
  超时要求用户退出相应页面或取消本次窗口，不发送RST、不强杀连接/线程。
- Thread.print、日志、连接数只作相互佐证；真正拒新由I完成，不能用一次线程样本
  代替I。每类公网/内网/本机入口都需实测新请求被维护响应器拒绝，未知入口仍为UNKNOWN。
- 不能只数ESTABLISHED或只冻结安装I瞬间的已accept列表：I前PF state、半握手、
  listen backlog稍后accept、CLOSE_WAIT/半关闭及反代取消都要纳入。无旧连接是必要
  网络条件，不是服务器处理/repair子工作已终结的充分证明。
- 完整性repair的普通ExecutionException会继续等待其他future，现有行为应保留。
  父InterruptedException/不响应中断的子工作属于单独故障注入用例；未证明普通客户端
  断开会中断父线程，也未证明现网存在孤儿上传。若旧版仍有处理或子工作，桥继续等待；
  若无法取得其结束证明，就拒绝停旧，不能用shutdownNow名称代替await/终态证据。

### 5.3 旧程序后台正文屏障 L

原三表READ方案不够。桥接提议是在HTTP拒新及预先空闲后，由一个不重连的会话取得
以下**有界、临时混合表锁**，只在首次旧版过渡使用，不作为长期业务机制：

- `data_asset_scan_tasks WRITE`：阻止新scan，也阻止enrichment重新选择已完成scan。
  现有enrichment事务在全文SHA之前已读取scan表，取得WRITE锁应等待其自然提交。
- `data_asset_jobs WRITE`：阻止checksum任务新领取；已RUNNING的正文工作仍须按台账
  和自然完成证据拒绝切换，不能因拿到表锁就认定正文结束。
- `data_objectification_jobs READ`、`data_object_migration_tasks READ`：阻止新队列/
  migration入场和claim；已有工作按持久状态检查。

这是相对旧READ方案的锁模式变化，**本轮不执行，也不视为已批准**。必须用MySQL8.0.39
和8.4隔离演练记录真实及隐式外键锁集合、阻塞范围和对旁路/事务的覆盖。不得为通过
测试升级成全库锁。若锁扩散会影响范围外服务或等待无法在短时预算内完成，拒绝此桥。

窗口判断须由持锁会话查询已锁表；不能沿用会被自身WRITE锁挡住的独立读连接。
所有权由独立只读performance_schema连接按精确session/thread/table/type核验；
持锁会话不得START TRANSACTION、静默重连或复用普通查询器。锁获取失败时释放自身
已获资源，旧程序继续运行，不强制推进。

重要区别：完整性修复没有覆盖全文的事务，所以L不能排空它；它由I拒新及HTTP连接
排空处理。checksum job由RUNNING台账加L处理；事务内enrichment由WRITE锁的取得/
持有证明处理。每条路径必须有独立红灯反例和绿灯证据，不能混为“队列空”。

### 5.4 独立异步文件/云缓存Worker的额外门禁

旧A还有两组在创建HTTP返回后继续执行的独立工作，不能由第5.2节代替：

- `FileTaskWorkerScheduler`由`delivery.file-task.worker-enabled=true`加载，默认false；
  `data_collaboration_file_tasks`的PENDING任务由其领取并做ZIP/批量/目录复制，
  `runMaintenance`还会恢复lease、处理过期和cleanup。
- `FileDeliveryCacheWorker`由`delivery.file-delivery.worker-enabled=true`加载，默认false；
  `data_file_delivery_cache_attempts`及entries独立claim，HTTP返回
  DIRECT_AND_WARMING之后仍可读取来源和并发上传COS part。同开关还加载quota cleanup；
  share deadline scheduler另由`delivery.file-delivery.enabled`控制。

期限/通知调度须单独分类：若证明仅做有事务保护的截止状态/通知，既不产生正文工作
也不触发清理，就不把它冒充在途正文任务；若会释放引用并激发清理，则按对应清理链
纳入。不能因调度器存在就无区别阻断全部平台元数据功能。

**本设计不据默认值断言当前正式禁用，也不据代码存在断言正在执行。**
当前旧版首桥L不包含这些表，不自动扩成六表/全库锁。正式首桥须逐组满足以下之一：

1. 有与当前旧PID/JAR/启动参数、环境及完整受保护配置链绑定的解析后证据，证明相关
   Worker/cleanup不加载；不是只看某一个文件写false、缺少环境变量或日志没有出现。
   同时仍检查是否有遗留未完成工作，不能把禁用当作任务已成功。
2. 若启用，I拒新后证明其所有生产者均被封闭，并在同一窗口自然完成全部在途工作。
   任务、租约、multipart/futures及清理候选都核对；PENDING、过期可恢复、将来到期重试
   和窗口内将变得可领取的工作均不能遗漏。不得只按`next_attempt_at<=NOW()`数一次。

文件任务还要排除窗口内会到期/进入cleanup的产物和票据；云缓存还要证明无正在淘汰
的claim、无可触发的配额清理，已封闭生产者后额度不会因新准备任务跨高水位。
没有这组证明时，保持NO-GO，不延长业务期限、不取消任务、不清COS以腾出维护窗口。
既有过期lease不能直接当成无活跃part；须核对所属执行器和最后工作完成收据。

若启用Worker不能自然排空或无法证明没有独立生产者，此首桥不适用，需另提窄停止/
排空能力交用户决定。不能临时依赖即将停止旧JVM的`@PreDestroy`去完成未验证的等待。
新G必须直接覆盖这些Worker的外层tick/poll和子工作；旧版本不能假定已经有G。

### 5.5 过渡顺序

`备份/校验 -> 认证暂停Autopilot -> I拒新/HTTP自然排空 -> L/精确工作重验 -> 停旧 -> 新G=QUIESCENT -> 恢复入口 -> 认证恢复处理`

1. 备份数据库、JAR、启动配置及所有要改的网关/anchor状态；备份hash在I/L之前完成。
   Autopilot按现有认证入口暂停，前后证明不会复活旧PAUSED任务；不直接UPDATE。
2. 安装并验证I，等HTTP自然结束；重验接口清单、旧PID、包/配置、挂载和ClamAV。
3. 满足第5.4节的独立Worker禁用或实际排空证明，取得L并检查无PENDING/RUNNING scan、
   活动asset job/queue和C3 writer。不能擅自清除
   七条历史RUNNING；必须从执行器/入口排空证明其无在途所有者，无法说明就拒绝。
4. I、L、期限及旧PID仍准确时才停旧程序。再次要求旧PID消失、8080无旧listener。
5. 旧程序完全退出后释放L；新组合JAR在文件G=QUIESCENT下启动，所以不需要让表锁
   长时间跨新程序启动。新程序的拒新须在Worker启动前生效，不能等health之后才关。
6. 经私密只读探针确认PID/JAR/health/G代次和静默计数；按新程序门禁做只读契约核对。
7. 恢复I到原网关/anchor状态，但G仍QUIESCENT；此时应用本身阻止所有新文件处理，
   管理员通过正常DataHub会话验收/结束维护，无需导出登录令牌。
8. C3仅按后续已批准的精确范围恢复；不能把G恢复OPEN当作无限对象化授权。
   若需要只放行三文件，必须先验证独立的精确范围约束，不以临时手填旧台账绕过。

公司NAS共享始终可用；短窗口限制的是平台文件操作，不是员工NAS办公。

## 6. 失败、回滚和恢复

| 阶段 | 失败后的处理 |
| --- | --- |
| I/L前 | 不停旧程序，不自动调用rollback；保留错误与原状态。 |
| I已安装、旧程序未停 | 释放本次L并恢复本次I；旧程序自然继续。Autopilot若仍PAUSED，明确要求认证恢复，不假报原运行态。 |
| L/协调连接丢失或期限耗尽 | 停止扩大动作，重新检查实际持锁与进程；不拿旧收据继续bootout。若未停旧，退回上一行。 |
| 旧已停、新未健康 | 维持I；先重新取得适用于旧包的L，启动精确旧JAR，私密health通过后恢复I/L；无法恢复则明确人工维护，不放行业务。 |
| 新程序已QUIESCENT | 保留G/I或按验证后的恢复顺序回旧；不还原数据库，不删除A10/C3成功数据，不回收对象。 |
| 已恢复正常处理 | 原切换收据关闭或30分钟到期，不能随时用它停服务；另走新维护排空和批准。 |

过渡桥整体截止建议15分钟；获取锁建议最多5秒；HTTP/后台自然排空预算建议各5分钟。
各阶段还受剩余整体预算约束。这些是待演练的发布预算，不是强杀定时器。
任何阶段超时都不得把未完成工作标成完成。

恢复收据必须分别写明：应用是否恢复、G状态、网关/anchor是否精确恢复、Autopilot是否
恢复、任务和BIM计数是否一致。某一项未知不能只因health200就宣布完整恢复。

## 7. 最小产品/运维差分

- 一个共享应用准入/工作许可组件、维护控制服务/Controller和少量DTO。
- 在第4节列出的现有入口接线，不复制Repository/文件台账，不修改C2内容判定规则。
- 利用现有账号/SUPER_ADMIN/审计；DataHub只加一个小型管理员维护面板或复用管理员
  入口显示状态，不改Collab/miniapp源码。具体UI在后端设计批准后另做最小接线。
- 冷启动QUIESCENT配置和明确graceful shutdown；默认业务配置/Worker开关不漂移。
- 独立旧版桥：维护503响应器、私密只读health通道、精确anchor/云端API配置及回滚脚本。
  只生成候选，不安装为额外常驻平台，不修改系统root规则集或正式配置来“试一下”。
- 预计无新业务迁移，最终版本号以实施时最新main核对为准。若确需结构变动，重新提交
  范围和迁移裁决，不占用/改写已执行版本。

## 8. 必须通过的隔离验收

使用精确旧A JAR、C2产品及新G组合JAR，绝不以两个新JAR代替旧版过渡演练。

1. 每条第4节入口在OPEN正常；DRAINING后零新正文/对象副作用、无假job、无错误清理。
2. 在途HTTP修复、checksum job、enrichment和queue各自人工门闩延迟：维护必须等完；
   不能在父future提交后、流未关或事务未提交时报告QUIESCENT。
3. 真实MySQL8.0.39/8.4：混合L锁实际集合、所有权/失联/隐式释放、旁路与竞争反例。
4. 本机隔离端口模拟IPv4/IPv6/loopback/网关新连接；所有新请求确实503，在途连接
   完成且不被RST。私密health例外不能访问修复、分享、正文或任意URL。
5. 旧A在I/L下自然排空并停止；新组合JAR在G=QUIESCENT冷启，释放L也零正文/任务；
   后续才经正常权限恢复。反方向旧A回滚同样完整实跑。
6. 动态接口变化、未知入口、锁等待、连接丢失、探针/sidecar崩溃、配置审计失败、
   过期runId、操作人撤权、旧PID替换、原网关恢复失败都必须准确fail closed。
7. 全后端/契约回归；C2扫描内容绑定反例保持通过；A10身份和历史记录不回退。
8. 正式环境只读前后指纹、无正式任务/对象写；隔离资源和权限改动完整清理。
9. ZIP/目录复制/批量创建HTTP已经结束，但独立Worker仍在正文/产物阶段时，不得切换。
   云缓存返回DIRECT_AND_WARMING后延迟source stream/part future，也必须阻止QUIESCENT。
10. Worker显式禁用、启用但自然空闲、活跃、延迟重试、过期可恢复lease、将到期cleanup、
    未归属multipart各有反例；配置解析链不完整或producer覆盖不全时返回UNKNOWN/NO-GO。
    没有通过增加L表数、取消业务或清理COS把红灯变绿。
11. I前已有keepalive/H2在I后继续发请求、旧PF state/握手/backlog稍后accept、半关闭和
    客户端取消分别实测；不把新TCP503等同旧连接不能再送请求。客户端断开与人工父线程
    interrupt分开测试，未完成子工作必须阻止停旧，不能把故障注入写成已发生事故。
12. 原子替换state不替换owner.lock；第二进程、锁路径替换/权限变化、持久化失败、
    异常重启及状态旧代次均不能获得或恢复OPEN。确认锁之后、进程副作用之前的失锁
    交错亦必须拒绝继续；周期心跳不单独构成完整协调证明。
13. 四类读取入口分别验证SOURCE_ACTIVE、SOURCE_MISSING_CONFIRMED、SOURCE_BLOCKED、
    无权限及当前/指定历史版本：DataHub行download-decisions、Collab当前
    delivery-download-sessions、Collab指定revision download-tickets、DataHub详情
    access-tickets。分别记录源门禁、缓存准备、COS HEAD/session、对象开流及repair。
    本维护批次不擅自统一其业务授权规则，不换入口绕门禁求成功；规则差异若需修复另行
    明确范围。A10既有CURRENT/FIXED成功记录保留，不反推当时未捕获的具体分支。
14. 浏览器目录/搜索预加载、缩略图、发票据时开流，与真实GET、Range、非法Range、
    取消/中断、重试、预取均累计计量；区分应用输出与NAS/MinIO/COS实际读取。
    存在性/元数据HEAD不代替应用GET的版本固定证明。若无法观测和硬限整个链路，就不
    做受限正文验收，不能用旧大小、一次点击或客户端Content-Length保证不超预算。
    治理P2的50,000,000B是单批候选验收预算，不是新增平台文件大小上限；不与C2三文件
    的其他预算合并或自动扩大。

只有以上通过并经独立复核后，才重新生成唯一发布包、申请包含桥接维护权限的正式
授权。先前对68f3或旧ops的回复不得挪用到新的组合候选。

## 9. 需要用户决定的内容

建议先批准**此设计的开发与隔离演练**，不批准任何正式切换：

- 允许增加统一升级维护能力，并验证一次旧版过渡桥。
- 过渡桥涉及Mac管理员权限和临时云端API维护，但只在隔离先验证；正式应用另行明确批准。
- 如果本机无法安全、完整控制IPv4/IPv6/loopback新连接，不要求提供密码到聊天，
  也不弱化条件，改为报告实际缺口并重新选择维护方式。

当前无须用户提供密钥；未来管理员权限如确有需要，由本机安全交互完成。

## 10. 参考依据和证明边界

- [Spring Boot 3.3 平滑关闭](https://docs.spring.io/spring-boot/3.3/reference/web/graceful-shutdown.html)：
  配置支持现有HTTP完成并停止接新；不是本项目当前已开启或后台处理排空的证据。
- [Nginx配置切换](https://nginx.org/en/docs/control.html)：旧worker会继续服务旧连接；
  因此reload成功不等于在途请求为0。
- [MySQL8.0 LOCK TABLES](https://dev.mysql.com/doc/refman/8.0/en/lock-tables.html)：
  锁会话、事务与隐式相关锁必须按实际版本演练，不能沿用三表READ的结果推断混合L。

上述为设计依据。当前没有进行桥接实验、正式锁、网关更改、服务重启或正文修复。

## 11. 独审与修订状态

对7365691及7413ee2增量的独立设计报告为：

`/Users/vc/.zhuoyu-delivery/acceptance/content-stability-20261030/isolation/maintenance-admission-legacy-bootstrap-design-review-20261031.md`

SHA `9f2e1dc5caad385b079862db53332441fa6faf3e1a48b7c5f11b6af548c1440b`。
其结论是DESIGN_GATES_UPDATED / IMPLEMENTATION_AND_ISOLATION_PENDING / NO_FORMAL_GO，
不是产品或旧版桥验收通过；未确认新的现网P0/P1事故。

本次据此澄清稳定锁文件与原子状态文件分离，补旧TCP/H2/半关闭/backlog、异步扫描
监听和条件性父中断的证明边界。原报告固定切片不改写；新文字亦不构成实施、环境或
正式批准。该段为设计时记录；后续直接用户要求与开发边界审计已允许独立开发/隔离
验证，不再将重复的泛化设计确认作为本地开发阻断。正式桥接与发布边界不变。

读取入口的补充来源为固定A源码附录：

`/Users/vc/.zhuoyu-delivery/acceptance/content-stability-20261030/isolation/application-read-path-boundary-addendum-20261031.md`

MD SHA `864c2da0e702197e32e7ef5cd374715403281532fc7baf98b75284d872f40075`，
JSON SHA `9ff25575f39b20183fab5a7aa0db1ef3b4486a90c6d4d47d8f1c6e2d4c7b76c7`。
主线程已本地核SHA并读全文，未重新调用任何读取入口。附录不新增已证实P1，也不证明
某次浏览器导航实际走过自动探测或repair分支。原浏览器记录只证0用户主动下载/预览/
治理执行；自动探测字节/写入未知，不改写旧记录或虚构网络计量为0。
