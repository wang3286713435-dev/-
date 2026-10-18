package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.minio.GetObjectArgs;
import io.minio.GetObjectResponse;
import io.minio.MinioClient;
import io.minio.StatObjectArgs;
import io.minio.StatObjectResponse;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import okhttp3.Headers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

class VerifiedBimArtifactV2PayloadReadTest {

    private static final byte[] CONTENT =
        "exact-staged-payload".getBytes(StandardCharsets.UTF_8);
    private static final String CHECKSUM = sha256(CONTENT);
    private static final String MIME = "application/json";
    private static final String VERSION_ID = "version-exact-71";
    private static final String BATCH = "bimbatch_" + "1".repeat(64);
    private static final String ATTEMPT = "bimattempt_" + "2".repeat(64);
    private static final String COMMAND = "bimcmd_" + "3".repeat(64);
    private static final String SLOT = "PROPERTIES";

    private MinioClient client;
    private NamedParameterJdbcTemplate jdbcTemplate;
    private StorageService service;

    @BeforeEach
    void setUp() {
        client = mock(MinioClient.class);
        jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        StorageProperties properties = storageProperties();
        service = new StorageService(properties, jdbcTemplate) {
            @Override
            MinioClient minioClient(
                StorageProperties.ObjectStorageProvider ignored
            ) {
                return client;
            }
        };
    }

    @Test
    void opensOnlyTheExactLedgerBoundStagedObjectVersion() throws Exception {
        String operationDigest = operationDigest(
            BATCH,
            ATTEMPT,
            COMMAND,
            SLOT
        );
        stubExactRow(operationDigest, "STAGED", false);
        when(client.statObject(any())).thenReturn(
            stat(CONTENT.length, MIME, VERSION_ID)
        );
        when(client.getObject(any())).thenReturn(object(CONTENT));

        StorageService.VerifiedBimArtifactV2PayloadContent content =
            service.openStagedVerifiedBimArtifactV2Payload(
                BATCH,
                ATTEMPT,
                COMMAND,
                SLOT,
                "bimart_" + operationDigest,
                CHECKSUM,
                MIME,
                CONTENT.length
            );

        try (var input = content.inputStream()) {
            assertThat(input.readAllBytes()).isEqualTo(CONTENT);
        }
        assertThat(content.checksum()).isEqualTo(CHECKSUM);
        assertThat(content.contentType()).isEqualTo(MIME);
        assertThat(content.sizeBytes()).isEqualTo(CONTENT.length);

        ArgumentCaptor<SqlParameterSource> parameters =
            ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbcTemplate).query(
            argThat(sql -> sql.contains("source_provider = 'BIM_LW_ARTIFACT'")
                && sql.contains("migration_status = 'STAGED'")
                && sql.contains("deleted = 0")),
            parameters.capture(),
            any(RowMapper.class)
        );
        assertThat(parameters.getValue().getValue("batchDigest"))
            .isEqualTo(batchDigest(BATCH, ATTEMPT));
        assertThat(parameters.getValue().getValue("operationDigest"))
            .isEqualTo(operationDigest);

        ArgumentCaptor<StatObjectArgs> statArgs =
            ArgumentCaptor.forClass(StatObjectArgs.class);
        verify(client).statObject(statArgs.capture());
        assertThat(statArgs.getValue().bucket()).isEqualTo("isolated-bim-lw");
        assertThat(statArgs.getValue().object())
            .endsWith("/properties/" + operationDigest);
        assertThat(statArgs.getValue().versionId()).isEqualTo(VERSION_ID);
        ArgumentCaptor<GetObjectArgs> getArgs =
            ArgumentCaptor.forClass(GetObjectArgs.class);
        verify(client).getObject(getArgs.capture());
        assertThat(getArgs.getValue().bucket()).isEqualTo("isolated-bim-lw");
        assertThat(getArgs.getValue().object())
            .endsWith("/properties/" + operationDigest);
        assertThat(getArgs.getValue().versionId()).isEqualTo(VERSION_ID);
    }

    @Test
    void returnedContentCannotSerializePhysicalStorageCoordinates() {
        StorageService.VerifiedBimArtifactV2PayloadContent content =
            new StorageService.VerifiedBimArtifactV2PayloadContent(
                new ByteArrayInputStream(CONTENT),
                CHECKSUM,
                MIME,
                CONTENT.length
            );

        assertThat(Arrays.stream(
            StorageService.VerifiedBimArtifactV2PayloadContent.class
                .getDeclaredFields()
        ).map(java.lang.reflect.Field::getName))
            .containsExactly(
                "inputStream",
                "checksum",
                "contentType",
                "sizeBytes"
            )
            .doesNotContain(
                "bucket",
                "objectKey",
                "versionId",
                "storageObjectId"
            );
        assertThat(content.toString())
            .doesNotContain(
                "bucket",
                "objectKey",
                "versionId",
                "storageObjectId",
                "InputStream"
            );
    }

    @Test
    void rejectsAnInvalidExpectedChecksumBeforeReadingTheLedger() {
        String operationDigest = operationDigest(
            BATCH,
            ATTEMPT,
            COMMAND,
            SLOT
        );

        assertThatThrownBy(() ->
            service.openStagedVerifiedBimArtifactV2Payload(
                BATCH,
                ATTEMPT,
                COMMAND,
                SLOT,
                "bimart_" + operationDigest,
                "not-a-sha256",
                MIME,
                CONTENT.length
            )
        ).isInstanceOfSatisfying(
            com.zhuoyu.delivery.shared.exception.BusinessException.class,
            error -> assertThat(error.getCode())
                .isEqualTo("BIM_ARTIFACT_V2_PAYLOAD_EVIDENCE_INVALID")
        );

        verifyNoInteractions(jdbcTemplate, client);
    }

    @Test
    void rejectsAHandleFromAnotherBatchBeforeAnyStorageRead() {
        String otherBatch = "bimbatch_" + "4".repeat(64);
        String originalOperation = operationDigest(
            BATCH,
            ATTEMPT,
            COMMAND,
            SLOT
        );

        assertInvalidEvidence(() ->
            service.openStagedVerifiedBimArtifactV2Payload(
                otherBatch,
                ATTEMPT,
                COMMAND,
                SLOT,
                "bimart_" + originalOperation,
                CHECKSUM,
                MIME,
                CONTENT.length
            )
        );

        verifyNoInteractions(jdbcTemplate, client);
    }

    @Test
    void rejectsAHandleBoundToAnotherSlotBeforeAnyStorageRead() {
        String propertiesOperation = operationDigest(
            BATCH,
            ATTEMPT,
            COMMAND,
            SLOT
        );

        assertInvalidEvidence(() ->
            service.openStagedVerifiedBimArtifactV2Payload(
                BATCH,
                ATTEMPT,
                COMMAND,
                "RELATIONS",
                "bimart_" + propertiesOperation,
                CHECKSUM,
                MIME,
                CONTENT.length
            )
        );

        verifyNoInteractions(jdbcTemplate, client);
    }

    @Test
    void rejectsAMissingAuthoritativeLedgerRowWithoutCallingMinio() {
        String operation = operationDigest(BATCH, ATTEMPT, COMMAND, SLOT);

        assertInvalidEvidence(() ->
            service.openStagedVerifiedBimArtifactV2Payload(
                BATCH,
                ATTEMPT,
                COMMAND,
                SLOT,
                "bimart_" + operation,
                CHECKSUM,
                MIME,
                CONTENT.length
            )
        );

        verifyNoInteractions(client);
    }

    @Test
    void rejectsCleanupOrDeletedLedgerEvidenceWithoutCallingMinio()
        throws Exception {
        String operation = operationDigest(BATCH, ATTEMPT, COMMAND, SLOT);
        stubExactRow(operation, "CLEANUP_PENDING", true);

        assertInvalidEvidence(() ->
            service.openStagedVerifiedBimArtifactV2Payload(
                BATCH,
                ATTEMPT,
                COMMAND,
                SLOT,
                "bimart_" + operation,
                CHECKSUM,
                MIME,
                CONTENT.length
            )
        );

        verifyNoInteractions(client);
    }

    @Test
    void rejectsWrongExpectedMetadataWithoutCallingMinio() throws Exception {
        String operation = operationDigest(BATCH, ATTEMPT, COMMAND, SLOT);
        stubExactRow(operation, "STAGED", false);

        assertInvalidEvidence(() ->
            service.openStagedVerifiedBimArtifactV2Payload(
                BATCH,
                ATTEMPT,
                COMMAND,
                SLOT,
                "bimart_" + operation,
                "a".repeat(64),
                MIME,
                CONTENT.length
            )
        );

        verifyNoInteractions(client);
    }

    @Test
    void rejectsAnAlreadyCompletedPayloadBecauseValidationIsPrePublication()
        throws Exception {
        String operation = operationDigest(BATCH, ATTEMPT, COMMAND, SLOT);
        stubExactRow(operation, "COMPLETED", false);

        assertInvalidEvidence(() ->
            service.openStagedVerifiedBimArtifactV2Payload(
                BATCH,
                ATTEMPT,
                COMMAND,
                SLOT,
                "bimart_" + operation,
                CHECKSUM,
                MIME,
                CONTENT.length
            )
        );

        verifyNoInteractions(client);
    }

    @Test
    void rejectsRemoteMetadataFromAnotherExactObjectVersion()
        throws Exception {
        String operation = operationDigest(BATCH, ATTEMPT, COMMAND, SLOT);
        stubExactRow(operation, "STAGED", false);
        when(client.statObject(any())).thenReturn(
            stat(CONTENT.length, MIME, "different-version")
        );

        assertInvalidEvidence(() ->
            service.openStagedVerifiedBimArtifactV2Payload(
                BATCH,
                ATTEMPT,
                COMMAND,
                SLOT,
                "bimart_" + operation,
                CHECKSUM,
                MIME,
                CONTENT.length
            )
        );
    }

    private void stubExactRow(
        String operationDigest,
        String migrationStatus,
        boolean deleted
    ) throws Exception {
        String batchDigest = batchDigest(BATCH, ATTEMPT);
        ResultSet row = mock(ResultSet.class);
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
        when(row.getString("migration_status"))
            .thenReturn(migrationStatus);
        when(row.getBoolean("deleted")).thenReturn(deleted);
        when(jdbcTemplate.query(
            any(String.class),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            RowMapper<Object> mapper = invocation.getArgument(2);
            return List.of(mapper.mapRow(row, 0));
        });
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

    private static String batchDigest(String batch, String attempt) {
        return sha256((
            "BIM_LW_ARTIFACT_V2_BATCH\u0000" + batch + "\u0000" + attempt
        ).getBytes(StandardCharsets.UTF_8));
    }

    private static String operationDigest(
        String batch,
        String attempt,
        String command,
        String slot
    ) {
        return sha256((
            "BIM_LW_ARTIFACT_V2_SLOT\u0000"
                + batch
                + "\u0000"
                + attempt
                + "\u0000"
                + slot
                + "\u0000"
                + command
        ).getBytes(StandardCharsets.UTF_8));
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
            .add("x-amz-version-id", versionId)
            .build();
        return new StatObjectResponse(
            headers,
            "isolated-bim-lw",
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
            "isolated-bim-lw",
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

    private static void assertInvalidEvidence(
        org.assertj.core.api.ThrowableAssert.ThrowingCallable call
    ) {
        assertThatThrownBy(call).isInstanceOfSatisfying(
            com.zhuoyu.delivery.shared.exception.BusinessException.class,
            error -> {
                assertThat(error.getCode())
                    .isEqualTo("BIM_ARTIFACT_V2_PAYLOAD_EVIDENCE_INVALID");
                assertThat(error.getMessage())
                    .doesNotContain(
                        "isolated-bim-lw",
                        "bim-lw/v2/isolation",
                        "version-exact",
                        "bimart_",
                        "source_uri_digest",
                        "source_path_digest"
                    );
            }
        );
    }
}
