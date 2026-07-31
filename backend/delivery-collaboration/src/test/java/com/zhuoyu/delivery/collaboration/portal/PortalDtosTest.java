package com.zhuoyu.delivery.collaboration.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class PortalDtosTest {

    @Test
    void legacyManagementMemberShapeStaysUnchangedAndDirectoryStateIsRequired() {
        assertThat(Arrays.stream(PortalDtos.ProjectMember.class.getRecordComponents())
            .map(java.lang.reflect.RecordComponent::getName))
            .containsExactly(
                "memberId",
                "userId",
                "displayName",
                "phoneMasked",
                "memberType",
                "unitId",
                "unitName",
                "roleIds",
                "roleNames",
                "status",
                "authVersion"
            );
        assertThat(Arrays.stream(
            PortalDtos.CollaborationProjectMemberDirectoryEntry.class.getRecordComponents()
        ).map(java.lang.reflect.RecordComponent::getName))
            .endsWith(
                "directConversationState",
                "directConversationTargetId",
                "isCurrentUser"
            );

        assertThatNullPointerException().isThrownBy(() ->
            new PortalDtos.CollaborationProjectMemberDirectoryEntry(
                81L,
                7L,
                "参与人",
                "138****8000",
                "INTERNAL",
                null,
                null,
                List.of(901L),
                List.of("参与人"),
                "ACTIVE",
                4L,
                null,
                null,
                true
            )
        );
    }
}
