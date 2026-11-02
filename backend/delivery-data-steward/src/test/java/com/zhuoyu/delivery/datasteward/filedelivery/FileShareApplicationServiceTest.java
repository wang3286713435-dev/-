package com.zhuoyu.delivery.datasteward.filedelivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.CacheSnapshot;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.SourceIdentity;
import com.zhuoyu.delivery.datasteward.filedelivery.FileShareStore.AccessSession;
import com.zhuoyu.delivery.datasteward.filedelivery.FileShareStore.CodeRisk;
import com.zhuoyu.delivery.datasteward.filedelivery.FileShareStore.DownloadIssue;
import com.zhuoyu.delivery.datasteward.filedelivery.FileShareStore.ShareResolution;
import com.zhuoyu.delivery.datasteward.filedelivery.FileShareStore.ShareSnapshot;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryDtos;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryCacheState;
import com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryShareState;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.datasteward.revision.FileContentEvidenceRepository;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos.ContentSafety;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos.IntegrityState;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos.ScanState;
import java.net.URI;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class FileShareApplicationServiceTest {

    private static final Instant NOW = Instant.parse("2026-08-11T00:00:00Z");

    @ParameterizedTest
    @EnumSource(value = ScanState.class, names = {"SAFE", "UNKNOWN"})
    void createsOneFixedRevisionShareWithoutReturningProviderLocation(ScanState scan) {
        Fixture fixture = new Fixture();
        when(fixture.evidence.findPublished(503L,6001L,7001L,7101L,7201L,"a".repeat(64),4096L))
            .thenReturn(new ContentSafety(scan == ScanState.UNKNOWN ? IntegrityState.UNKNOWN : IntegrityState.VERIFIED,
                scan, scan == ScanState.SAFE ? NOW.toString() : null));
        when(fixture.authorization.isAllowed(
            anyLong(), anyLong(), eq("DATA_STEWARD_FILE_DOWNLOAD"), eq("PROJECT")
        )).thenReturn(true);
        when(fixture.authorization.isAllowed(
            anyLong(), anyLong(), eq("FILE:SHARE:PROJECT"), eq("PROJECT")
        )).thenReturn(false);
        when(fixture.store.resolveCurrentSource(503L, 6001L, 7001L)).thenReturn(source());
        when(fixture.coordinator.prepareCurrent(503L, 6001L, 7001L, 42L))
            .thenReturn(preparation());
        when(fixture.store.find(503L, preparation().preparationId()))
            .thenReturn(Optional.of(cache()));
        when(fixture.shares.replaceActive(any())).thenAnswer(invocation -> {
            FileShareStore.CreateShareRecord record = invocation.getArgument(0);
            return share(record.shareUuid(), record.extractCodeDigest(), "ACTIVE", "READY");
        });

        FileDeliveryDtos.ShareCreateResult result = fixture.service.create(command());

        assertThat(result.publicUrl()).startsWith("https://download.example/s/");
        assertThat(result.extractCode()).matches("[0-9]{6}");
        assertThat(result.grant().fileId()).isEqualTo("lfh_file");
        assertThat(result.grant().revisionId()).isEqualTo("rev_current");
        assertThat(result.grant().state()).isEqualTo(FileDeliveryShareState.ACTIVE);
        assertThat(result.toString()).doesNotContain("bucket", "object-key", "cos/private");
        verify(fixture.authorization).requireAllowed(
            42L, 503L, "DATA_STEWARD_FILE_DOWNLOAD", "PROJECT"
        );
        verify(fixture.authorization, never()).requireAllowed(
            42L, 503L, "FILE:SHARE:PROJECT", "PROJECT"
        );
        verify(fixture.shares).replaceActive(any());
    }

    @ParameterizedTest
    @EnumSource(value = ScanState.class, names = {"NOT_SCANNED", "REJECTED"})
    void explicitUnsafeEvidenceBlocksCreateAndResolveBeforePreparingAnyCache(ScanState scan) {
        Fixture fixture = new Fixture();
        when(fixture.store.resolveCurrentSource(503L,6001L,7001L)).thenReturn(source());
        when(fixture.evidence.findPublished(503L,6001L,7001L,7101L,7201L,"a".repeat(64),4096L))
            .thenReturn(new ContentSafety(IntegrityState.VERIFIED,scan,null));
        assertThatThrownBy(() -> fixture.service.create(command()))
            .isInstanceOfSatisfying(BusinessException.class, ex -> assertThat(ex.getCode()).isEqualTo("SHARE_SOURCE_INVALID"));
        assertThatThrownBy(() -> fixture.service.resolve(resolveCommand()))
            .isInstanceOfSatisfying(BusinessException.class, ex -> assertThat(ex.getCode()).isEqualTo("SHARE_SOURCE_INVALID"));
        org.mockito.Mockito.verifyNoInteractions(fixture.coordinator,fixture.cloud);
        verify(fixture.shares,never()).replaceActive(any());
        verify(fixture.shares,never()).resolveActive(any(),any());
    }

    @ParameterizedTest
    @EnumSource(value = ScanState.class, names = {"NOT_SCANNED", "REJECTED"})
    void everyPublicOperationRechecksExplicitUnsafeEvidence(ScanState scan) {
        Fixture fixture = new Fixture();
        when(fixture.shares.findByPublicTokenDigest(anyString()))
            .thenReturn(Optional.of(share(UUID.randomUUID(),"c".repeat(64),"ACTIVE","READY")));
        when(fixture.authorization.isAllowed(anyLong(),anyLong(),anyString(),anyString())).thenReturn(true);
        when(fixture.store.resolveCurrentSource(503L,6001L,7001L)).thenReturn(source());
        when(fixture.evidence.findPublished(503L,6001L,7001L,7101L,7201L,"a".repeat(64),4096L))
            .thenReturn(new ContentSafety(IntegrityState.VERIFIED,scan,null));
        List<org.assertj.core.api.ThrowableAssert.ThrowingCallable> operations = List.of(
            () -> fixture.service.publicSummary("p".repeat(43),"test-client"),
            () -> fixture.service.access("p".repeat(43),"123456","test-client"),
            () -> fixture.service.createDownload("p".repeat(43),"a".repeat(43),"test-client","test-request")
        );
        operations.forEach(operation -> assertThatThrownBy(operation)
            .isInstanceOfSatisfying(BusinessException.class, ex -> assertThat(ex.getCode()).isEqualTo("SHARE_SOURCE_INVALID")));
        org.mockito.Mockito.verify(fixture.evidence,org.mockito.Mockito.times(3))
            .findPublished(503L,6001L,7001L,7101L,7201L,"a".repeat(64),4096L);
        org.mockito.Mockito.verifyNoInteractions(fixture.cloud);
        verify(fixture.shares,never()).createAccessSession(anyLong(),anyString(),anyString(),any());
        verify(fixture.shares,never()).issueDownload(anyLong(),anyLong(),anyString(),anyString(),anyString(),any(),any());
    }

    @Test
    void publicSummaryDoesNotCacheAnEarlierUnknownVerdict() {
        Fixture fixture=new Fixture();
        when(fixture.shares.findByPublicTokenDigest(anyString()))
            .thenReturn(Optional.of(share(UUID.randomUUID(),"c".repeat(64),"ACTIVE","READY")));
        when(fixture.authorization.isAllowed(anyLong(),anyLong(),anyString(),anyString())).thenReturn(true);
        when(fixture.store.resolveCurrentSource(503L,6001L,7001L)).thenReturn(source());
        when(fixture.evidence.findPublished(503L,6001L,7001L,7101L,7201L,"a".repeat(64),4096L))
            .thenReturn(ContentSafety.unknown(),new ContentSafety(IntegrityState.VERIFIED,ScanState.NOT_SCANNED,null));
        assertThat(fixture.service.publicSummary("p".repeat(43),"test-client")).isNotNull();
        assertThatThrownBy(() -> fixture.service.publicSummary("p".repeat(43),"test-client"))
            .isInstanceOfSatisfying(BusinessException.class,ex -> assertThat(ex.getCode()).isEqualTo("SHARE_SOURCE_INVALID"));
        org.mockito.Mockito.verifyNoInteractions(fixture.cloud);
    }

    @Test
    void resolvesAndRecoversTheSameActiveShareCodeFromTheAuthenticatedEnvelope() {
        Fixture fixture = new Fixture();
        when(fixture.authorization.isAllowed(
            anyLong(), anyLong(), eq("DATA_STEWARD_FILE_DOWNLOAD"), eq("PROJECT")
        )).thenReturn(true);
        when(fixture.store.resolveCurrentSource(503L, 6001L, 7001L)).thenReturn(source());
        when(fixture.coordinator.prepareCurrent(503L, 6001L, 7001L, 42L))
            .thenReturn(preparation());
        when(fixture.store.find(503L, preparation().preparationId()))
            .thenReturn(Optional.of(cache()));
        when(fixture.shares.resolveActive(any(), eq(NOW))).thenAnswer(invocation -> {
            FileShareStore.CreateShareRecord record = invocation.getArgument(0);
            return new ShareResolution(new ShareSnapshot(
                191L, record.shareUuid(), record.cacheEntryId(), record.projectId(),
                record.fileId(), record.revisionId(), record.checksum(), record.opaqueFileId(),
                record.opaqueRevisionId(), record.createdBy(), record.fileName(), record.sizeBytes(),
                record.mimeType(), record.expiresAt(), record.maxDownloads(), 0, record.state(),
                "READY", "cos/private/ref", record.extractCodeDigest(),
                record.extractCodeCiphertext(), record.extractCodeNonce(),
                record.extractCodeKeyVersion(), NOW
            ), true);
        });

        FileDeliveryDtos.ShareResolveResult result = fixture.service.resolve(resolveCommand());

        assertThat(result.reused()).isTrue();
        assertThat(result.extractCode()).matches("[0-9]{6}");
        assertThat(result.publicUrl()).startsWith("https://download.example/s/");
        verify(fixture.shares).resolveActive(any(), eq(NOW));
        verify(fixture.shares, never()).replaceActive(any());
    }

    @Test
    void createsPendingShareWithASeparateDeadlineAndNoRunningExpiryClock() {
        Fixture fixture = new Fixture();
        when(fixture.authorization.isAllowed(
            anyLong(), anyLong(), eq("DATA_STEWARD_FILE_DOWNLOAD"), eq("PROJECT")
        )).thenReturn(true);
        when(fixture.store.resolveCurrentSource(503L, 6001L, 7001L)).thenReturn(source());
        when(fixture.coordinator.prepareCurrent(503L, 6001L, 7001L, 42L))
            .thenReturn(pendingPreparation());
        when(fixture.store.find(503L, pendingPreparation().preparationId()))
            .thenReturn(Optional.of(pendingCache()));
        when(fixture.shares.resolveActive(any(), eq(NOW))).thenAnswer(invocation -> {
            FileShareStore.CreateShareRecord record = invocation.getArgument(0);
            assertThat(record.state()).isEqualTo("PENDING_CACHE");
            assertThat(record.expiresAt()).isNull();
            assertThat(record.requestedExpiryDays()).isEqualTo(3);
            assertThat(record.preparationDeadlineAt()).isEqualTo(NOW.plusSeconds(86400));
            assertThat(record.activatedAt()).isNull();
            return new ShareResolution(new ShareSnapshot(
                191L, record.shareUuid(), record.cacheEntryId(), record.projectId(),
                record.fileId(), record.revisionId(), record.checksum(), record.opaqueFileId(),
                record.opaqueRevisionId(), record.createdBy(), record.fileName(), record.sizeBytes(),
                record.mimeType(), record.expiresAt(), record.maxDownloads(), 0, record.state(),
                "QUEUED", "cos/private/ref", record.extractCodeDigest(),
                record.extractCodeCiphertext(), record.extractCodeNonce(),
                record.extractCodeKeyVersion(), NOW, record.requestedExpiryDays(),
                record.preparationDeadlineAt(), record.activatedAt(), 0L, NOW
            ), false);
        });

        FileDeliveryDtos.ShareResolveResult result = fixture.service.resolve(resolveCommand());

        assertThat(result.grant().state()).isEqualTo(FileDeliveryShareState.PENDING_CACHE);
        assertThat(result.grant().expiresAt()).isNull();
    }

    @Test
    void failsClosedWhenTheExtractCodeEncryptionKeyIsMissing() {
        Fixture fixture = new Fixture();
        fixture.properties.getExtractCodeEncryption().setKeys(java.util.Map.of());
        when(fixture.authorization.isAllowed(anyLong(), anyLong(), anyString(), anyString()))
            .thenReturn(true);
        when(fixture.store.resolveCurrentSource(503L, 6001L, 7001L)).thenReturn(source());
        when(fixture.coordinator.prepareCurrent(503L, 6001L, 7001L, 42L))
            .thenReturn(preparation());
        when(fixture.store.find(503L, preparation().preparationId()))
            .thenReturn(Optional.of(cache()));

        assertThatThrownBy(() -> fixture.service.resolve(resolveCommand()))
            .isInstanceOf(BusinessException.class)
            .extracting(exception -> ((BusinessException) exception).getCode())
            .isEqualTo("FILE_SHARE_CONFIGURATION_ERROR");

        verify(fixture.shares, never()).resolveActive(any(), any());
    }

    @Test
    void rejectsAChangedChecksumBeforeCreatingACloudShare() {
        Fixture fixture = new Fixture();
        when(fixture.store.resolveCurrentSource(503L, 6001L, 7001L)).thenReturn(source());

        assertThatThrownBy(() -> fixture.service.create(new FileShareApplicationService.CreateCommand(
            42L, 503L, 6001L, 7001L, "lfh_file", "rev_current", "b".repeat(64),
            3, 10, "MOBILE"
        ))).isInstanceOf(BusinessException.class)
            .extracting(exception -> ((BusinessException) exception).getCode())
            .isEqualTo("SOURCE_VERSION_CHANGED");

        verify(fixture.coordinator, never()).prepareCurrent(anyLong(), anyLong(), anyLong(), anyLong());
    }

    @Test
    void ordinaryListReturnsOnlyTheLatestUsableShare() {
        Fixture fixture = new Fixture();
        when(fixture.authorization.isAllowed(
            42L, 503L, "DATA_STEWARD_FILE_DOWNLOAD", "PROJECT"
        )).thenReturn(true);
        when(fixture.store.resolveCurrentSource(503L, 6001L, 7001L)).thenReturn(source());
        when(fixture.shares.list(42L, 503L, "lfh_file")).thenReturn(List.of(
            share(UUID.randomUUID(), "a".repeat(64), "ACTIVE", "READY"),
            share(UUID.randomUUID(), "b".repeat(64), "REVOKED", "READY"),
            share(UUID.randomUUID(), "c".repeat(64), "ACTIVE", "READY", NOW.minusSeconds(1)),
            new ShareSnapshot(
                192L, UUID.randomUUID(), 91L, 503L, 6001L, 7001L, "a".repeat(64),
                "lfh_file", "rev_current", 42L, "handover.pdf", 4096L,
                "application/pdf", NOW.plusSeconds(86400), 1, 1, "EXHAUSTED",
                "READY", "cos/private/ref", "d".repeat(64), NOW
            )
        ));

        List<FileDeliveryDtos.ShareGrant> result = fixture.service.list(42L, 503L, "lfh_file");

        assertThat(result).hasSize(1);
        assertThat(result.getFirst().state()).isEqualTo(FileDeliveryShareState.ACTIVE);
    }

    @Test
    void ordinaryListHidesAShareAfterTheFixedSourceBecomesInvalid() {
        Fixture fixture = new Fixture();
        when(fixture.authorization.isAllowed(
            42L, 503L, "DATA_STEWARD_FILE_DOWNLOAD", "PROJECT"
        )).thenReturn(true);
        when(fixture.store.resolveCurrentSource(503L, 6001L, 7001L))
            .thenThrow(new BusinessException(
                "FILE_RESOURCE_NOT_FOUND", "目标资源不存在或已无权访问。",
                org.springframework.http.HttpStatus.NOT_FOUND
            ));
        when(fixture.shares.list(42L, 503L, "lfh_file")).thenReturn(List.of(
            share(UUID.randomUUID(), "a".repeat(64), "ACTIVE", "READY")
        ));

        assertThat(fixture.service.list(42L, 503L, "lfh_file")).isEmpty();
    }

    @Test
    void signsOnlyAfterRecheckingAccessSessionSourceAndCloudHead() {
        Fixture fixture = new Fixture();
        FileShareTokenCodec tokens = new FileShareTokenCodec(
            fixture.properties.getShareSecret(), new SecureRandom()
        );
        String publicToken = "p".repeat(43);
        String accessToken = "a".repeat(43);
        String fingerprint = "198.51.100.8|browser";
        ShareSnapshot share = share(UUID.randomUUID(), tokens.digest("extract-code", "123456"),
            "ACTIVE", "READY");
        when(fixture.shares.findByPublicTokenDigest(anyString())).thenReturn(Optional.of(share));
        when(fixture.authorization.isAllowed(
            anyLong(), anyLong(), eq("DATA_STEWARD_FILE_DOWNLOAD"), eq("PROJECT")
        )).thenReturn(true);
        when(fixture.authorization.isAllowed(
            anyLong(), anyLong(), eq("FILE:SHARE:PROJECT"), eq("PROJECT")
        )).thenReturn(false);
        when(fixture.store.resolveCurrentSource(503L, 6001L, 7001L)).thenReturn(source());
        when(fixture.shares.findAccessSession(
            anyLong(), anyString(), anyString(), any(Instant.class)
        )).thenReturn(Optional.of(new AccessSession(88L, NOW.plusSeconds(600))));
        when(fixture.cloud.head("cos/private/ref")).thenReturn(
            new CloudCacheGateway.CloudObject("cos/private/ref", 4096L,
                "application/pdf", "a".repeat(64))
        );
        when(fixture.cloud.signGet(anyString(), any())).thenReturn(URI.create(
            "https://isolated-cos.example/private?signature=short-lived"
        ));
        when(fixture.shares.issueDownload(
            anyLong(), anyLong(), anyString(), anyString(), anyString(),
            any(Instant.class), any(Instant.class)
        )).thenAnswer(invocation -> new FileShareStore.DownloadReservation(
            91L, true, 9, invocation.getArgument(4), invocation.getArgument(5)
        ));

        FileDeliveryDtos.ShareDownloadSession result = fixture.service.createDownload(
            publicToken, accessToken, fingerprint, "download-request-0"
        );

        assertThat(result.downloadUrl()).startsWith("https://isolated-cos.example/");
        assertThat(result.countedDownload()).isTrue();
        assertThat(result.remainingDownloads()).isEqualTo(9);
        verify(fixture.cloud).head("cos/private/ref");
        verify(fixture.shares).issueDownload(
            anyLong(), anyLong(), anyString(), anyString(), anyString(),
            any(Instant.class), any(Instant.class)
        );
        verify(fixture.authorization, never()).isAllowed(
            anyLong(), anyLong(), eq("FILE:SHARE:PROJECT"), eq("PROJECT")
        );
    }

    @Test
    void pendingShareRejectsExtractionAsCacheNotReadyWithoutCreatingASession() {
        Fixture fixture = new Fixture();
        FileShareTokenCodec tokens = new FileShareTokenCodec(
            fixture.properties.getShareSecret(), new SecureRandom()
        );
        ShareSnapshot share = share(
            UUID.randomUUID(), tokens.digest("extract-code", "123456"),
            "PENDING_CACHE", "UPLOADING"
        );
        when(fixture.shares.findByPublicTokenDigest(anyString()))
            .thenReturn(Optional.of(share));

        assertThatThrownBy(() -> fixture.service.access(
            "p".repeat(43), "123456", "198.51.100.8|browser"
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("FILE_DELIVERY_CACHE_NOT_READY"));

        verify(fixture.shares, never()).createAccessSession(
            anyLong(), anyString(), anyString(), any(Instant.class)
        );
        verify(fixture.cloud, never()).signGet(anyString(), any());
    }

    @Test
    void publicSummaryReportsDatabaseProgressWithoutReadingCos() {
        Fixture fixture = new Fixture();
        ShareSnapshot share = new ShareSnapshot(
            191L, UUID.randomUUID(), 91L, 503L, 6001L, 7001L, "a".repeat(64),
            "lfh_file", "rev_current", 42L, "handover.pdf", 4096L,
            "application/pdf", null, 10, 0, "PENDING_CACHE", "UPLOADING",
            "cos/private/ref", "c".repeat(64), "cipher", "nonce", "v1", NOW,
            3, NOW.plusSeconds(86400), null, 2048L, NOW.minusSeconds(5)
        );
        when(fixture.shares.findByPublicTokenDigest(anyString()))
            .thenReturn(Optional.of(share));
        when(fixture.authorization.isAllowed(
            42L, 503L, "DATA_STEWARD_FILE_DOWNLOAD", "PROJECT"
        )).thenReturn(true);
        when(fixture.store.resolveCurrentSource(503L, 6001L, 7001L)).thenReturn(source());

        FileDeliveryDtos.PublicShareSummary summary = fixture.service.publicSummary(
            "p".repeat(43), "198.51.100.8|browser"
        );

        assertThat(summary.state()).isEqualTo(FileDeliveryShareState.PENDING_CACHE);
        assertThat(summary.cacheState()).isEqualTo(FileDeliveryCacheState.UPLOADING);
        assertThat(summary.uploadedBytes()).isEqualTo(2048L);
        assertThat(summary.totalBytes()).isEqualTo(4096L);
        assertThat(summary.progressPercent()).isEqualTo(50);
        assertThat(summary.activatedAt()).isNull();
        verify(fixture.cloud, never()).head(anyString());
        verify(fixture.cloud, never()).signGet(anyString(), any());
    }

    @Test
    void originalCreatorRetriesAFailedPreparationWithoutReplacingTheShare() {
        Fixture fixture = new Fixture();
        UUID shareUuid = UUID.randomUUID();
        ShareSnapshot failed = share(
            shareUuid, "c".repeat(64), "PREPARATION_FAILED", "FAILED"
        );
        ShareSnapshot queued = share(
            shareUuid, "c".repeat(64), "PENDING_CACHE", "QUEUED"
        );
        when(fixture.authorization.isAllowed(
            42L, 503L, "DATA_STEWARD_FILE_DOWNLOAD", "PROJECT"
        )).thenReturn(true);
        when(fixture.shares.find(503L, shareUuid)).thenReturn(Optional.of(failed));
        when(fixture.store.resolveCurrentSource(503L, 6001L, 7001L)).thenReturn(source());
        when(fixture.shares.retryPreparation(503L, shareUuid, 42L, NOW))
            .thenReturn(queued);

        FileDeliveryDtos.ShareGrant result = fixture.service.retryPreparation(
            42L, 503L, shareUuid.toString()
        );

        assertThat(result.shareId()).isEqualTo(shareUuid.toString());
        assertThat(result.state()).isEqualTo(FileDeliveryShareState.PENDING_CACHE);
        verify(fixture.shares).retryPreparation(503L, shareUuid, 42L, NOW);
        verify(fixture.shares, never()).replaceActive(any());
    }

    @Test
    void reservesOneCountAtSignedUrlIssuanceAndReusesTheIdempotencyKey() {
        Fixture fixture = new Fixture();
        FileShareTokenCodec tokens = new FileShareTokenCodec(
            fixture.properties.getShareSecret(), new SecureRandom()
        );
        String publicToken = "p".repeat(43);
        String accessToken = "a".repeat(43);
        String fingerprint = "198.51.100.8|browser";
        ShareSnapshot share = share(UUID.randomUUID(), tokens.digest("extract-code", "123456"),
            "ACTIVE", "READY");
        when(fixture.shares.findByPublicTokenDigest(anyString())).thenReturn(Optional.of(share));
        when(fixture.authorization.isAllowed(anyLong(), anyLong(), anyString(), anyString()))
            .thenReturn(true);
        when(fixture.store.resolveCurrentSource(503L, 6001L, 7001L)).thenReturn(source());
        when(fixture.shares.findAccessSession(
            anyLong(), anyString(), anyString(), any(Instant.class)
        )).thenReturn(Optional.of(new AccessSession(88L, NOW.plusSeconds(600))));
        when(fixture.cloud.head("cos/private/ref")).thenReturn(
            new CloudCacheGateway.CloudObject("cos/private/ref", 4096L,
                "application/pdf", "a".repeat(64))
        );
        when(fixture.cloud.signGet(anyString(), any())).thenReturn(URI.create(
            "https://isolated-cos.example/private?signature=short-lived"
        ));
        when(fixture.shares.issueDownload(
            anyLong(), anyLong(), anyString(), anyString(), anyString(),
            any(Instant.class), any(Instant.class)
        )).thenAnswer(invocation -> new FileShareStore.DownloadReservation(
            91L, true, 9, invocation.getArgument(4), invocation.getArgument(5)
        ));

        FileDeliveryDtos.ShareDownloadSession result = fixture.service.createDownload(
            publicToken, accessToken, fingerprint, "download-request-1"
        );

        assertThat(result.countedDownload()).isTrue();
        assertThat(result.remainingDownloads()).isEqualTo(9);
        verify(fixture.shares).issueDownload(
            eq(share.id()), eq(88L), anyString(), anyString(), anyString(),
            any(Instant.class), eq(NOW)
        );
    }

    @Test
    void exhaustedShareStillDelegatesAnExistingIdempotencyKeyToTheRepository() {
        Fixture fixture = new Fixture();
        FileShareTokenCodec tokens = new FileShareTokenCodec(
            fixture.properties.getShareSecret(), new SecureRandom()
        );
        String publicToken = "p".repeat(43);
        String accessToken = "a".repeat(43);
        String fingerprint = "198.51.100.8|browser";
        ShareSnapshot share = share(UUID.randomUUID(), tokens.digest("extract-code", "123456"),
            "EXHAUSTED", "READY");
        when(fixture.shares.findByPublicTokenDigest(anyString())).thenReturn(Optional.of(share));
        when(fixture.authorization.isAllowed(anyLong(), anyLong(), anyString(), anyString()))
            .thenReturn(true);
        when(fixture.store.resolveCurrentSource(503L, 6001L, 7001L)).thenReturn(source());
        when(fixture.shares.findAccessSession(
            anyLong(), anyString(), anyString(), any(Instant.class)
        )).thenReturn(Optional.of(new AccessSession(88L, NOW.plusSeconds(600))));
        when(fixture.cloud.head("cos/private/ref")).thenReturn(
            new CloudCacheGateway.CloudObject("cos/private/ref", 4096L,
                "application/pdf", "a".repeat(64))
        );
        when(fixture.cloud.signGet(anyString(), any())).thenReturn(URI.create(
            "https://isolated-cos.example/private?signature=short-lived"
        ));
        when(fixture.shares.issueDownload(
            anyLong(), anyLong(), anyString(), anyString(), anyString(),
            any(Instant.class), any(Instant.class)
        )).thenAnswer(invocation -> new FileShareStore.DownloadReservation(
            91L, false, 0, invocation.getArgument(4), invocation.getArgument(5)
        ));

        FileDeliveryDtos.ShareDownloadSession result = fixture.service.createDownload(
            publicToken, accessToken, fingerprint, "download-request-retry"
        );

        assertThat(result.countedDownload()).isTrue();
        assertThat(result.remainingDownloads()).isZero();
        verify(fixture.shares).issueDownload(
            eq(share.id()), eq(88L), anyString(), anyString(), anyString(),
            any(Instant.class), eq(NOW)
        );
    }

    @Test
    void revokedShareCannotIssueAnotherSignedDownloadSession() {
        Fixture fixture = new Fixture();
        ShareSnapshot share = share(
            UUID.randomUUID(), "c".repeat(64), "REVOKED", "READY"
        );
        when(fixture.shares.findByPublicTokenDigest(anyString()))
            .thenReturn(Optional.of(share));

        assertThatThrownBy(() -> fixture.service.createDownload(
            "p".repeat(43), "a".repeat(43), "198.51.100.8|browser",
            "download-request-revoked"
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("SHARE_REVOKED"));

        verify(fixture.cloud, never()).signGet(anyString(), any());
    }

    @Test
    void expiredShareCannotIssueAnotherSignedDownloadSession() {
        Fixture fixture = new Fixture();
        ShareSnapshot share = share(
            UUID.randomUUID(), "c".repeat(64), "ACTIVE", "READY",
            NOW.minusSeconds(1)
        );
        when(fixture.shares.findByPublicTokenDigest(anyString()))
            .thenReturn(Optional.of(share));

        assertThatThrownBy(() -> fixture.service.createDownload(
            "p".repeat(43), "a".repeat(43), "198.51.100.8|browser",
            "download-request-expired"
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("SHARE_EXPIRED"));

        verify(fixture.cloud, never()).signGet(anyString(), any());
    }

    @Test
    void invalidatesAnExistingShareAfterTheCreatorsDownloadPermissionIsRevoked() {
        Fixture fixture = new Fixture();
        ShareSnapshot share = share(
            UUID.randomUUID(), "c".repeat(64), "ACTIVE", "READY"
        );
        when(fixture.shares.findByPublicTokenDigest(anyString()))
            .thenReturn(Optional.of(share));
        when(fixture.authorization.isAllowed(
            42L, 503L, "DATA_STEWARD_FILE_DOWNLOAD", "PROJECT"
        )).thenReturn(false);

        assertThatThrownBy(() -> fixture.service.publicSummary(
            "p".repeat(43), "198.51.100.8|browser"
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("SHARE_SOURCE_INVALID"));

        verify(fixture.store, never()).resolveCurrentSource(anyLong(), anyLong(), anyLong());
    }

    @Test
    void revokedShareCannotExposePublicFileMetadata() {
        Fixture fixture = new Fixture();
        ShareSnapshot share = share(
            UUID.randomUUID(), "c".repeat(64), "REVOKED", "READY"
        );
        when(fixture.shares.findByPublicTokenDigest(anyString()))
            .thenReturn(Optional.of(share));
        when(fixture.authorization.isAllowed(
            42L, 503L, "DATA_STEWARD_FILE_DOWNLOAD", "PROJECT"
        )).thenReturn(true);
        when(fixture.store.resolveCurrentSource(503L, 6001L, 7001L)).thenReturn(source());

        assertThatThrownBy(() -> fixture.service.publicSummary(
            "p".repeat(43), "198.51.100.8|browser"
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("SHARE_REVOKED"));
    }

    @Test
    void expiredShareCannotExposePublicFileMetadata() {
        Fixture fixture = new Fixture();
        ShareSnapshot share = share(
            UUID.randomUUID(), "c".repeat(64), "ACTIVE", "READY",
            NOW.minusSeconds(1)
        );
        when(fixture.shares.findByPublicTokenDigest(anyString()))
            .thenReturn(Optional.of(share));
        when(fixture.authorization.isAllowed(
            42L, 503L, "DATA_STEWARD_FILE_DOWNLOAD", "PROJECT"
        )).thenReturn(true);
        when(fixture.store.resolveCurrentSource(503L, 6001L, 7001L)).thenReturn(source());

        assertThatThrownBy(() -> fixture.service.publicSummary(
            "p".repeat(43), "198.51.100.8|browser"
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("SHARE_EXPIRED"));
    }

    @Test
    void exhaustedShareStillRechecksTheCreatorsDownloadPermission() {
        Fixture fixture = new Fixture();
        ShareSnapshot share = share(
            UUID.randomUUID(), "c".repeat(64), "EXHAUSTED", "READY"
        );
        when(fixture.shares.findByPublicTokenDigest(anyString()))
            .thenReturn(Optional.of(share));
        when(fixture.authorization.isAllowed(
            42L, 503L, "DATA_STEWARD_FILE_DOWNLOAD", "PROJECT"
        )).thenReturn(false);

        assertThatThrownBy(() -> fixture.service.publicSummary(
            "p".repeat(43), "198.51.100.8|browser"
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("SHARE_SOURCE_INVALID"));

        verify(fixture.store, never()).resolveCurrentSource(anyLong(), anyLong(), anyLong());
    }

    @Test
    void blocksTheFifthWrongExtractionCodeWithoutLoggingOrCreatingASession() {
        Fixture fixture = new Fixture();
        FileShareTokenCodec tokens = new FileShareTokenCodec(
            fixture.properties.getShareSecret(), new SecureRandom()
        );
        ShareSnapshot share = share(UUID.randomUUID(), tokens.digest("extract-code", "123456"),
            "ACTIVE", "READY");
        when(fixture.shares.findByPublicTokenDigest(anyString())).thenReturn(Optional.of(share));
        when(fixture.authorization.isAllowed(anyLong(), anyLong(), anyString(), anyString()))
            .thenReturn(true);
        when(fixture.store.resolveCurrentSource(503L, 6001L, 7001L)).thenReturn(source());
        when(fixture.shares.recordCodeFailure(
            anyLong(), anyString(), any(Instant.class)
        )).thenReturn(new CodeRisk(5, NOW.plusSeconds(600)));

        assertThatThrownBy(() -> fixture.service.access(
            "p".repeat(43), "000000", "198.51.100.8|browser"
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("SHARE_RATE_LIMITED"));

        verify(fixture.shares, never()).createAccessSession(
            anyLong(), anyString(), anyString(), any(Instant.class)
        );
    }

    @Test
    void recordsTheFirstSuccessfulProviderReadOnceAndUpdatesPhysicalHeat() {
        Fixture fixture = new Fixture();
        when(fixture.shares.recordSuccessfulDownload(
            anyString(), anyString(), eq(4096L), any(Instant.class)
        ))
            .thenReturn(new DownloadIssue(91L, true, 9));

        var result = fixture.service.recordSuccessfulDownload(
            "d".repeat(43), "198.51.100.8|browser", 4096L
        );

        assertThat(result.newlyCounted()).isTrue();
        assertThat(result.remainingDownloads()).isEqualTo(9);
        verify(fixture.quota).recordSuccessfulGet(91L, 4096L);
    }

    private static FileShareApplicationService.CreateCommand command() {
        return new FileShareApplicationService.CreateCommand(
            42L, 503L, 6001L, 7001L, "lfh_file", "rev_current", "a".repeat(64),
            3, 10, "MOBILE"
        );
    }

    private static SourceIdentity source() {
        return new SourceIdentity(
            503L, 6001L, "12345678-1234-4234-9234-1234567890ab", 7001L,
            7101L, 7201L, "a".repeat(64), 4096L, "application/pdf", "handover.pdf"
        );
    }

    private static CacheSnapshot cache() {
        return new CacheSnapshot(
            91L, preparation().preparationId(), source(), "cos/private/ref", "READY",
            4096L, null, true, NOW, NOW
        );
    }

    private static CacheSnapshot pendingCache() {
        return new CacheSnapshot(
            91L, pendingPreparation().preparationId(), source(), "cos/private/ref", "QUEUED",
            0L, null, false, NOW, NOW
        );
    }

    private static FileDeliveryCacheCoordinator.Preparation preparation() {
        return new FileDeliveryCacheCoordinator.Preparation(
            UUID.fromString("00000000-0000-0000-0000-000000000091"),
            503L, 6001L, source().assetUuid(), 7001L, "a".repeat(64),
            com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryPreparationState.READY,
            true, 4096L, 4096L, 100, null, NOW, NOW
        );
    }

    private static FileDeliveryCacheCoordinator.Preparation pendingPreparation() {
        return new FileDeliveryCacheCoordinator.Preparation(
            UUID.fromString("00000000-0000-0000-0000-000000000092"),
            503L, 6001L, source().assetUuid(), 7001L, "a".repeat(64),
            com.zhuoyu.delivery.shared.contract.filedelivery.FileDeliveryPreparationState.QUEUED,
            false, 0L, 4096L, 0, null, NOW, NOW
        );
    }

    private static ShareSnapshot share(
        UUID shareUuid,
        String codeDigest,
        String state,
        String cacheState
    ) {
        return share(
            shareUuid, codeDigest, state, cacheState, NOW.plusSeconds(86400)
        );
    }

    private static FileShareApplicationService.ResolveCommand resolveCommand() {
        return new FileShareApplicationService.ResolveCommand(
            42L, 503L, 6001L, 7001L, "lfh_file", "rev_current", "a".repeat(64),
            3, 10, "MOBILE", "share-resolve-001"
        );
    }

    private static ShareSnapshot share(
        UUID shareUuid,
        String codeDigest,
        String state,
        String cacheState,
        Instant expiresAt
    ) {
        return new ShareSnapshot(
            191L, shareUuid, 91L, 503L, 6001L, 7001L, "a".repeat(64),
            "lfh_file", "rev_current", 42L, "handover.pdf", 4096L,
            "application/pdf", expiresAt, 10, 0, state, cacheState,
            "cos/private/ref", codeDigest, NOW
        );
    }

    private static final class Fixture {
        private final FileDeliveryCacheStore store = mock(FileDeliveryCacheStore.class);
        private final FileDeliveryCacheCoordinator coordinator = mock(FileDeliveryCacheCoordinator.class);
        private final FileShareStore shares = mock(FileShareStore.class);
        private final CloudCacheGateway cloud = mock(CloudCacheGateway.class);
        private final AuthorizationGateway authorization = mock(AuthorizationGateway.class);
        private final FileDeliveryProperties properties = new FileDeliveryProperties();
        private final FileDeliveryQuotaService quota = mock(FileDeliveryQuotaService.class);
        private final FileContentEvidenceRepository evidence = mock(FileContentEvidenceRepository.class);
        private final FileShareApplicationService service;

        private Fixture() {
            when(evidence.findPublished(anyLong(),anyLong(),anyLong(),anyLong(),anyLong(),anyString(),anyLong()))
                .thenReturn(ContentSafety.unknown());
            properties.setEnabled(true);
            properties.getCos().setEnabled(true);
            properties.setShareSecret("z".repeat(48));
            properties.getExtractCodeEncryption().setActiveKeyVersion("v1");
            properties.getExtractCodeEncryption().setKeys(java.util.Map.of(
                "v1", "extract-code-test-key-" + "q".repeat(40)
            ));
            properties.setPublicBaseUrl("https://download.example");
            service = new FileShareApplicationService(
                store, coordinator, shares, cloud, authorization, properties, quota,
                evidence, Clock.fixed(NOW, ZoneOffset.UTC), new SecureRandom()
            );
        }
    }
}
