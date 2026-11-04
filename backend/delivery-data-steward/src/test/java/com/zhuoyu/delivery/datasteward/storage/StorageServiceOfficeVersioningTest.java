package com.zhuoyu.delivery.datasteward.storage;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import io.minio.*;
import io.minio.messages.VersioningConfiguration;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class StorageServiceOfficeVersioningTest {
    private final MinioClient minio=mock(MinioClient.class);
    private final byte[] pdf="%PDF-fixture".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    private StorageService service() {
        var p=new StorageProperties(); p.getMinio().setEnabled(true);
        p.getMinio().setEndpoint("http://127.0.0.1:19000");p.getMinio().setAccessKey("fixture");p.getMinio().setSecretKey("fixture");
        p.getMinio().setDefaultBucket("fixture-office");
        return new StorageService(p,mock(NamedParameterJdbcTemplate.class)) {
            @Override MinioClient minioClient(StorageProperties.ObjectStorageProvider ignored) { return minio; }
        };
    }
    private void write() throws Exception {
        service().writeOfficePreview("fixture-office","office-preview/"+"a".repeat(64)+"/1.pdf",pdf,
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(pdf)));
    }
    @ParameterizedTest
    @ValueSource(strings={"OFF", "SUSPENDED"})
    void disabledBucketIsRejectedBeforePutWithStableCode(String state) throws Exception {
        var configuration=mock(VersioningConfiguration.class);
        when(configuration.status()).thenReturn(VersioningConfiguration.Status.valueOf(state));
        when(minio.getBucketVersioning(any())).thenReturn(configuration);
        assertThatThrownBy(this::write).isInstanceOf(BusinessException.class).extracting("code").isEqualTo("OFFICE_BUCKET_VERSIONING_REQUIRED");
        verify(minio,never()).putObject(any());
    }
    @Test void missingVersionStateFailsClosedAsUnavailable() throws Exception {
        when(minio.getBucketVersioning(any())).thenReturn(null);
        assertThatThrownBy(this::write).isInstanceOf(BusinessException.class).extracting("code").isEqualTo("OFFICE_BUCKET_VERSIONING_UNAVAILABLE");
        verify(minio,never()).putObject(any());
    }
    @Test void queryFailureDoesNotExposeEndpointOrCredentials() throws Exception {
        when(minio.getBucketVersioning(any())).thenThrow(new java.io.IOException("sensitive endpoint credential"));
        assertThatThrownBy(this::write).isInstanceOfSatisfying(BusinessException.class,e->{
            assertThat(e.getCode()).isEqualTo("OFFICE_BUCKET_VERSIONING_UNAVAILABLE");
            assertThat(e.getMessage()).doesNotContain("sensitive","endpoint","credential");
            assertThat(e.getCause()).isNull();
        });
        verify(minio,never()).putObject(any());
    }
    @Test void enabledBucketStillPinsAndReadsBackExactWrittenVersion() throws Exception {
        when(minio.getBucketVersioning(any())).thenReturn(new VersioningConfiguration(VersioningConfiguration.Status.ENABLED,null));
        var response=mock(ObjectWriteResponse.class);when(response.versionId()).thenReturn("exact-v1");
        when(minio.putObject(any())).thenReturn(response);
        var stat=mock(StatObjectResponse.class);when(stat.size()).thenReturn((long)pdf.length);when(stat.versionId()).thenReturn("exact-v1");
        when(minio.statObject(any())).thenReturn(stat);
        when(minio.getObject(any())).thenReturn(new GetObjectResponse(new okhttp3.Headers.Builder().build(),
            "fixture-office","region","fixture-key",new java.io.ByteArrayInputStream(pdf)));
        write();
        verify(minio).statObject(argThat(a->"exact-v1".equals(a.versionId())));
        verify(minio).getObject(argThat(a->"exact-v1".equals(a.versionId())));
    }
    @Test void enabledBucketWriteFailureRemainsGenericStorageFailure() throws Exception {
        when(minio.getBucketVersioning(any())).thenReturn(new VersioningConfiguration(VersioningConfiguration.Status.ENABLED,null));
        when(minio.putObject(any())).thenThrow(new java.io.IOException("sensitive write"));
        assertThatThrownBy(this::write).isInstanceOf(BusinessException.class).extracting("code").isEqualTo("OFFICE_ARTIFACT_WRITE_FAILED");
        verify(minio).putObject(any());
    }
}
