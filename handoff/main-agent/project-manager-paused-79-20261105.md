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
