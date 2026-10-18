package com.zhuoyu.delivery.visualization.bimlw.transfer.publication;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerUploadContracts;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2CandidatePublicationPort;
import com.zhuoyu.delivery.visualization.bimlw.application.publication.BimLwV2PublicationException;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactValidationException;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerArtifactPublicationHandoffPort;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerArtifactStagingPort;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RemoteVerifiedBimArtifactPublicationHandoffAdapterTest {

    @TempDir
    Path tempRoot;

    @Test
    void publishesOneExactAttemptThroughTheExistingReadyChain() {
        Fixture fixture = new Fixture(tempRoot);

        BimWorkerArtifactPublicationHandoffPort.PublicationDecision result =
            fixture.adapter.accept(fixture.candidate);

        assertThat(result.state()).isEqualTo(
            BimWorkerArtifactPublicationHandoffPort.PublicationState.ACCEPTED
        );
        BimLwV2CandidatePublicationPort.Command published =
            fixture.published.get();
        assertThat(published.claim().attemptId())
            .isEqualTo(fixture.candidate.attemptId());
        assertThat(published.claim().jobId())
            .isEqualTo(fixture.candidate.jobId());
        assertThat(published.claim().leaseEpoch())
            .isEqualTo(fixture.candidate.binding().leaseEpoch());
        assertThat(published.claim().fencingToken())
            .isEqualTo(PublicationTestFixtures.FENCING_TOKEN);
        assertThat(published.leaseOwner())
            .isEqualTo(fixture.candidate.authorization().leaseOwner());
        assertThat(fixture.ownershipChecks.get()).isGreaterThan(30);
        assertThat(Files.exists(published.packageRoot())).isFalse();
        assertThat(fixture.store.acceptedCount).isEqualTo(1);
        assertThat(fixture.store.renewCount).isGreaterThan(10);
    }

    @Test
    void commitsTheRemoteDecisionAfterTheFencedPublisherTurnsAttemptTerminal() {
        Fixture fixture = new Fixture(tempRoot);
        fixture.loseAttemptOwnershipAfterPublication = true;

        BimWorkerArtifactPublicationHandoffPort.PublicationDecision result =
            fixture.adapter.accept(fixture.candidate);

        assertThat(result.state()).isEqualTo(
            BimWorkerArtifactPublicationHandoffPort.PublicationState.ACCEPTED
        );
        assertThat(fixture.publicationSideEffects.get()).isEqualTo(1);
        assertThat(fixture.store.acceptedCount).isEqualTo(1);
        assertThat(fixture.store.unknownCount).isZero();
    }

    @Test
    void survivesProcessRestartWithoutReopeningOrRepublishingAcceptedCommand() {
        Fixture fixture = new Fixture(tempRoot);

        fixture.adapter.accept(fixture.candidate);
        int openedAfterFirst = fixture.staging.openCount;
        BimWorkerArtifactPublicationHandoffPort.PublicationDecision replay =
            fixture.restartAdapter().accept(fixture.candidate);

        assertThat(replay.state()).isEqualTo(
            BimWorkerArtifactPublicationHandoffPort.PublicationState
                .ALREADY_ACCEPTED
        );
        assertThat(fixture.publishCount.get()).isEqualTo(1);
        assertThat(fixture.staging.openCount).isEqualTo(openedAfterFirst);
    }

    @Test
    void rejectsTheSameCommandWhenItsLeaseSemanticIdentityDrifts() {
        Fixture fixture = new Fixture(tempRoot);
        fixture.adapter.accept(fixture.candidate);
        var drifted = PublicationTestFixtures.candidate(
            fixture.staging.members(),
            PublicationTestFixtures.authorizedAttempt(8L)
        );

        BimWorkerArtifactPublicationHandoffPort.PublicationDecision result =
            fixture.adapter.accept(drifted);

        assertThat(result.state()).isEqualTo(
            BimWorkerArtifactPublicationHandoffPort.PublicationState.REJECTED
        );
        assertThat(fixture.publishCount.get()).isEqualTo(1);
        assertThat(fixture.staging.openCount).isEqualTo(9);
    }

    @Test
    void retriesAnUnknownOutcomeAcrossLeaseRenewalWithoutClearingStaging()
        throws Exception {
        Fixture fixture = new Fixture(tempRoot);
        fixture.nextPublisherFailure.set(
            BimLwV2PublicationException.outcomeUnknown(
                new IllegalStateException("commit response lost")
            )
        );

        BimWorkerArtifactPublicationHandoffPort.PublicationDecision first =
            fixture.adapter.accept(fixture.candidate);
        long retainedAfterUnknown;
        try (var children = Files.list(tempRoot)) {
            retainedAfterUnknown = children.count();
        }
        var renewed = PublicationTestFixtures.candidate(
            fixture.staging.members(),
            PublicationTestFixtures.authorizedAttempt(
                7L,
                Instant.parse("2026-08-08T02:00:00Z")
            )
        );
        assertThat(renewed.semanticCandidateDigest()).isEqualTo(
            fixture.candidate.semanticCandidateDigest()
        );
        BimWorkerArtifactPublicationHandoffPort.PublicationDecision retry =
            fixture.adapter.accept(renewed);

        assertThat(first.state()).isEqualTo(
            BimWorkerArtifactPublicationHandoffPort.PublicationState
                .OUTCOME_UNKNOWN
        );
        assertThat(retry.state()).isEqualTo(
            BimWorkerArtifactPublicationHandoffPort.PublicationState.ACCEPTED
        );
        assertThat(fixture.publishCount.get()).isEqualTo(2);
        assertThat(fixture.store.unknownCount).isEqualTo(1);
        assertThat(retainedAfterUnknown).isEqualTo(1L);
        try (var children = Files.list(tempRoot)) {
            assertThat(children).hasSize(1);
        }
    }

    @Test
    void recordsAClosedRejectionAndDeletesItsTemporaryPackage()
        throws Exception {
        Fixture fixture = new Fixture(tempRoot);
        fixture.nextPublisherFailure.set(
            BimLwV2PublicationException.finalOwnedFailure(
                new IllegalArgumentException("candidate invalid")
            )
        );

        BimWorkerArtifactPublicationHandoffPort.PublicationDecision result =
            fixture.adapter.accept(fixture.candidate);

        assertThat(result.state()).isEqualTo(
            BimWorkerArtifactPublicationHandoffPort.PublicationState.REJECTED
        );
        assertThat(fixture.store.rejectedCount).isEqualTo(1);
        try (var children = Files.list(tempRoot)) {
            assertThat(children).isEmpty();
        }
    }

    @Test
    void recordsTheStableSemanticFailureCodeForAClosedValidationRejection() {
        Fixture fixture = new Fixture(tempRoot);
        fixture.nextPublisherFailure.set(
            BimLwV2PublicationException.finalOwnedFailure(
                new BimArtifactValidationException(
                    "BIM_LW_COMPONENT_INDEX_INVALID"
                )
            )
        );

        BimWorkerArtifactPublicationHandoffPort.PublicationDecision result =
            fixture.adapter.accept(fixture.candidate);

        assertThat(result.state()).isEqualTo(
            BimWorkerArtifactPublicationHandoffPort.PublicationState.REJECTED
        );
        assertThat(fixture.store.decision.safeReasonCode()).isEqualTo(
            "BIM_LW_COMPONENT_INDEX_INVALID"
        );
    }

    @Test
    void doesNotReopenOrRepublishAClosedRejection() {
        Fixture fixture = new Fixture(tempRoot);
        fixture.nextPublisherFailure.set(
            BimLwV2PublicationException.finalOwnedFailure(
                new IllegalArgumentException("candidate invalid")
            )
        );
        fixture.adapter.accept(fixture.candidate);
        int openedAfterRejection = fixture.staging.openCount;

        BimWorkerArtifactPublicationHandoffPort.PublicationDecision replay =
            fixture.restartAdapter().accept(fixture.candidate);

        assertThat(replay.state()).isEqualTo(
            BimWorkerArtifactPublicationHandoffPort.PublicationState.REJECTED
        );
        assertThat(fixture.publishCount.get()).isEqualTo(1);
        assertThat(fixture.staging.openCount).isEqualTo(openedAfterRejection);
    }

    @Test
    void closesTheCommandWhenLeaseOwnershipDriftsDuringMaterialization()
        throws Exception {
        Fixture fixture = new Fixture(tempRoot);
        fixture.failOwnershipAt = 5;

        BimWorkerArtifactPublicationHandoffPort.PublicationDecision result =
            fixture.adapter.accept(fixture.candidate);

        assertThat(result.state()).isEqualTo(
            BimWorkerArtifactPublicationHandoffPort.PublicationState.REJECTED
        );
        assertThat(fixture.publishCount.get()).isZero();
        assertThat(fixture.store.rejectedCount).isEqualTo(1);
        try (var children = Files.list(tempRoot)) {
            assertThat(children).isEmpty();
        }
    }

    @Test
    void concurrentRetryObservesInProgressWithoutPublishingTwice()
        throws Exception {
        Fixture fixture = new Fixture(tempRoot);
        fixture.publisherEntered = new CountDownLatch(1);
        fixture.releasePublisher = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() ->
                fixture.adapter.accept(fixture.candidate)
            );
            assertThat(fixture.publisherEntered.await(5, TimeUnit.SECONDS))
                .isTrue();

            BimWorkerArtifactPublicationHandoffPort.PublicationDecision retry =
                fixture.adapter.accept(fixture.candidate);
            fixture.releasePublisher.countDown();

            assertThat(retry.state()).isEqualTo(
                BimWorkerArtifactPublicationHandoffPort.PublicationState
                    .OUTCOME_UNKNOWN
            );
            assertThat(first.get(5, TimeUnit.SECONDS).state()).isEqualTo(
                BimWorkerArtifactPublicationHandoffPort.PublicationState.ACCEPTED
            );
            assertThat(fixture.publishCount.get()).isEqualTo(1);
            assertThat(fixture.staging.openCount).isEqualTo(9);
        }
    }

    @Test
    void expiredBlockedPublisherCannotPublishOrDeleteTheNewReservationPackage()
        throws Exception {
        Fixture fixture = new Fixture(tempRoot);
        fixture.publisherEntered = new CountDownLatch(1);
        fixture.releasePublisher = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var stale = executor.submit(() ->
                fixture.adapter.accept(fixture.candidate)
            );
            assertThat(fixture.publisherEntered.await(5, TimeUnit.SECONDS))
                .isTrue();

            fixture.store.expireActiveReservation();
            var current = fixture.restartAdapter().accept(fixture.candidate);
            fixture.releasePublisher.countDown();

            assertThat(current.state()).isEqualTo(
                BimWorkerArtifactPublicationHandoffPort.PublicationState.ACCEPTED
            );
            assertThat(stale.get(5, TimeUnit.SECONDS).state()).isEqualTo(
                BimWorkerArtifactPublicationHandoffPort.PublicationState
                    .OUTCOME_UNKNOWN
            );
            assertThat(fixture.publicationSideEffects.get()).isEqualTo(1);
            assertThat(fixture.store.acceptedCount).isEqualTo(1);
            try (var children = Files.list(tempRoot)) {
                assertThat(children).hasSize(1);
            }
        }
    }

    private static final class Fixture {

        private final FakeStaging staging = new FakeStaging();
        private final FakeDecisionStore store = new FakeDecisionStore();
        private final AtomicReference<BimLwV2CandidatePublicationPort.Command>
            published = new AtomicReference<>();
        private final AtomicInteger ownershipChecks = new AtomicInteger();
        private final AtomicInteger publishCount = new AtomicInteger();
        private final AtomicInteger publicationSideEffects =
            new AtomicInteger();
        private final AtomicReference<RuntimeException> nextPublisherFailure =
            new AtomicReference<>();
        private int failOwnershipAt = Integer.MAX_VALUE;
        private CountDownLatch publisherEntered = new CountDownLatch(0);
        private CountDownLatch releasePublisher = new CountDownLatch(0);
        private boolean loseAttemptOwnershipAfterPublication;
        private final BimWorkerArtifactPublicationHandoffPort.Candidate candidate;
        private final RemoteVerifiedBimArtifactPublicationHandoffAdapter adapter;
        private final Path root;

        private Fixture(Path root) {
            this.root = root;
            candidate = PublicationTestFixtures.candidate(staging.members());
            adapter = restartAdapter();
        }

        private RemoteVerifiedBimArtifactPublicationHandoffAdapter
        restartAdapter() {
            var materializer = new RemoteVerifiedBimArtifactMaterializer(
                root,
                staging
            );
            return new RemoteVerifiedBimArtifactPublicationHandoffAdapter(
                store,
                materializer,
                ignored -> () -> {
                    int current = ownershipChecks.incrementAndGet();
                    if (current == failOwnershipAt) {
                        throw BimLwV2PublicationException.ownershipLost(
                            new IllegalStateException("lease drift")
                        );
                    }
                },
                (packageRoot, ignored, ownershipProbe) -> snapshot ->
                    new BimArtifactSemanticValidator.FragmentsProbeResult(
                        java.util.Set.of(),
                        1L,
                        new BimArtifactSemanticValidator.Bounds(
                            new BimArtifactSemanticValidator.Vector3(0, 0, 0),
                            new BimArtifactSemanticValidator.Vector3(1, 1, 1)
                        ),
                        snapshot.checksum(),
                        snapshot.sizeBytes(),
                        Map.of()
                ),
                command -> {
                    int invocation = publishCount.incrementAndGet();
                    command.ownershipProbe().assertOwned();
                    if (invocation == 1) {
                        publisherEntered.countDown();
                        try {
                            if (!releasePublisher.await(5, TimeUnit.SECONDS)) {
                                throw new IllegalStateException(
                                    "publisher test gate timed out"
                                );
                            }
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException(interrupted);
                        }
                    }
                    command.ownershipProbe().assertOwned();
                    publicationSideEffects.incrementAndGet();
                    published.set(command);
                    RuntimeException failure = nextPublisherFailure.getAndSet(null);
                    if (failure != null) throw failure;
                    if (loseAttemptOwnershipAfterPublication) {
                        failOwnershipAt = ownershipChecks.get() + 1;
                    }
                },
                Clock.fixed(
                    Instant.parse("2026-08-08T00:00:05Z"),
                    ZoneOffset.UTC
                ),
                PublicationTestFixtures.handle("bimpublisher_", 'e'),
                Duration.ofMinutes(2)
            );
        }
    }

    private static final class FakeDecisionStore
        implements BimWorkerPublicationDecisionStorePort {

        private int acceptedCount;
        private int unknownCount;
        private int rejectedCount;
        private int renewCount;
        private boolean reservationActive;
        private String activeReservationHandle;
        private int reservationSequence;
        private Decision decision;

        @Override
        public synchronized Reservation reserve(ReserveCommand command) {
            if (decision != null
                && !decision.semanticCandidateDigest().equals(
                    command.semanticCandidateDigest()
                )) {
                return new Reservation(
                    command.commandHandle(),
                    command.batchHandle(),
                    decision.semanticCandidateDigest(),
                    ReservationState.CONFLICT,
                    null
                );
            }
            if (decision != null
                && decision.state() == DecisionState.ACCEPTED) {
                return new Reservation(
                    command.commandHandle(),
                    command.batchHandle(),
                    command.semanticCandidateDigest(),
                    ReservationState.ACCEPTED,
                    null
                );
            }
            if (decision != null
                && decision.state() == DecisionState.REJECTED) {
                return new Reservation(
                    command.commandHandle(),
                    command.batchHandle(),
                    command.semanticCandidateDigest(),
                    ReservationState.REJECTED,
                    null
                );
            }
            if (reservationActive) {
                return new Reservation(
                    command.commandHandle(),
                    command.batchHandle(),
                    command.semanticCandidateDigest(),
                    ReservationState.IN_PROGRESS,
                    null
                );
            }
            reservationActive = true;
            activeReservationHandle = PublicationTestFixtures.handle(
                "bimpubreservation_",
                "0123456789abcdef".charAt(reservationSequence++ % 16)
            );
            return new Reservation(
                command.commandHandle(),
                command.batchHandle(),
                command.semanticCandidateDigest(),
                ReservationState.ACQUIRED,
                activeReservationHandle
            );
        }

        @Override
        public Optional<Decision> resolve(ResolveQuery query) {
            return Optional.ofNullable(decision);
        }

        @Override
        public synchronized ReservationLease renew(LeaseRenewal command) {
            if (!reservationActive
                || !Objects.equals(
                    activeReservationHandle,
                    command.reservationHandle()
                )) {
                throw new IllegalStateException("reservation is stale");
            }
            renewCount++;
            return new ReservationLease(
                command.commandHandle(),
                command.batchHandle(),
                command.semanticCandidateDigest(),
                command.publisherHandle(),
                command.reservationHandle(),
                command.reservationExpiresAt()
            );
        }

        private synchronized void expireActiveReservation() {
            reservationActive = false;
            activeReservationHandle = null;
        }

        @Override
        public synchronized Decision accepted(Transition command) {
            acceptedCount++;
            reservationActive = false;
            decision = new Decision(
                command.commandHandle(),
                command.batchHandle(),
                command.semanticCandidateDigest(),
                DecisionState.ACCEPTED,
                command.safeReasonCode(),
                command.decidedAt()
            );
            return decision;
        }

        @Override public synchronized Decision rejected(Transition command) {
            rejectedCount++;
            reservationActive = false;
            decision = new Decision(
                command.commandHandle(),
                command.batchHandle(),
                command.semanticCandidateDigest(),
                DecisionState.REJECTED,
                command.safeReasonCode(),
                command.decidedAt()
            );
            return decision;
        }

        @Override public synchronized Decision outcomeUnknown(Transition command) {
            unknownCount++;
            reservationActive = false;
            decision = new Decision(
                command.commandHandle(),
                command.batchHandle(),
                command.semanticCandidateDigest(),
                DecisionState.OUTCOME_UNKNOWN,
                command.safeReasonCode(),
                command.decidedAt()
            );
            return decision;
        }
    }

    private static final class FakeStaging
        implements BimWorkerArtifactStagingPort {

        private final Map<BimWorkerUploadContracts.UploadSlot, byte[]> contents =
            new EnumMap<>(BimWorkerUploadContracts.UploadSlot.class);
        private int openCount;

        private FakeStaging() {
            for (BimWorkerUploadContracts.UploadSlot slot
                : BimWorkerUploadContracts.UploadSlot.values()) {
                contents.put(
                    slot,
                    ("verified-" + slot.name()).getBytes(StandardCharsets.UTF_8)
                );
            }
        }

        private List<VerifiedMember> members() {
            return contents.entrySet().stream().map(entry ->
                new VerifiedMember(
                    entry.getKey(),
                    PublicationTestFixtures.handle(
                        "bimuploadobject_",
                        (char) ('1' + entry.getKey().ordinal())
                    ),
                    entry.getValue().length,
                    sha256(entry.getValue()),
                    entry.getKey().mimeType()
                )
            ).toList();
        }

        @Override
        public VerifiedMemberContent openVerified(OpenVerifiedMember command) {
            openCount++;
            byte[] bytes = contents.get(command.member().slot());
            return new VerifiedMemberContent(
                command.batchHandle(),
                command.member().slot(),
                command.member().objectHandle(),
                bytes.length,
                sha256(bytes),
                command.member().mimeType(),
                new ByteArrayInputStream(bytes)
            );
        }

        @Override public void create(CreateBatch command) { }
        @Override public void append(WritePart command, InputStream content) { }
        @Override public void complete(CompleteObject command) { }
        @Override public VerifiedBatch verify(VerifyBatch command) {
            throw new UnsupportedOperationException();
        }
        @Override public void abort(AbortBatch command) { }

        private static String sha256(byte[] bytes) {
            try {
                return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(bytes)
                );
            } catch (Exception impossible) {
                throw new IllegalStateException(impossible);
            }
        }
    }
}
