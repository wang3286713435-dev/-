# NAS 初始化完成后的持续同步

独立工作树：`codex/nas-continuous-sync-20261105`，基线 `853cee55`。本批不含 V116，不增加 migration，不操作正式数据库、正式 MinIO 或 NAS 原文件。

## 行为与启用

在现有初始化 Worker 上启用：

```properties
delivery.nas.initialization.enabled=true
delivery.nas.initialization.worker.enabled=true
delivery.nas.initialization.worker.source-refresh.enabled=true
delivery.nas.initialization.sync.enabled=true
delivery.nas.initialization.sync.cooldown-seconds=300
delivery.nas.initialization.sync.poll-ms=30000
```

其余已验证的 authority root、预期文件系统、固定 Python/helper 路径与 SHA256、对象存储配置沿用当前 Worker。root 最终验收必须显式打开 sync，不应仅部署默认关闭的能力。

每次最多为 2 个活动项目接续 RECONCILE；实际 I/O 仍由现有 2 槽 Worker 完成。每项目仅在最新一代 COMPLETED、已发布代与最新代相同、映射启用且路径摘要一致、原管理员仍为有效超级管理员且没有活跃 run 时进入候选。服务内重新鉴权并锁定 root，以 row_version 和唯一 active_project_id 防并发。PAUSED/CANCELLED/FAILED 永不自动恢复。瞬时 source unavailable 仍使用现有 run 的 30 秒退避与 yield；挂载恢复后继续，不创建新 run 淹没队列。

每代重新做完整双遍 inventory，文件内容读取保持完整 SHA256；没有新增文件后缀过滤。相同文件内容复用已验证的对象和版本；内容变化发布新版本。MinIO 每代目录清单是独立审计快照，不把它误称为文件重复副本。

唯一 source identity 只有在本项目当前清单唯一、旧路径已不在清单、旧绑定唯一且此前已完成清单有相同 file/identity 时复用 file ID。硬链接等歧义进入 `AMBIGUOUS_INVENTORY_IDENTITY` 治理记录，新路径作为独立资产，不猜配。

只有完整 inventory、全部文件的 canonical 验证通过、根身份再次核对通过且当前管理员租约仍有效，才逐批 100 条观察缺失。至少两轮缺失且首次缺失已满 24h 才软退出当前视图，原文件记录/版本/MinIO 内容/审计均保留。缺失观察游标随 run checkpoint 同事务持久化，重试不重复计数。恢复的源重置 missing_count 与状态。

目录名按已有 path hash 精确匹配，避免 MySQL 默认大小写比较把 NAS 改名当作旧名字；只在 intake 使用新查找方法，原逻辑目录查询不改。缺失文件的存在查询同样使用 inventory 主键路径摘要，不逐文件全表计算绝对路径摘要。被排除的符号链接或其他子树不作为其后代已缺失的证据。

目录同样只处理该 root/mapping 已完成清单证明曾发布过的 LEGACY_NAS 目录，历史完整清单连续缺失至少 24h、本轮仍缺失、无活动文件和子目录才按叶到根每次最多 100 个软退出。不碰 root、LOGICAL_OBJECT、未有 Worker 完成证据的目录。重新出现时可重新建目录记录。

## 必要兼容修复

- `StorageService.reusableProjectObject` 与 `StorageMigrationApplicationService.storageObjectIdForMirror` 不再排除源文件本身：保持项目范围、active 版本、完整 checksum/size、跨项目引用排除、退役检查和对象全量回读。否则文件改名会改变原 stable key，造成新副本与新版本。
- `FileRevisionApplicationService` 只对 OBJECTIFICATION_PROVEN 的同项目、同文件、同可读对象版本、同内容允许历史 originalName 与当前名称不同；历史版本名称不改。普通上传会话的幂等仍严格，跨项目/跨文件/不同对象版本/内容变更均拒绝。
- M 的 metadata 处理器尚需 root 合并保留；本批基线没有 V117 metadata。Office 分支的 StorageService 修改也应保留，本批在该文件仅删去一行源文件排除条件。

## 隔离验收

测试 `NasContinuousSyncMysqlMinioTest` 使用真正的 MySQL、MinIO、临时文件夹、固定 Python 双遍枚举、完整内容读取和现有 Worker/存储/版本服务。唯一 mock 为员工入口 AssetApplicationService 的读取适配（实际文件 DTO 从 SQL 读取），管理员权限/初始化租约/项目映射均走真实 SQL。安全扫描器未接 ClamAV，按既有未覆盖策略运行；本批不宣称真实杀毒扫描验收。临时数据源使用 Hikari，测试内每一代仍经过完整双遍枚举与真实对象回读。

独立运行器：

```sh
python3 scripts/dev/check-nas-continuous-sync.py \
  --evidence /absolute/new/evidence-directory \
  --java-home /absolute/jdk21
```

运行器只用本地已有 mysql:8.0.39 与 MinIO 镜像，动态回环端口，私有临时存储和新凭据，完整记录 CID/image/port/schema/bucket，finally 停止本次精确 CID。不会启动 Docker daemon、拉取镜像或复用共享 fixture。

本次证据目录：`/Users/vc/.zhuoyu-delivery/acceptance/project-file-manager-20261102/nas-continuous-sync-20261105`。完整结果见最终补充。

## 仍需总集成验收

本批隔离测试不代替真实 NAS 挂载、中断恢复、UI 项目添加/对象化进度/协同文件树及员工浏览器验收。sync 默认关闭，必须由 root 在最终隔离和目标运行配置显式启用。暂停完成项目的后台同步可通过停用映射/关闭 sync；现有 run 的暂停只针对活跃代，尚未新增专门的项目同步开关 UI。

## 最终结果（2026-11-05 02:28 +08:00）

`integration-7.log`：BUILD SUCCESS，39 项针对性测试 + 1 项完整真实集成测试全部通过，0 失败、0 跳过。完整集成耗时 193.8 秒。初始基线的 9 项安全/失败策略检查亦通过；不将重复运行累计成新增测试数。

真实链路已验证：首次初始化、无变化不增对象/版本、新增文件、内容变化、中文文件唯一身份移动保留 file ID、根暂不可用后保持同一 run 退避并恢复、两轮缺失未满24h不退役、满24h软退但历史对象内容仍可回读、目录改名/恢复/软退/再次出现、硬链接歧义不合并、符号链接排除子树不算缺失、仅大小写目录改名；映射停用、账号停用、撤销系统管理员、项目归档均不调度；暂停、取消、失败不自动恢复；不完整 inventory 无权推进缺失计数。每次新 run 额外验证旧候选 CAS 重放被拒绝。

固定隔离实例：

- MySQL：`ce230a6979ba21b006606ad1826fed17a4e2b7b25f0b056594130d57e35bf86a`，`127.0.0.1:51547`。
- MinIO：`77e632dc08b71db15a84b5357cc749f0c65b9071857697364d292a80de090610`，`127.0.0.1:51553`。
- 镜像完整 SHA、端口、随机 schema/bucket、服务端 UUID 见 `fixture.json` / `integration-target.json`。
- 业务检查清单见 `worker-integration-success.json`，独占容器停止后的核实见 `stopped.json`。

本批直接测试了同一隔离 fixture 的最终 Maven 命令；新建容器的辅助 runner 完成语法检查，未为验证辅助脚本再重复完整集成。所有早期失败日志保留：其中包含真实发现并修复的改名重复副本/发布时拒绝，以及测试桶字段、yield 状态与 macOS 同 inode 改名的 fixture 问题。以最终 `integration-7.log` 及上述成功清单为验收依据。
