package com.zhuoyu.delivery.visualization.bimlw.preview;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.filedelivery.CloudCacheGateway;
import com.zhuoyu.delivery.datasteward.filedelivery.FileDeliveryProperties;
import com.zhuoyu.delivery.datasteward.filedelivery.TencentCosCacheGatewayFactory;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ViewerArtifactCode;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.bimlw.viewer.BimLwV2ViewerAccessService;
import com.zhuoyu.delivery.visualization.bimlw.viewer.BimLwV2ViewerStore;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import java.util.zip.GZIPOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class BimLwCosArtifactPublisher implements BimLwCosArtifactMirror, AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(BimLwCosArtifactPublisher.class);

    private static final Set<ViewerArtifactCode> PUBLISHABLE_CODES = Set.of(
        ViewerArtifactCode.FRAGMENTS_MODEL,
        ViewerArtifactCode.COMPONENT_INDEX,
        ViewerArtifactCode.RELATIONS,
        ViewerArtifactCode.PROPERTIES,
        ViewerArtifactCode.MODEL_METADATA,
        ViewerArtifactCode.THUMBNAIL_IMAGE,
        ViewerArtifactCode.PREVIEW_IMAGE
    );
    private static final Pattern SAFE_PREFIX = Pattern.compile("[A-Za-z0-9][A-Za-z0-9/_-]{0,190}");
    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
    private static final long MIN_PART_SIZE = 5L * 1024 * 1024;
    private static final long MAX_PART_SIZE = 32L * 1024 * 1024;
    private static final long MAX_SINGLE_PUT_BYTES = 512L * 1024 * 1024;
    private static final long GZIP_MIN_BYTES = 1024L;
    private static final int MAX_CONCURRENT_ARTIFACT_UPLOADS = 4;
    private static final String GZIP_ENCODING = "gzip";
    private static final Duration MAX_SIGNED_URL_TTL = Duration.ofMinutes(5);

    private final CloudCacheGateway cloud;
    private final boolean dedicatedCloud;
    private final String prefixOverride;
    private final FileDeliveryProperties fileDeliveryProperties;
    private final BimLwV2ViewerStore viewerStore;
    private final StorageService storage;
    private final TemporaryModelPublicationStore publications;
    private final ObjectMapper objectMapper;

    public BimLwCosArtifactPublisher(
        CloudCacheGateway cloud,
        FileDeliveryProperties fileDeliveryProperties,
        BimLwV2ViewerStore viewerStore,
        StorageService storage,
        TemporaryModelPublicationStore publications,
        ObjectMapper objectMapper
    ) {
        this(cloud, fileDeliveryProperties, viewerStore, storage, publications, objectMapper, null);
    }

    @Autowired
    public BimLwCosArtifactPublisher(
        CloudCacheGateway cloud,
        FileDeliveryProperties fileDeliveryProperties,
        BimLwV2ViewerStore viewerStore,
        StorageService storage,
        TemporaryModelPublicationStore publications,
        ObjectMapper objectMapper,
        TemporaryModelPublicationProperties publicationProperties
    ) {
        CloudCacheGateway resolvedCloud = Objects.requireNonNull(cloud, "cloud");
        boolean usingDedicated = false;
        String resolvedPrefix = null;
        if (publicationProperties != null
            && publicationProperties.getCosCredentialsFile() != null
            && !publicationProperties.getCosCredentialsFile().isBlank()) {
            String credentialsFile = publicationProperties.getCosCredentialsFile().trim();
            String prefix = publicationProperties.getCosPrefix();
            try {
                resolvedCloud = TencentCosCacheGatewayFactory.createFromCredentialsFile(
                    Path.of(credentialsFile), prefix
                );
                usingDedicated = true;
                resolvedPrefix = prefix;
                LOG.info("BIM_LW_COS_DEDICATED_BUCKET_ACTIVE prefix={}", normalizePrefix(prefix));
            } catch (IOException | RuntimeException ex) {
                LOG.warn("BIM_LW_COS_DEDICATED_BUCKET_FALLBACK: failed to load dedicated COS credentials file ({}); falling back to shared FileDelivery COS gateway",
                    ex.getClass().getSimpleName());
            }
        }
        this.cloud = resolvedCloud;
        this.dedicatedCloud = usingDedicated;
        this.prefixOverride = resolvedPrefix;
        this.fileDeliveryProperties = Objects.requireNonNull(fileDeliveryProperties, "fileDeliveryProperties");
        this.viewerStore = Objects.requireNonNull(viewerStore, "viewerStore");
        this.storage = Objects.requireNonNull(storage, "storage");
        this.publications = Objects.requireNonNull(publications, "publications");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
    }

    @Override
    public void close() {
        if (dedicatedCloud && cloud instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception ignored) {
                // Ignore shutdown close error.
            }
        }
    }

    @FunctionalInterface
    public interface UploadProgressListener {
        UploadProgressListener NOOP = (completedBytes, totalBytes, completedArtifacts, totalArtifacts) -> {};

        void onProgress(long completedBytes, long totalBytes, int completedArtifacts, int totalArtifacts);
    }

    public PublishResult publish(long projectId, long artifactSetId, String artifactSetDigest) {
        return publish(projectId, artifactSetId, artifactSetDigest, UploadProgressListener.NOOP);
    }

    public PublishResult publish(
        long projectId,
        long artifactSetId,
        String artifactSetDigest,
        UploadProgressListener progressListener
    ) {
        if (projectId <= 0L || artifactSetId <= 0L || artifactSetDigest == null
            || !DIGEST.matcher(artifactSetDigest).matches()) {
            throw new IllegalArgumentException("Invalid artifact set identity for COS publication");
        }
        UploadProgressListener safeListener = progressListener != null ? progressListener : UploadProgressListener.NOOP;
        cloud.validateConnection();
        List<BimLwV2ViewerStore.ArtifactRecord> artifacts = viewerStore.listArtifacts(artifactSetId).stream()
            .filter(artifact -> PUBLISHABLE_CODES.contains(artifact.artifactCode()))
            .toList();
        boolean hasGeometry = artifacts.stream()
            .anyMatch(artifact -> artifact.artifactCode() == ViewerArtifactCode.FRAGMENTS_MODEL);
        if (!hasGeometry) {
            throw new BusinessException(
                "BIM_LW_ARTIFACT_INCOMPLETE",
                "轻量化几何产物尚未就绪，无法上传 COS。",
                HttpStatus.PRECONDITION_FAILED
            );
        }
        String cosPrefix = objectPrefix(projectId, artifactSetDigest);
        long totalSourceBytes = artifacts.stream().mapToLong(BimLwV2ViewerStore.ArtifactRecord::sizeBytes).sum();
        int totalArtifacts = artifacts.size();
        AtomicLong completedSourceBytes = new AtomicLong(0L);
        AtomicInteger completedArtifacts = new AtomicInteger(0);
        safeListener.onProgress(0L, totalSourceBytes, 0, totalArtifacts);

        List<CosManifestItem> uploadedItems = uploadAllArtifacts(
            artifacts, cosPrefix, totalSourceBytes, totalArtifacts,
            completedSourceBytes, completedArtifacts, safeListener
        );
        try {
            String manifestJson = objectMapper.writeValueAsString(uploadedItems);
            return new PublishResult(cosPrefix, List.copyOf(uploadedItems), manifestJson);
        } catch (IOException exception) {
            throw new IllegalStateException("Failed to serialize COS manifest", exception);
        }
    }

    private List<CosManifestItem> uploadAllArtifacts(
        List<BimLwV2ViewerStore.ArtifactRecord> artifacts,
        String cosPrefix,
        long totalSourceBytes,
        int totalArtifacts,
        AtomicLong completedSourceBytes,
        AtomicInteger completedArtifacts,
        UploadProgressListener listener
    ) {
        if (artifacts.size() <= 1) {
            List<CosManifestItem> single = new ArrayList<>(artifacts.size());
            for (BimLwV2ViewerStore.ArtifactRecord artifact : artifacts) {
                single.add(uploadArtifactAndRecordProgress(
                    artifact, cosPrefix, totalSourceBytes, totalArtifacts,
                    completedSourceBytes, completedArtifacts, listener
                ));
            }
            return single;
        }
        int poolSize = Math.min(MAX_CONCURRENT_ARTIFACT_UPLOADS, artifacts.size());
        AtomicInteger threadIndex = new AtomicInteger(1);
        ExecutorService executor = Executors.newFixedThreadPool(poolSize, runnable -> {
            Thread thread = new Thread(runnable, "bim-lw-cos-upload-" + threadIndex.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        });
        List<Future<CosManifestItem>> futures = new ArrayList<>(artifacts.size());
        try {
            for (BimLwV2ViewerStore.ArtifactRecord artifact : artifacts) {
                futures.add(executor.submit(() -> uploadArtifactAndRecordProgress(
                    artifact, cosPrefix, totalSourceBytes, totalArtifacts,
                    completedSourceBytes, completedArtifacts, listener
                )));
            }
            List<CosManifestItem> uploadedItems = new ArrayList<>(artifacts.size());
            for (Future<CosManifestItem> future : futures) {
                uploadedItems.add(awaitFuture(future));
            }
            return uploadedItems;
        } catch (RuntimeException failure) {
            for (Future<CosManifestItem> future : futures) {
                future.cancel(true);
            }
            throw failure;
        } finally {
            executor.shutdownNow();
        }
    }

    private CosManifestItem uploadArtifactAndRecordProgress(
        BimLwV2ViewerStore.ArtifactRecord artifact,
        String cosPrefix,
        long totalSourceBytes,
        int totalArtifacts,
        AtomicLong completedSourceBytes,
        AtomicInteger completedArtifacts,
        UploadProgressListener listener
    ) {
        String objectRef = cosPrefix + "/" + artifact.artifactCode().name();
        AtomicLong artifactReportedBytes = new AtomicLong(0L);
        uploadSingleArtifact(artifact, objectRef, deltaSourceBytes -> {
            if (deltaSourceBytes <= 0L) {
                return;
            }
            long previous = artifactReportedBytes.getAndAdd(deltaSourceBytes);
            long cappedDelta = Math.max(0L, Math.min(artifact.sizeBytes(), previous + deltaSourceBytes) - previous);
            if (cappedDelta > 0L) {
                long done = Math.min(totalSourceBytes, completedSourceBytes.addAndGet(cappedDelta));
                listener.onProgress(done, totalSourceBytes, completedArtifacts.get(), totalArtifacts);
            }
        });
        long remaining = Math.max(0L, artifact.sizeBytes() - artifactReportedBytes.get());
        long doneBytes = remaining > 0L
            ? Math.min(totalSourceBytes, completedSourceBytes.addAndGet(remaining))
            : Math.min(totalSourceBytes, completedSourceBytes.get());
        int doneCount = completedArtifacts.incrementAndGet();
        listener.onProgress(doneBytes, totalSourceBytes, doneCount, totalArtifacts);
        return new CosManifestItem(
            artifact.artifactCode().name(),
            objectRef,
            artifact.contentType(),
            artifact.sizeBytes(),
            artifact.checksum()
        );
    }

    private static CosManifestItem awaitFuture(Future<CosManifestItem> future) {
        try {
            return future.get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new BusinessException(
                "COS_ARTIFACT_UPLOAD_INTERRUPTED",
                "轻量化产物上传 COS 被中断，请重试。",
                HttpStatus.SERVICE_UNAVAILABLE
            );
        } catch (ExecutionException executionException) {
            Throwable cause = executionException.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("Unexpected COS artifact upload failure", cause);
        }
    }

    private void uploadSingleArtifact(
        BimLwV2ViewerStore.ArtifactRecord artifact,
        String objectRef,
        java.util.function.LongConsumer onSourceBytesAdvanced
    ) {
        boolean preferGzip = shouldGzipCompress(artifact);
        Optional<CloudCacheGateway.CloudObject> existing = cloud.find(objectRef);
        if (matchesExistingCosObject(artifact, existing, preferGzip)) {
            onSourceBytesAdvanced.accept(artifact.sizeBytes());
            return;
        }
        if (preferGzip) {
            uploadGzipCompressedArtifact(artifact, objectRef, onSourceBytesAdvanced);
            return;
        }
        uploadRawArtifact(artifact, objectRef, onSourceBytesAdvanced);
    }

    private static boolean shouldGzipCompress(BimLwV2ViewerStore.ArtifactRecord artifact) {
        if (artifact.sizeBytes() < GZIP_MIN_BYTES) {
            return false;
        }
        String contentType = artifact.contentType();
        if (contentType == null) {
            return false;
        }
        String lower = contentType.toLowerCase(Locale.ROOT);
        return lower.startsWith("application/json") || lower.startsWith("text/");
    }

    private static boolean matchesExistingCosObject(
        BimLwV2ViewerStore.ArtifactRecord artifact,
        Optional<CloudCacheGateway.CloudObject> existing,
        boolean preferGzip
    ) {
        if (existing.isEmpty()) {
            return false;
        }
        CloudCacheGateway.CloudObject found = existing.get();
        if (!artifact.checksum().equalsIgnoreCase(Objects.toString(found.sourceChecksum(), ""))) {
            return false;
        }
        if (found.sizeBytes() == artifact.sizeBytes() && !GZIP_ENCODING.equalsIgnoreCase(found.contentEncoding())) {
            return true;
        }
        return preferGzip
            && GZIP_ENCODING.equalsIgnoreCase(found.contentEncoding())
            && found.sizeBytes() > 0L;
    }

    private void uploadGzipCompressedArtifact(
        BimLwV2ViewerStore.ArtifactRecord artifact,
        String objectRef,
        java.util.function.LongConsumer onSourceBytesAdvanced
    ) {
        Path tempGzip = null;
        try {
            tempGzip = Files.createTempFile("bim-lw-cos-gz-", ".tmp");
            long compressedSize = compressArtifactToGzipFile(artifact, tempGzip, onSourceBytesAdvanced);
            if (compressedSize <= 0L || compressedSize >= artifact.sizeBytes()) {
                uploadRawArtifact(artifact, objectRef, onSourceBytesAdvanced);
                return;
            }
            uploadLocalFile(
                artifact, objectRef, tempGzip, compressedSize, GZIP_ENCODING, onSourceBytesAdvanced
            );
        } catch (UnsupportedOperationException unsupportedEncoding) {
            uploadRawArtifact(artifact, objectRef, onSourceBytesAdvanced);
        } catch (IOException exception) {
            throw new BusinessException(
                "COS_ARTIFACT_READ_FAILED",
                "读取或压缩轻量化产物上传 COS 失败。",
                HttpStatus.SERVICE_UNAVAILABLE
            );
        } finally {
            if (tempGzip != null) {
                try {
                    Files.deleteIfExists(tempGzip);
                } catch (IOException ignored) {
                    // Best-effort temp file cleanup.
                }
            }
        }
    }

    private long compressArtifactToGzipFile(
        BimLwV2ViewerStore.ArtifactRecord artifact,
        Path targetFile,
        java.util.function.LongConsumer onSourceBytesAdvanced
    ) throws IOException {
        long readChunkSize = Math.max(MIN_PART_SIZE, Math.min(MAX_PART_SIZE, fileDeliveryProperties.getPartSizeBytes()));
        long compressionCreditTotal = Math.max(1L, artifact.sizeBytes() / 5L);
        long credited = 0L;
        byte[] buffer = new byte[64 * 1024];
        try (GZIPOutputStream gzip = new GZIPOutputStream(
            new BufferedOutputStream(Files.newOutputStream(targetFile, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING), 64 * 1024),
            64 * 1024
        )) {
            long offset = 0L;
            while (offset < artifact.sizeBytes()) {
                long length = Math.min(readChunkSize, artifact.sizeBytes() - offset);
                StorageService.StoredRangeResource chunk = storage.openExactStoredObjectRange(
                    artifact.storageObjectId(),
                    artifact.contentType(),
                    artifact.sizeBytes(),
                    artifact.checksum(),
                    offset,
                    length
                );
                try (InputStream input = chunk.resource().getInputStream()) {
                    int n;
                    while ((n = input.read(buffer)) != -1) {
                        gzip.write(buffer, 0, n);
                    }
                }
                offset += length;
                long targetCredit = (compressionCreditTotal * offset) / artifact.sizeBytes();
                if (targetCredit > credited) {
                    onSourceBytesAdvanced.accept(targetCredit - credited);
                    credited = targetCredit;
                }
            }
        }
        return Files.size(targetFile);
    }

    private void uploadLocalFile(
        BimLwV2ViewerStore.ArtifactRecord artifact,
        String objectRef,
        Path localFile,
        long uploadSizeBytes,
        String contentEncoding,
        java.util.function.LongConsumer onSourceBytesAdvanced
    ) throws IOException {
        long uploadCreditTotal = Math.max(1L, artifact.sizeBytes() - (artifact.sizeBytes() / 5L));
        long partSize = Math.max(MIN_PART_SIZE, Math.min(MAX_PART_SIZE, fileDeliveryProperties.getPartSizeBytes()));
        if (uploadSizeBytes <= partSize) {
            try (InputStream input = Files.newInputStream(localFile, StandardOpenOption.READ)) {
                CloudCacheGateway.CloudObject completed = cloud.putObject(
                    objectRef,
                    artifact.contentType(),
                    contentEncoding,
                    artifact.checksum(),
                    input,
                    uploadSizeBytes
                );
                verifyUploadedObject(artifact, completed, uploadSizeBytes, contentEncoding);
                onSourceBytesAdvanced.accept(uploadCreditTotal);
                return;
            } catch (UnsupportedOperationException fallbackToMultipart) {
                // Gateway only implements multipart; continue below.
            }
        }
        String uploadId;
        try {
            uploadId = cloud.initiateMultipart(
                objectRef,
                artifact.contentType(),
                contentEncoding,
                artifact.checksum(),
                uploadSizeBytes
            ).uploadId();
        } catch (BusinessException exception) {
            if (isMultipartAccessDenied(exception) && uploadSizeBytes <= MAX_SINGLE_PUT_BYTES) {
                try (InputStream input = Files.newInputStream(localFile, StandardOpenOption.READ)) {
                    CloudCacheGateway.CloudObject completed = cloud.putObject(
                        objectRef,
                        artifact.contentType(),
                        contentEncoding,
                        artifact.checksum(),
                        input,
                        uploadSizeBytes
                    );
                    verifyUploadedObject(artifact, completed, uploadSizeBytes, contentEncoding);
                    onSourceBytesAdvanced.accept(uploadCreditTotal);
                    return;
                }
            }
            throw exception;
        }
        List<CloudCacheGateway.UploadedPart> parts = new ArrayList<>();
        try (FileChannel channel = FileChannel.open(localFile, StandardOpenOption.READ)) {
            long offset = 0L;
            long credited = 0L;
            int partNumber = 1;
            while (offset < uploadSizeBytes) {
                long length = Math.min(partSize, uploadSizeBytes - offset);
                channel.position(offset);
                InputStream bounded = boundedStream(Channels.newInputStream(channel), length);
                parts.add(cloud.uploadPart(objectRef, uploadId, partNumber, bounded, length));
                offset += length;
                partNumber++;
                long targetCredit = (uploadCreditTotal * offset) / uploadSizeBytes;
                if (targetCredit > credited) {
                    onSourceBytesAdvanced.accept(targetCredit - credited);
                    credited = targetCredit;
                }
            }
            CloudCacheGateway.CloudObject completed = cloud.completeMultipart(objectRef, uploadId, parts);
            verifyUploadedObject(artifact, completed, uploadSizeBytes, contentEncoding);
        } catch (RuntimeException exception) {
            abortQuietly(objectRef, uploadId);
            throw exception;
        } catch (IOException exception) {
            abortQuietly(objectRef, uploadId);
            throw exception;
        }
    }

    private static InputStream boundedStream(InputStream delegate, long limit) {
        return new InputStream() {
            private long remaining = limit;

            @Override
            public int read() throws IOException {
                if (remaining <= 0L) {
                    return -1;
                }
                int value = delegate.read();
                if (value >= 0) {
                    remaining--;
                }
                return value;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (remaining <= 0L) {
                    return -1;
                }
                int maxRead = (int) Math.min(len, remaining);
                int count = delegate.read(b, off, maxRead);
                if (count > 0) {
                    remaining -= count;
                }
                return count;
            }
        };
    }

    private void uploadRawArtifact(
        BimLwV2ViewerStore.ArtifactRecord artifact,
        String objectRef,
        java.util.function.LongConsumer onSourceBytesAdvanced
    ) {
        String uploadId;
        try {
            uploadId = cloud.initiateMultipart(
                objectRef,
                artifact.contentType(),
                artifact.checksum(),
                artifact.sizeBytes()
            ).uploadId();
        } catch (BusinessException exception) {
            if (isMultipartAccessDenied(exception) && artifact.sizeBytes() <= MAX_SINGLE_PUT_BYTES) {
                uploadSingleArtifactViaPut(artifact, objectRef);
                onSourceBytesAdvanced.accept(artifact.sizeBytes());
                return;
            }
            throw exception;
        }
        long partSize = Math.max(MIN_PART_SIZE, Math.min(MAX_PART_SIZE, fileDeliveryProperties.getPartSizeBytes()));
        List<CloudCacheGateway.UploadedPart> parts = new ArrayList<>();
        try {
            long offset = 0L;
            int partNumber = 1;
            while (offset < artifact.sizeBytes()) {
                long length = Math.min(partSize, artifact.sizeBytes() - offset);
                StorageService.StoredRangeResource chunk = storage.openExactStoredObjectRange(
                    artifact.storageObjectId(),
                    artifact.contentType(),
                    artifact.sizeBytes(),
                    artifact.checksum(),
                    offset,
                    length
                );
                try (InputStream input = chunk.resource().getInputStream()) {
                    parts.add(cloud.uploadPart(objectRef, uploadId, partNumber, input, length));
                }
                offset += length;
                partNumber++;
                onSourceBytesAdvanced.accept(length);
            }
            CloudCacheGateway.CloudObject completed = cloud.completeMultipart(objectRef, uploadId, parts);
            verifyUploadedObject(artifact, completed, artifact.sizeBytes(), null);
        } catch (RuntimeException exception) {
            abortQuietly(objectRef, uploadId);
            throw exception;
        } catch (IOException exception) {
            abortQuietly(objectRef, uploadId);
            throw new BusinessException(
                "COS_ARTIFACT_READ_FAILED",
                "读取轻量化产物上传 COS 失败。",
                HttpStatus.SERVICE_UNAVAILABLE
            );
        }
    }

    private void uploadSingleArtifactViaPut(BimLwV2ViewerStore.ArtifactRecord artifact, String objectRef) {
        try {
            StorageService.StoredRangeResource full = storage.openExactStoredObjectRange(
                artifact.storageObjectId(),
                artifact.contentType(),
                artifact.sizeBytes(),
                artifact.checksum(),
                0L,
                artifact.sizeBytes()
            );
            CloudCacheGateway.CloudObject completed;
            try (InputStream input = full.resource().getInputStream()) {
                completed = cloud.putObject(
                    objectRef,
                    artifact.contentType(),
                    artifact.checksum(),
                    input,
                    artifact.sizeBytes()
                );
            }
            verifyUploadedObject(artifact, completed, artifact.sizeBytes(), null);
        } catch (IOException exception) {
            throw new BusinessException(
                "COS_ARTIFACT_READ_FAILED",
                "读取轻量化产物上传 COS 失败。",
                HttpStatus.SERVICE_UNAVAILABLE
            );
        }
    }

    private static void verifyUploadedObject(
        BimLwV2ViewerStore.ArtifactRecord artifact,
        CloudCacheGateway.CloudObject completed,
        long expectedUploadedBytes,
        String expectedContentEncoding
    ) {
        boolean encodingOk = expectedContentEncoding == null
            || expectedContentEncoding.equalsIgnoreCase(completed != null ? completed.contentEncoding() : null);
        if (completed == null
            || completed.sizeBytes() != expectedUploadedBytes
            || !encodingOk
            || !artifact.checksum().equalsIgnoreCase(Objects.toString(completed.sourceChecksum(), ""))) {
            throw new BusinessException(
                "COS_ARTIFACT_VERIFICATION_FAILED",
                "COS 上传产物校验不一致，请重试。",
                HttpStatus.SERVICE_UNAVAILABLE
            );
        }
    }

    private static boolean isMultipartAccessDenied(BusinessException exception) {
        if (!"CACHE_UPLOAD_FAILED".equals(exception.getCode())) {
            return false;
        }
        Throwable cause = exception.getCause();
        while (cause != null) {
            String msg = cause.getMessage();
            if (msg != null && (msg.contains("AccessDenied") || msg.contains("Access Denied") || msg.contains("403"))) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }

    public void deletePublishedArtifacts(String manifestJson) {
        if (manifestJson == null || manifestJson.isBlank()) {
            return;
        }
        List<CosManifestItem> items = parseManifest(manifestJson);
        if (items.isEmpty()) {
            return;
        }
        cloud.validateConnection();
        for (CosManifestItem item : items) {
            if (item.objectRef() != null && !item.objectRef().isBlank()) {
                cloud.delete(item.objectRef());
            }
        }
    }

    @Override
    public Optional<String> resolveCosObjectRef(
        long projectId,
        String artifactSetDigest,
        ViewerArtifactCode artifactCode
    ) {
        if (projectId <= 0L || artifactSetDigest == null || artifactCode == null) {
            return Optional.empty();
        }
        return publications.findActiveCosObjectRef(projectId, artifactSetDigest, artifactCode.name());
    }

    @Override
    public Optional<StorageService.StoredRangeResource> openRange(
        String providerObjectRef,
        String fallbackContentType,
        long expectedTotalLength,
        long offset,
        long length
    ) {
        try {
            if (fallbackContentType != null
                && fallbackContentType.toLowerCase(Locale.ROOT).startsWith("application/json")) {
                Optional<CloudCacheGateway.CloudObject> meta = cloud.find(providerObjectRef);
                if (meta.isPresent() && GZIP_ENCODING.equalsIgnoreCase(meta.get().contentEncoding())) {
                    return Optional.empty();
                }
            }
            InputStream stream = cloud.openRange(providerObjectRef, offset, length);
            if (stream == null) {
                return Optional.empty();
            }
            String contentType = fallbackContentType == null || fallbackContentType.isBlank()
                ? "application/octet-stream"
                : fallbackContentType;
            return Optional.of(new StorageService.StoredRangeResource(
                new InputStreamResource(stream),
                contentType,
                expectedTotalLength,
                offset,
                length
            ));
        } catch (RuntimeException ignored) {
            return Optional.empty();
        }
    }

    @Override
    public Optional<BimLwV2ViewerAccessService.ArtifactProbe> probe(
        String providerObjectRef,
        String fallbackContentType,
        long expectedTotalLength
    ) {
        try {
            Optional<CloudCacheGateway.CloudObject> found = cloud.find(providerObjectRef);
            if (found.isEmpty()
                || GZIP_ENCODING.equalsIgnoreCase(found.get().contentEncoding())
                || found.get().sizeBytes() != expectedTotalLength) {
                return Optional.empty();
            }
            String contentType = found.get().contentType() != null && !found.get().contentType().isBlank()
                ? found.get().contentType()
                : fallbackContentType;
            return Optional.of(new BimLwV2ViewerAccessService.ArtifactProbe(
                contentType,
                found.get().sizeBytes()
            ));
        } catch (RuntimeException ignored) {
            return Optional.empty();
        }
    }

    @Override
    public Optional<URI> signGet(String providerObjectRef, Duration timeToLive) {
        if (providerObjectRef == null || providerObjectRef.isBlank()
            || timeToLive == null || timeToLive.isZero() || timeToLive.isNegative()) {
            return Optional.empty();
        }
        Duration clampedTtl = timeToLive.compareTo(MAX_SIGNED_URL_TTL) > 0
            ? MAX_SIGNED_URL_TTL
            : timeToLive;
        try {
            URI uri = cloud.signGet(providerObjectRef, clampedTtl);
            if (uri == null || !"https".equalsIgnoreCase(uri.getScheme())
                || uri.getHost() == null || uri.getHost().isBlank()
                || uri.getUserInfo() != null || uri.getFragment() != null) {
                return Optional.empty();
            }
            return Optional.of(uri);
        } catch (RuntimeException ignored) {
            return Optional.empty();
        }
    }

    public List<CosManifestItem> parseManifest(String manifestJson) {
        if (manifestJson == null || manifestJson.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(manifestJson, new TypeReference<>() {});
        } catch (IOException exception) {
            return List.of();
        }
    }

    String objectPrefix(long projectId, String artifactSetDigest) {
        String configured;
        if (prefixOverride != null && !prefixOverride.isBlank()) {
            configured = prefixOverride;
        } else {
            configured = fileDeliveryProperties.getCos() == null
                ? "datahub-file-delivery"
                : fileDeliveryProperties.getCos().getPrefix();
        }
        String normalized = normalizePrefix(configured);
        return normalized + "/v1/temp-bim/" + projectId + "/" + artifactSetDigest.toLowerCase(Locale.ROOT);
    }

    private static String normalizePrefix(String configured) {
        String prefix = configured == null || configured.isBlank()
            ? "datahub-file-delivery"
            : configured.trim();
        while (prefix.endsWith("/")) {
            prefix = prefix.substring(0, prefix.length() - 1);
        }
        if (prefix.isBlank() || !SAFE_PREFIX.matcher(prefix).matches()
            || prefix.startsWith("/") || prefix.contains("//") || prefix.contains("..")) {
            throw new IllegalArgumentException("COS prefix is invalid");
        }
        return prefix;
    }

    private void abortQuietly(String objectRef, String uploadId) {
        try {
            cloud.abortMultipart(objectRef, uploadId);
        } catch (RuntimeException ignored) {
            // Preserve the primary failure.
        }
    }

    public record CosManifestItem(
        String artifactCode,
        String objectRef,
        String contentType,
        long sizeBytes,
        String checksum
    ) {
    }

    public record PublishResult(
        String cosObjectPrefix,
        List<CosManifestItem> items,
        String manifestJson
    ) {
    }
}
