package com.zhuoyu.delivery.shared.contract.nas;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

public record NasInitializationVersionRequest(@NotNull @PositiveOrZero Long expectedRowVersion) {}
