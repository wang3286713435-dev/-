package com.zhuoyu.delivery.visualization.bimlw.transfer;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerErrorCode;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerUploadContracts;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/** Stateful gateway for one exact remote-worker 8+1 upload package. */
public final class BimWorkerArtifactUploadService
    implements BimWorkerArtifactUploadOperations {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final BimWorkerAttemptAccessPort attemptAccess;
    private final BimWorkerArtifactStagingPort staging;
    private final BimWorkerArtifactPublicationHandoffPort publication;
    private final BimWorkerRequestReplayPort replayGuard;
    private final Clock clock;
    private final Limits limits;
    private final TokenIssuer tokens;
    private final Runnable beforePartClaim;
    private final Semaphore globalPartSlots;
    private final Map<String, SessionState> sessions = new ConcurrentHashMap<>();
    private final Map<String, SessionState> commands = new ConcurrentHashMap<>();

    public BimWorkerArtifactUploadService(
        BimWorkerAttemptAccessPort attemptAccess,
        BimWorkerArtifactStagingPort staging,
        BimWorkerArtifactPublicationHandoffPort publication,
        BimWorkerRequestReplayPort replayGuard,
        Clock clock,
        Limits limits
    ) {
        this(
            attemptAccess,
            staging,
            publication,
            replayGuard,
            clock,
            limits,
            prefix -> prefix + randomHex()
        );
    }

    BimWorkerArtifactUploadService(
        BimWorkerAttemptAccessPort attemptAccess,
        BimWorkerArtifactStagingPort staging,
        BimWorkerArtifactPublicationHandoffPort publication,
        BimWorkerRequestReplayPort replayGuard,
        Clock clock,
        Limits limits,
        TokenIssuer tokens
    ) {
        this(
            attemptAccess,
            staging,
            publication,
            replayGuard,
            clock,
            limits,
            tokens,
            () -> { }
        );
    }

    BimWorkerArtifactUploadService(
        BimWorkerAttemptAccessPort attemptAccess,
        BimWorkerArtifactStagingPort staging,
        BimWorkerArtifactPublicationHandoffPort publication,
        BimWorkerRequestReplayPort replayGuard,
        Clock clock,
        Limits limits,
        TokenIssuer tokens,
        Runnable beforePartClaim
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
        this.clock = Objects.requireNonNull(clock, "clock");
        this.limits = Objects.requireNonNull(limits, "limits");
        this.tokens = Objects.requireNonNull(tokens, "tokens");
        this.beforePartClaim = Objects.requireNonNull(
            beforePartClaim,
            "beforePartClaim"
        );
        this.globalPartSlots = new Semaphore(
            limits.maxConcurrentParts(),
            true
        );
    }

    public BimWorkerUploadContracts.MultipartCreateResponse create(
        BimWorkerUploadContracts.MultipartCreateRequest request,
        String authenticatedNodeId
    ) {
        BimWorkerUploadContracts.MultipartCreateRequest safe =
            Objects.requireNonNull(request, "request");
        Instant now = clock.instant();
        requireFresh(safe.metadata(), now);
        requireDeclaredArtifactSizes(safe);
        if (!replayGuard.consume(new BimWorkerRequestReplayPort.Request(
            authenticatedNodeId,
            safe.metadata().requestId(),
            BimWorkerRequestReplayPort.Operation.ARTIFACT_UPLOAD_CREATE,
            safe.metadata().sentAt(),
            now
        ))) {
            throw failure(
                BimWorkerErrorCode.REQUEST_REPLAYED,
                "worker request was already consumed"
            );
        }
        BimWorkerAttemptAccessPort.AuthorizedAttempt authorized = authorize(
            authenticatedNodeId,
            safe.binding(),
            safe.attemptCredential()
        );
        Instant expiresAt = earlier(
            now.plus(limits.sessionTimeToLive()),
            authorized.leaseExpiresAt()
        );
        requireLive(expiresAt, now);
        synchronized (sessions) {
            purgeExpired(now);
            SessionState replay = commands.get(safe.commandHandle());
            if (replay != null) {
                requireExactCreate(replay, safe, authorized);
                return responseForRetry(replay, safe.metadata());
            }
            if (sessions.size() >= limits.maxSessions()) {
                throw failure(
                    BimWorkerErrorCode.UPLOAD_BACKPRESSURE,
                    "artifact upload session capacity is busy"
                );
            }
            String batchHandle = issue("bimbatch_");
            String sessionHandle = issue("bimupload_");
            String uploadCredential = issue("bimuploadcred_");
            List<BimWorkerUploadContracts.UploadObjectTarget> targets =
                Arrays.stream(BimWorkerUploadContracts.UploadSlot.values())
                    .map(slot -> new BimWorkerUploadContracts.UploadObjectTarget(
                        slot,
                        issue("bimuploadobject_")
                    ))
                    .toList();
            BimWorkerUploadContracts.MultipartCreateResponse response =
                new BimWorkerUploadContracts.MultipartCreateResponse(
                    safe.metadata(),
                    safe.binding(),
                    batchHandle,
                    sessionHandle,
                    uploadCredential,
                    limits.partSizeBytes(),
                    targets,
                    true,
                    expiresAt
                );
            SessionState state = new SessionState(
                safe,
                authorized,
                response,
                limits.maxConcurrentPartsPerSession()
            );
            try {
                staging.create(state.createBatch(now, expiresAt));
            } catch (RuntimeException rejected) {
                abortQuietly(state, "artifact upload staging creation failed");
                throw failure(
                    BimWorkerErrorCode.ARTIFACT_SET_INVALID,
                    "artifact upload staging creation failed"
                );
            }
            sessions.put(sessionHandle, state);
            commands.put(safe.commandHandle(), state);
            return response;
        }
    }

    public BimWorkerUploadContracts.PartUploadResponse uploadPart(
        BimWorkerUploadContracts.PartUploadRequest request,
        String authenticatedNodeId,
        InputStream content
    ) {
        BimWorkerUploadContracts.PartUploadRequest safe =
            Objects.requireNonNull(request, "request");
        InputStream body = Objects.requireNonNull(content, "content");
        SessionState state = requireSession(safe.sessionHandle());
        requireSessionRequest(state, safe);
        reauthorizeSession(state, authenticatedNodeId);
        boolean globalAcquired = globalPartSlots.tryAcquire();
        if (!globalAcquired) {
            throw failure(
                BimWorkerErrorCode.UPLOAD_BACKPRESSURE,
                "artifact upload capacity is busy"
            );
        }
        boolean sessionAcquired = state.partSlots.tryAcquire();
        if (!sessionAcquired) {
            globalPartSlots.release();
            throw failure(
                BimWorkerErrorCode.UPLOAD_BACKPRESSURE,
                "artifact upload session is busy"
            );
        }
        boolean activePartClaimed = false;
        SlotState slot = null;
        PreparedPart prepared = null;
        try {
            beforePartClaim.run();
            synchronized (state) {
                if (state.invalidated
                    || sessions.get(state.response.sessionHandle()) != state) {
                    throw failure(
                        BimWorkerErrorCode.UPLOAD_SESSION_INVALID,
                        "artifact upload session is invalid"
                    );
                }
                if (state.finalizing) {
                    throw failure(
                        BimWorkerErrorCode.UPLOAD_BACKPRESSURE,
                        "artifact candidate handoff is already running"
                    );
                }
                state.activePartCalls++;
                activePartClaimed = true;
            }
            slot = state.slots.get(safe.slot());
            prepared = preparePart(state, slot, safe);
            return writePreparedPart(
                state,
                slot,
                prepared,
                safe,
                authenticatedNodeId,
                body
            );
        } catch (BimWorkerArtifactUploadException rejected) {
            if (isProtocolDrift(rejected.code())) {
                invalidate(state, rejected.getMessage());
            }
            throw rejected;
        } finally {
            if (slot != null && prepared != null) {
                synchronized (slot) {
                    slot.inFlight = false;
                }
            }
            if (activePartClaimed) {
                finishPartCall(state);
            }
            state.partSlots.release();
            globalPartSlots.release();
        }
    }

    public BimWorkerUploadContracts.MultipartFinalizeResponse finalizeUpload(
        BimWorkerUploadContracts.MultipartFinalizeRequest request,
        String authenticatedNodeId
    ) {
        BimWorkerUploadContracts.MultipartFinalizeRequest safe =
            Objects.requireNonNull(request, "request");
        SessionState state = requireSession(safe.sessionHandle());
        try {
            requireFinalizeRequest(state, safe);
        } catch (BimWorkerArtifactUploadException conflict) {
            invalidate(state, conflict.getMessage());
            throw conflict;
        }
        reauthorizeSession(state, authenticatedNodeId);
        BimWorkerArtifactUploadException incomplete = null;
        boolean recoveringPublicationOutcome = false;
        synchronized (state) {
            if (state.finalized) {
                return finalizedResponse(safe, true);
            }
            if (state.finalizing) {
                throw failure(
                    BimWorkerErrorCode.UPLOAD_BACKPRESSURE,
                    "artifact upload finalization is already running"
                );
            }
            if (state.activePartCalls > 0) {
                throw failure(
                    BimWorkerErrorCode.UPLOAD_BACKPRESSURE,
                    "artifact upload parts are still being written"
                );
            }
            if (!state.allSlotsComplete()) {
                incomplete = failure(
                    BimWorkerErrorCode.UPLOAD_INCOMPLETE,
                    "all nine artifact upload slots must be complete"
                );
            } else {
                recoveringPublicationOutcome =
                    state.publicationOutcomeUnknown;
                state.finalizing = true;
            }
        }
        if (incomplete != null) {
            invalidate(state, incomplete.getMessage());
            throw incomplete;
        }

        boolean publicationHandoffStarted = false;
        boolean publicationAccepted = false;
        boolean publicationOutcomeUnknown = false;
        try {
            if (recoveringPublicationOutcome) {
                publicationHandoffStarted = true;
                Optional<BimWorkerArtifactPublicationHandoffPort
                    .PublicationDecision> existing = Objects.requireNonNull(
                        publication.resolve(
                            new BimWorkerArtifactPublicationHandoffPort
                                .PublicationQuery(
                                    state.request.commandHandle(),
                                    state.response.batchHandle()
                                )
                        ),
                        "publication resolution"
                    );
                if (existing.isPresent()) {
                    BimWorkerArtifactPublicationHandoffPort
                        .PublicationDecision decision = existing.orElseThrow();
                    requireExactPublicationDecision(state, decision);
                    switch (decision.state()) {
                        case ACCEPTED, ALREADY_ACCEPTED ->
                            publicationAccepted = true;
                        case REJECTED -> throw failure(
                            BimWorkerErrorCode.PUBLICATION_REJECTED,
                            "artifact candidate publication was rejected"
                        );
                        case OUTCOME_UNKNOWN -> {
                            publicationOutcomeUnknown = true;
                            throw failure(
                                BimWorkerErrorCode.PUBLICATION_OUTCOME_UNKNOWN,
                                "artifact candidate handoff outcome is unknown"
                            );
                        }
                    }
                    if (publicationAccepted) {
                        return finalizedResponse(safe, true);
                    }
                }
                publicationHandoffStarted = false;
            }
            BimWorkerArtifactStagingPort.VerifiedBatch verified;
            try {
                verified = Objects.requireNonNull(
                    staging.verify(new BimWorkerArtifactStagingPort.VerifyBatch(
                        state.authorized.attemptId(),
                        state.authorized.jobId(),
                        state.response.batchHandle(),
                        state.request.commandHandle(),
                        state.request.inventoryDigest(),
                        state.stagingMembers()
                    )),
                        "verified batch"
                    );
            } catch (RuntimeException verificationFailure) {
                invalidate(state, "artifact upload verification failed");
                throw failure(
                    BimWorkerErrorCode.ARTIFACT_SET_INVALID,
                    "artifact upload verification failed"
                );
            }
            requireExactVerifiedBatch(state, verified);
            BimWorkerAttemptAccessPort.AuthorizedAttempt current =
                reauthorizeSession(state, authenticatedNodeId);
            BimWorkerArtifactPublicationHandoffPort.Candidate candidate =
                new BimWorkerArtifactPublicationHandoffPort.Candidate(
                    current,
                    state.response.batchHandle(),
                    state.request.commandHandle(),
                    state.request.inventoryDigest(),
                    verified,
                    clock.instant()
                );
            publicationHandoffStarted = true;
            BimWorkerArtifactPublicationHandoffPort.PublicationDecision decision =
                Objects.requireNonNull(
                    publication.accept(candidate),
                    "publication decision"
                );
            requireExactPublicationDecision(state, decision);
            switch (decision.state()) {
                case ACCEPTED, ALREADY_ACCEPTED -> publicationAccepted = true;
                case REJECTED -> throw failure(
                        BimWorkerErrorCode.PUBLICATION_REJECTED,
                        "artifact candidate publication was rejected"
                    );
                case OUTCOME_UNKNOWN -> {
                    publicationOutcomeUnknown = true;
                    throw failure(
                        BimWorkerErrorCode.PUBLICATION_OUTCOME_UNKNOWN,
                        "artifact candidate handoff outcome is unknown"
                    );
                }
            }
        } catch (BimWorkerArtifactUploadException lostAuthority) {
            if (lostAuthority.code()
                == BimWorkerErrorCode.PUBLICATION_OUTCOME_UNKNOWN) {
                publicationOutcomeUnknown = true;
            } else {
                invalidate(state, lostAuthority.getMessage());
            }
            throw lostAuthority;
        } catch (RuntimeException outcomeUnknown) {
            if (!publicationHandoffStarted) {
                invalidate(state, "artifact upload verification failed");
                throw failure(
                    BimWorkerErrorCode.ARTIFACT_SET_INVALID,
                    "artifact upload verification failed"
                );
            }
            publicationOutcomeUnknown = true;
            throw failure(
                BimWorkerErrorCode.PUBLICATION_OUTCOME_UNKNOWN,
                "artifact candidate handoff outcome is unknown"
            );
        } finally {
            finishFinalization(
                state,
                publicationAccepted,
                publicationOutcomeUnknown
            );
        }
        return finalizedResponse(safe, false);
    }

    private static void requireExactPublicationDecision(
        SessionState state,
        BimWorkerArtifactPublicationHandoffPort.PublicationDecision decision
    ) {
        if (!state.request.commandHandle().equals(decision.commandHandle())
            || !state.response.batchHandle().equals(decision.batchHandle())) {
            throw failure(
                BimWorkerErrorCode.ARTIFACT_SET_INVALID,
                "publication decision does not match the verified candidate"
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

    private static BimWorkerUploadContracts.MultipartCreateResponse
        responseForRetry(
            SessionState state,
            BimWorkerProtocolV1.Metadata metadata
        ) {
        BimWorkerUploadContracts.MultipartCreateResponse original =
            state.response;
        return new BimWorkerUploadContracts.MultipartCreateResponse(
            metadata,
            original.binding(),
            original.batchHandle(),
            original.sessionHandle(),
            original.uploadCredential(),
            original.partSizeBytes(),
            original.targets(),
            !state.allSlotsComplete()
                && !state.finalized
                && !state.publicationOutcomeUnknown
                && !state.invalidated,
            original.expiresAt()
        );
    }

    private static void requireFinalizeRequest(
        SessionState state,
        BimWorkerUploadContracts.MultipartFinalizeRequest request
    ) {
        if (!state.request.binding().equals(request.binding())
            || !constantTimeEquals(
                state.request.attemptCredential(),
                request.attemptCredential()
            )
            || !state.response.batchHandle().equals(request.batchHandle())
            || !state.request.commandHandle().equals(request.commandHandle())
            || !state.request.inventoryDigest().equals(request.inventoryDigest())
            || !constantTimeEquals(
                state.response.uploadCredential(),
                request.uploadCredential()
            )) {
            throw failure(
                BimWorkerErrorCode.ARTIFACT_SET_INVALID,
                "artifact upload finalization binding is invalid"
            );
        }
    }

    private static void requireExactVerifiedBatch(
        SessionState state,
        BimWorkerArtifactStagingPort.VerifiedBatch verified
    ) {
        if (!state.response.batchHandle().equals(verified.batchHandle())
            || verified.members().size()
                != BimWorkerUploadContracts.UploadSlot.values().length) {
            throw failure(
                BimWorkerErrorCode.ARTIFACT_SET_INVALID,
                "server-side artifact verification is incomplete"
            );
        }
        List<BimWorkerArtifactStagingPort.StagingMember> expected =
            state.stagingMembers();
        for (int index = 0; index < expected.size(); index++) {
            BimWorkerArtifactStagingPort.StagingMember expectedMember =
                expected.get(index);
            BimWorkerArtifactStagingPort.VerifiedMember actual =
                verified.members().get(index);
            BimWorkerUploadContracts.UploadMember declared =
                expectedMember.member();
            if (actual.slot() != declared.slot()
                || !actual.objectHandle().equals(expectedMember.objectHandle())
                || actual.sizeBytes() != declared.sizeBytes()
                || !actual.contentSha256().equals(declared.contentSha256())
                || !actual.mimeType().equals(declared.mimeType())) {
                throw failure(
                    BimWorkerErrorCode.ARTIFACT_SET_DIGEST_MISMATCH,
                    "server-side artifact verification does not match the declared package"
                );
            }
        }
    }

    private BimWorkerUploadContracts.PartUploadResponse writePreparedPart(
        SessionState state,
        SlotState slot,
        PreparedPart prepared,
        BimWorkerUploadContracts.PartUploadRequest request,
        String authenticatedNodeId,
        InputStream content
    ) {
        ExactPartInputStream exact = new ExactPartInputStream(
            content,
            request.length()
        );
        try {
            if (prepared.idempotentReplay()) {
                exact.transferTo(OutputStream.nullOutputStream());
                exact.requireExact(request.contentSha256());
                if (content.read() != -1) {
                    throw failure(
                        BimWorkerErrorCode.UPLOAD_PART_MISMATCH,
                        "artifact upload replay contains trailing bytes"
                    );
                }
                requireActiveSession(state);
                return partResponse(request, prepared.receiptHandle());
            }
            staging.append(
                new BimWorkerArtifactStagingPort.WritePart(
                    state.authorized.attemptId(),
                    state.response.batchHandle(),
                    request.slot(),
                    request.objectHandle(),
                    request.partNumber(),
                    request.offset(),
                    request.length(),
                    request.contentSha256(),
                    request.finalPart(),
                    prepared.receiptHandle()
                ),
                exact
            );
            exact.requireExact(request.contentSha256());
            if (content.read() != -1) {
                throw failure(
                    BimWorkerErrorCode.UPLOAD_PART_MISMATCH,
                    "artifact upload part contains trailing bytes"
                );
            }
            requireActiveSession(state);
            if (request.finalPart()) {
                reauthorizeSession(state, authenticatedNodeId);
                staging.complete(
                    new BimWorkerArtifactStagingPort.CompleteObject(
                        state.authorized.attemptId(),
                        state.response.batchHandle(),
                        slot.member.slot(),
                        slot.objectHandle,
                        slot.member.sizeBytes(),
                        slot.member.contentSha256(),
                        slot.member.mimeType()
                    )
                );
            }
            requireActiveSession(state);
            synchronized (slot) {
                slot.parts.add(prepared.record());
                slot.nextOffset += request.length();
                slot.completed = request.finalPart();
            }
            return partResponse(request, prepared.receiptHandle());
        } catch (BimWorkerArtifactUploadException rejected) {
            invalidate(state, rejected.getMessage());
            throw rejected;
        } catch (IOException | RuntimeException rejected) {
            invalidate(state, "artifact upload part was rejected");
            throw failure(
                BimWorkerErrorCode.UPLOAD_PART_MISMATCH,
                "artifact upload part was rejected"
            );
        }
    }

    private PreparedPart preparePart(
        SessionState state,
        SlotState slot,
        BimWorkerUploadContracts.PartUploadRequest request
    ) {
        if (slot == null || !slot.objectHandle.equals(request.objectHandle())) {
            throw failure(
                BimWorkerErrorCode.UPLOAD_PART_MISMATCH,
                "artifact upload target does not belong to this session"
            );
        }
        synchronized (slot) {
            if (slot.inFlight) {
                throw failure(
                    BimWorkerErrorCode.UPLOAD_BACKPRESSURE,
                    "artifact upload slot is busy"
                );
            }
            PartRecord replay = slot.find(request.partNumber());
            if (replay != null) {
                if (replay.matches(request)) {
                    slot.inFlight = true;
                    return new PreparedPart(
                        replay.receiptHandle(),
                        replay,
                        true
                    );
                }
                throw failure(
                    BimWorkerErrorCode.UPLOAD_PART_MISMATCH,
                    "artifact upload replay conflicts with the recorded part"
                );
            }
            if (slot.completed) {
                if (replay != null && replay.matches(request)) {
                    throw failure(
                        BimWorkerErrorCode.UPLOAD_SESSION_REPLAYED,
                        "artifact upload part was already completed"
                    );
                }
                throw failure(
                    BimWorkerErrorCode.UPLOAD_PART_MISMATCH,
                    "artifact upload slot is already complete"
                );
            }
            int expectedPart = slot.parts.size() + 1;
            if (request.partNumber() != expectedPart
                || request.offset() != slot.nextOffset) {
                throw failure(
                    BimWorkerErrorCode.UPLOAD_PART_OUT_OF_ORDER,
                    "artifact upload parts must be sequential"
                );
            }
            long remaining = slot.member.sizeBytes() - slot.nextOffset;
            int expectedLength = (int) Math.min(
                state.response.partSizeBytes(),
                remaining
            );
            boolean expectedFinal = request.length() == remaining;
            if (request.length() != expectedLength
                || request.finalPart() != expectedFinal) {
                throw failure(
                    BimWorkerErrorCode.UPLOAD_PART_MISMATCH,
                    "artifact upload part boundary is invalid"
                );
            }
            slot.inFlight = true;
            String receipt = issue("bimpart_");
            return new PreparedPart(
                receipt,
                new PartRecord(
                    request.partNumber(),
                    request.offset(),
                    request.length(),
                    request.contentSha256(),
                    request.finalPart(),
                    receipt
                ),
                false
            );
        }
    }

    private BimWorkerUploadContracts.PartUploadResponse partResponse(
        BimWorkerUploadContracts.PartUploadRequest request,
        String receiptHandle
    ) {
        return new BimWorkerUploadContracts.PartUploadResponse(
            request.metadata(),
            request.binding(),
            request.sessionHandle(),
            request.slot(),
            request.objectHandle(),
            request.partNumber(),
            receiptHandle,
            request.offset() + request.length(),
            clock.instant()
        );
    }

    private SessionState requireSession(String sessionHandle) {
        SessionState state = sessions.get(sessionHandle);
        if (state == null || state.invalidated) {
            throw failure(
                BimWorkerErrorCode.UPLOAD_SESSION_INVALID,
                "artifact upload session is invalid"
            );
        }
        return state;
    }

    private BimWorkerAttemptAccessPort.AuthorizedAttempt reauthorizeSession(
        SessionState state,
        String authenticatedNodeId
    ) {
        try {
            BimWorkerAttemptAccessPort.AuthorizedAttempt authorized = authorize(
                authenticatedNodeId,
                state.request.binding(),
                state.request.attemptCredential()
            );
            requireSameAttempt(state.authorized, authorized);
            requireSessionLive(state, authorized, clock.instant());
            requireActiveSession(state);
            return authorized;
        } catch (BimWorkerArtifactUploadException lostAuthority) {
            invalidate(state, lostAuthority.getMessage());
            throw lostAuthority;
        }
    }

    private void requireActiveSession(SessionState state) {
        if (state.invalidated
            || sessions.get(state.response.sessionHandle()) != state) {
            throw failure(
                BimWorkerErrorCode.UPLOAD_SESSION_INVALID,
                "artifact upload session is invalid"
            );
        }
    }

    private static void requireSessionRequest(
        SessionState state,
        BimWorkerUploadContracts.PartUploadRequest request
    ) {
        if (!state.request.binding().equals(request.binding())
            || !constantTimeEquals(
                state.response.uploadCredential(),
                request.uploadCredential()
            )) {
            throw failure(
                BimWorkerErrorCode.UPLOAD_SESSION_INVALID,
                "artifact upload session binding is invalid"
            );
        }
    }

    private static void requireSameAttempt(
        BimWorkerAttemptAccessPort.AuthorizedAttempt expected,
        BimWorkerAttemptAccessPort.AuthorizedAttempt actual
    ) {
        if (!sameAttempt(expected, actual)) {
            throw failure(
                BimWorkerErrorCode.ATTEMPT_BINDING_MISMATCH,
                "artifact upload attempt binding changed"
            );
        }
    }

    private static void requireSessionLive(
        SessionState state,
        BimWorkerAttemptAccessPort.AuthorizedAttempt authorized,
        Instant now
    ) {
        if (!state.response.expiresAt().isAfter(now)
            || !authorized.leaseExpiresAt().isAfter(now)) {
            throw failure(
                BimWorkerErrorCode.UPLOAD_SESSION_EXPIRED,
                "artifact upload session is expired"
            );
        }
    }

    private void invalidate(SessionState state, String reason) {
        String abortReason = null;
        synchronized (state) {
            if (state.finalized) return;
            state.invalidated = true;
            sessions.remove(state.response.sessionHandle(), state);
            commands.remove(state.request.commandHandle(), state);
            if (!state.abortPending && !state.abortStarted) {
                state.abortPending = true;
                state.abortReason = reason;
            }
            abortReason = claimDeferredAbort(state);
        }
        if (abortReason != null) abortQuietly(state, abortReason);
    }

    private void finishPartCall(SessionState state) {
        String abortReason;
        synchronized (state) {
            state.activePartCalls--;
            if (state.activePartCalls < 0) {
                throw new IllegalStateException(
                    "artifact upload active part count underflow"
                );
            }
            abortReason = claimDeferredAbort(state);
        }
        if (abortReason != null) abortQuietly(state, abortReason);
    }

    private void finishFinalization(
        SessionState state,
        boolean publicationAccepted,
        boolean publicationOutcomeUnknown
    ) {
        String abortReason;
        synchronized (state) {
            if (publicationAccepted) {
                state.finalized = true;
                state.publicationOutcomeUnknown = false;
                state.abortPending = false;
                state.abortReason = null;
            } else if (publicationOutcomeUnknown) {
                state.publicationOutcomeUnknown = true;
            }
            state.finalizing = false;
            abortReason = claimDeferredAbort(state);
        }
        if (abortReason != null) abortQuietly(state, abortReason);
    }

    private static String claimDeferredAbort(SessionState state) {
        if (!state.abortPending
            || state.abortStarted
            || state.activePartCalls > 0
            || state.finalizing
            || state.publicationOutcomeUnknown
            || state.finalized) {
            return null;
        }
        state.abortStarted = true;
        state.abortPending = false;
        return state.abortReason == null
            ? "artifact upload session invalidated"
            : state.abortReason;
    }

    private static boolean isProtocolDrift(BimWorkerErrorCode code) {
        return code == BimWorkerErrorCode.UPLOAD_PART_OUT_OF_ORDER
            || code == BimWorkerErrorCode.UPLOAD_PART_MISMATCH
            || code == BimWorkerErrorCode.UPLOAD_SESSION_REPLAYED;
    }

    private static boolean constantTimeEquals(String left, String right) {
        if (left == null || right == null) return false;
        return MessageDigest.isEqual(
            left.getBytes(StandardCharsets.US_ASCII),
            right.getBytes(StandardCharsets.US_ASCII)
        );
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
                throw failure(
                    BimWorkerErrorCode.ATTEMPT_BINDING_MISMATCH,
                    "artifact upload authority returned another attempt binding"
                );
            }
            return authorized;
        } catch (BimWorkerArtifactUploadException stable) {
            throw stable;
        } catch (RuntimeException denied) {
            throw failure(
                BimWorkerErrorCode.ATTEMPT_CREDENTIAL_INVALID,
                "artifact upload attempt ownership is unavailable"
            );
        }
    }

    private void purgeExpired(Instant now) {
        for (SessionState state : List.copyOf(sessions.values())) {
            if (!state.response.expiresAt().isAfter(now)) {
                boolean finalized;
                synchronized (state) {
                    finalized = state.finalized;
                    if (finalized) {
                        state.invalidated = true;
                        sessions.remove(
                            state.response.sessionHandle(),
                            state
                        );
                        commands.remove(
                            state.request.commandHandle(),
                            state
                        );
                    }
                }
                if (!finalized) invalidate(
                    state,
                    "artifact upload session expired"
                );
            }
        }
    }

    private void abortQuietly(SessionState state, String reason) {
        try {
            staging.abort(new BimWorkerArtifactStagingPort.AbortBatch(
                state.authorized.attemptId(),
                state.response.batchHandle(),
                reason
            ));
        } catch (RuntimeException ignored) {
            // A reconciler owns physical cleanup if an immediate abort fails.
        }
    }

    private static void requireExactCreate(
        SessionState existing,
        BimWorkerUploadContracts.MultipartCreateRequest request,
        BimWorkerAttemptAccessPort.AuthorizedAttempt authorized
    ) {
        if (!sameCreateCommand(existing.request, request)
            || !sameAttempt(existing.authorized, authorized)) {
            throw failure(
                BimWorkerErrorCode.REQUEST_REPLAYED,
                "artifact upload create command conflicts with an existing session"
            );
        }
    }

    private static boolean sameCreateCommand(
        BimWorkerUploadContracts.MultipartCreateRequest left,
        BimWorkerUploadContracts.MultipartCreateRequest right
    ) {
        return left.binding().equals(right.binding())
            && constantTimeEquals(
                left.attemptCredential(),
                right.attemptCredential()
            )
            && left.commandHandle().equals(right.commandHandle())
            && left.packageSchemaVersion().equals(right.packageSchemaVersion())
            && left.members().equals(right.members())
            && left.inventoryDigest().equals(right.inventoryDigest());
    }

    private static boolean sameAttempt(
        BimWorkerAttemptAccessPort.AuthorizedAttempt left,
        BimWorkerAttemptAccessPort.AuthorizedAttempt right
    ) {
        return left.attemptId() == right.attemptId()
            && left.jobId() == right.jobId()
            && left.binding().equals(right.binding())
            && left.source().equals(right.source());
    }

    private static Instant earlier(Instant left, Instant right) {
        return left.isBefore(right) ? left : right;
    }

    private void requireFresh(
        BimWorkerProtocolV1.Metadata metadata,
        Instant now
    ) {
        Duration skew = limits.maxClockSkew();
        if (metadata.sentAt().isBefore(now.minus(skew))
            || metadata.sentAt().isAfter(now.plus(skew))) {
            throw failure(
                BimWorkerErrorCode.CLOCK_SKEW_TOO_LARGE,
                "worker request time is outside the accepted window"
            );
        }
    }

    private void requireDeclaredArtifactSizes(
        BimWorkerUploadContracts.MultipartCreateRequest request
    ) {
        long total = 0L;
        try {
            for (BimWorkerUploadContracts.UploadMember member
                : request.members()) {
                long maximum = limits.maxBytesBySlot().get(member.slot());
                if (member.sizeBytes() > maximum) {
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

    private static void requireLive(Instant expiresAt, Instant now) {
        if (!expiresAt.isAfter(now)) {
            throw failure(
                BimWorkerErrorCode.LEASE_EXPIRED,
                "artifact upload attempt lease is expired"
            );
        }
    }

    private String issue(String prefix) {
        String value = Objects.requireNonNull(tokens.issue(prefix), "token");
        if (!value.matches(java.util.regex.Pattern.quote(prefix)
            + "[0-9a-f]{64}")) {
            throw new IllegalArgumentException("issued opaque handle is invalid");
        }
        return value;
    }

    private static String randomHex() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private static BimWorkerArtifactUploadException failure(
        BimWorkerErrorCode code,
        String message
    ) {
        return new BimWorkerArtifactUploadException(code, message);
    }

    public record Limits(
        Duration sessionTimeToLive,
        Duration maxClockSkew,
        int partSizeBytes,
        int maxSessions,
        int maxConcurrentParts,
        int maxConcurrentPartsPerSession,
        Map<BimWorkerUploadContracts.UploadSlot, Long> maxBytesBySlot,
        long maxPackageBytes
    ) {
        public Limits {
            sessionTimeToLive = Objects.requireNonNull(
                sessionTimeToLive,
                "sessionTimeToLive"
            );
            if (sessionTimeToLive.isZero() || sessionTimeToLive.isNegative()) {
                throw new IllegalArgumentException(
                    "sessionTimeToLive must be positive"
                );
            }
            maxClockSkew = Objects.requireNonNull(
                maxClockSkew,
                "maxClockSkew"
            );
            if (maxClockSkew.isZero() || maxClockSkew.isNegative()) {
                throw new IllegalArgumentException(
                    "maxClockSkew must be positive"
                );
            }
            if (partSizeBytes < 5 * 1024 * 1024
                || partSizeBytes > BimWorkerUploadContracts.MAX_PART_BYTES) {
                throw new IllegalArgumentException(
                    "partSizeBytes must be between 5 MiB and 64 MiB"
                );
            }
            if (maxSessions < 1
                || maxConcurrentParts < 1
                || maxConcurrentPartsPerSession < 1
                || maxConcurrentPartsPerSession > maxConcurrentParts) {
                throw new IllegalArgumentException(
                    "upload concurrency limits are invalid"
                );
            }
            Objects.requireNonNull(maxBytesBySlot, "maxBytesBySlot");
            EnumMap<BimWorkerUploadContracts.UploadSlot, Long> canonical =
                new EnumMap<>(BimWorkerUploadContracts.UploadSlot.class);
            canonical.putAll(maxBytesBySlot);
            if (canonical.size()
                != BimWorkerUploadContracts.UploadSlot.values().length) {
                throw new IllegalArgumentException(
                    "maxBytesBySlot must define all nine upload slots"
                );
            }
            long maximumDeclaredPackage = 0L;
            try {
                for (BimWorkerUploadContracts.UploadSlot slot
                    : BimWorkerUploadContracts.UploadSlot.values()) {
                    Long maximum = canonical.get(slot);
                    if (maximum == null || maximum < 1L) {
                        throw new IllegalArgumentException(
                            "all upload slot size limits must be positive"
                        );
                    }
                    maximumDeclaredPackage = Math.addExact(
                        maximumDeclaredPackage,
                        maximum
                    );
                }
            } catch (ArithmeticException overflow) {
                throw new IllegalArgumentException(
                    "upload slot size limits overflow the package range",
                    overflow
                );
            }
            if (maxPackageBytes < 1L
                || maxPackageBytes > maximumDeclaredPackage) {
                throw new IllegalArgumentException(
                    "maxPackageBytes must fit within the slot limits"
                );
            }
            maxBytesBySlot = Map.copyOf(canonical);
        }
    }

    @FunctionalInterface
    interface TokenIssuer {
        String issue(String prefix);
    }

    private static final class SessionState {

        private final BimWorkerUploadContracts.MultipartCreateRequest request;
        private final BimWorkerAttemptAccessPort.AuthorizedAttempt authorized;
        private final BimWorkerUploadContracts.MultipartCreateResponse response;
        private final Semaphore partSlots;
        private final Map<BimWorkerUploadContracts.UploadSlot, SlotState> slots =
            new EnumMap<>(BimWorkerUploadContracts.UploadSlot.class);
        private boolean finalizing;
        private int activePartCalls;
        private boolean abortPending;
        private boolean abortStarted;
        private String abortReason;
        private boolean publicationOutcomeUnknown;
        private volatile boolean finalized;
        private volatile boolean invalidated;

        private SessionState(
            BimWorkerUploadContracts.MultipartCreateRequest request,
            BimWorkerAttemptAccessPort.AuthorizedAttempt authorized,
            BimWorkerUploadContracts.MultipartCreateResponse response,
            int maxConcurrentPartsPerSession
        ) {
            this.request = request;
            this.authorized = authorized;
            this.response = response;
            this.partSlots = new Semaphore(maxConcurrentPartsPerSession, true);
            for (int index = 0; index < request.members().size(); index++) {
                slots.put(
                    request.members().get(index).slot(),
                    new SlotState(
                        request.members().get(index),
                        response.targets().get(index).objectHandle()
                    )
                );
            }
        }

        private BimWorkerArtifactStagingPort.CreateBatch createBatch(
            Instant createdAt,
            Instant expiresAt
        ) {
            List<BimWorkerArtifactStagingPort.StagingMember> members =
                new ArrayList<>();
            for (BimWorkerUploadContracts.UploadSlot slot
                : BimWorkerUploadContracts.UploadSlot.values()) {
                SlotState state = slots.get(slot);
                members.add(new BimWorkerArtifactStagingPort.StagingMember(
                    state.member,
                    state.objectHandle
                ));
            }
            return new BimWorkerArtifactStagingPort.CreateBatch(
                authorized.attemptId(),
                authorized.jobId(),
                authorized.binding(),
                response.batchHandle(),
                request.commandHandle(),
                authorized.source().sourceBindingDigest(),
                request.packageSchemaVersion(),
                request.inventoryDigest(),
                members,
                createdAt,
                expiresAt
            );
        }

        private List<BimWorkerArtifactStagingPort.StagingMember>
            stagingMembers() {
            List<BimWorkerArtifactStagingPort.StagingMember> members =
                new ArrayList<>();
            for (BimWorkerUploadContracts.UploadSlot slot
                : BimWorkerUploadContracts.UploadSlot.values()) {
                SlotState state = slots.get(slot);
                members.add(new BimWorkerArtifactStagingPort.StagingMember(
                    state.member,
                    state.objectHandle
                ));
            }
            return List.copyOf(members);
        }

        private boolean allSlotsComplete() {
            return slots.values().stream().allMatch(slot -> slot.completed);
        }

    }

    private static final class SlotState {

        private final BimWorkerUploadContracts.UploadMember member;
        private final String objectHandle;
        private final List<PartRecord> parts = new ArrayList<>();
        private long nextOffset;
        private boolean completed;
        private boolean inFlight;

        private SlotState(
            BimWorkerUploadContracts.UploadMember member,
            String objectHandle
        ) {
            this.member = member;
            this.objectHandle = objectHandle;
        }

        private PartRecord find(int partNumber) {
            if (partNumber < 1 || partNumber > parts.size()) return null;
            return parts.get(partNumber - 1);
        }
    }

    private record PreparedPart(
        String receiptHandle,
        PartRecord record,
        boolean idempotentReplay
    ) {
    }

    private record PartRecord(
        int partNumber,
        long offset,
        int length,
        String contentSha256,
        boolean finalPart,
        String receiptHandle
    ) {
        private boolean matches(
            BimWorkerUploadContracts.PartUploadRequest request
        ) {
            return partNumber == request.partNumber()
                && offset == request.offset()
                && length == request.length()
                && contentSha256.equals(request.contentSha256())
                && finalPart == request.finalPart();
        }
    }

    private static final class ExactPartInputStream extends FilterInputStream {

        private final int expectedLength;
        private final MessageDigest digest;
        private int count;

        private ExactPartInputStream(InputStream input, int expectedLength) {
            super(input);
            this.expectedLength = expectedLength;
            try {
                this.digest = MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException(
                    "SHA-256 is unavailable",
                    impossible
                );
            }
        }

        @Override
        public int read() throws IOException {
            if (count >= expectedLength) return -1;
            int value = super.read();
            if (value >= 0) {
                digest.update((byte) value);
                count++;
            }
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length)
            throws IOException {
            if (count >= expectedLength) return -1;
            int allowed = Math.min(length, expectedLength - count);
            int read = super.read(buffer, offset, allowed);
            if (read > 0) {
                digest.update(buffer, offset, read);
                count += read;
            }
            return read;
        }

        private void requireExact(String expectedDigest) {
            if (count != expectedLength
                || !constantTimeEquals(
                    HexFormat.of().formatHex(digest.digest()),
                    expectedDigest
                )) {
                throw failure(
                    BimWorkerErrorCode.UPLOAD_PART_MISMATCH,
                    "artifact upload part length or digest does not match"
                );
            }
        }
    }
}
