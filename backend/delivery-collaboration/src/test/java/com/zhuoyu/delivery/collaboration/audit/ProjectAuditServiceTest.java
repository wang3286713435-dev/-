package com.zhuoyu.delivery.collaboration.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

class ProjectAuditServiceTest {

    @Test
    void mapsFixedActionAndTargetEnumsToTheMinimalRepositoryEvent() {
        ProjectAuditRepository repository = mock(ProjectAuditRepository.class);
        ProjectAuditService service = new ProjectAuditService(repository);

        service.record(
            503L,
            7L,
            ProjectAuditService.Action.WEB_INVITATION_CREATE,
            ProjectAuditService.Target.WEB_INVITATION,
            91L
        );

        verify(repository).append(new ProjectAuditRepository.ProjectAuditEvent(
            503L,
            7L,
            "collaboration.web-invitation.create",
            "WEB_INVITATION",
            91L
        ));
    }

    @Test
    void systemActorMayBeNullButHumanActorMustRemainPositive() {
        assertThatCode(() -> new ProjectAuditRepository.ProjectAuditEvent(
            503L,
            null,
            "collaboration.team.reconcile",
            "PROJECT_MEMBER",
            81L
        )).doesNotThrowAnyException();

        assertThatThrownBy(() -> new ProjectAuditRepository.ProjectAuditEvent(
            503L,
            0L,
            "collaboration.team.member.update",
            "PROJECT_MEMBER",
            81L
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessage("actorUserId must be positive when present");
    }

    @Test
    void userAuditApiRejectsAMissingActor() {
        ProjectAuditRepository repository = mock(ProjectAuditRepository.class);
        ProjectAuditService service = new ProjectAuditService(repository);

        assertThatThrownBy(() -> service.record(
            503L,
            null,
            ProjectAuditService.Action.MEMBER_DISABLE,
            ProjectAuditService.Target.PROJECT_MEMBER,
            81L
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessage("actorUserId must be positive for user audit");
    }

    @Test
    void recordsOnlyTheNecessaryChangeStateReasonAndSource() throws Exception {
        ProjectAuditRepository repository = mock(ProjectAuditRepository.class);
        ProjectAuditService service = new ProjectAuditService(repository);
        var details = new ProjectAuditService.ChangeDetails(
            Map.of("status", "ACTIVE", "roleCodes", List.of("PARTICIPANT")),
            Map.of("status", "DISABLED", "roleCodes", List.of()),
            "项目权限已撤回",
            "SYSTEM_RECONCILIATION"
        );

        service.record(
            503L,
            null,
            ProjectAuditService.Action.MEMBER_DISABLE,
            ProjectAuditService.Target.PROJECT_MEMBER,
            81L,
            details
        );

        var event = ArgumentCaptor.forClass(ProjectAuditRepository.ProjectAuditEvent.class);
        verify(repository).append(event.capture());
        var json = new ObjectMapper().readTree(event.getValue().detailsJson());
        assertThatCode(() -> new ObjectMapper().readTree(event.getValue().detailsJson()))
            .doesNotThrowAnyException();
        assertThat(json.fieldNames())
            .toIterable()
            .containsExactly("before", "after", "reason", "source");
        assertThat(json.path("before").path("status").asText())
            .isEqualTo("ACTIVE");
        assertThat(json.path("after").path("status").asText())
            .isEqualTo("DISABLED");
        assertThat(json.path("reason").asText())
            .isEqualTo("项目权限已撤回");
        assertThat(json.path("source").asText())
            .isEqualTo("SYSTEM_RECONCILIATION");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "access_token",
        "passwordHash",
        "phoneNumber",
        "cookie_hash",
        "launchTicket",
        "viewerHandle"
    })
    void rejectsSensitiveAuditFieldNames(String fieldName) {
        assertThatThrownBy(() -> new ProjectAuditService.ChangeDetails(
            Map.of("safe", Map.of(fieldName, "sensitive-value")),
            Map.of(),
            "权限变化",
            "SYSTEM_RECONCILIATION"
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("sensitive audit field");
    }

    @Test
    void rejectsFullPhoneNumbersAnywhereInAuditDetails() {
        assertThatThrownBy(() -> new ProjectAuditService.ChangeDetails(
            Map.of("contactValue", "13800138000"),
            Map.of(),
            "权限变化",
            "SYSTEM_RECONCILIATION"
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("full phone number");

        assertThatThrownBy(() -> new ProjectAuditService.ChangeDetails(
            Map.of(),
            Map.of(),
            "联系 13800138000 处理权限变化",
            "USER_ACTION"
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("full phone number");
    }

    @Test
    void stateSnapshotsKeepOrderAllowNullAndCannotBeMutated() {
        var mutableBefore = new LinkedHashMap<String, Object>();
        mutableBefore.put("memberId", 81L);
        mutableBefore.put("unitId", null);

        var details = new ProjectAuditService.ChangeDetails(
            mutableBefore,
            Map.of(),
            "清空项目单位",
            "USER_ACTION"
        );
        mutableBefore.put("status", "DISABLED");

        assertThat(details.before().keySet()).containsExactly("memberId", "unitId");
        assertThat(details.before()).containsEntry("unitId", null);
        assertThatThrownBy(() -> details.before().put("status", "DISABLED"))
            .isInstanceOf(UnsupportedOperationException.class);
    }
}
