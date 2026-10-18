package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrant;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantClaim;
import com.zhuoyu.delivery.visualization.bimlw.source.BimSourceMaterializer;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

class BimSourceMaterializerExecutionAdapterTest {

    @Test
    void bindsOwnedAttemptScopeBeforeIssuingAndImmediatelyMaterializing() {
        BimSourceMaterializer materializer = mock(BimSourceMaterializer.class);
        BimSourceMaterializerExecutionAdapter.GrantProvider issuer = mock(
            BimSourceMaterializerExecutionAdapter.GrantProvider.class
        );
        ExactSourceGrant grant = mock(ExactSourceGrant.class);
        BimSourceMaterializer.MaterializedSource materialized = mock(
            BimSourceMaterializer.MaterializedSource.class
        );
        BimLwV2AttemptOwnershipProbe ownership = mock(
            BimLwV2AttemptOwnershipProbe.class
        );
        BimLwV2LocalAttemptCleanupPort.Registration cleanupRegistration =
            new BimLwV2LocalAttemptCleanupPort.Registration(
                501L,
                701L,
                3L,
                "c".repeat(64)
            );
        Path root = Path.of("/private/attempt-701");
        String fenceDigest = "f".repeat(64);
        BimLwV2SourceMaterializationPort.SourceRequest request =
            new BimLwV2SourceMaterializationPort.SourceRequest(
                701L,
                501L,
                3L,
                fenceDigest,
                BimLwV2SourceMaterializationPort.SOURCE_AUDIENCE,
                503L,
                3813L,
                9001L,
                9101L,
                3026L,
                4026L,
                "physical-v1",
                "a".repeat(64),
                1024L,
                "application/x-step",
                "IFC"
            );
        when(issuer.issue(any(ExactSourceGrantClaim.class)))
            .thenReturn(grant);
        when(grant.attemptId()).thenReturn(701L);
        when(grant.jobId()).thenReturn(501L);
        when(grant.leaseEpoch()).thenReturn(3L);
        when(grant.projectId()).thenReturn(503L);
        when(grant.fileId()).thenReturn(3813L);
        when(grant.revisionId()).thenReturn(9001L);
        when(grant.sourceRevisionObjectId()).thenReturn(9101L);
        when(grant.sourceObjectVersionId()).thenReturn(3026L);
        when(grant.storageObjectId()).thenReturn(4026L);
        when(grant.physicalObjectVersionId()).thenReturn("physical-v1");
        when(grant.checksum()).thenReturn("a".repeat(64));
        when(grant.sizeBytes()).thenReturn(1024L);
        when(grant.mimeType()).thenReturn("application/x-step");
        when(grant.sourceFormat()).thenReturn("IFC");
        when(grant.audience()).thenReturn(
            BimLwV2SourceMaterializationPort.SOURCE_AUDIENCE
        );
        when(materializer.materialize(
            eq(grant),
            eq(root),
            any(),
            eq(cleanupRegistration.markerNonce())
        ))
            .thenReturn(materialized);
        BimSourceMaterializerExecutionAdapter adapter =
            new BimSourceMaterializerExecutionAdapter(
                materializer,
                issuer
            );

        adapter.materializeOwned(
            request,
            root,
            ownership,
            cleanupRegistration
        );

        ArgumentCaptor<ExactSourceGrantClaim> issued =
            ArgumentCaptor.forClass(ExactSourceGrantClaim.class);
        InOrder order = inOrder(ownership, issuer, materializer);
        order.verify(ownership).assertOwned();
        order.verify(issuer).issue(issued.capture());
        order.verify(materializer).materialize(
            eq(grant),
            eq(root),
            any(),
            eq(cleanupRegistration.markerNonce())
        );
        assertThat(issued.getValue().attemptId())
            .isEqualTo(701L);
        assertThat(issued.getValue().jobId())
            .isEqualTo(501L);
        assertThat(issued.getValue().leaseEpoch())
            .isEqualTo(3L);
        assertThat(issued.getValue().fencingToken())
            .isEqualTo(fenceDigest);
    }
}
