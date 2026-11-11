package com.zhuoyu.delivery.visualization.bimlw.transfer.control;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.zhuoyu.delivery.shared.contract.bimlw.BimProfile;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerAttemptContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerNodeContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptClaimPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptLifecyclePort;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerAttemptAccessPort;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerOpaqueTokenDeriver;
import com.zhuoyu.delivery.visualization.bimlw.transfer.publication.BimWorkerPublicationCleanupStorePort;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

class JdbcBimWorkerRemoteControlLedgerTest {

    private static final Instant NOW = Instant.parse("2026-08-08T00:00:00Z");
    private static final String NODE = opaque("bimnode_", 'a');
    private static final String FENCE = "b".repeat(64);

    @Test
    void recoveryCredentialRotationRequiresTheCurrentAttemptFence()
        throws Exception {
        String source = Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/visualization/bimlw/transfer/control/"
                + "JdbcBimWorkerRemoteControlLedger.java"
        ));
        int method = source.indexOf(
            "public Optional<RecoveryRecord> rotateRecoveryCredential("
        );
        int nextMethod = source.indexOf(
            "private static RecoveryRow recoveryRow(",
            method
        );
        assertThat(method).isGreaterThanOrEqualTo(0);
        assertThat(nextMethod).isGreaterThan(method);
        assertThat(source.substring(method, nextMethod)).contains(
            "node.status IN ('ACTIVE', 'PAUSED')",
            "attempt.lease_epoch = binding.attempt_lease_epoch",
            "SHA2(attempt.fencing_token, 256) =",
            "binding.fencing_token_digest",
            "job.status = 'RUNNING'",
            "binding.lease_expires_at > :recoveryNotBefore",
            "attempt.lease_expires_at = binding.lease_expires_at",
            "binding.lease_expires_at = CASE",
            "attempt.lease_expires_at = CASE",
            "THEN :recoveryLeaseExpiresAt"
        );
    }

    @Test
    void terminalRecoveryRemainsReachableAfterTheJobReturnsToPending()
        throws Exception {
        String source = Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/visualization/bimlw/transfer/control/"
                + "JdbcBimWorkerRemoteControlLedger.java"
        ));
        int method = source.indexOf(
            "public Optional<RecoveryRecord> rotateRecoveryCredential("
        );
        int nextMethod = source.indexOf(
            "private static RecoveryRow recoveryRow(",
            method
        );

        assertThat(method).isGreaterThanOrEqualTo(0);
        assertThat(nextMethod).isGreaterThan(method);
        assertThat(source.substring(method, nextMethod)).contains(
            "attempt.status IN (",
            "'RETRYABLE_FAILED'",
            "'FINAL_FAILED'",
            "'CANCELED'",
            "attempt.failure_code = 'LEASE_EXPIRED'",
            "binding.attempt_lease_epoch + 1"
        );
    }

    @Test
    void terminalCleanupAuthorizationRotationRequiresTheExactCurrentBinding()
        throws Exception {
        String source = Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/visualization/bimlw/transfer/control/"
                + "JdbcBimWorkerRemoteControlLedger.java"
        ));
        int method = source.indexOf(
            "public TerminalCleanupAuthorizationRecord authorizeTerminalCleanup("
        );
        int insertion = source.indexOf(
            "INSERT INTO\n                        visualization_bim_worker_terminal_cleanup_authorizations",
            method
        );
        assertThat(method).isGreaterThanOrEqualTo(0);
        assertThat(insertion).isGreaterThan(method);
        assertThat(source.substring(method, insertion)).contains(
            "authorization.request_replay_id <> :replayId",
            "binding.attempt_lease_epoch = :leaseEpoch",
            "binding.fencing_token_digest = :fenceDigest",
            "binding.credential_hash = :attemptCredentialHash"
        );
    }

    @Test
    void leaseExpiredCleanupAuthorizationAndAckAcceptOnlyTheNextFenceEpoch()
        throws Exception {
        String source = Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/visualization/bimlw/transfer/control/"
                + "JdbcBimWorkerRemoteControlLedger.java"
        ));
        int authorize = source.indexOf(
            "public TerminalCleanupAuthorizationRecord authorizeTerminalCleanup("
        );
        int acknowledge = source.indexOf(
            "public TerminalCleanupAckRecord acknowledgeTerminalCleanup(",
            authorize
        );
        int nextMethod = source.indexOf(
            "private Optional<TerminalCleanupAckRecord>",
            acknowledge
        );

        assertThat(authorize).isGreaterThanOrEqualTo(0);
        assertThat(acknowledge).isGreaterThan(authorize);
        assertThat(nextMethod).isGreaterThan(acknowledge);
        assertThat(source.substring(authorize, acknowledge)).contains(
            "attempt.failure_code = 'LEASE_EXPIRED'",
            "binding.attempt_lease_epoch + 1",
            "pub.state <> 'REJECTED'"
        );
        assertThat(source.substring(acknowledge, nextMethod)).contains(
            "attempt.failure_code = 'LEASE_EXPIRED'",
            "binding.attempt_lease_epoch + 1",
            "pub.state <> 'REJECTED'"
        );
    }

    @Test
    void controlTransactionReadsTheAttemptCommittedByTheClaimTransaction()
        throws Exception {
        Class<?> storeType = Class.forName(
            JdbcBimWorkerRemoteControlLedger.class.getName()
                + "$JdbcControlStore"
        );
        Constructor<?> constructor = storeType.getDeclaredConstructor(
            NamedParameterJdbcTemplate.class
        );
        constructor.setAccessible(true);
        Object store = constructor.newInstance(
            new NamedParameterJdbcTemplate(mock(DataSource.class))
        );
        Field transactionsField = storeType.getDeclaredField("transactions");
        transactionsField.setAccessible(true);
        TransactionTemplate transactions = (TransactionTemplate)
            transactionsField.get(store);

        assertThat(transactions.getIsolationLevel()).isEqualTo(
            TransactionDefinition.ISOLATION_READ_COMMITTED
        );
    }

    @Test
    void drainingANodeIsAuditedAndFutureClaimsReturnDrained() {
        FakeStore store = new FakeStore();
        AtomicInteger claimCalls = new AtomicInteger();
        JdbcBimWorkerRemoteControlLedger ledger =
            new JdbcBimWorkerRemoteControlLedger(
                store,
                request -> {
                    claimCalls.incrementAndGet();
                    return List.of();
                },
                noOpLifecycle(),
                request -> authorized(request.binding()),
                policy(),
                Clock.fixed(NOW, ZoneOffset.UTC),
                tokens()
            );
        var drain = new BimWorkerControlContracts.NodeDrainRequest(
            metadata('d'),
            NODE,
            BimWorkerControlContracts.DrainMode.GRACEFUL,
            BimWorkerControlContracts.DrainReason.OPERATOR_REQUEST
        );

        assertThat(ledger.drain(drain).accepted()).isTrue();
        var result = ledger.claimResult(claimRequest(metadata('e')));

        assertThat(result.disposition())
            .isEqualTo(BimWorkerControlContracts.ClaimDisposition.DRAINED);
        assertThat(result.work()).isNull();
        assertThat(claimCalls).hasValue(0);
        assertThat(store.nodeStatus).isEqualTo("PAUSED");
        assertThat(store.drainReason)
            .isEqualTo(BimWorkerControlContracts.DrainReason.OPERATOR_REQUEST);
        var registration = ledger.register(new BimWorkerControlContracts
            .NodeRegistrationRequest(
                metadata('f'),
                capabilityReport(policy().expectedAgentBuildDigest())
            ));
        assertThat(registration.decision()).isEqualTo(
            BimWorkerControlContracts.RegistrationDecision.ACCEPTED
        );
        assertThat(store.nodeStatus).isEqualTo("PAUSED");
        var recovery = ledger.recover(
            new BimWorkerControlContracts.AttemptRecoveryRequest(
                metadata('6'),
                NODE,
                List.of(new BimWorkerControlContracts.RecoveryCandidate(
                    binding(),
                    BimWorkerControlContracts.LocalAttemptPhase.CONVERTING,
                    "1".repeat(64),
                    NOW
                ))
            )
        );
        assertThat(recovery).singleElement().satisfies(decision ->
            assertThat(decision.action()).isEqualTo(
                BimWorkerControlContracts.RecoveryAction.STOP_AND_QUARANTINE
            )
        );
    }

    @Test
    void claimReturnsTheCredentialOnceButStoresOnlyItsSha256Digest() {
        FakeStore store = new FakeStore();
        BimLwV2AttemptClaimPort claimPort = request -> List.of(
            new BimLwV2AttemptClaimPort.ClaimedAttempt(
                new BimLwV2AttemptClaim(22L, 11L, 1L, FENCE),
                "remote-node-lease",
                600
            )
        );
        BimWorkerAttemptAccessPort access = request ->
            new BimWorkerAttemptAccessPort.AuthorizedAttempt(
                22L,
                11L,
                503L,
                FENCE,
                "remote-node-lease",
                request.binding(),
                source(),
                NOW.plusSeconds(600)
            );
        JdbcBimWorkerRemoteControlLedger ledger =
            new JdbcBimWorkerRemoteControlLedger(
                store,
                claimPort,
                noOpLifecycle(),
                access,
                policy(),
                Clock.fixed(NOW, ZoneOffset.UTC),
                tokens()
            );

        BimWorkerRemoteControlLedgerPort.ClaimedWork claimed = ledger.claim(
            claimRequest()
        ).orElseThrow();

        assertThat(claimed.attempt().attemptCredential())
            .startsWith("bimcred_");
        assertThat(store.lastBinding.credentialHash())
            .isEqualTo(JdbcBimWorkerRemoteControlLedger.sha256(
                claimed.attempt().attemptCredential()
            ));
        assertThat(store.lastBinding.credentialHash())
            .doesNotContain("bimcred_");
    }

    @Test
    void temporaryClaimReplayCannotUseTheLegacyConstructorWithoutAuthenticatedNodeContext() {
        var access = new BimWorkerAttemptAccessPort() {
            public AuthorizedAttempt authorize(AuthorizationRequest request) { return authorized(request.binding()); }
            public boolean requiresAuthenticatedClaimContext(long projectId) { return true; }
        };
        var ledger = ledger(new FakeStore(), new RecordingLifecycle(), access, tokens());
        var request = claimRequest();
        assertThat(ledger.claimResult(request, request.nodeId()).work()).isNotNull();

        assertThatThrownBy(() -> ledger.claimResult(request))
            .isInstanceOf(BimWorkerRemoteControlException.class);
        assertThat(ledger.claimResult(request, request.nodeId()).work()).isNotNull();
    }

    @Test
    void exactClaimReplayReturnsTheSameHandleAndCredentialAfterRestart() {
        FakeStore store = new FakeStore();
        AtomicInteger claims = new AtomicInteger();
        BimLwV2AttemptClaimPort claimPort = request -> {
            claims.incrementAndGet();
            return List.of(
                new BimLwV2AttemptClaimPort.ClaimedAttempt(
                    new BimLwV2AttemptClaim(22L, 11L, 1L, FENCE),
                    "remote-node-lease",
                    600
                )
            );
        };
        JdbcBimWorkerRemoteControlLedger firstProcess =
            new JdbcBimWorkerRemoteControlLedger(
                store,
                claimPort,
                new RecordingLifecycle(),
                request -> authorized(request.binding()),
                policy(),
                Clock.fixed(NOW, ZoneOffset.UTC),
                tokens()
            );

        var first = firstProcess.claim(claimRequest()).orElseThrow();
        JdbcBimWorkerRemoteControlLedger restarted =
            new JdbcBimWorkerRemoteControlLedger(
                store,
                claimPort,
                new RecordingLifecycle(),
                request -> authorized(request.binding()),
                policy(),
                Clock.fixed(NOW.plusSeconds(600), ZoneOffset.UTC),
                tokens()
            );
        var replay = restarted.claim(claimRequest()).orElseThrow();

        assertThat(replay.attempt().attemptHandle())
            .isEqualTo(first.attempt().attemptHandle());
        assertThat(replay.attempt().attemptCredential())
            .isEqualTo(first.attempt().attemptCredential());
        assertThat(claims).hasValue(1);
    }

    @Test
    void rejectsAClaimRequestIdReusedWithChangedFields() {
        FakeStore store = new FakeStore();
        JdbcBimWorkerRemoteControlLedger ledger = ledger(
            store,
            new RecordingLifecycle(),
            request -> authorized(request.binding()),
            tokens()
        );
        ledger.claim(claimRequest()).orElseThrow();
        var drifted = new BimWorkerControlContracts.AttemptClaimRequest(
            metadata(),
            NODE,
            "c".repeat(64),
            List.of(BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE),
            0,
            2
        );

        assertThatThrownBy(() -> ledger.claim(drifted))
            .isInstanceOf(BimWorkerRemoteControlException.class)
            .extracting(error ->
                ((BimWorkerRemoteControlException) error).code()
            )
            .isEqualTo(
                com.zhuoyu.delivery.shared.contract.bimlw.worker
                    .BimWorkerErrorCode.REQUEST_REPLAYED
            );
    }

    @Test
    void rejectsANewClaimWhoseSentAtFallsOutsideTheControlWindow() {
        FakeStore store = new FakeStore();
        JdbcBimWorkerRemoteControlLedger ledger = ledger(
            store,
            new RecordingLifecycle(),
            request -> authorized(request.binding()),
            tokens()
        );
        var stale = new BimWorkerControlContracts.AttemptClaimRequest(
            metadata(NOW.minusSeconds(601)),
            NODE,
            "c".repeat(64),
            List.of(BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE),
            0,
            1
        );

        assertThatThrownBy(() -> ledger.claim(stale))
            .isInstanceOf(BimWorkerRemoteControlException.class)
            .extracting(error ->
                ((BimWorkerRemoteControlException) error).code()
            )
            .isEqualTo(
                com.zhuoyu.delivery.shared.contract.bimlw.worker
                    .BimWorkerErrorCode.CLOCK_SKEW_TOO_LARGE
            );
    }

    @Test
    void compensatesTheAuthoritativeClaimWhenRemoteBindingFails() {
        FakeStore store = new FakeStore();
        store.failBinding = true;
        RecordingLifecycle lifecycle = new RecordingLifecycle();
        JdbcBimWorkerRemoteControlLedger ledger = ledger(
            store,
            lifecycle,
            request -> {
                throw new AssertionError("access must not run");
            },
            tokens()
        );

        assertThatThrownBy(() -> ledger.claim(claimRequest()))
            .isInstanceOf(BimWorkerRemoteControlException.class)
            .hasMessage("worker attempt could not be bound safely");

        assertThat(lifecycle.failedDisposition)
            .isEqualTo(
                BimLwV2AttemptLifecyclePort.FailureDisposition.RETRYABLE
            );
        assertThat(lifecycle.failureCode).isEqualTo("REMOTE_BINDING_FAILED");
    }

    @Test
    void renewsOnlyAfterCredentialNodeEpochAndFenceAuthorization() {
        FakeStore store = new FakeStore();
        RecordingLifecycle lifecycle = new RecordingLifecycle();
        BimWorkerProtocolV1.WorkerBinding binding = binding();
        BimWorkerAttemptAccessPort access = request -> authorized(
            request.binding()
        );
        JdbcBimWorkerRemoteControlLedger ledger = ledger(
            store,
            lifecycle,
            access,
            tokens()
        );
        var request = new BimWorkerControlContracts.AttemptLeaseRenewRequest(
            metadata(),
            binding,
            opaque("bimcred_", '2'),
            BimWorkerControlContracts.LocalAttemptPhase.CONVERTING,
            4_000,
            NOW
        );

        var result = ledger.renewLease(request);

        assertThat(lifecycle.renewedClaim).isEqualTo(
            new BimLwV2AttemptClaim(22L, 11L, 1L, FENCE)
        );
        assertThat(result.directive())
            .isEqualTo(BimWorkerControlContracts.LeaseDirective.CONTINUE);
        assertThat(result.binding()).isEqualTo(binding);
    }

    @Test
    void leaseReplayDigestBindsTheDetailedProgressEnvelope() {
        var first = new BimWorkerControlContracts.AttemptLeaseRenewRequest(
            metadata(), binding(), opaque("bimcred_", '2'),
            BimWorkerControlContracts.LocalAttemptPhase.CONVERTING,
            4_000, NOW,
            BimWorkerControlContracts.AttemptDetailPhase.IFCOPENSHELL,
            100L, 1_000L, null, null
        );
        var second = new BimWorkerControlContracts.AttemptLeaseRenewRequest(
            metadata(), binding(), opaque("bimcred_", '2'),
            BimWorkerControlContracts.LocalAttemptPhase.CONVERTING,
            4_000, NOW,
            BimWorkerControlContracts.AttemptDetailPhase.FRAGMENTS,
            100L, 1_000L, null, null
        );

        assertThat(BimWorkerRemoteControlRequestDigest.leaseRenew(first))
            .isNotEqualTo(BimWorkerRemoteControlRequestDigest.leaseRenew(second));
    }

    @Test
    void detailedLeaseProgressIsPersistedOnlyAfterExactAuthorization() {
        FakeStore store = new FakeStore();
        RecordingLifecycle lifecycle = new RecordingLifecycle();
        JdbcBimWorkerRemoteControlLedger ledger = ledger(
            store,
            lifecycle,
            request -> authorized(request.binding()),
            tokens()
        );
        var detailed = new BimWorkerControlContracts.AttemptLeaseRenewRequest(
            metadata('8'), binding(), opaque("bimcred_", '2'),
            BimWorkerControlContracts.LocalAttemptPhase.CONVERTING,
            4_000, NOW,
            BimWorkerControlContracts.AttemptDetailPhase.FRAGMENTS,
            100L, 1_000L, 4_096L, 8_192L
        );

        ledger.renewLease(detailed);

        assertThat(store.lastProgress).isEqualTo(
            new JdbcBimWorkerRemoteControlLedger.AttemptProgressCommand(
                detailed.binding(), detailed.detailPhase(),
                detailed.progressBasisPoints(), detailed.completedUnits(),
                detailed.totalUnits(), detailed.loadedBytes(),
                detailed.totalBytes(), detailed.observedAt(), NOW
            )
        );
    }

    @Test
    void legacyLeaseRenewalRemainsValidWithoutWritingDetailedProgress() {
        FakeStore store = new FakeStore();
        JdbcBimWorkerRemoteControlLedger ledger = ledger(
            store,
            new RecordingLifecycle(),
            request -> authorized(request.binding()),
            tokens()
        );

        ledger.renewLease(new BimWorkerControlContracts
            .AttemptLeaseRenewRequest(
                metadata('9'), binding(), opaque("bimcred_", '2'),
                BimWorkerControlContracts.LocalAttemptPhase.CONVERTING,
                4_000, NOW
            ));

        assertThat(store.lastProgress).isNull();
    }

    @Test
    void recordsRetryableFinalStatusThroughTheFencedLifecycle() {
        FakeStore store = new FakeStore();
        RecordingLifecycle lifecycle = new RecordingLifecycle();
        JdbcBimWorkerRemoteControlLedger ledger = ledger(
            store,
            lifecycle,
            request -> authorized(request.binding()),
            tokens()
        );
        var report = new BimWorkerControlContracts.AttemptFinalReport(
            metadata(),
            binding(),
            opaque("bimcred_", '2'),
            BimWorkerControlContracts.ServerAttemptStatus.RETRYABLE_FAILED,
            "IFC_CONVERSION_FAILED",
            "The converter stopped safely.",
            "e".repeat(64),
            NOW
        );

        var result = ledger.finalStatus(report);

        assertThat(result.accepted()).isTrue();
        assertThat(lifecycle.failedDisposition)
            .isEqualTo(
                BimLwV2AttemptLifecyclePort.FailureDisposition.RETRYABLE
            );
        assertThat(store.closedState).isEqualTo("REVOKED");
    }

    @Test
    void cancellationAcknowledgementIsExactAndIdempotentAcrossRestart() {
        FakeStore store = new FakeStore();
        JdbcBimWorkerRemoteControlLedger first = ledger(
            store,
            new RecordingLifecycle(),
            request -> authorized(request.binding()),
            tokens()
        );
        var request = new BimWorkerControlContracts
            .AttemptCancelAcknowledgement(
                metadata('6'),
                binding(),
                opaque("bimcred_", '2'),
                BimWorkerControlContracts.CancellationReason.OPERATOR_CANCELED,
                BimWorkerControlContracts.LocalAttemptPhase.CONVERTING,
                NOW
            );

        var accepted = first.acknowledgeCancellation(request);
        JdbcBimWorkerRemoteControlLedger restarted = ledger(
            store,
            new RecordingLifecycle(),
            accessRequest -> authorized(accessRequest.binding()),
            tokens()
        );
        var replay = restarted.acknowledgeCancellation(request);

        assertThat(accepted.accepted()).isTrue();
        assertThat(accepted.receiptHandle()).isEqualTo(replay.receiptHandle());
        assertThat(store.cancelAcknowledgements).isEqualTo(1);
        assertThat(store.cancelCredentialHash)
            .isEqualTo(JdbcBimWorkerRemoteControlLedger.sha256(
                request.attemptCredential()
            ))
            .doesNotContain("bimcred_");
    }

    @Test
    void cancellationAcknowledgementRejectsAnyBindingOrCredentialDrift() {
        FakeStore store = new FakeStore();
        store.rejectCancellationBinding = true;
        JdbcBimWorkerRemoteControlLedger ledger = ledger(
            store,
            new RecordingLifecycle(),
            request -> authorized(request.binding()),
            tokens()
        );
        var request = new BimWorkerControlContracts
            .AttemptCancelAcknowledgement(
                metadata('7'),
                binding(),
                opaque("bimcred_", '2'),
                BimWorkerControlContracts.CancellationReason.OPERATOR_CANCELED,
                BimWorkerControlContracts.LocalAttemptPhase.CONVERTING,
                NOW
            );

        assertThatThrownBy(() -> ledger.acknowledgeCancellation(request))
            .isInstanceOf(BimWorkerRemoteControlException.class)
            .extracting(error ->
                ((BimWorkerRemoteControlException) error).code()
            )
            .isEqualTo(
                com.zhuoyu.delivery.shared.contract.bimlw.worker
                    .BimWorkerErrorCode.ATTEMPT_BINDING_MISMATCH
            );
    }

    @Test
    void acknowledgesSuccessOnlyWhenTheServerAlreadyPublishedIt() {
        FakeStore store = new FakeStore();
        store.reportedTerminal =
            BimWorkerControlContracts.ServerAttemptStatus.SUCCEEDED;
        JdbcBimWorkerRemoteControlLedger ledger = ledger(
            store,
            new RecordingLifecycle(),
            request -> {
                throw new AssertionError(
                    "terminal acknowledgement must not reuse active access"
                );
            },
            tokens()
        );
        var report = new BimWorkerControlContracts.AttemptFinalReport(
            metadata(),
            binding(),
            opaque("bimcred_", '2'),
            BimWorkerControlContracts.ServerAttemptStatus.SUCCEEDED,
            null,
            null,
            "e".repeat(64),
            NOW
        );

        var result = ledger.finalStatus(report);

        assertThat(result.accepted()).isTrue();
        assertThat(result.status())
            .isEqualTo(BimWorkerControlContracts.ServerAttemptStatus.SUCCEEDED);
    }

    @Test
    void recoveryRotatesTheCredentialHashAndReturnsPlaintextOnlyOnce() {
        FakeStore store = new FakeStore();
        store.recoveryRecord = Optional.of(
            new JdbcBimWorkerRemoteControlLedger.RecoveryRecord(3, NOW, null)
        );
        BimWorkerAttemptAccessPort access = request -> authorized(
            request.binding()
        );
        JdbcBimWorkerRemoteControlLedger ledger = ledger(
            store,
            new RecordingLifecycle(),
            access,
            tokens()
        );
        var candidate = new BimWorkerControlContracts.RecoveryCandidate(
            binding(),
            BimWorkerControlContracts.LocalAttemptPhase.CONVERTING,
            "f".repeat(64),
            NOW
        );
        var request = new BimWorkerControlContracts.AttemptRecoveryRequest(
            metadata(),
            NODE,
            List.of(candidate)
        );

        var result = ledger.recover(request).getFirst();

        assertThat(result.action())
            .isEqualTo(BimWorkerControlContracts.RecoveryAction.RESUME);
        assertThat(result.execution()).isEqualTo(
            new BimWorkerControlContracts.AttemptExecutionDescriptor(
                3,
                BimProfile.BIM_VIEW,
                BimWorkerRemoteControlPolicy.PROVIDER_ID,
                policy().configDigest(),
                policy().packagePlan()
            )
        );
        String credential = result.refreshedAttempt().attemptCredential();
        assertThat(credential).startsWith("bimcred_");
        assertThat(store.rotatedCredentialHash)
            .isEqualTo(JdbcBimWorkerRemoteControlLedger.sha256(
                credential
            ))
            .doesNotContain("bimcred_");
        assertThat(store.recoveryNotBefore)
            .isEqualTo(NOW.minus(policy().replayRetention()));
        assertThat(store.recoveryLeaseExpiresAt)
            .isEqualTo(NOW.plusSeconds(policy().leaseSeconds()));
    }

    @Test
    void recoveryLeaseUsesTheSecondPrecisionSharedByAttemptAndBinding() {
        Instant subsecondNow = Instant.parse(
            "2026-08-08T00:00:00.757128Z"
        );
        FakeStore store = new FakeStore();
        store.recoveryRecord = Optional.of(
            new JdbcBimWorkerRemoteControlLedger.RecoveryRecord(3, NOW, null)
        );
        BimLwV2AttemptClaimPort claimPort = request -> List.of(
            new BimLwV2AttemptClaimPort.ClaimedAttempt(
                new BimLwV2AttemptClaim(22L, 11L, 1L, FENCE),
                "remote-node-lease",
                600
            )
        );
        JdbcBimWorkerRemoteControlLedger ledger =
            new JdbcBimWorkerRemoteControlLedger(
                store,
                claimPort,
                new RecordingLifecycle(),
                request -> authorized(request.binding()),
                policy(),
                Clock.fixed(subsecondNow, ZoneOffset.UTC),
                tokens()
            );
        var request = new BimWorkerControlContracts.AttemptRecoveryRequest(
            new BimWorkerProtocolV1.Metadata(
                BimWorkerProtocolV1.VERSION,
                opaque("bimrequest_", '9'),
                subsecondNow
            ),
            NODE,
            List.of(new BimWorkerControlContracts.RecoveryCandidate(
                binding(),
                BimWorkerControlContracts.LocalAttemptPhase.AWAITING_PUBLICATION,
                "f".repeat(64),
                subsecondNow
            ))
        );

        assertThat(ledger.recover(request).getFirst().action())
            .isEqualTo(BimWorkerControlContracts.RecoveryAction.RESUME);
        assertThat(store.recoveryLeaseExpiresAt).isEqualTo(
            subsecondNow.plusSeconds(policy().leaseSeconds())
                .truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
        );
    }

    @Test
    void recoveryAcceptsTheTwoRowsAffectedByOneExactBindingAndAttemptUpdate() {
        assertThat(
            JdbcBimWorkerRemoteControlLedger
                .isExactRecoveryRotationUpdateCount(1)
        ).isTrue();
        assertThat(
            JdbcBimWorkerRemoteControlLedger
                .isExactRecoveryRotationUpdateCount(2)
        ).isTrue();
        assertThat(
            JdbcBimWorkerRemoteControlLedger
                .isExactRecoveryRotationUpdateCount(0)
        ).isFalse();
        assertThat(
            JdbcBimWorkerRemoteControlLedger
                .isExactRecoveryRotationUpdateCount(3)
        ).isFalse();
    }

    @Test
    void exactRecoveryReplayRebuildsTheSameCredentialDeterministically() {
        FakeStore store = new FakeStore();
        store.recoveryRecord = Optional.of(
            new JdbcBimWorkerRemoteControlLedger.RecoveryRecord(3, NOW, null)
        );
        JdbcBimWorkerRemoteControlLedger ledger = ledger(
            store,
            new RecordingLifecycle(),
            request -> authorized(request.binding()),
            tokens()
        );
        var request = new BimWorkerControlContracts.AttemptRecoveryRequest(
            metadata(),
            NODE,
            List.of(new BimWorkerControlContracts.RecoveryCandidate(
                binding(),
                BimWorkerControlContracts.LocalAttemptPhase.CONVERTING,
                "f".repeat(64),
                NOW
            ))
        );

        String first = ledger.recover(request).getFirst()
            .refreshedAttempt().attemptCredential();
        JdbcBimWorkerRemoteControlLedger restarted = ledger(
            store,
            new RecordingLifecycle(),
            accessRequest -> authorized(accessRequest.binding()),
            tokens()
        );
        String replay = restarted.recover(request).getFirst()
            .refreshedAttempt().attemptCredential();

        assertThat(replay).isEqualTo(first);
    }

    @Test
    void terminalRecoveryIssuesRestartSafeCleanupAuthorityWithoutOldCredential() {
        FakeStore store = new FakeStore();
        store.recoveryRecord = Optional.of(
            new JdbcBimWorkerRemoteControlLedger.RecoveryRecord(
                3,
                NOW,
                BimWorkerControlContracts.ServerAttemptStatus.CANCELED
            )
        );
        JdbcBimWorkerRemoteControlLedger ledger = ledger(
            store,
            new RecordingLifecycle(),
            request -> {
                throw new AssertionError(
                    "terminal recovery must not reuse active attempt access"
                );
            },
            tokens()
        );
        var request = new BimWorkerControlContracts.AttemptRecoveryRequest(
            metadata('7'),
            NODE,
            List.of(new BimWorkerControlContracts.RecoveryCandidate(
                binding(),
                BimWorkerControlContracts.LocalAttemptPhase.CONVERTING,
                "f".repeat(64),
                NOW
            ))
        );

        var first = ledger.recover(request).getFirst();
        var replay = ledger.recover(request).getFirst();

        assertThat(first.action()).isEqualTo(
            BimWorkerControlContracts.RecoveryAction.STOP_AND_QUARANTINE
        );
        assertThat(first.cleanupAuthorization()).isNotNull();
        assertThat(first.cleanupAuthorization().terminalStatus()).isEqualTo(
            BimWorkerControlContracts.ServerAttemptStatus.CANCELED
        );
        assertThat(replay.cleanupAuthorization()).isEqualTo(
            first.cleanupAuthorization()
        );
        assertThat(store.terminalAttemptCredentialHash)
            .isEqualTo(store.rotatedCredentialHash);
        assertThat(store.terminalCleanupAuthorizations).isEqualTo(1);
    }

    @Test
    void succeededRecoveryReusesPublishedCleanupAuthorityWithoutAttemptCredential() {
        FakeStore store = new FakeStore();
        store.recoveryRecord = Optional.of(
            new JdbcBimWorkerRemoteControlLedger.RecoveryRecord(
                3,
                NOW,
                BimWorkerControlContracts.ServerAttemptStatus.SUCCEEDED
            )
        );
        AtomicInteger issuedCount = new AtomicInteger();
        BimWorkerPublicationCleanupStorePort publicationCleanup =
            new BimWorkerPublicationCleanupStorePort() {
                @Override
                public PublicationSnapshot status(StatusQuery query) {
                    throw new AssertionError("status is not required");
                }

                @Override
                public IssuedAuthorization issue(IssueCommand command) {
                    issuedCount.incrementAndGet();
                    return new IssuedAuthorization(
                        opaque("bimcleanupauth_", '1'),
                        opaque("bimcleanup_", '2'),
                        command.binding(),
                        opaque("bimpublication_", '3'),
                        opaque("bimbatch_", '4'),
                        "5".repeat(64),
                        command.issuedAt(),
                        command.expiresAt()
                    );
                }

                @Override
                public Acknowledgement acknowledge(AcknowledgeCommand command) {
                    throw new AssertionError("ack is not required");
                }
            };
        JdbcBimWorkerRemoteControlLedger ledger = ledger(
            store,
            new RecordingLifecycle(),
            request -> {
                throw new AssertionError(
                    "published recovery must not reuse active attempt access"
                );
            },
            tokens(),
            publicationCleanup
        );
        var request = new BimWorkerControlContracts.AttemptRecoveryRequest(
            metadata('9'),
            NODE,
            List.of(new BimWorkerControlContracts.RecoveryCandidate(
                binding(),
                BimWorkerControlContracts.LocalAttemptPhase
                    .AWAITING_PUBLICATION,
                "f".repeat(64),
                NOW
            ))
        );

        var decision = ledger.recover(request).getFirst();

        assertThat(decision.action()).isEqualTo(
            BimWorkerControlContracts.RecoveryAction
                .REQUEST_CLEANUP_AUTHORIZATION
        );
        assertThat(decision.cleanupAuthorization().terminalStatus()).isEqualTo(
            BimWorkerControlContracts.ServerAttemptStatus.SUCCEEDED
        );
        assertThat(decision.cleanupAuthorization().publicationHandle())
            .startsWith("bimpublication_");
        assertThat(issuedCount).hasValue(1);
    }

    @Test
    void terminalCleanupAuthorizationIsIndependentExactAndRestartSafe() {
        FakeStore store = new FakeStore();
        JdbcBimWorkerRemoteControlLedger first = ledger(
            store,
            new RecordingLifecycle(),
            request -> authorized(request.binding()),
            tokens()
        );
        var request = new BimWorkerControlContracts
            .AttemptTerminalCleanupAuthorizationRequest(
                metadata('8'),
                binding(),
                opaque("bimcred_", '2')
            );

        var issued = first.authorizeTerminalCleanup(request);
        JdbcBimWorkerRemoteControlLedger restarted = ledger(
            store,
            new RecordingLifecycle(),
            accessRequest -> authorized(accessRequest.binding()),
            tokens()
        );
        var replay = restarted.authorizeTerminalCleanup(request);

        assertThat(replay.authorizationHandle())
            .isEqualTo(issued.authorizationHandle())
            .startsWith("bimattemptcleanupauth_");
        assertThat(replay.cleanupCredential())
            .isEqualTo(issued.cleanupCredential())
            .startsWith("bimattemptcleanup_");
        assertThat(store.terminalCleanupAuthorizations).isEqualTo(1);
        assertThat(store.terminalAttemptCredentialHash)
            .isEqualTo(JdbcBimWorkerRemoteControlLedger.sha256(
                request.attemptCredential()
            ))
            .doesNotContain("bimcred_");
    }

    @Test
    void terminalCleanupAcknowledgementIsExactAndRestartSafe() {
        FakeStore store = new FakeStore();
        JdbcBimWorkerRemoteControlLedger first = ledger(
            store,
            new RecordingLifecycle(),
            request -> authorized(request.binding()),
            tokens()
        );
        var authorizationRequest = new BimWorkerControlContracts
            .AttemptTerminalCleanupAuthorizationRequest(
                metadata('8'),
                binding(),
                opaque("bimcred_", '2')
            );
        var authorization = first.authorizeTerminalCleanup(
            authorizationRequest
        );
        var acknowledgement = new BimWorkerControlContracts
            .AttemptTerminalCleanupAcknowledgement(
                metadata('9'),
                binding(),
                authorization.authorizationHandle(),
                authorization.cleanupCredential(),
                BimWorkerControlContracts.AttemptCleanupResult.DELETED,
                null,
                null,
                "a".repeat(64),
                NOW
            );

        var accepted = first.acknowledgeTerminalCleanup(acknowledgement);
        JdbcBimWorkerRemoteControlLedger restarted = ledger(
            store,
            new RecordingLifecycle(),
            request -> authorized(request.binding()),
            tokens()
        );
        var replay = restarted.acknowledgeTerminalCleanup(acknowledgement);

        assertThat(replay.receiptHandle())
            .isEqualTo(accepted.receiptHandle())
            .startsWith("bimattemptcleanupack_");
        assertThat(store.terminalCleanupAcknowledgements).isEqualTo(1);
        assertThat(store.terminalCleanupCredentialHash)
            .isEqualTo(JdbcBimWorkerRemoteControlLedger.sha256(
                authorization.cleanupCredential()
            ))
            .doesNotContain("bimattemptcleanup_");
    }

    @Test
    void rejectsRegistrationWhenTheAgentBuildDoesNotMatchServerPolicy() {
        FakeStore store = new FakeStore();
        JdbcBimWorkerRemoteControlLedger ledger = ledger(
            store,
            new RecordingLifecycle(),
            request -> {
                throw new AssertionError("access must not run");
            },
            tokens()
        );

        var result = ledger.register(new BimWorkerControlContracts
            .NodeRegistrationRequest(
                metadata(),
                capabilityReport("0".repeat(64))
            ));

        assertThat(result.decision()).isEqualTo(
            BimWorkerControlContracts.RegistrationDecision.UPGRADE_AGENT
        );
    }

    private static BimWorkerControlContracts.AttemptClaimRequest claimRequest() {
        return claimRequest(metadata());
    }

    private static BimWorkerControlContracts.AttemptClaimRequest claimRequest(
        BimWorkerProtocolV1.Metadata requestMetadata
    ) {
        return new BimWorkerControlContracts.AttemptClaimRequest(
            requestMetadata,
            NODE,
            "c".repeat(64),
            List.of(BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE),
            0,
            1
        );
    }

    private static JdbcBimWorkerRemoteControlLedger ledger(
        FakeStore store,
        BimLwV2AttemptLifecyclePort lifecycle,
        BimWorkerAttemptAccessPort access,
        BimWorkerOpaqueTokenDeriver tokens
    ) {
        BimLwV2AttemptClaimPort claimPort = request -> List.of(
            new BimLwV2AttemptClaimPort.ClaimedAttempt(
                new BimLwV2AttemptClaim(22L, 11L, 1L, FENCE),
                "remote-node-lease",
                600
            )
        );
        return new JdbcBimWorkerRemoteControlLedger(
            store,
            claimPort,
            lifecycle,
            access,
            policy(),
            Clock.fixed(NOW, ZoneOffset.UTC),
            tokens
        );
    }

    private static JdbcBimWorkerRemoteControlLedger ledger(
        FakeStore store,
        BimLwV2AttemptLifecyclePort lifecycle,
        BimWorkerAttemptAccessPort access,
        BimWorkerOpaqueTokenDeriver tokens,
        BimWorkerPublicationCleanupStorePort publicationCleanup
    ) {
        BimLwV2AttemptClaimPort claimPort = request -> List.of(
            new BimLwV2AttemptClaimPort.ClaimedAttempt(
                new BimLwV2AttemptClaim(22L, 11L, 1L, FENCE),
                "remote-node-lease",
                600
            )
        );
        return new JdbcBimWorkerRemoteControlLedger(
            store,
            claimPort,
            lifecycle,
            access,
            policy(),
            Clock.fixed(NOW, ZoneOffset.UTC),
            tokens,
            publicationCleanup
        );
    }

    private static BimWorkerOpaqueTokenDeriver tokens() {
        return new BimWorkerOpaqueTokenDeriver(
            "remote-control-test-hmac-key-32-bytes-minimum"
                .getBytes(StandardCharsets.UTF_8)
        );
    }

    private static BimWorkerRemoteControlPolicy policy() {
        return new BimWorkerRemoteControlPolicy(
            "c".repeat(64),
            "sha256:" + "b".repeat(64),
            "3.4.7",
            "sha256:" + "e".repeat(64),
            "d".repeat(64),
            600
        );
    }

    private static BimWorkerAttemptContracts.SourceDescriptor source() {
        return new BimWorkerAttemptContracts.SourceDescriptor(
            opaque("bimsource_", '3'),
            opaque("bimproject_", '4'),
            opaque("bimmodel_", '5'),
            opaque("bimfile_", '6'),
            opaque("bimrevision_", '7'),
            "8".repeat(64),
            BimWorkerAttemptContracts.SourceFormat.IFC,
            1024L,
            "9".repeat(64),
            "application/ifc"
        );
    }

    private static BimWorkerProtocolV1.WorkerBinding binding() {
        return new BimWorkerProtocolV1.WorkerBinding(
            NODE,
            opaque("bimattempt_", '1'),
            1L,
            JdbcBimWorkerRemoteControlLedger.sha256(FENCE)
        );
    }

    private static BimWorkerAttemptAccessPort.AuthorizedAttempt authorized(
        BimWorkerProtocolV1.WorkerBinding binding
    ) {
        return new BimWorkerAttemptAccessPort.AuthorizedAttempt(
            22L,
            11L,
            503L,
            FENCE,
            "remote-node-lease",
            binding,
            source(),
            NOW.plusSeconds(600)
        );
    }

    private static BimWorkerNodeContracts.CapabilityReport capabilityReport(
        String buildDigest
    ) {
        return new BimWorkerNodeContracts.CapabilityReport(
            NODE,
            "1.0.0",
            buildDigest,
            "Windows 11 Pro",
            "26100",
            Set.of(BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE),
            List.of(),
            new BimWorkerNodeContracts.ResourceCapacity(
                16,
                24,
                64L * 1024 * 1024 * 1024,
                48L * 1024 * 1024 * 1024,
                1_000_000_000_000L,
                800_000_000_000L,
                0,
                1,
                2,
                2
            ),
            NOW
        );
    }

    private static BimLwV2AttemptLifecyclePort noOpLifecycle() {
        return new BimLwV2AttemptLifecyclePort() {
            @Override
            public void renewLease(
                BimLwV2AttemptClaim claim,
                String leaseOwner,
                long leaseSeconds
            ) {
            }

            @Override
            public void failOwnedAttempt(
                BimLwV2AttemptClaim claim,
                String leaseOwner,
                FailureDisposition disposition,
                String failureCode,
                String safeMessage
            ) {
            }

            @Override
            public void markOutcomeUnknown(BimLwV2AttemptClaim claim) {
            }
        };
    }

    private static BimWorkerProtocolV1.Metadata metadata() {
        return metadata(NOW);
    }

    private static BimWorkerProtocolV1.Metadata metadata(char requestId) {
        return new BimWorkerProtocolV1.Metadata(
            BimWorkerProtocolV1.VERSION,
            opaque("bimrequest_", requestId),
            NOW
        );
    }

    private static BimWorkerProtocolV1.Metadata metadata(Instant sentAt) {
        return new BimWorkerProtocolV1.Metadata(
            BimWorkerProtocolV1.VERSION,
            opaque("bimrequest_", '0'),
            sentAt
        );
    }

    private static String opaque(String prefix, char value) {
        return prefix + String.valueOf(value).repeat(64);
    }

    private static class FakeStore
        implements JdbcBimWorkerRemoteControlLedger.ControlStore {

        private JdbcBimWorkerRemoteControlLedger.BindingCommand lastBinding;
        private boolean failBinding;
        private String closedState;
        private String rotatedCredentialHash;
        private BimWorkerControlContracts.ServerAttemptStatus reportedTerminal;
        private Optional<JdbcBimWorkerRemoteControlLedger.RecoveryRecord>
            recoveryRecord = Optional.empty();
        private Instant recoveryNotBefore;
        private Instant recoveryLeaseExpiresAt;
        private final java.util.Map<String, ReplayState> replaysByRequest =
            new HashMap<>();
        private final java.util.Map<Long, ReplayState> replaysById =
            new HashMap<>();
        private long nextReplayId = 1L;
        private String nodeStatus = "ACTIVE";
        private BimWorkerControlContracts.DrainReason drainReason;
        private int cancelAcknowledgements;
        private String cancelCredentialHash;
        private boolean rejectCancellationBinding;
        private int terminalCleanupAuthorizations;
        private int terminalCleanupAcknowledgements;
        private String terminalAttemptCredentialHash;
        private String terminalCleanupCredentialHash;
        private JdbcBimWorkerRemoteControlLedger
            .TerminalCleanupAuthorizationRecord terminalCleanupAuthorization;
        private JdbcBimWorkerRemoteControlLedger.TerminalCleanupAckRecord
            terminalCleanupAcknowledgement;
        private JdbcBimWorkerRemoteControlLedger.AttemptProgressCommand
            lastProgress;

        @Override
        public Optional<JdbcBimWorkerRemoteControlLedger.RequestReservation>
            reserveRequest(
                JdbcBimWorkerRemoteControlLedger.RequestCommand command
            ) {
            ReplayState replay = replaysByRequest.get(command.requestId());
            if (replay == null) {
                if (!command.allowCreate()) return Optional.empty();
                replay = new ReplayState(nextReplayId++, command);
                replaysByRequest.put(command.requestId(), replay);
                replaysById.put(replay.replayId, replay);
                return Optional.of(
                    new JdbcBimWorkerRemoteControlLedger.RequestReservation(
                        replay.replayId,
                        false,
                        null,
                        null
                    )
                );
            }
            boolean exact = replay.command.nodePk() == command.nodePk()
                && replay.command.nodeHandle().equals(command.nodeHandle())
                && replay.command.requestId().equals(command.requestId())
                && replay.command.operation() == command.operation()
                && replay.command.requestDigest().equals(
                    command.requestDigest()
                );
            if (!exact) {
                throw new BimWorkerRemoteControlException(
                    com.zhuoyu.delivery.shared.contract.bimlw.worker
                        .BimWorkerErrorCode.REQUEST_REPLAYED,
                    "worker request identity was reused with different content"
                );
            }
            return Optional.of(
                new JdbcBimWorkerRemoteControlLedger.RequestReservation(
                    replay.replayId,
                    true,
                    replay.outcome,
                    replay.bindingId
                )
            );
        }

        @Override
        public void completeRequest(
            long replayId,
            String outcome,
            Long bindingId
        ) {
            ReplayState replay = replaysById.get(replayId);
            if (replay == null || replay.outcome != null) {
                throw new IllegalStateException(
                    "worker control request was already completed"
                );
            }
            replay.outcome = outcome;
            replay.bindingId = bindingId;
        }

        @Override
        public Optional<JdbcBimWorkerRemoteControlLedger.ClaimReplayRecord>
            loadClaimReplay(
                long bindingId,
                JdbcBimWorkerRemoteControlLedger.NodeRecord node,
                String requestId,
                String requestDigest
            ) {
            if (lastBinding == null || bindingId != 41L) {
                return Optional.empty();
            }
            return Optional.of(
                new JdbcBimWorkerRemoteControlLedger.ClaimReplayRecord(
                    bindingId,
                    1,
                    lastBinding.attemptHandle(),
                    lastBinding.credentialHash(),
                    lastBinding.fenceDigest(),
                    lastBinding.leaseEpoch(),
                    NOW,
                    NOW.plusSeconds(600)
                )
            );
        }

        @Override
        public JdbcBimWorkerRemoteControlLedger.NodeRecord requireNode(
            String nodeId
        ) {
            return new JdbcBimWorkerRemoteControlLedger.NodeRecord(
                9L,
                nodeId,
                nodeStatus,
                "WINDOWS_ONE_STOP",
                2
            );
        }

        @Override
        public boolean drainNode(
            JdbcBimWorkerRemoteControlLedger.NodeRecord node,
            BimWorkerControlContracts.NodeDrainRequest request,
            long replayId,
            Instant receivedAt
        ) {
            nodeStatus = "PAUSED";
            drainReason = request.reason();
            return true;
        }

        @Override
        public JdbcBimWorkerRemoteControlLedger.CancelAckRecord
            acknowledgeCancellation(
                JdbcBimWorkerRemoteControlLedger.CancelAckCommand command
            ) {
            if (rejectCancellationBinding) {
                throw new BimWorkerRemoteControlException(
                    com.zhuoyu.delivery.shared.contract.bimlw.worker
                        .BimWorkerErrorCode.ATTEMPT_BINDING_MISMATCH,
                    "worker cancellation binding is no longer valid"
                );
            }
            cancelAcknowledgements++;
            cancelCredentialHash = command.credentialHash();
            return new JdbcBimWorkerRemoteControlLedger.CancelAckRecord(
                41L,
                command.binding(),
                command.receiptHandle(),
                BimWorkerControlContracts.ServerAttemptStatus.CANCELED
            );
        }

        @Override
        public Optional<JdbcBimWorkerRemoteControlLedger.CancelAckRecord>
            loadCancellationAcknowledgement(
                long bindingId,
                JdbcBimWorkerRemoteControlLedger.CancelAckCommand command
            ) {
            if (cancelAcknowledgements != 1 || bindingId != 41L) {
                return Optional.empty();
            }
            return Optional.of(
                new JdbcBimWorkerRemoteControlLedger.CancelAckRecord(
                    41L,
                    command.binding(),
                    command.receiptHandle(),
                    BimWorkerControlContracts.ServerAttemptStatus.CANCELED
                )
            );
        }

        @Override
        public JdbcBimWorkerRemoteControlLedger
            .TerminalCleanupAuthorizationRecord authorizeTerminalCleanup(
                JdbcBimWorkerRemoteControlLedger
                    .TerminalCleanupAuthorizationCommand command
            ) {
            terminalCleanupAuthorizations++;
            terminalAttemptCredentialHash = command.attemptCredentialHash();
            terminalCleanupAuthorization = new JdbcBimWorkerRemoteControlLedger
                .TerminalCleanupAuthorizationRecord(
                    41L,
                    command.binding(),
                    command.authorizationHandle(),
                    BimWorkerControlContracts.ServerAttemptStatus.CANCELED,
                    command.issuedAt(),
                    command.expiresAt()
                );
            return terminalCleanupAuthorization;
        }

        @Override
        public Optional<JdbcBimWorkerRemoteControlLedger
            .TerminalCleanupAuthorizationRecord>
            loadTerminalCleanupAuthorization(
                long bindingId,
                JdbcBimWorkerRemoteControlLedger
                    .TerminalCleanupAuthorizationCommand command
            ) {
            return bindingId == 41L
                    && terminalCleanupAuthorization != null
                ? Optional.of(terminalCleanupAuthorization)
                : Optional.empty();
        }

        @Override
        public JdbcBimWorkerRemoteControlLedger.TerminalCleanupAckRecord
            acknowledgeTerminalCleanup(
                JdbcBimWorkerRemoteControlLedger.TerminalCleanupAckCommand
                    command
            ) {
            terminalCleanupAcknowledgements++;
            terminalCleanupCredentialHash = command.cleanupCredentialHash();
            terminalCleanupAcknowledgement = new JdbcBimWorkerRemoteControlLedger
                .TerminalCleanupAckRecord(
                    41L,
                    command.binding(),
                    command.authorizationHandle(),
                    command.receiptHandle(),
                    command.result()
                );
            return terminalCleanupAcknowledgement;
        }

        @Override
        public Optional<JdbcBimWorkerRemoteControlLedger
            .TerminalCleanupAckRecord> loadTerminalCleanupAcknowledgement(
                long bindingId,
                JdbcBimWorkerRemoteControlLedger.TerminalCleanupAckCommand
                    command
            ) {
            return bindingId == 41L && terminalCleanupAcknowledgement != null
                ? Optional.of(terminalCleanupAcknowledgement)
                : Optional.empty();
        }

        @Override
        public JdbcBimWorkerRemoteControlLedger.BoundRecord bind(
            JdbcBimWorkerRemoteControlLedger.BindingCommand command
        ) {
            if (failBinding) throw new IllegalStateException("binding failed");
            lastBinding = command;
            return new JdbcBimWorkerRemoteControlLedger.BoundRecord(
                41L,
                1,
                NOW,
                NOW.plusSeconds(600)
            );
        }

        @Override
        public void closeBinding(
            BimWorkerProtocolV1.WorkerBinding binding,
            String state,
            String reason
        ) {
            closedState = state;
        }

        @Override
        public void recordAttemptProgress(
            JdbcBimWorkerRemoteControlLedger.AttemptProgressCommand command
        ) {
            lastProgress = command;
        }

        @Override
        public Optional<JdbcBimWorkerRemoteControlLedger.RecoveryRecord>
            rotateRecoveryCredential(
                String nodeId,
                BimWorkerControlContracts.RecoveryCandidate candidate,
                String credentialHash,
                Instant receivedAt,
                Instant recoveryNotBefore,
                Instant recoveryLeaseExpiresAt
            ) {
            rotatedCredentialHash = credentialHash;
            this.recoveryNotBefore = recoveryNotBefore;
            this.recoveryLeaseExpiresAt = recoveryLeaseExpiresAt;
            return recoveryRecord;
        }

        @Override
        public BimWorkerControlContracts.ServerAttemptStatus
            authorizeTerminal(
                BimWorkerControlContracts.AttemptFinalReport report
            ) {
            return reportedTerminal;
        }

        private static final class ReplayState {
            private final long replayId;
            private final JdbcBimWorkerRemoteControlLedger.RequestCommand command;
            private String outcome;
            private Long bindingId;

            private ReplayState(
                long replayId,
                JdbcBimWorkerRemoteControlLedger.RequestCommand command
            ) {
                this.replayId = replayId;
                this.command = command;
            }
        }
    }

    private static final class RecordingLifecycle
        implements BimLwV2AttemptLifecyclePort {

        private BimLwV2AttemptClaim renewedClaim;
        private FailureDisposition failedDisposition;
        private String failureCode;

        @Override
        public void renewLease(
            BimLwV2AttemptClaim claim,
            String leaseOwner,
            long leaseSeconds
        ) {
            renewedClaim = claim;
        }

        @Override
        public void failOwnedAttempt(
            BimLwV2AttemptClaim claim,
            String leaseOwner,
            FailureDisposition disposition,
            String failureCode,
            String safeMessage
        ) {
            failedDisposition = disposition;
            this.failureCode = failureCode;
        }

        @Override
        public void markOutcomeUnknown(BimLwV2AttemptClaim claim) {
        }
    }

}
