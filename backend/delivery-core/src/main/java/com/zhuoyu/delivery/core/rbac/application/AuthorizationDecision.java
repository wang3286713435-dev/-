package com.zhuoyu.delivery.core.rbac.application;

import java.util.Set;

public record AuthorizationDecision(
    boolean allowed,
    String reasonCode,
    Set<String> effectiveDataScopes,
    long authVersion,
    Set<String> sourceSummary
) {
    public AuthorizationDecision {
        effectiveDataScopes = effectiveDataScopes == null
            ? Set.of()
            : Set.copyOf(effectiveDataScopes);
        sourceSummary = sourceSummary == null ? Set.of() : Set.copyOf(sourceSummary);
    }

    public static AuthorizationDecision denied(String reasonCode, long authVersion) {
        return new AuthorizationDecision(false, reasonCode, Set.of(), authVersion, Set.of());
    }

    public static AuthorizationDecision allowed(
        Set<String> effectiveDataScopes,
        long authVersion,
        Set<String> sourceSummary
    ) {
        return new AuthorizationDecision(
            true,
            "CORE_AUTHORIZATION_ALLOWED",
            effectiveDataScopes,
            authVersion,
            sourceSummary
        );
    }
}
