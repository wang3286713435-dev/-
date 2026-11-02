package com.zhuoyu.delivery.shared.contract.nas;

public record NasProjectInitializationCurrent(
    String projectHandle,
    NasInitializationRun currentRun,
    boolean canInitialize
) {}
