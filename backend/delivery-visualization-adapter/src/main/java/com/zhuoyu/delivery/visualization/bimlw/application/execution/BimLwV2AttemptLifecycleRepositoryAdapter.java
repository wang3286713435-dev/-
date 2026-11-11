package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2AttemptLifecycleRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import java.util.Objects;

/** Adapts fenced lifecycle repository commands without exposing them upstream. */
public final class BimLwV2AttemptLifecycleRepositoryAdapter
    implements BimLwV2AttemptLifecyclePort {

    private final BimLwV2AttemptLifecycleRepository repository;

    public BimLwV2AttemptLifecycleRepositoryAdapter(
        BimLwV2AttemptLifecycleRepository repository
    ) {
        this.repository = Objects.requireNonNull(repository, "repository");
    }

    @Override
    public void renewLease(
        BimLwV2AttemptClaim claim,
        String leaseOwner,
        long leaseSeconds
    ) {
        repository.renewLease(
            new BimLwV2AttemptLifecycleRepository.RenewLeaseCommand(
                claim,
                leaseOwner,
                leaseSeconds
            )
        );
    }

    @Override
    public void failOwnedAttempt(
        BimLwV2AttemptClaim claim,
        String leaseOwner,
        FailureDisposition disposition,
        String failureCode,
        String safeMessage
    ) {
        repository.failOwnedAttempt(
            new BimLwV2AttemptLifecycleRepository.FailOwnedAttemptCommand(
                claim,
                leaseOwner,
                disposition == FailureDisposition.RETRYABLE
                    ? BimLwV2AttemptLifecycleRepository
                        .AttemptFailureDisposition.RETRYABLE
                    : BimLwV2AttemptLifecycleRepository
                        .AttemptFailureDisposition.FINAL,
                failureCode,
                safeMessage
            )
        );
    }

    @Override
    public void markOutcomeUnknown(BimLwV2AttemptClaim claim) {
        repository.markOutcomeUnknown(
            new BimLwV2AttemptLifecycleRepository.MarkOutcomeUnknownCommand(
                claim
            )
        );
    }

    @Override
    public void markRemoteOutcomeUnknown(BimLwV2AttemptClaim claim) {
        repository.markRemoteOutcomeUnknown(new BimLwV2AttemptLifecycleRepository.MarkOutcomeUnknownCommand(claim));
    }
}
