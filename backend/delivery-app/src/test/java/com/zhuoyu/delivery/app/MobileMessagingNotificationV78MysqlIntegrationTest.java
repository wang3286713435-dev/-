package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.zhuoyu.delivery.collaboration.messaging.JdbcMessageNotificationOutboxRepository;
import com.zhuoyu.delivery.collaboration.messaging.MessageNotificationOutboxRepository.Command;
import com.zhuoyu.delivery.collaboration.messaging.MessageNotificationOutboxRepository.NotificationType;
import com.zhuoyu.delivery.collaboration.messaging.MessagingPublicIdGenerator;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class MobileMessagingNotificationV78MysqlIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-07-31T09:00:00Z");

    @Test
    void freshV1ToV78CreatesTheOutboxAndMergesDirectSourcesIdempotently() {
        MysqlFixture fixture = fixture("MOBILE_MESSAGING_V78_FRESH_URL");
        migrate(fixture, "78");
        JdbcTemplate jdbc = fixture.jdbc();
        seedMessagingLedger(jdbc);
        var repository = new JdbcMessageNotificationOutboxRepository(
            new NamedParameterJdbcTemplate(fixture.dataSource()),
            new MessagingPublicIdGenerator()
        );

        repository.enqueue(direct(301L));
        repository.enqueue(direct(302L));
        repository.enqueue(direct(302L));
        repository.enqueue(mention(303L));

        assertThat(latestSuccessfulVersion(jdbc)).isEqualTo("78");
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*) FROM collab_message_notification_outbox
            """)).isEqualTo(2);
        assertThat(requiredInt(jdbc, """
            SELECT message_count
            FROM collab_message_notification_outbox
            WHERE notification_type = 'DIRECT_MESSAGE'
            """)).isEqualTo(2);
        assertThat(requiredLong(jdbc, """
            SELECT latest_message_id
            FROM collab_message_notification_outbox
            WHERE notification_type = 'DIRECT_MESSAGE'
            """)).isEqualTo(302L);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*) FROM collab_message_notification_sources
            """)).isEqualTo(3);
        assertThat(requiredInt(jdbc, """
            SELECT priority
            FROM collab_message_notification_outbox
            WHERE notification_type = 'MENTION'
            """)).isEqualTo(100);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*) FROM information_schema.columns
            WHERE table_schema = DATABASE()
              AND table_name IN (
                  'collab_message_notification_outbox',
                  'collab_message_notification_sources'
              )
              AND column_name IN (
                  'body_text', 'phone_number', 'openid',
                  'access_token', 'app_secret'
              )
            """)).isZero();

        jdbc.update("""
            UPDATE collab_message_notification_outbox
            SET status = 'SENT',
                active_merge_key = NULL,
                sent_at = CURRENT_TIMESTAMP(6)
            WHERE notification_type = 'DIRECT_MESSAGE'
            """);
        enqueueConcurrently(fixture, direct(304L), direct(305L));
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM collab_message_notification_outbox
            WHERE notification_type = 'DIRECT_MESSAGE'
              AND status = 'PENDING'
            """)).isEqualTo(1);
        assertThat(requiredInt(jdbc, """
            SELECT message_count
            FROM collab_message_notification_outbox
            WHERE notification_type = 'DIRECT_MESSAGE'
              AND status = 'PENDING'
            """)).isEqualTo(2);
    }

    @Test
    void v77ToV78PreservesExistingIdentityBindingAndAddsClosedNotificationState() {
        MysqlFixture fixture = fixture("MOBILE_MESSAGING_V78_UPGRADE_URL");
        migrate(fixture, "77");
        JdbcTemplate jdbc = fixture.jdbc();
        jdbc.update("""
            INSERT INTO collab_provider_identity_bindings (
                provider, tenant_key, subject_hash, user_id,
                bound_via, status, last_seen_at
            ) VALUES (
                'WECHAT_MINIPROGRAM', 'candidate-app', ?, 1,
                'TEST', 'ACTIVE', CURRENT_TIMESTAMP
            )
            """, "a".repeat(64));

        migrate(fixture, "78");

        assertThat(latestSuccessfulVersion(jdbc)).isEqualTo("78");
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*)
            FROM collab_provider_identity_bindings
            WHERE user_id = 1
              AND subject_hash = ?
              AND subject_ciphertext IS NULL
              AND subject_cipher_version IS NULL
            """, "a".repeat(64))).isEqualTo(1);
        assertThat(requiredInt(jdbc, """
            SELECT COUNT(*) FROM flyway_schema_history WHERE success = 0
            """)).isZero();
    }

    private static Command direct(Long messageId) {
        return new Command(
            1L,
            201L,
            22L,
            1,
            messageId,
            NotificationType.DIRECT_MESSAGE,
            "direct:1:201:22:1",
            10,
            NOW.plusSeconds(60)
        );
    }

    private static Command mention(Long messageId) {
        return new Command(
            1L,
            201L,
            22L,
            1,
            messageId,
            NotificationType.MENTION,
            null,
            100,
            NOW
        );
    }

    private static void seedMessagingLedger(JdbcTemplate jdbc) {
        jdbc.update("""
            INSERT INTO collab_project_spaces (
                id, project_id, status, initialized_by
            ) VALUES (101, 1, 'ACTIVE', 1)
            """);
        jdbc.update("""
            INSERT INTO collab_project_members (
                id, public_id, project_id, user_id, member_type,
                status, auth_version, messaging_episode,
                messaging_episode_auth_version
            ) VALUES
                (11, 'mbr_0123456789abcdef0123456789abcdef',
                 1, 1, 'INTERNAL', 'ACTIVE', 1, 1, 1),
                (22, 'mbr_1123456789abcdef0123456789abcdef',
                 1, 2, 'INTERNAL', 'ACTIVE', 1, 1, 1)
            """);
        jdbc.update("""
            INSERT INTO collab_conversations (
                id, public_id, project_id, conversation_type,
                direct_member_low_id, direct_member_high_id,
                status, created_by_member_id
            ) VALUES (
                201, 'cnv_0123456789abcdef0123456789abcdef',
                1, 'DIRECT', 11, 22, 'ACTIVE', 11
            )
            """);
        for (long messageId : List.of(301L, 302L, 303L, 304L, 305L)) {
            jdbc.update("""
                INSERT INTO collab_messages (
                    id, public_id, project_id, conversation_id,
                    sender_member_id, sender_episode,
                    client_message_key, request_digest,
                    message_type, body_text, sequence, created_at
                ) VALUES (
                    ?, ?, 1, 201, 11, 1, ?, ?,
                    'TEXT', 'integration fixture', ?, CURRENT_TIMESTAMP(6)
                )
                """,
                messageId,
                "msg_" + "%032x".formatted(messageId),
                "integration:" + messageId,
                "%064x".formatted(messageId),
                messageId - 300
            );
        }
    }

    private static void enqueueConcurrently(
        MysqlFixture fixture,
        Command first,
        Command second
    ) {
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var firstFuture = executor.submit(() -> enqueueInTransaction(
                fixture,
                start,
                first
            ));
            var secondFuture = executor.submit(() -> enqueueInTransaction(
                fixture,
                start,
                second
            ));
            start.countDown();
            firstFuture.get(15, TimeUnit.SECONDS);
            secondFuture.get(15, TimeUnit.SECONDS);
        } catch (Exception exception) {
            throw new IllegalStateException("Concurrent outbox fixture failed", exception);
        }
    }

    private static void enqueueInTransaction(
        MysqlFixture fixture,
        CountDownLatch start,
        Command command
    ) {
        try {
            if (!start.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Concurrent outbox start timed out");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Concurrent outbox interrupted", exception);
        }
        DriverManagerDataSource dataSource = fixture.dataSource();
        var transaction = new TransactionTemplate(
            new DataSourceTransactionManager(dataSource)
        );
        transaction.executeWithoutResult(status -> {
            var repository = new JdbcMessageNotificationOutboxRepository(
                new NamedParameterJdbcTemplate(dataSource),
                new MessagingPublicIdGenerator()
            );
            repository.enqueue(command);
        });
    }

    private static MysqlFixture fixture(String urlEnvironment) {
        String url = environment(urlEnvironment);
        String username = environment("MOBILE_MESSAGING_V78_TEST_USERNAME");
        String password = System.getenv("MOBILE_MESSAGING_V78_TEST_PASSWORD");
        assumeTrue(
            url != null && username != null && password != null,
            () -> "MySQL 8.4 fixture is not configured: " + urlEnvironment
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
            SELECT version FROM flyway_schema_history
            WHERE success = 1 ORDER BY installed_rank DESC LIMIT 1
            """, String.class);
    }

    private static long requiredLong(JdbcTemplate jdbc, String sql, Object... arguments) {
        Long value = jdbc.queryForObject(sql, Long.class, arguments);
        if (value == null) {
            throw new IllegalStateException("Required long value is missing");
        }
        return value;
    }

    private static int requiredInt(JdbcTemplate jdbc, String sql, Object... arguments) {
        Integer value = jdbc.queryForObject(sql, Integer.class, arguments);
        return value == null ? 0 : value;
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
