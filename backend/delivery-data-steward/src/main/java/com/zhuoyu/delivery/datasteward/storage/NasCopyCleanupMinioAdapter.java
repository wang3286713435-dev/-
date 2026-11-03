package com.zhuoyu.delivery.datasteward.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupObjectPort;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupProperties;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import io.minio.*;
import io.minio.errors.ErrorResponseException;
import io.minio.messages.LifecycleConfiguration;
import io.minio.messages.VersioningConfiguration;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Narrow SDK adapter: no SQL, listings, bulk operations, or unversioned deletion. */
@Component
public class NasCopyCleanupMinioAdapter implements NasCopyCleanupObjectPort {
    private final StorageProperties storage;
    private final NasCopyCleanupProperties properties;
    private final StorageService storageService;
    private final FileWorkGate gate;

    public NasCopyCleanupMinioAdapter(StorageProperties storage, NasCopyCleanupProperties properties,
                                      StorageService storageService, FileWorkGate gate) {
        this.storage = Objects.requireNonNull(storage);
        this.properties = Objects.requireNonNull(properties);
        this.storageService = Objects.requireNonNull(storageService);
        this.gate = Objects.requireNonNull(gate);
    }

    @Override public String configurationDigest() {
        try {
            var provider = storage.getMinio();
            // Length-safe canonical encoding; secrets are used only as digest input.
            var canonical = new ObjectMapper().writeValueAsBytes(List.of("MINIO", provider.isEnabled(),
                value(provider.getEndpoint()), value(provider.getAccessKey()), value(provider.getSecretKey()),
                value(provider.getDefaultBucket()), properties.isEnabled(),
                properties.getAllowedBuckets().stream().sorted().toList(),
                properties.getMaxObjectBytes(), properties.getIoTimeoutMs()));
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical));
        } catch (Exception rejected) { throw failure("NAS_COPY_CONFIGURATION_INVALID"); }
    }

    @Override public Observation inspect(Target target) {
        try (var operation = gate.open(FileWorkGate.Kind.CLEANUP)) {
            String digest = configurationDigest();
            try (var sdk = gate.open(FileWorkGate.Kind.SOURCE_IO)) {
                MinioClient client = admittedClient(target, digest);
                State state = inspect(client, target, deadline());
                unchanged(digest);
                return new Observation(target, state, digest, Instant.now());
            } catch (BusinessException rejected) { throw sanitized(rejected); }
            catch (Exception rejected) { throw failure("NAS_COPY_OBJECT_INSPECTION_FAILED"); }
        }
    }

    @Override public void deleteExact(Target target, DeletePermit permit) {
        try (var operation = gate.open(FileWorkGate.Kind.CLEANUP)) {
            String digest = configurationDigest();
            try (var sdk = gate.open(FileWorkGate.Kind.SOURCE_IO)) {
                if (permit == null) throw failure("NAS_COPY_DELETE_PERMIT_INVALID");
                permit.check(target);
                unchanged(digest);
                MinioClient client = admittedClient(target, digest);
                // Reprove the exact bytes. Absence is observed through inspect, never called a delete success.
                if (inspect(client, target, deadline()) != State.PRESENT_EXACT)
                    throw failure("NAS_COPY_OBJECT_ALREADY_ABSENT");
                unchanged(digest);
                RemoveObjectArgs args = RemoveObjectArgs.builder().bucket(target.bucket())
                    .object(target.objectKey()).versionId(target.versionId()).build();
                // The final live admission consumes the permit even when the subsequent reply is lost.
                permit.begin(target);
                unchanged(digest);
                // Live admission is application-owned and can change thread transaction state.
                if (TransactionSynchronizationManager.isActualTransactionActive())
                    throw failure("NAS_COPY_IO_TRANSACTION_FORBIDDEN");
                try (var deletion = gate.open(FileWorkGate.Kind.SOURCE_IO)) {
                    try { client.removeObject(args); }
                    catch (Exception uncertain) { throw failure("NAS_COPY_DELETE_OUTCOME_UNKNOWN"); }
                }
            } catch (BusinessException rejected) { throw sanitized(rejected); }
            catch (Exception rejected) { throw failure("NAS_COPY_DELETE_PRECONDITION_FAILED"); }
        }
    }

    private MinioClient admittedClient(Target target, String digest) throws Exception {
        if (target == null || !"MINIO".equals(target.provider())) throw failure("NAS_COPY_IDENTITY_INVALID");
        if (!properties.isEnabled()) throw failure("NAS_COPY_CLEANUP_DISABLED");
        if (!properties.getAllowedBuckets().contains(target.bucket())) throw failure("NAS_COPY_BUCKET_NOT_ALLOWED");
        if (properties.getMaxObjectBytes() < 0 || target.sizeBytes() > properties.getMaxObjectBytes())
            throw failure("NAS_COPY_OBJECT_TOO_LARGE");
        if (properties.getIoTimeoutMs() <= 0 || properties.getIoTimeoutMs() > 300000)
            throw failure("NAS_COPY_CONFIGURATION_INVALID");
        if (TransactionSynchronizationManager.isActualTransactionActive())
            throw failure("NAS_COPY_IO_TRANSACTION_FORBIDDEN");
        var config = storage.getMinio();
        if (config == null || !config.isEnabled() || value(config.getEndpoint()).isBlank()
            || value(config.getAccessKey()).isBlank() || value(config.getSecretKey()).isBlank())
            throw failure("NAS_COPY_CONFIGURATION_INVALID");
        MinioClient client = storageService.minioClient(config, java.time.Duration.ofMillis(properties.getIoTimeoutMs()));
        client.setTimeout(properties.getIoTimeoutMs(), properties.getIoTimeoutMs(), properties.getIoTimeoutMs());
        unchanged(digest);
        requireSafeBucket(client, target.bucket());
        unchanged(digest);
        return client;
    }

    private void requireSafeBucket(MinioClient client, String bucket) throws Exception {
        var versioning = client.getBucketVersioning(GetBucketVersioningArgs.builder().bucket(bucket).build());
        if (versioning == null || versioning.status() != VersioningConfiguration.Status.ENABLED)
            throw failure("NAS_COPY_BUCKET_VERSIONING_REQUIRED");
        String policy;
        try { policy = client.getBucketPolicy(GetBucketPolicyArgs.builder().bucket(bucket).build()); }
        catch (ErrorResponseException exception) {
            if (!code(exception, "NoSuchBucketPolicy")) throw exception;
            policy = "";
        }
        // Conservatively require no bucket policy. Authenticated IAM permissions remain usable.
        if (policy == null || !policy.isBlank()) throw failure("NAS_COPY_BUCKET_NOT_PRIVATE");
        LifecycleConfiguration lifecycle;
        try { lifecycle = client.getBucketLifecycle(GetBucketLifecycleArgs.builder().bucket(bucket).build()); }
        catch (ErrorResponseException exception) {
            if (!code(exception, "NoSuchLifecycleConfiguration")) throw exception;
            lifecycle = null;
        }
        if (lifecycle != null && lifecycle.rules() != null
            && lifecycle.rules().stream().anyMatch(rule -> rule.expiration() != null
                || rule.noncurrentVersionExpiration() != null))
            throw failure("NAS_COPY_BUCKET_EXPIRATION_FORBIDDEN");
    }

    private State inspect(MinioClient client, Target target, long deadline) throws Exception {
        StatObjectResponse stat;
        try {
            stat = client.statObject(StatObjectArgs.builder().bucket(target.bucket())
                .object(target.objectKey()).versionId(target.versionId()).build());
        } catch (ErrorResponseException missingHead) {
            if (!missing(missingHead)) throw missingHead;
            timeRemaining(deadline);
            // Independent exact-version GET: forbidden, timeout, missing bucket, 416 are not absence.
            try (var ignored = client.getObject(GetObjectArgs.builder().bucket(target.bucket())
                .object(target.objectKey()).versionId(target.versionId()).offset(0L).length(1L).build())) {
                throw failure("NAS_COPY_OBJECT_IDENTITY_CHANGED");
            } catch (ErrorResponseException missingGet) {
                if (!missing(missingGet)) throw missingGet;
                timeRemaining(deadline);
                return State.ABSENT_EXACT;
            }
        }
        if (stat.size() != target.sizeBytes() || !target.versionId().equals(stat.versionId())
            || !etag(target.etag()).equals(etag(stat.etag()))) throw failure("NAS_COPY_OBJECT_IDENTITY_CHANGED");
        timeRemaining(deadline);
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        try (var stream = client.getObject(GetObjectArgs.builder().bucket(target.bucket())
            .object(target.objectKey()).versionId(target.versionId()).build())) {
            if (!target.versionId().equals(stream.headers().get("x-amz-version-id"))
                || !etag(target.etag()).equals(etag(stream.headers().get("ETag"))))
                throw failure("NAS_COPY_OBJECT_IDENTITY_CHANGED");
            // Socket idle timeouts alone do not bound a peer that continuously drips bytes.
            // Closing the SDK response at this absolute deadline cancels the full-body read.
            try (var timeout = NasCopyCleanupDeadlineCloser.schedule(gate, () -> {
                try { stream.close(); } catch (Exception ignored) { }
            }, deadline)) {
                long size = 0;
                byte[] buffer = new byte[8192];
                while (true) {
                    timeRemaining(deadline);
                    // Read at most the expected bytes plus one sentinel byte, never an unbounded body.
                    int limit = size == target.sizeBytes() ? 1 : (int) Math.min(buffer.length, target.sizeBytes() - size);
                    int n;
                    try { n = stream.read(buffer, 0, limit); }
                    catch (Exception interrupted) { timeRemaining(deadline); throw interrupted; }
                    timeRemaining(deadline);
                    if (n < 0) break;
                    size += n;
                    if (size > target.sizeBytes()) throw failure("NAS_COPY_OBJECT_IDENTITY_CHANGED");
                    sha.update(buffer, 0, n);
                }
                timeRemaining(deadline);
                if (size != target.sizeBytes() || !target.checksum().equals(HexFormat.of().formatHex(sha.digest())))
                    throw failure("NAS_COPY_OBJECT_IDENTITY_CHANGED");
            }
        }
        return State.PRESENT_EXACT;
    }

    private long deadline() { return System.nanoTime() + properties.getIoTimeoutMs() * 1_000_000; }
    private void timeRemaining(long deadline) {
        if (System.nanoTime() - deadline >= 0) throw failure("NAS_COPY_OBJECT_IO_TIMEOUT");
    }
    private void unchanged(String digest) {
        if (!digest.equals(configurationDigest())) throw failure("NAS_COPY_PROVIDER_CHANGED");
    }
    private static boolean missing(ErrorResponseException exception) {
        return exception.response() != null && exception.response().code() == 404
            && (code(exception, "NoSuchKey") || code(exception, "NoSuchVersion"));
    }
    private static boolean code(ErrorResponseException exception, String code) {
        return exception.errorResponse() != null && code.equals(exception.errorResponse().code());
    }
    private static String value(String value) { return value == null ? "" : value; }
    private static String etag(String value) {
        if (value == null) return "";
        return value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")
            ? value.substring(1, value.length() - 1) : value;
    }
    private static final java.util.Set<String> SAFE_CODES = java.util.Set.of(
        "PLATFORM_FILE_MAINTENANCE",
        "NAS_COPY_BUCKET_EXPIRATION_FORBIDDEN",
        "NAS_COPY_BUCKET_NOT_ALLOWED",
        "NAS_COPY_BUCKET_NOT_PRIVATE",
        "NAS_COPY_BUCKET_VERSIONING_REQUIRED",
        "NAS_COPY_CLEANUP_DISABLED",
        "NAS_COPY_CONFIGURATION_INVALID",
        "NAS_COPY_DELETE_ADMISSION_REJECTED",
        "NAS_COPY_DELETE_OUTCOME_UNKNOWN",
        "NAS_COPY_DELETE_PERMIT_INVALID",
        "NAS_COPY_DELETE_PERMIT_USED",
        "NAS_COPY_DELETE_PRECONDITION_FAILED",
        "NAS_COPY_IDENTITY_INVALID",
        "NAS_COPY_IO_TRANSACTION_FORBIDDEN",
        "NAS_COPY_OBJECT_ALREADY_ABSENT",
        "NAS_COPY_OBJECT_IDENTITY_CHANGED",
        "NAS_COPY_OBJECT_INSPECTION_FAILED",
        "NAS_COPY_OBJECT_IO_TIMEOUT",
        "NAS_COPY_OBJECT_TOO_LARGE",
        "NAS_COPY_PROVIDER_CHANGED");
    private static BusinessException sanitized(BusinessException exception) {
        return failure(exception.getCode() != null && SAFE_CODES.contains(exception.getCode()) ? exception.getCode() : "NAS_COPY_DELETE_PRECONDITION_FAILED");
    }
    private static BusinessException failure(String code) {
        return new BusinessException(code, "副本清理条件未满足或结果尚未确认，本次保留待复核状态。",
            "PLATFORM_FILE_MAINTENANCE".equals(code) ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.CONFLICT);
    }
}
