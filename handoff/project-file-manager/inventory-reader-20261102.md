# 可恢复 NAS 文件清单读取器

日期：2026-11-02。此包负责隔离的文件清单读取，不负责创建项目、调度、数据库写入、内容安全扫描、对象上传或业务发布。没有访问正式 NAS、MySQL 或 MinIO，没有启动正式 Worker。

## 接入方式

代码位于 `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/nas/intake/inventory/`。

- `PinnedDirectoryPort`：只接收后端已准入的目录及固定身份，不接受客户端自填绝对路径。适配器逐级使用目录描述符和 no-follow；不支持时返回 `PINNING_UNSUPPORTED`，禁止降级为普通路径遍历。
- `ResumableNasInventoryReader`：`begin(root)` 产生初始检查点；`next(root, checkpoint, limit, cancelled)` 处理一个有界步骤，返回清单条目、下一检查点、状态及原因。仅 `COMPLETE` 可作为本轮清单遍历与复核结束的依据。
- `InventoryCheckpointCodec`：将检查点编码为私有二进制。版本1、最大2 MiB、最多256帧；拒绝未知版本、截断、超限、非法UTF-8和尾随数据。它不是客户端游标，也不提供鉴权或加密；只存后端受限检查点存储。

`AdmittedRoot.admissionId` 必须绑定项目、运行及本轮扫描身份，每轮使用不同值，并与任务租约一起验证。根路径、authority/root identity、storeName/storeType 和 admissionId 都参与检查点绑定；跨项目、跨准入轮次或根变更不能续用旧游标。读取器不会替调用方授权，也不会重新给任意路径签发准入身份。

main 应在数据库事务外执行 I/O，再把本页条目、累计计数及下一检查点**在同一个受租约保护的事务中**保存。失败返回 `INCOMPLETE`、空条目及原检查点，不能只写入一半结果或推进游标。重试从最后成功检查点开始；目录/根变化应重新建立扫描轮次，不能继续使用变化前清单判断源文件已删除。

## 遍历、计数和完成条件

采用按名称排序的深度优先遍历。前沿只包含当前路径的祖先帧，不缓存整棵树或所有兄弟目录。每帧保存目录身份/修改时间、完整直属条目摘要、直属条目总数、实际消费数和最后名称；尾页必须使消费数恰好等于目录总数，防止截断页误报完成。

第一遍 `ENUMERATE` 输出普通文件、目录和明确排除条目。没有扩展名白名单，未知后缀、无后缀、`.bak`、业务 `.db` 和0字节文件均保留；空目录以目录条目保留。排除规则复用固定旧候选 `cdc81ab5b6eb05d2c678ecb62dac4421f5633f15` 的 `NasBusinessFileDomain`：`#recycle`、`.snapshot`、`@eaDir`、`.delivery-quarantine`，以及 `.DS_Store`、不区分大小写的 `thumbs.db`、`~$`锁文件；符号链接、特殊文件和不支持的名称记录原因，不深入遍历。普通条目跨存储设备则整页不完整，不静默略过业务目录。

每个目录的完整列表摘要和每个输出条目的元数据进入滚动摘要。第一遍结束仍为 `VERIFYING`，第二遍从根再次有界遍历，只核对、不再次输出条目。两遍的目录/条目摘要和冻结计数一致后才返回 `COMPLETE`。第二遍可检测此前已遍历子目录后来发生的变化，不需要把所有历史目录证据留在游标中。

**两遍一致不是全树原子快照，也不是文件内容验证。** 完成后的源文件仍可能变化；业务发布必须另外逐文件固定读取身份、检查稳定性、计算完整内容校验值、完成安全扫描和精确对象校验。此包不把清单完成计数当作已对象化/已发布文件数。

默认边界：每步最多500个工作条目、64次目录读取、深度128、单目录10万直属条目。深度、单目录条目上限及跨设备、取消、根替换、目录变化等返回明确 `INCOMPLETE` 原因，不伪装成空目录或扫描完成。失败不输出本步前面已暂存的部分条目，调用方不会重复累计它们。

每页适配器仍需重新读取当前目录的完整直属列表来产生摘要，只保留有界的后续候选名称。它不是原生可持久 seek offset；同一特别宽的目录会重复扫描，最坏时间成本约为目录宽度乘分页数。frontier和条目内存有界，不等于总 I/O 常数。超过配置边界应显示可解释阻断，由管理员调整资源参数或 main 后续实现持久目录索引，不能静默漏文件。

## 复用依据及当前宿主限制

旧 `NasDirectoryPageReader`/`NasInventorySourceGuard` 的固定根、前后身份复核、列表摘要和游标失效规则被保留；未整树引入其数据库/旧proof模块。旧 `NioNasInventoryFileSystem` 使用普通 `DirectoryStream` 和路径前后检查，本身不能声称描述符固定遍历。

本机 Java 21.0.11 的真实临时目录探测返回 `sun.nio.fs.UnixDirectoryStream`，`SecureDirectoryStream=false`。临时目录已清理。因此没有提供会在本机偷偷回退路径读取的 Java 适配器。另一个分工中的 `PythonPinnedDirectoryPort` 和原生 no-follow helper 负责 Mac 实际读取；其代码和真实文件系统验收由该分工单独报告，本文件的单元测试不代替它。

本读取器及codec只依赖JDK21；测试使用仓库已有JUnit5。不新增pom、SQL、shared DTO、OpenAPI或现有initialization类。main仍需接上准入身份、持久任务领取/租约、原子保存、正式原生helper配置及后续文件发布。

## 可复验的测试记录

工作目录：`/Users/vc/.codex/worktrees/content-governance-20261030/数字化交付平台/backend`。

```sh
./mvnw -o -pl delivery-data-steward -am \
  -Dtest=ResumableNasInventoryReaderTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

实际red/green日志存于 `/Users/vc/.zhuoyu-delivery/acceptance/project-file-manager-20261102/inventory-reader/`，并附执行命令和最终源文件摘要。当前17项测试包含：全类型/0B/空目录/排除、跨页目录变化、第二遍旧子树变化、完整目录摘要变化、错误根、取消与pinning不支持、截断尾页、计数溢出、私有游标序列化后新实例恢复、Unicode补充平面名称排序、浅宽树前沿和每步I/O上限、深度/目录上限/跨设备、前沿父子一致性、跨准入轮次及持久计数/终态摘要损坏。

上述测试使用内存端口验证遍历引擎语义；本轮没有真实NAS/MinIO/Collab链路通过结论。不得把该包编译或单元测试通过表述为完整平台 Worker 已交付。
