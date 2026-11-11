package com.zhuoyu.delivery.shared.contract.workspace;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;

public final class TemporaryWorkspaceDtos {
    public static final List<String> MODEL_UPLOAD_FORMATS = List.of("IFC", "OBJ");
    private TemporaryWorkspaceDtos() {}

    public record TemporaryWorkspaceCreateRequest(@NotBlank @Size(max = 255) String name) {}

    public record TemporaryWorkspace(Long projectId, String projectType, String name, String readiness) {}

    public record TemporaryWorkspaceCreateResult(TemporaryWorkspace workspace, boolean reused) {}

    public record TemporaryWorkspaceCapabilities(String identity,
        boolean canCreateTemporaryWorkspace, List<String> modelUploadFormats) {}

    public record TemporaryWorkspaceEmployee(Long userId, String displayName) {}
}
