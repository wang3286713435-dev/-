package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipProbe;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.ExactPendingIdentity;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class JdbcBimLwMacSlotRecoveryTest {
    private static final String TOKEN = "a".repeat(64);
    private final ExactPendingIdentity identity = new ExactPendingIdentity(7,9,12,14,18,22,25,31,
        "etag:fixed", "b".repeat(64),101,1);
    private final Path attempts = Path.of("/isolated/narrow/attempts");
    private final NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final BimLwV2AttemptOwnershipProbe guard = mock(BimLwV2AttemptOwnershipProbe.class);
    private final BimLwMacSingleClaimCoordinator.TerminalCleanup cleanup = mock(BimLwMacSingleClaimCoordinator.TerminalCleanup.class);
    private final ResultSet job = mock(ResultSet.class);
    private final ResultSet attempt = mock(ResultSet.class);
    private final AtomicInteger commits = new AtomicInteger();
    private final List<String> order = new ArrayList<>();
    private boolean missingJob, missingAttempt, active;
    private JdbcBimLwMacSlotRecovery recovery;
    private BimLwMacProjectSlots.Pending pending;

    @BeforeEach @SuppressWarnings({"rawtypes","unchecked"})
    void setup() throws Exception {
        recovery = new JdbcBimLwMacSlotRecovery(jdbc,manager,attempts,cleanup);
        String fence = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(TOKEN.getBytes(StandardCharsets.UTF_8)));
        pending = new BimLwMacProjectSlots.Pending(identity.projectId(),identity.jobId(),BimLwMacProjectSlots.selectionHash(identity),fence);
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        doAnswer(call -> { commits.incrementAndGet(); return null; }).when(manager).commit(any(TransactionStatus.class));
        when(job.getLong("id")).thenReturn(identity.jobId());
        when(job.getLong("project_id")).thenReturn(identity.projectId());
        when(job.getLong("model_id")).thenReturn(identity.modelId());
        when(job.getLong("file_id")).thenReturn(identity.fileId());
        when(job.getLong("revision_id")).thenReturn(identity.revisionId());
        when(job.getLong("source_revision_object_id")).thenReturn(identity.revisionObjectId());
        when(job.getLong("source_object_version_id")).thenReturn(identity.objectVersionId());
        when(job.getLong("source_storage_object_id")).thenReturn(identity.storageObjectId());
        when(job.getString("source_physical_object_version_id")).thenReturn(identity.physicalObjectVersionId());
        when(job.getString("source_checksum")).thenReturn(identity.sourceChecksum());
        when(job.getLong("source_size_bytes")).thenReturn(identity.sourceSizeBytes());
        when(job.getLong("target_generation")).thenReturn(identity.targetGeneration());
        when(job.getString("status")).thenReturn("READY");
        when(job.getLong("row_version")).thenReturn(1L);
        when(attempt.getLong("id")).thenReturn(37L);
        when(attempt.getLong("lease_epoch")).thenReturn(1L);
        when(attempt.getString("status")).thenReturn("SUCCEEDED");
        when(attempt.getString("matched_token")).thenReturn(TOKEN);
        when(attempt.getBoolean("finished")).thenReturn(true);
        when(attempt.getBoolean("lease_released")).thenReturn(true);
        when(jdbc.query(anyString(),anyMap(),any(RowMapper.class))).thenAnswer(call -> {
            String sql = call.getArgument(0);
            Map<String,Object> params = call.getArgument(1);
            RowMapper mapper = call.getArgument(2);
            assertThat(sql).contains("FOR UPDATE NOWAIT");
            assertThat(params.get("job")).isEqualTo(identity.jobId());
            assertThat(params.get("project")).isEqualTo(identity.projectId());
            if (sql.contains("FROM visualization_bim_lw_jobs")) {
                order.add("job");
                return missingJob ? List.of() : List.of(mapper.mapRow(job,0));
            }
            assertThat(sql).contains("ORDER BY attempt_no DESC","SHA2(CONVERT(fencing_token USING utf8mb4),256)=:fence");
            assertThat(params.get("fence")).isEqualTo(fence);
            order.add("latest");
            return missingAttempt ? List.of() : List.of(mapper.mapRow(attempt,0));
        });
        when(jdbc.queryForList(anyString(),anyMap(),eq(Long.class))).thenAnswer(call -> {
            String sql = call.getArgument(0);
            assertThat(sql).contains("active_job_id=:job","FOR UPDATE NOWAIT");
            order.add("active");
            return active ? List.of(19L) : List.of();
        });
    }

    @Test void releasesANeverClaimedPendingSelectionAfterTheJobAndHistoryWereLocked() throws Exception {
        when(job.getString("status")).thenReturn("PENDING");
        missingAttempt = true;
        assertThat(recovery.isSafeToRelease(pending,guard)).isTrue();
        assertThat(order).containsExactly("job","active","latest");
        assertThat(commits).hasValue(1);
        verifyNoInteractions(cleanup);
    }

    @Test void aChangedMissingOrInvalidSelectionNeverReleasesTheMarker() throws Exception {
        missingJob = true;
        assertThat(recovery.isSafeToRelease(pending,guard)).isFalse();
        missingJob = false;
        when(job.getLong("target_generation")).thenReturn(2L);
        assertThat(recovery.isSafeToRelease(pending,guard)).isFalse();
        assertThat(recovery.isSafeToRelease(new BimLwMacProjectSlots.Pending(9,7,"f","f"),guard)).isFalse();
        assertThat(order).containsExactly("job","job");
        verifyNoInteractions(cleanup);
    }

    @Test void pendingWithRotatedFenceOrAnActiveEarlierAttemptIsNotProofOfNoClaim() throws Exception {
        when(job.getString("status")).thenReturn("PENDING");
        when(attempt.getString("matched_token")).thenReturn(null);
        assertThat(recovery.isSafeToRelease(pending,guard)).isFalse();
        when(job.getString("status")).thenReturn("READY");
        assertThat(recovery.isSafeToRelease(pending,guard)).isFalse();
        active=true;
        assertThat(recovery.isSafeToRelease(pending,guard)).isFalse();
        verifyNoInteractions(cleanup);
    }

    @Test void requiresACommittedMatchingTerminalAttemptAndRealCleanupBeforeReturningTheSlot() {
        var claim=new BimLwV2AttemptClaim(37,7,1,TOKEN);
        doAnswer(call -> {
            assertThat(commits).hasValue(1);
            order.add("cleanup");
            return null;
        }).when(cleanup).requireTerminalAndClean(claim,attempts.resolve("attempt-7-37"),guard);
        assertThat(recovery.isSafeToRelease(pending,guard)).isTrue();
        assertThat(commits).hasValue(2);
        assertThat(order).containsExactly("job","active","latest","cleanup","job","active","latest");
        verify(cleanup).requireTerminalAndClean(claim,attempts.resolve("attempt-7-37"),guard);
    }

    @Test void aLaterSupersedePreservesTheAlreadyFinishedAttemptAndItsCleanupRequirement() throws Exception {
        when(job.getString("status")).thenReturn("SUPERSEDED");
        assertThat(recovery.isSafeToRelease(pending,guard)).isTrue();
        verify(cleanup).requireTerminalAndClean(new BimLwV2AttemptClaim(37,7,1,TOKEN),
            attempts.resolve("attempt-7-37"),guard);
        when(attempt.getString("status")).thenReturn("OUTCOME_UNKNOWN");
        assertThat(recovery.isSafeToRelease(pending,guard)).isFalse();
        verifyNoMoreInteractions(cleanup);
    }

    @Test void incompleteCleanupOrChangedJobDuringHostInspectionKeepsTheMarker() throws Exception {
        doThrow(new IllegalStateException("host cleanup not confirmed"))
            .when(cleanup).requireTerminalAndClean(any(),any(),eq(guard));
        assertThat(recovery.isSafeToRelease(pending,guard)).isFalse();
        reset(cleanup);
        doAnswer(call -> { when(job.getLong("row_version")).thenReturn(2L); return null; })
            .when(cleanup).requireTerminalAndClean(any(),any(),eq(guard));
        assertThat(recovery.isSafeToRelease(pending,guard)).isFalse();
    }

    @Test void runningUnknownOrIncompleteAttemptsDoNotBecomeTerminalByLeaseExpiry() throws Exception {
        for (String s : List.of("RUNNING","OUTCOME_UNKNOWN","PENDING")) {
            when(job.getString("status")).thenReturn(s);
            assertThat(recovery.isSafeToRelease(pending,guard)).isFalse();
        }
        when(job.getString("status")).thenReturn("READY");
        when(attempt.getBoolean("lease_released")).thenReturn(false);
        assertThat(recovery.isSafeToRelease(pending,guard)).isFalse();
        when(attempt.getBoolean("lease_released")).thenReturn(true);
        when(attempt.getBoolean("finished")).thenReturn(false);
        assertThat(recovery.isSafeToRelease(pending,guard)).isFalse();
        verifyNoInteractions(cleanup);
    }

    @Test void aDatabaseLockConflictAndAmbientTransactionKeepTheMarker() {
        when(manager.getTransaction(any())).thenThrow(new CannotAcquireLockException("fixture lock"));
        assertThat(recovery.isSafeToRelease(pending,guard)).isFalse();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try { assertThat(recovery.isSafeToRelease(pending,guard)).isFalse(); }
        finally { TransactionSynchronizationManager.setActualTransactionActive(false); }
        verifyNoInteractions(cleanup,jdbc);
    }
}
