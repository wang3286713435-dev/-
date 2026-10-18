package com.zhuoyu.delivery.shared.contract.bimlw;

import jakarta.validation.constraints.Future;
import jakarta.validation.constraints.NotBlank;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Fixed-version lightweight Viewer contracts shared by all employee surfaces and public Viewer. */
public final class BimLwPreviewDtos {

    private static final Pattern HANDLE = Pattern.compile("[a-z]+_[0-9a-f]{64}");
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43,128}");

    private BimLwPreviewDtos() {
    }

    public enum ReadinessLevel {
        NOT_READY,
        GEOMETRY_READY,
        INTERACTIVE_READY
    }

    public enum ViewerCapability {
        ROTATE,
        PAN,
        ZOOM,
        PICK,
        COMPONENT_TREE,
        COMPONENT_SEARCH,
        COMPONENT_PROPERTIES
    }

    public record ModelTimeline(
        String modelId,
        String modelName,
        String sourceFormat,
        List<ModelVersion> versions
    ) {
        public ModelTimeline {
            modelId = handle(modelId, "bmm_");
            modelName = text(modelName, "modelName");
            sourceFormat = text(sourceFormat, "sourceFormat");
            versions = List.copyOf(Objects.requireNonNull(versions, "versions"));
        }
    }

    public record ModelVersion(
        String revisionId,
        String versionLabel,
        boolean currentModelVersion,
        boolean currentReadyVersion,
        ReadinessLevel readiness,
        Instant readyAt,
        PreviewShare share
    ) {
        public ModelVersion {
            revisionId = handle(revisionId, "bmr_");
            versionLabel = text(versionLabel, "versionLabel");
            readiness = Objects.requireNonNull(readiness, "readiness");
            if (readiness == ReadinessLevel.NOT_READY && readyAt != null) {
                throw new IllegalArgumentException("NOT_READY version cannot have readyAt");
            }
            if (readiness != ReadinessLevel.NOT_READY && readyAt == null) {
                throw new IllegalArgumentException("ready version requires readyAt");
            }
        }
    }

    public record CreatePreviewShareRequest(@Future Instant expiresAt) {
        public CreatePreviewShareRequest {
            Objects.requireNonNull(expiresAt, "expiresAt");
        }
    }

    public record ExtendPreviewShareRequest(@Future Instant expiresAt) {
        public ExtendPreviewShareRequest {
            Objects.requireNonNull(expiresAt, "expiresAt");
        }
    }

    public record PreviewShare(
        String shareId,
        String publicUrl,
        String versionLabel,
        Instant expiresAt,
        Instant createdAt,
        boolean createdByMe
    ) {
        public PreviewShare {
            shareId = handle(shareId, "bmshare_");
            versionLabel = text(versionLabel, "versionLabel");
            Objects.requireNonNull(expiresAt, "expiresAt");
            Objects.requireNonNull(createdAt, "createdAt");
            URI uri = URI.create(text(publicUrl, "publicUrl"));
            if (!"https".equalsIgnoreCase(uri.getScheme())
                || uri.getFragment() == null
                || uri.getFragment().isBlank()
                || uri.getQuery() != null) {
                throw new IllegalArgumentException(
                    "publicUrl must be HTTPS with a fragment token and no query"
                );
            }
        }
    }

    public record PublicExchangeRequest(@NotBlank String shareToken) {
        public PublicExchangeRequest {
            if (shareToken == null || !TOKEN.matcher(shareToken.trim()).matches()) {
                throw new IllegalArgumentException("shareToken is invalid");
            }
            shareToken = shareToken.trim();
        }
    }

    public record PublicViewerContext(
        String modelName,
        String versionLabel,
        Instant expiresAt,
        ReadinessLevel readiness,
        Set<ViewerCapability> capabilities
    ) {
        public PublicViewerContext {
            modelName = text(modelName, "modelName");
            versionLabel = text(versionLabel, "versionLabel");
            Objects.requireNonNull(expiresAt, "expiresAt");
            readiness = Objects.requireNonNull(readiness, "readiness");
            capabilities = Set.copyOf(Objects.requireNonNull(capabilities, "capabilities"));
        }
    }

    public record Vector3(double x, double y, double z) {
        public Vector3 {
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
                throw new IllegalArgumentException("vector coordinates must be finite");
            }
        }
    }

    public record ComponentBounds(Vector3 minimum, Vector3 maximum) {
        public ComponentBounds {
            Objects.requireNonNull(minimum, "minimum");
            Objects.requireNonNull(maximum, "maximum");
            if (minimum.x() > maximum.x() || minimum.y() > maximum.y()
                || minimum.z() > maximum.z()) {
                throw new IllegalArgumentException("component bounds are inverted");
            }
        }
    }

    public record PreviewComponentSummary(
        String componentRef,
        String parentComponentRef,
        String name,
        String category,
        String discipline,
        String floor,
        String externalId,
        ComponentBounds bounds,
        boolean hasChildren
    ) {
        public PreviewComponentSummary {
            componentRef = handle(componentRef, "bimcmp_");
            parentComponentRef = optionalHandle(parentComponentRef, "bimcmp_");
            name = text(name, "name");
            category = optionalText(category);
            discipline = optionalText(discipline);
            floor = optionalText(floor);
            externalId = optionalText(externalId);
        }
    }

    public record PreviewComponentPage(
        List<PreviewComponentSummary> items,
        String nextCursor,
        boolean hasMore,
        long total
    ) {
        public PreviewComponentPage {
            items = List.copyOf(Objects.requireNonNull(items, "items"));
            nextCursor = optionalText(nextCursor);
            if (hasMore != (nextCursor != null) || total < 0) {
                throw new IllegalArgumentException("component page metadata is invalid");
            }
        }
    }

    public record PropertyItem(String name, String value) {
        public PropertyItem {
            name = text(name, "name");
            value = text(value, "value");
        }
    }

    public record PropertyGroup(String name, List<PropertyItem> items) {
        public PropertyGroup {
            name = text(name, "name");
            items = List.copyOf(Objects.requireNonNull(items, "items"));
        }
    }

    public record PreviewComponentProperties(
        String componentRef,
        String name,
        List<PropertyGroup> groups
    ) {
        public PreviewComponentProperties {
            componentRef = handle(componentRef, "bimcmp_");
            name = text(name, "name");
            groups = List.copyOf(Objects.requireNonNull(groups, "groups"));
        }
    }

    public record PublicViewerResource(
        String resourceHandle,
        BimLwDtos.ViewerArtifactCode artifactCode,
        String contentType,
        long sizeBytes
    ) {
        public PublicViewerResource {
            resourceHandle = handle(resourceHandle, "bimres_");
            artifactCode = Objects.requireNonNull(artifactCode, "artifactCode");
            contentType = text(contentType, "contentType");
            if (sizeBytes <= 0) {
                throw new IllegalArgumentException("sizeBytes must be positive");
            }
        }
    }

    public record PublicViewerResourceCatalog(List<PublicViewerResource> resources) {
        public PublicViewerResourceCatalog {
            resources = List.copyOf(Objects.requireNonNull(resources, "resources"));
        }
    }

    private static String handle(String value, String prefix) {
        String normalized = text(value, prefix + " handle");
        if (!normalized.startsWith(prefix) || !HANDLE.matcher(normalized).matches()) {
            throw new IllegalArgumentException(prefix + " handle is invalid");
        }
        return normalized;
    }

    private static String optionalHandle(String value, String prefix) {
        return value == null ? null : handle(value, prefix);
    }

    private static String text(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value.trim();
    }

    private static String optionalText(String value) {
        return value == null ? null : text(value, "value");
    }
}
