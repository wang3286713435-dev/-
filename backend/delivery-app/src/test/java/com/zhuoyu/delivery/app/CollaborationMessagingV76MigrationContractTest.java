package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class CollaborationMessagingV76MigrationContractTest {

    private static final Path MIGRATION = Path.of(
        "src/main/resources/db/migration/V76__collaboration_messaging_ledger.sql"
    );

    @Test
    void migrationCreatesProjectScopedMessagingLedgerAndOnlyGrantsChatCapabilities() throws Exception {
        assertThat(MIGRATION).exists();
        String sql = Files.readString(MIGRATION);

        assertThat(sql)
            .contains("CREATE TABLE collab_conversations")
            .contains("CREATE TABLE collab_conversation_participants")
            .contains("CREATE TABLE collab_messages")
            .contains("CREATE TABLE collab_message_mentions")
            .contains("CREATE TABLE collab_conversation_read_positions")
            .contains("LOWER(HEX(RANDOM_BYTES(16)))")
            .doesNotContain("REPLACE(UUID()")
            .contains("messaging_episode")
            .contains("messaging_episode_started_at")
            .contains("messaging_episode_auth_version")
            .contains("messaging_episode_auth_version = auth_version")
            .doesNotContain("CREATE TRIGGER")
            .contains("request_digest")
            .contains("sender_episode BIGINT NOT NULL")
            .contains("last_message_at TIMESTAMP(6) NULL")
            .contains("conversation_id, sender_member_id, sender_episode, client_message_key")
            .contains("project_id, sender_member_id, created_at, id")
            .contains("member_episode")
            .contains("joined_sequence")
            .contains("fk_collab_mention_message_conversation")
            .contains("INSERT INTO collab_conversations")
            .contains("conversation_type = 'PROJECT_DISCUSSION'")
            .contains("uk_collab_discussion_project")
            .contains("uk_collab_direct_member_pair")
            .contains("uk_collab_message_sequence")
            .contains("uk_collab_message_idempotency")
            .doesNotContain("idx_collab_message_conversation_sequence")
            .contains("idx_collab_mention_member_message")
            .contains("CHAT:VIEW:PROJECT")
            .contains("CHAT:SEND:PROJECT")
            .contains("CHAT:MENTION:PROJECT")
            .contains("role.template_status = 'ACTIVE'")
            .contains("role.deleted = 0")
            .doesNotContain("TEAM:MANAGE:PROJECT")
            .doesNotContain("COLLAB_AUDIT:VIEW:PROJECT");
    }
}
