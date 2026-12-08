package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileModelPreviewController;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileModelPreviewService;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.integration.collaboration.CollaborationFileModelPreviewGatewayAdapter;
import com.zhuoyu.delivery.integration.collaboration.DataHubBimLwV2FilePreviewSourceResolver;
import com.zhuoyu.delivery.integration.collaboration.DataHubBimLwV2FilePreviewSourceResolver.ResolvedSource;
import com.zhuoyu.delivery.integration.collaboration.DataHubBimLwV2FilePreviewSourceResolver.SourceKind;
import com.zhuoyu.delivery.integration.collaboration.UnifiedFileOpaqueCodec;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2ExplicitRetryPort;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2FilePreviewJobReader;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwMacManualRoute;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2FilePreviewJobReader.JobSnapshot;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2WorkerAvailabilityReader;
import com.zhuoyu.delivery.visualization.bimlw.viewer.BimLwV2ViewerAccessService;
import com.zhuoyu.delivery.visualization.bimlw.viewer.BimLwV2ViewerSurface;
import com.zhuoyu.delivery.visualization.bimlw.automation.BimLwV2PriorityRepository;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class BimLwV2FilePreviewApplicationServiceTest {

    private DataHubBimLwV2FilePreviewSourceResolver sources;
    private BimLwV2FilePreviewJobReader jobs;
    private BimLwV2FileSubmissionService submissions;
    private BimLwV2SubmissionProperties submissionProperties;
    private BimLwV2ViewerAccessService viewer;
    private BimLwV2ExplicitRetryPort retries;
    private BimLwV2WorkerAvailabilityReader workerAvailability;
    private AuditLogApplicationService audit;
    private BimLwV2FilePreviewApplicationService service;

    @Test
    void nonPilotProjectAllowsReadyAndRequiresExactRevisionForMacWrites() {
        var route = mock(BimLwMacManualRoute.class);
        service.setMacRoute(route);
        var other = new ResolvedSource(SourceKind.ELIGIBLE, 971L, fileHandle(), source().sourceRevisionId(),
            145_124L, 125_108L, 113_737L, 112_821L, 9_001L, "b".repeat(64), 1_024L, "application/ifc",
            74L, "bmm_" + "c".repeat(64), "bmr_" + "d".repeat(64), null, null);
        when(sources.resolve(971L, fileHandle())).thenReturn(other);
        when(route.assignedTo(971L)).thenReturn(true);
        when(route.assess(7L, other.expectedSubmissionSource().policySource(), false))
            .thenReturn(new BimLwMacManualRoute.Assessment(BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED,
                new BimLwMacManualRoute.Target("sha256:" + "e".repeat(64), "mac-ifc", "f".repeat(64), 8, 1)));
        when(jobs.find(other.exactSource())).thenReturn(Optional.empty());

        var status = service.status(7L, 971L, fileHandle(), allActions(), other.sourceRevisionId());
        assertThat(status.allowedActions()).contains(BimLwDtos.ModelPreviewAction.VIEW_MODEL, BimLwDtos.ModelPreviewAction.SUBMIT_LIGHTWEIGHT);
        assertThatThrownBy(() -> service.open(7L, 971L, fileHandle(), allActions(), null))
            .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);
        assertThatThrownBy(() -> service.prioritize(7L, 971L, fileHandle(), allActions(), "request", null))
            .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);
        verify(submissions, never()).submitExact(anyLong(), any());
        org.mockito.Mockito.verifyNoInteractions(retries);

        when(viewer.isReadyForSource(7L, 971L, 74L, 125_108L, 112_821L)).thenReturn(true);
        when(viewer.issueLaunchForSource(7L, 971L, 74L, 125_108L, 112_821L, BimLwV2ViewerSurface.COLLAB))
            .thenReturn(launch());
        var existing = service.open(7L, 971L, fileHandle(), allActions(), other.sourceRevisionId());
        assertThat(existing.state()).isEqualTo(BimLwDtos.ModelPreviewState.READY);
        assertThat(existing.viewerLaunch()).isNotNull();
        assertThat(existing.allowedActions()).containsExactly(BimLwDtos.ModelPreviewAction.VIEW_MODEL);
    }

    @Test
    void selectedMacFileQueuesOnceAndPollingReusesItEvenWithWindowsOff() {
        var route = mock(BimLwMacManualRoute.class);
        service.setMacRoute(route);
        var windows = mock(BimLwV2TemporaryPreviewPolicy.class);
        service.setTemporaryPreview(windows);
        when(route.assignedTo(505L)).thenReturn(true);
        var target = new BimLwMacManualRoute.Target("sha256:" + "e".repeat(64), "mac-ifc", "f".repeat(64), 8, 1);
        when(route.assess(7L, source().expectedSubmissionSource().policySource(), false))
            .thenReturn(new BimLwMacManualRoute.Assessment(BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED, target));
        when(route.ownsJob(505L, 1L)).thenReturn(true);
        when(jobs.find(source().exactSource())).thenReturn(Optional.empty()).thenReturn(Optional.empty())
            .thenReturn(Optional.of(pendingJob()));

        var before = service.status(7L, 505L, fileHandle(), allActions(), source().sourceRevisionId());
        assertThat(before.state()).isEqualTo(BimLwDtos.ModelPreviewState.SOURCE_NOT_READY);
        verify(submissions, never()).submitExact(anyLong(), any());
        var first = service.open(7L, 505L, fileHandle(), allActions(), source().sourceRevisionId());
        var repeated = service.open(7L, 505L, fileHandle(), allActions(), source().sourceRevisionId());
        var polled = service.status(7L, 505L, fileHandle(), allActions(), source().sourceRevisionId());
        assertThat(first.state()).isEqualTo(BimLwDtos.ModelPreviewState.QUEUED);
        assertThat(polled.jobId()).isNotNull().isEqualTo(first.jobId()).isEqualTo(repeated.jobId());
        verify(submissions).submitExact(7L, source().expectedSubmissionSource());
        org.mockito.Mockito.verifyNoInteractions(windows, workerAvailability);
    }

    @Test
    void assignedMacProjectDoesNotShowAnUnownedJobAsQueued() {
        var route = mock(BimLwMacManualRoute.class);
        service.setMacRoute(route);
        when(route.assignedTo(505L)).thenReturn(true);
        when(route.assess(7L, source().expectedSubmissionSource().policySource(), false))
            .thenReturn(new BimLwMacManualRoute.Assessment(BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED,
                new BimLwMacManualRoute.Target("sha256:" + "e".repeat(64), "mac-ifc", "f".repeat(64), 8, 1)));
        when(jobs.find(source().exactSource())).thenReturn(Optional.of(pendingJob()));
        var pending = service.status(7L, 505L, fileHandle(), allActions());
        assertThat(pending.state()).isEqualTo(BimLwDtos.ModelPreviewState.QUEUE_PAUSED);
        org.mockito.Mockito.verifyNoInteractions(submissions, workerAvailability);
    }

    @Test
    void historicalTextIfcRequiresExplicitPinnedSelectionAndStatusDoesNotReadOrSubmitIt() {
        var route = mock(BimLwMacManualRoute.class);
        var legacy = mock(MacLegacyIfcAdmission.class);
        service.setLegacyMac(legacy);
        service.setMacRoute(route);
        when(route.assignedTo(842L)).thenReturn(true);
        var selected = new ResolvedSource(SourceKind.ELIGIBLE, 842L, fileHandle(), source().sourceRevisionId(),
            145_123L, 125_107L, 113_736L, 112_820L, 9_001L, "b".repeat(64), 1_024L, "text/plain",
            null, null, null, null, null);
        when(sources.resolve(842L, fileHandle(), true)).thenReturn(selected);
        when(legacy.eligible(7L, selected.expectedSubmissionSource(), 9_001L)).thenReturn(true);
        var status = service.status(7L, 842L, fileHandle(), allActions(), selected.sourceRevisionId());
        assertThat(status.sourceRevisionId()).isEqualTo(selected.sourceRevisionId());
        assertThat(status.allowedActions()).contains(BimLwDtos.ModelPreviewAction.SUBMIT_LIGHTWEIGHT);
        assertThatThrownBy(() -> service.open(7L, 842L, fileHandle(), allActions(), "crh_" + "0".repeat(64)))
            .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("BIM_LW_SOURCE_CHANGED");
        verify(legacy, never()).submit(anyLong(), any(), anyLong());
        org.mockito.Mockito.verifyNoInteractions(submissions);
    }

    @Test
    void ordinaryMacProjectAdvertisesThePinnedSourceButNeverSubmitsFromStatus() {
        var route = mock(BimLwMacManualRoute.class);
        service.setMacRoute(route);
        var selected = new ResolvedSource(SourceKind.ELIGIBLE, 842L, fileHandle(), source().sourceRevisionId(),
            145_123L, 125_107L, 113_736L, 112_820L, 9_001L, "b".repeat(64), 1_024L, "application/ifc", 74L,
            "bmm_" + "c".repeat(64), "bmr_" + "d".repeat(64), null, null);
        when(sources.resolve(842L, fileHandle())).thenReturn(selected);
        when(route.assignedTo(842L)).thenReturn(true);
        when(route.assess(7L, selected.expectedSubmissionSource().policySource(), false))
            .thenReturn(new BimLwMacManualRoute.Assessment(BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED,
                new BimLwMacManualRoute.Target("sha256:" + "e".repeat(64), "mac-ifc", "f".repeat(64), 8, 1)),
                new BimLwMacManualRoute.Assessment(BimLwV2TemporaryPreviewPolicy.Decision.FORBIDDEN, null));
        when(jobs.find(selected.exactSource())).thenReturn(Optional.empty());

        var eligible = service.status(7L, 842L, fileHandle(), allActions(), selected.sourceRevisionId());
        assertThat(eligible.state()).isEqualTo(BimLwDtos.ModelPreviewState.SOURCE_NOT_READY);
        assertThat(eligible.sourceRevisionId()).isEqualTo(selected.sourceRevisionId());
        assertThat(eligible.allowedActions()).contains(
            BimLwDtos.ModelPreviewAction.VIEW_MODEL, BimLwDtos.ModelPreviewAction.SUBMIT_LIGHTWEIGHT);
        assertThatThrownBy(() -> service.status(7L, 842L, fileHandle(), allActions(), selected.sourceRevisionId()))
            .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("COLLABORATION_PERMISSION_DENIED");
        assertThatThrownBy(() -> service.open(7L, 842L, fileHandle(), allActions(), "crh_" + "0".repeat(64)))
            .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("BIM_LW_SOURCE_CHANGED");
        org.mockito.Mockito.verifyNoInteractions(submissions, workerAvailability);
    }

    @Test
    void aViewerCannotEnqueueAnUnprocessedMacFile() {
        var route = mock(BimLwMacManualRoute.class);
        service.setMacRoute(route);
        assertThatThrownBy(() -> service.open(7L, 505L, fileHandle(), Set.of(BimLwDtos.ModelPreviewAction.VIEW_MODEL)))
            .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo("COLLABORATION_PERMISSION_DENIED"));
        org.mockito.Mockito.verifyNoInteractions(submissions);
        verify(route, never()).assess(anyLong(), any(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={true,false})
    void filePreviewRetryProjectionMatchesTheServerPolicy(boolean isTemporary) {
        var temporary = mock(com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.class);
        when(temporary.isTemporaryProject(505L)).thenReturn(isTemporary);
        when(temporary.assess(org.mockito.ArgumentMatchers.eq(7L),any(),org.mockito.ArgumentMatchers.eq(false)))
            .thenReturn(com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED);
        service.setTemporaryPreview(temporary); readyIs(false);
        when(jobs.find(source().exactSource())).thenReturn(Optional.of(failedJob()));
        var opened = service.open(7L,505L,fileHandle(),allActions());
        var status = service.status(7L,505L,fileHandle(),allActions());
        assertThat(opened.state()).isEqualTo(BimLwDtos.ModelPreviewState.FAILED);
        assertThat(status.state()).isEqualTo(BimLwDtos.ModelPreviewState.FAILED);
        assertThat(opened.allowedActions().contains(BimLwDtos.ModelPreviewAction.RETRY_LIGHTWEIGHT)).isEqualTo(!isTemporary);
        assertThat(status.allowedActions().contains(BimLwDtos.ModelPreviewAction.RETRY_LIGHTWEIGHT)).isEqualTo(!isTemporary);
        if (isTemporary) {
            assertThat(opened.failureSummary()).contains("暂不支持重试");
            assertThat(status.failureSummary()).contains("暂不支持重试");
        }
        verifyNoRetryCall();
    }

    @Test
    void pausedTemporaryIntakeKeepsReadyAheadOfThePendingRuntimeJob() {
        var temporary = mock(com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.class);
        when(temporary.isTemporaryProject(505L)).thenReturn(true);
        service.setTemporaryPreview(temporary); readyIs(true);
        when(jobs.find(source().exactSource())).thenReturn(Optional.of(pendingJob()));
        when(viewer.issueLaunchForSource(7L,505L,74L,73341L,11458L,BimLwV2ViewerSurface.COLLAB)).thenReturn(launch());
        assertThat(service.open(7L,505L,fileHandle(),allActions()).state()).isEqualTo(BimLwDtos.ModelPreviewState.READY);
        assertThat(service.status(7L,505L,fileHandle(),allActions()).state()).isEqualTo(BimLwDtos.ModelPreviewState.READY);
        verify(temporary,never()).assess(anyLong(),any(),org.mockito.ArgumentMatchers.anyBoolean());
        verify(submissions,never()).submitExact(anyLong(),any());
        verifyNoRetryCall();
    }

    private void verifyNoRetryCall() { org.mockito.Mockito.verifyNoInteractions(retries); }

    @Test
    void macRetryProjectsOnlyAnEligibleOriginalJobAndRejectsAStaleJobHandle() {
        var route = mock(BimLwMacManualRoute.class);
        var mac = mock(BimLwMacExplicitRetry.class);
        service.setMacRoute(route);
        service.setMacRetries(mac);
        when(route.assignedTo(505L)).thenReturn(true);
        when(jobs.find(source().exactSource())).thenReturn(Optional.of(failedJob()));
        when(mac.canRetry(org.mockito.ArgumentMatchers.eq(7L), any())).thenReturn(true);
        var status = service.status(7L, 505L, fileHandle(), allActions(), source().sourceRevisionId());
        assertThat(status.allowedActions()).contains(BimLwDtos.ModelPreviewAction.RETRY_LIGHTWEIGHT);
        assertThatThrownBy(() -> service.retry(7L, 505L, fileHandle(), allActions(), source().sourceRevisionId(), "obsolete"))
            .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("BIM_LW_RETRY_NOT_AVAILABLE");
        assertThatThrownBy(() -> service.retry(7L, 505L, fileHandle(), Set.of(BimLwDtos.ModelPreviewAction.VIEW_MODEL),
            source().sourceRevisionId(), status.jobId())).isInstanceOf(BusinessException.class).extracting("code")
            .isEqualTo("COLLABORATION_PERMISSION_DENIED");
        verify(mac, never()).requeue(anyLong(), any(), any());
        org.mockito.Mockito.verifyNoInteractions(retries, submissions);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(longs = {1L, 2L})
    void macRetryReturnsTheAdmittedOriginalOrSuccessorForTheSameRevision(long admittedId) {
        var route = mock(BimLwMacManualRoute.class);
        var mac = mock(BimLwMacExplicitRetry.class);
        service.setMacRoute(route);
        service.setMacRetries(mac);
        when(route.assignedTo(505L)).thenReturn(true);
        when(route.assess(7L, source().expectedSubmissionSource().policySource(), false))
            .thenReturn(new BimLwMacManualRoute.Assessment(BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED,
                new BimLwMacManualRoute.Target("sha256:" + "e".repeat(64), "mac-ifc", "f".repeat(64), 8, 1)));
        when(route.ownsJob(505L, admittedId)).thenReturn(true);
        var pending = new JobSnapshot(admittedId, 74, 73341, "PENDING", null, null, false);
        when(jobs.find(source().exactSource())).thenReturn(Optional.of(failedJob()), Optional.of(failedJob()), Optional.of(pending));
        when(mac.canRetry(org.mockito.ArgumentMatchers.eq(7L), any())).thenReturn(true);
        when(mac.requeue(org.mockito.ArgumentMatchers.eq(7L), any(), any())).thenReturn(
            new BimLwMacExplicitRetry.Outcome(BimLwV2ExplicitRetryPort.ExplicitRetryResult.REQUEUED, admittedId));
        var before = service.status(7L, 505L, fileHandle(), allActions(), source().sourceRevisionId());
        var after = service.retry(7L, 505L, fileHandle(), allActions(), before.sourceRevisionId(), before.jobId());
        assertThat(after.state()).isEqualTo(BimLwDtos.ModelPreviewState.QUEUED);
        assertThat(after.sourceRevisionId()).isEqualTo(before.sourceRevisionId());
        assertThat(after.jobId()).isEqualTo(new UnifiedFileOpaqueCodec().modelJobHandle(505L, admittedId,
            source().internalFileId(), pending.revisionId()));
    }

    @Test
    void macRetryRequiresTheFileRevisionSelectedByTheEmployee() {
        var route = mock(BimLwMacManualRoute.class);
        service.setMacRoute(route);
        when(route.assignedTo(505L)).thenReturn(true);
        when(jobs.find(source().exactSource())).thenReturn(Optional.of(failedJob()));

        assertThatThrownBy(() -> service.retry(7L, 505L, fileHandle(), allActions()))
            .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("BIM_LW_SOURCE_CHANGED");
        verifyNoRetryCall();
    }

    @Test
    void temporaryExplicitRetryIsDisabledOnTheServerUntilItsOwnLifecycleIsReviewed() {
        var temporary = mock(com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.class);
        when(temporary.isTemporaryProject(505L)).thenReturn(true);
        when(temporary.assess(org.mockito.ArgumentMatchers.eq(7L), any(), org.mockito.ArgumentMatchers.eq(false)))
            .thenReturn(com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED);
        service.setTemporaryPreview(temporary);
        readyIs(false);
        when(jobs.find(source().exactSource())).thenReturn(Optional.of(failedJob()));
        assertThatThrownBy(() -> service.retry(7L, 505L, fileHandle(), allActions()))
            .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("BIM_LW_TEMPORARY_RETRY_DISABLED");
        org.mockito.Mockito.verifyNoInteractions(retries);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false, true})
    void unavailableTemporaryNodeDoesNotInventAnActiveTask(boolean hasJob) {
        var temporary = mock(com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.class);
        when(temporary.isTemporaryProject(505L)).thenReturn(true);
        when(temporary.assess(org.mockito.ArgumentMatchers.eq(7L), any(), org.mockito.ArgumentMatchers.eq(false)))
            .thenReturn(com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Decision.WORKER_UNAVAILABLE);
        service.setTemporaryPreview(temporary);
        readyIs(false);
        when(jobs.find(source().exactSource())).thenReturn(hasJob ? Optional.of(pendingJob()) : Optional.empty());

        var result = service.open(7L, 505L, fileHandle(), allActions());

        assertThat(result.state()).isEqualTo(hasJob ? BimLwDtos.ModelPreviewState.WORKER_UNAVAILABLE : BimLwDtos.ModelPreviewState.QUEUE_PAUSED);
        if (hasJob) { assertThat(result.jobId()).isNotNull(); assertThat(result.pollAfterMs()).isEqualTo(2000); }
        else { assertThat(result.jobId()).isNull(); assertThat(result.pollAfterMs()).isNull(); }
        verify(submissions, never()).submitExact(anyLong(), any());
        verify(workerAvailability, never()).hasHealthyIfcWorker();
    }

    @Test
    void temporaryOpenUsesIndependentPinnedAuthorityInsteadOfAnyHealthyWorker() {
        var temporary = mock(com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.class);
        when(temporary.isTemporaryProject(505L)).thenReturn(true);
        when(temporary.assess(org.mockito.ArgumentMatchers.eq(7L), any(), org.mockito.ArgumentMatchers.eq(false)))
            .thenReturn(com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED);
        when(temporary.intakeScope()).thenReturn(Optional.of(
            new com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewProperties.Scope(
                505L, "bimnode_" + "a".repeat(64), "sha256:" + "b".repeat(64), "temp-v1", "c".repeat(64),
                18497L, 73341L, 61964L, 11458L, "b".repeat(64), 1024L)));
        when(temporary.assessJob(1L, "bimnode_" + "a".repeat(64), true, false))
            .thenReturn(com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED);
        service.setTemporaryPreview(temporary);
        readyIs(false);
        when(jobs.find(source().exactSource())).thenReturn(Optional.empty()).thenReturn(Optional.of(pendingJob()));

        var result = service.open(7L, 505L, fileHandle(), allActions());

        assertThat(submissionProperties.isEnabled()).isFalse();
        assertThat(result.state()).isEqualTo(BimLwDtos.ModelPreviewState.QUEUED);
        verify(submissions).submitExact(7L, source().expectedSubmissionSource());
        verify(workerAvailability, never()).hasHealthyIfcWorker();
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        sources = mock(DataHubBimLwV2FilePreviewSourceResolver.class);
        jobs = mock(BimLwV2FilePreviewJobReader.class);
        submissions = mock(BimLwV2FileSubmissionService.class);
        submissionProperties = new BimLwV2SubmissionProperties();
        viewer = mock(BimLwV2ViewerAccessService.class);
        retries = mock(BimLwV2ExplicitRetryPort.class);
        workerAvailability = mock(BimLwV2WorkerAvailabilityReader.class);
        audit = mock(AuditLogApplicationService.class);
        ObjectProvider<BimLwV2ExplicitRetryPort> retryProvider = mock(ObjectProvider.class);
        when(retryProvider.getIfAvailable()).thenReturn(retries);
        service = new BimLwV2FilePreviewApplicationService(
            sources,
            jobs,
            submissions,
            submissionProperties,
            viewer,
            retryProvider,
            workerAvailability,
            new UnifiedFileOpaqueCodec(),
            audit
        );
        when(sources.resolve(505L, fileHandle())).thenReturn(source());
    }

    @Test
    void openReadyIssuesExactlyOneLaunchWithoutCreatingAJob() {
        when(viewer.isReadyForSource(7L, 505L, 74L, 73_341L, 11_458L))
            .thenReturn(true);
        when(viewer.issueLaunchForSource(
            7L, 505L, 74L, 73_341L, 11_458L, BimLwV2ViewerSurface.COLLAB
        )).thenReturn(launch());

        BimLwDtos.FileModelPreviewResult result = service.open(
            7L, 505L, fileHandle(), allActions(), source().sourceRevisionId()
        );

        assertThat(result.state()).isEqualTo(BimLwDtos.ModelPreviewState.READY);
        assertThat(result.viewerLaunch()).isNotNull();
        assertThat(result.viewerLaunch().projectId()).isEqualTo(result.projectId());
        assertThat(result.viewerLaunch().modelId()).isEqualTo(result.modelId());
        assertThat(result.viewerLaunch().revisionId()).isEqualTo(result.revisionId());
        assertThat(result.viewerLaunch().launchCode()).isEqualTo(launch().launchCode());
        verify(submissions, never()).submit(anyLong(), anyLong(), anyLong());
    }

    @Test
    void statusNeverIssuesViewerLaunch() {
        when(viewer.isReadyForSource(7L, 505L, 74L, 73_341L, 11_458L))
            .thenReturn(true);

        BimLwDtos.FileModelPreviewResult result = service.status(
            7L, 505L, fileHandle(), allActions()
        );

        assertThat(result.state()).isEqualTo(BimLwDtos.ModelPreviewState.READY);
        assertThat(result.viewerLaunch()).isNull();
        verify(viewer, never()).issueLaunchForSource(
            anyLong(), anyLong(), anyLong(), anyLong(), anyLong(), any()
        );
    }

    @Test
    void disabledSubmissionReturnsQueuePausedWithoutWriting() {
        readyIs(false);
        when(jobs.find(source().exactSource())).thenReturn(Optional.empty());

        BimLwDtos.FileModelPreviewResult result = service.open(
            7L, 505L, fileHandle(), allActions()
        );

        assertThat(result.state())
            .isEqualTo(BimLwDtos.ModelPreviewState.QUEUE_PAUSED);
        verify(submissions, never()).submitExact(anyLong(), any());
    }

    @Test
    void firstOpenCreatesOneExactJobAndReturnsQueued() {
        enableSubmission();
        readyIs(false);
        when(jobs.find(source().exactSource()))
            .thenReturn(Optional.empty())
            .thenReturn(Optional.of(pendingJob()));
        when(submissions.submitExact(7L, source().expectedSubmissionSource()))
            .thenReturn(new BimLwV2FileSubmissionService.SubmissionResult(
                1L, 505L, 74L, 18_497L, 73_341L, 11_458L,
                "IFC", "V1", "PENDING"
            ));
        when(workerAvailability.hasHealthyIfcWorker()).thenReturn(true);

        BimLwDtos.FileModelPreviewResult result = service.open(
            7L, 505L, fileHandle(), allActions()
        );

        assertThat(result.state()).isEqualTo(BimLwDtos.ModelPreviewState.QUEUED);
        assertThat(result.pollAfterMs()).isEqualTo(2_000);
        assertThat(result.phase()).isNull();
        assertThat(result.progressUpdatedAt()).isNull();
        assertThat(result.progressBasisPoints()).isNull();
        assertThat(result.totalUnits()).isNull();
        assertThat(result.progressStaleAfterMs()).isNull();
        verify(submissions).submitExact(7L, source().expectedSubmissionSource());
    }

    @Test
    @SuppressWarnings("unchecked")
    void explicitPriorityRequestPromotesOnePendingAutomaticJobInPlace() {
        BimLwV2PriorityRepository priorities = mock(BimLwV2PriorityRepository.class);
        ObjectProvider<BimLwV2ExplicitRetryPort> retryProvider = mock(ObjectProvider.class);
        when(retryProvider.getIfAvailable()).thenReturn(retries);
        var prioritizedService = new BimLwV2FilePreviewApplicationService(
            sources, jobs, submissions, submissionProperties, viewer,
            retryProvider, workerAvailability, new UnifiedFileOpaqueCodec(),
            audit, priorities
        );
        readyIs(false);
        when(jobs.find(source().exactSource()))
            .thenReturn(Optional.of(pendingJob()))
            .thenReturn(Optional.of(pendingJob()));
        when(priorities.promotePending(
            1L, 7L, "priority-key", "Explicit BIM-LW preview priority request"
        )).thenReturn(new BimLwV2PriorityRepository.PromotionResult(
            true, "MANUAL_HIGH", "PENDING"
        ));
        when(workerAvailability.hasHealthyIfcWorker()).thenReturn(true);

        BimLwDtos.PriorityUpdateResult result = prioritizedService.prioritize(
            7L, 505L, fileHandle(), allActions(), "priority-key"
        );

        assertThat(result.promoted()).isTrue();
        assertThat(result.priorityClass()).isEqualTo(BimLwDtos.PriorityClass.MANUAL_HIGH);
        assertThat(result.preview().jobId()).isNotNull();
        verify(priorities).promotePending(
            1L, 7L, "priority-key", "Explicit BIM-LW preview priority request"
        );
        verify(submissions, never()).submitExact(anyLong(), any());
    }

    @Test
    void pendingJobWithoutARecentWorkerHeartbeatReturnsWorkerUnavailable() {
        readyIs(false);
        when(jobs.find(source().exactSource())).thenReturn(Optional.of(pendingJob()));
        when(workerAvailability.hasHealthyIfcWorker()).thenReturn(false);

        BimLwDtos.FileModelPreviewResult result = service.open(
            7L, 505L, fileHandle(), allActions()
        );

        assertThat(result.state())
            .isEqualTo(BimLwDtos.ModelPreviewState.WORKER_UNAVAILABLE);
        assertThat(result.phase()).isNull();
        assertThat(result.progressUpdatedAt()).isNull();
        assertThat(result.pollAfterMs()).isEqualTo(2_000);
        assertThat(result.jobId()).isNotNull();
    }

    @Test
    void approvedFeatureFlagWithoutProjectAdmissionReturnsQueuePaused() {
        enableSubmission();
        readyIs(false);
        when(jobs.find(source().exactSource())).thenReturn(Optional.empty());
        when(submissions.submitExact(7L, source().expectedSubmissionSource()))
            .thenThrow(new BusinessException(
                "BIM_LW_QUEUE_PAUSED",
                "当前项目的轻量化队列尚未开放",
                org.springframework.http.HttpStatus.CONFLICT
            ));

        BimLwDtos.FileModelPreviewResult result = service.open(
            7L, 505L, fileHandle(), allActions()
        );

        assertThat(result.state()).isEqualTo(BimLwDtos.ModelPreviewState.QUEUE_PAUSED);
        assertThat(result.jobId()).isNull();
    }

    @Test
    void failedOpenNeverRetriesImplicitly() {
        readyIs(false);
        when(jobs.find(source().exactSource())).thenReturn(Optional.of(failedJob()));

        BimLwDtos.FileModelPreviewResult result = service.open(
            7L, 505L, fileHandle(), allActions()
        );

        assertThat(result.state()).isEqualTo(BimLwDtos.ModelPreviewState.FAILED);
        verify(retries, never()).requeue(any());
        verify(submissions, never()).submitExact(anyLong(), any());
    }

    @Test
    void explicitRetryUsesExistingAdmissionPortAndNeverCreatesANewJob() {
        readyIs(false);
        when(jobs.find(source().exactSource()))
            .thenReturn(Optional.of(failedJob()))
            .thenReturn(Optional.of(pendingJob()));
        when(retries.requeue(any())).thenReturn(
            BimLwV2ExplicitRetryPort.ExplicitRetryResult.REQUEUED
        );
        when(workerAvailability.hasHealthyIfcWorker()).thenReturn(true);

        BimLwDtos.FileModelPreviewResult result = service.retry(
            7L, 505L, fileHandle(), allActions()
        );

        assertThat(result.state()).isEqualTo(BimLwDtos.ModelPreviewState.QUEUED);
        verify(retries).requeue(any());
        verify(submissions, never()).submitExact(anyLong(), any());
    }

    @Test
    void rejectsSubmissionWhenCurrentVersionDriftsBeforeCommit() {
        enableSubmission();
        readyIs(false);
        when(jobs.find(source().exactSource())).thenReturn(Optional.empty());
        when(submissions.submitExact(7L, source().expectedSubmissionSource()))
            .thenThrow(new BusinessException(
                "BIM_LW_SOURCE_CHANGED",
                "当前模型版本已变化，请刷新后重试",
                org.springframework.http.HttpStatus.CONFLICT
            ));

        assertThatThrownBy(() -> service.open(
            7L, 505L, fileHandle(), allActions()
        )).isInstanceOf(BusinessException.class)
            .hasMessageContaining("版本已变化");
    }

    @Test
    void aReplacementFileCannotSupplyTheJobShownAfterSubmission() {
        enableSubmission();
        var original = source();
        var replacement = new ResolvedSource(
            SourceKind.ELIGIBLE, original.projectId(), original.fileId(),
            "crh_" + "e".repeat(64), original.internalFileId(), 73_342L,
            61_965L, 11_459L, 9_002L, "f".repeat(64), 2_048L,
            "application/ifc", 75L, "bmm_replacement", "bmr_replacement", null, null
        );
        when(sources.resolve(505L, fileHandle())).thenReturn(original, replacement);
        when(jobs.find(original.exactSource())).thenReturn(Optional.empty());
        when(jobs.find(replacement.exactSource())).thenReturn(Optional.of(pendingJob()));

        assertThatThrownBy(() -> service.open(7L, 505L, fileHandle(), allActions()))
            .isInstanceOf(BusinessException.class)
            .extracting("code").isEqualTo("BIM_LW_SOURCE_CHANGED");
        verify(submissions).submitExact(7L, original.expectedSubmissionSource());
        verify(jobs, never()).find(replacement.exactSource());
    }

    @Test
    void aStaleFileSelectionCannotOpenQueueRetryOrPrioritizeTheReplacement() throws Exception {
        var workspaces = mock(WorkspaceAccessService.class);
        var actor = mock(WorkspaceAccessContext.class);
        var viewPermission = new ProjectPermission("BIM", "VIEW", DataScope.PROJECT);
        when(workspaces.requireAccess(505L, "workspace", viewPermission)).thenReturn(actor);
        when(actor.userId()).thenReturn(7L);
        var gateway = new CollaborationFileModelPreviewGatewayAdapter(service, null, null,
            mock(AuthorizationGateway.class));
        var mvc = MockMvcBuilders.standaloneSetup(new CollaborationFileModelPreviewController(
            new CollaborationFileModelPreviewService(workspaces, gateway, null)))
            .setControllerAdvice(new GlobalExceptionHandler()).build();
        String path = "/api/collaboration/projects/505/files-v2/files/" + fileHandle();
        var requests = java.util.List.of(
            get(path + "/model-preview-status"), post(path + ":open-model-preview"),
            post(path + ":retry-model-preview"),
            post(path + ":prioritize-model-preview").header("Idempotency-Key", "selected-version")
        );
        for (var request : requests) {
            mvc.perform(request.header(CollaborationController.SESSION_HEADER, "workspace")
                    .param("expectedSourceRevisionId", "crh_" + "e".repeat(64)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BIM_LW_SOURCE_CHANGED"));
        }
        verify(workspaces, org.mockito.Mockito.times(requests.size()))
            .requireAccess(505L, "workspace", viewPermission);
        org.mockito.Mockito.verifyNoInteractions(jobs, submissions, retries, viewer);
    }

    @Test
    void returnsThePersistedDetailedProgressWithoutStatusInference() {
        readyIs(false);
        when(jobs.find(source().exactSource())).thenReturn(Optional.of(
            new JobSnapshot(
                1L, 74L, 73_341L, "RUNNING", null, null, false,
                "FRAGMENTS", 4_250, 425L, 1_000L,
                8_192L, 16_384L,
                Instant.parse("2026-08-20T10:15:30Z")
            )
        ));

        BimLwDtos.FileModelPreviewResult result = service.status(
            7L, 505L, fileHandle(), allActions()
        );

        assertThat(result.phase()).isEqualTo("FRAGMENTS");
        assertThat(result.progressBasisPoints()).isEqualTo(4_250);
        assertThat(result.completedUnits()).isEqualTo(425L);
        assertThat(result.loadedBytes()).isEqualTo(8_192L);
        assertThat(result.progressUpdatedAt())
            .isEqualTo(Instant.parse("2026-08-20T10:15:30Z"));
    }

    private void enableSubmission() {
        submissionProperties.setEnabled(true);
        submissionProperties.setWorkerBuildId("sha256:" + "1".repeat(64));
        submissionProperties.setConverterVersion("ifc-converter-1");
        submissionProperties.setConfigDigest("2".repeat(64));
    }

    private void readyIs(boolean ready) {
        when(viewer.isReadyForSource(7L, 505L, 74L, 73_341L, 11_458L))
            .thenReturn(ready);
    }

    private static ResolvedSource source() {
        return new ResolvedSource(
            SourceKind.ELIGIBLE,
            505L,
            fileHandle(),
            "crh_" + "a".repeat(64),
            18_497L,
            73_341L,
            61_964L,
            11_458L,
            9_001L,
            "b".repeat(64),
            1_024L,
            "application/ifc",
            74L,
            "bmm_" + "c".repeat(64),
            "bmr_" + "d".repeat(64),
            null,
            null
        );
    }

    private static JobSnapshot pendingJob() {
        return new JobSnapshot(
            1L,
            74L,
            73_341L,
            "PENDING",
            null,
            null,
            false
        );
    }

    private static JobSnapshot failedJob() {
        return new JobSnapshot(
            1L,
            74L,
            73_341L,
            "RETRYABLE_FAILED",
            "IFC_PARSE_FAILED",
            "provider detail that must not escape",
            true
        );
    }

    private static BimLwDtos.ViewerLaunch launch() {
        return new BimLwDtos.ViewerLaunch(
            "bimlaunch_0123456789abcdef",
            "505",
            "74",
            "73341",
            "e".repeat(64),
            Instant.parse("2026-08-19T10:00:00Z"),
            Set.of(BimLwDtos.ViewerAction.VIEW_MODEL)
        );
    }

    private static Set<BimLwDtos.ModelPreviewAction> allActions() {
        return Set.of(BimLwDtos.ModelPreviewAction.values());
    }

    private static String fileHandle() {
        return "cfh_123e4567-e89b-12d3-a456-426614174000";
    }
}
