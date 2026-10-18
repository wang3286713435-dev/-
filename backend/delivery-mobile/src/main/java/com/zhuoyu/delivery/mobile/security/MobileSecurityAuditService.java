package com.zhuoyu.delivery.mobile.security;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MobileSecurityAuditService {

    private final AuditLogApplicationService audit;

    public MobileSecurityAuditService(AuditLogApplicationService audit) {
        this.audit = audit;
    }

    @Transactional
    public void recordSuccess(
        MobileRequestGuard.Operation operation,
        String credentialDigest,
        Long operatorId,
        Long projectId
    ) {
        record(operation, credentialDigest, operatorId, projectId, Map.of("outcome", "SUCCESS"));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordFailure(
        MobileRequestGuard.Operation operation,
        String credentialDigest,
        Long operatorId,
        String outcome,
        String failureCode
    ) {
        record(
            operation,
            credentialDigest,
            operatorId,
            null,
            Map.of("outcome", outcome, "failureCode", failureCode)
        );
    }

    private void record(
        MobileRequestGuard.Operation operation,
        String credentialDigest,
        Long operatorId,
        Long projectId,
        Map<String, Object> details
    ) {
        audit.record(
            projectId,
            "mobile",
            "mobile.security." + operation.name().toLowerCase(),
            "MOBILE_AUTH_ATTEMPT",
            credentialDigest.substring(0, Math.min(16, credentialDigest.length())),
            operatorId,
            details
        );
    }
}
