package com.zhuoyu.delivery.collaboration.assetaccess.domain;

import com.zhuoyu.delivery.collaboration.session.domain.TokenDigest;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;

public record AssetAccessSession(
    Long id,
    Long workspaceSessionId,
    Long userId,
    Long projectId,
    Long memberId,
    Long memberAuthVersion,
    Action action,
    SelectionMode selectionMode,
    Long currentRevisionEpoch,
    Long lifecycleEpoch,
    Target target,
    Instant expiresAt
) {

    public AssetAccessSession {
        requirePositive(id, "id");
        validatePrincipal(workspaceSessionId, userId, projectId, memberId, memberAuthVersion);
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(target, "target");
        validateSelection(selectionMode, currentRevisionEpoch, lifecycleEpoch, target);
        Objects.requireNonNull(expiresAt, "expiresAt");
        if (!Objects.equals(projectId, target.projectId())) {
            throw new IllegalArgumentException("target project must match session project");
        }
    }

    public enum Action {
        PREVIEW,
        DOWNLOAD
    }

    public enum SelectionMode {
        CURRENT,
        FIXED_REVISION,
        LEGACY_EXACT
    }

    public sealed interface Target permits RevisionTarget, LegacyTarget {
        Long projectId();

        Long fileId();

        String checksum();
    }

    public record RevisionTarget(
        Long projectId,
        Long fileId,
        Long revisionId,
        String checksum
    ) implements Target {
        public RevisionTarget {
            requirePositive(projectId, "projectId");
            requirePositive(fileId, "fileId");
            requirePositive(revisionId, "revisionId");
            checksum = normalizeChecksum(checksum);
        }
    }

    public record LegacyTarget(
        Long projectId,
        Long fileId,
        Long objectVersionId,
        String checksum
    ) implements Target {
        public LegacyTarget {
            requirePositive(projectId, "projectId");
            requirePositive(fileId, "fileId");
            requirePositive(objectVersionId, "objectVersionId");
            checksum = normalizeChecksum(checksum);
        }
    }

    public record New(
        TokenDigest handleDigest,
        Long workspaceSessionId,
        Long userId,
        Long projectId,
        Long memberId,
        Long memberAuthVersion,
        Action action,
        SelectionMode selectionMode,
        Long currentRevisionEpoch,
        Long lifecycleEpoch,
        Target target,
        Instant expiresAt
    ) {
        public New {
            Objects.requireNonNull(handleDigest, "handleDigest");
            validatePrincipal(workspaceSessionId, userId, projectId, memberId, memberAuthVersion);
            Objects.requireNonNull(action, "action");
            Objects.requireNonNull(target, "target");
            validateSelection(selectionMode, currentRevisionEpoch, lifecycleEpoch, target);
            Objects.requireNonNull(expiresAt, "expiresAt");
            if (!Objects.equals(projectId, target.projectId())) {
                throw new IllegalArgumentException("target project must match session project");
            }
        }

    }

    private static void validateSelection(
        SelectionMode selectionMode,
        Long currentRevisionEpoch,
        Long lifecycleEpoch,
        Target target
    ) {
        Objects.requireNonNull(selectionMode, "selectionMode");
        requireNonNegative(lifecycleEpoch, "lifecycleEpoch");
        if (selectionMode == SelectionMode.CURRENT) {
            requireNonNegative(currentRevisionEpoch, "currentRevisionEpoch");
            if (!(target instanceof RevisionTarget)) {
                throw new IllegalArgumentException("current selection requires a revision target");
            }
        } else if (currentRevisionEpoch != null) {
            throw new IllegalArgumentException("fixed selection must not freeze currentRevisionEpoch");
        }
        if (selectionMode == SelectionMode.FIXED_REVISION
            && !(target instanceof RevisionTarget)) {
            throw new IllegalArgumentException("fixed revision selection requires a revision target");
        }
        if (selectionMode == SelectionMode.LEGACY_EXACT
            && !(target instanceof LegacyTarget)) {
            throw new IllegalArgumentException("legacy exact selection requires a legacy target");
        }
    }

    private static void validatePrincipal(
        Long workspaceSessionId,
        Long userId,
        Long projectId,
        Long memberId,
        Long memberAuthVersion
    ) {
        requirePositive(workspaceSessionId, "workspaceSessionId");
        requirePositive(userId, "userId");
        requirePositive(projectId, "projectId");
        requirePositive(memberId, "memberId");
        if (memberAuthVersion == null || memberAuthVersion <= 0) {
            throw new IllegalArgumentException("memberAuthVersion must be positive");
        }
    }

    private static void requirePositive(Long value, String field) {
        if (value == null || value <= 0) {
            throw new IllegalArgumentException(field + " must be positive");
        }
    }

    private static void requireNonNegative(Long value, String field) {
        if (value == null || value < 0) {
            throw new IllegalArgumentException(field + " must be non-negative");
        }
    }

    private static String normalizeChecksum(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("checksum must not be blank");
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        normalized = normalized.startsWith("sha256:")
            ? normalized.substring("sha256:".length())
            : normalized;
        if (normalized.isBlank()) {
            throw new IllegalArgumentException("checksum must not be blank");
        }
        return normalized;
    }
}
