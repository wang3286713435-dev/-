package com.zhuoyu.delivery.datasteward.storage.cleanup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class NasCopyCleanupApplicationServiceTest {
    @Test void closedMaintenanceBlocksAllCommandsBeforeAnyCollaborator() {
        var data = mock(DataSource.class);
        var roles = mock(SystemRoleApplicationService.class);
        var projects = mock(ProjectAccessApplicationService.class);
        var locks = mock(AuthorizationMutationLockService.class);
        var verifier = mock(NasGenerationContentSafetyVerifier.class);
        var objects = mock(NasCopyCleanupObjectPort.class);
        var audit = mock(AuditLogApplicationService.class);
        var properties = new NasCopyCleanupProperties(); properties.setEnabled(true);
        var service = new NasCopyCleanupApplicationService(new NamedParameterJdbcTemplate(data), properties,
            roles, projects, locks, verifier, objects, audit, Clock.systemUTC(), new FileWorkGate(FileWorkGate.Mode.QUIESCENT));
        var request = new NasCopyCleanupDtos.CommandRequest("a".repeat(64), 1L, 1);
        String plan = "ncp_00000000-0000-0000-0000-000000000001";
        assertEquals("PLATFORM_FILE_MAINTENANCE", assertThrows(BusinessException.class,
            () -> service.execute(7, plan, request, "isolated-idempotency")).getCode());
        assertEquals("PLATFORM_FILE_MAINTENANCE", assertThrows(BusinessException.class,
            () -> service.retry(7, plan, request, "isolated-idempotency")).getCode());
        assertEquals("PLATFORM_FILE_MAINTENANCE", assertThrows(BusinessException.class,
            () -> service.pause(7, plan, new NasCopyCleanupDtos.PauseRequest("a".repeat(64), 1L), "isolated-idempotency")).getCode());
        verifyNoInteractions(data, roles, projects, locks, verifier, objects, audit);
    }
    @Test void planReadRequiresAdministratorBeforeResolvingItsPrivateProject() {
        var data = mock(DataSource.class);
        var roles = mock(SystemRoleApplicationService.class);
        var projects = mock(ProjectAccessApplicationService.class);
        var locks = mock(AuthorizationMutationLockService.class);
        var verifier = mock(NasGenerationContentSafetyVerifier.class);
        var objects = mock(NasCopyCleanupObjectPort.class);
        var audit = mock(AuditLogApplicationService.class);
        var properties = new NasCopyCleanupProperties(); properties.setEnabled(true);
        doThrow(new BusinessException("FORBIDDEN", "isolated", org.springframework.http.HttpStatus.FORBIDDEN))
            .when(roles).requireSuperAdmin(7L);
        var service = new NasCopyCleanupApplicationService(new NamedParameterJdbcTemplate(data), properties,
            roles, projects, locks, verifier, objects, audit, Clock.systemUTC(), new FileWorkGate(FileWorkGate.Mode.OPEN));
        assertEquals("FORBIDDEN", assertThrows(BusinessException.class,
            () -> service.get(7, "ncp_00000000-0000-0000-0000-000000000001", null, 100)).getCode());
        verifyNoInteractions(data, projects, locks, verifier, objects, audit);
    }
    @Test void disabledEntryDoesNotLookUpRolesOrTouchAnyStorageOrSql() {
        var data = mock(DataSource.class);
        var roles = mock(SystemRoleApplicationService.class);
        var projects = mock(ProjectAccessApplicationService.class);
        var locks = mock(AuthorizationMutationLockService.class);
        var verifier = mock(NasGenerationContentSafetyVerifier.class);
        var objects = mock(NasCopyCleanupObjectPort.class);
        var audit = mock(AuditLogApplicationService.class);
        var service = new NasCopyCleanupApplicationService(new NamedParameterJdbcTemplate(data),
            new NasCopyCleanupProperties(), roles, projects, locks, verifier, objects, audit,
            Clock.systemUTC(), new FileWorkGate(FileWorkGate.Mode.OPEN));
        assertEquals("NAS_COPY_CLEANUP_DISABLED", assertThrows(BusinessException.class,
            () -> service.prepare(7, new NasCopyCleanupDtos.PlanRequest(505L, List.of(31L),
                Instant.parse("2026-11-02T00:00:00Z"), 4L), "isolated-idempotency")).getCode());
        verifyNoInteractions(data, roles, projects, locks, verifier, objects, audit);
    }
}
