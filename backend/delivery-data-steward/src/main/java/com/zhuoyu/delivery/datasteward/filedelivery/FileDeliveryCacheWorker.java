package com.zhuoyu.delivery.datasteward.filedelivery;

import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;

import com.zhuoyu.delivery.datasteward.filedelivery.CloudCacheGateway.CloudObject;
import com.zhuoyu.delivery.datasteward.filedelivery.CloudCacheGateway.UploadedPart;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.AttemptClaim;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.PartSnapshot;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryCacheStore.SourceIdentity;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceGrant;
import com.zhuoyu.delivery.datasteward.storage.port.ObjectificationReadPort;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(
    prefix = "delivery.file-delivery",
    name = "worker-enabled",
    havingValue = "true",
    matchIfMissing = false
)
public class FileDeliveryCacheWorker {

    private static final Logger log = LoggerFactory.getLogger(FileDeliveryCacheWorker.class);
    private static final int MAX_TRANSIENT_RETRIES = 2;

    private final FileDeliveryCacheStore store;
    private final CloudCacheGateway cloud;
    private final FileDeliverySourceGrantService sourceGrants;
    private final ObjectificationReadPort sourcePort;
    private final FileDeliveryProperties properties;
    private final FileDeliveryCompletionService completion;
    private final Clock clock;
    private final String leaseOwner = "file-delivery-" + UUID.randomUUID();
    private ScheduledExecutorService scheduler;
    private volatile ExecutorService partExecutor;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private FileWorkGate fileWorkGate = new FileWorkGate(FileWorkGate.Mode.OPEN);
    private volatile FileDeliveryBandwidthLimiter bandwidthLimiter;
    private volatile Semaphore transferSlots;

    @Autowired
    public FileDeliveryCacheWorker(
        FileDeliveryCacheStore store,
        CloudCacheGateway cloud,
        FileDeliverySourceGrantService sourceGrants,
        ObjectificationReadPort sourcePort,
        FileDeliveryProperties properties,
        FileDeliveryCompletionService completion
    ) {
        this(store, cloud, sourceGrants, sourcePort, properties, completion, Clock.systemUTC());
    }

    FileDeliveryCacheWorker(
        FileDeliveryCacheStore store,
        CloudCacheGateway cloud,
        FileDeliverySourceGrantService sourceGrants,
        ObjectificationReadPort sourcePort,
        FileDeliveryProperties properties,
        FileDeliveryCompletionService completion,
        Clock clock
    ) {
        this.store = Objects.requireNonNull(store, "store");
        this.cloud = Objects.requireNonNull(cloud, "cloud");
        this.sourceGrants = Objects.requireNonNull(sourceGrants, "sourceGrants");
        this.sourcePort = Objects.requireNonNull(sourcePort, "sourcePort");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.completion = Objects.requireNonNull(completion, "completion");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @PostConstruct
    void start() {
        properties.validateTransferLimits();
        AtomicInteger laneNumber = new AtomicInteger();
        scheduler = Executors.newScheduledThreadPool(
            properties.getMaxConcurrentFiles(),
            task -> daemonThread(task, "file-delivery-cache-lane-" + laneNumber.incrementAndGet())
        );
        for (int lane = 1; lane <= properties.getMaxConcurrentFiles(); lane++) {
            String workerId = leaseOwner + "-" + lane;
            scheduler.scheduleWithFixedDelay(
                () -> pollSafely(workerId), 5L, 3L, TimeUnit.SECONDS
            );
        }
        partExecutor();
        log.info(
            "File delivery cache worker started: fileLanes={}, partLanes={}, "
                + "maxInFlightBytes={}, maxBytesPerSecond={}",
            properties.getMaxConcurrentFiles(), properties.getMaxConcurrentParts(),
            properties.getMaxInFlightBytes(), properties.getMaxBytesPerSecond()
        );
    }

    @PreDestroy
    void stop() {
        if (scheduler != null) {
            scheduler.shutdown();
        }
        if (partExecutor != null) {
            partExecutor.shutdown();
        }
    }

    void pollSafely() {
        pollSafely(leaseOwner);
    }

    private void pollSafely(String workerId) {
        try {
            runOne(workerId);
        } catch (RuntimeException exception) {
            log.warn("File delivery cache poll failed: type={}",
                exception.getClass().getSimpleName());
        }
    }

    boolean runOne(String workerId) {
        try (var work = fileWorkGate.open(FileWorkGate.Kind.CLOUD_CACHE)) {
            return runAdmitted(workerId);
        }
    }

    private boolean runAdmitted(String workerId) {
        Instant now = clock.instant();
        Optional<AttemptClaim> available = store.claimNext(
            workerId,
            now,
            now.plus(properties.getLeaseDuration()),
            randomFence()
        );
        if (available.isEmpty()) {
            return false;
        }
        AttemptClaim claim = available.get();
        AtomicReference<AttemptClaim> activeClaim = new AtomicReference<>(claim);
        try {
            transfer(claim, activeClaim);
        } catch (RuntimeException exception) {
            handleFailure(activeClaim.get(), exception);
        }
        return true;
    }

    private void transfer(
        AttemptClaim originalClaim,
        AtomicReference<AttemptClaim> activeClaim
    ) {
        ExactSourceGrant grant = sourceGrants.issue(originalClaim);
        assertSourceMatches(originalClaim.cache().source(), sourcePort.describe(grant));
        AttemptClaim claim = originalClaim;
        if (claim.providerUploadId() != null && !claim.providerUploadId().isBlank()) {
            Optional<CloudObject> completed = cloud.find(claim.cache().providerObjectRef());
            if (completed.isPresent()) {
                finishCompletedObject(claim, completed.get());
                return;
            }
        }
        if (claim.providerUploadId() == null || claim.providerUploadId().isBlank()) {
            var upload = cloud.initiateMultipart(
                claim.cache().providerObjectRef(),
                claim.cache().source().mimeType(),
                claim.cache().source().checksum(),
                claim.cache().source().sizeBytes()
            );
            claim = store.saveProviderUploadId(claim, upload.uploadId());
            activeClaim.set(claim);
        }

        List<UploadedPart> remoteParts = new ArrayList<>(cloud.listParts(
            claim.cache().providerObjectRef(),
            claim.providerUploadId()
        ));
        Map<Integer, UploadedPart> remoteByNumber = byPartNumber(remoteParts);
        Map<Integer, PartSnapshot> databaseByNumber = new HashMap<>();
        for (PartSnapshot part : store.parts(claim.attemptId())) {
            databaseByNumber.put(part.partNumber(), part);
        }

        long partSize = properties.getPartSizeBytes();
        long total = claim.cache().source().sizeBytes();
        int partNumber = 1;
        List<PartPlan> parts = new ArrayList<>();
        for (long offset = 0L; offset < total; offset += partSize, partNumber++) {
            long length = Math.min(partSize, total - offset);
            UploadedPart remote = remoteByNumber.get(partNumber);
            PartSnapshot recorded = databaseByNumber.get(partNumber);
            parts.add(new PartPlan(
                partNumber,
                offset,
                length,
                samePart(remote, recorded, offset, length)
            ));
        }
        uploadParts(claim, grant, parts, remoteByNumber);

        List<UploadedPart> completeParts = remoteByNumber.values().stream()
            .sorted(Comparator.comparingInt(UploadedPart::partNumber))
            .toList();
        if (completeParts.size() != partNumber - 1) {
            throw cacheUploadFailed();
        }
        store.markVerifying(claim);
        renew(claim);
        CloudObject completed = cloud.completeMultipart(
            claim.cache().providerObjectRef(),
            claim.providerUploadId(),
            completeParts
        );
        finishVerifyingObject(claim, completed);
    }

    private void uploadParts(
        AttemptClaim claim,
        ExactSourceGrant grant,
        List<PartPlan> parts,
        Map<Integer, UploadedPart> remoteByNumber
    ) {
        if (parts.isEmpty()) {
            renew(claim);
            return;
        }
        int cursor = 0;
        while (cursor < parts.size()) {
            List<PreparedPart> prepared = new ArrayList<>();
            try {
                while (cursor < parts.size()
                    && prepared.size() < properties.getMaxConcurrentParts()) {
                    PartPlan part = parts.get(cursor++);
                    renew(claim);
                    if (part.alreadyUploaded()) {
                        consumeSourceRange(claim, grant, part);
                    } else {
                        acquireTransferSlot(claim);
                        try {
                            prepared.add(readSourcePart(claim, grant, part));
                        } catch (RuntimeException failure) {
                            transferSlots().release();
                            throw failure;
                        }
                    }
                }
            } catch (RuntimeException failure) {
                releasePreparedSlots(prepared);
                throw failure;
            }
            ExecutorCompletionService<PartUpload> uploads =
                new ExecutorCompletionService<>(partExecutor());
            for (PreparedPart part : prepared) {
                uploads.submit(() -> uploadPreparedPart(claim, part));
            }
            RuntimeException firstFailure = null;
            int remaining = prepared.size();
            prepared.clear();
            while (remaining-- > 0) {
                Future<PartUpload> completed = awaitUpload(claim, uploads);
                try {
                    PartUpload uploaded = getCompleted(completed);
                    store.savePart(claim, uploaded.part(), uploaded.sourceOffset());
                    remoteByNumber.put(uploaded.part().partNumber(), uploaded.part());
                } catch (RuntimeException failure) {
                    if (firstFailure == null) {
                        firstFailure = failure;
                    }
                } finally {
                    transferSlots().release();
                }
                renew(claim);
            }
            if (firstFailure != null) {
                throw firstFailure;
            }
        }
    }

    private PreparedPart readSourcePart(
        AttemptClaim claim,
        ExactSourceGrant grant,
        PartPlan part
    ) {
        try (ObjectificationReadPort.ObjectRange range = sourcePort.openRange(
            grant, part.sourceOffset(), part.length())) {
            assertRangeMatches(
                claim.cache().source(), range, part.sourceOffset(), part.length()
            );
            if (part.length() > Integer.MAX_VALUE) {
                throw cacheUploadFailed();
            }
            byte[] bytes = range.inputStream().readNBytes((int) part.length());
            if (bytes.length != part.length() || range.inputStream().read() != -1) {
                throw cacheUploadFailed();
            }
            return new PreparedPart(part, bytes);
        } catch (Exception exception) {
            throw wrap(exception);
        }
    }

    private void consumeSourceRange(
        AttemptClaim claim,
        ExactSourceGrant grant,
        PartPlan part
    ) {
        try (ObjectificationReadPort.ObjectRange range = sourcePort.openRange(
            grant, part.sourceOffset(), part.length())) {
            assertRangeMatches(
                claim.cache().source(), range, part.sourceOffset(), part.length()
            );
            byte[] buffer = new byte[64 * 1024];
            long remaining = part.length();
            while (remaining > 0L) {
                int read = range.inputStream().read(
                    buffer, 0, (int) Math.min(buffer.length, remaining)
                );
                if (read <= 0) {
                    throw cacheUploadFailed();
                }
                remaining -= read;
            }
            if (range.inputStream().read() != -1) {
                throw cacheUploadFailed();
            }
            renew(claim);
        } catch (Exception exception) {
            throw wrap(exception);
        }
    }

    private PartUpload uploadPreparedPart(AttemptClaim claim, PreparedPart prepared) {
        PartPlan part = prepared.plan();
        try {
            UploadedPart uploaded = cloud.uploadPart(
                claim.cache().providerObjectRef(),
                claim.providerUploadId(),
                part.partNumber(),
                bandwidthLimiter().wrap(new ByteArrayInputStream(prepared.bytes())),
                part.length()
            );
            return new PartUpload(uploaded, part.sourceOffset());
        } catch (Exception exception) {
            throw wrap(exception);
        }
    }

    private Future<PartUpload> awaitUpload(
        AttemptClaim claim,
        ExecutorCompletionService<PartUpload> uploads
    ) {
        long heartbeatMillis = Math.max(
            1_000L, properties.getLeaseDuration().toMillis() / 3L
        );
        while (true) {
            try {
                Future<PartUpload> completed = uploads.poll(
                    heartbeatMillis, TimeUnit.MILLISECONDS
                );
                if (completed != null) {
                    return completed;
                }
                renew(claim);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw cacheUploadFailed();
            }
        }
    }

    private static PartUpload getCompleted(Future<PartUpload> completed) {
        try {
            return completed.get();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw cacheUploadFailed();
        } catch (ExecutionException exception) {
            throw wrapCause(exception.getCause());
        }
    }

    private void acquireTransferSlot(AttemptClaim claim) {
        long heartbeatMillis = Math.max(
            1_000L, properties.getLeaseDuration().toMillis() / 3L
        );
        while (true) {
            try {
                if (transferSlots().tryAcquire(heartbeatMillis, TimeUnit.MILLISECONDS)) {
                    return;
                }
                renew(claim);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw cacheUploadFailed();
            }
        }
    }

    private Semaphore transferSlots() {
        Semaphore current = transferSlots;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (transferSlots == null) {
                transferSlots = new Semaphore(properties.getMaxConcurrentParts(), true);
            }
            return transferSlots;
        }
    }

    private void releasePreparedSlots(List<PreparedPart> prepared) {
        if (!prepared.isEmpty()) {
            transferSlots().release(prepared.size());
            prepared.clear();
        }
    }

    private ExecutorService partExecutor() {
        ExecutorService current = partExecutor;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (partExecutor == null) {
                properties.validateTransferLimits();
                AtomicInteger partNumber = new AtomicInteger();
                partExecutor = fileWorkGate.trackedExecutor(Executors.newFixedThreadPool(
                    properties.getMaxConcurrentParts(),
                    task -> daemonThread(
                        task, "file-delivery-cache-part-" + partNumber.incrementAndGet()
                    )
                ), FileWorkGate.Kind.STORE_WRITE);
            }
            return partExecutor;
        }
    }

    private FileDeliveryBandwidthLimiter bandwidthLimiter() {
        FileDeliveryBandwidthLimiter current = bandwidthLimiter;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (bandwidthLimiter == null) {
                bandwidthLimiter = new FileDeliveryBandwidthLimiter(
                    properties.getMaxBytesPerSecond()
                );
            }
            return bandwidthLimiter;
        }
    }

    private static Thread daemonThread(Runnable task, String name) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        return thread;
    }

    private void finishCompletedObject(
        AttemptClaim claim,
        CloudObject completed
    ) {
        store.markVerifying(claim);
        renew(claim);
        finishVerifyingObject(claim, completed);
    }

    private void finishVerifyingObject(
        AttemptClaim claim,
        CloudObject completed
    ) {
        verifyHead(claim.cache().source(), completed);
        String cloudChecksum = checksumCloud(claim);
        if (!claim.cache().source().checksum().equals(cloudChecksum)) {
            cloud.delete(claim.cache().providerObjectRef());
            throw checksumMismatch();
        }
        ExactSourceGrant verificationGrant = sourceGrants.issue(claim);
        assertSourceMatches(
            claim.cache().source(),
            sourcePort.describe(verificationGrant)
        );
        completion.ready(claim);
    }

    private String checksumCloud(AttemptClaim claim) {
        MessageDigest digest = sha256Digest();
        long total = claim.cache().source().sizeBytes();
        long chunk = Math.min(properties.getPartSizeBytes(), ObjectificationReadPort.MAX_RANGE_BYTES);
        byte[] buffer = new byte[64 * 1024];
        for (long offset = 0L; offset < total; offset += chunk) {
            long length = Math.min(chunk, total - offset);
            renew(claim);
            try (InputStream input = cloud.openRange(
                claim.cache().providerObjectRef(), offset, length)) {
                long remaining = length;
                while (remaining > 0L) {
                    int read = input.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                    if (read < 0) {
                        throw cacheUploadFailed();
                    }
                    digest.update(buffer, 0, read);
                    remaining -= read;
                }
                if (input.read() != -1) {
                    throw cacheUploadFailed();
                }
            } catch (IOException exception) {
                throw wrap(exception);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private void renew(AttemptClaim claim) {
        store.renewLease(claim, clock.instant().plus(properties.getLeaseDuration()));
    }

    private void handleFailure(AttemptClaim claim, RuntimeException exception) {
        String code = errorCode(exception);
        if (isTransient(code) && claim.retryCount() < MAX_TRANSIENT_RETRIES) {
            store.retry(claim, code, clock.instant().plusSeconds(15L));
            return;
        }
        try {
            if (claim.providerUploadId() != null && !claim.providerUploadId().isBlank()) {
                cloud.abortMultipart(claim.cache().providerObjectRef(), claim.providerUploadId());
            }
        } catch (RuntimeException ignored) {
            log.warn("File delivery multipart abort failed: code={}", code);
        }
        completion.failed(claim, code);
    }

    private static void assertSourceMatches(
        SourceIdentity expected,
        ObjectificationReadPort.ObjectifiedSource actual
    ) {
        if (actual == null
            || actual.projectId() != expected.projectId()
            || actual.fileId() != expected.fileId()
            || actual.revisionId() != expected.revisionId()
            || actual.sourceRevisionObjectId() != expected.revisionObjectId()
            || actual.sourceObjectVersionId() != expected.objectVersionId()
            || actual.sizeBytes() != expected.sizeBytes()
            || !Objects.equals(actual.checksum(), expected.checksum())) {
            throw sourceVersionChanged();
        }
    }

    private static void assertRangeMatches(
        SourceIdentity expected,
        ObjectificationReadPort.ObjectRange actual,
        long offset,
        long length
    ) {
        if (actual.projectId() != expected.projectId()
            || actual.fileId() != expected.fileId()
            || actual.revisionId() != expected.revisionId()
            || actual.sourceRevisionObjectId() != expected.revisionObjectId()
            || actual.sourceObjectVersionId() != expected.objectVersionId()
            || actual.totalSizeBytes() != expected.sizeBytes()
            || actual.offset() != offset
            || actual.length() != length
            || !Objects.equals(actual.checksum(), expected.checksum())) {
            throw sourceVersionChanged();
        }
    }

    private static void verifyHead(SourceIdentity expected, CloudObject actual) {
        if (actual == null
            || actual.sizeBytes() != expected.sizeBytes()
            || !Objects.equals(actual.sourceChecksum(), expected.checksum())) {
            throw checksumMismatch();
        }
    }

    private static boolean samePart(
        UploadedPart remote,
        PartSnapshot database,
        long offset,
        long length
    ) {
        return remote != null
            && database != null
            && remote.partNumber() == database.partNumber()
            && remote.sizeBytes() == length
            && database.sizeBytes() == length
            && database.sourceOffset() == offset
            && Objects.equals(remote.etag(), database.providerEtag());
    }

    private static Map<Integer, UploadedPart> byPartNumber(List<UploadedPart> parts) {
        Map<Integer, UploadedPart> indexed = new HashMap<>();
        for (UploadedPart part : parts) {
            if (indexed.put(part.partNumber(), part) != null) {
                throw cacheUploadFailed();
            }
        }
        return indexed;
    }

    private static String randomFence() {
        return HexFormat.of().formatHex(sha256Digest().digest(
            UUID.randomUUID().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)
        ));
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String errorCode(RuntimeException exception) {
        if (exception instanceof BusinessException business
            && business.getCode() != null
            && !business.getCode().isBlank()) {
            return business.getCode();
        }
        return "CACHE_UPLOAD_FAILED";
    }

    private static boolean isTransient(String code) {
        return "CACHE_UPLOAD_FAILED".equals(code)
            || "COS_TEMPORARILY_UNAVAILABLE".equals(code);
    }

    private static RuntimeException wrap(Exception exception) {
        return exception instanceof RuntimeException runtime
            ? runtime
            : cacheUploadFailed();
    }

    private static RuntimeException wrapCause(Throwable cause) {
        return cause instanceof RuntimeException runtime
            ? runtime
            : cacheUploadFailed();
    }

    private static BusinessException cacheUploadFailed() {
        return new BusinessException(
            "CACHE_UPLOAD_FAILED",
            "高速缓存写入失败，任务可安全重试。",
            org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE
        );
    }

    private static BusinessException checksumMismatch() {
        return new BusinessException(
            "CACHE_CHECKSUM_MISMATCH",
            "高速缓存完整性校验失败。",
            org.springframework.http.HttpStatus.CONFLICT
        );
    }

    private static BusinessException sourceVersionChanged() {
        return new BusinessException(
            "SOURCE_VERSION_CHANGED",
            "源版本已变化，本次缓存任务已安全停止。",
            org.springframework.http.HttpStatus.CONFLICT
        );
    }

    private record PartPlan(
        int partNumber,
        long sourceOffset,
        long length,
        boolean alreadyUploaded
    ) {
    }

    private record PreparedPart(PartPlan plan, byte[] bytes) {
    }

    private record PartUpload(UploadedPart part, long sourceOffset) {
    }
}
