package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.datasteward.asset.application.EventApplicationService;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwMacManualRoute;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.bimlw.maintenance.BimLwV2IfcOnDemandNormalizationRepository;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.OptionalLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@ExtendWith(MockitoExtension.class)
class BimLwV2FileSubmissionServiceTest {

    @Mock private BimLwV2ExistingModelAdoptionService adoption;
    @Mock private BimLwV2PublicationRepository jobs;
    @Mock private EventApplicationService events;
    @Mock private AuditLogApplicationService audit;
    @Mock private BimLwV2IfcOnDemandNormalizationRepository normalizer;

    private BimLwV2FileSubmissionService service;

    @Test
    void c842ScopeAndAssignmentBlockDirectAndSuccessorCallsBeforeAdoption() {
        var route = org.mockito.Mockito.mock(BimLwMacManualRoute.class);
        service.setMacRoute(route);
        stubMacAdmissionTransaction();
        when(route.assignedTo(842L)).thenReturn(true);
        when(route.assess(org.mockito.ArgumentMatchers.eq(7L), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.eq(false)))
            .thenReturn(
                new BimLwMacManualRoute.Assessment(BimLwV2TemporaryPreviewPolicy.Decision.PAUSED, null),
                new BimLwMacManualRoute.Assessment(BimLwV2TemporaryPreviewPolicy.Decision.PAUSED, null),
                new BimLwMacManualRoute.Assessment(BimLwV2TemporaryPreviewPolicy.Decision.WORKER_UNAVAILABLE, null));
        var other = new BimLwV2FileSubmissionService.ExpectedSubmissionSource(
            842L, 145_123L, 125_107L, 113_736L, 112_821L, "c".repeat(64), 1024);
        var exact = new BimLwV2FileSubmissionService.ExpectedSubmissionSource(
            842L, 145_123L, 125_107L, 113_736L, 112_820L, "c".repeat(64), 1024);
        assertThatThrownBy(() -> service.submitExact(7L, other)).isInstanceOfSatisfying(BusinessException.class,
            e -> assertThat(e.getCode()).isEqualTo("BIM_LW_QUEUE_PAUSED"));
        assertThatThrownBy(() -> service.submitMacSuccessor(7L, other, 18L, () -> {}))
            .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo("BIM_LW_QUEUE_PAUSED"));
        assertThatThrownBy(() -> service.submitExact(7L, exact)).isInstanceOfSatisfying(BusinessException.class,
            e -> assertThat(e.getCode()).isEqualTo("BIM_LW_QUEUE_PAUSED"));
        verifyNoInteractions(adoption, events, normalizer);
        verify(jobs, org.mockito.Mockito.never()).createOrFindMacJob(org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyString());
        verify(jobs, org.mockito.Mockito.never()).createOrFindAdmittedJob(org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void selectedMacTargetUsesNormalAdmittedManualJobWithItsOwnExactSourceAndBuild() {
        var route = org.mockito.Mockito.mock(BimLwMacManualRoute.class);
        var windows = org.mockito.Mockito.mock(BimLwV2TemporaryPreviewPolicy.class);
        service.setMacRoute(route);
        service.setTemporaryPreview(windows);
        stubMacAdmissionTransaction();
        var target = new BimLwMacManualRoute.Target("sha256:" + "1".repeat(64), "mac-ifc-v1", "2".repeat(64), 80, 2);
        var expected = new BimLwV2FileSubmissionService.ExpectedSubmissionSource(
            900, 901, 902, 903, 904, "c".repeat(64), 1024);
        when(route.assignedTo(900)).thenReturn(true);
        when(route.assess(7, expected.policySource(), false))
            .thenReturn(new BimLwMacManualRoute.Assessment(BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED, target));
        when(adoption.adoptForMacPreview(7, expected, target)).thenReturn(new BimLwV2ExistingModelAdoptionService.AdoptedModel(
            900, 905, 901, 902, 903, 904, "c".repeat(64), 1024, "application/ifc", "IFC", "V1"));
        when(jobs.createOrFindMacJob(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.eq("user:7"), org.mockito.ArgumentMatchers.anyString())).thenReturn(OptionalLong.of(906));

        assertThat(service.submitExact(7L, expected).jobId()).isEqualTo(906);
        var cmd = ArgumentCaptor.forClass(BimLwV2PublicationRepository.CreateJobCommand.class);
        verify(jobs).createOrFindMacJob(cmd.capture(), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.eq("user:7"), org.mockito.ArgumentMatchers.anyString());
        assertThat(cmd.getValue().desiredWorkerBuildId()).isEqualTo(target.workerBuildId());
        assertThat(cmd.getValue().sourceObjectVersionId()).isEqualTo(expected.sourceObjectVersionId());
        assertThat(cmd.getValue().requestOrigin()).isEqualTo("MANUAL");
        assertThat(cmd.getValue().priorityClass()).isEqualTo("MANUAL_HIGH");
        verifyNoInteractions(windows);
    }

    @Test
    void macAdmissionDenialCannotFallBackToAnotherQueueOrAutomaticImport() {
        var route = org.mockito.Mockito.mock(BimLwMacManualRoute.class);
        service.setMacRoute(route);
        stubMacAdmissionTransaction();
        var expected = new BimLwV2FileSubmissionService.ExpectedSubmissionSource(
            900, 901, 902, 903, 904, "c".repeat(64), 1024);
        when(route.assignedTo(900)).thenReturn(true);
        when(route.assess(7, expected.policySource(), false))
            .thenReturn(new BimLwMacManualRoute.Assessment(BimLwV2TemporaryPreviewPolicy.Decision.FORBIDDEN, null));
        assertThatThrownBy(() -> service.submitExact(7L, expected)).isInstanceOfSatisfying(BusinessException.class,
            e -> assertThat(e.getCode()).isEqualTo("COLLABORATION_PERMISSION_DENIED"));
        assertThatThrownBy(() -> service.submitAutomaticExact(7L, expected)).isInstanceOfSatisfying(BusinessException.class,
            e -> assertThat(e.getCode()).isEqualTo("BIM_LW_QUEUE_PAUSED"));
        verifyNoInteractions(adoption, events);
        verify(jobs, org.mockito.Mockito.never()).createOrFindMacJob(org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyString());
        verify(jobs, org.mockito.Mockito.never()).createOrFindAdmittedJob(org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyString());
        verify(jobs, org.mockito.Mockito.never()).createOrFindJob(org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any());
    }

    private void stubMacAdmissionTransaction() {
        when(jobs.inMacAdmissionTransaction(org.mockito.ArgumentMatchers.any()))
            .thenAnswer(inv -> ((java.util.function.Supplier<?>) inv.getArgument(0)).get());
    }

    @Test
    void legacySubmissionCannotAdoptATemporarySourceOutsideItsExactAdmissionFlow() {
        var temporary = org.mockito.Mockito.mock(
            com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.class);
        when(temporary.isTemporaryProject(900L)).thenReturn(true);
        service.setTemporaryPreview(temporary);

        assertThatThrownBy(() -> service.submit(1L, 900L, 901L))
            .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);
        verifyNoInteractions(adoption, jobs, normalizer);
    }

    @Test
    void pinnedTemporaryPreviewUsesItsOwnTargetWithoutEnablingGlobalSubmission() {
        var temporary = org.mockito.Mockito.mock(
            com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.class);
        var source = new com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Source(
            900L, 901L, 902L, 903L, 904L, "c".repeat(64), 1024L);
        var scope = new com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewProperties.Scope(
            900L, "bimnode_" + "d".repeat(64), "sha256:" + "a".repeat(64), "ifc-temp-v1", "b".repeat(64),
            901L, 902L, 903L, 904L, "c".repeat(64), 1024L);
        when(temporary.isTemporaryProject(900L)).thenReturn(true);
        when(temporary.assess(1L, source, false)).thenReturn(
            com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED);
        when(temporary.intakeScope()).thenReturn(java.util.Optional.of(scope));
        when(adoption.adoptForTemporaryPreview(1L, source)).thenReturn(
            new BimLwV2ExistingModelAdoptionService.AdoptedModel(900L, 905L, 901L, 902L, 903L, 904L,
                "c".repeat(64), 1024L, "application/ifc", "IFC", "V1"));
        when(jobs.createOrFindAdmittedJob(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.eq("user:1"), org.mockito.ArgumentMatchers.anyString()))
            .thenReturn(OptionalLong.of(906L));
        var global = new BimLwV2SubmissionProperties();
        var service = new BimLwV2FileSubmissionService(adoption, jobs, events, audit, global, normalizer);
        service.setTemporaryPreview(temporary);

        var result = service.submitExact(1L, new BimLwV2FileSubmissionService.ExpectedSubmissionSource(
            900L, 901L, 902L, 903L, 904L, "c".repeat(64), 1024L));

        assertThat(result.jobId()).isEqualTo(906L);
        assertThat(global.isEnabled()).isFalse();
        verify(adoption).adoptForTemporaryPreview(1L, source);
        verify(adoption, org.mockito.Mockito.never()).adoptForPreview(1L, 900L, 901L);
    }

    @BeforeEach
    void setUp() {
        BimLwV2SubmissionProperties properties = new BimLwV2SubmissionProperties();
        properties.setEnabled(true);
        properties.setWorkerBuildId("sha256:" + "a".repeat(64));
        properties.setConverterVersion("ifcopenshell-0.8.3");
        properties.setConfigDigest("b".repeat(64));
        service = new BimLwV2FileSubmissionService(
            adoption, jobs, events, audit, properties, normalizer
        );
    }

    @Test
    void createsOneDeterministicV2JobFromTheAdoptedExactSource() {
        var adopted = new BimLwV2ExistingModelAdoptionService.AdoptedModel(
            505L, 903L, 18497L, 901L, 902L, 11458L,
            "c".repeat(64), 34_639_036L, "application/ifc", "IFC", "V1"
        );
        when(adoption.adopt(1L, 505L, 18497L)).thenReturn(adopted);
        when(jobs.createOrFindJob(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any()
        )).thenReturn(904L);
        when(events.record(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyString())).thenReturn(905L);

        BimLwV2FileSubmissionService.SubmissionResult result = service.submit(1L, 505L, 18497L);

        assertThat(result.jobId()).isEqualTo(904L);
        assertThat(result.status()).isEqualTo("PENDING");
        assertThat(result.format()).isEqualTo("IFC");
        ArgumentCaptor<BimLwV2PublicationRepository.CreateJobCommand> command =
            ArgumentCaptor.forClass(BimLwV2PublicationRepository.CreateJobCommand.class);
        verify(jobs).createOrFindJob(
            command.capture(),
            org.mockito.ArgumentMatchers.any()
        );
        assertThat(command.getValue().projectId()).isEqualTo(505L);
        assertThat(command.getValue().sourceRevisionObjectId()).isEqualTo(902L);
        assertThat(command.getValue().sourceObjectVersionId()).isEqualTo(11458L);
        assertThat(command.getValue().desiredWorkerBuildId()).isEqualTo("sha256:" + "a".repeat(64));
        assertThat(command.getValue().desiredConfigHash()).isEqualTo("b".repeat(64));
        assertThat(command.getValue().priorityClass()).isEqualTo("MANUAL_HIGH");
        assertThat(command.getValue().requestOrigin()).isEqualTo("MANUAL");
        assertThat(command.getValue().jobKey()).matches("[0-9a-f]{64}");
        verify(audit).record(
            505L, "visualization-adapter", "bim-lw-v2.file.submit", "BIM_LW_JOB", "904", 1L,
            Map.of(
                "fileId", 18497L,
                "modelId", 903L,
                "revisionId", 901L,
                "format", "IFC",
                "requestOrigin", "MANUAL"
            )
        );
    }

    @Test
    void previewSubmissionCreatesTheJobAndAdmissionAsOneRepositoryOperation() {
        var adopted = new BimLwV2ExistingModelAdoptionService.AdoptedModel(
            505L, 903L, 18497L, 901L, 902L, 11458L,
            "c".repeat(64), 34_639_036L, "application/ifc", "IFC", "V1"
        );
        var expected = new BimLwV2FileSubmissionService.ExpectedSubmissionSource(
            505L, 18497L, 901L, 902L, 11458L,
            "c".repeat(64), 34_639_036L
        );
        when(adoption.adoptForPreview(1L, 505L, 18497L)).thenReturn(adopted);
        when(jobs.createOrFindAdmittedJob(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.eq("user:1"),
            org.mockito.ArgumentMatchers.anyString()
        )).thenReturn(OptionalLong.of(904L));
        when(events.record(
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyString()
        )).thenReturn(905L);

        var result = service.submitExact(1L, expected);

        assertThat(result.jobId()).isEqualTo(904L);
        verifyNoInteractions(normalizer);
        ArgumentCaptor<Runnable> preparation = ArgumentCaptor.forClass(Runnable.class);
        verify(jobs).createOrFindAdmittedJob(
            org.mockito.ArgumentMatchers.any(),
            preparation.capture(),
            org.mockito.ArgumentMatchers.eq("user:1"),
            org.mockito.ArgumentMatchers.anyString()
        );
        preparation.getValue().run();
        verify(normalizer).normalize(
            new BimLwV2IfcOnDemandNormalizationRepository.Command(
                505L, 903L, 18497L, 901L, 902L, 11458L,
                "c".repeat(64), 34_639_036L
            )
        );
    }

    @Test
    void automaticSubmissionKeepsTheDiscoveredExactSourceFence() {
        var adopted = new BimLwV2ExistingModelAdoptionService.AdoptedModel(
            505L, 903L, 18497L, 901L, 902L, 11458L,
            "c".repeat(64), 34_639_036L,
            "application/ifc", "IFC", "V1"
        );
        var expected = new BimLwV2FileSubmissionService.ExpectedSubmissionSource(
            505L, 18497L, 901L, 902L, 11458L,
            "c".repeat(64), 34_639_036L
        );
        when(adoption.adoptForAutomation(7L, 505L, 18497L)).thenReturn(adopted);
        when(jobs.createOrFindAdmittedJob(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.eq("user:7"),
            org.mockito.ArgumentMatchers.anyString()
        )).thenReturn(OptionalLong.of(904L));

        var result = service.submitAutomaticExact(7L, expected);

        assertThat(result.jobId()).isEqualTo(904L);
        ArgumentCaptor<BimLwV2PublicationRepository.CreateJobCommand> command =
            ArgumentCaptor.forClass(BimLwV2PublicationRepository.CreateJobCommand.class);
        verify(jobs).createOrFindAdmittedJob(
            command.capture(), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.eq("user:7"),
            org.mockito.ArgumentMatchers.anyString()
        );
        assertThat(command.getValue().priorityClass()).isEqualTo("AUTO_NORMAL");
        assertThat(command.getValue().requestOrigin()).isEqualTo("AUTO");
    }

    @Test
    void automaticSubmissionRejectsRevisionDriftBeforeAnyJobWrite() {
        var drifted = new BimLwV2ExistingModelAdoptionService.AdoptedModel(
            505L, 903L, 18497L, 999L, 998L, 997L,
            "d".repeat(64), 99L,
            "application/ifc", "IFC", "V2"
        );
        var expected = new BimLwV2FileSubmissionService.ExpectedSubmissionSource(
            505L, 18497L, 901L, 902L, 11458L,
            "c".repeat(64), 34_639_036L
        );
        when(adoption.adoptForAutomation(7L, 505L, 18497L)).thenReturn(drifted);

        assertThatThrownBy(() -> service.submitAutomaticExact(7L, expected))
            .extracting("code")
            .isEqualTo("BIM_LW_SOURCE_CHANGED");

        verifyNoInteractions(jobs, normalizer, events, audit);
    }

    @Test
    void suspendsCallerTransactionsBeforeAdoptionAndJobCreation() throws Exception {
        for (Method method : new Method[] {
            BimLwV2FileSubmissionService.class.getMethod(
                "submit", Long.class, Long.class, Long.class
            ),
            BimLwV2FileSubmissionService.class.getMethod(
                "submitExact", Long.class,
                BimLwV2FileSubmissionService.ExpectedSubmissionSource.class
            ),
            BimLwV2FileSubmissionService.class.getMethod(
                "submitAutomaticExact", Long.class,
                BimLwV2FileSubmissionService.ExpectedSubmissionSource.class
            )
        }) {
            Transactional transactional = method.getAnnotation(Transactional.class);
            assertThat(transactional).isNotNull();
            assertThat(transactional.propagation()).isEqualTo(Propagation.NOT_SUPPORTED);
        }
    }
}
