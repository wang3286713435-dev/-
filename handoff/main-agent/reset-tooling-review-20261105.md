# 空平台工具审阅：73529585 暂不准入正式执行

审阅范围为 `735295851a7f5ca47d9b0b82c483458971385fa7` 的源码和已交付隔离证据。没有据此访问、停止或修改正式服务。本报告列的是代码边界缺陷，**不表示正式环境已经发生数据丢失，也不表示正式库已存在跨库外键**。main 已接收以下修复任务，修复后须重新冻结和验证。

## 阻断问题

1. `ResetSdkBridge.java:101` 的 `databasePeerSessions` 未证明 `PROCESSLIST` 观察范围完整，又只统计 `DB=DATABASE()`。没有 `PROCESS` 权限只能看到本账号线程；其他账号，或默认数据库为空/另一库但能写目标库的会话可能被漏掉。应验证实际观察权限和目标可写账号/角色范围，跨默认 DB 观察；无法证明完整性应拒绝。不能误停止无目标库写权限的 P6 会话。[MySQL 8.0 官方权限说明](https://dev.mysql.com/doc/refman/8.0/en/information-schema-processlist-table.html)
2. `ResetSdkBridge.java:219` 只采集 `TABLE_SCHEMA=DATABASE()` 的 FK，漏掉其他库指向本库的入向 FK。应捕获 `REFERENCED_TABLE_SCHEMA=DATABASE() AND TABLE_SCHEMA<>DATABASE()`，在任何物理动作前以及执行期漂移检查中阻断，补自有跨库 CASCADE 反例。
3. `executor.mjs:47` 只预测 DETACH 列变 NULL；SDK 实际 UPDATE 可能更新 `ON UPDATE` 时间列，导致物理删除后快照漂移或丢 ACK 无法恢复。应冻结完整确定性后镜像，显式保持自动时间列，提交前全行核验；未知触发器或生成列副作用提前阻断。以真实 MySQL 自动时间列和丢 ACK 测试验证。
4. `materialize.mjs:40` 仅沿数据库 FK 推导归属，`executor.mjs:24` 会跳过没有 projectIds 的 PROJECT/AUDIT 行。V12 agent 关联及 V8 扫描等实际存在无 FK 的项目字段，可能遗留后仍报告完成。必须支持审阅过的精确非 FK 关系，对无法证明为项目或全局的数据拒绝继续；一个 referenceAuditDigest 不会自动补全关系。

## 来源覆盖与执行边界

- COS 的 `data_file_delivery_cache_entries.provider_object_ref` 不应进入物理删除分类；保留内容，归档项目、缓存、分享及实际 provider ref 关系。物理保护不等于自动保留所有项目在线元数据；后者须按完整归属和审计方案处理。
- Office V118 要覆盖 artifact 与所有 epoch/state 的 object intents；不能只枚举 AVAILABLE。PLANNED 或缺精确版本仍待核实，不能用 latest 补齐。
- 直接 MinIO 文件指针、移动端隔离/提升区、NAS intake 清单必须显式覆盖。NAS 原文件保护。BIM V67/V44 已有 canonical FK 的产物应复用反向归属，不重复构造直接物理删除来源。
- 多个来源指向同一物理版本时，先合并所有来源及保护引用，物理观测与行来源摘要分开，才可去重删除。
- 500k 总行硬门限目前会明确阻断大库，不能通过简单提高上限代替有界分页、完整归属计算和备份恢复验证。

纯来源 collector 已交 main：`d711ea73`，只新增 `copy-sources.mjs/test.mjs/md`，22 项纯测试/回归通过。它不访问存储、不猜版本、不授权执行，未完成物理引用闭包；main 仍须接线并完成隔离全链验证。

正式前置仍是：核实所有生产者与旧写入授权、停止并防自动拉起、同源备份与真正恢复证明、fresh schema/引用/对象清单、指定 MinIO 桶权限和版本状态、逐项删除回执与受保护数据核对。现有 canonical 演练不能代替这些条件。

## 2026-11-05 04:25 复核补充（仍不准入正式执行）

冻结修复提交 `a723bb3c729aeeb55f13883f5a51f2fbd4b4367d` 已独立静态复核：上述第 2–4 项根因已封住。外库入向外键会阻断；DETACH 使用完整后镜像并保持自动更新时间；未确定项目归属的 PROJECT/AUDIT 行拒绝生成计划。真实 SQL 测试的审阅范围和剩余覆盖缺口须与代码修复分别记录，不能由此宣布整个清空工具通过。

第 1 项仍由 root 复核，main 正补充外库 DEFINER trigger 间接写入的真实反例及保守权限闭包。main 已纠正早先 oracle 完整通过的说法：`VIEW_ROUTINE_USAGE` 列名修正后需重跑。非 canonical 来源收集器已合入 main `8c99e04c`；接线首轮隔离通过为 main 报告，最终冻结版本尚待独立复核。

本轮正式库仅做有界只读结构查询，事务已回滚，无停止、迁移或删除。证据目录为 `/Users/vc/.zhuoyu-delivery/acceptance/project-file-manager-20261102/empty-platform-reset-20261105/`：

- `formal-schema-review-summary-20261105.json` 汇总实际 195 张基础表、3,079 个基础表列、73 个视图列、697 条外键列关系、16 个触发器；当前未发现外库入向外键。这不免除执行期的再次检查。
- 触发器数量以 HEX 编码正文和 COUNT 的修正回执为准，不能把多行触发器正文拆行后的数量当作触发器数量。视图中的 `project_id` 不属于遗漏外键的物理表。
- 数据库元数据估算总行数为 50,117,990，主要是扫描与审计历史；不是精确行数，也不是文件数量。当前数组式捕获和 500k 上限不能用于正式库。需要首次有界冻结、每批局部精确重验与持续停写保护、终末全局回读，不能每删除一批对象就重扫约五千万行。
- V82 删除触发器会创建目录 tombstone 并修改 workspace；V97 更新触发器会递增 row_version。适配必须保留数据库规则，不以删除触发器绕过。main 负责审核后的精确执行顺序及新生 tombstone 的同事务审计与处理。
- `dev_archived_test_projects_20260511` 是历史项目操作证据，保留；其含有 `project_id` 并不构成删除理由。依据为 `handoff/main-agent/decisions.md:341` 和 `handoff/main-agent/project-dropdown-cleanup-and-asset-sort-report.md:48`。在线项目归零不等于删除历史档案或 Flyway 历史。
- `versioning-fresh-20261104T200744Z.json`：指定 NAS 桶的版本状态查询仍返回 403，状态 UNKNOWN；未读取对象正文，未修改对象或配置。

接线工作区另发现来源解析的二次扫描：每条来源都遍历全量物理版本、每条来源遍历 blocker。已交 main 改为索引；此项是正式规模下的性能阻断，不应靠提高内存上限解决。

Worker/前端候选仍冻结在 `project-manager-candidate-20261105-035234`，后端 SHA256 为 `8a24c43fb661f2f1cdc43f8e230fdf438b93f1be61e8337a6f92a3a48e8f7679`，完整应用隔离验收为 N PASS；正式清空、发布与真实员工公网浏览器验收均未完成。账号用量本轮实读 73%，按 79% 自动暂停，未沿用旧 40% 规则。

## 正式备份与恢复的容量约束

UTC 2026-11-04 20:27 的 `backup-capacity-20261104T202743Z-receipt.json` 是同一正式实例的有界只读查询，2.12 秒完成，连接身份不变、无数据库写入。195 张基础表的元数据合计：数据 18,423,971,840 字节、索引 4,250,157,056 字节，约 21.1 GiB。它是当前物理分配估算，不能用来承诺逻辑备份压缩大小或恢复空间；扫描和审计表占主要部分。

同轮 `df -h` 显示 Mac 数据卷仅约 21 GiB 可用，NAS 约 5.6 TiB 可用。NAS 上有空间不代表当前本地 MySQL 恢复容器有足够空间，也不代表可以把数据库数据目录直接搬到 SMB。未创建备份或恢复库，未移动正式数据库，未清理磁盘。

正式执行前须在具体存储方案中预算备份文件、恢复实例的数据与索引、流式临时索引、日志及保留余量；对每个实际写入卷检查可用空间，并在长任务中持续检查。不能假定“备份会压缩得很小”，不能在源数据库删除后再验证备份能否恢复。main 已收到这一前置约束；当前本机空间不足以支持直接并排安排这些全量副本。


## 05:22 最终候选证据独立回读

main 产品冻结 `c976d871bbfcec5b476db4a48085ae16ad91924d`，交接提交 `bdba31857c972eb26688479d32af4e5aeed4ff4d`。root 已读取 `empty-platform-reset-streaming-candidate-20261105.md`，重新计算全部 8 份 final 日志及 1 份 V82 JSON 的 SHA256，9/9 与交接一致，并核对实际测试摘要：默认 114 项中 99 PASS / 15 opt-in SKIP；小堆 19/19；MySQL 3/3；oracle 2/2；SDK 1/1；组合演练 1/1；V2 捕获索引 1/1；V82 SQL 7/7。跳过项未算作集成通过。

root 另行 docker inspect 确认精确隔离容器 `832c38328d95a863734e47019c2f1bc4d2db609899c8d0562e1e14ad370f4715` 已 Exited/0、PID 0、OOMKilled=false、restart=no，reset-fixture 容器查询为空。本次没有再次发送停止信号。

结论仍为候选通过、正式清空未执行。V2 仅已完成分批捕获和磁盘归属索引，物理对象别名/保留引用闭包、执行与审计保留、持续停写保护、实际备份恢复和正式规模验证仍未完成。已请 main 下一步只读补齐物理归属闭包；不能将当前测试用作正式删除准入。


## 05:28 容量再次核验与保留边界

本机数据卷可用空间进一步降至约 20 GiB，`diskutil list external physical` 无外接实体磁盘，NAS 仍约 5.6 TiB。Docker 构建缓存真正可回收仅约 34.93 MB，不能解决恢复空间。Docker 报告未关联卷约 84.43 GB 可回收，其中 `infra_minio-data` 35.37 GB 及匿名卷 18.63 GB 的业务归属尚未证实；`Links=0` 只说明当前无容器引用，不证明数据已过期，全部保留，未挂载或删除。只读回执 `capacity-followup-20261105-0528.json` 已保存于正式清理证据目录。

已向用户询问可用的外置 SSD 或本地工作盘挂载路径，以便核算备份、独立恢复和临时索引空间。此项是缺少实际工作空间，不是额外要求用户重新授权已确定的项目副本清理。main 的有界代码验证继续；不在空间不足时启动全量备份/恢复，不把 MySQL 数据目录迁移至 SMB。


## 物理副本引用候选 42e7c112 复核

main 增量 `0ba81194 -> 42e7c112a5b200e9d13fe0ad6671ed8114eec7b3` 将 SQL 来源、物理版本、同版本多来源证明与保留引用落入既有 SQLite 索引，复用原映射/解析逻辑。root 窄审发现捕获后的 HEAD 阶段缺少同一停写 epoch 的再次观察；最终修复在读前、读后和索引回执返回前核对 binding，并捕获失败返回无可用回执。反例已红转绿。它仍是观察校验，不是独立强制停写屏障。

同时修正多 canonical ID 重复序列化同一来源证明导致预算放大：每个物理版本只保留一份来源、归属、引用与 canonical ID 集合；分组决策仍消费全部来源。root 已阅读修复 diff，并实际读取最终日志：

- `alias-final-short.log`：6/6 PASS，SHA256 `4cb034ccdaffefb5616f0f3edf0d14d106c7a9d311878dc8f2c7bb06bbcb9f47`。
- `alias-final-stream.log`：1/1 PASS，SHA256 `b6f16a39d53036e964f0f9a2379ab7d0a3d6cc742e3289937a0f70dbfd16900e`，真实隔离链为 14 表、21 行、4 物理对象组，main 报告源 SQL/MinIO 前后不变；日志摘要和测试名称已独立回读。

两份日志位于 `/Users/vc/.zhuoyu-delivery/acceptance/empty-platform-reset-tooling-20261105/`。main 明确释放 SQL 窗口，root 独立 inspect 832c 为 Exited/0 后，才将窗口交给 metadata_resume 运行已准备的 V109 触发器验证。此后的该容器状态以代理回执为准，不能继续宣称它始终停止。

该增量仍不能执行正式清空：每来源递归引用硬限制 250 行/1 MiB，每物理组最多 250 aliases/4 MiB；真实数据可能超过该限制。未来必须按原完整目标补充磁盘化大分支引用闭包，不能把截断引用标为完整。V2 执行、保留归档恢复、强停写屏障、空间和版本权限等门槛仍保留。此次仅接受可恢复候选检查点，不缩小零项目/零项目副本的最终目标。
