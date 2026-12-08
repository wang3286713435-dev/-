package com.zhuoyu.delivery.visualization.bimlw.persistence;

import static com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Decision.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipProbe;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.PublicationResult;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryMacAuthority.*;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Source;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class BimLwV2TemporaryMacAuthorityTest {
    private static final String COHORT = "c".repeat(64);
    private static final SourcePin SOURCE = new SourcePin(new Source(211, 212, 213, 214, 215,
        "a".repeat(64), 1024), 216, "fixture-physical-object");
    private static final RuntimePin RUNTIME = new RuntimePin("sha256:" + "b".repeat(64), "fixture-ifc", "d".repeat(64));
    private static final JobPin JOB = new JobPin(217, 218, 19, SOURCE, RUNTIME, 3, 4, COHORT);
    private static final BimLwV2AttemptClaim CLAIM = new BimLwV2AttemptClaim(219, 217, 5, "lease-fixture");

    private final BimLwV2TemporaryPreviewPolicy policy = mock(BimLwV2TemporaryPreviewPolicy.class);
    private final Ledger ledger = mock(Ledger.class);
    private final BimLwV2AttemptOwnershipProbe slot = mock(BimLwV2AttemptOwnershipProbe.class);
    private final BimLwV2TemporaryMacAuthority authority = new BimLwV2TemporaryMacAuthority(policy, ledger);

    @Test void inactiveOrUndrainedRouteNeverFallsBackOrTouchesSource() {
        assertThatThrownBy(() -> authority.forSubmission(19, SOURCE, RUNTIME)).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(ledger);
        inTransaction(() -> {
            when(ledger.lockAuditedMacRoute(any(SourcePin.class))).thenReturn(Optional.empty(), Optional.of(route(false, true)),
                Optional.of(new RouteGrant(SOURCE, RUNTIME, COHORT, 3, 0, 1, true, true, true)));
            for (int i = 0; i < 3; i++) assertThat(authority.forSubmission(19, SOURCE, RUNTIME)).isEqualTo(PAUSED);
        });
        verifyNoInteractions(policy, slot);
    }

    @Test void submissionRechecksSourceAndPermissionWithoutRequiringAnIdleSlot() {
        inTransaction(() -> {
            when(ledger.lockAuditedMacRoute(any(SourcePin.class))).thenReturn(Optional.of(route(true, true)));
            when(policy.assessMacCandidateSource(19, SOURCE, COHORT)).thenReturn(ALLOWED, FORBIDDEN);
            assertThat(authority.forSubmission(19, SOURCE, RUNTIME)).isEqualTo(ALLOWED);
            assertThat(authority.forSubmission(19, SOURCE, RUNTIME)).isEqualTo(FORBIDDEN);
            var wrongObject = new SourcePin(SOURCE.source(), 999, SOURCE.physicalVersion());
            assertThat(authority.forSubmission(19, wrongObject, RUNTIME)).isEqualTo(SOURCE_CHANGED);
        });
        verify(ledger, never()).lockJob(anyLong());
        verifyNoInteractions(slot);
    }

    @Test void claimRechecksJobAfterAuthorityAndFailsOnLostSlotOrChangedGeneration() {
        inTransaction(() -> {
            when(ledger.lockAuditedMacRoute(any(SourcePin.class))).thenReturn(Optional.of(route(true, true)));
            when(policy.assessMacCandidateSource(19, SOURCE, COHORT)).thenReturn(ALLOWED);
            var newer = new JobPin(217, 218, 19, SOURCE, RUNTIME, 3, 5, COHORT);
            when(ledger.lockJob(217)).thenReturn(Optional.of(new JobRow(newer, JobState.PENDING)),
                Optional.of(new JobRow(JOB, JobState.PENDING)));
            assertThat(authority.forClaim(JOB, slot)).isEqualTo(SOURCE_CHANGED);
            verifyNoInteractions(slot);
            doThrow(new IllegalStateException("no slot")).when(slot).assertOwned();
            assertThatThrownBy(() -> authority.forClaim(JOB, slot)).hasMessage("no slot");
        });
    }

    @Test void inFlightRequiresLocalBindingAndExactFenceEvenWhenOnlyIntakeIsPaused() throws Exception {
        var digest = leaseDigest();
        inTransaction(() -> {
            when(ledger.lockAuditedMacRoute(any(SourcePin.class))).thenReturn(Optional.of(route(true, false)));
            when(policy.assessMacCandidateSource(19, SOURCE, COHORT)).thenReturn(ALLOWED);
            when(ledger.lockJob(217)).thenReturn(Optional.of(new JobRow(JOB, JobState.RUNNING)));
            when(ledger.lockLiveLocalAttempt(219)).thenReturn(Optional.empty(), Optional.of(new LocalBinding(JOB, 219, 4, digest)),
                Optional.of(new LocalBinding(JOB, 219, 5, digest)));
            assertThat(authority.forClaim(JOB, slot)).isEqualTo(PAUSED);
            assertThat(authority.inFlight(JOB, CLAIM, slot)).isEqualTo(FORBIDDEN);
            assertThat(authority.inFlight(JOB, CLAIM, slot)).isEqualTo(FORBIDDEN);
            assertThat(authority.inFlight(JOB, CLAIM, slot)).isEqualTo(ALLOWED);
        });
        verify(slot).assertOwned();
    }

    @Test void returnedVersionRequiresIndependentCommittedPointerOfTheSameAttempt() throws Exception {
        var result = new PublicationResult(220, 221, null, 6);
        var valid = new CommittedReady(JOB, 219, 5, leaseDigest(), 220, 6, 221);
        var stale = new CommittedReady(JOB, 219, 5, leaseDigest(), 220, 7, 222);
        inTransaction(() -> assertThatThrownBy(() -> authority.readCommittedReady(JOB, CLAIM, result))
            .hasMessageContaining("after commit"));
        verifyNoInteractions(ledger);
        when(ledger.readCommittedReady(JOB, 220)).thenReturn(Optional.empty(), Optional.of(stale), Optional.of(valid));
        assertThat(authority.readCommittedReady(JOB, CLAIM, result)).isEmpty();
        assertThat(authority.readCommittedReady(JOB, CLAIM, result)).isEmpty();
        assertThat(authority.readCommittedReady(JOB, CLAIM, result)).contains(new ReadyVersion(211, 218, 213, 215, 6));
        assertThat(authority.readCommittedReady(JOB, new BimLwV2AttemptClaim(219, 217, 5, "wrong-fence"), result)).isEmpty();
    }

    @Test void jdbcReadyCandidateOnlyReadsAnExactUniqueCommittedVersion() throws Exception {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var reader = new BimLwV2TemporaryMacReadyReadback(jdbc);
        inTransaction(() -> assertThatThrownBy(() -> reader.read(JOB, 220, COHORT)).hasMessageContaining("independent committed read"));
        verifyNoInteractions(jdbc);
        var row = new CommittedReady(JOB, 219, 5, leaseDigest(), 220, 6, 221);
        when(jdbc.query(anyString(), any(SqlParameterSource.class), any(RowMapper.class))).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            assertThat(sql.stripLeading()).startsWith("SELECT pointer.id");
            assertThat(sql).contains("file.current_revision_id=job.revision_id", "binding.current_read=1",
                "job.source_physical_object_version_id=BINARY :physicalVersion", "attempt.status='SUCCEEDED'",
                "pointer.current_target_generation=job.target_generation").doesNotContain("FOR UPDATE");
            SqlParameterSource params = invocation.getArgument(1);
            assertThat(params.getValue("revisionId")).isEqualTo(213L);
            assertThat(params.getValue("bindingId")).isEqualTo(214L);
            assertThat(params.getValue("versionId")).isEqualTo(215L);
            return Long.valueOf(220).equals(params.getValue("pointerId")) ? java.util.List.of(row) : java.util.List.of(row, row);
        });
        assertThat(reader.read(JOB, 220, COHORT)).contains(row);
        assertThat(reader.read(JOB, 222, COHORT)).isEmpty();
    }

    private static RouteGrant route(boolean drained, boolean intake) {
        return new RouteGrant(SOURCE, RUNTIME, COHORT, 3, 44, 1, drained, intake, true);
    }

    private static String leaseDigest() throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
            .digest(CLAIM.fencingToken().getBytes(StandardCharsets.UTF_8)));
    }

    private static void inTransaction(Runnable operation) {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            operation.run();
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }
}
