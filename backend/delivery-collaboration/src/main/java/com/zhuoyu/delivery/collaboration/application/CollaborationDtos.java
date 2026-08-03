package com.zhuoyu.delivery.collaboration.application;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;

public final class CollaborationDtos {

    private CollaborationDtos() {
    }

    public record LaunchRequest(
        @NotBlank(message = "target 不能为空") String target,
        Long jobId,
        String conversationId
    ) {
        public LaunchRequest(String target, Long jobId) {
            this(target, jobId, null);
        }
    }

    public record LaunchResponse(
        String launchUrl,
        Instant expiresAt
    ) {
    }

    public record ExchangeRequest(
        @NotBlank(message = "launchId 不能为空") String launchId
    ) {
    }

    public record WorkspaceSessionResponse(
        String sessionToken,
        Long projectId,
        String projectName,
        String roleCode,
        String roleName,
        String targetPath,
        Instant expiresAt
    ) {
    }

    public record BoundWorkspaceResponse(
        Long projectId,
        String projectName,
        String roleCode,
        String roleName,
        String targetPath,
        Instant expiresAt
    ) {
    }

    public record ProjectContextResponse(
        Long projectId,
        String projectCode,
        String projectName,
        String roleCode,
        String roleName,
        List<String> permissions,
        Long defaultViewerJobId,
        List<ProjectReadyModel> readyModels,
        Instant expiresAt,
        boolean archived,
        boolean readOnly
    ) {
    }

    public record ProjectReadyModel(
        Long jobId,
        String fileName
    ) {
    }

    public record ViewerSessionRequest(
        @NotNull(message = "jobId 不能为空") Long jobId
    ) {
    }

    public record ViewerBootstrapResponse(
        String handle,
        Long jobId,
        String fileName,
        String modelAccessAddress,
        String engineStaticBase,
        String viewerTicket,
        Instant expiresAt
    ) {
    }

    public record ViewerSessionGrant(
        ViewerBootstrapResponse bootstrap,
        String cookieValue,
        String cookiePath,
        java.time.Duration maxAge
    ) {
    }
}
