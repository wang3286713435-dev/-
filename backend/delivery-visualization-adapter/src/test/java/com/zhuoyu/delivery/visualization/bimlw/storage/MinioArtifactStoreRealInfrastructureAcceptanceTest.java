package com.zhuoyu.delivery.visualization.bimlw.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.storage.StorageProperties;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.visualization.bimlw.artifact.BimArtifactExpectedSource;
import com.zhuoyu.delivery.visualization.bimlw.artifact.BimArtifactPackageReader;
import com.zhuoyu.delivery.visualization.bimlw.artifact.VerifiedBimArtifactPackage;
import com.zhuoyu.delivery.visualization.bimlw.port.ArtifactStorePort;
import io.minio.BucketExistsArgs;
import io.minio.GetBucketVersioningArgs;
import io.minio.GetObjectArgs;
import io.minio.ListObjectsArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.SetBucketVersioningArgs;
import io.minio.StatObjectArgs;
import io.minio.StatObjectResponse;
import io.minio.messages.Item;
import io.minio.messages.VersioningConfiguration;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

/**
 * Opt-in, destructive acceptance for one disposable MySQL schema and one
 * disposable, versioned MinIO bucket. It is skipped unless every acceptance
 * environment variable is present. Never point these variables at a shared
 * service.
 */
class MinioArtifactStoreRealInfrastructureAcceptanceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String OBJECT_PREFIX = "bim-lw/isolation/";

    @Test
    @Timeout(600)
    void publishesOneExactMainPackageAndRetriesCleanupOfTheOther()
        throws Exception {
        AcceptanceEnvironment environment = AcceptanceEnvironment.fromEnv();
        assumeTrue(environment != null, "real isolated acceptance not enabled");
        environment.requireDisposable();

        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            environment.mysqlUrl(),
            environment.mysqlUser(),
            environment.mysqlPassword()
        );
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        recreateLedger(jdbc);

        MinioClient minio = MinioClient.builder()
            .endpoint(environment.minioEndpoint())
            .credentials(
                environment.minioAccessKey(),
                environment.minioSecretKey()
            )
            .build();
        prepareVersionedBucket(minio, environment.minioBucket());

        StorageProperties properties = storageProperties(environment);
        DataSourceTransactionManager transactionManager =
            new DataSourceTransactionManager(dataSource);
        StorageService target = new StorageService(
            properties,
            new NamedParameterJdbcTemplate(dataSource),
            transactionManager
        );
        StorageService storage = transactionalProxy(target, transactionManager);
        MinioArtifactStoreAdapter adapter =
            new MinioArtifactStoreAdapter(storage);

        VerifiedPackage publishedPackage = verify(
            environment.publishedPackage()
        );
        VerifiedPackage cleanupPackage = verify(
            environment.cleanupPackage()
        );

        ArtifactStorePort.StagedArtifactSet published =
            adapter.storeVerifiedBimView(
                publishedPackage.root(),
                publishedPackage.verified()
            );
        Set<Long> publishedIds = storageObjectIds(published);
        assertThat(publishedIds).hasSize(9);
        published.markPublished();
        published.close();

        List<LedgerRow> publishedRows = ledgerRows(jdbc, publishedIds);
        assertThat(publishedRows).hasSize(9);
        assertLedgerMatchesPackage(publishedRows, publishedPackage);
        assertAuditSequences(
            jdbc,
            publishedIds,
            List.of("WRITE_INTENT", "STAGED", "COMPLETED")
        );
        assertRemoteEvidence(minio, publishedRows);
        assertObjectVersions(minio, environment.minioBucket(), 9);

        ArtifactStorePort.StagedArtifactSet cleanup =
            adapter.storeVerifiedBimView(
                cleanupPackage.root(),
                cleanupPackage.verified()
            );
        Set<Long> cleanupIds = storageObjectIds(cleanup);
        assertThat(cleanupIds)
            .hasSize(9)
            .doesNotContainAnyElementsOf(publishedIds);
        List<LedgerRow> stagedCleanupRows = ledgerRows(jdbc, cleanupIds);
        assertLedgerMatchesPackage(stagedCleanupRows, cleanupPackage);
        assertRemoteEvidence(minio, stagedCleanupRows);
        assertObjectVersions(minio, environment.minioBucket(), 18);

        stopContainer(environment.minioContainer());
        assertThatThrownBy(cleanup::close)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("cleanup failed");
        assertThat(statusCounts(jdbc, cleanupIds))
            .containsExactly(entry("CLEANUP_PENDING", 9L));
        assertAuditSequences(
            jdbc,
            cleanupIds,
            List.of("WRITE_INTENT", "STAGED", "CLEANUP_PENDING")
        );

        startContainer(environment.minioContainer());
        awaitMinio(minio, environment.minioBucket());
        cleanup.close();

        assertThat(statusCounts(jdbc, cleanupIds))
            .containsExactly(entry("CLEANED", 9L));
        assertThat(deletedCount(jdbc, cleanupIds)).isEqualTo(9);
        assertAuditSequences(
            jdbc,
            cleanupIds,
            List.of(
                "WRITE_INTENT",
                "STAGED",
                "CLEANUP_PENDING",
                "CLEANED"
            )
        );
        assertExactVersionsAbsent(minio, stagedCleanupRows);
        assertRemoteEvidence(minio, publishedRows);
        assertObjectVersions(minio, environment.minioBucket(), 9);

        ArtifactStorePort.StagedArtifactSet abandoned =
            adapter.storeVerifiedBimView(
                cleanupPackage.root(),
                cleanupPackage.verified()
            );
        Set<Long> abandonedIds = storageObjectIds(abandoned);
        List<LedgerRow> abandonedRows = ledgerRows(jdbc, abandonedIds);
        assertThat(abandonedIds).hasSize(9);
        assertRemoteEvidence(minio, abandonedRows);
        assertObjectVersions(minio, environment.minioBucket(), 18);
        backdate(jdbc, abandonedIds, Duration.ofHours(25));

        StorageService restartedRecovery = transactionalProxy(
            new StorageService(
                properties,
                new NamedParameterJdbcTemplate(dataSource),
                transactionManager
            ),
            transactionManager
        );
        assertThat(
            restartedRecovery.reconcileStaleVerifiedBimArtifactWrites(25)
        ).isEqualTo(9);
        assertThat(statusCounts(jdbc, abandonedIds))
            .containsExactly(entry("CLEANED", 9L));
        assertAuditSequences(
            jdbc,
            abandonedIds,
            List.of(
                "WRITE_INTENT",
                "STAGED",
                "CLEANUP_PENDING",
                "CLEANED"
            )
        );
        assertExactVersionsAbsent(minio, abandonedRows);
        assertRemoteEvidence(minio, publishedRows);
        assertObjectVersions(minio, environment.minioBucket(), 9);

        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("status", "PASS");
        evidence.put("bucketVersioning", "ENABLED");
        evidence.put("publishedPackage", publishedPackage.root().getFileName());
        evidence.put("publishedObjects", publishedRows.size());
        evidence.put(
            "publishedTransitions",
            "WRITE_INTENT->STAGED->COMPLETED"
        );
        evidence.put("cleanupPackage", cleanupPackage.root().getFileName());
        evidence.put("cleanupObjects", stagedCleanupRows.size());
        evidence.put(
            "cleanupTransitions",
            "WRITE_INTENT->STAGED->CLEANUP_PENDING->CLEANED"
        );
        evidence.put("remainingObjectVersions", 9);
        evidence.put("crossJvmStagedRecoveryObjects", abandonedRows.size());
        evidence.put(
            "publishedChecksums",
            publishedRows.stream()
                .map(LedgerRow::checksum)
                .sorted()
                .toList()
        );
        System.out.println(
            "BIM_LW_REAL_ARTIFACT_STORE_ACCEPTANCE="
                + JSON.writeValueAsString(evidence)
        );
    }

    private static StorageService transactionalProxy(
        StorageService target,
        DataSourceTransactionManager transactionManager
    ) {
        ProxyFactory proxy = new ProxyFactory(target);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(
            transactionManager,
            new AnnotationTransactionAttributeSource()
        ));
        return (StorageService) proxy.getProxy();
    }

    private static StorageProperties storageProperties(
        AcceptanceEnvironment environment
    ) {
        StorageProperties properties = new StorageProperties();
        StorageProperties.ObjectStorageProvider minio =
            new StorageProperties.ObjectStorageProvider();
        minio.setEnabled(true);
        minio.setEndpoint(environment.minioEndpoint());
        minio.setAccessKey(environment.minioAccessKey());
        minio.setSecretKey(environment.minioSecretKey());
        minio.setDefaultBucket(environment.minioBucket());
        properties.setMinio(minio);
        return properties;
    }

    private static void recreateLedger(JdbcTemplate jdbc) {
        jdbc.execute("DROP TABLE IF EXISTS bim_lw_artifact_status_audit");
        jdbc.execute("DROP TABLE IF EXISTS data_storage_objects");
        jdbc.execute("""
            CREATE TABLE data_storage_objects (
                id BIGINT PRIMARY KEY AUTO_INCREMENT,
                provider VARCHAR(32) NOT NULL,
                bucket VARCHAR(255) NULL,
                object_key VARCHAR(1024) NOT NULL,
                object_version VARCHAR(128) NULL,
                etag VARCHAR(255) NULL,
                checksum VARCHAR(128) NULL,
                content_type VARCHAR(255) NULL,
                size_bytes BIGINT NULL,
                source_provider VARCHAR(32) NULL,
                source_uri_digest VARCHAR(128) NULL,
                source_path_digest VARCHAR(128) NULL,
                storage_state VARCHAR(32) NOT NULL DEFAULT 'OBJECT_STORED',
                migration_status VARCHAR(32) NOT NULL DEFAULT 'NOT_REQUIRED',
                last_verified_at TIMESTAMP NULL,
                created_by BIGINT NULL,
                updated_by BIGINT NULL,
                created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
                    ON UPDATE CURRENT_TIMESTAMP,
                deleted TINYINT NOT NULL DEFAULT 0,
                delete_token BIGINT NOT NULL DEFAULT 0,
                UNIQUE KEY uk_storage_object_provider_key_token (
                    provider,
                    bucket,
                    object_key(255),
                    delete_token
                ),
                KEY idx_storage_object_migration_status (migration_status)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                COLLATE=utf8mb4_unicode_ci
            """);
        jdbc.execute("""
            CREATE TABLE bim_lw_artifact_status_audit (
                id BIGINT PRIMARY KEY AUTO_INCREMENT,
                storage_object_id BIGINT NOT NULL,
                migration_status VARCHAR(32) NOT NULL,
                event_kind VARCHAR(16) NOT NULL,
                created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                COLLATE=utf8mb4_unicode_ci
            """);
        jdbc.execute("""
            CREATE TRIGGER trg_bim_lw_artifact_insert
            AFTER INSERT ON data_storage_objects
            FOR EACH ROW
            INSERT INTO bim_lw_artifact_status_audit (
                storage_object_id,
                migration_status,
                event_kind
            ) VALUES (
                NEW.id,
                NEW.migration_status,
                'INSERT'
            )
            """);
        jdbc.execute("""
            CREATE TRIGGER trg_bim_lw_artifact_update
            AFTER UPDATE ON data_storage_objects
            FOR EACH ROW
            INSERT INTO bim_lw_artifact_status_audit (
                storage_object_id,
                migration_status,
                event_kind
            ) VALUES (
                NEW.id,
                NEW.migration_status,
                'UPDATE'
            )
            """);
    }

    private static void prepareVersionedBucket(
        MinioClient minio,
        String bucket
    ) throws Exception {
        if (!minio.bucketExists(
            BucketExistsArgs.builder().bucket(bucket).build()
        )) {
            minio.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
        }
        minio.setBucketVersioning(
            SetBucketVersioningArgs.builder()
                .bucket(bucket)
                .config(new VersioningConfiguration(
                    VersioningConfiguration.Status.ENABLED,
                    false
                ))
                .build()
        );
        VersioningConfiguration configuration = minio.getBucketVersioning(
            GetBucketVersioningArgs.builder().bucket(bucket).build()
        );
        assertThat(configuration.status())
            .isEqualTo(VersioningConfiguration.Status.ENABLED);
    }

    private static VerifiedPackage verify(Path root) throws Exception {
        JsonNode source = JSON.readTree(
            root.resolve("manifest.json").toFile()
        ).path("source");
        String checksum = source.path("checksum").asText();
        long sizeBytes = source.path("sizeBytes").asLong();
        VerifiedBimArtifactPackage verified = new BimArtifactPackageReader()
            .readAndVerify(
                root,
                new BimArtifactExpectedSource(checksum, sizeBytes)
            );
        return new VerifiedPackage(root, verified);
    }

    private static Set<Long> storageObjectIds(
        ArtifactStorePort.StagedArtifactSet staged
    ) {
        Set<Long> ids = new LinkedHashSet<>();
        ids.add(staged.manifestRef().internalStorageObjectId());
        staged.businessArtifacts().values().forEach(ref ->
            ids.add(ref.internalStorageObjectId())
        );
        return ids;
    }

    private static List<LedgerRow> ledgerRows(
        JdbcTemplate jdbc,
        Set<Long> ids
    ) {
        String placeholders = ids.stream()
            .map(ignored -> "?")
            .collect(Collectors.joining(","));
        return jdbc.query("""
            SELECT id, bucket, object_key, object_version, checksum,
                   content_type, size_bytes, migration_status, deleted
            FROM data_storage_objects
            WHERE id IN (%s)
            ORDER BY id
            """.formatted(placeholders),
            (row, ignored) -> new LedgerRow(
                row.getLong("id"),
                row.getString("bucket"),
                row.getString("object_key"),
                row.getString("object_version"),
                row.getString("checksum"),
                row.getString("content_type"),
                row.getLong("size_bytes"),
                row.getString("migration_status"),
                row.getBoolean("deleted")
            ),
            ids.toArray());
    }

    private static void assertLedgerMatchesPackage(
        List<LedgerRow> rows,
        VerifiedPackage verifiedPackage
    ) throws Exception {
        assertThat(rows).hasSize(9).allSatisfy(row -> {
            assertThat(row.bucket()).isNotBlank();
            assertThat(row.objectKey()).startsWith(OBJECT_PREFIX);
            assertThat(row.objectVersion()).isNotBlank();
            assertThat(row.checksum()).matches("[0-9a-f]{64}");
            assertThat(row.sizeBytes()).isPositive();
            assertThat(row.deleted()).isFalse();
        });
        assertThat(evidenceMultiset(rows))
            .isEqualTo(expectedEvidenceMultiset(verifiedPackage));
    }

    private static Map<String, Long> expectedEvidenceMultiset(
        VerifiedPackage verifiedPackage
    ) throws Exception {
        Map<String, Long> expected = new TreeMap<>();
        verifiedPackage.verified().artifacts().forEach(artifact ->
            increment(
                expected,
                evidenceKey(
                    artifact.checksum(),
                    artifact.mimeType(),
                    artifact.sizeBytes()
                )
            )
        );
        VerifiedBimArtifactPackage.VerifiedManifest manifest =
            verifiedPackage.verified().manifest();
        increment(
            expected,
            evidenceKey(
                manifest.checksum(),
                "application/json",
                manifest.sizeBytes()
            )
        );
        return expected;
    }

    private static Map<String, Long> evidenceMultiset(
        List<LedgerRow> rows
    ) {
        Map<String, Long> actual = new TreeMap<>();
        rows.forEach(row ->
            increment(
                actual,
                evidenceKey(
                    row.checksum(),
                    row.contentType(),
                    row.sizeBytes()
                )
            )
        );
        return actual;
    }

    private static void increment(Map<String, Long> counts, String key) {
        counts.merge(key, 1L, Long::sum);
    }

    private static String evidenceKey(
        String checksum,
        String contentType,
        long sizeBytes
    ) {
        return checksum + "|" + contentType + "|" + sizeBytes;
    }

    private static void assertRemoteEvidence(
        MinioClient minio,
        List<LedgerRow> rows
    ) throws Exception {
        for (LedgerRow row : rows) {
            StatObjectResponse stat = minio.statObject(
                StatObjectArgs.builder()
                    .bucket(row.bucket())
                    .object(row.objectKey())
                    .versionId(row.objectVersion())
                    .build()
            );
            assertThat(stat.versionId()).isEqualTo(row.objectVersion());
            assertThat(stat.size()).isEqualTo(row.sizeBytes());
            assertThat(stat.contentType()).isEqualTo(row.contentType());
            try (InputStream input = minio.getObject(
                GetObjectArgs.builder()
                    .bucket(row.bucket())
                    .object(row.objectKey())
                    .versionId(row.objectVersion())
                    .build()
            )) {
                assertThat(sha256(input)).isEqualTo(row.checksum());
            }
        }
    }

    private static void assertObjectVersions(
        MinioClient minio,
        String bucket,
        int expected
    ) throws Exception {
        List<Item> items = new ArrayList<>();
        for (var result : minio.listObjects(
            ListObjectsArgs.builder()
                .bucket(bucket)
                .prefix(OBJECT_PREFIX)
                .recursive(true)
                .includeVersions(true)
                .build()
        )) {
            items.add(result.get());
        }
        assertThat(items)
            .hasSize(expected)
            .allSatisfy(item -> {
                assertThat(item.isDeleteMarker()).isFalse();
                assertThat(item.versionId()).isNotBlank();
            });
    }

    private static void assertExactVersionsAbsent(
        MinioClient minio,
        List<LedgerRow> removed
    ) throws Exception {
        Set<String> remaining = new LinkedHashSet<>();
        for (var result : minio.listObjects(
            ListObjectsArgs.builder()
                .bucket(removed.get(0).bucket())
                .prefix(OBJECT_PREFIX)
                .recursive(true)
                .includeVersions(true)
                .build()
        )) {
            Item item = result.get();
            remaining.add(item.objectName() + "|" + item.versionId());
        }
        assertThat(remaining).doesNotContainAnyElementsOf(
            removed.stream()
                .map(row -> row.objectKey() + "|" + row.objectVersion())
                .toList()
        );
    }

    private static void assertAuditSequences(
        JdbcTemplate jdbc,
        Set<Long> ids,
        List<String> expected
    ) {
        String placeholders = ids.stream()
            .map(ignored -> "?")
            .collect(Collectors.joining(","));
        Map<Long, List<String>> sequences = jdbc.query("""
            SELECT storage_object_id, migration_status
            FROM bim_lw_artifact_status_audit
            WHERE storage_object_id IN (%s)
            ORDER BY id
            """.formatted(placeholders),
            result -> {
                Map<Long, List<String>> collected = new LinkedHashMap<>();
                while (result.next()) {
                    collected
                        .computeIfAbsent(
                            result.getLong("storage_object_id"),
                            ignored -> new ArrayList<>()
                        )
                        .add(result.getString("migration_status"));
                }
                return collected;
            },
            ids.toArray());
        assertThat(sequences).hasSize(ids.size());
        sequences.values().forEach(sequence ->
            assertThat(collapseRepeats(sequence)).containsExactlyElementsOf(
                expected
            )
        );
    }

    private static List<String> collapseRepeats(List<String> values) {
        List<String> collapsed = new ArrayList<>();
        values.forEach(value -> {
            if (
                collapsed.isEmpty()
                || !collapsed.get(collapsed.size() - 1).equals(value)
            ) {
                collapsed.add(value);
            }
        });
        return collapsed;
    }

    private static List<Map.Entry<String, Long>> statusCounts(
        JdbcTemplate jdbc,
        Set<Long> ids
    ) {
        String placeholders = ids.stream()
            .map(ignored -> "?")
            .collect(Collectors.joining(","));
        return jdbc.query("""
            SELECT migration_status, COUNT(*) AS row_count
            FROM data_storage_objects
            WHERE id IN (%s)
            GROUP BY migration_status
            ORDER BY migration_status
            """.formatted(placeholders),
            (row, ignored) -> entry(
                row.getString("migration_status"),
                row.getLong("row_count")
            ),
            ids.toArray());
    }

    private static long deletedCount(JdbcTemplate jdbc, Set<Long> ids) {
        String placeholders = ids.stream()
            .map(ignored -> "?")
            .collect(Collectors.joining(","));
        Long count = jdbc.queryForObject("""
            SELECT COUNT(*)
            FROM data_storage_objects
            WHERE id IN (%s)
              AND deleted = 1
            """.formatted(placeholders),
            Long.class,
            ids.toArray());
        return count == null ? 0 : count;
    }

    private static void backdate(
        JdbcTemplate jdbc,
        Set<Long> ids,
        Duration age
    ) {
        String placeholders = ids.stream()
            .map(ignored -> "?")
            .collect(Collectors.joining(","));
        List<Object> parameters = new ArrayList<>();
        parameters.add(Timestamp.from(Instant.now().minus(age)));
        parameters.addAll(ids);
        int updated = jdbc.update("""
            UPDATE data_storage_objects
            SET updated_at = ?
            WHERE id IN (%s)
            """.formatted(placeholders),
            parameters.toArray());
        assertThat(updated).isEqualTo(ids.size());
    }

    private static Map.Entry<String, Long> entry(String key, long value) {
        return Map.entry(key, value);
    }

    private static void stopContainer(String container) throws Exception {
        runDocker("stop", "-t", "1", container);
    }

    private static void startContainer(String container) throws Exception {
        runDocker("start", container);
    }

    private static void runDocker(String... arguments) throws Exception {
        List<String> command = new ArrayList<>();
        command.add("docker");
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command)
            .redirectErrorStream(true)
            .start();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        process.getInputStream().transferTo(output);
        int exit = process.waitFor();
        assertThat(exit)
            .as(output.toString(StandardCharsets.UTF_8))
            .isZero();
    }

    private static void awaitMinio(MinioClient minio, String bucket)
        throws Exception {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(45));
        Exception lastFailure = null;
        while (Instant.now().isBefore(deadline)) {
            try {
                if (minio.bucketExists(
                    BucketExistsArgs.builder().bucket(bucket).build()
                )) {
                    return;
                }
            } catch (Exception failure) {
                lastFailure = failure;
            }
            Thread.sleep(500);
        }
        throw new IllegalStateException(
            "isolated MinIO did not recover",
            lastFailure
        );
    }

    private static String sha256(InputStream input) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[1024 * 1024];
        int read;
        while ((read = input.read(buffer)) != -1) {
            digest.update(buffer, 0, read);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private record VerifiedPackage(
        Path root,
        VerifiedBimArtifactPackage verified
    ) {
    }

    private record LedgerRow(
        long id,
        String bucket,
        String objectKey,
        String objectVersion,
        String checksum,
        String contentType,
        long sizeBytes,
        String migrationStatus,
        boolean deleted
    ) {
    }

    private record AcceptanceEnvironment(
        String mysqlUrl,
        String mysqlUser,
        String mysqlPassword,
        String minioEndpoint,
        String minioAccessKey,
        String minioSecretKey,
        String minioBucket,
        String minioContainer,
        Path publishedPackage,
        Path cleanupPackage
    ) {

        private static AcceptanceEnvironment fromEnv() {
            Map<String, String> environment = System.getenv();
            List<String> names = List.of(
                "BIM_LW_ACCEPTANCE_MYSQL_URL",
                "BIM_LW_ACCEPTANCE_MYSQL_USER",
                "BIM_LW_ACCEPTANCE_MYSQL_PASSWORD",
                "BIM_LW_ACCEPTANCE_MINIO_ENDPOINT",
                "BIM_LW_ACCEPTANCE_MINIO_ACCESS_KEY",
                "BIM_LW_ACCEPTANCE_MINIO_SECRET_KEY",
                "BIM_LW_ACCEPTANCE_MINIO_BUCKET",
                "BIM_LW_ACCEPTANCE_MINIO_CONTAINER",
                "BIM_LW_ACCEPTANCE_PUBLISHED_PACKAGE",
                "BIM_LW_ACCEPTANCE_CLEANUP_PACKAGE"
            );
            if (names.stream().anyMatch(name ->
                environment.get(name) == null
                    || environment.get(name).isBlank()
            )) {
                return null;
            }
            return new AcceptanceEnvironment(
                environment.get("BIM_LW_ACCEPTANCE_MYSQL_URL"),
                environment.get("BIM_LW_ACCEPTANCE_MYSQL_USER"),
                environment.get("BIM_LW_ACCEPTANCE_MYSQL_PASSWORD"),
                environment.get("BIM_LW_ACCEPTANCE_MINIO_ENDPOINT"),
                environment.get("BIM_LW_ACCEPTANCE_MINIO_ACCESS_KEY"),
                environment.get("BIM_LW_ACCEPTANCE_MINIO_SECRET_KEY"),
                environment.get("BIM_LW_ACCEPTANCE_MINIO_BUCKET"),
                environment.get("BIM_LW_ACCEPTANCE_MINIO_CONTAINER"),
                Path.of(environment.get(
                    "BIM_LW_ACCEPTANCE_PUBLISHED_PACKAGE"
                )),
                Path.of(environment.get(
                    "BIM_LW_ACCEPTANCE_CLEANUP_PACKAGE"
                ))
            );
        }

        private void requireDisposable() {
            assertThat(mysqlUrl)
                .startsWith("jdbc:mysql://127.0.0.1:")
                .contains("/bim_lw_artifact_acceptance_");
            assertThat(mysqlUrl).doesNotContain(":3306/");
            assertThat(minioEndpoint)
                .startsWith("http://127.0.0.1:")
                .doesNotContain(":9000");
            assertThat(minioBucket)
                .startsWith("bim-lw-acceptance-");
            assertThat(minioContainer)
                .startsWith("bim-lw-acceptance-minio-");
            assertThat(publishedPackage).isDirectory();
            assertThat(cleanupPackage).isDirectory();
            assertThat(publishedPackage).isNotEqualTo(cleanupPackage);
        }
    }
}
