package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptContext;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptContextRepository;
import java.util.Objects;

/** Adapts the JDBC context repository to the execution service's narrow port. */
public final class BimLwV2AttemptContextRepositoryAdapter
    implements BimLwV2AttemptContextPort {

    private final BimLwV2AttemptContextRepository repository;

    public BimLwV2AttemptContextRepositoryAdapter(
        BimLwV2AttemptContextRepository repository
    ) {
        this.repository = Objects.requireNonNull(repository, "repository");
    }

    @Override
    public BimLwV2AttemptContext loadForExecution(
        BimLwV2AttemptClaim claim
    ) {
        return repository.loadForExecution(claim);
    }

    @Override
    public void assertStillOwned(BimLwV2AttemptClaim claim) {
        repository.assertStillOwned(claim);
    }
}
