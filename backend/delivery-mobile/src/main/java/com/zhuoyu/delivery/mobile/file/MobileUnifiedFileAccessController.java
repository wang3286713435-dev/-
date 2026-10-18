package com.zhuoyu.delivery.mobile.file;

import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class MobileUnifiedFileAccessController {

    private final MobileUnifiedFileAccessService service;
    private final MobilePrincipalAccessor principals;

    public MobileUnifiedFileAccessController(
        MobileUnifiedFileAccessService service,
        MobilePrincipalAccessor principals
    ) {
        this.service = service;
        this.principals = principals;
    }

    @PostMapping(MobileUnifiedFileRoutes.CURRENT_PREVIEW_TICKET)
    public ResponseEntity<ApiResponse<UnifiedFileDtos.FileAccessTicket>> previewCurrent(
        @PathVariable Long projectId,
        @PathVariable String fileId
    ) {
        return ticketResponse(service.issueCurrent(
            principals.requireCurrent(),
            projectId,
            fileId,
            FileAction.PREVIEW
        ));
    }

    @PostMapping(MobileUnifiedFileRoutes.CURRENT_DOWNLOAD_TICKET)
    public ResponseEntity<ApiResponse<UnifiedFileDtos.FileAccessTicket>> downloadCurrent(
        @PathVariable Long projectId,
        @PathVariable String fileId
    ) {
        return ticketResponse(service.issueCurrent(
            principals.requireCurrent(),
            projectId,
            fileId,
            FileAction.DOWNLOAD
        ));
    }

    @PostMapping(MobileUnifiedFileRoutes.REVISION_PREVIEW_TICKET)
    public ResponseEntity<ApiResponse<UnifiedFileDtos.FileAccessTicket>> previewRevision(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @PathVariable String revisionId
    ) {
        return ticketResponse(service.issueRevision(
            principals.requireCurrent(),
            projectId,
            fileId,
            revisionId,
            FileAction.PREVIEW
        ));
    }

    @PostMapping(MobileUnifiedFileRoutes.REVISION_DOWNLOAD_TICKET)
    public ResponseEntity<ApiResponse<UnifiedFileDtos.FileAccessTicket>> downloadRevision(
        @PathVariable Long projectId,
        @PathVariable String fileId,
        @PathVariable String revisionId
    ) {
        return ticketResponse(service.issueRevision(
            principals.requireCurrent(),
            projectId,
            fileId,
            revisionId,
            FileAction.DOWNLOAD
        ));
    }

    @GetMapping(MobileUnifiedFileRoutes.CONTENT)
    public ResponseEntity<Resource> open(
        @PathVariable String ticket,
        @RequestHeader(name = HttpHeaders.RANGE, required = false) String rangeHeader
    ) {
        MobileUnifiedFileAccessService.AuthorizedContent content =
            service.open(principals.requireCurrent(), ticket);
        HttpHeaders headers = contentHeaders(content);
        if (rangeHeader == null || rangeHeader.isBlank()) {
            return ResponseEntity.ok()
                .headers(headers)
                .contentType(MediaType.parseMediaType(content.contentType()))
                .contentLength(content.contentLength())
                .body(content.resource());
        }
        ByteRange range = parseSingleRange(rangeHeader, content.contentLength());
        if (range == null) {
            closeQuietly(content.resource());
            headers.set(HttpHeaders.CONTENT_RANGE, "bytes */" + content.contentLength());
            return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                .headers(headers)
                .contentType(MediaType.parseMediaType(content.contentType()))
                .contentLength(0)
                .body(new ByteArrayResource(new byte[0]));
        }
        headers.set(
            HttpHeaders.CONTENT_RANGE,
            "bytes " + range.start() + "-" + range.end() + "/" + content.contentLength()
        );
        return ResponseEntity.status(HttpStatus.PARTIAL_CONTENT)
            .headers(headers)
            .contentType(MediaType.parseMediaType(content.contentType()))
            .contentLength(range.length())
            .body(rangeResource(content.resource(), range));
    }

    private static ResponseEntity<ApiResponse<UnifiedFileDtos.FileAccessTicket>> ticketResponse(
        UnifiedFileDtos.FileAccessTicket ticket
    ) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .header("X-Content-Type-Options", "nosniff")
            .body(ApiResponse.success(ticket));
    }

    private static HttpHeaders contentHeaders(
        MobileUnifiedFileAccessService.AuthorizedContent content
    ) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.builder(content.dispositionType())
                .filename(content.fileName(), StandardCharsets.UTF_8)
                .build()
                .toString()
        );
        headers.set(HttpHeaders.ACCEPT_RANGES, "bytes");
        headers.set("X-Accel-Buffering", "no");
        headers.set(HttpHeaders.CACHE_CONTROL, "no-store, no-cache, max-age=0, must-revalidate");
        headers.set(HttpHeaders.PRAGMA, "no-cache");
        headers.set(HttpHeaders.EXPIRES, "0");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Referrer-Policy", "no-referrer");
        headers.set("Cross-Origin-Resource-Policy", "same-origin");
        headers.set(
            "Content-Security-Policy",
            "sandbox; default-src 'none'; base-uri 'none'; form-action 'none'"
        );
        return headers;
    }

    private static ByteRange parseSingleRange(String rangeHeader, long contentLength) {
        if (contentLength <= 0 || !rangeHeader.startsWith("bytes=") || rangeHeader.contains(",")) {
            return null;
        }
        String value = rangeHeader.substring("bytes=".length()).trim();
        if (value.isBlank()) {
            return null;
        }
        try {
            long start;
            long end;
            if (value.startsWith("-")) {
                long suffixLength = Long.parseLong(value.substring(1));
                if (suffixLength <= 0) {
                    return null;
                }
                start = Math.max(0, contentLength - suffixLength);
                end = contentLength - 1;
            } else {
                String[] parts = value.split("-", 2);
                start = Long.parseLong(parts[0]);
                end = parts.length == 2 && !parts[1].isBlank()
                    ? Long.parseLong(parts[1])
                    : contentLength - 1;
                end = Math.min(end, contentLength - 1);
            }
            if (start < 0 || start >= contentLength || end < start) {
                return null;
            }
            return new ByteRange(start, end);
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private static Resource rangeResource(Resource source, ByteRange range) {
        InputStream input = null;
        try {
            input = source.getInputStream();
            input.skipNBytes(range.start());
            return new InputStreamResource(new BoundedInputStream(input, range.length()));
        } catch (IOException exception) {
            closeQuietly(input);
            throw new BusinessException(
                "MOBILE_FILE_RANGE_NOT_READABLE",
                "文件分段读取失败，请稍后重试",
                HttpStatus.PRECONDITION_FAILED
            );
        }
    }

    private static void closeQuietly(Resource resource) {
        if (resource == null) {
            return;
        }
        try {
            closeQuietly(resource.getInputStream());
        } catch (IOException ignored) {
            // Best-effort close for a rejected Range request.
        }
    }

    private static void closeQuietly(InputStream input) {
        if (input == null) {
            return;
        }
        try {
            input.close();
        } catch (IOException ignored) {
            // The original read failure remains the useful error.
        }
    }

    private record ByteRange(long start, long end) {
        long length() {
            return end - start + 1;
        }
    }

    private static final class BoundedInputStream extends InputStream {
        private final InputStream delegate;
        private long remaining;

        private BoundedInputStream(InputStream delegate, long remaining) {
            this.delegate = delegate;
            this.remaining = remaining;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) {
                return -1;
            }
            int value = delegate.read();
            if (value != -1) {
                remaining--;
            }
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (remaining <= 0) {
                return -1;
            }
            int allowed = (int) Math.min(length, remaining);
            int read = delegate.read(buffer, offset, allowed);
            if (read > 0) {
                remaining -= read;
            }
            return read;
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }
    }
}
