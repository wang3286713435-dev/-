package com.zhuoyu.delivery.shared.contract.nas;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;

public record NasInitializationResumeRequest(
    @NotNull @Pattern(regexp = "nsc_[a-f0-9-]{36}") String candidateHandle,
    @NotNull @PositiveOrZero Long expectedCandidateRowVersion,
    @NotNull @PositiveOrZero Long expectedRowVersion
) {}
