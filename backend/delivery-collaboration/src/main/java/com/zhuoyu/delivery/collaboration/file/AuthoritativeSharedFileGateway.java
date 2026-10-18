package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.datasteward.dto.DataStewardDtos.FileResourceResponse;
import com.zhuoyu.delivery.datasteward.file.FileResourceApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.revision.RevisionPreviewSourceService;
import java.util.List;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class AuthoritativeSharedFileGateway implements SharedFileGateway {

    private final FileResourceApplicationService files;
    private final RevisionPreviewSourceService revisions;

    public AuthoritativeSharedFileGateway(
        FileResourceApplicationService files,
        RevisionPreviewSourceService revisions
    ) {
        this.files = files;
        this.revisions = revisions;
    }

    @Override
    public List<FileResource> findByProjectId(Long projectId) {
        return files.list(projectId, null).stream()
            .map(file -> toResource(projectId, file))
            .toList();
    }

    private FileResource toResource(Long requestedProjectId, FileResourceResponse file) {
        if (file == null || !Objects.equals(file.projectId(), requestedProjectId)) {
            throw resourceNotFound();
        }
        Long currentRevisionId = revisions.resolveCurrent(requestedProjectId, file.id())
            .map(source -> verifiedRevisionId(requestedProjectId, file.id(), source))
            .orElse(null);
        return new FileResource(
            file.projectId(),
            file.id(),
            file.originalName(),
            file.fileKind(),
            file.mimeType(),
            file.sizeBytes() == null ? 0L : file.sizeBytes(),
            currentRevisionId
        );
    }

    private static Long verifiedRevisionId(
        Long projectId,
        Long fileId,
        RevisionPreviewSourceService.RevisionPreviewSource source
    ) {
        if (source == null
            || !Objects.equals(source.projectId(), projectId)
            || !Objects.equals(source.fileId(), fileId)
            || source.revisionId() == null) {
            throw resourceNotFound();
        }
        return source.revisionId();
    }

    private static BusinessException resourceNotFound() {
        return new BusinessException(
            "COLLAB_RESOURCE_NOT_FOUND",
            "目标资源不存在或已无权访问",
            HttpStatus.NOT_FOUND
        );
    }
}
