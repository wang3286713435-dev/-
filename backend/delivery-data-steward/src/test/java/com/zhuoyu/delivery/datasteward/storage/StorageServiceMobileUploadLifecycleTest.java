package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileAssetResponse;
import com.zhuoyu.delivery.datasteward.storage.StorageService.MobileUploadArtifactReference;
import com.zhuoyu.delivery.datasteward.storage.StorageService.MobileUploadObjectPlan;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import io.minio.BucketExistsArgs;
import io.minio.CopyObjectArgs;
import io.minio.Directive;
import io.minio.GetObjectArgs;
import io.minio.GetObjectResponse;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.StatObjectArgs;
import io.minio.StatObjectResponse;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import okhttp3.Headers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class StorageServiceMobileUploadLifecycleTest {

    private static final byte[] CONTENT =
        "safe mobile upload".getBytes(StandardCharsets.UTF_8);
    private static final String CHECKSUM = sha256(CONTENT);

    private MinioClient minio;
    private StorageService storage;

    @BeforeEach
    void setUp() throws Exception {
        StorageProperties properties = new StorageProperties();
        properties.getMinio().setEnabled(true);
        properties.getMinio().setEndpoint("http://127.0.0.1:19000");
        properties.getMinio().setAccessKey("test-access");
        properties.getMinio().setSecretKey("test-secret");
        properties.getMinio().setDefaultBucket("company-private");
        minio = mock(MinioClient.class);
        storage = new TestStorageService(
            properties,
            mock(NamedParameterJdbcTemplate.class),
            minio
        );
        when(minio.bucketExists(any(BucketExistsArgs.class))).thenReturn(true);
        when(minio.statObject(any(StatObjectArgs.class))).thenAnswer(invocation ->
            stat(CONTENT.length, "application/pdf")
        );
        when(minio.getObject(any(GetObjectArgs.class))).thenAnswer(invocation -> {
            GetObjectArgs args = invocation.getArgument(0);
            return response(args.bucket(), args.object(), CONTENT);
        });
    }

    @Test
    void plansOnlyOpaqueMinioKeysAndBindsEachRoleWithADigest() {
        MobileUploadObjectPlan plan = storage.planMobileUploadObjects();

        assertThat(plan.quarantine().role()).isEqualTo("QUARANTINE");
        assertThat(plan.quarantine().provider()).isEqualTo("MINIO");
        assertThat(plan.quarantine().bucket()).isEqualTo("company-private");
        assertThat(plan.quarantine().objectKey())
            .matches("quarantine/mobile/[0-9a-f]{2}/[0-9a-f]{32}");
        assertThat(plan.promoted().role()).isEqualTo("PROMOTED");
        assertThat(plan.promoted().objectKey())
            .matches("objects/[0-9a-f]{2}/[0-9a-f]{32}");
        assertThat(plan.quarantine().objectKeyDigest()).matches("[0-9a-f]{64}");
        assertThat(plan.promoted().objectKeyDigest()).matches("[0-9a-f]{64}");
        assertThat(plan.toString())
            .doesNotContain("project-518", "employee", "现场照片.pdf", CHECKSUM);
    }

    @Test
    void writesAndReReadsTheExactQuarantineObjectBeforeReturningSuccess() throws Exception {
        MobileUploadObjectPlan plan = storage.planMobileUploadObjects();

        var result = storage.writeMobileUploadQuarantine(
            plan,
            "application/pdf",
            (long) CONTENT.length,
            new ByteArrayInputStream(CONTENT)
        );

        assertThat(result.provider()).isEqualTo("MINIO");
        assertThat(result.objectKey()).isEqualTo(plan.quarantine().objectKey());
        assertThat(result.checksum()).isEqualTo(CHECKSUM);
        assertThat(result.sizeBytes()).isEqualTo((long) CONTENT.length);

        ArgumentCaptor<PutObjectArgs> put = ArgumentCaptor.forClass(PutObjectArgs.class);
        verify(minio).putObject(put.capture());
        assertThat(put.getValue().bucket()).isEqualTo("company-private");
        assertThat(put.getValue().object()).isEqualTo(plan.quarantine().objectKey());
        assertThat(put.getValue().contentType()).isEqualTo("application/pdf");
        verify(minio).getObject(any(GetObjectArgs.class));
    }

    @Test
    void opensOnlyAValidQuarantineReferenceForStreamingScanners() throws Exception {
        MobileUploadObjectPlan plan = storage.planMobileUploadObjects();

        try (var input = storage.openMobileUploadQuarantine(plan.quarantine())) {
            assertThat(input.readAllBytes()).isEqualTo(CONTENT);
        }

        MobileUploadArtifactReference forged = new MobileUploadArtifactReference(
            "QUARANTINE",
            "MINIO",
            "company-private",
            "objects/aa/aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            plan.quarantine().objectKeyDigest()
        );
        assertCode(
            () -> storage.openMobileUploadQuarantine(forged),
            "FIELD_UPLOAD_ARTIFACT_REFERENCE_INVALID"
        );
    }

    @Test
    void promotesByServerSideCopyAndKeepsQuarantineForTransactionalCleanup() throws Exception {
        MobileUploadObjectPlan plan = storage.planMobileUploadObjects();

        var result = storage.promoteMobileUploadQuarantine(
            plan,
            CHECKSUM,
            "application/pdf",
            (long) CONTENT.length
        );

        assertThat(result.objectKey()).isEqualTo(plan.promoted().objectKey());
        assertThat(result.checksum()).isEqualTo(CHECKSUM);
        ArgumentCaptor<CopyObjectArgs> copy = ArgumentCaptor.forClass(CopyObjectArgs.class);
        verify(minio).copyObject(copy.capture());
        assertThat(copy.getValue().bucket()).isEqualTo("company-private");
        assertThat(copy.getValue().object()).isEqualTo(plan.promoted().objectKey());
        assertThat(copy.getValue().source().bucket()).isEqualTo("company-private");
        assertThat(copy.getValue().source().object())
            .isEqualTo(plan.quarantine().objectKey());
        verify(minio, never()).removeObject(any(RemoveObjectArgs.class));
    }

    @Test
    void quarantinesUnknownDocumentsThenReplacesMetadataWithTheServerDetectedType()
        throws Exception {
        MobileUploadObjectPlan plan = storage.planMobileUploadObjects();

        storage.writeMobileUploadQuarantine(
            plan,
            "application/octet-stream",
            (long) CONTENT.length,
            new ByteArrayInputStream(CONTENT)
        );
        var promoted = storage.promoteMobileUploadQuarantine(
            plan,
            CHECKSUM,
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            (long) CONTENT.length
        );

        ArgumentCaptor<PutObjectArgs> put = ArgumentCaptor.forClass(PutObjectArgs.class);
        verify(minio).putObject(put.capture());
        assertThat(put.getValue().contentType()).isEqualTo("application/octet-stream");
        ArgumentCaptor<CopyObjectArgs> copy = ArgumentCaptor.forClass(CopyObjectArgs.class);
        verify(minio).copyObject(copy.capture());
        assertThat(copy.getValue().metadataDirective()).isEqualTo(Directive.REPLACE);
        assertThat(copy.getValue().headers().get("Content-Type"))
            .containsExactly(
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            );
        assertThat(promoted.contentType())
            .isEqualTo(
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            );
    }

    @Test
    void deletesOnlyDigestBoundArtifactsInsideTheirRolePrefix() throws Exception {
        MobileUploadObjectPlan plan = storage.planMobileUploadObjects();

        assertThat(storage.tryRemoveMobileUploadArtifact(plan.quarantine())).isTrue();
        ArgumentCaptor<RemoveObjectArgs> remove =
            ArgumentCaptor.forClass(RemoveObjectArgs.class);
        verify(minio).removeObject(remove.capture());
        assertThat(remove.getValue().object()).isEqualTo(plan.quarantine().objectKey());

        MobileUploadArtifactReference wrongDigest = new MobileUploadArtifactReference(
            plan.promoted().role(),
            plan.promoted().provider(),
            plan.promoted().bucket(),
            plan.promoted().objectKey(),
            "0".repeat(64)
        );
        assertThat(storage.tryRemoveMobileUploadArtifact(wrongDigest)).isFalse();
        verify(minio, times(1)).removeObject(any(RemoveObjectArgs.class));
    }

    @Test
    void removesOnlyThePromotedCopyWhenPromotionVerificationFails() throws Exception {
        MobileUploadObjectPlan plan = storage.planMobileUploadObjects();
        when(minio.statObject(any(StatObjectArgs.class))).thenAnswer(invocation -> {
            StatObjectArgs args = invocation.getArgument(0);
            long size = args.object().equals(plan.promoted().objectKey())
                ? CONTENT.length - 1L
                : CONTENT.length;
            return stat(size, "application/pdf");
        });

        assertCode(
            () -> storage.promoteMobileUploadQuarantine(
                plan,
                CHECKSUM,
                "application/pdf",
                (long) CONTENT.length
            ),
            "FIELD_UPLOAD_PROMOTION_VERIFY_FAILED"
        );

        ArgumentCaptor<RemoveObjectArgs> remove =
            ArgumentCaptor.forClass(RemoveObjectArgs.class);
        verify(minio).removeObject(remove.capture());
        assertThat(remove.getValue().object()).isEqualTo(plan.promoted().objectKey());
    }

    private void assertCode(ThrowingRunnable action, String code) {
        assertThatThrownBy(action::run)
            .isInstanceOfSatisfying(
                BusinessException.class,
                error -> assertThat(error.getCode()).isEqualTo(code)
            );
    }

    private StatObjectResponse stat(long size, String contentType) {
        StatObjectResponse response = mock(StatObjectResponse.class);
        when(response.size()).thenReturn(size);
        when(response.contentType()).thenReturn(contentType);
        when(response.etag()).thenReturn("etag");
        return response;
    }

    private GetObjectResponse response(String bucket, String objectKey, byte[] content) {
        return new GetObjectResponse(
            new Headers.Builder().build(),
            bucket,
            null,
            objectKey,
            new ByteArrayInputStream(content)
        );
    }

    private static String sha256(byte[] value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(value)
            );
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static final class TestStorageService extends StorageService {

        private final MinioClient minio;

        private TestStorageService(
            StorageProperties properties,
            NamedParameterJdbcTemplate jdbc,
            MinioClient minio
        ) {
            super(properties, jdbc);
            this.minio = minio;
        }

        @Override
        MinioClient minioClient(StorageProperties.ObjectStorageProvider ignored) {
            return minio;
        }

        @Override
        public StoredResource openReadable(FileAssetResponse file) {
            throw new AssertionError("mobile upload lifecycle must never read NAS");
        }
    }
}
