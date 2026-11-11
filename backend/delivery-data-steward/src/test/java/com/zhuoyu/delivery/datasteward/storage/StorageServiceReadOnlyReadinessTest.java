package com.zhuoyu.delivery.datasteward.storage;

import io.minio.MinioClient;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.*;

class StorageServiceReadOnlyReadinessTest {
    private final MinioClient minio = mock(MinioClient.class);
    private final StorageProperties properties = configuredProperties();

    private static StorageProperties configuredProperties() {
        var result = new StorageProperties();
        result.getMinio().setEnabled(true);
        result.getMinio().setEndpoint("https://storage.example.invalid");
        result.getMinio().setAccessKey("fixture");
        result.getMinio().setSecretKey("fixture");
        result.getMinio().setDefaultBucket("fixture-readiness");
        return result;
    }

    private StorageService service() {
        return new StorageService(properties, mock(NamedParameterJdbcTemplate.class)) {
            @Override MinioClient minioClient(StorageProperties.ObjectStorageProvider ignored) {
                return minio;
            }
        };
    }

    @Test
    void repeatedChecksOnlyReadTheConfiguredBucketAndNeverClaimWritePermission() throws Exception {
        when(minio.bucketExists(any())).thenReturn(true);
        var service = service();
        for (int i = 0; i < 3; i++) {
            var response = service.minioReadiness();
            assertThat(response.configured()).isTrue();
            assertThat(response.reachable()).isTrue();
            assertThat(response.readable()).isTrue();
            assertThat(response.writable()).isNull();
            assertThat(response.readinessStatus()).isEqualTo("READ_ONLY_READY");
        }
        verify(minio, times(3)).bucketExists(argThat(args -> "fixture-readiness".equals(args.bucket())));
        // No PUT, DELETE (including version deletion), bucket creation, or all-bucket listing.
        verifyNoMoreInteractions(minio);
    }

    @Test
    void missingBucketIsReportedWithoutCreatingIt() throws Exception {
        when(minio.bucketExists(any())).thenReturn(false);
        var response = service().minioReadiness();
        assertThat(response.reachable()).isTrue();
        assertThat(response.readable()).isFalse();
        assertThat(response.writable()).isNull();
        assertThat(response.readinessStatus()).isEqualTo("BUCKET_MISSING");
        verify(minio).bucketExists(any());
        verifyNoMoreInteractions(minio);
    }

    @Test
    void failedBucketReadIsSanitizedAndNeverAttemptsWriteFallback() throws Exception {
        when(minio.bucketExists(any())).thenThrow(new IOException("private credential endpoint"));
        var response = service().minioReadiness();
        assertThat(response.reachable()).isFalse();
        assertThat(response.readable()).isFalse();
        assertThat(response.writable()).isNull();
        assertThat(response.readinessStatus()).isEqualTo("UNREACHABLE");
        assertThat(response.message()).doesNotContain("private", "credential", "endpoint");
        verify(minio).bucketExists(any());
        verifyNoMoreInteractions(minio);
    }

    @Test
    void incompleteConfigurationDoesNotContactStorage() {
        properties.getMinio().setDefaultBucket(null);
        var response = service().minioReadiness();
        assertThat(response.configured()).isFalse();
        assertThat(response.writable()).isNull();
        assertThat(response.readinessStatus()).isEqualTo("NOT_CONFIGURED");
        verifyNoInteractions(minio);
    }

    @Test
    void localDevelopmentEndpointRemainsIneligibleForLegacyMigration() throws Exception {
        properties.getMinio().setEndpoint("http://127.0.0.1:19000");
        when(minio.bucketExists(any())).thenReturn(true);
        var response = service().minioReadiness();
        assertThat(response.endpointType()).isEqualTo("LOCAL_DEV_MINIO");
        assertThat(response.readinessStatus()).isEqualTo("LOCAL_DEV_ONLY");
        assertThat(response.writable()).isNull();
        verify(minio).bucketExists(any());
        verifyNoMoreInteractions(minio);
    }
}
