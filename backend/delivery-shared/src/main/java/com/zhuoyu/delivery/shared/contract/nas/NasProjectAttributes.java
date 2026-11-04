package com.zhuoyu.delivery.shared.contract.nas;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;

/** User-supplied project fields. Project identity/code and document revision are server-owned. */
public record NasProjectAttributes(
    @Size(max = 255) @Pattern(regexp = "[^\\p{Cntrl}]*") String projectName,
    @DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 2) BigDecimal projectProgressPercent,
    @DecimalMin("0") @Digits(integer = 16, fraction = 2) BigDecimal budgetAmount,
    @Pattern(regexp = "[A-Z]{3}") String currencyCode,
    @Size(max = 255) @Pattern(regexp = "[^\\p{Cntrl}]*") String contractClientName,
    LocalDate plannedStartDate,
    LocalDate plannedDeliveryDate
) {}
