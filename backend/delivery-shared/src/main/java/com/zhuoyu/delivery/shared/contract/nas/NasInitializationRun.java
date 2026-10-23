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
    boolean canResume
) {}
