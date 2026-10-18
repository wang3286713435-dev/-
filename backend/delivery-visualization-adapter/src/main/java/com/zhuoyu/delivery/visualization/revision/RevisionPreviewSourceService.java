package com.zhuoyu.delivery.visualization.revision;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class RevisionPreviewSourceService {

    private final RevisionPreviewSourceRepository repository;

    public RevisionPreviewSourceService(RevisionPreviewSourceRepository repository) {
        this.repository = repository;
    }

    public Optional<RevisionPreviewSource> resolveCurrent(Long projectId, Long fileId) {
        RevisionPreviewSourceRepository.RevisionSourceState state = repository
            .findCurrentState(projectId, fileId)
            .orElse(null);
        if (state == null || state.revisionId() == null) {
            return Optional.empty();
        }
        return Optional.of(requireReady(state));
    }

    public RevisionPreviewSource requireFixed(
        Long projectId,
        Long fileId,
        Long revisionId,
        Long objectVersionId
    ) {
        RevisionPreviewSourceRepository.RevisionSourceState state = repository
            .findFixedState(projectId, fileId, revisionId, objectVersionId)
            .orElseThrow(() -> new BusinessException("VIEWER_REVISION_SOURCE_MISMATCH",
                "Viewer 任务与文件业务版本不匹配", HttpStatus.CONFLICT));
        return requireReady(state);
    }

    private RevisionPreviewSource requireReady(RevisionPreviewSourceRepository.RevisionSourceState state) {
        if (!"READY".equalsIgnoreCase(state.revisionStatus())) {
            throw new BusinessException("VIEWER_REVISION_NOT_READY",
                "文件业务版本尚未准备完成", HttpStatus.PRECONDITION_FAILED);
        }
        if (state.objectVersionId() == null || state.storageObjectId() == null
            || state.objectVersionDeleted() || state.storageObjectDeleted()
            || !"OBJECT_STORED".equalsIgnoreCase(state.storageState())) {
            throw new BusinessException("VIEWER_REVISION_OBJECT_NOT_READY",
                "文件业务版本尚无可用对象副本", HttpStatus.PRECONDITION_FAILED);
        }
        String revisionChecksum = normalizeChecksum(state.revisionChecksum());
        String objectChecksum = normalizeChecksum(state.objectChecksum());
        if (revisionChecksum == null || !revisionChecksum.equals(objectChecksum)) {
            throw new BusinessException("VIEWER_REVISION_CHECKSUM_MISMATCH",
                "Viewer 源对象与文件业务版本校验值不一致", HttpStatus.CONFLICT);
        }
        return new RevisionPreviewSource(
            state.projectId(), state.fileId(), state.revisionId(), state.objectVersionId(),
            state.storageObjectId(), revisionChecksum, state.contentType(), state.sizeBytes(),
            state.lastVerifiedAt());
    }

    private static String normalizeChecksum(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return normalized.startsWith("sha256:") ? normalized.substring("sha256:".length()) : normalized;
    }

    public record RevisionPreviewSource(
        Long projectId,
        Long fileId,
        Long revisionId,
        Long objectVersionId,
        Long storageObjectId,
        String checksum,
        String contentType,
        Long sizeBytes,
        Instant lastVerifiedAt
    ) {
    }
}
