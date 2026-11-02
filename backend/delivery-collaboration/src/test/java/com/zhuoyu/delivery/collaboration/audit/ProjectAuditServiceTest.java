package com.zhuoyu.delivery.collaboration.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.shared.trace.TraceIdHolder;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

class ProjectAuditServiceTest {

    @Test
    void aBoundedLatestSystemFallbackProvesTheSameCanonicalRoleInput() {
        var repository=mock(ProjectAuditRepository.class);
        var service=new ProjectAuditService(repository);
        when(repository.listBefore(503L,Long.MAX_VALUE,256)).thenReturn(List.of(
            new ProjectAuditRepository.ProjectAuditRow(10L,503L,null,"collaboration.team.member-roles.replace",
                "PROJECT_MEMBER","61",null,
                """
                {"before":{"coreRoleCodes":["PARTICIPANT"]},"after":{"mappedRole":"OBSERVER","unknownRoleCodes":["PARTICIPANT"]},
                "reason":"UNKNOWN_CORE_ROLE","source":"SYSTEM_RECONCILIATION"}
                """,java.time.Instant.parse("2026-11-02T00:00:00Z"))));
        assertThat(service.provesUntouchedAutomaticObserver(503L,61L,List.of("PARTICIPANT"))).isTrue();
        assertThat(service.provesUntouchedAutomaticObserver(503L,61L,List.of("DELIVERY_MEMBER"))).isFalse();
    }

    @Test
    void explicitChangesMissingOrAmbiguousProvenanceNeverPermitAutomaticRoleReplacement() throws Exception {
        var repository=mock(ProjectAuditRepository.class);
        var service=new ProjectAuditService(repository);
        var details=Map.of("before",Map.of("coreRoleCodes",List.of("PARTICIPANT")),
            "after",Map.of("mappedRole","OBSERVER","unknownRoleCodes",List.of("PARTICIPANT")),
            "reason","UNKNOWN_CORE_ROLE","source","SYSTEM_RECONCILIATION");
        var json=new ObjectMapper().writeValueAsString(details);
        var stamp=java.time.Instant.parse("2026-11-02T00:00:00Z");
        var automatic=new ProjectAuditRepository.ProjectAuditRow(10L,503L,null,
            "collaboration.team.member-roles.replace","PROJECT_MEMBER","61",null,json,stamp);
        var human=new ProjectAuditRepository.ProjectAuditRow(11L,503L,7L,
            "collaboration.team.member-roles.replace","PROJECT_MEMBER","61",null,json,stamp);
        var wrongProject=new ProjectAuditRepository.ProjectAuditRow(10L,504L,null,
            "collaboration.team.member-roles.replace","PROJECT_MEMBER","61",null,json,stamp);
        var malformed=new ProjectAuditRepository.ProjectAuditRow(10L,503L,null,
            "collaboration.team.member-roles.replace","PROJECT_MEMBER","61",null,"not-json",stamp);
        for(List<ProjectAuditRepository.ProjectAuditRow> history:List.of(List.of(human),List.of(human,automatic),
            List.of(wrongProject),List.of(malformed),List.<ProjectAuditRepository.ProjectAuditRow>of(),
            java.util.Collections.nCopies(257,automatic))) {
            when(repository.listBefore(503L,Long.MAX_VALUE,256)).thenReturn(history);
            assertThat(service.provesUntouchedAutomaticObserver(503L,61L,List.of("PARTICIPANT"))).isFalse();
        }
    }

    @Test
    void opaqueAuditUsesTheRequestTraceAndOpaqueTargetMainColumns() {
        ProjectAuditRepository repository = mock(ProjectAuditRepository.class);
        ProjectAuditService service = new ProjectAuditService(repository);
        TraceIdHolder.setTraceId("trace-message-send-503");
        try {
            service.recordOpaque(
                503L,
                7L,
                ProjectAuditService.Action.MESSAGE_SEND,
                ProjectAuditService.Target.COLLABORATION_MESSAGE,
                "msg_0123456789abcdef0123456789abcdef",
                new ProjectAuditService.ChangeDetails(
                    Map.of(),
                    Map.of("result", "SENT"),
                    null,
                    "COLLABORATION_MESSAGING"
                )
            );
        } finally {
            TraceIdHolder.clear();
        }

        var event = ArgumentCaptor.forClass(ProjectAuditRepository.ProjectAuditEvent.class);
        verify(repository).append(event.capture());
        assertThat(event.getValue().targetId())
            .isEqualTo("msg_0123456789abcdef0123456789abcdef");
        assertThat(event.getValue().traceId()).isEqualTo("trace-message-send-503");
    }

    @Test
    void independentAuditUsesRequiresNewAndEmitsOnlyCallerSuppliedSafeState() throws Exception {
        ProjectAuditRepository repository = mock(ProjectAuditRepository.class);
        ProjectAuditService service = new ProjectAuditService(repository);
        var method = ProjectAuditService.class.getMethod(
            "recordIndependentOpaque",
            Long.class,
            Long.class,
            ProjectAuditService.Action.class,
            ProjectAuditService.Target.class,
            String.class,
            ProjectAuditService.ChangeDetails.class
        );
        assertThat(method.getAnnotation(Transactional.class).propagation())
            .isEqualTo(Propagation.REQUIRES_NEW);
        var details = new ProjectAuditService.ChangeDetails(
            Map.of(),
            Map.of(
                "conversationPublicId", "cnv_0123456789abcdef0123456789abcdef",
                "messagePublicId", "msg_0123456789abcdef0123456789abcdef",
                "result", "SENT",
                "occurredAt", "2026-07-28T10:00:00Z"
            ),
            null,
            "COLLABORATION_MESSAGING"
        );

        service.recordIndependentOpaque(
            503L,
            7L,
            ProjectAuditService.Action.MESSAGE_SEND,
            ProjectAuditService.Target.COLLABORATION_MESSAGE,
            "msg_0123456789abcdef0123456789abcdef",
            details
        );

        var event = ArgumentCaptor.forClass(ProjectAuditRepository.ProjectAuditEvent.class);
        verify(repository).append(event.capture());
        assertThat(event.getValue().actionCode()).isEqualTo("collaboration.message.send");
        assertThat(event.getValue().targetType()).isEqualTo("COLLABORATION_MESSAGE");
        assertThat(event.getValue().detailsJson()).contains("conversationPublicId")
            .contains("messagePublicId")
            .doesNotContain("body")
            .doesNotContain("clientMessageKey")
            .doesNotContain("token");
    }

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
        "csrfNonce",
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
    void allowsPhoneLikeDigitsOnlyInsideExactMessagingOpaquePublicIds() {
        assertThatCode(() -> new ProjectAuditService.ChangeDetails(
            Map.of(),
            Map.of(
                "conversationPublicId", "cnv_aaaa13800138000bbbbbbbbbbbbbbbbb",
                "messagePublicId", "msg_cccc13800138000ddddddddddddddddd"
            ),
            null,
            "COLLABORATION_MESSAGING"
        )).doesNotThrowAnyException();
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
