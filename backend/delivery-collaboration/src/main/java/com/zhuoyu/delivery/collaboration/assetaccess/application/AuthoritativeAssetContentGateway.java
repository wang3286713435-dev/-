package com.zhuoyu.delivery.collaboration.assetaccess.application;

import com.zhuoyu.delivery.collaboration.assetaccess.domain.AssetAccessSession;
import com.zhuoyu.delivery.datasteward.dto.DataStewardDtos.FileResourceResponse;
import com.zhuoyu.delivery.datasteward.file.FileResourceApplicationService;
import com.zhuoyu.delivery.datasteward.revision.FileRevisionApplicationService;
import com.zhuoyu.delivery.datasteward.revision.FileRevisionRepository;
import com.zhuoyu.delivery.datasteward.revision.RevisionContentAccessService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.revision.RevisionPreviewSourceService;
import java.util.Objects;
import java.io.IOException;
import org.springframework.core.io.Resource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class AuthoritativeAssetContentGateway implements AssetContentGateway {

    private final FileResourceApplicationService files;
    private final FileRevisionApplicationService revisions;
    private final RevisionPreviewSourceService currentRevisions;
    private final RevisionContentAccessService content;
    private final ObjectProvider<LegacyAssetSnapshotGateway> legacySnapshots;
    private final NamedParameterJdbcTemplate jdbcTemplate;

    public AuthoritativeAssetContentGateway(
        FileResourceApplicationService files,
        FileRevisionApplicationService revisions,
        RevisionPreviewSourceService currentRevisions,
        RevisionContentAccessService content,
        ObjectProvider<LegacyAssetSnapshotGateway> legacySnapshots,
        NamedParameterJdbcTemplate jdbcTemplate
    ) {
        this.files = files;
        this.revisions = revisions;
        this.currentRevisions = currentRevisions;
        this.content = content;
        this.legacySnapshots = legacySnapshots;
        this.jdbcTemplate = jdbcTemplate;
    }

    private com.zhuoyu.delivery.datasteward.officepreview.OfficePreviewService office;

    @org.springframework.beans.factory.annotation.Autowired
    void configureOffice(ObjectProvider<com.zhuoyu.delivery.datasteward.officepreview.OfficePreviewService> provider) {
        office = provider.getIfAvailable();
    }

    @Override
    public java.util.Optional<Long> prepareOfficePreview(AssetAccessSession.Target target, long userId) {
        if (!(target instanceof AssetAccessSession.RevisionTarget revisionTarget)) return java.util.Optional.empty();
        requireFile(target.projectId(), target.fileId());
        var revision = revisions.requireRevision(target.projectId(), target.fileId(), revisionTarget.revisionId());
        if (!com.zhuoyu.delivery.datasteward.officepreview.OfficePreviewService.supports(revision.originalName())) return java.util.Optional.empty();
        if (office == null) throw new BusinessException("OFFICE_PREVIEW_UNAVAILABLE", "Office预览服务尚未启用。", HttpStatus.SERVICE_UNAVAILABLE);
        return java.util.Optional.of(office.prepare(target.projectId(), target.fileId(), revisionTarget.revisionId(), target.checksum(), userId));
    }

    @Override
    public void retryOfficePreview(AssetAccessSession.Target target, long userId) {
        requireFile(target.projectId(), target.fileId());
        if (office == null || !(target instanceof AssetAccessSession.RevisionTarget revision)) throw resourceNotFound();
        office.retry(target.projectId(), target.fileId(), revision.revisionId(), revision.checksum(), userId);
    }

    @Override
    public OpenedContent openPreview(AssetAccessSession.Target target, Long artifactId) {
        if (artifactId == null) return open(target);
        requireFile(target.projectId(), target.fileId());
        if (office == null || !(target instanceof AssetAccessSession.RevisionTarget revision)) throw resourceNotFound();
        var opened = office.open(artifactId, target.projectId(), target.fileId(), revision.revisionId(), revision.checksum());
        return new OpenedContent(target.projectId(), target.fileId(), "preview.pdf", "application/pdf", opened.contentLength(), opened.resource());
    }

    @Override
    public AssetAccessSession.Target resolveCurrent(Long projectId, Long fileId) {
        FileResourceResponse file = requireFile(projectId, fileId);
        return currentRevisions.resolveCurrent(projectId, fileId)
            .<AssetAccessSession.Target>map(source -> {
                if (!Objects.equals(source.projectId(), projectId)
                    || !Objects.equals(source.fileId(), fileId)
                    || source.revisionId() == null) {
                    throw resourceNotFound();
                }
                return new AssetAccessSession.RevisionTarget(
                    projectId, fileId, source.revisionId(), source.checksum()
                );
            })
            .orElseGet(() -> requireLegacySnapshot(file));
    }

    @Override
    public AssetAccessSession.Target resolveRevision(Long projectId, Long fileId, Long revisionId) {
        requireFile(projectId, fileId);
        FileRevisionRepository.RevisionRecord revision = revisions.requireRevision(
            projectId, fileId, revisionId
        );
        if (!Objects.equals(revision.projectId(), projectId)
            || !Objects.equals(revision.fileId(), fileId)
            || !Objects.equals(revision.id(), revisionId)) {
            throw resourceNotFound();
        }
        return new AssetAccessSession.RevisionTarget(
            projectId, fileId, revision.id(), revision.checksum()
        );
    }

    @Override
    public OpenedContent open(AssetAccessSession.Target target) {
        FileResourceResponse file = requireFile(target.projectId(), target.fileId());
        if (target instanceof AssetAccessSession.RevisionTarget revisionTarget) {
            FileRevisionRepository.RevisionRecord revision = revisions.requireRevision(
                target.projectId(), target.fileId(), revisionTarget.revisionId()
            );
            AssetAccessSession.RevisionTarget authoritativeTarget;
            try {
                authoritativeTarget = new AssetAccessSession.RevisionTarget(
                    revision.projectId(), revision.fileId(), revision.id(), revision.checksum()
                );
            } catch (RuntimeException exception) {
                throw resourceNotFound();
            }
            if (!authoritativeTarget.equals(revisionTarget)) {
                throw resourceNotFound();
            }
            RevisionContentAccessService.FixedContent opened = content.openRevision(
                target.projectId(),
                target.fileId(),
                revisionTarget.revisionId(),
                revisionTarget.checksum()
            );
            verifyOpened(target, opened, revisionTarget.revisionId(), null);
            return openedContent(opened, revision.originalName());
        }
        AssetAccessSession.LegacyTarget legacyTarget = (AssetAccessSession.LegacyTarget) target;
        RevisionContentAccessService.FixedContent opened = content.openLegacy(
            target.projectId(),
            target.fileId(),
            legacyTarget.objectVersionId(),
            legacyTarget.checksum()
        );
        verifyOpened(target, opened, null, legacyTarget.objectVersionId());
        return openedContent(opened, file.originalName());
    }

    @Override
    public boolean isModelAsset(AssetAccessSession.Target target) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(1)
            FROM data_model_integrations model
            JOIN data_file_resources file
              ON file.project_id = model.project_id
             AND file.id = model.model_file_id
             AND file.deleted = 0
             AND file.delete_token = 0
            WHERE model.project_id = :projectId
              AND model.model_file_id = :fileId
              AND model.deleted = 0
              AND model.delete_token = 0
            """, new MapSqlParameterSource()
            .addValue("projectId", target.projectId())
            .addValue("fileId", target.fileId()), Integer.class);
        return count != null && count > 0;
    }

    private FileResourceResponse requireFile(Long projectId, Long fileId) {
        FileResourceResponse file = files.requireFile(projectId, fileId);
        if (file == null
            || !Objects.equals(file.projectId(), projectId)
            || !Objects.equals(file.id(), fileId)) {
            throw resourceNotFound();
        }
        return file;
    }

    private AssetAccessSession.LegacyTarget requireLegacySnapshot(FileResourceResponse file) {
        LegacyAssetSnapshotGateway gateway = legacySnapshots.getIfAvailable();
        if (gateway == null) {
            throw new BusinessException(
                "COLLAB_LEGACY_ASSET_SNAPSHOT_UNAVAILABLE",
                "存量文件固定对象版本能力尚未接入",
                HttpStatus.SERVICE_UNAVAILABLE
            );
        }
        AssetAccessSession.LegacyTarget target = gateway.resolveCurrent(file.projectId(), file.id());
        if (target == null
            || !Objects.equals(target.projectId(), file.projectId())
            || !Objects.equals(target.fileId(), file.id())) {
            throw resourceNotFound();
        }
        return target;
    }

    private static void verifyOpened(
        AssetAccessSession.Target target,
        RevisionContentAccessService.FixedContent opened,
        Long expectedRevisionId,
        Long expectedObjectVersionId
    ) {
        if (opened == null
            || !Objects.equals(opened.projectId(), target.projectId())
            || !Objects.equals(opened.fileId(), target.fileId())
            || !Objects.equals(opened.revisionId(), expectedRevisionId)
            || (expectedObjectVersionId != null
                && !Objects.equals(opened.objectVersionId(), expectedObjectVersionId))
            || !Objects.equals(opened.checksum(), target.checksum())
            || opened.resource() == null) {
            closeQuietly(opened == null || opened.resource() == null
                ? null
                : opened.resource().resource());
            throw resourceNotFound();
        }
    }

    private static void closeQuietly(Resource resource) {
        if (resource == null) {
            return;
        }
        try {
            resource.getInputStream().close();
        } catch (IOException ignored) {
            // The fixed-target mismatch remains the useful client-facing result.
        }
    }

    private static OpenedContent openedContent(
        RevisionContentAccessService.FixedContent opened,
        String fileName
    ) {
        var resource = opened.resource();
        return new OpenedContent(
            opened.projectId(),
            opened.fileId(),
            fileName,
            resource.contentType(),
            resource.contentLength(),
            resource.resource()
        );
    }

    private static BusinessException resourceNotFound() {
        return new BusinessException(
            "COLLAB_RESOURCE_NOT_FOUND",
            "目标资源不存在或已无权访问",
            HttpStatus.NOT_FOUND
        );
    }
}
