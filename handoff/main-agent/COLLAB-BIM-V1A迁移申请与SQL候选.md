# COLLAB-BIM-V1A 迁移申请与无编号 SQL 候选

更新时间：2026-07-20

状态：`CANDIDATE_ONLY`，只供 main agent 审核、重编号和在隔离库验证；本文件不是 Flyway 迁移，不得直接在正式库执行

## 1. 迁移申请

本批申请为模型业务版本、物理副本绑定、协同上传/访问会话、经营并发和按版本 Viewer 增加共享数据底座。

main 集成门禁已完成编号裁决：

- V51：M3Y-4/F1。
- V52：小程序移动端基础。
- V53：小程序上传安全加固。
- V54：小程序 BIM 源对象版本。
- V55：M3Y-5A 对象主存与逻辑目录。
- V56：COLLAB-BIM-V1A `EXPAND`，只新增兼容结构。
- V57：COLLAB-BIM-V1A `BACKFILL`，只做证据完整数据回填与角色 reconcile。
- V58：COLLAB-BIM-V1A `CONSTRAINTS`，仅在 V56/V57 隔离验收通过后增加约束。

本文件仍只是 SQL 候选。V56-V58 的正式 Flyway 文件由 main 的 `MAIN_SHARED_INTEGRATOR` 生成和验证，协同分支不得自行创建或改号。

建议拆成三个递增迁移：

1. `MIGRATION-A-EXPAND`：新增表、可空列、组合唯一键和不会破坏旧代码的索引。
2. `MIGRATION-B-BACKFILL`：只对证据完整的数据登记 V1，并对既有系统角色做 reconcile。
3. `MIGRATION-C-CONSTRAINTS`：在预检和回填通过后增加组合外键、唯一约束和生成列门禁。

main 生成 V56 前必须把已合入的 miniapp V52–V54 DDL 与本候选逐列对比，尤其是 `collab_viewer_sessions`、`visualization_lightweight_jobs`、`StorageService` 相关状态；禁止重复增加同名列或用协同候选覆盖小程序能力。

## 2. 失败关闭原则

以下任一查询返回非零行，自动迁移必须停止并输出治理清单：

- 一个有效 `model_file_id` 被多个有效逻辑模型占用。
- 模型与文件、Viewer 任务与文件、工程节点与模型存在跨项目关系。
- 存量模型不能唯一证明其当前 active object 或 READY Viewer 来源。
- 同一文件有多个 active object version，或 active object 校验值与文件证据冲突。
- 既有 `current_revision_id`、`published_revision_id` 或 `source_revision_id` 指向其他文件/项目。
- 同一 revision 出现两个当前读取物理副本。

候选阶段不得：

- 自动合并两个逻辑模型；
- 根据文件名猜测版本链；
- 覆盖、重新上传或删除存量文件；
- 把对象存储迁移记录当员工上传版本；
- 对正式数据库执行查询或 DDL；
- 修改已存在的旧 Flyway 文件。

## 3. 只读预检 SQL 候选

这些查询只能由 main 在 fresh 库或正式结构受控快照库执行。

### 3.1 重复逻辑模型

```sql
SELECT
    project_id,
    model_file_id,
    COUNT(*) AS active_model_count,
    GROUP_CONCAT(id ORDER BY id) AS model_ids
FROM data_model_integrations
WHERE deleted = 0
GROUP BY project_id, model_file_id
HAVING COUNT(*) > 1;
```

### 3.2 模型与文件跨项目

```sql
SELECT
    m.id AS model_id,
    m.project_id AS model_project_id,
    f.id AS file_id,
    f.project_id AS file_project_id
FROM data_model_integrations m
JOIN data_file_resources f ON f.id = m.model_file_id
WHERE m.deleted = 0
  AND f.deleted = 0
  AND m.project_id <> f.project_id;
```

### 3.3 存量 active object 数量

```sql
SELECT
    f.id AS file_id,
    f.project_id,
    SUM(CASE WHEN ov.active = 1 AND ov.deleted = 0 THEN 1 ELSE 0 END) AS active_object_count
FROM data_file_resources f
LEFT JOIN data_file_object_versions ov ON ov.file_id = f.id
WHERE f.deleted = 0
GROUP BY f.id, f.project_id
HAVING active_object_count > 1;
```

没有 active object 的 NAS_ONLY 文件不是数据库脏数据，但不能自动回填业务 revision，必须保留为 legacy 兼容读取或待后续对象化。

### 3.4 active object 校验值冲突

```sql
SELECT
    f.id AS file_id,
    f.project_id,
    f.checksum AS file_checksum,
    ov.id AS object_version_id,
    ov.checksum AS object_checksum,
    so.checksum AS storage_object_checksum
FROM data_file_resources f
JOIN data_file_object_versions ov
  ON ov.file_id = f.id
 AND ov.active = 1
 AND ov.deleted = 0
JOIN data_storage_objects so
  ON so.id = ov.storage_object_id
 AND so.deleted = 0
WHERE f.deleted = 0
  AND (
      (f.checksum IS NOT NULL AND ov.checksum IS NOT NULL AND f.checksum <> ov.checksum)
      OR (ov.checksum IS NOT NULL AND so.checksum IS NOT NULL AND ov.checksum <> so.checksum)
  );
```

### 3.5 GLANDAR 任务跨项目或跨文件

```sql
SELECT
    j.id AS job_id,
    j.project_id AS job_project_id,
    j.file_id,
    f.project_id AS file_project_id,
    j.integration_id,
    m.project_id AS model_project_id,
    m.model_file_id
FROM visualization_lightweight_jobs j
JOIN data_file_resources f ON f.id = j.file_id
LEFT JOIN data_model_integrations m ON m.id = j.integration_id
WHERE j.deleted = 0
  AND (
      j.project_id <> f.project_id
      OR (m.id IS NOT NULL AND j.project_id <> m.project_id)
      OR (m.id IS NOT NULL AND j.file_id <> m.model_file_id)
  );
```

### 3.6 READY 模型 V1 证明候选

```sql
SELECT
    m.id AS model_id,
    m.project_id,
    m.model_file_id AS file_id,
    COUNT(DISTINCT ov.id) AS active_object_count,
    COUNT(DISTINCT CASE WHEN j.status = 'READY' AND j.viewer_available = 1 THEN j.id END) AS ready_job_count
FROM data_model_integrations m
JOIN data_file_object_versions ov
  ON ov.file_id = m.model_file_id
 AND ov.active = 1
 AND ov.deleted = 0
LEFT JOIN visualization_lightweight_jobs j
  ON j.integration_id = m.id
 AND j.file_id = m.model_file_id
 AND j.project_id = m.project_id
 AND j.deleted = 0
WHERE m.deleted = 0
GROUP BY m.id, m.project_id, m.model_file_id
HAVING active_object_count <> 1 OR ready_job_count <> 1;
```

返回的模型进入治理清单；不能自动登记为“完整可证明的 READY V1”。若一个模型存在多个 READY 历史任务，main 必须通过源对象/Station 证据确定唯一任务，不能简单取最大 ID。

### 3.7 工程节点跨项目

在新增 `section_node_id` 已被其他候选写入时执行：

```sql
SELECT
    m.id AS model_id,
    m.project_id AS model_project_id,
    m.section_node_id,
    n.project_id AS node_project_id
FROM data_model_integrations m
JOIN masterdata_section_nodes n ON n.id = m.section_node_id
WHERE m.section_node_id IS NOT NULL
  AND m.deleted = 0
  AND m.project_id <> n.project_id;
```

### 3.8 既有协同系统角色清单

```sql
SELECT
    s.project_id,
    r.id AS role_id,
    r.code,
    r.role_type,
    r.status,
    COUNT(rp.id) AS permission_count
FROM collab_project_spaces s
LEFT JOIN collab_roles r
  ON r.project_id = s.project_id
 AND r.role_type = 'SYSTEM'
LEFT JOIN collab_role_permissions rp
  ON rp.project_id = r.project_id
 AND rp.role_id = r.id
GROUP BY s.project_id, r.id, r.code, r.role_type, r.status
ORDER BY s.project_id, r.code;
```

### 3.9 工作区会话主体一致性

```sql
SELECT
    s.id AS workspace_session_id,
    s.project_id AS session_project_id,
    s.member_id AS session_member_id,
    s.user_id AS session_user_id,
    s.member_auth_version AS session_auth_version,
    s.status AS session_status,
    m.project_id AS member_project_id,
    m.user_id AS member_user_id,
    m.auth_version AS current_member_auth_version,
    m.status AS member_status
FROM collab_workspace_sessions s
LEFT JOIN collab_project_members m
  ON m.project_id = s.project_id
 AND m.id = s.member_id
 AND m.user_id = s.user_id
WHERE m.id IS NULL
   OR (
       s.status = 'ACTIVE'
       AND (m.status <> 'ACTIVE' OR s.member_auth_version <> m.auth_version)
   );
```

返回的 ACTIVE 会话必须先撤销；历史已撤销会话可保留签发时的旧 `member_auth_version`，不能用指向当前可变 `auth_version` 的外键破坏历史。

## 4. MIGRATION-A-EXPAND DDL 候选

以下 SQL 表达目标结构。main 必须根据最终主线 `information_schema` 生成不会重复加列/索引的正式 Flyway；本块不能原样复制到正式迁移。

### 4.1 组合键前置

```sql
ALTER TABLE data_file_resources
    ADD UNIQUE KEY uk_data_file_project_id (project_id, id);

ALTER TABLE masterdata_section_nodes
    ADD UNIQUE KEY uk_section_project_id (project_id, id);

ALTER TABLE data_model_integrations
    ADD UNIQUE KEY uk_data_model_project_id (project_id, id);

ALTER TABLE data_file_object_versions
    ADD UNIQUE KEY uk_file_object_file_id (file_id, id);

ALTER TABLE collab_workspace_sessions
    ADD UNIQUE KEY uk_collab_workspace_project_id (project_id, id),
    ADD UNIQUE KEY uk_collab_workspace_principal (
        project_id, id, member_id, user_id, member_auth_version
    );

ALTER TABLE collab_project_members
    ADD UNIQUE KEY uk_collab_member_principal (project_id, id, user_id);
```

`collab_workspace_sessions.member_auth_version` 是签发时快照。workspace 到 member 的外键只绑定稳定的 `project + member + user`；上传/访问会话再通过完整 workspace 组合键绑定同一份 `member_auth_version` 快照。这样既防止同项目 A 会话与 B 成员拼接，也不会在成员权限版本递增时破坏已撤销的历史会话。

### 4.2 业务版本账本

```sql
CREATE TABLE data_file_revisions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    revision_no INT NOT NULL,
    version_label VARCHAR(32) NOT NULL,
    supersedes_revision_id BIGINT NULL,
    source_upload_session_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    original_name VARCHAR(255) NOT NULL,
    mime_type VARCHAR(128) NULL,
    size_bytes BIGINT NOT NULL,
    checksum VARCHAR(128) NOT NULL,
    remark VARCHAR(1000) NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PROCESSING',
    failure_code VARCHAR(64) NULL,
    failure_message VARCHAR(1000) NULL,
    uploaded_by BIGINT NULL,
    uploaded_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    processed_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_file_revision_no (project_id, file_id, revision_no),
    UNIQUE KEY uk_file_revision_source_session (source_upload_session_id),
    UNIQUE KEY uk_file_revision_project_id (project_id, id),
    UNIQUE KEY uk_file_revision_project_file_id (project_id, file_id, id),
    KEY idx_file_revision_status (project_id, status, uploaded_at),
    CONSTRAINT fk_file_revision_project_file
        FOREIGN KEY (project_id, file_id) REFERENCES data_file_resources (project_id, id),
    CONSTRAINT fk_file_revision_uploader
        FOREIGN KEY (uploaded_by) REFERENCES core_users (id),
    CONSTRAINT chk_file_revision_no CHECK (revision_no > 0),
    CONSTRAINT chk_file_revision_status CHECK (status IN ('PROCESSING', 'READY', 'FAILED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
```

`supersedes_revision_id` 的同项目、同文件组合外键放到 MIGRATION-C，避免建表时自引用和存量回填互相阻塞。

### 4.3 追加式版本说明

```sql
CREATE TABLE data_file_revision_notes (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    revision_id BIGINT NOT NULL,
    note_text VARCHAR(2000) NOT NULL,
    created_by BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_revision_note_revision_time (project_id, revision_id, created_at),
    CONSTRAINT fk_revision_note_revision
        FOREIGN KEY (project_id, revision_id) REFERENCES data_file_revisions (project_id, id),
    CONSTRAINT fk_revision_note_creator FOREIGN KEY (created_by) REFERENCES core_users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
```

### 4.4 revision 与物理副本

```sql
CREATE TABLE data_file_revision_objects (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    revision_id BIGINT NOT NULL,
    object_version_id BIGINT NOT NULL,
    binding_type VARCHAR(32) NOT NULL DEFAULT 'UPLOAD_SOURCE',
    current_read TINYINT NOT NULL DEFAULT 0,
    bound_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    retired_at TIMESTAMP NULL,
    current_revision_slot BIGINT
        GENERATED ALWAYS AS (
            CASE WHEN current_read = 1 AND retired_at IS NULL THEN revision_id ELSE NULL END
        ) STORED,
    created_by BIGINT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_revision_object_version (object_version_id),
    UNIQUE KEY uk_revision_current_read (current_revision_slot),
    KEY idx_revision_object_revision (project_id, file_id, revision_id, current_read),
    CONSTRAINT fk_revision_object_revision
        FOREIGN KEY (project_id, file_id, revision_id)
        REFERENCES data_file_revisions (project_id, file_id, id),
    CONSTRAINT fk_revision_object_version
        FOREIGN KEY (file_id, object_version_id) REFERENCES data_file_object_versions (file_id, id),
    CONSTRAINT fk_revision_object_creator FOREIGN KEY (created_by) REFERENCES core_users (id),
    CONSTRAINT chk_revision_object_current CHECK (current_read IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
```

`file_id` 是为了用组合外键证明“物理 object 属于该 revision 的逻辑文件”而保存的完整性字段，不是第二份文件事实来源。

### 4.5 现有文件和模型扩展

```sql
ALTER TABLE data_file_resources
    ADD COLUMN current_revision_id BIGINT NULL AFTER version_no;

ALTER TABLE data_model_integrations
    ADD COLUMN section_node_id BIGINT NULL AFTER model_file_id,
    ADD COLUMN published_revision_id BIGINT NULL AFTER section_node_id,
    ADD COLUMN archived_at TIMESTAMP NULL AFTER published_revision_id,
    ADD COLUMN archived_by BIGINT NULL AFTER archived_at;

ALTER TABLE core_project_business_profiles
    ADD COLUMN row_version BIGINT NOT NULL DEFAULT 0 AFTER business_remark;
```

### 4.6 协同上传会话

```sql
CREATE TABLE collab_model_upload_sessions (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    project_id BIGINT NOT NULL,
    model_id BIGINT NULL,
    member_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    member_auth_version BIGINT NOT NULL,
    workspace_session_id BIGINT NOT NULL,
    idempotency_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    model_name VARCHAR(255) NULL,
    section_node_id BIGINT NULL,
    remark VARCHAR(1000) NULL,
    declared_name VARCHAR(255) NOT NULL,
    declared_content_type VARCHAR(128) NOT NULL,
    declared_size_bytes BIGINT NOT NULL,
    client_checksum VARCHAR(128) NULL,
    upload_ticket_hash CHAR(43) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    upload_ticket_expires_at TIMESTAMP NOT NULL,
    staging_object_id BIGINT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PREPARED',
    expires_at TIMESTAMP NOT NULL,
    uploaded_at TIMESTAMP NULL,
    finalized_at TIMESTAMP NULL,
    aborted_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_collab_upload_idempotency (project_id, member_id, idempotency_key),
    UNIQUE KEY uk_collab_upload_ticket_hash (upload_ticket_hash),
    UNIQUE KEY uk_collab_upload_staging_object (staging_object_id),
    KEY idx_collab_upload_expiry (status, expires_at),
    CONSTRAINT fk_collab_upload_workspace
        FOREIGN KEY (
            project_id, workspace_session_id, member_id, user_id, member_auth_version
        ) REFERENCES collab_workspace_sessions (
            project_id, id, member_id, user_id, member_auth_version
        ),
    CONSTRAINT fk_collab_upload_model
        FOREIGN KEY (project_id, model_id) REFERENCES data_model_integrations (project_id, id),
    CONSTRAINT fk_collab_upload_section
        FOREIGN KEY (project_id, section_node_id) REFERENCES masterdata_section_nodes (project_id, id),
    CONSTRAINT fk_collab_upload_staging_object
        FOREIGN KEY (staging_object_id) REFERENCES data_storage_objects (id),
    CONSTRAINT chk_collab_upload_size CHECK (declared_size_bytes > 0),
    CONSTRAINT chk_collab_upload_status
        CHECK (status IN ('PREPARED', 'UPLOADED', 'FINALIZED', 'ABORTED', 'EXPIRED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
```

新模型 prepare 时 `model_id` 必须为 NULL，既有模型上传新版本时必须非 NULL；该业务条件由服务层和集成测试保护。

### 4.7 协同资产访问会话

```sql
CREATE TABLE collab_asset_access_sessions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    handle_hash CHAR(43) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    workspace_session_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    member_id BIGINT NOT NULL,
    member_auth_version BIGINT NOT NULL,
    action_code VARCHAR(32) NOT NULL,
    revision_id BIGINT NULL,
    revision_checksum VARCHAR(128) NULL,
    legacy_file_id BIGINT NULL,
    legacy_object_version_id BIGINT NULL,
    legacy_checksum VARCHAR(128) NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    expires_at TIMESTAMP NOT NULL,
    revoked_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_collab_asset_handle_hash (handle_hash),
    KEY idx_collab_asset_member (project_id, member_id, member_auth_version, status),
    KEY idx_collab_asset_expiry (status, expires_at),
    CONSTRAINT fk_collab_asset_workspace
        FOREIGN KEY (
            project_id, workspace_session_id, member_id, user_id, member_auth_version
        ) REFERENCES collab_workspace_sessions (
            project_id, id, member_id, user_id, member_auth_version
        ),
    CONSTRAINT fk_collab_asset_revision
        FOREIGN KEY (project_id, revision_id) REFERENCES data_file_revisions (project_id, id),
    CONSTRAINT fk_collab_asset_legacy_file
        FOREIGN KEY (project_id, legacy_file_id) REFERENCES data_file_resources (project_id, id),
    CONSTRAINT fk_collab_asset_legacy_object
        FOREIGN KEY (legacy_file_id, legacy_object_version_id)
        REFERENCES data_file_object_versions (file_id, id),
    CONSTRAINT chk_collab_asset_action CHECK (action_code IN ('PREVIEW', 'DOWNLOAD')),
    CONSTRAINT chk_collab_asset_status CHECK (status IN ('ACTIVE', 'REVOKED')),
    CONSTRAINT chk_collab_asset_target CHECK (
        (
            revision_id IS NOT NULL
            AND revision_checksum IS NOT NULL
            AND legacy_file_id IS NULL
            AND legacy_object_version_id IS NULL
            AND legacy_checksum IS NULL
        )
        OR
        (
            revision_id IS NULL
            AND revision_checksum IS NULL
            AND legacy_file_id IS NOT NULL
            AND legacy_object_version_id IS NOT NULL
            AND legacy_checksum IS NOT NULL
        )
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
```

### 4.8 Viewer source revision 扩展

miniapp V54 已在途修改 Viewer 相关结构。main 必须先逐列对比，确认缺失后再选择性加入：

```sql
ALTER TABLE visualization_lightweight_jobs
    ADD COLUMN source_revision_id BIGINT NULL AFTER file_id,
    ADD KEY idx_vlj_source_revision (source_revision_id),
    ADD UNIQUE KEY uk_vlj_project_job_revision (project_id, id, source_revision_id);

ALTER TABLE visualization_conversion_jobs
    ADD COLUMN source_revision_id BIGINT NULL AFTER source_object_version_id,
    ADD KEY idx_conversion_source_revision (source_revision_id);

ALTER TABLE collab_viewer_sessions
    ADD COLUMN revision_id BIGINT NULL AFTER job_id,
    ADD COLUMN revision_checksum VARCHAR(128) NULL AFTER revision_id;
```

存量任务允许 `source_revision_id` 为 NULL 并走 legacy 安全兼容；所有新任务由服务层强制非 NULL。本批不能在未知存量关系上直接改成 NOT NULL。

## 5. MIGRATION-B-BACKFILL 候选

### 5.1 仅对证据完整对象登记 V1

下面示例只覆盖“一个 active object 且 checksum 一致”的普通文件。逻辑模型必须另外结合唯一可证明的 READY Viewer 任务和源对象证据回填；本 SQL 显式排除所有有效 `data_model_integrations` 引用的文件，防止把无法证明的存量模型伪造成 READY V1。main 应使用单独的临时表/治理流程处理模型，不能只靠本示例。

```sql
INSERT INTO data_file_revisions (
    project_id,
    file_id,
    revision_no,
    version_label,
    supersedes_revision_id,
    source_upload_session_id,
    original_name,
    mime_type,
    size_bytes,
    checksum,
    remark,
    status,
    uploaded_by,
    uploaded_at,
    processed_at
)
SELECT
    f.project_id,
    f.id,
    1,
    'V1',
    NULL,
    CONCAT('LEGACY:PROVEN-V1:', f.id),
    f.original_name,
    f.mime_type,
    COALESCE(ov.size_bytes, f.size_bytes),
    COALESCE(ov.checksum, f.checksum),
    '存量可证明对象接入',
    'READY',
    f.created_by,
    f.created_at,
    COALESCE(f.processed_at, f.updated_at)
FROM data_file_resources f
JOIN data_file_object_versions ov
  ON ov.file_id = f.id
 AND ov.active = 1
 AND ov.deleted = 0
WHERE f.deleted = 0
  AND COALESCE(ov.checksum, f.checksum) IS NOT NULL
  AND NOT EXISTS (
      SELECT 1
      FROM data_model_integrations m
      WHERE m.project_id = f.project_id
        AND m.model_file_id = f.id
        AND m.deleted = 0
  )
  AND NOT EXISTS (
      SELECT 1 FROM data_file_revisions r WHERE r.file_id = f.id
  )
  AND 1 = (
      SELECT COUNT(*)
      FROM data_file_object_versions x
      WHERE x.file_id = f.id AND x.active = 1 AND x.deleted = 0
  );
```

### 5.2 绑定 V1 到原物理对象

```sql
INSERT INTO data_file_revision_objects (
    project_id,
    file_id,
    revision_id,
    object_version_id,
    binding_type,
    current_read,
    created_by
)
SELECT
    r.project_id,
    r.file_id,
    r.id,
    ov.id,
    'LEGACY_PROVEN',
    1,
    r.uploaded_by
FROM data_file_revisions r
JOIN data_file_object_versions ov
  ON ov.file_id = r.file_id
 AND ov.active = 1
 AND ov.deleted = 0
WHERE r.revision_no = 1
  AND r.source_upload_session_id LIKE 'LEGACY:PROVEN-V1:%'
  AND NOT EXISTS (
      SELECT 1 FROM data_file_revision_objects ro WHERE ro.revision_id = r.id
  );
```

### 5.3 设置当前版本

```sql
UPDATE data_file_resources f
JOIN data_file_revisions r
  ON r.project_id = f.project_id
 AND r.file_id = f.id
 AND r.revision_no = 1
 AND r.status = 'READY'
SET f.current_revision_id = r.id
WHERE f.current_revision_id IS NULL;
```

### 5.4 系统角色 reconcile 候选

系统角色的 `code` 由 `DefaultProjectRoleCatalog` 冻结。正式 SQL 必须从 `collab_roles` 按项目和系统角色查 ID，不能写死 role ID。

项目员工 `PARTICIPANT`：

```sql
DELETE rp
FROM collab_role_permissions rp
JOIN collab_roles r
  ON r.project_id = rp.project_id
 AND r.id = rp.role_id
WHERE r.role_type = 'SYSTEM'
  AND r.code = 'PARTICIPANT'
  AND rp.module_code IN ('FILE', 'BIM')
  AND NOT (
      (rp.module_code = 'FILE' AND rp.action_code IN ('VIEW', 'PREVIEW', 'DOWNLOAD'))
      OR (
          rp.module_code = 'BIM'
          AND rp.action_code IN ('VIEW', 'CREATE', 'DOWNLOAD', 'UPLOAD_VERSION')
      )
  );

UPDATE collab_role_permissions rp
JOIN collab_roles r
  ON r.project_id = rp.project_id
 AND r.id = rp.role_id
SET rp.data_scope = 'PROJECT'
WHERE r.role_type = 'SYSTEM'
  AND r.code = 'PARTICIPANT'
  AND (
      (rp.module_code = 'FILE' AND rp.action_code IN ('VIEW', 'PREVIEW', 'DOWNLOAD'))
      OR (
          rp.module_code = 'BIM'
          AND rp.action_code IN ('VIEW', 'CREATE', 'DOWNLOAD', 'UPLOAD_VERSION')
      )
  );

INSERT INTO collab_role_permissions (
    project_id, role_id, module_code, action_code, data_scope, created_by
)
SELECT r.project_id, r.id, x.module_code, x.action_code, 'PROJECT', r.created_by
FROM collab_roles r
CROSS JOIN (
    SELECT 'FILE' AS module_code, 'VIEW' AS action_code
    UNION ALL SELECT 'FILE', 'PREVIEW'
    UNION ALL SELECT 'FILE', 'DOWNLOAD'
    UNION ALL SELECT 'BIM', 'VIEW'
    UNION ALL SELECT 'BIM', 'CREATE'
    UNION ALL SELECT 'BIM', 'DOWNLOAD'
    UNION ALL SELECT 'BIM', 'UPLOAD_VERSION'
) x
WHERE r.role_type = 'SYSTEM'
  AND r.code = 'PARTICIPANT'
  AND NOT EXISTS (
      SELECT 1
      FROM collab_role_permissions rp
      WHERE rp.project_id = r.project_id
        AND rp.role_id = r.id
        AND rp.module_code = x.module_code
        AND rp.action_code = x.action_code
  );
```

上面的删除只收敛 `PARTICIPANT` 在 `FILE`、`BIM` 两个模块中的旧权限，避免历史项目仍残留
`CREATE/EDIT/SUBMIT/COMMENT` 等超出 V1A 白名单的动作；其他协同模块权限不受影响。正式迁移验收时，
新建项目和历史项目的这两个模块必须得到完全相同的七项权限集合。

项目负责人 `PROJECT_OWNER`：

```sql
INSERT INTO collab_role_permissions (
    project_id, role_id, module_code, action_code, data_scope, created_by
)
SELECT r.project_id, r.id, x.module_code, x.action_code, 'PROJECT', r.created_by
FROM collab_roles r
CROSS JOIN (
    SELECT 'FILE' AS module_code, 'PREVIEW' AS action_code
    UNION ALL SELECT 'BIM', 'UPLOAD_VERSION'
    UNION ALL SELECT 'BUSINESS', 'VIEW'
    UNION ALL SELECT 'BUSINESS', 'EDIT'
    UNION ALL SELECT 'BIM', 'MOVE_NODE'
    UNION ALL SELECT 'BIM', 'ARCHIVE'
    UNION ALL SELECT 'BIM', 'RESTORE'
) x
WHERE r.role_type = 'SYSTEM'
  AND r.code = 'PROJECT_OWNER'
  AND NOT EXISTS (
      SELECT 1
      FROM collab_role_permissions rp
      WHERE rp.project_id = r.project_id
        AND rp.role_id = r.id
        AND rp.module_code = x.module_code
        AND rp.action_code = x.action_code
  );
```

外部参与者本批默认无资产访问：

```sql
DELETE rp
FROM collab_role_permissions rp
JOIN collab_roles r
  ON r.project_id = rp.project_id
 AND r.id = rp.role_id
WHERE r.role_type = 'SYSTEM'
  AND r.code = 'EXTERNAL_PARTICIPANT'
  AND rp.module_code IN ('FILE', 'BIM');
```

删除权限前 main 必须确认没有已上线的显式外部资产分享账本；当前规格裁决是本批不存在该账本，因此默认拒绝。

## 6. MIGRATION-C-CONSTRAINTS 候选

只有预检为零、保守回填完成且 main 已解决 miniapp 重复列后才执行。

```sql
ALTER TABLE data_model_integrations
    ADD UNIQUE KEY uk_data_model_active_file (project_id, model_file_id, delete_token),
    ADD CONSTRAINT fk_data_model_project_file
        FOREIGN KEY (project_id, model_file_id) REFERENCES data_file_resources (project_id, id),
    ADD CONSTRAINT fk_data_model_project_section
        FOREIGN KEY (project_id, section_node_id) REFERENCES masterdata_section_nodes (project_id, id),
    ADD CONSTRAINT fk_data_model_published_revision
        FOREIGN KEY (project_id, model_file_id, published_revision_id)
        REFERENCES data_file_revisions (project_id, file_id, id),
    ADD CONSTRAINT fk_data_model_archiver FOREIGN KEY (archived_by) REFERENCES core_users (id);

ALTER TABLE data_file_revisions
    ADD CONSTRAINT fk_file_revision_supersedes
        FOREIGN KEY (project_id, file_id, supersedes_revision_id)
        REFERENCES data_file_revisions (project_id, file_id, id);

ALTER TABLE data_file_resources
    ADD CONSTRAINT fk_data_file_current_revision
        FOREIGN KEY (project_id, id, current_revision_id)
        REFERENCES data_file_revisions (project_id, file_id, id);

ALTER TABLE visualization_lightweight_jobs
    ADD CONSTRAINT fk_vlj_source_revision
        FOREIGN KEY (project_id, file_id, source_revision_id)
        REFERENCES data_file_revisions (project_id, file_id, id);

ALTER TABLE visualization_conversion_jobs
    ADD CONSTRAINT fk_conversion_source_revision
        FOREIGN KEY (project_id, file_id, source_revision_id)
        REFERENCES data_file_revisions (project_id, file_id, id);

ALTER TABLE collab_viewer_sessions
    ADD CONSTRAINT fk_collab_viewer_job_revision
        FOREIGN KEY (project_id, job_id, revision_id)
        REFERENCES visualization_lightweight_jobs (project_id, id, source_revision_id);

ALTER TABLE collab_workspace_sessions
    ADD CONSTRAINT fk_collab_workspace_principal
        FOREIGN KEY (project_id, member_id, user_id)
        REFERENCES collab_project_members (project_id, id, user_id);
```

`supersedes_revision_id` 必须指向更低 `revision_no`、`current_revision_id` 必须是 READY、上传 session 的 `member_auth_version` 必须与当前成员一致，这三项不能完全靠普通外键表达，必须由原子服务和真实 MySQL 并发测试保护。

## 7. main 验收要求

main 生成正式迁移文件前必须提供：

- 当前统一 main 冻结提交 SHA。
- miniapp V52–V54 已合入且编号保持不变的验证证据。
- M3Y-5A 使用 V55、COLLAB-BIM-V1A 使用 V56-V58 的编号门禁。
- 本批共享文件 owner 清单。
- 本候选与最终主线 `information_schema` 的差异报告。

候选迁移验证必须同时包括：

1. fresh 空库全量 Flyway。
2. 正式结构受控快照库 preflight、migrate、validate。
3. 重复模型和跨项目脏数据的负向夹具必须使迁移失败关闭。
4. V1 回填只覆盖证据完整数据，治理清单数量可解释。
5. 角色 reconcile 对新空间和旧空间结果一致。
6. 相同 finalize 并发幂等、两个上传者不产生重复 V2。
7. V3 READY 后 V2 不回退 current。
8. 存储副本迁移只切换 revision-object，不新增业务 revision，checksum 不一致时保留旧副本。
9. Viewer、下载和 legacy object 票据不漂移且撤权即时失效。
10. 经营相同 `row_version` 仅一方更新成功，另一方 409 返回最新数据。
11. 项目管理平台与协同共享能力双端回归。
12. 正式 `8080`、正式数据库、正式静态目录和 Nginx 前后指纹一致。

最终报告固定写：`formalRelease: NOT_STARTED`、`先报告，不直接发布`。
