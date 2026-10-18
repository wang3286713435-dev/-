package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.datasteward.asset.application.EventApplicationService;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository;
import java.util.Map;
import java.util.OptionalLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class BimLwV2FileSubmissionServiceTest {

    @Mock private BimLwV2ExistingModelAdoptionService adoption;
    @Mock private BimLwV2PublicationRepository jobs;
    @Mock private EventApplicationService events;
    @Mock private AuditLogApplicationService audit;

    private BimLwV2FileSubmissionService service;

    @BeforeEach
    void setUp() {
        BimLwV2SubmissionProperties properties = new BimLwV2SubmissionProperties();
        properties.setEnabled(true);
        properties.setWorkerBuildId("sha256:" + "a".repeat(64));
        properties.setConverterVersion("ifcopenshell-0.8.3");
        properties.setConfigDigest("b".repeat(64));
        service = new BimLwV2FileSubmissionService(adoption, jobs, events, audit, properties);
    }

    @Test
    void createsOneDeterministicV2JobFromTheAdoptedExactSource() {
        var adopted = new BimLwV2ExistingModelAdoptionService.AdoptedModel(
            505L, 903L, 18497L, 901L, 902L, 11458L,
            "c".repeat(64), 34_639_036L, "application/ifc", "IFC", "V1"
        );
        when(adoption.adopt(1L, 505L, 18497L)).thenReturn(adopted);
        when(jobs.createOrFindJob(org.mockito.ArgumentMatchers.any())).thenReturn(904L);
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
        verify(jobs).createOrFindJob(command.capture());
        assertThat(command.getValue().projectId()).isEqualTo(505L);
        assertThat(command.getValue().sourceRevisionObjectId()).isEqualTo(902L);
        assertThat(command.getValue().sourceObjectVersionId()).isEqualTo(11458L);
        assertThat(command.getValue().desiredWorkerBuildId()).isEqualTo("sha256:" + "a".repeat(64));
        assertThat(command.getValue().desiredConfigHash()).isEqualTo("b".repeat(64));
        assertThat(command.getValue().jobKey()).matches("[0-9a-f]{64}");
        verify(audit).record(
            505L, "visualization-adapter", "bim-lw-v2.file.submit", "BIM_LW_JOB", "904", 1L,
            Map.of("fileId", 18497L, "modelId", 903L, "revisionId", 901L, "format", "IFC")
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
        verify(jobs).createOrFindAdmittedJob(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.eq("user:1"),
            org.mockito.ArgumentMatchers.anyString()
        );
    }
}
