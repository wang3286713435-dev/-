package com.zhuoyu.delivery.visualization.bimlw.transfer.publication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class BimWorkerPublicationDecisionStorePortTest {

    @Test
    void freezesOnePersistentReservationIdentityPerSemanticCommand() {
        Instant now = Instant.parse("2026-08-08T00:00:00Z");
        var command = new BimWorkerPublicationDecisionStorePort.ReserveCommand(
            handle("bimcmd_", '1'),
            handle("bimbatch_", '2'),
            digest('3'),
            handle("bimpublisher_", '4'),
            now,
            now.plusSeconds(60)
        );

        assertThat(command.commandHandle()).startsWith("bimcmd_");
        assertThat(command.semanticCandidateDigest()).isEqualTo(digest('3'));
        assertThat(command.reservationExpiresAt()).isAfter(command.reservedAt());

        assertThatIllegalArgumentException().isThrownBy(() ->
            new BimWorkerPublicationDecisionStorePort.ReserveCommand(
                command.commandHandle(),
                command.batchHandle(),
                digest('5'),
                command.publisherHandle(),
                now,
                now
            )
        );
    }

    private static String handle(String prefix, char fill) {
        return prefix + String.valueOf(fill).repeat(64);
    }

    private static String digest(char fill) {
        return String.valueOf(fill).repeat(64);
    }
}
