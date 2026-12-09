package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.collaboration.security.CollaborationOriginGuard;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileCommandDtos.UploadPart;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.regex.Pattern;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = OfficeUploadConfiguration.ENABLED, havingValue = "true")
public class OfficeUploadController {

    public static final String GRANT_HEADER = "X-Zhuoyu-Upload-Grant";
    public static final String CHECKSUM_HEADER = "X-Upload-Part-Checksum";
    public static final String CONTENT_TYPE_HEADER = "X-Upload-Content-Type";
    public static final String ISSUE = "/api/collaboration/projects/{projectId}/files-v2/uploads/{sessionId}/office-grants";
    public static final String PART =
        "/api/office-upload/v1/projects/{projectId}/uploads/{sessionId}/entries/{ordinal}/parts/{number}";

    private static final Pattern UUID = Pattern.compile(
        "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    private final OfficeUploadGateway service;
    private final CollaborationOriginGuard origin;

    public OfficeUploadController(OfficeUploadGateway service, CollaborationOriginGuard origin) {
        this.service = service;
        this.origin = origin;
    }

    @PostMapping(ISSUE)
    @Operation(operationId = "issueCollaborationOfficeUploadGrant")
    public ResponseEntity<ApiResponse<OfficeUploadGateway.Grant>> issue(
        @PathVariable String projectId,
        @PathVariable String sessionId,
        HttpServletRequest request
    ) {
        origin.requireExact(request.getHeader(HttpHeaders.ORIGIN));
        return noStore(service.issue(positive(projectId, Long.MAX_VALUE), uploadId(sessionId)));
    }

    @PutMapping(path = PART, consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    @Operation(operationId = "storeOfficeUploadPart")
    public ResponseEntity<ApiResponse<UploadPart>> part(
        @PathVariable String projectId,
        @PathVariable String sessionId,
        @PathVariable String ordinal,
        @PathVariable String number,
        @RequestHeader(name = GRANT_HEADER, required = false) String grant,
        @RequestHeader(name = CHECKSUM_HEADER, required = false) String checksum,
        @RequestHeader(name = CONTENT_TYPE_HEADER, required = false) String contentType,
        HttpServletRequest request
    ) {
        origin.requireExact(request.getHeader(HttpHeaders.ORIGIN));
        long project = positive(projectId, Long.MAX_VALUE);
        String upload = uploadId(sessionId);
        int entry = (int) positive(ordinal, Integer.MAX_VALUE);
        int part = (int) positive(number, Integer.MAX_VALUE);
        try {
            return noStore(service.store(grant, project, upload, entry, part, checksum,
                contentType, request.getContentLengthLong(), request.getInputStream()));
        } catch (IOException exception) {
            throw new BusinessException("UPLOAD_PART_REQUEST_INVALID", "上传分片读取中断", HttpStatus.BAD_REQUEST);
        }
    }

    private static long positive(String text, long max) {
        if (text.matches("[1-9][0-9]{0,18}")) {
            try {
                long value = Long.parseLong(text);
                if (value <= max) {
                    return value;
                }
            } catch (NumberFormatException ignored) {
                // The generic 400 below deliberately does not echo input.
            }
        }
        throw invalidParameters();
    }

    private static String uploadId(String text) {
        if (!UUID.matcher(text).matches()) {
            throw invalidParameters();
        }
        return text;
    }

    private static BusinessException invalidParameters() {
        return new BusinessException("UPLOAD_PART_REQUEST_INVALID", "上传会话或分片编号无效", HttpStatus.BAD_REQUEST);
    }

    private static <T> ResponseEntity<ApiResponse<T>> noStore(T data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(data));
    }
}
