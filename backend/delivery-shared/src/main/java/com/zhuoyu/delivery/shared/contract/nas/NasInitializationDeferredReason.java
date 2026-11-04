package com.zhuoyu.delivery.shared.contract.nas;

import java.time.Instant;

public record NasInitializationDeferredReason(String reasonCode, long files, Instant nextRetryAt) {}
