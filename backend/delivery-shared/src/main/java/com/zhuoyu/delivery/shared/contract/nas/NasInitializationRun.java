package com.zhuoyu.delivery.shared.contract.nas;

import java.time.Instant;

public record NasInitializationRun(
    String projectHandle,
    String runHandle,
    long generation,
    long rowVersion,
    String mode,
    NasInitializationStatus status,
    NasInitializationPhase phase,
    NasInitializationProgress progress,
    Instant updatedAt,
    boolean canCancel,
    boolean canResume,
    boolean canPause,
    boolean canRetry,
    String projectNavigationPath,
    NasInitializationDeferred deferred
) {
    public NasInitializationRun(String projectHandle, String runHandle, long generation, long rowVersion,
        String mode, NasInitializationStatus status, NasInitializationPhase phase, NasInitializationProgress progress,
        Instant updatedAt, boolean canCancel, boolean canResume, boolean canPause, boolean canRetry, String projectNavigationPath) {
        this(projectHandle,runHandle,generation,rowVersion,mode,status,phase,progress,updatedAt,
            canCancel,canResume,canPause,canRetry,projectNavigationPath,null);
    }

    public NasInitializationRun(String projectHandle, String runHandle, long generation, long rowVersion,
        String mode, NasInitializationStatus status, NasInitializationPhase phase, NasInitializationProgress progress,
        Instant updatedAt, boolean canCancel, boolean canResume) {
        this(projectHandle, runHandle, generation, rowVersion, mode, status, phase, progress, updatedAt,
            canCancel, canResume, false, false, null);
    }

    public NasInitializationRun withDeferred(NasInitializationDeferred summary) {
        return new NasInitializationRun(projectHandle,runHandle,generation,rowVersion,mode,status,phase,progress,
            updatedAt,canCancel,canResume,canPause,canRetry,projectNavigationPath,summary);
    }
}
