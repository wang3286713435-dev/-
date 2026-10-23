package com.zhuoyu.delivery.shared.contract.nas;

import java.time.Instant;

public record NasProjectPreflight(String candidateHandle, String name, String disposition,
    boolean canInitialize, String projectHandle, Long rootRowVersion, String reasonCode,
    long candidateRowVersion, Instant proofExpiresAt, boolean canCreateProject, NasInitializationRun currentRun) {}
