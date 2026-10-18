package com.zhuoyu.delivery.datasteward.asset.application;

import java.time.Instant;
import java.util.List;

public record NasScanCompletedEvent(
    Long scanTaskId,
    List<Long> projectIds,
    Long operatorUserId,
    Instant completedAt,
    boolean completeMappingScan,
    boolean successful
) {
}
