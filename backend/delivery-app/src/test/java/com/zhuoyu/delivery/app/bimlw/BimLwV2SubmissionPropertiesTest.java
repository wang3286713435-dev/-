package com.zhuoyu.delivery.app.bimlw;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class BimLwV2SubmissionPropertiesTest {

    @Test
    void enabledSubmissionFailsClosedWithoutAnImmutableWorkerTarget() {
        BimLwV2SubmissionProperties properties = new BimLwV2SubmissionProperties();
        properties.setEnabled(true);
        properties.setWorkerBuildId("latest");
        properties.setConverterVersion("ifcopenshell");
        properties.setConfigDigest("not-a-digest");

        assertThatThrownBy(properties::afterPropertiesSet)
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("BIM-LW submission target");
    }
}
