package com.zhuoyu.delivery.shared.contract.bimlw.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.lang.reflect.RecordComponent;
import java.time.Instant;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class BimWorkerTransferContractsTest {

    @Test
    void rangeRequestCarriesTheIssuingInstanceHandle() {
        assertThat(recordFields(BimWorkerTransferContracts.RangeRequest.class))
            .contains("issuerInstanceHandle");
    }

    @Test
    void oneTimeTicketAndExchangeCarryTheIssuingInstanceHandle() {
        assertThat(recordFields(BimWorkerTransferContracts.ExportTicket.class))
            .contains("issuerInstanceHandle");
        assertThat(recordFields(
            BimWorkerTransferContracts.TicketExchangeRequest.class
        )).contains("issuerInstanceHandle");
    }

    @Test
    void bindsOneTimeTicketSessionAndSequentialRangeWithoutStorageLocation() {
        BimWorkerTransferContracts.ExportTicket ticket =
            new BimWorkerTransferContracts.ExportTicket(
                "bimexport_" + "1".repeat(64),
                "biminstance_" + "8".repeat(64),
                "bimnode_" + "2".repeat(64),
                "bimattempt_" + "3".repeat(64),
                BimWorkerTransferContracts.TransferAction.MODEL_SOURCE_READ,
                "bimsource_" + "9".repeat(64),
                "a".repeat(64),
                34_639_036L,
                4L,
                "5".repeat(64),
                Instant.parse("2026-08-07T16:15:00Z"),
                Instant.parse("2026-08-07T16:16:00Z")
            );
        BimWorkerTransferContracts.TicketExchangeRequest exchange =
            new BimWorkerTransferContracts.TicketExchangeRequest(
                ticket.ticketCredential(),
                ticket.issuerInstanceHandle(),
                "bimcred_" + "6".repeat(64),
                ticket.nodeId(),
                ticket.attemptHandle(),
                ticket.leaseEpoch(),
                ticket.fencingTokenDigest()
            );
        BimWorkerTransferContracts.TransferSession session =
            new BimWorkerTransferContracts.TransferSession(
                "bimsession_" + "7".repeat(64),
                "biminstance_" + "8".repeat(64),
                ticket.nodeId(),
                ticket.attemptHandle(),
                "bimsource_" + "9".repeat(64),
                ticket.leaseEpoch(),
                ticket.fencingTokenDigest(),
                "a".repeat(64),
                34_639_036L,
                "b".repeat(64),
                64 * 1024 * 1024,
                0L,
                Instant.parse("2026-08-07T16:15:10Z"),
                Instant.parse("2026-08-07T16:20:10Z")
            );
        BimWorkerTransferContracts.RangeRequest range =
            new BimWorkerTransferContracts.RangeRequest(
                session.sessionCredential(),
                session.issuerInstanceHandle(),
                exchange.attemptCredential(),
                session.nodeId(),
                session.attemptHandle(),
                session.leaseEpoch(),
                session.fencingTokenDigest(),
                0L,
                34_639_036
            );

        assertThat(session.maxRangeBytes()).isEqualTo(64 * 1024 * 1024);
        assertThat(ticket.action()).isEqualTo(
            BimWorkerTransferContracts.TransferAction.MODEL_SOURCE_READ
        );
        assertThat(ticket.sourceHandle()).isEqualTo(session.sourceHandle());
        assertThat(ticket.sourceBindingDigest()).isEqualTo(
            session.sourceBindingDigest()
        );
        assertThat(ticket.maxBytes()).isEqualTo(session.sourceSizeBytes());
        assertThat(range.offset()).isZero();
        assertThat(recordFields(BimWorkerTransferContracts.TransferSession.class))
            .doesNotContain(
                "bucket",
                "objectKey",
                "nasPath",
                "storageObjectId",
                "physicalObjectVersionId",
                "databaseId"
            );
        assertThat(ticket.toString())
            .contains("ticketCredential=<redacted>")
            .doesNotContain("1".repeat(64));
        assertThat(exchange.toString())
            .contains("ticketCredential=<redacted>")
            .contains("attemptCredential=<redacted>")
            .doesNotContain("1".repeat(64), "6".repeat(64));
        assertThat(session.toString())
            .contains("sessionCredential=<redacted>")
            .doesNotContain("7".repeat(64));
        assertThat(range.toString())
            .contains("sessionCredential=<redacted>")
            .contains("attemptCredential=<redacted>")
            .doesNotContain("6".repeat(64), "7".repeat(64));
    }

    @Test
    void rejectsANegativeOrOversizedRange() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> rangeRequest(-1L, 1))
            .withMessageContaining("offset");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> rangeRequest(
                0L,
                BimWorkerTransferContracts.MAX_RANGE_BYTES + 1
            ))
            .withMessageContaining("length")
            .withMessageContaining("64 MiB");
    }

    @Test
    void rejectsAnExportTicketWithLessThan256BitsOfEntropy() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerTransferContracts.ExportTicket(
                "bimexport_0123456789abcdef",
                "biminstance_" + "8".repeat(64),
                "bimnode_" + "2".repeat(64),
                "bimattempt_" + "3".repeat(64),
                BimWorkerTransferContracts.TransferAction.MODEL_SOURCE_READ,
                "bimsource_" + "9".repeat(64),
                "a".repeat(64),
                34_639_036L,
                4L,
                "5".repeat(64),
                Instant.parse("2026-08-07T16:15:00Z"),
                Instant.parse("2026-08-07T16:16:00Z")
            ))
            .withMessageContaining("ticketCredential")
            .withMessageContaining("256-bit");
    }

    @Test
    void rejectsATransferSessionWithLessThan256BitsOfEntropy() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerTransferContracts.TransferSession(
                "bimsession_0123456789abcdef",
                "biminstance_" + "8".repeat(64),
                "bimnode_" + "2".repeat(64),
                "bimattempt_" + "3".repeat(64),
                "bimsource_" + "9".repeat(64),
                4L,
                "5".repeat(64),
                "a".repeat(64),
                34_639_036L,
                "b".repeat(64),
                BimWorkerTransferContracts.MAX_RANGE_BYTES,
                0L,
                Instant.parse("2026-08-07T16:15:10Z"),
                Instant.parse("2026-08-07T16:20:10Z")
            ))
            .withMessageContaining("sessionCredential")
            .withMessageContaining("256-bit");
    }

    @Test
    void rejectsAWeakAttemptCredentialAtExchangeAndRange() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerTransferContracts.TicketExchangeRequest(
                "bimexport_" + "1".repeat(64),
                "biminstance_" + "8".repeat(64),
                "bimcred_0123456789abcdef",
                "bimnode_" + "2".repeat(64),
                "bimattempt_" + "3".repeat(64),
                4L,
                "5".repeat(64)
            ))
            .withMessageContaining("attemptCredential")
            .withMessageContaining("256-bit");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerTransferContracts.RangeRequest(
                "bimsession_" + "7".repeat(64),
                "biminstance_" + "8".repeat(64),
                "bimcred_0123456789abcdef",
                "bimnode_" + "2".repeat(64),
                "bimattempt_" + "3".repeat(64),
                4L,
                "5".repeat(64),
                0L,
                1
            ))
            .withMessageContaining("attemptCredential")
            .withMessageContaining("256-bit");
    }

    @Test
    void rejectsAWeakSessionCredentialAtRangeRead() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerTransferContracts.RangeRequest(
                "bimsession_0123456789abcdef",
                "biminstance_" + "8".repeat(64),
                "bimcred_" + "6".repeat(64),
                "bimnode_" + "2".repeat(64),
                "bimattempt_" + "3".repeat(64),
                4L,
                "5".repeat(64),
                0L,
                1
            ))
            .withMessageContaining("sessionCredential")
            .withMessageContaining("256-bit");
    }

    @Test
    void rejectsEnumerableOrLocationBearingTransferHandles() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerTransferContracts.ExportTicket(
                "bimexport_" + "1".repeat(64),
                "biminstance_" + "8".repeat(64),
                "node-2",
                "bimattempt_" + "3".repeat(64),
                BimWorkerTransferContracts.TransferAction.MODEL_SOURCE_READ,
                "bimsource_" + "9".repeat(64),
                "a".repeat(64),
                34_639_036L,
                4L,
                "5".repeat(64),
                Instant.parse("2026-08-07T16:15:00Z"),
                Instant.parse("2026-08-07T16:16:00Z")
            ))
            .withMessageContaining("nodeId");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerTransferContracts.TransferSession(
                "bimsession_" + "7".repeat(64),
                "https://datahub.invalid/instance/1",
                "bimnode_" + "2".repeat(64),
                "bimattempt_" + "3".repeat(64),
                "bimsource_" + "9".repeat(64),
                4L,
                "5".repeat(64),
                "a".repeat(64),
                34_639_036L,
                "b".repeat(64),
                BimWorkerTransferContracts.MAX_RANGE_BYTES,
                0L,
                Instant.parse("2026-08-07T16:15:10Z"),
                Instant.parse("2026-08-07T16:20:10Z")
            ))
            .withMessageContaining("issuerInstanceHandle");
    }

    @Test
    void rejectsNonPositiveLeaseAndMalformedFenceBindings() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerTransferContracts.ExportTicket(
                "bimexport_" + "1".repeat(64),
                "biminstance_" + "8".repeat(64),
                "bimnode_" + "2".repeat(64),
                "bimattempt_" + "3".repeat(64),
                BimWorkerTransferContracts.TransferAction.MODEL_SOURCE_READ,
                "bimsource_" + "9".repeat(64),
                "a".repeat(64),
                34_639_036L,
                0L,
                "5".repeat(64),
                Instant.parse("2026-08-07T16:15:00Z"),
                Instant.parse("2026-08-07T16:16:00Z")
            ))
            .withMessageContaining("leaseEpoch")
            .withMessageContaining("positive");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerTransferContracts.RangeRequest(
                "bimsession_" + "7".repeat(64),
                "biminstance_" + "8".repeat(64),
                "bimcred_" + "6".repeat(64),
                "bimnode_" + "2".repeat(64),
                "bimattempt_" + "3".repeat(64),
                4L,
                "not-a-sha256",
                0L,
                1
            ))
            .withMessageContaining("fencingTokenDigest")
            .withMessageContaining("SHA-256");
    }

    @Test
    void rejectsAnExportTicketThatDoesNotExpireAfterIssue() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerTransferContracts.ExportTicket(
                "bimexport_" + "1".repeat(64),
                "biminstance_" + "8".repeat(64),
                "bimnode_" + "2".repeat(64),
                "bimattempt_" + "3".repeat(64),
                BimWorkerTransferContracts.TransferAction.MODEL_SOURCE_READ,
                "bimsource_" + "9".repeat(64),
                "a".repeat(64),
                34_639_036L,
                4L,
                "5".repeat(64),
                Instant.parse("2026-08-07T16:15:00Z"),
                Instant.parse("2026-08-07T16:15:00Z")
            ))
            .withMessageContaining("ticket")
            .withMessageContaining("expire after issue");
    }

    @Test
    void rejectsAMalformedExportCredentialAtExchange() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimWorkerTransferContracts.TicketExchangeRequest(
                "bimexport_0123456789abcdef",
                "biminstance_" + "8".repeat(64),
                "bimcred_" + "6".repeat(64),
                "bimnode_" + "2".repeat(64),
                "bimattempt_" + "3".repeat(64),
                4L,
                "5".repeat(64)
            ))
            .withMessageContaining("ticketCredential")
            .withMessageContaining("256-bit");
    }

    @Test
    void rejectsInvalidTransferSessionBounds() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> transferSession(
                0L,
                BimWorkerTransferContracts.MAX_RANGE_BYTES,
                0L,
                Instant.parse("2026-08-07T16:20:10Z")
            ))
            .withMessageContaining("sourceSizeBytes")
            .withMessageContaining("positive");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> transferSession(
                34_639_036L,
                0,
                0L,
                Instant.parse("2026-08-07T16:20:10Z")
            ))
            .withMessageContaining("maxRangeBytes");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> transferSession(
                34_639_036L,
                BimWorkerTransferContracts.MAX_RANGE_BYTES,
                34_639_037L,
                Instant.parse("2026-08-07T16:20:10Z")
            ))
            .withMessageContaining("nextOffset")
            .withMessageContaining("sourceSizeBytes");
    }

    @Test
    void rejectsATransferSessionThatDoesNotExpireAfterIssue() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> transferSession(
                34_639_036L,
                BimWorkerTransferContracts.MAX_RANGE_BYTES,
                0L,
                Instant.parse("2026-08-07T16:15:10Z")
            ))
            .withMessageContaining("session")
            .withMessageContaining("expire after issue");
    }

    private static BimWorkerTransferContracts.RangeRequest rangeRequest(
        long offset,
        int length
    ) {
        return new BimWorkerTransferContracts.RangeRequest(
            "bimsession_" + "7".repeat(64),
            "biminstance_" + "8".repeat(64),
            "bimcred_" + "6".repeat(64),
            "bimnode_" + "2".repeat(64),
            "bimattempt_" + "3".repeat(64),
            4L,
            "5".repeat(64),
            offset,
            length
        );
    }

    private static BimWorkerTransferContracts.TransferSession transferSession(
        long sourceSizeBytes,
        int maxRangeBytes,
        long nextOffset,
        Instant expiresAt
    ) {
        return new BimWorkerTransferContracts.TransferSession(
            "bimsession_" + "7".repeat(64),
            "biminstance_" + "8".repeat(64),
            "bimnode_" + "2".repeat(64),
            "bimattempt_" + "3".repeat(64),
            "bimsource_" + "9".repeat(64),
            4L,
            "5".repeat(64),
            "a".repeat(64),
            sourceSizeBytes,
            "b".repeat(64),
            maxRangeBytes,
            nextOffset,
            Instant.parse("2026-08-07T16:15:10Z"),
            expiresAt
        );
    }

    private static Set<String> recordFields(Class<?> type) {
        return Arrays.stream(type.getRecordComponents())
            .map(RecordComponent::getName)
            .collect(Collectors.toSet());
    }
}
