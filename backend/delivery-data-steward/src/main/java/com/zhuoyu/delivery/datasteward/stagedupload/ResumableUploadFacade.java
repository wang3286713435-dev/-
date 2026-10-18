package com.zhuoyu.delivery.datasteward.stagedupload;

import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import java.io.InputStream;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;

/** Public upload boundary that keeps ledger identifiers inside the server. */
@Service
public class ResumableUploadFacade {

    private final LogicalDirectoryRepository directories;
    private final ResumableUploadSessionApplicationService sessions;
    private final ResumableUploadSessionRepository repository;
    private final ResumableUploadPartApplicationService parts;
    private final ResumableUploadFinalizationApplicationService finalization;
    private final ResumableUploadLedgerCommitService commits;
    private final ResumableUploadSessionLifecycleApplicationService lifecycle;
    private final ProjectAccessApplicationService projectAccess;
    private final AuthorizationGateway authorization;
    private final Clock clock;

    public ResumableUploadFacade(
        LogicalDirectoryRepository directories,
        ResumableUploadSessionApplicationService sessions,
        ResumableUploadSessionRepository repository,
        ResumableUploadPartApplicationService parts,
        ResumableUploadFinalizationApplicationService finalization,
        ResumableUploadLedgerCommitService commits,
        ResumableUploadSessionLifecycleApplicationService lifecycle,
        ProjectAccessApplicationService projectAccess,
        AuthorizationGateway authorization,
        Clock clock
    ) {
        this.directories = directories;
        this.sessions = sessions;
        this.repository = repository;
        this.parts = parts;
        this.finalization = finalization;
        this.commits = commits;
        this.lifecycle = lifecycle;
        this.projectAccess = projectAccess;
        this.authorization = authorization;
        this.clock = clock;
    }

    public UploadSessionView prepare(PrepareRequest request) {
        return prepare(request, false, null, null);
    }

    public UploadSessionView prepareVersion(VersionPrepareRequest request) {
        PrepareRequest preparedRequest = new PrepareRequest(
            request.userId(), request.projectId(), request.idempotencyKey(),
            List.of(request.entry())
        );
        UploadSessionView prepared = prepare(
            preparedRequest, true, request.targetFileId(), request.expectedFileRowVersion()
        );
        repository.bindVersionTarget(
            request.projectId(), request.userId(), prepared.sessionId(), 1,
            request.targetFileId(), request.expectedFileRowVersion()
        );
        return prepared;
    }

    private UploadSessionView prepare(
        PrepareRequest request,
        boolean version,
        Long targetFileId,
        Long expectedTargetFileRowVersion
    ) {
        List<ResolvedEntry> entries = request.entries().stream()
            .map(entry -> new ResolvedEntry(
                entry,
                directories.requireUploadDirectoryId(request.projectId(), entry.targetDirectoryId())
            ))
            .toList();
        String uploadIntent = version ? "CREATE_REVISION" : "CREATE_FILE";
        ResumableUploadSessionApplicationService.PrepareCommand command =
            new ResumableUploadSessionApplicationService.PrepareCommand(
                request.userId(), request.projectId(), request.idempotencyKey(), entries.stream()
                    .map(entry -> new ResumableUploadSessionApplicationService.PrepareEntry(
                        entry.directoryId(), entry.request().requestedRelativePath(), entry.request().originalName(),
                        entry.request().contentType(), entry.request().declaredSizeBytes(), entry.request().declaredChecksum()
                    )).toList(), uploadIntent,
                version ? targetFileId : null,
                version ? expectedTargetFileRowVersion : null
            );
        ResumableUploadSessionApplicationService.PreparedUploadSession prepared = version
            ? sessions.prepareVersion(command)
            : sessions.prepare(command);
        return new UploadSessionView(
            prepared.id(), String.valueOf(request.projectId()), prepared.status(), prepared.expiresAt(), prepared.entries().stream()
                .map(entry -> toView(entry, entries))
                .toList()
        );
    }

    public UploadPartView storePart(StorePartRequest request, InputStream content) {
        Long entryId = repository.requireEntryId(
            request.projectId(), request.userId(), request.sessionId(), request.entryOrdinal()
        );
        ResumableUploadPartApplicationService.StoredUploadPart stored = parts.store(
            new ResumableUploadPartApplicationService.StorePartCommand(
                request.userId(), request.projectId(), request.sessionId(), entryId, request.partNumber(),
                request.partChecksum(), request.contentType(), request.partSizeBytes()
            ), content
        );
        return new UploadPartView(stored.partNumber(), stored.sizeBytes(), stored.alreadyStored(), "UPLOADING");
    }

    public UploadTargetView resolveDataHubTarget(ResolveTargetRequest request) {
        requireUploadAccess(request.userId(), request.projectId());
        Long directoryId = request.directoryPath() == null || request.directoryPath().isBlank()
            ? directories.requireRootDirectoryId(request.projectId())
            : directories.findActiveByPath(request.projectId(), request.directoryPath().trim())
                .map(LogicalDirectoryRepository.LogicalDirectoryRecord::id)
                .orElseThrow(() -> new com.zhuoyu.delivery.shared.exception.BusinessException(
                    "UPLOAD_TARGET_DIRECTORY_INVALID", "上传目标目录不存在或当前不可用",
                    org.springframework.http.HttpStatus.CONFLICT
                ));
        return new UploadTargetView(directories.uploadDirectoryHandle(request.projectId(), directoryId));
    }

    public UploadSessionView readSession(ReadSessionRequest request) {
        requireUploadAccess(request.userId(), request.projectId());
        return toView(repository.readSession(request.projectId(), request.userId(), request.sessionId()));
    }

    public UploadEntryView finalizeEntry(FinalizeEntryRequest request) {
        Long entryId = requireEntryId(request.userId(), request.projectId(), request.sessionId(), request.entryOrdinal());
        finalization.verify(new ResumableUploadFinalizationApplicationService.FinalizeCommand(
            request.userId(), request.projectId(), request.sessionId(), entryId
        ));
        return requireEntryView(request.userId(), request.projectId(), request.sessionId(), request.entryOrdinal());
    }

    public UploadEntryView resolveConflict(ConflictDecisionRequest request) {
        Long entryId = requireEntryId(request.userId(), request.projectId(), request.sessionId(), request.entryOrdinal());
        commits.resolveConflict(new ResumableUploadLedgerCommitService.ConflictDecisionCommand(
            request.userId(), request.projectId(), request.sessionId(), entryId, request.action(), clock.instant()
        ));
        return requireEntryView(request.userId(), request.projectId(), request.sessionId(), request.entryOrdinal());
    }

    public UploadSessionView changeSessionState(ChangeSessionStateRequest request) {
        lifecycle.changeState(new ResumableUploadSessionLifecycleApplicationService.ChangeStateCommand(
            request.userId(), request.projectId(), request.sessionId(), request.action()
        ));
        return readSession(new ReadSessionRequest(request.userId(), request.projectId(), request.sessionId()));
    }

    private UploadEntryView requireEntryView(Long userId, Long projectId, String sessionId, int entryOrdinal) {
        UploadSessionView session = readSession(new ReadSessionRequest(userId, projectId, sessionId));
        return session.entries().stream()
            .filter(entry -> entry.entryOrdinal() == entryOrdinal)
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("Upload session entry disappeared"));
    }

    private UploadSessionView toView(ResumableUploadSessionRepository.SessionSnapshot snapshot) {
        return new UploadSessionView(
            snapshot.sessionId(), String.valueOf(snapshot.projectId()), snapshot.state(), snapshot.expiresAt(), snapshot.entries().stream()
                .map(entry -> toView(entry.entry(), entry.receivedPartNumbers(),
                    directories.uploadDirectoryHandle(snapshot.projectId(), entry.entry().targetDirectoryId())))
                .toList()
        );
    }

    private static UploadEntryView toView(
        ResumableUploadSessionApplicationService.PreparedUploadEntry prepared,
        List<ResolvedEntry> entries
    ) {
        int index = prepared.entryOrdinal() - 1;
        if (index < 0 || index >= entries.size()) {
            throw new IllegalStateException("Upload session returned an invalid entry ordinal");
        }
        PrepareEntryRequest request = entries.get(index).request();
        return new UploadEntryView(
            prepared.entryOrdinal(), request.requestedRelativePath(), request.originalName(), request.contentType(), prepared.state(),
            request.declaredSizeBytes(), prepared.chunkSizeBytes(), prepared.partCount(), List.of(),
            request.targetDirectoryId()
        );
    }

    private static UploadEntryView toView(
        ResumableUploadSessionRepository.PreparedEntry entry,
        List<Integer> receivedPartNumbers,
        String targetDirectoryId
    ) {
        return new UploadEntryView(
            entry.entryOrdinal(), entry.requestedRelativePath(), entry.originalName(), entry.contentType(), entry.state(),
            entry.sizeBytes(), entry.chunkSizeBytes(), entry.partCount(), receivedPartNumbers, targetDirectoryId
        );
    }

    private Long requireEntryId(Long userId, Long projectId, String sessionId, int entryOrdinal) {
        requireUploadAccess(userId, projectId);
        return repository.requireEntryId(projectId, userId, sessionId, entryOrdinal);
    }

    private void requireUploadAccess(Long userId, Long projectId) {
        projectAccess.requireAccessibleProject(userId, projectId);
        if (!authorization.isAllowed(
            userId, projectId, FileAction.UPLOAD.permissionCode(), "PROJECT"
        ) && !authorization.isAllowed(
            userId, projectId, FileAction.UPLOAD_VERSION.permissionCode(), "PROJECT"
        )) {
            authorization.requireAllowed(
                userId, projectId, FileAction.UPLOAD.permissionCode(), "PROJECT"
            );
        }
    }

    public record PrepareRequest(
        Long userId,
        Long projectId,
        String idempotencyKey,
        List<PrepareEntryRequest> entries
    ) {
    }

    public record PrepareEntryRequest(
        String targetDirectoryId,
        String requestedRelativePath,
        String originalName,
        String contentType,
        long declaredSizeBytes,
        String declaredChecksum
    ) {
    }

    public record VersionPrepareRequest(
        Long userId,
        Long projectId,
        String idempotencyKey,
        Long targetFileId,
        long expectedFileRowVersion,
        PrepareEntryRequest entry
    ) {
    }

    public record StorePartRequest(
        Long userId,
        Long projectId,
        String sessionId,
        int entryOrdinal,
        int partNumber,
        String partChecksum,
        String contentType,
        long partSizeBytes
    ) {
    }

    public record ReadSessionRequest(Long userId, Long projectId, String sessionId) {
    }

    public record ResolveTargetRequest(Long userId, Long projectId, String directoryPath) {
    }

    public record FinalizeEntryRequest(Long userId, Long projectId, String sessionId, int entryOrdinal) {
    }

    public record ConflictDecisionRequest(
        Long userId,
        Long projectId,
        String sessionId,
        int entryOrdinal,
        String action
    ) {
    }

    public record ChangeSessionStateRequest(Long userId, Long projectId, String sessionId, String action) {
    }

    public record UploadSessionView(
        String sessionId,
        String projectId,
        String state,
        Instant expiresAt,
        List<UploadEntryView> entries
    ) {
    }

    public record UploadEntryView(
        int entryOrdinal,
        String requestedRelativePath,
        String originalName,
        String contentType,
        String state,
        long sizeBytes,
        long chunkSizeBytes,
        int partCount,
        List<Integer> receivedPartNumbers,
        String targetDirectoryId
    ) {
    }

    public record UploadPartView(
        int partNumber,
        long receivedBytes,
        boolean idempotent,
        String state
    ) {
    }

    public record UploadTargetView(String targetDirectoryId) {
    }

    private record ResolvedEntry(PrepareEntryRequest request, Long directoryId) {
    }
}
