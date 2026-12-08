package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwMacPendingWorkRepository.PendingWork;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwMacPendingWorkRepository.Scope;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.StartAttemptCommand;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/** One pending IFC and one durable project slot, without the general worker or automatic retry loop. */
final class BimLwMacScopedConsumer {
    private final Scope scope;
    private final String providerVersion;
    private final String leaseOwner;
    private final int leaseSeconds;
    private final Path attemptsRoot;
    private final Supplier<Optional<PendingWork>> pending;
    private final Runnable beforeClaim;
    private final Runner runner;
    private final SecureRandom entropy = new SecureRandom();
    private final AtomicBoolean busy = new AtomicBoolean();

    BimLwMacScopedConsumer(Scope scope, String providerVersion, String leaseOwner, int leaseSeconds, Path attemptsRoot,
        Supplier<Optional<PendingWork>> pending, Runnable beforeClaim, Runner runner) {
        this.scope = Objects.requireNonNull(scope);
        this.providerVersion = requireText(providerVersion, 128);
        this.leaseOwner = requireText(leaseOwner, 128);
        if (leaseSeconds < 30 || leaseSeconds > 600 || attemptsRoot == null || !attemptsRoot.isAbsolute()
            || !attemptsRoot.equals(attemptsRoot.normalize())) {
            throw new IllegalArgumentException("Mac worker attempt settings are invalid");
        }
        this.leaseSeconds = leaseSeconds;
        this.attemptsRoot = attemptsRoot;
        this.pending = Objects.requireNonNull(pending);
        this.beforeClaim = Objects.requireNonNull(beforeClaim);
        this.runner = Objects.requireNonNull(runner);
    }

    void runOnce() {
        if (!busy.compareAndSet(false, true)) return;
        try {
            var selected = pending.get();
            if (selected.isEmpty()) return;
            PendingWork work = selected.get();
            if (scope.projectId() != work.identity().projectId() || scope.cohortVersion() != work.fence().cohortVersion()) {
                throw new IllegalStateException("Mac worker pending selection is out of scope");
            }
            beforeClaim.run();
            byte[] fence = new byte[32];
            entropy.nextBytes(fence);
            var command = new StartAttemptCommand(work.identity().jobId(), "IFC_OPEN_SOURCE", scope.workerBuildId(),
                scope.converterVersion(), providerVersion, scope.configDigest(), HexFormat.of().formatHex(fence),
                leaseOwner, leaseSeconds, null);
            runner.run(work, command, attemptsRoot);
        } finally {
            busy.set(false);
        }
    }

    private static String requireText(String text, int max) {
        if (text == null || text.isBlank() || !text.equals(text.trim()) || text.length() > max
            || text.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Mac worker identity is invalid");
        }
        return text;
    }

    @FunctionalInterface
    interface Runner {
        void run(PendingWork work, StartAttemptCommand command, Path attemptsRoot);
    }
}
