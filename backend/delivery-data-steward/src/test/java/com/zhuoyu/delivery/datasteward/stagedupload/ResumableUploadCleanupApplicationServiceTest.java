package com.zhuoyu.delivery.datasteward.stagedupload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.storage.StorageService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class ResumableUploadCleanupApplicationServiceTest {

    @Test
    void removesOnlyClaimedObjectsAndMarksTheLedgerCleaned() {
        ResumableUploadCleanupRepository repository = mock(ResumableUploadCleanupRepository.class);
        StorageService storage = mock(StorageService.class);
        Instant now = Instant.parse("2026-08-09T12:00:00Z");
        ResumableUploadCleanupRepository.CleanupClaim claim = claim();
        when(repository.claimDue(eq("cleanup-1"), eq(20), eq(now), eq(now.plusSeconds(60))))
            .thenReturn(List.of(claim));
        when(storage.tryRemoveUncommittedUploadObject(claim.object())).thenReturn(true);
        ResumableUploadCleanupApplicationService service = new ResumableUploadCleanupApplicationService(
            repository, storage, Clock.fixed(now, ZoneOffset.UTC)
        );

        var result = service.runOnce("cleanup-1", 20);

        assertThat(result).isEqualTo(new ResumableUploadCleanupApplicationService.CleanupRunResult(1, 1, 0));
        verify(repository).complete(claim, now);
    }

    @Test
    void retainsTheCleanupTaskForRetryWhenObjectStorageIsTemporarilyUnavailable() {
        ResumableUploadCleanupRepository repository = mock(ResumableUploadCleanupRepository.class);
        StorageService storage = mock(StorageService.class);
        Instant now = Instant.parse("2026-08-09T12:00:00Z");
        ResumableUploadCleanupRepository.CleanupClaim claim = claim();
        when(repository.claimDue(anyString(), anyInt(), eq(now), eq(now.plusSeconds(60)))).thenReturn(List.of(claim));
        when(storage.tryRemoveUncommittedUploadObject(claim.object())).thenReturn(false);
        ResumableUploadCleanupApplicationService service = new ResumableUploadCleanupApplicationService(
            repository, storage, Clock.fixed(now, ZoneOffset.UTC)
        );

        var result = service.runOnce("cleanup-2", null);

        assertThat(result).isEqualTo(new ResumableUploadCleanupApplicationService.CleanupRunResult(1, 0, 1));
        verify(repository).retry(claim, now.plusSeconds(60), "UPLOAD_CLEANUP_STORAGE_UNAVAILABLE");
    }

    private static ResumableUploadCleanupRepository.CleanupClaim claim() {
        return new ResumableUploadCleanupRepository.CleanupClaim(
            1L, "bf7037d0-7ddc-45b6-b809-887d50326a31", 81L, 701L,
            new StorageService.ObjectWriteResult(
                "MINIO", "private", "objects/aa/" + "b".repeat(32), "etag", "a".repeat(64),
                "application/pdf", 11L, "source", Instant.parse("2026-08-09T12:00:00Z")
            ),
            "cleanup-1"
        );
    }
}
