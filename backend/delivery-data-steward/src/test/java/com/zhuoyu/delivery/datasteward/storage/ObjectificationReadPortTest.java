package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.storage.port.ObjectificationReadPort;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import io.minio.GetObjectArgs;
import io.minio.GetObjectResponse;
import io.minio.MinioClient;
import io.minio.StatObjectResponse;
import java.io.ByteArrayInputStream;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import okhttp3.Headers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

class ObjectificationReadPortTest {

    private static final String CHECKSUM = "a".repeat(64);
    private static final long PROJECT_ID = 503L;
    private static final long FILE_ID = 3813L;
    private static final long OBJECT_VERSION_ID = 3026L;
    private static final long SIZE_BYTES = 1024L;

    private NamedParameterJdbcTemplate jdbcTemplate;
    private MinioClient client;
    private StorageService service;

    @BeforeEach
    void setUp() throws Exception {
        StorageProperties properties = new StorageProperties();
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
        service = new StorageService(properties, jdbcTemplate) {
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
            .build();
        when(client.statObject(any())).thenReturn(
            new StatObjectResponse(statHeaders, "isolated", null, "opaque-object"));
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

        ObjectificationReadPort.ObjectifiedSource source = service.describe(
            PROJECT_ID, FILE_ID, OBJECT_VERSION_ID, CHECKSUM);
        assertThat(source.projectId()).isEqualTo(PROJECT_ID);
        assertThat(source.fileId()).isEqualTo(FILE_ID);
        assertThat(source.sourceObjectVersionId()).isEqualTo(OBJECT_VERSION_ID);
        assertThat(source.sourceFormat()).isEqualTo("RVT");
        assertThat(source.contentType()).isEqualTo("application/x-rvt");
        assertThat(source.toString()).doesNotContain("isolated", "opaque-object");

        try (ObjectificationReadPort.ObjectRange range = service.openRange(
            PROJECT_ID, FILE_ID, OBJECT_VERSION_ID, CHECKSUM, 17L, expected.length)) {
            assertThat(range.inputStream().readAllBytes()).containsExactly(expected);
            assertThat(range.totalSizeBytes()).isEqualTo(SIZE_BYTES);
            assertThat(range.offset()).isEqualTo(17L);
            assertThat(range.length()).isEqualTo(expected.length);
            assertThat(range.toString()).doesNotContain("isolated", "opaque-object");
        }

        ArgumentCaptor<GetObjectArgs> getArgs = ArgumentCaptor.forClass(GetObjectArgs.class);
        verify(client).getObject(getArgs.capture());
        assertThat(getArgs.getValue().offset()).isEqualTo(17L);
        assertThat(getArgs.getValue().length()).isEqualTo(expected.length);
        verify(jdbcTemplate, never()).update(any(String.class), any(SqlParameterSource.class));
    }

    @Test
    void checksumMismatchFailsClosedBeforeObjectRead() throws Exception {
        assertThatThrownBy(() -> service.openRange(
            PROJECT_ID, FILE_ID, OBJECT_VERSION_ID, "b".repeat(64), 0L, 1L))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode())
                    .isEqualTo("OBJECTIFIED_SOURCE_CHECKSUM_MISMATCH"));

        verify(client, never()).getObject(any());
        verify(jdbcTemplate, never()).update(any(String.class), any(SqlParameterSource.class));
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
            PROJECT_ID, FILE_ID, OBJECT_VERSION_ID, CHECKSUM))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("OBJECTIFIED_SOURCE_NOT_ACTIVE"));

        verify(client, never()).statObject(any());
        verify(client, never()).getObject(any());
        verify(jdbcTemplate, never()).update(any(String.class), any(SqlParameterSource.class));
    }

    @Test
    void unsafeRangeIsRejectedBeforeMinioRead() throws Exception {
        assertThatThrownBy(() -> service.openRange(
            PROJECT_ID, FILE_ID, OBJECT_VERSION_ID, CHECKSUM, SIZE_BYTES - 1, 2L))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode())
                    .isEqualTo("OBJECTIFIED_SOURCE_RANGE_NOT_SATISFIABLE"));

        verify(client, never()).getObject(any());
        verify(jdbcTemplate, never()).update(any(String.class), any(SqlParameterSource.class));
    }

    private ResultSet pinnedObject(boolean inactive, String checksum) throws Exception {
        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.getLong("project_id")).thenReturn(PROJECT_ID);
        when(resultSet.getLong("file_id")).thenReturn(FILE_ID);
        when(resultSet.getString("original_name")).thenReturn("sample-model.rvt");
        when(resultSet.getLong("object_version_id")).thenReturn(OBJECT_VERSION_ID);
        when(resultSet.getBoolean("object_version_active")).thenReturn(!inactive);
        when(resultSet.getString("version_storage_state")).thenReturn("OBJECT_STORED");
        when(resultSet.getString("version_migration_status")).thenReturn("COMPLETED");
        when(resultSet.getBoolean("project_deleted")).thenReturn(false);
        when(resultSet.getBoolean("file_deleted")).thenReturn(false);
        when(resultSet.getBoolean("version_deleted")).thenReturn(false);
        when(resultSet.getBoolean("object_deleted")).thenReturn(false);
        when(resultSet.getString("provider")).thenReturn("MINIO");
        when(resultSet.getString("bucket")).thenReturn("isolated");
        when(resultSet.getString("object_key")).thenReturn("opaque-object");
        when(resultSet.getString("object_storage_state")).thenReturn("OBJECT_STORED");
        when(resultSet.getString("object_migration_status")).thenReturn("COMPLETED");
        when(resultSet.getString("checksum")).thenReturn(checksum);
        when(resultSet.getObject("size_bytes", Long.class)).thenReturn(SIZE_BYTES);
        when(resultSet.getString("content_type")).thenReturn("application/x-rvt");
        when(resultSet.getTimestamp("last_verified_at"))
            .thenReturn(Timestamp.from(Instant.parse("2026-07-25T03:00:00Z")));
        return resultSet;
    }
}
