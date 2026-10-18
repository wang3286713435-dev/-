package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileCommandDtos;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.core.io.Resource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class UnifiedFileCommandController {

    private static final String BASE = "/api/collaboration/projects/{projectId}/files-v2";

    private final UnifiedFileCommandService service;

    public UnifiedFileCommandController(UnifiedFileCommandService service) {
        this.service = service;
    }

    @PostMapping(BASE + "/directories")
    public ResponseEntity<ApiResponse<UnifiedFileCommandDtos.CommandResult>> createDirectory(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestHeader("Idempotency-Key") String idempotencyKey,
        @RequestBody UnifiedFileCommandDtos.CreateDirectoryRequest request
    ) {
        return noStore(service.createDirectory(projectId, token, idempotencyKey, request));
    }

    @PatchMapping(BASE + "/directories/{directoryId}/name")
    public ResponseEntity<ApiResponse<UnifiedFileCommandDtos.CommandResult>> renameDirectory(
        @PathVariable Long projectId,
        @PathVariable String directoryId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestBody UnifiedFileCommandDtos.RenameRequest request
    ) {
        return noStore(service.renameDirectory(projectId, token, directoryId, request));
    }

    @PostMapping(BASE + "/directories/{directoryId}:move")
    public ResponseEntity<ApiResponse<UnifiedFileCommandDtos.CommandResult>> moveDirectory(
        @PathVariable Long projectId,
        @PathVariable String directoryId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestBody UnifiedFileCommandDtos.MoveRequest request
    ) {
        return noStore(service.moveDirectory(projectId, token, directoryId, request));
    }

    @PostMapping(BASE + "/directories/{directoryId}:trash")
    public ResponseEntity<ApiResponse<UnifiedFileCommandDtos.CommandResult>> trashDirectory(
        @PathVariable Long projectId,
        @PathVariable String directoryId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestBody UnifiedFileCommandDtos.TrashRequest request
    ) {
        return noStore(service.trashDirectory(projectId, token, directoryId, request));
    }

    @PatchMapping(BASE + "/files/{fileId}/name")
    public ResponseEntity<ApiResponse<UnifiedFileCommandDtos.CommandResult>> renameFile(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestBody UnifiedFileCommandDtos.RenameRequest request
    ) {
        return noStore(service.renameFile(projectId, token, fileId, request));
    }

    @PostMapping(BASE + "/files/{fileId}:move")
    public ResponseEntity<ApiResponse<UnifiedFileCommandDtos.CommandResult>> moveFile(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestBody UnifiedFileCommandDtos.MoveRequest request
    ) {
        return noStore(service.moveFile(projectId, token, fileId, request));
    }

    @PostMapping(BASE + "/files/{fileId}:copy")
    public ResponseEntity<ApiResponse<UnifiedFileCommandDtos.CommandResult>> copyFile(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestHeader("Idempotency-Key") String idempotencyKey,
        @RequestBody UnifiedFileCommandDtos.CopyFileRequest request
    ) {
        return noStore(service.copyFile(projectId, token, fileId, idempotencyKey, request));
    }

    @PostMapping(BASE + "/files/{fileId}:trash")
    public ResponseEntity<ApiResponse<UnifiedFileCommandDtos.CommandResult>> trashFile(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestBody UnifiedFileCommandDtos.TrashRequest request
    ) {
        return noStore(service.trashFile(projectId, token, fileId, request));
    }

    @GetMapping(BASE + "/trash")
    public ResponseEntity<ApiResponse<UnifiedFileCommandDtos.TrashPage>> trash(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestParam(required = false) String cursor,
        @RequestParam(defaultValue = "50") int limit
    ) {
        return noStore(service.trash(projectId, token, cursor, limit));
    }

    @PostMapping(BASE + "/trash/{trashEntryId}:restore")
    public ResponseEntity<ApiResponse<UnifiedFileCommandDtos.CommandResult>> restore(
        @PathVariable Long projectId,
        @PathVariable String trashEntryId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestBody UnifiedFileCommandDtos.RestoreRequest request
    ) {
        return noStore(service.restore(projectId, token, trashEntryId, request));
    }

    @PostMapping(BASE + "/uploads")
    public ResponseEntity<ApiResponse<UnifiedFileCommandDtos.UploadSession>> prepareUpload(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestHeader("Idempotency-Key") String idempotencyKey,
        @RequestBody UnifiedFileCommandDtos.PrepareUploadRequest request
    ) {
        return noStore(service.prepareUpload(projectId, token, idempotencyKey, request));
    }

    @PutMapping(
        path = BASE + "/uploads/{sessionId}/entries/{entryOrdinal}/parts/{partNumber}",
        consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE
    )
    public ResponseEntity<ApiResponse<UnifiedFileCommandDtos.UploadPart>> storeUploadPart(
        @PathVariable Long projectId,
        @PathVariable String sessionId,
        @PathVariable int entryOrdinal,
        @PathVariable int partNumber,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestHeader("X-Upload-Part-Checksum") String checksum,
        @RequestHeader(value = "X-Upload-Content-Type", required = false) String contentType,
        @RequestHeader("Content-Length") long contentLength,
        HttpServletRequest request
    ) {
        return noStore(service.storeUploadPart(
            projectId, token, sessionId, entryOrdinal, partNumber, checksum,
            contentType, contentLength, input(request)
        ));
    }

    @GetMapping(BASE + "/uploads/{sessionId}")
    public ResponseEntity<ApiResponse<UnifiedFileCommandDtos.UploadSession>> uploadSession(
        @PathVariable Long projectId,
        @PathVariable String sessionId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token
    ) {
        return noStore(service.uploadSession(projectId, token, sessionId));
    }

    @PostMapping(BASE + "/uploads/{sessionId}/entries/{entryOrdinal}:finalize")
    public ResponseEntity<ApiResponse<UnifiedFileCommandDtos.UploadEntry>> finalizeUploadEntry(
        @PathVariable Long projectId,
        @PathVariable String sessionId,
        @PathVariable int entryOrdinal,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token
    ) {
        return noStore(service.finalizeUploadEntry(projectId, token, sessionId, entryOrdinal));
    }

    @PostMapping(BASE + "/uploads/{sessionId}/entries/{entryOrdinal}:conflict")
    public ResponseEntity<ApiResponse<UnifiedFileCommandDtos.UploadEntry>> resolveUploadConflict(
        @PathVariable Long projectId,
        @PathVariable String sessionId,
        @PathVariable int entryOrdinal,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestBody UnifiedFileCommandDtos.ConflictDecisionRequest request
    ) {
        return noStore(service.resolveUploadConflict(
            projectId, token, sessionId, entryOrdinal, request
        ));
    }

    @PostMapping(BASE + "/uploads/{sessionId}:{action}")
    public ResponseEntity<ApiResponse<UnifiedFileCommandDtos.UploadSession>> changeUploadState(
        @PathVariable Long projectId,
        @PathVariable String sessionId,
        @PathVariable String action,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token
    ) {
        return noStore(service.changeUploadState(
            projectId, token, sessionId, action.toUpperCase()
        ));
    }

    @GetMapping(BASE + "/changes")
    public ResponseEntity<ApiResponse<UnifiedFileCommandDtos.ProjectChanges>> changes(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestParam(required = false) String afterCursor,
        @RequestParam(defaultValue = "50") int limit
    ) {
        return noStore(service.changes(projectId, token, afterCursor, limit));
    }

    @GetMapping(BASE + "/files/{fileId}/versions")
    public ResponseEntity<ApiResponse<UnifiedFileCommandDtos.FileVersionPage>> versions(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token
    ) {
        return noStore(service.versions(projectId, token, fileId));
    }

    @PostMapping(BASE + "/files/{fileId}/versions/uploads")
    public ResponseEntity<ApiResponse<UnifiedFileCommandDtos.UploadSession>> prepareVersionUpload(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestHeader("Idempotency-Key") String idempotencyKey,
        @RequestBody UnifiedFileCommandDtos.PrepareVersionUploadRequest request
    ) {
        return noStore(service.prepareVersionUpload(
            projectId, token, fileId, idempotencyKey, request
        ));
    }

    @PostMapping(BASE + "/files/{fileId}/revisions/{revisionId}:switch-current")
    public ResponseEntity<ApiResponse<UnifiedFileCommandDtos.CommandResult>> switchCurrentVersion(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @PathVariable String revisionId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestBody UnifiedFileCommandDtos.SwitchCurrentVersionRequest request
    ) {
        return noStore(service.switchCurrentVersion(
            projectId, token, fileId, revisionId, request
        ));
    }

    @PostMapping(BASE + "/directories/{directoryId}:copy")
    public ResponseEntity<ApiResponse<UnifiedFileCommandDtos.FileTask>> copyDirectory(
        @PathVariable Long projectId,
        @PathVariable String directoryId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestHeader("Idempotency-Key") String idempotencyKey,
        @RequestBody UnifiedFileCommandDtos.DirectoryCopyRequest request
    ) {
        return noStore(service.copyDirectory(
            projectId, token, directoryId, idempotencyKey, request
        ));
    }

    @PostMapping(BASE + "/batch")
    public ResponseEntity<ApiResponse<UnifiedFileCommandDtos.BatchCommandResult>> batch(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestHeader("Idempotency-Key") String idempotencyKey,
        @RequestBody UnifiedFileCommandDtos.BatchCommandRequest request
    ) {
        return noStore(service.batch(projectId, token, idempotencyKey, request));
    }

    @PostMapping(BASE + "/zip-tasks")
    public ResponseEntity<ApiResponse<UnifiedFileCommandDtos.FileTask>> prepareZip(
        @PathVariable Long projectId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestHeader("Idempotency-Key") String idempotencyKey,
        @RequestBody UnifiedFileCommandDtos.ZipPrepareRequest request
    ) {
        return noStore(service.prepareZip(projectId, token, idempotencyKey, request));
    }

    @GetMapping(BASE + "/tasks/{taskId}")
    public ResponseEntity<ApiResponse<UnifiedFileCommandDtos.FileTask>> task(
        @PathVariable Long projectId,
        @PathVariable String taskId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token
    ) {
        return noStore(service.task(projectId, token, taskId));
    }

    @PostMapping(BASE + "/tasks/{taskId}:cancel")
    public ResponseEntity<ApiResponse<UnifiedFileCommandDtos.FileTask>> cancelTask(
        @PathVariable Long projectId,
        @PathVariable String taskId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestBody UnifiedFileCommandDtos.CancelTaskRequest request
    ) {
        return noStore(service.cancelTask(projectId, token, taskId, request));
    }

    @PostMapping(BASE + "/zip-tasks/{taskId}/download-tickets")
    public ResponseEntity<ApiResponse<UnifiedFileCommandDtos.ZipDownloadTicket>> zipDownloadTicket(
        @PathVariable Long projectId,
        @PathVariable String taskId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token
    ) {
        return noStore(service.zipDownloadTicket(projectId, token, taskId));
    }

    @GetMapping(BASE + "/zip-content/{ticket}")
    public ResponseEntity<Resource> zipContent(
        @PathVariable Long projectId,
        @PathVariable String ticket,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String token,
        @RequestHeader(name = HttpHeaders.RANGE, required = false) String rangeHeader
    ) {
        UnifiedFileCommandGateway.ZipContent content = service.openZipContent(
            projectId, token, ticket, rangeHeader
        );
        HttpHeaders headers = new HttpHeaders();
        headers.setCacheControl(CacheControl.noStore());
        headers.set(HttpHeaders.ACCEPT_RANGES, "bytes");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.attachment()
                .filename("project-files.zip", StandardCharsets.UTF_8)
                .build()
                .toString()
        );
        if (content.partial()) {
            headers.set(
                HttpHeaders.CONTENT_RANGE,
                "bytes " + content.offset() + "-"
                    + (content.offset() + content.length() - 1L) + "/" + content.totalLength()
            );
        }
        return ResponseEntity.status(
                content.partial() ? HttpStatus.PARTIAL_CONTENT : HttpStatus.OK
            )
            .headers(headers)
            .contentType(MediaType.parseMediaType(content.contentType()))
            .contentLength(content.length())
            .body(content.resource());
    }

    private static InputStream input(HttpServletRequest request) {
        try {
            return request.getInputStream();
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to read upload part", exception);
        }
    }

    private static <T> ResponseEntity<ApiResponse<T>> noStore(T value) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(value));
    }
}
