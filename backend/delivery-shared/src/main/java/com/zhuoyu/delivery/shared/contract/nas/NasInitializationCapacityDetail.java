package com.zhuoyu.delivery.shared.contract.nas;

/** Administrator-only processing limit, never a source or storage locator. */
public record NasInitializationCapacityDetail(String configurationKey, long maxFileBytes, long largestDeferredFileBytes) {}
