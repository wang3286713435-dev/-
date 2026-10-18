package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.minio.GetObjectArgs;
import io.minio.GetObjectResponse;
import io.minio.MinioClient;
import io.minio.ObjectWriteResponse;
import io.minio.RemoveObjectArgs;
import io.minio.StatObjectArgs;
import io.minio.StatObjectResponse;
import java.io.ByteArrayInputStream;
import java.sql.ResultSet;
import okhttp3.Headers;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class StorageServiceExactVersionRangeTest {

    @Test
    void derivedObjectCapturesAndVerifiesTheWrittenStorageVersion() throws Exception {
        MinioClient minio = mock(MinioClient.class);
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        StorageProperties properties = new StorageProperties();
        properties.getMinio().setEnabled(true);
        properties.getMinio().setEndpoint("http://127.0.0.1:19000");
        properties.getMinio().setAccessKey("test-access");
        properties.getMinio().setSecretKey("test-secret");
        properties.getMinio().setDefaultBucket("isolated-derived");
        ObjectWriteResponse write = mock(ObjectWriteResponse.class);
        when(write.versionId()).thenReturn("version-exact-72");
        when(minio.bucketExists(any())).thenReturn(true);
        when(minio.putObject(any())).thenReturn(write);
        when(minio.statObject(any())).thenReturn(new StatObjectResponse(
            new Headers.Builder()
                .add("Content-Length", "4")
                .add("Content-Type", "application/zip")
                .add("ETag", "derived-etag")
                .add("Last-Modified", "Sat, 25 Jul 2026 03:00:00 GMT")
                .add("x-amz-version-id", "version-exact-72")
                .build(),
            "isolated-derived", "region", "opaque-object"
        ));
        StorageService service = new StorageService(properties, jdbc) {
            @Override MinioClient minioClient(StorageProperties.ObjectStorageProvider ignored) {
                return minio;
            }
        };

        StorageService.ObjectWriteResult result = service.writeDerivedObject(
            "a".repeat(64), "application/zip", 4L,
            new ByteArrayInputStream(new byte[] {1, 2, 3, 4}), null, "zip"
        );

        assertThat(result.objectVersionId()).isEqualTo("version-exact-72");
        ArgumentCaptor<StatObjectArgs> stat = ArgumentCaptor.forClass(StatObjectArgs.class);
        verify(minio).statObject(stat.capture());
        assertThat(stat.getValue().versionId()).isEqualTo("version-exact-72");
    }

    @Test
    void derivedObjectCleanupRemovesOnlyTheRecordedStorageVersion() throws Exception {
        MinioClient minio = mock(MinioClient.class);
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        StorageProperties properties = new StorageProperties();
        properties.getMinio().setEnabled(true);
        properties.getMinio().setEndpoint("http://127.0.0.1:19000");
        properties.getMinio().setAccessKey("test-access");
        properties.getMinio().setSecretKey("test-secret");
        StorageService service = new StorageService(properties, jdbc) {
            @Override MinioClient minioClient(StorageProperties.ObjectStorageProvider ignored) {
                return minio;
            }
        };
        StorageService.ObjectWriteResult object = new StorageService.ObjectWriteResult(
            "MINIO", "isolated-derived", "opaque-object", "derived-etag",
            "a".repeat(64), "application/zip", 4L, "b".repeat(64),
            java.time.Instant.parse("2026-08-16T00:00:00Z"), "version-exact-72"
        );

        service.removeDerivedObject(object);

        ArgumentCaptor<RemoveObjectArgs> remove = ArgumentCaptor.forClass(RemoveObjectArgs.class);
        verify(minio).removeObject(remove.capture());
        assertThat(remove.getValue().versionId()).isEqualTo("version-exact-72");
    }

    @Test
    void opensOnlyTheExactVersionAndVerifiesImmutableLedgerEvidence() throws Exception {
        MinioClient minio = mock(MinioClient.class);
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        StorageProperties properties = new StorageProperties();
        properties.getMinio().setEnabled(true);
        properties.getMinio().setEndpoint("http://127.0.0.1:19000");
        properties.getMinio().setAccessKey("test-access");
        properties.getMinio().setSecretKey("test-secret");
        when(jdbc.query(argThat(sql -> sql.contains("object_version")
                && sql.contains("checksum") && sql.contains("etag")),
            any(MapSqlParameterSource.class), any(RowMapper.class)))
            .thenAnswer(invocation -> {
                ResultSet row = mock(ResultSet.class);
                when(row.getString("provider")).thenReturn("MINIO");
                when(row.getString("bucket")).thenReturn("isolated-bim-lw");
                when(row.getString("object_key")).thenReturn("opaque-object");
                when(row.getString("object_version")).thenReturn("version-exact-71");
                when(row.getString("checksum")).thenReturn("a".repeat(64));
                when(row.getString("etag")).thenReturn("isolated-etag");
                RowMapper<?> mapper = invocation.getArgument(2);
                return java.util.List.of(mapper.mapRow(row, 0));
            });
        when(minio.statObject(any())).thenReturn(stat());
        when(minio.getObject(any())).thenReturn(new GetObjectResponse(
            new Headers.Builder().build(), "isolated-bim-lw", "region",
            "opaque-object", new ByteArrayInputStream(new byte[]{1})
        ));
        StorageService service = new StorageService(properties, jdbc) {
            @Override MinioClient minioClient(StorageProperties.ObjectStorageProvider ignored) {
                return minio;
            }
        };

        var resource = service.openExactStoredObjectRange(
            91L, "application/octet-stream", 1024L, "a".repeat(64), 100L, 200L
        );

        assertThat(resource.offset()).isEqualTo(100L);
        ArgumentCaptor<StatObjectArgs> stat = ArgumentCaptor.forClass(StatObjectArgs.class);
        verify(minio).statObject(stat.capture());
        assertThat(stat.getValue().versionId()).isEqualTo("version-exact-71");
        ArgumentCaptor<GetObjectArgs> get = ArgumentCaptor.forClass(GetObjectArgs.class);
        verify(minio).getObject(get.capture());
        assertThat(get.getValue().versionId()).isEqualTo("version-exact-71");
        assertThat(get.getValue().offset()).isEqualTo(100L);
        assertThat(get.getValue().length()).isEqualTo(200L);
    }

    @Test
    void rejectsAStorageVersionMismatchBeforeReadingBytes() throws Exception {
        Fixture fixture = fixture("version-exact-71", "isolated-etag");
        when(fixture.minio().statObject(any())).thenReturn(
            stat("version-late-72", "isolated-etag")
        );

        assertThatThrownBy(() -> fixture.service().openExactStoredObjectRange(
            91L, "application/octet-stream", 1024L, "a".repeat(64), 0L, 10L
        )).isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);

        verify(fixture.minio(), never()).getObject(any(GetObjectArgs.class));
    }

    @Test
    void rejectsMissingLedgerEtagBeforeContactingObjectStorage() throws Exception {
        Fixture fixture = fixture("version-exact-71", null);

        assertThatThrownBy(() -> fixture.service().openExactStoredObjectRange(
            91L, "application/octet-stream", 1024L, "a".repeat(64), 0L, 10L
        )).isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);

        verify(fixture.minio(), never()).statObject(any(StatObjectArgs.class));
        verify(fixture.minio(), never()).getObject(any(GetObjectArgs.class));
    }

    @Test
    void readsNonVersionedFileTaskZipUsingExactLedgerEvidence() throws Exception {
        Fixture fixture = fixture(null, "isolated-etag", "FILE_TASK_ZIP");
        when(fixture.minio().statObject(any())).thenReturn(nonVersionedStat());
        when(fixture.minio().getObject(any())).thenReturn(new GetObjectResponse(
            new Headers.Builder().build(), "isolated-bim-lw", "region",
            "opaque-object", new ByteArrayInputStream(new byte[]{1})
        ));

        var resource = fixture.service().openExactFileTaskZipObjectRange(
            91L, "application/zip", 1024L, "a".repeat(64), 100L, 200L
        );

        assertThat(resource.offset()).isEqualTo(100L);
        ArgumentCaptor<StatObjectArgs> stat = ArgumentCaptor.forClass(StatObjectArgs.class);
        verify(fixture.minio()).statObject(stat.capture());
        assertThat(stat.getValue().versionId()).isNull();
        ArgumentCaptor<GetObjectArgs> get = ArgumentCaptor.forClass(GetObjectArgs.class);
        verify(fixture.minio()).getObject(get.capture());
        assertThat(get.getValue().versionId()).isNull();
        assertThat(get.getValue().offset()).isEqualTo(100L);
        assertThat(get.getValue().length()).isEqualTo(200L);
    }

    @Test
    void exactVersionRangeStillRejectsMissingVersionOutsideZipEntryPoint() throws Exception {
        Fixture fixture = fixture(null, "isolated-etag", "FILE_TASK_ZIP");

        assertThatThrownBy(() -> fixture.service().openExactStoredObjectRange(
            91L, "application/zip", 1024L, "a".repeat(64), 0L, 10L
        )).isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);

        verify(fixture.minio(), never()).statObject(any(StatObjectArgs.class));
        verify(fixture.minio(), never()).getObject(any(GetObjectArgs.class));
    }

    private static Fixture fixture(String objectVersion, String etag) throws Exception {
        return fixture(objectVersion, etag, "BIM_LW_ARTIFACT");
    }

    private static Fixture fixture(
        String objectVersion,
        String etag,
        String sourceProvider
    ) throws Exception {
        MinioClient minio = mock(MinioClient.class);
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        StorageProperties properties = new StorageProperties();
        properties.getMinio().setEnabled(true);
        properties.getMinio().setEndpoint("http://127.0.0.1:19000");
        properties.getMinio().setAccessKey("test-access");
        properties.getMinio().setSecretKey("test-secret");
        when(jdbc.query(argThat(sql -> sql.contains("object_version")
                && sql.contains("checksum") && sql.contains("etag")),
            any(MapSqlParameterSource.class), any(RowMapper.class)))
            .thenAnswer(invocation -> {
                ResultSet row = mock(ResultSet.class);
                when(row.getString("provider")).thenReturn("MINIO");
                when(row.getString("bucket")).thenReturn("isolated-bim-lw");
                when(row.getString("object_key")).thenReturn("opaque-object");
                when(row.getString("object_version")).thenReturn(objectVersion);
                when(row.getString("checksum")).thenReturn("a".repeat(64));
                when(row.getString("etag")).thenReturn(etag);
                when(row.getString("source_provider")).thenReturn(sourceProvider);
                RowMapper<?> mapper = invocation.getArgument(2);
                return java.util.List.of(mapper.mapRow(row, 0));
            });
        StorageService service = new StorageService(properties, jdbc) {
            @Override MinioClient minioClient(StorageProperties.ObjectStorageProvider ignored) {
                return minio;
            }
        };
        return new Fixture(service, minio);
    }

    private static StatObjectResponse stat() {
        return stat("version-exact-71", "isolated-etag");
    }

    private static StatObjectResponse stat(String versionId, String etag) {
        return new StatObjectResponse(new Headers.Builder()
            .add("Content-Length", "1024")
            .add("Content-Type", "application/octet-stream")
            .add("ETag", etag)
            .add("Last-Modified", "Sat, 25 Jul 2026 03:00:00 GMT")
            .add("x-amz-version-id", versionId)
            .build(), "isolated-bim-lw", "region", "opaque-object");
    }

    private static StatObjectResponse nonVersionedStat() {
        return new StatObjectResponse(new Headers.Builder()
            .add("Content-Length", "1024")
            .add("Content-Type", "application/zip")
            .add("ETag", "isolated-etag")
            .add("Last-Modified", "Sat, 25 Jul 2026 03:00:00 GMT")
            .build(), "isolated-bim-lw", "region", "opaque-object");
    }

    private record Fixture(StorageService service, MinioClient minio) {
    }
}
