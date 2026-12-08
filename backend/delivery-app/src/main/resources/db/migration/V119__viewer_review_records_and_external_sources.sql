-- Viewer review only: new tables, no legacy/project/model/READY mutations.
-- Four authorized external native sources are imported separately by a trusted server-side transaction.
-- Their opaque source IDs do not assert a formal file revision or Worker publication.
CREATE TABLE collab_viewer_review_sources (
    project_id BIGINT NOT NULL,
    source_key VARCHAR(64) NOT NULL,
    model_id VARCHAR(512) NOT NULL,
    revision_id VARCHAR(512) NOT NULL,
    fragment_sha256 VARCHAR(64) NOT NULL,
    placement_json TEXT NOT NULL,
    geometry_scale DOUBLE NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    source_origin VARCHAR(32) NOT NULL,
    original_ifc_sha256 VARCHAR(64) NOT NULL,
    manifest_sha256 VARCHAR(64) NOT NULL,
    admission_evidence_sha256 VARCHAR(64) NOT NULL,
    admitted_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_review_source_project FOREIGN KEY(project_id) REFERENCES core_projects(id),
    CONSTRAINT ck_review_source_origin CHECK(source_origin='EXTERNAL_NATIVE_PREVIEW'),
    PRIMARY KEY (project_id, source_key)
);

CREATE TABLE collab_viewer_review_records (
    id VARCHAR(36) PRIMARY KEY,
    project_id BIGINT NOT NULL,
    kind VARCHAR(16) NOT NULL,
    name VARCHAR(256) NOT NULL,
    binding_digest VARCHAR(64) NOT NULL,
    binding_json MEDIUMTEXT NOT NULL,
    payload_json LONGTEXT NOT NULL,
    version BIGINT NOT NULL,
    created_by BIGINT NOT NULL,
    updated_by BIGINT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    deleted_at TIMESTAMP(6) NULL,
    image_object_id BIGINT NULL,
    image_sha256 VARCHAR(64) NULL,
    CONSTRAINT fk_viewer_review_image FOREIGN KEY (image_object_id) REFERENCES data_storage_objects(id)
);
CREATE INDEX idx_viewer_review_binding ON collab_viewer_review_records(project_id, binding_digest, updated_at);

CREATE TABLE collab_viewer_review_operations (
    project_id BIGINT NOT NULL,
    member_id BIGINT NOT NULL,
    operation_key VARCHAR(100) NOT NULL,
    request_digest VARCHAR(64) NOT NULL,
    response_json LONGTEXT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY(project_id, member_id, operation_key)
);

CREATE TABLE collab_viewer_review_audit (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT NOT NULL,
    record_id VARCHAR(36) NOT NULL,
    actor_user_id BIGINT NOT NULL,
    actor_member_id BIGINT NOT NULL,
    actor_auth_version BIGINT NOT NULL,
    action_code VARCHAR(32) NOT NULL,
    record_version BIGINT NOT NULL,
    happened_at TIMESTAMP(6) NOT NULL
);

CREATE TABLE collab_viewer_review_binding_sources (
    project_id BIGINT NOT NULL,
    binding_digest VARCHAR(64) NOT NULL,
    source_key VARCHAR(64) NOT NULL,
    PRIMARY KEY (project_id, binding_digest, source_key)
);
