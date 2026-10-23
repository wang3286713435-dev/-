package com.zhuoyu.delivery.shared.contract.nas;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;

public record NasRootRebindRequest(
    @NotNull @Pattern(regexp = "nsp_[a-f0-9-]{36}") String projectHandle,
    @NotNull @PositiveOrZero Long expectedCandidateRowVersion,
    @NotNull @PositiveOrZero Long expectedRootRowVersion
) {}
