package com.zhuoyu.delivery.datasteward.maintenance;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("!bim-worker-gateway")
@ConditionalOnProperty(name = "delivery.file-maintenance.enabled", havingValue = "true")
@RequestMapping("/api/data-steward")
public class FileMaintenanceController {
    private final SecurityPrincipalAccessor principals;
    private final FileMaintenanceControlService service;
    public FileMaintenanceController(SecurityPrincipalAccessor principals, FileMaintenanceControlService service) {
        this.principals = principals;
        this.service = service;
    }
    @GetMapping("/file-maintenance")
    public ResponseEntity<ApiResponse<FileMaintenanceControlService.Status>> status() {
        return noStore(service.status(actor()));
    }
    @PostMapping("/file-maintenance:drain")
    public ResponseEntity<ApiResponse<FileMaintenanceControlService.Status>> drain(
        @Valid @RequestBody FileMaintenanceControlService.Command command) {
        return noStore(service.drain(actor(), command));
    }
    @PostMapping("/file-maintenance:resume")
    public ResponseEntity<ApiResponse<FileMaintenanceControlService.Status>> resume(
        @Valid @RequestBody FileMaintenanceControlService.Command command) {
        return noStore(service.resume(actor(), command));
    }
    private long actor() { return principals.requireCurrentPrincipal().userId(); }
    private static <T> ResponseEntity<ApiResponse<T>> noStore(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(value));
    }
}
