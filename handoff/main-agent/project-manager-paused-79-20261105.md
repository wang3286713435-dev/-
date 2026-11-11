# DataHub 79% 暂停检查点（2026-11-05）

用户最新规则为 79% 自动暂停、80% 硬上限，取代目标卡旧 40%。UTC 2026-11-04 21:44:01 root 实读 codex primary usedPercent=79。停止新工作，等待用户明确恢复，不随额度重置自行恢复。

## 已确认停止

- root 子代理 metadata_resume 已中断；office_resume/simple_permissions 此前已完成，无运行子代理。
- main 会话 019dfb57-39b4-7632-8cd7-509a37e2b201 明确回报暂停，无其运行测试/构建，无子会话；HEAD 8257fcb4，产品 42e7c112，工作树干净。
- metadata 的测试 session15501 已自然退出 1，不再发信号。root 接管其精确隔离 MySQL832c清理确认：UUID正确，4系统schema，其它连接0；随后有序stop，UTC21:44:47.926849635Z Exited/0、PID0、OOMfalse、restart=no。卷保留。正式数据库、共享MinIO、P6、NAS、正式服务均未停止。
- 额度监控 datahub-40 已工具更新并文件读回 PAUSED。其他历史会话没有本次暂停确认，不声称全部远端会话均已停。

## 已完成但尚未正式部署

Worker/前端/Office/成员权限完整应用隔离 N PASS，冻结JAR SHA8a24c43fb661f2f1cdc43f8e230fdf438b93f1be61e8337a6f92a3a48e8f7679。候选配置45项Spring解析全匹配；启动模板未注册/加载。正式Flyway106条已执行checksum全匹配，110-115/117/118待迁移。NAS项目根可读。

main物理别名引用checkpoint42e7c112最终6边界测试PASS、14表21行真实链1/1PASS，日志SHA已root回读。只读准备，不是正式清理执行；单来源250refs/1MiB上限仍是全库适配阻断，恢复后必须补磁盘完整大分支引用，不能截断后标complete。

## 最后失败与未验证代码

V109完整16触发器静态profile已fresh核对正文/顺序/SQL_MODE；root代码c8f5b04c+0b2257c2。纯证据及篡改校验2PASS。首个真实SQL场景安装后返回 INSTALLED_TRIGGER_METADATA_MISMATCH，未进入业务场景，不算16触发器SQL通过。随机schema rr_v82_06188e84940543f302ba 已清理。私有证据目录 empty-platform-reset-20261105/v109-trigger-sql-final-20261105。暂停时保留了metadata-mismatch诊断输出代码改动，尚未运行验证；恢复后先定位具体元数据差异，不降低比较要求。

## 完整目标仍未达到

正式平台未清空、未迁移、未切换。剩余：修复并验证16触发器fixture；大分支完整引用；V2执行与审计保留/可恢复回执；持续强停写保护；正式规模隔离恢复；MinIO GetBucketVersioning仍403；本地仅约20GiB，待用户工作盘路径和真实容量预算；项目属性后续更新在SMB原子替换限制下的方案待定；正式零项目/零项目副本回读和用户首次导入、公网员工验收。NAS原文件、账号权限配置、操作记录和共享数据保持保护。

## 用户最新交付范围与恢复条件（11 月 5 日）

用户明确要求在本轮账号额度恢复后继续。工作结果是可由用户从首页亲自导入首个真实项目的零项目平台。清空旧 DataHub 测试项目及已确认专属于旧 DataHub 的 MinIO 副本（包括历史版本）。先以实际部署配置核实数据库、桶或专用前缀，停止会补回旧数据的写入程序；只在已核实的范围内操作，保留账号、权限、操作记录和其他系统的数据。NAS 项目源文件受保护。已获准使用 NAS 独立备份目录存放需要保留的数据。不为可舍弃的测试副本逐个修复、归档或恢复。已有暂停时的技术缺口保留为历史证据；复工先判断是否影响这条交付路径。

交付验收以实际服务读回为准：首页显示零项目，旧 DataHub 项目副本为零，重启后仍为空。首页“新增项目”可用；用户自己选择真实文件夹、填写属性，核验自动编号、对象化进度、协同文件树和 Office 预览。用隔离样本检查功能，交付环境的首个真实项目留给用户导入。


## 2026-11-11 本轮恢复核验与并发排程

- 已根据用户明确的“额度恢复后继续”恢复本轮工作。实际 Codex 周窗口已更新：usedPercent=1、resetsAt=1794993819、ordinaryUsageAllowed=true。datahub-40 已切回每 5 分钟监控，79% 停派、保存和暂停规则不变。目标卡仍显示 paused；不声称目标卡已恢复，目前不妨碍本轮授权工作。
- 正式后台已由协同平台会话在 11 月 5 日更新，当前 PID82629，label com.zhuoyu.datahub.backend.v109.temporary.13ea7d37.1793891358372，JAR SHA256 73b69ae84fc014950f16ff274b5d80b485c76f0b8fa4bd839b05e9e090235def。不得用本会话旧候选覆盖后续 TEMP 功能。
- 当前 loaded plist 的 13 份 additional 配置、环境变量和命令行覆盖复核：MinIO endpoint=http://192.168.1.181:9000，bucket=zy-datahub-assets-prod，凭证指纹与旧基线相同。GET versioning 仍 403；根层只读列表成功，前缀 derivatives/、objects/、projects/、staging/。这不构成桶排他所有权或允许删除的完整证据。
- NAS 已挂载。未启动测试数据库、未执行发布、迁移、数据库删除、对象删除或 NAS 写入。本轮只读回执在 /Users/vc/.zhuoyu-delivery/acceptance/project-manager-empty-release-20261111/。
- Collab Root 019f595a-9b85-7a60-80b3-94a6eb42baa0 正在准备另一个已授权的软件配对发布，已向用户询问软件发布与归零的次序。main 019dfb57-39b4-7632-8cd7-509a37e2b201 为共同后台写入 owner。两个授权不是相互撤销；排程问题答复前保持正式写入 HOLD，避免两个窗口并行。归零范围原有授权无需重复索取。
- 下一步：接收排程答案与新软件实际部署回执，核定专用桶/前缀及保留账号、权限、审计的最短表级清理清单；停住会补回旧数据的生产者，再在统一窗口实施。保留后续协同代码成果和所有 NAS 源文件。最终要求仍是实际首页零项目、专用旧项目副本为零、重启不补回；首个真实项目由用户添加。


## 2026-11-11 排程确认后执行交接

Collab Root 转达用户明确选择“先由原会话完成已获准的归零，再发布临时空间”。main 的全表方案已提交 2769ed92859b498f94e7e9e9843b1f5a557ddfbd，root 已审阅195表分类（25 KEEP、146新活动库为空、24精确保留/归档策略），批准可逆的新活动schema路径。原库完整保留为只读操作档案，不声称物理清空旧数据库。main独占DB/8080/18443停写和切换；root独占本轮MinIO清理，不重复停止服务。修正新autopilot必须PAUSED、旧NAS全目录自动收录关闭，首个真实项目仍由用户手动添加。

main报告已新建delivery_platform_active_20261111_1794407612132并完成195空表，FK仍在构建，尚未复制保留数据、尚未切换在线配置。原库与线上服务保持不变；该准备态不允许提前删除MinIO。

root全量只读列举当前桶96553版本、0删除标记、约1.2946TB，全literal versionId=null；ListMultipartUploads完整0。对象分布符合旧项目files、历史uploads及DataHub objects/derivatives/staging用途；11月5日以来新建项目0，账号头像/头像对象0（main实库证据）。这些仍不是最终停写清单。scope-before-drain-NOT-EXECUTABLE.json明确afterDrain=false，不得用于正式执行。

精确副本清理器已提交159b2ba4，14模拟安全测试root实跑通过，独立静态审阅无P0/P1。正式执行要求main给持续停写回执、重新完整列举冻结scope、dry-run全量匹配后再逐批显式版本删除；STOP文件路径为 /Users/vc/.zhuoyu-delivery/acceptance/project-manager-empty-release-20261111/STOP-MINIO-RESET，出现任何模糊响应须重新盘点而非盲目重试。此时尚未发任何正式对象删除请求。

TEMP候选5bdb1f43尚不含manager的初始化/metadata/Office及8份V110–118迁移。backend_manager_temp_integration在本manager checkout仅backend/**合并双方语义；Collab Root在其checkout合并Office等待、重试、灰色扫描提示，保留TEMP/IFC/下载决策。不得部署任一旧包覆盖另一方功能。root的DataHub前端发布入口另在只读核对。

用户随后通过本机隐藏密码框完成存储设置。官方mc二进制已从官方GitHub release获取且SHA校验（a877fd0c183409da9f20f9d6e1811987298bbbca1aa03428eebdffba79fb9445）；没有保存管理员凭据。目标桶已启用版本控制，原app用户新增policy datahub-office-version-read-20261111-c0d99d67仅含该桶GetBucketVersioning及桶内GetObjectVersion，原两个policy和密码保留。mc与独立SigV4 GET均以app身份读回Enabled，先前403阻断已解除；回执datahub-office-version-read-20261111-c0d99d67-receipt.json。未删除任何对象，最终停写列举须同时覆盖旧null和之后可能新增的native版本。


共同backend已提交4d31d141a6715253805eba04849571a248c2f42a（81文件），10模块编译、67类594项针对性测试和独立静态审阅通过。共同JAR初始固定b021e4d15144838ef6fa6e1a61ee8ddb1fbac86d0e0ef482364ee4bc39cb1328；联合隔离run-a中manager两文件收录、Office 202转PDF200、成员未加入/加入/移除、外部metadata读取，以及TEMP创建/重放均通过。TEMP上传因新fixture错填单文件relativePath=filename返回400，已只修fixture；run-a三容器/PID/合成目录已清理。全量clean package正在做，之后按ZIP entry内容比对并冻结实际共同JAR，再补完整HTTP链。不得把run-a标全链完成。

共同Collab产品6e41b5dc20a0a201c2b35317bc70e6db8ec113b7，权威封包/acceptance/collab-temp-preview-frontend-20261111-6e41b5dc-r2；765测试/typecheck/build通过。Collab Root独占其最终静态切换。DataHub仍旧站点无按钮；root只读已核对manager冻结123静态文件均匹配，最终与285旧独有assets合成408文件单站发布，禁止运行过时双站activation脚本。

main新活动schema结构校验已PASS（schema-prepared.json），现在验证保留数据；旧8080/18443尚未停止，新库尚未切为活动、旧MinIO尚未清理。正式零项目/零副本交付仍未完成。当前额度最新实读5%，79%规则不变。

2026-11-11 15:22 UTC：main 的 preservation-prepared.json 已由 root 回读：新活动库 163 张业务/归档表为空，项目/文件/BIM job/分享为零，30 项账号与全局保留表校验通过；182 账号、autopilot PAUSED、BIM 自动化关闭、node PAUSED，新账号无旧库访问权。此为在线准备快照，finalFrozenSnapshot=false，停写后仍需最终重复制。

DataHub 单站候选已远端暂存（没有正式切换）：/opt/zhuoyu-datahub/releases/project-manager-2b4101f4-20261111，123 候选文件与 285 旧独有 assets 合并为 408，逐文件 SHA 校验通过，旧根及 live 配置软链保持不变，Collab 未触碰。回执位于 acceptance/project-manager-empty-release-20261111/datahub-static/remote-stage-receipt.json。新 index SHA93cf0ba5696a6bc1d1e1a25836d5a6bb8b4137a04a38bc1b0c6ad9436b75a64e；暂存配置 SHA2a2dd2ca3213bc45a9fd684e638c355a5c9a8fe6cbc0010259bdfdc3e18487a2。

共同 backend 全量 clean package 首轮 295 类/1823 项：0 断言失败、2 测试 context 错误、8 skip。两个错误均为旧调度器测试缺 ProjectAssetReadScope mock。root 已审阅 import+withBean 两行 fixture 修复并授权 agent 完整重跑，不改产品权限语义；最终发布 JAR 尚需据完整构建及联合 HTTP 结果冻结。Collab Root 确认真实前端单文件 relativePath 为空，15 项上传测试通过，r2 不需修改。

2026-11-11 后续验证：全量 r2 的旧IFC两测试类出现短预算超时，原样两类92项复核20 failures/2 errors且失败集合变化；两测试类和对应runtime与TEMP产品SHA一致，不在81文件产品改动内。自有线程快照在lstat/toRealPath/launch fence，本地小文件fsync探针很快，不能武断归因为fsync。未改IFC产品/测试，未称全量通过。main请求备份期间不再启动额外Maven，root遵守；agent只以固定b021做联合HTTP run-b（session10033），后续reactor方案待IO安全点。

main整库NAS加密备份r1因每16KiB查SMB状态过慢而精确停止，保留加密partial/key/audit，原库不变。r2新key/nonce及缓冲改进继续。root明确收敛交付前置：旧库完整保留只读为主恢复边界；优先完成账号/权限/配置等必要可解密档案，不把完整旧测试数据加密档案或全量恢复演练变成无限交付阻断。正式持续停写仍未确认，MinIO零删除，DataHub静态仅暂存未切换。

## 2026-11-12 凌晨（UTC 11 日 16 时前后）继续状态

- 调度器测试 fixture 两行修复及此前文档已提交 `05f0a61241ef5f734086fca72be14032406973b3`，产品相对4d31不变。未改两个旧IFC runtime测试或产品。
- 可选全库备份 r2 也已精确停止：main回执Node57715/child57720/container mysqldump56455均不存在，root归档大表SELECT=0；root独立核Node/child absent，load从106降至15.95。r1保留269,788,200B、r2保留544,467,768B纯密文partial及本机key/failure审计，完整历史加密档案未完成，不是正式归零门禁。原数据库完整保留作为主回退档案；必要小档案在最终停写/重复制后串行完成。
- 联合HTTP run-b因180秒启动期限失败，日志实际持续完成Flyway并到Filter注册，没有产品异常栈；Java/三容器/私有目录已清理。只将私有fixture启动等待改为420秒。
- run-c（固定b021，目录backend-integration/http-union-20261111-c）实际通过NAS Worker两文件、Office PDF200、员工成员资格往返、外部metadata编辑，TEMP创建/重放、单IFC prepare/part/finalize、filetree/model inventory均200。随后私有SQL证据JSON解析失败；已定位mysql batch转义，用HEX(JSON_OBJECT)解码修复，不改产品。尚未完成存储字节/版本证据、EICAR拒绝、TEMP成员权限，不能标整套PASS。余下接口契约已静态核对，证据run-c-parser-and-remaining-contract-audit.json。
- run-c Java63334、三个精确CID、privateRoot已清理并独立核验。本线程无运行Maven/容器。main已收到IO窗口，先精确停旧两个服务/限制旧专用DB账号写入/最终复制/必要小档案，随后给root持续停写回执。未收到回执前root不删MinIO。
- main提供Windows Worker fresh状态：本地23:53–54 Manual/Stopped/PID0、精确Worker进程0、运行WSL发行版0；未启动或改证书。旧Mac8080/18443在最后main状态中仍未停止，18444两条CRL受保护。
- main正在落成小型cutover入口。独立窄审只读到了6行guard及12行测试（模块SHA5478ec2aa7197d82ab59986326bb85ed8d7c90d4345d800e49893adf8b957550）：仅能评价minioHandoff严格false才可旧版本回退、进程/端口/health三项一致的停止判断；不能把它称完整执行器审查通过。root不接管main执行权。
- DataHub静态仍只有远端暂存，未切live软链；激活辅助脚本仅在本机private datahub-static/activate_remote.py，未上传/执行。旧MinIO仍未发删除。当前账户实际周用量7%，79%停止规则不变。


## 2026-11-12 01:08 CST：实际专用 MinIO 清零，最终软件验证未完成

- main 已于 UTC 16:19:14 精确停旧 8080/18443、禁用两个旧 launch label，并将旧 DataHub 专用 DB 身份降为 SELECT/SHOW VIEW；18444 CRL、共享数据库、其他系统保持原样。持续停写证据与永久阻止旧可写回退交接在 releases/empty-platform-reset-v109-20261112-1794413922280/evidence。minio-handoff.json SHA9ad4b965fc05481123b06f5d31d1000db501f27fadc826ea40048e7ca33cc165，明确 minioHandoff=true。旧 DB 完整只读保留，不得恢复旧生产者。
- 新活动 schema delivery_platform_active_20261111_1794407612132 的停写后最终保留快照已通过；final-freeze.json SHAe2214d86f269f764d12fc33d3c17e10240cf3386466299820897f760ad26aa7d。必要加密档案1,742,293字节，AES-GCM+gzip认证回读通过，archive SHAa35131ea7965e3aed97e4d76b4b77805f3870a88bfeeb1877f89f50a59072c87。并非全旧库恢复演练，不再等待全量测试档案。
- 停写清单发现10个明确 smoke/readiness UUID 键（每个37B版本+marker），来源为 StorageService.providerReadiness 的写式探测。逐键分类和允许清单已冻结；不是隔离 fixture 污染，也没有证据把它归因于 actuator/health。backend agent 已将存储检查改为 bucketExists 只读，不再 PUT/stat/remove/createBucket；5例新测试通过，writable=null，不伪报写入可用，旧迁移写门槛未放宽。
- 第一轮删除 journal001 ACK96,539后完整复核仍有剩余，已停止且不声称成功。根因：MinIO encoding-type=url 的 Key/NextKeyMarker 应按表单语义解码（原始+为空格、%2B为真正+），旧 unquote错误且影响分页；VersionId保持不解码。修正 unquote_plus(strict)并拒绝坏编码，18模拟测试全过。官方 mc只读HEAD验证正确空格键存在、旧加号键不存在；保留原始XML页及旧执行源码SHA，不修改旧证据。
- 新完整冻结002清单33,519旧null版本、0 marker、0 multipart（原始35页）；scope SHA66b8278673e0e6ff8306069a658d91a5d747f3a1672b547342796795d2a1a0ed。新dry-run全匹配、fresh multipart和停写/交接守卫通过后，journal002独立执行68批，最终完整版本列举实际0。UTC17:08:24再独立GET验证当前对象0、全部版本0、marker0、未完成上传0，版本控制Enabled。权威回执：acceptance/project-manager-empty-release-20261111/minio-delete-20261112-002/independent-zero-receipt.json；complete.json SHA36863c1a144a9943a9005a9cc93bf3c22dea1839243870cac88b91c339232c3d。NAS项目源文件没有写入。
- 清理解码与DataHub只读状态中文提示提交31123b0d9eca5853bb33d0b18e163edd2a2e3c49；前端pnpm build含typecheck exit0，冻结123文件12,821,073B。新归档SHAda3e531bed1e4ad3a5d0fe981e3d409286f93e77265d8dc53affb5da9ed899cf；远端stage /opt/zhuoyu-datahub/releases/project-manager-31123b0d-20261112，123新+286旧独有chunks=409，index SHAda8b369a242fea2f3ab58e9acb26ae555945e34d4df8336f44192a31c44ea392。live仍旧根，Collab未切；此前2b410静态候选不再是最终候选。
- 完整backend r3为412类2679项1失败0错误12skip，原IFC JSON错误契约受1秒测试夹具预算影响；仅7个非超时契约夹具预算改10秒，针对性7例通过，所有产品预算和专用超时测试不变。r4 clean为296类1828项1失败0错误8skip，StorageServiceCleanupTimeoutTest原样1.0139秒失败；单例原样复核@Timeout5秒亦失败（case18.48秒，断言耗时8.125秒），不得淡化成只差14ms。当前agent执行默认全reactor ./mvnw package（无clean/排除/skip/retry），该原样测试本轮0.424秒已过，但全量尚未结束，不能提前称全绿。
- 下一步：全reactor通过→冻结新的共同JAR/迁移指纹→完成包含三次readiness保持存储0的完整隔离HTTP→main一次切共同JAR/新活动DB/配置→root只切DataHub静态→Collab Root切协同静态→实际API零项目及启动后MinIO仍0。旧b021 JAR不含只读修复，不发布。首个真实项目仍由用户自行导入。当前额度11%，79%停止规则不变。


### 2026-11-12 最终回归夹具修复续记

r5默认package实际806类4666例、1failure/0error/360条件skip，前9模块成功；唯一app失败是未改16场景离线生命周期脚本在外层waitFor(30s)超时。有效原环境单独测量自然完成45.986秒，PASS16/FAIL0/externalResourcesTouched=false，无剩余fixture目录；最初另一次嵌套TMPDIR测量被guard拒绝，证据保留且不用于解释原失败。只将该case外层预算改120秒，所有场景/产品deadline保留，测试helper日志改0600临时文件重定向+finally清理，超时精确回收自有后代。定向16场景JUnit通过。StorageService只读修复及5测试、7个IFC错误契约夹具、此生命周期夹具合计4文件提交b26287046948c172bd32f1fa21b81cdec70243e1。

r6默认package实际412类2679例、0failure/1error/12skip，唯一为interrupt合同测试在runningAfterAttestation.get(1s)准备握手超时，尚未触发被测interrupt；该例r5曾通过。只改该Future等待为5秒（仍必须真实完成），finally精确回收本例worker，runner2秒/join2秒/错误码/双absence断言均保留。所属55例全部通过，精确单文件提交022ae34356d2c7386eeb6203d266e6ac520fc42c。当前r7默认全reactor package进行中，无clean/排除/skip/retry；若再新失败先诊断，不自动无限全量循环。

当前正式服务仍停、专用桶实际0、最终新JAR/完整HTTP/正式切换尚未完成。正常主profile的@EnableScheduling不受spring.task.scheduling.enabled=false控制；该false只关闭旧Autopilot，新NAS/sync/FileTask/Office由独立enabled开关注册，已窄核源码。NAS实际挂载、expected-store-name/smbfs、Python SHA均与候选匹配。额度最新13%，监控仍ACTIVE每5分钟、79%停止；goal卡仍旧paused但本轮用户明确恢复授权有效，没有伪称goal状态active。


### 2026-11-12 01:44 CST：完整打包成功，固定最终JAR

r7默认全10模块package于01:43:15 BUILD SUCCESS/exit0，806类、总4666例（含360条件skip，实际执行4306），0failure/0error；无clean/排除/skip参数/retry。捕获的6个PID+启动时间身份全部独立回读不存在，未发信号，证据full-package-r7-process-exit-readback.json。此前r4/r5/r6失败证据保留，不改写为成功。

最终固定JAR：acceptance/project-manager-empty-release-20261111/backend-integration/artifacts/delivery-app-union-final-1bed8cdcdbc6ab29.jar，96,348,878字节，SHA256 1bed8cdcdbc6ab29971259e243ab856981a149f08256f8438e572198c231d57e，0400。源码022ae34356d2c7386eeb6203d266e6ac520fc42c，backend tree81f4cb52e208b7254b819e7dfc1aaaf1db8823f0；provenance/summary/payload comparison同目录已冻结。8份新迁移包内逐件SHA匹配、aggregate b4cabb75b2c891453e1aea9e18b62fe4679554c5b3f4c78344664862e8291595，不含V116，无新配置。

与b021包递归对照469外层/55,148叶项数量一致，无新增删除；只差delivery-data-steward.jar内StorageService类族（只读探测），其它模块/SQL/config字节不变。正式HTTP尚未用最终包运行，不得提前宣称全链完成。main临时接管约5分钟串行候选纯单测/ops窗口；agent只做冻结，无Maven/容器后台，待main回传退出证据后再启动最终HTTP。DataHub激活helper已上传到新staging目录，但尚未执行，live仍旧根；Collab亦未切。UTC17:41独立新回执storage-zero-pre-release-20261112-0141再次确认当前对象/全部版本/marker/multipart均完整0，未修改既有zero回执。


### 2026-11-12 02:59 CST：正式零平台后端与 DataHub 修订静态已发布，等待真实页面收口

- 最终固定 1bed8cdc JAR 的联合隔离 HTTP run-d 全通过：NAS 收录/对象化/目录树、DOCX 预览、员工成员资格往返、TEMP 文件链及 EICAR 拒绝；清理自有 Java/三个容器已独立确认。完整最终证据清单 SHA39930e78a453d78b32a5a7d74a1384c38026ef385b1e24c25447fc861af57a66，原失败证据保留。独立六格式 DOC/DOCX/XLS/XLSX/PPT/PPTX 使用真实 LibreOffice 转换全部通过；这是隔离验证，不冒充六格式正式浏览器验收。
- V115 首次正式迁移因 MySQL binlog=1/trust=0 与应用账号无 SUPER 失败。main 保留失败快照及可认证读取的小备份，在独立克隆完整复现并验证后，以一次性维护身份运行固定 Flyway repair/migrate。仅移除失败迁移的4张空表及唯一指定FK；未改产品SQL、全局trust、应用权限、旧16触发器、NAS。最终118版/114成功/0失败，182用户保留，项目/文件/对象/任务0；旧库完整只读保留。
- UTC18:42:13 main正式启动两个角色，8080/18443健康UP、实际listener与launch身份一致，均为固定JAR 1bed8cdc。NAS/FileTask/Office新Worker已启用；旧生产者/Autopilot/BIM/TEMP转换仍关闭或PAUSED。receipt：releases/empty-platform-reset-v109-20261112-1794413922280/evidence/combined-active.json。UTC18:43:16独立MinIO GET确认当前对象/全版本/marker/未完成上传均0，版本控制Enabled。NAS源文件未写入；首个真实项目仍由用户导入。
- DataHub先发布31123静态后，main真实admin登录发现空项目路由误拦超级管理员。精确修复提交aef0f8f77ec94fc0a1da66449bc938768510689c，仅router与真实守卫测试；复用simpleEmployeeIdentity，员工/OWNER/PROJECT_ADMIN不获豁免。red→green、10新增回归、296全量测试及typecheck/build通过。
- DataHub修订r3于UTC18:57:41实际单站切换至 /opt/zhuoyu-datahub/releases/project-manager-aef0f8f7-20261112；123新文件+344旧独有assets=467，逐件SHA验证、nginx检查及reload通过。index SHAe44c43ad2e43a3e5f82e925272dad04bddd9498d79cf17a1c1db0cedd2c4bc66。UTC18:58:24公网首页/login/catalog均200 no-store，新app/目录页/CSS/polyfill严格SHA一致；HTML仅精确归一化既有唯一Cloudflare beacon后与冻结index全字节匹配，保留原始hash，不伪称原始HTML相同。匿名projects API正确401。证据 acceptance/project-manager-empty-release-20261111/datahub-static-r3/。
- 剩余：main复用真实admin会话刷新验收零项目与新增项目两个入口（不提交项目），随后由Collab Root独占发布已冻结6e41 r2包，复核正式两站及零项目/零副本。未完成前不宣布整体验收完成。当前实际额度17%，79%暂停线不变。


### 2026-11-12 03:09 CST：DataHub r4 管理员管理入口补齐并发布

main真实管理员复验r3：首页零项目及新增两个选项PASS；随后发现adminOnly员工/存储诊断仍被旧权限码判定挡回首页。不能将首页通过当作管理中心通过。仅router统一helper增加strict SUPER_ADMIN豁免；默认管理员fixture改permissions=[]，直接遍历实际3条adminOnly路由（员工/质量诊断/存储诊断），普通员工/假角色无权限继续拒绝。提交ab1d149722288011f7396c1d8f4396c6ff016ad9；Red→Green、18路由case、全量304/304、typecheck/build通过。

Collab首轮静态切换后立即origin仍旧index，owner保护自动回滚且归还Nginx窗口，后端无影响。main串行授权root发布DataHub r4；UTC19:07:17成功CAS至/opt/zhuoyu-datahub/releases/project-manager-ab1d1497-20261112，123新+402旧独有assets=525逐件校验，nginx-t/reload通过。config SHA33e1e7d6213ebba12166e9160d6d63f03192b0f51048b6d17aeb27fb696407ff；index SHA54df8861dfd66948485c2069dd0486131a01b4e2f391b3536f6a0b61a725b6ea；入口app-C3gONOYL.js SHA0b3430a54eb7cb35b2f3202acc14e573b0b61a959189cf8a9f68019ead9b7431。UTC19:08:40 origin实际HTTP80与公网严格读回通过，公网仅精确剔除唯一既有CF beacon后核index，其余assets原字节核SHA。最初origin误试443证书拒绝，未绕过，按实际listen80纠正并留记录。

证据acceptance/project-manager-empty-release-20261111/datahub-static-r4/{manifest,remote-stage-receipt,activation-receipt,public-readback}.json。静态回退点为r3 aef0f8f7，存在旧管理中心bug；不可回旧可写后端。Nginx窗口已归还main安排Collab重试；root无运行自有进程。仍待main真实管理员三条管理入口与Collab发布最终回执，未冒称整体验收完成。UTC19:01:34最新专用MinIO GET完整0/0/0/0，NAS无写入，未代导项目。


### 2026-11-12 03:14 CST：本轮空平台交付收口，待用户首个真实项目验收

main实际浏览器确认r4员工页加载5个当前可见账号，未编辑；新增项目→添加已有项目实际加载35个NAS项目文件夹，与直接只读root35一致（03:13:31）。全部checkbox未选，未预检/创建/导入。新NAS初始化入口正常；旧M3诊断的历史暂停/阻断文案不作为新链失败，也不称旧诊断内容全PASS。质量诊断仅18路由测试覆盖，未扩展正式旧M3验收。

Collab owner/main已确认冻结6e41 r2真实发布且公网index/入口严格hash通过。DataHub r4保持ab1d1497；后端固定1bed8cdc正常运行。root于UTC19:14:28再次GET-only完整核对专用MinIO对象/版本/marker/multipart全0，Enabled；证据storage-zero-final-user-import-ready-20261112/receipt.json。NAS源文件未写入，首个真实项目由用户选择导入。

最终交接：acceptance/project-manager-empty-release-20261111/EMPTY-PLATFORM-USER-IMPORT-HANDOFF.json。产品部署/隔离链路/真实管理员空平台和目录选择入口已核实，不冒称用户真实项目的对象化、协同目录树和Office预览已经验收。协同实际登录若main尚未完成，则仍需其既有用户登录请求完成；不再重复索要。当前无root自有运行进程，不再新增产品/构建。监控最新用户配置为20%停止线（替代历史79%），最新实读17%；goal卡仍paused，用户本轮恢复授权与卡片状态分开记录。
