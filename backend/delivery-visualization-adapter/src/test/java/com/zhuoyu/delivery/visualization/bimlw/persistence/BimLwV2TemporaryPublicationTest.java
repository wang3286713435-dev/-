package com.zhuoyu.delivery.visualization.bimlw.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class BimLwV2TemporaryPublicationTest {
    @Test
    void temporaryClaimUsesIndependentAuthorityEvenWhenGlobalSubmissionIsOff() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var repository = new BimLwV2PublicationRepository(jdbc, mock(PlatformTransactionManager.class));
        var policy = mock(BimLwV2TemporaryPreviewPolicy.class);
        when(policy.isTemporaryProject(900L)).thenReturn(true);
        String node = "bimnode_" + "a".repeat(64);
        when(policy.assessJob(1L, node, true, true))
            .thenReturn(BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED);
        repository.setTemporaryPreview(policy);
        repository.setSubmissionEnabled(false);
        clearInvocations(jdbc);

        assertThat(repository.claimPolicyAllows(1L, 900L, node)).isTrue();
        assertThat(repository.claimPolicyAllows(1L, 900L, null)).isFalse();
        verifyNoInteractions(jdbc);
    }

    @Test
    void unapprovedTemporarySourceLeavesNoJobAdmissionOrPreparationSideEffect() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        var policy = mock(BimLwV2TemporaryPreviewPolicy.class);
        when(policy.isTemporaryProject(900L)).thenReturn(true);
        when(policy.assess(eq(700L), any(), eq(true)))
            .thenReturn(BimLwV2TemporaryPreviewPolicy.Decision.PAUSED);
        var repository = new BimLwV2PublicationRepository(jdbc, transactions);
        repository.setTemporaryPreview(policy);
        clearInvocations(jdbc);
        Runnable prepare = mock(Runnable.class);
        var command = new BimLwV2PublicationRepository.CreateJobCommand("a".repeat(64),
            900L, 905L, 901L, 902L, 903L, 904L, "BIM_VIEW",
            BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION, "sha256:" + "b".repeat(64),
            "ifc-runtime-v1", "c".repeat(64), "a".repeat(64), 1024L, "application/ifc",
            "MANUAL_HIGH", "MANUAL", 700L);

        assertThat(repository.createOrFindAdmittedJob(command, prepare, "user:700", "TEMP fixture"))
            .isEmpty();
        verify(policy).assess(eq(700L), any(), eq(true));
        verifyNoInteractions(jdbc, prepare);
    }
}
