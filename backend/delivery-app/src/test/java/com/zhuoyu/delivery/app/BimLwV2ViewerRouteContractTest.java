package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class BimLwV2ViewerRouteContractTest {

    @Test
    void allThreeSurfacesExposeTheSameLaunchSessionCatalogAndRangeFlow()
        throws Exception {
        String dataHub = source(
            "../delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/bimlw/viewer/DataHubBimLwV2ViewerController.java"
        );
        String collab = source(
            "../delivery-collaboration/src/main/java/com/zhuoyu/delivery/collaboration/model/CollaborationBimLwV2ViewerController.java"
        );
        String mobile = source(
            "../delivery-mobile/src/main/java/com/zhuoyu/delivery/mobile/bim/MobileBimLwV2ViewerController.java"
        );
        String security = source(
            "../delivery-core/src/main/java/com/zhuoyu/delivery/core/config/SecurityConfig.java"
        );
        String access = source(
            "../delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/bimlw/viewer/BimLwV2ViewerAccessService.java"
        );
        String store = source(
            "../delivery-visualization-adapter/src/main/java/com/zhuoyu/delivery/visualization/bimlw/viewer/JdbcBimLwV2ViewerStore.java"
        );

        assertThat(dataHub).contains(
            "BimLwV2ViewerSurface.DATAHUB",
            "listDataHubBimLwReadyModels",
            "@PathVariable String modelId",
            "@PathVariable String revisionId",
            "viewer.issueGeometryLaunch(",
            "openArtifact",
            "listDataHubBimLwViewerComponents",
            "headDataHubBimLwViewerArtifactContent"
        ).doesNotContain("viewer.issueLaunch(");
        assertThat(collab).contains(
            "BimLwV2ViewerSurface.COLLAB",
            "listCollaborationBimLwReadyModels",
            "@PathVariable String modelId",
            "@PathVariable String revisionId",
            "viewer.issueGeometryLaunch(",
            "openArtifact",
            "listCollaborationBimLwViewerComponents",
            "headCollaborationBimLwViewerArtifactContent"
        ).doesNotContain("viewer.issueLaunch(");
        assertThat(mobile).contains(
            "BimLwV2ViewerSurface.MOBILE",
            "listMobileBimLwReadyModels",
            "@PathVariable String modelId",
            "@PathVariable String revisionId",
            "viewer.issueGeometryLaunch(",
            "openArtifact",
            "listMobileBimLwViewerComponents",
            "headMobileBimLwViewerArtifactContent"
        );
        assertThat(dataHub + collab + mobile)
            .doesNotContain("bucket", "objectKey", "storageObjectId");
        assertThat(security).contains(
            "bim-lw/ready-models",
            "bim-lw/models/*/revisions/*/viewer-launches",
            "bim-lw/viewer-launches:exchange",
            "bim-lw/viewer-session/artifacts",
            "bim-lw/viewer-session/components",
            "bim-lw/viewer-session/artifacts/*/content",
            ".requestMatchers(HttpMethod.HEAD"
        );
        assertThat(dataHub + collab + mobile + security)
            .contains("BimLwV2ViewerHeaders.SESSION")
            .doesNotContain(
                "viewer-launches/{launchCode}",
                "viewer-sessions/{sessionHandle}"
            );
        assertThat(access).contains(
            "@Transactional(readOnly = true)",
            "BimLwV2ViewerRangeException"
        );
        assertThat(store).contains("FOR SHARE");
        assertThat(store).contains(
            "'ARCHIVED', 'QUARANTINED', 'DELETED'",
            "'DELETE_REQUESTED', 'PENDING_DELETE'"
        );
        assertThat(store).doesNotContain("SELECT COUNT(*)\n            SELECT COUNT(*)");
    }

    @Test
    void isolatedGateTreatsThePublicViewerSettingAsAnOriginNotAPageUrl()
        throws Exception {
        String gate = source(
            "../../scripts/dev/check-bim-lw-shared-preview-v105-isolated.sh"
        );

        assertThat(gate).contains(
            "BIM_LW_PUBLIC_VIEWER_BASE_URL:-https://collab.zhuoyusmart.top}",
            "${PUBLIC_VIEWER_BASE_URL}/public/model-preview#",
            "exercise_internal_surface collaboration /api/collaboration/projects/505/bim-lw \"${MODEL_HANDLE}\" \"${REVISION_HANDLE}\""
        ).doesNotContain(
            "BIM_LW_PUBLIC_VIEWER_BASE_URL:-https://collab.zhuoyusmart.top/public/model-preview}"
        );
    }

    @Test
    void isolatedGateSeedsAComponentThatExistsInTheSuppliedReadyPackage()
        throws Exception {
        String gate = source(
            "../../scripts/dev/check-bim-lw-shared-preview-v105-isolated.sh"
        );

        assertThat(gate).contains(
            "FIXTURE_COMPONENT_LOCAL_ID=\"$(jq -er '.records[-1].localId | tostring'",
            "FIXTURE_COMPONENT_SOURCE_STABLE_ID=\"$(jq -er --arg localId",
            "first(.components[] | select((.localId | tostring) == $localId)",
            "EXPECTED_PROPERTY_NAME=\"$(jq -er '.records[-1].attributes.Name'",
            "'${FIXTURE_COMPONENT_LOCAL_ID_SQL}'",
            "== \"${EXPECTED_PROPERTY_NAME}\""
        ).doesNotContain(
            "VALUES (1,505,74,18497,'16'",
            "== \"Fixture Cube\""
        );
    }

    private static String source(String relative) throws Exception {
        return Files.readString(Path.of(relative));
    }
}
