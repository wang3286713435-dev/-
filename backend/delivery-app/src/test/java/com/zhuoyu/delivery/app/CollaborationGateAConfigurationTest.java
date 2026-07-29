package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class CollaborationGateAConfigurationTest {

    @Test
    void keepsExternalMembersClosedUnlessASeparateFutureReleaseChangesTheGate()
        throws IOException {
        String yaml;
        try (var input = getClass().getResourceAsStream("/application.yml")) {
            assertThat(input).isNotNull();
            yaml = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }

        assertThat(yaml).contains(
            "legacy-workspace-header-enabled: ${DELIVERY_COLLABORATION_LEGACY_WORKSPACE_HEADER_ENABLED:false}"
        );
        assertThat(yaml).contains(
            "external-members-enabled: ${DELIVERY_COLLABORATION_EXTERNAL_MEMBERS_ENABLED:false}"
        );
        assertThat(yaml).contains(
            "viewer-enabled: ${DELIVERY_COLLABORATION_VIEWER_ENABLED:false}"
        );
        assertThat(yaml).contains(
            "team-management-enabled: ${DELIVERY_COLLABORATION_TEAM_MANAGEMENT_ENABLED:false}"
        );
        assertThat(yaml).contains(
            "business-writes-enabled: ${DELIVERY_COLLABORATION_BUSINESS_WRITES_ENABLED:false}"
        );
        assertThat(yaml).contains(
            "model-mutations-enabled: ${DELIVERY_COLLABORATION_MODEL_MUTATIONS_ENABLED:false}"
        );
        assertThat(yaml).contains(
            "asset-share-enabled: ${DELIVERY_COLLABORATION_ASSET_SHARE_ENABLED:false}"
        );
        assertThat(yaml).contains(
            "    model-upload:\n"
                + "      enabled: ${DELIVERY_COLLABORATION_MODEL_UPLOAD_ENABLED:false}\n"
        );
        assertThat(yaml).contains(
            "    model-upload-cleanup:\n"
                + "      enabled: ${DELIVERY_COLLABORATION_MODEL_UPLOAD_CLEANUP_ENABLED:false}\n"
        );
        assertThat(yaml).contains(
            "    legacy-file-access:\n"
                + "      enabled: ${DELIVERY_COLLABORATION_LEGACY_FILE_ACCESS_ENABLED:false}\n"
        );
        assertThat(yaml).contains(
            "bim-lw:\n"
                + "  worker:\n"
                + "    enabled: ${BIM_LW_WORKER_ENABLED:false}\n"
                + "  retry:\n"
                + "    enabled: ${BIM_LW_RETRY_ENABLED:false}\n"
        );
    }
}
