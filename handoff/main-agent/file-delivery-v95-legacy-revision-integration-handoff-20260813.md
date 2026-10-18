# FILE-DELIVERY V95 历史对象版本闭环交接

## 裁决

- 状态：`GO_FOR_INTEGRATION`
- 发布状态：`NOT_RELEASED`
- 父基线：`ea72888132bd2c8567472bad9631d13eeed54965`
- 数据库迁移：`V95__objectified_file_revision_closure.sql`
- V95 SHA-256：`53c1237a6278fcfafac2db4cad6d277c565ece4c348ab06b577b4667599d8954`
- 候选统一 JAR SHA-256：`0b92d7a0927261ae8cbb9f343c9b076e9a2353cccb7c999549849d4571fd00c9`

本候选只关闭历史 `OBJECT_STORED` 文件缺少不可变业务 revision 的断点。它没有发布、没有推进正式 Flyway、没有改正式数据库、MinIO 或 COS，也没有切换正式 8080。

## 根因

历史对象化链路只写入 `data_file_object_versions` 和 `data_storage_objects`，未同步创建 `data_file_revisions`、`data_file_revision_objects` 与 `data_file_resources.current_revision_id`。因此三端文件树可以确认对象存在并展示 DOWNLOAD/SHARE，但 V94 文件交付服务无法冻结 revision，随后以 `FILE_RESOURCE_NOT_FOUND` 关闭失败。

## 修复边界

V95 只回填同时满足以下条件的文件：

1. 文件有效、未回收、未隔离，且当前 revision 为空；
2. 没有既有业务 revision；
3. 只有一个活动对象版本；
4. 对象版本和存储对象均为 `OBJECT_STORED`，且最近验证时间存在；
5. 两层 SHA-256 与大小完全一致；
6. 建立 READY revision、`OBJECTIFICATION_PROVEN` 绑定和 current pointer 时仍保持同一精确关系。

不满足上述条件的历史文件保持不变。查询端会继续允许 `VIEW`，但不再谎报 `PREVIEW`、`DOWNLOAD` 或 `SHARE` 可用；不会跳过 revision 校验，也不会生成可变或伪造指针。

对象化 Worker 与对象完整性修复链路现在会在同一事务中投影不可变 revision，并明确记录为 `OBJECTIFICATION_PROVEN`，后续新对象不再持续产生同类缺口。读取适配器会逐次复核项目、文件、revision、对象版本、SHA-256、大小、生命周期和当前绑定。

## 隔离验收

脚本：`scripts/dev/check-file-delivery-v95-legacy-revision-isolated.sh`

结果：`PASS=29 FAIL=0`。

覆盖范围：

- MySQL fresh V1 到 V95、V94 到 V95、正式 V94 结构快照到 V95；
- 用户指定的两份 C塔真实历史文件，均从 null revision 形成不可变 READY revision；
- 小程序详情、准备、进度、下载会话与幂等复用；
- DataHub、Collab、小程序解析到同一 revision；
- MinIO Range 读取、COS multipart、HEAD/校验、READY 与 COS Range 206；
- 大文件创建公开分享、提取码访问、下载与撤销；
- 跨项目、撤权、回收、当前 revision 变化全部关闭失败；
- 响应与日志不含 NAS/MinIO/COS 定位、密钥、真实分享 token 或提取码；
- 隔离数据库、18184 和本次 COS 测试对象已清理。

MySQL 8.4 三条迁移测试均实际执行，`3/3` 通过且 `skipped=0`。全后端 clean package：`2930` tests，`2810` passed，`120` 环境条件跳过，`0` failure，`0` error。

## 正式只读复核

正式环境在验收前后均为：

- 8080 PID：`91777`
- health：`UP`
- Flyway：`V94`，失败迁移 `0`
- 正式 JAR SHA-256：`cf171bb31b2735c2367155d7f2c69cab9ff1548a22cbe7f0f22f636acf776ba6`
- 用户指定两份样本仍为 current revision 空、revision 数量为零
- 18184 无监听

正式只读统计识别出 `26,474` 条符合 V95 严格条件的候选。该数字只是发布前评估，不代表已经回填或迁移完成。

## 正式发布剩余门禁

1. 用户另行批准 V95 正式迁移和统一 JAR 发布；
2. 备份正式 V94 数据库、JAR、LaunchAgent 与配置，生成可执行回滚入口；
3. 在正式结构与数据克隆上再次执行 V94 到 V95 并核对候选计数、歧义留存和耗时；
4. 暂停会竞争 revision/current pointer 的写入，执行追加式 V95 后切换统一 JAR；
5. 对两份指定文件及跨项目、撤权、回收、Range、公开分享执行正式小范围冒烟；
6. 任何 P0/P1 失败立即恢复旧应用入口；已成功执行的追加式 schema/数据不得用破坏性方式倒退。
