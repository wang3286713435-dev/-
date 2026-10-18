package com.zhuoyu.delivery.datasteward.filedelivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

class FileShareRepositoryMysqlIntegrationTest {

    private static final String DOWNLOAD_DIGEST = "d".repeat(64);
    private static final String FINGERPRINT_DIGEST = "e".repeat(64);
    private static final Instant NOW = Instant.ofEpochSecond(Instant.now().getEpochSecond());

    @Test
    @EnabledIfEnvironmentVariable(named = "FILE_DELIVERY_V91_RUNTIME_URL", matches = ".+")
    void failedColdShareRetriesAndActivatesWithoutChangingItsIdentity() throws Exception {
        String url = required("FILE_DELIVERY_V91_RUNTIME_URL");
        Flyway.configure()
            .dataSource(url, username(), password())
            .locations("classpath:db/migration")
            .cleanDisabled(true)
            .load()
            .migrate();
        try (Connection connection = connection(url)) {
            createFixture(connection);
        }
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            url, username(), password()
        );
        FileShareRepository repository = new FileShareRepository(
            new NamedParameterJdbcTemplate(dataSource)
        );
        TransactionTemplate transactions = new TransactionTemplate(
            new DataSourceTransactionManager(dataSource)
        );
        long cacheId;
        long fileId;
        long revisionId;
        try (Connection connection = connection(url)) {
            cacheId = queryLong(connection,
                "SELECT id FROM data_file_delivery_cache_entries LIMIT 1");
            fileId = queryLong(connection,
                "SELECT file_id FROM data_file_delivery_cache_entries LIMIT 1");
            revisionId = queryLong(connection,
                "SELECT revision_id FROM data_file_delivery_cache_entries LIMIT 1");
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("""
                    UPDATE data_file_share_grants SET state = 'REVOKED'
                    """);
                statement.executeUpdate("""
                    UPDATE data_file_delivery_cache_entries
                       SET state = 'FAILED', uploaded_bytes = 0,
                           failure_code = 'CACHE_UPLOAD_FAILED',
                           active_reference_count = 0
                    """);
            }
        }
        UUID shareUuid = UUID.fromString("00000000-0000-0000-0000-000000000301");
        FileShareStore.CreateShareRecord pending = new FileShareStore.CreateShareRecord(
            shareUuid, "3".repeat(64), "4".repeat(64),
            "encrypted-code", "nonce-value", "v1",
            cacheId, 1L, fileId, revisionId, "a".repeat(64),
            "of_runtime", "or_runtime", 1L, "MOBILE", "share-runtime.pdf",
            4096L, "application/pdf", null, 2, "PENDING_CACHE",
            3, NOW.plusSeconds(86400), null
        );
        FileShareStore.ShareSnapshot created = transactions.execute(
            status -> repository.replaceActive(pending)
        );
        assertThat(created.expiresAt()).isNull();
        assertThat(created.preparationDeadlineAt()).isEqualTo(NOW.plusSeconds(86400));

        transactions.executeWithoutResult(
            status -> repository.failPending(cacheId, false)
        );
        FileShareStore.ShareSnapshot failed = repository.find(1L, shareUuid).orElseThrow();
        assertThat(failed.state()).isEqualTo("PREPARATION_FAILED");

        FileShareStore.ShareSnapshot retried = transactions.execute(
            status -> repository.retryPreparation(1L, shareUuid, 1L, NOW.plusSeconds(60))
        );
        assertThat(retried.shareUuid()).isEqualTo(shareUuid);
        assertThat(retried.state()).isEqualTo("PENDING_CACHE");
        try (Connection connection = connection(url);
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("""
                UPDATE data_file_delivery_cache_attempts
                   SET state = 'SUCCEEDED', completed_at = CURRENT_TIMESTAMP
                 WHERE cache_entry_id = %d
                """.formatted(cacheId));
            statement.executeUpdate("""
                UPDATE data_file_delivery_cache_entries
                   SET state = 'READY', uploaded_bytes = source_size_bytes,
                       failure_code = NULL
                 WHERE id = %d
                """.formatted(cacheId));
        }
        Instant activatedAt = NOW.plusSeconds(120);
        transactions.executeWithoutResult(
            status -> repository.activatePending(cacheId, activatedAt)
        );
        FileShareStore.ShareSnapshot active = repository.find(1L, shareUuid).orElseThrow();
        assertThat(active.shareUuid()).isEqualTo(shareUuid);
        assertThat(active.state()).isEqualTo("ACTIVE");
        assertThat(active.activatedAt()).isEqualTo(activatedAt);
        assertThat(active.expiresAt()).isEqualTo(activatedAt.plusSeconds(3 * 86400L));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "FILE_DELIVERY_V91_RUNTIME_URL", matches = ".+")
    void concurrentReplacementLeavesExactlyOneActiveShareForTheFixedRevision() throws Exception {
        String url = required("FILE_DELIVERY_V91_RUNTIME_URL");
        Flyway.configure()
            .dataSource(url, username(), password())
            .locations("classpath:db/migration")
            .cleanDisabled(true)
            .load()
            .migrate();
        try (Connection connection = connection(url)) {
            createFixture(connection);
        }

        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            url, username(), password()
        );
        FileShareRepository repository = new FileShareRepository(
            new NamedParameterJdbcTemplate(dataSource)
        );
        TransactionTemplate transactions = new TransactionTemplate(
            new DataSourceTransactionManager(dataSource)
        );
        long cacheId;
        long fileId;
        long revisionId;
        try (Connection connection = connection(url)) {
            cacheId = queryLong(connection,
                "SELECT id FROM data_file_delivery_cache_entries LIMIT 1");
            fileId = queryLong(connection,
                "SELECT file_id FROM data_file_delivery_cache_entries LIMIT 1");
            revisionId = queryLong(connection,
                "SELECT revision_id FROM data_file_delivery_cache_entries LIMIT 1");
        }

        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            List<Future<FileShareStore.ShareSnapshot>> results = List.of(
                executor.submit(() -> replace(
                    repository, transactions, replacementRecord(
                        cacheId, fileId, revisionId, "2", "3"
                    ), start
                )),
                executor.submit(() -> replace(
                    repository, transactions, replacementRecord(
                        cacheId, fileId, revisionId, "4", "5"
                    ), start
                ))
            );
            start.countDown();
            results.forEach(FileShareRepositoryMysqlIntegrationTest::get);
        }

        try (Connection connection = connection(url)) {
            assertThat(queryLong(connection, """
                SELECT COUNT(*) FROM data_file_share_grants
                 WHERE created_by = 1 AND project_id = 1
                   AND file_id = %d AND revision_id = %d
                   AND state IN ('ACTIVE', 'PENDING_CACHE') AND deleted = 0
                """.formatted(fileId, revisionId))).isEqualTo(1L);
            assertThat(queryLong(connection, """
                SELECT COUNT(*) FROM data_file_share_grants
                 WHERE created_by = 1 AND project_id = 1
                   AND file_id = %d AND revision_id = %d
                   AND state = 'REVOKED' AND deleted = 0
                """.formatted(fileId, revisionId))).isEqualTo(2L);
            assertThat(queryLong(connection, """
                SELECT active_reference_count FROM data_file_delivery_cache_entries
                 WHERE id = %d
                """.formatted(cacheId))).isEqualTo(1L);
            assertThat(queryLong(connection, """
                SELECT COUNT(*) FROM data_file_share_access_sessions
                 WHERE deleted = 0
                """)).isZero();
            assertThat(queryLong(connection, """
                SELECT COUNT(*) FROM data_file_share_download_sessions
                 WHERE deleted = 0
                """)).isZero();
        }
        assertThat(repository.findByPublicTokenDigest("b".repeat(64)))
            .get().extracting(FileShareStore.ShareSnapshot::state).isEqualTo("REVOKED");
        assertThat(repository.list(1L, 1L, "of_runtime")).hasSize(1);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "FILE_DELIVERY_V91_RUNTIME_URL", matches = ".+")
    void tenConcurrentResolutionsReuseExactlyOneActiveShare() throws Exception {
        String url = required("FILE_DELIVERY_V91_RUNTIME_URL");
        Flyway.configure()
            .dataSource(url, username(), password())
            .locations("classpath:db/migration")
            .cleanDisabled(true)
            .load()
            .migrate();
        try (Connection connection = connection(url)) {
            createFixture(connection);
        }
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            url, username(), password()
        );
        FileShareRepository repository = new FileShareRepository(
            new NamedParameterJdbcTemplate(dataSource)
        );
        TransactionTemplate transactions = new TransactionTemplate(
            new DataSourceTransactionManager(dataSource)
        );
        long cacheId;
        long fileId;
        long revisionId;
        try (Connection connection = connection(url)) {
            cacheId = queryLong(connection,
                "SELECT id FROM data_file_delivery_cache_entries LIMIT 1");
            fileId = queryLong(connection,
                "SELECT file_id FROM data_file_delivery_cache_entries LIMIT 1");
            revisionId = queryLong(connection,
                "SELECT revision_id FROM data_file_delivery_cache_entries LIMIT 1");
        }

        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(10)) {
            List<Future<FileShareStore.ShareResolution>> futures = IntStream.range(0, 10)
                .mapToObj(index -> executor.submit(() -> resolve(
                    repository, transactions,
                    resolutionRecord(cacheId, fileId, revisionId, index), start
                )))
                .toList();
            start.countDown();
            List<FileShareStore.ShareResolution> results = futures.stream()
                .map(FileShareRepositoryMysqlIntegrationTest::get)
                .toList();

            assertThat(results).extracting(result -> result.share().shareUuid())
                .containsOnly(results.getFirst().share().shareUuid());
            assertThat(results).filteredOn(FileShareStore.ShareResolution::reused).hasSize(9);
        }

        try (Connection connection = connection(url)) {
            assertThat(queryLong(connection, """
                SELECT COUNT(*) FROM data_file_share_grants
                 WHERE created_by = 1 AND project_id = 1
                   AND file_id = %d AND revision_id = %d
                   AND state IN ('ACTIVE', 'PENDING_CACHE') AND deleted = 0
                """.formatted(fileId, revisionId))).isEqualTo(1L);
            assertThat(queryLong(connection, """
                SELECT COUNT(*) FROM data_file_share_grants
                 WHERE created_by = 1 AND project_id = 1
                   AND file_id = %d AND revision_id = %d
                   AND state = 'REVOKED' AND deleted = 0
                """.formatted(fileId, revisionId))).isEqualTo(1L);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "FILE_DELIVERY_V91_RUNTIME_URL", matches = ".+")
    void replacementRollbackKeepsThePreviousShareAndSessionsActive() throws Exception {
        String url = required("FILE_DELIVERY_V91_RUNTIME_URL");
        Flyway.configure()
            .dataSource(url, username(), password())
            .locations("classpath:db/migration")
            .cleanDisabled(true)
            .load()
            .migrate();
        try (Connection connection = connection(url)) {
            createFixture(connection);
        }
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            url, username(), password()
        );
        FileShareRepository repository = new FileShareRepository(
            new NamedParameterJdbcTemplate(dataSource)
        );
        TransactionTemplate transactions = new TransactionTemplate(
            new DataSourceTransactionManager(dataSource)
        );
        long cacheId;
        long fileId;
        long revisionId;
        try (Connection connection = connection(url)) {
            cacheId = queryLong(connection,
                "SELECT id FROM data_file_delivery_cache_entries LIMIT 1");
            fileId = queryLong(connection,
                "SELECT file_id FROM data_file_delivery_cache_entries LIMIT 1");
            revisionId = queryLong(connection,
                "SELECT revision_id FROM data_file_delivery_cache_entries LIMIT 1");
        }
        FileShareStore.CreateShareRecord duplicateToken = replacementRecord(
            cacheId, fileId, revisionId, "b", "7"
        );

        assertThatThrownBy(() -> transactions.execute(status ->
            repository.replaceActive(duplicateToken)
        )).isInstanceOf(RuntimeException.class);

        try (Connection connection = connection(url)) {
            assertThat(queryLong(connection, """
                SELECT COUNT(*) FROM data_file_share_grants
                 WHERE state = 'ACTIVE' AND deleted = 0
                """)).isEqualTo(1L);
            assertThat(queryLong(connection, """
                SELECT COUNT(*) FROM data_file_share_access_sessions
                 WHERE state = 'VERIFIED' AND deleted = 0
                """)).isEqualTo(1L);
            assertThat(queryLong(connection, """
                SELECT COUNT(*) FROM data_file_share_download_sessions
                 WHERE state = 'ACTIVE' AND deleted = 0
                """)).isEqualTo(1L);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "FILE_DELIVERY_V91_RUNTIME_URL", matches = ".+")
    void concurrentSuccessfulRangesCountOneDownloadSessionOnlyOnce() throws Exception {
        String url = required("FILE_DELIVERY_V91_RUNTIME_URL");
        Flyway.configure()
            .dataSource(url, username(), password())
            .locations("classpath:db/migration")
            .cleanDisabled(true)
            .load()
            .migrate();
        try (Connection connection = connection(url)) {
            createFixture(connection);
        }

        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            url, username(), password()
        );
        FileShareRepository repository = new FileShareRepository(
            new NamedParameterJdbcTemplate(dataSource)
        );
        TransactionTemplate transactions = new TransactionTemplate(
            new DataSourceTransactionManager(dataSource)
        );
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            List<Future<FileShareStore.DownloadIssue>> results = List.of(
                executor.submit(() -> record(repository, transactions, start)),
                executor.submit(() -> record(repository, transactions, start))
            );
            start.countDown();
            List<FileShareStore.DownloadIssue> issues = results.stream()
                .map(FileShareRepositoryMysqlIntegrationTest::get)
                .toList();
            assertThat(issues).extracting(FileShareStore.DownloadIssue::counted)
                .containsExactlyInAnyOrder(true, false);
        }

        try (Connection connection = connection(url)) {
            assertThat(queryLong(connection,
                "SELECT used_downloads FROM data_file_share_grants LIMIT 1"))
                .isEqualTo(1L);
            assertThat(queryLong(connection, """
                SELECT successful_bytes FROM data_file_share_download_sessions LIMIT 1
                """)).isEqualTo(2048L);
        }
        assertThatThrownBy(() -> repository.recordSuccessfulDownload(
            DOWNLOAD_DIGEST, "f".repeat(64), 1024L, NOW
        )).isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "FILE_DELIVERY_V91_RUNTIME_URL", matches = ".+")
    void concurrentSignedUrlIssuanceReservesOneCountAndReusesOneSession() throws Exception {
        String url = required("FILE_DELIVERY_V91_RUNTIME_URL");
        Flyway.configure()
            .dataSource(url, username(), password())
            .locations("classpath:db/migration")
            .cleanDisabled(true)
            .load()
            .migrate();
        try (Connection connection = connection(url)) {
            createFixture(connection);
        }
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            url, username(), password()
        );
        FileShareRepository repository = new FileShareRepository(
            new NamedParameterJdbcTemplate(dataSource)
        );
        TransactionTemplate transactions = new TransactionTemplate(
            new DataSourceTransactionManager(dataSource)
        );
        long shareId;
        long accessId;
        try (Connection connection = connection(url)) {
            shareId = queryLong(connection, "SELECT id FROM data_file_share_grants LIMIT 1");
            accessId = queryLong(connection, "SELECT id FROM data_file_share_access_sessions LIMIT 1");
        }
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            List<Future<FileShareStore.DownloadReservation>> results = List.of(
                executor.submit(() -> reserve(
                    repository, transactions, shareId, accessId,
                    "1".repeat(64), "sealed-a", start
                )),
                executor.submit(() -> reserve(
                    repository, transactions, shareId, accessId,
                    "2".repeat(64), "sealed-b", start
                ))
            );
            start.countDown();
            List<FileShareStore.DownloadReservation> reservations = results.stream()
                .map(FileShareRepositoryMysqlIntegrationTest::get)
                .toList();
            assertThat(reservations).extracting(FileShareStore.DownloadReservation::newlyIssued)
                .containsExactlyInAnyOrder(true, false);
            assertThat(reservations).extracting(FileShareStore.DownloadReservation::signedUrlEnvelope)
                .containsOnly(reservations.getFirst().signedUrlEnvelope());
        }
        try (Connection connection = connection(url)) {
            assertThat(queryLong(connection,
                "SELECT used_downloads FROM data_file_share_grants LIMIT 1"))
                .isEqualTo(1L);
            assertThat(queryLong(connection, """
                SELECT COUNT(*) FROM data_file_share_download_sessions
                 WHERE count_key_digest = REPEAT('9', 64)
                   AND counted_download = 1
                   AND issuance_mode = 'SIGNED_URL_ISSUED'
                """)).isEqualTo(1L);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "FILE_DELIVERY_V91_RUNTIME_URL", matches = ".+")
    void exhaustedShareReusesItsExistingIdempotentSessionButRejectsANewKey() throws Exception {
        String url = required("FILE_DELIVERY_V91_RUNTIME_URL");
        Flyway.configure()
            .dataSource(url, username(), password())
            .locations("classpath:db/migration")
            .cleanDisabled(true)
            .load()
            .migrate();
        try (Connection connection = connection(url)) {
            createFixture(connection);
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("""
                    UPDATE data_file_share_grants SET max_downloads = 1
                    """);
            }
        }
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            url, username(), password()
        );
        FileShareRepository repository = new FileShareRepository(
            new NamedParameterJdbcTemplate(dataSource)
        );
        TransactionTemplate transactions = new TransactionTemplate(
            new DataSourceTransactionManager(dataSource)
        );
        long shareId;
        long accessId;
        try (Connection connection = connection(url)) {
            shareId = queryLong(connection, "SELECT id FROM data_file_share_grants LIMIT 1");
            accessId = queryLong(connection,
                "SELECT id FROM data_file_share_access_sessions LIMIT 1");
        }

        FileShareStore.DownloadReservation first = transactions.execute(status ->
            repository.issueDownload(
                shareId, accessId, "1".repeat(64), "9".repeat(64),
                "sealed-first", NOW.plusSeconds(300), NOW
            )
        );
        FileShareStore.DownloadReservation retry = transactions.execute(status ->
            repository.issueDownload(
                shareId, accessId, "2".repeat(64), "9".repeat(64),
                "sealed-retry", NOW.plusSeconds(300), NOW
            )
        );

        assertThat(first.newlyIssued()).isTrue();
        assertThat(retry.newlyIssued()).isFalse();
        assertThat(retry.signedUrlEnvelope()).isEqualTo(first.signedUrlEnvelope());
        assertThat(retry.remainingDownloads()).isZero();
        assertThatThrownBy(() -> transactions.execute(status ->
            repository.issueDownload(
                shareId, accessId, "3".repeat(64), "8".repeat(64),
                "sealed-new", NOW.plusSeconds(300), NOW
            )
        )).isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class)
            .extracting(exception ->
                ((com.zhuoyu.delivery.shared.exception.BusinessException) exception).getCode())
            .isEqualTo("SHARE_DOWNLOADS_EXHAUSTED");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "FILE_DELIVERY_V91_RUNTIME_URL", matches = ".+")
    void concurrentInternalDownloadIssuanceReusesOneEncryptedSession() throws Exception {
        String url = required("FILE_DELIVERY_V91_RUNTIME_URL");
        Flyway.configure()
            .dataSource(url, username(), password())
            .locations("classpath:db/migration")
            .cleanDisabled(true)
            .load()
            .migrate();
        try (Connection connection = connection(url)) {
            createFixture(connection);
        }
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            url, username(), password()
        );
        InternalDownloadSessionRepository repository = new InternalDownloadSessionRepository(
            new NamedParameterJdbcTemplate(dataSource)
        );
        TransactionTemplate transactions = new TransactionTemplate(
            new DataSourceTransactionManager(dataSource)
        );
        long cacheId;
        long fileId;
        long revisionId;
        long revisionObjectId;
        long objectVersionId;
        try (Connection connection = connection(url)) {
            cacheId = queryLong(connection,
                "SELECT id FROM data_file_delivery_cache_entries LIMIT 1");
            fileId = queryLong(connection,
                "SELECT file_id FROM data_file_delivery_cache_entries LIMIT 1");
            revisionId = queryLong(connection,
                "SELECT revision_id FROM data_file_delivery_cache_entries LIMIT 1");
            revisionObjectId = queryLong(connection,
                "SELECT source_revision_object_id FROM data_file_delivery_cache_entries LIMIT 1");
            objectVersionId = queryLong(connection,
                "SELECT source_object_version_id FROM data_file_delivery_cache_entries LIMIT 1");
        }
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            List<Future<InternalDownloadSessionStore.Reservation>> results = List.of(
                executor.submit(() -> reserveInternal(
                    repository, transactions, cacheId, fileId, revisionId,
                    revisionObjectId, objectVersionId, "3".repeat(64), "sealed-1", start
                )),
                executor.submit(() -> reserveInternal(
                    repository, transactions, cacheId, fileId, revisionId,
                    revisionObjectId, objectVersionId, "4".repeat(64), "sealed-2", start
                ))
            );
            start.countDown();
            List<InternalDownloadSessionStore.Reservation> reservations = results.stream()
                .map(FileShareRepositoryMysqlIntegrationTest::get)
                .toList();
            assertThat(reservations)
                .extracting(InternalDownloadSessionStore.Reservation::newlyIssued)
                .containsExactlyInAnyOrder(true, false);
            assertThat(reservations)
                .extracting(InternalDownloadSessionStore.Reservation::signedUrlEnvelope)
                .containsOnly(reservations.getFirst().signedUrlEnvelope());
        }
        try (Connection connection = connection(url)) {
            assertThat(queryLong(connection, """
                SELECT COUNT(*) FROM data_file_delivery_internal_download_sessions
                 WHERE idempotency_key_digest = REPEAT('8', 64)
                   AND state = 'ACTIVE' AND deleted = 0
                """)).isEqualTo(1L);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "FILE_DELIVERY_V91_RUNTIME_URL", matches = ".+")
    void internalIdempotencyCannotReuseAReservationFromAnotherExactSource() throws Exception {
        String url = required("FILE_DELIVERY_V91_RUNTIME_URL");
        Flyway.configure()
            .dataSource(url, username(), password())
            .locations("classpath:db/migration")
            .cleanDisabled(true)
            .load()
            .migrate();
        try (Connection connection = connection(url)) {
            createFixture(connection);
        }
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            url, username(), password()
        );
        InternalDownloadSessionRepository repository = new InternalDownloadSessionRepository(
            new NamedParameterJdbcTemplate(dataSource)
        );
        TransactionTemplate transactions = new TransactionTemplate(
            new DataSourceTransactionManager(dataSource)
        );
        long oldCacheId;
        long fileId;
        long revisionId;
        long oldRevisionObjectId;
        long oldObjectVersionId;
        try (Connection connection = connection(url)) {
            oldCacheId = queryLong(connection,
                "SELECT id FROM data_file_delivery_cache_entries LIMIT 1");
            fileId = queryLong(connection,
                "SELECT file_id FROM data_file_delivery_cache_entries LIMIT 1");
            revisionId = queryLong(connection,
                "SELECT revision_id FROM data_file_delivery_cache_entries LIMIT 1");
            oldRevisionObjectId = queryLong(connection,
                "SELECT source_revision_object_id FROM data_file_delivery_cache_entries LIMIT 1");
            oldObjectVersionId = queryLong(connection,
                "SELECT source_object_version_id FROM data_file_delivery_cache_entries LIMIT 1");
        }
        InternalDownloadSessionStore.IssueCommand oldSource = internalCommand(
            oldCacheId, fileId, revisionId, oldRevisionObjectId, oldObjectVersionId,
            "a".repeat(64), "5".repeat(64), "sealed-old"
        );
        transactions.executeWithoutResult(status -> repository.issue(oldSource));

        ExactSource replacement;
        try (Connection connection = connection(url)) {
            replacement = createReplacementCache(connection, fileId, revisionId);
        }
        InternalDownloadSessionStore.IssueCommand newSource = internalCommand(
            replacement.cacheId(), fileId, revisionId, replacement.revisionObjectId(),
            replacement.objectVersionId(), "b".repeat(64), "6".repeat(64), "sealed-new"
        );

        assertThatThrownBy(() -> transactions.executeWithoutResult(
            status -> repository.issue(newSource)
        )).isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class)
            .hasMessageContaining("失效");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "FILE_DELIVERY_V91_RUNTIME_URL", matches = ".+")
    void quotaEvictionCannotClaimACacheWithAnActiveInternalDownload() throws Exception {
        String url = required("FILE_DELIVERY_V91_RUNTIME_URL");
        Flyway.configure()
            .dataSource(url, username(), password())
            .locations("classpath:db/migration")
            .cleanDisabled(true)
            .load()
            .migrate();
        try (Connection connection = connection(url)) {
            createFixture(connection);
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("""
                    UPDATE data_file_share_grants SET state = 'REVOKED'
                    """);
            }
        }
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            url, username(), password()
        );
        NamedParameterJdbcTemplate jdbc = new NamedParameterJdbcTemplate(dataSource);
        InternalDownloadSessionRepository sessions = new InternalDownloadSessionRepository(jdbc);
        FileDeliveryQuotaRepository quota = new FileDeliveryQuotaRepository(jdbc);
        TransactionTemplate transactions = new TransactionTemplate(
            new DataSourceTransactionManager(dataSource)
        );
        long cacheId;
        long fileId;
        long revisionId;
        long revisionObjectId;
        long objectVersionId;
        try (Connection connection = connection(url)) {
            cacheId = queryLong(connection,
                "SELECT id FROM data_file_delivery_cache_entries LIMIT 1");
            fileId = queryLong(connection,
                "SELECT file_id FROM data_file_delivery_cache_entries LIMIT 1");
            revisionId = queryLong(connection,
                "SELECT revision_id FROM data_file_delivery_cache_entries LIMIT 1");
            revisionObjectId = queryLong(connection,
                "SELECT source_revision_object_id FROM data_file_delivery_cache_entries LIMIT 1");
            objectVersionId = queryLong(connection,
                "SELECT source_object_version_id FROM data_file_delivery_cache_entries LIMIT 1");
        }
        transactions.executeWithoutResult(status -> sessions.issue(internalCommand(
            cacheId, fileId, revisionId, revisionObjectId, objectVersionId,
            "a".repeat(64), "7".repeat(64), "sealed-active"
        )));

        assertThat(quota.claimEvictions(4096L, NOW, 10)).isEmpty();
    }

    private static FileShareStore.DownloadReservation reserve(
        FileShareRepository repository,
        TransactionTemplate transactions,
        long shareId,
        long accessId,
        String sessionDigest,
        String envelope,
        CountDownLatch start
    ) throws Exception {
        start.await();
        return transactions.execute(status -> repository.issueDownload(
            shareId, accessId, sessionDigest, "9".repeat(64), envelope,
            NOW.plusSeconds(300), NOW
        ));
    }

    private static FileShareStore.DownloadIssue record(
        FileShareRepository repository,
        TransactionTemplate transactions,
        CountDownLatch start
    ) throws Exception {
        start.await();
        return transactions.execute(status -> repository.recordSuccessfulDownload(
            DOWNLOAD_DIGEST, FINGERPRINT_DIGEST, 1024L, NOW
        ));
    }

    private static InternalDownloadSessionStore.Reservation reserveInternal(
        InternalDownloadSessionRepository repository,
        TransactionTemplate transactions,
        long cacheId,
        long fileId,
        long revisionId,
        long revisionObjectId,
        long objectVersionId,
        String sessionDigest,
        String envelope,
        CountDownLatch start
    ) throws Exception {
        start.await();
        return transactions.execute(status -> repository.issue(
            new InternalDownloadSessionStore.IssueCommand(
                cacheId, 1L, fileId, revisionId, revisionObjectId, objectVersionId,
                "a".repeat(64), 1L, "DATAHUB", "8".repeat(64),
                sessionDigest, envelope, NOW.plusSeconds(300), NOW
            )
        ));
    }

    private static FileShareStore.ShareSnapshot replace(
        FileShareRepository repository,
        TransactionTemplate transactions,
        FileShareStore.CreateShareRecord record,
        CountDownLatch start
    ) throws Exception {
        start.await();
        return transactions.execute(status -> repository.replaceActive(record));
    }

    private static FileShareStore.ShareResolution resolve(
        FileShareRepository repository,
        TransactionTemplate transactions,
        FileShareStore.CreateShareRecord record,
        CountDownLatch start
    ) throws Exception {
        start.await();
        return transactions.execute(status -> repository.resolveActive(record, NOW));
    }

    private static FileShareStore.CreateShareRecord resolutionRecord(
        long cacheId,
        long fileId,
        long revisionId,
        int ordinal
    ) {
        return new FileShareStore.CreateShareRecord(
            UUID.randomUUID(), "%064x".formatted(ordinal + 100), "%064x".formatted(ordinal + 200),
            "encrypted-code-" + ordinal, "nonce-value-" + ordinal, "v1",
            cacheId, 1L, fileId, revisionId, "a".repeat(64),
            "of_runtime", "or_runtime", 1L, "MOBILE", "share-runtime.pdf",
            4096L, "application/pdf", Instant.parse("2030-01-01T00:00:00Z"),
            2, "ACTIVE"
        );
    }

    private static FileShareStore.CreateShareRecord replacementRecord(
        long cacheId,
        long fileId,
        long revisionId,
        String tokenCharacter,
        String codeCharacter
    ) {
        return new FileShareStore.CreateShareRecord(
            UUID.randomUUID(), tokenCharacter.repeat(64), codeCharacter.repeat(64),
            cacheId, 1L, fileId, revisionId, "a".repeat(64),
            "of_runtime", "or_runtime", 1L, "MOBILE", "share-runtime.pdf",
            4096L, "application/pdf", Instant.parse("2030-01-01T00:00:00Z"),
            2, "ACTIVE"
        );
    }

    private static InternalDownloadSessionStore.IssueCommand internalCommand(
        long cacheId,
        long fileId,
        long revisionId,
        long revisionObjectId,
        long objectVersionId,
        String checksum,
        String sessionDigest,
        String envelope
    ) {
        return new InternalDownloadSessionStore.IssueCommand(
            cacheId, 1L, fileId, revisionId, revisionObjectId, objectVersionId,
            checksum, 1L, "DATAHUB", "8".repeat(64), sessionDigest, envelope,
            NOW.plusSeconds(300), NOW
        );
    }

    private static ExactSource createReplacementCache(
        Connection connection,
        long fileId,
        long revisionId
    ) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.executeUpdate("""
                INSERT INTO data_storage_objects (
                    provider, bucket, object_key, object_version, checksum,
                    content_type, size_bytes, storage_state, migration_status
                ) VALUES (
                    'MINIO', 'isolated', 'share-runtime-replacement',
                    'opaque-version-replacement', REPEAT('b', 64),
                    'application/pdf', 4096, 'OBJECT_STORED', 'NOT_REQUIRED'
                )
                """);
            long storageObjectId = queryLong(connection, "SELECT LAST_INSERT_ID()");
            statement.executeUpdate("""
                INSERT INTO data_file_object_versions (
                    file_id, storage_object_id, version_no, active, storage_state,
                    migration_status, checksum, content_type, size_bytes
                ) VALUES (
                    %d, %d, 'V2', 0, 'OBJECT_STORED', 'COMPLETED',
                    REPEAT('b', 64), 'application/pdf', 4096
                )
                """.formatted(fileId, storageObjectId));
            long objectVersionId = queryLong(connection, "SELECT LAST_INSERT_ID()");
            statement.executeUpdate("""
                INSERT INTO data_file_revision_objects (
                    project_id, file_id, revision_id, object_version_id,
                    binding_type, current_read, created_by
                ) VALUES (1, %d, %d, %d, 'UPLOAD_SOURCE', 0, 1)
                """.formatted(fileId, revisionId, objectVersionId));
            long revisionObjectId = queryLong(connection, "SELECT LAST_INSERT_ID()");
            statement.executeUpdate("""
                INSERT INTO data_file_delivery_cache_entries (
                    cache_uuid, project_id, file_id, revision_id,
                    source_revision_object_id, source_object_version_id,
                    source_checksum, source_size_bytes, source_mime_type,
                    requested_by, provider_object_ref, state, uploaded_bytes
                ) VALUES (
                    '00000000-0000-0000-0000-000000000092', 1, %d, %d,
                    %d, %d, REPEAT('b', 64), 4096, 'application/pdf', 1,
                    'isolated/v2/runtime', 'READY', 4096
                )
                """.formatted(fileId, revisionId, revisionObjectId, objectVersionId));
            long cacheId = queryLong(connection, "SELECT LAST_INSERT_ID()");
            return new ExactSource(cacheId, revisionObjectId, objectVersionId);
        }
    }

    private record ExactSource(
        long cacheId,
        long revisionObjectId,
        long objectVersionId
    ) {
    }

    private static <T> T get(Future<T> future) {
        try {
            return future.get();
        } catch (Exception exception) {
            throw new AssertionError(exception);
        }
    }

    private static void createFixture(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            clearFixture(statement);
            statement.executeUpdate("""
                INSERT INTO data_file_resources (
                    project_id, original_name, file_kind, mime_type, size_bytes,
                    storage_uri, version_no, process_status
                ) VALUES (
                    1, 'share-runtime.pdf', 'DOCUMENT', 'application/pdf', 4096,
                    'object://isolated-share-runtime', 'V1', 'READY'
                )
                """);
            long fileId = queryLong(connection, "SELECT LAST_INSERT_ID()");
            statement.executeUpdate("""
                INSERT INTO data_storage_objects (
                    provider, bucket, object_key, object_version, checksum,
                    content_type, size_bytes, storage_state, migration_status
                ) VALUES (
                    'MINIO', 'isolated', 'share-runtime', 'opaque-version', REPEAT('a', 64),
                    'application/pdf', 4096, 'OBJECT_STORED', 'NOT_REQUIRED'
                )
                """);
            long storageObjectId = queryLong(connection, "SELECT LAST_INSERT_ID()");
            statement.executeUpdate("""
                INSERT INTO data_file_object_versions (
                    file_id, storage_object_id, version_no, active, storage_state,
                    migration_status, checksum, content_type, size_bytes
                ) VALUES (
                    %d, %d, 'V1', 1, 'OBJECT_STORED', 'COMPLETED',
                    REPEAT('a', 64), 'application/pdf', 4096
                )
                """.formatted(fileId, storageObjectId));
            long objectVersionId = queryLong(connection, "SELECT LAST_INSERT_ID()");
            statement.executeUpdate("""
                INSERT INTO data_file_revisions (
                    project_id, file_id, revision_no, version_label,
                    source_upload_session_id, original_name, mime_type, size_bytes,
                    checksum, status, uploaded_by
                ) VALUES (
                    1, %d, 1, 'V1', 'file-share-runtime', 'share-runtime.pdf',
                    'application/pdf', 4096, REPEAT('a', 64), 'READY', 1
                )
                """.formatted(fileId));
            long revisionId = queryLong(connection, "SELECT LAST_INSERT_ID()");
            statement.executeUpdate("""
                UPDATE data_file_resources SET current_revision_id = %d WHERE id = %d
                """.formatted(revisionId, fileId));
            statement.executeUpdate("""
                INSERT INTO data_file_revision_objects (
                    project_id, file_id, revision_id, object_version_id,
                    binding_type, current_read, created_by
                ) VALUES (1, %d, %d, %d, 'UPLOAD_SOURCE', 1, 1)
                """.formatted(fileId, revisionId, objectVersionId));
            long revisionObjectId = queryLong(connection, "SELECT LAST_INSERT_ID()");
            statement.executeUpdate("""
                INSERT INTO data_file_delivery_cache_entries (
                    cache_uuid, project_id, file_id, revision_id,
                    source_revision_object_id, source_object_version_id,
                    source_checksum, source_size_bytes, source_mime_type,
                    requested_by, provider_object_ref, state, uploaded_bytes
                ) VALUES (
                    '00000000-0000-0000-0000-000000000091', 1, %d, %d,
                    %d, %d, REPEAT('a', 64), 4096, 'application/pdf', 1,
                    'isolated/v1/runtime', 'READY', 4096
                )
                """.formatted(fileId, revisionId, revisionObjectId, objectVersionId));
            long cacheId = queryLong(connection, "SELECT LAST_INSERT_ID()");
            statement.executeUpdate("""
                INSERT INTO data_file_share_grants (
                    share_uuid, public_token_digest, extract_code_digest,
                    cache_entry_id, project_id, file_id, revision_id, source_checksum,
                    opaque_file_id, opaque_revision_id, created_by, source_client,
                    file_name, size_bytes, mime_type,
                    requested_expiry_days, preparation_deadline_at, activated_at, expires_at,
                    max_downloads, used_downloads, state, created_at
                ) VALUES (
                    '00000000-0000-0000-0000-000000000191', REPEAT('b', 64),
                    REPEAT('c', 64), %d, 1, %d, %d, REPEAT('a', 64),
                    'of_runtime', 'or_runtime', 1, 'MOBILE', 'share-runtime.pdf',
                    4096, 'application/pdf', 1,
                    DATE_ADD(CURRENT_TIMESTAMP, INTERVAL 1 DAY), CURRENT_TIMESTAMP,
                    DATE_ADD(CURRENT_TIMESTAMP, INTERVAL 1 DAY), 2, 0, 'ACTIVE',
                    CURRENT_TIMESTAMP
                )
                """.formatted(cacheId, fileId, revisionId));
            long shareId = queryLong(connection, "SELECT LAST_INSERT_ID()");
            statement.executeUpdate("""
                INSERT INTO data_file_share_access_sessions (
                    share_grant_id, session_digest, recipient_fingerprint_digest,
                    expires_at, state
                ) VALUES (%d, REPEAT('1', 64), REPEAT('e', 64),
                    DATE_ADD(CURRENT_TIMESTAMP, INTERVAL 1 DAY), 'VERIFIED')
                """.formatted(shareId));
            long accessId = queryLong(connection, "SELECT LAST_INSERT_ID()");
            statement.executeUpdate("""
                INSERT INTO data_file_share_download_sessions (
                    share_grant_id, access_session_id, download_session_digest,
                    count_key_digest, expires_at, state
                ) VALUES (%d, %d, REPEAT('d', 64), REPEAT('f', 64),
                    DATE_ADD(CURRENT_TIMESTAMP, INTERVAL 1 DAY), 'ACTIVE')
                """.formatted(shareId, accessId));
        }
    }

    private static void clearFixture(Statement statement) throws SQLException {
        statement.executeUpdate("DELETE FROM data_file_delivery_internal_download_sessions");
        statement.executeUpdate("DELETE FROM data_file_share_download_sessions");
        statement.executeUpdate("DELETE FROM data_file_share_access_sessions");
        statement.executeUpdate("DELETE FROM data_file_share_grants");
        statement.executeUpdate("DELETE FROM data_file_delivery_cache_attempts");
        statement.executeUpdate("DELETE FROM data_file_delivery_cache_entries");
        statement.executeUpdate("DELETE FROM data_file_revision_objects");
        statement.executeUpdate("""
            UPDATE data_file_resources
               SET current_revision_id = NULL
             WHERE project_id = 1
               AND storage_uri LIKE 'object://isolated-share-runtime%'
            """);
        statement.executeUpdate("DELETE FROM data_file_revisions");
        statement.executeUpdate("DELETE FROM data_file_object_versions");
        statement.executeUpdate("""
            DELETE FROM data_storage_objects
             WHERE provider = 'MINIO'
               AND bucket = 'isolated'
               AND object_key LIKE 'share-runtime%'
            """);
        statement.executeUpdate("""
            DELETE FROM data_file_resources
             WHERE project_id = 1
               AND storage_uri LIKE 'object://isolated-share-runtime%'
            """);
    }

    private static Connection connection(String url) throws SQLException {
        return DriverManager.getConnection(url, username(), password());
    }

    private static long queryLong(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            if (!result.next()) {
                throw new SQLException("query returned no rows");
            }
            return result.getLong(1);
        }
    }

    private static String username() {
        return required("FILE_DELIVERY_V91_USERNAME");
    }

    private static String password() {
        return required("FILE_DELIVERY_V91_PASSWORD");
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }
}
