package com.zhuoyu.delivery.datasteward.storage.cleanup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.junit.jupiter.api.Test;

class NasCopyCleanupAccessTest {
    @Test void wrongDataSourceReadOnlyAndRepeatableReadTransactionsNeverReachAuthorization() {
        for (String mode : java.util.List.of("OTHER_SOURCE", "READ_ONLY", "REPEATABLE_READ")) {
            var roles = mock(SystemRoleApplicationService.class);
            var projects = mock(ProjectAccessApplicationService.class);
            var locks = mock(AuthorizationMutationLockService.class);
            var properties = new NasCopyCleanupProperties(); properties.setEnabled(true);
            var source = source();
            var access = new NasCopyCleanupAccess(source, properties, roles, projects, locks);
            var transaction = transaction(mode.equals("OTHER_SOURCE") ? source() : source);
            if (mode.equals("READ_ONLY")) transaction.setReadOnly(true);
            if (mode.equals("REPEATABLE_READ")) transaction.setIsolationLevel(
                org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ);
            transaction.executeWithoutResult(status -> assertEquals("NAS_COPY_AUTHORIZATION_TRANSACTION_REQUIRED",
                assertThrows(BusinessException.class, () -> access.requireWrite(505, 7)).getCode()));
            verifyNoInteractions(roles, projects, locks);
        }
    }
    @Test void caughtAuthorizationFailureMarksTheWholeCallerTransactionRollbackOnly() {
        var roles = mock(SystemRoleApplicationService.class);
        var projects = mock(ProjectAccessApplicationService.class);
        var locks = mock(AuthorizationMutationLockService.class);
        var properties = new NasCopyCleanupProperties(); properties.setEnabled(true);
        var source = source();
        var access = new NasCopyCleanupAccess(source, properties, roles, projects, locks);
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(source);
        jdbc.execute("CREATE TABLE access_test_rows(id BIGINT PRIMARY KEY)");
        doThrow(new BusinessException("FORBIDDEN", "test revoked", org.springframework.http.HttpStatus.FORBIDDEN))
            .when(roles).requireSuperAdmin(7L);
        assertThrows(org.springframework.transaction.UnexpectedRollbackException.class,
            () -> transaction(source).executeWithoutResult(status -> {
                jdbc.update("INSERT INTO access_test_rows(id) VALUES(1)");
                assertThrows(BusinessException.class, () -> access.requireWrite(505, 7));
            }));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM access_test_rows", Integer.class));
        verifyNoInteractions(projects);
    }
    @Test void realReadCommittedWriteLocksAndRechecksCurrentAuthorization() {
        var roles = mock(SystemRoleApplicationService.class);
        var projects = mock(ProjectAccessApplicationService.class);
        var locks = mock(AuthorizationMutationLockService.class);
        var properties = new NasCopyCleanupProperties(); properties.setEnabled(true);
        var source = source();
        var access = new NasCopyCleanupAccess(source, properties, roles, projects, locks);
        var transaction = transaction(source);
        transaction.executeWithoutResult(status -> access.requireWrite(505, 7));
        var order = inOrder(locks, roles, projects);
        order.verify(locks).lockSuperAdminMutex();
        order.verify(locks).lockProjectsForSuperAdminMutation(java.util.List.of(505L));
        order.verify(locks).lockUsersForSuperAdminMutation(java.util.List.of(7L));
        order.verify(roles).requireSuperAdmin(7L);
        order.verify(projects).requireAccessibleProject(7L, 505L);
    }
    private static org.springframework.transaction.support.TransactionTemplate transaction(javax.sql.DataSource source) {
        var result = new org.springframework.transaction.support.TransactionTemplate(
            new org.springframework.jdbc.datasource.DataSourceTransactionManager(source));
        result.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        return result;
    }
    private static javax.sql.DataSource source() {
        return new org.springframework.jdbc.datasource.DriverManagerDataSource(
            "jdbc:h2:mem:cleanup_access_" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }
    @Test void writeWithoutBoundTransactionIsRejectedWithoutLookingUpPermissions() {
        var roles = mock(SystemRoleApplicationService.class);
        var projects = mock(ProjectAccessApplicationService.class);
        var locks = mock(AuthorizationMutationLockService.class);
        var properties = new NasCopyCleanupProperties(); properties.setEnabled(true);
        var access = new NasCopyCleanupAccess(source(), properties, roles, projects, locks);
        assertEquals("NAS_COPY_AUTHORIZATION_TRANSACTION_REQUIRED", assertThrows(BusinessException.class,
            () -> access.requireWrite(505, 7)).getCode());
        verifyNoInteractions(roles, projects, locks);
    }
    @Test void readRequiresCurrentSuperAdminBeforeCurrentProjectAccessEveryTime() {
        var roles = mock(SystemRoleApplicationService.class);
        var projects = mock(ProjectAccessApplicationService.class);
        var locks = mock(AuthorizationMutationLockService.class);
        var properties = new NasCopyCleanupProperties(); properties.setEnabled(true);
        var access = new NasCopyCleanupAccess(source(), properties, roles, projects, locks);
        access.requireRead(505, 7);
        var order = inOrder(roles, projects);
        order.verify(roles).requireSuperAdmin(7L);
        order.verify(projects).requireAccessibleProject(7L, 505L);
        doThrow(new BusinessException("FORBIDDEN", "test revoked", org.springframework.http.HttpStatus.FORBIDDEN))
            .when(roles).requireSuperAdmin(7L);
        assertThrows(BusinessException.class, () -> access.requireRead(505, 7));
        verify(projects, times(1)).requireAccessibleProject(7L, 505L);
        verifyNoInteractions(locks);
    }
    @Test void invalidScopeNeverReachesAuthorizationServices() {
        var roles = mock(SystemRoleApplicationService.class);
        var projects = mock(ProjectAccessApplicationService.class);
        var locks = mock(AuthorizationMutationLockService.class);
        var properties = new NasCopyCleanupProperties(); properties.setEnabled(true);
        var access = new NasCopyCleanupAccess(source(), properties, roles, projects, locks);
        assertEquals("NAS_COPY_AUTHORIZATION_SCOPE_INVALID", assertThrows(BusinessException.class,
            () -> access.requireRead(0, 7)).getCode());
        verifyNoInteractions(roles, projects, locks);
    }
    @Test void disabledFeatureRejectsBeforeAnyRoleOrProjectLookup() {
        var roles = mock(SystemRoleApplicationService.class);
        var projects = mock(ProjectAccessApplicationService.class);
        var locks = mock(AuthorizationMutationLockService.class);
        var access = new NasCopyCleanupAccess(source(), new NasCopyCleanupProperties(), roles, projects, locks);
        assertEquals("NAS_COPY_CLEANUP_DISABLED", assertThrows(BusinessException.class,
            () -> access.requireRead(505, 7)).getCode());
        verifyNoInteractions(roles, projects, locks);
    }
}
