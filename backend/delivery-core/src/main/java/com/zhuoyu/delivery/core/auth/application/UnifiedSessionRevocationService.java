package com.zhuoyu.delivery.core.auth.application;

import com.zhuoyu.delivery.core.auth.repository.JdbcUnifiedSessionRevocationRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;

@Service
public class UnifiedSessionRevocationService {

    private final JdbcUnifiedSessionRevocationRepository repository;

    public UnifiedSessionRevocationService(
        JdbcUnifiedSessionRevocationRepository repository
    ) {
        this.repository = repository;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockAuthorizationChange(Long userId) {
        if (!repository.lockUserForAuthorizationChange(userId)) {
            throw userNotFound();
        }
    }

    @Transactional
    public void revokeAllTerminals(
        Long userId,
        Long operatorId,
        String reason
    ) {
        if (!repository.revokeAllForUser(
            userId,
            operatorId,
            Instant.now(),
            reason
        )) {
            throw userNotFound();
        }
    }

    private static BusinessException userNotFound() {
        return new BusinessException(
            "CORE_USER_NOT_FOUND",
            "员工账号不存在",
            HttpStatus.NOT_FOUND
        );
    }
}
