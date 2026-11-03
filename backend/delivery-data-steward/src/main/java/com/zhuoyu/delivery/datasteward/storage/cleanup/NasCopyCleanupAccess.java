package com.zhuoyu.delivery.datasteward.storage.cleanup;

import com.zhuoyu.delivery.core.auth.application.AuthorizationMutationLockService;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import java.util.Objects;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Shared read authorization; write admission additionally owns a short SQL transaction. */
final class NasCopyCleanupAccess {
    private final NasCopyCleanupProperties properties;
    private final SystemRoleApplicationService roles;
    private final ProjectAccessApplicationService projects;
    private final AuthorizationMutationLockService locks;
    private final DataSource source;
    private final TransactionTemplate existing;

    NasCopyCleanupAccess(DataSource source, NasCopyCleanupProperties properties, SystemRoleApplicationService roles,
        ProjectAccessApplicationService projects, AuthorizationMutationLockService locks) {
        this.source = Objects.requireNonNull(source);
        this.properties = Objects.requireNonNull(properties);
        this.roles = Objects.requireNonNull(roles);
        this.projects = Objects.requireNonNull(projects);
        this.locks = Objects.requireNonNull(locks);
        var manager = new DataSourceTransactionManager(source);
        manager.setValidateExistingTransaction(true);
        this.existing = new TransactionTemplate(manager);
        existing.setPropagationBehavior(TransactionDefinition.PROPAGATION_MANDATORY);
        existing.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    void requireRead(long projectId, long actorId) {
        requireScope(projectId, actorId);
        roles.requireSuperAdmin(actorId);
        projects.requireAccessibleProject(actorId, projectId);
    }

    void requireWrite(long projectId, long actorId) {
        requireScope(projectId, actorId);
        String transactionRequired = "NAS_COPY_AUTHORIZATION_TRANSACTION_REQUIRED";
        try {
            NasCopyCleanupPolicy.require(TransactionSynchronizationManager.isActualTransactionActive()
                && !TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                && Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                    .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()), transactionRequired);
            Object bound = TransactionSynchronizationManager.getResource(source);
            NasCopyCleanupPolicy.require(bound instanceof ConnectionHolder, transactionRequired);
            var connection = ((ConnectionHolder) bound).getConnection();
            NasCopyCleanupPolicy.require(!connection.getAutoCommit()
                && connection.getTransactionIsolation() == java.sql.Connection.TRANSACTION_READ_COMMITTED,
                transactionRequired);
            existing.executeWithoutResult(status -> {
                locks.lockSuperAdminMutex();
                locks.lockProjectsForSuperAdminMutation(List.of(projectId));
                locks.lockUsersForSuperAdminMutation(List.of(actorId));
                requireRead(projectId, actorId);
            });
        } catch (IllegalTransactionStateException | java.sql.SQLException invalidTransaction) {
            throw NasCopyCleanupPolicy.rejected(transactionRequired);
        }
    }

    private void requireScope(long projectId, long actorId) {
        NasCopyCleanupPolicy.require(properties.isEnabled(), "NAS_COPY_CLEANUP_DISABLED");
        NasCopyCleanupPolicy.require(projectId > 0 && actorId > 0, "NAS_COPY_AUTHORIZATION_SCOPE_INVALID");
    }
}
