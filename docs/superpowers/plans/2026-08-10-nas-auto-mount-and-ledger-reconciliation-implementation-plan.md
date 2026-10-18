# NAS 自动挂载与对象化台账闭环实施计划

## 基线与边界

- 基线：`main@2363d54b4daac1c58cbe0110d9995bd0b9a91477`
- 设计：`2325e1ca`
- 不新增文件台账、对象化队列或 Worker。
- 不修改 NAS 原文件，不把 SMB 凭据写入仓库、数据库、LaunchAgent 或日志。
- 正式启用前只使用隔离目录、隔离 MySQL 和一次性 MinIO 验证。

## Task 1：挂载协调器 TDD

### 测试

新增 `NasAutoMountCoordinatorTest`，覆盖：

1. 任一正式映射可读时不调用助手；
2. 全部不可读且功能关闭时返回不可达；
3. 助手成功且挂载恢复时返回成功；
4. 助手失败、超时或调用后仍不可读时返回不可达；
5. 相邻调用处于冷却期时不重复启动进程；
6. 相对路径、非普通文件、组/其他用户可写的助手关闭失败；
7. 进程输出不进入应用日志。

### 实现

- 新增 `NasAutoMountCoordinator`。
- 新增可替换的 `NasMountCommandRunner` 与默认 `ProcessBuilder` adapter，测试不运行真实系统命令。
- 配置项：enabled、helper-path、timeout-ms、cooldown-ms。
- 协调器只接收后端内部映射对象，不向 API 返回 NAS 路径。

## Task 2：巡检接线与过期租约 TDD

### 测试

扩展 `AssetNasScanPatrolWorkerTest` 与 Repository 测试：

1. 巡检前调用挂载协调器；
2. 挂载失败时不创建扫描任务并发送去重通知；
3. 挂载恢复后关闭通知并继续原有公平轮转；
4. 过期 `PENDING/RUNNING` 不阻止新的巡检；
5. 仍在租约内的活动扫描继续互斥；
6. 过期巡检任务幂等转为失败，人工有效任务不被误回收。

### 实现

- `AssetNasScanPatrolWorker` 在读取候选和启动任务前执行挂载门禁。
- Path mapping 查询增加 active cutoff，只把未过期的活动任务视为阻塞。
- stale recovery 限定为系统巡检任务来源，但不依赖单一旧 `root_code` 前缀。

## Task 3：状态与页面 TDD

### 测试

1. 配置状态为 PAUSED 且 NAS 不可达时，有效状态为 BLOCKED；
2. API 保留 configuredStatus=PAUSED，便于恢复后不擅自启动；
3. DataHub 标题优先显示“NAS 无法连接”；
4. 已对象化数量和 MinIO 读取信息仍展示，不伪装数据丢失。

### 实现

- 调整 `StorageObjectificationRuntimePolicy` 基础设施门禁优先级。
- 调整 `DataStewardFileServicePage` headline/description，不新增敏感字段。

## Task 4：台账校准回归

复用并补强 `DynamicNasSourceBindingService` 和高置信度治理测试：

1. 新文件两次稳定观察后成为 `NEW_CONTENT_READY`；
2. 唯一 fileKey 迁移更新 locator，保留 fileId/assetUuid；
3. 唯一 SHA-256+大小迁移同样保留身份；
4. 多候选、跨项目和仅快速指纹证据进入治理项；
5. 内容变化创建新对象化候选，不覆盖 active object version；
6. 三次完整扫描缺失才进入确认缺失。

## Task 5：隔离验收

新增 `scripts/dev/check-nas-auto-mount-reconciliation-isolated.sh`：

1. 使用临时目录模拟未挂载、挂载恢复和新文件；
2. 使用无敏感内容的假助手验证权限、超时和冷却；
3. fresh MySQL 执行至当前最高迁移；
4. 18184 启动统一 JAR；
5. 验证状态 BLOCKED→PAUSED/RUNNING 语义；
6. 验证新文件两次扫描、台账创建、对象化入队和 Range；
7. 验证移动/改名高置信度校准和歧义治理；
8. 验证清理后正式 8080、正式数据库、正式 MinIO 指纹不变。

## Task 6：正式门禁

1. 安装 main-owned 私有挂载助手，权限 0700 或更严格；
2. 管理员在 macOS 钥匙串一次性保存 NAS 凭据；
3. 助手仅包含 SMB 位置和挂载动作，不含用户名密码输出；
4. 先验证自动挂载与一条映射巡检；
5. 以一条项目链低并发恢复 Autopilot；
6. 抽检新文件台账、active object version、checksum 和 Range；
7. 失败立即保持 BLOCKED/PAUSED，不删除台账或 NAS/MinIO 数据。
