package com.zhuoyu.delivery.shared.contract.nas;

import java.util.List;

public record NasInitializationRunPage(List<NasInitializationRun> items, Long nextBeforeGeneration) {
    public NasInitializationRunPage { items = List.copyOf(items); }
}
