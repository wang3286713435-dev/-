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
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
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

    public PublishResult publish(long projectId, long artifactSetId, String artifactSetDigest) {
        if (projectId <= 0L || artifactSetId <= 0L || artifactSetDigest == null
            || !DIGEST.matcher(artifactSetDigest).matches()) {
            throw new IllegalArgumentException("Invalid artifact set identity for COS publication");
        }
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
        List<CosManifestItem> uploadedItems = new ArrayList<>(artifacts.size());
        for (BimLwV2ViewerStore.ArtifactRecord artifact : artifacts) {
            String objectRef = cosPrefix + "/" + artifact.artifactCode().name();
            uploadSingleArtifact(artifact, objectRef);
            uploadedItems.add(new CosManifestItem(
                artifact.artifactCode().name(),
                objectRef,
                artifact.contentType(),
                artifact.sizeBytes(),
                artifact.checksum()
            ));
        }
        try {
            String manifestJson = objectMapper.writeValueAsString(uploadedItems);
            return new PublishResult(cosPrefix, List.copyOf(uploadedItems), manifestJson);
        } catch (IOException exception) {
            throw new IllegalStateException("Failed to serialize COS manifest", exception);
        }
    }

    private void uploadSingleArtifact(BimLwV2ViewerStore.ArtifactRecord artifact, String objectRef) {
        Optional<CloudCacheGateway.CloudObject> existing = cloud.find(objectRef);
        if (existing.isPresent()
            && existing.get().sizeBytes() == artifact.sizeBytes()
            && artifact.checksum().equalsIgnoreCase(Objects.toString(existing.get().sourceChecksum(), ""))) {
            return;
        }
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
            }
            CloudCacheGateway.CloudObject completed = cloud.completeMultipart(objectRef, uploadId, parts);
            verifyUploadedObject(artifact, completed);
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
            verifyUploadedObject(artifact, completed);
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
        CloudCacheGateway.CloudObject completed
    ) {
        if (completed == null
            || completed.sizeBytes() != artifact.sizeBytes()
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
            if (found.isEmpty() || found.get().sizeBytes() != expectedTotalLength) {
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
