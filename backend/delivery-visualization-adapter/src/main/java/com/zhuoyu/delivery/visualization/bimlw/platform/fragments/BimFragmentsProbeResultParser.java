package com.zhuoyu.delivery.visualization.bimlw.platform.fragments;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Strict, bounded parser for {@code bim-lw-fragments-probe/1}. */
public final class BimFragmentsProbeResultParser {

    public static final int MAX_RESULT_BYTES = 128 * 1024 * 1024;
    static final int MAX_COMPONENTS = 1_000_000;
    private static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L;
    private static final Pattern SHA256 = Pattern.compile("^[a-f0-9]{64}$");
    private static final Pattern WORKER_BUILD = Pattern.compile("^sha256:[a-f0-9]{64}$");
    private static final Pattern IFC_CLASS = Pattern.compile(
        "^[A-Za-z][A-Za-z0-9_]{0,255}$"
    );
    private static final Pattern CONTROL_CHARACTER = Pattern.compile(
        "[\\x00-\\x1f\\x7f]"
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
    private static final Set<String> SENSITIVE_URL_QUERY_FIELDS = Set.of(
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
    private static final Set<String> ROOT_FIELDS = Set.of(
        "schemaVersion",
        "workerBuildId",
        "input",
        "safeMetadataEvidence",
        "components",
        "triangleCount",
        "bounds"
    );
    private static final ObjectMapper JSON = strictMapper();

    public BimFragmentsProbeResult parse(
        byte[] bytes,
        String expectedSha256,
        long expectedSizeBytes,
        String expectedWorkerBuildId
    ) {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_RESULT_BYTES) {
            throw failure("BIM_LW_FRAGMENTS_PROBE_RESULT_LIMIT");
        }
        try {
            JsonNode root = JSON.readTree(bytes);
            requireObjectFields(root, ROOT_FIELDS);
            String schema = exactText(root.get("schemaVersion"));
            String workerBuildId = exactText(root.get("workerBuildId"));
            if (
                !"bim-lw-fragments-probe/1".equals(schema)
                    || !WORKER_BUILD.matcher(workerBuildId).matches()
                    || !workerBuildId.equals(expectedWorkerBuildId)
            ) {
                throw failure("BIM_LW_FRAGMENTS_PROBE_INTEGRITY_MISMATCH");
            }

            JsonNode input = root.get("input");
            requireObjectFields(input, Set.of("sha256", "sizeBytes"));
            String sha256 = exactText(input.get("sha256"));
            long sizeBytes = positiveSafeInteger(input.get("sizeBytes"));
            if (
                !SHA256.matcher(sha256).matches()
                    || !sha256.equals(expectedSha256)
                    || sizeBytes != expectedSizeBytes
            ) {
                throw failure("BIM_LW_FRAGMENTS_PROBE_INTEGRITY_MISMATCH");
            }

            JsonNode safe = root.get("safeMetadataEvidence");
            requireObjectFields(
                safe,
                Set.of("schemaVersion", "scanned", "violations")
            );
            if (
                !"bim-lw-safe-metadata-evidence/1".equals(
                    exactText(safe.get("schemaVersion"))
                )
                    || safe.get("scanned") == null
                    || !safe.get("scanned").isBoolean()
                    || !safe.get("scanned").booleanValue()
                    || nonNegativeSafeInteger(safe.get("violations")) != 0L
            ) {
                throw failure("BIM_LW_FRAGMENTS_PROBE_METADATA_UNSAFE");
            }

            List<BimFragmentsProbeResult.ComponentIdentity> components =
                parseComponents(root.get("components"));
            long triangleCount = positiveSafeInteger(root.get("triangleCount"));
            BimFragmentsProbeResult.Bounds bounds = parseBounds(root.get("bounds"));
            return new BimFragmentsProbeResult(
                schema,
                workerBuildId,
                sha256,
                sizeBytes,
                true,
                components,
                triangleCount,
                bounds
            );
        } catch (BimFragmentsProbeException known) {
            throw known;
        } catch (Exception ignored) {
            throw failure("BIM_LW_FRAGMENTS_PROBE_RESULT_INVALID");
        }
    }

    private static List<BimFragmentsProbeResult.ComponentIdentity> parseComponents(
        JsonNode node
    ) {
        if (
            node == null
                || !node.isArray()
                || node.isEmpty()
                || node.size() > MAX_COMPONENTS
        ) {
            throw failure("BIM_LW_FRAGMENTS_PROBE_RESULT_INVALID");
        }
        List<BimFragmentsProbeResult.ComponentIdentity> components =
            new ArrayList<>(node.size());
        Set<Long> localIds = new HashSet<>();
        Set<String> stableIds = new HashSet<>();
        for (JsonNode component : node) {
            requireObjectFields(
                component,
                Set.of("localId", "sourceStableId", "ifcClass")
            );
            long localId = positiveSafeInteger(component.get("localId"));
            String stableId = exactText(component.get("sourceStableId"));
            String ifcClass = exactText(component.get("ifcClass"));
            if (
                stableId.isBlank()
                    || ifcClass.isBlank()
                    || stableId.length() > 4096
                    || CONTROL_CHARACTER.matcher(stableId).find()
                    || sensitiveComponentText(stableId)
                    || !IFC_CLASS.matcher(ifcClass).matches()
                    || !localIds.add(localId)
                    || !stableIds.add(stableId)
            ) {
                throw failure("BIM_LW_FRAGMENTS_PROBE_RESULT_INVALID");
            }
            components.add(
                new BimFragmentsProbeResult.ComponentIdentity(
                    localId,
                    stableId,
                    ifcClass
                )
            );
        }
        return List.copyOf(components);
    }

    private static boolean sensitiveComponentText(String value) {
        String text = value.trim();
        String lower = text.toLowerCase(Locale.ROOT);
        return EMBEDDED_WINDOWS_ABSOLUTE_PATH.matcher(text).find()
            || EMBEDDED_UNC_PATH.matcher(text).find()
            || EMBEDDED_UNIX_ABSOLUTE_PATH.matcher(text).find()
            || lower.contains("file://")
            || lower.contains("s3://")
            || lower.contains("minio://")
            || lower.contains("nas://")
            || lower.startsWith("bearer ")
            || text.contains("-----BEGIN PRIVATE KEY-----")
            || containsSensitiveHttpUrl(text);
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
        if (lower.substring(0, authorityLimit).contains("@")) return true;
        String authority = lower.substring(lower.indexOf("//") + 2, authorityLimit);
        int portSeparator = authority.lastIndexOf(':');
        if (portSeparator >= 0) authority = authority.substring(0, portSeparator);
        if (
            authority.contains("storage")
                || authority.contains("minio")
                || authority.equals("s3")
                || authority.startsWith("s3.")
                || authority.contains("object")
                || authority.contains("bucket")
        ) return true;
        String path = authorityEnd < 0
            ? ""
            : lower.substring(authorityEnd, queryStart < 0 ? lower.length() : queryStart);
        if (
            path.matches(
                ".*(?:^|/)(?:storage|minio|s3|objects?|buckets?)(?:/|$).*"
            )
        ) {
            return true;
        }
        if (queryStart < 0 || queryStart == text.length() - 1) return false;
        String query;
        try {
            query = URLDecoder.decode(text.substring(queryStart + 1), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException malformed) {
            return true;
        }
        for (String pair : query.split("[&;]")) {
            int separator = pair.indexOf('=');
            String rawName = separator < 0 ? pair : pair.substring(0, separator);
            if (SENSITIVE_URL_QUERY_FIELDS.contains(normalizeField(rawName))) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeField(String fieldName) {
        StringBuilder normalized = new StringBuilder(fieldName.length());
        fieldName.toLowerCase(Locale.ROOT).chars()
            .filter(Character::isLetterOrDigit)
            .forEach(normalized::appendCodePoint);
        return normalized.toString();
    }

    private static BimFragmentsProbeResult.Bounds parseBounds(JsonNode node) {
        requireObjectFields(node, Set.of("minimum", "maximum"));
        BimFragmentsProbeResult.Vector3 minimum = vector(node.get("minimum"));
        BimFragmentsProbeResult.Vector3 maximum = vector(node.get("maximum"));
        if (
            minimum.x() >= maximum.x()
                || minimum.y() >= maximum.y()
                || minimum.z() >= maximum.z()
        ) {
            throw failure("BIM_LW_FRAGMENTS_PROBE_RESULT_INVALID");
        }
        return new BimFragmentsProbeResult.Bounds(minimum, maximum);
    }

    private static BimFragmentsProbeResult.Vector3 vector(JsonNode node) {
        if (node == null || !node.isArray() || node.size() != 3) {
            throw failure("BIM_LW_FRAGMENTS_PROBE_RESULT_INVALID");
        }
        double[] vector = new double[3];
        for (int index = 0; index < 3; index++) {
            JsonNode coordinate = node.get(index);
            if (coordinate == null || !coordinate.isNumber()) {
                throw failure("BIM_LW_FRAGMENTS_PROBE_RESULT_INVALID");
            }
            vector[index] = coordinate.doubleValue();
            if (!Double.isFinite(vector[index])) {
                throw failure("BIM_LW_FRAGMENTS_PROBE_RESULT_INVALID");
            }
        }
        return new BimFragmentsProbeResult.Vector3(
            vector[0],
            vector[1],
            vector[2]
        );
    }

    private static void requireObjectFields(JsonNode node, Set<String> expected) {
        if (node == null || !node.isObject()) {
            throw failure("BIM_LW_FRAGMENTS_PROBE_RESULT_INVALID");
        }
        Set<String> actual = new LinkedHashSet<>();
        Iterator<String> names = node.fieldNames();
        names.forEachRemaining(actual::add);
        if (!actual.equals(expected)) {
            throw failure("BIM_LW_FRAGMENTS_PROBE_RESULT_INVALID");
        }
    }

    private static String exactText(JsonNode node) {
        if (node == null || !node.isTextual()) {
            throw failure("BIM_LW_FRAGMENTS_PROBE_RESULT_INVALID");
        }
        String value = node.textValue();
        if (!value.equals(value.trim())) {
            throw failure("BIM_LW_FRAGMENTS_PROBE_RESULT_INVALID");
        }
        return value;
    }

    private static long positiveSafeInteger(JsonNode node) {
        long value = nonNegativeSafeInteger(node);
        if (value == 0L) {
            throw failure("BIM_LW_FRAGMENTS_PROBE_RESULT_INVALID");
        }
        return value;
    }

    private static long nonNegativeSafeInteger(JsonNode node) {
        if (
            node == null
                || !node.isIntegralNumber()
                || !node.canConvertToLong()
                || node.longValue() < 0L
                || node.longValue() > MAX_SAFE_INTEGER
        ) {
            throw failure("BIM_LW_FRAGMENTS_PROBE_RESULT_INVALID");
        }
        return node.longValue();
    }

    private static ObjectMapper strictMapper() {
        JsonFactory factory = JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(
                StreamReadConstraints.builder()
                    .maxNestingDepth(32)
                    .maxStringLength(4096)
                    .maxNumberLength(128)
                    .build()
            )
            .build();
        return new ObjectMapper(factory)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    private static BimFragmentsProbeException failure(String code) {
        return new BimFragmentsProbeException(code);
    }
}
