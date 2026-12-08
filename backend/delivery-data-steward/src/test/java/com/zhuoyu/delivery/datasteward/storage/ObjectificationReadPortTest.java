package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.storage.port.ObjectificationReadPort;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceBinding;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantTestSupport;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrant;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceExecutionScope;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantRequest;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import io.minio.GetObjectArgs;
import io.minio.GetObjectResponse;
import io.minio.MinioClient;
import io.minio.StatObjectArgs;
import io.minio.StatObjectResponse;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import okhttp3.Headers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.scheduling.annotation.Scheduled;

class ObjectificationReadPortTest {

    private static final String CHECKSUM = "a".repeat(64);
    private static final long PROJECT_ID = 503L;
    private static final long FILE_ID = 3813L;
    private static final long OBJECT_VERSION_ID = 3026L;
    private static final long STORAGE_OBJECT_ID = 4026L;
    private static final long SIZE_BYTES = 1024L;
    private static final String PHYSICAL_VERSION_ID = "minio-version-7";
    private static final String OBJECT_KEY = "项目/一期/模型 终版.rvt";

    private NamedParameterJdbcTemplate jdbcTemplate;
    private MinioClient client;
    private StorageProperties properties;
    private ExactSourceGrantTestSupport.Pair capabilities;
    private StorageService service;

    @Test
    void resumableScanReadUsesOnlyTheExactPhysicalPin() throws Exception {
        String etag = "a".repeat(32) + "-2";
        String key = "objects/ab/" + "b".repeat(32);
        var byEtag = new StorageService.ObjectWriteResult("MINIO", "isolated", key, etag, CHECKSUM,
            "application/ifc", SIZE_BYTES, CHECKSUM, Instant.EPOCH);
        try (var response = mock(GetObjectResponse.class)) {
            when(client.getObject(any(GetObjectArgs.class))).thenReturn(response);
            assertThat(service.openPinnedResumableUploadObject(byEtag)).isSameAs(response);
            var arguments = ArgumentCaptor.forClass(GetObjectArgs.class);
            verify(client).getObject(arguments.capture());
            assertThat(arguments.getValue().matchETag()).isEqualTo(etag);
            assertThat(arguments.getValue().versionId()).isNull();
        }
    }

    @Test
    void resumableScanReadDoesNotFallBackAfterPinnedReadFailure() throws Exception {
        var source = new StorageService.ObjectWriteResult("MINIO", "isolated", "objects/ab/" + "b".repeat(32),
            "a".repeat(32), CHECKSUM, "application/ifc", SIZE_BYTES, CHECKSUM, Instant.EPOCH, PHYSICAL_VERSION_ID);
        when(client.getObject(any(GetObjectArgs.class))).thenThrow(new IOException("isolated storage rejection"));
        assertThatThrownBy(() -> service.openPinnedResumableUploadObject(source)).isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", "UPLOAD_FINAL_STORAGE_UNAVAILABLE");
        var arguments = ArgumentCaptor.forClass(GetObjectArgs.class);
        verify(client).getObject(arguments.capture());
        assertThat(arguments.getValue().versionId()).isEqualTo(PHYSICAL_VERSION_ID);
        assertThat(arguments.getValue().matchETag()).isNull();
    }

    @Test
    void resumableScanReadRejectsMissingOrWeakPinBeforeStorageAccess() throws Exception {
        var source = new StorageService.ObjectWriteResult("MINIO", "isolated", "objects/ab/" + "b".repeat(32),
            "W/\"weak\"", CHECKSUM, "application/ifc", SIZE_BYTES, CHECKSUM, Instant.EPOCH);
        assertThatThrownBy(() -> service.openPinnedResumableUploadObject(source)).isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", "UPLOAD_FINAL_OBJECT_INVALID");
        verify(client, never()).getObject(any(GetObjectArgs.class));
    }

    @BeforeEach
    void setUp() throws Exception {
        properties = new StorageProperties();
        StorageProperties.ObjectStorageProvider minio =
            new StorageProperties.ObjectStorageProvider();
        minio.setEnabled(true);
        minio.setEndpoint("http://127.0.0.1:1");
        minio.setAccessKey("isolated-test");
        minio.setSecretKey("isolated-test-secret");
        minio.setDefaultBucket("isolated");
        properties.setMinio(minio);

        jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        client = mock(MinioClient.class);
        capabilities = ExactSourceGrantTestSupport.create(
            java.time.Duration.ofMinutes(30)
        );
        service = new StorageService(
            properties,
            jdbcTemplate,
            null,
            capabilities.validator()
        ) {
            @Override
            MinioClient minioClient(StorageProperties.ObjectStorageProvider config) {
                return client;
            }
        };

        when(jdbcTemplate.query(
            any(String.class),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            RowMapper<?> mapper = invocation.getArgument(2);
            return List.of(mapper.mapRow(pinnedObject(false, CHECKSUM), 0));
        });
        Headers statHeaders = new Headers.Builder()
            .add("Content-Length", String.valueOf(SIZE_BYTES))
            .add("ETag", "isolated-etag")
            .add("Last-Modified", "Sat, 25 Jul 2026 03:00:00 GMT")
            .add("Content-Type", "application/x-rvt")
            .add("x-amz-version-id", PHYSICAL_VERSION_ID)
            .build();
        when(client.statObject(any())).thenReturn(
            new StatObjectResponse(statHeaders, "isolated", null, "opaque-object"));
    }

    @Test
    void workerOffStorageServiceRejectsExactSourceBeforeLedgerRead() {
        ExactSourceGrantTestSupport.Pair capabilities =
            ExactSourceGrantTestSupport.create(java.time.Duration.ofMinutes(30));
        ExactSourceGrant grant = capabilities.issuer().issue(
            request(new ExactSourceBinding(
                PROJECT_ID,
                FILE_ID,
                9001L,
                9101L,
                OBJECT_VERSION_ID,
                STORAGE_OBJECT_ID,
                PHYSICAL_VERSION_ID,
                CHECKSUM,
                SIZE_BYTES,
                "application/x-rvt",
                "RVT"
            ))
        );
        StorageService workerOff = new StorageService(
            properties,
            jdbcTemplate
        );

        assertThatThrownBy(() -> workerOff.describe(grant))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode())
                    .isEqualTo("OBJECTIFIED_SOURCE_GRANT_DISABLED"));

        verify(jdbcTemplate, never()).query(
            any(String.class),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        );
    }

    @Test
    void exactGrantPinsRevisionBindingAndPhysicalObjectVersion() throws Exception {
        ExactSourceGrant grant = capabilities.issuer().issue(
            request(new ExactSourceBinding(
                PROJECT_ID,
                FILE_ID,
                9001L,
                9101L,
                OBJECT_VERSION_ID,
                STORAGE_OBJECT_ID,
                PHYSICAL_VERSION_ID,
                CHECKSUM,
                SIZE_BYTES,
                "application/x-rvt",
                "RVT"
            )));

        ObjectificationReadPort.ObjectifiedSource source = service.describe(
            grant
        );

        assertThat(source.revisionId()).isEqualTo(9001L);
        assertThat(source.sourceRevisionObjectId()).isEqualTo(9101L);
        assertThat(source.sourceObjectVersionId()).isEqualTo(OBJECT_VERSION_ID);
        assertThat(source.sourceStorageObjectId()).isEqualTo(STORAGE_OBJECT_ID);
        assertThat(source.sourcePhysicalObjectVersionId())
            .isEqualTo(PHYSICAL_VERSION_ID);
        assertThat(source.contentType()).isEqualTo("application/x-rvt");
        assertThat(source.sourceFormat()).isEqualTo("RVT");
        ArgumentCaptor<StatObjectArgs> statArgs = ArgumentCaptor.forClass(
            StatObjectArgs.class
        );
        verify(client).statObject(statArgs.capture());
        assertThat(statArgs.getValue().versionId())
            .isEqualTo(PHYSICAL_VERSION_ID);
    }

    @Test
    void legacyGenericMimeMayBeRefinedByConcreteObjectMetadata() throws Exception {
        ResultSet row = pinnedObject(false, CHECKSUM);
        when(row.getString("revision_mime_type"))
            .thenReturn("application/octet-stream");
        when(row.getString("version_content_type"))
            .thenReturn("application/octet-stream");
        when(row.getString("object_content_type"))
            .thenReturn("application/octet-stream");
        when(row.getString("content_type"))
            .thenReturn("application/octet-stream");
        usePinnedObject(row);
        ExactSourceGrant grant = capabilities.issuer().issue(
            request(new ExactSourceBinding(
                PROJECT_ID,
                FILE_ID,
                9001L,
                9101L,
                OBJECT_VERSION_ID,
                STORAGE_OBJECT_ID,
                PHYSICAL_VERSION_ID,
                CHECKSUM,
                SIZE_BYTES,
                "application/octet-stream",
                "RVT"
            ))
        );

        ObjectificationReadPort.ObjectifiedSource source = service.describe(
            grant
        );

        assertThat(source.contentType()).isEqualTo("application/x-rvt");
    }

    @Test
    void legacyGenericMimeAliasesAreEquivalent() throws Exception {
        ResultSet row = pinnedObject(false, CHECKSUM);
        when(row.getString("revision_mime_type"))
            .thenReturn("application/octet-stream");
        when(row.getString("version_content_type"))
            .thenReturn("application/octet-stream");
        when(row.getString("object_content_type"))
            .thenReturn("application/octet-stream");
        when(row.getString("content_type"))
            .thenReturn("application/octet-stream");
        usePinnedObject(row);
        Headers statHeaders = new Headers.Builder()
            .add("Content-Length", String.valueOf(SIZE_BYTES))
            .add("ETag", "isolated-etag")
            .add("Last-Modified", "Sat, 25 Jul 2026 03:00:00 GMT")
            .add("Content-Type", "binary/octet-stream")
            .add("x-amz-version-id", PHYSICAL_VERSION_ID)
            .build();
        when(client.statObject(any())).thenReturn(
            new StatObjectResponse(
                statHeaders,
                "isolated",
                null,
                "opaque-object"
            )
        );
        ExactSourceGrant grant = capabilities.issuer().issue(
            request(new ExactSourceBinding(
                PROJECT_ID,
                FILE_ID,
                9001L,
                9101L,
                OBJECT_VERSION_ID,
                STORAGE_OBJECT_ID,
                PHYSICAL_VERSION_ID,
                CHECKSUM,
                SIZE_BYTES,
                "application/octet-stream",
                "RVT"
            ))
        );

        ObjectificationReadPort.ObjectifiedSource source = service.describe(
            grant
        );

        assertThat(source.contentType()).isEqualTo("binary/octet-stream");
    }

    @Test
    void canonicalIfcMayReadLegacyGenericPhysicalObjectMetadata()
        throws Exception {
        ResultSet row = pinnedObject(false, CHECKSUM);
        when(row.getString("original_name")).thenReturn("sample-model.ifc");
        when(row.getString("revision_mime_type"))
            .thenReturn("application/ifc");
        when(row.getString("version_content_type"))
            .thenReturn("application/ifc");
        when(row.getString("object_content_type"))
            .thenReturn("application/ifc");
        when(row.getString("content_type")).thenReturn("application/ifc");
        usePinnedObject(row);
        Headers statHeaders = new Headers.Builder()
            .add("Content-Length", String.valueOf(SIZE_BYTES))
            .add("ETag", "isolated-etag")
            .add("Last-Modified", "Sat, 25 Jul 2026 03:00:00 GMT")
            .add("Content-Type", "application/octet-stream")
            .add("x-amz-version-id", PHYSICAL_VERSION_ID)
            .build();
        when(client.statObject(any())).thenReturn(
            new StatObjectResponse(
                statHeaders,
                "isolated",
                null,
                "opaque-object"
            )
        );
        ExactSourceGrant grant = capabilities.issuer().issue(
            request(new ExactSourceBinding(
                PROJECT_ID,
                FILE_ID,
                9001L,
                9101L,
                OBJECT_VERSION_ID,
                STORAGE_OBJECT_ID,
                PHYSICAL_VERSION_ID,
                CHECKSUM,
                SIZE_BYTES,
                "application/ifc",
                "IFC"
            ))
        );

        ObjectificationReadPort.ObjectifiedSource source = service.describe(
            grant
        );

        assertThat(source.contentType()).isEqualTo("application/ifc");
        assertThat(source.sourceFormat()).isEqualTo("IFC");
    }

    @Test
    void canonicalRvtStillRejectsGenericPhysicalObjectMetadata()
        throws Exception {
        Headers statHeaders = new Headers.Builder()
            .add("Content-Length", String.valueOf(SIZE_BYTES))
            .add("ETag", "isolated-etag")
            .add("Last-Modified", "Sat, 25 Jul 2026 03:00:00 GMT")
            .add("Content-Type", "application/octet-stream")
            .add("x-amz-version-id", PHYSICAL_VERSION_ID)
            .build();
        when(client.statObject(any())).thenReturn(
            new StatObjectResponse(
                statHeaders,
                "isolated",
                null,
                "opaque-object"
            )
        );

        assertThatThrownBy(() -> service.describe(grant(CHECKSUM)))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode())
                    .isEqualTo("OBJECTIFIED_SOURCE_MIME_MISMATCH"));
    }

    @Test
    void mixedIfcLedgerStillFailsClosedBeforePhysicalRead() throws Exception {
        ResultSet row = pinnedObject(false, CHECKSUM);
        when(row.getString("original_name")).thenReturn("sample-model.ifc");
        when(row.getString("revision_mime_type"))
            .thenReturn("application/ifc");
        when(row.getString("version_content_type"))
            .thenReturn("application/octet-stream");
        when(row.getString("object_content_type"))
            .thenReturn("application/ifc");
        when(row.getString("content_type")).thenReturn("application/ifc");
        usePinnedObject(row);
        ExactSourceGrant grant = capabilities.issuer().issue(
            request(new ExactSourceBinding(
                PROJECT_ID,
                FILE_ID,
                9001L,
                9101L,
                OBJECT_VERSION_ID,
                STORAGE_OBJECT_ID,
                PHYSICAL_VERSION_ID,
                CHECKSUM,
                SIZE_BYTES,
                "application/ifc",
                "IFC"
            ))
        );

        assertThatThrownBy(() -> service.describe(grant))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode())
                    .isEqualTo("OBJECTIFIED_SOURCE_MIME_MISMATCH"));

        verify(client, never()).statObject(any());
    }

    @Test
    void exactTupleUsesMinioOffsetAndLengthWithoutExposingLocation() throws Exception {
        byte[] expected = new byte[] {1, 2, 3, 4};
        Headers rangeHeaders = new Headers.Builder()
            .add("Content-Length", String.valueOf(expected.length))
            .build();
        when(client.getObject(any())).thenReturn(new GetObjectResponse(
            rangeHeaders,
            "isolated",
            null,
            "opaque-object",
            new ByteArrayInputStream(expected)
        ));

        ExactSourceGrant grant = grant(CHECKSUM);
        ObjectificationReadPort.ObjectifiedSource source = service.describe(grant);
        assertThat(source.projectId()).isEqualTo(PROJECT_ID);
        assertThat(source.fileId()).isEqualTo(FILE_ID);
        assertThat(source.sourceObjectVersionId()).isEqualTo(OBJECT_VERSION_ID);
        assertThat(source.sourceFormat()).isEqualTo("RVT");
        assertThat(source.contentType()).isEqualTo("application/x-rvt");
        assertThat(source.toString()).doesNotContain("isolated", "opaque-object");

        try (ObjectificationReadPort.ObjectRange range = service.openRange(
            grant,
            0L,
            expected.length
        )) {
            assertThat(range.inputStream().readAllBytes()).containsExactly(expected);
            assertThat(range.totalSizeBytes()).isEqualTo(SIZE_BYTES);
            assertThat(range.offset()).isZero();
            assertThat(range.length()).isEqualTo(expected.length);
            assertThat(range.toString()).doesNotContain("isolated", "opaque-object");
        }

        ArgumentCaptor<GetObjectArgs> getArgs = ArgumentCaptor.forClass(GetObjectArgs.class);
        verify(client).getObject(getArgs.capture());
        assertThat(getArgs.getValue().offset()).isZero();
        assertThat(getArgs.getValue().length()).isEqualTo(expected.length);
        assertThat(getArgs.getValue().versionId())
            .isEqualTo(PHYSICAL_VERSION_ID);
        assertThat(getArgs.getValue().object()).isEqualTo(OBJECT_KEY);
        verify(jdbcTemplate, never()).update(any(String.class), any(SqlParameterSource.class));
    }

    @Test
    void legacyIfcPreflightPreservesPinnedEtagAndReadsNoMoreThanOnePrefix() throws Exception {
        String pin = "etag:isolated-etag";
        ResultSet row = pinnedObject(false, CHECKSUM);
        when(row.getString("original_name")).thenReturn("fixture.ifc");
        when(row.getString("physical_object_version_id")).thenReturn(pin);
        for (String column : List.of("revision_mime_type", "version_content_type", "object_content_type", "content_type")) {
            when(row.getString(column)).thenReturn("text/plain");
        }
        usePinnedObject(row);
        Headers headers = new Headers.Builder().add("Content-Length", String.valueOf(SIZE_BYTES))
            .add("ETag", "isolated-etag").add("Content-Type", "text/plain")
            .add("Last-Modified", "Sat, 25 Jul 2026 03:00:00 GMT").build();
        when(client.statObject(any())).thenReturn(new StatObjectResponse(headers, "isolated", null, OBJECT_KEY));
        when(client.getObject(any())).thenReturn(new GetObjectResponse(headers, "isolated", null, OBJECT_KEY,
            new ByteArrayInputStream(new byte[(int) SIZE_BYTES])));
        var binding = new ExactSourceBinding(PROJECT_ID, FILE_ID, 9001L, 9101L, OBJECT_VERSION_ID, STORAGE_OBJECT_ID,
            pin, CHECKSUM, SIZE_BYTES, "text/plain", "IFC");
        var prefix = service.readPinnedLegacyIfcPrefix(binding);
        assertThat(prefix.bytes()).hasSize((int) SIZE_BYTES);
        assertThat(prefix.physicalMime()).isEqualTo("text/plain");
        var get = ArgumentCaptor.forClass(GetObjectArgs.class);
        verify(client).getObject(get.capture());
        assertThat(get.getValue().object()).isEqualTo(OBJECT_KEY);
        assertThat(get.getValue().offset()).isZero();
        assertThat(get.getValue().length()).isEqualTo(SIZE_BYTES);
        assertThat(get.getValue().matchETag()).isEqualTo("isolated-etag");
        verify(jdbcTemplate, never()).update(any(String.class), any(SqlParameterSource.class));
    }

    @Test
    void legacyUnversionedObjectUsesAnEtagConditionalPinForStatAndRange()
        throws Exception {
        String physicalPin = "etag:isolated-etag";
        ResultSet row = pinnedObject(false, CHECKSUM);
        when(row.getString("physical_object_version_id")).thenReturn(physicalPin);
        usePinnedObject(row);
        Headers statHeaders = new Headers.Builder()
            .add("Content-Length", String.valueOf(SIZE_BYTES))
            .add("ETag", "\"isolated-etag\"")
            .add("Last-Modified", "Sat, 25 Jul 2026 03:00:00 GMT")
            .add("Content-Type", "application/x-rvt")
            .build();
        when(client.statObject(any())).thenReturn(
            new StatObjectResponse(statHeaders, "isolated", null, "opaque-object")
        );
        byte[] expected = new byte[] {1, 2, 3, 4};
        when(client.getObject(any())).thenReturn(new GetObjectResponse(
            new Headers.Builder()
                .add("Content-Length", String.valueOf(expected.length))
                .build(),
            "isolated",
            null,
            "opaque-object",
            new ByteArrayInputStream(expected)
        ));
        ExactSourceGrant grant = capabilities.issuer().issue(
            request(new ExactSourceBinding(
                PROJECT_ID,
                FILE_ID,
                9001L,
                9101L,
                OBJECT_VERSION_ID,
                STORAGE_OBJECT_ID,
                physicalPin,
                CHECKSUM,
                SIZE_BYTES,
                "application/x-rvt",
                "RVT"
            ))
        );

        assertThat(service.describe(grant).sourcePhysicalObjectVersionId())
            .isEqualTo(physicalPin);
        try (ObjectificationReadPort.ObjectRange range = service.openRange(
            grant,
            0L,
            expected.length
        )) {
            assertThat(range.inputStream().readAllBytes()).containsExactly(expected);
        }

        ArgumentCaptor<StatObjectArgs> statArgs = ArgumentCaptor.forClass(
            StatObjectArgs.class
        );
        verify(client, org.mockito.Mockito.times(2)).statObject(statArgs.capture());
        assertThat(statArgs.getAllValues()).allSatisfy(args -> {
            assertThat(args.versionId()).isNull();
            assertThat(args.matchETag()).isEqualTo("isolated-etag");
        });
        ArgumentCaptor<GetObjectArgs> getArgs = ArgumentCaptor.forClass(
            GetObjectArgs.class
        );
        verify(client).getObject(getArgs.capture());
        assertThat(getArgs.getValue().versionId()).isNull();
        assertThat(getArgs.getValue().matchETag()).isEqualTo("isolated-etag");
    }

    @Test
    void missingPhysicalVersionFailsClosedBeforeMinioStat() throws Exception {
        ResultSet row = pinnedObject(false, CHECKSUM);
        when(row.getString("physical_object_version_id")).thenReturn(null);
        usePinnedObject(row);

        assertThatThrownBy(() -> service.describe(grant(CHECKSUM)))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode())
                    .isEqualTo("OBJECTIFIED_SOURCE_PHYSICAL_VERSION_REQUIRED"));

        verify(client, never()).statObject(any());
        verify(client, never()).getObject(any());
    }

    @Test
    void physicalVersionDriftFailsClosedBeforeObjectRead() throws Exception {
        Headers driftedHeaders = new Headers.Builder()
            .add("Content-Length", String.valueOf(SIZE_BYTES))
            .add("ETag", "isolated-etag")
            .add("Last-Modified", "Sat, 25 Jul 2026 03:00:00 GMT")
            .add("Content-Type", "application/x-rvt")
            .add("x-amz-version-id", "different-version")
            .build();
        when(client.statObject(any())).thenReturn(new StatObjectResponse(
            driftedHeaders,
            "isolated",
            null,
            OBJECT_KEY
        ));

        assertThatThrownBy(() -> service.describe(grant(CHECKSUM)))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode())
                    .isEqualTo(
                        "OBJECTIFIED_SOURCE_PHYSICAL_VERSION_MISMATCH"
                    ));

        verify(client, never()).getObject(any());
    }

    @Test
    void failedRangeInvalidatesGrantAndRequiresFreshCanonicalCheck()
        throws Exception {
        when(client.getObject(any())).thenThrow(
            new IllegalStateException("isolated get failure")
        );
        ExactSourceGrant grant = grant(CHECKSUM);
        service.describe(grant);

        assertThatThrownBy(() -> service.openRange(grant, 0L, 4L))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode())
                    .isEqualTo("OBJECTIFIED_SOURCE_RANGE_UNAVAILABLE"));
        assertThatThrownBy(() -> service.openRange(grant, 0L, 4L))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode())
                    .isEqualTo("OBJECTIFIED_SOURCE_GRANT_INVALIDATED"));

        verify(client, org.mockito.Mockito.times(1)).getObject(any());
    }

    @Test
    void partialRangeConsumptionInvalidatesGrant() throws Exception {
        byte[] partial = new byte[] {1, 2};
        when(client.getObject(any())).thenReturn(new GetObjectResponse(
            new Headers.Builder()
                .add("Content-Length", String.valueOf(partial.length))
                .build(),
            "isolated",
            null,
            OBJECT_KEY,
            new ByteArrayInputStream(partial)
        ));
        ExactSourceGrant grant = grant(CHECKSUM);
        service.describe(grant);

        try (ObjectificationReadPort.ObjectRange range = service.openRange(
            grant,
            0L,
            4L
        )) {
            assertThat(range.inputStream().readAllBytes())
                .containsExactly(partial);
        }

        assertThatThrownBy(() -> service.openRange(grant, 0L, 4L))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode())
                    .isEqualTo("OBJECTIFIED_SOURCE_GRANT_INVALIDATED"));
    }

    @Test
    void maliciousDelegateCannotReturnBytesBeyondTheAuthorizedRange()
        throws Exception {
        InputStream malicious = new InputStream() {
            @Override
            public int read() {
                return 1;
            }

            @Override
            public int read(byte[] buffer, int offset, int length) {
                return length + 1;
            }
        };
        when(client.getObject(any())).thenReturn(new GetObjectResponse(
            new Headers.Builder()
                .add("Content-Length", "4")
                .build(),
            "isolated",
            null,
            OBJECT_KEY,
            malicious
        ));
        ExactSourceGrant grant = grant(CHECKSUM);
        service.describe(grant);

        byte[] callerBuffer = new byte[] {0, 0, 0, 0, 99, 99};
        try (ObjectificationReadPort.ObjectRange range = service.openRange(
            grant,
            0L,
            4L
        )) {
            assertThatThrownBy(() -> range.inputStream().read(
                callerBuffer,
                0,
                4
            )).isInstanceOf(IOException.class);
        }
        assertThat(callerBuffer).containsExactly(0, 0, 0, 0, 99, 99);

        assertThatThrownBy(() -> service.openRange(grant, 0L, 4L))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode())
                    .isEqualTo("OBJECTIFIED_SOURCE_GRANT_INVALIDATED")
            );
    }

    @Test
    void availableFailureImmediatelyInvalidatesGrant() throws Exception {
        InputStream malicious = new ByteArrayInputStream(new byte[] {1, 2, 3, 4}) {
            @Override
            public int available() {
                throw new IllegalStateException("malicious available");
            }
        };
        when(client.getObject(any())).thenReturn(new GetObjectResponse(
            new Headers.Builder().add("Content-Length", "4").build(),
            "isolated",
            null,
            OBJECT_KEY,
            malicious
        ));
        ExactSourceGrant grant = grant(CHECKSUM);
        service.describe(grant);

        ObjectificationReadPort.ObjectRange range = service.openRange(
            grant,
            0L,
            4L
        );
        try {
            assertThatThrownBy(range.inputStream()::available)
                .isInstanceOf(IOException.class)
                .hasMessageContaining("violated");
            assertThatThrownBy(() -> service.openRange(grant, 0L, 4L))
                .isInstanceOfSatisfying(BusinessException.class, exception ->
                    assertThat(exception.getCode())
                        .isEqualTo("OBJECTIFIED_SOURCE_GRANT_INVALIDATED")
                );
        } finally {
            range.close();
        }
    }

    @Test
    void zeroProgressDelegateInvalidatesGrantInsteadOfSpinning()
        throws Exception {
        InputStream malicious = new InputStream() {
            @Override
            public int read() {
                return 1;
            }

            @Override
            public int read(byte[] buffer, int offset, int length) {
                return 0;
            }
        };
        when(client.getObject(any())).thenReturn(new GetObjectResponse(
            new Headers.Builder().add("Content-Length", "4").build(),
            "isolated",
            null,
            OBJECT_KEY,
            malicious
        ));
        ExactSourceGrant grant = grant(CHECKSUM);
        service.describe(grant);

        try (ObjectificationReadPort.ObjectRange range = service.openRange(
            grant,
            0L,
            4L
        )) {
            assertThatThrownBy(() -> range.inputStream().read(new byte[4]))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("no progress");
        }
        assertThatThrownBy(() -> service.openRange(grant, 0L, 4L))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode())
                    .isEqualTo("OBJECTIFIED_SOURCE_GRANT_INVALIDATED")
            );
    }

    @Test
    void runtimeCloseFailureStillInvalidatesGrant() throws Exception {
        InputStream malicious = new ByteArrayInputStream(new byte[] {1, 2, 3, 4}) {
            @Override
            public void close() {
                throw new IllegalStateException("malicious close");
            }
        };
        when(client.getObject(any())).thenReturn(new GetObjectResponse(
            new Headers.Builder().add("Content-Length", "4").build(),
            "isolated",
            null,
            OBJECT_KEY,
            malicious
        ));
        ExactSourceGrant grant = grant(CHECKSUM);
        service.describe(grant);

        ObjectificationReadPort.ObjectRange range = service.openRange(
            grant,
            0L,
            4L
        );
        assertThat(range.inputStream().read()).isEqualTo(1);
        assertThatThrownBy(range::close)
            .isInstanceOf(IOException.class)
            .hasMessageContaining("close");
        assertThatThrownBy(() -> service.openRange(grant, 0L, 4L))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode())
                    .isEqualTo("OBJECTIFIED_SOURCE_GRANT_INVALIDATED")
            );
    }

    @Test
    void skippingBytesIsRejectedAndInvalidatesGrant() throws Exception {
        byte[] content = new byte[] {1, 2, 3, 4};
        when(client.getObject(any())).thenReturn(new GetObjectResponse(
            new Headers.Builder()
                .add("Content-Length", String.valueOf(content.length))
                .build(),
            "isolated",
            null,
            OBJECT_KEY,
            new ByteArrayInputStream(content)
        ));
        ExactSourceGrant grant = grant(CHECKSUM);
        service.describe(grant);

        try (ObjectificationReadPort.ObjectRange range = service.openRange(
            grant,
            0L,
            content.length
        )) {
            assertThatThrownBy(() -> range.inputStream().skip(1L))
                .isInstanceOf(java.io.IOException.class);
        }

        assertThatThrownBy(() -> service.openRange(
            grant,
            0L,
            content.length
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode())
                .isEqualTo("OBJECTIFIED_SOURCE_GRANT_INVALIDATED"));
    }

    @Test
    void markingAndResettingIsRejectedAndInvalidatesGrant() throws Exception {
        byte[] content = new byte[] {1, 2, 3, 4};
        when(client.getObject(any())).thenReturn(new GetObjectResponse(
            new Headers.Builder()
                .add("Content-Length", String.valueOf(content.length))
                .build(),
            "isolated",
            null,
            OBJECT_KEY,
            new ByteArrayInputStream(content)
        ));
        ExactSourceGrant grant = grant(CHECKSUM);
        service.describe(grant);

        try (ObjectificationReadPort.ObjectRange range = service.openRange(
            grant,
            0L,
            content.length
        )) {
            assertThat(range.inputStream().markSupported()).isFalse();
            range.inputStream().mark(content.length);
            assertThatThrownBy(range.inputStream()::reset)
                .isInstanceOf(java.io.IOException.class);
        }

        assertThatThrownBy(() -> service.openRange(
            grant,
            0L,
            content.length
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode())
                .isEqualTo("OBJECTIFIED_SOURCE_GRANT_INVALIDATED"));
    }

    @Test
    void publicRecoveryEntryPointHasNoUnconditionalScheduledAnnotation()
        throws Exception {
        assertThat(StorageService.class.getMethod(
            "reconcileStaleVerifiedBimArtifactWrites"
        ).getAnnotation(Scheduled.class)).isNull();
    }

    @Test
    void checksumMismatchFailsClosedBeforeObjectRead() throws Exception {
        assertThatThrownBy(() -> service.describe(grant("b".repeat(64))))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode())
                    .isEqualTo("OBJECTIFIED_SOURCE_CHECKSUM_MISMATCH"));

        verify(client, never()).getObject(any());
        verify(jdbcTemplate, never()).update(any(String.class), any(SqlParameterSource.class));
    }

    @Test
    void failedCanonicalDescriptionInvalidatesGrantBeforeAnyRange()
        throws Exception {
        ExactSourceGrant grant = grant("b".repeat(64));
        assertThatThrownBy(() -> service.describe(grant))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode())
                    .isEqualTo("OBJECTIFIED_SOURCE_CHECKSUM_MISMATCH"));

        usePinnedObject(pinnedObject(false, "b".repeat(64)));
        assertThatThrownBy(() -> service.openRange(grant, 0L, 4L))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode())
                    .isEqualTo("OBJECTIFIED_SOURCE_GRANT_INVALIDATED"));

        verify(client, never()).getObject(any());
    }

    @Test
    void inactiveObjectVersionFailsClosedWithoutRepairWrite() throws Exception {
        when(jdbcTemplate.query(
            any(String.class),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            RowMapper<?> mapper = invocation.getArgument(2);
            return List.of(mapper.mapRow(pinnedObject(true, CHECKSUM), 0));
        });

        assertThatThrownBy(() -> service.describe(
            grant(CHECKSUM)))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("OBJECTIFIED_SOURCE_NOT_ACTIVE"));

        verify(client, never()).statObject(any());
        verify(client, never()).getObject(any());
        verify(jdbcTemplate, never()).update(any(String.class), any(SqlParameterSource.class));
    }

    @Test
    void businessRevisionDriftFailsClosedBeforeMinioStat() throws Exception {
        ResultSet row = pinnedObject(false, CHECKSUM);
        when(row.getObject("current_revision_id", Long.class))
            .thenReturn(9002L);
        usePinnedObject(row);

        assertThatThrownBy(() -> service.describe(grant(CHECKSUM)))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode())
                    .isEqualTo("OBJECTIFIED_SOURCE_BINDING_MISMATCH"));

        verify(client, never()).statObject(any());
    }

    @Test
    void sourceRevisionBindingRetirementFailsClosedBeforeMinioStat()
        throws Exception {
        ResultSet row = pinnedObject(false, CHECKSUM);
        when(row.getBoolean("source_binding_current_read"))
            .thenReturn(false);
        usePinnedObject(row);

        assertThatThrownBy(() -> service.describe(grant(CHECKSUM)))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode())
                    .isEqualTo("OBJECTIFIED_SOURCE_REVISION_NOT_CURRENT"));

        verify(client, never()).statObject(any());
    }

    @Test
    void objectVersionSizeDriftFailsClosedBeforeMinioStat()
        throws Exception {
        ResultSet row = pinnedObject(false, CHECKSUM);
        when(row.getObject("version_size_bytes", Long.class))
            .thenReturn(SIZE_BYTES + 1L);
        usePinnedObject(row);

        assertThatThrownBy(() -> service.describe(grant(CHECKSUM)))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode())
                    .isEqualTo("OBJECTIFIED_SOURCE_SIZE_MISMATCH"));

        verify(client, never()).statObject(any());
    }

    @Test
    void businessMimeDriftFailsClosedBeforeMinioStat() throws Exception {
        ResultSet row = pinnedObject(false, CHECKSUM);
        when(row.getString("revision_mime_type"))
            .thenReturn("application/octet-stream");
        usePinnedObject(row);

        assertThatThrownBy(() -> service.describe(grant(CHECKSUM)))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode())
                    .isEqualTo("OBJECTIFIED_SOURCE_MIME_MISMATCH"));

        verify(client, never()).statObject(any());
    }

    @Test
    void unsafeRangeIsRejectedBeforeMinioRead() throws Exception {
        ExactSourceGrant grant = grant(CHECKSUM);
        service.describe(grant);
        assertThatThrownBy(() -> service.openRange(
            grant,
            SIZE_BYTES - 1,
            2L
        ))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                {
                    assertThat(exception.getCode())
                        .isEqualTo(
                            "OBJECTIFIED_SOURCE_RANGE_NOT_SATISFIABLE"
                        );
                    assertThat(exception.getStatus()).isEqualTo(
                        HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE
                    );
                });

        verify(client, never()).getObject(any());
        verify(jdbcTemplate, never()).update(any(String.class), any(SqlParameterSource.class));
    }

    private ResultSet pinnedObject(boolean inactive, String checksum) throws Exception {
        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.getLong("project_id")).thenReturn(PROJECT_ID);
        when(resultSet.getLong("file_id")).thenReturn(FILE_ID);
        when(resultSet.getString("original_name")).thenReturn("sample-model.rvt");
        when(resultSet.getObject("current_revision_id", Long.class))
            .thenReturn(9001L);
        when(resultSet.getLong("revision_id")).thenReturn(9001L);
        when(resultSet.getString("revision_status")).thenReturn("READY");
        when(resultSet.getString("revision_checksum")).thenReturn(checksum);
        when(resultSet.getObject("revision_size_bytes", Long.class))
            .thenReturn(SIZE_BYTES);
        when(resultSet.getString("revision_mime_type"))
            .thenReturn("application/x-rvt");
        when(resultSet.getLong("source_revision_object_id")).thenReturn(9101L);
        when(resultSet.getBoolean("source_binding_current_read"))
            .thenReturn(true);
        when(resultSet.getTimestamp("source_binding_retired_at"))
            .thenReturn(null);
        when(resultSet.getLong("object_version_id")).thenReturn(OBJECT_VERSION_ID);
        when(resultSet.getBoolean("object_version_active")).thenReturn(!inactive);
        when(resultSet.getString("version_storage_state")).thenReturn("OBJECT_STORED");
        when(resultSet.getString("version_migration_status")).thenReturn("COMPLETED");
        when(resultSet.getString("version_checksum")).thenReturn(checksum);
        when(resultSet.getObject("version_size_bytes", Long.class))
            .thenReturn(SIZE_BYTES);
        when(resultSet.getString("version_content_type"))
            .thenReturn("application/x-rvt");
        when(resultSet.getLong("storage_object_id"))
            .thenReturn(STORAGE_OBJECT_ID);
        when(resultSet.getBoolean("project_deleted")).thenReturn(false);
        when(resultSet.getBoolean("file_deleted")).thenReturn(false);
        when(resultSet.getBoolean("version_deleted")).thenReturn(false);
        when(resultSet.getBoolean("object_deleted")).thenReturn(false);
        when(resultSet.getString("provider")).thenReturn("MINIO");
        when(resultSet.getString("bucket")).thenReturn("isolated");
        when(resultSet.getString("object_key")).thenReturn(OBJECT_KEY);
        when(resultSet.getString("physical_object_version_id"))
            .thenReturn(PHYSICAL_VERSION_ID);
        when(resultSet.getString("object_storage_state")).thenReturn("OBJECT_STORED");
        when(resultSet.getString("object_migration_status")).thenReturn("COMPLETED");
        when(resultSet.getString("object_checksum")).thenReturn(checksum);
        when(resultSet.getObject("object_size_bytes", Long.class))
            .thenReturn(SIZE_BYTES);
        when(resultSet.getString("object_content_type"))
            .thenReturn("application/x-rvt");
        when(resultSet.getString("checksum")).thenReturn(checksum);
        when(resultSet.getObject("size_bytes", Long.class)).thenReturn(SIZE_BYTES);
        when(resultSet.getString("content_type")).thenReturn("application/x-rvt");
        when(resultSet.getTimestamp("last_verified_at"))
            .thenReturn(Timestamp.from(Instant.parse("2026-07-25T03:00:00Z")));
        return resultSet;
    }

    private void usePinnedObject(ResultSet resultSet) {
        when(jdbcTemplate.query(
            any(String.class),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            RowMapper<?> mapper = invocation.getArgument(2);
            return List.of(mapper.mapRow(resultSet, 0));
        });
    }

    private ExactSourceGrant grant(String checksum) {
        return capabilities.issuer().issue(
            request(new ExactSourceBinding(
                PROJECT_ID,
                FILE_ID,
                9001L,
                9101L,
                OBJECT_VERSION_ID,
                STORAGE_OBJECT_ID,
                PHYSICAL_VERSION_ID,
                checksum,
                SIZE_BYTES,
                "application/x-rvt",
                "RVT"
            ))
        );
    }

    private static ExactSourceGrantRequest request(ExactSourceBinding binding) {
        return new ExactSourceGrantRequest(
            binding,
            new ExactSourceExecutionScope(
                7001L,
                6001L,
                3L,
                "b".repeat(64),
                "bim-lw-v2-source-materialization"
            )
        );
    }
}
