package com.zhuoyu.delivery.datasteward.storage.port;

import java.time.Instant;
import java.util.Objects;

/** Short-lived authorization for exactly one immutable model source binding. */
public final class ExactSourceGrant {

    private final ExactSourceGrantRequest request;
    private final ExactSourceTicket ticket;
    private final Instant issuedAt;
    private final Instant expiresAt;

    ExactSourceGrant(
        ExactSourceGrantRequest request,
        ExactSourceTicket ticket,
        Instant issuedAt,
        Instant expiresAt
    ) {
        this.request = Objects.requireNonNull(request, "request");
        this.ticket = Objects.requireNonNull(ticket, "ticket");
        this.issuedAt = Objects.requireNonNull(issuedAt, "issuedAt");
        this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
    }

    public long projectId() {
        return request.binding().projectId();
    }

    public long fileId() {
        return request.binding().fileId();
    }

    public long revisionId() {
        return request.binding().revisionId();
    }

    public long sourceRevisionObjectId() {
        return request.binding().sourceRevisionObjectId();
    }

    public long sourceObjectVersionId() {
        return request.binding().sourceObjectVersionId();
    }

    public long storageObjectId() {
        return request.binding().storageObjectId();
    }

    public String physicalObjectVersionId() {
        return request.binding().physicalObjectVersionId();
    }

    public String checksum() {
        return request.binding().checksum();
    }

    public long sizeBytes() {
        return request.binding().sizeBytes();
    }

    public String mimeType() {
        return request.binding().mimeType();
    }

    public String sourceFormat() {
        return request.binding().sourceFormat();
    }

    ExactSourceBinding binding() {
        return request.binding();
    }

    ExactSourceGrantRequest request() {
        return request;
    }

    public long attemptId() {
        return request.executionScope().attemptId();
    }

    public long jobId() {
        return request.executionScope().jobId();
    }

    public long leaseEpoch() {
        return request.executionScope().leaseEpoch();
    }

    public String fencingTokenDigest() {
        return request.executionScope().fencingTokenDigest();
    }

    public String audience() {
        return request.executionScope().audience();
    }

    ExactSourceTicket ticket() {
        return ticket;
    }

    public Instant issuedAt() {
        return issuedAt;
    }

    public Instant expiresAt() {
        return expiresAt;
    }

    @Override
    public String toString() {
        return "ExactSourceGrant[<redacted>]";
    }
}
