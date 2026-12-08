package com.zhuoyu.delivery.visualization.bimlw.persistence;

import static com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Decision.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2AttemptOwnershipProbe;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository.ExactPendingIdentity;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryMacAuthority.*;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Source;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class BimLwMacManualRouteTest {
    private static final String COHORT="a".repeat(64);
    private static final Source SOURCE=new Source(1, 2, 3, 4, 5, "b".repeat(64), 81);
    private static final SourcePin PHYSICAL=new SourcePin(SOURCE, 6, "immutable-version");
    private static final BimLwMacRouteSettings SETTINGS=new BimLwMacRouteSettings(COHORT, 11, "sha256:"+"c".repeat(64),
        "ifc-3", "d".repeat(64), "office-ifc", "e".repeat(64), true, true);
    private final JdbcBimLwMacRouteLedger ledger=mock(JdbcBimLwMacRouteLedger.class);
    private final BimLwV2TemporaryPreviewPolicy policy=mock(BimLwV2TemporaryPreviewPolicy.class);
    private final PlatformTransactionManager tx=mock(PlatformTransactionManager.class);
    private final BimLwMacManualRoute route=new BimLwMacManualRoute(tx, policy, SETTINGS, ledger);

    private void allowedSource() {
        when(tx.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(ledger.audited(1,false)).thenReturn(Optional.of(new JdbcBimLwMacRouteLedger.Assignment(8,11,10)));
        when(ledger.physical(SOURCE)).thenReturn(Optional.of(PHYSICAL));
        when(policy.assessMacCandidateSource(7,PHYSICAL,COHORT,false)).thenReturn(ALLOWED);
    }

    @Test void readReturnsOnlyTheAuditedTargetWithoutAnyLockOrClaim() {
        allowedSource();
        when(ledger.intakeStatus(1)).thenReturn(ALLOWED);
        var assessment=route.assess(7,SOURCE,false);
        assertThat(assessment.decision()).isEqualTo(ALLOWED);
        assertThat(assessment.target()).isEqualTo(new BimLwMacManualRoute.Target(SETTINGS.workerBuildId(),"ifc-3",
            SETTINGS.configDigest(),8,11,COHORT));
        verify(tx).getTransaction(argThat(TransactionDefinition::isReadOnly));
        verify(ledger,never()).lockAuditedMacRoute(any());
        verify(ledger,never()).lockJob(anyLong());
        verify(ledger,never()).lockLiveLocalAttempt(anyLong());
    }

    @Test void statusShowsPauseAndRemoteConflictsWithoutLookingAtAvailableConversionSlots() {
        allowedSource();
        when(ledger.intakeStatus(1)).thenReturn(PAUSED,WORKER_UNAVAILABLE);
        assertThat(route.assess(7,SOURCE,false)).isEqualTo(new BimLwMacManualRoute.Assessment(PAUSED,null));
        assertThat(route.assess(7,SOURCE,false)).isEqualTo(new BimLwMacManualRoute.Assessment(WORKER_UNAVAILABLE,null));
        verify(ledger,never()).lockAuditedMacRoute(any());
    }

    @Test void employeeDenialAndChangedSourceNeverSupplyATarget() {
        allowedSource();
        when(policy.assessMacCandidateSource(7,PHYSICAL,COHORT,false)).thenReturn(FORBIDDEN);
        assertThat(route.assess(7,SOURCE,false).decision()).isEqualTo(FORBIDDEN);
        when(ledger.physical(SOURCE)).thenReturn(Optional.empty());
        assertThat(route.assess(7,SOURCE,false).decision()).isEqualTo(SOURCE_CHANGED);
        verify(ledger,never()).intakeStatus(anyLong());
    }

    @Test void aConfiguredCohortWithoutMatchingCurrentAuditDoesNotAuthorizeEvenARead() {
        when(tx.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(ledger.audited(1,false)).thenReturn(Optional.empty());
        assertThat(route.assess(7,SOURCE,false).decision()).isEqualTo(PAUSED);
        verifyNoInteractions(policy);
    }

    @Test void aWriteRechecksTheRouteAndEmployeeUnderTheCallingTransaction() {
        allowedSource();
        when(ledger.lockAuditedMacRoute(PHYSICAL)).thenReturn(Optional.of(new RouteGrant(PHYSICAL,
            SETTINGS.runtime().orElseThrow(),COHORT,11,21,1,true,true,true)));
        when(policy.assessMacCandidateSource(7,PHYSICAL,COHORT)).thenReturn(FORBIDDEN,ALLOWED);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThat(route.assess(7,SOURCE,true).decision()).isEqualTo(FORBIDDEN);
            assertThat(route.assess(7,SOURCE,true).target().cohortKey()).isEqualTo(COHORT);
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verify(ledger,times(2)).lockAuditedMacRoute(PHYSICAL);
        verify(policy,never()).assessMacCandidateSource(7,PHYSICAL,COHORT,false);
    }

    @Test void oldGenerationCannotBorrowTheNewerJobAndCannotTouchItsSlot() {
        var old=new ExactPendingIdentity(12,1,13,2,3,4,5,6,"immutable-version",SOURCE.checksum(),81,9);
        var job=new JobPin(12,13,7,PHYSICAL,SETTINGS.runtime().orElseThrow(),11,10,COHORT);
        when(ledger.findJob(12)).thenReturn(Optional.of(job));
        var slot=mock(BimLwV2AttemptOwnershipProbe.class);
        assertThatThrownBy(() -> route.forClaim(old,slot)).hasMessageContaining("write transaction");
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThat(route.forClaim(old,slot)).isEqualTo(SOURCE_CHANGED);
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verifyNoInteractions(slot);
        verify(ledger,never()).lockAuditedMacRoute(any());
    }

    @Test void localLeaseSqlRequiresLiveMacOwnershipAndRejectsAnyRemoteBindingOrConflictingCleanup() {
        var jdbc=mock(NamedParameterJdbcTemplate.class);
        var realLedger=new JdbcBimLwMacRouteLedger(jdbc,SETTINGS,new BimLwV2TemporaryPreviewProperties());
        when(jdbc.query(anyString(),any(SqlParameterSource.class),any(RowMapper.class))).thenAnswer(call -> {
            String query=call.getArgument(0);
            assertThat(query).contains("a.active_job_id=a.job_id","a.lease_expires_at>UTC_TIMESTAMP(6)",
                "BINARY a.lease_owner=BINARY :leaseOwner","SHA2(a.fencing_token,256)",
                "rb.id IS NULL","lc.attempt_lease_epoch=a.lease_epoch",
                "lc.cleanup_node_id_hash=:cleanupNode","lc.state='PENDING'","FOR SHARE OF a");
            SqlParameterSource params=call.getArgument(1);
            assertThat(params.getValue("attemptId")).isEqualTo(52L);
            assertThat(params.getValue("leaseOwner")).isEqualTo(SETTINGS.leaseOwner());
            assertThat(params.getValue("cleanupNode")).isEqualTo(SETTINGS.cleanupNodeIdHash());
            return java.util.List.of();
        });
        assertThat(realLedger.lockLiveLocalAttempt(52)).isEmpty();
    }
}
