package com.zhuoyu.delivery.datasteward.revision;

import com.zhuoyu.delivery.datasteward.file.FileResourceRepository;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class RevisionContentAccessService {

    private final FileRevisionRepository revisions;
    private final RevisionObjectBindingService bindings;
    private final FileResourceRepository files;
    private final StorageService storageService;

    public RevisionContentAccessService(
        FileRevisionRepository revisions,
        RevisionObjectBindingService bindings,
        FileResourceRepository files,
        StorageService storageService
    ) {
        this.revisions = revisions;
        this.bindings = bindings;
        this.files = files;
        this.storageService = storageService;
    }

    public FixedContent openRevision(
        Long projectId,
        Long fileId,
        Long revisionId,
        String ticketChecksum
    ) {
        FileRevisionRepository.RevisionRecord revision = revisions.findById(projectId, fileId, revisionId)
            .orElseThrow(() -> new BusinessException("FILE_REVISION_NOT_FOUND",
                "文件业务版本不存在", HttpStatus.NOT_FOUND));
        requireChecksum(ticketChecksum, revision.checksum(), "REVISION_TICKET_CHECKSUM_MISMATCH");
        RevisionObjectBindingService.ResolvedRevisionObject object =
            bindings.resolveCurrent(projectId, fileId, revisionId);
        requireChecksum(ticketChecksum, object.checksum(), "REVISION_OBJECT_CHECKSUM_MISMATCH");
        StorageService.StoredResource resource = storageService.openExactObjectVersion(
            fileId, object.objectVersionId(), ticketChecksum, object.contentType());
        return new FixedContent(projectId, fileId, revisionId, object.objectVersionId(),
            normalizeChecksum(ticketChecksum), resource);
    }

    public FixedContent openLegacy(
        Long projectId,
        Long fileId,
        Long objectVersionId,
        String ticketChecksum
    ) {
        var file = files.findByProjectAndId(projectId, fileId)
            .orElseThrow(() -> new BusinessException("DATA_FILE_NOT_FOUND", "文件资源不存在", HttpStatus.NOT_FOUND));
        StorageService.StoredResource resource = storageService.openExactObjectVersion(
            fileId, objectVersionId, ticketChecksum, file.mimeType());
        return new FixedContent(projectId, fileId, null, objectVersionId,
            normalizeChecksum(ticketChecksum), resource);
    }

    private static void requireChecksum(String expected, String actual, String code) {
        String normalizedExpected = normalizeChecksum(expected);
        String normalizedActual = normalizeChecksum(actual);
        if (normalizedExpected == null || !normalizedExpected.equals(normalizedActual)) {
            throw new BusinessException(code, "访问票据与固定内容校验值不一致", HttpStatus.CONFLICT);
        }
    }

    private static String normalizeChecksum(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return normalized.startsWith("sha256:") ? normalized.substring("sha256:".length()) : normalized;
    }

    public record FixedContent(
        Long projectId,
        Long fileId,
        Long revisionId,
        Long objectVersionId,
        String checksum,
        StorageService.StoredResource resource
    ) {
    }
}
