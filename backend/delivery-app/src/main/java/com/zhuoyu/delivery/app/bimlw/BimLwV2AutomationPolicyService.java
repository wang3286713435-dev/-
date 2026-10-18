package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.AutomationPolicyScope;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.AutomationPolicyUpdateRequest;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.AutomationPolicyView;
import com.zhuoyu.delivery.visualization.bimlw.automation.BimLwAutomationPolicyRepository;
import com.zhuoyu.delivery.visualization.bimlw.automation.BimLwAutomationPolicyRepository.PolicySnapshot;
import com.zhuoyu.delivery.visualization.bimlw.automation.BimLwAutomationPolicyRepository.UpdateCommand;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Service;

@Service
public class BimLwV2AutomationPolicyService {

    private final BimLwAutomationPolicyRepository policies;
    private final BimLwV2SubmissionProperties safety;
    private final SystemRoleApplicationService systemRoles;

    public BimLwV2AutomationPolicyService(
        BimLwAutomationPolicyRepository policies,
        BimLwV2SubmissionProperties safety,
        SystemRoleApplicationService systemRoles
    ) {
        this.policies = policies;
        this.safety = safety;
        this.systemRoles = systemRoles;
    }

    public AutomationPolicyView read(long projectId, boolean projectOwner) {
        return view(policies.read(projectId), projectOwner
            ? Set.of(AutomationPolicyScope.PROJECT)
            : Set.of());
    }

    public AutomationPolicyView readGlobal(long actorUserId) {
        systemRoles.requireSuperAdmin(actorUserId);
        return view(
            policies.readGlobal(), Set.of(AutomationPolicyScope.GLOBAL)
        );
    }

    public AutomationPolicyView updateProject(
        long actorUserId,
        long projectId,
        AutomationPolicyUpdateRequest request,
        String idempotencyKey
    ) {
        Objects.requireNonNull(request, "request");
        PolicySnapshot updated = policies.updateProject(new UpdateCommand(
            actorUserId, projectId, request.enabled(), request.expectedRowVersion(),
            digestIdempotency("PROJECT", projectId, idempotencyKey), request.reason()
        ));
        return view(updated, Set.of(AutomationPolicyScope.PROJECT));
    }

    public AutomationPolicyView updateGlobal(
        long actorUserId,
        AutomationPolicyUpdateRequest request,
        String idempotencyKey
    ) {
        systemRoles.requireSuperAdmin(actorUserId);
        Objects.requireNonNull(request, "request");
        PolicySnapshot updated = policies.updateGlobal(new UpdateCommand(
            actorUserId, 0L, request.enabled(), request.expectedRowVersion(),
            digestIdempotency("GLOBAL", 0L, idempotencyKey), request.reason()
        ));
        return view(updated, Set.of(AutomationPolicyScope.GLOBAL));
    }

    public boolean autoSubmissionAllowed(long projectId) {
        return safety.isEnabled() && policies.autoClaimAllowed(projectId);
    }

    private AutomationPolicyView view(
        PolicySnapshot snapshot,
        Set<AutomationPolicyScope> scopes
    ) {
        boolean safetyEnabled = safety.isEnabled();
        return new AutomationPolicyView(
            safetyEnabled, snapshot.globalEnabled(), snapshot.projectEnabled(),
            safetyEnabled && snapshot.globalEnabled() && snapshot.projectEnabled(),
            snapshot.globalRowVersion(), snapshot.projectRowVersion(), scopes
        );
    }

    private static String digestIdempotency(String scope, long projectId, String key) {
        if (key == null || key.isBlank() || key.length() > 200) {
            throw new IllegalArgumentException("Idempotency-Key is invalid");
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                ("bim-lw-policy-v1|" + scope + "|" + projectId + "|" + key.trim())
                    .getBytes(StandardCharsets.UTF_8)
            ));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }
}
