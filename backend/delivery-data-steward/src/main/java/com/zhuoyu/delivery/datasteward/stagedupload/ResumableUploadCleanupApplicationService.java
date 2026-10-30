package com.zhuoyu.delivery.datasteward.stagedupload;

import com.zhuoyu.delivery.datasteward.maintenance.FileWork;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;

import com.zhuoyu.delivery.datasteward.storage.StorageService;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;

/** Removes only unreferenced resumable-upload objects that were already claimed for cleanup. */
@Service
@FileWork(FileWorkGate.Kind.CLEANUP)
public class ResumableUploadCleanupApplicationService {

    private static final int MAX_CLEANUP_BATCH_SIZE = 100;
    private static final long LEASE_SECONDS = 60L;
    private static final long RETRY_DELAY_SECONDS = 60L;

    private final ResumableUploadCleanupRepository repository;
    private final StorageService storage;
    private final Clock clock;

    public ResumableUploadCleanupApplicationService(
        ResumableUploadCleanupRepository repository,
        StorageService storage,
        Clock clock
    ) {
        this.repository = repository;
        this.storage = storage;
        this.clock = clock;
    }

    public CleanupRunResult runOnce(String leaseOwner, Integer requestedLimit) {
        if (leaseOwner == null || leaseOwner.isBlank()) {
            throw new IllegalArgumentException("cleanup lease owner is required");
        }
        int limit = requestedLimit == null ? MAX_CLEANUP_BATCH_SIZE
            : Math.max(1, Math.min(MAX_CLEANUP_BATCH_SIZE, requestedLimit));
        Instant now = clock.instant();
        List<ResumableUploadCleanupRepository.CleanupClaim> claims = repository.claimDue(
            leaseOwner.trim(), limit, now, now.plusSeconds(LEASE_SECONDS)
        );
        int cleaned = 0;
        int retrying = 0;
        for (ResumableUploadCleanupRepository.CleanupClaim claim : claims) {
            if (storage.tryRemoveUncommittedUploadObject(claim.object())) {
                repository.complete(claim, now);
                cleaned++;
            } else {
                repository.retry(claim, now.plusSeconds(RETRY_DELAY_SECONDS), "UPLOAD_CLEANUP_STORAGE_UNAVAILABLE");
                retrying++;
            }
        }
        return new CleanupRunResult(claims.size(), cleaned, retrying);
    }

    public record CleanupRunResult(int claimed, int cleaned, int retrying) {
    }
}
