package com.zhuoyu.delivery.shared.contract.nas;

public record NasInitializationRoot(
    String projectHandle, long rowVersion, long latestGeneration, long publishedGeneration, String ruleVersion
) {}
