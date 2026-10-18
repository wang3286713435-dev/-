# MAIN-DIRECTORY 正式库只读指纹工具包交接

## 边界

本工具包只为 `MAIN-DIRECTORY V82` 的 `18184` 隔离门禁提供正式库前后只读指纹。它不授权 V82、正式迁移、正式发布或业务写入，也不复用 `root` 或 `hermes_agent_ro` 作为验收主体。

正式账号只允许通过 MySQL 容器内 Unix socket 连接，账号固定为 `localhost` 来源。同一次只读 helper 调用会校验登录主体、有效主体、非 root、完整表级授权和无额外权限；Flyway、业务和审计行则来自同一个 `REPEATABLE READ + CONSISTENT SNAPSHOT + READ ONLY` 快照。外层门禁再比较验收前后两份指纹，并复核授权与运行目标。这不再只是计数或最后更新时间等聚合哨兵，而是对门禁范围内的规范化行内容生成 SHA-256。

## 最小授权表

仅授予以下七张表的 `SELECT`：

1. `flyway_schema_history`
2. `core_audit_logs`
3. `core_projects`
4. `core_users`
5. `data_file_resources`
6. `data_nas_directory_records`
7. `data_project_storage_workspaces`

账号不得拥有库级、全局、列级、存储过程、角色或其他表权限。未来新增表不会自动获得权限。

## 私有配置契约

只读配置必须是当前用户拥有、非符号链接、权限精确为 `0600` 的绝对路径：

```properties
schemaVersion=MAIN_DIRECTORY_FORMAL_READONLY_CONFIG_V1
transport=DOCKER_EXEC_SOCKET
dockerBin=/absolute/path/to/docker
containerName=delivery-mysql
database=delivery_platform
username=main_directory_fingerprint_ro
accountHost=localhost
password=REPLACE_WITH_32_TO_128_CHAR_PRIVATE_VALUE
```

管理员配置使用同样的传输、容器和数据库，schema 为 `MAIN_DIRECTORY_FORMAL_ADMIN_CONFIG_V1`。管理员密码只存在该 `0600` 文件，不进入命令行、Git、报告或 helper 输出。

执行门禁时，脚本会把上述 `0600` 源配置复制到本轮私有运行目录，改为 `0400` 并记录 SHA-256；前后两次正式只读检查都只使用这一份冻结副本。helper 也由门禁自动复制为 `0500` 并校验 main-owned SHA-256，无需手工准备第二份 helper。

规模门禁和 HTTP 门禁都还要求审核者在配置文件之外，独立提供四个期望值：

```bash
FORMAL_READONLY_EXPECTED_CONTAINER=delivery-mysql
FORMAL_READONLY_EXPECTED_DATABASE=delivery_platform
FORMAL_READONLY_EXPECTED_DOCKER_BIN=/absolute/reviewed/docker
FORMAL_READONLY_EXPECTED_DOCKER_BIN_SHA256=<64位小写十六进制>
FORMAL_READONLY_EXPECTED_DOCKER_HOST=unix:///absolute/reviewed/docker.sock
```

脚本会把配置中的容器、数据库和 Docker 程序与这些独立值逐项比较，并在正式指纹采集前后重新验证 Docker 的真实路径、SHA-256、Unix socket inode、daemon ID 和正式 MySQL 容器 ID。所有隔离容器命令及正式 helper 都显式使用这一个冻结的 `DOCKER_HOST`，不读取可变的 `currentContext`。这样配置文件本身不能单方面把验收引向另一个数据库、Docker daemon 或另一份 Docker 程序。

HTTP 门禁还要求独立提供候选 Java 21 的绝对路径和 SHA-256：

```bash
MAIN_DIRECTORY_V82_EXPECTED_JAVA_BIN=/absolute/reviewed/java
MAIN_DIRECTORY_V82_EXPECTED_JAVA_BIN_SHA256=<64位小写十六进制>
```

候选启动前、每次启动及清理前都会重新校验该 Java 文件，路径与哈希也写入验收摘要。

候选构建、规模门禁和 HTTP 门禁还会分别冻结并记录：clean Git HEAD、backend 输入哈希、V82 迁移哈希、门禁脚本与契约测试哈希、实际 MySQL/Maven 镜像 ID 与 RepoDigest，以及精确执行的关键 Surefire 测试套件。Maven 使用本轮私有 HOME、settings、toolchains 和本地仓库；日志只保留权限为 `0600` 的脱敏副本。所有摘要采用 no-clobber 原子写入，已有摘要不会被覆盖。

如需单独调试 helper，仍可以安装到当前用户私有路径：

```bash
install -m 700 scripts/dev/main-directory-formal-readonly-fingerprint.sh /private/runtime/fingerprint-helper
```

## V3 helper 输出

成功时只输出一个 `MAIN_DIRECTORY_FORMAL_READONLY_V3` JSON 对象，包含：

- 登录主体和 MySQL 有效主体；
- `SELECT_ONLY_VERIFIED`、session 只读和非 root 证明；
- 必需对象覆盖、缺失对象、禁止权限和规范化授权；
- Flyway 最大版本、失败数及全量迁移行 SHA-256；
- 五张正式业务表的规范化全行 SHA-256；
- 验收前审计边界、边界内旧审计全行 SHA-256；
- 边界后新增审计的数量、空洞、SHA-256 和严格归因，但不输出 `target_id`、`trace_id` 或 `details_json` 原值。

helper 自身在配置不安全、主体不匹配、缺表、缺授权、多授权、Flyway 失败、边界非法或查询失败时关闭失败；对边界后审计只负责严格分类和生成不含原值的摘要。

数据库与 HTTP 外层门禁负责比较前后指纹：业务行变化、旧审计被改写或未知审计追加均关闭失败。验收前已存在的审计自增编号空洞可以记录并容忍；验收窗口内新增的 leading、internal、trailing 空洞，以及零增量时的自增值跳变，全部关闭失败。唯一可归因追加是完整满足服务端规则的 `mobile.security.refresh` 成功审计；只有外层门禁的最终报告才能使用 `PASS_WITH_ALLOWED_AUDIT_APPEND`，而不声称“正式库完全零写入”。

## BIM 轻量化后续所有权

`MAIN-DIRECTORY V82` 只完成 DataHub 台账目录映射和共享读取基础。V82 收口后，BIM 轻量化模块由 main 独占负责开发、数据库迁移、Worker/Retry、Provider 回退、MinIO 对象版本绑定、READY 发布、灰度和正式发布。

DataHub、Collab 和微信小程序只能在 main 通过独立发布门禁后，消费 main-owned 的共享契约、状态、访问票据和 Viewer，不得建立第二套轻量化台账、引擎路由、Worker 或 READY 指针。当前 BIM-LW、Viewer、READY 消费、Worker/Retry 均为 `NOT_RELEASED`/关闭；本段只确立后续所有权，不构成启用、批量入队或发布授权。

## 正式执行仍需单独批准

当前提交只在一次性 MySQL 8.4 中验证，不创建正式账号。正式操作前必须另外批准并完成：

1. 审核正式容器、数据库、账号名及两份 `0600` 配置；
2. 审核七张表的 `SELECT` 清单和无额外授权证明；
3. 使用 `FORMAL_READONLY_MUTATION_APPROVED=true` 与 `create --confirmed` 创建；
4. 独立运行 `verify` 并保存不含敏感值的 V3 指纹；
5. 按 main 的独立裁决保留或撤销该最小 SELECT-only 账号；候选门禁本身不自动撤销。

账号创建和撤销是正式数据库权限变更，不能由候选脚本、测试脚本或 V82 门禁自动触发。
