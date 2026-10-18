package com.zhuoyu.delivery.visualization.bimlw.transfer;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerErrorCode;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerUploadContracts;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.BimWorkerUploadLedgerRepository;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.BimWorkerUploadLedgerRepository.CommitPart;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.BimWorkerUploadLedgerRepository.CreateUpload;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.BimWorkerUploadLedgerRepository.MemberDeclaration;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.BimWorkerUploadLedgerRepository.MemberSnapshot;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.BimWorkerUploadLedgerRepository.PartSnapshot;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.BimWorkerUploadLedgerRepository.PreparePublication;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.BimWorkerUploadLedgerRepository.ReservePart;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.BimWorkerUploadLedgerRepository.UploadSnapshot;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.BimWorkerUploadLedgerRepository.UploadState;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/**
 * Restart-safe remote 8+1 upload orchestration backed by the V92 ledger.
 * Raw upload credentials are reproducible HMAC values and only their SHA-256
 * hashes are persisted. Every mutating repository operation rechecks current
 * attempt and exact MinIO source authority.
 */
public final class DurableBimWorkerArtifactUploadService
    implements BimWorkerArtifactUploadOperations {

    private final BimWorkerAttemptAccessPort attemptAccess;
    private final BimWorkerArtifactStagingPort staging;
    private final BimWorkerArtifactPublicationHandoffPort publication;
    private final BimWorkerRequestReplayPort replayGuard;
    private final BimWorkerUploadLedgerRepository ledger;
    private final Clock clock;
    private final BimWorkerArtifactUploadService.Limits limits;
    private final BimWorkerOpaqueTokenDeriver tokens;
    private final Semaphore globalPartSlots;
    private final Map<String, Semaphore> sessionPartSlots =
        new ConcurrentHashMap<>();
    private final Map<String, Object> finalizationLocks =
        new ConcurrentHashMap<>();

    public DurableBimWorkerArtifactUploadService(
        BimWorkerAttemptAccessPort attemptAccess,
        BimWorkerArtifactStagingPort staging,
        BimWorkerArtifactPublicationHandoffPort publication,
        BimWorkerRequestReplayPort replayGuard,
        BimWorkerUploadLedgerRepository ledger,
        Clock clock,
        BimWorkerArtifactUploadService.Limits limits,
        BimWorkerOpaqueTokenDeriver tokens
    ) {
        this.attemptAccess = Objects.requireNonNull(
            attemptAccess,
            "attemptAccess"
        );
        this.staging = Objects.requireNonNull(staging, "staging");
        this.publication = Objects.requireNonNull(publication, "publication");
        this.replayGuard = Objects.requireNonNull(
            replayGuard,
            "replayGuard"
        );
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.limits = Objects.requireNonNull(limits, "limits");
        this.tokens = Objects.requireNonNull(tokens, "tokens");
        this.globalPartSlots = new Semaphore(
            limits.maxConcurrentParts(),
            true
        );
    }

    @Override
    public BimWorkerUploadContracts.MultipartCreateResponse create(
        BimWorkerUploadContracts.MultipartCreateRequest request,
        String authenticatedNodeId
    ) {
        BimWorkerUploadContracts.MultipartCreateRequest safe =
            Objects.requireNonNull(request, "request");
        Instant now = clock.instant();
        requireFresh(safe.metadata(), now);
        requireDeclaredArtifactSizes(safe);
        boolean firstRequest = replayGuard.consume(
            new BimWorkerRequestReplayPort.Request(
                authenticatedNodeId,
                safe.metadata().requestId(),
                BimWorkerRequestReplayPort.Operation.ARTIFACT_UPLOAD_CREATE,
                safe.metadata().sentAt(),
                now
            )
        );
        BimWorkerAttemptAccessPort.AuthorizedAttempt authorized = authorize(
            authenticatedNodeId,
            safe.binding(),
            safe.attemptCredential()
        );
        Optional<UploadSnapshot> existing = ledger.findByCommand(
            safe.commandHandle()
        );
        if (existing.isPresent()) {
            UploadSnapshot snapshot = existing.orElseThrow();
            requireExactCreate(snapshot, safe, authorized);
            if (snapshot.state() == UploadState.UPLOADING) {
                requireLive(snapshot.expiresAt(), now);
            }
            return createResponse(snapshot, safe.metadata());
        }
        if (!firstRequest) {
            throw failure(
                BimWorkerErrorCode.REQUEST_REPLAYED,
                "worker request was already consumed"
            );
        }
        if (ledger.countActive(now) >= limits.maxSessions()) {
            throw failure(
                BimWorkerErrorCode.UPLOAD_BACKPRESSURE,
                "artifact upload session capacity is busy"
            );
        }
        Instant expiresAt = earlier(
            now.plus(limits.sessionTimeToLive()),
            authorized.leaseExpiresAt()
        );
        requireLive(expiresAt, now);
        String commandIdentity = safe.commandHandle();
        String sessionHandle = derive(
            "bimupload_",
            "upload-session",
            commandIdentity
        );
        String batchHandle = derive(
            "bimbatch_",
            "upload-batch",
            commandIdentity
        );
        String uploadCredential = derive(
            "bimuploadcred_",
            "upload-credential",
            commandIdentity
        );
        List<BimWorkerUploadContracts.UploadObjectTarget> targets =
            Arrays.stream(BimWorkerUploadContracts.UploadSlot.values())
                .map(slot -> new BimWorkerUploadContracts.UploadObjectTarget(
                    slot,
                    derive(
                        "bimuploadobject_",
                        "upload-object-" + slot.name(),
                        commandIdentity
                    )
                ))
                .toList();
        List<BimWorkerArtifactStagingPort.StagingMember> stagingMembers =
            stagingMembers(safe.members(), targets);
        BimWorkerArtifactStagingPort.CreateBatch batch =
            new BimWorkerArtifactStagingPort.CreateBatch(
                authorized.attemptId(),
                authorized.jobId(),
                authorized.binding(),
                batchHandle,
                safe.commandHandle(),
                authorized.source().sourceBindingDigest(),
                safe.packageSchemaVersion(),
                safe.inventoryDigest(),
                stagingMembers,
                now,
                expiresAt
            );
        try {
            staging.create(batch);
        } catch (RuntimeException rejected) {
            throw failure(
                BimWorkerErrorCode.ARTIFACT_SET_INVALID,
                "artifact upload staging creation failed"
            );
        }
        UploadSnapshot snapshot;
        try {
            snapshot = ledger.createOrLoad(new CreateUpload(
                authorized.jobId(),
                authorized.attemptId(),
                authorized.projectId(),
                authorized.binding().nodeId(),
                authorized.binding().attemptHandle(),
                authorized.binding().leaseEpoch(),
                authorized.binding().fencingTokenDigest(),
                sessionHandle,
                sha256(uploadCredential),
                batchHandle,
                safe.commandHandle(),
                safe.inventoryDigest(),
                expiresAt,
                memberDeclarations(safe.members(), targets)
            ));
        } catch (BimWorkerUploadLedgerRepository.LedgerConflictException
            conflict) {
            throw failure(
                BimWorkerErrorCode.UPLOAD_SESSION_REPLAYED,
                "artifact upload command conflicts with durable state"
            );
        }
        requireExactCreate(snapshot, safe, authorized);
        return createResponse(snapshot, safe.metadata());
    }

    @Override
    public BimWorkerUploadContracts.PartUploadResponse uploadPart(
        BimWorkerUploadContracts.PartUploadRequest request,
        String authenticatedNodeId,
        InputStream content
    ) {
        BimWorkerUploadContracts.PartUploadRequest safe =
            Objects.requireNonNull(request, "request");
        InputStream body = Objects.requireNonNull(content, "content");
        requireFresh(safe.metadata(), clock.instant());
        UploadSnapshot session = requireWritableSession(
            safe,
            authenticatedNodeId
        );
        Semaphore perSession = sessionPartSlots.computeIfAbsent(
            safe.sessionHandle(),
            ignored -> new Semaphore(
                limits.maxConcurrentPartsPerSession(),
                true
            )
        );
        if (!globalPartSlots.tryAcquire()) {
            throw failure(
                BimWorkerErrorCode.UPLOAD_BACKPRESSURE,
                "artifact upload capacity is busy"
            );
        }
        if (!perSession.tryAcquire()) {
            globalPartSlots.release();
            throw failure(
                BimWorkerErrorCode.UPLOAD_BACKPRESSURE,
                "artifact upload session is busy"
            );
        }
        try {
            MemberSnapshot member = member(session, safe.slot());
            if (!member.objectHandle().equals(safe.objectHandle())) {
                throw failure(
                    BimWorkerErrorCode.UPLOAD_PART_MISMATCH,
                    "artifact upload object identity is invalid"
                );
            }
            String proposedReceipt = derive(
                "bimpart_",
                "upload-part-" + safe.slot().name(),
                session.commandHandle()
                    + "\u0000"
                    + safe.partNumber()
                    + "\u0000"
                    + safe.offset()
                    + "\u0000"
                    + safe.contentSha256()
            );
            PartSnapshot part;
            try {
                part = ledger.reservePart(new ReservePart(
                    session.commandHandle(),
                    safe.slot().name(),
                    session.rowVersion(),
                    member.rowVersion(),
                    safe.partNumber(),
                    safe.offset(),
                    safe.length(),
                    safe.contentSha256(),
                    safe.finalPart(),
                    proposedReceipt
                ));
            } catch (BimWorkerUploadLedgerRepository.LedgerConflictException
                conflict) {
                throw failure(
                    BimWorkerErrorCode.UPLOAD_PART_OUT_OF_ORDER,
                    "artifact upload part does not match the durable cursor"
                );
            }
            staging.append(new BimWorkerArtifactStagingPort.WritePart(
                session.attemptId(),
                session.batchHandle(),
                safe.slot(),
                safe.objectHandle(),
                safe.partNumber(),
                safe.offset(),
                safe.length(),
                safe.contentSha256(),
                safe.finalPart(),
                part.receiptHandle()
            ), body);
            if (safe.finalPart()) {
                staging.complete(new BimWorkerArtifactStagingPort.CompleteObject(
                    session.attemptId(),
                    session.batchHandle(),
                    safe.slot(),
                    safe.objectHandle(),
                    member.declaredSizeBytes(),
                    member.declaredSha256(),
                    member.declaredMimeType()
                ));
            }
            if (part.state()
                != BimWorkerUploadLedgerRepository.PartState.COMMITTED) {
                try {
                    part = ledger.commitPart(new CommitPart(
                        session.commandHandle(),
                        safe.slot().name(),
                        safe.partNumber(),
                        part.receiptHandle(),
                        part.rowVersion(),
                        member.rowVersion()
                    ));
                } catch (BimWorkerUploadLedgerRepository.LedgerConflictException
                    conflict) {
                    throw failure(
                        BimWorkerErrorCode.UPLOAD_PART_MISMATCH,
                        "artifact upload part commit changed concurrently"
                    );
                }
            }
            return new BimWorkerUploadContracts.PartUploadResponse(
                safe.metadata(),
                safe.binding(),
                safe.sessionHandle(),
                safe.slot(),
                safe.objectHandle(),
                safe.partNumber(),
                part.receiptHandle(),
                Math.addExact(safe.offset(), safe.length()),
                clock.instant()
            );
        } catch (BimWorkerArtifactUploadException stable) {
            throw stable;
        } catch (RuntimeException invalid) {
            throw failure(
                BimWorkerErrorCode.ARTIFACT_SET_INVALID,
                "artifact upload part could not be persisted"
            );
        } finally {
            perSession.release();
            globalPartSlots.release();
        }
    }

    @Override
    public BimWorkerUploadContracts.MultipartFinalizeResponse finalizeUpload(
        BimWorkerUploadContracts.MultipartFinalizeRequest request,
        String authenticatedNodeId
    ) {
        BimWorkerUploadContracts.MultipartFinalizeRequest safe =
            Objects.requireNonNull(request, "request");
        requireFresh(safe.metadata(), clock.instant());
        Object lock = finalizationLocks.computeIfAbsent(
            safe.sessionHandle(),
            ignored -> new Object()
        );
        synchronized (lock) {
            return finalizeLocked(safe, authenticatedNodeId);
        }
    }

    private BimWorkerUploadContracts.MultipartFinalizeResponse finalizeLocked(
        BimWorkerUploadContracts.MultipartFinalizeRequest request,
        String authenticatedNodeId
    ) {
        UploadSnapshot session = requireFinalizeSession(
            request,
            authenticatedNodeId
        );
        if (session.state() == UploadState.ACCEPTED) {
            BimWorkerAttemptAccessPort.AuthorizedAttempt authorized = authorize(
                authenticatedNodeId,
                request.binding(),
                request.attemptCredential()
            );
            requireExactAttempt(session, authorized);
            return finalizedResponse(request, true);
        }
        if (session.state() == UploadState.REJECTED
            || session.state() == UploadState.ABORTED
            || session.state() == UploadState.EXPIRED) {
            throw failure(
                BimWorkerErrorCode.PUBLICATION_REJECTED,
                "artifact candidate is no longer publishable"
            );
        }
        Optional<BimWorkerArtifactPublicationHandoffPort.PublicationDecision>
            stored = publication.resolve(
                new BimWorkerArtifactPublicationHandoffPort.PublicationQuery(
                    session.commandHandle(),
                    session.batchHandle()
                )
            );
        if (stored.isPresent()) {
            BimWorkerArtifactPublicationHandoffPort.PublicationDecision decision =
                stored.orElseThrow();
            requireDecision(session, decision);
            if (decision.state()
                == BimWorkerArtifactPublicationHandoffPort.PublicationState.ACCEPTED
                || decision.state()
                == BimWorkerArtifactPublicationHandoffPort.PublicationState.ALREADY_ACCEPTED) {
                return finalizedResponse(request, true);
            }
            if (decision.state()
                == BimWorkerArtifactPublicationHandoffPort.PublicationState.REJECTED) {
                throw failure(
                    BimWorkerErrorCode.PUBLICATION_REJECTED,
                    "artifact candidate publication was rejected"
                );
            }
        }
        BimWorkerAttemptAccessPort.AuthorizedAttempt authorized = authorize(
            authenticatedNodeId,
            request.binding(),
            request.attemptCredential()
        );
        requireExactAttempt(session, authorized);
        if (session.members().stream().anyMatch(member ->
            member.state()
                != BimWorkerUploadLedgerRepository.MemberState.COMPLETE
            && member.state()
                != BimWorkerUploadLedgerRepository.MemberState.VERIFIED)) {
            throw failure(
                BimWorkerErrorCode.UPLOAD_INCOMPLETE,
                "all nine artifact upload slots must be complete"
            );
        }
        List<BimWorkerArtifactStagingPort.StagingMember> expected =
            stagingMembers(session);
        BimWorkerArtifactStagingPort.VerifiedBatch verified;
        try {
            verified = staging.verify(
                new BimWorkerArtifactStagingPort.VerifyBatch(
                    session.attemptId(),
                    session.jobId(),
                    session.batchHandle(),
                    session.commandHandle(),
                    session.inventoryDigest(),
                    expected
                )
            );
        } catch (RuntimeException invalid) {
            throw failure(
                BimWorkerErrorCode.ARTIFACT_SET_INVALID,
                "server-side artifact verification failed"
            );
        }
        requireExactVerifiedBatch(session, verified);
        if (session.state() == UploadState.UPLOADING) {
            try {
                session = ledger.markBatchVerified(
                    session.commandHandle(),
                    session.rowVersion()
                );
            } catch (BimWorkerUploadLedgerRepository.LedgerConflictException
                conflict) {
                session = ledger.findByCommand(session.commandHandle())
                    .orElseThrow(() -> failure(
                        BimWorkerErrorCode.UPLOAD_SESSION_INVALID,
                        "artifact upload session is unavailable"
                    ));
            }
        }
        BimWorkerArtifactPublicationHandoffPort.Candidate candidate =
            new BimWorkerArtifactPublicationHandoffPort.Candidate(
                authorized,
                session.batchHandle(),
                session.commandHandle(),
                session.inventoryDigest(),
                verified,
                clock.instant()
            );
        if (session.state() == UploadState.VERIFYING) {
            try {
                ledger.preparePublication(new PreparePublication(
                    session.commandHandle(),
                    session.batchHandle(),
                    candidate.semanticCandidateDigest(),
                    session.rowVersion()
                ));
            } catch (BimWorkerUploadLedgerRepository.LedgerConflictException
                conflict) {
                throw failure(
                    BimWorkerErrorCode.PUBLICATION_OUTCOME_UNKNOWN,
                    "artifact publication preparation changed concurrently"
                );
            }
        }
        BimWorkerArtifactPublicationHandoffPort.PublicationDecision decision;
        try {
            decision = Objects.requireNonNull(
                publication.accept(candidate),
                "publication decision"
            );
        } catch (RuntimeException unknown) {
            throw failure(
                BimWorkerErrorCode.PUBLICATION_OUTCOME_UNKNOWN,
                "artifact candidate publication outcome is unknown"
            );
        }
        requireDecision(session, decision);
        return switch (decision.state()) {
            case ACCEPTED, ALREADY_ACCEPTED ->
                finalizedResponse(request, false);
            case REJECTED -> throw failure(
                BimWorkerErrorCode.PUBLICATION_REJECTED,
                "artifact candidate publication was rejected"
            );
            case OUTCOME_UNKNOWN -> throw failure(
                BimWorkerErrorCode.PUBLICATION_OUTCOME_UNKNOWN,
                "artifact candidate publication outcome is unknown"
            );
        };
    }

    private UploadSnapshot requireWritableSession(
        BimWorkerUploadContracts.PartUploadRequest request,
        String authenticatedNodeId
    ) {
        UploadSnapshot session = ledger.findBySession(request.sessionHandle())
            .orElseThrow(() -> failure(
                BimWorkerErrorCode.UPLOAD_SESSION_INVALID,
                "artifact upload session is unavailable"
            ));
        requireNodeAndBinding(
            session,
            request.binding(),
            authenticatedNodeId
        );
        requireUploadCredential(session, request.uploadCredential());
        requireLive(session.expiresAt(), clock.instant());
        if (session.state() != UploadState.UPLOADING) {
            throw failure(
                BimWorkerErrorCode.UPLOAD_SESSION_INVALID,
                "artifact upload session is not writable"
            );
        }
        return session;
    }

    private UploadSnapshot requireFinalizeSession(
        BimWorkerUploadContracts.MultipartFinalizeRequest request,
        String authenticatedNodeId
    ) {
        UploadSnapshot session = ledger.findBySession(request.sessionHandle())
            .orElseThrow(() -> failure(
                BimWorkerErrorCode.UPLOAD_SESSION_INVALID,
                "artifact upload session is unavailable"
            ));
        requireNodeAndBinding(
            session,
            request.binding(),
            authenticatedNodeId
        );
        requireUploadCredential(session, request.uploadCredential());
        if (!session.batchHandle().equals(request.batchHandle())
            || !session.commandHandle().equals(request.commandHandle())
            || !session.inventoryDigest().equals(request.inventoryDigest())) {
            throw failure(
                BimWorkerErrorCode.ARTIFACT_SET_INVALID,
                "artifact upload finalization identity is invalid"
            );
        }
        return session;
    }

    private BimWorkerAttemptAccessPort.AuthorizedAttempt authorize(
        String authenticatedNodeId,
        BimWorkerProtocolV1.WorkerBinding binding,
        String attemptCredential
    ) {
        try {
            BimWorkerAttemptAccessPort.AuthorizedAttempt authorized =
                Objects.requireNonNull(
                    attemptAccess.authorize(
                        new BimWorkerAttemptAccessPort.AuthorizationRequest(
                            authenticatedNodeId,
                            binding,
                            attemptCredential
                        )
                    ),
                    "authorized attempt"
                );
            if (!binding.equals(authorized.binding())) {
                throw new IllegalStateException("attempt binding changed");
            }
            return authorized;
        } catch (RuntimeException denied) {
            throw failure(
                BimWorkerErrorCode.ATTEMPT_CREDENTIAL_INVALID,
                "artifact upload attempt ownership is unavailable"
            );
        }
    }

    private static void requireExactCreate(
        UploadSnapshot snapshot,
        BimWorkerUploadContracts.MultipartCreateRequest request,
        BimWorkerAttemptAccessPort.AuthorizedAttempt authorized
    ) {
        requireExactAttempt(snapshot, authorized);
        if (!snapshot.inventoryDigest().equals(request.inventoryDigest())) {
            throw failure(
                BimWorkerErrorCode.UPLOAD_SESSION_REPLAYED,
                "artifact upload command changed its inventory"
            );
        }
        List<MemberSnapshot> stored = snapshot.members().stream()
            .sorted(Comparator.comparing(MemberSnapshot::slotCode))
            .toList();
        List<BimWorkerUploadContracts.UploadMember> declared =
            request.members().stream()
                .sorted(Comparator.comparing(member -> member.slot().name()))
                .toList();
        if (stored.size() != declared.size()) {
            throw failure(
                BimWorkerErrorCode.UPLOAD_SESSION_REPLAYED,
                "artifact upload command changed its members"
            );
        }
        for (int index = 0; index < stored.size(); index++) {
            MemberSnapshot actual = stored.get(index);
            BimWorkerUploadContracts.UploadMember expected =
                declared.get(index);
            if (!actual.slotCode().equals(expected.slot().name())
                || actual.declaredSizeBytes() != expected.sizeBytes()
                || !actual.declaredSha256().equals(expected.contentSha256())
                || !actual.declaredMimeType().equals(expected.mimeType())) {
                throw failure(
                    BimWorkerErrorCode.UPLOAD_SESSION_REPLAYED,
                    "artifact upload command changed its members"
                );
            }
        }
    }

    private static void requireExactAttempt(
        UploadSnapshot snapshot,
        BimWorkerAttemptAccessPort.AuthorizedAttempt authorized
    ) {
        if (snapshot.attemptId() != authorized.attemptId()
            || snapshot.jobId() != authorized.jobId()
            || snapshot.projectId() != authorized.projectId()
            || !snapshot.nodeHandle().equals(authorized.binding().nodeId())
            || !snapshot.attemptHandle().equals(
                authorized.binding().attemptHandle())
            || snapshot.leaseEpoch() != authorized.binding().leaseEpoch()
            || !snapshot.fencingTokenDigest().equals(
                authorized.binding().fencingTokenDigest())) {
            throw failure(
                BimWorkerErrorCode.ATTEMPT_BINDING_MISMATCH,
                "artifact upload attempt identity changed"
            );
        }
    }

    private static void requireNodeAndBinding(
        UploadSnapshot snapshot,
        BimWorkerProtocolV1.WorkerBinding binding,
        String authenticatedNodeId
    ) {
        if (!binding.nodeId().equals(authenticatedNodeId)
            || !snapshot.nodeHandle().equals(authenticatedNodeId)
            || !snapshot.attemptHandle().equals(binding.attemptHandle())
            || snapshot.leaseEpoch() != binding.leaseEpoch()
            || !snapshot.fencingTokenDigest().equals(
                binding.fencingTokenDigest())) {
            throw failure(
                BimWorkerErrorCode.ATTEMPT_BINDING_MISMATCH,
                "artifact upload binding is unavailable"
            );
        }
    }

    private static void requireUploadCredential(
        UploadSnapshot snapshot,
        String rawCredential
    ) {
        if (!constantTimeEquals(
            snapshot.credentialHash(),
            sha256(rawCredential)
        )) {
            throw failure(
                BimWorkerErrorCode.UPLOAD_SESSION_INVALID,
                "artifact upload credential is invalid"
            );
        }
    }

    private static MemberSnapshot member(
        UploadSnapshot session,
        BimWorkerUploadContracts.UploadSlot slot
    ) {
        return session.members().stream()
            .filter(candidate -> candidate.slotCode().equals(slot.name()))
            .findFirst()
            .orElseThrow(() -> failure(
                BimWorkerErrorCode.UPLOAD_PART_MISMATCH,
                "artifact upload slot is unavailable"
            ));
    }

    private BimWorkerUploadContracts.MultipartCreateResponse createResponse(
        UploadSnapshot snapshot,
        BimWorkerProtocolV1.Metadata metadata
    ) {
        String uploadCredential = derive(
            "bimuploadcred_",
            "upload-credential",
            snapshot.commandHandle()
        );
        if (!constantTimeEquals(
            snapshot.credentialHash(),
            sha256(uploadCredential)
        )) {
            throw failure(
                BimWorkerErrorCode.UPLOAD_SESSION_INVALID,
                "artifact upload credential cannot be recovered"
            );
        }
        List<BimWorkerUploadContracts.UploadObjectTarget> targets =
            Arrays.stream(BimWorkerUploadContracts.UploadSlot.values())
                .map(slot -> new BimWorkerUploadContracts.UploadObjectTarget(
                    slot,
                    member(snapshot, slot).objectHandle()
                ))
                .toList();
        return new BimWorkerUploadContracts.MultipartCreateResponse(
            metadata,
            binding(snapshot),
            snapshot.batchHandle(),
            snapshot.sessionHandle(),
            uploadCredential,
            limits.partSizeBytes(),
            targets,
            snapshot.state() == UploadState.UPLOADING
                && snapshot.members().stream().anyMatch(member ->
                    member.state()
                        != BimWorkerUploadLedgerRepository.MemberState.COMPLETE
                    && member.state()
                        != BimWorkerUploadLedgerRepository.MemberState.VERIFIED
                ),
            snapshot.expiresAt()
        );
    }

    private static BimWorkerProtocolV1.WorkerBinding binding(
        UploadSnapshot snapshot
    ) {
        return new BimWorkerProtocolV1.WorkerBinding(
            snapshot.nodeHandle(),
            snapshot.attemptHandle(),
            snapshot.leaseEpoch(),
            snapshot.fencingTokenDigest()
        );
    }

    private static List<MemberDeclaration> memberDeclarations(
        List<BimWorkerUploadContracts.UploadMember> members,
        List<BimWorkerUploadContracts.UploadObjectTarget> targets
    ) {
        Map<BimWorkerUploadContracts.UploadSlot, String> handles =
            new EnumMap<>(BimWorkerUploadContracts.UploadSlot.class);
        targets.forEach(target -> handles.put(
            target.slot(),
            target.objectHandle()
        ));
        return members.stream().map(member -> new MemberDeclaration(
            member.slot().name(),
            handles.get(member.slot()),
            member.sizeBytes(),
            member.contentSha256(),
            member.mimeType()
        )).toList();
    }

    private static List<BimWorkerArtifactStagingPort.StagingMember>
        stagingMembers(
            List<BimWorkerUploadContracts.UploadMember> members,
            List<BimWorkerUploadContracts.UploadObjectTarget> targets
        ) {
        Map<BimWorkerUploadContracts.UploadSlot, String> handles =
            new EnumMap<>(BimWorkerUploadContracts.UploadSlot.class);
        targets.forEach(target -> handles.put(
            target.slot(),
            target.objectHandle()
        ));
        return members.stream()
            .map(member -> new BimWorkerArtifactStagingPort.StagingMember(
                member,
                handles.get(member.slot())
            ))
            .toList();
    }

    private static List<BimWorkerArtifactStagingPort.StagingMember>
        stagingMembers(UploadSnapshot snapshot) {
        return Arrays.stream(BimWorkerUploadContracts.UploadSlot.values())
            .map(slot -> {
                MemberSnapshot member = member(snapshot, slot);
                return new BimWorkerArtifactStagingPort.StagingMember(
                    new BimWorkerUploadContracts.UploadMember(
                        slot,
                        member.declaredSizeBytes(),
                        member.declaredSha256(),
                        member.declaredMimeType()
                    ),
                    member.objectHandle()
                );
            })
            .toList();
    }

    private static void requireExactVerifiedBatch(
        UploadSnapshot session,
        BimWorkerArtifactStagingPort.VerifiedBatch verified
    ) {
        if (!session.batchHandle().equals(verified.batchHandle())
            || verified.members().size()
                != BimWorkerUploadContracts.UploadSlot.values().length) {
            throw failure(
                BimWorkerErrorCode.ARTIFACT_SET_INVALID,
                "server-side artifact verification is incomplete"
            );
        }
        for (BimWorkerArtifactStagingPort.VerifiedMember actual
            : verified.members()) {
            MemberSnapshot expected = member(session, actual.slot());
            if (!expected.objectHandle().equals(actual.objectHandle())
                || expected.declaredSizeBytes() != actual.sizeBytes()
                || !expected.declaredSha256().equals(actual.contentSha256())
                || !expected.declaredMimeType().equals(actual.mimeType())) {
                throw failure(
                    BimWorkerErrorCode.ARTIFACT_SET_DIGEST_MISMATCH,
                    "server-side artifact verification changed"
                );
            }
        }
    }

    private static void requireDecision(
        UploadSnapshot session,
        BimWorkerArtifactPublicationHandoffPort.PublicationDecision decision
    ) {
        if (!session.commandHandle().equals(decision.commandHandle())
            || !session.batchHandle().equals(decision.batchHandle())) {
            throw failure(
                BimWorkerErrorCode.ARTIFACT_SET_INVALID,
                "publication decision identity is invalid"
            );
        }
    }

    private BimWorkerUploadContracts.MultipartFinalizeResponse
        finalizedResponse(
            BimWorkerUploadContracts.MultipartFinalizeRequest request,
            boolean replay
        ) {
        return new BimWorkerUploadContracts.MultipartFinalizeResponse(
            request.metadata(),
            request.binding(),
            request.batchHandle(),
            request.commandHandle(),
            BimWorkerUploadContracts.FinalizeState.UPLOAD_COMPLETE,
            request.inventoryDigest(),
            replay,
            clock.instant()
        );
    }

    private void requireDeclaredArtifactSizes(
        BimWorkerUploadContracts.MultipartCreateRequest request
    ) {
        long total = 0L;
        try {
            for (BimWorkerUploadContracts.UploadMember member
                : request.members()) {
                Long maximum = limits.maxBytesBySlot().get(member.slot());
                if (maximum == null || member.sizeBytes() > maximum) {
                    throw failure(
                        BimWorkerErrorCode.ARTIFACT_SET_INVALID,
                        "declared artifact exceeds its upload size limit"
                    );
                }
                total = Math.addExact(total, member.sizeBytes());
            }
        } catch (ArithmeticException overflow) {
            throw failure(
                BimWorkerErrorCode.ARTIFACT_SET_INVALID,
                "declared artifact package size is invalid"
            );
        }
        if (total > limits.maxPackageBytes()) {
            throw failure(
                BimWorkerErrorCode.ARTIFACT_SET_INVALID,
                "declared artifact package exceeds its upload size limit"
            );
        }
    }

    private void requireFresh(
        BimWorkerProtocolV1.Metadata metadata,
        Instant now
    ) {
        if (metadata.sentAt().isBefore(now.minus(limits.maxClockSkew()))
            || metadata.sentAt().isAfter(now.plus(limits.maxClockSkew()))) {
            throw failure(
                BimWorkerErrorCode.CLOCK_SKEW_TOO_LARGE,
                "worker request time is outside the accepted window"
            );
        }
    }

    private static void requireLive(Instant expiresAt, Instant now) {
        if (!expiresAt.isAfter(now)) {
            throw failure(
                BimWorkerErrorCode.UPLOAD_SESSION_EXPIRED,
                "artifact upload session is expired"
            );
        }
    }

    private String derive(String prefix, String purpose, String identity) {
        String token = tokens.derive(prefix, purpose, identity);
        if (!token.matches(java.util.regex.Pattern.quote(prefix)
            + "[0-9a-f]{64}")) {
            throw new IllegalStateException("derived opaque token is invalid");
        }
        return token;
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(
                    value.getBytes(StandardCharsets.UTF_8)
                )
            );
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(
                "SHA-256 is unavailable",
                impossible
            );
        }
    }

    private static boolean constantTimeEquals(String left, String right) {
        return left != null
            && right != null
            && MessageDigest.isEqual(
                left.getBytes(StandardCharsets.US_ASCII),
                right.getBytes(StandardCharsets.US_ASCII)
            );
    }

    private static Instant earlier(Instant left, Instant right) {
        return left.isBefore(right) ? left : right;
    }

    private static BimWorkerArtifactUploadException failure(
        BimWorkerErrorCode code,
        String message
    ) {
        return new BimWorkerArtifactUploadException(code, message);
    }
}
