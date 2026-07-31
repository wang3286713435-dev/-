package com.zhuoyu.delivery.core.auth.application;

import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.auth.repository.JdbcAuthorizationMutationLockRepository;
import java.util.List;
import org.junit.jupiter.api.Test;

class AuthorizationMutationLockServiceTest {

    @Test
    void clearingAllProjectRolesFreezesProjectsBeforeUserAndAssignments() {
        JdbcAuthorizationMutationLockRepository repository = mock(
            JdbcAuthorizationMutationLockRepository.class
        );
        when(repository.lockActiveCompanyUsersForUpdate(List.of(9L)))
            .thenReturn(List.of(9L));
        AuthorizationMutationLockService service = new AuthorizationMutationLockService(
            repository
        );

        service.lockProjectRoleChange(9L, List.of(), List.of());

        var ordered = inOrder(repository);
        ordered.verify(repository).lockAllProjectsForShare();
        ordered.verify(repository).lockActiveCompanyUsersForUpdate(List.of(9L));
        ordered.verify(repository).lockAllProjectAssignmentsForUpdate(List.of(9L));
    }

    @Test
    void accountDeletionFreezesProjectsBeforeUserAndAssignments() {
        JdbcAuthorizationMutationLockRepository repository = mock(
            JdbcAuthorizationMutationLockRepository.class
        );
        when(repository.lockUserForUpdate(9L)).thenReturn(true);
        AuthorizationMutationLockService service = new AuthorizationMutationLockService(
            repository
        );

        service.lockAccountDeletion(9L);

        var ordered = inOrder(repository);
        ordered.verify(repository).lockAllProjectsForShare();
        ordered.verify(repository).lockUserForUpdate(9L);
        ordered.verify(repository).lockAllProjectAssignmentsForUpdate(List.of(9L));
    }

    @Test
    void projectRoleGrantUsesCurrentActiveLockResultsForEveryParentRow() {
        JdbcAuthorizationMutationLockRepository repository = mock(
            JdbcAuthorizationMutationLockRepository.class
        );
        when(repository.lockActiveProjectsForShare(List.of(7L)))
            .thenReturn(List.of(7L));
        when(repository.lockActiveCompanyUsersForUpdate(List.of(9L)))
            .thenReturn(List.of(9L));
        when(repository.lockActiveRolesForShare(List.of(3L)))
            .thenReturn(List.of(3L));
        AuthorizationMutationLockService service = new AuthorizationMutationLockService(
            repository
        );

        service.lockProjectRoleGrant(9L, 7L, 3L);

        var ordered = inOrder(repository);
        ordered.verify(repository).lockActiveProjectsForShare(List.of(7L));
        ordered.verify(repository).lockActiveCompanyUsersForUpdate(List.of(9L));
        ordered.verify(repository).lockActiveRolesForShare(List.of(3L));
        ordered.verify(repository).lockProjectAssignmentsForUpdate(
            List.of(9L),
            List.of(7L)
        );
    }
}
