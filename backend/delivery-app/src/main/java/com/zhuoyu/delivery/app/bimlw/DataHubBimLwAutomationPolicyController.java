package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.AutomationPolicyUpdateRequest;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.AutomationPolicyView;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/core/admin/bim-lw/automation-policy")
public class DataHubBimLwAutomationPolicyController {

    private final SecurityPrincipalAccessor principals;
    private final BimLwV2AutomationPolicyService policies;

    public DataHubBimLwAutomationPolicyController(
        SecurityPrincipalAccessor principals,
        BimLwV2AutomationPolicyService policies
    ) {
        this.principals = principals;
        this.policies = policies;
    }

    @GetMapping
    @Operation(operationId = "readGlobalBimLwAutomationPolicy")
    public ResponseEntity<ApiResponse<AutomationPolicyView>> read() {
        long actor = principals.requireCurrentCompanyPrincipal().userId();
        return noStore(policies.readGlobal(actor));
    }

    @PatchMapping
    @Operation(operationId = "updateGlobalBimLwAutomationPolicy")
    public ResponseEntity<ApiResponse<AutomationPolicyView>> update(
        @RequestBody AutomationPolicyUpdateRequest request,
        @RequestHeader(name = "Idempotency-Key") String idempotencyKey
    ) {
        long actor = principals.requireCurrentCompanyPrincipal().userId();
        return noStore(policies.updateGlobal(actor, request, idempotencyKey));
    }

    private static <T> ResponseEntity<ApiResponse<T>> noStore(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(value));
    }
}
