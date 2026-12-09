package com.zhuoyu.delivery.shared.contract.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.lang.reflect.RecordComponent;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class BimLwDtoContractTest {

    @Test
    void viewerArtifactCatalogUsesOpaqueHandlesAndExactChecksums() {
        var artifact = new BimLwDtos.ViewerArtifact(
            "bimart_" + "a".repeat(64),
            BimLwDtos.ViewerArtifactCode.FRAGMENTS_MODEL,
            "application/octet-stream",
            1024L,
            "b".repeat(64),
            true
        );

        List<BimLwDtos.ViewerArtifact> artifacts = Arrays.stream(
            BimLwDtos.ViewerArtifactCode.values()
        ).map(code -> new BimLwDtos.ViewerArtifact(
            "bimart_" + Integer.toHexString(code.ordinal()).repeat(64).substring(0, 64),
            code,
            code == BimLwDtos.ViewerArtifactCode.MANIFEST
                ? "application/json"
                : "application/octet-stream",
            1024L + code.ordinal(),
            Integer.toHexString(code.ordinal() + 1).repeat(64).substring(0, 64),
            true
        )).toList();
        artifacts = new java.util.ArrayList<>(artifacts);
        artifacts.set(0, artifact);
        var catalog = new BimLwDtos.ViewerArtifactCatalog(
            "505",
            "74",
            "73341",
            "c".repeat(64),
            artifacts
        );

        assertThat(catalog.artifacts()).contains(artifact);
        assertThatThrownBy(() -> new BimLwDtos.ViewerArtifact(
            "storage-object-42",
            BimLwDtos.ViewerArtifactCode.MANIFEST,
            "application/json",
            100L,
            "d".repeat(64),
            true
        )).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void freezesSafeErrorCodesAndRejectsUnknownWireValues() {
        assertThat(BimLwErrorCode.values()).contains(
            BimLwErrorCode.PERMISSION_DENIED,
            BimLwErrorCode.REVISION_MISMATCH,
            BimLwErrorCode.ARTIFACT_NOT_READY,
            BimLwErrorCode.RANGE_NOT_SATISFIABLE,
            BimLwErrorCode.NOT_ADMITTED,
            BimLwErrorCode.OUTCOME_UNKNOWN
        );

        assertThat(BimLwErrorCode.fromWireValue("PERMISSION_DENIED"))
            .isEqualTo(BimLwErrorCode.PERMISSION_DENIED);
        assertThatIllegalArgumentException()
            .isThrownBy(() -> BimLwErrorCode.fromWireValue("NEW_UNREVIEWED_CODE"))
            .withMessageContaining("Unknown BIM-LW error code");
    }

    @Test
    void freezesOpaqueViewerLaunchAndSessionBindings() {
        assertThat(recordFields(BimLwDtos.ViewerLaunch.class))
            .containsExactlyInAnyOrder(
                "launchCode",
                "projectId",
                "modelId",
                "revisionId",
                "artifactSetDigest",
                "expiresAt",
                "allowedActions"
            );
        assertThat(recordFields(BimLwDtos.ViewerLaunchExchangeRequest.class))
            .containsExactly("launchCode");
        assertThat(recordFields(BimLwDtos.ViewerSession.class))
            .containsExactlyInAnyOrder(
                "sessionHandle",
                "projectId",
                "modelId",
                "revisionId",
                "artifactSetDigest",
                "expiresAt",
                "allowedActions"
            );

        Set<String> forbidden = Set.of(
            "bucket",
            "objectKey",
            "path",
            "storageUri",
            "workspaceToken"
        );
        assertThat(recordFields(BimLwDtos.ViewerLaunch.class))
            .doesNotContainAnyElementsOf(forbidden);
        assertThat(recordFields(BimLwDtos.ViewerSession.class))
            .doesNotContainAnyElementsOf(forbidden);

        BimLwDtos.ViewerLaunch launch = new BimLwDtos.ViewerLaunch(
            "bimlaunch_0123456789abcdef",
            "project_503",
            "model_18497",
            "revision_7",
            "a".repeat(64),
            Instant.parse("2026-07-26T08:01:00Z"),
            Set.of(BimLwDtos.ViewerAction.VIEW_MODEL)
        );
        assertThat(launch.allowedActions())
            .containsExactly(BimLwDtos.ViewerAction.VIEW_MODEL);
    }

    @Test
    void freezesFileModelPreviewIntentStatesActionsAndSafeBindings() {
        assertThat(BimLwDtos.ModelPreviewState.values()).containsExactly(
            BimLwDtos.ModelPreviewState.READY,
            BimLwDtos.ModelPreviewState.QUEUED,
            BimLwDtos.ModelPreviewState.RUNNING,
            BimLwDtos.ModelPreviewState.FAILED,
            BimLwDtos.ModelPreviewState.SOURCE_NOT_READY,
            BimLwDtos.ModelPreviewState.UNSUPPORTED,
            BimLwDtos.ModelPreviewState.QUEUE_PAUSED,
            BimLwDtos.ModelPreviewState.WORKER_UNAVAILABLE
        );
        assertThat(BimLwDtos.ModelPreviewAction.values()).containsExactly(
            BimLwDtos.ModelPreviewAction.VIEW_MODEL,
            BimLwDtos.ModelPreviewAction.SUBMIT_LIGHTWEIGHT,
            BimLwDtos.ModelPreviewAction.RETRY_LIGHTWEIGHT
        );
        assertThat(recordFields(BimLwDtos.FileModelPreviewResult.class))
            .containsExactlyInAnyOrder(
                "projectId",
                "fileId",
                "sourceRevisionId",
                "state",
                "allowedActions",
                "modelId",
                "revisionId",
                "jobId",
                "pollAfterMs",
                "phase",
                "progressBasisPoints",
                "completedUnits",
                "totalUnits",
                "loadedBytes",
                "totalBytes",
                "progressUpdatedAt",
                "progressStaleAfterMs",
                "failureCode",
                "failureSummary",
                "viewerLaunch"
            )
            .doesNotContain(
                "internalFileId",
                "objectVersionId",
                "revisionObjectId",
                "bucket",
                "objectKey",
                "storageUri",
                "path",
                "engineKey"
            );

        var queued = new BimLwDtos.FileModelPreviewResult(
            "505",
            "cfh_123e4567-e89b-12d3-a456-426614174000",
            "crh_" + "a".repeat(64),
            BimLwDtos.ModelPreviewState.QUEUED,
            Set.of(
                BimLwDtos.ModelPreviewAction.VIEW_MODEL,
                BimLwDtos.ModelPreviewAction.SUBMIT_LIGHTWEIGHT
            ),
            "bmm_" + "b".repeat(64),
            "bmr_" + "c".repeat(64),
            "bmj_" + "d".repeat(64),
            2_000,
            "QUEUED",
            null,
            null,
            null,
            null,
            null,
            Instant.parse("2026-08-20T10:15:30Z"),
            120_000,
            null,
            null,
            null
        );
        assertThat(queued.pollAfterMs()).isEqualTo(2_000);
        assertThat(queued.phase()).isEqualTo("QUEUED");
        assertThat(queued.progressBasisPoints()).isNull();

        assertThatThrownBy(() -> new BimLwDtos.FileModelPreviewResult(
            queued.projectId(),
            queued.fileId(),
            queued.sourceRevisionId(),
            BimLwDtos.ModelPreviewState.RUNNING,
            queued.allowedActions(),
            queued.modelId(),
            queued.revisionId(),
            queued.jobId(),
            queued.pollAfterMs(),
            "CONVERTING",
            10_001,
            null,
            null,
            null,
            null,
            queued.progressUpdatedAt(),
            queued.progressStaleAfterMs(),
            null,
            null,
            null
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("zero and 10000");

        var sourceNotReady = new BimLwDtos.FileModelPreviewResult(
            "505",
            queued.fileId(),
            null,
            BimLwDtos.ModelPreviewState.SOURCE_NOT_READY,
            Set.of(BimLwDtos.ModelPreviewAction.VIEW_MODEL),
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null
        );
        assertThat(sourceNotReady.sourceRevisionId()).isNull();

        assertThatThrownBy(() -> new BimLwDtos.FileModelPreviewResult(
            queued.projectId(),
            queued.fileId(),
            queued.sourceRevisionId(),
            BimLwDtos.ModelPreviewState.READY,
            Set.of(BimLwDtos.ModelPreviewAction.VIEW_MODEL),
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("READY requires");

        assertThatThrownBy(() -> new BimLwDtos.FileModelPreviewResult(
            queued.projectId(),
            queued.fileId(),
            queued.sourceRevisionId(),
            BimLwDtos.ModelPreviewState.RUNNING,
            queued.allowedActions(),
            queued.modelId(),
            queued.revisionId(),
            queued.jobId(),
            1_999,
            "CONVERTING",
            null,
            null,
            null,
            null,
            null,
            Instant.parse("2026-08-20T10:15:30Z"),
            120_000,
            null,
            null,
            null
        )).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void freezesProjectDashboardSummaryItemsAndOpaqueVersionIdentity() {
        assertThat(BimLwDtos.ProjectBimLwItemState.values()).containsExactly(
            BimLwDtos.ProjectBimLwItemState.READY,
            BimLwDtos.ProjectBimLwItemState.QUEUED,
            BimLwDtos.ProjectBimLwItemState.RUNNING,
            BimLwDtos.ProjectBimLwItemState.FAILED,
            BimLwDtos.ProjectBimLwItemState.NOT_LIGHTWEIGHTED,
            BimLwDtos.ProjectBimLwItemState.SOURCE_NOT_READY,
            BimLwDtos.ProjectBimLwItemState.UNSUPPORTED,
            BimLwDtos.ProjectBimLwItemState.QUEUE_PAUSED
        );
        assertThat(recordFields(BimLwDtos.ProjectBimLwSummary.class))
            .containsExactlyInAnyOrder(
                "ifcTotal", "rvtTotal", "ready", "queued", "running",
                "failed", "notLightweighted", "sourceNotReady"
            );
        assertThat(recordFields(BimLwDtos.ProjectBimLwItem.class))
            .containsExactlyInAnyOrder(
                "fileId", "fileName", "sourceFormat", "sourceRevisionId",
                "sourceChecksum", "sourceSizeBytes", "state", "modelId",
                "revisionId", "jobId", "phase", "progressBasisPoints",
                "completedUnits", "totalUnits", "loadedBytes", "totalBytes",
                "progressUpdatedAt", "progressStaleAfterMs", "failureCode",
                "failureSummary", "allowedActions", "queuePosition",
                "priorityClass", "requestOrigin", "firstQueuedAt",
                "queuedForSeconds"
            )
            .doesNotContain(
                "internalFileId", "objectVersionId", "revisionObjectId",
                "bucket", "objectKey", "storageUri", "path", "engineKey"
            );
        assertThat(recordFields(BimLwDtos.ProjectBimLwDashboard.class))
            .containsExactlyInAnyOrder(
                "projectId", "summary", "items", "nextCursor", "hasMore",
                "automation", "workers", "queue", "executionCapability"
            );

        var item = new BimLwDtos.ProjectBimLwItem(
            "lfh_123e4567-e89b-12d3-a456-426614174000",
            "model.ifc",
            BimLwDtos.ProjectBimLwSourceFormat.IFC,
            "lrh_" + "a".repeat(64),
            "b".repeat(64),
            1024L,
            BimLwDtos.ProjectBimLwItemState.NOT_LIGHTWEIGHTED,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            Set.of(BimLwDtos.ModelPreviewAction.SUBMIT_LIGHTWEIGHT)
        );
        var dashboard = new BimLwDtos.ProjectBimLwDashboard(
            "505",
            new BimLwDtos.ProjectBimLwSummary(1, 0, 0, 0, 0, 0, 1, 0),
            java.util.List.of(item),
            null,
            false
        );
        assertThat(dashboard.items()).containsExactly(item);
    }

    @Test
    void automationDashboardFreezesIndependentPoliciesWorkersAndQueuePriority() {
        assertThat(BimLwDtos.PriorityClass.values())
            .containsExactly(BimLwDtos.PriorityClass.MANUAL_HIGH,
                BimLwDtos.PriorityClass.AUTO_NORMAL,
                BimLwDtos.PriorityClass.LEGACY);
        assertThat(BimLwDtos.RequestOrigin.values())
            .containsExactly(BimLwDtos.RequestOrigin.MANUAL,
                BimLwDtos.RequestOrigin.AUTO,
                BimLwDtos.RequestOrigin.LEGACY);
        assertThat(recordFields(BimLwDtos.AutomationPolicyView.class))
            .containsExactlyInAnyOrder(
                "safetyEnabled", "globalEnabled", "projectEnabled",
                "effectiveEnabled", "globalRowVersion", "projectRowVersion",
                "modifiableScopes"
            );
        assertThat(recordFields(BimLwDtos.WorkerNodeView.class))
            .containsExactlyInAnyOrder(
                "nodeHandle", "displayName", "status", "sourceFormats",
                "lastHeartbeatAt", "maxConcurrency", "activeAttempts",
                "currentAttemptHandle"
            );
        assertThatThrownBy(() -> new BimLwDtos.AutomationPolicyView(
            true, true, false, true, 1L, 1L, Set.of()
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("effectiveEnabled");
        assertThatThrownBy(() -> new BimLwDtos.WorkerNodeView(
            "bimnode_" + "a".repeat(64), "Windows IFC",
            BimLwDtos.WorkerNodeStatus.OFFLINE, Set.of("IFC"),
            null, 1, 1, "bimattempt_" + "b".repeat(64)
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("OFFLINE");
    }

    @Test
    void rejectsReadyFilePreviewWhenViewerLaunchBindingDiffersFromOuterBinding() {
        String modelId = "bmm_" + "b".repeat(64);
        String revisionId = "bmr_" + "c".repeat(64);
        BimLwDtos.ViewerLaunch mismatchedLaunch = new BimLwDtos.ViewerLaunch(
            "bimlaunch_0123456789abcdef",
            "505",
            "74",
            "73341",
            "a".repeat(64),
            Instant.parse("2026-08-20T06:00:00Z"),
            Set.of(BimLwDtos.ViewerAction.VIEW_MODEL)
        );

        assertThatThrownBy(() -> new BimLwDtos.FileModelPreviewResult(
            "505",
            "cfh_123e4567-e89b-12d3-a456-426614174000",
            "crh_" + "a".repeat(64),
            BimLwDtos.ModelPreviewState.READY,
            Set.of(BimLwDtos.ModelPreviewAction.VIEW_MODEL),
            modelId,
            revisionId,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            mismatchedLaunch
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("viewerLaunch binding");
    }

    @Test
    void readyModelCatalogFreezesExactPublishedRevisionWithoutStorageLocation() {
        assertThat(recordFields(BimLwDtos.ReadyModelSummary.class))
            .containsExactlyInAnyOrder(
                "modelId",
                "revisionId",
                "modelName",
                "revisionLabel",
                "originalName",
                "componentCount",
                "artifactSetDigest",
                "readyAt"
            );
        assertThat(recordFields(BimLwDtos.ReadyModelPage.class))
            .containsExactlyInAnyOrder(
                "projectId",
                "items",
                "nextCursor",
                "hasMore",
                "total"
            );
        assertThat(recordFields(BimLwDtos.ReadyModelSummary.class))
            .doesNotContain(
                "fileId",
                "objectVersionId",
                "artifactSetId",
                "bucket",
                "objectKey",
                "storageUri"
            );

        var item = new BimLwDtos.ReadyModelSummary(
            "74",
            "73341",
            "C塔 IFC 模型",
            "V1",
            "C塔.ifc",
            5_667L,
            "a".repeat(64),
            Instant.parse("2026-08-13T12:00:00Z")
        );
        var page = new BimLwDtos.ReadyModelPage(
            "505",
            List.of(item),
            "bimreadycur_0123456789abcdef",
            true,
            2L
        );

        assertThat(page.items()).containsExactly(item);
        assertThat(page.nextCursor()).startsWith("bimreadycur_");
    }

    @Test
    void rangeDescriptorExposesOnlyLogicalBindingAndOpaqueArtifactHandle() {
        Set<String> fields = recordFields(BimLwDtos.ArtifactRangeDescriptor.class);

        assertThat(fields).containsExactlyInAnyOrder(
            "artifactHandle",
            "projectId",
            "modelId",
            "revisionId",
            "artifactSetDigest",
            "payloadSlot",
            "contentType",
            "sizeBytes",
            "rangeSupported"
        );
        assertThat(fields).doesNotContain(
            "bucket",
            "objectKey",
            "path",
            "contentPath",
            "storageUri",
            "versionId",
            "presignedUrl"
        );
    }

    @Test
    void componentPageUsesOpaqueCursorAndKeepsPlatformCodeNullable() {
        assertThat(recordFields(BimLwDtos.ComponentRow.class))
            .containsExactlyInAnyOrder(
                "componentUuid",
                "platformComponentLocator",
                "componentLocalId",
                "componentName",
                "componentCategory",
                "componentType",
                "floorName",
                "componentLocalCode",
                "sourceNativeId",
                "standardMappingStatus"
            );
        assertThat(recordFields(BimLwDtos.ComponentPage.class))
            .containsExactlyInAnyOrder(
                "projectId",
                "modelId",
                "revisionId",
                "filePlatformCode",
                "items",
                "nextCursor",
                "hasMore",
                "total"
            );

        BimLwDtos.ComponentRow row = new BimLwDtos.ComponentRow(
            null,
            null,
            "101820",
            "外墙",
            "墙",
            "基本墙",
            "F16",
            null,
            "2sRfY0b1P4yu2j6eYNGxS5",
            BimLwDtos.StandardMappingStatus.UNMAPPED
        );
        BimLwDtos.ComponentPage page = new BimLwDtos.ComponentPage(
            "project_503",
            "model_18497",
            "revision_7",
            null,
            List.of(row),
            "bimcompcur_0123456789abcdef",
            true,
            501L
        );

        assertThat(page.filePlatformCode()).isNull();
        assertThat(page.items().getFirst().componentUuid()).isNull();
        assertThat(page.items().getFirst().componentLocalCode()).isNull();
        assertThat(page.items().getFirst().platformComponentLocator()).isNull();
        assertThat(page.nextCursor()).startsWith("bimcompcur_");
    }

    @Test
    void rejectsPhysicalLocationsMasqueradingAsOpaqueViewerHandles() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimLwDtos.ViewerLaunch(
                "https://minio.invalid/bucket/object",
                "project_503",
                "model_18497",
                "revision_7",
                "a".repeat(64),
                Instant.parse("2026-07-26T08:01:00Z"),
                Set.of(BimLwDtos.ViewerAction.VIEW_MODEL)
            ))
            .withMessageContaining("launchCode")
            .withMessageContaining("opaque");

        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimLwDtos.ArtifactRangeDescriptor(
                "s3://company-bucket/private/model.frag",
                "project_503",
                "model_18497",
                "revision_7",
                "a".repeat(64),
                BimArtifactPayloadSlot.FRAGMENTS_MODEL,
                "application/octet-stream",
                1024L,
                true
            ))
            .withMessageContaining("artifactHandle")
            .withMessageContaining("opaque");
    }

    @Test
    void viewerBindingsRejectMissingIdentityDigestAndActions() {
        Instant expiresAt = Instant.parse("2026-07-26T08:01:00Z");

        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimLwDtos.ViewerLaunch(
                "bimlaunch_0123456789abcdef",
                " ",
                "model_18497",
                "revision_7",
                "a".repeat(64),
                expiresAt,
                Set.of(BimLwDtos.ViewerAction.VIEW_MODEL)
            ))
            .withMessageContaining("projectId");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimLwDtos.ViewerSession(
                "bimsession_0123456789abcdef",
                "project_503",
                "model_18497",
                "revision_7",
                "not-a-sha256",
                expiresAt,
                Set.of(BimLwDtos.ViewerAction.VIEW_MODEL)
            ))
            .withMessageContaining("artifactSetDigest");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimLwDtos.ViewerLaunch(
                "bimlaunch_0123456789abcdef",
                "project_503",
                "model_18497",
                "revision_7",
                "a".repeat(64),
                expiresAt,
                Set.of()
            ))
            .withMessageContaining("allowedActions");
    }

    @Test
    void rangeAndComponentDtosRejectUnboundOrMalformedContent() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimLwDtos.ArtifactRangeDescriptor(
                "bimart_" + "0".repeat(64),
                "project_503",
                "model_18497",
                "revision_7",
                "a".repeat(64),
                BimArtifactPayloadSlot.FRAGMENTS_MODEL,
                "application/json",
                1024L,
                true
            ))
            .withMessageContaining("contentType");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimLwDtos.ArtifactRangeDescriptor(
                "bimart_" + "0".repeat(64),
                "project_503",
                "model_18497",
                "revision_7",
                "a".repeat(64),
                BimArtifactPayloadSlot.FRAGMENTS_MODEL,
                BimArtifactPayloadSlot.FRAGMENTS_MODEL.defaultMimeType(),
                0L,
                true
            ))
            .withMessageContaining("sizeBytes");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimLwDtos.ComponentRow(
                " ",
                null,
                "101820",
                "外墙",
                "墙",
                null,
                null,
                "C000567",
                "2sRfY0b1P4yu2j6eYNGxS5",
                BimLwDtos.StandardMappingStatus.MAPPED
            ))
            .withMessageContaining("componentUuid");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimLwDtos.ComponentPage(
                " ",
                "model_18497",
                "revision_7",
                null,
                List.of(),
                null,
                false,
                0L
            ))
            .withMessageContaining("projectId");
    }

    @Test
    void platformComponentLocatorMustMatchTheDataHubFileCodeAndLocalCode() {
        BimLwDtos.ComponentRow mismatched = new BimLwDtos.ComponentRow(
            "component_94db86a6",
            "OTHER-IFC-001/C000567",
            "101820",
            "外墙",
            "墙",
            "基本墙",
            "F16",
            "C000567",
            "2sRfY0b1P4yu2j6eYNGxS5",
            BimLwDtos.StandardMappingStatus.MAPPED
        );

        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimLwDtos.ComponentPage(
                "project_503",
                "model_18497",
                "revision_7",
                "CT-IFC-001",
                List.of(mismatched),
                null,
                false,
                1L
            ))
            .withMessageContaining("platformComponentLocator");
    }

    @Test
    void rejectsEncodedStorageHintsAndNonCanonicalPlatformCodes() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimLwDtos.ViewerLaunch(
                "bimlaunch_s3%3A%2F%2Fbucket%2Fkey",
                "project_503",
                "model_18497",
                "revision_7",
                "a".repeat(64),
                Instant.parse("2026-07-26T08:01:00Z"),
                Set.of(BimLwDtos.ViewerAction.VIEW_MODEL)
            ))
            .withMessageContaining("opaque");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimLwDtos.ArtifactRangeDescriptor(
                "bimart_..",
                "project_503",
                "model_18497",
                "revision_7",
                "a".repeat(64),
                BimArtifactPayloadSlot.FRAGMENTS_MODEL,
                BimArtifactPayloadSlot.FRAGMENTS_MODEL.defaultMimeType(),
                1024L,
                true
            ))
            .withMessageContaining("artifactHandle");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimLwDtos.ComponentRow(
                "component_94db86a6",
                null,
                "101820",
                "外墙",
                "墙",
                null,
                null,
                "c/1",
                "2sRfY0b1P4yu2j6eYNGxS5",
                BimLwDtos.StandardMappingStatus.MAPPED
            ))
            .withMessageContaining("componentLocalCode");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimLwDtos.ComponentPage(
                "project_503",
                "model_18497",
                "revision_7",
                "ct-ifc-001",
                List.of(),
                null,
                false,
                0L
            ))
            .withMessageContaining("filePlatformCode");
    }

    @Test
    void componentCursorPresenceMustMatchHasMore() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimLwDtos.ComponentPage(
                "project_503",
                "model_18497",
                "revision_7",
                null,
                List.of(),
                "bimcompcur_s3%3A%2F%2Fbucket%2Fkey",
                true,
                1L
            ))
            .withMessageContaining("nextCursor");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimLwDtos.ComponentPage(
                "project_503",
                "model_18497",
                "revision_7",
                null,
                List.of(),
                "bimcompcur_0123456789abcdef",
                false,
                0L
            ))
            .withMessageContaining("nextCursor");
    }

    private static Set<String> recordFields(Class<?> recordType) {
        return Arrays.stream(recordType.getRecordComponents())
            .map(RecordComponent::getName)
            .collect(Collectors.toSet());
    }
}
