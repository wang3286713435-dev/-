package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.zhuoyu.delivery.collaboration.config.CollaborationIdentityProperties;
import com.zhuoyu.delivery.collaboration.config.CollaborationMessagingNotificationProperties;
import com.zhuoyu.delivery.collaboration.identity.ProviderSubjectCipher;
import com.zhuoyu.delivery.collaboration.messaging.JdbcMessageNotificationDeliveryRepository;
import com.zhuoyu.delivery.collaboration.messaging.JdbcMessageNotificationOutboxRepository;
import com.zhuoyu.delivery.collaboration.messaging.MessageNotificationDeliveryRepository.ClaimedNotification;
import com.zhuoyu.delivery.collaboration.messaging.MessageNotificationOutboxRepository.Command;
import com.zhuoyu.delivery.collaboration.messaging.MessageNotificationOutboxRepository.NotificationType;
import com.zhuoyu.delivery.collaboration.messaging.MessagingPublicIdGenerator;
import java.sql.Timestamp;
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
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

class MobileMessagingNotificationDeliveryMysqlIntegrationTest {

    @Test
    void claimsOnceReadsEncryptedIdentityAndFailsClosedAfterRevocation() {
        MysqlFixture fixture = fixture();
        migrate(fixture);
        JdbcTemplate jdbc = fixture.jdbc();
        resetFixture(jdbc);
        seed(jdbc);
        Repositories repositories = repositories(fixture);
        Instant now = Instant.now();
        repositories.outbox().enqueue(direct(301L, now.minusSeconds(1)));

        List<ClaimedNotification> claimed = claimInTransaction(
            fixture,
            "worker-a",
            now
        );

        assertThat(claimed).singleElement().satisfies(value -> {
            assertThat(value.attemptCount()).isEqualTo(1);
            assertThat(value.leaseOwner()).isEqualTo("worker-a");
        });
        var snapshot = repositories.delivery()
            .findDelivery(claimed.getFirst().id(), "worker-a")
            .orElseThrow();
        assertThat(snapshot.projectName()).isNotBlank();
        assertThat(snapshot.preferenceEnabled()).isTrue();
        assertThat(repositories.cipher().decrypt(
            snapshot.subjectCiphertext(),
            snapshot.subjectCipherVersion()
        )).isEqualTo("openid-sensitive");

        jdbc.update("""
            UPDATE collab_project_members
            SET status = 'DISABLED',
                auth_version = auth_version + 1,
                messaging_episode = messaging_episode + 1
            WHERE id = 22
            """);
        assertThat(repositories.delivery()
            .findDelivery(claimed.getFirst().id(), "worker-a")).isEmpty();
        repositories.delivery().markCancelled(
            claimed.getFirst().id(),
            "worker-a",
            "PROJECT_ACCESS_REVOKED",
            now.plusSeconds(1)
        );
        assertThat(jdbc.queryForObject("""
            SELECT CONCAT(status, ':', lease_owner IS NULL, ':', active_merge_key IS NULL)
            FROM collab_message_notification_outbox
            WHERE id = ?
            """, String.class, claimed.getFirst().id()))
            .isEqualTo("CANCELLED:1:1");
    }

    @Test
    void concurrentWorkersHaveOneWinnerAndExpiredMergeWindowStartsNewOutbox() {
        MysqlFixture fixture = fixture();
        migrate(fixture);
        JdbcTemplate jdbc = fixture.jdbc();
        resetFixture(jdbc);
        seed(jdbc);
        Repositories repositories = repositories(fixture);
        Instant now = Instant.now();
        repositories.outbox().enqueue(direct(301L, now.minusSeconds(1)));

        List<ClaimedNotification> winners = claimConcurrently(fixture, now);
        assertThat(winners).hasSize(1);
        repositories.delivery().markSent(
            winners.getFirst().id(),
            winners.getFirst().leaseOwner(),
            now.plusSeconds(1)
        );

        repositories.outbox().enqueue(direct(302L, now.plusSeconds(60)));
        jdbc.update("""
            UPDATE collab_message_notification_outbox
            SET merge_until = DATE_SUB(CURRENT_TIMESTAMP(6), INTERVAL 1 SECOND)
            WHERE status = 'PENDING'
              AND notification_type = 'DIRECT_MESSAGE'
            """);
        repositories.outbox().enqueue(direct(303L, now.plusSeconds(120)));

        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM collab_message_notification_outbox
            WHERE notification_type = 'DIRECT_MESSAGE'
              AND status = 'PENDING'
            """, Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM collab_message_notification_outbox
            WHERE active_merge_key LIKE 'closed:%'
            """, Integer.class)).isEqualTo(1);
    }

    private static List<ClaimedNotification> claimConcurrently(
        MysqlFixture fixture,
        Instant now
    ) {
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return claimInTransaction(
                    fixture,
                    "worker-a",
                    now
                );
            });
            var second = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return claimInTransaction(
                    fixture,
                    "worker-b",
                    now
                );
            });
            start.countDown();
            java.util.ArrayList<ClaimedNotification> winners = new java.util.ArrayList<>();
            winners.addAll(first.get(15, TimeUnit.SECONDS));
            winners.addAll(second.get(15, TimeUnit.SECONDS));
            return List.copyOf(winners);
        } catch (Exception exception) {
            throw new IllegalStateException("Concurrent notification claim failed", exception);
        }
    }

    private static List<ClaimedNotification> claimInTransaction(
        MysqlFixture fixture,
        String owner,
        Instant now
    ) {
        DriverManagerDataSource dataSource = fixture.dataSource();
        var transaction = new TransactionTemplate(
            new DataSourceTransactionManager(dataSource)
        );
        CollaborationIdentityProperties identity = new CollaborationIdentityProperties();
        identity.getWechat().setAppId("candidate-app");
        var repository = new JdbcMessageNotificationDeliveryRepository(
            new NamedParameterJdbcTemplate(dataSource),
            identity
        );
        return transaction.execute(status -> repository.claim(
            owner,
            now,
            now.plusSeconds(60),
            20
        ));
    }

    private static Repositories repositories(MysqlFixture fixture) {
        NamedParameterJdbcTemplate named = new NamedParameterJdbcTemplate(
            fixture.dataSource()
        );
        CollaborationIdentityProperties identity = new CollaborationIdentityProperties();
        identity.getWechat().setAppId("candidate-app");
        CollaborationMessagingNotificationProperties notification =
            new CollaborationMessagingNotificationProperties();
        notification.setSubjectEncryptionKey("candidate-key");
        return new Repositories(
            new JdbcMessageNotificationOutboxRepository(
                named,
                new MessagingPublicIdGenerator()
            ),
            new JdbcMessageNotificationDeliveryRepository(named, identity),
            new ProviderSubjectCipher(notification)
        );
    }

    private static Command direct(Long messageId, Instant availableAt) {
        return new Command(
            1L,
            201L,
            22L,
            1,
            messageId,
            NotificationType.DIRECT_MESSAGE,
            "direct:1:201:22:1",
            10,
            availableAt
        );
    }

    private static void seed(JdbcTemplate jdbc) {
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
        jdbc.update("""
            INSERT INTO collab_conversation_participants (
                project_id, conversation_id, member_id,
                member_episode, joined_sequence, status
            ) VALUES
                (1, 201, 11, 1, 0, 'ACTIVE'),
                (1, 201, 22, 1, 0, 'ACTIVE')
            """);
        for (long messageId : List.of(301L, 302L, 303L)) {
            jdbc.update("""
                INSERT INTO collab_messages (
                    id, public_id, project_id, conversation_id,
                    sender_member_id, sender_episode,
                    client_message_key, request_digest,
                    message_type, body_text, sequence, created_at
                ) VALUES (
                    ?, ?, 1, 201, 11, 1, ?, ?,
                    'TEXT', 'fixture body excluded from outbox', ?,
                    CURRENT_TIMESTAMP(6)
                )
                """,
                messageId,
                "msg_" + "%032x".formatted(messageId),
                "integration:" + messageId,
                "%064x".formatted(messageId),
                messageId - 300
            );
        }
        CollaborationMessagingNotificationProperties notification =
            new CollaborationMessagingNotificationProperties();
        notification.setSubjectEncryptionKey("candidate-key");
        ProviderSubjectCipher.EncryptedSubject encrypted =
            new ProviderSubjectCipher(notification).encrypt("openid-sensitive");
        jdbc.update("""
            INSERT INTO collab_provider_identity_bindings (
                provider, tenant_key, subject_hash, user_id,
                bound_via, status, last_seen_at,
                subject_ciphertext, subject_cipher_version
            ) VALUES (
                'WECHAT_MINIPROGRAM', 'candidate-app', ?, 2,
                'TEST', 'ACTIVE', CURRENT_TIMESTAMP(6), ?, ?
            )
            """,
            "a".repeat(64),
            encrypted.ciphertext(),
            encrypted.version()
        );
        jdbc.update("""
            INSERT INTO collab_mobile_notification_preferences (
                user_id, enabled
            ) VALUES (2, 1)
            """);
    }

    private static void resetFixture(JdbcTemplate jdbc) {
        jdbc.update("""
            DELETE FROM collab_message_notification_sources
            WHERE project_id = 1
            """);
        jdbc.update("""
            DELETE FROM collab_message_notification_outbox
            WHERE project_id = 1
            """);
        jdbc.update("DELETE FROM collab_message_mentions WHERE project_id = 1");
        jdbc.update("""
            DELETE FROM collab_conversation_read_positions
            WHERE project_id = 1
            """);
        jdbc.update("DELETE FROM collab_messages WHERE project_id = 1");
        jdbc.update("""
            DELETE FROM collab_conversation_participants
            WHERE project_id = 1
            """);
        jdbc.update("DELETE FROM collab_conversations WHERE project_id = 1");
        jdbc.update("""
            DELETE FROM collab_mobile_notification_preferences
            WHERE user_id = 2
            """);
        jdbc.update("""
            DELETE FROM collab_provider_identity_bindings
            WHERE user_id = 2
              AND provider = 'WECHAT_MINIPROGRAM'
              AND tenant_key = 'candidate-app'
            """);
        jdbc.update("DELETE FROM collab_project_members WHERE project_id = 1");
        jdbc.update("DELETE FROM collab_project_spaces WHERE project_id = 1");
    }

    private static MysqlFixture fixture() {
        String url = environment("MOBILE_MESSAGING_V78_DELIVERY_URL");
        String username = environment("MOBILE_MESSAGING_V78_TEST_USERNAME");
        String password = System.getenv("MOBILE_MESSAGING_V78_TEST_PASSWORD");
        assumeTrue(
            url != null && username != null && password != null,
            "MySQL 8.4 notification delivery fixture is not configured"
        );
        return new MysqlFixture(url, username, password);
    }

    private static void migrate(MysqlFixture fixture) {
        Flyway.configure()
            .dataSource(fixture.url(), fixture.username(), fixture.password())
            .locations("classpath:db/migration")
            .target("78")
            .cleanDisabled(true)
            .load()
            .migrate();
    }

    private static String environment(String name) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? null : value.trim();
    }

    private record Repositories(
        JdbcMessageNotificationOutboxRepository outbox,
        JdbcMessageNotificationDeliveryRepository delivery,
        ProviderSubjectCipher cipher
    ) {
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
