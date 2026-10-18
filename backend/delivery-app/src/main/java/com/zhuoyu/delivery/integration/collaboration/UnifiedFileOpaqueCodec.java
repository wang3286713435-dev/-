package com.zhuoyu.delivery.integration.collaboration;

import com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class UnifiedFileOpaqueCodec {

    private static final String LEGACY_DIRECTORY_PREFIX = "ldh_";
    private static final String CANONICAL_DIRECTORY_PREFIX = "cdh_";
    private static final String LEGACY_FILE_PREFIX = "lfh_";
    private static final String CANONICAL_FILE_PREFIX = "cfh_";
    private static final String LEGACY_REVISION_PREFIX = "lrh_";
    private static final String CANONICAL_REVISION_PREFIX = "crh_";
    private static final String TRASH_PREFIX = "trh_";
    private static final String CURSOR_PREFIX = "ufc_";

    public String directoryHandle(
        String namespace,
        Long directoryId,
        FileDirectoryIdentityMode mode
    ) {
        requireNamespace(namespace);
        if (directoryId == null || directoryId <= 0) {
            throw invalid();
        }
        return directoryPrefix(mode) + sha256(namespace + ":D:" + directoryId);
    }

    public String directoryDigest(String handle, FileDirectoryIdentityMode mode) {
        return typedDigest(handle, directoryPrefix(mode));
    }

    public String directoryHandleFromDigest(
        String digest,
        FileDirectoryIdentityMode mode
    ) {
        return directoryPrefix(mode) + requireDigest(digest);
    }

    public String legacyPathDirectoryHandle(String namespace, String relativePath) {
        requireNamespace(namespace);
        String normalizedPath = requireText(relativePath).replace('\\', '/');
        if (normalizedPath.startsWith("/")
            || normalizedPath.endsWith("/")
            || normalizedPath.contains("//")
            || java.util.Arrays.asList(normalizedPath.split("/", -1)).contains("..")) {
            throw invalid();
        }
        return LEGACY_DIRECTORY_PREFIX + sha256(namespace + ":P:" + normalizedPath);
    }

    public String fileHandle(String assetUuid, FileDirectoryIdentityMode mode) {
        String normalized = requireUuid(assetUuid);
        return filePrefix(mode) + normalized;
    }

    public String assetUuid(String handle, FileDirectoryIdentityMode mode) {
        String prefix = filePrefix(mode);
        if (handle == null || !handle.startsWith(prefix)) {
            throw invalid();
        }
        return requireUuid(handle.substring(prefix.length()));
    }

    public String revisionHandle(
        String namespace,
        Long revisionId,
        FileDirectoryIdentityMode mode
    ) {
        requireNamespace(namespace);
        if (revisionId == null || revisionId <= 0) {
            throw invalid();
        }
        return revisionPrefix(mode) + sha256(namespace + ":R:" + revisionId);
    }

    public String revisionDigest(String handle, FileDirectoryIdentityMode mode) {
        return typedDigest(handle, revisionPrefix(mode));
    }

    public String modelHandle(
        Long projectId,
        Long modelId,
        Long fileId,
        Long revisionId
    ) {
        requirePositive(projectId, modelId, fileId, revisionId);
        return scopedHandle("bmm_", "model", modelId);
    }

    public String modelRevisionHandle(
        Long projectId,
        Long modelId,
        Long revisionId
    ) {
        requirePositive(projectId, modelId, revisionId);
        return scopedHandle("bmr_", "revision", revisionId);
    }

    public String modelJobHandle(
        Long projectId,
        Long jobId,
        Long fileId,
        Long revisionId
    ) {
        return scopedHandle(
            "bmj_", "J", projectId, jobId, fileId, revisionId
        );
    }

    public String trashHandle(String namespace, Long quarantineId) {
        requireNamespace(namespace);
        if (quarantineId == null || quarantineId <= 0) {
            throw invalid();
        }
        return TRASH_PREFIX + sha256(namespace + ":T:" + quarantineId);
    }

    public String trashDigest(String handle) {
        return typedDigest(handle, TRASH_PREFIX);
    }

    public String cursor(String namespace, String context, int offset) {
        requireNamespace(namespace);
        String normalizedContext = requireText(context);
        if (offset < 0) {
            throw invalid();
        }
        String value = Integer.toString(offset);
        String signature = sha256(namespace + ":C:" + normalizedContext + ":" + value);
        String payload = value + "." + signature;
        return CURSOR_PREFIX + Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(payload.getBytes(StandardCharsets.UTF_8));
    }

    public int cursorOffset(String namespace, String context, String cursor) {
        requireNamespace(namespace);
        String normalizedContext = requireText(context);
        if (cursor == null || !cursor.startsWith(CURSOR_PREFIX)) {
            throw invalid();
        }
        try {
            String encoded = cursor.substring(CURSOR_PREFIX.length());
            String payload = new String(
                Base64.getUrlDecoder().decode(encoded),
                StandardCharsets.UTF_8
            );
            int separator = payload.indexOf('.');
            if (separator <= 0 || separator != payload.lastIndexOf('.')) {
                throw invalid();
            }
            String value = payload.substring(0, separator);
            String signature = payload.substring(separator + 1);
            int offset = Integer.parseInt(value);
            if (offset < 0) {
                throw invalid();
            }
            String expected = sha256(namespace + ":C:" + normalizedContext + ":" + value);
            if (!MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.US_ASCII),
                signature.getBytes(StandardCharsets.US_ASCII)
            )) {
                throw invalid();
            }
            return offset;
        } catch (IllegalArgumentException exception) {
            throw invalid();
        }
    }

    public String keysetCursor(String namespace, String context, String state) {
        requireNamespace(namespace);
        String normalizedContext = requireText(context);
        String normalizedState = requireText(state);
        if (normalizedState.length() > 2048
            || !normalizedState.matches("[A-Za-z0-9_|-]+")) {
            throw invalid();
        }
        String signature = sha256(
            namespace + ":K:" + normalizedContext + ":" + normalizedState
        );
        String payload = normalizedState + "." + signature;
        return CURSOR_PREFIX + Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(payload.getBytes(StandardCharsets.UTF_8));
    }

    public String keysetState(String namespace, String context, String cursor) {
        requireNamespace(namespace);
        String normalizedContext = requireText(context);
        if (cursor == null || !cursor.startsWith(CURSOR_PREFIX)) {
            throw invalid();
        }
        try {
            String payload = new String(
                Base64.getUrlDecoder().decode(cursor.substring(CURSOR_PREFIX.length())),
                StandardCharsets.UTF_8
            );
            int separator = payload.lastIndexOf('.');
            if (separator <= 0 || separator == payload.length() - 1) {
                throw invalid();
            }
            String state = payload.substring(0, separator);
            String signature = payload.substring(separator + 1);
            if (state.length() > 2048 || !state.matches("[A-Za-z0-9_|-]+")) {
                throw invalid();
            }
            String expected = sha256(
                namespace + ":K:" + normalizedContext + ":" + state
            );
            if (!MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.US_ASCII),
                signature.getBytes(StandardCharsets.US_ASCII)
            )) {
                throw invalid();
            }
            return state;
        } catch (IllegalArgumentException exception) {
            throw invalid();
        }
    }

    private static String typedDigest(String handle, String prefix) {
        if (handle == null || !handle.startsWith(prefix)) {
            throw invalid();
        }
        return requireDigest(handle.substring(prefix.length()));
    }

    private static String requireDigest(String value) {
        if (value == null) {
            throw invalid();
        }
        String digest = value.toLowerCase(Locale.ROOT);
        if (!digest.matches("[0-9a-f]{64}")) {
            throw invalid();
        }
        return digest;
    }

    private static String directoryPrefix(FileDirectoryIdentityMode mode) {
        return mode == FileDirectoryIdentityMode.CANONICAL
            ? CANONICAL_DIRECTORY_PREFIX
            : LEGACY_DIRECTORY_PREFIX;
    }

    private static String filePrefix(FileDirectoryIdentityMode mode) {
        return mode == FileDirectoryIdentityMode.CANONICAL
            ? CANONICAL_FILE_PREFIX
            : LEGACY_FILE_PREFIX;
    }

    private static String revisionPrefix(FileDirectoryIdentityMode mode) {
        return mode == FileDirectoryIdentityMode.CANONICAL
            ? CANONICAL_REVISION_PREFIX
            : LEGACY_REVISION_PREFIX;
    }

    private static String requireNamespace(String namespace) {
        String value = requireText(namespace);
        if (!value.matches("[0-9a-fA-F]{32}")) {
            throw invalid();
        }
        return value;
    }

    private static String requireUuid(String assetUuid) {
        try {
            return UUID.fromString(requireText(assetUuid)).toString();
        } catch (IllegalArgumentException exception) {
            throw invalid();
        }
    }

    private static String scopedHandle(
        String prefix,
        String kind,
        Long... values
    ) {
        StringBuilder canonical = new StringBuilder(kind);
        for (Long value : values) {
            if (value == null || value <= 0L) {
                throw invalid();
            }
            canonical.append(':').append(value);
        }
        return prefix + sha256(canonical.toString());
    }

    private static void requirePositive(Long... values) {
        for (Long value : values) {
            if (value == null || value <= 0L) {
                throw invalid();
            }
        }
    }

    private static String requireText(String value) {
        String normalized = Objects.requireNonNull(value, "value").trim();
        if (normalized.isEmpty()) {
            throw invalid();
        }
        return normalized;
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("invalid opaque file identity");
    }
}
