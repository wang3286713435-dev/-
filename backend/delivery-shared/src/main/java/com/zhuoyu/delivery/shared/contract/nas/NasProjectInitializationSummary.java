package com.zhuoyu.delivery.shared.contract.nas;

public record NasProjectInitializationSummary(
    long projectId,
    String projectHandle,
    NasInitializationRun currentRun,
    boolean canInitialize
) {}
