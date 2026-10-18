package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

class StorageServiceBimLwV2PublicationResolverTest {

    private static final String BATCH = "bimbatch_" + "1".repeat(64);
    private static final String ATTEMPT = "bimattempt_" + "2".repeat(64);
    private static final String COMMAND = "bimcmd_" + "3".repeat(64);
    private static final List<String> SLOTS = List.of(
        "FRAGMENTS_MODEL",
        "PROPERTIES",
        "RELATIONS",
        "COMPONENT_INDEX",
        "MODEL_METADATA",
        "QUALITY_REPORT",
        "THUMBNAIL_IMAGE",
        "PREVIEW_IMAGE",
        "MANIFEST"
    );

    @AfterEach
    void clearTransactionState() {
        TransactionSynchronizationManager.clear();
    }

    @Test
    void refusesResolutionWithoutAnActualCallerTransaction() {
        NamedParameterJdbcTemplate jdbc = mock(
            NamedParameterJdbcTemplate.class
        );
        StorageService service = new StorageService(storageProperties(), jdbc);

        assertThatThrownBy(() ->
            service.resolveVerifiedBimArtifactPublicationV2(
                BATCH,
                ATTEMPT,
                COMMAND,
                evidence()
            )
        ).isInstanceOfSatisfying(BusinessException.class, error -> {
            assertThat(error.getCode()).isEqualTo(
                "BIM_ARTIFACT_V2_PUBLICATION_TRANSACTION_REQUIRED"
            );
            assertThat(error.getMessage()).doesNotContain(
                BATCH,
                ATTEMPT,
                COMMAND,
                "bimart_",
                "bucket",
                "object_key",
                "version"
            );
        });
        verifyNoInteractions(jdbc);
    }

    @Test
    void locksAndResolvesOnlyTheExactAuthoritativeStagedNineObjects()
        throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(
            NamedParameterJdbcTemplate.class
        );
        StorageService service = new StorageService(storageProperties(), jdbc);
        List<StorageService.VerifiedBimArtifactV2PublicationEvidence>
            expected = evidence();
        stubExactRows(jdbc, expected);
        TransactionSynchronizationManager.setActualTransactionActive(true);

        List<StorageService.ResolvedVerifiedBimArtifactV2PublicationObject>
            resolved = service.resolveVerifiedBimArtifactPublicationV2(
                BATCH,
                ATTEMPT,
                COMMAND,
                expected
            );

        assertThat(resolved).hasSize(9);
        for (int index = 0; index < expected.size(); index++) {
            var evidence = expected.get(index);
            var object = resolved.get(index);
            assertThat(object.slotCode()).isEqualTo(evidence.slotCode());
            assertThat(object.artifactHandle())
                .isEqualTo(evidence.artifactHandle());
            assertThat(object.storageObjectId()).isEqualTo(10_001L + index);
            assertThat(object.checksum()).isEqualTo(evidence.checksum());
            assertThat(object.contentType()).isEqualTo(evidence.contentType());
            assertThat(object.sizeBytes()).isEqualTo(evidence.sizeBytes());
            assertThat(object.toString()).doesNotContain(
                "storageObjectId",
                Long.toString(object.storageObjectId())
            );
        }
        assertThatThrownBy(() -> resolved.clear())
            .isInstanceOf(UnsupportedOperationException.class);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<SqlParameterSource> parameters =
            ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbc).query(
            sql.capture(),
            parameters.capture(),
            any(RowMapper.class)
        );
        assertThat(sql.getValue())
            .containsIgnoringCase("FOR UPDATE")
            .contains("provider, source_provider")
            .contains("last_verified_at");
        String whereClause = sql.getValue().substring(
            sql.getValue().indexOf("WHERE"),
            sql.getValue().indexOf("ORDER BY")
        ).replaceAll("\\s+", " ").trim();
        assertThat(whereClause)
            .isEqualTo("WHERE source_uri_digest = :batchDigest")
            .doesNotContain(
                "provider =",
                "source_provider =",
                "storage_state =",
                "migration_status =",
                "deleted ="
            );
        assertThat(parameters.getValue().getValue("batchDigest"))
            .isEqualTo(batchDigest());
    }

    @ParameterizedTest
    @EnumSource(RowCorruption.class)
    void rejectsMissingExtraDuplicateSwappedOrUnverifiedRows(
        RowCorruption corruption
    ) throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(
            NamedParameterJdbcTemplate.class
        );
        StorageService service = new StorageService(storageProperties(), jdbc);
        List<StorageService.VerifiedBimArtifactV2PublicationEvidence>
            expected = evidence();
        List<ResultSet> rows = stubExactRows(jdbc, expected);
        corruption.apply(rows);
        TransactionSynchronizationManager.setActualTransactionActive(true);

        assertInvalidEvidence(() ->
            service.resolveVerifiedBimArtifactPublicationV2(
                BATCH,
                ATTEMPT,
                COMMAND,
                expected
            )
        );
    }

    @ParameterizedTest
    @EnumSource(CommandCorruption.class)
    void rejectsNonExactCommandEvidenceBeforeLockingRows(
        CommandCorruption corruption
    ) {
        NamedParameterJdbcTemplate jdbc = mock(
            NamedParameterJdbcTemplate.class
        );
        StorageService service = new StorageService(storageProperties(), jdbc);
        List<StorageService.VerifiedBimArtifactV2PublicationEvidence>
            corrupted = corruption.apply(new ArrayList<>(evidence()));
        TransactionSynchronizationManager.setActualTransactionActive(true);

        assertInvalidEvidence(() ->
            service.resolveVerifiedBimArtifactPublicationV2(
                BATCH,
                ATTEMPT,
                COMMAND,
                corrupted
            )
        );
        verifyNoInteractions(jdbc);
    }

    @Test
    void repeatedResolutionIsReadOnlyAndReturnsTheSameRows() throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(
            NamedParameterJdbcTemplate.class
        );
        StorageService service = new StorageService(storageProperties(), jdbc);
        List<StorageService.VerifiedBimArtifactV2PublicationEvidence>
            expected = evidence();
        stubExactRows(jdbc, expected);
        TransactionSynchronizationManager.setActualTransactionActive(true);

        List<StorageService.ResolvedVerifiedBimArtifactV2PublicationObject>
            first = service.resolveVerifiedBimArtifactPublicationV2(
                BATCH,
                ATTEMPT,
                COMMAND,
                expected
            );
        List<StorageService.ResolvedVerifiedBimArtifactV2PublicationObject>
            replay = service.resolveVerifiedBimArtifactPublicationV2(
                BATCH,
                ATTEMPT,
                COMMAND,
                expected
            );

        assertThat(replay).isEqualTo(first);
        verify(jdbc, times(2)).query(
            any(String.class),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        );
        verify(jdbc, never()).update(
            any(String.class),
            any(SqlParameterSource.class)
        );
    }

    @Test
    void sanitizesLedgerFailuresWithoutLeakingPhysicalCoordinates() {
        NamedParameterJdbcTemplate jdbc = mock(
            NamedParameterJdbcTemplate.class
        );
        StorageService service = new StorageService(storageProperties(), jdbc);
        when(jdbc.query(
            any(String.class),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenThrow(new IllegalStateException(
            "secret-bucket/bim-lw/v2/isolation/secret-version"
        ));
        TransactionSynchronizationManager.setActualTransactionActive(true);

        assertThatThrownBy(() ->
            service.resolveVerifiedBimArtifactPublicationV2(
                BATCH,
                ATTEMPT,
                COMMAND,
                evidence()
            )
        ).isInstanceOfSatisfying(BusinessException.class, error -> {
            assertThat(error.getCode()).isEqualTo(
                "BIM_ARTIFACT_V2_PUBLICATION_RESOLUTION_FAILED"
            );
            assertThat(error.getMessage()).doesNotContain(
                "secret-bucket",
                "bim-lw/v2/isolation",
                "secret-version",
                "SELECT",
                "source_uri_digest"
            );
            assertThat(error.getCause()).isNull();
            assertThat(error.getSuppressed()).isEmpty();
        });
    }

    @Test
    void realCallerTransactionKeepsTheNineAuthoritativeRowsLocked()
        throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL(
            "jdbc:h2:mem:bim_lw_resolver_"
                + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=250"
        );
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        createLedgerTable(jdbc);
        insertExactLedgerRows(jdbc, evidence());
        DataSourceTransactionManager transactionManager =
            new DataSourceTransactionManager(dataSource);
        StorageService service = new StorageService(
            storageProperties(),
            new NamedParameterJdbcTemplate(dataSource),
            transactionManager
        );
        TransactionTemplate transaction = new TransactionTemplate(
            transactionManager
        );
        AtomicReference<List<
            StorageService.ResolvedVerifiedBimArtifactV2PublicationObject
        >> resolved = new AtomicReference<>();

        transaction.executeWithoutResult(status -> {
            assertThat(
                TransactionSynchronizationManager.isActualTransactionActive()
            ).isTrue();
            resolved.set(service.resolveVerifiedBimArtifactPublicationV2(
                BATCH,
                ATTEMPT,
                COMMAND,
                evidence()
            ));
            assertThatThrownBy(() -> updateFromSecondConnection(dataSource))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("Timeout");
        });

        assertThat(resolved.get()).hasSize(9);
        assertThat(jdbc.update(
            "UPDATE data_storage_objects SET checksum = ? WHERE id = ?",
            "e".repeat(64),
            10_001L
        )).isEqualTo(1);
    }

    private static List<
        StorageService.VerifiedBimArtifactV2PublicationEvidence
    > evidence() {
        ArrayList<
            StorageService.VerifiedBimArtifactV2PublicationEvidence
        > evidence = new ArrayList<>();
        int ordinal = 1;
        for (String slot : SLOTS) {
            String operation = operationDigest(slot);
            evidence.add(
                new StorageService.VerifiedBimArtifactV2PublicationEvidence(
                    slot,
                    "bimart_" + operation,
                    "%064x".formatted(ordinal),
                    mimeType(slot),
                    ordinal
                )
            );
            ordinal++;
        }
        return evidence;
    }

    private static String mimeType(String slot) {
        return switch (slot) {
            case "FRAGMENTS_MODEL" ->
                "application/vnd.zhuoyu.bim.fragments";
            case "THUMBNAIL_IMAGE", "PREVIEW_IMAGE" -> "image/png";
            default -> "application/json";
        };
    }

    private static StorageProperties storageProperties() {
        StorageProperties properties = new StorageProperties();
        StorageProperties.ObjectStorageProvider minio =
            new StorageProperties.ObjectStorageProvider();
        minio.setEnabled(true);
        minio.setEndpoint("http://127.0.0.1:1");
        minio.setAccessKey("resolver-test");
        minio.setSecretKey("resolver-test-secret");
        minio.setDefaultBucket("isolated");
        properties.setMinio(minio);
        return properties;
    }

    private static String operationDigest(String slot) {
        return sha256(
            "BIM_LW_ARTIFACT_V2_SLOT\u0000"
                + BATCH
                + "\u0000"
                + ATTEMPT
                + "\u0000"
                + slot
                + "\u0000"
                + COMMAND
        );
    }

    private static String batchDigest() {
        return sha256(
            "BIM_LW_ARTIFACT_V2_BATCH\u0000"
                + BATCH
                + "\u0000"
                + ATTEMPT
        );
    }

    private static ArrayList<ResultSet> stubExactRows(
        NamedParameterJdbcTemplate jdbc,
        List<StorageService.VerifiedBimArtifactV2PublicationEvidence> evidence
    ) throws Exception {
        ArrayList<ResultSet> rows = new ArrayList<>();
        String batchDigest = batchDigest();
        for (int index = 0; index < evidence.size(); index++) {
            var expected = evidence.get(index);
            String operation = operationDigest(expected.slotCode());
            String slotPath = expected.slotCode()
                .toLowerCase(java.util.Locale.ROOT)
                .replace('_', '-');
            ResultSet row = mock(ResultSet.class);
            when(row.getLong("id")).thenReturn(10_001L + index);
            when(row.getString("provider")).thenReturn("MINIO");
            when(row.getString("source_provider"))
                .thenReturn("BIM_LW_ARTIFACT");
            when(row.getString("bucket")).thenReturn("isolated-bim-lw");
            when(row.getString("object_key")).thenReturn(
                "bim-lw/v2/isolation/"
                    + batchDigest.substring(0, 2)
                    + "/"
                    + batchDigest
                    + "/"
                    + slotPath
                    + "/"
                    + operation
            );
            when(row.getString("object_version"))
                .thenReturn("version-" + (index + 1));
            when(row.getString("checksum")).thenReturn(expected.checksum());
            when(row.getString("content_type"))
                .thenReturn(expected.contentType());
            when(row.getObject("size_bytes", Long.class))
                .thenReturn(expected.sizeBytes());
            when(row.getString("source_uri_digest"))
                .thenReturn(batchDigest);
            when(row.getString("source_path_digest"))
                .thenReturn(operation);
            when(row.getString("storage_state"))
                .thenReturn("OBJECT_STORED");
            when(row.getString("migration_status")).thenReturn("STAGED");
            when(row.getBoolean("deleted")).thenReturn(false);
            when(row.getTimestamp("last_verified_at"))
                .thenReturn(Timestamp.from(Instant.parse(
                    "2026-07-27T00:00:00Z"
                )));
            rows.add(row);
        }
        when(jdbc.query(
            any(String.class),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            RowMapper<Object> mapper = invocation.getArgument(2);
            ArrayList<Object> mapped = new ArrayList<>();
            for (int index = 0; index < rows.size(); index++) {
                mapped.add(mapper.mapRow(rows.get(index), index));
            }
            return mapped;
        });
        return rows;
    }

    private static void assertInvalidEvidence(
        org.assertj.core.api.ThrowableAssert.ThrowingCallable call
    ) {
        assertThatThrownBy(call).isInstanceOfSatisfying(
            BusinessException.class,
            error -> {
                assertThat(error.getCode()).isEqualTo(
                    "BIM_ARTIFACT_V2_PUBLICATION_EVIDENCE_INVALID"
                );
                assertThat(error.getMessage()).doesNotContain(
                    BATCH,
                    ATTEMPT,
                    COMMAND,
                    "bimart_",
                    "isolated-bim-lw",
                    "bim-lw/v2/isolation",
                    "secret-version",
                    "source_uri_digest",
                    "source_path_digest",
                    "storageObjectId",
                    "object_key"
                );
            }
        );
    }

    private static void createLedgerTable(JdbcTemplate jdbc) {
        jdbc.execute("""
            CREATE TABLE data_storage_objects (
                id BIGINT PRIMARY KEY,
                provider VARCHAR(32),
                source_provider VARCHAR(64),
                source_uri_digest VARCHAR(64),
                source_path_digest VARCHAR(64),
                bucket VARCHAR(128),
                object_key VARCHAR(512),
                object_version VARCHAR(128),
                checksum VARCHAR(64),
                content_type VARCHAR(128),
                size_bytes BIGINT,
                storage_state VARCHAR(32),
                migration_status VARCHAR(32),
                deleted BOOLEAN,
                last_verified_at TIMESTAMP
            )
            """);
    }

    private static void insertExactLedgerRows(
        JdbcTemplate jdbc,
        List<StorageService.VerifiedBimArtifactV2PublicationEvidence> evidence
    ) {
        String batchDigest = batchDigest();
        for (int index = 0; index < evidence.size(); index++) {
            var artifact = evidence.get(index);
            String operation = operationDigest(artifact.slotCode());
            String slotPath = artifact.slotCode()
                .toLowerCase(java.util.Locale.ROOT)
                .replace('_', '-');
            jdbc.update("""
                INSERT INTO data_storage_objects (
                    id, provider, source_provider,
                    source_uri_digest, source_path_digest,
                    bucket, object_key, object_version,
                    checksum, content_type, size_bytes,
                    storage_state, migration_status, deleted,
                    last_verified_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                10_001L + index,
                "MINIO",
                "BIM_LW_ARTIFACT",
                batchDigest,
                operation,
                "isolated-bim-lw",
                "bim-lw/v2/isolation/"
                    + batchDigest.substring(0, 2)
                    + "/"
                    + batchDigest
                    + "/"
                    + slotPath
                    + "/"
                    + operation,
                "version-" + (index + 1),
                artifact.checksum(),
                artifact.contentType(),
                artifact.sizeBytes(),
                "OBJECT_STORED",
                "STAGED",
                false,
                Timestamp.from(Instant.parse("2026-07-27T00:00:00Z"))
            );
        }
    }

    private static void updateFromSecondConnection(
        JdbcDataSource dataSource
    ) throws SQLException {
        try (
            Connection connection = dataSource.getConnection();
            Statement settings = connection.createStatement()
        ) {
            connection.setAutoCommit(false);
            settings.execute("SET LOCK_TIMEOUT 250");
            try (PreparedStatement update = connection.prepareStatement(
                "UPDATE data_storage_objects SET checksum = ? WHERE id = ?"
            )) {
                update.setString(1, "d".repeat(64));
                update.setLong(2, 10_001L);
                update.executeUpdate();
            } finally {
                connection.rollback();
            }
        }
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(
                    value.getBytes(StandardCharsets.UTF_8)
                )
            );
        } catch (Exception impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private enum RowCorruption {
        MISSING {
            @Override
            void apply(List<ResultSet> rows) {
                rows.removeLast();
            }
        },
        EXTRA {
            @Override
            void apply(List<ResultSet> rows) {
                rows.add(rows.getLast());
            }
        },
        EXTRA_ANOMALOUS {
            @Override
            void apply(List<ResultSet> rows) throws Exception {
                ResultSet anomaly = mock(ResultSet.class);
                when(anomaly.getLong("id")).thenReturn(99_999L);
                when(anomaly.getString("provider")).thenReturn("NAS");
                when(anomaly.getString("source_provider"))
                    .thenReturn("UNRELATED_SOURCE");
                when(anomaly.getBoolean("deleted")).thenReturn(true);
                rows.add(anomaly);
            }
        },
        DUPLICATE_STORAGE_ID {
            @Override
            void apply(List<ResultSet> rows) throws Exception {
                when(rows.get(1).getLong("id")).thenReturn(10_001L);
            }
        },
        DUPLICATE_OPERATION_DIGEST {
            @Override
            void apply(List<ResultSet> rows) throws Exception {
                when(rows.get(1).getString("source_path_digest"))
                    .thenReturn(operationDigest(SLOTS.getFirst()));
            }
        },
        SWAPPED_SLOT_BINDING {
            @Override
            void apply(List<ResultSet> rows) throws Exception {
                String firstOperation = operationDigest(SLOTS.getFirst());
                String secondOperation = operationDigest(SLOTS.get(1));
                String firstKey = rows.getFirst().getString("object_key");
                String secondKey = rows.get(1).getString("object_key");
                when(rows.getFirst().getString("source_path_digest"))
                    .thenReturn(secondOperation);
                when(rows.getFirst().getString("object_key"))
                    .thenReturn(secondKey);
                when(rows.get(1).getString("source_path_digest"))
                    .thenReturn(firstOperation);
                when(rows.get(1).getString("object_key"))
                    .thenReturn(firstKey);
            }
        },
        WRONG_BUCKET {
            @Override
            void apply(List<ResultSet> rows) throws Exception {
                when(rows.getFirst().getString("bucket"))
                    .thenReturn("secret-bucket");
            }
        },
        WRONG_PROVIDER {
            @Override
            void apply(List<ResultSet> rows) throws Exception {
                when(rows.getFirst().getString("provider"))
                    .thenReturn("S3_COMPATIBLE");
            }
        },
        WRONG_SOURCE_PROVIDER {
            @Override
            void apply(List<ResultSet> rows) throws Exception {
                when(rows.getFirst().getString("source_provider"))
                    .thenReturn("UNRELATED_SOURCE");
            }
        },
        WRONG_OBJECT_KEY {
            @Override
            void apply(List<ResultSet> rows) throws Exception {
                when(rows.getFirst().getString("object_key"))
                    .thenReturn("secret-bucket/swapped-key");
            }
        },
        NULL_OBJECT_VERSION {
            @Override
            void apply(List<ResultSet> rows) throws Exception {
                when(rows.getFirst().getString("object_version"))
                    .thenReturn(null);
            }
        },
        NULL_LAST_VERIFIED_AT {
            @Override
            void apply(List<ResultSet> rows) throws Exception {
                when(rows.getFirst().getTimestamp("last_verified_at"))
                    .thenReturn(null);
            }
        },
        WRONG_BATCH_DIGEST {
            @Override
            void apply(List<ResultSet> rows) throws Exception {
                when(rows.getFirst().getString("source_uri_digest"))
                    .thenReturn("a".repeat(64));
            }
        },
        WRONG_CHECKSUM {
            @Override
            void apply(List<ResultSet> rows) throws Exception {
                when(rows.getFirst().getString("checksum"))
                    .thenReturn("f".repeat(64));
            }
        },
        WRONG_MIME {
            @Override
            void apply(List<ResultSet> rows) throws Exception {
                when(rows.getFirst().getString("content_type"))
                    .thenReturn("application/json");
            }
        },
        WRONG_SIZE {
            @Override
            void apply(List<ResultSet> rows) throws Exception {
                when(rows.getFirst().getObject("size_bytes", Long.class))
                    .thenReturn(999L);
            }
        },
        WRONG_STORAGE_STATE {
            @Override
            void apply(List<ResultSet> rows) throws Exception {
                when(rows.getFirst().getString("storage_state"))
                    .thenReturn("PENDING");
            }
        },
        WRONG_MIGRATION_STATE {
            @Override
            void apply(List<ResultSet> rows) throws Exception {
                when(rows.getFirst().getString("migration_status"))
                    .thenReturn("COMPLETED");
            }
        },
        DELETED {
            @Override
            void apply(List<ResultSet> rows) throws Exception {
                when(rows.getFirst().getBoolean("deleted")).thenReturn(true);
            }
        };

        abstract void apply(List<ResultSet> rows) throws Exception;
    }

    private enum CommandCorruption {
        MISSING {
            @Override
            List<StorageService.VerifiedBimArtifactV2PublicationEvidence>
                apply(ArrayList<
                    StorageService.VerifiedBimArtifactV2PublicationEvidence
                > artifacts) {
                artifacts.removeLast();
                return artifacts;
            }
        },
        EXTRA {
            @Override
            List<StorageService.VerifiedBimArtifactV2PublicationEvidence>
                apply(ArrayList<
                    StorageService.VerifiedBimArtifactV2PublicationEvidence
                > artifacts) {
                artifacts.add(artifacts.getLast());
                return artifacts;
            }
        },
        DUPLICATE_SLOT {
            @Override
            List<StorageService.VerifiedBimArtifactV2PublicationEvidence>
                apply(ArrayList<
                    StorageService.VerifiedBimArtifactV2PublicationEvidence
                > artifacts) {
                artifacts.set(artifacts.size() - 1, artifacts.getFirst());
                return artifacts;
            }
        },
        LEGACY_SLOT {
            @Override
            List<StorageService.VerifiedBimArtifactV2PublicationEvidence>
                apply(ArrayList<
                    StorageService.VerifiedBimArtifactV2PublicationEvidence
                > artifacts) {
                var manifest = artifacts.getLast();
                artifacts.set(
                    artifacts.size() - 1,
                    copy(manifest, "QUICK_3D_MODEL", null, null, null)
                );
                return artifacts;
            }
        },
        SWAPPED_HANDLES {
            @Override
            List<StorageService.VerifiedBimArtifactV2PublicationEvidence>
                apply(ArrayList<
                    StorageService.VerifiedBimArtifactV2PublicationEvidence
                > artifacts) {
                var first = artifacts.getFirst();
                var second = artifacts.get(1);
                artifacts.set(
                    0,
                    copy(first, null, second.artifactHandle(), null, null)
                );
                artifacts.set(
                    1,
                    copy(second, null, first.artifactHandle(), null, null)
                );
                return artifacts;
            }
        },
        DUPLICATE_HANDLE {
            @Override
            List<StorageService.VerifiedBimArtifactV2PublicationEvidence>
                apply(ArrayList<
                    StorageService.VerifiedBimArtifactV2PublicationEvidence
                > artifacts) {
                artifacts.set(
                    1,
                    copy(
                        artifacts.get(1),
                        null,
                        artifacts.getFirst().artifactHandle(),
                        null,
                        null
                    )
                );
                return artifacts;
            }
        },
        WRONG_MANIFEST_MIME {
            @Override
            List<StorageService.VerifiedBimArtifactV2PublicationEvidence>
                apply(ArrayList<
                    StorageService.VerifiedBimArtifactV2PublicationEvidence
                > artifacts) {
                artifacts.set(
                    artifacts.size() - 1,
                    copy(artifacts.getLast(), null, null, "image/png", null)
                );
                return artifacts;
            }
        },
        WRONG_BUSINESS_MIME {
            @Override
            List<StorageService.VerifiedBimArtifactV2PublicationEvidence>
                apply(ArrayList<
                    StorageService.VerifiedBimArtifactV2PublicationEvidence
                > artifacts) {
                artifacts.set(
                    0,
                    copy(
                        artifacts.getFirst(),
                        null,
                        null,
                        "application/json",
                        null
                    )
                );
                return artifacts;
            }
        },
        MALFORMED_HANDLE {
            @Override
            List<StorageService.VerifiedBimArtifactV2PublicationEvidence>
                apply(ArrayList<
                    StorageService.VerifiedBimArtifactV2PublicationEvidence
                > artifacts) {
                artifacts.set(
                    0,
                    copy(
                        artifacts.getFirst(),
                        null,
                        "bimart_" + "f".repeat(64),
                        null,
                        null
                    )
                );
                return artifacts;
            }
        },
        MALFORMED_CHECKSUM {
            @Override
            List<StorageService.VerifiedBimArtifactV2PublicationEvidence>
                apply(ArrayList<
                    StorageService.VerifiedBimArtifactV2PublicationEvidence
                > artifacts) {
                artifacts.set(
                    0,
                    copy(artifacts.getFirst(), null, null, null, "not-sha")
                );
                return artifacts;
            }
        };

        abstract List<StorageService.VerifiedBimArtifactV2PublicationEvidence>
            apply(ArrayList<
                StorageService.VerifiedBimArtifactV2PublicationEvidence
            > artifacts);

        static StorageService.VerifiedBimArtifactV2PublicationEvidence copy(
            StorageService.VerifiedBimArtifactV2PublicationEvidence source,
            String slot,
            String handle,
            String mimeType,
            String checksum
        ) {
            return new StorageService.VerifiedBimArtifactV2PublicationEvidence(
                slot == null ? source.slotCode() : slot,
                handle == null ? source.artifactHandle() : handle,
                checksum == null ? source.checksum() : checksum,
                mimeType == null ? source.contentType() : mimeType,
                source.sizeBytes()
            );
        }
    }
}
