package com.zhuoyu.delivery.collaboration.membership.application;

import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectMembershipRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class ProjectMembershipGuard {

    private final ProjectMembershipRepository membershipRepository;

    public ProjectMembershipGuard(ProjectMembershipRepository membershipRepository) {
        this.membershipRepository = membershipRepository;
    }

    public ProjectMembership requireActive(Long projectId, Long userId) {
        return membershipRepository.findActiveByProjectAndUser(projectId, userId)
            .orElseThrow(() -> new BusinessException(
                "COLLAB_ACTIVE_MEMBERSHIP_REQUIRED",
                "当前项目成员不存在或已失效",
                HttpStatus.NOT_FOUND
            ));
    }
}
