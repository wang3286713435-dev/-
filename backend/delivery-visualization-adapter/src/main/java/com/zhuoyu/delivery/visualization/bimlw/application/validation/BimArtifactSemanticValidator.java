package com.zhuoyu.delivery.visualization.bimlw.application.validation;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.exc.StreamConstraintsException;
import com.fasterxml.jackson.core.util.JsonParserDelegate;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactDigestV2;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactDigestV3;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactPayloadSlot;
import com.zhuoyu.delivery.visualization.bimlw.application.projection.ComponentProjectionSeed;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.awt.image.BufferedImage;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

/**
 * Deep, publication-neutral verification for one bound BIM artifact set.
 *
 * <p>This validator reads only immutable opaque artifact references. It does
 * not publish, write a database, or know MinIO/NAS coordinates.</p>
 */
public final class BimArtifactSemanticValidator {

    static final long MAX_FRAGMENTS_BYTES = 768L * 1024 * 1024;
    static final long MAX_JSON_BYTES = 256L * 1024 * 1024;
    static final long MAX_IMAGE_BYTES = 32L * 1024 * 1024;
    static final long MAX_COMPONENT_INDEX_JSON_TOKENS = 1_000_000L;
    public static final long MAX_PROPERTIES_JSON_TOKENS = 32_000_000L;
    static final long MAX_RELATIONS_JSON_TOKENS = 8_500_000L;
    static final long MAX_MODEL_METADATA_JSON_TOKENS = 50_000L;
    static final long MAX_QUALITY_REPORT_JSON_TOKENS = 500_000L;
    static final long MAX_TOTAL_JSON_TOKENS = 34_000_000L;
    static final long MAX_COMPONENT_INDEX_JSON_TEXT_CHARACTERS =
        8L * 1024 * 1024;
    static final long MAX_PROPERTIES_JSON_TEXT_CHARACTERS = 192L * 1024 * 1024;
    static final long MAX_RELATIONS_JSON_TEXT_CHARACTERS = 32L * 1024 * 1024;
    static final long MAX_MODEL_METADATA_JSON_TEXT_CHARACTERS = 1L * 1024 * 1024;
    static final long MAX_QUALITY_REPORT_JSON_TEXT_CHARACTERS = 8L * 1024 * 1024;
    static final long MAX_TOTAL_JSON_TEXT_CHARACTERS = 256L * 1024 * 1024;
    static final int MAX_COMPONENTS = 100_000;
    static final int MAX_PROPERTY_RECORDS = 100_000;
    static final int MAX_SPATIAL_NODES = 200_000;
    static final int MAX_RELATIONS = 500_000;
    static final long MAX_RELATION_TARGETS = 1_000_000L;

    private static final JsonFactory STRICT_JSON_FACTORY = strictJsonFactory();
    private static final JsonResourceLimits DEFAULT_JSON_LIMITS =
        new JsonResourceLimits(
            Long.MAX_VALUE,
            MAX_TOTAL_JSON_TOKENS,
            Long.MAX_VALUE,
            MAX_TOTAL_JSON_TEXT_CHARACTERS,
            MAX_COMPONENTS,
            MAX_PROPERTY_RECORDS,
            MAX_SPATIAL_NODES,
            MAX_RELATIONS,
            MAX_RELATION_TARGETS
        );
    private static final Set<String> FORBIDDEN_JSON_FIELDS = Set.of(
        "bucket",
        "bucketname",
        "objectkey",
        "versionid",
        "objectversionid",
        "storageobjectid",
        "storageobjectversionid",
        "naspath",
        "filesystempath",
        "filepath",
        "localpath",
        "accesskey",
        "apikey",
        "awsaccesskeyid",
        "clientsecret",
        "secretkey",
        "secretaccesskey",
        "sessiontoken",
        "securitytoken",
        "password",
        "credential",
        "credentials",
        "authorization",
        "token",
        "xamzcredential",
        "xamzsecuritytoken",
        "xamzsignature"
    );
    private static final Set<String> FORBIDDEN_URL_QUERY_FIELDS = Set.of(
        "awsaccesskeyid",
        "credential",
        "signature",
        "sessiontoken",
        "securitytoken",
        "token",
        "xamzcredential",
        "xamzsecuritytoken",
        "xamzsignature"
    );
    private static final byte[] PNG_SIGNATURE = new byte[] {
        (byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a
    };
    private static final Pattern WINDOWS_ABSOLUTE_PATH = Pattern.compile(
        "^[A-Za-z]:[\\\\/].*"
    );
    private static final Pattern EMBEDDED_WINDOWS_ABSOLUTE_PATH = Pattern.compile(
        "(?:^|[\\s\\\"'(<\\[=:])[A-Za-z]:[\\\\/][^\\s\\\"'<>]+"
    );
    private static final Pattern EMBEDDED_UNC_PATH = Pattern.compile(
        "(?:^|[\\s\\\"'(<\\[=:])\\\\\\\\[^\\\\\\s\\\"'<>]+\\\\[^\\s\\\"'<>]+"
    );
    private static final Pattern EMBEDDED_UNIX_ABSOLUTE_PATH = Pattern.compile(
        "(?:^|[\\s\\\"'(<\\[=:])/[A-Za-z0-9._-]+(?:/[A-Za-z0-9._-]+)+"
    );
    private static final Pattern HTTP_URL = Pattern.compile(
        "(?i)https?://[^\\s\\p{Cntrl}\\\"'<>]+"
    );
    private static final Pattern SENSITIVE_STORAGE_URL_PATH = Pattern.compile(
        "(?:^|/)(?:storage|minio|s3|objects?|buckets?)(?:/|$)"
    );

    private final ManifestDigestVerifier digestVerifier;
    private final JsonResourceLimits jsonLimits;

    public BimArtifactSemanticValidator() {
        this(manifest -> {
            BimArtifactDigestV3.verify(manifest);
            return true;
        }, DEFAULT_JSON_LIMITS);
    }

    BimArtifactSemanticValidator(ManifestDigestVerifier digestVerifier) {
        this(digestVerifier, DEFAULT_JSON_LIMITS);
    }

    BimArtifactSemanticValidator(
        ManifestDigestVerifier digestVerifier,
        JsonResourceLimits jsonLimits
    ) {
        this.digestVerifier = Objects.requireNonNull(
            digestVerifier,
            "digestVerifier"
        );
        this.jsonLimits = Objects.requireNonNull(jsonLimits, "jsonLimits");
    }

    public ValidationResult validate(
        BimArtifactManifestV2 manifest,
        ExpectedTarget expectedTarget,
        PayloadReader payloadReader,
        FragmentsProbe fragmentsProbe
    ) {
        Objects.requireNonNull(manifest, "manifest");
        Objects.requireNonNull(expectedTarget, "expectedTarget");
        Objects.requireNonNull(payloadReader, "payloadReader");
        Objects.requireNonNull(fragmentsProbe, "fragmentsProbe");
        verifyExpectedTarget(manifest, expectedTarget);
        verifyAggregateDigests(manifest);

        EnumMap<BimArtifactPayloadSlot, PayloadEvidence> evidence =
            new EnumMap<>(BimArtifactPayloadSlot.class);
        EnumMap<BimArtifactPayloadSlot, ImageEvidence> images =
            new EnumMap<>(BimArtifactPayloadSlot.class);
        FragmentsSnapshotLease fragmentsLease = null;
        RuntimeException primaryFailure = null;
        try {
            BimArtifactManifestV2.Payload fragmentsPayload = payloadFor(
                manifest,
                BimArtifactPayloadSlot.FRAGMENTS_MODEL
            );
            fragmentsLease = verifyFragmentsSnapshot(
                fragmentsPayload,
                payloadReader
            );
            evidence.put(fragmentsPayload.slot(), fragmentsLease.evidence());

            verifyImagePayload(
                manifest,
                BimArtifactPayloadSlot.THUMBNAIL_IMAGE,
                512,
                512,
                payloadReader,
                evidence,
                images
            );
            verifyImagePayload(
                manifest,
                BimArtifactPayloadSlot.PREVIEW_IMAGE,
                1600,
                900,
                payloadReader,
                evidence,
                images
            );

            JsonPackageBudget packageBudget = new JsonPackageBudget(
                jsonLimits.maximumTotalTokens(),
                jsonLimits.maximumTotalTextCharacters()
            );
            VerifiedJson<ComponentIndex> componentJson =
                verifyJsonPayload(
                    payloadFor(manifest, BimArtifactPayloadSlot.COMPONENT_INDEX),
                    payloadReader,
                    packageBudget,
                    parser -> parseComponentIndex(parser, jsonLimits)
                );
            evidence.put(
                BimArtifactPayloadSlot.COMPONENT_INDEX,
                componentJson.evidence()
            );
            ComponentIndex componentIndex = componentJson.value();

            VerifiedJson<Map<Long, PropertyProjection>> propertiesJson =
                verifyJsonPayload(
                    payloadFor(manifest, BimArtifactPayloadSlot.PROPERTIES),
                    payloadReader,
                    packageBudget,
                    parser -> parseProperties(parser, componentIndex, jsonLimits)
                );
            evidence.put(
                BimArtifactPayloadSlot.PROPERTIES,
                propertiesJson.evidence()
            );
            Map<Long, PropertyProjection> properties = propertiesJson.value();

            VerifiedJson<RelationValidation> relationsJson = verifyJsonPayload(
                payloadFor(manifest, BimArtifactPayloadSlot.RELATIONS),
                payloadReader,
                packageBudget,
                parser -> parseRelations(parser, componentIndex, jsonLimits)
            );
            evidence.put(
                BimArtifactPayloadSlot.RELATIONS,
                relationsJson.evidence()
            );
            RelationValidation relations = relationsJson.value();

            VerifiedJson<ModelSummary> modelJson = verifyJsonPayload(
                payloadFor(manifest, BimArtifactPayloadSlot.MODEL_METADATA),
                payloadReader,
                packageBudget,
                parser -> parseModelMetadata(parser, componentIndex.size())
            );
            evidence.put(
                BimArtifactPayloadSlot.MODEL_METADATA,
                modelJson.evidence()
            );
            ModelSummary model = modelJson.value();

            VerifiedJson<Void> qualityJson = verifyJsonPayload(
                payloadFor(manifest, BimArtifactPayloadSlot.QUALITY_REPORT),
                payloadReader,
                packageBudget,
                parser -> {
                    parseQualityReport(
                        parser,
                        componentIndex,
                        relations.summary(),
                        model,
                        images.get(BimArtifactPayloadSlot.THUMBNAIL_IMAGE),
                        images.get(BimArtifactPayloadSlot.PREVIEW_IMAGE)
                    );
                    return null;
                }
            );
            evidence.put(
                BimArtifactPayloadSlot.QUALITY_REPORT,
                qualityJson.evidence()
            );
            componentIndex.releaseStableIdIndex();

            FragmentsSummary fragments = probeAndVerifyFragments(
                fragmentsLease.snapshot(),
                fragmentsProbe,
                componentIndex.byLocalId(),
                model
            );
            ComponentProjectionSeed projectionSeed = buildProjectionSeed(
                manifest.artifactSetDigest(),
                evidence,
                componentIndex.byLocalId(),
                properties,
                relations.spatialMetadata()
            );
            return new ValidationResult(
                manifest.artifactSetDigest(),
                componentIndex.size(),
                fragments.triangleCount(),
                fragments.bounds(),
                Map.copyOf(evidence),
                projectionSeed
            );
        } catch (RuntimeException failure) {
            primaryFailure = failure;
            throw failure;
        } finally {
            if (fragmentsLease != null) {
                deleteFragmentsSnapshot(
                    fragmentsLease.snapshot().path(),
                    primaryFailure
                );
            }
        }
    }

    private static void verifyExpectedTarget(
        BimArtifactManifestV2 manifest,
        ExpectedTarget expectedTarget
    ) {
        if (
            !manifest.binding().equals(expectedTarget.binding())
                || !manifest.source().equals(expectedTarget.source())
                || !manifest.converter().equals(expectedTarget.converter())
                || !manifest.configHash().equals(expectedTarget.configHash())
        ) {
            throw failure("BIM_LW_EXPECTED_TARGET_MISMATCH");
        }
    }

    private void verifyAggregateDigests(BimArtifactManifestV2 manifest) {
        try {
            if (!digestVerifier.verify(manifest)) {
                throw failure("BIM_LW_AGGREGATE_DIGEST_INVALID");
            }
        } catch (BimArtifactValidationException known) {
            throw known;
        } catch (Exception ignored) {
            throw failure("BIM_LW_AGGREGATE_DIGEST_INVALID");
        }
    }

    private static BimArtifactManifestV2.Payload payloadFor(
        BimArtifactManifestV2 manifest,
        BimArtifactPayloadSlot slot
    ) {
        return manifest.payloads().stream()
            .filter(payload -> payload.slot() == slot)
            .findFirst()
            .orElseThrow(() -> failure("BIM_LW_SLOT_SET_INVALID"));
    }

    private static void verifyImagePayload(
        BimArtifactManifestV2 manifest,
        BimArtifactPayloadSlot slot,
        int expectedWidth,
        int expectedHeight,
        PayloadReader payloadReader,
        Map<BimArtifactPayloadSlot, PayloadEvidence> evidence,
        Map<BimArtifactPayloadSlot, ImageEvidence> images
    ) {
        BimArtifactManifestV2.Payload payload = payloadFor(manifest, slot);
        VerifiedPayload verified = verifyPayload(payload, payloadReader);
        evidence.put(slot, verified.evidence());
        images.put(
            slot,
            validatePng(verified.bytes(), expectedWidth, expectedHeight)
        );
    }

    private static VerifiedPayload verifyPayload(
        BimArtifactManifestV2.Payload payload,
        PayloadReader reader
    ) {
        long maximum = maximumBytes(payload.slot());
        if (payload.sizeBytes() > maximum) {
            throw failure("BIM_LW_PAYLOAD_SIZE_LIMIT_EXCEEDED");
        }
        try {
            PayloadContent content = Objects.requireNonNull(
                reader.open(payload),
                "payload content"
            );
            PayloadRead payloadRead;
            try (InputStream input = content.inputStream()) {
                if (!payload.mimeType().equals(content.mimeType())) {
                    throw failure("BIM_LW_PAYLOAD_MIME_MISMATCH");
                }
                payloadRead = readAndHash(
                    input,
                    maximum,
                    payload.slot() != BimArtifactPayloadSlot.FRAGMENTS_MODEL
                );
            }
            if (payloadRead.sizeBytes() != payload.sizeBytes()) {
                throw failure("BIM_LW_PAYLOAD_SIZE_MISMATCH");
            }
            String checksum = payloadRead.checksum();
            if (!checksum.equals(payload.checksum())) {
                throw failure("BIM_LW_PAYLOAD_CHECKSUM_MISMATCH");
            }
            return new VerifiedPayload(
                new PayloadEvidence(
                    checksum,
                    payloadRead.sizeBytes(),
                    content.mimeType()
                ),
                payloadRead.capturedBytes()
            );
        } catch (BimArtifactValidationException known) {
            throw known;
        } catch (Exception readFailure) {
            throw failure("BIM_LW_PAYLOAD_READ_FAILED", readFailure);
        }
    }

    private static FragmentsSnapshotLease verifyFragmentsSnapshot(
        BimArtifactManifestV2.Payload payload,
        PayloadReader reader
    ) {
        if (payload.sizeBytes() > MAX_FRAGMENTS_BYTES) {
            throw failure("BIM_LW_PAYLOAD_SIZE_LIMIT_EXCEEDED");
        }
        Path snapshotPath = null;
        boolean complete = false;
        RuntimeException primaryFailure = null;
        try {
            snapshotPath = Files.createTempFile("bim-lw-fragments-", ".frag");
            PayloadContent content = Objects.requireNonNull(
                reader.open(payload),
                "payload content"
            );
            PayloadRead payloadRead;
            try (
                InputStream input = content.inputStream();
                OutputStream output = Files.newOutputStream(snapshotPath)
            ) {
                if (!payload.mimeType().equals(content.mimeType())) {
                    throw failure("BIM_LW_PAYLOAD_MIME_MISMATCH");
                }
                payloadRead = readAndHashToSnapshot(
                    input,
                    output,
                    MAX_FRAGMENTS_BYTES
                );
            }
            if (payloadRead.sizeBytes() != payload.sizeBytes()) {
                throw failure("BIM_LW_PAYLOAD_SIZE_MISMATCH");
            }
            if (!payloadRead.checksum().equals(payload.checksum())) {
                throw failure("BIM_LW_PAYLOAD_CHECKSUM_MISMATCH");
            }
            if (Files.size(snapshotPath) != payloadRead.sizeBytes()) {
                throw failure("BIM_LW_PAYLOAD_SIZE_MISMATCH");
            }
            makeSnapshotReadOnly(snapshotPath);
            FragmentsSnapshot snapshot = new FragmentsSnapshot(
                snapshotPath,
                payloadRead.checksum(),
                payloadRead.sizeBytes()
            );
            complete = true;
            return new FragmentsSnapshotLease(
                snapshot,
                new PayloadEvidence(
                    payloadRead.checksum(),
                    payloadRead.sizeBytes(),
                    content.mimeType()
                )
            );
        } catch (BimArtifactValidationException known) {
            primaryFailure = known;
            throw known;
        } catch (Exception readFailure) {
            BimArtifactValidationException wrapped = failure(
                "BIM_LW_PAYLOAD_READ_FAILED",
                readFailure
            );
            primaryFailure = wrapped;
            throw wrapped;
        } finally {
            if (!complete && snapshotPath != null) {
                deleteFragmentsSnapshot(snapshotPath, primaryFailure);
            }
        }
    }

    private static void makeSnapshotReadOnly(Path path) throws IOException {
        try {
            Set<PosixFilePermission> permissions = new HashSet<>(
                Files.getPosixFilePermissions(path)
            );
            permissions.remove(PosixFilePermission.OWNER_WRITE);
            permissions.remove(PosixFilePermission.GROUP_WRITE);
            permissions.remove(PosixFilePermission.OTHERS_WRITE);
            Files.setPosixFilePermissions(path, permissions);
        } catch (UnsupportedOperationException ignored) {
            if (!path.toFile().setReadOnly()) {
                throw new IOException("unable to restrict snapshot");
            }
        }
    }

    private static void deleteFragmentsSnapshot(Path path) {
        try {
            path.toFile().setWritable(true, true);
            Files.deleteIfExists(path);
            if (Files.exists(path)) {
                throw new IOException("snapshot still exists");
            }
        } catch (Exception ignored) {
            throw failure("BIM_LW_SNAPSHOT_CLEANUP_FAILED");
        }
    }

    private static void deleteFragmentsSnapshot(
        Path path,
        RuntimeException primaryFailure
    ) {
        try {
            deleteFragmentsSnapshot(path);
        } catch (BimArtifactValidationException cleanupFailure) {
            if (primaryFailure == null) {
                throw cleanupFailure;
            }
            primaryFailure.addSuppressed(cleanupFailure);
        }
    }

    private <T> VerifiedJson<T> verifyJsonPayload(
        BimArtifactManifestV2.Payload payload,
        PayloadReader reader,
        JsonPackageBudget packageBudget,
        JsonValidator<T> validator
    ) {
        if (payload.sizeBytes() > MAX_JSON_BYTES) {
            throw failure("BIM_LW_PAYLOAD_SIZE_LIMIT_EXCEEDED");
        }
        try {
            PayloadContent content = Objects.requireNonNull(
                reader.open(payload),
                "payload content"
            );
            try (
                InputStream source = content.inputStream();
                HashingBoundedInputStream input = new HashingBoundedInputStream(
                    source,
                    MAX_JSON_BYTES
                );
                JsonParser delegate = STRICT_JSON_FACTORY.createParser(input);
                JsonParser parser = new BudgetedSensitiveJsonParser(
                    delegate,
                    new JsonTokenBudget(
                        packageBudget,
                        jsonLimits.maximumTokensFor(payload.slot()),
                        jsonLimits.maximumTextCharactersFor(payload.slot())
                    ),
                    payload.slot(),
                    jsonLimits
                )
            ) {
                if (!payload.mimeType().equals(content.mimeType())) {
                    throw failure("BIM_LW_PAYLOAD_MIME_MISMATCH");
                }
                T value = null;
                BimArtifactValidationException semanticFailure = null;
                try {
                    value = validator.validate(parser);
                } catch (BimArtifactValidationException known) {
                    if (isJsonScanFailure(known)) throw known;
                    semanticFailure = known;
                    while (parser.nextToken() != null) {
                        // Drain so checksum/size retain precedence over semantics.
                    }
                }
                if (semanticFailure == null && parser.nextToken() != null) {
                    throw failure("BIM_LW_JSON_INVALID");
                }
                long sizeBytes = input.sizeBytes();
                String checksum = input.checksum();
                if (sizeBytes != payload.sizeBytes()) {
                    throw failure("BIM_LW_PAYLOAD_SIZE_MISMATCH");
                }
                if (!checksum.equals(payload.checksum())) {
                    throw failure("BIM_LW_PAYLOAD_CHECKSUM_MISMATCH");
                }
                if (semanticFailure != null) throw semanticFailure;
                return new VerifiedJson<>(
                    new PayloadEvidence(
                        checksum,
                        sizeBytes,
                        content.mimeType()
                    ),
                    value
                );
            } catch (BimArtifactValidationException known) {
                throw known;
            } catch (StreamConstraintsException resourceLimit) {
                throw failure("BIM_LW_JSON_RESOURCE_LIMIT_EXCEEDED");
            } catch (JsonProcessingException malformedJson) {
                throw failure("BIM_LW_JSON_INVALID");
            }
        } catch (BimArtifactValidationException known) {
            throw known;
        } catch (Exception readFailure) {
            throw failure("BIM_LW_PAYLOAD_READ_FAILED", readFailure);
        }
    }

    private static boolean isJsonScanFailure(
        BimArtifactValidationException failure
    ) {
        return switch (failure.failureCode()) {
            case "BIM_LW_JSON_RESOURCE_LIMIT_EXCEEDED",
                "BIM_LW_SENSITIVE_PAYLOAD_FORBIDDEN",
                "BIM_LW_PAYLOAD_SIZE_LIMIT_EXCEEDED" -> true;
            default -> false;
        };
    }

    private static String normalizeField(String fieldName) {
        int length = fieldName.length();
        boolean allAscii = true;
        boolean alreadyNormalized = true;
        for (int i = 0; i < length; i++) {
            char ch = fieldName.charAt(i);
            if (ch >= 128) {
                allAscii = false;
                break;
            }
            if (!((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9'))) {
                alreadyNormalized = false;
            }
        }
        if (allAscii) {
            if (alreadyNormalized) {
                return fieldName;
            }
            StringBuilder normalized = new StringBuilder(length);
            for (int i = 0; i < length; i++) {
                char ch = fieldName.charAt(i);
                if (ch >= 'a' && ch <= 'z' || ch >= '0' && ch <= '9') {
                    normalized.append(ch);
                } else if (ch >= 'A' && ch <= 'Z') {
                    normalized.append((char) (ch + ('a' - 'A')));
                }
            }
            return normalized.toString();
        }
        StringBuilder normalized = new StringBuilder(length);
        fieldName.toLowerCase(Locale.ROOT).chars()
            .filter(Character::isLetterOrDigit)
            .forEach(normalized::appendCodePoint);
        return normalized.toString();
    }

    private static boolean sensitiveText(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && value.charAt(start) <= ' ') {
            start++;
        }
        while (end > start && value.charAt(end - 1) <= ' ') {
            end--;
        }
        int length = end - start;
        if (length == 0) {
            return false;
        }
        char first = value.charAt(start);
        if (first == '/') {
            return true;
        }
        if (first == '\\' && length >= 2 && value.charAt(start + 1) == '\\') {
            return true;
        }
        if ((first == 'b' || first == 'B')
            && length >= 7
            && value.regionMatches(true, start, "bearer ", 0, 7)) {
            return true;
        }
        int slashCount = 0;
        boolean hasBackslash = false;
        boolean hasColon = false;
        boolean hasDoubleDash = false;
        for (int i = start; i < end; i++) {
            char ch = value.charAt(i);
            if (ch == '/') {
                slashCount++;
            } else if (ch == '\\') {
                hasBackslash = true;
            } else if (ch == ':') {
                hasColon = true;
            } else if (ch == '-' && i + 1 < end && value.charAt(i + 1) == '-') {
                hasDoubleDash = true;
            }
        }
        if (slashCount == 0 && !hasBackslash && !hasDoubleDash) {
            return false;
        }
        String text = (start == 0 && end == value.length()) ? value : value.substring(start, end);
        if (hasDoubleDash && text.contains("-----BEGIN PRIVATE KEY-----")) {
            return true;
        }
        if (hasColon && (slashCount > 0 || hasBackslash)) {
            if (WINDOWS_ABSOLUTE_PATH.matcher(text).matches()
                || EMBEDDED_WINDOWS_ABSOLUTE_PATH.matcher(text).find()) {
                return true;
            }
        }
        if (hasBackslash && EMBEDDED_UNC_PATH.matcher(text).find()) {
            return true;
        }
        if (slashCount >= 2 && EMBEDDED_UNIX_ABSOLUTE_PATH.matcher(text).find()) {
            return true;
        }
        if (hasColon && slashCount >= 2) {
            String lower = text.toLowerCase(Locale.ROOT);
            if (lower.contains("file://")
                || lower.contains("s3://")
                || lower.contains("minio://")
                || lower.contains("nas://")
                || containsSensitiveHttpUrl(text)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsSensitiveHttpUrl(String text) {
        java.util.regex.Matcher matcher = HTTP_URL.matcher(text);
        while (matcher.find()) {
            String url = matcher.group();
            if (sensitiveHttpUrl(url, url.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private static boolean sensitiveHttpUrl(String text, String lower) {
        int authorityEnd = lower.indexOf('/', lower.indexOf("//") + 2);
        int queryStart = lower.indexOf('?');
        int authorityLimit = authorityEnd < 0
            ? (queryStart < 0 ? lower.length() : queryStart)
            : authorityEnd;
        if (lower.substring(0, authorityLimit).contains("@")) {
            return true;
        }
        String authority = lower.substring(lower.indexOf("//") + 2, authorityLimit);
        int portSeparator = authority.lastIndexOf(':');
        if (portSeparator >= 0) {
            authority = authority.substring(0, portSeparator);
        }
        if (
            authority.contains("storage")
                || authority.contains("minio")
                || authority.equals("s3")
                || authority.startsWith("s3.")
                || authority.contains("object")
                || authority.contains("bucket")
        ) {
            return true;
        }
        String path = authorityEnd < 0
            ? ""
            : lower.substring(authorityEnd, queryStart < 0 ? lower.length() : queryStart);
        if (SENSITIVE_STORAGE_URL_PATH.matcher(path).find()) {
            return true;
        }
        if (queryStart < 0 || queryStart == text.length() - 1) {
            return false;
        }
        String query = text.substring(queryStart + 1);
        try {
            query = URLDecoder.decode(query, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException malformedEncoding) {
            return true;
        }
        for (String pair : query.split("[&;]")) {
            int separator = pair.indexOf('=');
            String rawName = separator < 0 ? pair : pair.substring(0, separator);
            if (FORBIDDEN_URL_QUERY_FIELDS.contains(normalizeField(rawName))) {
                return true;
            }
        }
        return false;
    }

    private static ImageEvidence validatePng(
        byte[] bytes,
        int expectedWidth,
        int expectedHeight
    ) {
        validatePngMetadata(bytes);
        ImageReader reader = null;
        try (
            ImageInputStream input = ImageIO.createImageInputStream(
                new java.io.ByteArrayInputStream(bytes)
            )
        ) {
            if (input == null) {
                throw failure("BIM_LW_PNG_INVALID");
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw failure("BIM_LW_PNG_INVALID");
            }
            reader = readers.next();
            if (!"png".equalsIgnoreCase(reader.getFormatName())) {
                throw failure("BIM_LW_PNG_INVALID");
            }
            reader.setInput(input, true, false);
            if (
                reader.getWidth(0) != expectedWidth
                    || reader.getHeight(0) != expectedHeight
            ) {
                throw failure("BIM_LW_PNG_INVALID");
            }
            BufferedImage decoded = reader.read(0);
            if (
                decoded == null
                    || decoded.getWidth() != expectedWidth
                    || decoded.getHeight() != expectedHeight
            ) {
                throw failure("BIM_LW_PNG_INVALID");
            }
            long foregroundPixels = 0L;
            for (int row = 0; row < expectedHeight; row++) {
                double blend = (double) row / Math.max(1, expectedHeight - 1);
                int red = (int) Math.round(244 - blend * 18);
                int green = (int) Math.round(248 - blend * 18);
                int blue = (int) Math.round(252 - blend * 14);
                int expectedRgb = (red << 16) | (green << 8) | blue;
                for (int column = 0; column < expectedWidth; column++) {
                    int argb = decoded.getRGB(column, row);
                    if ((argb >>> 24) != 0xff) {
                        throw failure("BIM_LW_PNG_INVALID");
                    }
                    if ((argb & 0x00ffffff) != expectedRgb) {
                        foregroundPixels++;
                    }
                }
            }
            if (foregroundPixels == 0L) {
                throw failure("BIM_LW_PNG_FOREGROUND_MISSING");
            }
            return new ImageEvidence(
                expectedWidth,
                expectedHeight,
                foregroundPixels
            );
        } catch (BimArtifactValidationException known) {
            throw known;
        } catch (Exception ignored) {
            throw failure("BIM_LW_PNG_INVALID");
        } finally {
            if (reader != null) {
                reader.dispose();
            }
        }
    }

    private static void validatePngMetadata(byte[] bytes) {
        try {
            if (
                bytes.length < PNG_SIGNATURE.length
                    || !java.util.Arrays.equals(
                        PNG_SIGNATURE,
                        java.util.Arrays.copyOf(bytes, PNG_SIGNATURE.length)
                    )
            ) {
                throw failure("BIM_LW_PNG_INVALID");
            }
            int offset = PNG_SIGNATURE.length;
            boolean ended = false;
            int chunkIndex = 0;
            while (offset < bytes.length) {
                if (bytes.length - offset < 12) {
                    throw failure("BIM_LW_PNG_INVALID");
                }
                long unsignedLength = readUnsignedInt(bytes, offset);
                if (unsignedLength > Integer.MAX_VALUE) {
                    throw failure("BIM_LW_PNG_INVALID");
                }
                int length = (int) unsignedLength;
                long chunkEnd = (long) offset + 12L + length;
                if (chunkEnd > bytes.length) {
                    throw failure("BIM_LW_PNG_INVALID");
                }
                int typeOffset = offset + 4;
                int dataOffset = typeOffset + 4;
                int crcOffset = dataOffset + length;
                verifyPngChunkCrc(bytes, typeOffset, dataOffset, length, crcOffset);
                String type = new String(
                    bytes,
                    typeOffset,
                    4,
                    StandardCharsets.US_ASCII
                );
                if ("IHDR".equals(type)) {
                    if (chunkIndex != 0 || length != 13) {
                        throw failure("BIM_LW_PNG_INVALID");
                    }
                } else if ("IDAT".equals(type)) {
                    if (chunkIndex != 1 || length == 0) {
                        throw failure("BIM_LW_PNG_INVALID");
                    }
                } else if ("IEND".equals(type)) {
                    if (length != 0 || chunkEnd != bytes.length) {
                        throw failure("BIM_LW_PNG_INVALID");
                    }
                    ended = true;
                } else if (
                    "tEXt".equals(type)
                        || "zTXt".equals(type)
                        || "iTXt".equals(type)
                ) {
                    throw failure("BIM_LW_SENSITIVE_PAYLOAD_FORBIDDEN");
                } else {
                    throw failure("BIM_LW_PNG_CHUNK_FORBIDDEN");
                }
                offset = Math.toIntExact(chunkEnd);
                chunkIndex++;
            }
            if (!ended || chunkIndex != 3) {
                throw failure("BIM_LW_PNG_INVALID");
            }
        } catch (BimArtifactValidationException known) {
            throw known;
        } catch (Exception ignored) {
            throw failure("BIM_LW_PNG_INVALID");
        }
    }

    private static void verifyPngChunkCrc(
        byte[] bytes,
        int typeOffset,
        int dataOffset,
        int length,
        int crcOffset
    ) {
        CRC32 crc = new CRC32();
        crc.update(bytes, typeOffset, 4);
        crc.update(bytes, dataOffset, length);
        if (crc.getValue() != readUnsignedInt(bytes, crcOffset)) {
            throw failure("BIM_LW_PNG_INVALID");
        }
    }

    private static long readUnsignedInt(byte[] bytes, int offset) {
        return ((long) Byte.toUnsignedInt(bytes[offset]) << 24)
            | ((long) Byte.toUnsignedInt(bytes[offset + 1]) << 16)
            | ((long) Byte.toUnsignedInt(bytes[offset + 2]) << 8)
            | Byte.toUnsignedInt(bytes[offset + 3]);
    }

    private static ComponentIndex parseComponentIndex(
        JsonParser parser,
        JsonResourceLimits limits
    ) throws IOException {
        String failureCode = "BIM_LW_COMPONENT_INDEX_INVALID";
        requireToken(parser.nextToken(), JsonToken.START_OBJECT, failureCode);
        String schemaVersion = null;
        String sourceSystem = null;
        boolean componentsSeen = false;
        Map<Long, ComponentIdentity> byLocalId = new HashMap<>();
        Map<String, Long> localIdByStableId = new HashMap<>();
        for (JsonToken token = parser.nextToken(); token != JsonToken.END_OBJECT;
            token = parser.nextToken()) {
            requireToken(token, JsonToken.FIELD_NAME, failureCode);
            String fieldName = parser.currentName();
            JsonToken valueToken = parser.nextToken();
            switch (fieldName) {
                case "schemaVersion" -> schemaVersion = currentText(
                    parser,
                    valueToken,
                    failureCode,
                    false
                );
                case "sourceSystem" -> sourceSystem = currentText(
                    parser,
                    valueToken,
                    failureCode,
                    false
                );
                case "components" -> {
                    requireToken(valueToken, JsonToken.START_ARRAY, failureCode);
                    componentsSeen = true;
                    for (JsonToken item = parser.nextToken();
                        item != JsonToken.END_ARRAY;
                        item = parser.nextToken()) {
                        if (byLocalId.size() >= limits.maximumComponents()) {
                            throw failure("BIM_LW_JSON_RESOURCE_LIMIT_EXCEEDED");
                        }
                        ComponentIdentity component = parseComponent(
                            parser,
                            item,
                            failureCode
                        );
                        if (
                            byLocalId.putIfAbsent(
                                component.localId(),
                                component
                            ) != null
                                || localIdByStableId.putIfAbsent(
                                    component.sourceStableId(),
                                    component.localId()
                                ) != null
                        ) {
                            throw failure(failureCode);
                        }
                    }
                }
                default -> consumeCurrentValue(parser, valueToken);
            }
        }
        if (
            !"bim-lw-component-index/1".equals(schemaVersion)
                || !"IFC_GLOBAL_ID".equals(sourceSystem)
                || !componentsSeen
                || byLocalId.isEmpty()
        ) {
            throw failure(failureCode);
        }
        return new ComponentIndex(
            Collections.unmodifiableMap(byLocalId),
            localIdByStableId
        );
    }

    private static ComponentIdentity parseComponent(
        JsonParser parser,
        JsonToken token,
        String failureCode
    ) throws IOException {
        requireToken(token, JsonToken.START_OBJECT, failureCode);
        Long localId = null;
        String sourceStableId = null;
        String ifcClass = null;
        for (JsonToken field = parser.nextToken(); field != JsonToken.END_OBJECT;
            field = parser.nextToken()) {
            requireToken(field, JsonToken.FIELD_NAME, failureCode);
            String fieldName = parser.currentName();
            JsonToken value = parser.nextToken();
            switch (fieldName) {
                case "localId" -> localId = currentSafeInteger(
                    parser,
                    value,
                    false,
                    failureCode
                );
                case "sourceStableId" -> sourceStableId = currentText(
                    parser,
                    value,
                    failureCode,
                    false
                );
                case "ifcClass" -> ifcClass = currentText(
                    parser,
                    value,
                    failureCode,
                    false
                );
                default -> consumeCurrentValue(parser, value);
            }
        }
        if (localId == null || sourceStableId == null || ifcClass == null) {
            throw failure(failureCode);
        }
        return new ComponentIdentity(localId, sourceStableId, ifcClass);
    }

    private static Map<Long, PropertyProjection> parseProperties(
        JsonParser parser,
        ComponentIndex components,
        JsonResourceLimits limits
    ) throws IOException {
        String failureCode = "BIM_LW_PROPERTIES_INVALID";
        requireToken(parser.nextToken(), JsonToken.START_OBJECT, failureCode);
        String schemaVersion = null;
        boolean recordsSeen = false;
        Map<Long, PropertyProjection> projections = new HashMap<>();
        for (JsonToken token = parser.nextToken(); token != JsonToken.END_OBJECT;
            token = parser.nextToken()) {
            requireToken(token, JsonToken.FIELD_NAME, failureCode);
            String fieldName = parser.currentName();
            JsonToken valueToken = parser.nextToken();
            if ("schemaVersion".equals(fieldName)) {
                schemaVersion = currentText(
                    parser,
                    valueToken,
                    failureCode,
                    false
                );
            } else if ("records".equals(fieldName)) {
                requireToken(valueToken, JsonToken.START_ARRAY, failureCode);
                recordsSeen = true;
                for (JsonToken item = parser.nextToken();
                    item != JsonToken.END_ARRAY;
                    item = parser.nextToken()) {
                    if (projections.size() >= limits.maximumPropertyRecords()) {
                        throw failure("BIM_LW_JSON_RESOURCE_LIMIT_EXCEEDED");
                    }
                    ParsedProperty property = parseProperty(
                        parser,
                        item,
                        failureCode
                    );
                    ComponentIdentity indexed = components.byLocalId().get(
                        property.localId()
                    );
                    if (
                        indexed == null
                            || !indexed.sourceStableId().equals(
                                property.sourceStableId()
                            )
                            || projections.putIfAbsent(
                                property.localId(),
                                property.projection()
                            ) != null
                    ) {
                        throw failure(failureCode);
                    }
                }
            } else {
                consumeCurrentValue(parser, valueToken);
            }
        }
        if (
            !"bim-lw-properties/1".equals(schemaVersion)
                || !recordsSeen
                || projections.size() != components.size()
        ) {
            throw failure(failureCode);
        }
        return Collections.unmodifiableMap(projections);
    }

    private static ParsedProperty parseProperty(
        JsonParser parser,
        JsonToken token,
        String failureCode
    ) throws IOException {
        requireToken(token, JsonToken.START_OBJECT, failureCode);
        Long localId = null;
        String sourceStableId = null;
        boolean attributesSeen = false;
        boolean propertySetsSeen = false;
        String name = null;
        String objectType = null;
        String predefinedType = null;
        for (JsonToken field = parser.nextToken(); field != JsonToken.END_OBJECT;
            field = parser.nextToken()) {
            requireToken(field, JsonToken.FIELD_NAME, failureCode);
            String fieldName = parser.currentName();
            JsonToken value = parser.nextToken();
            switch (fieldName) {
                case "localId" -> localId = currentSafeInteger(
                    parser,
                    value,
                    false,
                    failureCode
                );
                case "sourceStableId" -> sourceStableId = currentText(
                    parser,
                    value,
                    failureCode,
                    false
                );
                case "attributes" -> {
                    requireToken(value, JsonToken.START_OBJECT, failureCode);
                    attributesSeen = true;
                    for (JsonToken attribute = parser.nextToken();
                        attribute != JsonToken.END_OBJECT;
                        attribute = parser.nextToken()) {
                        requireToken(attribute, JsonToken.FIELD_NAME, failureCode);
                        String attributeName = parser.currentName();
                        JsonToken attributeValue = parser.nextToken();
                        switch (attributeName) {
                            case "Name" -> name = currentText(
                                parser,
                                attributeValue,
                                failureCode,
                                true
                            );
                            case "ObjectType" -> objectType = currentText(
                                parser,
                                attributeValue,
                                failureCode,
                                true
                            );
                            case "PredefinedType" -> predefinedType = currentText(
                                parser,
                                attributeValue,
                                failureCode,
                                true
                            );
                            default -> consumeCurrentValue(parser, attributeValue);
                        }
                    }
                }
                case "propertySets" -> {
                    requireToken(value, JsonToken.START_ARRAY, failureCode);
                    propertySetsSeen = true;
                    consumeCurrentValue(parser, value);
                }
                default -> consumeCurrentValue(parser, value);
            }
        }
        if (
            localId == null
                || sourceStableId == null
                || !attributesSeen
                || !propertySetsSeen
        ) {
            throw failure(failureCode);
        }
        return new ParsedProperty(
            localId,
            sourceStableId,
            new PropertyProjection(name, firstNonNull(objectType, predefinedType))
        );
    }

    private static RelationValidation parseRelations(
        JsonParser parser,
        ComponentIndex components,
        JsonResourceLimits limits
    ) throws IOException {
        String failureCode = "BIM_LW_RELATIONS_INVALID";
        requireToken(parser.nextToken(), JsonToken.START_OBJECT, failureCode);
        String schemaVersion = null;
        SpatialAccumulator spatial = new SpatialAccumulator();
        boolean spatialTreeSeen = false;
        boolean relationsSeen = false;
        int relationCount = 0;
        for (JsonToken token = parser.nextToken(); token != JsonToken.END_OBJECT;
            token = parser.nextToken()) {
            requireToken(token, JsonToken.FIELD_NAME, failureCode);
            String fieldName = parser.currentName();
            JsonToken value = parser.nextToken();
            switch (fieldName) {
                case "schemaVersion" -> schemaVersion = currentText(
                    parser,
                    value,
                    failureCode,
                    false
                );
                case "spatialTree" -> {
                    requireToken(value, JsonToken.START_ARRAY, failureCode);
                    spatialTreeSeen = true;
                    parseSpatialArray(
                        parser,
                        spatial,
                        -1,
                        1,
                        limits,
                        failureCode
                    );
                }
                case "relations" -> {
                    requireToken(value, JsonToken.START_ARRAY, failureCode);
                    relationsSeen = true;
                    for (JsonToken item = parser.nextToken();
                        item != JsonToken.END_ARRAY;
                        item = parser.nextToken()) {
                        if (relationCount >= limits.maximumRelations()) {
                            throw failure("BIM_LW_JSON_RESOURCE_LIMIT_EXCEEDED");
                        }
                        parseRelation(parser, item, components, limits, failureCode);
                        relationCount++;
                    }
                }
                default -> consumeCurrentValue(parser, value);
            }
        }
        if (
            !"bim-lw-relations/1".equals(schemaVersion)
                || !spatialTreeSeen
                || spatial.rootCount == 0
                || !relationsSeen
        ) {
            throw failure(failureCode);
        }
        Map<Long, SpatialProjection> metadata = new HashMap<>();
        String[] nearestStorey = new String[spatial.nodes.size()];
        Long[] nearestIndexedComponent = new Long[spatial.nodes.size()];
        for (int index = 0; index < spatial.nodes.size(); index++) {
            SpatialNodeRecord node = spatial.nodes.get(index);
            String parentStorey = node.parentIndex() < 0
                ? null
                : nearestStorey[node.parentIndex()];
            Long parentComponentLocalId = node.parentIndex() < 0
                ? null
                : nearestIndexedComponent[node.parentIndex()];
            ComponentIdentity byLocalId = components.byLocalId().get(
                node.localId()
            );
            Long byStableId = node.sourceStableId() == null
                ? null
                : components.localIdByStableId().get(node.sourceStableId());
            if (
                (byLocalId != null
                    && (!byLocalId.sourceStableId().equals(node.sourceStableId())
                        || !byLocalId.ifcClass().equals(node.ifcClass())))
                    || (byStableId != null
                        && (byStableId.longValue() != node.localId()
                            || !components.byLocalId().get(byStableId).ifcClass()
                                .equals(node.ifcClass())))
            ) {
                throw failure(failureCode);
            }
            if (byLocalId != null) {
                metadata.put(
                    node.localId(),
                    new SpatialProjection(
                        node.name(), parentStorey, parentComponentLocalId
                    )
                );
            }
            nearestStorey[index] = "IfcBuildingStorey".equals(node.ifcClass())
                ? node.name()
                : parentStorey;
            nearestIndexedComponent[index] = byLocalId == null
                ? parentComponentLocalId
                : Long.valueOf(node.localId());
        }
        return new RelationValidation(
            new RelationSummary(
                spatial.rootCount,
                spatial.nodes.size(),
                spatial.maxDepth,
                relationCount,
                metadata.size(),
                components.size() - metadata.size()
            ),
            Collections.unmodifiableMap(metadata)
        );
    }

    private static void parseSpatialArray(
        JsonParser parser,
        SpatialAccumulator spatial,
        int parentIndex,
        int depth,
        JsonResourceLimits limits,
        String failureCode
    ) throws IOException {
        for (JsonToken item = parser.nextToken(); item != JsonToken.END_ARRAY;
            item = parser.nextToken()) {
            if (parentIndex < 0) spatial.rootCount++;
            parseSpatialNode(
                parser,
                item,
                spatial,
                parentIndex,
                depth,
                limits,
                failureCode
            );
        }
    }

    private static void parseSpatialNode(
        JsonParser parser,
        JsonToken token,
        SpatialAccumulator spatial,
        int parentIndex,
        int depth,
        JsonResourceLimits limits,
        String failureCode
    ) throws IOException {
        requireToken(token, JsonToken.START_OBJECT, failureCode);
        if (depth > 256) throw failure(failureCode);
        if (spatial.nodes.size() >= limits.maximumSpatialNodes()) {
            throw failure("BIM_LW_JSON_RESOURCE_LIMIT_EXCEEDED");
        }
        int nodeIndex = spatial.nodes.size();
        spatial.nodes.add(null);
        Long localId = null;
        String sourceStableId = null;
        boolean sourceStableIdSeen = false;
        String ifcClass = null;
        String name = null;
        boolean nameSeen = false;
        boolean childrenSeen = false;
        for (JsonToken field = parser.nextToken(); field != JsonToken.END_OBJECT;
            field = parser.nextToken()) {
            requireToken(field, JsonToken.FIELD_NAME, failureCode);
            String fieldName = parser.currentName();
            JsonToken value = parser.nextToken();
            switch (fieldName) {
                case "localId" -> localId = currentSafeInteger(
                    parser,
                    value,
                    false,
                    failureCode
                );
                case "sourceStableId" -> {
                    sourceStableIdSeen = true;
                    sourceStableId = currentNullableNonBlankText(
                        parser,
                        value,
                        failureCode
                    );
                }
                case "ifcClass" -> ifcClass = currentText(
                    parser,
                    value,
                    failureCode,
                    false
                );
                case "name" -> {
                    nameSeen = true;
                    name = currentNullableNonBlankText(
                        parser,
                        value,
                        failureCode
                    );
                }
                case "children" -> {
                    requireToken(value, JsonToken.START_ARRAY, failureCode);
                    childrenSeen = true;
                    parseSpatialArray(
                        parser,
                        spatial,
                        nodeIndex,
                        depth + 1,
                        limits,
                        failureCode
                    );
                }
                default -> consumeCurrentValue(parser, value);
            }
        }
        if (
            localId == null
                || !sourceStableIdSeen
                || ifcClass == null
                || !nameSeen
                || !childrenSeen
                || !spatial.localIds.add(localId)
        ) {
            throw failure(failureCode);
        }
        spatial.maxDepth = Math.max(spatial.maxDepth, depth);
        spatial.nodes.set(
            nodeIndex,
            new SpatialNodeRecord(
                localId,
                sourceStableId,
                ifcClass,
                name,
                parentIndex
            )
        );
    }

    private static void parseRelation(
        JsonParser parser,
        JsonToken token,
        ComponentIndex components,
        JsonResourceLimits limits,
        String failureCode
    ) throws IOException {
        requireToken(token, JsonToken.START_OBJECT, failureCode);
        String type = null;
        Long fromLocalId = null;
        boolean targetsSeen = false;
        Set<Long> targets = new HashSet<>();
        for (JsonToken field = parser.nextToken(); field != JsonToken.END_OBJECT;
            field = parser.nextToken()) {
            requireToken(field, JsonToken.FIELD_NAME, failureCode);
            String fieldName = parser.currentName();
            JsonToken value = parser.nextToken();
            switch (fieldName) {
                case "type" -> type = currentText(
                    parser,
                    value,
                    failureCode,
                    false
                );
                case "fromLocalId" -> fromLocalId = currentSafeInteger(
                    parser,
                    value,
                    false,
                    failureCode
                );
                case "toLocalIds" -> {
                    requireToken(value, JsonToken.START_ARRAY, failureCode);
                    targetsSeen = true;
                    for (JsonToken target = parser.nextToken();
                        target != JsonToken.END_ARRAY;
                        target = parser.nextToken()) {
                        if (targets.size() >= limits.maximumRelationTargets()) {
                            throw failure("BIM_LW_JSON_RESOURCE_LIMIT_EXCEEDED");
                        }
                        long targetId = currentSafeInteger(
                            parser,
                            target,
                            false,
                            failureCode
                        );
                        if (
                            !components.byLocalId().containsKey(targetId)
                                || !targets.add(targetId)
                        ) {
                            throw failure(failureCode);
                        }
                    }
                }
                default -> consumeCurrentValue(parser, value);
            }
        }
        if (
            type == null
                || fromLocalId == null
                || !components.byLocalId().containsKey(fromLocalId)
                || !targetsSeen
        ) {
            throw failure(failureCode);
        }
    }

    private static ModelSummary parseModelMetadata(
        JsonParser parser,
        int expectedGeometryComponents
    ) throws IOException {
        String failureCode = "BIM_LW_MODEL_METADATA_INVALID";
        requireToken(parser.nextToken(), JsonToken.START_OBJECT, failureCode);
        String schemaVersion = null;
        String ifcSchema = null;
        String lengthUnit = null;
        Long componentCount = null;
        Long geometricComponentCount = null;
        Long triangleCount = null;
        Bounds bounds = null;
        for (JsonToken token = parser.nextToken(); token != JsonToken.END_OBJECT;
            token = parser.nextToken()) {
            requireToken(token, JsonToken.FIELD_NAME, failureCode);
            String fieldName = parser.currentName();
            JsonToken value = parser.nextToken();
            switch (fieldName) {
                case "schemaVersion" -> schemaVersion = currentText(
                    parser,
                    value,
                    failureCode,
                    false
                );
                case "ifcSchema" -> ifcSchema = currentText(
                    parser,
                    value,
                    failureCode,
                    false
                );
                case "lengthUnit" -> lengthUnit = currentText(
                    parser,
                    value,
                    failureCode,
                    false
                );
                case "componentCount" -> componentCount = currentSafeInteger(
                    parser,
                    value,
                    false,
                    failureCode
                );
                case "geometricComponentCount" ->
                    geometricComponentCount = currentSafeInteger(
                        parser,
                        value,
                        false,
                        failureCode
                    );
                case "triangleCount" -> triangleCount = currentSafeInteger(
                    parser,
                    value,
                    false,
                    failureCode
                );
                case "bounds" -> bounds = parseBounds(
                    parser,
                    value,
                    failureCode
                );
                default -> consumeCurrentValue(parser, value);
            }
        }
        if (
            !"bim-lw-model-metadata/1".equals(schemaVersion)
                || ifcSchema == null
                || lengthUnit == null
                || componentCount == null
                || geometricComponentCount == null
                || triangleCount == null
                || bounds == null
                || componentCount < geometricComponentCount
                || geometricComponentCount != expectedGeometryComponents
        ) {
            throw failure(failureCode);
        }
        return new ModelSummary(
            componentCount,
            geometricComponentCount,
            triangleCount,
            bounds
        );
    }

    private static Bounds parseBounds(
        JsonParser parser,
        JsonToken token,
        String failureCode
    ) throws IOException {
        requireToken(token, JsonToken.START_OBJECT, failureCode);
        Vector3 minimum = null;
        Vector3 maximum = null;
        for (JsonToken field = parser.nextToken(); field != JsonToken.END_OBJECT;
            field = parser.nextToken()) {
            requireToken(field, JsonToken.FIELD_NAME, failureCode);
            String fieldName = parser.currentName();
            JsonToken value = parser.nextToken();
            if ("minimum".equals(fieldName)) {
                minimum = parseVector3(parser, value, failureCode);
            } else if ("maximum".equals(fieldName)) {
                maximum = parseVector3(parser, value, failureCode);
            } else {
                consumeCurrentValue(parser, value);
            }
        }
        if (
            minimum == null
                || maximum == null
                || minimum.x() >= maximum.x()
                || minimum.y() >= maximum.y()
                || minimum.z() >= maximum.z()
        ) {
            throw failure(failureCode);
        }
        return new Bounds(minimum, maximum);
    }

    private static Vector3 parseVector3(
        JsonParser parser,
        JsonToken token,
        String failureCode
    ) throws IOException {
        requireToken(token, JsonToken.START_ARRAY, failureCode);
        double[] coordinates = new double[3];
        int count = 0;
        for (JsonToken value = parser.nextToken(); value != JsonToken.END_ARRAY;
            value = parser.nextToken()) {
            if (count >= coordinates.length || !value.isNumeric()) {
                throw failure(failureCode);
            }
            coordinates[count] = parser.getDoubleValue();
            if (!Double.isFinite(coordinates[count])) {
                throw failure(failureCode);
            }
            count++;
        }
        if (count != coordinates.length) throw failure(failureCode);
        return new Vector3(coordinates[0], coordinates[1], coordinates[2]);
    }

    private static void parseQualityReport(
        JsonParser parser,
        ComponentIndex components,
        RelationSummary relations,
        ModelSummary model,
        ImageEvidence thumbnailEvidence,
        ImageEvidence previewEvidence
    ) throws IOException {
        String failureCode = "BIM_LW_QUALITY_REPORT_INVALID";
        requireToken(parser.nextToken(), JsonToken.START_OBJECT, failureCode);
        String schemaVersion = null;
        String status = null;
        String verificationMode = null;
        Boolean ifcOpenShellComplete = null;
        Boolean fragmentsComplete = null;
        Long recoveredCount = null;
        Set<String> recoveredIds = null;
        Boolean mappingComplete = null;
        Boolean propertiesComplete = null;
        Boolean relationsComplete = null;
        WarningsData warnings = null;
        GeometryQuality geometry = null;
        CoverageQuality coverage = null;
        PropertyQuality propertyQuality = null;
        RelationQuality relationQuality = null;
        ImagesQuality images = null;
        for (JsonToken token = parser.nextToken(); token != JsonToken.END_OBJECT;
            token = parser.nextToken()) {
            requireToken(token, JsonToken.FIELD_NAME, failureCode);
            String fieldName = parser.currentName();
            JsonToken value = parser.nextToken();
            switch (fieldName) {
                case "schemaVersion" -> schemaVersion = currentText(
                    parser,
                    value,
                    failureCode,
                    false
                );
                case "status" -> status = currentText(
                    parser,
                    value,
                    failureCode,
                    false
                );
                case "verificationMode" -> verificationMode = currentText(
                    parser,
                    value,
                    failureCode,
                    false
                );
                case "ifcOpenShellGeometryComplete" ->
                    ifcOpenShellComplete = currentBoolean(value, failureCode);
                case "fragmentsGeometryComplete" ->
                    fragmentsComplete = currentBoolean(value, failureCode);
                case "recoveredGeometryComponents" -> recoveredCount =
                    currentSafeInteger(parser, value, true, failureCode);
                case "recoveredGeometryComponentIds" -> recoveredIds =
                    parseStringSet(parser, value, failureCode);
                case "mappingComplete" ->
                    mappingComplete = currentBoolean(value, failureCode);
                case "propertiesComplete" ->
                    propertiesComplete = currentBoolean(value, failureCode);
                case "relationsComplete" ->
                    relationsComplete = currentBoolean(value, failureCode);
                case "warnings" -> warnings = parseWarnings(
                    parser,
                    value,
                    failureCode
                );
                case "geometry" -> geometry = parseGeometryQuality(
                    parser,
                    value,
                    failureCode
                );
                case "componentCoverage" -> coverage = parseCoverageQuality(
                    parser,
                    value,
                    components,
                    failureCode
                );
                case "properties" -> propertyQuality = parsePropertyQuality(
                    parser,
                    value,
                    failureCode
                );
                case "relations" -> relationQuality = parseRelationQuality(
                    parser,
                    value,
                    failureCode
                );
                case "images" -> images = parseImagesQuality(
                    parser,
                    value,
                    failureCode
                );
                default -> consumeCurrentValue(parser, value);
            }
        }
        boolean recoveryMode =
            "IFCOPENSHELL_PLUS_FRAGMENTS_RECOVERY_V1".equals(verificationMode);
        if (
            !"bim-lw-quality-report/1".equals(schemaVersion)
                || !"PASS".equals(status)
                || !Boolean.TRUE.equals(fragmentsComplete)
                || !Boolean.TRUE.equals(mappingComplete)
                || !Boolean.TRUE.equals(propertiesComplete)
                || !Boolean.TRUE.equals(relationsComplete)
                || ifcOpenShellComplete == null
                || recoveredCount == null
                || recoveredIds == null
                || recoveredIds.size() != recoveredCount
                || !(recoveryMode || "IFCOPENSHELL_V1".equals(verificationMode))
                || (recoveryMode
                    ? ifcOpenShellComplete || recoveredCount == 0L
                    : !ifcOpenShellComplete || recoveredCount != 0L)
        ) {
            throw failure(failureCode);
        }
        for (String recoveredId : recoveredIds) {
            if (!components.localIdByStableId().containsKey(recoveredId)) {
                throw failure(failureCode);
            }
        }
        if (
            geometry == null
                || !Boolean.TRUE.equals(geometry.nonEmpty())
                || !equalsLong(geometry.triangleCount(), model.triangleCount())
                || !validCoverageQuality(
                    coverage,
                    components,
                    verificationMode,
                    ifcOpenShellComplete,
                    recoveredIds
                )
                || propertyQuality == null
                || !Boolean.TRUE.equals(propertyQuality.complete())
                || !equalsLong(propertyQuality.recordCount(), components.size())
                || !validRelationQuality(relationQuality, relations)
                || !validImagesQuality(
                    images,
                    model.triangleCount(),
                    thumbnailEvidence,
                    previewEvidence
                )
                || !validWarnings(warnings, recoveryMode, relations)
        ) {
            throw failure(failureCode);
        }
    }

    private static GeometryQuality parseGeometryQuality(
        JsonParser parser,
        JsonToken token,
        String failureCode
    ) throws IOException {
        requireToken(token, JsonToken.START_OBJECT, failureCode);
        Boolean nonEmpty = null;
        Long triangleCount = null;
        for (JsonToken field = parser.nextToken(); field != JsonToken.END_OBJECT;
            field = parser.nextToken()) {
            requireToken(field, JsonToken.FIELD_NAME, failureCode);
            String name = parser.currentName();
            JsonToken value = parser.nextToken();
            if ("nonEmpty".equals(name)) {
                nonEmpty = currentBoolean(value, failureCode);
            } else if ("triangleCount".equals(name)) {
                triangleCount = currentIntegralLong(parser, value, failureCode);
            } else {
                consumeCurrentValue(parser, value);
            }
        }
        return new GeometryQuality(nonEmpty, triangleCount);
    }

    private static CoverageQuality parseCoverageQuality(
        JsonParser parser,
        JsonToken token,
        ComponentIndex components,
        String failureCode
    ) throws IOException {
        requireToken(token, JsonToken.START_OBJECT, failureCode);
        Boolean complete = null;
        Long sourceCount = null;
        Long expectedCount = null;
        Long mappedCount = null;
        Long excludedCount = null;
        String exclusionPolicy = null;
        Long actualExcludedCount = null;
        String evidenceSource = null;
        String verificationMode = null;
        Boolean ifcComplete = null;
        Long recoveredCount = null;
        Set<String> recoveredIds = null;
        for (JsonToken field = parser.nextToken(); field != JsonToken.END_OBJECT;
            field = parser.nextToken()) {
            requireToken(field, JsonToken.FIELD_NAME, failureCode);
            String name = parser.currentName();
            JsonToken value = parser.nextToken();
            switch (name) {
                case "complete" -> complete = currentBoolean(value, failureCode);
                case "sourceGeometryComponents" -> sourceCount =
                    currentIntegralLong(parser, value, failureCode);
                case "expectedGeometryComponents" -> expectedCount =
                    currentIntegralLong(parser, value, failureCode);
                case "mappedGeometryComponents" -> mappedCount =
                    currentIntegralLong(parser, value, failureCode);
                case "excludedNonPickableComponents" -> excludedCount =
                    currentIntegralLong(parser, value, failureCode);
                case "exclusionPolicy" -> exclusionPolicy = currentText(
                    parser,
                    value,
                    failureCode,
                    false
                );
                case "excludedComponents" -> actualExcludedCount =
                    parseExcludedComponents(
                        parser,
                        value,
                        components,
                        failureCode
                    );
                case "evidenceSource" -> evidenceSource = currentText(
                    parser,
                    value,
                    failureCode,
                    false
                );
                case "verificationMode" -> verificationMode = currentText(
                    parser,
                    value,
                    failureCode,
                    false
                );
                case "ifcOpenShellGeometryComplete" ->
                    ifcComplete = currentBoolean(value, failureCode);
                case "recoveredGeometryComponents" -> recoveredCount =
                    currentIntegralLong(parser, value, failureCode);
                case "recoveredGeometryComponentIds" -> recoveredIds =
                    parseStringSet(parser, value, failureCode);
                default -> consumeCurrentValue(parser, value);
            }
        }
        return new CoverageQuality(
            complete,
            sourceCount,
            expectedCount,
            mappedCount,
            excludedCount,
            exclusionPolicy,
            actualExcludedCount,
            evidenceSource,
            verificationMode,
            ifcComplete,
            recoveredCount,
            recoveredIds
        );
    }

    private static long parseExcludedComponents(
        JsonParser parser,
        JsonToken token,
        ComponentIndex components,
        String failureCode
    ) throws IOException {
        requireToken(token, JsonToken.START_ARRAY, failureCode);
        Set<String> excludedIds = new HashSet<>();
        for (JsonToken item = parser.nextToken(); item != JsonToken.END_ARRAY;
            item = parser.nextToken()) {
            requireToken(item, JsonToken.START_OBJECT, failureCode);
            String sourceStableId = null;
            String ifcClass = null;
            String reason = null;
            for (JsonToken field = parser.nextToken();
                field != JsonToken.END_OBJECT;
                field = parser.nextToken()) {
                requireToken(field, JsonToken.FIELD_NAME, failureCode);
                String name = parser.currentName();
                JsonToken value = parser.nextToken();
                if ("sourceStableId".equals(name)) {
                    sourceStableId = currentText(
                        parser,
                        value,
                        failureCode,
                        false
                    );
                } else if ("ifcClass".equals(name)) {
                    ifcClass = currentText(
                        parser,
                        value,
                        failureCode,
                        false
                    );
                } else if ("reason".equals(name)) {
                    reason = currentText(
                        parser,
                        value,
                        failureCode,
                        false
                    );
                } else {
                    consumeCurrentValue(parser, value);
                }
            }
            if (
                sourceStableId == null
                    || components.localIdByStableId().containsKey(sourceStableId)
                    || !excludedIds.add(sourceStableId)
                    || !"IfcOpeningElement".equals(ifcClass)
                    || !"VOID_SUBTRACTION_FEATURE".equals(reason)
            ) {
                throw failure(failureCode);
            }
        }
        return excludedIds.size();
    }

    private static PropertyQuality parsePropertyQuality(
        JsonParser parser,
        JsonToken token,
        String failureCode
    ) throws IOException {
        requireToken(token, JsonToken.START_OBJECT, failureCode);
        Boolean complete = null;
        Long recordCount = null;
        for (JsonToken field = parser.nextToken(); field != JsonToken.END_OBJECT;
            field = parser.nextToken()) {
            requireToken(field, JsonToken.FIELD_NAME, failureCode);
            String name = parser.currentName();
            JsonToken value = parser.nextToken();
            if ("complete".equals(name)) {
                complete = currentBoolean(value, failureCode);
            } else if ("recordCount".equals(name)) {
                recordCount = currentIntegralLong(parser, value, failureCode);
            } else {
                consumeCurrentValue(parser, value);
            }
        }
        return new PropertyQuality(complete, recordCount);
    }

    private static RelationQuality parseRelationQuality(
        JsonParser parser,
        JsonToken token,
        String failureCode
    ) throws IOException {
        requireToken(token, JsonToken.START_OBJECT, failureCode);
        RelationQualityBuilder values = new RelationQualityBuilder();
        for (JsonToken field = parser.nextToken(); field != JsonToken.END_OBJECT;
            field = parser.nextToken()) {
            requireToken(field, JsonToken.FIELD_NAME, failureCode);
            String name = parser.currentName();
            JsonToken value = parser.nextToken();
            switch (name) {
                case "complete" -> values.complete = currentBoolean(
                    value,
                    failureCode
                );
                case "queryable" -> values.queryable = currentBoolean(
                    value,
                    failureCode
                );
                case "assignmentComplete" -> values.assignmentComplete =
                    currentBoolean(value, failureCode);
                case "spatialRootCount" -> values.spatialRootCount =
                    currentIntegralLong(parser, value, failureCode);
                case "spatialNodeCount" -> values.spatialNodeCount =
                    currentIntegralLong(parser, value, failureCode);
                case "maxDepth" -> values.maxDepth = currentIntegralLong(
                    parser,
                    value,
                    failureCode
                );
                case "relationCount" -> values.relationCount =
                    currentIntegralLong(parser, value, failureCode);
                case "spatiallyAssignedPickableComponents" ->
                    values.assignedCount = currentIntegralLong(
                        parser,
                        value,
                        failureCode
                    );
                case "unassignedPickableComponents" ->
                    values.unassignedCount = currentIntegralLong(
                        parser,
                        value,
                        failureCode
                    );
                default -> consumeCurrentValue(parser, value);
            }
        }
        return values.build();
    }

    private static ImagesQuality parseImagesQuality(
        JsonParser parser,
        JsonToken token,
        String failureCode
    ) throws IOException {
        requireToken(token, JsonToken.START_OBJECT, failureCode);
        RenderedImageQuality thumbnail = null;
        RenderedImageQuality preview = null;
        for (JsonToken field = parser.nextToken(); field != JsonToken.END_OBJECT;
            field = parser.nextToken()) {
            requireToken(field, JsonToken.FIELD_NAME, failureCode);
            String name = parser.currentName();
            JsonToken value = parser.nextToken();
            if ("thumbnail".equals(name)) {
                thumbnail = parseRenderedImageQuality(
                    parser,
                    value,
                    failureCode
                );
            } else if ("preview".equals(name)) {
                preview = parseRenderedImageQuality(
                    parser,
                    value,
                    failureCode
                );
            } else {
                consumeCurrentValue(parser, value);
            }
        }
        return new ImagesQuality(thumbnail, preview);
    }

    private static RenderedImageQuality parseRenderedImageQuality(
        JsonParser parser,
        JsonToken token,
        String failureCode
    ) throws IOException {
        requireToken(token, JsonToken.START_OBJECT, failureCode);
        Long width = null;
        Long height = null;
        Long triangleCount = null;
        Long visiblePixels = null;
        Boolean actualSurfaceRender = null;
        for (JsonToken field = parser.nextToken(); field != JsonToken.END_OBJECT;
            field = parser.nextToken()) {
            requireToken(field, JsonToken.FIELD_NAME, failureCode);
            String name = parser.currentName();
            JsonToken value = parser.nextToken();
            switch (name) {
                case "width" -> width = currentIntegralLong(
                    parser,
                    value,
                    failureCode
                );
                case "height" -> height = currentIntegralLong(
                    parser,
                    value,
                    failureCode
                );
                case "renderedTriangleCount" -> triangleCount =
                    currentIntegralLong(parser, value, failureCode);
                case "visiblePixelCount" -> visiblePixels =
                    currentIntegralLong(parser, value, failureCode);
                case "actualFragmentsSurfaceRender" -> actualSurfaceRender =
                    currentBoolean(value, failureCode);
                default -> consumeCurrentValue(parser, value);
            }
        }
        return new RenderedImageQuality(
            width,
            height,
            triangleCount,
            visiblePixels,
            actualSurfaceRender
        );
    }

    private static Set<String> parseStringSet(
        JsonParser parser,
        JsonToken token,
        String failureCode
    ) throws IOException {
        requireToken(token, JsonToken.START_ARRAY, failureCode);
        Set<String> values = new HashSet<>();
        for (JsonToken item = parser.nextToken(); item != JsonToken.END_ARRAY;
            item = parser.nextToken()) {
            String value = currentText(
                parser,
                item,
                failureCode,
                false
            );
            if (!values.add(value)) throw failure(failureCode);
        }
        return values;
    }

    private static WarningsData parseWarnings(
        JsonParser parser,
        JsonToken token,
        String failureCode
    ) throws IOException {
        requireToken(token, JsonToken.START_ARRAY, failureCode);
        List<String> firstValues = new ArrayList<>(2);
        long count = 0L;
        for (JsonToken item = parser.nextToken(); item != JsonToken.END_ARRAY;
            item = parser.nextToken()) {
            String value = currentText(
                parser,
                item,
                failureCode,
                false
            );
            if (firstValues.size() < 2) firstValues.add(value);
            count++;
        }
        return new WarningsData(List.copyOf(firstValues), count);
    }

    private static boolean validCoverageQuality(
        CoverageQuality coverage,
        ComponentIndex components,
        String verificationMode,
        boolean ifcComplete,
        Set<String> recoveredIds
    ) {
        if (coverage == null || coverage.recoveredIds() == null) return false;
        String evidenceSource = recoveredIds.isEmpty()
            ? "IFCOPENSHELL"
            : "IFCOPENSHELL_PLUS_FRAGMENTS";
        return Boolean.TRUE.equals(coverage.complete())
            && equalsLong(coverage.expectedCount(), components.size())
            && equalsLong(coverage.mappedCount(), components.size())
            && "IFC_VOID_FEATURES_V1".equals(coverage.exclusionPolicy())
            && verificationMode.equals(coverage.verificationMode())
            && Boolean.valueOf(ifcComplete).equals(coverage.ifcComplete())
            && equalsLong(coverage.recoveredCount(), recoveredIds.size())
            && evidenceSource.equals(coverage.evidenceSource())
            && coverage.recoveredIds().equals(recoveredIds)
            && coverage.actualExcludedCount() != null
            && equalsLong(
                coverage.excludedCount(),
                coverage.actualExcludedCount()
            )
            && equalsLong(
                coverage.sourceCount(),
                components.size() + coverage.actualExcludedCount()
            );
    }

    private static boolean validRelationQuality(
        RelationQuality quality,
        RelationSummary summary
    ) {
        return quality != null
            && Boolean.TRUE.equals(quality.complete())
            && Boolean.TRUE.equals(quality.queryable())
            && Boolean.valueOf(summary.unassignedPickableComponents() == 0)
                .equals(quality.assignmentComplete())
            && equalsLong(quality.spatialRootCount(), summary.spatialRootCount())
            && equalsLong(quality.spatialNodeCount(), summary.spatialNodeCount())
            && equalsLong(quality.maxDepth(), summary.maxDepth())
            && equalsLong(quality.relationCount(), summary.relationCount())
            && equalsLong(
                quality.assignedCount(),
                summary.assignedPickableComponents()
            )
            && equalsLong(
                quality.unassignedCount(),
                summary.unassignedPickableComponents()
            );
    }

    private static boolean validImagesQuality(
        ImagesQuality images,
        long triangleCount,
        ImageEvidence thumbnailEvidence,
        ImageEvidence previewEvidence
    ) {
        return images != null
            && validRenderedImageQuality(
                images.thumbnail(),
                512,
                512,
                triangleCount,
                thumbnailEvidence
            )
            && validRenderedImageQuality(
                images.preview(),
                1600,
                900,
                triangleCount,
                previewEvidence
            )
            && Boolean.TRUE.equals(
                images.preview().actualFragmentsSurfaceRender()
            );
    }

    private static boolean validRenderedImageQuality(
        RenderedImageQuality image,
        long width,
        long height,
        long triangleCount,
        ImageEvidence evidence
    ) {
        return image != null
            && evidence != null
            && evidence.width() == width
            && evidence.height() == height
            && equalsLong(image.width(), width)
            && equalsLong(image.height(), height)
            && equalsLong(image.triangleCount(), triangleCount)
            && equalsLong(image.visiblePixels(), evidence.foregroundPixels());
    }

    private static boolean validWarnings(
        WarningsData warnings,
        boolean recoveryMode,
        RelationSummary relations
    ) {
        if (warnings == null) return false;
        List<String> expected = new ArrayList<>(2);
        if (recoveryMode) {
            expected.add("IFCOPENSHELL_GEOMETRY_RECOVERED_BY_FRAGMENTS");
        }
        if (relations.unassignedPickableComponents() > 0) {
            expected.add("UNASSIGNED_SPATIAL_COMPONENTS");
        }
        return warnings.count() == expected.size()
            && warnings.firstValues().equals(expected);
    }

    private static boolean currentBoolean(
        JsonToken token,
        String failureCode
    ) {
        if (token == JsonToken.VALUE_TRUE) return true;
        if (token == JsonToken.VALUE_FALSE) return false;
        throw failure(failureCode);
    }

    private static long currentIntegralLong(
        JsonParser parser,
        JsonToken token,
        String failureCode
    ) throws IOException {
        if (token != JsonToken.VALUE_NUMBER_INT) throw failure(failureCode);
        java.math.BigInteger value = parser.getBigIntegerValue();
        if (
            value.compareTo(java.math.BigInteger.valueOf(Long.MIN_VALUE)) < 0
                || value.compareTo(java.math.BigInteger.valueOf(Long.MAX_VALUE)) > 0
        ) {
            throw failure(failureCode);
        }
        return value.longValue();
    }

    private static boolean equalsLong(Long actual, long expected) {
        return actual != null && actual == expected;
    }

    private static void requireToken(
        JsonToken actual,
        JsonToken expected,
        String failureCode
    ) {
        if (actual != expected) throw failure(failureCode);
    }

    private static String currentText(
        JsonParser parser,
        JsonToken token,
        String failureCode,
        boolean nullable
    ) throws IOException {
        if (nullable && token == JsonToken.VALUE_NULL) return null;
        if (token != JsonToken.VALUE_STRING) throw failure(failureCode);
        String value = parser.getText().trim();
        if (!nullable && value.isEmpty()) throw failure(failureCode);
        return value.isEmpty() ? null : value;
    }

    private static long currentSafeInteger(
        JsonParser parser,
        JsonToken token,
        boolean allowZero,
        String failureCode
    ) throws IOException {
        if (token != JsonToken.VALUE_NUMBER_INT) throw failure(failureCode);
        java.math.BigInteger value = parser.getBigIntegerValue();
        if (
            value.signum() < (allowZero ? 0 : 1)
                || value.compareTo(
                    java.math.BigInteger.valueOf(9_007_199_254_740_991L)
                ) > 0
        ) {
            throw failure(failureCode);
        }
        return value.longValue();
    }

    private static String currentNullableNonBlankText(
        JsonParser parser,
        JsonToken token,
        String failureCode
    ) throws IOException {
        if (token == JsonToken.VALUE_NULL) return null;
        return currentText(parser, token, failureCode, false);
    }

    private static void consumeCurrentValue(
        JsonParser parser,
        JsonToken token
    ) throws IOException {
        if (token != JsonToken.START_OBJECT && token != JsonToken.START_ARRAY) {
            return;
        }
        int depth = 1;
        while (depth > 0) {
            JsonToken next = parser.nextToken();
            if (next == null) throw failure("BIM_LW_JSON_INVALID");
            if (next == JsonToken.START_OBJECT || next == JsonToken.START_ARRAY) {
                depth++;
            } else if (
                next == JsonToken.END_OBJECT || next == JsonToken.END_ARRAY
            ) {
                depth--;
            }
        }
    }

    private static ComponentProjectionSeed buildProjectionSeed(
        String artifactSetDigest,
        Map<BimArtifactPayloadSlot, PayloadEvidence> evidence,
        Map<Long, ComponentIdentity> components,
        Map<Long, PropertyProjection> properties,
        Map<Long, SpatialProjection> spatialMetadata
    ) {
        java.util.List<ComponentProjectionSeed.Component> rows = components.values()
            .stream()
            .sorted(java.util.Comparator.comparingLong(ComponentIdentity::localId))
            .map(component -> {
                PropertyProjection property = properties.get(component.localId());
                SpatialProjection spatial = spatialMetadata.get(component.localId());
                String name = firstNonNull(
                    property == null ? null : property.name(),
                    spatial == null ? null : spatial.name(),
                    component.ifcClass()
                );
                return new ComponentProjectionSeed.Component(
                    component.localId(),
                    component.sourceStableId(),
                    name,
                    component.ifcClass(),
                    property == null ? null : property.type(),
                    spatial == null ? null : spatial.floor(),
                    spatial == null ? null : spatial.parentComponentLocalId()
                );
            })
            .toList();
        return new ComponentProjectionSeed(
            artifactSetDigest,
            new ComponentProjectionSeed.PayloadDigests(
                evidence.get(BimArtifactPayloadSlot.COMPONENT_INDEX).checksum(),
                evidence.get(BimArtifactPayloadSlot.PROPERTIES).checksum(),
                evidence.get(BimArtifactPayloadSlot.RELATIONS).checksum()
            ),
            rows
        );
    }

    private static void verifyFragmentsSemantics(
        FragmentsProbeResult probe,
        Map<Long, ComponentIdentity> componentIndex,
        ModelSummary metadata
    ) {
        if (
            probe.components().size() != componentIndex.size()
                || probe.components().stream().anyMatch(component ->
                    !component.equals(componentIndex.get(component.localId()))
                )
                || probe.triangleCount() != metadata.triangleCount()
                || !boundsEqual(probe.bounds(), metadata.bounds())
        ) {
            throw failure("BIM_LW_FRAGMENTS_SEMANTIC_MISMATCH");
        }
    }

    private static FragmentsSummary probeAndVerifyFragments(
        FragmentsSnapshot snapshot,
        FragmentsProbe probe,
        Map<Long, ComponentIdentity> componentIndex,
        ModelSummary metadata
    ) {
        FragmentsProbeResult result = probeFragments(snapshot, probe);
        verifyFragmentsSemantics(result, componentIndex, metadata);
        return new FragmentsSummary(result.triangleCount(), result.bounds());
    }

    private static boolean boundsEqual(Bounds left, Bounds right) {
        return vectorEqual(left.minimum(), right.minimum())
            && vectorEqual(left.maximum(), right.maximum());
    }

    private static boolean vectorEqual(Vector3 left, Vector3 right) {
        return close(left.x(), right.x())
            && close(left.y(), right.y())
            && close(left.z(), right.z());
    }

    private static boolean close(double left, double right) {
        double scale = Math.max(1D, Math.max(Math.abs(left), Math.abs(right)));
        return Double.isFinite(left)
            && Double.isFinite(right)
            && Math.abs(left - right) <= scale * 1.0e-9D;
    }

    private static String firstNonNull(String... values) {
        for (String value : values) {
            if (value != null) return value;
        }
        return null;
    }

    private static FragmentsProbeResult probeFragments(
        FragmentsSnapshot snapshot,
        FragmentsProbe probe
    ) {
        try {
            FragmentsProbeResult result = Objects.requireNonNull(
                probe.inspect(snapshot),
                "fragments probe result"
            );
            if (
                result.readSizeBytes() != snapshot.sizeBytes()
                    || !result.readChecksum().equals(snapshot.checksum())
            ) {
                throw failure("BIM_LW_FRAGMENTS_SNAPSHOT_MISMATCH");
            }
            rejectSensitiveMetadata(result.metadata());
            return result;
        } catch (BimArtifactValidationException known) {
            throw known;
        } catch (Exception probeFailure) {
            throw failure("BIM_LW_FRAGMENTS_PROBE_FAILED", probeFailure);
        }
    }

    private static void rejectSensitiveMetadata(Map<String, String> metadata) {
        for (Map.Entry<String, String> entry : metadata.entrySet()) {
            if (
                FORBIDDEN_JSON_FIELDS.contains(normalizeField(entry.getKey()))
                    || sensitiveText(entry.getValue())
            ) {
                throw failure("BIM_LW_SENSITIVE_PAYLOAD_FORBIDDEN");
            }
        }
    }

    private static PayloadRead readAndHash(
        InputStream input,
        long maximum,
        boolean capture
    )
        throws IOException {
        ByteArrayOutputStream output = capture
            ? new ByteArrayOutputStream()
            : null;
        MessageDigest digest = sha256Digest();
        byte[] buffer = new byte[64 * 1024];
        long total = 0L;
        int read;
        while ((read = input.read(buffer)) != -1) {
            total += read;
            if (total > maximum) {
                throw failure("BIM_LW_PAYLOAD_SIZE_LIMIT_EXCEEDED");
            }
            digest.update(buffer, 0, read);
            if (output != null) {
                output.write(buffer, 0, read);
            }
        }
        return new PayloadRead(
            total,
            HexFormat.of().formatHex(digest.digest()),
            output == null ? null : output.toByteArray()
        );
    }

    private static PayloadRead readAndHashToSnapshot(
        InputStream input,
        OutputStream output,
        long maximum
    ) throws IOException {
        MessageDigest digest = sha256Digest();
        byte[] buffer = new byte[64 * 1024];
        long total = 0L;
        int read;
        while ((read = input.read(buffer)) != -1) {
            total += read;
            if (total > maximum) {
                throw failure("BIM_LW_PAYLOAD_SIZE_LIMIT_EXCEEDED");
            }
            digest.update(buffer, 0, read);
            output.write(buffer, 0, read);
        }
        output.flush();
        return new PayloadRead(
            total,
            HexFormat.of().formatHex(digest.digest()),
            null
        );
    }

    private static long maximumBytes(BimArtifactPayloadSlot slot) {
        return switch (slot) {
            case FRAGMENTS_MODEL -> MAX_FRAGMENTS_BYTES;
            case THUMBNAIL_IMAGE, PREVIEW_IMAGE -> MAX_IMAGE_BYTES;
            default -> MAX_JSON_BYTES;
        };
    }

    private static String sha256(byte[] bytes) {
        return HexFormat.of().formatHex(sha256Digest().digest(bytes));
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static JsonFactory strictJsonFactory() {
        return JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder()
                .maxNestingDepth(256)
                .maxStringLength(2 * 1024 * 1024)
                .maxNumberLength(128)
                .build())
            .build();
    }

    private static BimArtifactValidationException failure(String code) {
        return new BimArtifactValidationException(code);
    }

    private static BimArtifactValidationException failure(
        String code,
        Throwable cause
    ) {
        return new BimArtifactValidationException(code, cause);
    }

    @FunctionalInterface
    public interface ManifestDigestVerifier {
        boolean verify(BimArtifactManifestV2 manifest) throws Exception;
    }

    @FunctionalInterface
    public interface PayloadReader {
        PayloadContent open(BimArtifactManifestV2.Payload payload)
            throws Exception;
    }

    @FunctionalInterface
    public interface FragmentsProbe {
        FragmentsProbeResult inspect(FragmentsSnapshot snapshot)
            throws Exception;
    }

    record JsonResourceLimits(
        long maximumTokensPerPayload,
        long maximumTotalTokens,
        long maximumTextCharactersPerPayload,
        long maximumTotalTextCharacters,
        int maximumComponents,
        int maximumPropertyRecords,
        int maximumSpatialNodes,
        int maximumRelations,
        long maximumRelationTargets
    ) {
        JsonResourceLimits(
            long maximumTotalTokens,
            long maximumTotalTextCharacters,
            int maximumComponents,
            int maximumPropertyRecords,
            int maximumSpatialNodes,
            int maximumRelations,
            long maximumRelationTargets
        ) {
            this(
                maximumTotalTokens,
                maximumTotalTokens,
                maximumTotalTextCharacters,
                maximumTotalTextCharacters,
                maximumComponents,
                maximumPropertyRecords,
                maximumSpatialNodes,
                maximumRelations,
                maximumRelationTargets
            );
        }

        JsonResourceLimits {
            if (
                maximumTokensPerPayload <= 0L
                    || maximumTotalTokens <= 0L
                    || maximumTextCharactersPerPayload <= 0L
                    || maximumTotalTextCharacters <= 0L
                    || maximumComponents <= 0
                    || maximumPropertyRecords <= 0
                    || maximumSpatialNodes <= 0
                    || maximumRelations <= 0
                    || maximumRelationTargets <= 0L
            ) {
                throw new IllegalArgumentException(
                    "JSON resource limits must be positive"
                );
            }
        }

        private long maximumTokensFor(BimArtifactPayloadSlot slot) {
            return Math.min(maximumTokensPerPayload, switch (slot) {
                case COMPONENT_INDEX -> MAX_COMPONENT_INDEX_JSON_TOKENS;
                case PROPERTIES -> MAX_PROPERTIES_JSON_TOKENS;
                case RELATIONS -> MAX_RELATIONS_JSON_TOKENS;
                case MODEL_METADATA -> MAX_MODEL_METADATA_JSON_TOKENS;
                case QUALITY_REPORT -> MAX_QUALITY_REPORT_JSON_TOKENS;
                default -> throw new IllegalArgumentException(
                    "slot is not JSON: " + slot
                );
            });
        }

        private long maximumTextCharactersFor(BimArtifactPayloadSlot slot) {
            return Math.min(maximumTextCharactersPerPayload, switch (slot) {
                case COMPONENT_INDEX ->
                    MAX_COMPONENT_INDEX_JSON_TEXT_CHARACTERS;
                case PROPERTIES -> MAX_PROPERTIES_JSON_TEXT_CHARACTERS;
                case RELATIONS -> MAX_RELATIONS_JSON_TEXT_CHARACTERS;
                case MODEL_METADATA -> MAX_MODEL_METADATA_JSON_TEXT_CHARACTERS;
                case QUALITY_REPORT -> MAX_QUALITY_REPORT_JSON_TEXT_CHARACTERS;
                default -> throw new IllegalArgumentException(
                    "slot is not JSON: " + slot
                );
            });
        }
    }

    public record ExpectedTarget(
        BimArtifactManifestV2.Binding binding,
        BimArtifactManifestV2.Source source,
        BimArtifactManifestV2.Converter converter,
        String configHash
    ) {
        public ExpectedTarget {
            binding = Objects.requireNonNull(binding, "binding");
            source = Objects.requireNonNull(source, "source");
            converter = Objects.requireNonNull(converter, "converter");
            configHash = Objects.requireNonNull(configHash, "configHash");
        }
    }

    public record PayloadContent(InputStream inputStream, String mimeType) {
        public PayloadContent {
            inputStream = Objects.requireNonNull(inputStream, "inputStream");
            mimeType = Objects.requireNonNull(mimeType, "mimeType");
        }
    }

    public record PayloadEvidence(
        String checksum,
        long sizeBytes,
        String mimeType
    ) {
        public PayloadEvidence {
            checksum = Objects.requireNonNull(checksum, "checksum");
            mimeType = Objects.requireNonNull(mimeType, "mimeType");
        }
    }

    public record FragmentsSnapshot(
        Path path,
        String checksum,
        long sizeBytes
    ) {
        public FragmentsSnapshot {
            path = Objects.requireNonNull(path, "path").toAbsolutePath();
            checksum = Objects.requireNonNull(checksum, "checksum");
            if (sizeBytes < 0L) {
                throw new IllegalArgumentException("sizeBytes must be non-negative");
            }
        }
    }

    public record ComponentIdentity(
        long localId,
        String sourceStableId,
        String ifcClass
    ) {
        public ComponentIdentity {
            sourceStableId = Objects.requireNonNull(
                sourceStableId,
                "sourceStableId"
            );
            ifcClass = Objects.requireNonNull(ifcClass, "ifcClass");
        }
    }

    public record Vector3(double x, double y, double z) {
    }

    public record Bounds(Vector3 minimum, Vector3 maximum) {
        public Bounds {
            minimum = Objects.requireNonNull(minimum, "minimum");
            maximum = Objects.requireNonNull(maximum, "maximum");
        }
    }

    public record FragmentsProbeResult(
        Set<ComponentIdentity> components,
        long triangleCount,
        Bounds bounds,
        String readChecksum,
        long readSizeBytes,
        Map<String, String> metadata
    ) {
        public FragmentsProbeResult {
            components = Set.copyOf(components);
            bounds = Objects.requireNonNull(bounds, "bounds");
            readChecksum = Objects.requireNonNull(
                readChecksum,
                "readChecksum"
            );
            metadata = Map.copyOf(metadata);
        }
    }

    public static final class ValidationResult {

        private final String artifactSetDigest;
        private final int componentCount;
        private final long triangleCount;
        private final Bounds bounds;
        private final Map<BimArtifactPayloadSlot, PayloadEvidence> payloads;
        private final ComponentProjectionSeed projectionSeed;

        private ValidationResult(
            String artifactSetDigest,
            int componentCount,
            long triangleCount,
            Bounds bounds,
            Map<BimArtifactPayloadSlot, PayloadEvidence> payloads,
            ComponentProjectionSeed projectionSeed
        ) {
            this.artifactSetDigest = Objects.requireNonNull(
                artifactSetDigest,
                "artifactSetDigest"
            );
            this.componentCount = componentCount;
            this.triangleCount = triangleCount;
            this.bounds = Objects.requireNonNull(bounds, "bounds");
            this.payloads = Map.copyOf(payloads);
            this.projectionSeed = Objects.requireNonNull(
                projectionSeed,
                "projectionSeed"
            );
        }

        public String artifactSetDigest() {
            return artifactSetDigest;
        }

        public int componentCount() {
            return componentCount;
        }

        public long triangleCount() {
            return triangleCount;
        }

        public Bounds bounds() {
            return bounds;
        }

        public Map<BimArtifactPayloadSlot, PayloadEvidence> payloads() {
            return payloads;
        }

        public ComponentProjectionSeed projectionSeed() {
            return projectionSeed;
        }
    }

    private record VerifiedPayload(PayloadEvidence evidence, byte[] bytes) {
    }

    private record VerifiedJson<T>(PayloadEvidence evidence, T value) {
    }

    private record ComponentIndex(
        Map<Long, ComponentIdentity> byLocalId,
        Map<String, Long> localIdByStableId
    ) {
        private int size() {
            return byLocalId.size();
        }

        private void releaseStableIdIndex() {
            localIdByStableId.clear();
        }
    }

    private record ParsedProperty(
        long localId,
        String sourceStableId,
        PropertyProjection projection
    ) {
    }

    private static final class SpatialAccumulator {

        private final List<SpatialNodeRecord> nodes = new ArrayList<>();
        private final Set<Long> localIds = new HashSet<>();
        private int rootCount;
        private int maxDepth;
    }

    private record SpatialNodeRecord(
        long localId,
        String sourceStableId,
        String ifcClass,
        String name,
        int parentIndex
    ) {
    }

    private record GeometryQuality(Boolean nonEmpty, Long triangleCount) {
    }

    private record CoverageQuality(
        Boolean complete,
        Long sourceCount,
        Long expectedCount,
        Long mappedCount,
        Long excludedCount,
        String exclusionPolicy,
        Long actualExcludedCount,
        String evidenceSource,
        String verificationMode,
        Boolean ifcComplete,
        Long recoveredCount,
        Set<String> recoveredIds
    ) {
    }

    private record PropertyQuality(Boolean complete, Long recordCount) {
    }

    private record RelationQuality(
        Boolean complete,
        Boolean queryable,
        Boolean assignmentComplete,
        Long spatialRootCount,
        Long spatialNodeCount,
        Long maxDepth,
        Long relationCount,
        Long assignedCount,
        Long unassignedCount
    ) {
    }

    private static final class RelationQualityBuilder {

        private Boolean complete;
        private Boolean queryable;
        private Boolean assignmentComplete;
        private Long spatialRootCount;
        private Long spatialNodeCount;
        private Long maxDepth;
        private Long relationCount;
        private Long assignedCount;
        private Long unassignedCount;

        private RelationQuality build() {
            return new RelationQuality(
                complete,
                queryable,
                assignmentComplete,
                spatialRootCount,
                spatialNodeCount,
                maxDepth,
                relationCount,
                assignedCount,
                unassignedCount
            );
        }
    }

    private record ImagesQuality(
        RenderedImageQuality thumbnail,
        RenderedImageQuality preview
    ) {
    }

    private record RenderedImageQuality(
        Long width,
        Long height,
        Long triangleCount,
        Long visiblePixels,
        Boolean actualFragmentsSurfaceRender
    ) {
    }

    private record WarningsData(List<String> firstValues, long count) {
    }

    private record FragmentsSnapshotLease(
        FragmentsSnapshot snapshot,
        PayloadEvidence evidence
    ) {
    }

    private record FragmentsSummary(long triangleCount, Bounds bounds) {
    }

    private record ImageEvidence(
        int width,
        int height,
        long foregroundPixels
    ) {
    }

    private record PayloadRead(
        long sizeBytes,
        String checksum,
        byte[] capturedBytes
    ) {
    }

    @FunctionalInterface
    private interface JsonValidator<T> {
        T validate(JsonParser parser) throws IOException;
    }

    private static final class JsonPackageBudget {

        private final long maximum;
        private final long maximumTextCharacters;
        private long consumed;
        private long consumedTextCharacters;

        private JsonPackageBudget(
            long maximum,
            long maximumTextCharacters
        ) {
            this.maximum = maximum;
            this.maximumTextCharacters = maximumTextCharacters;
        }

        private void consume() {
            if (consumed >= maximum) {
                throw failure("BIM_LW_JSON_RESOURCE_LIMIT_EXCEEDED");
            }
            consumed++;
        }

        private void consumeText(long characters) {
            if (
                characters < 0L
                    || characters > maximumTextCharacters - consumedTextCharacters
            ) {
                throw failure("BIM_LW_JSON_RESOURCE_LIMIT_EXCEEDED");
            }
            consumedTextCharacters += characters;
        }
    }

    private static final class JsonTokenBudget {

        private final JsonPackageBudget packageBudget;
        private final long maximum;
        private final long maximumTextCharacters;
        private long consumed;
        private long consumedTextCharacters;

        private JsonTokenBudget(
            JsonPackageBudget packageBudget,
            long maximum,
            long maximumTextCharacters
        ) {
            this.packageBudget = Objects.requireNonNull(
                packageBudget,
                "packageBudget"
            );
            this.maximum = maximum;
            this.maximumTextCharacters = maximumTextCharacters;
        }

        private void consume() {
            if (consumed >= maximum) {
                throw failure("BIM_LW_JSON_RESOURCE_LIMIT_EXCEEDED");
            }
            packageBudget.consume();
            consumed++;
        }

        private void consumeText(long characters) {
            if (
                characters < 0L
                    || characters > maximumTextCharacters - consumedTextCharacters
            ) {
                throw failure("BIM_LW_JSON_RESOURCE_LIMIT_EXCEEDED");
            }
            packageBudget.consumeText(characters);
            consumedTextCharacters += characters;
        }
    }

    private static final class BudgetedSensitiveJsonParser
        extends JsonParserDelegate {

        private final JsonTokenBudget budget;
        private final BimArtifactPayloadSlot slot;
        private final JsonResourceLimits limits;
        private final ArrayDeque<JsonContainer> containers = new ArrayDeque<>();
        private String pendingFieldName;
        private long componentCount;
        private long propertyRecordCount;
        private long spatialNodeCount;
        private long relationCount;
        private long relationTargetCount;

        private BudgetedSensitiveJsonParser(
            JsonParser delegate,
            JsonTokenBudget budget,
            BimArtifactPayloadSlot slot,
            JsonResourceLimits limits
        ) {
            super(delegate);
            this.budget = Objects.requireNonNull(budget, "budget");
            this.slot = Objects.requireNonNull(slot, "slot");
            this.limits = Objects.requireNonNull(limits, "limits");
        }

        @Override
        public JsonToken nextToken() throws IOException {
            JsonToken token = super.nextToken();
            if (token == null) return null;
            budget.consume();
            if (token == JsonToken.FIELD_NAME || token == JsonToken.VALUE_STRING) {
                budget.consumeText(getTextLength());
            }
            if (
                token == JsonToken.FIELD_NAME
                    && FORBIDDEN_JSON_FIELDS.contains(
                        normalizeField(currentName())
                    )
            ) {
                throw failure("BIM_LW_SENSITIVE_PAYLOAD_FORBIDDEN");
            }
            if (token == JsonToken.VALUE_STRING && sensitiveText(getText())) {
                throw failure("BIM_LW_SENSITIVE_PAYLOAD_FORBIDDEN");
            }
            enforceStructuralBudgets(token);
            return token;
        }

        private void enforceStructuralBudgets(JsonToken token)
            throws IOException {
            if (token == JsonToken.FIELD_NAME) {
                pendingFieldName = currentName();
                return;
            }
            JsonContainer parent = containers.peekLast();
            if (token == JsonToken.START_OBJECT) {
                countArrayObject(parent);
                containers.addLast(new JsonContainer(false, pendingFieldName));
                pendingFieldName = null;
                return;
            }
            if (token == JsonToken.START_ARRAY) {
                containers.addLast(new JsonContainer(true, pendingFieldName));
                pendingFieldName = null;
                return;
            }
            if (token == JsonToken.END_OBJECT || token == JsonToken.END_ARRAY) {
                if (!containers.isEmpty()) containers.removeLast();
                pendingFieldName = null;
                return;
            }
            if (
                slot == BimArtifactPayloadSlot.RELATIONS
                    && parent != null
                    && parent.array()
                    && "toLocalIds".equals(parent.fieldName())
            ) {
                relationTargetCount++;
                rejectAbove(
                    relationTargetCount,
                    limits.maximumRelationTargets()
                );
            }
            pendingFieldName = null;
        }

        private void countArrayObject(JsonContainer parent) {
            if (parent == null || !parent.array()) return;
            String fieldName = parent.fieldName();
            if (
                slot == BimArtifactPayloadSlot.COMPONENT_INDEX
                    && "components".equals(fieldName)
            ) {
                componentCount++;
                rejectAbove(componentCount, limits.maximumComponents());
                return;
            }
            if (
                slot == BimArtifactPayloadSlot.PROPERTIES
                    && "records".equals(fieldName)
            ) {
                propertyRecordCount++;
                rejectAbove(
                    propertyRecordCount,
                    limits.maximumPropertyRecords()
                );
                return;
            }
            if (slot != BimArtifactPayloadSlot.RELATIONS) return;
            if ("spatialTree".equals(fieldName) || "children".equals(fieldName)) {
                spatialNodeCount++;
                rejectAbove(spatialNodeCount, limits.maximumSpatialNodes());
            } else if ("relations".equals(fieldName)) {
                relationCount++;
                rejectAbove(relationCount, limits.maximumRelations());
            }
        }

        private static void rejectAbove(long actual, long maximum) {
            if (actual > maximum) {
                throw failure("BIM_LW_JSON_RESOURCE_LIMIT_EXCEEDED");
            }
        }
    }

    private record JsonContainer(boolean array, String fieldName) {
    }

    private static final class HashingBoundedInputStream
        extends FilterInputStream {

        private final long maximum;
        private final MessageDigest digest = sha256Digest();
        private long sizeBytes;
        private boolean endOfInput;
        private boolean finalized;

        private HashingBoundedInputStream(InputStream input, long maximum) {
            super(input);
            this.maximum = maximum;
        }

        @Override
        public int read() throws IOException {
            int value = super.read();
            if (value < 0) {
                endOfInput = true;
                return value;
            }
            account(1L);
            digest.update((byte) value);
            return value;
        }

        @Override
        public int read(byte[] target, int offset, int length)
            throws IOException {
            int count = super.read(target, offset, length);
            if (count < 0) {
                endOfInput = true;
                return count;
            }
            account(count);
            digest.update(target, offset, count);
            return count;
        }

        private void account(long count) {
            if (count > maximum - sizeBytes) {
                throw failure("BIM_LW_PAYLOAD_SIZE_LIMIT_EXCEEDED");
            }
            sizeBytes += count;
        }

        private long sizeBytes() {
            return sizeBytes;
        }

        private String checksum() {
            if (!endOfInput || finalized) {
                throw failure("BIM_LW_PAYLOAD_READ_FAILED");
            }
            finalized = true;
            return HexFormat.of().formatHex(digest.digest());
        }
    }

    private record PropertyProjection(String name, String type) {
    }

    private record SpatialProjection(
        String name,
        String floor,
        Long parentComponentLocalId
    ) {
    }

    private record RelationValidation(
        RelationSummary summary,
        Map<Long, SpatialProjection> spatialMetadata
    ) {
        private RelationValidation {
            summary = Objects.requireNonNull(summary, "summary");
            spatialMetadata = Objects.requireNonNull(
                spatialMetadata,
                "spatialMetadata"
            );
        }
    }

    private record RelationSummary(
        int spatialRootCount,
        int spatialNodeCount,
        int maxDepth,
        int relationCount,
        int assignedPickableComponents,
        int unassignedPickableComponents
    ) {
    }

    private record ModelSummary(
        long componentCount,
        long geometricComponentCount,
        long triangleCount,
        Bounds bounds
    ) {
    }
}
