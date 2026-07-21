package com.zhuoyu.delivery.datasteward.revision;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RevisionObjectBindingService {

    private final FileRevisionRepository revisions;
    private final RevisionObjectRepository objects;

    public RevisionObjectBindingService(FileRevisionRepository revisions, RevisionObjectRepository objects) {
        this.revisions = revisions;
        this.objects = objects;
    }

    @Transactional
    public RevisionObjectRepository.BindingRecord bindCurrent(
        Long projectId,
        Long fileId,
        Long revisionId,
        Long objectVersionId,
        String expectedChecksum,
        String bindingType,
        Long userId
    ) {
        requirePositive(projectId, "REVISION_PROJECT_REQUIRED", "项目不能为空");
        requirePositive(fileId, "REVISION_FILE_REQUIRED", "文件不能为空");
        requirePositive(revisionId, "REVISION_ID_REQUIRED", "业务版本不能为空");
        requirePositive(objectVersionId, "REVISION_OBJECT_REQUIRED", "对象版本不能为空");
        String checksum = requireText(expectedChecksum, "REVISION_CHECKSUM_REQUIRED", "版本校验值不能为空");

        FileRevisionRepository.RevisionRecord revision = revisions.findById(projectId, fileId, revisionId)
            .orElseThrow(() -> new BusinessException("FILE_REVISION_NOT_FOUND", "文件业务版本不存在", HttpStatus.NOT_FOUND));
        revisions.lockRevision(projectId, fileId, revisionId);

        RevisionObjectRepository.ObjectVersionRecord object = objects.findObjectVersion(fileId, objectVersionId)
            .orElseThrow(() -> new BusinessException("REVISION_OBJECT_NOT_FOUND", "对象副本不存在", HttpStatus.NOT_FOUND));
        if (object.deleted() || !object.active() || !"OBJECT_STORED".equalsIgnoreCase(object.storageState())) {
            throw new BusinessException("REVISION_OBJECT_NOT_READABLE", "对象副本尚不可作为读取来源", HttpStatus.CONFLICT);
        }
        if (!sameChecksum(checksum, revision.checksum()) || !sameChecksum(checksum, object.checksum())) {
            throw new BusinessException("REVISION_OBJECT_CHECKSUM_MISMATCH",
                "对象副本校验值与业务版本不一致", HttpStatus.CONFLICT);
        }

        RevisionObjectRepository.BindingRecord occupied = objects.findByObjectVersion(objectVersionId).orElse(null);
        if (occupied != null && !occupied.revisionId().equals(revisionId)) {
            throw new BusinessException("REVISION_OBJECT_ALREADY_BOUND",
                "对象副本已属于另一个业务版本", HttpStatus.CONFLICT);
        }

        RevisionObjectRepository.BindingRecord current = objects.findCurrent(projectId, fileId, revisionId).orElse(null);
        if (current != null && current.objectVersionId().equals(objectVersionId)) {
            return current;
        }

        RevisionObjectRepository.BindingRecord target = objects.findForRevisionAndObject(
            projectId, fileId, revisionId, objectVersionId).orElse(null);
        objects.retireCurrent(projectId, fileId, revisionId);
        if (target == null) {
            Long bindingId = objects.insert(projectId, fileId, revisionId, objectVersionId,
                normalizeBindingType(bindingType), true, userId);
            target = objects.findForRevisionAndObject(projectId, fileId, revisionId, objectVersionId)
                .orElse(new RevisionObjectRepository.BindingRecord(
                    bindingId, projectId, fileId, revisionId, objectVersionId,
                    normalizeBindingType(bindingType), true, null, null));
        } else {
            objects.activate(target.id());
            target = new RevisionObjectRepository.BindingRecord(
                target.id(), target.projectId(), target.fileId(), target.revisionId(), target.objectVersionId(),
                target.bindingType(), true, target.boundAt(), null);
        }
        return target;
    }

    public ResolvedRevisionObject resolveCurrent(Long projectId, Long fileId, Long revisionId) {
        FileRevisionRepository.RevisionRecord revision = revisions.findById(projectId, fileId, revisionId)
            .orElseThrow(() -> new BusinessException("FILE_REVISION_NOT_FOUND", "文件业务版本不存在", HttpStatus.NOT_FOUND));
        RevisionObjectRepository.BindingRecord binding = objects.findCurrent(projectId, fileId, revisionId)
            .orElseThrow(() -> new BusinessException("REVISION_OBJECT_NOT_BOUND", "业务版本尚无可读对象副本", HttpStatus.CONFLICT));
        RevisionObjectRepository.ObjectVersionRecord object = objects.findObjectVersion(fileId, binding.objectVersionId())
            .orElseThrow(() -> new BusinessException("REVISION_OBJECT_NOT_FOUND", "对象副本不存在", HttpStatus.NOT_FOUND));
        if (!sameChecksum(revision.checksum(), object.checksum())) {
            throw new BusinessException("REVISION_OBJECT_CHECKSUM_MISMATCH",
                "对象副本校验值与业务版本不一致", HttpStatus.CONFLICT);
        }
        return new ResolvedRevisionObject(
            projectId, fileId, revisionId, revision.checksum(), binding.objectVersionId(),
            object.contentType(), object.sizeBytes());
    }

    private static boolean sameChecksum(String left, String right) {
        return left != null && right != null
            && normalizeChecksum(left).equals(normalizeChecksum(right));
    }

    private static String normalizeChecksum(String checksum) {
        String normalized = checksum.trim().toLowerCase(Locale.ROOT);
        return normalized.startsWith("sha256:") ? normalized.substring("sha256:".length()) : normalized;
    }

    private static String normalizeBindingType(String value) {
        return value == null || value.isBlank() ? "UPLOAD_SOURCE" : value.trim().toUpperCase(Locale.ROOT);
    }

    private static String requireText(String value, String code, String message) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(code, message, HttpStatus.BAD_REQUEST);
        }
        return value.trim();
    }

    private static void requirePositive(Long value, String code, String message) {
        if (value == null || value <= 0) {
            throw new BusinessException(code, message, HttpStatus.BAD_REQUEST);
        }
    }

    public record ResolvedRevisionObject(
        Long projectId,
        Long fileId,
        Long revisionId,
        String checksum,
        Long objectVersionId,
        String contentType,
        Long sizeBytes
    ) {
    }
}
