package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import io.minio.GetBucketVersioningArgs;
import io.minio.GetObjectArgs;
import io.minio.GetObjectResponse;
import io.minio.ListObjectsArgs;
import io.minio.MinioClient;
import io.minio.ObjectWriteResponse;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.Result;
import io.minio.StatObjectResponse;
import io.minio.messages.Item;
import io.minio.messages.VersioningConfiguration;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.Headers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.annotation.Transactional;

class VerifiedBimArtifactWriteTest {

    private static final byte[] CONTENT =
        "verified-bim-artifact".getBytes(StandardCharsets.UTF_8);
    private static final String CHECKSUM = sha256(CONTENT);
    private static final String MIME = "application/json";
    private static final String VERSION_ID = "version-901";

    private MinioClient client;
    private NamedParameterJdbcTemplate jdbcTemplate;
    private StorageProperties properties;
    private StorageService service;

    @BeforeEach
    void setUp() throws Exception {
        properties = storageProperties();

        client = mock(MinioClient.class);
        jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        service = new StorageService(
            properties,
            jdbcTemplate
        ) {
            @Override
            MinioClient minioClient(
                StorageProperties.ObjectStorageProvider ignored
            ) {
                return client;
            }
        };

        when(client.bucketExists(any())).thenReturn(true);
        when(client.getBucketVersioning(any(GetBucketVersioningArgs.class)))
            .thenReturn(new VersioningConfiguration(
                VersioningConfiguration.Status.ENABLED,
                null
            ));
        ObjectWriteResponse response = mock(ObjectWriteResponse.class);
        when(response.versionId()).thenReturn(VERSION_ID);
        when(client.putObject(any())).thenReturn(response);
        when(client.statObject(any())).thenReturn(
            stat(CONTENT.length, MIME, VERSION_ID)
        );
        when(client.getObject(any())).thenReturn(object(CONTENT));
        when(jdbcTemplate.update(
            anyString(),
            any(SqlParameterSource.class),
            any(KeyHolder.class)
        )).thenAnswer(invocation -> {
            GeneratedKeyHolder keyHolder = invocation.getArgument(2);
            keyHolder.getKeyList().add(Map.of("id", 901L));
            return 1;
        });
        when(jdbcTemplate.update(
            anyString(),
            any(SqlParameterSource.class)
        )).thenReturn(1);
    }

    @Test
    void writesToRandomIsolationKeyAndRechecksRemoteBytes() throws Exception {
        StorageService.VerifiedBimArtifactObject staged =
            service.writeVerifiedBimArtifact(
                CHECKSUM,
                MIME,
                (long) CONTENT.length,
                new ByteArrayInputStream(CONTENT)
            );
        StorageService.ObjectWriteResult result = staged.object();

        ArgumentCaptor<PutObjectArgs> uploaded =
            ArgumentCaptor.forClass(PutObjectArgs.class);
        ArgumentCaptor<String> ledgerSql =
            ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<SqlParameterSource> ledgerParameters =
            ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(client).putObject(uploaded.capture());
        verify(jdbcTemplate).update(
            ledgerSql.capture(),
            ledgerParameters.capture(),
            any(KeyHolder.class)
        );
        assertThat(uploaded.getValue().bucket()).isEqualTo("isolated-bim-lw");
        assertThat(uploaded.getValue().object())
            .matches("bim-lw/isolation/[0-9a-f]{2}/[0-9a-f]{32}");
        assertThat(uploaded.getValue().contentType()).isEqualTo(MIME);
        assertThat(staged.storageObjectId()).isEqualTo(901L);
        assertThat(ledgerSql.getValue())
            .contains("'BIM_LW_ARTIFACT'", "'WRITE_INTENT'");
        assertThat(ledgerParameters.getValue().getValue("objectKey"))
            .isEqualTo(uploaded.getValue().object());
        assertThat(result.checksum()).isEqualTo(CHECKSUM);
        assertThat(result.sizeBytes()).isEqualTo(CONTENT.length);
        assertThat(result.contentType()).isEqualTo(MIME);
        assertThat(result.sourceUriDigest()).matches("[0-9a-f]{64}");
        verify(client).getObject(any());
    }

    @Test
    void v2UsesOneBatchDigestAndDistinctDeterministicSlotOperations()
        throws Exception {
        when(client.getObject(any())).thenAnswer(ignored -> object(CONTENT));
        String batch = "bimbatch_" + "1".repeat(64);
        String attempt = "bimattempt_" + "2".repeat(64);
        String command = "bimcmd_" + "3".repeat(64);

        service.stageVerifiedBimArtifactV2(
            batch,
            attempt,
            command,
            "PROPERTIES",
            CHECKSUM,
            MIME,
            CONTENT.length,
            new ByteArrayInputStream(CONTENT)
        );
        service.stageVerifiedBimArtifactV2(
            batch,
            attempt,
            command,
            "RELATIONS",
            CHECKSUM,
            MIME,
            CONTENT.length,
            new ByteArrayInputStream(CONTENT)
        );

        ArgumentCaptor<PutObjectArgs> uploads =
            ArgumentCaptor.forClass(PutObjectArgs.class);
        verify(client, times(2)).putObject(uploads.capture());
        assertThat(uploads.getAllValues())
            .extracting(PutObjectArgs::object)
            .allMatch(key -> key.matches(
                "bim-lw/v2/isolation/[0-9a-f]{2}/[0-9a-f]{64}/"
                    + "[a-z-]+/[0-9a-f]{64}"
            ))
            .doesNotHaveDuplicates();

        ArgumentCaptor<SqlParameterSource> intents =
            ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbcTemplate, times(2)).update(
            argThat(sql -> sql.contains("'WRITE_INTENT'")),
            intents.capture(),
            any(KeyHolder.class)
        );
        assertThat(intents.getAllValues())
            .extracting(parameters -> parameters.getValue("sourceUriDigest"))
            .containsOnly(intents.getAllValues().getFirst()
                .getValue("sourceUriDigest"));
        assertThat(intents.getAllValues())
            .extracting(parameters -> parameters.getValue("sourcePathDigest"))
            .allMatch(value -> value instanceof String text
                && text.matches("[0-9a-f]{64}"))
            .doesNotHaveDuplicates();
        assertThat(intents.getAllValues())
            .extracting(parameters -> parameters.getValue("objectKey"))
            .containsExactlyElementsOf(
                uploads.getAllValues().stream()
                    .map(PutObjectArgs::object)
                    .toList()
            );
    }

    @Test
    void v2ExactRetryReusesTheSameVerifiedObjectVersion() throws Exception {
        when(client.getObject(any())).thenAnswer(ignored -> object(CONTENT));
        String batch = "bimbatch_" + "4".repeat(64);
        String attempt = "bimattempt_" + "5".repeat(64);
        String command = "bimcmd_" + "6".repeat(64);
        String batchDigest = sha256((
            "BIM_LW_ARTIFACT_V2_BATCH\u0000" + batch + "\u0000" + attempt
        ).getBytes(StandardCharsets.UTF_8));
        String operationDigest = sha256((
            "BIM_LW_ARTIFACT_V2_SLOT\u0000"
                + batch
                + "\u0000"
                + attempt
                + "\u0000PROPERTIES\u0000"
                + command
        ).getBytes(StandardCharsets.UTF_8));
        ResultSet row = mock(ResultSet.class);
        when(row.getLong("id")).thenReturn(901L);
        when(row.getString("bucket")).thenReturn("isolated-bim-lw");
        when(row.getString("object_key")).thenReturn(
            "bim-lw/v2/isolation/"
                + batchDigest.substring(0, 2)
                + "/"
                + batchDigest
                + "/properties/"
                + operationDigest
        );
        when(row.getString("object_version")).thenReturn(VERSION_ID);
        when(row.getString("checksum")).thenReturn(CHECKSUM);
        when(row.getString("content_type")).thenReturn(MIME);
        when(row.getObject("size_bytes", Long.class))
            .thenReturn((long) CONTENT.length);
        when(row.getString("source_uri_digest")).thenReturn(batchDigest);
        when(row.getString("source_path_digest"))
            .thenReturn(operationDigest);
        when(row.getString("storage_state")).thenReturn("OBJECT_STORED");
        when(row.getString("migration_status")).thenReturn("STAGED");
        when(row.getBoolean("deleted")).thenReturn(false);
        when(jdbcTemplate.query(
            argThat(sql -> sql.contains("source_uri_digest = :batchDigest")),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            RowMapper<Object> mapper = invocation.getArgument(2);
            return List.of(mapper.mapRow(row, 0));
        });

        StorageService.VerifiedBimArtifactV2Object reused =
            service.stageVerifiedBimArtifactV2(
                batch,
                attempt,
                command,
                "PROPERTIES",
                CHECKSUM,
                MIME,
                CONTENT.length,
                new ByteArrayInputStream(CONTENT)
            );

        assertThat(reused.artifactHandle())
            .isEqualTo("bimart_" + operationDigest);
        verify(client, never()).putObject(any());
        verify(jdbcTemplate, never()).update(
            anyString(),
            any(SqlParameterSource.class),
            any(KeyHolder.class)
        );
        verify(client).statObject(any());
        verify(client).getObject(any());
    }

    @Test
    void v2PublishesOnlyOneExactNineObjectBatchInOneTransaction()
        throws Exception {
        when(client.getObject(any())).thenAnswer(ignored -> object(CONTENT));
        when(client.statObject(any())).thenAnswer(invocation -> {
            io.minio.StatObjectArgs args = invocation.getArgument(0);
            return stat(CONTENT.length, MIME, args.versionId());
        });
        String batch = "bimbatch_" + "7".repeat(64);
        String attempt = "bimattempt_" + "8".repeat(64);
        String command = "bimcmd_" + "9".repeat(64);
        stubV2BatchRows(batch, attempt, command, "STAGED", false);
        when(jdbcTemplate.update(
            argThat((String sql) ->
                sql.contains("migration_status = 'COMPLETED'")
            ),
            any(SqlParameterSource.class)
        )).thenReturn(9);

        StorageService.VerifiedBimArtifactV2BatchResult published =
            service.publishVerifiedBimArtifactBatchV2(
                batch,
                attempt,
                command
            );

        assertThat(published.state())
            .isEqualTo(StorageService.VerifiedBimArtifactV2BatchState.COMPLETED);
        assertThat(published.changed()).isTrue();
        assertThat(published.artifacts()).hasSize(9)
            .extracting(
                StorageService.VerifiedBimArtifactV2Object::artifactHandle
            )
            .doesNotHaveDuplicates();
        verify(jdbcTemplate).update(
            argThat((String sql) -> sql.contains("migration_status = 'COMPLETED'")
                && sql.contains("migration_status = 'STAGED'")),
            argThat((SqlParameterSource parameters) -> {
                Object ids = parameters.getValue("storageObjectIds");
                return ids instanceof List<?> values && values.size() == 9;
            })
        );
    }

    @Test
    void v2NeverPublishesAfterCleanupHasStarted() throws Exception {
        String batch = "bimbatch_" + "a".repeat(64);
        String attempt = "bimattempt_" + "b".repeat(64);
        String command = "bimcmd_" + "c".repeat(64);
        stubV2BatchRows(
            batch,
            attempt,
            command,
            "CLEANUP_PENDING",
            false
        );

        assertThatThrownBy(() -> service.publishVerifiedBimArtifactBatchV2(
            batch,
            attempt,
            command
        )).isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("BIM_ARTIFACT_V2_PUBLISH_FORBIDDEN");

        verify(jdbcTemplate, never()).update(
            argThat((String sql) ->
                sql.contains("migration_status = 'COMPLETED'")
            ),
            any(SqlParameterSource.class)
        );
    }

    @Test
    void v2EightPayloadsCannotPublishBeforeManifestSeal() throws Exception {
        String batch = "bimbatch_" + "0a".repeat(32);
        String attempt = "bimattempt_" + "0b".repeat(32);
        String command = "bimcmd_" + "0c".repeat(32);
        stubV2BatchRows(batch, attempt, command, "STAGED", false, false);

        assertThatThrownBy(() -> service.publishVerifiedBimArtifactBatchV2(
            batch,
            attempt,
            command
        )).isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("BIM_ARTIFACT_V2_BATCH_INCOMPLETE");

        verify(client, never()).statObject(any());
        verify(client, never()).getObject(any());
    }

    @Test
    void v2CandidateManifestCannotBypassTheSeparateSeal() throws Exception {
        assertThatThrownBy(() -> service.stageVerifiedBimArtifactV2(
            "bimbatch_" + "1a".repeat(32),
            "bimattempt_" + "2b".repeat(32),
            "bimcmd_" + "3c".repeat(32),
            "MANIFEST",
            CHECKSUM,
            MIME,
            CONTENT.length,
            new ByteArrayInputStream(CONTENT)
        )).isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("BIM_ARTIFACT_V2_MANIFEST_SEAL_REQUIRED");

        verify(client, never()).putObject(any());
    }

    @Test
    void v2ManifestSealExactReplayReusesTheRecordedObjectVersion()
        throws Exception {
        String batch = "bimbatch_" + "4a".repeat(32);
        String attempt = "bimattempt_" + "5b".repeat(32);
        String command = "bimcmd_" + "6c".repeat(32);
        stubV2BatchRows(batch, attempt, command, "STAGED", false, true);
        stubV2ManifestSlotRow(batch, attempt, command);
        when(client.statObject(any())).thenAnswer(invocation -> {
            io.minio.StatObjectArgs args = invocation.getArgument(0);
            return stat(CONTENT.length, MIME, args.versionId());
        });
        when(client.getObject(any())).thenAnswer(ignored -> object(CONTENT));

        StorageService.VerifiedBimArtifactV2BatchResult sealed =
            service.sealVerifiedBimArtifactBatchV2(
                batch,
                attempt,
                command,
                "bim-lw-artifact-set/2",
                v2PayloadHandles(batch, attempt, command),
                CHECKSUM,
                CONTENT.length,
                new ByteArrayInputStream(CONTENT)
            );

        assertThat(sealed.state())
            .isEqualTo(StorageService.VerifiedBimArtifactV2BatchState.STAGED);
        assertThat(sealed.changed()).isFalse();
        assertThat(sealed.artifacts()).hasSize(9);
        verify(client, never()).putObject(any());
        verify(jdbcTemplate, never()).update(
            anyString(),
            any(SqlParameterSource.class),
            any(KeyHolder.class)
        );
    }

    @Test
    void v2FirstManifestSealReportsTheNinthObjectMutation()
        throws Exception {
        String batch = "bimbatch_" + "7a".repeat(32);
        String attempt = "bimattempt_" + "8b".repeat(32);
        String command = "bimcmd_" + "9c".repeat(32);
        stubV2BatchRowsBeforeAndAfterSeal(batch, attempt, command);
        when(jdbcTemplate.query(
            argThat(sql ->
                sql != null && sql.contains("object_key LIKE :slotPrefix")
            ),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenReturn(List.of());
        when(client.statObject(any())).thenAnswer(invocation -> {
            io.minio.StatObjectArgs args = invocation.getArgument(0);
            return stat(CONTENT.length, MIME, args.versionId());
        });
        when(client.getObject(any())).thenAnswer(ignored -> object(CONTENT));

        StorageService.VerifiedBimArtifactV2BatchResult sealed =
            service.sealVerifiedBimArtifactBatchV2(
                batch,
                attempt,
                command,
                "bim-lw-artifact-set/2",
                v2PayloadHandles(batch, attempt, command),
                CHECKSUM,
                CONTENT.length,
                new ByteArrayInputStream(CONTENT)
            );

        assertThat(sealed.state())
            .isEqualTo(StorageService.VerifiedBimArtifactV2BatchState.STAGED);
        assertThat(sealed.changed()).isTrue();
        verify(client).putObject(any());
    }

    @Test
    void v2CleanupLatchesTheWholeBatchBeforeRemovingExactVersions()
        throws Exception {
        String batch = "bimbatch_" + "d".repeat(64);
        String attempt = "bimattempt_" + "e".repeat(64);
        String command = "bimcmd_" + "f".repeat(64);
        stubV2BatchRows(batch, attempt, command, "STAGED", false);
        when(jdbcTemplate.update(
            argThat((String sql) ->
                sql != null
                    && sql.contains("migration_status = 'CLEANUP_PENDING'")
            ),
            any(SqlParameterSource.class)
        )).thenReturn(9);
        when(jdbcTemplate.update(
            argThat((String sql) ->
                sql != null && sql.contains("migration_status = 'CLEANED'")
            ),
            any(SqlParameterSource.class)
        )).thenReturn(9);

        StorageService.VerifiedBimArtifactV2BatchResult cleaned =
            service.cleanupVerifiedBimArtifactBatchV2(
                batch,
                attempt,
                command
            );

        assertThat(cleaned.state())
            .isEqualTo(StorageService.VerifiedBimArtifactV2BatchState.CLEANED);
        assertThat(cleaned.changed()).isTrue();
        assertThat(cleaned.artifacts()).isEmpty();
        InOrder cleanupOrder = inOrder(jdbcTemplate, client);
        cleanupOrder.verify(jdbcTemplate).update(
            argThat((String sql) ->
                sql.contains("migration_status = 'CLEANUP_PENDING'")
            ),
            any(SqlParameterSource.class)
        );
        cleanupOrder.verify(client, times(9)).removeObject(
            argThat((RemoveObjectArgs args) -> args.versionId() != null)
        );
        cleanupOrder.verify(jdbcTemplate).update(
            argThat((String sql) ->
                sql.contains("migration_status = 'CLEANED'")
            ),
            any(SqlParameterSource.class)
        );
    }

    @Test
    void v2ReconcileReverifiesOneExactStagedBatchWithoutRepublishing()
        throws Exception {
        when(client.getObject(any())).thenAnswer(ignored -> object(CONTENT));
        when(client.statObject(any())).thenAnswer(invocation -> {
            io.minio.StatObjectArgs args = invocation.getArgument(0);
            return stat(CONTENT.length, MIME, args.versionId());
        });
        String batch = "bimbatch_" + "1a".repeat(32);
        String attempt = "bimattempt_" + "2b".repeat(32);
        String command = "bimcmd_" + "3c".repeat(32);
        stubV2BatchRows(batch, attempt, command, "STAGED", false);

        StorageService.VerifiedBimArtifactV2BatchResult reconciled =
            service.reconcileVerifiedBimArtifactBatchV2(
                batch,
                attempt,
                command
            );

        assertThat(reconciled.state())
            .isEqualTo(StorageService.VerifiedBimArtifactV2BatchState.STAGED);
        assertThat(reconciled.changed()).isFalse();
        assertThat(reconciled.artifacts()).hasSize(9);
        verify(client, times(9)).statObject(any());
        verify(client, times(9)).getObject(any());
        verify(jdbcTemplate, never()).update(
            argThat((String sql) -> sql != null
                && sql.contains("migration_status = 'COMPLETED'")),
            any(SqlParameterSource.class)
        );
    }

    @Test
    void rejectsAnUnversionedBimArtifactBucketBeforeRegisteringAnIntent()
        throws Exception {
        when(client.getBucketVersioning(any(GetBucketVersioningArgs.class)))
            .thenReturn(new VersioningConfiguration());

        assertThatThrownBy(() -> service.writeVerifiedBimArtifact(
            CHECKSUM,
            MIME,
            (long) CONTENT.length,
            new ByteArrayInputStream(CONTENT)
        ))
            .isInstanceOfSatisfying(
                BusinessException.class,
                error -> assertThat(error.getCode())
                    .isEqualTo("BIM_ARTIFACT_BUCKET_VERSIONING_REQUIRED")
            );

        verify(jdbcTemplate, never()).update(
            anyString(),
            any(SqlParameterSource.class),
            any(KeyHolder.class)
        );
        verify(client, never()).putObject(any());
    }

    @Test
    void recordsWriteIntentBeforeMinioAndFinalizesTheSameLedger()
        throws Exception {
        service.writeVerifiedBimArtifact(
            CHECKSUM,
            MIME,
            (long) CONTENT.length,
            new ByteArrayInputStream(CONTENT)
        );

        InOrder ordered = inOrder(jdbcTemplate, client);
        ArgumentCaptor<String> intentSql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<SqlParameterSource> intentParameters =
            ArgumentCaptor.forClass(SqlParameterSource.class);
        ordered.verify(jdbcTemplate).update(
            intentSql.capture(),
            intentParameters.capture(),
            any(KeyHolder.class)
        );
        ordered.verify(client).putObject(any());
        ArgumentCaptor<String> stagedSql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<SqlParameterSource> stagedParameters =
            ArgumentCaptor.forClass(SqlParameterSource.class);
        ordered.verify(jdbcTemplate).update(
            anyString(),
            any(SqlParameterSource.class)
        );
        ordered.verify(client).statObject(any());
        ordered.verify(client).getObject(any());
        ordered.verify(jdbcTemplate).update(
            stagedSql.capture(),
            stagedParameters.capture()
        );

        assertThat(intentSql.getValue()).contains(
            "storage_state",
            "'PENDING'",
            "'WRITE_INTENT'"
        );
        assertThat(stagedSql.getValue()).contains(
            "migration_status = 'STAGED'",
            "migration_status = 'WRITE_INTENT'",
            "id = :storageObjectId"
        );
        assertThat(stagedParameters.getValue().getValue("storageObjectId"))
            .isEqualTo(901L);
        assertThat(stagedParameters.getValue().getValue("objectKey"))
            .isEqualTo(intentParameters.getValue().getValue("objectKey"));
    }

    @Test
    void persistsTheReturnedVersionImmediatelyBeforeRemoteVerification()
        throws Exception {
        ObjectWriteResponse response = mock(ObjectWriteResponse.class);
        when(response.versionId()).thenReturn(VERSION_ID);
        when(client.getBucketVersioning(any(GetBucketVersioningArgs.class)))
            .thenReturn(new VersioningConfiguration(
                VersioningConfiguration.Status.ENABLED,
                null
            ));
        when(client.putObject(any())).thenReturn(response);
        when(client.statObject(any())).thenReturn(
            stat(CONTENT.length, MIME, VERSION_ID)
        );

        service.writeVerifiedBimArtifact(
            CHECKSUM,
            MIME,
            (long) CONTENT.length,
            new ByteArrayInputStream(CONTENT)
        );

        InOrder ordered = inOrder(jdbcTemplate, client);
        ordered.verify(jdbcTemplate).update(
            anyString(),
            any(SqlParameterSource.class),
            any(KeyHolder.class)
        );
        ordered.verify(client).putObject(any());
        ArgumentCaptor<String> versionSql =
            ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<SqlParameterSource> versionParameters =
            ArgumentCaptor.forClass(SqlParameterSource.class);
        ordered.verify(jdbcTemplate).update(
            versionSql.capture(),
            versionParameters.capture()
        );
        ordered.verify(client).statObject(any());

        assertThat(versionSql.getValue()).contains(
            "SET object_version = :objectVersionId",
            "migration_status = 'WRITE_INTENT'"
        );
        assertThat(versionParameters.getValue().getValue("objectVersionId"))
            .isEqualTo(VERSION_ID);
    }

    @Test
    void checksumMismatchDeletesOnlyTheAttemptObject() throws Exception {
        when(client.getObject(any())).thenReturn(object(
            "corrupted-bim-artifact".getBytes(StandardCharsets.UTF_8)
        ));

        assertThatThrownBy(() -> service.writeVerifiedBimArtifact(
            CHECKSUM,
            MIME,
            (long) CONTENT.length,
            new ByteArrayInputStream(CONTENT)
        ))
            .isInstanceOfSatisfying(
                BusinessException.class,
                error -> assertThat(error.getCode())
                    .isEqualTo("BIM_ARTIFACT_CHECKSUM_MISMATCH")
            );

        ArgumentCaptor<PutObjectArgs> uploaded =
            ArgumentCaptor.forClass(PutObjectArgs.class);
        ArgumentCaptor<RemoveObjectArgs> removed =
            ArgumentCaptor.forClass(RemoveObjectArgs.class);
        verify(client).putObject(uploaded.capture());
        verify(client).removeObject(removed.capture());
        assertThat(removed.getValue().bucket())
            .isEqualTo(uploaded.getValue().bucket());
        assertThat(removed.getValue().object())
            .isEqualTo(uploaded.getValue().object());
    }

    @Test
    void failedWriteClaimsItsIntentBeforeDeleteAndMarksItCleaned()
        throws Exception {
        when(client.getObject(any())).thenReturn(object(
            "corrupted-bim-artifact".getBytes(StandardCharsets.UTF_8)
        ));

        assertThatThrownBy(() -> service.writeVerifiedBimArtifact(
            CHECKSUM,
            MIME,
            (long) CONTENT.length,
            new ByteArrayInputStream(CONTENT)
        )).isInstanceOf(BusinessException.class);

        ArgumentCaptor<String> updates = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, times(3)).update(
            updates.capture(),
            any(SqlParameterSource.class)
        );
        assertThat(updates.getAllValues().get(0)).contains(
            "SET object_version = :objectVersionId",
            "migration_status = 'WRITE_INTENT'"
        );
        assertThat(updates.getAllValues().get(1)).contains(
            "migration_status = 'CLEANUP_PENDING'",
            "migration_status = 'WRITE_INTENT'"
        );
        assertThat(updates.getAllValues().get(2)).contains(
            "migration_status = 'CLEANED'",
            "migration_status = 'CLEANUP_PENDING'",
            "deleted = 1"
        );
    }

    @Test
    void exposesCompensationFailureInsteadOfHidingAnOrphanObject()
        throws Exception {
        when(client.getObject(any())).thenReturn(object(
            "corrupted-bim-artifact".getBytes(StandardCharsets.UTF_8)
        ));
        doThrow(new IllegalStateException("isolated cleanup failure"))
            .when(client)
            .removeObject(any());

        assertThatThrownBy(() -> service.writeVerifiedBimArtifact(
            CHECKSUM,
            MIME,
            (long) CONTENT.length,
            new ByteArrayInputStream(CONTENT)
        ))
            .isInstanceOfSatisfying(
                BusinessException.class,
                error -> {
                    assertThat(error.getCode())
                        .isEqualTo("BIM_ARTIFACT_COMPENSATION_FAILED");
                    assertThat(error.getSuppressed()).hasSize(2);
                }
            );
    }

    @Test
    void ledgerFailureDeletesTheExactNewObjectAndRemainsExplicit()
        throws Exception {
        when(jdbcTemplate.update(
            anyString(),
            any(SqlParameterSource.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            if (sql.contains("migration_status = 'STAGED'")) {
                throw new IllegalStateException("isolated ledger failure");
            }
            return 1;
        });

        assertThatThrownBy(() -> service.writeVerifiedBimArtifact(
            CHECKSUM,
            MIME,
            (long) CONTENT.length,
            new ByteArrayInputStream(CONTENT)
        ))
            .isInstanceOfSatisfying(
                BusinessException.class,
                error -> assertThat(error.getCode())
                    .isEqualTo("BIM_ARTIFACT_LEDGER_WRITE_FAILED")
            );

        ArgumentCaptor<PutObjectArgs> uploaded =
            ArgumentCaptor.forClass(PutObjectArgs.class);
        ArgumentCaptor<RemoveObjectArgs> removed =
            ArgumentCaptor.forClass(RemoveObjectArgs.class);
        verify(client).putObject(uploaded.capture());
        verify(client).removeObject(removed.capture());
        assertThat(removed.getValue().bucket())
            .isEqualTo(uploaded.getValue().bucket());
        assertThat(removed.getValue().object())
            .isEqualTo(uploaded.getValue().object());
    }

    @Test
    void removesPhysicalObjectBeforeSoftDeletingItsStagedLedger() throws Exception {
        StorageService.VerifiedBimArtifactObject staged = stagedObject(902L);
        when(jdbcTemplate.update(
            anyString(),
            any(SqlParameterSource.class)
        )).thenReturn(1);

        service.removeStagedVerifiedBimArtifactObject(staged);

        ArgumentCaptor<RemoveObjectArgs> removed =
            ArgumentCaptor.forClass(RemoveObjectArgs.class);
        ArgumentCaptor<String> cleanupSql =
            ArgumentCaptor.forClass(String.class);
        verify(client).removeObject(removed.capture());
        verify(jdbcTemplate, times(2)).update(
            cleanupSql.capture(),
            any(SqlParameterSource.class)
        );
        assertThat(removed.getValue().bucket()).isEqualTo("isolated-bim-lw");
        assertThat(removed.getValue().object())
            .isEqualTo(staged.object().objectKey());
        assertThat(cleanupSql.getAllValues().get(0))
            .contains(
                "SET migration_status = 'CLEANUP_PENDING'",
                "source_provider = 'BIM_LW_ARTIFACT'",
                "migration_status = 'STAGED'"
            );
        assertThat(cleanupSql.getAllValues().get(1))
            .contains(
                "migration_status = 'CLEANED'",
                "migration_status = 'CLEANUP_PENDING'",
                "deleted = 1"
            );
    }

    @Test
    void physicalCleanupFailureLeavesDurableCleanupPendingEvidence()
        throws Exception {
        StorageService.VerifiedBimArtifactObject staged = stagedObject(903L);
        when(jdbcTemplate.update(
            anyString(),
            any(SqlParameterSource.class)
        )).thenReturn(1);
        doThrow(new IllegalStateException("isolated remove failure"))
            .when(client)
            .removeObject(any());

        assertThatThrownBy(() ->
            service.removeStagedVerifiedBimArtifactObject(staged)
        )
            .isInstanceOfSatisfying(
                BusinessException.class,
                error -> assertThat(error.getCode())
                    .isEqualTo("BIM_ARTIFACT_COMPENSATION_FAILED")
            );

        ArgumentCaptor<String> claimSql = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate).update(
            claimSql.capture(),
            any(SqlParameterSource.class)
        );
        assertThat(claimSql.getValue())
            .contains("SET migration_status = 'CLEANUP_PENDING'");
    }

    @Test
    void stagedCleanupRejectsAnObjectWithoutAnExactVersion()
        throws Exception {
        StorageService.VerifiedBimArtifactObject valid = stagedObject(906L);
        StorageService.VerifiedBimArtifactObject staged =
            new StorageService.VerifiedBimArtifactObject(
                valid.storageObjectId(),
                valid.object(),
                null
            );

        assertThatThrownBy(() ->
            service.removeStagedVerifiedBimArtifactObject(staged)
        )
            .isInstanceOfSatisfying(
                BusinessException.class,
                error -> assertThat(error.getCode())
                    .isEqualTo("BIM_ARTIFACT_STAGED_OBJECT_INVALID")
            );

        verify(client, never()).removeObject(any());
        verify(jdbcTemplate, never()).update(
            anyString(),
            any(SqlParameterSource.class)
        );
    }

    @Test
    void marksOnlyTheExactStagedBatchPublished() {
        List<StorageService.VerifiedBimArtifactObject> batch = stagedBatch();
        when(jdbcTemplate.queryForObject(
            anyString(),
            any(SqlParameterSource.class),
            eq(Long.class)
        )).thenAnswer(invocation -> {
            SqlParameterSource parameters = invocation.getArgument(1);
            return parameters.getValue("storageObjectId");
        });
        when(jdbcTemplate.update(
            anyString(),
            any(SqlParameterSource.class)
        )).thenReturn(9);

        service.markVerifiedBimArtifactsPublished(batch);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<SqlParameterSource> parameters =
            ArgumentCaptor.forClass(SqlParameterSource.class);
        ArgumentCaptor<String> lockedSql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<SqlParameterSource> lockedParameters =
            ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbcTemplate, times(9)).queryForObject(
            lockedSql.capture(),
            lockedParameters.capture(),
            eq(Long.class)
        );
        assertThat(lockedSql.getAllValues())
            .allSatisfy(value -> assertThat(value).contains(
                "FOR UPDATE",
                "bucket = :bucket",
                "object_key = :objectKey",
                "migration_status = 'STAGED'"
            ));
        assertThat(lockedParameters.getAllValues())
            .extracting(value -> value.getValue("storageObjectId"))
            .containsExactly(
                901L, 902L, 903L, 904L, 905L,
                906L, 907L, 908L, 909L
            );
        verify(jdbcTemplate).update(
            sql.capture(),
            parameters.capture()
        );
        assertThat(sql.getValue()).contains(
            "migration_status = 'COMPLETED'",
            "source_provider = 'BIM_LW_ARTIFACT'",
            "migration_status = 'STAGED'"
        );
        assertThat(parameters.getValue().getValue("storageObjectIds"))
            .isEqualTo(List.of(
                901L, 902L, 903L, 904L, 905L,
                906L, 907L, 908L, 909L
            ));
    }

    @Test
    void rejectsTheWholePublishBatchBeforeUpdatingWhenAnyObjectIsNotStaged() {
        List<StorageService.VerifiedBimArtifactObject> batch = stagedBatch();
        when(jdbcTemplate.queryForObject(
            anyString(),
            any(SqlParameterSource.class),
            eq(Long.class)
        )).thenReturn(901L).thenReturn(null);

        assertThatThrownBy(() ->
            service.markVerifiedBimArtifactsPublished(batch)
        )
            .isInstanceOfSatisfying(
                BusinessException.class,
                error -> assertThat(error.getCode())
                    .isEqualTo("BIM_ARTIFACT_PUBLISH_LEDGER_CONFLICT")
            );

        verify(jdbcTemplate, never()).update(
            anyString(),
            any(SqlParameterSource.class)
        );
    }

    @Test
    void publishesTheBatchInsideOneTransactionBoundary() throws Exception {
        Transactional transactional = StorageService.class
            .getMethod("markVerifiedBimArtifactsPublished", List.class)
            .getAnnotation(Transactional.class);

        assertThat(transactional).isNotNull();
    }

    @Test
    void productionConstructorAcceptsATransactionManagerForDurableEvidence() {
        assertThat(StorageService.class.getDeclaredConstructors())
            .anySatisfy(constructor ->
                assertThat(constructor.getParameterTypes()).containsExactly(
                    StorageProperties.class,
                    NamedParameterJdbcTemplate.class,
                    PlatformTransactionManager.class
                )
            );
    }

    @Test
    void writeIntentAndStagedTransitionUseRequiresNewTransactions()
        throws Exception {
        PlatformTransactionManager transactionManager =
            mock(PlatformTransactionManager.class);
        TransactionStatus transactionStatus = mock(TransactionStatus.class);
        when(transactionManager.getTransaction(any(TransactionDefinition.class)))
            .thenReturn(transactionStatus);
        StorageService transactionalService = new StorageService(
            storageProperties(),
            jdbcTemplate,
            transactionManager
        ) {
            @Override
            MinioClient minioClient(
                StorageProperties.ObjectStorageProvider ignored
            ) {
                return client;
            }
        };

        transactionalService.writeVerifiedBimArtifact(
            CHECKSUM,
            MIME,
            (long) CONTENT.length,
            new ByteArrayInputStream(CONTENT)
        );

        ArgumentCaptor<TransactionDefinition> definitions =
            ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(transactionManager, times(3)).getTransaction(
            definitions.capture()
        );
        assertThat(definitions.getAllValues())
            .allSatisfy(definition ->
                assertThat(definition.getPropagationBehavior())
                    .isEqualTo(TransactionDefinition.PROPAGATION_REQUIRES_NEW)
            );
        verify(transactionManager, times(3)).commit(transactionStatus);
    }

    @Test
    void cleanupClaimAndFinalizationUseRequiresNewTransactions()
        throws Exception {
        PlatformTransactionManager transactionManager =
            mock(PlatformTransactionManager.class);
        TransactionStatus transactionStatus = mock(TransactionStatus.class);
        when(transactionManager.getTransaction(any(TransactionDefinition.class)))
            .thenReturn(transactionStatus);
        StorageService transactionalService = new StorageService(
            storageProperties(),
            jdbcTemplate,
            transactionManager
        ) {
            @Override
            MinioClient minioClient(
                StorageProperties.ObjectStorageProvider ignored
            ) {
                return client;
            }
        };

        transactionalService.removeStagedVerifiedBimArtifactObject(
            stagedObject(901L)
        );

        ArgumentCaptor<TransactionDefinition> definitions =
            ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(transactionManager, times(2)).getTransaction(
            definitions.capture()
        );
        assertThat(definitions.getAllValues())
            .allSatisfy(definition ->
                assertThat(definition.getPropagationBehavior())
                    .isEqualTo(TransactionDefinition.PROPAGATION_REQUIRES_NEW)
            );
        verify(transactionManager, times(2)).commit(transactionStatus);
    }

    @Test
    void rejectsAnyPublishBatchThatIsNotExactlyEightSlotsPlusManifest() {
        List<StorageService.VerifiedBimArtifactObject> incomplete = List.of(
            stagedObject(901L),
            stagedObject(902L),
            stagedObject(903L),
            stagedObject(904L),
            stagedObject(905L),
            stagedObject(906L),
            stagedObject(907L),
            stagedObject(908L)
        );

        assertThatThrownBy(() ->
            service.markVerifiedBimArtifactsPublished(incomplete)
        )
            .isInstanceOfSatisfying(
                BusinessException.class,
                error -> assertThat(error.getCode())
                    .isEqualTo("BIM_ARTIFACT_PUBLISH_BATCH_SIZE")
            );

        verify(jdbcTemplate, never()).queryForObject(
            anyString(),
            any(SqlParameterSource.class),
            eq(Long.class)
        );
    }

    @Test
    void versionedBucketBindsVerificationLedgerAndCleanupToExactVersion()
        throws Exception {
        String versionId = "version-901";
        ObjectWriteResponse writeResponse = mock(ObjectWriteResponse.class);
        when(writeResponse.versionId()).thenReturn(versionId);
        when(client.getBucketVersioning(any(GetBucketVersioningArgs.class)))
            .thenReturn(new VersioningConfiguration(
                VersioningConfiguration.Status.ENABLED,
                null
            ));
        when(client.putObject(any())).thenReturn(writeResponse);
        when(client.statObject(any())).thenReturn(
            stat(CONTENT.length, MIME, versionId)
        );

        StorageService.VerifiedBimArtifactObject staged =
            service.writeVerifiedBimArtifact(
                CHECKSUM,
                MIME,
                (long) CONTENT.length,
                new ByteArrayInputStream(CONTENT)
            );

        assertThat(staged.objectVersionId()).isEqualTo(versionId);
        ArgumentCaptor<GetObjectArgs> read =
            ArgumentCaptor.forClass(GetObjectArgs.class);
        verify(client).getObject(read.capture());
        assertThat(read.getValue().versionId()).isEqualTo(versionId);

        ArgumentCaptor<String> finalizedSql =
            ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<SqlParameterSource> ledger =
            ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbcTemplate, times(2)).update(
            finalizedSql.capture(),
            ledger.capture()
        );
        assertThat(finalizedSql.getAllValues())
            .anySatisfy(sql ->
                assertThat(sql).contains("migration_status = 'STAGED'")
            );
        assertThat(ledger.getAllValues())
            .allSatisfy(parameters ->
                assertThat(parameters.getValue("objectVersionId"))
                    .isEqualTo(versionId)
            );

        when(jdbcTemplate.queryForObject(
            anyString(),
            any(SqlParameterSource.class),
            eq(Integer.class)
        )).thenReturn(1);
        when(jdbcTemplate.update(
            anyString(),
            any(SqlParameterSource.class)
        )).thenReturn(1);
        service.removeStagedVerifiedBimArtifactObject(staged);

        ArgumentCaptor<RemoveObjectArgs> removed =
            ArgumentCaptor.forClass(RemoveObjectArgs.class);
        verify(client).removeObject(removed.capture());
        assertThat(removed.getValue().versionId()).isEqualTo(versionId);
    }

    @Test
    void versionedBucketNeverUsesLatestStatAsExactWriteEvidence()
        throws Exception {
        when(client.getBucketVersioning(any(GetBucketVersioningArgs.class)))
            .thenReturn(new VersioningConfiguration(
                VersioningConfiguration.Status.ENABLED,
                null
            ));
        when(client.putObject(any())).thenReturn(mock(ObjectWriteResponse.class));
        when(client.statObject(any())).thenReturn(
            stat(CONTENT.length, MIME, "untrusted-latest-version")
        );

        assertThatThrownBy(() -> service.writeVerifiedBimArtifact(
            CHECKSUM,
            MIME,
            (long) CONTENT.length,
            new ByteArrayInputStream(CONTENT)
        ))
            .isInstanceOfSatisfying(
                BusinessException.class,
                error -> assertThat(error.getCode())
                    .isEqualTo("BIM_ARTIFACT_COMPENSATION_FAILED")
            );

        verify(client, never()).statObject(any());
        verify(client, never()).getObject(any());
        verify(client, never()).removeObject(any());
    }

    @Test
    void missingResponseVersionRecoversOneExactVersionAndCleansIt()
        throws Exception {
        when(client.getBucketVersioning(any(GetBucketVersioningArgs.class)))
            .thenReturn(new VersioningConfiguration(
                VersioningConfiguration.Status.ENABLED,
                null
            ));
        when(client.putObject(any())).thenReturn(mock(ObjectWriteResponse.class));
        when(client.listObjects(any(ListObjectsArgs.class)))
            .thenAnswer(invocation -> {
                ListObjectsArgs args = invocation.getArgument(0);
                Item item = mock(Item.class);
                when(item.objectName()).thenReturn(args.prefix());
                when(item.versionId()).thenReturn("recovered-version-901");
                when(item.isDeleteMarker()).thenReturn(false);
                return List.of(new Result<>(item));
            });

        assertThatThrownBy(() -> service.writeVerifiedBimArtifact(
            CHECKSUM,
            MIME,
            (long) CONTENT.length,
            new ByteArrayInputStream(CONTENT)
        ))
            .isInstanceOfSatisfying(
                BusinessException.class,
                error -> assertThat(error.getCode())
                    .isEqualTo("BIM_ARTIFACT_VERSION_REQUIRED")
            );

        ArgumentCaptor<ListObjectsArgs> listed =
            ArgumentCaptor.forClass(ListObjectsArgs.class);
        verify(client).listObjects(listed.capture());
        assertThat(listed.getValue().bucket()).isEqualTo("isolated-bim-lw");
        assertThat(listed.getValue().prefix())
            .matches("bim-lw/isolation/[0-9a-f]{2}/[0-9a-f]{32}");
        assertThat(listed.getValue().includeVersions()).isTrue();
        assertThat(listed.getValue().maxKeys()).isLessThanOrEqualTo(33);

        ArgumentCaptor<RemoveObjectArgs> removed =
            ArgumentCaptor.forClass(RemoveObjectArgs.class);
        verify(client).removeObject(removed.capture());
        assertThat(removed.getValue().versionId())
            .isEqualTo("recovered-version-901");

        ArgumentCaptor<String> ledgerUpdates =
            ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, times(3)).update(
            ledgerUpdates.capture(),
            any(SqlParameterSource.class)
        );
        assertThat(ledgerUpdates.getAllValues().get(0))
            .contains("migration_status = 'ORPHANED'");
        assertThat(ledgerUpdates.getAllValues().get(1))
            .contains("migration_status = 'CLEANUP_PENDING'");
        assertThat(ledgerUpdates.getAllValues().get(2))
            .contains("migration_status = 'CLEANED'");
    }

    @Test
    void ambiguousExactVersionsAreRecordedAndNeverDeleted() throws Exception {
        when(client.getBucketVersioning(any(GetBucketVersioningArgs.class)))
            .thenReturn(new VersioningConfiguration(
                VersioningConfiguration.Status.ENABLED,
                null
            ));
        when(client.putObject(any())).thenReturn(mock(ObjectWriteResponse.class));
        when(client.listObjects(any(ListObjectsArgs.class)))
            .thenAnswer(invocation -> {
                ListObjectsArgs args = invocation.getArgument(0);
                Item first = mock(Item.class);
                Item second = mock(Item.class);
                when(first.objectName()).thenReturn(args.prefix());
                when(first.versionId()).thenReturn("recovered-version-a");
                when(second.objectName()).thenReturn(args.prefix());
                when(second.versionId()).thenReturn("recovered-version-b");
                return List.of(new Result<>(first), new Result<>(second));
            });

        assertThatThrownBy(() -> service.writeVerifiedBimArtifact(
            CHECKSUM,
            MIME,
            (long) CONTENT.length,
            new ByteArrayInputStream(CONTENT)
        ))
            .isInstanceOfSatisfying(
                BusinessException.class,
                error -> {
                    assertThat(error.getCode())
                        .isEqualTo("BIM_ARTIFACT_COMPENSATION_FAILED");
                    assertThat(error.getSuppressed())
                        .anySatisfy(suppressed ->
                            assertThat(suppressed)
                                .isInstanceOfSatisfying(
                                    BusinessException.class,
                                    recovery -> assertThat(recovery.getCode())
                                        .isEqualTo(
                                            "BIM_ARTIFACT_VERSION_RECOVERY_AMBIGUOUS"
                                        )
                                )
                        );
                }
            );

        ArgumentCaptor<String> orphanSql =
            ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<SqlParameterSource> orphanParameters =
            ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbcTemplate).update(
            orphanSql.capture(),
            orphanParameters.capture()
        );
        assertThat(orphanSql.getValue())
            .contains("migration_status = 'ORPHANED'");
        assertThat(orphanParameters.getValue().getValue("objectVersionId"))
            .isNull();
        verify(client, never()).removeObject(any());
    }

    @Test
    void rejectsWriteIntentCutoffThatCanOverlapActiveRemoteVerification() {
        properties.getBimArtifactRecovery()
            .setWriteIntentCutoff(Duration.ofMinutes(90));

        assertThatThrownBy(
            () -> service.reconcileStaleVerifiedBimArtifactWrites(10)
        )
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining(
                "write-intent-cutoff must be at least PT2H"
            );

        verify(jdbcTemplate, never()).query(
            anyString(),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        );
    }

    @Test
    void rejectsStagedCutoffShorterThanSafePackageAssemblyWindow() {
        properties.getBimArtifactRecovery()
            .setStagedCutoff(Duration.ofHours(23));

        assertThatThrownBy(
            () -> service.reconcileStaleVerifiedBimArtifactWrites(10)
        )
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining(
                "staged-cutoff must be at least PT24H"
            );

        verify(jdbcTemplate, never()).query(
            anyString(),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        );
    }

    @Test
    void rejectsNonPositiveCleanupRetryCutoff() {
        properties.getBimArtifactRecovery()
            .setRetryCutoff(Duration.ZERO);

        assertThatThrownBy(
            () -> service.reconcileStaleVerifiedBimArtifactWrites(10)
        )
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("retry-cutoff must be positive");

        verify(jdbcTemplate, never()).query(
            anyString(),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        );
    }

    @Test
    void recoveryQueryUsesSeparateConfigurableCutoffsAndIncludesStaged()
        throws Exception {
        when(jdbcTemplate.query(
            anyString(),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenReturn(List.of());

        assertThat(service.reconcileStaleVerifiedBimArtifactWrites(10))
            .isZero();

        ArgumentCaptor<String> querySql =
            ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<SqlParameterSource> queryParameters =
            ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbcTemplate).query(
            querySql.capture(),
            queryParameters.capture(),
            any(RowMapper.class)
        );
        assertThat(querySql.getValue()).contains(
            "migration_status = 'WRITE_INTENT'",
            "migration_status = 'STAGED'",
            "migration_status IN ('ORPHANED', 'CLEANUP_PENDING')",
            "updated_at < :writeIntentBefore",
            "updated_at < :stagedBefore",
            "updated_at < :retryBefore",
            "source_path_digest IS NULL"
        ).doesNotContain(
            "DATE_SUB(CURRENT_TIMESTAMP, INTERVAL 5 MINUTE)"
        );
        assertThat(
            queryParameters.getValue().getValue("writeIntentBefore")
        ).isInstanceOf(Timestamp.class);
        assertThat(
            queryParameters.getValue().getValue("stagedBefore")
        ).isInstanceOf(Timestamp.class);
        assertThat(
            queryParameters.getValue().getValue("retryBefore")
        ).isInstanceOf(Timestamp.class);
    }

    @Test
    void staleStagedObjectIsCasClaimedBeforeExactVersionRemoval()
        throws Exception {
        String objectKey = "bim-lw/isolation/ab/" + "c".repeat(32);
        Timestamp observedUpdatedAt = Timestamp.from(
            Instant.parse("2026-07-24T01:00:00Z")
        );
        when(jdbcTemplate.query(
            anyString(),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            RowMapper<Object> mapper = invocation.getArgument(2);
            ResultSet row = mock(ResultSet.class);
            when(row.getLong("id")).thenReturn(901L);
            when(row.getString("bucket")).thenReturn("isolated-bim-lw");
            when(row.getString("object_key")).thenReturn(objectKey);
            when(row.getString("object_version")).thenReturn(VERSION_ID);
            when(row.getString("source_uri_digest"))
                .thenReturn("d".repeat(64));
            when(row.getString("migration_status")).thenReturn("STAGED");
            when(row.getTimestamp("updated_at"))
                .thenReturn(observedUpdatedAt);
            return List.of(mapper.mapRow(row, 0));
        });

        assertThat(service.reconcileStaleVerifiedBimArtifactWrites(10))
            .isEqualTo(1);

        ArgumentCaptor<String> updateSql =
            ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<SqlParameterSource> updateParameters =
            ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbcTemplate, times(2)).update(
            updateSql.capture(),
            updateParameters.capture()
        );
        assertThat(updateSql.getAllValues().getFirst()).contains(
            "SET migration_status = 'CLEANUP_PENDING'",
            "migration_status = 'STAGED'",
            "object_version = :objectVersionId",
            "updated_at = :observedUpdatedAt"
        );
        assertThat(
            updateParameters.getAllValues().getFirst()
                .getValue("observedUpdatedAt")
        ).isEqualTo(observedUpdatedAt);

        ArgumentCaptor<RemoveObjectArgs> removed =
            ArgumentCaptor.forClass(RemoveObjectArgs.class);
        verify(client).removeObject(removed.capture());
        assertThat(removed.getValue().versionId()).isEqualTo(VERSION_ID);
    }

    @Test
    void publishedStagedObjectThatWinsTheCasRaceIsNeverRemoved()
        throws Exception {
        String objectKey = "bim-lw/isolation/ab/" + "c".repeat(32);
        Timestamp observedUpdatedAt = Timestamp.from(
            Instant.parse("2026-07-24T01:00:00Z")
        );
        when(jdbcTemplate.query(
            anyString(),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            RowMapper<Object> mapper = invocation.getArgument(2);
            ResultSet row = mock(ResultSet.class);
            when(row.getLong("id")).thenReturn(901L);
            when(row.getString("bucket")).thenReturn("isolated-bim-lw");
            when(row.getString("object_key")).thenReturn(objectKey);
            when(row.getString("object_version")).thenReturn(VERSION_ID);
            when(row.getString("source_uri_digest"))
                .thenReturn("d".repeat(64));
            when(row.getString("migration_status")).thenReturn("STAGED");
            when(row.getTimestamp("updated_at"))
                .thenReturn(observedUpdatedAt);
            return List.of(mapper.mapRow(row, 0));
        });
        when(jdbcTemplate.update(
            anyString(),
            any(SqlParameterSource.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            return sql.contains("migration_status = 'STAGED'") ? 0 : 1;
        });

        assertThat(service.reconcileStaleVerifiedBimArtifactWrites(10))
            .isZero();

        verify(client, never()).removeObject(any());
    }

    @Test
    void cleanupPendingRetryAcquiresObservedLeaseBeforeExactRemoval()
        throws Exception {
        String objectKey = "bim-lw/isolation/ab/" + "c".repeat(32);
        Timestamp observedUpdatedAt = Timestamp.from(
            Instant.parse("2026-07-25T01:00:00Z")
        );
        when(jdbcTemplate.query(
            anyString(),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            RowMapper<Object> mapper = invocation.getArgument(2);
            ResultSet row = mock(ResultSet.class);
            when(row.getLong("id")).thenReturn(901L);
            when(row.getString("bucket")).thenReturn("isolated-bim-lw");
            when(row.getString("object_key")).thenReturn(objectKey);
            when(row.getString("object_version")).thenReturn(VERSION_ID);
            when(row.getString("source_uri_digest"))
                .thenReturn("d".repeat(64));
            when(row.getString("migration_status"))
                .thenReturn("CLEANUP_PENDING");
            when(row.getTimestamp("updated_at"))
                .thenReturn(observedUpdatedAt);
            return List.of(mapper.mapRow(row, 0));
        });

        assertThat(service.reconcileStaleVerifiedBimArtifactWrites(10))
            .isEqualTo(1);

        ArgumentCaptor<String> updateSql =
            ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<SqlParameterSource> updateParameters =
            ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbcTemplate, times(2)).update(
            updateSql.capture(),
            updateParameters.capture()
        );
        assertThat(updateSql.getAllValues().getFirst()).contains(
            "updated_at = CURRENT_TIMESTAMP",
            "migration_status = 'CLEANUP_PENDING'",
            "object_version = :objectVersionId",
            "updated_at = :observedUpdatedAt"
        );
        assertThat(
            updateParameters.getAllValues().getFirst()
                .getValue("observedUpdatedAt")
        ).isEqualTo(observedUpdatedAt);
        verify(client).removeObject(argThat(args ->
            VERSION_ID.equals(args.versionId())
        ));
    }

    @Test
    void refreshedWriteIntentLeaseCannotBeDeletedByStaleRecovery()
        throws Exception {
        String objectKey = "bim-lw/isolation/ab/" + "c".repeat(32);
        Timestamp observedUpdatedAt = Timestamp.from(
            Instant.parse("2026-07-25T01:00:00Z")
        );
        when(jdbcTemplate.query(
            anyString(),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            RowMapper<Object> mapper = invocation.getArgument(2);
            ResultSet row = mock(ResultSet.class);
            when(row.getLong("id")).thenReturn(901L);
            when(row.getString("bucket")).thenReturn("isolated-bim-lw");
            when(row.getString("object_key")).thenReturn(objectKey);
            when(row.getString("object_version")).thenReturn(VERSION_ID);
            when(row.getString("source_uri_digest"))
                .thenReturn("d".repeat(64));
            when(row.getString("migration_status"))
                .thenReturn("WRITE_INTENT");
            when(row.getTimestamp("updated_at"))
                .thenReturn(observedUpdatedAt);
            return List.of(mapper.mapRow(row, 0));
        });
        when(jdbcTemplate.update(
            anyString(),
            any(SqlParameterSource.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            return sql.contains("updated_at = :observedUpdatedAt") ? 0 : 1;
        });

        assertThat(service.reconcileStaleVerifiedBimArtifactWrites(10))
            .isZero();

        verify(client, never()).removeObject(any());
    }

    @Test
    void staleWriteIntentRecoveryIsBoundedAndDeletesOneExactVersion()
        throws Exception {
        when(client.getBucketVersioning(any(GetBucketVersioningArgs.class)))
            .thenReturn(new VersioningConfiguration(
                VersioningConfiguration.Status.ENABLED,
                null
            ));
        String objectKey = "bim-lw/isolation/ab/" + "c".repeat(32);
        when(client.listObjects(any(ListObjectsArgs.class)))
            .thenAnswer(invocation -> {
                Item item = mock(Item.class);
                when(item.objectName()).thenReturn(objectKey);
                when(item.versionId()).thenReturn("recovered-stale-version");
                return List.of(new Result<>(item));
            });
        when(jdbcTemplate.query(
            anyString(),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            RowMapper<Object> mapper = invocation.getArgument(2);
            ResultSet row = mock(ResultSet.class);
            when(row.getLong("id")).thenReturn(901L);
            when(row.getString("bucket")).thenReturn("isolated-bim-lw");
            when(row.getString("object_key")).thenReturn(objectKey);
            when(row.getString("object_version")).thenReturn(null);
            when(row.getString("source_uri_digest"))
                .thenReturn("d".repeat(64));
            when(row.getString("migration_status"))
                .thenReturn("WRITE_INTENT");
            return List.of(mapper.mapRow(row, 0));
        });

        assertThat(service.reconcileStaleVerifiedBimArtifactWrites(10))
            .isEqualTo(1);

        ArgumentCaptor<String> querySql =
            ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<SqlParameterSource> queryParameters =
            ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbcTemplate).query(
            querySql.capture(),
            queryParameters.capture(),
            any(RowMapper.class)
        );
        assertThat(querySql.getValue()).contains(
            "migration_status IN",
            "WRITE_INTENT",
            "CLEANUP_PENDING",
            "LIMIT :limit"
        );
        assertThat(queryParameters.getValue().getValue("limit"))
            .isEqualTo(10);

        ArgumentCaptor<RemoveObjectArgs> removed =
            ArgumentCaptor.forClass(RemoveObjectArgs.class);
        verify(client).removeObject(removed.capture());
        assertThat(removed.getValue().versionId())
            .isEqualTo("recovered-stale-version");
    }

    @Test
    void staleAmbiguousWriteIntentBecomesOrphanedAndIsNeverDeleted()
        throws Exception {
        String objectKey = "bim-lw/isolation/ab/" + "c".repeat(32);
        when(client.listObjects(any(ListObjectsArgs.class)))
            .thenAnswer(invocation -> {
                Item first = mock(Item.class);
                Item second = mock(Item.class);
                when(first.objectName()).thenReturn(objectKey);
                when(first.versionId()).thenReturn("ambiguous-version-a");
                when(second.objectName()).thenReturn(objectKey);
                when(second.versionId()).thenReturn("ambiguous-version-b");
                return List.of(new Result<>(first), new Result<>(second));
            });
        when(jdbcTemplate.query(
            anyString(),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            RowMapper<Object> mapper = invocation.getArgument(2);
            ResultSet row = mock(ResultSet.class);
            when(row.getLong("id")).thenReturn(901L);
            when(row.getString("bucket")).thenReturn("isolated-bim-lw");
            when(row.getString("object_key")).thenReturn(objectKey);
            when(row.getString("object_version")).thenReturn(null);
            when(row.getString("source_uri_digest"))
                .thenReturn("d".repeat(64));
            when(row.getString("migration_status"))
                .thenReturn("WRITE_INTENT");
            return List.of(mapper.mapRow(row, 0));
        });

        assertThat(service.reconcileStaleVerifiedBimArtifactWrites(10))
            .isZero();

        ArgumentCaptor<String> orphanSql =
            ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<SqlParameterSource> orphanParameters =
            ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbcTemplate).update(
            orphanSql.capture(),
            orphanParameters.capture()
        );
        assertThat(orphanSql.getValue())
            .contains("migration_status = 'ORPHANED'");
        assertThat(orphanParameters.getValue().getValue("objectVersionId"))
            .isNull();
        verify(client, never()).removeObject(any());
    }

    @Test
    void missingVersionLeavesDurableEvidenceAndNeverCreatesDeleteMarker()
        throws Exception {
        when(client.getBucketVersioning(any(GetBucketVersioningArgs.class)))
            .thenReturn(new VersioningConfiguration(
                VersioningConfiguration.Status.ENABLED,
                null
            ));
        when(client.putObject(any())).thenReturn(mock(ObjectWriteResponse.class));
        when(client.statObject(any())).thenReturn(
            stat(CONTENT.length, MIME, null)
        );

        assertThatThrownBy(() -> service.writeVerifiedBimArtifact(
            CHECKSUM,
            MIME,
            (long) CONTENT.length,
            new ByteArrayInputStream(CONTENT)
        ))
            .isInstanceOfSatisfying(
                BusinessException.class,
                error -> {
                    assertThat(error.getCode())
                        .isEqualTo("BIM_ARTIFACT_COMPENSATION_FAILED");
                    assertThat(error.getSuppressed()).hasSize(2);
                }
            );

        ArgumentCaptor<String> ledgerSql =
            ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<SqlParameterSource> ledger =
            ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbcTemplate).update(
            ledgerSql.capture(),
            ledger.capture(),
            any(KeyHolder.class)
        );
        assertThat(ledgerSql.getValue()).contains(
            "'BIM_LW_ARTIFACT'",
            "'WRITE_INTENT'",
            "last_verified_at",
            "NULL"
        );
        assertThat(ledger.getValue().getValue("objectKey"))
            .asString()
            .matches("bim-lw/isolation/[0-9a-f]{2}/[0-9a-f]{32}");
        verify(jdbcTemplate, never()).update(
            anyString(),
            any(SqlParameterSource.class)
        );
        verify(client, never()).statObject(any());
        verify(client, never()).getObject(any());
        verify(client, never()).removeObject(any());
    }

    @Test
    void bucketVersioningTransitionAfterWriteFailsClosedBeforeLatestStat()
        throws Exception {
        when(client.getBucketVersioning(any(GetBucketVersioningArgs.class)))
            .thenReturn(
                new VersioningConfiguration(
                    VersioningConfiguration.Status.ENABLED,
                    null
                ),
                new VersioningConfiguration(
                    VersioningConfiguration.Status.SUSPENDED,
                    null
                )
            );

        assertThatThrownBy(() -> service.writeVerifiedBimArtifact(
            CHECKSUM,
            MIME,
            (long) CONTENT.length,
            new ByteArrayInputStream(CONTENT)
        ))
            .isInstanceOfSatisfying(
                BusinessException.class,
                error -> assertThat(error.getCode())
                    .isEqualTo("BIM_ARTIFACT_BUCKET_VERSIONING_REQUIRED")
            );

        verify(client, times(2)).getBucketVersioning(
            any(GetBucketVersioningArgs.class)
        );
        verify(client, never()).statObject(any());
        verify(client, never()).getObject(any());
        ArgumentCaptor<RemoveObjectArgs> removed =
            ArgumentCaptor.forClass(RemoveObjectArgs.class);
        verify(client).removeObject(removed.capture());
        assertThat(removed.getValue().versionId()).isEqualTo(VERSION_ID);
    }

    @Test
    void bucketVersioningTransitionDuringRemoteVerificationCannotBecomeStaged()
        throws Exception {
        when(client.getBucketVersioning(any(GetBucketVersioningArgs.class)))
            .thenReturn(
                new VersioningConfiguration(
                    VersioningConfiguration.Status.ENABLED,
                    null
                ),
                new VersioningConfiguration(
                    VersioningConfiguration.Status.ENABLED,
                    null
                ),
                new VersioningConfiguration(
                    VersioningConfiguration.Status.SUSPENDED,
                    null
                )
            );

        assertThatThrownBy(() -> service.writeVerifiedBimArtifact(
            CHECKSUM,
            MIME,
            (long) CONTENT.length,
            new ByteArrayInputStream(CONTENT)
        ))
            .isInstanceOfSatisfying(
                BusinessException.class,
                error -> assertThat(error.getCode())
                    .isEqualTo("BIM_ARTIFACT_BUCKET_VERSIONING_REQUIRED")
            );

        verify(client, times(3)).getBucketVersioning(
            any(GetBucketVersioningArgs.class)
        );
        ArgumentCaptor<String> ledgerUpdates =
            ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, times(3)).update(
            ledgerUpdates.capture(),
            any(SqlParameterSource.class)
        );
        assertThat(ledgerUpdates.getAllValues())
            .noneSatisfy(sql ->
                assertThat(sql).contains("migration_status = 'STAGED'")
            );
        ArgumentCaptor<RemoveObjectArgs> removed =
            ArgumentCaptor.forClass(RemoveObjectArgs.class);
        verify(client).removeObject(removed.capture());
        assertThat(removed.getValue().versionId()).isEqualTo(VERSION_ID);
    }

    @Test
    void suspendedBucketIsRejectedBeforeAnyArtifactWrite() throws Exception {
        when(client.getBucketVersioning(any(GetBucketVersioningArgs.class)))
            .thenReturn(new VersioningConfiguration(
                VersioningConfiguration.Status.SUSPENDED,
                null
            ));

        assertThatThrownBy(() -> service.writeVerifiedBimArtifact(
            CHECKSUM,
            MIME,
            (long) CONTENT.length,
            new ByteArrayInputStream(CONTENT)
        ))
            .isInstanceOfSatisfying(
                BusinessException.class,
                error -> assertThat(error.getCode())
                    .isEqualTo("BIM_ARTIFACT_BUCKET_VERSIONING_REQUIRED")
            );

        verify(client, never()).putObject(any());
        verify(client, never()).removeObject(any());
    }

    private static StorageService.VerifiedBimArtifactObject stagedObject(
        long storageObjectId
    ) {
        return new StorageService.VerifiedBimArtifactObject(
            storageObjectId,
            new StorageService.ObjectWriteResult(
                "MINIO",
                "isolated-bim-lw",
                "bim-lw/isolation/ab/" + "c".repeat(32),
                "isolated-etag",
                CHECKSUM,
                MIME,
                (long) CONTENT.length,
                "d".repeat(64),
                Instant.parse("2026-07-25T03:00:00Z")
            ),
            VERSION_ID
        );
    }

    private static List<StorageService.VerifiedBimArtifactObject> stagedBatch() {
        return java.util.stream.LongStream.rangeClosed(901L, 909L)
            .mapToObj(VerifiedBimArtifactWriteTest::stagedObject)
            .toList();
    }

    private void stubV2BatchRows(
        String batch,
        String attempt,
        String command,
        String migrationStatus,
        boolean deleted
    ) throws Exception {
        stubV2BatchRows(
            batch,
            attempt,
            command,
            migrationStatus,
            deleted,
            true
        );
    }

    private void stubV2BatchRows(
        String batch,
        String attempt,
        String command,
        String migrationStatus,
        boolean deleted,
        boolean includeManifest
    ) throws Exception {
        String batchDigest = sha256((
            "BIM_LW_ARTIFACT_V2_BATCH\u0000" + batch + "\u0000" + attempt
        ).getBytes(StandardCharsets.UTF_8));
        List<String> slots = new java.util.ArrayList<>(List.of(
            "FRAGMENTS_MODEL",
            "PROPERTIES",
            "RELATIONS",
            "COMPONENT_INDEX",
            "MODEL_METADATA",
            "QUALITY_REPORT",
            "THUMBNAIL_IMAGE",
            "PREVIEW_IMAGE"
        ));
        if (includeManifest) {
            slots.add("MANIFEST");
        }
        when(jdbcTemplate.query(
            argThat(sql -> sql != null && sql.contains(
                "source_uri_digest = :batchDigest"
            ) && !sql.contains("object_key LIKE :slotPrefix")),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            RowMapper<Object> mapper = invocation.getArgument(2);
            return v2BatchRows(
                mapper,
                batch,
                attempt,
                command,
                migrationStatus,
                deleted,
                slots
            );
        });
    }

    private void stubV2BatchRowsBeforeAndAfterSeal(
        String batch,
        String attempt,
        String command
    ) {
        AtomicInteger batchReads = new AtomicInteger();
        when(jdbcTemplate.query(
            argThat(sql ->
                sql != null
                    && sql.contains("source_uri_digest = :batchDigest")
                    && !sql.contains("object_key LIKE :slotPrefix")
            ),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            RowMapper<Object> mapper = invocation.getArgument(2);
            List<String> slots = new java.util.ArrayList<>(List.of(
                "FRAGMENTS_MODEL",
                "PROPERTIES",
                "RELATIONS",
                "COMPONENT_INDEX",
                "MODEL_METADATA",
                "QUALITY_REPORT",
                "THUMBNAIL_IMAGE",
                "PREVIEW_IMAGE"
            ));
            if (batchReads.incrementAndGet() > 1) {
                slots.add("MANIFEST");
            }
            return v2BatchRows(
                mapper,
                batch,
                attempt,
                command,
                "STAGED",
                false,
                slots
            );
        });
    }

    private List<Object> v2BatchRows(
        RowMapper<Object> mapper,
        String batch,
        String attempt,
        String command,
        String migrationStatus,
        boolean deleted,
        List<String> slots
    ) throws Exception {
        String batchDigest = sha256((
            "BIM_LW_ARTIFACT_V2_BATCH\u0000" + batch + "\u0000" + attempt
        ).getBytes(StandardCharsets.UTF_8));
        java.util.ArrayList<Object> rows = new java.util.ArrayList<>();
        int index = 0;
        for (String slot : slots) {
            index++;
            String operationDigest = sha256((
                "BIM_LW_ARTIFACT_V2_SLOT\u0000"
                    + batch
                    + "\u0000"
                    + attempt
                    + "\u0000"
                    + slot
                    + "\u0000"
                    + command
            ).getBytes(StandardCharsets.UTF_8));
            String slotPath = slot.toLowerCase(java.util.Locale.ROOT)
                .replace('_', '-');
            ResultSet row = mock(ResultSet.class);
            when(row.getLong("id")).thenReturn(900L + index);
            when(row.getString("bucket")).thenReturn("isolated-bim-lw");
            when(row.getString("object_key")).thenReturn(
                "bim-lw/v2/isolation/"
                    + batchDigest.substring(0, 2)
                    + "/"
                    + batchDigest
                    + "/"
                    + slotPath
                    + "/"
                    + operationDigest
            );
            when(row.getString("object_version"))
                .thenReturn("version-" + index);
            when(row.getString("checksum")).thenReturn(CHECKSUM);
            when(row.getString("content_type")).thenReturn(MIME);
            when(row.getObject("size_bytes", Long.class))
                .thenReturn((long) CONTENT.length);
            when(row.getString("source_uri_digest")).thenReturn(batchDigest);
            when(row.getString("source_path_digest"))
                .thenReturn(operationDigest);
            when(row.getString("storage_state"))
                .thenReturn(deleted ? "DELETED" : "OBJECT_STORED");
            when(row.getString("migration_status"))
                .thenReturn(migrationStatus);
            when(row.getBoolean("deleted")).thenReturn(deleted);
            rows.add(mapper.mapRow(row, index - 1));
        }
        return rows;
    }

    private void stubV2ManifestSlotRow(
        String batch,
        String attempt,
        String command
    ) throws Exception {
        String batchDigest = sha256((
            "BIM_LW_ARTIFACT_V2_BATCH\u0000" + batch + "\u0000" + attempt
        ).getBytes(StandardCharsets.UTF_8));
        String operationDigest = sha256((
            "BIM_LW_ARTIFACT_V2_SLOT\u0000"
                + batch
                + "\u0000"
                + attempt
                + "\u0000MANIFEST\u0000"
                + command
        ).getBytes(StandardCharsets.UTF_8));
        ResultSet row = mock(ResultSet.class);
        when(row.getLong("id")).thenReturn(909L);
        when(row.getString("bucket")).thenReturn("isolated-bim-lw");
        when(row.getString("object_key")).thenReturn(
            "bim-lw/v2/isolation/"
                + batchDigest.substring(0, 2)
                + "/"
                + batchDigest
                + "/manifest/"
                + operationDigest
        );
        when(row.getString("object_version")).thenReturn("version-9");
        when(row.getString("checksum")).thenReturn(CHECKSUM);
        when(row.getString("content_type")).thenReturn(MIME);
        when(row.getObject("size_bytes", Long.class))
            .thenReturn((long) CONTENT.length);
        when(row.getString("source_uri_digest")).thenReturn(batchDigest);
        when(row.getString("source_path_digest"))
            .thenReturn(operationDigest);
        when(row.getString("storage_state")).thenReturn("OBJECT_STORED");
        when(row.getString("migration_status")).thenReturn("STAGED");
        when(row.getBoolean("deleted")).thenReturn(false);
        when(jdbcTemplate.query(
            argThat(sql ->
                sql != null && sql.contains("object_key LIKE :slotPrefix")
            ),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            RowMapper<Object> mapper = invocation.getArgument(2);
            return List.of(mapper.mapRow(row, 0));
        });
    }

    private static List<String> v2PayloadHandles(
        String batch,
        String attempt,
        String command
    ) {
        return List.of(
            "FRAGMENTS_MODEL",
            "PROPERTIES",
            "RELATIONS",
            "COMPONENT_INDEX",
            "MODEL_METADATA",
            "QUALITY_REPORT",
            "THUMBNAIL_IMAGE",
            "PREVIEW_IMAGE"
        ).stream().map(slot -> "bimart_" + sha256((
            "BIM_LW_ARTIFACT_V2_SLOT\u0000"
                + batch
                + "\u0000"
                + attempt
                + "\u0000"
                + slot
                + "\u0000"
                + command
        ).getBytes(StandardCharsets.UTF_8))).toList();
    }

    private static StorageProperties storageProperties() {
        StorageProperties properties = new StorageProperties();
        StorageProperties.ObjectStorageProvider minio =
            new StorageProperties.ObjectStorageProvider();
        minio.setEnabled(true);
        minio.setEndpoint("http://127.0.0.1:1");
        minio.setAccessKey("isolated-test");
        minio.setSecretKey("isolated-test-secret");
        minio.setDefaultBucket("isolated");
        properties.setMinio(minio);
        return properties;
    }

    private static StatObjectResponse stat(long size, String contentType) {
        return stat(size, contentType, null);
    }

    private static StatObjectResponse stat(
        long size,
        String contentType,
        String versionId
    ) {
        Headers headers = new Headers.Builder()
            .add("Content-Length", String.valueOf(size))
            .add("ETag", "isolated-etag")
            .add("Last-Modified", "Sat, 25 Jul 2026 03:00:00 GMT")
            .add("Content-Type", contentType)
            .add(
                "x-amz-version-id",
                versionId == null ? "" : versionId
            )
            .build();
        return new StatObjectResponse(
            headers,
            "isolated",
            null,
            "opaque-object"
        );
    }

    private static GetObjectResponse object(byte[] content) {
        Headers headers = new Headers.Builder()
            .add("Content-Length", String.valueOf(content.length))
            .build();
        return new GetObjectResponse(
            headers,
            "isolated",
            null,
            "opaque-object",
            new ByteArrayInputStream(content)
        );
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(content)
            );
        } catch (Exception impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
