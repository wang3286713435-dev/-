package com.zhuoyu.delivery.datasteward.stagedupload;

import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository.LogicalDirectoryRecord;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** Resolves browser folder entries against object-backed or projected directory ledger mounts. */
@Service
public class ResumableUploadDirectoryResolver {

    private final LogicalDirectoryRepository directories;

    public ResumableUploadDirectoryResolver(LogicalDirectoryRepository directories) {
        this.directories = directories;
    }

    public LogicalDirectoryRecord resolveTargetDirectory(
        Long projectId,
        Long baseDirectoryId,
        String requestedRelativePath,
        String originalName,
        Long operatorId
    ) {
        LogicalDirectoryRecord current = requireUploadMountDirectory(projectId, baseDirectoryId);
        String relativeParent = relativeParent(requestedRelativePath, originalName);
        if (relativeParent == null) {
            return current;
        }
        for (String segment : relativeParent.split("/")) {
            String nextPath = join(current.relativePath(), segment);
            LogicalDirectoryRecord existing = directories.findActiveByPath(projectId, nextPath).orElse(null);
            if (existing != null) {
                requireExpectedChild(current, existing);
                current = existing;
                continue;
            }
            try {
                Long directoryId = directories.insertDirectory(
                    projectId, current.id(), nextPath, segment, current.relativePath(),
                    0, "LOGICAL_OBJECT", false, operatorId
                );
                current = requireUploadMountDirectory(projectId, directoryId);
            } catch (DataIntegrityViolationException exception) {
                LogicalDirectoryRecord concurrent = directories.findActiveByPath(projectId, nextPath)
                    .orElseThrow(() -> new BusinessException(
                        "UPLOAD_DIRECTORY_INVALID", "目标目录当前不可用", HttpStatus.CONFLICT
                    ));
                requireExpectedChild(current, concurrent);
                current = concurrent;
            }
        }
        return current;
    }

    private LogicalDirectoryRecord requireUploadMountDirectory(Long projectId, Long directoryId) {
        LogicalDirectoryRecord directory = directories.findById(projectId, directoryId)
            .orElseThrow(() -> new BusinessException(
                "UPLOAD_DIRECTORY_INVALID", "目标目录不存在或不属于当前项目", HttpStatus.CONFLICT
            ));
        if (!directory.active() || !uploadMountDirectory(directory)) {
            throw new BusinessException("UPLOAD_DIRECTORY_INVALID", "目标目录当前不可用", HttpStatus.CONFLICT);
        }
        return directory;
    }

    private static void requireExpectedChild(LogicalDirectoryRecord parent, LogicalDirectoryRecord child) {
        if (!child.active() || !uploadMountDirectory(child) || !parent.id().equals(child.parentId())) {
            throw new BusinessException("UPLOAD_DIRECTORY_INVALID", "目标目录层级不一致", HttpStatus.CONFLICT);
        }
    }

    private static boolean uploadMountDirectory(LogicalDirectoryRecord directory) {
        return directory.logicalObjectDirectory() || "LEGACY_NAS".equalsIgnoreCase(directory.directoryMode());
    }

    private static String relativeParent(String requestedRelativePath, String originalName) {
        if (requestedRelativePath == null || requestedRelativePath.isBlank()) {
            return null;
        }
        List<String> segments = List.of(requestedRelativePath.split("/"));
        if (segments.size() < 2 || !originalName.equals(segments.getLast())) {
            throw new BusinessException("UPLOAD_RELATIVE_PATH_INVALID", "上传相对路径与文件名不一致", HttpStatus.BAD_REQUEST);
        }
        for (String segment : segments) {
            if (segment.isBlank() || ".".equals(segment) || "..".equals(segment) || segment.length() > 255) {
                throw new BusinessException("UPLOAD_RELATIVE_PATH_INVALID", "上传相对路径格式不正确", HttpStatus.BAD_REQUEST);
            }
        }
        return String.join("/", segments.subList(0, segments.size() - 1));
    }

    private static String join(String parent, String name) {
        return parent == null || parent.isBlank() ? name : parent + "/" + name;
    }
}
