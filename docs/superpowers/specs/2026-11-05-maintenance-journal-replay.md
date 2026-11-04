# 维护门禁持久状态重放（候选实现边界）

基线：M `1130a4f5`。本次只改 maintenance 状态存储、状态 DTO 与针对性测试，未修改或启动正式运行实例，未操作正式 NAS/DB/MinIO。外部副作用恢复仍未完成。

## 修复的问题

旧实现先替换 state.json，再追加 journal。进程恰好在两步之间退出后，状态比日志多一代；严格读取会拒绝启动。这不是“之前的文件任务已经安全完成”，而是本地提交记录未闭合。

候选将每代完整 V2 journal 回执作为唯一提交依据。回执含 formatVersion=2、前一回执字节的 SHA-256 和完整 State；文件名绑定 epoch 与当前回执 SHA-256。先写本地私有暂存文件并 fsync，再在同一文件系统/独占 owner 锁下原子发布到 journal，强制目录落盘；最后写 state.json 镜像。只有完整连续链可用，半写暂存不成为回执，断链/重复epoch/不匹配摘要/权限或身份变化仍拒绝。

读取不修改镜像，仅返回已验证的最新回执；下一次正常启动的受控状态保存会生成新 run/epoch 和对应镜像。已提交回执的重复确认会再次 force 目录后才返回，覆盖上次 ACK 未知的场景。不会重复分配 epoch。

## 启动与恢复边界

- 最新持久状态 OPEN/DRAINING/RECOVERY_REQUIRED 仍启动为 RECOVERY_REQUIRED；完整日志不能证明外部PUT/compose/删除已结束。
- 新回执完整而镜像落后：可以读取最新状态；恢复到旧 QUIESCENT 镜像不能抹去较新 OPEN 代次。
- 旧格式只有在 state 与全部旧回执严格一致时兼容升级。旧 state 已超前且缺回执的事故不自动补日志、不猜测成功；保持原证据待专门核实。
- 无法解析/损坏的镜像、非历史合法镜像、损坏回执、失去 owner 锁继续拒绝。未新增强开、删除 journal、按 PID 消失解锁等入口。
- status 增加可空 recoveryBlocker={code,message}，RECOVERY_REQUIRED 返回 FILE_MAINTENANCE_OUTCOME_UNPROVEN，解释 activeWork=0 不是恢复证明。正常状态为 null。
- 不提供 preview/commit 到 QUIESCENT 的新权限路径。本轮不能据此宣称“所有异常重启已可自动恢复”。

## 为什么本轮不以 permit 关闭证明安全

FileWorkAdvisor 正常返回、流关闭和事务成功可提供局部证据，但现有 Worker、心跳、native helper、清理等有大量手工 open/enter，try-close 本身没有成功语义；部分业务层捕获 SDK 异常后正常返回。未来必须显式记录每次操作的成功/未知/无副作用完成状态，并逐一接入这些边界。读请求也可能派生任务，不能按 kind 猜测“只读无风险”。

## 验证与开销

测试在自有临时目录运行，对六个落盘边界逐一启动真实子 JVM 并 Runtime.halt：回执暂存已写、回执已发布、回执目录已force、镜像暂存已写、镜像已替换、镜像目录已force。重启必须读到唯一正确 epoch，未知运行保持关闭。

另覆盖首次回执尚无镜像、ACK未知重复确认、旧格式升级/旧事故拒绝、已提交回执损坏、哈希正确但前项关联错误、当前运行镜像被外部替换、跨JVM独占锁、Spring/HTTP异步生命周期、审计失败围栏。

仅状态转换增加持久提交成本，未给每个 HTTP/permit 增加 fsync。每个新提交是两个文件 force 和三个目录 force；仍有 10000 代历史上限，达到上限关闭而不截断历史。24次本机临时目录提交采样输出 MAINTENANCE_LOCAL_COMMIT_SAMPLE；采样不是所有机器的延迟保证。未执行断电或内核故障测试。

## 发布与回退

新代码读兼容旧回执；旧代码不理解 V2 envelope。正式运行首次写 V2 后，不能只回退 jar 并复用同状态目录。应保留完整状态证据与兼容读取代码；禁止为回退删除状态/日志或恢复旧 QUIESCENT 文件来强开。本次未对正式目录执行格式升级。
