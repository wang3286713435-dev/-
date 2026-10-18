package com.zhuoyu.delivery.visualization.bimlw.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantClaim;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerAttemptContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerTransferContracts;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class BimWorkerSourceTransferServiceTest {

    private static final Instant NOW = Instant.parse("2026-08-08T00:00:00Z");

    @Test
    void exchangesOneTimeTicketAndStreamsTheExactSourceInOrder()
        throws Exception {
        byte[] source = "ISO-10303-21;\nEND-ISO-10303-21;".getBytes();
        Fixture fixture = fixture(source, 2);
        BimWorkerTransferContracts.ExportTicket ticket =
            fixture.service().issueTicket(
                fixture.nextMetadata(),
                binding(),
                credential("bimcred_", '1'),
                binding().nodeId()
            );
        BimWorkerTransferContracts.TransferSession session =
            fixture.service().exchange(
                exchange(ticket),
                binding().nodeId()
            );

        byte[] received;
        try (BimWorkerSourceTransferService.TransferRange range =
                fixture.service().openRange(
                    range(session, 0L, source.length),
                    binding().nodeId()
                )) {
            received = range.inputStream().readAllBytes();
            assertThat(range.offset()).isZero();
            assertThat(range.length()).isEqualTo(source.length);
            assertThat(range.totalSizeBytes()).isEqualTo(source.length);
        }

        assertThat(received).isEqualTo(source);
        assertThat(fixture.authority().authorizationCount()).isEqualTo(3);
        assertThat(fixture.exactSource().lastClaim()).isEqualTo(
            new ExactSourceGrantClaim(41L, 43L, 7L, "9".repeat(64))
        );
        assertThat(session.toString()).doesNotContain(
            "bucket",
            "objectKey",
            credential("bimsession_", '4')
        );
    }

    @Test
    void ticketIsOneTimeAndCannotBeReplayed() {
        Fixture fixture = fixture(new byte[] {1, 2, 3}, 2);
        BimWorkerTransferContracts.ExportTicket ticket =
            fixture.service().issueTicket(
                fixture.nextMetadata(),
                binding(),
                credential("bimcred_", '1'),
                binding().nodeId()
            );
        BimWorkerTransferContracts.TicketExchangeRequest request =
            exchange(ticket);

        fixture.service().exchange(request, binding().nodeId());

        assertThatThrownBy(() -> fixture.service().exchange(
            request,
            binding().nodeId()
        )).isInstanceOf(BimWorkerTransferException.class)
            .hasMessageContaining("already used");
    }

    @Test
    void rejectsAStaleWorkerRequestBeforeIssuingATicket() {
        Fixture fixture = fixture(new byte[] {1, 2, 3}, 2);

        assertThatThrownBy(() -> fixture.service().issueTicket(
            metadata('c', NOW.minus(Duration.ofMinutes(3))),
            binding(),
            credential("bimcred_", '1'),
            binding().nodeId()
        )).isInstanceOf(BimWorkerTransferException.class)
            .extracting(error -> ((BimWorkerTransferException) error).code())
            .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                .BimWorkerErrorCode.CLOCK_SKEW_TOO_LARGE);

        assertThat(fixture.authority().authorizationCount()).isZero();
    }

    @Test
    void rejectsAWorkerRequestTooFarInTheFuture() {
        Fixture fixture = fixture(new byte[] {1, 2, 3}, 2);

        assertThatThrownBy(() -> fixture.service().issueTicket(
            metadata('d', NOW.plus(Duration.ofMinutes(3))),
            binding(),
            credential("bimcred_", '1'),
            binding().nodeId()
        )).isInstanceOf(BimWorkerTransferException.class)
            .extracting(error -> ((BimWorkerTransferException) error).code())
            .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                .BimWorkerErrorCode.CLOCK_SKEW_TOO_LARGE);

        assertThat(fixture.authority().authorizationCount()).isZero();
    }

    @Test
    void rejectsARepeatedRequestIdentityBeforeIssuingASecondTicket() {
        Fixture fixture = fixture(new byte[] {1, 2, 3}, 2);
        BimWorkerProtocolV1.Metadata request = metadata('e');
        fixture.service().issueTicket(
            request,
            binding(),
            credential("bimcred_", '1'),
            binding().nodeId()
        );

        assertThatThrownBy(() -> fixture.service().issueTicket(
            request,
            binding(),
            credential("bimcred_", '1'),
            binding().nodeId()
        )).isInstanceOf(BimWorkerTransferException.class)
            .extracting(error -> ((BimWorkerTransferException) error).code())
            .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                .BimWorkerErrorCode.REQUEST_REPLAYED);

        assertThat(fixture.authority().authorizationCount()).isEqualTo(1);
    }

    @Test
    void sharedReplayAuthorityRejectsTheSameRequestAcrossInstances() {
        FakeAttemptAuthority authority = new FakeAttemptAuthority(3);
        FakeExactSourcePort exactSource = new FakeExactSourcePort(
            new byte[] {1, 2, 3},
            false,
            false,
            false
        );
        FakeReplayGuard sharedReplay = new FakeReplayGuard();
        BimWorkerSourceTransferService first = service(
            authority,
            exactSource,
            sharedReplay,
            new DeterministicTokens()
        );
        BimWorkerSourceTransferService second = service(
            authority,
            exactSource,
            sharedReplay,
            prefix -> prefix + "f".repeat(64)
        );
        BimWorkerProtocolV1.Metadata request = metadata('f');
        first.issueTicket(
            request,
            binding(),
            credential("bimcred_", '1'),
            binding().nodeId()
        );

        assertThatThrownBy(() -> second.issueTicket(
            request,
            binding(),
            credential("bimcred_", '1'),
            binding().nodeId()
        )).isInstanceOf(BimWorkerTransferException.class)
            .extracting(error -> ((BimWorkerTransferException) error).code())
            .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                .BimWorkerErrorCode.REQUEST_REPLAYED);

        assertThat(authority.authorizationCount()).isEqualTo(1);
    }

    @Test
    void aTicketCannotBeExchangedByAnotherServiceInstance() {
        Fixture fixture = fixture(new byte[] {1, 2, 3}, 2);
        BimWorkerTransferContracts.ExportTicket ticket =
            fixture.service().issueTicket(
                metadata(),
                binding(),
                credential("bimcred_", '1'),
                binding().nodeId()
            );
        BimWorkerTransferContracts.TicketExchangeRequest wrongInstance =
            new BimWorkerTransferContracts.TicketExchangeRequest(
                ticket.ticketCredential(),
                credential("biminstance_", 'f'),
                credential("bimcred_", '1'),
                ticket.nodeId(),
                ticket.attemptHandle(),
                ticket.leaseEpoch(),
                ticket.fencingTokenDigest()
            );

        assertThatThrownBy(() -> fixture.service().exchange(
            wrongInstance,
            binding().nodeId()
        )).isInstanceOf(BimWorkerTransferException.class)
            .extracting(error -> ((BimWorkerTransferException) error).code())
            .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                .BimWorkerErrorCode.TRANSFER_SESSION_INSTANCE_MISMATCH);
    }

    @Test
    void anOutOfOrderOrPartialRangeInvalidatesTheWholeSession()
        throws Exception {
        byte[] source = new byte[] {1, 2, 3, 4};
        Fixture fixture = fixture(source, 2);
        BimWorkerTransferContracts.TransferSession session =
            openSession(fixture);

        assertThatThrownBy(() -> fixture.service().openRange(
            range(session, 1L, 2),
            binding().nodeId()
        )).isInstanceOf(BimWorkerTransferException.class)
            .hasMessageContaining("sequential");

        BimWorkerTransferContracts.TransferSession replacement =
            openSession(fixture);
        try (BimWorkerSourceTransferService.TransferRange partial =
                fixture.service().openRange(
                    range(replacement, 0L, 2),
                    binding().nodeId()
                )) {
            assertThat(partial.inputStream().read()).isEqualTo(1);
        }

        assertThatThrownBy(() -> fixture.service().openRange(
            range(replacement, 0L, 2),
            binding().nodeId()
        )).isInstanceOf(BimWorkerTransferException.class)
            .hasMessageContaining("invalid");
    }

    @Test
    void backpressureIsGlobalAndEveryRangeRechecksAttemptOwnership()
        throws Exception {
        byte[] source = new byte[] {1, 2, 3, 4};
        Fixture fixture = fixture(source, 1);
        BimWorkerTransferContracts.TransferSession first = openSession(fixture);
        BimWorkerTransferContracts.TransferSession second = openSession(fixture);
        BimWorkerSourceTransferService.TransferRange active =
            fixture.service().openRange(
                range(first, 0L, 2),
                binding().nodeId()
            );

        assertThatThrownBy(() -> fixture.service().openRange(
            range(second, 0L, 2),
            binding().nodeId()
        )).isInstanceOf(BimWorkerTransferException.class)
            .hasMessageContaining("busy");

        active.inputStream().readAllBytes();
        active.close();
        fixture.authority().deny();

        assertThatThrownBy(() -> fixture.service().openRange(
            range(second, 0L, 2),
            binding().nodeId()
        )).isInstanceOf(BimWorkerTransferException.class)
            .hasMessageContaining("ownership");
    }

    @Test
    void aRangeCloseFailureInvalidatesTheSession() throws Exception {
        byte[] source = new byte[] {1, 2, 3, 4};
        Fixture fixture = fixtureWithRangeCloseFailure(source, 1);
        BimWorkerTransferContracts.TransferSession session =
            openSession(fixture);
        BimWorkerSourceTransferService.TransferRange range =
            fixture.service().openRange(
                range(session, 0L, 2),
                binding().nodeId()
            );
        assertThat(range.inputStream().readAllBytes()).containsExactly(1, 2);

        assertThatThrownBy(range::close)
            .isInstanceOf(IOException.class)
            .hasMessageContaining("close failed");

        assertThatThrownBy(() -> fixture.service().openRange(
            range(session, 2L, 2),
            binding().nodeId()
        )).isInstanceOf(BimWorkerTransferException.class)
            .hasMessageContaining("invalid");
    }

    @Test
    void aRejectedExactSourceDescriptionReleasesTheGrant() {
        byte[] source = new byte[] {1, 2, 3, 4};
        Fixture fixture = fixtureWithMismatchedDescription(source, 1);
        BimWorkerTransferContracts.ExportTicket ticket =
            fixture.service().issueTicket(
                metadata(),
                binding(),
                credential("bimcred_", '1'),
                binding().nodeId()
            );

        assertThatThrownBy(() -> fixture.service().exchange(
            exchange(ticket),
            binding().nodeId()
        )).isInstanceOf(BimWorkerTransferException.class)
            .hasMessageContaining("ownership");

        assertThat(fixture.exactSource().closeCount()).isEqualTo(1);
    }

    @Test
    void mismatchedRangeMetadataClosesTheStreamAndReleasesThePermit()
        throws Exception {
        Fixture fixture = fixtureWithMismatchedRangeDescription(
            new byte[] {1, 2, 3, 4},
            1
        );
        BimWorkerTransferContracts.TransferSession rejected =
            openSession(fixture);

        assertThatThrownBy(() -> fixture.service().openRange(
            range(rejected, 0L, 2),
            binding().nodeId()
        )).isInstanceOf(BimWorkerTransferException.class)
            .extracting(error -> ((BimWorkerTransferException) error).code())
            .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                .BimWorkerErrorCode.SOURCE_BINDING_CHANGED);
        assertThat(fixture.exactSource().rangeCloseCount()).isEqualTo(1);

        BimWorkerTransferContracts.TransferSession replacement =
            openSession(fixture);
        try (BimWorkerSourceTransferService.TransferRange range =
                fixture.service().openRange(
                    range(replacement, 0L, 2),
                    binding().nodeId()
                )) {
            assertThat(range.inputStream().readAllBytes())
                .containsExactly(1, 2);
        }
        assertThat(fixture.exactSource().rangeCloseCount()).isEqualTo(2);
    }

    @Test
    void aRangeSentToTheWrongIssuerInstanceInvalidatesTheSession() {
        Fixture fixture = fixture(new byte[] {1, 2, 3, 4}, 1);
        BimWorkerTransferContracts.TransferSession session =
            openSession(fixture);
        BimWorkerTransferContracts.RangeRequest wrongInstance =
            new BimWorkerTransferContracts.RangeRequest(
                session.sessionCredential(),
                credential("biminstance_", 'f'),
                credential("bimcred_", '1'),
                session.nodeId(),
                session.attemptHandle(),
                session.leaseEpoch(),
                session.fencingTokenDigest(),
                0L,
                2
            );

        assertThatThrownBy(() -> fixture.service().openRange(
            wrongInstance,
            binding().nodeId()
        )).isInstanceOf(BimWorkerTransferException.class)
            .extracting(error -> ((BimWorkerTransferException) error).code())
            .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                .BimWorkerErrorCode.TRANSFER_SESSION_INSTANCE_MISMATCH);

        assertThatThrownBy(() -> fixture.service().openRange(
            range(session, 0L, 2),
            binding().nodeId()
        )).isInstanceOf(BimWorkerTransferException.class)
            .hasMessageContaining("invalid");
    }

    @Test
    void aSessionCannotDriftToAnotherServiceInstance() {
        byte[] source = new byte[] {1, 2, 3, 4};
        Fixture fixture = fixture(source, 1);
        BimWorkerTransferContracts.TransferSession session =
            openSession(fixture);
        BimWorkerSourceTransferService otherInstance =
            new BimWorkerSourceTransferService(
                fixture.authority(),
                fixture.exactSource(),
                fixture.replayGuard(),
                Clock.fixed(NOW, ZoneOffset.UTC),
                new BimWorkerSourceTransferService.Limits(
                    Duration.ofMinutes(1),
                    Duration.ofMinutes(5),
                    Duration.ofMinutes(2),
                    16,
                    16,
                    1
                ),
                prefix -> prefix + "f".repeat(64)
            );

        assertThatThrownBy(() -> otherInstance.openRange(
            range(session, 0L, 2),
            binding().nodeId()
        )).isInstanceOf(BimWorkerTransferException.class)
            .extracting(error -> ((BimWorkerTransferException) error).code())
            .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                .BimWorkerErrorCode.TRANSFER_SESSION_INSTANCE_MISMATCH);
    }

    @Test
    void closingTheExposedInputStreamReleasesTheGlobalRangeSlot()
        throws Exception {
        Fixture fixture = fixture(new byte[] {1, 2, 3, 4}, 1);
        BimWorkerTransferContracts.TransferSession first = openSession(fixture);
        BimWorkerTransferContracts.TransferSession second = openSession(fixture);
        BimWorkerSourceTransferService.TransferRange range =
            fixture.service().openRange(
                range(first, 0L, 2),
                binding().nodeId()
            );

        assertThat(range.inputStream().readAllBytes()).containsExactly(1, 2);
        range.inputStream().close();

        try (BimWorkerSourceTransferService.TransferRange replacement =
                fixture.service().openRange(
                    range(second, 0L, 2),
                    binding().nodeId()
                )) {
            assertThat(replacement.inputStream().readAllBytes())
                .containsExactly(1, 2);
        }
    }

    @Test
    void reapingAnExpiredAbandonedRangeReleasesItsPermit() throws Exception {
        MutableClock clock = new MutableClock(NOW);
        Fixture fixture = fixture(
            new byte[] {1, 2, 3, 4},
            1,
            clock,
            Duration.ofSeconds(1)
        );
        BimWorkerTransferContracts.TransferSession abandoned =
            openSession(fixture);
        BimWorkerSourceTransferService.TransferRange abandonedRange =
            fixture.service().openRange(
                range(abandoned, 0L, 2),
                binding().nodeId()
            );

        clock.advance(Duration.ofSeconds(2));
        fixture.service().reapExpiredTransfers();

        BimWorkerTransferContracts.TransferSession replacement =
            openSession(fixture);
        try (BimWorkerSourceTransferService.TransferRange range =
                fixture.service().openRange(
                    range(replacement, 0L, 2),
                    binding().nodeId()
                )) {
            assertThat(range.inputStream().readAllBytes())
                .containsExactly(1, 2);
        }
        abandonedRange.close();
    }

    private static BimWorkerTransferContracts.TransferSession openSession(
        Fixture fixture
    ) {
        BimWorkerTransferContracts.ExportTicket ticket =
            fixture.service().issueTicket(
                fixture.nextMetadata(),
                binding(),
                credential("bimcred_", '1'),
                binding().nodeId()
            );
        return fixture.service().exchange(
            exchange(ticket),
            binding().nodeId()
        );
    }

    private static Fixture fixture(byte[] source, int concurrentRanges) {
        FakeAttemptAuthority authority = new FakeAttemptAuthority(source.length);
        FakeExactSourcePort exactSource = new FakeExactSourcePort(
            source,
            false,
            false,
            false
        );
        return fixture(authority, exactSource, concurrentRanges);
    }

    private static Fixture fixtureWithRangeCloseFailure(
        byte[] source,
        int concurrentRanges
    ) {
        FakeAttemptAuthority authority = new FakeAttemptAuthority(source.length);
        FakeExactSourcePort exactSource = new FakeExactSourcePort(
            source,
            true,
            false,
            false
        );
        return fixture(authority, exactSource, concurrentRanges);
    }

    private static Fixture fixtureWithMismatchedDescription(
        byte[] source,
        int concurrentRanges
    ) {
        FakeAttemptAuthority authority = new FakeAttemptAuthority(source.length);
        FakeExactSourcePort exactSource = new FakeExactSourcePort(
            source,
            false,
            true,
            false
        );
        return fixture(authority, exactSource, concurrentRanges);
    }

    private static Fixture fixtureWithMismatchedRangeDescription(
        byte[] source,
        int concurrentRanges
    ) {
        FakeAttemptAuthority authority = new FakeAttemptAuthority(source.length);
        FakeExactSourcePort exactSource = new FakeExactSourcePort(
            source,
            false,
            false,
            true
        );
        return fixture(authority, exactSource, concurrentRanges);
    }

    private static Fixture fixture(
        FakeAttemptAuthority authority,
        FakeExactSourcePort exactSource,
        int concurrentRanges
    ) {
        return fixture(
            authority,
            exactSource,
            concurrentRanges,
            Clock.fixed(NOW, ZoneOffset.UTC),
            Duration.ofMinutes(5)
        );
    }

    private static Fixture fixture(
        byte[] source,
        int concurrentRanges,
        Clock clock,
        Duration sessionTimeToLive
    ) {
        return fixture(
            new FakeAttemptAuthority(source.length),
            new FakeExactSourcePort(source, false, false, false),
            concurrentRanges,
            clock,
            sessionTimeToLive
        );
    }

    private static Fixture fixture(
        FakeAttemptAuthority authority,
        FakeExactSourcePort exactSource,
        int concurrentRanges,
        Clock clock,
        Duration sessionTimeToLive
    ) {
        FakeReplayGuard replayGuard = new FakeReplayGuard();
        BimWorkerSourceTransferService service =
            new BimWorkerSourceTransferService(
                authority,
                exactSource,
                replayGuard,
                clock,
                new BimWorkerSourceTransferService.Limits(
                    Duration.ofMinutes(1),
                    sessionTimeToLive,
                    Duration.ofMinutes(2),
                    16,
                    16,
                    concurrentRanges
                ),
                new DeterministicTokens()
            );
        return new Fixture(
            service,
            authority,
            exactSource,
            replayGuard,
            new AtomicInteger(11)
        );
    }

    private static BimWorkerSourceTransferService service(
        FakeAttemptAuthority authority,
        FakeExactSourcePort exactSource,
        FakeReplayGuard replayGuard,
        BimWorkerSourceTransferService.TokenIssuer tokenIssuer
    ) {
        return new BimWorkerSourceTransferService(
            authority,
            exactSource,
            replayGuard,
            Clock.fixed(NOW, ZoneOffset.UTC),
            new BimWorkerSourceTransferService.Limits(
                Duration.ofMinutes(1),
                Duration.ofMinutes(5),
                Duration.ofMinutes(2),
                16,
                16,
                2
            ),
            tokenIssuer
        );
    }

    private static BimWorkerTransferContracts.TicketExchangeRequest exchange(
        BimWorkerTransferContracts.ExportTicket ticket
    ) {
        return new BimWorkerTransferContracts.TicketExchangeRequest(
            ticket.ticketCredential(),
            ticket.issuerInstanceHandle(),
            credential("bimcred_", '1'),
            ticket.nodeId(),
            ticket.attemptHandle(),
            ticket.leaseEpoch(),
            ticket.fencingTokenDigest()
        );
    }

    private static BimWorkerTransferContracts.RangeRequest range(
        BimWorkerTransferContracts.TransferSession session,
        long offset,
        int length
    ) {
        return new BimWorkerTransferContracts.RangeRequest(
            session.sessionCredential(),
            session.issuerInstanceHandle(),
            credential("bimcred_", '1'),
            session.nodeId(),
            session.attemptHandle(),
            session.leaseEpoch(),
            session.fencingTokenDigest(),
            offset,
            length
        );
    }

    private static BimWorkerProtocolV1.Metadata metadata() {
        return metadata('a');
    }

    private static BimWorkerProtocolV1.Metadata metadata(char requestFill) {
        return metadata(requestFill, NOW);
    }

    private static BimWorkerProtocolV1.Metadata metadata(
        char requestFill,
        Instant sentAt
    ) {
        return new BimWorkerProtocolV1.Metadata(
            BimWorkerProtocolV1.VERSION,
            credential("bimrequest_", requestFill),
            sentAt
        );
    }

    private static BimWorkerProtocolV1.WorkerBinding binding() {
        return new BimWorkerProtocolV1.WorkerBinding(
            credential("bimnode_", 'b'),
            credential("bimattempt_", 'e'),
            7L,
            sha256("9".repeat(64))
        );
    }

    private static String credential(String prefix, char fill) {
        return prefix + String.valueOf(fill).repeat(64);
    }

    private static String sha256(String value) {
        try {
            return java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(
                    value.getBytes(java.nio.charset.StandardCharsets.UTF_8)
                )
            );
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private record Fixture(
        BimWorkerSourceTransferService service,
        FakeAttemptAuthority authority,
        FakeExactSourcePort exactSource,
        FakeReplayGuard replayGuard,
        AtomicInteger requestSequence
    ) {
        private BimWorkerProtocolV1.Metadata nextMetadata() {
            int value = requestSequence.getAndIncrement();
            return metadata(Character.forDigit(value, 16));
        }
    }

    private static final class FakeReplayGuard
        implements BimWorkerRequestReplayPort {

        private final Set<String> consumed = ConcurrentHashMap.newKeySet();

        @Override
        public boolean consume(Request request) {
            return consumed.add(
                request.operation()
                    + ":"
                    + request.nodeId()
                    + ":"
                    + request.requestId()
            );
        }
    }

    private static final class FakeAttemptAuthority
        implements BimWorkerAttemptAccessPort {

        private final long sourceSize;
        private final AtomicInteger authorizations = new AtomicInteger();
        private boolean denied;

        private FakeAttemptAuthority(long sourceSize) {
            this.sourceSize = sourceSize;
        }

        @Override
        public AuthorizedAttempt authorize(AuthorizationRequest request) {
            authorizations.incrementAndGet();
            if (denied) {
                throw new BimWorkerTransferException(
                    com.zhuoyu.delivery.shared.contract.bimlw.worker
                        .BimWorkerErrorCode.ATTEMPT_NOT_RUNNING,
                    "attempt ownership is no longer valid"
                );
            }
            return new AuthorizedAttempt(
                41L,
                43L,
                503L,
                "9".repeat(64),
                "remote-worker-node-b",
                binding(),
                new BimWorkerAttemptContracts.SourceDescriptor(
                    credential("bimsource_", '2'),
                    credential("bimproject_", '3'),
                    credential("bimmodel_", '4'),
                    credential("bimfile_", '5'),
                    credential("bimrevision_", '6'),
                    "7".repeat(64),
                    BimWorkerAttemptContracts.SourceFormat.IFC,
                    sourceSize,
                    "8".repeat(64),
                    "application/ifc"
                ),
                NOW.plus(Duration.ofMinutes(10))
            );
        }

        private int authorizationCount() {
            return authorizations.get();
        }

        private void deny() {
            denied = true;
        }
    }

    private static final class FakeExactSourcePort
        implements BimWorkerExactSourcePort {

        private final byte[] bytes;
        private final boolean failRangeClose;
        private final boolean mismatchDescription;
        private final AtomicBoolean mismatchNextRange;
        private final AtomicInteger closeCount = new AtomicInteger();
        private final AtomicInteger rangeCloseCount = new AtomicInteger();
        private ExactSourceGrantClaim lastClaim;

        private FakeExactSourcePort(
            byte[] bytes,
            boolean failRangeClose,
            boolean mismatchDescription,
            boolean mismatchFirstRange
        ) {
            this.bytes = Arrays.copyOf(bytes, bytes.length);
            this.failRangeClose = failRangeClose;
            this.mismatchDescription = mismatchDescription;
            this.mismatchNextRange = new AtomicBoolean(mismatchFirstRange);
        }

        @Override
        public SourceAccess open(ExactSourceGrantClaim claim) {
            lastClaim = claim;
            return new SourceAccess() {
                @Override
                public SourceDescription describe() {
                    return new SourceDescription(
                        claim.attemptId(),
                        claim.jobId(),
                        claim.leaseEpoch(),
                        sha256(claim.fencingToken()),
                        bytes.length,
                        mismatchDescription
                            ? "0".repeat(64)
                            : "8".repeat(64),
                        "application/ifc",
                        "IFC",
                        NOW.plus(Duration.ofMinutes(5))
                    );
                }

                @Override
                public SourceRange openRange(long offset, int length) {
                    AtomicBoolean rangeClosed = new AtomicBoolean();
                    InputStream stream = new ByteArrayInputStream(
                        bytes,
                        Math.toIntExact(offset),
                        length
                    ) {
                        @Override
                        public void close() throws IOException {
                            super.close();
                            if (rangeClosed.compareAndSet(false, true)) {
                                rangeCloseCount.incrementAndGet();
                            }
                            if (failRangeClose) {
                                throw new IOException("source close failed");
                            }
                        }
                    };
                    return new SourceRange(
                        stream,
                        bytes.length,
                        offset,
                        length,
                        "application/ifc",
                        "IFC",
                        mismatchNextRange.compareAndSet(true, false)
                            ? "0".repeat(64)
                            : "8".repeat(64)
                    );
                }

                @Override
                public void close() {
                    closeCount.incrementAndGet();
                }
            };
        }

        private ExactSourceGrantClaim lastClaim() {
            return lastClaim;
        }

        private int closeCount() {
            return closeCount.get();
        }

        private int rangeCloseCount() {
            return rangeCloseCount.get();
        }
    }

    private static final class DeterministicTokens
        implements BimWorkerSourceTransferService.TokenIssuer {

        private final AtomicInteger next = new AtomicInteger(1);

        @Override
        public String issue(String prefix) {
            char value = Character.forDigit(next.getAndIncrement(), 16);
            return prefix + String.valueOf(value).repeat(64);
        }
    }

    private static final class MutableClock extends Clock {

        private Instant now;

        private MutableClock(Instant now) {
            this.now = now;
        }

        private void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            if (!ZoneOffset.UTC.equals(zone)) {
                throw new IllegalArgumentException("only UTC is supported");
            }
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
