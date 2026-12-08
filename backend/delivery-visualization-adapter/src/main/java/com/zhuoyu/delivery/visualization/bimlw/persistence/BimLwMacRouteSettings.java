package com.zhuoyu.delivery.visualization.bimlw.persistence;

import java.util.Optional;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.core.env.Environment;

/** A deployment points at a V83 decision. It cannot grant a project or employee access. */
public record BimLwMacRouteSettings(
    String cohortKey, long cohortVersion, String workerBuildId, String converterVersion, String configDigest,
    String leaseOwner, String cleanupNodeIdHash, boolean executionEnabled, boolean intakeEnabled, boolean auditedProjectPool,
    boolean submissionFrozen
) {
    @ConstructorBinding
    public BimLwMacRouteSettings { }

    public BimLwMacRouteSettings(String cohortKey, long cohortVersion, String workerBuildId, String converterVersion,
            String configDigest, String leaseOwner, String cleanupNodeIdHash, boolean executionEnabled, boolean intakeEnabled) {
        this(cohortKey, cohortVersion, workerBuildId, converterVersion, configDigest, leaseOwner, cleanupNodeIdHash,
            executionEnabled, intakeEnabled, false, false);
    }

    public BimLwMacRouteSettings(String cohortKey, long cohortVersion, String workerBuildId, String converterVersion,
            String configDigest, String leaseOwner, String cleanupNodeIdHash, boolean executionEnabled, boolean intakeEnabled,
            boolean auditedProjectPool) {
        this(cohortKey, cohortVersion, workerBuildId, converterVersion, configDigest, leaseOwner, cleanupNodeIdHash,
            executionEnabled, intakeEnabled, auditedProjectPool, false);
    }

    static BimLwMacRouteSettings from(Environment environment) {
        return Binder.get(environment).bind("delivery.bim-lw.mac-manual-route", BimLwMacRouteSettings.class)
            .orElse(new BimLwMacRouteSettings(null, 0, null, null, null, null, null, false, false));
    }

    boolean hasPointer() {
        return cohortVersion > 0 && cohortKey != null && cohortKey.matches("[0-9a-f]{64}");
    }

    Optional<BimLwV2TemporaryMacAuthority.RuntimePin> runtime() {
        if (!hasPointer() || leaseOwner == null || !leaseOwner.matches("[A-Za-z0-9][A-Za-z0-9_.:@/-]{0,127}")
            || cleanupNodeIdHash == null || !cleanupNodeIdHash.matches("[0-9a-f]{64}")) return Optional.empty();
        try {
            return Optional.of(new BimLwV2TemporaryMacAuthority.RuntimePin(workerBuildId, converterVersion, configDigest));
        } catch (IllegalArgumentException incomplete) {
            return Optional.empty();
        }
    }
}
