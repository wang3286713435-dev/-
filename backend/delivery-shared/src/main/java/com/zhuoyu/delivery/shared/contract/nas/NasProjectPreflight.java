package com.zhuoyu.delivery.shared.contract.nas;

public record NasProjectPreflight(String candidateHandle, String name, String disposition,
    boolean canInitialize, String projectHandle, Long rootRowVersion, String reasonCode) {}
