package com.zhuoyu.delivery.shared.contract.nas;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

public record NasInitializationStartRequest(
    @NotNull @PositiveOrZero Long expectedCandidateRowVersion,
    @NotNull @PositiveOrZero Long expectedRootRowVersion,
    @NotNull NasInitializationMode mode,
    @NotNull Boolean createProject,
    @Positive Long projectManagerUserId
) {}
