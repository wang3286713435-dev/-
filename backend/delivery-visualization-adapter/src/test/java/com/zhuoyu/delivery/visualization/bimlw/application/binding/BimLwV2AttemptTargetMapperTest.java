package com.zhuoyu.delivery.visualization.bimlw.application.binding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.shared.contract.bimlw.BimProfile;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptContext;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2DesiredTarget;
import org.junit.jupiter.api.Test;

class BimLwV2AttemptTargetMapperTest {

    private static final String SOURCE_CHECKSUM = "a".repeat(64);
    private static final String CONFIG_DIGEST = "b".repeat(64);
    private static final String ASSET_UUID =
        "75fc1d47-da52-4737-9491-b8a825a4e2d0";

    @Test
    void derivesBothBindingAndIndependentExpectedTargetFromLockedContext() {
        BimLwV2AttemptTargetMapper.MappedTargets mapped =
            new BimLwV2AttemptTargetMapper().map(context("BIM_VIEW"));

        assertThat(mapped.canonicalTarget()).isEqualTo(
            new BimLwV2ManifestBinder.CanonicalTarget(
                "503",
                "601",
                ASSET_UUID,
                "3813",
                "9001",
                "3026",
                "4026",
                "physical-v1",
                SOURCE_CHECKSUM,
                1024L
            )
        );
        assertThat(mapped.desiredTarget()).isEqualTo(
            new BimLwV2ManifestBinder.DesiredTarget(
                BimProfile.BIM_VIEW,
                BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION,
                "THAT_OPEN_FRAGMENTS",
                "web-ifc-0.0.75",
                "ifc-worker@sha256:worker",
                CONFIG_DIGEST
            )
        );
        assertThat(mapped.expectedTarget().binding()).isEqualTo(
            new BimArtifactManifestV2.Binding(
                "503", "601", ASSET_UUID, "3813", "9001"
            )
        );
        assertThat(mapped.expectedTarget().source()).isEqualTo(
            new BimArtifactManifestV2.Source(
                "3026", "4026", "physical-v1", SOURCE_CHECKSUM, 1024L
            )
        );
        assertThat(mapped.expectedTarget().converter()).isEqualTo(
            new BimArtifactManifestV2.Converter(
                "THAT_OPEN_FRAGMENTS",
                "web-ifc-0.0.75",
                "ifc-worker@sha256:worker"
            )
        );
        assertThat(mapped.expectedTarget().configHash())
            .isEqualTo(CONFIG_DIGEST);
    }

    @Test
    void rejectsAnUnknownProfileBeforeBindingAnyCandidate() {
        assertThatThrownBy(() ->
            new BimLwV2AttemptTargetMapper().map(context("MODEL_PREVIEW"))
        )
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("BIM-LW desired profile is unsupported");
    }

    private static BimLwV2AttemptContext context(String profile) {
        return new BimLwV2AttemptContext(
            701L,
            501L,
            2,
            3L,
            "c".repeat(64),
            503L,
            601L,
            3813L,
            ASSET_UUID,
            9001L,
            9101L,
            3026L,
            4026L,
            "physical-v1",
            SOURCE_CHECKSUM,
            1024L,
            "application/x-step",
            profile,
            BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION,
            "IFC_OPEN_SOURCE",
            new BimLwV2DesiredTarget(
                "ifc-worker@sha256:worker",
                "web-ifc-0.0.75",
                CONFIG_DIGEST
            )
        );
    }
}
