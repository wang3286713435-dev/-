package com.zhuoyu.delivery.visualization.bimlw.runtime;

import java.time.Duration;
import java.util.Objects;

/**
 * Probe-specific facade over the shared restricted container lifecycle.
 *
 * <p>The delegate owns pre-launch descriptors, exact daemon attestation,
 * exact-id removal, three-way absence proof, and quiescent evidence.</p>
 */
public final class BimFragmentsProbeProcessRunner
    implements BimFragmentsProbeCommandExecutor {

    static final long MAX_COMBINED_LOG_BYTES =
        BimLwRestrictedContainerProcessRunner.MAX_COMBINED_LOG_BYTES;
    static final Duration MAX_WALL_CLOCK = Duration.ofMinutes(15);

    private final BimLwRestrictedContainerProcessRunner delegate;

    public BimFragmentsProbeProcessRunner(
        BimFragmentsProbeHostRuntimeIdentity hostIdentity,
        Duration timeout
    ) {
        this(
            new BimLwRestrictedContainerProcessRunner(hostIdentity, timeout),
            timeout
        );
    }

    BimFragmentsProbeProcessRunner(
        BimLwRestrictedContainerProcessRunner delegate,
        Duration timeout
    ) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        if (
            timeout == null
                || timeout.isZero()
                || timeout.isNegative()
                || timeout.compareTo(MAX_WALL_CLOCK) > 0
        ) {
            throw failure("BIM_LW_FRAGMENTS_PROBE_RUNTIME_INVALID");
        }
    }

    @Override
    public void run(BimFragmentsProbeCommand command) {
        BimFragmentsProbeCommand safe = Objects.requireNonNull(
            command,
            "command"
        );
        BimLwRestrictedContainerCommand restricted =
            safe.restrictedCommand();
        if (
            restricted == null
                || restricted.stage()
                    != BimLwRestrictedContainerStage.FRAGMENTS_PROBE
                || !restricted.arguments().equals(safe.arguments())
                || !restricted.manifestPath().equals(safe.resultPath())
        ) {
            throw failure("BIM_LW_FRAGMENTS_PROBE_RUNTIME_INVALID");
        }
        try {
            delegate.run(restricted, safe.ownershipProbe());
        } catch (BimLwRestrictedContainerRuntimeException failure) {
            throw failure(failure.errorCode());
        }
    }

    private static BimFragmentsProbeRuntimeException failure(String code) {
        return new BimFragmentsProbeRuntimeException(code);
    }
}
