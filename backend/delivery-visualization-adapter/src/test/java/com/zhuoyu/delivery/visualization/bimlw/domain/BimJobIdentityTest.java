package com.zhuoyu.delivery.visualization.bimlw.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.zhuoyu.delivery.shared.contract.bimlw.BimProfile;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class BimJobIdentityTest {

    @Test
    void providerBelongsToAttemptAndNeverToBusinessJobIdentity() {
        BimJobIdentity jobIdentity = new BimJobIdentity(
            503L,
            71L,
            81L,
            "render-config-v1",
            BimProfile.BIM_VIEW
        );

        BimAttemptIdentity ifcAttempt = new BimAttemptIdentity(
            jobIdentity,
            1,
            new BimProviderId("IFCOPENSHELL")
        );
        BimAttemptIdentity fallbackAttempt = new BimAttemptIdentity(
            jobIdentity,
            2,
            new BimProviderId("THAT_OPEN")
        );

        assertThat(ifcAttempt.jobIdentity()).isEqualTo(fallbackAttempt.jobIdentity());
        assertThat(ifcAttempt.providerId()).isNotEqualTo(fallbackAttempt.providerId());
        assertThat(Arrays.stream(BimJobIdentity.class.getRecordComponents())
            .map(component -> component.getName().toLowerCase()))
            .noneMatch(name -> name.contains("provider"));
    }

    @Test
    void renderConfigurationIsPartOfTheBusinessIdentity() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimJobIdentity(
                503L,
                71L,
                81L,
                " ",
                BimProfile.BIM_VIEW
            ));

        BimJobIdentity firstConfig = new BimJobIdentity(
            503L, 71L, 81L, "render-config-v1", BimProfile.BIM_VIEW
        );
        BimJobIdentity secondConfig = new BimJobIdentity(
            503L, 71L, 81L, "render-config-v2", BimProfile.BIM_VIEW
        );
        assertThat(firstConfig).isNotEqualTo(secondConfig);
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimJobIdentity(
                503L, 71L, 81L, "render config with spaces", BimProfile.BIM_VIEW
            ));
    }

    @Test
    void sourceObjectBindingNormalizesSha256AndRejectsInvalidContent() {
        BimSourceObjectRef source = new BimSourceObjectRef(
            901L,
            "sha256:" + "A".repeat(64),
            4_096L
        );

        assertThat(source.checksum()).isEqualTo("a".repeat(64));
        assertThat(source.sourceObjectVersionId()).isEqualTo(901L);
        assertThat(source.sizeBytes()).isEqualTo(4_096L);
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimSourceObjectRef(901L, "not-a-checksum", 4_096L));
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimSourceObjectRef(901L, "a".repeat(64), 0L));
    }

    @Test
    void retryRequiresANewPositiveAttemptNumber() {
        BimJobIdentity jobIdentity = new BimJobIdentity(
            503L,
            71L,
            81L,
            "render-config-v1",
            BimProfile.BIM_VIEW
        );

        assertThatIllegalArgumentException()
            .isThrownBy(() -> new BimAttemptIdentity(
                jobIdentity,
                0,
                new BimProviderId("IFCOPENSHELL")
            ));
    }

    @Test
    void frozenSourceBindingDoesNotChangeTheBusinessIdentity() {
        BimJobIdentity identity = new BimJobIdentity(
            503L, 71L, 81L, "render-config-v1", BimProfile.BIM_VIEW
        );
        BimJobSourceBinding firstBinding = new BimJobSourceBinding(
            identity,
            new BimSourceObjectRef(901L, "a".repeat(64), 4_096L)
        );
        BimJobSourceBinding recheckedBinding = new BimJobSourceBinding(
            identity,
            new BimSourceObjectRef(902L, "b".repeat(64), 4_096L)
        );

        assertThat(firstBinding.jobIdentity()).isEqualTo(recheckedBinding.jobIdentity());
        assertThat(firstBinding.source()).isNotEqualTo(recheckedBinding.source());
        assertThat(Arrays.stream(BimJobIdentity.class.getRecordComponents())
            .map(component -> component.getName().toLowerCase()))
            .noneMatch(name -> name.contains("source") || name.contains("provider"));
    }
}
