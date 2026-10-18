package com.zhuoyu.delivery.datasteward.filetask;

import java.util.Objects;

@FunctionalInterface
public interface FileTaskCleanupPort {

    void onCleanupRequired(CleanupRequest request);

    default int cleanupExpired(int limit) {
        return 0;
    }

    enum CleanupReason {
        FAILURE,
        CANCELLED,
        LEASE_LOST
    }

    record CleanupRequest(
        FileTaskExecutionControl.Fence fence,
        CleanupReason reason,
        String errorCode,
        String errorMessage
    ) {

        public CleanupRequest {
            Objects.requireNonNull(fence, "fence");
            Objects.requireNonNull(reason, "reason");
        }
    }
}
