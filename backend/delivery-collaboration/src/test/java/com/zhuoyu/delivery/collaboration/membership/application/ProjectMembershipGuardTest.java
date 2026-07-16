package com.zhuoyu.delivery.collaboration.membership.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectMembershipRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ProjectMembershipGuardTest {

    @Mock
    private ProjectMembershipRepository membershipRepository;

    @Test
    void workspaceGuardRequiresActiveMembershipForExactProjectAndUser() {
        ProjectMembership active = ProjectMembership.activeInternal(61L, 503L, 7L, 7L);
        when(membershipRepository.findActiveByProjectAndUser(503L, 7L)).thenReturn(Optional.of(active));
        when(membershipRepository.findActiveByProjectAndUser(504L, 7L)).thenReturn(Optional.empty());
        var guard = new ProjectMembershipGuard(membershipRepository);

        assertThat(guard.requireActive(503L, 7L)).isEqualTo(active);
        assertThatThrownBy(() -> guard.requireActive(504L, 7L))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("COLLAB_ACTIVE_MEMBERSHIP_REQUIRED")
            );
    }
}
