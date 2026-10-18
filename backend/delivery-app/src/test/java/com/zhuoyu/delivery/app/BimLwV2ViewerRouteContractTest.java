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
            "../delivery-app/src/main/java/com/zhuoyu/delivery/integration/bimlw/DataHubBimLwV2ViewerController.java"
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
            "openArtifact",
            "listDataHubBimLwViewerComponents",
            "headDataHubBimLwViewerArtifactContent"
        );
        assertThat(collab).contains(
            "BimLwV2ViewerSurface.COLLAB",
            "listCollaborationBimLwReadyModels",
            "openArtifact",
            "listCollaborationBimLwViewerComponents",
            "headCollaborationBimLwViewerArtifactContent"
        );
        assertThat(mobile).contains(
            "BimLwV2ViewerSurface.MOBILE",
            "listMobileBimLwReadyModels",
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

    private static String source(String relative) throws Exception {
        return Files.readString(Path.of(relative));
    }
}
