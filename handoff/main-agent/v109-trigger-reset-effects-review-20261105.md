# V109 触发器与项目清空顺序复核

状态：只读审阅完成；未实现或授权正式执行适配器。

正式只读回执包含全部 16 个触发器，查询耗时 1.196 秒，身份校验通过、事务已回滚。相较此前编码回执，16 个名称与正文逐字节一致。新回执补充执行顺序、SQL_MODE 和字符集；完整元数据摘要 `35d52ff69cac20d1b25fdb6bdd298d8c02dc430305b7a74361a1a7f894d57373`。

私有证据目录：`/Users/vc/.zhuoyu-delivery/acceptance/project-file-manager-20261102/empty-platform-reset-20261105/`。源回执 `trigger-profile-fresh-20261105-0535-receipt.json`，逐项审阅 `v109-trigger-profile-reviewed-20261105.json`。

| 触发器 | 表 | 时机 / 事件 / 顺序 |
| --- | --- | --- |
| `trg_v82_directory_alias_delete_tombstone` | `data_nas_directory_records` | BEFORE / DELETE / 1 |
| `trg_v82_directory_alias_update_tombstone` | `data_nas_directory_records` | AFTER / UPDATE / 1 |
| `trg_v82_directory_identity_immutable` | `data_nas_directory_records` | BEFORE / UPDATE / 1 |
| `trg_v82_directory_projection_delete_stale` | `data_nas_directory_records` | AFTER / DELETE / 1 |
| `trg_v82_directory_projection_insert_stale` | `data_nas_directory_records` | AFTER / INSERT / 1 |
| `trg_v82_directory_projection_update_stale` | `data_nas_directory_records` | AFTER / UPDATE / 2 |
| `trg_v82_file_projection_delete_stale` | `data_file_resources` | AFTER / DELETE / 1 |
| `trg_v82_file_projection_insert_stale` | `data_file_resources` | AFTER / INSERT / 1 |
| `trg_v82_file_projection_update_stale` | `data_file_resources` | AFTER / UPDATE / 1 |
| `trg_v82_mapping_projection_delete_stale` | `data_asset_project_path_mappings` | AFTER / DELETE / 1 |
| `trg_v82_mapping_projection_insert_stale` | `data_asset_project_path_mappings` | AFTER / INSERT / 1 |
| `trg_v82_mapping_projection_update_stale` | `data_asset_project_path_mappings` | AFTER / UPDATE / 1 |
| `trg_v82_workspace_projection_update_stale` | `data_project_storage_workspaces` | BEFORE / UPDATE / 1 |
| `trg_v97_directory_row_version` | `data_nas_directory_records` | BEFORE / UPDATE / 2 |
| `trg_v97_quarantine_row_version` | `data_nas_quarantine_records` | BEFORE / UPDATE / 1 |
| `trg_v98_file_task_item_snapshot_immutable` | `data_collaboration_file_task_items` | BEFORE / UPDATE / 1 |

## 删除顺序的实际约束

DELETE 的附带写入只有：目录删除创建 tombstone；目录、文件、映射删除更新 workspace。确认 workspace 的全部入向引用后，先删除目标 workspace，可以消除后续 workspace 附带更新；仍须按外键顺序删除文件、任务、artifact，目录按子级到父级处理。现有 V82 SQL 演练只覆盖部分触发器，不能把本次静态审阅算作全部 16 个的运行验证。

目录触发器是 INSERT IGNORE。若自然键已存在，必须保留整行并区分历史归属；若本次新建，则在同事务记录实际效果，精确移除新生 tombstone，不能只按 alias 或原目录 ID 广泛删除。既存项目 tombstone 的后续处置须由独立项目归属计划覆盖。

UPDATE 触发器不会因直接 DELETE 自动执行，但保留审计时的 NULL-detach/软删除会触发它们。目录身份、workspace namespace、任务项来源快照不可修改；V97 会额外增加 row_version。文件/映射触发器部分 SET 先改 state 再求 completed_at，不能套用目录触发器的列赋值顺序推定后镜像。不要为简化清空修改正式触发器。

## 尚未闭合

待补全部 16 个触发器的真实 SQL 场景及顺序核验、V2 执行计划接线、事务前后行核验、审计恢复和持续停写保护。执行时必须再次核对完整 metadata/body；升级后新增触发器会使本 V109 计划失效。此次没有删除、更新任何业务行，也没有启动 Worker。
