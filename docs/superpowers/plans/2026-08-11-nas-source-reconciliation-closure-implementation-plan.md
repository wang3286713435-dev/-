# NAS 来源重绑与待对象化闭环实施计划

## 基线与边界

- 实施基线：执行时最新 `main`，当前设计提交为 `d837bc40`。
- 设计：`docs/superpowers/specs/2026-08-11-nas-source-reconciliation-closure-design.md`。
- 复用 `data_file_resources`、`data_file_source_bindings`、`data_file_source_governance_*`、Autopilot 和现有对象化 Worker。
- 本批不新增 Flyway；如测试证明现有表无法表达安全事务，必须停止并由 main 重新分配迁移号。
- 不修改、移动、删除、改名或覆盖 NAS 文件；不删除 MinIO 对象。
- 不将 NAS 当前路径写成新的资产身份，不改已确认的平台逻辑目录。
- 正式 `8080`、正式数据库、正式 MinIO 和当前 Worker 在候选阶段保持不变。

## Task 1：闭环分类口径 TDD

### 测试

扩展：

- `StorageHighConfidenceSourceGovernancePolicyTest`
- `StorageHighConfidenceSourceGovernanceApplicationServiceTest`

先写失败用例：

1. 唯一 fileKey 和唯一 SHA-256 + 大小证据允许保留原 `fileId/assetUuid` 重绑。
2. 只有同名、同大小或快速指纹不允许写成资产移动。
3. `SOURCE_MISSING_CONFIRMED` + 无 active object version + 全引用计数为 0 + 最新完整快照仍未发现时，允许“历史空台账软退役”。
4. 历史空台账软退役不要求伪造新旧 checksum 相同，也不声称两条记录是同一资产。
5. 任一业务引用、active object version、来源恢复、项目停用、不完整扫描或过期证据都必须拒绝软退役。
6. 跨项目、多活动路径、多候选和行版本漂移必须失败关闭。

### 实现

- 在 `StorageHighConfidenceSourceGovernancePolicy` 中增加独立的历史空台账退役决策，不复用“checksum 相同的重复资产”语义。
- 稳定证据类型固定为 `STALE_UNREFERENCED_LEDGER`，用户可读原因为“历史来源已经确认缺失，且记录无对象、无业务引用”。

## Task 2：最新 NAS 快照与治理项物化 TDD

### 测试

扩展 `StorageHighConfidenceSourceGovernanceApplicationServiceTest` 和 MySQL 实库契约，覆盖：

1. 只有成功、完整、递归、无跳过目录、无失败文件且已执行来源状态门禁的扫描可以生成闭环证据。
2. 扫描完成时只为同项目的缺失记录生成或更新治理项。
3. 同一记录和同一证据版本幂等，不重复生成通知或执行项。
4. 记录已恢复、已软退役、已对象化或新增业务引用后，原证据过期。
5. 中低置信候选生成聚合的数据质量项，不被标记为可自动应用。

### 实现

- 在现有 `StorageHighConfidenceSourceGovernanceApplicationService` 中增加完整扫描后的缺失台账分类。
- 复用 `data_file_source_governance_items` 的证据哈希、聚合键、执行快照和 `row_version`，不新建表。
- 为已有唯一 fileKey/SHA 候选继续使用现有重绑流程；为无引用空台账生成独立的退役证据，不强行绑定一个猜测的 NAS 候选。

## Task 3：重绑与软退役事务 TDD

### 测试

1. 重绑保留 `fileId`、`assetUuid`、平台资产编码、逻辑目录、版本和对象关系。
2. 重绑只更新 source binding 和兼容来源字段，恢复 `SOURCE_ACTIVE`。
3. 扫描期间产生的新重复台账仅在全引用计数为 0 时软退役。
4. 历史空台账退役同时更新 binding 和 file ledger，不操作 NAS/MinIO 字节。
5. 事务中任一更新数不为 1，或执行前复核不通过，全部回滚。
6. 并发扫描、人工确认和 Autopilot 只有一个执行者能成功。
7. 回滚快照可恢复退役前的台账状态，但不对 NAS 做逆向操作。

### 实现

- 为 `STALE_UNREFERENCED_LEDGER` 增加单独的自动执行路径。
- 执行前重查项目、文件、source binding、active object version 和全部业务引用，使用固定锁顺序。
- 执行结果写入现有 governance execution 台账和审计，不记录 NAS 绝对路径或存储定位。

## Task 4：Autopilot 小批闭环与对象化接线

### 测试

扩展 `StorageObjectificationAutopilotSchedulerTest`：

1. Autopilot 为 `RUNNING` 时每个 tick 先处理有上限的高置信治理项，再查询对象化候选。
2. 单个治理项证据过期不阻断后续文件或项目。
3. 人工 `PAUSED`、NAS 不可读、MySQL/MinIO 不健康时不执行自动重绑或软退役。
4. 重绑后达到两次稳定观察的文件进入现有对象化候选。
5. 已有可读、checksum 和大小一致的对象幂等复用，否则由现有 Worker 上传并做 Range 校验。

### 实现

- 扩展 `applyEligibleAutopilotBatch()` 的可执行证据类型和小批上限，不新增调度器。
- 继续使用 `max-mappings-per-run=1` 和现有持久化 lease，不提高 NAS/MinIO 并发。

## Task 5：数据质量口径与通知 TDD

### 测试

1. API 分开返回自动重绑、自动软退役、等待稳定、待管理员确认和对象修复数量。
2. 待管理员处理项展示原因、候选数、证据强度和建议动作，不显示敏感存储定位。
3. 同项目、同候选集和同原因聚合，但仍保留受影响文件总数。
4. 项目只产生一条可更新通知；治理组归零后通知自动关闭。
5. 项目管理员只能处理自己项目，超级管理员可查看全局。

### 实现

- 复用 `StorageFileSourceGovernanceApplicationService` 和现有数据质量页面契约。
- 只补充稳定问题类型、数量和用户可读描述，不增加一级菜单或暴露原始路径。

## Task 6：隔离 MySQL/MinIO/NAS 验收

新增 `scripts/dev/check-nas-source-reconciliation-closure-isolated.sh`，严格限定隔离资源：

1. fresh MySQL 执行 `V1→当前最高版本`，确认本批无新 Flyway。
2. 使用隔离 NAS 夹具构造原路径缺失、唯一移动、同名同大小、多候选、跨项目和持续写入场景。
3. 覆盖无引用空台账自动软退役，以及文件版本、BIM、交付、合同、票据或 active object version 存在时的拒绝路径。
4. 两次稳定观察后验证 Autopilot 候选、对象上传/复用、SHA-256、大小和最小 Range 读取。
5. 使用 `18184` 启动统一 JAR，验证数据质量 API、权限、通知去重和敏感信息扫描。
6. 验证 NAS 夹具文件的路径、inode 可用时的文件标识、大小、修改时间和 checksum 前后不变。
7. 清理隔离资源，证明正式 `8080`、Flyway、正式数据库、MinIO 和 Worker 指纹不变。

## Task 7：正式灰度与回滚门禁

本 Task 只在用户另行授权正式发布后执行：

1. 锁定已验收的 main SHA 和不可变统一 JAR，备份旧 JAR、LaunchAgent/配置和正式数据库。
2. 先运行全量只读分类，输出可自动重绑、可自动软退役、需人工确认和无候选数量。
3. 只灰度一个项目，每批最多 20 个治理项，同时保持对象化一条项目链的低并发。
4. 灰度后复核资产身份、业务引用、来源绑定、对象可读性、数据质量计数和审计记录。
5. 出现跨项目、有引用软退役、重复执行、对象不可读或 NAS 字节变化时立即停止自动治理并回滚应用入口。
6. 正式放量后仍保留人工治理组，不以改数据的方式强制归零。

## 窄提交拆分

1. `test(storage): define source reconciliation closure policy`
2. `feat(storage): materialize stale source governance evidence`
3. `feat(storage): retire unreferenced stale ledgers safely`
4. `feat(storage): run bounded closure from existing autopilot`
5. `feat(data-quality): expose source reconciliation outcomes`
6. `test(storage): verify isolated NAS reconciliation closure`

每笔提交只包含对应测试和实现，不夹带 `handoff/test-agent/**`、`.superpowers/`、生成目录或其他并行现场。
