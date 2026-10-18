package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import com.zhuoyu.delivery.visualization.bimlw.application.publication.BimLwV2CandidatePublicationOrchestrator;
import java.util.Objects;

/** Adapts the fenced publication orchestrator to the execution port. */
public final class BimLwV2CandidatePublicationAdapter
    implements BimLwV2CandidatePublicationPort {

    private final BimLwV2CandidatePublicationOrchestrator orchestrator;

    public BimLwV2CandidatePublicationAdapter(
        BimLwV2CandidatePublicationOrchestrator orchestrator
    ) {
        this.orchestrator = Objects.requireNonNull(
            orchestrator,
            "orchestrator"
        );
    }

    @Override
    public void publish(Command command) {
        Command safe = Objects.requireNonNull(command, "command");
        orchestrator.publish(
            new BimLwV2CandidatePublicationOrchestrator.Command(
                safe.claim(),
                safe.leaseOwner(),
                safe.packageRoot(),
                safe.fragmentsProbe(),
                safe.ownershipProbe()::assertOwned
            )
        );
    }
}
