package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.*;

import com.zhuoyu.delivery.core.auth.repository.JdbcAuthorizationMutationLockRepository;
import com.zhuoyu.delivery.core.rbac.repository.PermissionRepository;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.core.systemrole.repository.SystemRoleRepository;
import com.zhuoyu.delivery.datasteward.stagedupload.ResumableUploadSessionRepository;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptClaimPort.ClaimRequest;
import com.zhuoyu.delivery.visualization.bimlw.persistence.*;
import com.zhuoyu.delivery.visualization.bimlw.transfer.*;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.JdbcBimWorkerAttemptAccessAdapter;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;

/** Uses only the disposable HTTP harness database, never a formal connection. */
class CollaborationTemporaryPreviewMysqlIntegrationTest {
    @Test
    @EnabledIfEnvironmentVariable(named="COLLAB_TEMP_PREVIEW_FIXTURE", matches=".+")
    void exactAdmissionClaimAndInFlightAuthorityAgreeOnRealMysql() throws Exception {
        Path config = Path.of(System.getenv("COLLAB_TEMP_PREVIEW_FIXTURE")).toRealPath();
        assertThat(config.toString()).startsWith("/Users/vc/.zhuoyu-delivery/acceptance/temporary-workspace-")
            .endsWith("/private/candidate.properties");
        Properties values = new Properties();
        try (var reader = Files.newBufferedReader(config)) { values.load(reader); }
        String url = values.getProperty("spring.datasource.url");
        assertThat(url).startsWith("jdbc:mysql://127.0.0.1:").contains("/temporary_workspace_isolated?");
        var dataSource = new DriverManagerDataSource(url, values.getProperty("spring.datasource.username"), values.getProperty("spring.datasource.password"));
        var jdbc = new JdbcTemplate(dataSource);
        var named = new NamedParameterJdbcTemplate(dataSource);
        var transactions = new DataSourceTransactionManager(dataSource);
        var properties = properties(values);
        var target = new BimLwV2TemporaryPreviewPolicy(properties, named, new PermissionRepository(named),
            new SystemRoleApplicationService(new SystemRoleRepository(named), null, null),
            new JdbcAuthorizationMutationLockRepository(named));
        var factory = new ProxyFactory(target);
        factory.addAdvice(new TransactionInterceptor(transactions, new AnnotationTransactionAttributeSource()));
        var authority = (BimLwV2TemporaryPreviewPolicy) factory.getProxy();
        var source = new BimLwV2TemporaryPreviewPolicy.Source(properties.getProjectId(), properties.getFileId(),
            properties.getRevisionId(), properties.getRevisionObjectId(), properties.getObjectVersionId(),
            properties.getSourceChecksum(), properties.getSourceSizeBytes());
        verifyExactUploadCompletion(jdbc, named, transactions, source);
        long project = source.projectId();
        long job = jdbc.queryForObject("SELECT id FROM visualization_bim_lw_jobs WHERE project_id=?", Long.class, project);
        long model = jdbc.queryForObject("SELECT model_id FROM visualization_bim_lw_jobs WHERE id=?", Long.class, job);
        long requester = jdbc.queryForObject("SELECT requested_by_user_id FROM visualization_bim_lw_jobs WHERE id=?", Long.class, job);
        assertThat(requester).isIn(1L, 700L);
        var publication = new BimLwV2PublicationRepository(named, transactions, new BimLwV2RolloutAdmissionRepository(named));
        publication.setTemporaryPreview(authority);
        org.springframework.test.util.ReflectionTestUtils.setField(publication, "submissionEnabled", false);
        var claims = new BimLwV2AttemptClaimRepository(named, publication, authority);
        String node = properties.getNodeHandle();
        jdbc.update("UPDATE visualization_bim_worker_nodes SET last_seen_at=UTC_TIMESTAMP(6) WHERE node_handle=?", node);
        assertThat(claims.claimPending(claim(properties, node))).isEmpty(); // persisted OFF config
        assertThat(jdbc.queryForObject("SELECT status FROM visualization_bim_lw_jobs WHERE id=?", String.class, job)).isEqualTo("PENDING");
        properties.setEnabled(true);
        assertThat(authority.assess(700L, source, false)).isEqualTo(BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED);
        assertThat(authority.assess(1L, source, false)).isEqualTo(BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED);
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            long rootId = jdbc.queryForObject("SELECT root_directory_id FROM data_project_storage_workspaces WHERE project_id=?", Long.class, project);
            jdbc.update("UPDATE data_nas_directory_records SET root_node=0 WHERE id=?", rootId);
            assertThat(authority.assess(700L, source, false)).isEqualTo(BimLwV2TemporaryPreviewPolicy.Decision.PAUSED);
            status.setRollbackOnly();
        });
        String otherNode = "bimnode_" + "b".repeat(64);
        jdbc.update("""
            INSERT INTO visualization_bim_worker_nodes(node_handle,display_name,node_kind,status,max_concurrency,last_seen_at)
              VALUES(?,'ISOLATED second-node rejection fixture','WINDOWS_ONE_STOP','ACTIVE',1,UTC_TIMESTAMP(6))
            """, otherNode);
        jdbc.update("""
            INSERT INTO visualization_bim_worker_node_certificates(node_id,certificate_fingerprint_sha256,
              certificate_serial_digest,valid_from,valid_until)
            SELECT id,?,?,TIMESTAMPADD(HOUR,-1,UTC_TIMESTAMP(6)),TIMESTAMPADD(HOUR,1,UTC_TIMESTAMP(6))
            FROM visualization_bim_worker_nodes WHERE node_handle=?
            """, "2".repeat(64), "3".repeat(64), otherNode);
        assertThat(claims.claimPending(claim(properties, null))).isEmpty();
        assertThat(claims.claimPending(claim(properties, otherNode))).isEmpty();
        jdbc.update("""
            UPDATE visualization_bim_worker_node_certificates SET valid_from=TIMESTAMPADD(HOUR,-2,UTC_TIMESTAMP(6)),
              valid_until=TIMESTAMPADD(HOUR,-1,UTC_TIMESTAMP(6))
            WHERE node_id=(SELECT id FROM visualization_bim_worker_nodes WHERE node_handle=?)
            """, node);
        assertThat(claims.claimPending(claim(properties, node))).isEmpty();
        jdbc.update("""
            UPDATE visualization_bim_worker_node_certificates SET valid_from=TIMESTAMPADD(HOUR,-1,UTC_TIMESTAMP(6)),
              valid_until=TIMESTAMPADD(HOUR,1,UTC_TIMESTAMP(6))
            WHERE node_id=(SELECT id FROM visualization_bim_worker_nodes WHERE node_handle=?)
            """, node);
        jdbc.update("""
            UPDATE visualization_bim_worker_nodes SET status='REVOKED',revoked_at=UTC_TIMESTAMP(6),
              revocation_reason_code='ISOLATED_NODE_WITHDRAWN' WHERE node_handle=?
            """, node);
        assertThat(claims.claimPending(claim(properties, node))).isEmpty();
        jdbc.update("""
            UPDATE visualization_bim_worker_nodes SET status='ACTIVE',revoked_at=NULL,revocation_reason_code=NULL,
              last_seen_at=UTC_TIMESTAMP(6) WHERE node_handle=?
            """, node);
        var tokens = new BimWorkerOpaqueTokenDeriver("k".repeat(32).getBytes(StandardCharsets.UTF_8));
        var access = new JdbcBimWorkerAttemptAccessAdapter(named, tokens, authority);
        var lifecycleRepository = new BimLwV2AttemptLifecycleRepository(named, transactions);
        lifecycleRepository.setTemporaryPreview(authority);
        var lifecycle = new com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptLifecycleRepositoryAdapter(lifecycleRepository);
        var remotePolicy = new com.zhuoyu.delivery.visualization.bimlw.transfer.control.BimWorkerRemoteControlPolicy(
            "e".repeat(64), properties.getWorkerBuildId(), properties.getConverterVersion(), "sha256:" + "5".repeat(64), properties.getConfigDigest(), 600);
        var control = new com.zhuoyu.delivery.visualization.bimlw.transfer.control.JdbcBimWorkerRemoteControlLedger(
            named, claims, lifecycle, access, remotePolicy, java.time.Clock.systemUTC(), tokens);
        verifyClaimTransactionContexts(jdbc, dataSource, transactions, claims, properties);
        installConnectionTrace(jdbc);
        verifyControlClaimRollback(jdbc, named, claims, lifecycle, access, remotePolicy, tokens, node);
        var firstRequest = remoteClaimRequest(node);
        var secondRequest = remoteClaimRequest(node);
        var start = new CountDownLatch(1);
        var won = new ArrayList<com.zhuoyu.delivery.visualization.bimlw.transfer.control.BimWorkerRemoteControlLedgerPort.ClaimResult>();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> { start.await(); return control.claimResult(firstRequest, node); });
            var second = pool.submit(() -> { start.await(); return control.claimResult(secondRequest, node); });
            start.countDown(); won.add(first.get(30, TimeUnit.SECONDS)); won.add(second.get(30, TimeUnit.SECONDS));
        }
        var accepted = won.stream().filter(result -> result.work()!=null).toList();
        assertThat(accepted).hasSize(1);
        var claimed = accepted.getFirst().work().attempt();
        var binding = binding(claimed);
        String credential = claimed.attemptCredential();
        long attempt = access.authorize(new BimWorkerAttemptAccessPort.AuthorizationRequest(node, binding, credential)).attemptId();
        var replayRequest = won.getFirst().work()!=null ? firstRequest : secondRequest;
        Long attemptConnection = jdbc.queryForObject("SELECT connection_id FROM isolated_temp_connection_trace WHERE tag='attempt' AND row_identity=?", Long.class, Long.toString(attempt));
        Long bindingConnection = jdbc.queryForObject("SELECT connection_id FROM isolated_temp_connection_trace WHERE tag='binding' AND row_identity=?", Long.class, Long.toString(attempt));
        Long receiptConnection = jdbc.queryForObject("SELECT connection_id FROM isolated_temp_connection_trace WHERE tag='receipt' AND row_identity=?", Long.class, replayRequest.metadata().requestId());
        assertThat(attemptConnection.equals(bindingConnection) && attemptConnection.equals(receiptConnection)).isTrue();
        var replayed = control.claimResult(replayRequest, node).work().attempt();
        assertThat(binding(replayed).equals(binding)).isTrue();
        assertThat(MessageDigest.isEqual(replayed.attemptCredential().getBytes(StandardCharsets.UTF_8), credential.getBytes(StandardCharsets.UTF_8))).isTrue();
        var changed = new com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts.AttemptClaimRequest(
            replayRequest.metadata(), node, replayRequest.agentBuildDigest(), replayRequest.capabilities(), 0, 2);
        assertThatThrownBy(() -> control.claimResult(changed, node)).isInstanceOf(RuntimeException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visualization_bim_worker_attempt_bindings", Integer.class)).isEqualTo(1);
        properties.setEnabled(false);
        var request = new BimWorkerAttemptAccessPort.AuthorizationRequest(node, binding, credential);
        assertThat(access.authorize(request).jobId()).isEqualTo(job);
        var leaseRequest = new com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts.AttemptLeaseRenewRequest(
            metadata(), binding, credential, com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts.LocalAttemptPhase.DOWNLOADING,
            0, java.time.Instant.now(), com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts.AttemptDetailPhase.DOWNLOADING,
            null, null, 0L, source.sizeBytes());
        var renewed = control.renewLease(leaseRequest);
        assertThat(renewed.binding().equals(binding)).isTrue();
        assertThat(jdbc.queryForObject("SELECT a.lease_expires_at=b.lease_expires_at FROM visualization_bim_lw_attempts a JOIN visualization_bim_worker_attempt_bindings b ON b.attempt_id=a.id WHERE a.id=?", Boolean.class, attempt)).isTrue();
        assertThat(jdbc.queryForObject("SELECT progress_row_version FROM visualization_bim_lw_attempts WHERE id=?", Long.class, attempt)).isEqualTo(1L);
        var beforeReplay = leaseState(jdbc);
        String replayFingerprint = controlFingerprint(jdbc);
        assertThatThrownBy(() -> control.renewLease(leaseRequest)).isInstanceOf(RuntimeException.class);
        assertThat(leaseState(jdbc).equals(beforeReplay)).isTrue();
        assertThat(controlFingerprint(jdbc)).isEqualTo(replayFingerprint);
        var sameObservation = new com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts.AttemptLeaseRenewRequest(
            metadata(),binding,credential,leaseRequest.phase(),leaseRequest.progressBasisPoints(),leaseRequest.observedAt(),
            leaseRequest.detailPhase(),null,null,0L,source.sizeBytes());
        control.renewLease(sameObservation);
        assertThat(jdbc.queryForObject("SELECT progress_row_version FROM visualization_bim_lw_attempts WHERE id=?",Long.class,attempt)).isEqualTo(1L);
        assertThat(jdbc.queryForObject("SELECT a.lease_expires_at=b.lease_expires_at FROM visualization_bim_lw_attempts a JOIN visualization_bim_worker_attempt_bindings b ON b.attempt_id=a.id WHERE a.id=?",Boolean.class,attempt)).isTrue();
        verifyRemoteMetadataRollback(jdbc, transactions, control, binding, credential, source.sizeBytes());
        verifyMaintenanceTransactionUnchanged(jdbc, transactions, lifecycleRepository, attempt, job);
        verifyPublicationLeaseWithdrawal(jdbc, named, transactions, authority, control, binding, credential, source, requester);
        assertThat(binding(control.claimResult(replayRequest, node).work().attempt()).equals(binding)).isTrue();
        var inTransaction = new TransactionTemplate(transactions);
        BimLwV2TemporaryPreviewPolicy.Decision publicationAuthority = inTransaction.execute(status -> authority.assessAttempt(job, attempt, true));
        assertThat(publicationAuthority)
            .isEqualTo(BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED);
        jdbc.update("UPDATE collab_project_members SET status='DISABLED' WHERE project_id=? AND user_id=700", project);
        assertThat(authority.assessInFlight(700L, source, node, false)).isEqualTo(BimLwV2TemporaryPreviewPolicy.Decision.FORBIDDEN);
        if (requester == 700L) assertThatThrownBy(() -> access.authorize(request)).isInstanceOf(SecurityException.class);
        else assertThat(access.authorize(request).jobId()).isEqualTo(job);
        jdbc.update("UPDATE collab_project_members SET status='ACTIVE' WHERE project_id=? AND user_id=700", project);
        jdbc.update("UPDATE core_users SET status='DISABLED' WHERE id=?", requester);
        assertThatThrownBy(() -> access.authorize(request)).isInstanceOf(SecurityException.class);
        jdbc.update("UPDATE core_users SET status='ACTIVE' WHERE id=?", requester);
        jdbc.update("UPDATE visualization_bim_lw_rollout_cohorts SET status='PAUSED' WHERE cohort_key=?", properties.pinnedScope().cohortKey());
        assertThatThrownBy(() -> access.authorize(request)).isInstanceOf(SecurityException.class);
        jdbc.update("UPDATE visualization_bim_lw_rollout_cohorts SET status='APPROVED' WHERE cohort_key=?", properties.pinnedScope().cohortKey());
        jdbc.update("UPDATE data_file_resources SET current_revision_id=NULL WHERE id=?", source.fileId());
        assertThatThrownBy(() -> access.authorize(request)).isInstanceOf(SecurityException.class);
        jdbc.update("UPDATE data_file_resources SET current_revision_id=? WHERE id=?", source.revisionId(), source.fileId());
        jdbc.update("""
            INSERT INTO core_user_permission_denials(user_id,permission_id,project_id,reason,created_by,updated_by)
            SELECT 1,id,?,'ISOLATED explicit deny',1,1 FROM core_permissions WHERE code='DATA_STEWARD_FILE_READ'
            """, project);
        properties.setEnabled(true);
        assertThat(authority.assess(1L, source, false)).isEqualTo(BimLwV2TemporaryPreviewPolicy.Decision.FORBIDDEN);
        jdbc.update("UPDATE visualization_bim_worker_nodes SET last_seen_at=UTC_TIMESTAMP(6) WHERE node_handle=?",node);
        var prepared = new java.util.concurrent.atomic.AtomicBoolean();
        var command = new BimLwV2PublicationRepository.CreateJobCommand("6".repeat(64), project, model, source.fileId(),
            source.revisionId(), source.revisionObjectId(), source.objectVersionId(), "BIM_VIEW", "bim-lw-artifact-set/3",
            properties.getWorkerBuildId(), properties.getConverterVersion(), properties.getConfigDigest(), source.checksum(),
            source.sizeBytes(), "application/ifc", "MANUAL_HIGH", "MANUAL", 700L);
        assertThatThrownBy(() -> publication.createOrFindAdmittedJob(command,
            () -> { prepared.set(true); jdbc.update("UPDATE collab_project_members SET status='DISABLED' WHERE project_id=? AND user_id=700", project); },
            "user:700", "ISOLATED transaction rollback witness"))
            .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);
        assertThat(prepared.get()).isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM collab_project_members WHERE project_id=? AND user_id=700", String.class, project)).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visualization_bim_lw_jobs", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visualization_bim_lw_attempts", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visualization_bim_lw_artifact_sets", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visualization_bim_lw_ready_pointers", Integer.class)).isZero();
    }

    private static com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts.AttemptClaimRequest remoteClaimRequest(String node) throws Exception {
        return new com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts.AttemptClaimRequest(metadata(), node, "e".repeat(64),
            List.of(com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE), 0, 1);
    }

    private static BimWorkerProtocolV1.WorkerBinding binding(com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerAttemptContracts.ClaimedAttempt attempt) {
        return new BimWorkerProtocolV1.WorkerBinding(attempt.nodeId(), attempt.attemptHandle(), attempt.leaseEpoch(), attempt.fencingTokenDigest());
    }

    private static BimWorkerProtocolV1.Metadata metadata() throws Exception {
        return new BimWorkerProtocolV1.Metadata(BimWorkerProtocolV1.VERSION, "bimrequest_" + sha(UUID.randomUUID().toString()), java.time.Instant.now());
    }

    private static void verifyControlClaimRollback(JdbcTemplate jdbc, NamedParameterJdbcTemplate named,
        com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptClaimPort claims,
        com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptLifecyclePort lifecycle,
        JdbcBimWorkerAttemptAccessAdapter access,
        com.zhuoyu.delivery.visualization.bimlw.transfer.control.BimWorkerRemoteControlPolicy policy,
        BimWorkerOpaqueTokenDeriver tokens, String node) throws Exception {
        String initial = controlFingerprint(jdbc);
        for (String phase : List.of("BIND", "AUTHORIZE", "RECEIPT")) {
            BimWorkerAttemptAccessPort selected = phase.equals("AUTHORIZE") ? new BimWorkerAttemptAccessPort() {
                public AuthorizedAttempt authorize(AuthorizationRequest request) { throw new SecurityException("ISOLATED post-bind authorization witness"); }
                public boolean requiresAuthenticatedClaimContext(long project) { return access.requiresAuthenticatedClaimContext(project); }
                public void lockTemporaryClaimScope(String handle) { access.lockTemporaryClaimScope(handle); }
                public void lockTemporaryWriteScope(String handle, String attempt) { access.lockTemporaryWriteScope(handle, attempt); }
            } : access;
            if (phase.equals("BIND")) jdbc.execute("CREATE TRIGGER isolated_claim_fault BEFORE INSERT ON visualization_bim_worker_attempt_bindings FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='ISOLATED bind rollback witness'");
            if (phase.equals("RECEIPT")) jdbc.execute("CREATE TRIGGER isolated_claim_fault BEFORE UPDATE ON visualization_bim_worker_request_replays FOR EACH ROW BEGIN IF NEW.control_outcome='CLAIMED' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='ISOLATED receipt rollback witness'; END IF; END");
            var control = new com.zhuoyu.delivery.visualization.bimlw.transfer.control.JdbcBimWorkerRemoteControlLedger(named,
                claims, lifecycle, selected, policy, java.time.Clock.systemUTC(), tokens);
            var request = remoteClaimRequest(node);
            long started = System.nanoTime();
            try { assertThatThrownBy(() -> control.claimResult(request, node)).as(phase).isInstanceOf(RuntimeException.class); }
            finally { if (!phase.equals("AUTHORIZE")) jdbc.execute("DROP TRIGGER IF EXISTS isolated_claim_fault"); }
            assertThat(java.time.Duration.ofNanos(System.nanoTime()-started)).as(phase).isLessThan(java.time.Duration.ofSeconds(5));
            assertThat(controlFingerprint(jdbc)).as(phase).isEqualTo(initial);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM isolated_temp_connection_trace", Integer.class)).as(phase).isZero();
        }
    }

    private static void installConnectionTrace(JdbcTemplate jdbc) {
        jdbc.execute("CREATE TABLE isolated_temp_connection_trace(tag VARCHAR(16) NOT NULL,row_identity VARCHAR(128) NOT NULL,connection_id BIGINT NOT NULL) ENGINE=InnoDB");
        jdbc.execute("CREATE TRIGGER isolated_trace_attempt AFTER INSERT ON visualization_bim_lw_attempts FOR EACH ROW INSERT INTO isolated_temp_connection_trace VALUES('attempt',CAST(NEW.id AS CHAR),CONNECTION_ID())");
        jdbc.execute("CREATE TRIGGER isolated_trace_binding AFTER INSERT ON visualization_bim_worker_attempt_bindings FOR EACH ROW INSERT INTO isolated_temp_connection_trace VALUES('binding',CAST(NEW.attempt_id AS CHAR),CONNECTION_ID())");
        jdbc.execute("CREATE TRIGGER isolated_trace_receipt AFTER INSERT ON visualization_bim_worker_request_replays FOR EACH ROW INSERT INTO isolated_temp_connection_trace VALUES('receipt',NEW.request_id,CONNECTION_ID())");
    }

    private static void verifyClaimTransactionContexts(JdbcTemplate jdbc, DriverManagerDataSource source,
        DataSourceTransactionManager manager, BimLwV2AttemptClaimRepository claims, BimLwV2TemporaryPreviewProperties properties) {
        String before = controlFingerprint(jdbc);
        for (String scenario : List.of("READ_ONLY", "REPEATABLE_READ", "FOREIGN_DATASOURCE")) {
            var selected = scenario.equals("FOREIGN_DATASOURCE") ? new DataSourceTransactionManager(
                new DriverManagerDataSource(source.getUrl(), source.getUsername(), source.getPassword())) : manager;
            var transaction = new TransactionTemplate(selected);
            transaction.setIsolationLevel(scenario.equals("REPEATABLE_READ")
                ? org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ
                : org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
            transaction.setReadOnly(scenario.equals("READ_ONLY"));
            transaction.executeWithoutResult(status -> {
                Throwable refused = catchThrowable(() -> claims.claimPending(claim(properties, properties.getNodeHandle())));
                assertThat(refused).as(scenario).isInstanceOf(IllegalStateException.class);
            });
            assertThat(controlFingerprint(jdbc)).as(scenario).isEqualTo(before);
        }
        long version = jdbc.queryForObject("SELECT row_version FROM visualization_bim_lw_jobs", Long.class);
        var direct = claims.claimPending(claim(properties, properties.getNodeHandle()));
        assertThat(direct).hasSize(1);
        assertThat(direct.getFirst().joinedCallerTransaction()).isFalse();
        long isolatedAttempt = direct.getFirst().claim().attemptId();
        assertThat(jdbc.queryForObject("SELECT status FROM visualization_bim_lw_attempts WHERE id=?", String.class, isolatedAttempt)).isEqualTo("RUNNING");
        // Reset only this disposable metadata fixture; this is not a product retry or production repair.
        assertThat(jdbc.update("DELETE FROM visualization_bim_lw_attempts WHERE id=?", isolatedAttempt)).isEqualTo(1);
        assertThat(jdbc.update("UPDATE visualization_bim_lw_jobs SET status='PENDING',row_version=? WHERE id=? AND status='RUNNING'",
            version, direct.getFirst().claim().jobId())).isEqualTo(1);
        assertThat(controlFingerprint(jdbc)).isEqualTo(before);
    }

    private static String controlFingerprint(JdbcTemplate jdbc) {
        return jdbc.queryForObject("""
            SELECT CONCAT((SELECT COUNT(*) FROM visualization_bim_lw_attempts),':',
              (SELECT COUNT(*) FROM visualization_bim_worker_attempt_bindings),':',
              (SELECT COUNT(*) FROM visualization_bim_worker_request_replays),':',
              (SELECT GROUP_CONCAT(CONCAT(id,'/',status,'/',row_version) ORDER BY id) FROM visualization_bim_lw_jobs),':',
              (SELECT GROUP_CONCAT(CONCAT(id,'/',status,'/',row_version) ORDER BY id) FROM visualization_bim_worker_nodes))
            """, String.class);
    }

    private static List<Map<String,Object>> leaseState(JdbcTemplate jdbc) {
        return jdbc.queryForList("""
            SELECT a.status,a.lease_epoch,a.lease_expires_at,a.progress_row_version,a.detail_phase,a.progress_basis_points,
              b.state,b.row_version,b.attempt_lease_epoch,b.lease_expires_at AS binding_expires_at,
              j.status AS job_status,j.row_version AS job_row_version
            FROM visualization_bim_lw_attempts a JOIN visualization_bim_lw_jobs j ON j.id=a.job_id
            JOIN visualization_bim_worker_attempt_bindings b ON b.attempt_id=a.id ORDER BY a.id
            """);
    }

    private static void verifyRemoteMetadataRollback(JdbcTemplate jdbc, DataSourceTransactionManager manager,
        com.zhuoyu.delivery.visualization.bimlw.transfer.control.JdbcBimWorkerRemoteControlLedger control,
        BimWorkerProtocolV1.WorkerBinding binding, String credential, long size) throws Exception {
        String fingerprint = controlFingerprint(jdbc);
        var before = leaseState(jdbc);
        jdbc.execute("CREATE TRIGGER isolated_progress_fault BEFORE UPDATE ON visualization_bim_lw_attempts FOR EACH ROW BEGIN IF NEW.progress_row_version>OLD.progress_row_version THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='ISOLATED progress rollback witness'; END IF; END");
        long loaded = Math.max(1L,size/2);
        var progress = new com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts.AttemptLeaseRenewRequest(metadata(),binding,credential,
            com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts.LocalAttemptPhase.DOWNLOADING,
            (int)(loaded*10000/size),java.time.Instant.now(),
            com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts.AttemptDetailPhase.DOWNLOADING,null,null,loaded,size);
        try { assertThatThrownBy(() -> control.renewLease(progress)).isInstanceOf(RuntimeException.class); }
        finally { jdbc.execute("DROP TRIGGER isolated_progress_fault"); }
        assertThat(leaseState(jdbc).equals(before)).isTrue();
        assertThat(controlFingerprint(jdbc)).isEqualTo(fingerprint);
        for (var target : List.of(
            com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts.ServerAttemptStatus.RETRYABLE_FAILED,
            com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts.ServerAttemptStatus.FINAL_FAILED,
            com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts.ServerAttemptStatus.OUTCOME_UNKNOWN)) {
            var report = new com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts.AttemptFinalReport(metadata(), binding, credential,
                target, target.name().endsWith("FAILED") ? "IFC_CONVERSION_FAILED" : "PUBLICATION_OUTCOME_UNKNOWN",
                "ISOLATED terminal lifecycle fixture","e".repeat(64),java.time.Instant.now());
            var transaction = new TransactionTemplate(manager);
            transaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
            transaction.executeWithoutResult(status -> {
                if (target.name().equals("OUTCOME_UNKNOWN")) jdbc.update("UPDATE visualization_bim_lw_attempts SET status='PUBLISHING'");
                long connection = jdbc.queryForObject("SELECT CONNECTION_ID()",Long.class);
                assertThat(control.finalStatus(report).accepted()).isTrue();
                assertThat(jdbc.queryForObject("SELECT status FROM visualization_bim_lw_attempts",String.class)).isEqualTo(target.name());
                assertThat(jdbc.queryForObject("SELECT status FROM visualization_bim_lw_jobs",String.class)).isEqualTo(target.name());
                assertThat(jdbc.queryForObject("SELECT connection_id FROM isolated_temp_connection_trace WHERE tag='receipt' AND row_identity=?",Long.class,report.metadata().requestId())).isEqualTo(connection);
                status.setRollbackOnly(); // Normal state transition is verified, then this disposable fixture is restored.
            });
            assertThat(leaseState(jdbc).equals(before)).isTrue();
            assertThat(controlFingerprint(jdbc)).isEqualTo(fingerprint);
            jdbc.execute("CREATE TRIGGER isolated_final_fault BEFORE UPDATE ON visualization_bim_worker_attempt_bindings FOR EACH ROW BEGIN IF NEW.state<>OLD.state THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='ISOLATED terminal rollback witness'; END IF; END");
            try {
                assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
                    if (target.name().equals("OUTCOME_UNKNOWN")) jdbc.update("UPDATE visualization_bim_lw_attempts SET status='PUBLISHING'");
                    control.finalStatus(report);
                })).isInstanceOf(RuntimeException.class);
            } finally { jdbc.execute("DROP TRIGGER isolated_final_fault"); }
            assertThat(leaseState(jdbc).equals(before)).isTrue();
            assertThat(controlFingerprint(jdbc)).isEqualTo(fingerprint);
        }
    }

    private static void verifyMaintenanceTransactionUnchanged(JdbcTemplate jdbc, DataSourceTransactionManager manager,
        BimLwV2AttemptLifecycleRepository lifecycle, long attempt, long job) {
        var original = jdbc.queryForMap("SELECT status,lease_owner,lease_expires_at,finished_at,failure_code,failure_message FROM visualization_bim_lw_attempts WHERE id=?",attempt);
        long version = jdbc.queryForObject("SELECT row_version FROM visualization_bim_lw_jobs WHERE id=?",Long.class,job);
        String fence = jdbc.queryForObject("SELECT fencing_token FROM visualization_bim_lw_attempts WHERE id=?",String.class,attempt);
        long epoch = jdbc.queryForObject("SELECT lease_epoch FROM visualization_bim_lw_attempts WHERE id=?",Long.class,attempt);
        jdbc.update("UPDATE visualization_bim_lw_attempts SET status='PUBLISHING',lease_expires_at=TIMESTAMPADD(SECOND,-1,UTC_TIMESTAMP(6)) WHERE id=?",attempt);
        var outer = new TransactionTemplate(manager);
        outer.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        outer.executeWithoutResult(status -> {
            // Maintenance must still commit independently; this caller holds no source/job locks.
            lifecycle.markOutcomeUnknown(new BimLwV2AttemptLifecycleRepository.MarkOutcomeUnknownCommand(
                new com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim(attempt,job,epoch,fence)));
            status.setRollbackOnly();
        });
        assertThat(jdbc.queryForObject("SELECT status FROM visualization_bim_lw_attempts WHERE id=?",String.class,attempt)).isEqualTo("OUTCOME_UNKNOWN");
        assertThat(jdbc.queryForObject("SELECT status FROM visualization_bim_lw_jobs WHERE id=?",String.class,job)).isEqualTo("OUTCOME_UNKNOWN");
        // Restore only the owned disposable fixture; no production maintenance is performed here.
        jdbc.update("UPDATE visualization_bim_lw_attempts SET status=?,lease_owner=?,lease_expires_at=?,finished_at=?,failure_code=?,failure_message=? WHERE id=?",
            original.get("status"),original.get("lease_owner"),original.get("lease_expires_at"),original.get("finished_at"),original.get("failure_code"),original.get("failure_message"),attempt);
        jdbc.update("UPDATE visualization_bim_lw_jobs SET status='RUNNING',row_version=? WHERE id=?",version,job);
    }

    private static void verifyPublicationLeaseWithdrawal(JdbcTemplate jdbc, NamedParameterJdbcTemplate named,
        DataSourceTransactionManager manager, BimLwV2TemporaryPreviewPolicy authority,
        com.zhuoyu.delivery.visualization.bimlw.transfer.control.JdbcBimWorkerRemoteControlLedger control,
        BimWorkerProtocolV1.WorkerBinding binding, String credential,
        BimLwV2TemporaryPreviewPolicy.Source source, long requester) throws Exception {
        jdbc.update("""
            INSERT INTO visualization_bim_lw_artifact_sets(job_id,attempt_id,project_id,model_id,file_id,revision_id,
              source_object_version_id,desired_profile,artifact_set_digest,manifest_storage_object_id,manifest_checksum,manifest_size_bytes)
            SELECT j.id,a.id,j.project_id,j.model_id,j.file_id,j.revision_id,j.source_object_version_id,j.desired_profile,
              REPEAT('8',64),j.source_storage_object_id,REPEAT('9',64),1
            FROM visualization_bim_lw_jobs j JOIN visualization_bim_lw_attempts a ON a.job_id=j.id
            """);
        long artifact = jdbc.queryForObject("SELECT id FROM visualization_bim_lw_artifact_sets",Long.class);
        var canonicalLocked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var probe = org.mockito.Mockito.spy(named);
        org.mockito.Mockito.doAnswer(call -> {
            String sql = call.getArgument(0);
            if (sql.contains("SELECT id, status, target_generation") && sql.contains("FOR UPDATE")) {
                canonicalLocked.countDown();
                assertThat(release.await(10,TimeUnit.SECONDS)).isTrue();
                throw new IllegalStateException("ISOLATED publication metadata fence witness");
            }
            return call.callRealMethod();
        }).when(probe).queryForObject(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyMap(),
            org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<Object>>any());
        var publication = new BimLwV2PublicationRepository(probe,manager,new BimLwV2RolloutAdmissionRepository(probe));
        publication.setTemporaryPreview(authority);
        var command = new BimLwV2PublicationRepository.PublishReadyCommand(artifact,
            jdbc.queryForObject("SELECT id FROM visualization_bim_lw_attempts",Long.class),binding.leaseEpoch(),
            jdbc.queryForObject("SELECT fencing_token FROM visualization_bim_lw_attempts",String.class),"isolated-publication","isolated-publication");
        var renewal = new com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts.AttemptLeaseRenewRequest(
            metadata(),binding,credential,com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts.LocalAttemptPhase.DOWNLOADING,
            0,java.time.Instant.now(),com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerControlContracts.AttemptDetailPhase.DOWNLOADING,
            null,null,0L,source.sizeBytes());
        try (var pool = Executors.newFixedThreadPool(3)) {
            var publishing = pool.submit(() -> assertThatThrownBy(() -> publication.publishVisualReady(command))
                .isInstanceOf(IllegalStateException.class).hasMessage("ISOLATED publication metadata fence witness"));
            assertThat(canonicalLocked.await(10,TimeUnit.SECONDS)).isTrue();
            var renewing = pool.submit(() -> {
                try { control.renewLease(renewal); return "RENEWED"; }
                catch (SecurityException denied) { return "WITHDRAWN"; }
            });
            var withdrawing = pool.submit(() -> {
                var tx = new TransactionTemplate(manager);
                tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
                tx.executeWithoutResult(status -> {
                    assertThat(authority.assessInFlight(requester,source,binding.nodeId(),true)).isEqualTo(BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED);
                    jdbc.update("UPDATE core_users SET status='DISABLED' WHERE id=?",requester);
                });
            });
            Thread.sleep(150);
            assertThat(renewing.isDone()).isFalse();
            assertThat(withdrawing.isDone()).isFalse();
            release.countDown();
            publishing.get(15,TimeUnit.SECONDS);
            withdrawing.get(15,TimeUnit.SECONDS);
            assertThat(renewing.get(15,TimeUnit.SECONDS)).isIn("RENEWED","WITHDRAWN");
        } finally {
            release.countDown();
            jdbc.update("UPDATE core_users SET status='ACTIVE' WHERE id=?",requester);
            jdbc.update("DELETE FROM visualization_bim_lw_artifact_sets WHERE id=? AND status='STAGING'",artifact);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visualization_bim_lw_ready_pointers",Integer.class)).isZero();
    }

    private static void verifyExactUploadCompletion(JdbcTemplate jdbc, NamedParameterJdbcTemplate named,
        DataSourceTransactionManager manager, BimLwV2TemporaryPreviewPolicy.Source source) throws Exception {
        var transaction = new TransactionTemplate(manager);
        var repository = new ResumableUploadSessionRepository(named);
        long[] entryIds = jdbc.queryForObject("""
            SELECT e.id,e.staging_storage_object_id FROM data_file_upload_entries e
            WHERE e.target_file_id=? AND e.target_revision_id=? AND e.target_object_version_id=?
            """, (rs, row) -> new long[]{rs.getLong(1), rs.getLong(2)}, source.fileId(), source.revisionId(), source.objectVersionId());
        long entryId = entryIds[0], storageId = entryIds[1];
        var claim = jdbc.queryForObject("""
            SELECT s.id,s.project_id,s.user_id,s.status,s.expires_at,e.target_directory_id,e.requested_relative_path,
              e.original_name,e.declared_content_type,e.declared_size_bytes,e.declared_checksum,e.part_count,e.chunk_size_bytes,
              o.provider,o.bucket,o.object_key,o.etag,o.checksum,o.content_type,o.size_bytes,o.source_uri_digest,o.last_verified_at
            FROM data_file_upload_entries e JOIN data_file_upload_sessions s ON s.id=e.session_id
            JOIN data_storage_objects o ON o.id=e.staging_storage_object_id WHERE e.id=?
            """, (rs, row) -> new ResumableUploadSessionRepository.CommitClaim(
                new ResumableUploadSessionRepository.FinalizationTarget(rs.getString("id"), rs.getLong("project_id"),
                    rs.getLong("user_id"), entryId, rs.getLong("target_directory_id"), rs.getString("requested_relative_path"),
                    rs.getString("original_name"), rs.getString("declared_content_type"), rs.getLong("declared_size_bytes"),
                    rs.getString("declared_checksum"), null, rs.getString("status"), "COMMITTING", rs.getInt("part_count"),
                    rs.getLong("chunk_size_bytes"), rs.getTimestamp("expires_at").toInstant()), storageId,
                new StorageService.ObjectWriteResult(rs.getString("provider"), rs.getString("bucket"), rs.getString("object_key"),
                    rs.getString("etag"), rs.getString("checksum"), rs.getString("content_type"), rs.getLong("size_bytes"),
                    rs.getString("source_uri_digest"), rs.getTimestamp("last_verified_at").toInstant()), null), entryId);
        java.util.function.Function<ResumableUploadSessionRepository, Boolean> complete = current -> current.completeTemporaryIfcSource(
            claim, source.fileId(), source.revisionId(), source.objectVersionId(), java.time.Instant.now());
        Boolean alreadyCompleted = transaction.execute(status -> complete.apply(repository));
        assertThat(alreadyCompleted).isFalse();
        Map<String, String> changes = new LinkedHashMap<>();
        changes.put("scan", "UPDATE data_file_upload_entries SET state='SCANNING' WHERE id=" + entryId);
        changes.put("paused", "UPDATE data_file_upload_sessions SET status='PAUSED' WHERE id='" + claim.target().sessionId() + "'");
        changes.put("cancelled", "UPDATE data_file_upload_sessions SET status='CANCELLED' WHERE id='" + claim.target().sessionId() + "'");
        changes.put("actor", "UPDATE data_file_upload_sessions SET user_id=1 WHERE id='" + claim.target().sessionId() + "'");
        changes.put("checksum", "UPDATE data_storage_objects SET checksum=REPEAT('0',64) WHERE id=" + storageId);
        changes.put("size", "UPDATE data_storage_objects SET size_bytes=size_bytes+1 WHERE id=" + storageId);
        changes.put("etag", "UPDATE data_storage_objects SET etag=REPEAT('0',32) WHERE id=" + storageId);
        changes.put("bucket", "UPDATE data_storage_objects SET bucket='foreign-isolated' WHERE id=" + storageId);
        changes.put("key", "UPDATE data_storage_objects SET object_key='objects/00/00000000000000000000000000000000' WHERE id=" + storageId);
        changes.put("digest", "UPDATE data_storage_objects SET source_uri_digest=REPEAT('0',64) WHERE id=" + storageId);
        changes.put("verification", "UPDATE data_storage_objects SET last_verified_at=TIMESTAMPADD(SECOND,-1,last_verified_at) WHERE id=" + storageId);
        changes.put("mime", "UPDATE data_storage_objects SET content_type='application/octet-stream' WHERE id=" + storageId);
        changes.put("current", "UPDATE data_file_resources SET current_revision_id=NULL WHERE id=" + source.fileId());
        changes.put("binding", "UPDATE data_file_revision_objects SET current_read=0 WHERE id=" + source.revisionObjectId());
        changes.put("declaration", "UPDATE data_file_upload_entries SET declared_checksum=REPEAT('0',64) WHERE id=" + entryId);
        changes.put("historical-available-staged", "UPDATE data_file_upload_entries SET state='AVAILABLE' WHERE id=" + entryId);
        changes.put("shared-reference", "UPDATE data_file_object_versions SET storage_object_id=" + storageId + " WHERE id<>" + source.objectVersionId() + " LIMIT 1");
        for (var change : changes.entrySet()) {
            transaction.executeWithoutResult(status -> {
                jdbc.update("UPDATE data_file_upload_entries SET state='COMMITTING' WHERE id=?", entryId);
                jdbc.update("UPDATE data_storage_objects SET migration_status='STAGED' WHERE id=?", storageId);
                assertThat(jdbc.update(change.getValue())).as(change.getKey()).isEqualTo(1);
                assertThatThrownBy(() -> complete.apply(repository)).as(change.getKey())
                    .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);
                assertThat(jdbc.queryForObject("SELECT migration_status FROM data_storage_objects WHERE id=?", String.class, storageId)).isEqualTo("STAGED");
                status.setRollbackOnly();
            });
        }
        transaction.executeWithoutResult(status -> {
            jdbc.update("UPDATE data_file_upload_entries SET state='COMMITTING' WHERE id=?", entryId);
            jdbc.update("UPDATE data_storage_objects SET migration_status='STAGED' WHERE id=?", storageId);
            var casLost = org.mockito.Mockito.spy(named);
            org.mockito.Mockito.doReturn(0).when(casLost).update(
                org.mockito.ArgumentMatchers.argThat(sql -> sql.contains("UPDATE data_storage_objects SET migration_status='COMPLETED'")),
                org.mockito.ArgumentMatchers.any(org.springframework.jdbc.core.namedparam.SqlParameterSource.class));
            assertThatThrownBy(() -> complete.apply(new ResumableUploadSessionRepository(casLost)))
                .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);
            assertThat(jdbc.queryForObject("SELECT migration_status FROM data_storage_objects WHERE id=?", String.class, storageId)).isEqualTo("STAGED");
            status.setRollbackOnly();
        });
        jdbc.update("UPDATE data_file_upload_entries SET state='COMMITTING' WHERE id=?", entryId);
        jdbc.update("UPDATE data_storage_objects SET migration_status='STAGED' WHERE id=?", storageId);
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            assertThat(complete.apply(repository)).isTrue();
            throw new IllegalStateException("ISOLATED post-promotion transaction rollback witness");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("SELECT migration_status FROM data_storage_objects WHERE id=?", String.class, storageId)).isEqualTo("STAGED");
        assertThat(jdbc.queryForObject("SELECT state FROM data_file_upload_entries WHERE id=?", String.class, entryId)).isEqualTo("COMMITTING");
        try (var pool = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            var first = pool.submit(() -> { start.await(); return transaction.execute(status -> complete.apply(repository)); });
            var second = pool.submit(() -> { start.await(); return transaction.execute(status -> complete.apply(repository)); });
            start.countDown();
            assertThat(List.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS))).containsExactlyInAnyOrder(true, false);
        } finally {
            jdbc.update("UPDATE data_file_upload_entries SET state='AVAILABLE' WHERE id=?", entryId);
        }
        assertThat(jdbc.queryForObject("SELECT migration_status FROM data_storage_objects WHERE id=?", String.class, storageId)).isEqualTo("COMPLETED");
    }

    private static ClaimRequest claim(BimLwV2TemporaryPreviewProperties p, String node) {
        return new ClaimRequest(1, "IFC_OPEN_SOURCE", p.getWorkerBuildId(), p.getConverterVersion(),
            "sha256:" + "5".repeat(64), p.getConfigDigest(), "isolated-lease-label", 600, node);
    }

    private static String sha(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    private static BimLwV2TemporaryPreviewProperties properties(Properties values) {
        String key = "delivery.collaboration.temporary-preview.";
        var p = new BimLwV2TemporaryPreviewProperties();
        p.setEnabled(Boolean.parseBoolean(values.getProperty(key+"enabled")));
        p.setProjectId(Long.parseLong(values.getProperty(key+"project-id")));
        p.setNodeHandle(values.getProperty(key+"node-handle"));
        p.setWorkerBuildId(values.getProperty(key+"worker-build-id"));
        p.setConverterVersion(values.getProperty(key+"converter-version"));
        p.setConfigDigest(values.getProperty(key+"config-digest"));
        p.setFileId(Long.parseLong(values.getProperty(key+"file-id")));
        p.setRevisionId(Long.parseLong(values.getProperty(key+"revision-id")));
        p.setRevisionObjectId(Long.parseLong(values.getProperty(key+"revision-object-id")));
        p.setObjectVersionId(Long.parseLong(values.getProperty(key+"object-version-id")));
        p.setSourceChecksum(values.getProperty(key+"source-checksum"));
        p.setSourceSizeBytes(Long.parseLong(values.getProperty(key+"source-size-bytes")));
        return p;
    }
}
