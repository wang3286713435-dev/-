package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.zhuoyu.delivery.collaboration.messaging.JdbcMessagingRepository;
import com.zhuoyu.delivery.collaboration.messaging.MessagingPublicIdGenerator;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class CollaborationMessagingV76MysqlIntegrationTest {

    private static final List<String> MESSAGING_TABLES = List.of(
        "collab_conversations",
        "collab_conversation_participants",
        "collab_messages",
        "collab_message_mentions",
        "collab_conversation_read_positions"
    );

    private static final List<String> REQUIRED_CONSTRAINTS = List.of(
        "uk_collab_member_public_id",
        "uk_collab_conversation_public_id",
        "uk_collab_discussion_project",
        "uk_collab_direct_member_pair",
        "chk_collab_conversation_shape",
        "fk_collab_conversation_creator",
        "uk_collab_conversation_participant",
        "fk_collab_participant_member",
        "uk_collab_message_public_id",
        "uk_collab_message_sequence",
        "uk_collab_message_idempotency",
        "fk_collab_message_sender",
        "chk_collab_message_sender_episode",
        "uk_collab_message_mention",
        "fk_collab_mention_member",
        "uk_collab_conversation_read_position",
        "fk_collab_read_member"
    );

    private static final List<String> CHAT_PERMISSIONS = List.of(
        "CHAT:VIEW:PROJECT",
        "CHAT:SEND:PROJECT",
        "CHAT:MENTION:PROJECT"
    );

    @Test
    void freshV1ToV76CreatesTheMessagingLedgerConstraintsAndDefaultPermissions() {
        MysqlFixture fixture = fixture("COLLAB_MESSAGING_V76_FRESH_URL");
        migrate(fixture, "76");
        JdbcTemplate jdbc = fixture.jdbc();

        assertThat(latestSuccessfulVersion(jdbc)).isEqualTo("76");
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM information_schema.tables
            WHERE table_schema = DATABASE()
              AND table_name IN (%s)
            """.formatted(quoted(MESSAGING_TABLES))))
            .isEqualTo(MESSAGING_TABLES.size());
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM information_schema.columns
            WHERE table_schema = DATABASE()
              AND (
                  (table_name = 'collab_project_members' AND column_name = 'public_id')
                  OR (table_name = 'collab_conversations' AND column_name = 'public_id')
                  OR (table_name = 'collab_messages' AND column_name = 'public_id')
              )
              AND character_maximum_length = 48
              AND character_set_name = 'ascii'
              AND collation_name = 'ascii_bin'
            """)).isEqualTo(3);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM information_schema.table_constraints
            WHERE constraint_schema = DATABASE()
              AND constraint_name IN (%s)
            """.formatted(quoted(REQUIRED_CONSTRAINTS))))
            .isEqualTo(REQUIRED_CONSTRAINTS.size());
        assertThat(jdbc.queryForObject("""
            SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index SEPARATOR ',')
            FROM information_schema.statistics
            WHERE table_schema = DATABASE()
              AND table_name = 'collab_messages'
              AND index_name = 'uk_collab_message_idempotency'
            """, String.class)).isEqualTo(
                "conversation_id,sender_member_id,sender_episode,client_message_key"
            );
        assertThat(jdbc.queryForObject("""
            SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index SEPARATOR ',')
            FROM information_schema.statistics
            WHERE table_schema = DATABASE()
              AND table_name = 'collab_messages'
              AND index_name = 'idx_collab_message_sender_rate'
            """, String.class)).isEqualTo(
                "project_id,sender_member_id,created_at,id"
            );
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM information_schema.columns
            WHERE table_schema = DATABASE()
              AND table_name = 'collab_messages'
              AND column_name = 'sender_episode'
              AND is_nullable = 'NO'
            """)).isEqualTo(1);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM information_schema.columns
            WHERE table_schema = DATABASE()
              AND table_name IN ('collab_messages', 'collab_message_mentions')
              AND column_name = 'created_at'
              AND LOWER(column_default) = 'current_timestamp(6)'
            """)).isEqualTo(2);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM information_schema.columns
            WHERE table_schema = DATABASE()
              AND table_name = 'collab_project_members'
              AND column_name = 'messaging_episode_auth_version'
              AND is_nullable = 'NO'
            """)).isEqualTo(1);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM information_schema.triggers
            WHERE trigger_schema = DATABASE()
              AND event_object_table = 'collab_project_members'
            """)).isZero();

        int activeTemplateCount = requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM core_roles
            WHERE template_status = 'ACTIVE'
              AND deleted = 0
            """);
        assertThat(activeTemplateCount).isPositive();
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM core_role_permissions assignment
            JOIN core_roles role ON role.id = assignment.role_id
            JOIN core_permissions permission ON permission.id = assignment.permission_id
            WHERE role.template_status = 'ACTIVE'
              AND role.deleted = 0
              AND permission.code IN (%s)
              AND permission.deleted = 0
              AND assignment.data_scope = 'PROJECT'
              AND assignment.deleted = 0
            """.formatted(quoted(CHAT_PERMISSIONS))))
            .isEqualTo(activeTemplateCount * CHAT_PERMISSIONS.size());
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM core_roles role
            CROSS JOIN core_permissions permission
            LEFT JOIN core_role_permissions assignment
              ON assignment.role_id = role.id
             AND assignment.permission_id = permission.id
             AND assignment.data_scope = 'PROJECT'
             AND assignment.deleted = 0
            WHERE role.template_status = 'ACTIVE'
              AND role.deleted = 0
              AND permission.code IN (%s)
              AND permission.deleted = 0
              AND assignment.id IS NULL
            """.formatted(quoted(CHAT_PERMISSIONS))))
            .isZero();
    }

    @Test
    void currentMainV72ToV76BackfillsOpaqueMemberIdsAndOneProjectDiscussion() {
        MysqlFixture fixture = fixture("COLLAB_MESSAGING_V76_V72_URL");
        migrate(fixture, "72");
        JdbcTemplate jdbc = fixture.jdbc();

        long projectId = requiredLong(jdbc, """
            SELECT MIN(id) FROM core_projects
            WHERE status = 'ACTIVE' AND deleted = 0
            """);
        List<Long> userIds = jdbc.queryForList("""
            SELECT id FROM core_users
            WHERE status = 'ACTIVE' AND deleted = 0
            ORDER BY id
            LIMIT 2
            """, Long.class);
        assertThat(userIds).hasSize(2);
        jdbc.update("""
            INSERT INTO collab_project_spaces (project_id, status, initialized_by)
            VALUES (?, 'ACTIVE', ?)
            """, projectId, userIds.getFirst());
        for (Long userId : userIds) {
            jdbc.update("""
                INSERT INTO collab_project_members (
                    project_id, user_id, member_type, status, auth_version, invited_by
                ) VALUES (?, ?, 'INTERNAL', 'ACTIVE', 1, ?)
                """, projectId, userId, userIds.getFirst());
        }
        int memberCountBefore = requiredInt(jdbc, """
            SELECT COUNT(*) FROM collab_project_members WHERE project_id = ?
            """, projectId);

        migrate(fixture, "76");

        assertThat(latestSuccessfulVersion(jdbc)).isEqualTo("76");
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM collab_project_members
            WHERE project_id = ?
              AND public_id IS NOT NULL
              AND CHAR_LENGTH(public_id) = 36
              AND LEFT(public_id, 4) = 'mbr_'
              AND SUBSTRING(public_id, 5) REGEXP '^[0-9a-f]+$'
              AND messaging_episode = 1
              AND messaging_episode_auth_version = auth_version
              AND messaging_episode_started_at IS NOT NULL
            """, projectId)).isEqualTo(memberCountBefore);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(DISTINCT public_id)
            FROM collab_project_members
            WHERE project_id = ?
            """, projectId)).isEqualTo(memberCountBefore);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM collab_conversations
            WHERE project_id = ?
              AND conversation_type = 'PROJECT_DISCUSSION'
              AND discussion_marker = 1
              AND status = 'ACTIVE'
              AND CHAR_LENGTH(public_id) = 36
              AND LEFT(public_id, 4) = 'cnv_'
              AND SUBSTRING(public_id, 5) REGEXP '^[0-9a-f]+$'
            """, projectId)).isEqualTo(1);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM collab_conversations
            WHERE project_id = ? AND conversation_type = 'DIRECT'
            """, projectId)).isZero();

        long creatorMemberId = requiredLong(jdbc, """
            SELECT MIN(id) FROM collab_project_members WHERE project_id = ?
            """, projectId);
        long conversationId = requiredLong(jdbc, """
            SELECT id
            FROM collab_conversations
            WHERE project_id = ? AND conversation_type = 'PROJECT_DISCUSSION'
            """, projectId);
        jdbc.update("""
            INSERT INTO collab_messages (
                public_id, project_id, conversation_id, sender_member_id,
                sender_episode, client_message_key, request_digest,
                body_text, sequence
            ) VALUES (?, ?, ?, ?, 1, 'upgrade-replay', ?, 'first episode', 1)
            """, "msg_" + "a".repeat(32), projectId, conversationId,
            creatorMemberId, "1".repeat(64));
        assertThatThrownBy(() -> jdbc.update("""
            INSERT INTO collab_messages (
                public_id, project_id, conversation_id, sender_member_id,
                sender_episode, client_message_key, request_digest,
                body_text, sequence
            ) VALUES (?, ?, ?, ?, 1, 'upgrade-replay', ?, 'replayed key', 2)
            """, "msg_" + "b".repeat(32), projectId, conversationId,
            creatorMemberId, "2".repeat(64)))
            .isInstanceOf(DuplicateKeyException.class);
        jdbc.update("""
            UPDATE collab_project_members
            SET status = 'DISABLED',
                auth_version = auth_version + 1,
                disabled_at = CURRENT_TIMESTAMP
            WHERE project_id = ? AND id = ?
            """, projectId, creatorMemberId);
        // Simulate the previous V75 JAR, which does not know messaging_episode.
        jdbc.update("""
            UPDATE collab_project_members
            SET status = 'ACTIVE',
                auth_version = auth_version + 1,
                invited_by = ?,
                disabled_at = NULL
            WHERE project_id = ? AND id = ?
            """, userIds.getFirst(), projectId, creatorMemberId);
        assertThat(jdbc.queryForMap("""
            SELECT auth_version, messaging_episode, messaging_episode_auth_version
            FROM collab_project_members
            WHERE project_id = ? AND id = ?
            """, projectId, creatorMemberId))
            .containsEntry("auth_version", 3L)
            .containsEntry("messaging_episode", 1L)
            .containsEntry("messaging_episode_auth_version", 1L);

        var repository = new JdbcMessagingRepository(
            new NamedParameterJdbcTemplate(fixture.dataSource()),
            new MessagingPublicIdGenerator()
        );
        assertThat(repository.ensureActiveInternalMember(projectId, creatorMemberId)
            .messagingEpisode()).isEqualTo(2L);
        assertThat(repository.ensureActiveInternalMember(projectId, creatorMemberId)
            .messagingEpisode()).isEqualTo(2L);
        assertThat(requiredLong(jdbc, """
            SELECT messaging_episode_auth_version
            FROM collab_project_members
            WHERE project_id = ? AND id = ?
            """, projectId, creatorMemberId)).isEqualTo(3L);
        jdbc.update("""
            INSERT INTO collab_messages (
                public_id, project_id, conversation_id, sender_member_id,
                sender_episode, client_message_key, request_digest,
                body_text, sequence
            ) VALUES (?, ?, ?, ?, 2, 'upgrade-replay', ?, 'second episode', 2)
            """, "msg_" + "c".repeat(32), projectId, conversationId,
            creatorMemberId, "3".repeat(64));
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM collab_messages
            WHERE project_id = ?
              AND conversation_id = ?
              AND sender_member_id = ?
              AND client_message_key = 'upgrade-replay'
              AND ABS(TIMESTAMPDIFF(SECOND, created_at, CURRENT_TIMESTAMP(6))) <= 5
            """, projectId, conversationId, creatorMemberId)).isEqualTo(2);

        jdbc.update("""
            UPDATE collab_project_members
            SET status = 'DISABLED',
                auth_version = auth_version + 1,
                disabled_at = CURRENT_TIMESTAMP
            WHERE project_id = ? AND id = ?
            """, projectId, creatorMemberId);
        // Simulate the V76 JAR. It advances both the episode and its auth marker.
        jdbc.update("""
            UPDATE collab_project_members
            SET status = 'ACTIVE',
                messaging_episode_auth_version = auth_version + 1,
                auth_version = auth_version + 1,
                messaging_episode = messaging_episode + 1,
                messaging_episode_started_at = CURRENT_TIMESTAMP(6),
                invited_by = ?,
                disabled_at = NULL
            WHERE project_id = ? AND id = ?
            """, userIds.getFirst(), projectId, creatorMemberId);
        assertThat(requiredLong(jdbc, """
            SELECT messaging_episode
            FROM collab_project_members
            WHERE project_id = ? AND id = ?
            """, projectId, creatorMemberId)).isEqualTo(3L);

        assertThatThrownBy(() -> jdbc.update("""
            INSERT INTO collab_conversations (
                public_id, project_id, conversation_type, discussion_marker,
                status, created_by_member_id
            ) VALUES (?, ?, 'PROJECT_DISCUSSION', 1, 'ACTIVE', ?)
            """, "cnv_" + "f".repeat(32), projectId, creatorMemberId))
            .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void formalV61StructureSnapshotUpgradesToV76WithoutSchemaDrift() {
        MysqlFixture fixture = fixture("COLLAB_MESSAGING_V76_FORMAL_V61_URL");
        JdbcTemplate jdbc = fixture.jdbc();

        assertThat(latestSuccessfulVersion(jdbc)).isEqualTo("61");
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM information_schema.tables
            WHERE table_schema = DATABASE()
              AND table_type = 'BASE TABLE'
            """)).isPositive();

        migrate(fixture, "76");

        assertThat(latestSuccessfulVersion(jdbc)).isEqualTo("76");
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM information_schema.tables
            WHERE table_schema = DATABASE()
              AND table_name IN (%s)
            """.formatted(quoted(MESSAGING_TABLES))))
            .isEqualTo(MESSAGING_TABLES.size());
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM information_schema.columns
            WHERE table_schema = DATABASE()
              AND table_name = 'collab_project_members'
              AND column_name = 'messaging_episode_auth_version'
            """)).isEqualTo(1);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM flyway_schema_history
            WHERE success = 0
            """)).isZero();
    }

    private static MysqlFixture fixture(String urlEnvironment) {
        String url = environment(urlEnvironment);
        String username = environment("COLLAB_MESSAGING_V76_TEST_USERNAME");
        String password = System.getenv("COLLAB_MESSAGING_V76_TEST_PASSWORD");
        assumeTrue(
            url != null && username != null && password != null,
            () -> "MySQL 8.4 integration fixture is not configured: " + urlEnvironment
        );
        return new MysqlFixture(url, username, password);
    }

    private static void migrate(MysqlFixture fixture, String target) {
        Flyway.configure()
            .dataSource(fixture.url(), fixture.username(), fixture.password())
            .locations("classpath:db/migration")
            .target(target)
            .cleanDisabled(true)
            .load()
            .migrate();
    }

    private static String latestSuccessfulVersion(JdbcTemplate jdbc) {
        return jdbc.queryForObject("""
            SELECT version
            FROM flyway_schema_history
            WHERE success = 1
            ORDER BY installed_rank DESC
            LIMIT 1
            """, String.class);
    }

    private static long requiredLong(JdbcTemplate jdbc, String sql, Object... arguments) {
        Long value = jdbc.queryForObject(sql, Long.class, arguments);
        if (value == null) {
            throw new IllegalStateException("Required integration fixture is missing");
        }
        return value;
    }

    private static int requiredInt(JdbcTemplate jdbc, String sql, Object... arguments) {
        Integer value = jdbc.queryForObject(sql, Integer.class, arguments);
        return value == null ? 0 : value;
    }

    private static String quoted(List<String> values) {
        return values.stream()
            .map(value -> "'" + value.replace("'", "''") + "'")
            .reduce((left, right) -> left + "," + right)
            .orElseThrow();
    }

    private static String environment(String name) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? null : value.trim();
    }

    private record MysqlFixture(String url, String username, String password) {

        DriverManagerDataSource dataSource() {
            return new DriverManagerDataSource(url, username, password);
        }

        JdbcTemplate jdbc() {
            return new JdbcTemplate(dataSource());
        }
    }
}
