package com.zhuoyu.delivery.datasteward.filetask;

import com.zhuoyu.delivery.datasteward.storage.StorageService;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

interface FileTaskZipObjectLedger {

    long register(
        FileTaskExecutionControl.Fence fence,
        long requestedBy,
        StorageService.ObjectWriteResult object,
        Instant registeredAt
    );

    List<CleanupObject> claimCleanup(
        FileTaskExecutionControl.Fence fence,
        Instant claimedAt
    );

    Optional<CleanupObject> claimCleanup(long storageObjectId, Instant claimedAt);

    boolean isCleaned(long storageObjectId);

    void markCleaned(CleanupObject object, Instant cleanedAt);

    record CleanupObject(
        long storageObjectId,
        StorageService.ObjectWriteResult object
    ) {
    }
}
