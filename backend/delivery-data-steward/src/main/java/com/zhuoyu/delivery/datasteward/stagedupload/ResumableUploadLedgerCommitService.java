package com.zhuoyu.delivery.datasteward.stagedupload;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.datasteward.asset.application.EventApplicationService;
import com.zhuoyu.delivery.datasteward.nas.repository.ControlledNasRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository.LogicalDirectoryRecord;
import com.zhuoyu.delivery.datasteward.revision.FileRevisionApplicationService;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Publishes an already scanned upload into the authoritative file and revision ledger. */
@Service
public class ResumableUploadLedgerCommitService {

    private static final String MODULE_CODE = "data-steward";
    private TemporaryModelUploadPolicy temporaryModelUploads;

    @org.springframework.beans.factory.annotation.Autowired
    public void setTemporaryModelUploads(TemporaryModelUploadPolicy policy) { temporaryModelUploads = policy; }

    private final ProjectAccessApplicationService projectAccess;
    private final AuthorizationGateway authorization;
    private final ResumableUploadSessionRepository uploads;
    private final ResumableUploadDirectoryResolver directoryResolver;
    private final ControlledNasRepository files;
    private final FileRevisionApplicationService revisions;
    private final EventApplicationService events;
    private final AuditLogApplicationService audit;
    private final ResumableUploadModelRoutingService modelRouting;
    private final ObjectMapper objectMapper;

    public ResumableUploadLedgerCommitService(
        ProjectAccessApplicationService projectAccess,
        AuthorizationGateway authorization,
        ResumableUploadSessionRepository uploads,
        ResumableUploadDirectoryResolver directoryResolver,
        ControlledNasRepository files,
        FileRevisionApplicationService revisions,
        EventApplicationService events,
        AuditLogApplicationService audit,
        ResumableUploadModelRoutingService modelRouting
    ) {
        this.projectAccess = projectAccess;
        this.authorization = authorization;
        this.uploads = uploads;
        this.directoryResolver = directoryResolver;
        this.files = files;
        this.revisions = revisions;
        this.events = events;
        this.audit = audit;
        this.modelRouting = modelRouting;
        objectMapper = new ObjectMapper();
    }

    @Transactional
    public CommitResult commit(CommitCommand command) {
        requireCommand(command);
        projectAccess.requireAccessibleProject(command.userId(), command.projectId());
        ResumableUploadSessionRepository.CommitClaim claim = uploads.claimForCommit(
            command.projectId(), command.userId(), command.sessionId(), command.entryId(), command.now()
        );
        boolean temporary = temporaryModelUploads != null && temporaryModelUploads.isTemporary(command.projectId());
        boolean explicitVersion = "CREATE_REVISION".equals(claim.target().uploadIntent());
        authorization.requireAllowed(
            command.userId(), command.projectId(),
            (explicitVersion ? FileAction.UPLOAD_VERSION : FileAction.UPLOAD).permissionCode(),
            "PROJECT"
        );
        var qualification = !temporary && "ifc".equals(TemporaryModelUploadPolicy.extension(claim.target().originalName()))
            ? uploads.lockOrdinaryIfcQualification(claim) : java.util.Optional.<ResumableUploadSessionRepository.OrdinaryIfcQualification>empty();
        boolean qualifiedIfc = qualification.isPresent();
        boolean model = qualifiedIfc || isModel(claim.target().originalName(), claim.target().declaredContentType());
        LogicalDirectoryRecord directory = directoryResolver.resolveTargetDirectory(
            command.projectId(), claim.target().targetDirectoryId(), claim.target().requestedRelativePath(),
            claim.target().originalName(), command.userId()
        );
        var existing = files.findActiveFileByDirectoryAndName(
            command.projectId(), directory.id(), claim.target().originalName()
        );
        Long fileId;
        boolean overwriting = existing.isPresent();
        if (explicitVersion) {
            ControlledNasRepository.FileRecord target = existing
                .filter(value -> Objects.equals(value.id(), claim.conflictFileId()))
                // Validate the latest row under the same transaction as the revision append.
                .flatMap(value -> files.findFileForUpdate(command.projectId(), value.id()))
                .filter(value -> Objects.equals(value.logicalDirectoryId(), directory.id()))
                .filter(value -> Objects.equals(value.originalName(), claim.target().originalName()))
                .filter(value -> !"MODEL".equalsIgnoreCase(value.fileKind())
                    || (temporary && ("ifc".equals(TemporaryModelUploadPolicy.extension(value.originalName()))
                        || "obj".equals(TemporaryModelUploadPolicy.extension(value.originalName())))))
                .filter(value -> Objects.equals(
                    value.rowVersion(), claim.target().expectedTargetFileRowVersion()
                ))
                .orElseThrow(ResumableUploadLedgerCommitService::versionTargetChanged);
            fileId = target.id();
            overwriting = true;
        } else if (qualifiedIfc && "OVERWRITE".equals(claim.target().conflictAction())) {
            authorization.requireAllowed(
                command.userId(), command.projectId(), FileAction.UPLOAD_VERSION.permissionCode(), "PROJECT"
            );
            Long version = qualification.orElseThrow().conflictFileRowVersion();
            var target = existing.filter(value -> Objects.equals(value.id(), claim.conflictFileId()))
                .flatMap(value -> files.findFileForUpdate(command.projectId(), value.id()))
                .filter(value -> Objects.equals(value.logicalDirectoryId(), directory.id())
                    && Objects.equals(value.originalName(), claim.target().originalName())
                    && "MODEL".equalsIgnoreCase(value.fileKind())
                    && version != null && version.equals(value.rowVersion()))
                .orElseThrow(ResumableUploadLedgerCommitService::versionTargetChanged);
            fileId = target.id();
        } else if (existing.isPresent()) {
            if (claim.target().conflictAction() == null || claim.target().conflictAction().isBlank()) {
                return new CommitResult(
                    existing.get().id(), null, null,
                    qualifiedIfc ? uploads.markWaitingForConflict(claim, existing.get().id(), existing.get().rowVersion(), command.now())
                        : uploads.markWaitingForConflict(claim, existing.get().id(), command.now())
                );
            }
            if (!"OVERWRITE".equals(claim.target().conflictAction())) {
                throw new BusinessException("UPLOAD_CONFLICT_ACTION_INVALID", "同名文件处理方式无效", HttpStatus.CONFLICT);
            }
            authorization.requireAllowed(
                command.userId(), command.projectId(), FileAction.UPLOAD_VERSION.permissionCode(), "PROJECT"
            );
            fileId = existing.get().id();
        } else {
            String assetUuid = UUID.randomUUID().toString();
            fileId = files.insertObjectUploadedFile(
                assetUuid,
                command.projectId(),
                directory.id(),
                claim.target().originalName(),
                qualifiedIfc ? "MODEL" : fileKind(claim.target().originalName()),
                claim.object().contentType(),
                claim.object().sizeBytes(),
                "object://asset/" + assetUuid,
                logicalFilePath(directory.relativePath(), claim.target().originalName()),
                claim.object().checksum(),
                "RESUMABLE_UPLOAD",
                "V1",
                command.userId()
            );
            requireId(fileId, "UPLOAD_FILE_RECORD_FAILED", "文件记录写入失败，文件尚未发布");
        }
        Long objectVersionId = files.insertActiveObjectVersion(
            fileId, claim.storageObjectId(), overwriting ? "PENDING" : "V1", claim.object(), command.userId()
        );
        requireId(objectVersionId, "UPLOAD_OBJECT_VERSION_FAILED", "文件版本记录写入失败，文件尚未发布");
        var revision = revisions.finalizeRevision(new FileRevisionApplicationService.FinalizeRevisionCommand(
            command.projectId(), fileId, objectVersionId, sourceUploadId(claim.target()), claim.target().originalName(),
            claim.object().contentType(), claim.object().sizeBytes(), claim.object().checksum(), null,
            model && !temporary && !qualifiedIfc ? "PROCESSING" : "READY",
            command.userId(), command.now()
        ));
        files.updateObjectVersionLabel(objectVersionId, revision.versionLabel(), command.userId());
        if (overwriting) {
            files.updateObjectFileContent(
                command.projectId(), fileId, revision.versionLabel(), claim.object().contentType(), claim.object().sizeBytes(),
                claim.object().checksum(), command.userId()
            );
        }
        Long eventId = events.record(
            "FILE", command.projectId(), "FILE_RESOURCE", String.valueOf(fileId), "file.upload.available",
            command.userId(), "WEB", "文件上传已完成", eventPayload(claim, fileId, revision.id(), objectVersionId)
        );
        requireId(eventId, "UPLOAD_EVENT_RECORD_FAILED", "文件变更事件写入失败，文件尚未发布");
        audit.record(
            command.projectId(), MODULE_CODE, "file.upload.commit", "FILE", String.valueOf(fileId), command.userId(),
            Map.of("entryId", claim.target().entryId(), "revisionId", revision.id(), "sizeBytes", claim.object().sizeBytes())
        );
        if (model) {
            var route = new ResumableUploadModelRoutingService.RouteCommand(
                command.userId(), command.projectId(), fileId, revision.id(), objectVersionId,
                sourceUploadId(claim.target()), claim.target().originalName(), claim.object().contentType(),
                claim.object().sizeBytes(), claim.object().checksum(), revision.versionLabel()
            );
            if (qualifiedIfc) {
                uploads.completeOrdinaryIfcSource(claim);
                modelRouting.registerStoredSource(route);
            } else if (!temporary) modelRouting.route(route);
            else if ("ifc".equals(TemporaryModelUploadPolicy.extension(claim.target().originalName()))) {
                boolean completed = uploads.completeTemporaryIfcSource(claim, fileId, revision.id(), objectVersionId, command.now());
                if (completed) {
                    audit.record(command.projectId(), MODULE_CODE, "file.upload.temporary-ifc-source-ready", "FILE",
                        String.valueOf(fileId), command.userId(), Map.of("entryId", claim.target().entryId(),
                            "revisionId", revision.id(), "objectVersionId", objectVersionId,
                            "previousState", "STAGED", "resultingState", "COMPLETED"));
                }
                modelRouting.registerStoredSource(route);
            }
        }
        String state = uploads.markAvailable(claim, fileId, revision.id(), objectVersionId, eventId, command.now());
        return new CommitResult(fileId, revision.id(), objectVersionId, state);
    }

    @Transactional
    public CommitResult resolveConflict(ConflictDecisionCommand command) {
        requireConflictCommand(command);
        projectAccess.requireAccessibleProject(command.userId(), command.projectId());
        ResumableUploadSessionRepository.CommitClaim claim = uploads.claimForConflictDecision(
            command.projectId(), command.userId(), command.sessionId(), command.entryId(), command.now()
        );
        String action = command.action().trim().toUpperCase();
        authorization.requireAllowed(
            command.userId(), command.projectId(),
            "OVERWRITE".equals(action) ? FileAction.UPLOAD_VERSION.permissionCode() : FileAction.UPLOAD.permissionCode(),
            "PROJECT"
        );
        String state = uploads.applyConflictDecision(claim, action, command.now());
        if ("SKIPPED".equals(state)) {
            return new CommitResult(claim.conflictFileId(), null, null, state);
        }
        return commit(new CommitCommand(
            command.userId(), command.projectId(), command.sessionId(), command.entryId(), command.now()
        ));
    }

    private String eventPayload(
        ResumableUploadSessionRepository.CommitClaim claim,
        Long fileId,
        Long revisionId,
        Long objectVersionId
    ) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("fileId", fileId);
        payload.put("revisionId", revisionId);
        payload.put("objectVersionId", objectVersionId);
        payload.put("entryId", claim.target().entryId());
        payload.put("source", "RESUMABLE_UPLOAD");
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException exception) {
            throw new BusinessException("UPLOAD_EVENT_PAYLOAD_FAILED", "文件变更事件生成失败", HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    private static String sourceUploadId(ResumableUploadSessionRepository.FinalizationTarget target) {
        return target.sessionId() + ":" + target.entryId();
    }

    private static String logicalFilePath(String directoryPath, String name) {
        return directoryPath == null || directoryPath.isBlank() ? name : directoryPath + "/" + name;
    }

    private static String fileKind(String name) {
        String normalized = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (isModel(name, null)) {
            return "MODEL";
        }
        return normalized.endsWith(".dwg") ? "DRAWING" : "DOCUMENT";
    }

    private static boolean isModel(String name, String contentType) {
        String normalized = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (normalized.endsWith(".ifc") || normalized.endsWith(".rvt") || normalized.endsWith(".glb")
            || normalized.endsWith(".gltf") || normalized.endsWith(".obj") || normalized.endsWith(".fbx")
            || normalized.endsWith(".stl")) {
            return true;
        }
        String normalizedContentType = contentType == null
            ? ""
            : contentType.trim().toLowerCase(Locale.ROOT);
        return normalizedContentType.equals("application/ifc")
            || normalizedContentType.equals("application/x-step")
            || normalizedContentType.equals("application/x-rvt")
            || normalizedContentType.equals("model/gltf-binary")
            || normalizedContentType.equals("model/gltf+json")
            || normalizedContentType.equals("model/obj")
            || normalizedContentType.equals("model/fbx")
            || normalizedContentType.equals("model/stl");
    }

    private static void requireCommand(CommitCommand command) {
        if (command == null || command.userId() == null || command.userId() <= 0
            || command.projectId() == null || command.projectId() <= 0
            || command.entryId() == null || command.entryId() <= 0
            || command.sessionId() == null || command.sessionId().isBlank() || command.now() == null) {
            throw new BusinessException("UPLOAD_FINALIZATION_REQUIRED", "完成上传所需参数不完整", HttpStatus.BAD_REQUEST);
        }
    }

    private static void requireConflictCommand(ConflictDecisionCommand command) {
        if (command == null || command.action() == null || command.action().isBlank()
            || (!"SKIP".equalsIgnoreCase(command.action().trim())
                && !"OVERWRITE".equalsIgnoreCase(command.action().trim()))) {
            throw new BusinessException("UPLOAD_CONFLICT_ACTION_INVALID", "同名文件处理方式无效", HttpStatus.BAD_REQUEST);
        }
        requireCommand(new CommitCommand(
            command.userId(), command.projectId(), command.sessionId(), command.entryId(), command.now()
        ));
    }

    private static void requireId(Long value, String code, String message) {
        if (value == null || value <= 0) {
            throw new BusinessException(code, message, HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    private static BusinessException versionTargetChanged() {
        return new BusinessException(
            "FILE_VERSION_UPLOAD_TARGET_CHANGED",
            "文件版本上传目标已变化，请刷新后重试",
            HttpStatus.CONFLICT
        );
    }

    public record CommitCommand(Long userId, Long projectId, String sessionId, Long entryId, Instant now) {
    }

    public record CommitResult(Long fileId, Long revisionId, Long objectVersionId, String state) {
    }

    public record ConflictDecisionCommand(
        Long userId,
        Long projectId,
        String sessionId,
        Long entryId,
        String action,
        Instant now
    ) {
    }
}
