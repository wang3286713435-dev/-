package com.zhuoyu.delivery.visualization.bimlw.transfer.publication;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerAttemptContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerArtifactPublicationHandoffPort;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerArtifactStagingPort;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerAttemptAccessPort;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;

final class PublicationTestFixtures {

    static final String FENCING_TOKEN = String.valueOf('a').repeat(64);

    private PublicationTestFixtures() {
    }

    static BimWorkerArtifactPublicationHandoffPort.Candidate candidate(
        List<BimWorkerArtifactStagingPort.VerifiedMember> members
    ) {
        return candidate(members, authorizedAttempt(7L));
    }

    static BimWorkerArtifactPublicationHandoffPort.Candidate candidate(
        List<BimWorkerArtifactStagingPort.VerifiedMember> members,
        BimWorkerAttemptAccessPort.AuthorizedAttempt authorization
    ) {
        String batch = handle("bimbatch_", 'b');
        return new BimWorkerArtifactPublicationHandoffPort.Candidate(
            authorization,
            batch,
            handle("bimcmd_", 'c'),
            digest('d'),
            new BimWorkerArtifactStagingPort.VerifiedBatch(
                batch,
                members,
                Instant.parse("2026-08-08T00:00:00Z")
            ),
            Instant.parse("2026-08-08T00:00:01Z")
        );
    }

    static BimWorkerAttemptAccessPort.AuthorizedAttempt authorizedAttempt(
        long leaseEpoch
    ) {
        return authorizedAttempt(
            leaseEpoch,
            Instant.parse("2026-08-08T01:00:00Z")
        );
    }

    static BimWorkerAttemptAccessPort.AuthorizedAttempt authorizedAttempt(
        long leaseEpoch,
        Instant leaseExpiresAt
    ) {
        var binding = new BimWorkerProtocolV1.WorkerBinding(
            handle("bimnode_", '1'),
            handle("bimattempt_", '2'),
            leaseEpoch,
            sha256(FENCING_TOKEN)
        );
        var source = new BimWorkerAttemptContracts.SourceDescriptor(
            handle("bimsource_", '3'),
            handle("bimproject_", '4'),
            handle("bimmodel_", '5'),
            handle("bimfile_", '6'),
            handle("bimrevision_", '7'),
            digest('8'),
            BimWorkerAttemptContracts.SourceFormat.IFC,
            128L,
            digest('9'),
            "application/ifc"
        );
        return new BimWorkerAttemptAccessPort.AuthorizedAttempt(
            101L,
            202L,
            503L,
            FENCING_TOKEN,
            "lease-owner-test",
            binding,
            source,
            leaseExpiresAt
        );
    }

    static String handle(String prefix, char fill) {
        return prefix + String.valueOf(fill).repeat(64);
    }

    static String digest(char fill) {
        return String.valueOf(fill).repeat(64);
    }

    static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(
                    value.getBytes(StandardCharsets.UTF_8)
                )
            );
        } catch (Exception impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
