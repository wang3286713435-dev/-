package com.zhuoyu.delivery.shared.contract.nas;

import java.util.List;

public record NasProjectInitializationBatch(List<NasProjectInitializationSummary> items) {
    public NasProjectInitializationBatch { items = List.copyOf(items); }
}
