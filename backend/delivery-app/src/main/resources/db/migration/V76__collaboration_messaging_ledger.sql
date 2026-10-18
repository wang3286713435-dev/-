-- Gate B: provider-neutral, project-scoped collaboration messaging ledger.
-- Existing member rows receive opaque public handles. The column intentionally
-- remains nullable so the previous JAR can still create a member during rollback;
-- the Gate B application assigns a handle before exposing that member.

ALTER TABLE collab_project_members
    ADD COLUMN public_id VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER id,
    ADD COLUMN messaging_episode BIGINT NOT NULL DEFAULT 1 AFTER auth_version,
    ADD COLUMN messaging_episode_started_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
        AFTER messaging_episode,
    ADD COLUMN messaging_episode_auth_version BIGINT NOT NULL DEFAULT 1
        AFTER messaging_episode_started_at,
    ADD UNIQUE KEY uk_collab_member_public_id (public_id);

UPDATE collab_project_members
SET public_id = COALESCE(public_id, CONCAT('mbr_', LOWER(HEX(RANDOM_BYTES(16))))),
    messaging_episode_auth_version = auth_version;

CREATE TABLE collab_conversations (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    public_id VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    project_id BIGINT NOT NULL,
    conversation_type VARCHAR(32) NOT NULL,
    discussion_marker TINYINT NULL,
    direct_member_low_id BIGINT NULL,
    direct_member_high_id BIGINT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    last_sequence BIGINT NOT NULL DEFAULT 0,
    last_message_at TIMESTAMP(6) NULL,
    created_by_member_id BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_collab_conversation_public_id (public_id),
    UNIQUE KEY uk_collab_conversation_project_id (project_id, id),
    UNIQUE KEY uk_collab_discussion_project (project_id, discussion_marker),
    UNIQUE KEY uk_collab_direct_member_pair (
        project_id, direct_member_low_id, direct_member_high_id
    ),
    KEY idx_collab_conversation_project_recent (
        project_id, status, last_message_at, id
    ),
    CONSTRAINT fk_collab_conversation_project
        FOREIGN KEY (project_id) REFERENCES core_projects (id),
    CONSTRAINT fk_collab_conversation_creator
        FOREIGN KEY (project_id, created_by_member_id)
        REFERENCES collab_project_members (project_id, id),
    CONSTRAINT fk_collab_conversation_direct_low
        FOREIGN KEY (project_id, direct_member_low_id)
        REFERENCES collab_project_members (project_id, id),
    CONSTRAINT fk_collab_conversation_direct_high
        FOREIGN KEY (project_id, direct_member_high_id)
        REFERENCES collab_project_members (project_id, id),
    CONSTRAINT chk_collab_conversation_type
        CHECK (conversation_type IN ('PROJECT_DISCUSSION', 'DIRECT')),
    CONSTRAINT chk_collab_conversation_status
        CHECK (status IN ('ACTIVE', 'DISABLED')),
    CONSTRAINT chk_collab_conversation_shape CHECK (
        (
            conversation_type = 'PROJECT_DISCUSSION'
            AND discussion_marker = 1
            AND direct_member_low_id IS NULL
            AND direct_member_high_id IS NULL
        ) OR (
            conversation_type = 'DIRECT'
            AND discussion_marker IS NULL
            AND direct_member_low_id IS NOT NULL
            AND direct_member_high_id IS NOT NULL
            AND direct_member_low_id < direct_member_high_id
        )
    ),
    CONSTRAINT chk_collab_conversation_sequence CHECK (last_sequence >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE collab_conversation_participants (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    conversation_id BIGINT NOT NULL,
    member_id BIGINT NOT NULL,
    member_episode BIGINT NOT NULL,
    joined_sequence BIGINT NOT NULL DEFAULT 0,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    joined_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    left_at TIMESTAMP NULL,
    UNIQUE KEY uk_collab_conversation_participant (
        project_id, conversation_id, member_id
    ),
    KEY idx_collab_participant_member_conversation (
        project_id, member_id, status, conversation_id
    ),
    CONSTRAINT fk_collab_participant_conversation
        FOREIGN KEY (project_id, conversation_id)
        REFERENCES collab_conversations (project_id, id),
    CONSTRAINT fk_collab_participant_member
        FOREIGN KEY (project_id, member_id)
        REFERENCES collab_project_members (project_id, id),
    CONSTRAINT chk_collab_participant_status CHECK (status IN ('ACTIVE', 'LEFT')),
    CONSTRAINT chk_collab_participant_episode CHECK (member_episode > 0),
    CONSTRAINT chk_collab_participant_sequence CHECK (joined_sequence >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE collab_messages (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    public_id VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    project_id BIGINT NOT NULL,
    conversation_id BIGINT NOT NULL,
    sender_member_id BIGINT NOT NULL,
    sender_episode BIGINT NOT NULL,
    client_message_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    message_type VARCHAR(32) NOT NULL DEFAULT 'TEXT',
    body_text TEXT NOT NULL,
    sequence BIGINT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_collab_message_public_id (public_id),
    UNIQUE KEY uk_collab_message_project_id (project_id, id),
    UNIQUE KEY uk_collab_message_project_conversation_id (
        project_id, id, conversation_id
    ),
    UNIQUE KEY uk_collab_message_sequence (conversation_id, sequence),
    UNIQUE KEY uk_collab_message_idempotency (
        conversation_id, sender_member_id, sender_episode, client_message_key
    ),
    KEY idx_collab_message_sender_rate (
        project_id, sender_member_id, created_at, id
    ),
    CONSTRAINT fk_collab_message_conversation
        FOREIGN KEY (project_id, conversation_id)
        REFERENCES collab_conversations (project_id, id),
    CONSTRAINT fk_collab_message_sender
        FOREIGN KEY (project_id, sender_member_id)
        REFERENCES collab_project_members (project_id, id),
    CONSTRAINT chk_collab_message_type CHECK (message_type = 'TEXT'),
    CONSTRAINT chk_collab_message_body
        CHECK (CHAR_LENGTH(body_text) BETWEEN 1 AND 4000),
    CONSTRAINT chk_collab_message_sequence CHECK (sequence > 0),
    CONSTRAINT chk_collab_message_sender_episode CHECK (sender_episode > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE collab_message_mentions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    message_id BIGINT NOT NULL,
    conversation_id BIGINT NOT NULL,
    mentioned_member_id BIGINT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_collab_message_mention (
        project_id, message_id, mentioned_member_id
    ),
    KEY idx_collab_mention_member_message (
        project_id, mentioned_member_id, message_id
    ),
    CONSTRAINT fk_collab_mention_message_conversation
        FOREIGN KEY (project_id, message_id, conversation_id)
        REFERENCES collab_messages (project_id, id, conversation_id),
    CONSTRAINT fk_collab_mention_member
        FOREIGN KEY (project_id, mentioned_member_id)
        REFERENCES collab_project_members (project_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE collab_conversation_read_positions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    project_id BIGINT NOT NULL,
    conversation_id BIGINT NOT NULL,
    member_id BIGINT NOT NULL,
    member_episode BIGINT NOT NULL,
    last_read_sequence BIGINT NOT NULL DEFAULT 0,
    read_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_collab_conversation_read_position (
        project_id, conversation_id, member_id
    ),
    KEY idx_collab_read_member_conversation (
        project_id, member_id, conversation_id, last_read_sequence
    ),
    CONSTRAINT fk_collab_read_conversation
        FOREIGN KEY (project_id, conversation_id)
        REFERENCES collab_conversations (project_id, id),
    CONSTRAINT fk_collab_read_member
        FOREIGN KEY (project_id, member_id)
        REFERENCES collab_project_members (project_id, id),
    CONSTRAINT chk_collab_read_sequence CHECK (last_read_sequence >= 0),
    CONSTRAINT chk_collab_read_episode CHECK (member_episode > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- Existing active collaboration spaces receive their unique project
-- discussion during migration. Read endpoints never create missing rows.
INSERT INTO collab_conversations (
    public_id,
    project_id,
    conversation_type,
    discussion_marker,
    status,
    created_by_member_id
)
SELECT CONCAT('cnv_', LOWER(HEX(RANDOM_BYTES(16)))),
       space.project_id,
       'PROJECT_DISCUSSION',
       1,
       'ACTIVE',
       MIN(member.id)
FROM collab_project_spaces space
JOIN core_projects project
  ON project.id = space.project_id
 AND project.deleted = 0
 AND project.status = 'ACTIVE'
JOIN collab_project_members member
  ON member.project_id = space.project_id
 AND member.member_type = 'INTERNAL'
 AND member.status = 'ACTIVE'
WHERE space.status = 'ACTIVE'
GROUP BY space.project_id;

-- Every active DataHub project-role template is an internal-employee role.
-- External collaboration accounts are not represented by these templates and
-- remain disabled for Gate B.
INSERT INTO core_role_permissions (
    role_id, permission_id, data_scope, deleted
)
SELECT role.id, permission.id, 'PROJECT', 0
FROM core_roles role
JOIN core_permissions permission
  ON permission.code IN (
      'CHAT:VIEW:PROJECT',
      'CHAT:SEND:PROJECT',
      'CHAT:MENTION:PROJECT'
  )
 AND permission.deleted = 0
WHERE role.template_status = 'ACTIVE'
  AND role.deleted = 0
ON DUPLICATE KEY UPDATE
    data_scope = VALUES(data_scope),
    deleted = 0;
