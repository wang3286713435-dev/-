# MAIN-DIRECTORY 正式库只读指纹工具包交接

## 边界

本工具包只为 `MAIN-DIRECTORY V82` 的 `18184` 隔离门禁提供正式库前后只读指纹。它不授权 V82、正式迁移、正式发布或业务写入，也不复用 `root` 或 `hermes_agent_ro` 作为验收主体。

正式账号只允许通过 MySQL 容器内 Unix socket 连接，账号固定为 `localhost` 来源。指纹查询会显式设置 session 为只读，并同时校验登录主体、有效主体、非 root、完整表级授权、无额外权限和固定业务指纹。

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

只读配置必须是当前用户拥有、非符号链接、权限不宽于 `0600` 的绝对路径：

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

正式 V82 门禁使用的 helper 还需复制到当前用户私有的 `0700` 路径，避免门禁期间仓库文件漂移：

```bash
install -m 700 scripts/dev/main-directory-formal-readonly-fingerprint.sh /private/runtime/fingerprint-helper
```

## V2 helper 输出

成功时只输出一个 `MAIN_DIRECTORY_FORMAL_READONLY_V2` JSON 对象，包含：

- 登录主体和 MySQL 有效主体；
- `SELECT_ONLY_VERIFIED`、session 只读和非 root 证明；
- 必需对象覆盖、缺失对象、禁止权限和规范化授权；
- Flyway 最大版本、失败数；
- Flyway、审计、业务计数和授权的 SHA-256。

配置不安全、主体不匹配、缺表、缺授权、多授权、Flyway 失败或查询失败时均关闭失败，不输出可被误认为通过的指纹。

## 正式执行仍需单独批准

当前提交只在一次性 MySQL 8.4 中验证，不创建正式账号。正式操作前必须另外批准并完成：

1. 审核正式容器、数据库、账号名及两份 `0600` 配置；
2. 审核七张表的 `SELECT` 清单和无额外授权证明；
3. 使用 `FORMAL_READONLY_MUTATION_APPROVED=true` 与 `create --confirmed` 创建；
4. 独立运行 `verify` 并保存不含敏感值的 V2 指纹；
5. V82 验收结束后，使用相同双重确认执行 `revoke --confirmed`。

账号创建和撤销是正式数据库权限变更，不能由候选脚本、测试脚本或 V82 门禁自动触发。
