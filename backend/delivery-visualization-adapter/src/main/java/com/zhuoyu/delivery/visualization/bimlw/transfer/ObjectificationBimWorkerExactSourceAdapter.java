package com.zhuoyu.delivery.visualization.bimlw.transfer;

import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrant;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantClaim;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantIssuer;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrantValidator;
import com.zhuoyu.delivery.datasteward.storage.port.ObjectificationReadPort;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Process-local adapter around the canonical objectification read contract.
 * The raw exact-source grant never crosses the remote worker boundary.
 */
public final class ObjectificationBimWorkerExactSourceAdapter
    implements BimWorkerExactSourcePort {

    private final GrantFactory grants;
    private final GrantInvalidator invalidator;
    private final ObjectificationReadPort sourceReads;

    public ObjectificationBimWorkerExactSourceAdapter(
        ExactSourceGrantIssuer grantIssuer,
        ExactSourceGrantValidator grantValidator,
        ObjectificationReadPort sourceReads
    ) {
        this(
            Objects.requireNonNull(grantIssuer, "grantIssuer")::issue,
            Objects.requireNonNull(grantValidator, "grantValidator")::invalidate,
            sourceReads
        );
    }

    ObjectificationBimWorkerExactSourceAdapter(
        GrantFactory grants,
        GrantInvalidator invalidator,
        ObjectificationReadPort sourceReads
    ) {
        this.grants = Objects.requireNonNull(grants, "grants");
        this.invalidator = Objects.requireNonNull(invalidator, "invalidator");
        this.sourceReads = Objects.requireNonNull(sourceReads, "sourceReads");
    }

    @Override
    public SourceAccess open(ExactSourceGrantClaim claim) {
        ExactSourceGrant grant = Objects.requireNonNull(
            grants.issue(Objects.requireNonNull(claim, "claim")),
            "exact source grant"
        );
        return new CanonicalSourceAccess(grant);
    }

    @FunctionalInterface
    interface GrantFactory {
        ExactSourceGrant issue(ExactSourceGrantClaim claim);
    }

    @FunctionalInterface
    interface GrantInvalidator {
        void invalidate(ExactSourceGrant grant);
    }

    private final class CanonicalSourceAccess implements SourceAccess {

        private final ExactSourceGrant grant;
        private final AtomicBoolean closed = new AtomicBoolean();

        private CanonicalSourceAccess(ExactSourceGrant grant) {
            this.grant = grant;
        }

        @Override
        public SourceDescription describe() {
            requireOpen();
            ObjectificationReadPort.ObjectifiedSource source =
                Objects.requireNonNull(
                    sourceReads.describe(grant),
                    "objectified source"
                );
            return new SourceDescription(
                grant.attemptId(),
                grant.jobId(),
                grant.leaseEpoch(),
                grant.fencingTokenDigest(),
                source.sizeBytes(),
                source.checksum(),
                source.contentType(),
                source.sourceFormat(),
                grant.expiresAt()
            );
        }

        @Override
        public SourceRange openRange(long offset, int length) {
            requireOpen();
            ObjectificationReadPort.ObjectRange range = Objects.requireNonNull(
                sourceReads.openRange(grant, offset, length),
                "objectified source Range"
            );
            try {
                return new SourceRange(
                    range.inputStream(),
                    range.totalSizeBytes(),
                    range.offset(),
                    Math.toIntExact(range.length()),
                    range.contentType(),
                    range.sourceFormat(),
                    range.checksum()
                );
            } catch (RuntimeException rejected) {
                closeQuietly(range);
                throw rejected;
            }
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                invalidator.invalidate(grant);
            }
        }

        private void requireOpen() {
            if (closed.get()) {
                throw new IllegalStateException(
                    "exact source access is already closed"
                );
            }
        }
    }

    private static void closeQuietly(
        ObjectificationReadPort.ObjectRange range
    ) {
        try {
            range.close();
        } catch (Exception ignored) {
            // The stable worker protocol never exposes storage failure detail.
        }
    }
}
