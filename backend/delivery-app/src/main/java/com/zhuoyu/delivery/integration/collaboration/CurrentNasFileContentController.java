package com.zhuoyu.delivery.integration.collaboration;

import com.zhuoyu.delivery.collaboration.config.CollaborationProperties;
import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.collaboration.file.UnifiedFileQueryService;
import com.zhuoyu.delivery.collaboration.security.CollaborationAssetShareFeatureGate;
import com.zhuoyu.delivery.datasteward.officepreview.OfficePreviewException;
import com.zhuoyu.delivery.datasteward.officepreview.OfficePreviewService;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.nas.CurrentNasFileReadPort;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CurrentNasFileContentController {
    private static final String FILE = "/api/collaboration/projects/{projectId}/files-v2/files/{fileId}";
    private static final Map<String, String> NATIVE_PREVIEW = Map.of(
        "pdf", "application/pdf", "png", "image/png", "jpg", "image/jpeg", "jpeg", "image/jpeg",
        "gif", "image/gif", "webp", "image/webp"
    );
    // Slow storage or clients must not consume all login request threads.
    private final Semaphore deliverySlots = new Semaphore(4);
    private final CollaborationAssetShareFeatureGate featureGate;
    private final UnifiedFileQueryService queries;
    private final DataHubUnifiedFileAccessTargetGatewayAdapter targets;
    private final CurrentNasFileReadPort reader;
    private final ObjectProvider<OfficePreviewService> office;

    public CurrentNasFileContentController(CollaborationProperties properties, UnifiedFileQueryService queries,
        DataHubUnifiedFileAccessTargetGatewayAdapter targets, CurrentNasFileReadPort reader,
        ObjectProvider<OfficePreviewService> office) {
        this.featureGate = new CollaborationAssetShareFeatureGate(properties.isAssetShareEnabled());
        this.queries = queries;
        this.targets = targets;
        this.reader = reader;
        this.office = office;
    }

    @GetMapping(FILE + "/nas-preview")
    public void preview(@PathVariable Long projectId, @PathVariable String fileId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String session,
        HttpServletResponse response) throws IOException {
        deliver(projectId, fileId, session, FileAction.PREVIEW, response);
    }

    @GetMapping(FILE + "/nas-download")
    public void download(@PathVariable Long projectId, @PathVariable String fileId,
        @RequestHeader(name = CollaborationController.SESSION_HEADER, required = false) String session,
        HttpServletResponse response) throws IOException {
        deliver(projectId, fileId, session, FileAction.DOWNLOAD, response);
    }

    private void deliver(Long projectId, String fileId, String session, FileAction action,
        HttpServletResponse response) throws IOException {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "private, no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        featureGate.requireEnabled();
        Runnable authorize = () -> requireAction(projectId, fileId, session, action);
        authorize.run();
        if (!deliverySlots.tryAcquire()) {
            response.setHeader(HttpHeaders.RETRY_AFTER, "3");
            throw new BusinessException("NAS_READ_BUSY", "正在读取其他文件，请稍后重试。", HttpStatus.SERVICE_UNAVAILABLE);
        }
        try {
            long internalId = targets.resolveRegisteredNasFile(projectId, fileId);
            try (var source = action == FileAction.DOWNLOAD
                ? reader.prepareDownload(projectId, internalId, authorize)
                : reader.prepare(projectId, internalId, authorize)) {
                String name = source.fileName();
                String extension = UnifiedFileDeliveryAvailabilityPolicy.extension(name);
                if (action == FileAction.PREVIEW && !extension.isEmpty() && OfficePreviewService.supports(name)) {
                    writeOffice(source, name, extension, authorize, response);
                } else {
                    writeOriginal(source, name, extension, action, response);
                }
            }
        } catch (IOException failure) {
            if (response.isCommitted()) throw failure;
            throw new BusinessException("NAS_CONTENT_UNAVAILABLE", "当前文件暂时无法读取，请稍后重试。", HttpStatus.SERVICE_UNAVAILABLE);
        } finally {
            deliverySlots.release();
        }
    }

    private void requireAction(Long projectId, String fileId, String session, FileAction action) {
        var detail = queries.detail(projectId, session, fileId);
        var access = detail == null ? null : detail.access();
        if (access == null || !Objects.equals(access.projectId(), projectId.toString())
            || access.identity() == null || !Objects.equals(fileId, access.identity().fileId())
            || access.identity().revisionId() != null || !"FILE".equals(access.resourceType())
            || !"ACTIVE".equals(access.lifecycleState()) || !"NAS_READ_ONLY".equals(access.storageState())) {
            throw new BusinessException("FILE_RESOURCE_NOT_FOUND", "文件状态已变化，请刷新文件列表。", HttpStatus.NOT_FOUND);
        }
        if (access.allowedActions() == null || !access.allowedActions().contains(action)) {
            throw new BusinessException("FILE_ACTION_FORBIDDEN", "当前账号不能执行此文件操作。", HttpStatus.FORBIDDEN);
        }
    }

    private void writeOffice(CurrentNasFileReadPort.Prepared source, String name, String extension,
        Runnable authorize, HttpServletResponse response) throws IOException {
        var converter = office.getIfAvailable();
        if (converter == null) {
            throw new BusinessException("OFFICE_PREVIEW_UNAVAILABLE", "Office 预览暂不可用，可下载原文件。",
                HttpStatus.SERVICE_UNAVAILABLE);
        }
        byte[] pdf;
        try (InputStream content = source.openStream()) {
            pdf = converter.renderReadOnlySnapshot(extension, source.sha256(), source.sizeBytes(), content,
                periodicCheck(authorize)).bytes();
        } catch (OfficePreviewException failure) {
            if ("OFFICE_PREVIEW_BUSY".equals(failure.getMessage())) {
                response.setHeader(HttpHeaders.RETRY_AFTER, "3");
                throw new BusinessException("OFFICE_PREVIEW_BUSY", "其他文档正在转换，请稍后重试。",
                    HttpStatus.SERVICE_UNAVAILABLE);
            }
            throw new BusinessException(failure.getMessage(), "当前文档无法生成预览，可下载原文件。", HttpStatus.UNPROCESSABLE_ENTITY);
        }
        source.requireCurrent();
        writeHeaders(response, name.substring(0, name.lastIndexOf('.')) + ".pdf", "application/pdf", pdf.length, true);
        response.getOutputStream().write(pdf);
    }

    private static Runnable periodicCheck(Runnable authorize) {
        // The converter polls while copying each buffer. Recheck permissions periodically
        // during conversion and unconditionally through requireCurrent before sending bytes.
        return new Runnable() {
            long lastCheck = System.nanoTime();
            @Override public void run() {
                long now = System.nanoTime();
                if (now - lastCheck >= Duration.ofSeconds(5).toNanos()) {
                    authorize.run();
                    lastCheck = now;
                }
            }
        };
    }

    private static void writeOriginal(CurrentNasFileReadPort.Prepared source, String name, String extension,
        FileAction action, HttpServletResponse response) throws IOException {
        boolean inline = action == FileAction.PREVIEW;
        String mime = inline ? NATIVE_PREVIEW.get(extension) : "application/octet-stream";
        if (inline && (source.archiveOnly() || mime == null || !mime.equals(source.contentType()))) {
            throw new BusinessException("FILE_PREVIEW_UNSUPPORTED", "该格式仅支持下载。", HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        }
        try (InputStream content = source.openStream()) {
            source.requireCurrent();
            writeHeaders(response, name, mime, source.sizeBytes(), inline);
            content.transferTo(response.getOutputStream());
        }
    }

    private static void writeHeaders(HttpServletResponse response, String name, String mime, long size, boolean inline) {
        String filename = name.replaceAll("[\\p{Cntrl}/\\\\]", "_");
        var disposition = inline ? ContentDisposition.inline() : ContentDisposition.attachment();
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, disposition.filename(filename, StandardCharsets.UTF_8).build().toString());
        response.setHeader("Content-Security-Policy", "sandbox; default-src 'none'");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("Cross-Origin-Resource-Policy", "same-origin");
        response.setContentType(mime);
        response.setContentLengthLong(size);
    }
}
