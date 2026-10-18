package com.zhuoyu.delivery.datasteward.directory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.nas.application.ObjectFileLogicalDirectoryPathResolver;
import org.mockito.ArgumentCaptor;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class LegacyDirectoryProjectionServiceTest {

    private final LegacyDirectoryProjectionService service = new LegacyDirectoryProjectionService(
        null, new ObjectFileLogicalDirectoryPathResolver());

    @Test
    void plansEveryAncestorAfterRemovingTheProjectMappingRoot() {
        LegacyDirectoryProjectionService.PathPlan plan =
            service.planPath(
                "nas://server/share/project/A/B/C/model.rvt",
                List.of("//server/share/project")
            );

        assertThat(plan.parentRelativePath()).isEqualTo("A/B/C");
        assertThat(plan.directoryPaths()).containsExactly("A", "A/B", "A/B/C");
    }

    @Test
    void refusesAnAbsolutePathOutsideTheProjectMappings() {
        assertThatThrownBy(() -> service.planPath(
            "/other-project/private/model.rvt",
            List.of("/srv/approved-project")
        ))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("mapping root");
    }

    @Test
    void refusesTraversalSegmentsInsteadOfMaterializingThem() {
        assertThatThrownBy(() -> service.planPath(
            "A/../private/model.rvt",
            List.of("/srv/approved-project")
        ))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("segment");
    }

    @Test
    void keepsMappingRootMatchingCaseSensitiveLikeTheExistingProjection() {
        assertThatThrownBy(() -> service.planPath(
            "/Volumes/company/project-a/model.rvt",
            List.of("/Volumes/company/Project-A")
        ))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("mapping root");
    }

    @Test
    void keepsAProjectRootFileEligibleWithoutInventingAnAncestor() {
        LegacyDirectoryProjectionService.PathPlan plan =
            service.planPath("model.ifc", List.of());

        assertThat(plan.parentRelativePath()).isEmpty();
        assertThat(plan.directoryPaths()).isEmpty();
    }

    @Test
    void materializesOneWholeBatchBeforeAdvancingItsCheckpoint() {
        LegacyDirectoryProjectionRepository repository =
            mock(LegacyDirectoryProjectionRepository.class);
        LegacyDirectoryProjectionService batchService = new LegacyDirectoryProjectionService(
            repository, new ObjectFileLogicalDirectoryPathResolver());
        LegacyDirectoryProjectionRepository.ProjectionLease lease =
            new LegacyDirectoryProjectionRepository.ProjectionLease(
                41L, 9L, 4L, 20L, 200L, "worker-a", Instant.parse("2026-08-03T12:05:00Z")
            );
        LegacyDirectoryProjectionRepository.LegacyFile file =
            new LegacyDirectoryProjectionRepository.LegacyFile(
                100L, 9L, "/srv/project/交付资料/图纸/model.ifc", "model.ifc", 6L
            );
        when(repository.listEnabledMappingRoots(9L)).thenReturn(List.of("/srv/project"));
        String mappingRootsDigest = LegacyDirectoryProjectionService.mappingRootsDigest(
            List.of("/srv/project"));
        when(repository.pinOrVerifyMappingRootsDigest(lease, mappingRootsDigest, 7L))
            .thenReturn(true);
        when(repository.requireRootDirectoryId(9L)).thenReturn(1L);
        when(repository.requireWorkspaceNamespaceKey(9L)).thenReturn("namespace");
        when(repository.loadEligibleBatch(9L, 20L, 200L, 1)).thenReturn(List.of(file));
        when(repository.upsertLegacyDirectory(
            lease, "namespace", 1L, "交付资料", "交付资料", "", 7L))
            .thenReturn(11L);
        when(repository.upsertLegacyDirectory(
            lease, "namespace", 11L, "交付资料/图纸", "图纸", "交付资料", 7L))
            .thenReturn(12L);
        when(repository.bindFileIfUnchanged(lease, 100L,
            "/srv/project/交付资料/图纸/model.ifc", 6L, 12L, 7L)).thenReturn(true);
        when(repository.checkpointAndRelease(lease, 100L, mappingRootsDigest, 7L))
            .thenReturn(true);

        LegacyDirectoryProjectionService.BatchResult result =
            batchService.projectClaimedBatch(lease, 1, 7L);

        assertThat(result).isEqualTo(new LegacyDirectoryProjectionService.BatchResult(
            "CHECKPOINTED", 1, 100L));
        InOrder writes = inOrder(repository);
        writes.verify(repository).upsertLegacyDirectory(
            lease, "namespace", 1L, "交付资料", "交付资料", "", 7L);
        writes.verify(repository).upsertLegacyDirectory(
            lease, "namespace", 11L, "交付资料/图纸", "图纸", "交付资料", 7L);
        writes.verify(repository).bindFileIfUnchanged(
            lease, 100L, "/srv/project/交付资料/图纸/model.ifc", 6L, 12L, 7L);
        verify(repository).checkpointAndRelease(lease, 100L, mappingRootsDigest, 7L);
    }

    @Test
    void bindsAnActiveNullLogicalPathFileToTheProjectRootByOriginalName() {
        LegacyDirectoryProjectionRepository repository =
            mock(LegacyDirectoryProjectionRepository.class);
        LegacyDirectoryProjectionService batchService = new LegacyDirectoryProjectionService(
            repository, new ObjectFileLogicalDirectoryPathResolver());
        LegacyDirectoryProjectionRepository.ProjectionLease lease =
            new LegacyDirectoryProjectionRepository.ProjectionLease(
                41L, 9L, 4L, 20L, 200L, "worker-a", Instant.parse("2026-08-03T12:05:00Z")
            );
        LegacyDirectoryProjectionRepository.LegacyFile file =
            new LegacyDirectoryProjectionRepository.LegacyFile(
                100L, 9L, null, "model.ifc", 6L
            );
        when(repository.listEnabledMappingRoots(9L)).thenReturn(List.of());
        String mappingRootsDigest = LegacyDirectoryProjectionService.mappingRootsDigest(List.of());
        when(repository.pinOrVerifyMappingRootsDigest(lease, mappingRootsDigest, 7L))
            .thenReturn(true);
        when(repository.requireRootDirectoryId(9L)).thenReturn(1L);
        when(repository.requireWorkspaceNamespaceKey(9L)).thenReturn("namespace");
        when(repository.loadEligibleBatch(9L, 20L, 200L, 1)).thenReturn(List.of(file));
        when(repository.bindFileIfUnchanged(lease, 100L, null, 6L, 1L, 7L)).thenReturn(true);
        when(repository.checkpointAndRelease(lease, 100L, mappingRootsDigest, 7L))
            .thenReturn(true);

        LegacyDirectoryProjectionService.BatchResult result =
            batchService.projectClaimedBatch(lease, 1, 7L);

        assertThat(result.projectedCount()).isEqualTo(1);
        verify(repository, never()).upsertLegacyDirectory(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyLong());
        verify(repository).bindFileIfUnchanged(lease, 100L, null, 6L, 1L, 7L);
    }

    @Test
    void pinsOneNormalizedMappingRootDigestBeforeReadingAClaimedBatch() {
        LegacyDirectoryProjectionRepository repository =
            mock(LegacyDirectoryProjectionRepository.class);
        LegacyDirectoryProjectionService batchService = new LegacyDirectoryProjectionService(
            repository, new ObjectFileLogicalDirectoryPathResolver());
        LegacyDirectoryProjectionRepository.ProjectionLease lease =
            new LegacyDirectoryProjectionRepository.ProjectionLease(
                41L, 9L, 4L, 20L, 200L, "worker-a", Instant.parse("2026-08-03T12:05:00Z")
            );
        when(repository.listEnabledMappingRoots(9L)).thenReturn(List.of(
            " /srv/project/b/ ", "\\srv\\project\\a", "/srv/project/b"
        ));
        when(repository.pinOrVerifyMappingRootsDigest(
            org.mockito.ArgumentMatchers.eq(lease),
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.eq(7L)
        )).thenReturn(true);
        when(repository.requireRootDirectoryId(9L)).thenReturn(1L);
        when(repository.requireWorkspaceNamespaceKey(9L)).thenReturn("namespace");
        when(repository.loadEligibleBatch(9L, 20L, 200L, 1)).thenReturn(List.of());

        assertThat(batchService.projectClaimedBatch(lease, 1, 7L).status())
            .isEqualTo("DRAINED");

        ArgumentCaptor<String> digest = ArgumentCaptor.forClass(String.class);
        verify(repository).pinOrVerifyMappingRootsDigest(
            org.mockito.ArgumentMatchers.eq(lease),
            digest.capture(),
            org.mockito.ArgumentMatchers.eq(7L));
        assertThat(digest.getValue()).matches("[0-9a-f]{64}");
        assertThat(digest.getValue()).isEqualTo(
            LegacyDirectoryProjectionService.mappingRootsDigest(List.of(
                "/srv/project/a", "/srv/project/b"
            ))
        );
    }

    @Test
    void refusesReadyWhenAChangedLogicalPathStillPointsAtAnotherValidDirectory() {
        LegacyDirectoryProjectionRepository repository =
            mock(LegacyDirectoryProjectionRepository.class);
        LegacyDirectoryProjectionService publishService = new LegacyDirectoryProjectionService(
            repository, new ObjectFileLogicalDirectoryPathResolver());
        LegacyDirectoryProjectionRepository.ProjectionLease lease =
            new LegacyDirectoryProjectionRepository.ProjectionLease(
                41L, 9L, 4L, 5001L, 5001L,
                "worker-a", Instant.parse("2026-08-03T12:05:00Z")
            );
        List<String> roots = List.of("/srv/project");
        String digest = LegacyDirectoryProjectionService.mappingRootsDigest(roots);
        LegacyDirectoryProjectionRepository.WorkspaceSnapshot snapshot =
            new LegacyDirectoryProjectionRepository.WorkspaceSnapshot(
                9L, "namespace", 1L, 4L, "RUNNING", 10L);
        when(repository.loadPublishWorkspaceSnapshot(lease)).thenReturn(snapshot);
        when(repository.listEnabledMappingRoots(9L)).thenReturn(roots);
        when(repository.guardPublishMappingRootsDigest(lease, digest, 7L)).thenReturn(
            LegacyDirectoryProjectionRepository.PublishGuardResult.MATCH);
        when(repository.loadCoverageValidationBatch(9L, 0L, 1000)).thenReturn(List.of(
            new LegacyDirectoryProjectionRepository.CoverageFile(
                100L, "/srv/project/B/model.ifc", "model.ifc", 11L, "A"
            )
        ));
        LegacyDirectoryProjectionRepository.Coverage coverage =
            new LegacyDirectoryProjectionRepository.Coverage(1L, 1L, 0L);
        when(repository.markStaleForBindingMismatch(
            lease, digest, coverage, 7L
        )).thenReturn(new LegacyDirectoryProjectionRepository.PublishResult(
            "STALE", 1L, 1L, 0L, 0));

        LegacyDirectoryProjectionRepository.PublishResult result =
            publishService.publishClaimedProjection(lease, 7L);

        assertThat(result.status()).isEqualTo("STALE");
        verify(repository).markStaleForBindingMismatch(lease, digest, coverage, 7L);
        verify(repository, never()).repairDigestsAndPublishReady(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyInt(),
            org.mockito.ArgumentMatchers.any());
    }

    @Test
    void mappingRootDriftStalesAndReleasesTheGenerationBeforeCoveragePublication() {
        LegacyDirectoryProjectionRepository repository =
            mock(LegacyDirectoryProjectionRepository.class);
        LegacyDirectoryProjectionService publishService = new LegacyDirectoryProjectionService(
            repository, new ObjectFileLogicalDirectoryPathResolver());
        LegacyDirectoryProjectionRepository.ProjectionLease lease =
            new LegacyDirectoryProjectionRepository.ProjectionLease(
                41L, 9L, 4L, 5001L, 5001L,
                "worker-a", Instant.parse("2026-08-03T12:05:00Z")
            );
        List<String> changedRoots = List.of("/srv/project-v2");
        String changedDigest = LegacyDirectoryProjectionService.mappingRootsDigest(changedRoots);
        when(repository.loadPublishWorkspaceSnapshot(lease)).thenReturn(
            new LegacyDirectoryProjectionRepository.WorkspaceSnapshot(
                9L, "namespace", 1L, 4L, "RUNNING", 10L));
        when(repository.listEnabledMappingRoots(9L)).thenReturn(changedRoots);
        when(repository.guardPublishMappingRootsDigest(lease, changedDigest, 7L)).thenReturn(
            LegacyDirectoryProjectionRepository.PublishGuardResult.STALE);

        LegacyDirectoryProjectionRepository.PublishResult result =
            publishService.publishClaimedProjection(lease, 7L);

        assertThat(result.status()).isEqualTo("STALE");
        verify(repository).guardPublishMappingRootsDigest(lease, changedDigest, 7L);
        verify(repository, never()).loadCoverageValidationBatch(
            org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.anyInt());
        verify(repository, never()).repairDigestsAndPublishReady(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyInt(),
            org.mockito.ArgumentMatchers.any());
    }
}
