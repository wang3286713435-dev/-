package com.zhuoyu.delivery.visualization.bimlw.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class BimLwV2TemporaryPreviewPropertiesTest {

    @Test
    void temporaryPreviewIsOffWithoutRequiringRuntimePins() {
        var properties = new BimLwV2TemporaryPreviewProperties();

        assertThat(properties.isEnabled()).isFalse();
        properties.afterPropertiesSet();
        assertThatThrownBy(properties::scope).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void enabledScopePinsOneProjectNodeAndPurposeSeparatedRuntimeCohort() {
        var properties = new BimLwV2TemporaryPreviewProperties();
        properties.setEnabled(true);
        properties.setProjectId(900L);
        properties.setNodeHandle("bimnode_" + "a".repeat(64));
        properties.setWorkerBuildId("sha256:" + "b".repeat(64));
        properties.setConverterVersion("ifc-runtime-v1");
        properties.setConfigDigest("c".repeat(64));
        properties.setFileId(901L);
        properties.setRevisionId(902L);
        properties.setRevisionObjectId(903L);
        properties.setObjectVersionId(904L);
        properties.setSourceChecksum("d".repeat(64));
        properties.setSourceSizeBytes(1024L);

        properties.afterPropertiesSet();
        var scope = properties.scope();

        assertThat(scope.projectId()).isEqualTo(900L);
        assertThat(scope.nodeHandle()).isEqualTo("bimnode_" + "a".repeat(64));
        assertThat(scope.workerBuildId()).isEqualTo("sha256:" + "b".repeat(64));
        assertThat(scope.converterVersion()).isEqualTo("ifc-runtime-v1");
        assertThat(scope.configDigest()).isEqualTo("c".repeat(64));
        assertThat(scope.cohortKey()).matches("[0-9a-f]{64}");
        assertThat(properties.scope().cohortKey()).isEqualTo(scope.cohortKey());
        properties.setProjectId(901L);
        assertThat(properties.scope().cohortKey()).isNotEqualTo(scope.cohortKey());
    }

    @Test
    void enabledRuntimeWithoutAnExplicitSingleSourceFailsClosed() {
        var properties = new BimLwV2TemporaryPreviewProperties();
        properties.setEnabled(true);
        properties.setProjectId(900L);
        properties.setNodeHandle("bimnode_" + "a".repeat(64));
        properties.setWorkerBuildId("sha256:" + "b".repeat(64));
        properties.setConverterVersion("ifc-runtime-v1");
        properties.setConfigDigest("c".repeat(64));

        assertThatThrownBy(properties::afterPropertiesSet)
            .isInstanceOf(IllegalStateException.class);
    }
}
