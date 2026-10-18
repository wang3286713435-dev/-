package com.zhuoyu.delivery.shared.contract.bimlw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.RecordComponent;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class BimLwPreviewDtosContractTest {

    @Test
    void freezesVersionTimelineAndTwoLevelReadiness() {
        assertThat(BimLwPreviewDtos.ReadinessLevel.values()).containsExactly(
            BimLwPreviewDtos.ReadinessLevel.NOT_READY,
            BimLwPreviewDtos.ReadinessLevel.GEOMETRY_READY,
            BimLwPreviewDtos.ReadinessLevel.INTERACTIVE_READY
        );
        assertThat(fields(BimLwPreviewDtos.ModelVersion.class))
            .containsExactlyInAnyOrder(
                "revisionId", "versionLabel", "currentModelVersion",
                "currentReadyVersion", "readiness", "readyAt", "share"
            );

        var version = new BimLwPreviewDtos.ModelVersion(
            "bmr_" + "a".repeat(64), "V2", true, true,
            BimLwPreviewDtos.ReadinessLevel.INTERACTIVE_READY,
            Instant.parse("2026-08-27T01:00:00Z"), null
        );
        assertThat(version.versionLabel()).isEqualTo("V2");
        assertThatThrownBy(() -> new BimLwPreviewDtos.ModelVersion(
            "bmr_" + "a".repeat(64), "V2", false, true,
            BimLwPreviewDtos.ReadinessLevel.NOT_READY,
            Instant.parse("2026-08-27T01:00:00Z"), null
        )).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void freezesFragmentShareAndCookieExchangeWithoutStorageCoordinates() {
        assertThat(fields(BimLwPreviewDtos.PreviewShare.class))
            .containsExactlyInAnyOrder(
                "shareId", "publicUrl", "versionLabel", "expiresAt",
                "createdAt", "createdByMe"
            );
        assertThat(fields(BimLwPreviewDtos.PublicExchangeRequest.class))
            .containsExactly("shareToken");
        assertThat(fields(BimLwPreviewDtos.PublicViewerContext.class))
            .containsExactlyInAnyOrder(
                "modelName", "versionLabel", "expiresAt", "readiness",
                "capabilities"
            )
            .doesNotContain(
                "projectId", "modelId", "revisionId", "fileId", "bucket",
                "objectKey", "storageUri", "nasPath", "shareToken", "sessionToken"
            );

        var share = new BimLwPreviewDtos.PreviewShare(
            "bmshare_" + "b".repeat(64),
            "https://viewer.zhuoyusmart.top/public/model-preview#" + "c".repeat(64),
            "V1", Instant.parse("2026-09-01T00:00:00Z"),
            Instant.parse("2026-08-27T00:00:00Z"), true
        );
        assertThat(share.publicUrl()).contains("#").doesNotContain("?");
    }

    @Test
    void freezesPagedTreeSearchPropertiesAndCameraLocationContracts() {
        var bounds = new BimLwPreviewDtos.ComponentBounds(
            new BimLwPreviewDtos.Vector3(0, 1, 2),
            new BimLwPreviewDtos.Vector3(3, 4, 5)
        );
        var component = new BimLwPreviewDtos.PreviewComponentSummary(
            "bimcmp_" + "d".repeat(64), null, "墙 01", "IfcWall",
            "建筑", "11F", "ifc-guid", bounds, true
        );
        var page = new BimLwPreviewDtos.PreviewComponentPage(
            List.of(component), null, false, 1
        );
        var properties = new BimLwPreviewDtos.PreviewComponentProperties(
            component.componentRef(), "墙 01",
            List.of(new BimLwPreviewDtos.PropertyGroup(
                "身份数据", List.of(new BimLwPreviewDtos.PropertyItem("编号", "W-01"))
            ))
        );

        assertThat(page.items()).containsExactly(component);
        assertThat(properties.groups()).hasSize(1);
        assertThat(fields(BimLwPreviewDtos.PublicViewerResource.class))
            .containsExactlyInAnyOrder(
                "resourceHandle", "artifactCode", "contentType", "sizeBytes"
            )
            .doesNotContain("bucket", "objectKey", "storageUri", "storageObjectId");
    }

    private static List<String> fields(Class<?> type) {
        return Arrays.stream(type.getRecordComponents())
            .map(RecordComponent::getName)
            .toList();
    }
}
