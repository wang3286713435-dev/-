package com.zhuoyu.delivery.datasteward.directory;

import com.zhuoyu.delivery.datasteward.nas.application.ObjectFileLogicalDirectoryPathResolver;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.TreeSet;
import org.springframework.stereotype.Service;

@Service
public class LegacyDirectoryProjectionService {

    private final LegacyDirectoryProjectionRepository repository;
    private final ObjectFileLogicalDirectoryPathResolver pathResolver;

    public LegacyDirectoryProjectionService(
        LegacyDirectoryProjectionRepository repository,
        ObjectFileLogicalDirectoryPathResolver pathResolver
    ) {
        this.repository = repository;
        this.pathResolver = pathResolver;
    }

    PathPlan planPath(String logicalPath, List<String> mappingRoots) {
        String directoryPath = pathResolver.resolveParent(logicalPath, mappingRoots)
            .orElseThrow(() -> new IllegalArgumentException(
                "legacy logical path is outside the project mapping root or contains an invalid segment"));
        List<String> ancestors = new ArrayList<>();
        String current = "";
        if (!directoryPath.isEmpty()) {
            for (String segment : directoryPath.split("/", -1)) {
                if (segment.isBlank() || ".".equals(segment) || "..".equals(segment)) {
                    throw new IllegalArgumentException("legacy logical path contains an invalid segment");
                }
                current = current.isEmpty() ? segment : current + "/" + segment;
                ancestors.add(current);
            }
        }
        return new PathPlan(directoryPath, List.copyOf(ancestors));
    }

    public BatchResult projectClaimedBatch(
        LegacyDirectoryProjectionRepository.ProjectionLease lease,
        int batchSize,
        Long operatorId
    ) {
        List<String> mappingRoots = repository.listEnabledMappingRoots(lease.projectId());
        String mappingRootsDigest = mappingRootsDigest(mappingRoots);
        if (!repository.pinOrVerifyMappingRootsDigest(
            lease, mappingRootsDigest, operatorId)) {
            throw new IllegalStateException(
                "directory projection lease expired or mapping roots changed before the batch");
        }
        Long rootDirectoryId = repository.requireRootDirectoryId(lease.projectId());
        String namespaceKey = repository.requireWorkspaceNamespaceKey(lease.projectId());
        List<LegacyDirectoryProjectionRepository.LegacyFile> files =
            repository.loadEligibleBatch(
                lease.projectId(), lease.cursorFileId(), lease.scanUpperFileId(), batchSize);
        if (files.isEmpty()) {
            return new BatchResult("DRAINED", 0, lease.cursorFileId());
        }
        long cursor = lease.cursorFileId();
        for (LegacyDirectoryProjectionRepository.LegacyFile file : files) {
            String projectionPath = file.logicalPath() == null || file.logicalPath().isBlank()
                ? file.originalName() : file.logicalPath();
            PathPlan plan = planPath(projectionPath, mappingRoots);
            Long parentId = rootDirectoryId;
            for (String directoryPath : plan.directoryPaths()) {
                int separator = directoryPath.lastIndexOf('/');
                String parentPath = separator < 0 ? "" : directoryPath.substring(0, separator);
                String displayName = separator < 0
                    ? directoryPath : directoryPath.substring(separator + 1);
                parentId = repository.upsertLegacyDirectory(
                    lease, namespaceKey, parentId,
                    directoryPath, displayName, parentPath, operatorId);
            }
            if (!repository.bindFileIfUnchanged(
                lease, file.fileId(), file.logicalPath(), file.rowVersion(), parentId, operatorId)) {
                throw new IllegalStateException("legacy file changed while its directory projection was running");
            }
            cursor = file.fileId();
        }
        if (!repository.checkpointAndRelease(
            lease, cursor, mappingRootsDigest, operatorId)) {
            throw new IllegalStateException("directory projection lease expired before checkpoint");
        }
        return new BatchResult("CHECKPOINTED", files.size(), cursor);
    }

    public LegacyDirectoryProjectionRepository.PublishResult publishClaimedProjection(
        LegacyDirectoryProjectionRepository.ProjectionLease lease,
        Long operatorId
    ) {
        LegacyDirectoryProjectionRepository.WorkspaceSnapshot snapshot =
            repository.loadPublishWorkspaceSnapshot(lease);
        List<String> mappingRoots = repository.listEnabledMappingRoots(lease.projectId());
        String mappingRootsDigest = mappingRootsDigest(mappingRoots);
        LegacyDirectoryProjectionRepository.PublishGuardResult publishGuard =
            repository.guardPublishMappingRootsDigest(
                lease, mappingRootsDigest, operatorId);
        if (publishGuard != LegacyDirectoryProjectionRepository.PublishGuardResult.MATCH) {
            return new LegacyDirectoryProjectionRepository.PublishResult(
                publishGuard.name(), 0, 0, 0, 0);
        }
        int repairedDirectories = repository.repairMissingDirectoryDigests(
            lease, snapshot, operatorId);
        long cursor = 0;
        long eligible = 0;
        long bound = 0;
        long uncovered = 0;
        boolean bindingMismatch = false;
        while (true) {
            List<LegacyDirectoryProjectionRepository.CoverageFile> files =
                repository.loadCoverageValidationBatch(lease.projectId(), cursor, 1000);
            if (files.isEmpty()) {
                break;
            }
            for (LegacyDirectoryProjectionRepository.CoverageFile file : files) {
                eligible++;
                cursor = file.fileId();
                if (file.boundDirectoryId() == null) {
                    uncovered++;
                    continue;
                }
                bound++;
                String projectionPath = file.logicalPath() == null || file.logicalPath().isBlank()
                    ? file.originalName() : file.logicalPath();
                try {
                    PathPlan expected = planPath(projectionPath, mappingRoots);
                    if (!expected.parentRelativePath().equals(file.boundRelativePath())) {
                        bindingMismatch = true;
                    }
                } catch (IllegalArgumentException exception) {
                    bindingMismatch = true;
                }
            }
        }
        LegacyDirectoryProjectionRepository.Coverage coverage =
            new LegacyDirectoryProjectionRepository.Coverage(
                eligible, bound, uncovered);
        if (bindingMismatch || uncovered != 0) {
            return repository.markStaleForBindingMismatch(
                lease,
                mappingRootsDigest,
                coverage,
                operatorId
            );
        }
        return repository.repairDigestsAndPublishReady(
            lease, mappingRootsDigest, snapshot, coverage,
            repairedDirectories, operatorId);
    }

    static String mappingRootsDigest(List<String> mappingRoots) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            TreeSet<String> normalizedRoots = new TreeSet<>();
            if (mappingRoots != null) {
                mappingRoots.stream()
                    .map(LegacyDirectoryProjectionService::normalizeMappingRoot)
                    .filter(root -> !root.isBlank())
                    .forEach(normalizedRoots::add);
            }
            for (String root : normalizedRoots) {
                byte[] bytes = root.getBytes(StandardCharsets.UTF_8);
                digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static String normalizeMappingRoot(String value) {
        if (value == null) {
            return "";
        }
        String normalized = value.trim().replace('\\', '/');
        if (normalized.regionMatches(true, 0, "nas://", 0, "nas://".length())) {
            normalized = normalized.substring("nas://".length());
            if (!normalized.startsWith("/") && !hasWindowsDrive(normalized)) {
                normalized = "/" + normalized;
            }
        }
        while (normalized.contains("//")) {
            normalized = normalized.replace("//", "/");
        }
        while (normalized.endsWith("/") && normalized.length() > 1) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private static boolean hasWindowsDrive(String value) {
        return value.length() >= 2
            && Character.isLetter(value.charAt(0))
            && value.charAt(1) == ':';
    }

    record PathPlan(String parentRelativePath, List<String> directoryPaths) {
    }

    public record BatchResult(String status, int projectedCount, Long cursorFileId) {
    }
}
