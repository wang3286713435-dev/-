package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.datasteward.model.ModelIntegrationRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.ControlledNasRepository;
import com.zhuoyu.delivery.datasteward.revision.FileRevisionApplicationService;
import com.zhuoyu.delivery.datasteward.revision.FileRevisionRepository;
import com.zhuoyu.delivery.datasteward.revision.RevisionObjectRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class BimLwV2ExistingModelAdoptionServiceTest {

    private static final long USER_ID = 1L;
    private static final long PROJECT_ID = 505L;
    private static final long FILE_ID = 18497L;
    private static final long OBJECT_VERSION_ID = 11458L;
    private static final String CHECKSUM = "77d1872ecc1d0000000000000000000000000000000000000000000000000000";

    @Mock private ProjectAccessApplicationService projects;
    @Mock private AuthorizationGateway authorization;
    @Mock private ControlledNasRepository files;
    @Mock private FileRevisionApplicationService revisions;
    @Mock private RevisionObjectRepository revisionObjects;
    @Mock private ModelIntegrationRepository models;

    private BimLwV2ExistingModelAdoptionService service;

    @Test
    void changedMacAdmissionBetweenSelectionAndAdoptionCannotAlterModelLedger() {
        var route = org.mockito.Mockito.mock(com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwMacManualRoute.class);
        service.setMacRoute(route);
        var expected = new BimLwV2FileSubmissionService.ExpectedSubmissionSource(
            PROJECT_ID, FILE_ID, 901, 902, OBJECT_VERSION_ID, CHECKSUM, 34_639_036);
        var chosen = new com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwMacManualRoute.Target(
            "sha256:" + "a".repeat(64), "mac-v1", "b".repeat(64), 71, 2);
        var changed = new com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwMacManualRoute.Target(
            chosen.workerBuildId(), chosen.converterVersion(), chosen.configDigest(), 71, 3);
        when(route.assignedTo(PROJECT_ID)).thenReturn(true);
        when(route.assess(USER_ID, expected.policySource(), true)).thenReturn(
            new com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwMacManualRoute.Assessment(
                com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED, changed));
        assertThatThrownBy(() -> service.adoptForMacPreview(USER_ID, expected, chosen)).isInstanceOfSatisfying(
            BusinessException.class, e -> assertThat(e.getCode()).isEqualTo("BIM_LW_QUEUE_PAUSED"));
        org.mockito.Mockito.verifyNoInteractions(files, models, revisions, revisionObjects);
    }

    @BeforeEach
    void setUp() {
        service = new BimLwV2ExistingModelAdoptionService(
            projects,
            authorization,
            files,
            revisions,
            revisionObjects,
            models,
            Clock.fixed(Instant.parse("2026-08-12T00:00:00Z"), ZoneOffset.UTC)
        );
    }

    @Test
    void adoptsOneObjectifiedIfcIntoTheCanonicalRevisionAndModelLedger() {
        ControlledNasRepository.FileRecord file = file(null, "CTXM-CD-ZJAZ-1#-MEP-11F.ifc", "MODEL", "MINIO");
        FileRevisionRepository.RevisionRecord revision = revision(901L);
        RevisionObjectRepository.BindingRecord binding = binding(902L, 901L);
        when(files.findFileForUpdate(PROJECT_ID, FILE_ID)).thenReturn(Optional.of(file));
        when(revisions.finalizeRevision(org.mockito.ArgumentMatchers.any())).thenReturn(revision);
        when(models.ensureProcessingUploadModel(PROJECT_ID, FILE_ID,
            "CTXM-CD-ZJAZ-1#-MEP-11F", "V1", USER_ID)).thenReturn(903L);
        when(models.publishCurrentReadyRevision(PROJECT_ID, 903L, USER_ID))
            .thenReturn(new ModelIntegrationRepository.PublicationResult(901L, false));
        when(revisionObjects.findCurrent(PROJECT_ID, FILE_ID, 901L)).thenReturn(Optional.of(binding));

        BimLwV2ExistingModelAdoptionService.AdoptedModel result = service.adopt(USER_ID, PROJECT_ID, FILE_ID);

        assertThat(result).isEqualTo(new BimLwV2ExistingModelAdoptionService.AdoptedModel(
            PROJECT_ID, 903L, FILE_ID, 901L, 902L, OBJECT_VERSION_ID,
            CHECKSUM, 34_639_036L, "application/ifc", "IFC", "V1"
        ));
        verify(authorization).requireAllowed(USER_ID, PROJECT_ID, "DATA_STEWARD_MODEL_MANAGE", "PROJECT");
        verify(revisions).finalizeRevision(org.mockito.ArgumentMatchers.argThat(command ->
            command.projectId().equals(PROJECT_ID)
                && command.fileId().equals(FILE_ID)
                && command.objectVersionId().equals(OBJECT_VERSION_ID)
                && command.sourceUploadSessionId().equals("OBJECTIFIED-MODEL:505:18497:11458")
                && command.initialStatus().equals("READY")
        ));
    }

    @Test
    void normalizesLegacyOctetStreamIfcToAClaimableSourceMimeType() {
        ControlledNasRepository.FileRecord file = new ControlledNasRepository.FileRecord(
            FILE_ID, "asset-18497", PROJECT_ID,
            "CTXM-CD-ZJAZ-1#-MEP-11F.ifc", "MODEL", "application/octet-stream",
            34_639_036L, "object://asset/asset-18497", "MINIO",
            "CTXM-CD-ZJAZ-1#-MEP-11F.ifc", 10L, CHECKSUM, null, null, "V1",
            "PROCESSED", OBJECT_VERSION_ID, 7001L, CHECKSUM, 34_639_036L,
            "MINIO", 901L
        );
        FileRevisionRepository.RevisionRecord revision = new FileRevisionRepository.RevisionRecord(
            901L, PROJECT_ID, FILE_ID, 1, "V1", null,
            "OBJECTIFIED:PROVEN-V1:18497:11458", "CTXM-CD-ZJAZ-1#-MEP-11F.ifc",
            "application/octet-stream", 34_639_036L, CHECKSUM, null, "READY",
            null, null, USER_ID, Instant.parse("2026-08-12T00:00:00Z"),
            Instant.parse("2026-08-12T00:00:00Z")
        );
        when(files.findFileForUpdate(PROJECT_ID, FILE_ID)).thenReturn(Optional.of(file));
        when(revisions.requireRevision(PROJECT_ID, FILE_ID, 901L)).thenReturn(revision);
        when(revisionObjects.findCurrent(PROJECT_ID, FILE_ID, 901L))
            .thenReturn(Optional.of(binding(902L, 901L)));
        when(models.ensureProcessingUploadModel(PROJECT_ID, FILE_ID,
            "CTXM-CD-ZJAZ-1#-MEP-11F", "V1", USER_ID)).thenReturn(903L);
        when(models.publishCurrentReadyRevision(PROJECT_ID, 903L, USER_ID))
            .thenReturn(new ModelIntegrationRepository.PublicationResult(901L, false));

        BimLwV2ExistingModelAdoptionService.AdoptedModel result =
            service.adopt(USER_ID, PROJECT_ID, FILE_ID);

        assertThat(result.sourceMimeType()).isEqualTo("application/ifc");
        assertThat(result.format()).isEqualTo("IFC");
    }

    @Test
    void preservesAnAlreadyClaimableXStepIfcMimeType() {
        ControlledNasRepository.FileRecord file = new ControlledNasRepository.FileRecord(
            FILE_ID, "asset-18497", PROJECT_ID,
            "CTXM-CD-ZJAZ-1#-MEP-11F.ifc", "MODEL", "application/x-step",
            34_639_036L, "object://asset/asset-18497", "MINIO",
            "CTXM-CD-ZJAZ-1#-MEP-11F.ifc", 10L, CHECKSUM, null, null, "V1",
            "PROCESSED", OBJECT_VERSION_ID, 7001L, CHECKSUM, 34_639_036L,
            "MINIO", 901L
        );
        FileRevisionRepository.RevisionRecord revision = new FileRevisionRepository.RevisionRecord(
            901L, PROJECT_ID, FILE_ID, 1, "V1", null,
            "OBJECTIFIED:PROVEN-V1:18497:11458", "CTXM-CD-ZJAZ-1#-MEP-11F.ifc",
            "application/x-step", 34_639_036L, CHECKSUM, null, "READY",
            null, null, USER_ID, Instant.parse("2026-08-12T00:00:00Z"),
            Instant.parse("2026-08-12T00:00:00Z")
        );
        when(files.findFileForUpdate(PROJECT_ID, FILE_ID)).thenReturn(Optional.of(file));
        when(revisions.requireRevision(PROJECT_ID, FILE_ID, 901L)).thenReturn(revision);
        when(revisionObjects.findCurrent(PROJECT_ID, FILE_ID, 901L))
            .thenReturn(Optional.of(binding(902L, 901L)));
        when(models.ensureProcessingUploadModel(PROJECT_ID, FILE_ID,
            "CTXM-CD-ZJAZ-1#-MEP-11F", "V1", USER_ID)).thenReturn(903L);
        when(models.publishCurrentReadyRevision(PROJECT_ID, 903L, USER_ID))
            .thenReturn(new ModelIntegrationRepository.PublicationResult(901L, false));

        BimLwV2ExistingModelAdoptionService.AdoptedModel result =
            service.adopt(USER_ID, PROJECT_ID, FILE_ID);

        assertThat(result.sourceMimeType()).isEqualTo("application/x-step");
        assertThat(result.format()).isEqualTo("IFC");
    }

    @Test
    void reusesAnExistingReadyRevisionButRejectsAStaleObjectBinding() {
        ControlledNasRepository.FileRecord file = file(901L, "model.ifc", "MODEL", "MINIO");
        when(files.findFileForUpdate(PROJECT_ID, FILE_ID)).thenReturn(Optional.of(file));
        when(revisions.requireRevision(PROJECT_ID, FILE_ID, 901L)).thenReturn(revision(901L));
        when(revisionObjects.findCurrent(PROJECT_ID, FILE_ID, 901L))
            .thenReturn(Optional.of(new RevisionObjectRepository.BindingRecord(
                902L, PROJECT_ID, FILE_ID, 901L, 11459L,
                "UPLOAD_SOURCE", true, Instant.parse("2026-08-11T00:00:00Z"), null
            )));

        assertThatThrownBy(() -> service.adopt(USER_ID, PROJECT_ID, FILE_ID))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("当前模型版本与对象化文件不一致");
    }

    @Test
    void rejectsAFileThatIsNotAnObjectifiedIfcOrRvtModel() {
        when(files.findFileForUpdate(PROJECT_ID, FILE_ID))
            .thenReturn(Optional.of(file(null, "report.pdf", "DOCUMENT", "MINIO")));

        assertThatThrownBy(() -> service.adopt(USER_ID, PROJECT_ID, FILE_ID))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("仅支持已对象化的 IFC 或 RVT 模型");
    }

    private static ControlledNasRepository.FileRecord file(
        Long currentRevisionId,
        String name,
        String kind,
        String objectProvider
    ) {
        return new ControlledNasRepository.FileRecord(
            FILE_ID, "asset-18497", PROJECT_ID, name, kind, "application/ifc",
            34_639_036L, "object://asset/asset-18497", "MINIO", name,
            10L, CHECKSUM, null, null, "V1", "PROCESSED",
            OBJECT_VERSION_ID, 7001L, CHECKSUM, 34_639_036L, objectProvider,
            currentRevisionId
        );
    }

    private static FileRevisionRepository.RevisionRecord revision(long revisionId) {
        return new FileRevisionRepository.RevisionRecord(
            revisionId, PROJECT_ID, FILE_ID, 1, "V1", null,
            "OBJECTIFIED-MODEL:505:18497:11458", "CTXM-CD-ZJAZ-1#-MEP-11F.ifc",
            "application/ifc", 34_639_036L, CHECKSUM, null, "READY",
            null, null, USER_ID, Instant.parse("2026-08-12T00:00:00Z"),
            Instant.parse("2026-08-12T00:00:00Z")
        );
    }

    private static RevisionObjectRepository.BindingRecord binding(long id, long revisionId) {
        return new RevisionObjectRepository.BindingRecord(
            id, PROJECT_ID, FILE_ID, revisionId, OBJECT_VERSION_ID,
            "UPLOAD_SOURCE", true, Instant.parse("2026-08-12T00:00:00Z"), null
        );
    }
}
