package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.app.migration.M3y5a2V60MigrationPreflight;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerErrorCode;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerAttemptContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerNodeContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerPublicationContracts;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptClaimPort;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptLifecyclePort;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerAttemptAccessPort;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerOpaqueTokenDeriver;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerRequestReplayPort;
import com.zhuoyu.delivery.visualization.bimlw.transfer.control.BimWorkerRemoteControlException;
import com.zhuoyu.delivery.visualization.bimlw.transfer.control.BimWorkerRemoteControlPolicy;
import com.zhuoyu.delivery.visualization.bimlw.transfer.control.JdbcBimWorkerRemoteControlLedger;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.BimWorkerUploadLedgerRepository;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.BimWorkerUploadLedgerRepository.CreateUpload;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.BimWorkerUploadLedgerRepository.DecidePublication;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.BimWorkerUploadLedgerRepository.MemberDeclaration;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.BimWorkerUploadLedgerRepository.PreparePublication;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.BimWorkerUploadLedgerRepository.PublicationState;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.BimWorkerUploadLedgerRepository.ReservePart;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.BimWorkerUploadLedgerRepository.CommitPart;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.JdbcBimWorkerRequestReplayAdapter;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.JdbcBimWorkerUploadLedgerRepository;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.JdbcBimWorkerPublicationDecisionStoreAdapter;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.JdbcBimWorkerPublicationCleanupStoreAdapter;
import com.zhuoyu.delivery.visualization.bimlw.transfer.publication.BimWorkerPublicationCleanupException;
import com.zhuoyu.delivery.visualization.bimlw.transfer.publication.BimWorkerPublicationCleanupService;
import com.zhuoyu.delivery.visualization.bimlw.transfer.publication.BimWorkerPublicationDecisionStorePort;
import com.zhuoyu.delivery.visualization.bimlw.transfer.publication.BimWorkerPublicationDecisionStorePort.ReservationState;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.HexFormat;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class BimWorkerRemoteGatewayV92MysqlIntegrationTest {

    private static final String NODE = "bimnode_" + "a".repeat(64);
    private static final String ATTEMPT = "bimattempt_" + "b".repeat(64);
    private static final String COMMAND = "bimcmd_" + "c".repeat(64);
    private static final String BATCH = "bimbatch_" + "d".repeat(64);
    private static final String PREVIOUS_COMMAND =
        "bimcmd_" + "8".repeat(64);
    private static final String PREVIOUS_BATCH =
        "bimbatch_" + "7".repeat(64);
    private static final String SESSION = "bimupload_" + "e".repeat(64);
    private static final String SOURCE_CHECKSUM = "7".repeat(64);
    private static final long SOURCE_SIZE = 4096L;
    private static final String SOURCE_PHYSICAL_VERSION = "source-v1";
    private static final String FENCING_TOKEN = "6".repeat(64);
    private static final String FENCING_DIGEST =
        "e72bbd4d429ac914a8a6c5bd49632ff6b00d4fef42afb443f0b8047df06c85d2";
    private static final Instant EXPIRES = Instant.parse(
        "2030-08-08T10:00:00Z"
    );
    private static final Instant CLEANUP_NOW = Instant.parse(
        "2026-08-08T02:04:00Z"
    );
    private static final Instant CONTROL_NOW = Instant.parse(
        "2026-08-08T03:00:00Z"
    );
    private static final String CAPACITY_NODE =
        "bimnode_" + "b".repeat(64);
    private static final String CLAIM_FENCE = "8".repeat(64);
    private static final String CLAIM_FENCE_DIGEST =
        "b6014ac4130be89cbfa3f14daba903aadb0910531ecf3f783ca92e377f2b3287";

    @Test
    @EnabledIfEnvironmentVariable(
        named = "BIM_WORKER_V106_FRESH_URL",
        matches = ".+"
    )
    void freshV1ToV106AddsEmptyBackwardCompatibleAttemptProgress()
        throws Exception {
        String url = required("BIM_WORKER_V106_FRESH_URL");
        preflight(url);
        migrate(url, "106");
        assertProgressSchema(url);
    }

    @Test
    @EnabledIfEnvironmentVariable(
        named = "BIM_WORKER_V106_UPGRADE_URL",
        matches = ".+"
    )
    void v105ToV106PersistsOnlyFencedMonotonicProgress() throws Exception {
        String url = required("BIM_WORKER_V106_UPGRADE_URL");
        preflight(url);
        migrate(url, "105");
        seedTransportFixture(url);
        long attemptsBefore = queryLong(
            url,
            "SELECT COUNT(*) FROM visualization_bim_lw_attempts"
        );

        migrate(url, "106");

        assertProgressSchema(url);
        assertThat(queryLong(
            url,
            "SELECT COUNT(*) FROM visualization_bim_lw_attempts"
        )).isEqualTo(attemptsBefore);
        proveFencedMonotonicProgress(url);
    }

    @Test
    @EnabledIfEnvironmentVariable(
        named = "BIM_WORKER_V92_FRESH_URL",
        matches = ".+"
    )
    void freshV1ToV92CreatesOnlyTransportAndRecoveryLedgers()
        throws Exception {
        String url = required("BIM_WORKER_V92_FRESH_URL");
        preflight(url);
        migrate(url, "92");
        assertSchema(url);
    }

    @Test
    @EnabledIfEnvironmentVariable(
        named = "BIM_WORKER_V92_FORMAL_UPGRADE_URL",
        matches = ".+"
    )
    void formalV90ToV92AppliesFileDeliveryBeforeRemoteWorkerLedger()
        throws Exception {
        String url = required("BIM_WORKER_V92_FORMAL_UPGRADE_URL");
        migrate(url, "90");
        assertThat(queryLong(url, """
            SELECT COUNT(*) FROM information_schema.tables
            WHERE table_schema = DATABASE()
              AND table_name = 'data_file_delivery_cache_control'
            """)).isZero();

        migrate(url, "92");
        assertSchema(url);
        assertThat(queryLong(url, """
            SELECT COUNT(*) FROM information_schema.tables
            WHERE table_schema = DATABASE()
              AND table_name = 'data_file_delivery_cache_control'
            """)).isEqualTo(1L);
        assertThat(queryLong(url, """
            SELECT COUNT(*) FROM flyway_schema_history
            WHERE version IN ('91', '92') AND success = 1
            """)).isEqualTo(2L);
    }

    @Test
    @EnabledIfEnvironmentVariable(
        named = "BIM_WORKER_V92_UPGRADE_URL",
        matches = ".+"
    )
    void v91ToV92PreservesUploadAndRemoteWorkerLedgersAcrossInstances()
        throws Exception {
        String url = required("BIM_WORKER_V92_UPGRADE_URL");
        migrate(url, "91");
        String frozenChecksums = queryString(url, """
            SELECT GROUP_CONCAT(CONCAT(version, ':', checksum)
                ORDER BY CAST(version AS UNSIGNED) SEPARATOR ',')
            FROM flyway_schema_history
            WHERE version BETWEEN '67' AND '91' AND success = 1
            """);
        long uploadLedgerTables = queryLong(url, """
            SELECT COUNT(*) FROM information_schema.tables
            WHERE table_schema = DATABASE()
              AND table_name LIKE 'data_file_upload_%'
            """);
        assertThat(uploadLedgerTables).isEqualTo(4L);

        migrate(url, "92");
        assertSchema(url);
        assertThat(queryString(url, """
            SELECT GROUP_CONCAT(CONCAT(version, ':', checksum)
                ORDER BY CAST(version AS UNSIGNED) SEPARATOR ',')
            FROM flyway_schema_history
            WHERE version BETWEEN '67' AND '91' AND success = 1
            """)).isEqualTo(frozenChecksums);
        assertThat(queryLong(url, """
            SELECT COUNT(*) FROM information_schema.tables
            WHERE table_schema = DATABASE()
              AND table_name LIKE 'data_file_upload_%'
            """)).isEqualTo(uploadLedgerTables);

        seedTransportFixture(url);
        proveGlobalReplay(url);
        proveSerializedControlClaimAndReplay(url);
        proveRestartSafeUploadAndPublication(url);
    }

    private static void proveGlobalReplay(String url) throws Exception {
        var first = new JdbcBimWorkerRequestReplayAdapter(
            named(url), Duration.ofHours(24)
        );
        var second = new JdbcBimWorkerRequestReplayAdapter(
            named(url), Duration.ofHours(24)
        );
        var request = new BimWorkerRequestReplayPort.Request(
            NODE,
            "bimrequest_" + "f".repeat(64),
            BimWorkerRequestReplayPort.Operation.SOURCE_EXPORT_TICKET,
            Instant.parse("2026-08-08T01:00:00Z"),
            Instant.parse("2026-08-08T01:00:01Z")
        );
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Future<Boolean> one = pool.submit(() -> {
                start.await();
                return first.consume(request);
            });
            Future<Boolean> two = pool.submit(() -> {
                start.await();
                return second.consume(request);
            });
            start.countDown();
            assertThat(List.of(one.get(), two.get()))
                .containsExactlyInAnyOrder(true, false);
        }
        assertThat(new JdbcBimWorkerRequestReplayAdapter(
            named(url), Duration.ofHours(24)
        ).consume(request)).isFalse();
    }

    private static void proveSerializedControlClaimAndReplay(String url)
        throws Exception {
        AtomicInteger claimCalls = new AtomicInteger();
        BimLwV2AttemptClaimPort claims = request -> {
            claimCalls.incrementAndGet();
            return List.of(new BimLwV2AttemptClaimPort.ClaimedAttempt(
                new BimLwV2AttemptClaim(
                    702L,
                    502L,
                    1L,
                    CLAIM_FENCE
                ),
                "remote-capacity-owner",
                600
            ));
        };
        BimWorkerAttemptAccessPort access = request ->
            new BimWorkerAttemptAccessPort.AuthorizedAttempt(
                702L,
                502L,
                105L,
                CLAIM_FENCE,
                "remote-capacity-owner",
                request.binding(),
                controlSource(),
                Instant.parse("2030-08-08T11:00:00Z")
            );
        BimWorkerRemoteControlPolicy policy = controlPolicy();
        BimWorkerOpaqueTokenDeriver tokens = controlTokens();
        JdbcBimWorkerRemoteControlLedger first = controlLedger(
            url,
            claims,
            access,
            policy,
            Clock.fixed(CONTROL_NOW, ZoneOffset.UTC),
            tokens
        );
        JdbcBimWorkerRemoteControlLedger second = controlLedger(
            url,
            claims,
            access,
            policy,
            Clock.fixed(CONTROL_NOW, ZoneOffset.UTC),
            tokens
        );
        var requestOne = controlClaimRequest('c', 1);
        var requestTwo = controlClaimRequest('d', 1);
        CountDownLatch start = new CountDownLatch(1);
        List<java.util.Optional<
            com.zhuoyu.delivery.visualization.bimlw.transfer.control
                .BimWorkerRemoteControlLedgerPort.ClaimedWork
        >> results;
        try (var pool = Executors.newFixedThreadPool(2)) {
            Future<java.util.Optional<
                com.zhuoyu.delivery.visualization.bimlw.transfer.control
                    .BimWorkerRemoteControlLedgerPort.ClaimedWork
            >> one = pool.submit(() -> {
                start.await();
                return first.claim(requestOne);
            });
            Future<java.util.Optional<
                com.zhuoyu.delivery.visualization.bimlw.transfer.control
                    .BimWorkerRemoteControlLedgerPort.ClaimedWork
            >> two = pool.submit(() -> {
                start.await();
                return second.claim(requestTwo);
            });
            start.countDown();
            results = List.of(one.get(), two.get());
        }

        assertThat(results.stream().filter(java.util.Optional::isPresent)
            .count()).isEqualTo(1L);
        assertThat(results.stream().filter(java.util.Optional::isEmpty)
            .count()).isEqualTo(1L);
        assertThat(claimCalls).hasValue(1);
        assertThat(queryLong(url, """
            SELECT COUNT(*)
            FROM visualization_bim_worker_attempt_bindings binding
            JOIN visualization_bim_worker_nodes node
              ON node.id = binding.node_id
            WHERE node.node_handle = '""" + CAPACITY_NODE + "'" + """
              AND binding.state = 'ACTIVE'
              AND binding.lease_expires_at > '2026-08-08 03:00:00'
            """)).isEqualTo(1L);

        int claimedIndex = results.get(0).isPresent() ? 0 : 1;
        var originalRequest = claimedIndex == 0 ? requestOne : requestTwo;
        var firstClaim = results.get(claimedIndex).orElseThrow();
        JdbcBimWorkerRemoteControlLedger restarted = controlLedger(
            url,
            claims,
            access,
            policy,
            Clock.fixed(CONTROL_NOW.plusSeconds(600), ZoneOffset.UTC),
            tokens
        );
        var replay = restarted.claim(originalRequest).orElseThrow();
        assertThat(replay.attempt().attemptHandle())
            .isEqualTo(firstClaim.attempt().attemptHandle());
        assertThat(replay.attempt().attemptCredential())
            .isEqualTo(firstClaim.attempt().attemptCredential());
        assertThat(claimCalls).hasValue(1);

        var drifted = new BimWorkerControlContracts.AttemptClaimRequest(
            originalRequest.metadata(),
            originalRequest.nodeId(),
            originalRequest.agentBuildDigest(),
            originalRequest.capabilities(),
            originalRequest.availableRvtSlots(),
            2
        );
        assertThatThrownBy(() -> restarted.claim(drifted))
            .isInstanceOf(BimWorkerRemoteControlException.class)
            .extracting(failure ->
                ((BimWorkerRemoteControlException) failure).code()
            )
            .isEqualTo(BimWorkerErrorCode.REQUEST_REPLAYED);

        String storedHash = queryString(url, """
            SELECT credential_hash
            FROM visualization_bim_worker_attempt_bindings
            WHERE attempt_handle = '"""
                + firstClaim.attempt().attemptHandle() + "'" + """
            """);
        assertThat(storedHash)
            .isEqualTo(sha256(firstClaim.attempt().attemptCredential()))
            .isNotEqualTo(firstClaim.attempt().attemptCredential());
        assertThat(queryLong(url, """
            SELECT COUNT(*)
            FROM visualization_bim_worker_request_replays
            WHERE node_id = 903
              AND operation = 'ATTEMPT_CLAIM'
              AND request_digest REGEXP '^[0-9a-f]{64}$'
              AND control_outcome IN ('CLAIMED', 'NO_WORK')
            """)).isEqualTo(2L);

        proveIndependentTerminalCleanup(url, firstClaim.attempt());
    }

    private static void proveIndependentTerminalCleanup(
        String url,
        BimWorkerAttemptContracts.ClaimedAttempt attempt
    ) throws Exception {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource(url));
        assertThat(jdbc.update("""
            UPDATE visualization_bim_lw_attempts
            SET status = 'CANCELED', finished_at = UTC_TIMESTAMP(6)
            WHERE id = 702 AND job_id = 502 AND status = 'RUNNING'
            """)).isEqualTo(1);
        BimWorkerProtocolV1.WorkerBinding binding =
            new BimWorkerProtocolV1.WorkerBinding(
                attempt.nodeId(),
                attempt.attemptHandle(),
                attempt.leaseEpoch(),
                attempt.fencingTokenDigest()
            );
        JdbcBimWorkerRemoteControlLedger ledger = controlLedger(
            url,
            request -> List.of(),
            request -> {
                throw new AssertionError(
                    "terminal cleanup must not reuse active attempt access"
                );
            },
            controlPolicy(),
            Clock.fixed(CONTROL_NOW, ZoneOffset.UTC),
            controlTokens()
        );
        var authorizationRequest = new BimWorkerControlContracts
            .AttemptTerminalCleanupAuthorizationRequest(
                controlMetadata('0'),
                binding,
                attempt.attemptCredential()
            );
        var issued = ledger.authorizeTerminalCleanup(authorizationRequest);
        var replayed = controlLedger(
            url,
            request -> List.of(),
            request -> {
                throw new AssertionError(
                    "terminal cleanup replay must not authorize active access"
                );
            },
            controlPolicy(),
            Clock.fixed(CONTROL_NOW.plusSeconds(30), ZoneOffset.UTC),
            controlTokens()
        ).authorizeTerminalCleanup(authorizationRequest);
        assertThat(replayed.authorizationHandle())
            .isEqualTo(issued.authorizationHandle());
        assertThat(replayed.cleanupCredential())
            .isEqualTo(issued.cleanupCredential());
        assertThat(queryLong(url, """
            SELECT COUNT(*)
            FROM visualization_bim_worker_terminal_cleanup_authorizations
            WHERE state = 'ISSUED' AND terminal_status = 'CANCELED'
            """)).isEqualTo(1L);
        assertThat(queryString(url, """
            SELECT cleanup_credential_hash
            FROM visualization_bim_worker_terminal_cleanup_authorizations
            """)).isEqualTo(sha256(issued.cleanupCredential()));

        var acknowledgement = new BimWorkerControlContracts
            .AttemptTerminalCleanupAcknowledgement(
                controlMetadata('1'),
                binding,
                issued.authorizationHandle(),
                issued.cleanupCredential(),
                BimWorkerControlContracts.AttemptCleanupResult.DELETED,
                null,
                null,
                "b".repeat(64),
                CONTROL_NOW.plusSeconds(1)
            );
        var accepted = ledger.acknowledgeTerminalCleanup(acknowledgement);
        var ackReplay = controlLedger(
            url,
            request -> List.of(),
            request -> {
                throw new AssertionError(
                    "terminal cleanup ack replay must not authorize active access"
                );
            },
            controlPolicy(),
            Clock.fixed(CONTROL_NOW.plusSeconds(30), ZoneOffset.UTC),
            controlTokens()
        ).acknowledgeTerminalCleanup(acknowledgement);
        assertThat(ackReplay.receiptHandle())
            .isEqualTo(accepted.receiptHandle());
        assertThat(queryLong(url, """
            SELECT COUNT(*)
            FROM visualization_bim_worker_terminal_cleanup_acknowledgements
            WHERE result = 'DELETED'
            """)).isEqualTo(1L);
        assertThat(queryLong(url, """
            SELECT COUNT(*)
            FROM visualization_bim_worker_terminal_cleanup_authorizations
            WHERE state = 'ACKNOWLEDGED'
            """)).isEqualTo(1L);
        assertThat(queryLong(url, """
            SELECT COUNT(*)
            FROM visualization_bim_worker_upload_publications
            WHERE job_id = 502 AND attempt_id = 702
            """)).isZero();
    }

    private static JdbcBimWorkerRemoteControlLedger controlLedger(
        String url,
        BimLwV2AttemptClaimPort claims,
        BimWorkerAttemptAccessPort access,
        BimWorkerRemoteControlPolicy policy,
        Clock clock,
        BimWorkerOpaqueTokenDeriver tokens
    ) {
        DriverManagerDataSource source = dataSource(url);
        NamedParameterJdbcTemplate jdbc = new NamedParameterJdbcTemplate(
            source
        );
        return new JdbcBimWorkerRemoteControlLedger(
            jdbc,
            claims,
            noOpControlLifecycle(),
            access,
            policy,
            clock,
            tokens,
            new JdbcBimWorkerPublicationDecisionStoreAdapter(
                jdbc,
                new DataSourceTransactionManager(source),
                () -> {
                    throw new AssertionError(
                        "control recovery must reconcile without reserving"
                    );
                }
            )
        );
    }

    private static BimLwV2AttemptLifecyclePort noOpControlLifecycle() {
        return new BimLwV2AttemptLifecyclePort() {
            @Override
            public void renewLease(
                BimLwV2AttemptClaim claim,
                String leaseOwner,
                long leaseSeconds
            ) { }

            @Override
            public void failOwnedAttempt(
                BimLwV2AttemptClaim claim,
                String leaseOwner,
                FailureDisposition disposition,
                String failureCode,
                String safeMessage
            ) { }

            @Override
            public void markOutcomeUnknown(BimLwV2AttemptClaim claim) { }
        };
    }

    private static BimWorkerRemoteControlPolicy controlPolicy() {
        return new BimWorkerRemoteControlPolicy(
            "c".repeat(64),
            "sha256:" + "b".repeat(64),
            "3.4.7",
            "sha256:" + "e".repeat(64),
            "d".repeat(64),
            600
        );
    }

    private static BimWorkerOpaqueTokenDeriver controlTokens() {
        return new BimWorkerOpaqueTokenDeriver(
            "v91-remote-control-replay-key-32-bytes"
                .getBytes(StandardCharsets.UTF_8)
        );
    }

    private static BimWorkerControlContracts.AttemptClaimRequest
        controlClaimRequest(char digit, int availableIfcSlots) {
        return new BimWorkerControlContracts.AttemptClaimRequest(
            new BimWorkerProtocolV1.Metadata(
                BimWorkerProtocolV1.VERSION,
                "bimrequest_" + Character.toString(digit).repeat(64),
                CONTROL_NOW
            ),
            CAPACITY_NODE,
            "c".repeat(64),
            List.of(BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE),
            0,
            availableIfcSlots
        );
    }

    private static BimWorkerProtocolV1.Metadata controlMetadata(char digit) {
        return new BimWorkerProtocolV1.Metadata(
            BimWorkerProtocolV1.VERSION,
            "bimrequest_" + Character.toString(digit).repeat(64),
            CONTROL_NOW
        );
    }

    private static BimWorkerAttemptContracts.SourceDescriptor controlSource() {
        return new BimWorkerAttemptContracts.SourceDescriptor(
            "bimsource_" + "1".repeat(64),
            "bimproject_" + "2".repeat(64),
            "bimmodel_" + "3".repeat(64),
            "bimfile_" + "4".repeat(64),
            "bimrevision_" + "5".repeat(64),
            "6".repeat(64),
            BimWorkerAttemptContracts.SourceFormat.IFC,
            SOURCE_SIZE,
            SOURCE_CHECKSUM,
            "application/x-step"
        );
    }

    private static void proveRestartSafeUploadAndPublication(String url)
        throws Exception {
        var first = uploads(url);
        var second = uploads(url);
        CreateUpload command = uploadCommand();
        CountDownLatch start = new CountDownLatch(1);
        long firstId;
        long secondId;
        try (var pool = Executors.newFixedThreadPool(2)) {
            Future<Long> one = pool.submit(() -> {
                start.await();
                return first.createOrLoad(command).sessionId();
            });
            Future<Long> two = pool.submit(() -> {
                start.await();
                return second.createOrLoad(command).sessionId();
            });
            start.countDown();
            firstId = one.get();
            secondId = two.get();
        }
        assertThat(firstId).isEqualTo(secondId);
        assertThat(queryLong(url, """
            SELECT COUNT(*) FROM visualization_bim_worker_upload_sessions
            WHERE command_handle = '""" + COMMAND + "'" + """
            """)).isEqualTo(1L);

        JdbcBimWorkerUploadLedgerRepository restarted = uploads(url);
        var recovered = restarted.findByCommand(COMMAND).orElseThrow();
        assertThat(recovered.members()).hasSize(9);
        assertThat(recovered.credentialHash()).isEqualTo("1".repeat(64));

        for (int index = 0; index < recovered.members().size(); index++) {
            var member = restarted.findByCommand(COMMAND).orElseThrow()
                .members().get(index);
            String receipt = "bimpart_" + Integer.toHexString(index + 1)
                .repeat(64).substring(0, 64);
            var reserved = restarted.reservePart(new ReservePart(
                COMMAND,
                member.slotCode(),
                0L,
                member.rowVersion(),
                1,
                0L,
                1,
                digestFor(index),
                true,
                receipt
            ));
            if (index == 0) {
                String lostResponseRetryReceipt = "bimpart_"
                    + "f".repeat(64);
                var replayed = restarted.reservePart(new ReservePart(
                    COMMAND,
                    member.slotCode(),
                    0L,
                    member.rowVersion(),
                    1,
                    0L,
                    1,
                    digestFor(index),
                    true,
                    lostResponseRetryReceipt
                ));
                assertThat(replayed.receiptHandle()).isEqualTo(receipt);
                assertThat(queryLong(url, ("""
                    SELECT COUNT(*)
                    FROM visualization_bim_worker_upload_parts
                    WHERE session_id = %d
                      AND slot_code = '%s'
                      AND part_number = 1
                    """).formatted(
                        recovered.sessionId(), member.slotCode()
                    ))).isEqualTo(1L);
            }
            restarted.commitPart(new CommitPart(
                COMMAND,
                member.slotCode(),
                1,
                receipt,
                reserved.rowVersion(),
                member.rowVersion()
            ));
        }
        var verified = restarted.markBatchVerified(COMMAND, 0L);
        assertThat(verified.rowVersion()).isEqualTo(1L);
        assertThat(verified.members())
            .allMatch(member -> member.state()
                == BimWorkerUploadLedgerRepository.MemberState.VERIFIED);

        String candidateDigest = "2".repeat(64);
        var pending = restarted.preparePublication(new PreparePublication(
            COMMAND,
            BATCH,
            candidateDigest,
            verified.rowVersion()
        ));
        assertThat(pending.state()).isEqualTo(PublicationState.PENDING);
        String publisher = "bimpublisher_" + "7".repeat(64);
        var firstDecisionStore = decisions(
            url,
            () -> "bimpubreservation_" + "8".repeat(64)
        );
        var secondDecisionStore = decisions(
            url,
            () -> "bimpubreservation_" + "9".repeat(64)
        );
        var reserveCommand = new
            BimWorkerPublicationDecisionStorePort.ReserveCommand(
                COMMAND,
                BATCH,
                candidateDigest,
                publisher,
                Instant.parse("2026-08-08T02:00:00Z"),
                Instant.parse("2026-08-08T02:05:00Z")
            );
        CountDownLatch reserveStart = new CountDownLatch(1);
        List<BimWorkerPublicationDecisionStorePort.Reservation> reservations;
        try (var pool = Executors.newFixedThreadPool(2)) {
            Future<BimWorkerPublicationDecisionStorePort.Reservation> one =
                pool.submit(() -> {
                    reserveStart.await();
                    return firstDecisionStore.reserve(reserveCommand);
                });
            Future<BimWorkerPublicationDecisionStorePort.Reservation> two =
                pool.submit(() -> {
                    reserveStart.await();
                    return secondDecisionStore.reserve(reserveCommand);
                });
            reserveStart.countDown();
            reservations = List.of(one.get(), two.get());
        }
        assertThat(reservations.stream().map(
            BimWorkerPublicationDecisionStorePort.Reservation::state
        )).containsExactlyInAnyOrder(
            ReservationState.ACQUIRED,
            ReservationState.IN_PROGRESS
        );
        String firstReservation = reservations.stream()
            .filter(value -> value.state() == ReservationState.ACQUIRED)
            .findFirst().orElseThrow().reservationHandle();
        var unknown = firstDecisionStore.outcomeUnknown(
            new BimWorkerPublicationDecisionStorePort.Transition(
                COMMAND, BATCH, candidateDigest, publisher,
                firstReservation,
                Instant.parse("2026-08-08T02:01:00Z"),
                "PUBLICATION_OUTCOME_UNKNOWN"
            )
        );
        assertThat(unknown.state()).isEqualTo(
            BimWorkerPublicationDecisionStorePort.DecisionState.OUTCOME_UNKNOWN
        );

        seedReadyEvidence(url);
        proveReadyStatusAndOneTimeCleanup(url);

        var afterUnknown = decisions(
            url,
            () -> {
                throw new AssertionError(
                    "durable READY must reconcile without a new reservation"
                );
            }
        );
        var reconciled = afterUnknown.resolve(
            new BimWorkerPublicationDecisionStorePort.ResolveQuery(
                COMMAND,
                BATCH
            )
        ).orElseThrow();
        assertThat(reconciled.state()).isEqualTo(
            BimWorkerPublicationDecisionStorePort.DecisionState.ACCEPTED
        );
        var lateAccept = firstDecisionStore.accepted(
            new BimWorkerPublicationDecisionStorePort.Transition(
                COMMAND, BATCH, candidateDigest, publisher,
                firstReservation,
                Instant.parse("2026-08-08T02:02:00Z"),
                "REMOTE_CANDIDATE_ACCEPTED"
            )
        );
        assertThat(lateAccept.state()).isEqualTo(
            BimWorkerPublicationDecisionStorePort.DecisionState.ACCEPTED
        );
        assertThat(decisions(url, () -> {
            throw new AssertionError("terminal decision must not allocate");
        }).reserve(reserveCommand).state()).isEqualTo(
            ReservationState.ACCEPTED
        );
        JdbcBimWorkerUploadLedgerRepository afterRestart = uploads(url);
        assertThat(afterRestart.findByCommand(COMMAND).orElseThrow().state())
            .isEqualTo(BimWorkerUploadLedgerRepository.UploadState.ACCEPTED);
        assertThat(queryLong(url, """
            SELECT COUNT(*)
            FROM visualization_bim_worker_upload_publications
            WHERE command_handle = '""" + COMMAND + "'" + """
              AND state = 'ACCEPTED'
              AND artifact_set_id = 9901
              AND publication_handle REGEXP '^bimpublication_[0-9a-f]{64}$'
              AND safe_reason_code = 'REMOTE_READY_RECONCILED'
            """)).isEqualTo(1L);

        assertThatThrownBy(() -> afterRestart.createOrLoad(new CreateUpload(
            command.jobId(), command.attemptId(), command.projectId(),
            command.nodeHandle(), command.attemptHandle(),
            command.leaseEpoch(), command.fencingTokenDigest(),
            command.sessionHandle(), command.credentialHash(),
            command.batchHandle(), command.commandHandle(),
            "9".repeat(64), command.expiresAt(), command.members()
        )))
            .isInstanceOf(
                BimWorkerUploadLedgerRepository.LedgerConflictException.class
            );
    }

    private static void proveReadyStatusAndOneTimeCleanup(String url)
        throws Exception {
        BimWorkerProtocolV1.WorkerBinding binding = workerBinding();
        var firstProcess = cleanup(url);
        var statusRequest = new
            BimWorkerPublicationContracts.PublicationStatusRequest(
                metadata('7'),
                binding
            );

        var reconciled = decisions(url, () -> {
            throw new AssertionError(
                "durable READY reconciliation must not reserve again"
            );
        }).reconcileAttempt(
            new BimWorkerPublicationDecisionStorePort.AttemptResolveQuery(
                ATTEMPT,
                NODE,
                binding
            ),
            CLEANUP_NOW
        ).orElseThrow();
        assertThat(reconciled.state()).isEqualTo(
            BimWorkerPublicationDecisionStorePort.DecisionState.ACCEPTED
        );

        var status = firstProcess.status(COMMAND, statusRequest, NODE);
        assertThat(status.state()).isEqualTo(
            BimWorkerPublicationContracts.PublicationState.READY_PUBLISHED
        );
        assertThat(status.publicationHandle())
            .matches("^bimpublication_[0-9a-f]{64}$");
        assertThat(status.batchHandle()).isEqualTo(BATCH);
        assertThat(status.artifactSetDigest()).isEqualTo("3".repeat(64));

        expireWorkerLease(url);

        var recoveredAfterLeaseExpiry = cleanup(url).status(
            COMMAND,
            statusRequest,
            NODE
        );
        assertThat(recoveredAfterLeaseExpiry.state()).isEqualTo(
            BimWorkerPublicationContracts.PublicationState.READY_PUBLISHED
        );
        assertThat(recoveredAfterLeaseExpiry.publicationHandle())
            .isEqualTo(status.publicationHandle());

        pauseWorkerNode(url);
        var recoveryAuthorization = recoverPublishedCleanup(url, binding, '6');
        var authorization = new
            BimWorkerPublicationContracts.CleanupAuthorization(
                recoveryAuthorization.authorizationHandle(),
                recoveryAuthorization.cleanupCredential(),
                recoveryAuthorization.binding(),
                recoveryAuthorization.publicationHandle(),
                recoveryAuthorization.batchHandle(),
                recoveryAuthorization.artifactSetDigest(),
                recoveryAuthorization.issuedAt(),
                recoveryAuthorization.expiresAt()
        );

        var pausedStatus = cleanup(url).status(COMMAND, statusRequest, NODE);
        assertThat(pausedStatus.state()).isEqualTo(
            BimWorkerPublicationContracts.PublicationState.READY_PUBLISHED
        );
        assertThat(pausedStatus.publicationHandle())
            .isEqualTo(status.publicationHandle());

        assertThat(authorization.publicationHandle())
            .isEqualTo(status.publicationHandle());
        assertThat(authorization.cleanupCredential())
            .matches("^bimcleanup_[0-9a-f]{64}$");
        assertThat(queryString(url, """
            SELECT cleanup_credential_hash
            FROM visualization_bim_worker_cleanup_authorizations
            """)).isEqualTo(sha256(authorization.cleanupCredential()));

        var recoveredAuthorization = recoverPublishedCleanup(url, binding, '8');
        assertThat(recoveredAuthorization.authorizationHandle())
            .isEqualTo(authorization.authorizationHandle());
        assertThat(recoveredAuthorization.cleanupCredential())
            .isEqualTo(authorization.cleanupCredential());
        assertThat(queryLong(url, """
            SELECT COUNT(*)
            FROM visualization_bim_worker_cleanup_authorizations
            """)).isEqualTo(1L);

        Instant firstIssuedAt = CLEANUP_NOW.minus(Duration.ofMinutes(20));
        forceExpireCleanupAuthorization(url, firstIssuedAt);
        Instant renewalNow = CLEANUP_NOW.plusSeconds(1);
        var renewedAuthorization = cleanup(url, renewalNow).authorize(
            ATTEMPT,
            new BimWorkerPublicationContracts.PublicationStatusRequest(
                metadata('4'),
                binding
            ),
            NODE
        );
        assertThat(renewedAuthorization.authorizationHandle())
            .isNotEqualTo(authorization.authorizationHandle());
        assertThat(renewedAuthorization.issuedAt()).isEqualTo(firstIssuedAt);
        assertThat(renewedAuthorization.expiresAt())
            .isEqualTo(renewalNow.plus(Duration.ofMinutes(10)));

        var renewedReplay = cleanup(url).authorize(
            ATTEMPT,
            new BimWorkerPublicationContracts.PublicationStatusRequest(
                metadata('9'),
                binding
            ),
            NODE
        );
        assertThat(renewedReplay.authorizationHandle())
            .isEqualTo(renewedAuthorization.authorizationHandle());
        assertThat(renewedReplay.cleanupCredential())
            .isEqualTo(renewedAuthorization.cleanupCredential());

        var changedBinding = new BimWorkerProtocolV1.WorkerBinding(
            NODE,
            ATTEMPT,
            binding.leaseEpoch(),
            "9".repeat(64)
        );
        assertThatThrownBy(() -> cleanup(url).authorize(
            ATTEMPT,
            new BimWorkerPublicationContracts.PublicationStatusRequest(
                metadata('8'),
                changedBinding
            ),
            NODE
        )).isInstanceOf(BimWorkerPublicationCleanupException.class);
        assertThat(queryLong(url, """
            SELECT COUNT(*)
            FROM visualization_bim_worker_cleanup_authorizations
            """)).isEqualTo(1L);

        var acknowledgementRequest = cleanupAcknowledgement(
            binding,
            renewedAuthorization,
            BimWorkerPublicationContracts.CleanupResult.DELETED
        );
        var restartedProcess = cleanup(url);
        var accepted = restartedProcess.acknowledge(
            ATTEMPT,
            acknowledgementRequest,
            NODE
        );
        var replay = cleanup(url).acknowledge(
            ATTEMPT,
            acknowledgementRequest,
            NODE
        );
        assertThat(replay.receiptHandle()).isEqualTo(accepted.receiptHandle());
        assertThat(replay.result()).isEqualTo(
            BimWorkerPublicationContracts.CleanupResult.DELETED
        );
        assertThat(queryLong(url, """
            SELECT COUNT(*)
            FROM visualization_bim_worker_cleanup_authorizations
            WHERE state = 'ACKNOWLEDGED'
            """)).isEqualTo(1L);
        assertThat(queryLong(url, """
            SELECT COUNT(*)
            FROM visualization_bim_worker_cleanup_acknowledgements
            WHERE state = 'ACCEPTED' AND result = 'DELETED'
            """)).isEqualTo(1L);
        assertThat(queryLong(url, """
            SELECT COUNT(*)
            FROM visualization_bim_worker_attempt_bindings
            WHERE attempt_handle = '%s'
              AND state = 'REVOKED'
              AND revocation_reason_code =
                  'PUBLICATION_CLEANUP_ACKNOWLEDGED'
            """.formatted(ATTEMPT))).isEqualTo(1L);

        var changedReplay = cleanupAcknowledgement(
            binding,
            renewedAuthorization,
            BimWorkerPublicationContracts.CleanupResult.ALREADY_ABSENT
        );
        assertThatThrownBy(() -> cleanup(url).acknowledge(
            ATTEMPT,
            changedReplay,
            NODE
        ))
            .isInstanceOf(BimWorkerPublicationCleanupException.class)
            .extracting(error ->
                ((BimWorkerPublicationCleanupException) error).code()
            )
            .isEqualTo(BimWorkerErrorCode.CLEANUP_ACK_REPLAYED);

        assertThatThrownBy(() -> cleanup(url).status(
            COMMAND,
            statusRequest,
            "bimnode_" + "9".repeat(64)
        ))
            .isInstanceOf(BimWorkerPublicationCleanupException.class)
            .extracting(error ->
                ((BimWorkerPublicationCleanupException) error).code()
            )
            .isEqualTo(BimWorkerErrorCode.ATTEMPT_BINDING_MISMATCH);
    }

    private static BimWorkerControlContracts.RecoveryCleanupAuthorization
        recoverPublishedCleanup(
            String url,
            BimWorkerProtocolV1.WorkerBinding binding,
            char requestSeed
        ) {
        JdbcBimWorkerRemoteControlLedger ledger = controlLedger(
            url,
            request -> List.of(),
            request -> {
                throw new AssertionError(
                    "published cleanup recovery must not authorize active access"
                );
            },
            controlPolicy(),
            Clock.fixed(CLEANUP_NOW, ZoneOffset.UTC),
            controlTokens()
        );
        var request = new BimWorkerControlContracts.AttemptRecoveryRequest(
            metadata(requestSeed),
            NODE,
            List.of(new BimWorkerControlContracts.RecoveryCandidate(
                binding,
                BimWorkerControlContracts.LocalAttemptPhase.CLEANING,
                "f".repeat(64),
                CLEANUP_NOW.minusSeconds(1)
            ))
        );
        var decisions = ledger.recover(request);
        assertThat(decisions).hasSize(1);
        var decision = decisions.getFirst();
        assertThat(decision.action()).isEqualTo(
            BimWorkerControlContracts.RecoveryAction
                .REQUEST_CLEANUP_AUTHORIZATION
        );
        assertThat(decision.cleanupAuthorization()).isNotNull();
        return decision.cleanupAuthorization();
    }

    private static void expireWorkerLease(String url) throws Exception {
        try (
            Connection connection = connection(url);
            PreparedStatement update = connection.prepareStatement("""
                UPDATE visualization_bim_worker_attempt_bindings
                SET lease_expires_at = '2026-08-08 02:03:59.000000'
                WHERE attempt_handle = ?
                """)
        ) {
            update.setString(1, ATTEMPT);
            assertThat(update.executeUpdate()).isEqualTo(1);
        }
    }

    private static void pauseWorkerNode(String url) throws Exception {
        try (
            Connection connection = connection(url);
            PreparedStatement update = connection.prepareStatement("""
                UPDATE visualization_bim_worker_nodes
                SET status = 'PAUSED'
                WHERE node_handle = ? AND status = 'ACTIVE'
                """)
        ) {
            update.setString(1, NODE);
            assertThat(update.executeUpdate()).isEqualTo(1);
        }
    }

    private static void forceExpireCleanupAuthorization(
        String url,
        Instant firstIssuedAt
    ) throws Exception {
        try (
            Connection connection = connection(url);
            PreparedStatement update = connection.prepareStatement("""
                UPDATE visualization_bim_worker_cleanup_authorizations
                SET issued_at = ?, expires_at = ?
                WHERE state = 'ISSUED'
                """)
        ) {
            update.setTimestamp(1, java.sql.Timestamp.from(firstIssuedAt));
            update.setTimestamp(
                2,
                java.sql.Timestamp.from(CLEANUP_NOW.minusSeconds(1))
            );
            assertThat(update.executeUpdate()).isEqualTo(1);
        }
    }

    private static BimWorkerPublicationContracts.CleanupAcknowledgementRequest
        cleanupAcknowledgement(
            BimWorkerProtocolV1.WorkerBinding binding,
            BimWorkerPublicationContracts.CleanupAuthorization authorization,
            BimWorkerPublicationContracts.CleanupResult result
        ) {
        return new BimWorkerPublicationContracts.CleanupAcknowledgementRequest(
            metadata('9'),
            binding,
            authorization.authorizationHandle(),
            authorization.cleanupCredential(),
            authorization.publicationHandle(),
            authorization.batchHandle(),
            authorization.artifactSetDigest(),
            result,
            null,
            null,
            "a".repeat(64),
            // .NET DateTimeOffset carries 100 ns ticks while MySQL TIMESTAMP(6)
            // stores microseconds. Exercise an exact replay across that boundary.
            CLEANUP_NOW.plusMillis(750).plusNanos(600)
        );
    }

    private static BimWorkerProtocolV1.Metadata metadata(char digit) {
        return new BimWorkerProtocolV1.Metadata(
            BimWorkerProtocolV1.VERSION,
            "bimrequest_" + Character.toString(digit).repeat(64),
            CLEANUP_NOW.minusSeconds(2)
        );
    }

    private static BimWorkerProtocolV1.WorkerBinding workerBinding() {
        return new BimWorkerProtocolV1.WorkerBinding(
            NODE,
            ATTEMPT,
            1L,
            FENCING_DIGEST
        );
    }

    private static CreateUpload uploadCommand() {
        List<String> slots = BimWorkerUploadLedgerRepository.REQUIRED_SLOTS
            .stream().sorted().toList();
        List<MemberDeclaration> members = new java.util.ArrayList<>();
        for (int index = 0; index < slots.size(); index++) {
            String slot = slots.get(index);
            String mime = slot.endsWith("IMAGE")
                ? "image/png"
                : slot.equals("FRAGMENTS_MODEL")
                    ? "application/octet-stream"
                    : "application/json";
            members.add(new MemberDeclaration(
                slot,
                "bimuploadobject_" + Integer.toHexString(index + 1)
                    .repeat(64).substring(0, 64),
                1L,
                digestFor(index),
                mime
            ));
        }
        return new CreateUpload(
            501L, 701L, 105L, NODE, ATTEMPT, 1L, FENCING_DIGEST, SESSION,
            "1".repeat(64), BATCH, COMMAND, "4".repeat(64),
            EXPIRES, members
        );
    }

    private static String digestFor(int index) {
        return Integer.toHexString(index + 10).repeat(64).substring(0, 64);
    }

    private static String sha256(String value) throws Exception {
        return HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(
                value.getBytes(StandardCharsets.UTF_8)
            )
        );
    }

    private static void seedTransportFixture(String url) throws Exception {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource(url));
        seedCanonicalAttemptAuthority(jdbc);
        jdbc.update("""
            INSERT INTO visualization_bim_worker_nodes (
                id, node_handle, display_name, node_kind, status,
                max_concurrency
            ) VALUES (901, ?, 'Windows E2E', 'WINDOWS_ONE_STOP', 'ACTIVE', 2)
            """, NODE);
        try (Connection connection = connection(url)) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("SET FOREIGN_KEY_CHECKS = 0");
            }
            try (PreparedStatement insert = connection.prepareStatement("""
                INSERT INTO visualization_bim_worker_attempt_bindings (
                    id, job_id, attempt_id, project_id, node_id,
                    attempt_handle, credential_hash, fencing_token_digest,
                    attempt_lease_epoch, lease_owner, lease_expires_at,
                    state
                ) VALUES (
                    902, 501, 701, 105, 901,
                    ?, ?, ?, 1, 'windows-e2e-owner',
                    '2030-08-08 11:00:00.000000', 'ACTIVE'
                )
                """)) {
                insert.setString(1, ATTEMPT);
                insert.setString(2, "5".repeat(64));
                insert.setString(3, FENCING_DIGEST);
                insert.executeUpdate();
            } finally {
                try (Statement statement = connection.createStatement()) {
                    statement.execute("SET FOREIGN_KEY_CHECKS = 1");
                }
            }
        }
        seedRemoteClaimFixture(jdbc);
    }

    private static void proveFencedMonotonicProgress(String url)
        throws Exception {
        Instant mysqlRoundedReplay = CONTROL_NOW.plusNanos(123_456_700L);
        var first = progressHeartbeat('2', 4_000, mysqlRoundedReplay);
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Future<?> one = pool.submit(() -> {
                start.await();
                progressLedger(url).heartbeat(first);
                return null;
            });
            Future<?> two = pool.submit(() -> {
                start.await();
                progressLedger(url).heartbeat(progressHeartbeat(
                    '3', 4_000, mysqlRoundedReplay
                ));
                return null;
            });
            start.countDown();
            one.get();
            two.get();
        }
        assertThat(queryString(url, """
            SELECT CONCAT_WS(':', detail_phase, progress_basis_points,
                progress_completed_units, progress_total_units,
                progress_loaded_bytes, progress_total_bytes,
                progress_row_version)
            FROM visualization_bim_lw_attempts WHERE id = 701
            """)).isEqualTo("FRAGMENTS:4000:40:100:4096:8192:1");
        assertThat(queryString(url, """
            SELECT DATE_FORMAT(
                progress_observed_at,
                '%Y-%m-%dT%H:%i:%s.%fZ'
            )
            FROM visualization_bim_lw_attempts WHERE id = 701
            """)).isEqualTo("2026-08-08T03:00:00.123457Z");

        assertThatThrownBy(() -> progressLedger(url).heartbeat(
            progressHeartbeat('4', 3_999, mysqlRoundedReplay.plusSeconds(1))
        )).isInstanceOf(BimWorkerRemoteControlException.class)
            .extracting(failure ->
                ((BimWorkerRemoteControlException) failure).code()
            )
            .isEqualTo(BimWorkerErrorCode.PROTOCOL_MESSAGE_INVALID);
        assertThat(queryLong(url, """
            SELECT progress_row_version
            FROM visualization_bim_lw_attempts WHERE id = 701
            """)).isEqualTo(1L);

        BimWorkerProtocolV1.WorkerBinding lostLease = new
            BimWorkerProtocolV1.WorkerBinding(
                NODE, ATTEMPT, 2L, FENCING_DIGEST
            );
        assertThatThrownBy(() -> progressLedger(url).heartbeat(
            progressHeartbeat(
                '5', lostLease, 5_000, mysqlRoundedReplay.plusSeconds(2)
            )
        )).isInstanceOf(BimWorkerRemoteControlException.class)
            .extracting(failure ->
                ((BimWorkerRemoteControlException) failure).code()
            )
            .isIn(
                BimWorkerErrorCode.ATTEMPT_BINDING_MISMATCH,
                BimWorkerErrorCode.LEASE_EPOCH_MISMATCH
            );
        assertThat(queryLong(url, """
            SELECT progress_row_version
            FROM visualization_bim_lw_attempts WHERE id = 701
            """)).isEqualTo(1L);
    }

    private static JdbcBimWorkerRemoteControlLedger progressLedger(
        String url
    ) {
        return controlLedger(
            url,
            request -> List.of(),
            request -> {
                throw new AssertionError(
                    "node heartbeat must use its exact binding, not access tokens"
                );
            },
            controlPolicy(),
            Clock.fixed(CONTROL_NOW, ZoneOffset.UTC),
            controlTokens()
        );
    }

    private static BimWorkerControlContracts.NodeHeartbeatRequest
        progressHeartbeat(char requestSeed, int basisPoints, Instant observedAt) {
        return progressHeartbeat(
            requestSeed, workerBinding(), basisPoints, observedAt
        );
    }

    private static BimWorkerControlContracts.NodeHeartbeatRequest
        progressHeartbeat(
            char requestSeed,
            BimWorkerProtocolV1.WorkerBinding binding,
            int basisPoints,
            Instant observedAt
        ) {
        return new BimWorkerControlContracts.NodeHeartbeatRequest(
            controlMetadata(requestSeed),
            NODE,
            BimWorkerControlContracts.NodeRuntimeState.ACTIVE,
            List.of(new BimWorkerControlContracts.ActiveAttemptHeartbeat(
                binding,
                BimWorkerControlContracts.LocalAttemptPhase.CONVERTING,
                basisPoints,
                observedAt,
                BimWorkerControlContracts.AttemptDetailPhase.FRAGMENTS,
                40L,
                100L,
                4_096L,
                8_192L
            )),
            new BimWorkerNodeContracts.ResourceCapacity(
                4, 8,
                8L * 1024 * 1024 * 1024,
                4L * 1024 * 1024 * 1024,
                100L * 1024 * 1024 * 1024,
                50L * 1024 * 1024 * 1024,
                0, 1, 1, 1
            )
        );
    }

    private static void assertProgressSchema(String url) throws Exception {
        assertThat(queryString(url, """
            SELECT CONCAT(MAX(CAST(version AS UNSIGNED)), ':', SUM(success = 0))
            FROM flyway_schema_history WHERE version IS NOT NULL
            """)).isEqualTo("106:0");
        assertThat(queryLong(url, """
            SELECT COUNT(*) FROM information_schema.columns
            WHERE table_schema = DATABASE()
              AND table_name = 'visualization_bim_lw_attempts'
              AND column_name IN (
                'detail_phase', 'progress_basis_points',
                'progress_completed_units', 'progress_total_units',
                'progress_loaded_bytes', 'progress_total_bytes',
                'progress_observed_at', 'progress_row_version',
                'progress_updated_at'
              )
            """)).isEqualTo(9L);
    }

    private static void seedRemoteClaimFixture(JdbcTemplate jdbc) {
        jdbc.update("""
            INSERT INTO visualization_bim_worker_nodes (
                id, node_handle, display_name, node_kind, status,
                max_concurrency
            ) VALUES (
                903, ?, 'Windows capacity E2E',
                'WINDOWS_ONE_STOP', 'ACTIVE', 1
            )
            """, CAPACITY_NODE);
        jdbc.update("""
            INSERT INTO visualization_bim_lw_jobs (
                id, job_key, project_id, model_id, file_id, revision_id,
                source_revision_object_id, source_object_version_id,
                source_storage_object_id, source_physical_object_version_id,
                desired_profile, package_schema_version,
                desired_worker_build_id, desired_converter_version,
                desired_config_hash, target_generation,
                source_checksum, source_size_bytes, source_mime_type, status
            ) VALUES (
                502, ?, 105, 601, 801, 901, 1301, 1001,
                1201, ?, 'BIM_VIEW',
                'bim-lw-artifact-set/2-remote-control',
                'worker-build-2026.08.08', 'ifc-converter-1', ?, 2,
                ?, ?, 'application/x-step', 'RUNNING'
            )
            """,
            "a".repeat(64),
            SOURCE_PHYSICAL_VERSION,
            "d".repeat(64),
            SOURCE_CHECKSUM,
            SOURCE_SIZE
        );
        jdbc.update("""
            INSERT INTO visualization_bim_lw_attempts (
                id, job_id, attempt_no, provider_id, worker_build_id,
                converter_version, provider_version, config_digest,
                status, lease_epoch, fencing_token, lease_owner,
                lease_expires_at, started_at
            ) VALUES (
                702, 502, 1, 'IFC_OPEN_SOURCE',
                'worker-build-2026.08.08', 'ifc-converter-1',
                'ifcopenshell-0.8.3', ?, 'RUNNING', 1, ?,
                'remote-capacity-owner',
                '2030-08-08 11:00:00.000000', NOW()
            )
            """, "d".repeat(64), CLAIM_FENCE);
    }

    private static void seedCanonicalAttemptAuthority(JdbcTemplate jdbc) {
        jdbc.update("""
            INSERT INTO core_projects (
                id, code, name, industry_type, status, asset_status
            ) VALUES (105, 'BIM-WORKER-V91', 'BIM Worker V91',
                      'BUILDING', 'ACTIVE', 'ACTIVE')
            """);
        jdbc.update("""
            INSERT INTO data_file_resources (
                id, project_id, original_name, file_kind, mime_type,
                size_bytes, storage_uri, checksum, process_status
            ) VALUES (801, 105, 'remote-source.ifc', 'MODEL',
                      'application/x-step', ?, 'isolated://remote-source',
                      ?, 'READY')
            """, SOURCE_SIZE, SOURCE_CHECKSUM);
        jdbc.update("""
            INSERT INTO data_storage_objects (
                id, provider, bucket, object_key, object_version,
                checksum, content_type, size_bytes, storage_state,
                migration_status, last_verified_at
            ) VALUES (1201, 'MINIO', 'isolated-v91',
                      'source/remote-source.ifc', ?, ?,
                      'application/x-step', ?, 'OBJECT_STORED',
                      'NOT_REQUIRED', NOW())
            """, SOURCE_PHYSICAL_VERSION, SOURCE_CHECKSUM, SOURCE_SIZE);
        jdbc.update("""
            INSERT INTO data_file_object_versions (
                id, file_id, storage_object_id, version_no, active,
                storage_state, migration_status, checksum,
                content_type, size_bytes, last_verified_at
            ) VALUES (1001, 801, 1201, '1', 1, 'OBJECT_STORED',
                      'COMPLETED', ?, 'application/x-step', ?, NOW())
            """, SOURCE_CHECKSUM, SOURCE_SIZE);
        jdbc.update("""
            INSERT INTO data_file_revisions (
                id, project_id, file_id, revision_no, version_label,
                source_upload_session_id, original_name, mime_type,
                size_bytes, checksum, status, processed_at
            ) VALUES (901, 105, 801, 1, 'V1', 'v91-remote-source',
                      'remote-source.ifc', 'application/x-step', ?, ?,
                      'READY', NOW())
            """, SOURCE_SIZE, SOURCE_CHECKSUM);
        jdbc.update("""
            INSERT INTO data_file_revision_objects (
                id, project_id, file_id, revision_id, object_version_id,
                binding_type, current_read
            ) VALUES (1301, 105, 801, 901, 1001, 'UPLOAD_SOURCE', 1)
            """);
        jdbc.update("""
            INSERT INTO data_model_integrations (
                id, project_id, name, model_file_id,
                published_revision_id, version_no, status
            ) VALUES (601, 105, 'Remote source model', 801,
                      901, 'V1', 'PUBLISHED')
            """);
        jdbc.update("""
            UPDATE data_file_resources
            SET current_revision_id = 901
            WHERE id = 801 AND project_id = 105
            """);
        jdbc.update("""
            INSERT INTO visualization_bim_lw_jobs (
                id, job_key, project_id, model_id, file_id, revision_id,
                source_revision_object_id, source_object_version_id,
                source_storage_object_id, source_physical_object_version_id,
                desired_profile, package_schema_version,
                desired_worker_build_id, desired_converter_version,
                desired_config_hash, target_generation,
                source_checksum, source_size_bytes, source_mime_type, status
            ) VALUES (501, ?, 105, 601, 801, 901, 1301, 1001,
                      1201, ?, 'BIM_VIEW', 'bim-lw-artifact-set/2',
                      'windows-e2e', 'ifc-open-source-e2e', ?, 1,
                      ?, ?, 'application/x-step', 'RUNNING')
            """,
            "1".repeat(64),
            SOURCE_PHYSICAL_VERSION,
            "2".repeat(64),
            SOURCE_CHECKSUM,
            SOURCE_SIZE
        );
        jdbc.update("""
            INSERT INTO visualization_bim_lw_attempts (
                id, job_id, attempt_no, provider_id, worker_build_id,
                converter_version, provider_version, config_digest,
                status, lease_epoch, fencing_token, lease_owner,
                lease_expires_at, started_at
            ) VALUES (701, 501, 1, 'OPEN_IFC', 'windows-e2e',
                      'ifc-open-source-e2e', 'provider-e2e', ?,
                      'PUBLISHING', 1, ?, 'windows-e2e-owner',
                      '2030-08-08 11:00:00.000000', NOW())
            """, "2".repeat(64), FENCING_TOKEN);
    }

    private static void seedReadyEvidence(String url) throws Exception {
        try (Connection connection = connection(url)) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("SET FOREIGN_KEY_CHECKS = 0");
            }
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO visualization_bim_lw_attempt_artifact_batches (
                        attempt_id, job_id, batch_handle, attempt_handle,
                        idempotency_key, batch_digest
                    ) VALUES (701, 501, ?, ?, ?, ?)
                    """)) {
                insert.setString(1, PREVIOUS_BATCH);
                insert.setString(2, ATTEMPT);
                insert.setString(3, PREVIOUS_COMMAND);
                insert.setString(4, "7".repeat(64));
                insert.executeUpdate();
            }
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO visualization_bim_lw_artifact_sets (
                        id, job_id, attempt_id, project_id, model_id,
                        file_id, revision_id, source_object_version_id,
                        desired_profile, artifact_set_digest,
                        manifest_storage_object_id, manifest_checksum,
                        manifest_size_bytes, status, ready_at
                    ) VALUES (
                        9901, 501, 701, 105, 601, 801, 901, 1001,
                        'BIM_VIEW', ?, 1101, ?, 1, 'READY', UTC_TIMESTAMP(6))
                    """)) {
                insert.setString(1, "3".repeat(64));
                insert.setString(2, "4".repeat(64));
                insert.executeUpdate();
            }
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO visualization_bim_lw_ready_pointers (
                        id, project_id, model_id, file_id, revision_id,
                        source_object_version_id, desired_profile,
                        readiness_level, current_artifact_set_id,
                        current_target_generation, pointer_epoch, row_version
                    ) VALUES (
                        9902, 105, 601, 801, 901, 1001, 'BIM_VIEW',
                        'VISUAL', 9901, 1, 1, 0)
                    """)) {
                insert.executeUpdate();
            }
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO visualization_bim_lw_outbox (
                        id, event_id, idempotency_key, event_type,
                        artifact_set_id, project_id, model_id, file_id,
                        revision_id, source_object_version_id, desired_profile,
                        payload_json, status
                    ) VALUES (
                        9903, '00000000-0000-0000-0000-000000009903',
                        ?, 'BIM_VISUAL_READY', 9901,
                        105, 601, 801, 901, 1001, 'BIM_VIEW', JSON_OBJECT(),
                        'PENDING')
                    """)) {
                insert.setString(1, PREVIOUS_COMMAND);
                insert.executeUpdate();
            }
            List<String> slots = BimWorkerUploadLedgerRepository.REQUIRED_SLOTS
                .stream()
                .filter(slot -> !slot.equals("CANDIDATE_MANIFEST"))
                .sorted()
                .toList();
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO visualization_bim_lw_artifact_slots (
                        artifact_set_id, slot_code, storage_object_id,
                        checksum, size_bytes, content_type,
                        verification_status, verified_at
                    ) VALUES (9901, ?, ?, ?, 1, ?, 'VERIFIED', NOW())
                    """)) {
                List<String> allSlots = BimWorkerUploadLedgerRepository
                    .REQUIRED_SLOTS.stream().sorted().toList();
                long storageObjectId = 2000L;
                for (String slot : slots) {
                    int declarationIndex = allSlots.indexOf(slot);
                    String mime = slot.endsWith("IMAGE")
                        ? "image/png"
                        : slot.equals("FRAGMENTS_MODEL")
                            ? "application/vnd.zhuoyu.bim.fragments"
                            : "application/json";
                    insert.setString(1, slot);
                    insert.setLong(2, storageObjectId++);
                    insert.setString(3, digestFor(declarationIndex));
                    insert.setString(4, mime);
                    insert.addBatch();
                }
                insert.executeBatch();
            } finally {
                try (Statement statement = connection.createStatement()) {
                    statement.execute("SET FOREIGN_KEY_CHECKS = 1");
                }
            }
            try (Statement statement = connection.createStatement()) {
                assertThat(statement.executeUpdate("""
                    UPDATE visualization_bim_lw_jobs
                    SET status = 'READY'
                    WHERE id = 501 AND status = 'RUNNING'
                    """)).isEqualTo(1);
                assertThat(statement.executeUpdate("""
                    UPDATE visualization_bim_lw_attempts
                    SET status = 'SUCCEEDED', lease_expires_at = NULL,
                        finished_at = UTC_TIMESTAMP(6)
                    WHERE id = 701 AND job_id = 501
                      AND status = 'PUBLISHING'
                    """)).isEqualTo(1);
            }
        }
    }

    private static void assertSchema(String url) throws Exception {
        assertThat(queryString(url, """
            SELECT CONCAT(MAX(CAST(version AS UNSIGNED)), ':', SUM(success = 0))
            FROM flyway_schema_history WHERE version IS NOT NULL
            """)).isEqualTo("92:0");
        assertThat(queryLong(url, """
            SELECT COUNT(*) FROM information_schema.tables
            WHERE table_schema = DATABASE()
              AND table_name LIKE 'visualization_bim_worker_%'
            """)).isEqualTo(16L);
        assertThat(queryLong(url, """
            SELECT COUNT(*) FROM information_schema.columns
            WHERE table_schema = DATABASE()
              AND table_name LIKE 'visualization_bim_worker_%'
              AND (
                   column_name LIKE '%plaintext%'
                OR column_name IN (
                    'credential', 'fencing_token', 'bucket', 'object_key',
                    'nas_path', 'storage_uri'
                )
              )
            """)).isZero();
        assertThat(queryLong(url, """
            SELECT COUNT(*) FROM information_schema.columns
            WHERE table_schema = DATABASE()
              AND table_name = 'visualization_bim_worker_request_replays'
              AND column_name IN (
                  'request_digest', 'control_outcome',
                  'response_binding_id', 'row_version'
              )
            """)).isEqualTo(4L);
        assertThat(queryLong(url, """
            SELECT COUNT(*) FROM information_schema.referential_constraints
            WHERE constraint_schema = DATABASE()
              AND constraint_name IN (
                'fk_bim_worker_binding_attempt',
                'fk_bim_worker_binding_job_project',
                'fk_bim_worker_request_response_binding',
                'fk_bim_worker_upload_binding',
                'fk_bim_worker_publication_artifact',
                'fk_bim_worker_cleanup_ack_authorization',
                'fk_bim_worker_node_drain_node',
                'fk_bim_worker_node_drain_request',
                'fk_bim_worker_cancel_ack_request',
                'fk_bim_worker_cancel_ack_binding',
                'fk_bim_worker_terminal_cleanup_request',
                'fk_bim_worker_terminal_cleanup_binding',
                'fk_bim_worker_terminal_cleanup_ack_request',
                'fk_bim_worker_terminal_cleanup_ack_authorization'
              )
            """)).isEqualTo(14L);
    }

    private static JdbcBimWorkerUploadLedgerRepository uploads(String url) {
        DriverManagerDataSource source = dataSource(url);
        return new JdbcBimWorkerUploadLedgerRepository(
            new NamedParameterJdbcTemplate(source),
            new DataSourceTransactionManager(source)
        );
    }

    private static JdbcBimWorkerPublicationDecisionStoreAdapter decisions(
        String url,
        java.util.function.Supplier<String> reservationHandles
    ) {
        DriverManagerDataSource source = dataSource(url);
        return new JdbcBimWorkerPublicationDecisionStoreAdapter(
            new NamedParameterJdbcTemplate(source),
            new DataSourceTransactionManager(source),
            reservationHandles
        );
    }

    private static BimWorkerPublicationCleanupService cleanup(String url) {
        return cleanup(url, CLEANUP_NOW);
    }

    private static BimWorkerPublicationCleanupService cleanup(
        String url,
        Instant now
    ) {
        DriverManagerDataSource source = dataSource(url);
        return new BimWorkerPublicationCleanupService(
            new JdbcBimWorkerPublicationCleanupStoreAdapter(
                new NamedParameterJdbcTemplate(source),
                new DataSourceTransactionManager(source),
                new BimWorkerOpaqueTokenDeriver(
                    "v91-restart-stable-cleanup-token-key"
                        .getBytes(StandardCharsets.UTF_8)
                ),
                decisions(url, () -> {
                    throw new AssertionError(
                        "cleanup recovery must reconcile without reserving"
                    );
                })
            ),
            Clock.fixed(now, ZoneOffset.UTC),
            Duration.ofMinutes(10)
        );
    }

    private static NamedParameterJdbcTemplate named(String url) {
        return new NamedParameterJdbcTemplate(dataSource(url));
    }

    private static void preflight(String url) {
        new M3y5a2V60MigrationPreflight().validate(dataSource(url));
    }

    private static void migrate(String url, String target) {
        Flyway.configure()
            .dataSource(dataSource(url))
            .locations("classpath:db/migration")
            .target(target)
            .cleanDisabled(true)
            .load()
            .migrate();
    }

    private static DriverManagerDataSource dataSource(String url) {
        return new DriverManagerDataSource(
            url,
            required("BIM_WORKER_V92_TEST_USERNAME"),
            required("BIM_WORKER_V92_TEST_PASSWORD")
        );
    }

    private static long queryLong(String url, String sql) throws Exception {
        try (
            Connection connection = connection(url);
            Statement statement = connection.createStatement();
            ResultSet result = statement.executeQuery(sql)
        ) {
            result.next();
            return result.getLong(1);
        }
    }

    private static String queryString(String url, String sql) throws Exception {
        try (
            Connection connection = connection(url);
            Statement statement = connection.createStatement();
            ResultSet result = statement.executeQuery(sql)
        ) {
            result.next();
            return result.getString(1);
        }
    }

    private static Connection connection(String url) throws Exception {
        return DriverManager.getConnection(
            url,
            required("BIM_WORKER_V92_TEST_USERNAME"),
            required("BIM_WORKER_V92_TEST_PASSWORD")
        );
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }
}
