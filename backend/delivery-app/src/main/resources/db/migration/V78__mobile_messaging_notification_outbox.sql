-- Mobile messaging notification preferences and transactional outbox.
-- The outbox stores only opaque ledger references and delivery metadata.

ALTER TABLE collab_provider_identity_bindings
    ADD COLUMN subject_ciphertext VARBINARY(1024) NULL AFTER subject_hash,
    ADD COLUMN subject_cipher_version SMALLINT UNSIGNED NULL AFTER subject_ciphertext,
    ADD CONSTRAINT chk_collab_identity_subject_cipher CHECK (
        (subject_ciphertext IS NULL AND subject_cipher_version IS NULL)
        OR (subject_ciphertext IS NOT NULL AND subject_cipher_version IS NOT NULL)
    );

CREATE TABLE collab_mobile_notification_preferences (
    user_id BIGINT PRIMARY KEY,
    enabled TINYINT(1) NOT NULL DEFAULT 0,
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
        ON UPDATE CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_collab_mobile_notification_preference_user
        FOREIGN KEY (user_id) REFERENCES core_users (id),
    CONSTRAINT chk_collab_mobile_notification_preference_enabled
        CHECK (enabled IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE collab_message_notification_outbox (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    public_id VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    project_id BIGINT NOT NULL,
    conversation_id BIGINT NOT NULL,
    recipient_member_id BIGINT NOT NULL,
    recipient_episode BIGINT NOT NULL,
    notification_type VARCHAR(32) NOT NULL,
    active_merge_key VARCHAR(160) CHARACTER SET ascii COLLATE ascii_bin NULL,
    message_count INT NOT NULL DEFAULT 1,
    latest_message_id BIGINT NOT NULL,
    priority INT NOT NULL,
    status VARCHAR(24) NOT NULL DEFAULT 'PENDING',
    available_at TIMESTAMP(6) NOT NULL,
    merge_until TIMESTAMP(6) NULL,
    lease_owner VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
    lease_expires_at TIMESTAMP(6) NULL,
    attempt_count INT NOT NULL DEFAULT 0,
    last_error_code VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NULL,
    sent_at TIMESTAMP(6) NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
        ON UPDATE CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_collab_notification_public_id (public_id),
    UNIQUE KEY uk_collab_notification_active_merge (active_merge_key),
    KEY idx_collab_notification_claim (
        status, available_at, priority, id
    ),
    KEY idx_collab_notification_recipient (
        project_id, recipient_member_id, recipient_episode, status
    ),
    CONSTRAINT fk_collab_notification_conversation
        FOREIGN KEY (project_id, conversation_id)
        REFERENCES collab_conversations (project_id, id),
    CONSTRAINT fk_collab_notification_recipient
        FOREIGN KEY (project_id, recipient_member_id)
        REFERENCES collab_project_members (project_id, id),
    CONSTRAINT fk_collab_notification_latest_message
        FOREIGN KEY (project_id, latest_message_id, conversation_id)
        REFERENCES collab_messages (project_id, id, conversation_id),
    CONSTRAINT chk_collab_notification_type
        CHECK (notification_type IN ('DIRECT_MESSAGE', 'MENTION')),
    CONSTRAINT chk_collab_notification_status
        CHECK (status IN (
            'PENDING', 'LEASED', 'SENT', 'CANCELLED', 'FAILED', 'UNAVAILABLE'
        )),
    CONSTRAINT chk_collab_notification_counts
        CHECK (recipient_episode > 0 AND message_count > 0 AND attempt_count >= 0),
    CONSTRAINT chk_collab_notification_merge_shape CHECK (
        (
            notification_type = 'DIRECT_MESSAGE'
            AND merge_until IS NOT NULL
            AND (
                (status = 'PENDING' AND active_merge_key IS NOT NULL)
                OR (status <> 'PENDING' AND active_merge_key IS NULL)
            )
        ) OR (
            notification_type = 'MENTION'
            AND active_merge_key IS NULL
            AND merge_until IS NULL
        )
    ),
    CONSTRAINT chk_collab_notification_lease_shape CHECK (
        (status = 'LEASED' AND lease_owner IS NOT NULL AND lease_expires_at IS NOT NULL)
        OR (status <> 'LEASED' AND lease_owner IS NULL AND lease_expires_at IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE collab_message_notification_sources (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    outbox_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    message_id BIGINT NOT NULL,
    recipient_member_id BIGINT NOT NULL,
    notification_type VARCHAR(32) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    UNIQUE KEY uk_collab_notification_source (
        project_id, message_id, recipient_member_id, notification_type
    ),
    KEY idx_collab_notification_source_outbox (outbox_id, id),
    CONSTRAINT fk_collab_notification_source_outbox
        FOREIGN KEY (outbox_id)
        REFERENCES collab_message_notification_outbox (id),
    CONSTRAINT fk_collab_notification_source_message
        FOREIGN KEY (project_id, message_id)
        REFERENCES collab_messages (project_id, id),
    CONSTRAINT fk_collab_notification_source_recipient
        FOREIGN KEY (project_id, recipient_member_id)
        REFERENCES collab_project_members (project_id, id),
    CONSTRAINT chk_collab_notification_source_type
        CHECK (notification_type IN ('DIRECT_MESSAGE', 'MENTION'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
