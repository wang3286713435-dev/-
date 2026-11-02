package com.zhuoyu.delivery.shared.contract.nas;

import jakarta.validation.constraints.*;
import java.util.List;

public record NasProjectInitializationBatchRequest(
    @NotEmpty @Size(max = 50) List<@NotNull @Positive Long> projectIds
) {}
