package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import java.nio.file.Path;
import java.util.Objects;

/** Publishes one validated candidate while the attempt heartbeat remains live. */
public interface BimLwV2CandidatePublicationPort {

    void publish(Command command);

    record Command(
        BimLwV2AttemptClaim claim,
        String leaseOwner,
        Path packageRoot,
        BimArtifactSemanticValidator.FragmentsProbe fragmentsProbe,
        BimLwV2AttemptOwnershipProbe ownershipProbe
    ) {

        public Command {
            claim = Objects.requireNonNull(claim, "claim");
            leaseOwner = requireText(leaseOwner, "leaseOwner");
            packageRoot = Objects.requireNonNull(packageRoot, "packageRoot");
            fragmentsProbe = Objects.requireNonNull(
                fragmentsProbe,
                "fragmentsProbe"
            );
            ownershipProbe = Objects.requireNonNull(
                ownershipProbe,
                "ownershipProbe"
            );
        }

        @Override
        public String toString() {
            return "Command[claim=" + claim
                + ", leaseOwner=<redacted>, packageRoot=<redacted>"
                + ", fragmentsProbe=<redacted>, ownershipProbe=<redacted>]";
        }
    }

    private static String requireText(String value, String name) {
        String safe = Objects.requireNonNull(value, name).trim();
        if (safe.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return safe;
    }
}
