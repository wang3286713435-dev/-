package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptContextPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptExecutionService;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptLifecyclePort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipLostException;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipProbe;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2CandidatePublicationPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ContainerExecutionScope;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2LeaseHeartbeat;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2LocalAttemptCleanupPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2SourceMaterializationPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2IfcWorkerRuntimePort;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptContext;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2DesiredTarget;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/** Wires the private Mac claim to the ordinary executor, without changing the default worker graph. */
final class BimLwMacGuardedExecutionFactory implements BimLwMacSingleClaimCoordinator.ExecutionFactory {

    private final BimLwV2AttemptContextPort contexts;
    private final BimLwV2AttemptLifecyclePort lifecycle;
    private final BimLwV2LocalAttemptCleanupPort cleanup;
    private final BimLwV2SourceMaterializationPort sources;
    private final ForAttemptRuntime runtime;
    private final BimLwV2CandidatePublicationPort publisher;
    private final BimLwV2LeaseHeartbeat.FixedDelayScheduler scheduler;

    BimLwMacGuardedExecutionFactory(BimLwV2AttemptContextPort contexts, BimLwV2AttemptLifecyclePort lifecycle,
        BimLwV2LocalAttemptCleanupPort cleanup, BimLwV2SourceMaterializationPort sources, ForAttemptRuntime runtime,
        BimLwV2CandidatePublicationPort publisher, BimLwV2LeaseHeartbeat.FixedDelayScheduler scheduler) {
        this.contexts = Objects.requireNonNull(contexts, "contexts");
        this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
        this.cleanup = Objects.requireNonNull(cleanup, "cleanup");
        this.sources = Objects.requireNonNull(sources, "sources");
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.publisher = Objects.requireNonNull(publisher, "publisher");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
    }

    @Override
    public void execute(BimLwV2AttemptExecutionService.Command command, BimLwV2AttemptOwnershipProbe guard) {
        BimLwV2AttemptClaim exact = command.claim();
        try (AttemptGate gate = new AttemptGate(exact, guard)) {
            gate.require(exact);
            BimLwV2IfcWorkerRuntimePort pinned = Objects.requireNonNull(runtime.create(command, () -> gate.require(exact)));
            BimLwV2AttemptContextPort guardedContexts = new BimLwV2AttemptContextPort() {
                @Override public BimLwV2AttemptContext loadForExecution(BimLwV2AttemptClaim claim) {
                    return gate.use(claim, () -> contexts.loadForExecution(claim));
                }

                @Override public void assertStillOwned(BimLwV2AttemptClaim claim) {
                    gate.run(claim, () -> contexts.assertStillOwned(claim));
                }
            };
            BimLwV2AttemptLifecyclePort guardedLifecycle = new BimLwV2AttemptLifecyclePort() {
                @Override public void renewLease(BimLwV2AttemptClaim claim, String owner, long seconds) {
                    gate.run(claim, () -> lifecycle.renewLease(claim, owner, seconds));
                }

                @Override public void failOwnedAttempt(BimLwV2AttemptClaim claim, String owner,
                    FailureDisposition disposition, String code, String message) {
                    gate.run(claim, () -> lifecycle.failOwnedAttempt(claim, owner, disposition, code, message));
                }

                @Override public void markOutcomeUnknown(BimLwV2AttemptClaim claim) {
                    gate.run(claim, () -> lifecycle.markOutcomeUnknown(claim));
                }
            };
            var service = new BimLwV2AttemptExecutionService(
                guardedContexts, guardedLifecycle, guardedCleanup(exact, gate),
                (request, root, probe, registration) -> {
                    gate.require(new BimLwV2AttemptClaim(request.attemptId(), request.jobId(),
                        request.leaseEpoch(), request.fencingToken()));
                    return sources.materializeOwned(request, root, probe, registration);
                },
                request -> {
                    gate.require(exact);
                    return pinned.execute(request);
                },
                publication -> {
                    gate.require(publication.claim());
                    publisher.publish(publication);
                },
                BimLwV2LeaseHeartbeat.factory(guardedLifecycle, scheduler)
            );
            service.execute(command);
        }
    }

    private BimLwV2LocalAttemptCleanupPort guardedCleanup(BimLwV2AttemptClaim exact, AttemptGate gate) {
        return new BimLwV2LocalAttemptCleanupPort() {
            @Override public Registration register(BimLwV2AttemptClaim claim) {
                return gate.use(claim, () -> cleanup.register(claim));
            }

            @Override public void complete(Registration registration) {
                requireRegistration(registration);
                gate.run(exact, () -> cleanup.complete(registration));
            }

            @Override public void defer(Registration registration, String failureCode) {
                requireRegistration(registration);
                gate.run(exact, () -> cleanup.defer(registration, failureCode));
            }

            private void requireRegistration(Registration registration) {
                if (registration.jobId() != exact.jobId() || registration.attemptId() != exact.attemptId()
                    || registration.leaseEpoch() != exact.leaseEpoch()) {
                    throw lost();
                }
            }
        };
    }

    @FunctionalInterface
    interface ForAttemptRuntime {
        BimLwV2IfcWorkerRuntimePort create(BimLwV2AttemptExecutionService.Command attempt, BimLwV2AttemptOwnershipProbe hostSlot);
    }

    @FunctionalInterface
    interface MaterializedRuntime {
        BimLwV2IfcWorkerRuntimePort forClaim(BimLwV2IfcWorkerRuntimePort.ModelIdentity source, BimLwV2DesiredTarget target,
            BimLwV2ContainerExecutionScope scope, BimLwV2AttemptExecutionService.Command attempt,
            BimLwV2AttemptOwnershipProbe slotAndLease);
    }

    static ForAttemptRuntime afterMaterialization(MaterializedRuntime factory) {
        Objects.requireNonNull(factory);
        return (attempt, slot) -> {
            var used = new AtomicBoolean();
            return request -> {
                if (!used.compareAndSet(false, true)) throw lost();
                var claim = attempt.claim();
                var model = request.modelIdentity();
                Path root = attempt.newAttemptRoot();
                var scope = BimLwV2ContainerExecutionScope.forPersistentAttempt(claim.attemptId(), claim.leaseEpoch(),
                    claim.fencingToken(), attempt.leaseOwner(), model);
                if (!scope.equals(request.executionScope())
                    || !root.isAbsolute() || !root.equals(root.normalize())
                    || !request.sourcePath().equals(root.resolve("input/source.ifc"))
                    || !request.outputRoot().equals(root.resolve("output"))
                    || model.sourceSizeBytes() != request.localSourceIdentity().sizeBytes()
                    || !model.sourceChecksum().equals(request.localSourceIdentity().checksum())) throw lost();
                BimLwV2AttemptOwnershipProbe valid = () -> {
                    slot.assertOwned();
                    request.ownershipProbe().assertOwned();
                };
                valid.assertOwned();
                var runtime = Objects.requireNonNull(factory.forClaim(model, request.desiredTarget(), scope, attempt, valid));
                valid.assertOwned();
                var result = runtime.execute(request);
                valid.assertOwned();
                return result;
            };
        };
    }

    private static BimLwV2AttemptOwnershipLostException lost() {
        return new BimLwV2AttemptOwnershipLostException(new IllegalStateException("BIM-LW Mac attempt differs"));
    }

    private static final class AttemptGate implements AutoCloseable {
        private final BimLwV2AttemptClaim exact;
        private final BimLwV2AttemptOwnershipProbe guard;
        private boolean closed;

        AttemptGate(BimLwV2AttemptClaim exact, BimLwV2AttemptOwnershipProbe guard) {
            this.exact = exact;
            this.guard = Objects.requireNonNull(guard, "guard");
        }

        synchronized void require(BimLwV2AttemptClaim claim) {
            if (closed || !exact.equals(claim)) throw lost();
            try {
                guard.assertOwned();
            } catch (BimLwV2AttemptOwnershipLostException failure) {
                throw failure;
            } catch (RuntimeException failure) {
                throw new BimLwV2AttemptOwnershipLostException(failure);
            }
        }

        synchronized <T> T use(BimLwV2AttemptClaim claim, Supplier<T> operation) {
            require(claim);
            return operation.get();
        }

        void run(BimLwV2AttemptClaim claim, Runnable operation) {
            use(claim, () -> { operation.run(); return null; });
        }

        @Override public synchronized void close() {
            // Wait out an in-flight renewal and reject any late renewal before the slot is released.
            closed = true;
        }
    }
}
