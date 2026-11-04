# 项目清空准备：无外键及外键不可覆盖的关联复核

日期：2026-11-05。性质：**只读静态交接，不是删除授权、执行清单或 fresh schema 证明。**

## 基线与阅读方式

- M 参考提交：`2b4101f434dd566c5c06f53109d6cc4a9314b5c0`；`HEAD:backend`：`5555b64345797f89ffe7b1a2de9a6de96b07c2bd`。
- 实际阅读的独立树提交：`490158e1055ebed6b8b4c16995f89bac4016b4d2`，backend tree 与上述 M 相同。后续 M 变化不自动纳入本报告。
- 阅读累计迁移（最高 V118）、后续 ALTER/复合 FK、相关写入/读取代码。先用文本筛选定位，再复核关键 DDL；文本筛选不是 SQL 完整解析器。未连接正式数据库、NAS 或 MinIO，未重建数据库，未读取实际行、对象清单、Flyway history、运行时触发器。
- 下文“无 FK”指源码累计迁移未声明对应字段约束；不等于整张表没有其他 FK，不等于该记录无用，也不证明实际部署 schema 相同。
- 文中的 V 数字链接到完整迁移文件，括号给起始行；Java 链接同样给实际代码锚点。`NULL ≠ GLOBAL`：未匹配、未创建、历史未知、尚未发布都可能为空。
- FK 是数据库保存的关联约束；外键闭包能发现受约束的子表，不能自动识别 JSON、字符串目标、物理对象坐标，也不能反向证明共享父任务只属于一个项目。

## A. 直接项目字段未受项目 FK 约束：10 张表

| 表 / 字段 | 已存在的 FK、NULL 与语义 | 源码证据及 main 必须显式决定的范围 |
|---|---|---|
| `core_audit_logs.project_id`；`target_type/target_id/details_json` | 项目字段可空，无项目 FK；target 为多态字符串。NULL 包含注册等全局事件，查询参数 NULL 仅表示不按项目过滤，不能反推每条数据是全局。 | [V1] 第 88 行；[AuditLogRepository] 第 35、60 行；[AuthApplicationService] 第 84 行注册事件写入 NULL。用户要求保留操作记录，应明确原表保留或可回读归档，而不是“项目 0”就清审计。非空旧项目 ID 也要保留可辨身份，避免 ID 重用导致旧日志看似属于新项目。 |
| `data_asset_scan_tasks.project_id/project_code` | 项目 ID 可空，无项目 FK；`root_code/root_path` 可以表示跨项目根扫描。NULL 是未限定项目，不能仅凭 NULL 判定全局或可丢弃。 | [V8] 第 37 行；[AssetScanTaskRepository] 第 35 行；[AssetApplicationService] 第 964–975 行按是否给 projectId 检查/创建。V16 第 5 行仅回填展示编号，没有补 FK。要结合根路径、候选和运行状态分类。 |
| `data_asset_scan_candidates.matched_project_id/matched_project_code/created_file_resource_id` | 只有 `scan_task_id → data_asset_scan_tasks` FK；匹配项目和创建文件均无 FK。NULL 分别表示未匹配、尚未创建，不能当 GLOBAL。 | [V8] 第 64 行；[AssetScanCandidateRepository] 第 29、65 行；[AssetApplicationService] 第 1193–1217 行审核、创建文件后回填。一个父扫描可能含多个项目；删除候选不能自动授权删除整个扫描。 |
| `data_asset_disciplines.project_id` | 无项目 FK；`project_id_fix=COALESCE(project_id,0)` 是生成唯一键字段，不是另一关联。NULL 且 `scope='BUILTIN'` 的内置字典明确共享；其他组合不能推定。 | [V8] 第 95–117 行含内置种子；[AssetDisciplineRepository] 第 23、33 行显式合并 BUILTIN 与项目项。空平台仍需内置字典；不能整表删除。未找到当前业务新增路径不等于该表废弃。 |
| `data_asset_jobs.project_id`；`target_type/target_id/request_payload` | 无项目/target FK；DDL 明确允许 global jobs，但 NULL 任务仍可能指向项目扫描或文件。 | [V11] 第 6–33 行；[AssetJobRepository] 第 42 行。须按 job_type、target_type、payload、状态分类；全局清理任务/多项目扫描不能仅凭 project_id 空值归类。代码中仍有写入器，不因旧 producer 默认关闭就认定没有历史数据。 |
| `data_asset_events.project_id`；`aggregate_type/aggregate_id/payload_json` | 无项目/aggregate FK；NULL 允许 global events，aggregate_id 为字符串而非统一数字外键。 | [V11] 第 38 行；[AssetEventRepository] 第 38 行；[FileRevisionRepository] 第 295 行也直接写事件。V98 第 41 行增加幂等键，没有补项目 FK。事件属于操作证据，需明确留存；不能将所有 aggregate_id 强转 file/project ID。 |
| `data_agent_api_key_projects.project_id` | NOT NULL；DDL 的 `COMMENT 'FK to core_projects.id'` **不是约束**。仅 `api_key_id → data_agent_api_keys` 有 ON DELETE CASCADE。 | [V12] 第 32–40 行；[AgentApiKeyRepository] 第 48 行；[AgentApiKeyApplicationService] 第 44–81 行。SPECIFIC_PROJECTS 绑定需明确失效/清除政策；父 key 可能关联多个项目。ALL_PROJECTS 由父 key.scope_type 表示，不靠 NULL；不能删除绑定后扩大 scope，也不能把全局凭据当项目副本一起清掉。 |
| `data_agent_annotations.project_id/api_key_id/target_id` | NOT NULL；三者均未声明 FK。DDL target_type 提到 FILE_RESOURCE / MODEL_ASSET，当前写入入口只接受 FILE_RESOURCE，检查文件确属项目。 | [V12] 第 45–57 行；[AgentAnnotationRepository] 第 28 行；[AgentApplicationService] 第 250–275 行。历史 MODEL_ASSET/未知 type 不能因为当前入口拒绝就判定不存在；应按实际 type 与目标快照分类。 |
| `data_asset_delete_requests.project_id/file_id` | NOT NULL，无 FK；`requested_by_type/requested_by` 为 USER/AGENT 多态操作人。注释“FK to data_file_resources.id”不是约束。 | [V12] 第 62–87 行；[AssetDeleteRequestRepository] 第 28 行；[DeleteRequestApplicationService] 第 49–72 行核验文件归属且只允许 LOGICAL；[AgentApplicationService] 第 282–299 行也能写申请。申请记录不是 NAS 物理删除授权，状态与审批证据应单列政策。 |
| `data_asset_quarantine_records.project_id/file_id/delete_request_id` | NOT NULL，无 FK；另保存原路径、隔离路径、期限、操作人。 | [V12] 第 92–115 行；[AssetQuarantineRecordRepository] 第 28–49 行保留插入器；[DeleteRequestApplicationService] 第 187–215 行仍可读历史记录，恢复/永久删除入口明确拒绝 NAS 修改。未确认当前有可达创建调用，不能据此清历史恢复证据。它和 V22 的 `data_nas_quarantine_records` 是两张表，非改名关系。 |

## B. 无直接项目列，或项目 FK 存在但不能覆盖的间接关联

本节包含“会被项目 FK 闭包覆盖的行，但内部引用并无 FK”和“闭包完全看不到的行”，须区分，不能重复计数。

| 表 / 字段 | 项目可达路径与 NULL 含义 | 证据 / policy 边界 |
|---|---|---|
| `data_asset_import_rows.target_type/target_id/raw_data` | `import_job_id → data_asset_import_jobs`，父导入任务可含多个项目；target 无 FK。NULL 可以是失败/尚未落库，不是 GLOBAL。 | [V8] 第 119–132 行；[AssetImportRowRepository] 第 24 行；[AssetApplicationService] 第 910–950 行 CSV 项目导入成功写 PROJECT/ID。原始行还能含项目名称/属性；父任务不可只依据一个命中子行处理。 |
| `data_asset_nonstandard_directories.suggested_project_code/suggested_project_name/duplicate_base_code`，`root_path/nas_path/standard_folders_json` | 没有项目 ID 或项目 FK。建议编号/名称和路径是候选线索，不是已经成立的项目身份；空建议值只是尚未识别。 | [V15] 第 5–37 行；[NonstandardDirectoryRepository] 第 45 行 upsert。可能在项目根以外、多个项目之间、重复目录中；不得按相似目录名或项目编号自动删除行或物理目录。 |
| `data_objectification_jobs.project_ids_json`；`parent_job_id/continuation_root_id` | 父任务无项目 FK；JSON 是项目集合，续跑字段也是无 FK 的任务引用。子 `data_objectification_job_items` 有 job/project/file/migration/storage FK。子项不存在不证明父任务无项目意义。 | [V34]、[V36] 第 5–67 行是同名 IF NOT EXISTS 定义，非两张表；[V50] 第 4–16 行加续跑字段。[StorageMigrationApplicationService] 第 2819 行写集合，3808 行解析空/坏文本返回空列表，4119 行空请求集合意味着 ALL_REAL_PROJECTS。**解析结果空不等于安全的空任务**；要同时保留原始 JSON、scope_type、续跑关系、状态。 |
| `core_notifications.source_ref_type/source_ref_id/action_url/metadata_json` | V41 没有 project_id，亦无这些目标的 FK；按 recipient_user_id 存个人通知。NULL source 可以是无特定目标的通知，不代表剩余有值通知都能按数字匹配。 | [V41] 第 1–24 行；[NotificationApplicationService] 第 167–208 行给项目角色发通知，272–339 行保存多态 source 和 metadata。项目上下文可在字符串 URL/JSON 中，FK 闭包看不到；区分系统/账号通知与失效项目入口，不全表清员工通知。 |
| `work_rectifications.source_type/source_id` | project_id、binding_id 有 FK；source_id 无 FK，NOT NULL。 | [V19] 第 15–40 行。按类型识别整改来源；项目闭包能覆盖该行，不能因 source_id 数值等于某文件 ID 就新增删除目标。 |
| `data_nas_quarantine_records.file_id/directory_id` | project_id 有 FK；两个目标字段无 FK，可空，需结合 target_type 区分文件/目录或缺失目标。 | [V22] 第 25–46 行；[ControlledNasRepository] 的该表读写。保留 original/quarantine 路径和恢复证据；与 V12 旧表同时盘点，不假定改名或数据迁移。 |
| `data_nas_operation_records.target_id/file_id/directory_id/quarantine_record_id` | project_id 有 FK；这些引用均无 FK，可空；源/目标路径、trace_id 是操作证据。 | [V22] 第 49–71 行；[ControlledNasRepository] 的操作记录写入。NULL 可能表示操作未建立目标，不能视为 GLOBAL；历史证据政策独立于业务行删除。 |
| `work_delivery_package_draft_items.target_type/target_id/binding_id/file_id` | draft_id 和 project_id 有 FK；内部目标无 FK，可空。 | [V25] 第 30–56 行。草稿快照可包含失效/未匹配目标；只按项目/草稿归属归类，不能沿任意 target_id 扩大删除。 |
| `core_project_feishu_sync_events.binding_id`、远端 `feishu_record_id/changed_fields_json` | project_id 是可空 FK，binding_id 无 FK且可空。项目未匹配、同步出错等事件可能脱离项目闭包。 | [V38] 第 39–59 行。NULL 的原因和具体绑定是否属于目标项目仍需实际事件核实；不能当 GLOBAL 后自动丢弃。远端飞书记录不属于本次本地清空的自动删除目标。 |
| `data_storage_reconciliation_items.candidate_file_ids_json`；`data_file_source_governance_items.candidate_binding_ids_json` | 项目及正式选择的单个 file/binding 有 FK；候选数组无 FK，可空。 | [V47] 第 31–74 行、[V60] 第 61–96 行。候选关系不是所有权；不可借数组递归删除其文件/源绑定。V49 execution_items 的 source/candidate_asset_uuid 也是历史身份快照，不替代正式 FK。 |
| `collab_audit_logs.target_type/target_id` | project_id 有 FK，target 无 FK且可空；与无项目 FK 的 core_audit_logs 不同。 | [V48] 第 226–240 行。物理项目清除与保留操作记录之间需要明确可回读归档方案；不能仅为解除 FK 静默丢日志。 |
| `data_file_revisions.source_upload_session_id` | project/file 有复合 FK；source_upload_session_id 是 NOT NULL 字符串，没有 session FK。 | [V56] 第 26–55 行；[FileRevisionRepository] 第 23、138–154 行按来源字符串幂等查找/写入。不能假设该字符串总是某一上传表的数字主键；来源构造规则需按写入调用者区分。 |
| `visualization_model_shares.target_type/target_id` | project、file、revision、object_version 均有 FK；多态渲染目标无 FK，NOT NULL。 | [V72] 第 28–95 行，允许 NATIVE_ARTIFACT / GLANDAR_JOB / BIM_LW_ARTIFACT_SET。不能混同普通文件分享 `data_file_share_grants`；V100 修改后者的 resolve/extract 语义，并非删除/改名本表的证明。 |
| `data_legacy_directory_identity_tombstones.original_directory_id` | project FK 存在；原目录 ID 无 FK且可空，alias_digest 为逻辑身份墓碑。 | [V82] 第 65–79 行。墓碑用于阻止旧身份复活，NULL 不等于 GLOBAL；不要先清墓碑再让投影重建旧目录。 |
| `data_legacy_directory_projection_jobs.cursor_file_id/scan_upper_file_id`；`visualization_bim_lw_auto_discovery_cursors.cursor_file_id` | 两类任务都有项目 FK；游标字段无文件 FK，默认 0。 | [V82] 第 81–112 行、[V104] 第 142–149 行。它们是扫描进度/上界，不保证对应现存文件；不得沿游标值生成文件删除集合。V104 cursor 是**每项目**表，不是全局单例。 |
| `data_file_thumbnail_bindings.source_type/source_reference_id`；`data_file_thumbnail_access_tickets.source_type/source_reference_id/session_id` | 项目/file/revision/storage 等有 FK；来源为 BIM_LIGHTWEIGHT 或 FILE_PREVIEW 多态引用；ticket session 按 surface 指向不同会话，无 session FK；均非 NULL GLOBAL。 | [V99] 第 5–44、62–119 行；[FileThumbnailBindingRepository]、[FileThumbnailAccessTicketRepository]。opaque_file_id/opaque_revision_id 是对外别名，不是可强转的物理主键；不能靠旧票据继续访问重建项目。 |
| `visualization_bim_lw_auto_discovery_events.file_id/revision_id/source_revision_object_id/source_object_version_id` | project_id、job_id 有 FK，以上固定来源字段无 FK；来源字段 NOT NULL，job_id 可空表示尚未提交/跳过等。 | [V104] 第 116–139 行。事件行可由项目闭包命中，但内部来源不受 FK 保护，必须作为日志快照而非反向删除来源授权。 |

## C. intent 与物理对象：不能仅依据 SQL 外键或主对象台账

| 表/证据 | SQL 关联及容易漏掉的部分 | 边界 |
|---|---|---|
| `data_nas_project_metadata_intents` | [V117] 第 2–25 行：project_id **有 FK**；[ProjectMetadataIntentRepository] 第 60 行冻结意图。document_payload 内还保存项目属性/身份；file_identity、root_identity_digest 指向文件系统证据，非 SQL 外键。 | 不属于 A 类无项目 FK 表。PENDING/FAILED 的 may_have_written 可能为真；删 SQL 行不等于删了 NAS 的 `项目属性.json`，更不授权覆盖或删除它。仅 VERIFIED 精确文档隐藏的功能依赖这些证据；清空后的重新导入语义需 main 单独确认。 |
| `data_preview_artifacts.office_task_uuid`；`data_office_preview_object_intents` | [V118] 第 18–64 行：office_project_id、office_source_revision_id、intent.artifact_id 都有 FK；**office_task_uuid 无 task FK**。bucket/key/version 是外部物理关联。 | [OfficePreviewService] 第 145 行先 PLANNED，转换、存储后第 161 行 VERIFIED，再发布。PLANNED 不能证明已写 MinIO，也不能证明没写；失败/ACK 未知可能留下物理版本。只查 AVAILABLE 或 data_storage_objects 不能证明 Office 全零；须把意图和精确物理版本盘点合并。 |
| `data_nas_root_discoveries` | [V111] 第 7–26 行：admitted_project_id 可空且有 FK；source path/root identity 在尚未接入时就存在。 | NULL 是未接入证明，不是 GLOBAL。即使所有 core_projects 都清零，未接入 discovery 仍可能留存旧目录发现/幂等证据；是否过期/保留须明示，不删除其指向的 NAS 目录。 |
| `data_nas_intake_inventory` / `data_nas_intake_entries` | [V113] 第 4–50 行：run_handle 有 FK，entry.file_id 有可空 FK；manifest bucket/key 等私有盘点产物不靠 file_id 建立关联。 | 尚未发布、目录/排除项等可没有 file_id。只从已对象化文件出发会漏掉盘点 manifest；需按 run 的精确对象证明处理，不扫桶猜前缀。 |
| `data_nas_copy_cleanup_plans/items/commands` / `data_nas_copy_key_fences` | [V115] 第 3–117 行：project、plan、storage、file、source_binding、command、owner_item 都有相应 FK；fence OPEN 时 owner_item=NULL，但仍保存 provider/bucket/key。 | OUTCOME_UNKNOWN、DELETE_REQUESTED、ABSENT_CONFIRMED 及 receipt/tombstone/fence 是恢复和防重用证据。V115 第 128 行起有不可变性触发器；主键闭包不足以代替 fresh trigger/procedure 核验。OPEN+NULL 是无当前占用，不代表它从未关联项目或可随意清除。 |
| `mobile_upload_object_artifacts` | [V53] 第 61–85 行：upload_id FK → upload_requests → batch/project；provider/bucket/key 为持久物理对象意图，QUARANTINE/PROMOTED 分开。 | 要按上传阶段核实孤立对象/重试结果。名称 quarantine 不意味着可以删除 NAS 原件；仅此对象证据还不是物理删除授权。 |
| `data_file_upload_entries/parts/cleanup_tasks` | [V88] 第 35–133 行有 session/entry/storage 等 FK；target_file_id、target_revision_id 为空可表示尚未提交；暂存对象和清理任务与正式文件生命周期不同。 | 保留未完成/不确定上传的精确对象坐标和回执。不能把 NULL target 解释为 GLOBAL 或推断无物理对象。 |
| `data_collaboration_file_task_artifacts` | [V98] 第 422–450 行：project/task、storage_object_id、object_version_id 有 FK；storage_object_id **NOT NULL**，version 可空；PREPARING/FAILED/CLEANUP_PENDING 非完成态。 | 不是无台账的任意写意图，也不应误报 storage_object_id 可空。需查任务结果与对应存储物理版本；SQL 清完不等于 ZIP/暂存对象已不存在。 |

物理对象通用边界：provider/bucket/object_key/physical version、storage_uri、JSON 内对象坐标不能声明 SQL FK。它们必须与精确版本、写入意图、外部存储实际读回相互核对。静态代码无法证明某个正式桶专用，也无法证明只有当前版本、没有历史版本/删除标记/未完成 multipart。与项目无关的共享资产更不能由“桶里还有对象”推断可删除。

## D. 后加 FK、旧名称及容易误报的字段

- [V48] 第 243–249 行给 workspace/viewer 的成员关系补复合 FK；[V56] 第 144–154、182–193 行上传和访问会话有 project/workspace/member/user/auth-version 复合 FK。不能把 `workspace_session_id` 当成普遍无约束字段。另 `data_project_storage_workspaces` 是项目工作区表，状态字段 workspace_status 并非外部 workspace ID（[V55]）。
- [V68] 第 127–142 行先加范围更严格的复合 FK，再删除两个旧单列 FK，不是解除项目关联。[V67] outbox、[V92] terminal cleanup acknowledgement、[V94] internal download session、[V96] viewer/maintenance event 的长复合 FK 要整体读取；尤其 V94 第 52–56 行已经覆盖 source_revision_object_id，不能误列为无 FK。
- [V84] 补 source_storage_object_id FK；历史 source_physical_object_version_id 为空表示物理版本未知，不等于 GLOBAL，也不保证可安全取“当前版本”。
- [V16] 展示字段回填、[V18] 治理视图不是旧表停用/补 FK 证明。V34/V36 同名 IF NOT EXISTS 不能重复计表；V12 和 V22 的 quarantine 是不同表。
- 全部迁移的 `RENAME TABLE / RENAME TO / DROP TABLE / DROP FOREIGN KEY / CHANGE COLUMN / RENAME COLUMN` 文本检索，仅命中 V68 上述两项 DROP FK；未见表改名/删除语句。**这是本源树检索结果，不是正式库不存在历史手工改名/删表的证明。**
- `project_id_fix/active_project_id/project_scope_id` 等生成列应回溯基础列；project_code_prefix/项目经理姓名/飞书 project_code_field 是属性或字段配置，不是额外项目关联。UUID、opaque handle、digest、task_uuid 自身身份不能因为列名含 ID 就扩展删除目标。
- [V52] `mobile_registration_intents` 是账号注册流程，不能因为名称含 intents 就纳入项目文件清空。core_users、全局角色/权限、ALL_PROJECTS API key、BUILTIN 专业字典、全局 producer 配置应由各自明确政策管理，不由本报告默认删除。

## E. 给 main 的显式 nonFK policy 输入，而非执行方案

建议每项具名登记：表名、字段/类型条件、项目身份快照、已匹配/未匹配/跨项目/NULL 数量、运行中/结果未知数量、保留或归档原因、待处理范围与证据。不要把“不在 FK 闭包内”直接映射成 DELETE。

必须分别完成以下决定后，才能将“0 项目、0 对象化副本”作为有意义的验收口径：

1. **直接残留**：A 中 10 张表的具体谓词与留存策略，尤其 agent 项目授权不能残留旧 ID 再匹配新项目；不可为了清空绑定升级为 ALL_PROJECTS。
2. **共享/未知范围**：扫描根、导入父任务、objectification scope+JSON、全局或无项目通知/事件。坏 JSON、未知 target_type、NULL 关联进入需核验集合，而不是默认为 GLOBAL 或可删除。
3. **操作证据**：core/collab 审计、删除申请、隔离/恢复历史、事件、write/delete intent。用户已要求保留操作记录；若业务表 FK 阻止物理 0 项目，必须先明确可回读的留存位置和身份快照，不可隐式牺牲审计。
4. **外部残留**：对象写意图、Office/ZIP/上传暂存/盘点 manifest、历史对象版本及不确定回执，不能以主文件表 0 或只 list 当前版本替代证明；不确定归属不自动扩大到共享桶。
5. **发现及幂等身份**：未接入 discovery、NAS 元数据文档、旧授权/票据、目录墓碑、项目编号分配历史。清空数据库后 NAS 原件仍存在；再次导入不能误认旧文档、复活旧票据，不能复用 ID 混淆保留日志。具体重置策略由 main 明示，本报告不替其决策。
6. **fresh schema 验证**：正式迁移 history/版本、实际 FK/唯一键/check/trigger/procedure、动态 schema 偏差及实际行数未在本任务读取。把本静态表与其交集/差异登记后才能 materialize；不能把本文当“V118 已部署”的证据。

本任务产物仅此文档。未修改产品代码、清空工具、provider 或 materialize；没有启动服务、构建/迁移数据库、删除文件/对象或操作正式状态。对隐含在任意自由文本/JSON 中的历史引用，本报告不宣称穷尽；遇到未识别格式应保留并记录待确认。

[V1]: ../../backend/delivery-app/src/main/resources/db/migration/V1__init_core_schema.sql

[V8]: ../../backend/delivery-app/src/main/resources/db/migration/V8__batch1_nas_scan_tables.sql

[V11]: ../../backend/delivery-app/src/main/resources/db/migration/V11__batch2_jobs_and_events.sql

[V12]: ../../backend/delivery-app/src/main/resources/db/migration/V12__batch3_agent_and_deletion.sql

[V15]: ../../backend/delivery-app/src/main/resources/db/migration/V15__nonstandard_directory_governance.sql

[V16]: ../../backend/delivery-app/src/main/resources/db/migration/V16__backfill_scan_task_display_fields.sql

[V18]: ../../backend/delivery-app/src/main/resources/db/migration/V18__agent_test_fixture_governance_fields.sql

[V19]: ../../backend/delivery-app/src/main/resources/db/migration/V19__batch3_review_rectification_report.sql

[V22]: ../../backend/delivery-app/src/main/resources/db/migration/V22__m2a_controlled_nas_write_foundation.sql

[V25]: ../../backend/delivery-app/src/main/resources/db/migration/V25__m2c_delivery_package_drafts.sql

[V34]: ../../backend/delivery-app/src/main/resources/db/migration/V34__m3xq_objectification_background_queue.sql

[V36]: ../../backend/delivery-app/src/main/resources/db/migration/V36__m3xq_objectification_background_queue.sql

[V38]: ../../backend/delivery-app/src/main/resources/db/migration/V38__plm3_feishu_project_profile_sync.sql

[V41]: ../../backend/delivery-app/src/main/resources/db/migration/V41__notif1_core_notifications.sql

[V47]: ../../backend/delivery-app/src/main/resources/db/migration/V47__m3y2_reconciliation_governance_drafts.sql

[V48]: ../../backend/delivery-app/src/main/resources/db/migration/V48__collaboration_web_foundation.sql

[V50]: ../../backend/delivery-app/src/main/resources/db/migration/V50__m3y3_queue_continuation_failure_pool.sql

[V52]: ../../backend/delivery-app/src/main/resources/db/migration/V52__miniapp_v1_mobile_foundation.sql

[V53]: ../../backend/delivery-app/src/main/resources/db/migration/V53__miniapp_upload_hardening.sql

[V55]: ../../backend/delivery-app/src/main/resources/db/migration/V55__m3y5a_object_primary_logical_directory.sql

[V56]: ../../backend/delivery-app/src/main/resources/db/migration/V56__collaboration_bim_v1a_expand.sql

[V60]: ../../backend/delivery-app/src/main/resources/db/migration/V60__m3y5a2_dynamic_nas_source_binding.sql

[V67]: ../../backend/delivery-app/src/main/resources/db/migration/V67__bim_lw_v2_persistence_foundation.sql

[V68]: ../../backend/delivery-app/src/main/resources/db/migration/V68__bim_lw_v2_scope_and_target_hardening.sql

[V72]: ../../backend/delivery-app/src/main/resources/db/migration/V72__lightweight_model_public_share.sql

[V82]: ../../backend/delivery-app/src/main/resources/db/migration/V82__legacy_directory_projection.sql

[V84]: ../../backend/delivery-app/src/main/resources/db/migration/V84__bim_lw_v2_exact_physical_source_binding.sql

[V88]: ../../backend/delivery-app/src/main/resources/db/migration/V88__resumable_file_upload_ledger.sql

[V92]: ../../backend/delivery-app/src/main/resources/db/migration/V92__bim_worker_remote_gateway_ledger.sql

[V94]: ../../backend/delivery-app/src/main/resources/db/migration/V94__file_delivery_trusted_download_reservations.sql

[V96]: ../../backend/delivery-app/src/main/resources/db/migration/V96__bim_lw_v2_viewer_bridge.sql

[V98]: ../../backend/delivery-app/src/main/resources/db/migration/V98__collaboration_file_background_tasks.sql

[V99]: ../../backend/delivery-app/src/main/resources/db/migration/V99__unified_file_versioned_thumbnails.sql

[V104]: ../../backend/delivery-app/src/main/resources/db/migration/V104__bim_lw_automation_control_plane.sql

[V111]: ../../backend/delivery-app/src/main/resources/db/migration/V111__nas_root_discovery_admission.sql

[V113]: ../../backend/delivery-app/src/main/resources/db/migration/V113__nas_intake_private_inventory.sql

[V115]: ../../backend/delivery-app/src/main/resources/db/migration/V115__nas_copy_cleanup_exact_versions.sql

[V117]: ../../backend/delivery-app/src/main/resources/db/migration/V117__nas_project_metadata_intents.sql

[V118]: ../../backend/delivery-app/src/main/resources/db/migration/V118__office_preview_exact_artifacts.sql

[AgentAnnotationRepository]: ../../backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/repository/AgentAnnotationRepository.java

[AgentApiKeyApplicationService]: ../../backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/application/AgentApiKeyApplicationService.java

[AgentApiKeyRepository]: ../../backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/repository/AgentApiKeyRepository.java

[AgentApplicationService]: ../../backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/application/AgentApplicationService.java

[AssetApplicationService]: ../../backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/application/AssetApplicationService.java

[AssetDeleteRequestRepository]: ../../backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/repository/AssetDeleteRequestRepository.java

[AssetDisciplineRepository]: ../../backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/repository/AssetDisciplineRepository.java

[AssetEventRepository]: ../../backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/repository/AssetEventRepository.java

[AssetImportRowRepository]: ../../backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/repository/AssetImportRowRepository.java

[AssetJobRepository]: ../../backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/repository/AssetJobRepository.java

[AssetQuarantineRecordRepository]: ../../backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/repository/AssetQuarantineRecordRepository.java

[AssetScanCandidateRepository]: ../../backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/repository/AssetScanCandidateRepository.java

[AssetScanTaskRepository]: ../../backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/repository/AssetScanTaskRepository.java

[AuditLogRepository]: ../../backend/delivery-core/src/main/java/com/zhuoyu/delivery/core/audit/repository/AuditLogRepository.java

[AuthApplicationService]: ../../backend/delivery-core/src/main/java/com/zhuoyu/delivery/core/auth/application/AuthApplicationService.java

[ControlledNasRepository]: ../../backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/nas/repository/ControlledNasRepository.java

[DeleteRequestApplicationService]: ../../backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/application/DeleteRequestApplicationService.java

[FileRevisionRepository]: ../../backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/revision/FileRevisionRepository.java

[FileThumbnailAccessTicketRepository]: ../../backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/thumbnail/FileThumbnailAccessTicketRepository.java

[FileThumbnailBindingRepository]: ../../backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/thumbnail/FileThumbnailBindingRepository.java

[NonstandardDirectoryRepository]: ../../backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/repository/NonstandardDirectoryRepository.java

[NotificationApplicationService]: ../../backend/delivery-core/src/main/java/com/zhuoyu/delivery/core/notification/application/NotificationApplicationService.java

[OfficePreviewService]: ../../backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/officepreview/OfficePreviewService.java

[ProjectMetadataIntentRepository]: ../../backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/nas/metadata/ProjectMetadataIntentRepository.java

[StorageMigrationApplicationService]: ../../backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageMigrationApplicationService.java
