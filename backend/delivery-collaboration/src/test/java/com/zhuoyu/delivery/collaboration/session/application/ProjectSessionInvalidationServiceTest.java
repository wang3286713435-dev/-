package com.zhuoyu.delivery.collaboration.session.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;

import com.zhuoyu.delivery.collaboration.assetaccess.repository.JdbcAssetAccessSessionRepository;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcViewerSessionRepository;
import com.zhuoyu.delivery.collaboration.session.repository.JdbcWorkspaceSessionRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;

class ProjectSessionInvalidationServiceTest {

    private static final Instant NOW = Instant.parse("2026-07-17T00:00:00Z");

    @Test
    void revokesWorkspaceAndViewerSessionsAtTheSameClockInstant() {
        var workspaceSessions = mock(JdbcWorkspaceSessionRepository.class);
        var viewerSessions = mock(JdbcViewerSessionRepository.class);
        var assetSessions = mock(JdbcAssetAccessSessionRepository.class);
        var service = new ProjectSessionInvalidationService(
            workspaceSessions,
            viewerSessions,
            assetSessions,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );

        service.invalidateMember(503L, 81L);

        var order = inOrder(workspaceSessions, viewerSessions, assetSessions);
        order.verify(workspaceSessions).revokeActiveForMember(503L, 81L, NOW);
        order.verify(viewerSessions).revokeActiveForMember(503L, 81L, NOW);
        order.verify(assetSessions).revokeActiveForMember(503L, 81L, NOW);
    }

    @Test
    void invalidationRequiresAnExistingTransaction() throws NoSuchMethodException {
        var method = ProjectSessionInvalidationService.class.getMethod(
            "invalidateMember",
            Long.class,
            Long.class
        );
        var transactionAttributes = new AnnotationTransactionAttributeSource();
        var attribute = transactionAttributes.getTransactionAttribute(
            method,
            ProjectSessionInvalidationService.class
        );

        assertThat(attribute).isNotNull();
        assertThat(attribute.getPropagationBehavior())
            .isEqualTo(TransactionDefinition.PROPAGATION_MANDATORY);
    }
}
