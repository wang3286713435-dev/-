package com.zhuoyu.delivery.datasteward.filetask;

import java.util.UUID;

public interface FileTaskExecutionControl {

    Fence fence();

    void heartbeat();

    void recordAppliedEffect(int ordinal, FileTaskStore.ItemResult result);

    boolean cancellationRequested();

    void throwIfCancellationRequested();

    record Fence(
        long projectId,
        UUID taskUuid,
        FileTaskStore.TaskType taskType,
        String leaseOwner,
        long leaseEpoch,
        String leaseToken
    ) {
    }
}
