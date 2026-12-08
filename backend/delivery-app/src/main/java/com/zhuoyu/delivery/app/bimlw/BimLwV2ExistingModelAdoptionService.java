package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.datasteward.model.ModelIntegrationRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.ControlledNasRepository;
import com.zhuoyu.delivery.datasteward.revision.FileRevisionApplicationService;
import com.zhuoyu.delivery.datasteward.revision.FileRevisionRepository;
import com.zhuoyu.delivery.datasteward.revision.RevisionObjectRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwMacManualRoute;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy;
import java.time.Clock;
import java.util.Locale;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Adopts an already-objectified IFC/RVT into the canonical file revision and
 * model ledgers. No storage object is copied and no physical location escapes.
 */
@Service
public class BimLwV2ExistingModelAdoptionService {

    private static final String MODEL_MANAGE = "DATA_STEWARD_MODEL_MANAGE";
    private static final String MODEL_VIEW = "BIM:VIEW_LIGHTWEIGHT:PROJECT";

    private final ProjectAccessApplicationService projects;
    private final AuthorizationGateway authorization;
    private final ControlledNasRepository files;
    private final FileRevisionApplicationService revisions;
    private final RevisionObjectRepository revisionObjects;
    private final ModelIntegrationRepository models;
    private final Clock clock;
    private com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy temporaryPreview;
    private BimLwMacManualRoute macRoute;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMacRoute(BimLwMacManualRoute macRoute) {
        this.macRoute = macRoute;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public void setTemporaryPreview(
        com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy temporaryPreview
    ) { this.temporaryPreview = temporaryPreview; }

    public BimLwV2ExistingModelAdoptionService(
        ProjectAccessApplicationService projects,
        AuthorizationGateway authorization,
        ControlledNasRepository files,
        FileRevisionApplicationService revisions,
        RevisionObjectRepository revisionObjects,
        ModelIntegrationRepository models,
        Clock clock
    ) {
        this.projects = projects;
        this.authorization = authorization;
        this.files = files;
        this.revisions = revisions;
        this.revisionObjects = revisionObjects;
        this.models = models;
        this.clock = clock;
    }

    @Transactional
    public AdoptedModel adopt(Long userId, Long projectId, Long fileId) {
        return adopt(userId, projectId, fileId, MODEL_MANAGE);
    }

    @Transactional
    public AdoptedModel adoptForPreview(Long userId, Long projectId, Long fileId) {
        return adopt(userId, projectId, fileId, MODEL_VIEW);
    }

    @Transactional
    public AdoptedModel adoptForTemporaryPreview(long userId,
        com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Source source) {
        if (temporaryPreview == null || !temporaryPreview.isTemporaryProject(source.projectId())
            || temporaryPreview.assess(userId, source, true)
                != com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED) {
            throw new BusinessException("COLLABORATION_PERMISSION_DENIED", "当前临时项目模型不可提交", HttpStatus.FORBIDDEN);
        }
        return adopt(userId, source.projectId(), source.fileId(), null);
    }

    @Transactional
    public AdoptedModel adoptForMacPreview(long userId,
        BimLwV2FileSubmissionService.ExpectedSubmissionSource expected, BimLwMacManualRoute.Target selectedTarget) {
        if (macRoute == null || !macRoute.assignedTo(expected.projectId())) {
            throw queuePaused();
        }
        var lockedTarget = requireMacTarget(macRoute.assess(userId, expected.policySource(), true));
        if (!lockedTarget.equals(selectedTarget)) throw queuePaused();
        AdoptedModel model = adopt(userId, expected.projectId(), expected.fileId(), null);
        if (!expected.matches(model)) throw sourceChanged();
        return model;
    }

    static BimLwMacManualRoute.Target requireMacTarget(BimLwMacManualRoute.Assessment assessment) {
        if (assessment.decision() == BimLwV2TemporaryPreviewPolicy.Decision.ALLOWED && assessment.target() != null) {
            return assessment.target();
        }
        if (assessment.decision() == BimLwV2TemporaryPreviewPolicy.Decision.FORBIDDEN) {
            throw new BusinessException("COLLABORATION_PERMISSION_DENIED", "当前账号无权提交此项目模型", HttpStatus.FORBIDDEN);
        }
        if (assessment.decision() == BimLwV2TemporaryPreviewPolicy.Decision.SOURCE_CHANGED) throw sourceChanged();
        throw queuePaused();
    }

    private static BusinessException sourceChanged() {
        return new BusinessException("BIM_LW_SOURCE_CHANGED", "所选模型版本已变化，请刷新后重新选择", HttpStatus.CONFLICT);
    }

    private static BusinessException queuePaused() {
        return new BusinessException("BIM_LW_QUEUE_PAUSED", "此项目的模型转换队列暂不可用", HttpStatus.CONFLICT);
    }

    @Transactional
    public AdoptedModel adoptForAutomation(
        Long serviceUserId,
        Long projectId,
        Long fileId
    ) {
        return adopt(serviceUserId, projectId, fileId, null);
    }

    private AdoptedModel adopt(
        Long userId,
        Long projectId,
        Long fileId,
        String permissionCode
    ) {
        requirePositive(userId);
        requirePositive(projectId);
        requirePositive(fileId);
        if (permissionCode != null) {
            projects.requireAccessibleProject(userId, projectId);
            authorization.requireAllowed(userId, projectId, permissionCode, "PROJECT");
        }

        ControlledNasRepository.FileRecord file = files.findFileForUpdate(projectId, fileId)
            .orElseThrow(BimLwV2ExistingModelAdoptionService::notFound);
        String format = supportedFormat(file);
        requireCanonicalObject(file);

        FileRevisionRepository.RevisionRecord revision = file.currentRevisionId() == null
            ? createReadyRevision(file, userId)
            : requireCurrentRevision(file);
        RevisionObjectRepository.BindingRecord binding = revisionObjects
            .findCurrent(projectId, fileId, revision.id())
            .orElseThrow(() -> conflict("当前模型版本尚未绑定可读取的对象化文件"));
        if (!Objects.equals(binding.objectVersionId(), file.activeObjectVersionId())) {
            throw conflict("当前模型版本与对象化文件不一致，请先完成版本治理");
        }

        Long modelId = models.ensureProcessingUploadModel(
            projectId,
            fileId,
            modelName(file.originalName()),
            revision.versionLabel(),
            userId
        );
        if (modelId == null || modelId <= 0) {
            throw new BusinessException(
                "BIM_LW_MODEL_BINDING_FAILED",
                "模型身份绑定失败",
                HttpStatus.INTERNAL_SERVER_ERROR
            );
        }
        ModelIntegrationRepository.PublicationResult publication =
            models.publishCurrentReadyRevision(projectId, modelId, userId);
        if (publication.legacy() || !Objects.equals(publication.revisionId(), revision.id())) {
            throw conflict("模型发布版本与当前对象化版本不一致");
        }
        return new AdoptedModel(
            projectId,
            modelId,
            fileId,
            revision.id(),
            binding.id(),
            file.activeObjectVersionId(),
            normalizeChecksum(file.activeObjectChecksum()),
            file.activeObjectSizeBytes(),
            claimableSourceMimeType(
                format,
                file.mimeType(),
                revision.mimeType()
            ),
            format,
            revision.versionLabel()
        );
    }

    private FileRevisionRepository.RevisionRecord createReadyRevision(
        ControlledNasRepository.FileRecord file,
        Long userId
    ) {
        return revisions.finalizeRevision(
            new FileRevisionApplicationService.FinalizeRevisionCommand(
                file.projectId(),
                file.id(),
                file.activeObjectVersionId(),
                sourceSession(file),
                file.originalName(),
                file.mimeType(),
                file.activeObjectSizeBytes(),
                normalizeChecksum(file.activeObjectChecksum()),
                "既有对象化模型接入 BIM-LW V2",
                "READY",
                userId,
                clock.instant()
            )
        );
    }

    private FileRevisionRepository.RevisionRecord requireCurrentRevision(
        ControlledNasRepository.FileRecord file
    ) {
        FileRevisionRepository.RevisionRecord revision = revisions.requireRevision(
            file.projectId(), file.id(), file.currentRevisionId());
        if (!"READY".equalsIgnoreCase(revision.status())
            || !sameChecksum(revision.checksum(), file.activeObjectChecksum())
            || revision.sizeBytes() != file.activeObjectSizeBytes()) {
            throw conflict("当前模型版本与对象化文件不一致，请先完成版本治理");
        }
        return revision;
    }

    private static String sourceSession(ControlledNasRepository.FileRecord file) {
        return "OBJECTIFIED-MODEL:%d:%d:%d".formatted(
            file.projectId(), file.id(), file.activeObjectVersionId());
    }

    private static String supportedFormat(ControlledNasRepository.FileRecord file) {
        String name = file.originalName() == null ? "" : file.originalName().trim().toLowerCase(Locale.ROOT);
        String format = name.endsWith(".ifc") ? "IFC" : name.endsWith(".rvt") ? "RVT" : null;
        if (!"MODEL".equalsIgnoreCase(file.fileKind()) || format == null) {
            throw new BusinessException(
                "BIM_LW_SOURCE_FORMAT_UNSUPPORTED",
                "仅支持已对象化的 IFC 或 RVT 模型",
                HttpStatus.UNPROCESSABLE_ENTITY
            );
        }
        return format;
    }

    private static void requireCanonicalObject(ControlledNasRepository.FileRecord file) {
        if (!file.objectStored()
            || !"MINIO".equalsIgnoreCase(file.objectProvider())
            || file.activeObjectChecksum() == null
            || !normalizeChecksum(file.activeObjectChecksum()).matches("[0-9a-f]{64}")
            || file.activeObjectSizeBytes() == null
            || file.activeObjectSizeBytes() <= 0
            || !"PROCESSED".equalsIgnoreCase(file.processStatus())) {
            throw conflict("模型尚未形成可读取的 MinIO 对象版本");
        }
    }

    private static String modelName(String fileName) {
        String value = fileName.trim();
        int dot = value.lastIndexOf('.');
        return dot > 0 ? value.substring(0, dot) : value;
    }

    private static String normalizeChecksum(String checksum) {
        String normalized = checksum.trim().toLowerCase(Locale.ROOT);
        return normalized.startsWith("sha256:") ? normalized.substring(7) : normalized;
    }

    private static boolean sameChecksum(String left, String right) {
        return left != null && right != null
            && normalizeChecksum(left).equals(normalizeChecksum(right));
    }

    private static String firstText(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) return value.trim();
        }
        return null;
    }

    private static String claimableSourceMimeType(
        String format,
        String fileMimeType,
        String revisionMimeType
    ) {
        if ("IFC".equals(format)) {
            String sourceMimeType = normalizeMimeType(firstText(fileMimeType, revisionMimeType));
            if ("application/ifc".equals(sourceMimeType)
                || "application/x-step".equals(sourceMimeType)
                || "model/ifc".equals(sourceMimeType)) {
                return sourceMimeType;
            }
            return "application/ifc";
        }
        return firstText(fileMimeType, revisionMimeType, "application/octet-stream");
    }

    private static String normalizeMimeType(String mimeType) {
        if (mimeType == null) return null;
        String normalized = mimeType.trim().toLowerCase(Locale.ROOT);
        int parameter = normalized.indexOf(';');
        return parameter < 0 ? normalized : normalized.substring(0, parameter).trim();
    }

    private static void requirePositive(Long value) {
        if (value == null || value <= 0) throw notFound();
    }

    private static BusinessException notFound() {
        return new BusinessException(
            "BIM_LW_SOURCE_NOT_FOUND",
            "模型文件不存在或无权访问",
            HttpStatus.NOT_FOUND
        );
    }

    private static BusinessException conflict(String message) {
        return new BusinessException("BIM_LW_SOURCE_NOT_READY", message, HttpStatus.CONFLICT);
    }

    public record AdoptedModel(
        long projectId,
        long modelId,
        long fileId,
        long revisionId,
        long sourceRevisionObjectId,
        long sourceObjectVersionId,
        String sourceChecksum,
        long sourceSizeBytes,
        String sourceMimeType,
        String format,
        String versionLabel
    ) {
    }
}
