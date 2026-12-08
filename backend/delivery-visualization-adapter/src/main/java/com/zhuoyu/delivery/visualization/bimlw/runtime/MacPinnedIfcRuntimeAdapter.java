package com.zhuoyu.delivery.visualization.bimlw.runtime;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ContainerExecutionScope;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2IfcWorkerRuntimeException;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2IfcWorkerRuntimeException.Disposition;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2IfcWorkerRuntimePort;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2DesiredTarget;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/** Exact-attempt runtime fence. It is not a scheduler, a slot implementation, or a Spring bean. */
public final class MacPinnedIfcRuntimeAdapter implements BimLwV2IfcWorkerRuntimePort {
    private static final Duration QUIET_WINDOW = Duration.ofSeconds(120);
    private static final Duration MAX_RECEIPT_AGE = Duration.ofSeconds(5);

    private final ModelIdentity approvedSource;
    private final BimLwV2DesiredTarget approvedTarget;
    private final BimLwV2ContainerExecutionScope approvedAttempt;
    private final String runnerSha256;
    private final long backendPid;
    private final Clock clock;
    private final HostAuthority host;
    private final BimLwV2IfcWorkerRuntimePort nativeRuntime;

    public MacPinnedIfcRuntimeAdapter(
        ModelIdentity source, BimLwV2DesiredTarget target, BimLwV2ContainerExecutionScope attempt,
        String runnerSha256, long backendPid, Clock clock, HostAuthority host,
        BimLwV2IfcWorkerRuntimePort nativeRuntime
    ) {
        this.approvedSource = Objects.requireNonNull(source);
        this.approvedTarget = Objects.requireNonNull(target);
        this.approvedAttempt = Objects.requireNonNull(attempt);
        this.runnerSha256 = Objects.requireNonNull(runnerSha256);
        this.backendPid = backendPid;
        this.clock = Objects.requireNonNull(clock);
        this.host = Objects.requireNonNull(host);
        this.nativeRuntime = Objects.requireNonNull(nativeRuntime);
        if (!"application/ifc".equals(source.sourceMimeType()) || backendPid <= 0
            || !runnerSha256.matches("[a-f0-9]{64}") || !pinned(target.workerBuildId())
            || !pinned(target.converterVersion()) || !pinned(target.configDigest())
            || !pinned(target.providerVersion())
            || !attempt.sourceBindingDigest().equals(BimLwV2ContainerExecutionScope.sourceBindingDigest(source))) {
            throw failure("BIM_LW_MAC_RUNTIME_PIN_MISMATCH", Disposition.FINAL);
        }
    }

    @Override
    public CandidateResult execute(Command command) {
        Objects.requireNonNull(command);
        if (!approvedSource.equals(command.modelIdentity()) || !approvedTarget.equals(command.desiredTarget())
            || !approvedAttempt.equals(command.executionScope())
            || command.localSourceIdentity().sizeBytes() != approvedSource.sourceSizeBytes()
            || !command.localSourceIdentity().checksum().equals(approvedSource.sourceChecksum())) {
            throw failure("BIM_LW_MAC_RUNTIME_PIN_MISMATCH", Disposition.FINAL);
        }
        assertOwnership(command);
        requireHostEvidence();
        assertOwnership(command);

        var fenced = new Command(command.sourcePath(), command.outputRoot(), approvedSource, approvedTarget,
            () -> assertOwnership(command), command.localSourceIdentity(), approvedAttempt);
        var result = nativeRuntime.execute(fenced);
        assertOwnership(command);
        return new CandidateResult(result.packageRoot(), snapshot -> {
            assertOwnership(command);
            var verified = result.fragmentsProbe().inspect(snapshot);
            assertOwnership(command);
            return verified;
        });
    }

    private void assertOwnership(Command command) {
        try {
            command.ownershipProbe().assertOwned();
            host.assertSlotHeld(approvedAttempt);
        } catch (RuntimeException denied) {
            throw failure("BIM_LW_MAC_OWNERSHIP_LOST", Disposition.OWNERSHIP_LOST);
        }
    }

    private void requireHostEvidence() {
        HostEvidence sample;
        try {
            sample = host.latestFor(approvedAttempt);
        } catch (RuntimeException unavailable) {
            throw failure("BIM_LW_MAC_HOST_NOT_ELIGIBLE", Disposition.RETRYABLE);
        }
        Instant now = clock.instant();
        if (sample == null || sample.stableSince() == null || sample.observedAt() == null
            || sample.backendPid() != backendPid || !runnerSha256.equals(sample.runnerSha256())
            || sample.observedAt().isAfter(now)
            || Duration.between(sample.observedAt(), now).compareTo(MAX_RECEIPT_AGE) > 0
            || Duration.between(sample.stableSince(), sample.observedAt()).compareTo(QUIET_WINDOW) < 0) {
            throw failure("BIM_LW_MAC_HOST_NOT_ELIGIBLE", Disposition.RETRYABLE);
        }
    }

    private static boolean pinned(String value) {
        return value != null && !value.isBlank() && value.equals(value.trim());
    }

    private static BimLwV2IfcWorkerRuntimeException failure(String code, Disposition disposition) {
        return new BimLwV2IfcWorkerRuntimeException(code, "Mac IFC runtime is unavailable for this attempt", disposition, null);
    }

    public record HostEvidence(Instant stableSince, Instant observedAt, long backendPid, String runnerSha256) { }

    /** Internal authority: issue evidence only after measuring the host and verifying the runner bytes.
     * The same cross-process slot must remain held through the attempt's publication and terminal cleanup.
     */
    public interface HostAuthority {
        HostEvidence latestFor(BimLwV2ContainerExecutionScope attempt);
        void assertSlotHeld(BimLwV2ContainerExecutionScope attempt);
    }
}
