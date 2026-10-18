package com.zhuoyu.delivery.shared.contract.bimlw.worker;

import java.time.Instant;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Provider-neutral contracts reported by an authenticated BIM worker node. */
public final class BimWorkerNodeContracts {

    private static final Pattern OPAQUE_NODE_ID = Pattern.compile(
        "bimnode_[0-9a-f]{64}"
    );
    private static final Pattern SHA_256 = Pattern.compile("[0-9a-f]{64}");

    private BimWorkerNodeContracts() {
    }

    public enum NodeCapability {
        IFC_OPEN_SOURCE,
        REVIT_BRIDGE
    }

    public enum ToolKind {
        WORKER_AGENT,
        REVIT,
        IFC_OPEN_SHELL,
        BIM_FRAGMENTS,
        WSL
    }

    public record ToolIdentity(
        ToolKind tool,
        String version,
        String buildDigest
    ) {
        public ToolIdentity {
            tool = Objects.requireNonNull(tool, "tool");
            version = requireText(version, "version", 96);
            if (buildDigest == null
                || !SHA_256.matcher(buildDigest).matches()) {
                throw new IllegalArgumentException(
                    "buildDigest must be a lowercase SHA-256 digest"
                );
            }
        }
    }

    public record ResourceCapacity(
        int cpuCores,
        int logicalProcessors,
        long totalMemoryBytes,
        long freeMemoryBytes,
        long totalWorkDiskBytes,
        long freeWorkDiskBytes,
        int maxRvtSlots,
        int maxIfcSlots,
        int maxDownloadSlots,
        int maxUploadSlots
    ) {
        public ResourceCapacity {
            if (cpuCores < 1 || logicalProcessors < cpuCores) {
                throw new IllegalArgumentException(
                    "logicalProcessors must be at least cpuCores and both "
                        + "must be positive"
                );
            }
            if (freeMemoryBytes < 0L
                || totalMemoryBytes <= 0L
                || freeMemoryBytes > totalMemoryBytes) {
                throw new IllegalArgumentException(
                    "freeMemoryBytes must be between zero and totalMemoryBytes"
                );
            }
            if (freeWorkDiskBytes < 0L
                || totalWorkDiskBytes <= 0L
                || freeWorkDiskBytes > totalWorkDiskBytes) {
                throw new IllegalArgumentException(
                    "freeWorkDiskBytes must be between zero and "
                        + "totalWorkDiskBytes"
                );
            }
            if (maxRvtSlots < 0
                || maxIfcSlots < 0
                || maxDownloadSlots < 1
                || maxUploadSlots < 1) {
                throw new IllegalArgumentException(
                    "conversion slots must be non-negative and transfer "
                        + "slots must be positive"
                );
            }
        }
    }

    public record CapabilityReport(
        String nodeId,
        String agentVersion,
        String agentBuildDigest,
        String operatingSystem,
        String operatingSystemBuild,
        Set<NodeCapability> capabilities,
        List<ToolIdentity> tools,
        ResourceCapacity resources,
        Instant observedAt
    ) {
        public CapabilityReport {
            if (nodeId == null || !OPAQUE_NODE_ID.matcher(nodeId).matches()) {
                throw new IllegalArgumentException(
                    "nodeId must be an opaque bimnode_ handle"
                );
            }
            agentVersion = requireText(agentVersion, "agentVersion", 96);
            if (agentBuildDigest == null
                || !SHA_256.matcher(agentBuildDigest).matches()) {
                throw new IllegalArgumentException(
                    "agentBuildDigest must be a lowercase SHA-256 digest"
                );
            }
            operatingSystem = requireText(
                operatingSystem,
                "operatingSystem",
                128
            );
            operatingSystemBuild = requireText(
                operatingSystemBuild,
                "operatingSystemBuild",
                128
            );
            Set<NodeCapability> suppliedCapabilities =
                Objects.requireNonNull(capabilities, "capabilities");
            EnumSet<NodeCapability> canonicalCapabilities =
                suppliedCapabilities.isEmpty()
                    ? EnumSet.noneOf(NodeCapability.class)
                    : EnumSet.copyOf(suppliedCapabilities);
            capabilities = Collections.unmodifiableSet(
                canonicalCapabilities
            );
            tools = Objects.requireNonNull(tools, "tools").stream()
                .map(tool -> Objects.requireNonNull(tool, "tools entry"))
                .sorted(Comparator.comparing(ToolIdentity::tool))
                .toList();
            HashSet<ToolKind> toolKinds = new HashSet<>();
            for (ToolIdentity tool : tools) {
                if (!toolKinds.add(tool.tool())) {
                    throw new IllegalArgumentException(
                        "tools cannot repeat a tool kind"
                    );
                }
            }
            resources = Objects.requireNonNull(resources, "resources");
            if (capabilities.contains(NodeCapability.IFC_OPEN_SOURCE)
                && resources.maxIfcSlots() < 1) {
                throw new IllegalArgumentException(
                    "IFC_OPEN_SOURCE requires at least one maxIfcSlots slot"
                );
            }
            if (capabilities.contains(NodeCapability.REVIT_BRIDGE)
                && resources.maxRvtSlots() < 1) {
                throw new IllegalArgumentException(
                    "REVIT_BRIDGE requires at least one maxRvtSlots slot"
                );
            }
            observedAt = Objects.requireNonNull(observedAt, "observedAt");
        }
    }

    private static String requireText(
        String value,
        String field,
        int maxLength
    ) {
        if (value == null) {
            throw new IllegalArgumentException(field + " is required");
        }
        String normalized = value.trim();
        if (normalized.isEmpty() || normalized.length() > maxLength) {
            throw new IllegalArgumentException(
                field + " must contain between one and " + maxLength
                    + " characters"
            );
        }
        if (normalized.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(
                field + " must not contain control characters"
            );
        }
        return normalized;
    }
}
