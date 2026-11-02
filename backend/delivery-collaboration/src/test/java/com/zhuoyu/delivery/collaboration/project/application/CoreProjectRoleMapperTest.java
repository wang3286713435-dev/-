package com.zhuoyu.delivery.collaboration.project.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.collaboration.membership.domain.SystemRoleCode;
import java.util.List;
import org.junit.jupiter.api.Test;

class CoreProjectRoleMapperTest {

    private final CoreProjectRoleMapper mapper = new CoreProjectRoleMapper();

    @Test
    void canonicalParticipantRetainsTheOrdinaryProjectMemberRoleWithoutAdministratorPrivileges() {
        var mapped=mapper.map(List.of("PARTICIPANT"));
        assertThat(mapped.defaultRole()).isEqualTo(SystemRoleCode.PARTICIPANT);
        assertThat(mapped.projectAdmin()).isFalse();
        assertThat(mapped.unknownRoleCodes()).isEmpty();
    }

    @Test
    void canonicalTemplatesMapByTheirActualMeaningAndKeepObserverRestricted() {
        var owner=mapper.map(List.of("PROJECT_OWNER","BIM_LEAD","PARTICIPANT"));
        var bim=mapper.map(List.of("DELIVERY_MEMBER","BIM_LEAD","OBSERVER"));
        var delivery=mapper.map(List.of("DELIVERY_MEMBER"));
        var observer=mapper.map(List.of("OBSERVER"));
        assertThat(owner.defaultRole()).isEqualTo(SystemRoleCode.PROJECT_OWNER);
        assertThat(owner.projectAdmin()).isTrue();assertThat(owner.unknownRoleCodes()).isEmpty();
        assertThat(bim.defaultRole()).isEqualTo(SystemRoleCode.BIM_LEAD);
        assertThat(bim.projectAdmin()).isFalse();assertThat(bim.unknownRoleCodes()).isEmpty();
        assertThat(delivery.defaultRole()).isEqualTo(SystemRoleCode.PARTICIPANT);
        assertThat(delivery.projectAdmin()).isFalse();assertThat(delivery.unknownRoleCodes()).isEmpty();
        assertThat(observer.defaultRole()).isEqualTo(SystemRoleCode.OBSERVER);
        assertThat(observer.projectAdmin()).isFalse();assertThat(observer.unknownRoleCodes()).isEmpty();
    }

    @Test
    void mapsKnownRolesByPriorityAndFallsUnknownRolesBackToObserver() {
        var owner = mapper.map(List.of(
            "PROJECT_VIEWER",
            "UNRECOGNIZED_A",
            "DELIVERY_ENGINEER",
            "PROJECT_ADMIN"
        ));
        var participant = mapper.map(List.of("PROJECT_VIEWER", "DELIVERY_ENGINEER"));
        var viewer = mapper.map(List.of("PROJECT_VIEWER"));
        var unknown = mapper.map(List.of("UNRECOGNIZED_B"));

        assertThat(owner.defaultRole()).isEqualTo(SystemRoleCode.PROJECT_OWNER);
        assertThat(owner.projectAdmin()).isTrue();
        assertThat(owner.unknownRoleCodes()).containsExactly("UNRECOGNIZED_A");
        assertThat(participant.defaultRole()).isEqualTo(SystemRoleCode.PARTICIPANT);
        assertThat(participant.projectAdmin()).isFalse();
        assertThat(viewer.defaultRole()).isEqualTo(SystemRoleCode.OBSERVER);
        assertThat(unknown.defaultRole()).isEqualTo(SystemRoleCode.OBSERVER);
        assertThat(unknown.unknownRoleCodes()).containsExactly("UNRECOGNIZED_B");
    }
}
