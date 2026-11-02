package com.zhuoyu.delivery.datasteward.storage.cleanup;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonValue;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/** Exact-version I/O only; durable intent and source authority remain with the application owner. */
public interface NasCopyCleanupObjectPort {
    String configurationDigest();
    Observation inspect(Target target);
    void deleteExact(Target target, DeletePermit permit);

    enum State { PRESENT_EXACT, ABSENT_EXACT }

    record Target(@JsonIgnore long storageObjectId, @JsonIgnore String provider, @JsonIgnore String bucket,
                  @JsonIgnore String objectKey, @JsonIgnore String versionId, @JsonIgnore String etag,
                  @JsonIgnore String checksum, @JsonIgnore long sizeBytes) {
        public Target {
            NasCopyCleanupPolicy.require(storageObjectId>0 && sizeBytes>=0, "NAS_COPY_IDENTITY_INVALID");
            NasCopyCleanupPolicy.keyDigest(provider,bucket,objectKey);
            NasCopyCleanupPolicy.requireExactVersion(versionId);
            NasCopyCleanupPolicy.require(etag!=null && !etag.isBlank() && etag.length()<=255
                && etag.chars().allMatch(value->value>=33 && value<=126)
                && checksum!=null && checksum.matches("[0-9a-fA-F]{64}"), "NAS_COPY_IDENTITY_INVALID");
            checksum=checksum.toLowerCase(java.util.Locale.ROOT);
        }
        public String keyDigest() { return NasCopyCleanupPolicy.keyDigest(provider,bucket,objectKey); }
        public String physicalDigest() { return NasCopyCleanupPolicy.identityDigest(provider,bucket,objectKey,versionId); }
        @JsonValue private Map<String,Object> redactedJson() { return Map.of(); }
        @Override public String toString() { return "NasCopyCleanupTarget[redacted]"; }
    }

    record Observation(@JsonIgnore Target target, State state, String providerDigest, Instant observedAt) {
        public Observation {
            Objects.requireNonNull(target);
            Objects.requireNonNull(state);
            NasCopyCleanupPolicy.require(providerDigest!=null && providerDigest.matches("[0-9a-f]{64}")
                && observedAt!=null, "NAS_COPY_OBSERVATION_INVALID");
            observedAt=observedAt.truncatedTo(ChronoUnit.MICROS);
        }
        @Override public String toString() { return "NasCopyCleanupObservation["+state+"]"; }
    }

    final class DeletePermit {
        @JsonIgnore private final Target target;
        @JsonIgnore private final Instant expiresAt;
        @JsonIgnore private final Clock clock;
        @JsonIgnore private final Runnable liveAdmission;
        @JsonIgnore private final AtomicBoolean used=new AtomicBoolean();

        DeletePermit(Target target,Instant expiresAt,Clock clock,Runnable liveAdmission) {
            this.target=Objects.requireNonNull(target);
            this.expiresAt=Objects.requireNonNull(expiresAt);
            this.clock=Objects.requireNonNull(clock);
            this.liveAdmission=Objects.requireNonNull(liveAdmission);
        }

        public void check(Target supplied) {
            NasCopyCleanupPolicy.require(!used.get(),"NAS_COPY_DELETE_PERMIT_USED");
            NasCopyCleanupPolicy.require(target.equals(supplied) && clock.instant().isBefore(expiresAt),
                "NAS_COPY_DELETE_PERMIT_INVALID");
            try {
                liveAdmission.run();
            } catch (RuntimeException rejected) {
                throw NasCopyCleanupPolicy.rejected("NAS_COPY_DELETE_ADMISSION_REJECTED");
            }
            NasCopyCleanupPolicy.require(clock.instant().isBefore(expiresAt),"NAS_COPY_DELETE_PERMIT_INVALID");
        }

        public void begin(Target supplied) {
            check(supplied);
            NasCopyCleanupPolicy.require(used.compareAndSet(false,true),"NAS_COPY_DELETE_PERMIT_USED");
        }

        @JsonValue private Map<String,Object> redactedJson() { return Map.of(); }
        @Override public String toString() { return "NasCopyCleanupDeletePermit[redacted-single-use]"; }
    }
}
