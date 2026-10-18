package com.zhuoyu.delivery.visualization.bimlw.transfer.publication;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerPublicationContracts;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class BimWorkerPublicationCleanupServiceTest {

    private static final Instant NOW = Instant.parse("2026-08-08T02:04:00Z");
    private static final String NODE = handle("bimnode_", 'a');
    private static final String ATTEMPT = handle("bimattempt_", 'b');
    private static final String COMMAND = handle("bimcmd_", 'c');
    private static final String BATCH = handle("bimbatch_", 'd');
    private static final String PUBLICATION = handle("bimpublication_", 'e');
    private static final String AUTHORIZATION = handle("bimcleanupauth_", 'f');
    private static final String CREDENTIAL = handle("bimcleanup_", '1');
    private static final String RECEIPT = handle("bimcleanupack_", '2');
    private static final String DIGEST = "3".repeat(64);

    @Test
    void returnsReadyStatusAndIssuesOneExactCleanupCredential() {
        FakeStore store = new FakeStore();
        var service = service(store);
        var request = new BimWorkerPublicationContracts.PublicationStatusRequest(
            metadata('4'),
            binding()
        );

        var status = service.status(COMMAND, request, NODE);
        var authorization = service.authorize(ATTEMPT, request, NODE);

        assertThat(status.state()).isEqualTo(
            BimWorkerPublicationContracts.PublicationState.READY_PUBLISHED
        );
        assertThat(status.publicationHandle()).isEqualTo(PUBLICATION);
        assertThat(status.artifactSetDigest()).isEqualTo(DIGEST);
        assertThat(authorization.cleanupCredential()).isEqualTo(CREDENTIAL);
        assertThat(authorization.toString()).doesNotContain(CREDENTIAL);
        assertThat(store.issue.get().toString()).doesNotContain(CREDENTIAL);
    }

    @Test
    void echoesTheOriginalRequestMetadataForAnAcknowledgement() {
        FakeStore store = new FakeStore();
        var service = service(store);
        var request = acknowledgement('5');

        var response = service.acknowledge(ATTEMPT, request, NODE);

        assertThat(response.metadata()).isEqualTo(request.metadata());
        assertThat(response.authorizationHandle()).isEqualTo(AUTHORIZATION);
        assertThat(response.receiptHandle()).isEqualTo(RECEIPT);
        assertThat(store.ack.get().request()).isSameAs(request);
    }

    @Test
    void mapsUnknownOutcomeToAnExplicitReconciliationProblem() {
        FakeStore store = new FakeStore();
        store.remoteState =
            BimWorkerPublicationCleanupStorePort.RemoteState.OUTCOME_UNKNOWN;
        var response = service(store).status(
            COMMAND,
            new BimWorkerPublicationContracts.PublicationStatusRequest(
                metadata('6'),
                binding()
            ),
            NODE
        );

        assertThat(response.state()).isEqualTo(
            BimWorkerPublicationContracts.PublicationState.OUTCOME_UNKNOWN
        );
        assertThat(response.problem().outcomeUnknown()).isTrue();
        assertThat(response.problem().disposition()).isEqualTo(
            BimWorkerPublicationContracts.PublicationDisposition.RECONCILE
        );
    }

    private static BimWorkerPublicationCleanupService service(FakeStore store) {
        return new BimWorkerPublicationCleanupService(
            store,
            Clock.fixed(NOW, ZoneOffset.UTC),
            Duration.ofMinutes(10),
            () -> RECEIPT
        );
    }

    private static BimWorkerPublicationContracts.CleanupAcknowledgementRequest
        acknowledgement(char requestDigit) {
        return new BimWorkerPublicationContracts.CleanupAcknowledgementRequest(
            metadata(requestDigit),
            binding(),
            AUTHORIZATION,
            CREDENTIAL,
            PUBLICATION,
            BATCH,
            DIGEST,
            BimWorkerPublicationContracts.CleanupResult.DELETED,
            null,
            null,
            "7".repeat(64),
            NOW.minusSeconds(1)
        );
    }

    private static BimWorkerProtocolV1.Metadata metadata(char digit) {
        return new BimWorkerProtocolV1.Metadata(
            BimWorkerProtocolV1.VERSION,
            handle("bimrequest_", digit),
            NOW.minusSeconds(2)
        );
    }

    private static BimWorkerProtocolV1.WorkerBinding binding() {
        return new BimWorkerProtocolV1.WorkerBinding(
            NODE,
            ATTEMPT,
            7L,
            "8".repeat(64)
        );
    }

    private static String handle(String prefix, char digit) {
        return prefix + Character.toString(digit).repeat(64);
    }

    private static final class FakeStore
        implements BimWorkerPublicationCleanupStorePort {

        private final AtomicReference<IssueCommand> issue =
            new AtomicReference<>();
        private final AtomicReference<AcknowledgeCommand> ack =
            new AtomicReference<>();
        private RemoteState remoteState = RemoteState.ACCEPTED;

        @Override
        public PublicationSnapshot status(StatusQuery query) {
            return new PublicationSnapshot(
                binding(),
                remoteState,
                PUBLICATION,
                BATCH,
                DIGEST,
                remoteState == RemoteState.OUTCOME_UNKNOWN
                    ? "PUBLICATION_OUTCOME_UNKNOWN"
                    : "REMOTE_CANDIDATE_ACCEPTED"
            );
        }

        @Override
        public IssuedAuthorization issue(IssueCommand command) {
            issue.set(command);
            return new IssuedAuthorization(
                AUTHORIZATION,
                CREDENTIAL,
                binding(),
                PUBLICATION,
                BATCH,
                DIGEST,
                NOW,
                NOW.plus(Duration.ofMinutes(10))
            );
        }

        @Override
        public Acknowledgement acknowledge(AcknowledgeCommand command) {
            ack.set(command);
            return new Acknowledgement(
                AUTHORIZATION,
                RECEIPT,
                command.request().result()
            );
        }
    }
}
