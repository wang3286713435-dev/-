# M3Y-2B-F1 旧回归脚本候选库 fail-closed 开发报告

更新时间：2026-07-17（Asia/Shanghai）

## 1. 本轮目标与结论

本轮只修复两支旧回归脚本在 `BASE_URL` 指向 INT-BE-1 候选后端时，SQL 仍可能沿用正式库默认参数的问题：

- `scripts/dev/check-m3y1-nas-ledger-reconciliation.sh`
- `scripts/dev/check-m3xq-objectification-background-queue.sh`

两支脚本现在会在任何 cleanup trap、夹具 SQL 或业务 SQL 之前绑定 `18184/18185` 候选状态中的隔离 schema 和受限账号；状态或显式参数不安全时立即 fail-closed。

最终专项结果为 `PASS=39 FAIL=0`。正式 `8080` 未替换、停止或重启，真实项目 518 未写入。本轮没有修改产品代码、数据库迁移、前端、API、`docs/**` 或正式部署配置。

是否正式收口仍由主 agent 与测试 agent 裁决。

## 2. 修改文件

本轮只修改或新增以下允许文件：

1. `scripts/dev/check-m3y1-nas-ledger-reconciliation.sh`
2. `scripts/dev/check-m3xq-objectification-background-queue.sh`
3. `scripts/dev/lib/int-be1-candidate-db.sh`
4. `scripts/dev/check-m3y2b-f1-candidate-db-guards.sh`
5. `handoff/dev-agent/latest-report.md`

当前工作区内既有的 V49、Java、Vue、API、M3Y-2B 专项及其他已暂存产品文件均未被本轮修改或重置。测试 agent 报告、当前 prompt 和未跟踪 DB-BASE/Hermes 文档未纳入本轮暂存。

## 3. 候选绑定顺序

两支旧脚本顶部统一调整为：

1. 在设置默认值前记录调用方是否显式传入 `BASE_URL / DB_CONTAINER / DB_NAME / DB_USER / DB_PASSWORD`。
2. 设置旧脚本原有默认值，保证普通 `8080` 回归行为不变。
3. source `scripts/dev/lib/int-be1-candidate-db.sh`。
4. 立即执行 `int_be1_bind_candidate_db`。
5. 绑定成功后才初始化测试计数、定义或注册 cleanup trap、创建夹具及执行 SQL。

候选模式只传 `BASE_URL` 和受控状态文件位置、不传任何 DB 参数时，会自动绑定候选 schema、受限账号和候选凭据。普通 `8080` 不进入候选逻辑。

## 4. Fail-closed 加固

`int-be1-candidate-db.sh` 不再直接 `source` 或 `eval` 状态文件，而是逐行白名单解析：

- 拒绝未知键、重复键、非法记录和危险控制字符。
- 要求状态文件为普通文件、非符号链接、当前用户所有且权限为 `0600`。
- 校验候选 PID 正在运行并实际占有状态文件声明的候选端口。
- 校验显式 `BASE_URL` 与候选端口一致。
- 拒绝正式 schema、错误候选 schema、root/错误账号、错误凭据和错误容器。
- 先验证受限账号可读候选 schema，再验证其不能访问正式 schema。
- 只有全部检查通过后才覆盖脚本的 DB 变量。

状态文件中的 `APP_JAR` 使用 shell 转义以兼容中文路径。为避免重新引入 `source/eval`，本轮改为从已验证占有候选端口的 Java 进程读取 `-jar` 参数，并与状态文件中的 SHA-256 比对；M3Y-2B 临时空库回归因此保持兼容。

两支脚本的 MySQL 调用均改为 `docker exec -e MYSQL_PWD=... mysql -u...`，不再通过 `-p...` 暴露凭据参数。

## 5. 负向门禁结果

F1 专项对两支目标脚本分别验证以下输入均在业务 SQL 和 cleanup trap 前非零退出：

- 显式 `DB_NAME=delivery_platform`。
- 显式错误候选 schema。
- 显式 root/错误账号。
- 显式错误密码。
- 状态文件缺失。
- 状态文件权限为 `0644`。
- 状态文件含伪造命令内容。
- 候选 PID 失效。
- `BASE_URL` 与状态端口不一致。

伪造状态中的 shell payload 未执行。候选受限账号可访问候选 schema，但不能读取正式 schema。

## 6. 正向链路结果

F1 专项在不传 DB 参数的条件下完成真实旧脚本链路：

- M3Y-1：`PASS=47 FAIL=0`；夹具在候选 schema 中可观察，结束后无残留。
- M3X-Q：`PASS=43 FAIL=0`；临时项目、job、item 和对象版本只写候选 schema，3 个临时可读文件均完成对象化。
- 候选应用 JAR 从受控进程解析，SHA-256 与状态摘要一致。
- F1 汇总：`PASS=39 FAIL=0`。

M3X-Q 使用一次性 MinIO 和 `/tmp` 下 3 个文本夹具；没有读取 PDF、Office、DWG、RVT 正文，也没有访问或修改真实 NAS 文件。

## 7. 正式库不变证据

专项在每组负向门禁、M3Y-1、M3X-Q、候选恢复和临时资源清理后重复比较正式库脱敏快照。以下项目从专项开始到结束完全一致：

- 关键行数：`core_projects=808`、`core_users=178`、`core_user_project_roles=1004`、`data_file_resources=109093`、`data_storage_objects=45576`、`data_file_object_versions=45435`、`data_asset_scan_tasks=6045`、`data_asset_scan_candidates=9931670`、`data_objectification_jobs=809`、`data_objectification_job_items=39186`。
- 相关 AUTO_INCREMENT：`core_projects=841`、`core_users=473`、`core_user_project_roles=1347`、`data_asset_project_path_mappings=922`、`data_file_resources=114703`、`data_storage_objects=45609`、`data_file_object_versions=45466`、`data_asset_scan_tasks=6163`、`data_asset_scan_candidates=9920907`、`data_objectification_jobs=810`、`data_objectification_job_items=39187`。
- 正式 Flyway：迁移记录 `48` 条，最高版本 `48`，摘要不变。
- 真实项目 518：file/batch/item 关键计数始终为 `7695/0/0`。
- 正式服务 PID：`11742`。
- 正式 JAR SHA-256：`2d48c331526c8786d5d473d7ad207e0e3cc0203410b16e372e06f7324b15f6c7`。

专项中的快照诊断只输出表名、计数、自增值和不可逆摘要，不输出 SQL raw row、数据库凭据或底层存储位置。

## 8. 必跑验证

- Shell 语法：4 个本轮脚本 `bash -n` 通过。
- M3Y-2B-F1：`PASS=39 FAIL=0`。
- M3Y-1：F1 内以仅候选 `BASE_URL`、无 DB 参数运行，`PASS=47 FAIL=0`。
- M3X-Q：F1 内以仅候选 `BASE_URL`、无 DB 参数运行，`PASS=43 FAIL=0`。
- M3Y-2B：`PASS=52 FAIL=0`。
- M3G-8：`PASS=7 FAIL=0`。
- Phase2 file-access：`PASS=18 FAIL=0`。
- INT-BE-1 候选清理：`PASS=4 FAIL=0`。
- `git diff --check`：通过。
- `git diff --cached --check`：通过。

本轮没有产品代码变化，当前 prompt 未要求重新构建后端或前端，因此未重复执行构建；M3Y-2B、M3G-8 和 file-access 均已在候选运行时完成接口级回归。

## 9. 资源清理与运行状态

验证结束后已清理：

- 候选 `18185` 监听和 PID。
- 候选 screen、日志、配置和 `0600` 状态文件。
- 候选隔离 schema 和受限临时账号。
- 一次性 MinIO 容器。
- M3Y-1/M3X-Q 临时项目、任务、文件和 `/tmp` 夹具。

清理后：

- `/tmp/delivery-m3y2b-f1` 不存在。
- 没有 `delivery-m3y2b-f1-minio-*` 容器残留。
- `18185` 无监听。
- 正式后端 `127.0.0.1:8080` 健康状态为 `UP`。
- 前端 `127.0.0.1:5173` 返回 HTTP 200，继续运行供人工检查。

## 10. 安全边界与未完成项

- 没有向正式数据库写入测试夹具，也没有以“写入后清理”冒充隔离通过。
- 没有触碰真实项目 518、真实 NAS 或正式 MinIO 数据。
- 没有暴露真实 NAS 路径、storage URI、bucket、object key、SQL raw row、token、secret 或密码真值。
- 没有修改产品能力、权限模型、Hermes、BIM、parser、indexing 或 `docs/**`。
- 没有创建 commit；只按 prompt 暂存本轮脚本与本报告。
- 本报告不自行宣布 M3Y-2B-F1 正式收口。
