package com.zhuoyu.delivery.visualization.bimlw.viewer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ViewerArtifactCode;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.StandardMappingStatus;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ViewerAction;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.ReadinessLevel;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwPreviewShareStore;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwPreviewShareStore.FixedReadyTarget;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.beans.factory.annotation.Autowired;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class BimLwV2ViewerAccessServiceTest {

    private static final Instant NOW = Instant.parse("2026-08-13T12:00:00Z");
    private static final long USER = 7L;
    private static final long PROJECT = 505L;
    private static final long MODEL = 74L;
    private static final long FILE = 18497L;
    private static final long REVISION = 73341L;
    private static final long OBJECT_VERSION = 11458L;
    private static final long ARTIFACT_SET = 91L;
    private static final String DIGEST = "a".repeat(64);

    private final UserAccountRepository accounts = mock(UserAccountRepository.class);
    private final ProjectAccessApplicationService projects = mock(ProjectAccessApplicationService.class);
    private final AuthorizationGateway authorization = mock(AuthorizationGateway.class);
    private final BimLwV2ViewerStore store = mock(BimLwV2ViewerStore.class);
    private final BimLwPreviewShareStore previewStore = mock(BimLwPreviewShareStore.class);
    private final StorageService storage = mock(StorageService.class);
    private final BimLwV2ViewerTokens tokens = mock(BimLwV2ViewerTokens.class);
    private BimLwV2ViewerAccessService service;

    @Test
    void productionConstructorIsExplicitlySelectedForSpring() throws Exception {
        assertThat(BimLwV2ViewerAccessService.class.getConstructor(
            UserAccountRepository.class,
            ProjectAccessApplicationService.class,
            AuthorizationGateway.class,
            BimLwV2ViewerStore.class,
            BimLwPreviewShareStore.class,
            StorageService.class,
            BimLwV2ViewerTokens.class
        ).isAnnotationPresent(Autowired.class)).isTrue();
    }

    @BeforeEach
    void setUp() {
        service = new BimLwV2ViewerAccessService(
            accounts,
            projects,
            authorization,
            store,
            previewStore,
            storage,
            tokens,
            Clock.fixed(NOW, ZoneOffset.UTC)
        );
        when(accounts.findById(USER)).thenReturn(Optional.of(new UserAccount(
            USER,
            "employee",
            "{noop}unused",
            "Employee",
            "ACTIVE",
            UserAccountType.COMPANY,
            null,
            null,
            NOW,
            9L
        )));
        when(store.requireReady(PROJECT, MODEL, REVISION)).thenReturn(target(3L));
        when(store.peekReady(PROJECT, MODEL, REVISION)).thenReturn(target(3L));
        when(previewStore.requireFixedReady(
            PROJECT, MODEL, REVISION, ReadinessLevel.GEOMETRY_READY, false
        )).thenReturn(fixedTarget(ReadinessLevel.GEOMETRY_READY, 3L));
        when(previewStore.requireFixedReady(
            PROJECT, MODEL, REVISION, ReadinessLevel.INTERACTIVE_READY, false
        )).thenReturn(fixedTarget(ReadinessLevel.INTERACTIVE_READY, 3L));
        when(store.listArtifacts(ARTIFACT_SET)).thenReturn(artifacts());
        when(tokens.newLaunchCode()).thenReturn("bimlaunch_launch");
        when(tokens.newSessionHandle()).thenReturn("bimsession_session");
        when(tokens.digest(org.mockito.ArgumentMatchers.anyString()))
            .thenAnswer(invocation -> "d".repeat(64));
    }

    @Test
    void issueLaunchBindsTheExactCurrentReadyTarget() {
        var launch = service.issueLaunch(
            USER,
            PROJECT,
            MODEL,
            REVISION,
            BimLwV2ViewerSurface.DATAHUB
        );

        assertThat(launch.artifactSetDigest()).isEqualTo(DIGEST);
        assertThat(launch.expiresAt()).isEqualTo(NOW.plusSeconds(60));
        verify(store).createLaunch(org.mockito.ArgumentMatchers.argThat(row ->
            row.projectId() == PROJECT
                && row.modelId() == MODEL
                && row.revisionId() == REVISION
                && row.sourceObjectVersionId() == OBJECT_VERSION
                && row.artifactSetId() == ARTIFACT_SET
                && row.pointerEpoch() == 3L
                && row.accountAuthVersion() == 9L
        ));
    }

    @Test
    void mobileGeometryLaunchAcceptsOpaqueVersionAndExposesOnlyModelAction() {
        String modelHandle = "bmm_" + "1".repeat(64);
        String revisionHandle = "bmr_" + "2".repeat(64);
        when(previewStore.resolveModelId(PROJECT, modelHandle)).thenReturn(MODEL);
        when(previewStore.resolveRevisionId(PROJECT, MODEL, revisionHandle))
            .thenReturn(REVISION);
        when(previewStore.requireFixedReady(
            PROJECT, MODEL, REVISION, ReadinessLevel.GEOMETRY_READY, true
        )).thenReturn(fixedTarget(ReadinessLevel.GEOMETRY_READY, 3L));
        when(previewStore.requireFixedReady(
            PROJECT, MODEL, REVISION, ReadinessLevel.INTERACTIVE_READY, false
        )).thenThrow(new BusinessException(
            "BIM_LW_INTERACTIVE_NOT_READY", "not ready",
            org.springframework.http.HttpStatus.PRECONDITION_FAILED
        ));

        var launch = service.issueGeometryLaunch(
            USER, PROJECT, modelHandle, revisionHandle, BimLwV2ViewerSurface.MOBILE
        );

        assertThat(launch.allowedActions()).containsExactly(ViewerAction.VIEW_MODEL);
        verify(store).createLaunch(org.mockito.ArgumentMatchers.argThat(row ->
            row.surface() == BimLwV2ViewerSurface.MOBILE
                && row.artifactSetId() == ARTIFACT_SET
        ));
    }

    @Test
    void geometryOnlySessionRejectsComponentsUntilInteractiveArtifactsExist() {
        when(store.requireSession(
            "d".repeat(64), USER, PROJECT, BimLwV2ViewerSurface.MOBILE, NOW
        )).thenReturn(session(BimLwV2ViewerSurface.MOBILE, 3L));
        when(previewStore.requireFixedReady(
            PROJECT, MODEL, REVISION, ReadinessLevel.INTERACTIVE_READY, false
        )).thenThrow(new BusinessException(
            "BIM_LW_INTERACTIVE_NOT_READY", "not ready",
            org.springframework.http.HttpStatus.PRECONDITION_FAILED
        ));

        assertThatThrownBy(() -> service.components(
            USER, PROJECT, "bimsession_session", BimLwV2ViewerSurface.MOBILE,
            null, 50, null
        )).isInstanceOf(BusinessException.class)
            .extracting("code").isEqualTo("BIM_LW_VIEWER_COMPONENTS_NOT_READY");

        verify(store, never()).listComponents(
            org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.anyInt(),
            org.mockito.ArgumentMatchers.anyString()
        );
    }

    @Test
    void geometryOnlyLaunchExchangeKeepsTheSessionButWithholdsComponentActions() {
        when(store.consumeLaunch(
            "d".repeat(64), USER, PROJECT, BimLwV2ViewerSurface.MOBILE, NOW,
            "d".repeat(64), NOW.plusSeconds(900)
        )).thenReturn(session(BimLwV2ViewerSurface.MOBILE, 3L));
        when(previewStore.requireFixedReady(
            PROJECT, MODEL, REVISION, ReadinessLevel.INTERACTIVE_READY, false
        )).thenThrow(new BusinessException(
            "BIM_LW_INTERACTIVE_NOT_READY", "not ready",
            org.springframework.http.HttpStatus.PRECONDITION_FAILED
        ));

        var session = service.exchangeLaunch(
            USER, PROJECT, "bimlaunch_launch", BimLwV2ViewerSurface.MOBILE
        );

        assertThat(session.allowedActions()).containsExactly(ViewerAction.VIEW_MODEL);
    }

    @Test
    void exactSourceLaunchRejectsAReadyPointerForAnOlderObjectVersion() {
        assertThat(service.isReadyForSource(
            USER, PROJECT, MODEL, REVISION, OBJECT_VERSION + 1
        )).isFalse();

        assertThatThrownBy(() -> service.issueLaunchForSource(
            USER,
            PROJECT,
            MODEL,
            REVISION,
            OBJECT_VERSION + 1,
            BimLwV2ViewerSurface.COLLAB
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("BIM_LW_VIEWER_SOURCE_CHANGED");
    }

    @Test
    void exactSourceLaunchAcceptsOnlyTheCurrentReadyObjectVersion() {
        assertThat(service.isReadyForSource(
            USER, PROJECT, MODEL, REVISION, OBJECT_VERSION
        )).isTrue();

        var launch = service.issueLaunchForSource(
            USER,
            PROJECT,
            MODEL,
            REVISION,
            OBJECT_VERSION,
            BimLwV2ViewerSurface.COLLAB
        );

        assertThat(launch.artifactSetDigest()).isEqualTo(DIGEST);
    }

    @Test
    void readinessProbeUsesANonLockingSnapshotBeforeAnyQueueMutation() {
        when(store.peekReady(PROJECT, MODEL, REVISION)).thenReturn(target(3L));

        assertThat(service.isReadyForSource(
            USER, PROJECT, MODEL, REVISION, OBJECT_VERSION
        )).isTrue();

        verify(store).peekReady(PROJECT, MODEL, REVISION);
        verify(store, never()).requireReady(PROJECT, MODEL, REVISION);
    }

    @Test
    void readyModelPageRechecksPermissionAndReturnsOnlyPublishedExactScopes() {
        when(store.listReadyModels(PROJECT, 0L, 51))
            .thenReturn(List.of(
                new BimLwV2ViewerStore.ReadyModelRecord(
                    MODEL,
                    REVISION,
                    "C塔 IFC 模型",
                    "V1",
                    "C塔.ifc",
                    5_667L,
                    DIGEST,
                    NOW
                )
            ));
        when(store.countReadyModels(PROJECT)).thenReturn(1L);

        var page = service.readyModels(USER, PROJECT, 50, null);

        assertThat(page.projectId()).isEqualTo("505");
        assertThat(page.total()).isEqualTo(1L);
        assertThat(page.items()).singleElement().satisfies(item -> {
            assertThat(item.modelId()).isEqualTo("74");
            assertThat(item.revisionId()).isEqualTo("73341");
            assertThat(item.componentCount()).isEqualTo(5_667L);
        });
        verify(projects).requireAccessibleProject(USER, PROJECT);
        verify(authorization).requireAllowed(
            USER, PROJECT, "BIM:VIEW_LIGHTWEIGHT:PROJECT", "PROJECT"
        );
    }

    @Test
    void geometryOnlyCatalogAndPreviouslyIssuedSidecarHandlesAreFilteredOnBothSessionPaths() {
        String ticket = "bimsession_session";
        var surface = BimLwV2ViewerSurface.DATAHUB;
        when(tokens.digest(org.mockito.ArgumentMatchers.anyString())).thenAnswer(call -> {
            String input = call.getArgument(0);
            return input.equals(ticket) ? "d".repeat(64)
                : "%064x".formatted(Integer.toUnsignedLong(input.hashCode()));
        });
        when(store.requireSession("d".repeat(64), USER, PROJECT, surface, NOW)).thenReturn(session(3L));
        when(store.requireSessionByHandle("d".repeat(64), PROJECT, surface, NOW)).thenReturn(session(3L));
        var full = service.catalog(USER, PROJECT, ticket, surface);
        when(previewStore.requireFixedReady(PROJECT, MODEL, REVISION, ReadinessLevel.INTERACTIVE_READY, false))
            .thenThrow(new BusinessException("BIM_LW_INTERACTIVE_NOT_READY", "no projection", org.springframework.http.HttpStatus.CONFLICT));
        assertThat(service.catalog(USER, PROJECT, ticket, surface).artifacts())
            .extracting(item -> item.artifactCode()).containsExactly(ViewerArtifactCode.FRAGMENTS_MODEL);
        assertThat(service.catalogWithViewerSession(PROJECT, ticket, surface).artifacts())
            .extracting(item -> item.artifactCode()).containsExactly(ViewerArtifactCode.FRAGMENTS_MODEL);
        for (var item : full.artifacts()) {
            if (item.artifactCode() == ViewerArtifactCode.FRAGMENTS_MODEL) continue;
            assertThatThrownBy(() -> service.probeArtifact(USER, PROJECT, ticket, item.artifactHandle(), surface))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("BIM_LW_VIEWER_ARTIFACT_NOT_FOUND");
            assertThatThrownBy(() -> service.openArtifactWithViewerSession(PROJECT, ticket, item.artifactHandle(), surface, "bytes=0-0"))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("BIM_LW_VIEWER_ARTIFACT_NOT_FOUND");
        }
        org.mockito.Mockito.verifyNoInteractions(storage);
    }

    @Test
    void catalogFailsClosedWhenReadyPointerMovesAfterSessionCreation() {
        when(store.requireSession(
            "d".repeat(64), USER, PROJECT, BimLwV2ViewerSurface.DATAHUB, NOW
        )).thenReturn(session(3L));
        when(previewStore.requireFixedReady(
            PROJECT, MODEL, REVISION, ReadinessLevel.GEOMETRY_READY, false
        )).thenReturn(fixedTarget(ReadinessLevel.GEOMETRY_READY, 4L));

        assertThatThrownBy(() -> service.catalog(
            USER,
            PROJECT,
            "bimsession_session",
            BimLwV2ViewerSurface.DATAHUB
        ))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("BIM_LW_VIEWER_SOURCE_CHANGED");
    }

    @Test
    void exactNineItemCatalogDoesNotExposeStorageObjectIds() {
        when(store.requireSession(
            "d".repeat(64), USER, PROJECT, BimLwV2ViewerSurface.MOBILE, NOW
        )).thenReturn(session(BimLwV2ViewerSurface.MOBILE, 3L));

        var catalog = service.catalog(
            USER,
            PROJECT,
            "bimsession_session",
            BimLwV2ViewerSurface.MOBILE
        );

        assertThat(catalog.artifacts()).hasSize(9);
        assertThat(catalog.artifacts())
            .extracting(artifact -> artifact.artifactCode())
            .containsExactlyInAnyOrder(ViewerArtifactCode.values());
        assertThat(catalog.toString()).doesNotContain("storageObjectId", "bucket", "objectKey");
    }

    @Test
    void mobileWebViewUsesOnlyItsShortViewerSessionAndRechecksTheAccount() {
        when(store.requireSessionByHandle(
            "d".repeat(64), PROJECT, BimLwV2ViewerSurface.MOBILE, NOW
        )).thenReturn(session(BimLwV2ViewerSurface.MOBILE, 3L));

        var catalog = service.catalogWithViewerSession(
            PROJECT,
            "bimsession_session",
            BimLwV2ViewerSurface.MOBILE
        );

        assertThat(catalog.artifacts()).hasSize(9);
        verify(accounts).findById(USER);
        verify(projects).requireAccessibleProject(USER, PROJECT);
        verify(authorization).requireAllowed(
            USER, PROJECT, "BIM:VIEW_LIGHTWEIGHT:PROJECT", "PROJECT"
        );
    }

    @Test
    void dataHubViewerUsesOnlyItsShortViewerSessionAndRechecksTheAccount() {
        when(store.requireSessionByHandle(
            "d".repeat(64), PROJECT, BimLwV2ViewerSurface.DATAHUB, NOW
        )).thenReturn(session(BimLwV2ViewerSurface.DATAHUB, 3L));

        var catalog = service.catalogWithViewerSession(
            PROJECT,
            "bimsession_session",
            BimLwV2ViewerSurface.DATAHUB
        );

        assertThat(catalog.artifacts()).hasSize(9);
        verify(accounts).findById(USER);
        verify(projects).requireAccessibleProject(USER, PROJECT);
        verify(authorization).requireAllowed(
            USER, PROJECT, "BIM:VIEW_LIGHTWEIGHT:PROJECT", "PROJECT"
        );
    }

    @Test
    void artifactRangeIsPushedDownToTheStorageSdk() {
        when(store.requireSession(
            "d".repeat(64), USER, PROJECT, BimLwV2ViewerSurface.DATAHUB, NOW
        )).thenReturn(session(3L));
        var first = artifacts().getFirst();
        String handle = "bimart_" + "d".repeat(64);
        when(storage.openExactStoredObjectRange(
            first.storageObjectId(), first.contentType(), first.sizeBytes(),
            first.checksum(), 100L, 200L
        )).thenReturn(new StorageService.StoredRangeResource(
            new ByteArrayResource(new byte[200]),
            first.contentType(),
            first.sizeBytes(),
            100L,
            200L
        ));

        var opened = service.openArtifact(
            USER,
            PROJECT,
            "bimsession_session",
            handle,
            BimLwV2ViewerSurface.DATAHUB,
            "bytes=100-299"
        );

        assertThat(opened.partial()).isTrue();
        assertThat(opened.resource().offset()).isEqualTo(100L);
        verify(storage).openExactStoredObjectRange(
            first.storageObjectId(), first.contentType(), first.sizeBytes(),
            first.checksum(), 100L, 200L
        );
    }

    @Test
    void unsatisfiableRangeCarriesTheExactArtifactLength() {
        when(store.requireSession(
            "d".repeat(64), USER, PROJECT, BimLwV2ViewerSurface.DATAHUB, NOW
        )).thenReturn(session(3L));
        var first = artifacts().getFirst();

        assertThatThrownBy(() -> service.openArtifact(
            USER,
            PROJECT,
            "bimsession_session",
            "bimart_" + "d".repeat(64),
            BimLwV2ViewerSurface.DATAHUB,
            "bytes=" + first.sizeBytes() + "-"
        ))
            .isInstanceOf(BimLwV2ViewerRangeException.class)
            .extracting("totalLength")
            .isEqualTo(first.sizeBytes());
    }

    @Test
    void componentPageKeepsUnmappedIdentityNullAndUsesOpaqueCursor() {
        when(store.requireSession(
            "d".repeat(64), USER, PROJECT, BimLwV2ViewerSurface.COLLAB, NOW
        )).thenReturn(session(BimLwV2ViewerSurface.COLLAB, 3L));
        when(store.listComponents(ARTIFACT_SET, 0L, 100, "桥架"))
            .thenReturn(new BimLwV2ViewerStore.ComponentProjectionPage(
                "projection-v1",
                List.of(new BimLwV2ViewerStore.ComponentProjectionRow(
                    101L,
                    "101820",
                    "ifc-guid-101820",
                    "桥架 #101820",
                    "电气",
                    "桥架",
                    "F16",
                    "UNMAPPED",
                    null,
                    null
                )),
                true,
                5_667L
            ));
        when(tokens.newComponentCursor(
            org.mockito.ArgumentMatchers.eq(101L),
            org.mockito.ArgumentMatchers.eq(DIGEST),
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.anyString()
        )).thenReturn("bimcompcur_opaque");

        var page = service.components(
            USER,
            PROJECT,
            "bimsession_session",
            BimLwV2ViewerSurface.COLLAB,
            " 桥架 ",
            100,
            null
        );

        assertThat(page.total()).isEqualTo(5_667L);
        assertThat(page.nextCursor()).isEqualTo("bimcompcur_opaque");
        assertThat(page.items().getFirst().standardMappingStatus())
            .isEqualTo(StandardMappingStatus.UNMAPPED);
        assertThat(page.items().getFirst().componentUuid()).isNull();
        assertThat(page.items().getFirst().componentLocalCode()).isNull();
        assertThat(page.items().getFirst().componentLocalId()).isEqualTo("101820");
    }

    @Test
    void headProbeReadsOnlyOneByteFromTheExactStoredObject() {
        when(store.requireSession(
            "d".repeat(64), USER, PROJECT, BimLwV2ViewerSurface.MOBILE, NOW
        )).thenReturn(session(BimLwV2ViewerSurface.MOBILE, 3L));
        var first = artifacts().getFirst();
        when(storage.openExactStoredObjectRange(
            first.storageObjectId(), first.contentType(), first.sizeBytes(),
            first.checksum(), 0L, 1L
        )).thenReturn(new StorageService.StoredRangeResource(
            new ByteArrayResource(new byte[1]),
            first.contentType(),
            first.sizeBytes(),
            0L,
            1L
        ));

        var probe = service.probeArtifact(
            USER,
            PROJECT,
            "bimsession_session",
            "bimart_" + "d".repeat(64),
            BimLwV2ViewerSurface.MOBILE
        );

        assertThat(probe.totalLength()).isEqualTo(first.sizeBytes());
        verify(storage).openExactStoredObjectRange(
            first.storageObjectId(), first.contentType(), first.sizeBytes(),
            first.checksum(), 0L, 1L
        );
    }

    private static BimLwV2ViewerStore.ReadyTarget target(long epoch) {
        return new BimLwV2ViewerStore.ReadyTarget(
            PROJECT,
            MODEL,
            FILE,
            REVISION,
            OBJECT_VERSION,
            ARTIFACT_SET,
            DIGEST,
            epoch
        );
    }

    private static FixedReadyTarget fixedTarget(ReadinessLevel readiness, long epoch) {
        return new FixedReadyTarget(
            PROJECT, MODEL, FILE, REVISION, OBJECT_VERSION, ARTIFACT_SET, DIGEST,
            "C塔 IFC 模型", "V1", "IFC", readiness, NOW, epoch
        );
    }

    private static BimLwV2ViewerStore.SessionRecord session(long epoch) {
        return session(BimLwV2ViewerSurface.DATAHUB, epoch);
    }

    private static BimLwV2ViewerStore.SessionRecord session(
        BimLwV2ViewerSurface surface,
        long epoch
    ) {
        return new BimLwV2ViewerStore.SessionRecord(
            1L,
            USER,
            9L,
            surface,
            PROJECT,
            MODEL,
            FILE,
            REVISION,
            OBJECT_VERSION,
            ARTIFACT_SET,
            DIGEST,
            epoch,
            NOW.plusSeconds(900)
        );
    }

    private static List<BimLwV2ViewerStore.ArtifactRecord> artifacts() {
        return Arrays.stream(ViewerArtifactCode.values())
            .map(code -> new BimLwV2ViewerStore.ArtifactRecord(
                100L + code.ordinal(),
                "version-" + code.ordinal(),
                code,
                code == ViewerArtifactCode.MANIFEST
                    ? "application/json"
                    : "application/octet-stream",
                1024L + code.ordinal(),
                Integer.toHexString(code.ordinal() + 1).repeat(64).substring(0, 64)
            ))
            .toList();
    }
}
