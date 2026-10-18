package com.zhuoyu.delivery.datasteward.stagedupload;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import java.io.InputStream;
import java.util.List;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/data-steward/projects/{projectId}/uploads")
public class ResumableUploadController {

    private final SecurityPrincipalAccessor principals;
    private final ResumableUploadFacade uploads;

    public ResumableUploadController(
        SecurityPrincipalAccessor principals,
        ResumableUploadFacade uploads
    ) {
        this.principals = principals;
        this.uploads = uploads;
    }

    @PostMapping
    public ApiResponse<ResumableUploadFacade.UploadSessionView> prepare(
        @PathVariable Long projectId,
        @RequestBody PrepareUploadRequest request
    ) {
        return ApiResponse.success(uploads.prepare(new ResumableUploadFacade.PrepareRequest(
            principals.requireCurrentPrincipal().userId(), projectId, request.idempotencyKey(),
            request.entries().stream().map(entry -> new ResumableUploadFacade.PrepareEntryRequest(
                entry.targetDirectoryId(), entry.requestedRelativePath(), entry.originalName(), entry.contentType(),
                entry.declaredSizeBytes(), entry.declaredChecksum()
            )).toList()
        )));
    }

    @PutMapping(path = "/{sessionId}/entries/{entryOrdinal}/parts/{partNumber}",
        consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public ApiResponse<ResumableUploadFacade.UploadPartView> storePart(
        @PathVariable Long projectId,
        @PathVariable String sessionId,
        @PathVariable int entryOrdinal,
        @PathVariable int partNumber,
        @RequestHeader("X-Upload-Part-Checksum") String checksum,
        @RequestHeader(value = "X-Upload-Content-Type", required = false) String originalContentType,
        @RequestHeader("Content-Length") long contentLength,
        HttpServletRequest request
    ) {
        return ApiResponse.success(uploads.storePart(new ResumableUploadFacade.StorePartRequest(
            principals.requireCurrentPrincipal().userId(), projectId, sessionId, entryOrdinal, partNumber,
            checksum, originalContentType, contentLength
        ), requestInputStream(request)));
    }

    @GetMapping("/{sessionId}")
    public ApiResponse<ResumableUploadFacade.UploadSessionView> readSession(
        @PathVariable Long projectId,
        @PathVariable String sessionId
    ) {
        return ApiResponse.success(uploads.readSession(new ResumableUploadFacade.ReadSessionRequest(
            principals.requireCurrentPrincipal().userId(), projectId, sessionId
        )));
    }

    @PostMapping("/upload-targets:resolve")
    public ApiResponse<ResumableUploadFacade.UploadTargetView> resolveTarget(
        @PathVariable Long projectId,
        @RequestBody ResolveTargetRequest request
    ) {
        return ApiResponse.success(uploads.resolveDataHubTarget(new ResumableUploadFacade.ResolveTargetRequest(
            principals.requireCurrentPrincipal().userId(), projectId, request.directoryPath()
        )));
    }

    @PostMapping("/{sessionId}/entries/{entryOrdinal}:finalize")
    public ApiResponse<ResumableUploadFacade.UploadEntryView> finalizeEntry(
        @PathVariable Long projectId,
        @PathVariable String sessionId,
        @PathVariable int entryOrdinal
    ) {
        return ApiResponse.success(uploads.finalizeEntry(new ResumableUploadFacade.FinalizeEntryRequest(
            principals.requireCurrentPrincipal().userId(), projectId, sessionId, entryOrdinal
        )));
    }

    @PostMapping("/{sessionId}/entries/{entryOrdinal}:conflict")
    public ApiResponse<ResumableUploadFacade.UploadEntryView> resolveConflict(
        @PathVariable Long projectId,
        @PathVariable String sessionId,
        @PathVariable int entryOrdinal,
        @RequestBody ConflictDecisionRequest request
    ) {
        return ApiResponse.success(uploads.resolveConflict(new ResumableUploadFacade.ConflictDecisionRequest(
            principals.requireCurrentPrincipal().userId(), projectId, sessionId, entryOrdinal, request.action()
        )));
    }

    @PostMapping("/{sessionId}:pause")
    public ApiResponse<ResumableUploadFacade.UploadSessionView> pause(
        @PathVariable Long projectId,
        @PathVariable String sessionId
    ) {
        return changeState(projectId, sessionId, "PAUSE");
    }

    @PostMapping("/{sessionId}:resume")
    public ApiResponse<ResumableUploadFacade.UploadSessionView> resume(
        @PathVariable Long projectId,
        @PathVariable String sessionId
    ) {
        return changeState(projectId, sessionId, "RESUME");
    }

    @PostMapping("/{sessionId}:cancel")
    public ApiResponse<ResumableUploadFacade.UploadSessionView> cancel(
        @PathVariable Long projectId,
        @PathVariable String sessionId
    ) {
        return changeState(projectId, sessionId, "CANCEL");
    }

    private ApiResponse<ResumableUploadFacade.UploadSessionView> changeState(
        Long projectId,
        String sessionId,
        String action
    ) {
        return ApiResponse.success(uploads.changeSessionState(new ResumableUploadFacade.ChangeSessionStateRequest(
            principals.requireCurrentPrincipal().userId(), projectId, sessionId, action
        )));
    }

    private static InputStream requestInputStream(HttpServletRequest request) {
        try {
            return request.getInputStream();
        } catch (java.io.IOException exception) {
            throw new IllegalStateException("Unable to read upload part", exception);
        }
    }

    public record PrepareUploadRequest(String idempotencyKey, List<PrepareUploadEntryRequest> entries) {
    }

    public record PrepareUploadEntryRequest(
        String targetDirectoryId,
        String requestedRelativePath,
        String originalName,
        String contentType,
        long declaredSizeBytes,
        String declaredChecksum
    ) {
    }

    public record ConflictDecisionRequest(String action) {
    }

    public record ResolveTargetRequest(String directoryPath) {
    }
}
