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
