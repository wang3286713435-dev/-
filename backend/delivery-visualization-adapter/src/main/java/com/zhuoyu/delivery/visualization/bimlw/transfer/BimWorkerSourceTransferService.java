package com.zhuoyu.delivery.visualization.bimlw.transfer;

import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantClaim;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerAttemptContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerErrorCode;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerTransferContracts;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

/** Stateful instance-bound facade that streams one exact MinIO model source. */
public final class BimWorkerSourceTransferService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private final BimWorkerAttemptAccessPort attemptAccess;
    private final BimWorkerExactSourcePort exactSource;
    private final BimWorkerRequestReplayPort replayGuard;
    private final Clock clock;
    private final Limits limits;
    private final TokenIssuer tokens;
    private final String issuerInstanceHandle;
    private final Semaphore rangeSlots;
    private final Map<String, TicketState> tickets = new ConcurrentHashMap<>();
    private final Map<String, SessionState> sessions = new ConcurrentHashMap<>();

    public BimWorkerSourceTransferService(
        BimWorkerAttemptAccessPort attemptAccess,
        BimWorkerExactSourcePort exactSource,
        BimWorkerRequestReplayPort replayGuard,
        Clock clock,
        Limits limits
    ) {
        this(
            attemptAccess,
            exactSource,
            replayGuard,
            clock,
            limits,
            prefix -> prefix + randomHex()
        );
    }

    BimWorkerSourceTransferService(
        BimWorkerAttemptAccessPort attemptAccess,
        BimWorkerExactSourcePort exactSource,
        BimWorkerRequestReplayPort replayGuard,
        Clock clock,
        Limits limits,
        TokenIssuer tokens
    ) {
        this.attemptAccess = Objects.requireNonNull(
            attemptAccess,
            "attemptAccess"
        );
        this.exactSource = Objects.requireNonNull(exactSource, "exactSource");
        this.replayGuard = Objects.requireNonNull(
            replayGuard,
            "replayGuard"
        );
        this.clock = Objects.requireNonNull(clock, "clock");
        this.limits = Objects.requireNonNull(limits, "limits");
        this.tokens = Objects.requireNonNull(tokens, "tokens");
        this.issuerInstanceHandle = requireOpaque(
            tokens.issue("biminstance_"),
            "biminstance_",
            "issuerInstanceHandle"
        );
        this.rangeSlots = new Semaphore(limits.maxConcurrentRanges(), true);
    }

    public BimWorkerTransferContracts.ExportTicket issueTicket(
        BimWorkerProtocolV1.Metadata metadata,
        BimWorkerProtocolV1.WorkerBinding binding,
        String attemptCredential,
        String authenticatedNodeId
    ) {
        Objects.requireNonNull(metadata, "metadata");
        Instant now = clock.instant();
        requireFresh(metadata, now);
        if (!replayGuard.consume(new BimWorkerRequestReplayPort.Request(
            authenticatedNodeId,
            metadata.requestId(),
            BimWorkerRequestReplayPort.Operation.SOURCE_EXPORT_TICKET,
            metadata.sentAt(),
            now
        ))) {
            throw failure(
                BimWorkerErrorCode.REQUEST_REPLAYED,
                "worker request was already consumed"
            );
        }
        BimWorkerAttemptAccessPort.AuthorizedAttempt authorized = authorize(
            authenticatedNodeId,
            binding,
            attemptCredential
        );
        Instant expiresAt = earlier(
            now.plus(limits.ticketTimeToLive()),
            authorized.leaseExpiresAt()
        );
        requireLive(expiresAt, now, BimWorkerErrorCode.LEASE_EXPIRED);
        synchronized (tickets) {
            purgeExpired(now);
            if (tickets.size() >= limits.maxTickets()) {
                throw failure(
                    BimWorkerErrorCode.TRANSFER_BACKPRESSURE,
                    "source transfer ticket capacity is busy"
                );
            }
            String raw = requireOpaque(
                tokens.issue("bimexport_"),
                "bimexport_",
                "ticketCredential"
            );
            tickets.put(
                digestCredential(raw),
                new TicketState(authorized, expiresAt)
            );
            return new BimWorkerTransferContracts.ExportTicket(
                raw,
                issuerInstanceHandle,
                binding.nodeId(),
                binding.attemptHandle(),
                BimWorkerTransferContracts.TransferAction.MODEL_SOURCE_READ,
                authorized.source().sourceHandle(),
                authorized.source().sourceBindingDigest(),
                authorized.source().sizeBytes(),
                binding.leaseEpoch(),
                binding.fencingTokenDigest(),
                now,
                expiresAt
            );
        }
    }

    public BimWorkerTransferContracts.TransferSession exchange(
        BimWorkerTransferContracts.TicketExchangeRequest request,
        String authenticatedNodeId
    ) {
        BimWorkerTransferContracts.TicketExchangeRequest safe =
            Objects.requireNonNull(request, "request");
        Instant now = clock.instant();
        if (!issuerInstanceHandle.equals(safe.issuerInstanceHandle())) {
            throw failure(
                BimWorkerErrorCode.TRANSFER_SESSION_INSTANCE_MISMATCH,
                "source export ticket belongs to another service instance"
            );
        }
        TicketState ticket;
        synchronized (tickets) {
            purgeExpired(now);
            ticket = tickets.get(digestCredential(safe.ticketCredential()));
            if (ticket == null) {
                throw failure(
                    BimWorkerErrorCode.EXPORT_TICKET_INVALID,
                    "source export ticket is invalid"
                );
            }
            if (ticket.consumed) {
                throw failure(
                    BimWorkerErrorCode.EXPORT_TICKET_REPLAYED,
                    "source export ticket was already used"
                );
            }
            ticket.consumed = true;
        }
        BimWorkerProtocolV1.WorkerBinding requestBinding =
            new BimWorkerProtocolV1.WorkerBinding(
                safe.nodeId(),
                safe.attemptHandle(),
                safe.leaseEpoch(),
                safe.fencingTokenDigest()
            );
        requireBinding(ticket.authorized.binding(), requestBinding);
        BimWorkerAttemptAccessPort.AuthorizedAttempt authorized = authorize(
            authenticatedNodeId,
            requestBinding,
            safe.attemptCredential()
        );
        requireSameAttempt(ticket.authorized, authorized);
        BimWorkerExactSourcePort.SourceAccess access = null;
        BimWorkerExactSourcePort.SourceDescription description;
        try {
            access = exactSource.open(new ExactSourceGrantClaim(
                authorized.attemptId(),
                authorized.jobId(),
                authorized.binding().leaseEpoch(),
                authorized.fencingToken()
            ));
            description = Objects.requireNonNull(
                access.describe(),
                "source description"
            );
            requireExactSource(authorized, description);
        } catch (RuntimeException rejected) {
            closeQuietly(access);
            throw failure(
                BimWorkerErrorCode.SOURCE_BINDING_CHANGED,
                "exact source ownership is unavailable",
                rejected
            );
        }
        Instant expiresAt = earlier(
            now.plus(limits.sessionTimeToLive()),
            earlier(
                authorized.leaseExpiresAt(),
                description.grantExpiresAt()
            )
        );
        if (!expiresAt.isAfter(now)) {
            closeQuietly(access);
            throw failure(
                BimWorkerErrorCode.TRANSFER_SESSION_EXPIRED,
                "source transfer session is expired"
            );
        }
        synchronized (sessions) {
            purgeExpired(now);
            if (sessions.size() >= limits.maxSessions()) {
                closeQuietly(access);
                throw failure(
                    BimWorkerErrorCode.TRANSFER_BACKPRESSURE,
                    "source transfer session capacity is busy"
                );
            }
            String raw = requireOpaque(
                tokens.issue("bimsession_"),
                "bimsession_",
                "sessionCredential"
            );
            sessions.put(
                digestCredential(raw),
                new SessionState(
                    authorized,
                    access,
                    description,
                    expiresAt
                )
            );
            return new BimWorkerTransferContracts.TransferSession(
                raw,
                issuerInstanceHandle,
                authorized.binding().nodeId(),
                authorized.binding().attemptHandle(),
                authorized.source().sourceHandle(),
                authorized.binding().leaseEpoch(),
                authorized.binding().fencingTokenDigest(),
                authorized.source().sourceBindingDigest(),
                description.sizeBytes(),
                description.contentSha256(),
                BimWorkerTransferContracts.MAX_RANGE_BYTES,
                0L,
                now,
                expiresAt
            );
        }
    }

    public TransferRange openRange(
        BimWorkerTransferContracts.RangeRequest request,
        String authenticatedNodeId
    ) {
        purgeExpired(clock.instant());
        BimWorkerTransferContracts.RangeRequest safe = Objects.requireNonNull(
            request,
            "request"
        );
        String key = digestCredential(safe.sessionCredential());
        SessionState state = sessions.get(key);
        if (!issuerInstanceHandle.equals(safe.issuerInstanceHandle())) {
            if (state != null) invalidateSession(key, state);
            throw failure(
                BimWorkerErrorCode.TRANSFER_SESSION_INSTANCE_MISMATCH,
                "source transfer session belongs to another service instance"
            );
        }
        if (state == null) {
            throw failure(
                BimWorkerErrorCode.TRANSFER_SESSION_INVALID,
                "source transfer session is invalid"
            );
        }
        BimWorkerProtocolV1.WorkerBinding requestBinding =
            new BimWorkerProtocolV1.WorkerBinding(
                safe.nodeId(),
                safe.attemptHandle(),
                safe.leaseEpoch(),
                safe.fencingTokenDigest()
            );
        try {
            synchronized (state) {
                requireSessionReady(state, requestBinding, safe);
                state.inFlight = true;
            }
        } catch (RuntimeException failure) {
            invalidateSession(key, state);
            throw failure;
        }
        if (!rangeSlots.tryAcquire()) {
            synchronized (state) {
                state.inFlight = false;
            }
            throw failure(
                BimWorkerErrorCode.TRANSFER_BACKPRESSURE,
                "source transfer service is busy"
            );
        }
        AtomicBoolean permitOwnedByCall = new AtomicBoolean(true);
        try {
            BimWorkerAttemptAccessPort.AuthorizedAttempt current = authorize(
                authenticatedNodeId,
                requestBinding,
                safe.attemptCredential()
            );
            requireSameAttempt(state.authorized, current);
            BimWorkerExactSourcePort.SourceRange sourceRange =
                state.access.openRange(safe.offset(), safe.length());
            requireExactRange(state, sourceRange, safe);
            CompletionTrackingInputStream tracked =
                new CompletionTrackingInputStream(
                    sourceRange.inputStream(),
                    safe.length()
                );
            TransferRange range = new TransferRange(
                tracked,
                sourceRange.totalSizeBytes(),
                sourceRange.offset(),
                sourceRange.length(),
                sourceRange.contentType(),
                sourceRange.sourceFormat(),
                sourceRange.contentSha256(),
                () -> completeRange(key, state, tracked, safe.length())
            );
            permitOwnedByCall.set(false);
            synchronized (state) {
                if (state.invalid) {
                    try {
                        range.close();
                    } catch (IOException ignored) {
                        // The stable transfer error hides storage details.
                    }
                    throw failure(
                        BimWorkerErrorCode.TRANSFER_SESSION_INVALID,
                        "source transfer session is invalid"
                    );
                }
                state.activeRange = range;
            }
            return range;
        } catch (RuntimeException failure) {
            if (permitOwnedByCall.compareAndSet(true, false)) {
                rangeSlots.release();
            }
            invalidateSession(key, state);
            throw failure;
        }
    }

    private void requireSessionReady(
        SessionState state,
        BimWorkerProtocolV1.WorkerBinding binding,
        BimWorkerTransferContracts.RangeRequest request
    ) {
        Instant now = clock.instant();
        if (!issuerInstanceHandle.equals(request.issuerInstanceHandle())) {
            throw failure(
                BimWorkerErrorCode.TRANSFER_SESSION_INSTANCE_MISMATCH,
                "source transfer session belongs to another service instance"
            );
        }
        if (!now.isBefore(state.expiresAt)) {
            throw failure(
                BimWorkerErrorCode.TRANSFER_SESSION_EXPIRED,
                "source transfer session is expired"
            );
        }
        requireBinding(state.authorized.binding(), binding);
        if (state.invalid || state.inFlight) {
            throw failure(
                BimWorkerErrorCode.TRANSFER_SESSION_INVALID,
                "source transfer session is invalid"
            );
        }
        if (request.offset() != state.nextOffset) {
            throw failure(
                BimWorkerErrorCode.TRANSFER_RANGE_OUT_OF_ORDER,
                "source Range must be strictly sequential"
            );
        }
        long remaining = state.description.sizeBytes() - state.nextOffset;
        if (request.length() > remaining) {
            throw failure(
                BimWorkerErrorCode.TRANSFER_RANGE_NOT_SATISFIABLE,
                "source Range exceeds the exact source size"
            );
        }
    }

    private void completeRange(
        String key,
        SessionState state,
        CompletionTrackingInputStream stream,
        int expectedLength
    ) throws IOException {
        boolean success = stream.completedExactly();
        try {
            synchronized (state) {
                state.inFlight = false;
                state.activeRange = null;
                if (success && !state.invalid) {
                    state.nextOffset += expectedLength;
                } else {
                    state.invalid = true;
                }
            }
        } finally {
            rangeSlots.release();
        }
        if (!success || state.invalid) {
            sessions.remove(key, state);
            closeQuietly(state.access);
        } else if (state.nextOffset == state.description.sizeBytes()) {
            sessions.remove(key, state);
            closeQuietly(state.access);
        }
    }

    private void requireExactRange(
        SessionState state,
        BimWorkerExactSourcePort.SourceRange actual,
        BimWorkerTransferContracts.RangeRequest requested
    ) {
        if (actual.totalSizeBytes() != state.description.sizeBytes()
            || actual.offset() != requested.offset()
            || actual.length() != requested.length()
            || !actual.contentSha256().equals(
                state.description.contentSha256()
            )
            || !actual.sourceFormat().equals(
                state.description.sourceFormat()
            )) {
            try {
                actual.close();
            } catch (Exception ignored) {
                // The stable protocol error deliberately hides storage details.
            }
            throw failure(
                BimWorkerErrorCode.SOURCE_BINDING_CHANGED,
                "exact source Range identity changed"
            );
        }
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
            requireBinding(binding, authorized.binding());
            if (!authorized.leaseExpiresAt().isAfter(clock.instant())) {
                throw failure(
                    BimWorkerErrorCode.LEASE_EXPIRED,
                    "attempt ownership lease is expired"
                );
            }
            return authorized;
        } catch (BimWorkerTransferException stable) {
            throw stable;
        } catch (RuntimeException rejected) {
            throw failure(
                BimWorkerErrorCode.ATTEMPT_CREDENTIAL_INVALID,
                "attempt ownership is unavailable",
                rejected
            );
        }
    }

    private static void requireSameAttempt(
        BimWorkerAttemptAccessPort.AuthorizedAttempt expected,
        BimWorkerAttemptAccessPort.AuthorizedAttempt actual
    ) {
        if (expected.attemptId() != actual.attemptId()
            || expected.jobId() != actual.jobId()
            || !expected.binding().equals(actual.binding())
            || !expected.source().equals(actual.source())
            || !MessageDigest.isEqual(
                expected.fencingToken().getBytes(StandardCharsets.US_ASCII),
                actual.fencingToken().getBytes(StandardCharsets.US_ASCII)
            )) {
            throw failure(
                BimWorkerErrorCode.ATTEMPT_BINDING_MISMATCH,
                "attempt ownership changed"
            );
        }
    }

    private static void requireExactSource(
        BimWorkerAttemptAccessPort.AuthorizedAttempt expected,
        BimWorkerExactSourcePort.SourceDescription actual
    ) {
        BimWorkerAttemptContracts.SourceDescriptor source = expected.source();
        if (actual.attemptId() != expected.attemptId()
            || actual.jobId() != expected.jobId()
            || actual.leaseEpoch() != expected.binding().leaseEpoch()
            || !actual.fencingTokenDigest().equals(
                expected.binding().fencingTokenDigest()
            )
            || actual.sizeBytes() != source.sizeBytes()
            || !actual.contentSha256().equals(source.contentSha256())
            || !actual.contentType().equals(source.contentType())
            || !actual.sourceFormat().equals(source.format().name())) {
            throw failure(
                BimWorkerErrorCode.SOURCE_BINDING_CHANGED,
                "exact source identity changed"
            );
        }
    }

    private static void requireBinding(
        BimWorkerProtocolV1.WorkerBinding expected,
        BimWorkerProtocolV1.WorkerBinding actual
    ) {
        if (!expected.equals(actual)) {
            throw failure(
                BimWorkerErrorCode.ATTEMPT_BINDING_MISMATCH,
                "worker attempt binding does not match"
            );
        }
    }

    private void invalidateSession(String key, SessionState state) {
        TransferRange active;
        synchronized (state) {
            state.invalid = true;
            state.inFlight = false;
            active = state.activeRange;
            state.activeRange = null;
        }
        sessions.remove(key, state);
        if (active == null) closeQuietly(state.access);
        else closeQuietly(active);
    }

    private void purgeExpired(Instant now) {
        tickets.entrySet().removeIf(entry ->
            !now.isBefore(entry.getValue().expiresAt)
        );
        List<Map.Entry<String, SessionState>> expired = new ArrayList<>();
        for (Map.Entry<String, SessionState> entry : sessions.entrySet()) {
            SessionState state = entry.getValue();
            synchronized (state) {
                if (now.isBefore(state.expiresAt)) continue;
                state.invalid = true;
                expired.add(entry);
            }
        }
        for (Map.Entry<String, SessionState> entry : expired) {
            invalidateSession(entry.getKey(), entry.getValue());
        }
    }

    /**
     * Reclaims expired instance-local sessions, including abandoned in-flight
     * ranges. The application scheduler may invoke this without exposing any
     * grant or storage identity.
     */
    public void reapExpiredTransfers() {
        purgeExpired(clock.instant());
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

    private static void closeQuietly(
        BimWorkerExactSourcePort.SourceAccess access
    ) {
        if (access == null) return;
        try {
            access.close();
        } catch (RuntimeException ignored) {
            // The stable protocol error deliberately hides storage details.
        }
    }

    private static void closeQuietly(TransferRange range) {
        if (range == null) return;
        try {
            range.close();
        } catch (IOException ignored) {
            // The stable protocol error deliberately hides storage details.
        }
    }

    private static void requireLive(
        Instant expiresAt,
        Instant now,
        BimWorkerErrorCode code
    ) {
        if (!expiresAt.isAfter(now)) {
            throw failure(code, "attempt ownership lease is expired");
        }
    }

    private static String digestCredential(String raw) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(
                    raw.getBytes(StandardCharsets.UTF_8)
                )
            );
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static String requireOpaque(
        String value,
        String prefix,
        String field
    ) {
        if (value == null
            || !value.matches(java.util.regex.Pattern.quote(prefix)
                + "[0-9a-f]{64}")) {
            throw new IllegalArgumentException(
                field + " must be an opaque 256-bit value"
            );
        }
        return value;
    }

    private static String randomHex() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private static BimWorkerTransferException failure(
        BimWorkerErrorCode code,
        String message
    ) {
        return new BimWorkerTransferException(code, message);
    }

    private static BimWorkerTransferException failure(
        BimWorkerErrorCode code,
        String message,
        Throwable cause
    ) {
        return new BimWorkerTransferException(code, message, cause);
    }

    public record Limits(
        Duration ticketTimeToLive,
        Duration sessionTimeToLive,
        Duration maxClockSkew,
        int maxTickets,
        int maxSessions,
        int maxConcurrentRanges
    ) {
        public Limits {
            ticketTimeToLive = positive(ticketTimeToLive, "ticketTimeToLive");
            sessionTimeToLive = positive(
                sessionTimeToLive,
                "sessionTimeToLive"
            );
            maxClockSkew = positive(maxClockSkew, "maxClockSkew");
            if (maxTickets <= 0
                || maxSessions <= 0
                || maxConcurrentRanges <= 0) {
                throw new IllegalArgumentException(
                    "transfer capacities must be positive"
                );
            }
        }

        private static Duration positive(Duration value, String field) {
            Duration safe = Objects.requireNonNull(value, field);
            if (safe.isZero() || safe.isNegative()) {
                throw new IllegalArgumentException(field + " must be positive");
            }
            return safe;
        }
    }

    @FunctionalInterface
    interface TokenIssuer {
        String issue(String prefix);
    }

    public static final class TransferRange implements AutoCloseable {

        private final CompletionTrackingInputStream inputStream;
        private final long totalSizeBytes;
        private final long offset;
        private final int length;
        private final String contentType;
        private final String sourceFormat;
        private final String contentSha256;
        private final CloseAction closeAction;
        private final AtomicBoolean closed = new AtomicBoolean();
        private final InputStream exposedInputStream;

        private TransferRange(
            CompletionTrackingInputStream inputStream,
            long totalSizeBytes,
            long offset,
            int length,
            String contentType,
            String sourceFormat,
            String contentSha256,
            CloseAction closeAction
        ) {
            this.inputStream = inputStream;
            this.totalSizeBytes = totalSizeBytes;
            this.offset = offset;
            this.length = length;
            this.contentType = contentType;
            this.sourceFormat = sourceFormat;
            this.contentSha256 = contentSha256;
            this.closeAction = closeAction;
            this.exposedInputStream = new FilterInputStream(inputStream) {
                @Override
                public void close() throws IOException {
                    TransferRange.this.close();
                }
            };
        }

        public InputStream inputStream() {
            return exposedInputStream;
        }

        public long totalSizeBytes() {
            return totalSizeBytes;
        }

        public long offset() {
            return offset;
        }

        public int length() {
            return length;
        }

        public String contentType() {
            return contentType;
        }

        public String sourceFormat() {
            return sourceFormat;
        }

        public String contentSha256() {
            return contentSha256;
        }

        @Override
        public void close() throws IOException {
            if (!closed.compareAndSet(false, true)) return;
            IOException closeFailure = null;
            try {
                inputStream.close();
            } catch (IOException failure) {
                closeFailure = failure;
            }
            try {
                closeAction.close();
            } catch (IOException failure) {
                if (closeFailure == null) closeFailure = failure;
                else closeFailure.addSuppressed(failure);
            }
            if (closeFailure != null) throw closeFailure;
        }
    }

    private static final class CompletionTrackingInputStream
        extends FilterInputStream {

        private final long expectedLength;
        private long bytesRead;
        private boolean failed;

        private CompletionTrackingInputStream(
            InputStream delegate,
            long expectedLength
        ) {
            super(Objects.requireNonNull(delegate, "delegate"));
            this.expectedLength = expectedLength;
        }

        @Override
        public int read() throws IOException {
            try {
                int value = super.read();
                if (value >= 0) bytesRead++;
                return value;
            } catch (IOException failure) {
                failed = true;
                throw failure;
            }
        }

        @Override
        public int read(byte[] buffer, int offset, int length)
            throws IOException {
            try {
                int read = super.read(buffer, offset, length);
                if (read > 0) bytesRead += read;
                return read;
            } catch (IOException failure) {
                failed = true;
                throw failure;
            }
        }

        @Override
        public void close() throws IOException {
            try {
                super.close();
            } catch (IOException failure) {
                failed = true;
                throw failure;
            }
        }

        private boolean completedExactly() {
            return !failed && bytesRead == expectedLength;
        }
    }

    private static final class TicketState {

        private final BimWorkerAttemptAccessPort.AuthorizedAttempt authorized;
        private final Instant expiresAt;
        private boolean consumed;

        private TicketState(
            BimWorkerAttemptAccessPort.AuthorizedAttempt authorized,
            Instant expiresAt
        ) {
            this.authorized = authorized;
            this.expiresAt = expiresAt;
        }
    }

    private static final class SessionState {

        private final BimWorkerAttemptAccessPort.AuthorizedAttempt authorized;
        private final BimWorkerExactSourcePort.SourceAccess access;
        private final BimWorkerExactSourcePort.SourceDescription description;
        private final Instant expiresAt;
        private long nextOffset;
        private boolean inFlight;
        private boolean invalid;
        private TransferRange activeRange;

        private SessionState(
            BimWorkerAttemptAccessPort.AuthorizedAttempt authorized,
            BimWorkerExactSourcePort.SourceAccess access,
            BimWorkerExactSourcePort.SourceDescription description,
            Instant expiresAt
        ) {
            this.authorized = authorized;
            this.access = access;
            this.description = description;
            this.expiresAt = expiresAt;
        }
    }

    @FunctionalInterface
    private interface CloseAction {
        void close() throws IOException;
    }
}
