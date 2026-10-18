package com.zhuoyu.delivery.datasteward.storage.port;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Process-local implementation hidden behind capability interfaces. */
final class InProcessExactSourceGrantAuthority
    implements ExactSourceGrantValidator {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Duration MAX_CANDIDATE_TTL = Duration.ofHours(2);
    private static final int DEFAULT_MAX_TRACKED_GRANTS = 10_000;
    private final byte[] secret;
    private final Clock clock;
    private final Duration timeToLive;
    private final int maxTrackedGrants;
    private final ConcurrentMap<String, Consumption> consumptions =
        new ConcurrentHashMap<>();

    InProcessExactSourceGrantAuthority(
        byte[] secret,
        Clock clock,
        Duration timeToLive
    ) {
        this(
            secret,
            clock,
            timeToLive,
            DEFAULT_MAX_TRACKED_GRANTS
        );
    }

    InProcessExactSourceGrantAuthority(
        byte[] secret,
        Clock clock,
        Duration timeToLive,
        int maxTrackedGrants
    ) {
        this.secret = Objects.requireNonNull(secret, "secret").clone();
        if (this.secret.length < 32) {
            throw new IllegalArgumentException(
                "source grant secret must contain at least 32 bytes"
            );
        }
        this.clock = Objects.requireNonNull(clock, "clock");
        this.timeToLive = Objects.requireNonNull(timeToLive, "timeToLive");
        if (timeToLive.isNegative()
            || timeToLive.isZero()
            || timeToLive.compareTo(MAX_CANDIDATE_TTL) > 0) {
            throw new IllegalArgumentException(
                "source grant timeToLive must be positive and short-lived"
            );
        }
        if (maxTrackedGrants <= 0) {
            throw new IllegalArgumentException(
                "maxTrackedGrants must be positive"
            );
        }
        this.maxTrackedGrants = maxTrackedGrants;
    }

    synchronized ExactSourceGrant issue(
        ExactSourceGrantRequest request
    ) {
        ExactSourceGrantRequest safe = Objects.requireNonNull(
            request,
            "request"
        );
        Instant issuedAt = clock.instant();
        consumptions.entrySet().removeIf(
            entry -> !issuedAt.isBefore(entry.getValue().expiresAt())
        );
        if (consumptions.size() >= maxTrackedGrants) {
            throw new ExactSourceGrantRejectedException(
                "OBJECTIFIED_SOURCE_GRANT_CAPACITY_EXHAUSTED",
                "对象化源文件读取授权容量已满。"
            );
        }
        Instant expiresAt = issuedAt.plus(timeToLive);
        byte[] nonce = new byte[32];
        RANDOM.nextBytes(nonce);
        String encodedNonce = Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(nonce);
        String signature = Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(sign(safe, issuedAt, expiresAt, encodedNonce));
        ExactSourceTicket ticket = new ExactSourceTicket(
            "v1." + encodedNonce + "." + signature
        );
        consumptions.put(
            stateKey(ticket),
            new Consumption(Phase.ISSUED, 0L, expiresAt, 0L)
        );
        return new ExactSourceGrant(safe, ticket, issuedAt, expiresAt);
    }

    int trackedGrantCount() {
        return consumptions.size();
    }

    @Override
    public void validateDescribe(ExactSourceGrant grant) {
        ExactSourceGrant safe = requireUnexpired(grant);
        requireAuthentic(safe);
        consumptions.compute(stateKey(safe.ticket()), (key, consumption) -> {
            if (consumption == null) {
                throw invalidGrant();
            }
            if (consumption.phase() != Phase.ISSUED) {
                throw replayedGrant();
            }
            return new Consumption(
                Phase.DESCRIBED,
                -1L,
                consumption.expiresAt(),
                consumption.sequence()
            );
        });
    }

    @Override
    public void invalidate(ExactSourceGrant grant) {
        ExactSourceGrant safe = Objects.requireNonNull(grant, "grant");
        requireAuthentic(safe);
        consumptions.compute(stateKey(safe.ticket()), (key, consumption) -> {
            if (consumption == null) {
                throw invalidGrant();
            }
            if (consumption.phase() == Phase.CONSUMED) {
                return consumption;
            }
            return invalidated(consumption);
        });
    }

    @Override
    public ExactSourceRangePermit authorizeRange(
        ExactSourceGrant grant,
        long offset,
        long length
    ) {
        ExactSourceGrant safe = requireUnexpired(grant);
        requireAuthentic(safe);
        String key = stateKey(safe.ticket());
        if (offset < 0L || length <= 0L) {
            ExactSourceGrantRejectedException rejection =
                new ExactSourceGrantRejectedException(
                "OBJECTIFIED_SOURCE_GRANT_RANGE_INVALID",
                "对象化源文件读取授权范围无效。"
            );
            invalidateRejectedRange(key);
            throw rejection;
        }
        if (offset >= safe.sizeBytes()
            || length > safe.sizeBytes() - offset) {
            ExactSourceGrantRejectedException rejection =
                new ExactSourceGrantRejectedException(
                "OBJECTIFIED_SOURCE_RANGE_NOT_SATISFIABLE",
                "对象化源文件读取范围超出边界。"
            );
            invalidateRejectedRange(key);
            throw rejection;
        }
        AtomicReference<ExactSourceGrantRejectedException> denied =
            new AtomicReference<>();
        Consumption authorized = consumptions.compute(key, (ignored, consumption) -> {
            if (consumption == null) {
                throw invalidGrant();
            }
            if (consumption.phase() == Phase.CONSUMED) {
                throw replayedGrant();
            }
            if (consumption.phase() == Phase.INVALIDATED) {
                throw invalidatedGrant();
            }
            if (consumption.phase() == Phase.ISSUED) {
                denied.set(new ExactSourceGrantRejectedException(
                    "OBJECTIFIED_SOURCE_GRANT_NOT_ACTIVATED",
                    "对象化源文件读取授权尚未激活。"
                ));
                return invalidated(consumption);
            }
            if (consumption.phase() == Phase.RANGE_OPEN) {
                denied.set(new ExactSourceGrantRejectedException(
                    "OBJECTIFIED_SOURCE_GRANT_SEQUENCE_INVALID",
                    "对象化源文件读取授权顺序无效。"
                ));
                return invalidated(consumption);
            }
            long expectedOffset = consumption.nextOffset() < 0L
                ? 0L
                : consumption.nextOffset();
            if (expectedOffset != offset) {
                denied.set(new ExactSourceGrantRejectedException(
                    "OBJECTIFIED_SOURCE_GRANT_SEQUENCE_INVALID",
                    "对象化源文件读取授权顺序无效。"
                ));
                return invalidated(consumption);
            }
            long nextOffset = offset + length;
            return new Consumption(
                Phase.RANGE_OPEN,
                nextOffset,
                consumption.expiresAt(),
                consumption.sequence() + 1L
            );
        });
        if (denied.get() != null) {
            throw denied.get();
        }
        return new RangePermit(
            key,
            authorized.sequence(),
            safe.sizeBytes()
        );
    }

    private void invalidateRejectedRange(String key) {
        consumptions.compute(key, (ignored, consumption) -> {
            if (consumption == null) {
                throw invalidGrant();
            }
            if (consumption.phase() == Phase.CONSUMED) {
                throw replayedGrant();
            }
            if (consumption.phase() == Phase.INVALIDATED) {
                throw invalidatedGrant();
            }
            return invalidated(consumption);
        });
    }

    private Consumption invalidated(Consumption consumption) {
        return new Consumption(
            Phase.INVALIDATED,
            consumption.nextOffset(),
            consumption.expiresAt(),
            consumption.sequence()
        );
    }

    /** Test-facing convenience that models one fully consumed Range. */
    void validateRange(ExactSourceGrant grant, long offset, long length) {
        try (ExactSourceRangePermit permit = authorizeRange(
            grant,
            offset,
            length
        )) {
            permit.complete();
        }
    }

    private ExactSourceGrant requireUnexpired(ExactSourceGrant grant) {
        ExactSourceGrant safe = Objects.requireNonNull(grant, "grant");
        if (!clock.instant().isBefore(safe.expiresAt())) {
            throw new ExactSourceGrantRejectedException(
                "OBJECTIFIED_SOURCE_GRANT_EXPIRED",
                "对象化源文件读取授权已过期。"
            );
        }
        return safe;
    }

    private void requireAuthentic(ExactSourceGrant grant) {
        try {
            String[] parts = grant.ticket()
                .encodedForValidation()
                .split("\\.", -1);
            if (parts.length != 3 || !"v1".equals(parts[0])) {
                throw invalidGrant();
            }
            byte[] actualSignature = Base64.getUrlDecoder().decode(parts[2]);
            byte[] expectedSignature = sign(
                grant.request(),
                grant.issuedAt(),
                grant.expiresAt(),
                parts[1]
            );
            if (!MessageDigest.isEqual(expectedSignature, actualSignature)) {
                throw invalidGrant();
            }
        } catch (IllegalArgumentException malformed) {
            throw invalidGrant();
        }
    }

    private ExactSourceGrantRejectedException invalidGrant() {
        return new ExactSourceGrantRejectedException(
            "OBJECTIFIED_SOURCE_GRANT_INVALID",
            "对象化源文件读取授权无效。"
        );
    }

    private ExactSourceGrantRejectedException replayedGrant() {
        return new ExactSourceGrantRejectedException(
            "OBJECTIFIED_SOURCE_GRANT_REPLAYED",
            "对象化源文件读取授权已被使用。"
        );
    }

    private ExactSourceGrantRejectedException invalidatedGrant() {
        return new ExactSourceGrantRejectedException(
            "OBJECTIFIED_SOURCE_GRANT_INVALIDATED",
            "对象化源文件读取授权已失效。"
        );
    }

    private String stateKey(ExactSourceTicket ticket) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(
                ticket.encodedForValidation().getBytes(StandardCharsets.UTF_8)
            );
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private byte[] sign(
        ExactSourceGrantRequest request,
        Instant issuedAt,
        Instant expiresAt,
        String nonce
    ) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal(canonical(request, issuedAt, expiresAt, nonce)
                .getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException(
                "HMAC-SHA256 is unavailable",
                exception
            );
        }
    }

    private String canonical(
        ExactSourceGrantRequest request,
        Instant issuedAt,
        Instant expiresAt,
        String nonce
    ) {
        return String.join(
            "\u0000",
            "zhuoyu:exact-source-grant:v1",
            Long.toString(request.binding().projectId()),
            Long.toString(request.binding().fileId()),
            Long.toString(request.binding().revisionId()),
            Long.toString(request.binding().sourceRevisionObjectId()),
            Long.toString(request.binding().sourceObjectVersionId()),
            Long.toString(request.binding().storageObjectId()),
            request.binding().physicalObjectVersionId(),
            request.binding().checksum(),
            Long.toString(request.binding().sizeBytes()),
            request.binding().mimeType(),
            request.binding().sourceFormat(),
            Long.toString(request.executionScope().attemptId()),
            Long.toString(request.executionScope().jobId()),
            Long.toString(request.executionScope().leaseEpoch()),
            request.executionScope().fencingTokenDigest(),
            request.executionScope().audience(),
            Long.toString(issuedAt.getEpochSecond()),
            Integer.toString(issuedAt.getNano()),
            Long.toString(expiresAt.getEpochSecond()),
            Integer.toString(expiresAt.getNano()),
            nonce
        );
    }

    private enum Phase {
        ISSUED,
        DESCRIBED,
        RANGE_OPEN,
        CONSUMED,
        INVALIDATED
    }

    private record Consumption(
        Phase phase,
        long nextOffset,
        Instant expiresAt,
        long sequence
    ) {
    }

    private final class RangePermit implements ExactSourceRangePermit {

        private final String stateKey;
        private final long sequence;
        private final long totalSizeBytes;
        private final AtomicBoolean terminated = new AtomicBoolean();

        private RangePermit(
            String stateKey,
            long sequence,
            long totalSizeBytes
        ) {
            this.stateKey = stateKey;
            this.sequence = sequence;
            this.totalSizeBytes = totalSizeBytes;
        }

        @Override
        public void complete() {
            if (!terminated.compareAndSet(false, true)) {
                return;
            }
            consumptions.compute(stateKey, (key, consumption) -> {
                if (consumption == null
                    || consumption.phase() != Phase.RANGE_OPEN
                    || consumption.sequence() != sequence) {
                    throw invalidatedGrant();
                }
                return new Consumption(
                    consumption.nextOffset() == totalSizeBytes
                        ? Phase.CONSUMED
                        : Phase.DESCRIBED,
                    consumption.nextOffset(),
                    consumption.expiresAt(),
                    consumption.sequence()
                );
            });
        }

        @Override
        public void close() {
            if (!terminated.compareAndSet(false, true)) {
                return;
            }
            consumptions.computeIfPresent(stateKey, (key, consumption) -> {
                if (consumption.phase() != Phase.RANGE_OPEN
                    || consumption.sequence() != sequence) {
                    return consumption;
                }
                return new Consumption(
                    Phase.INVALIDATED,
                    consumption.nextOffset(),
                    consumption.expiresAt(),
                    consumption.sequence()
                );
            });
        }
    }
}
