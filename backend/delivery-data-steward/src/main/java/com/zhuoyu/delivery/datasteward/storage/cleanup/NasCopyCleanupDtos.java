package com.zhuoyu.delivery.datasteward.storage.cleanup;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;

/** Administration inputs are distinct from the private physical/source snapshots. */
public final class NasCopyCleanupDtos {
    private NasCopyCleanupDtos() { }

    public record PlanRequest(@NotNull @Positive Long projectId,
        @NotEmpty @Size(max = 100) List<@NotNull @Positive Long> storageObjectIds,
        @NotNull Instant cutoffAt, @NotNull @Positive Long maxDeleteBytes) { }

    public record CommandRequest(@NotNull @Pattern(regexp = "[a-f0-9]{64}") String manifestSha256,
        @NotNull @PositiveOrZero Long expectedRowVersion, @NotNull @Min(1) @Max(10) Integer limit) { }

    public record PauseRequest(@NotNull @Pattern(regexp = "[a-f0-9]{64}") String manifestSha256,
        @NotNull @PositiveOrZero Long expectedRowVersion) { }

    public record PlanItem(String itemHandle, long sequence, String status, String reasonCode,
        Long sizeBytes, long rowVersion) { }
}
