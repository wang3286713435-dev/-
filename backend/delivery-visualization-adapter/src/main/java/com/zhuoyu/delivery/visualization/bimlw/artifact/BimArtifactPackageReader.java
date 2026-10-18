package com.zhuoyu.delivery.visualization.bimlw.artifact;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.shared.contract.bimlw.BimProfile;
import com.zhuoyu.delivery.visualization.bimlw.domain.ArtifactSetPolicy;
import com.zhuoyu.delivery.visualization.bimlw.domain.BimOutputSlot;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

public final class BimArtifactPackageReader {

    private static final String SCHEMA = "bim-lw-artifact-set/1";
    private static final String CANDIDATE_STATE = "CANDIDATE_UNBOUND";
    private static final long MAX_MANIFEST_BYTES = 1024 * 1024;
    private static final long MAX_TOTAL_ARTIFACT_BYTES = 1024L * 1024 * 1024;
    private static final long MAX_FRAGMENTS_BYTES = 768L * 1024 * 1024;
    private static final long MAX_JSON_BYTES = 128L * 1024 * 1024;
    private static final long MAX_IMAGE_BYTES = 32L * 1024 * 1024;
    private static final Pattern SHA_256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern WORKER_BUILD_ID = Pattern.compile("sha256:[0-9a-f]{64}");
    private static final Pattern SAFE_VERSION = Pattern.compile("[A-Za-z0-9._+-]{1,128}");
    private static final Map<BimOutputSlot, ArtifactContract> ARTIFACTS =
        artifactContracts();
    private static final ObjectMapper JSON = strictObjectMapper();

    public VerifiedBimArtifactPackage readAndVerify(
        Path packageRoot,
        BimArtifactExpectedSource expectedSource
    ) {
        Objects.requireNonNull(packageRoot, "packageRoot");
        Objects.requireNonNull(expectedSource, "expectedSource");
        Path root = requireRealDirectory(packageRoot);
        try (DirectoryStream<Path> opened = Files.newDirectoryStream(root)) {
            PackageDirectory directory = packageDirectory(root, opened);
            VerifiedManifest manifest = readManifest(directory);
            return verifyManifest(directory, manifest, expectedSource);
        } catch (BimArtifactPackageVerificationException error) {
            throw error;
        } catch (IOException error) {
            throw new BimArtifactPackageVerificationException(
                "BIM_ARTIFACT_PACKAGE_READ_FAILED",
                "BIM 产物包读取失败",
                error
            );
        }
    }

    private VerifiedBimArtifactPackage verifyManifest(
        PackageDirectory directory,
        VerifiedManifest verifiedManifest,
        BimArtifactExpectedSource expectedSource
    ) throws IOException {
        JsonNode manifest = verifiedManifest.document();
        requireObject(manifest, "manifest");
        requireText(manifest, "manifestSchemaVersion", SCHEMA);
        requireText(manifest, "checksumAlgorithm", "SHA-256");
        requireText(manifest, "profile", BimProfile.BIM_VIEW.name());
        requireCandidateBinding(manifest);
        JsonNode converter = requireObject(manifest, "converter");
        String converterName = requireSafeValue(converter, "name");
        if (!"THAT_OPEN_FRAGMENTS".equals(converterName)) {
            fail("BIM_ARTIFACT_CONVERTER_INVALID", "BIM_VIEW converter 不受支持");
        }
        String converterVersion = requireVersion(converter, "version");
        String webIfcVersion = requireVersion(converter, "webIfcVersion");
        String workerBuildId = requireText(converter, "workerBuildId");
        if (!WORKER_BUILD_ID.matcher(workerBuildId).matches()) {
            fail("BIM_ARTIFACT_WORKER_BUILD_INVALID", "workerBuildId 不是不可变指纹");
        }
        JsonNode config = requireObject(manifest, "config");
        String configHash = requireSha256(config, "hash");
        JsonNode parameters = requireObject(config, "parameters");
        if (!configHash.equals(sha256(canonicalJson(parameters)))) {
            fail("BIM_ARTIFACT_CONFIG_MISMATCH", "转换配置哈希不一致");
        }
        VerifiedBimArtifactPackage.VerifiedSource source =
            verifySource(manifest, expectedSource);
        VerifiedBimArtifactPackage.VerifiedComponentCoverage coverage =
            verifyCoverage(manifest);
        List<VerifiedBimArtifactPackage.VerifiedArtifact> artifacts =
            verifyArtifacts(directory, manifest);
        return new VerifiedBimArtifactPackage(
            SCHEMA,
            BimProfile.BIM_VIEW,
            CANDIDATE_STATE,
            new VerifiedBimArtifactPackage.VerifiedManifest(
                verifiedManifest.checksum(),
                verifiedManifest.sizeBytes()
            ),
            source,
            new VerifiedBimArtifactPackage.VerifiedConverter(
                converterName,
                converterVersion,
                webIfcVersion,
                workerBuildId
            ),
            new VerifiedBimArtifactPackage.VerifiedConfig(configHash),
            coverage,
            artifacts
        );
    }

    private void requireCandidateBinding(JsonNode manifest) {
        if (!CANDIDATE_STATE.equals(requireText(manifest, "publicationState"))) {
            fail(
                "BIM_ARTIFACT_SELF_READY_FORBIDDEN",
                "Worker 候选包不得自行声明正式发布状态"
            );
        }
        if (
            !requireBoolean(manifest, "readyForThumbnail")
            || !requireBoolean(manifest, "readyForQuick3d")
            || requireBoolean(manifest, "readyForBimView")
        ) {
            fail(
                "BIM_ARTIFACT_SELF_READY_FORBIDDEN",
                "未绑定候选包不得自行声明 BIM_VIEW READY"
            );
        }
        JsonNode binding = requireObject(manifest, "binding");
        requireText(binding, "state", "UNBOUND_CANDIDATE");
        if (
            !requireNull(binding, "revisionId")
            || !requireNull(binding, "artifactSetId")
        ) {
            fail(
                "BIM_ARTIFACT_SELF_BINDING_FORBIDDEN",
                "候选包不得伪造平台 revision 或 artifactSet 绑定"
            );
        }
    }

    private VerifiedBimArtifactPackage.VerifiedSource verifySource(
        JsonNode manifest,
        BimArtifactExpectedSource expected
    ) {
        JsonNode source = requireObject(manifest, "source");
        requireText(source, "format", "IFC");
        String schema = requireSafeValue(source, "ifcSchema");
        String checksum = requireSha256(source, "checksum");
        long size = requirePositiveLong(source, "sizeBytes");
        if (!checksum.equals(expected.checksum()) || size != expected.sizeBytes()) {
            fail(
                "BIM_ARTIFACT_SOURCE_MISMATCH",
                "产物包源 IFC 与平台固化版本不一致"
            );
        }
        return new VerifiedBimArtifactPackage.VerifiedSource(
            "IFC",
            schema,
            checksum,
            size
        );
    }

    private VerifiedBimArtifactPackage.VerifiedComponentCoverage verifyCoverage(
        JsonNode manifest
    ) {
        JsonNode coverage = requireObject(manifest, "componentCoverage");
        if (!requireBoolean(coverage, "complete")) {
            fail("BIM_ARTIFACT_COVERAGE_INCOMPLETE", "BIM 构件覆盖不完整");
        }
        long source = requireNonNegativeLong(coverage, "sourceGeometryComponents");
        long expected = requirePositiveLong(coverage, "expectedGeometryComponents");
        long mapped = requireNonNegativeLong(coverage, "mappedGeometryComponents");
        long excluded = requireNonNegativeLong(
            coverage,
            "excludedNonPickableComponents"
        );
        JsonNode excludedComponents = coverage.get("excludedComponents");
        if (
            !excludedComponents.isArray()
            || excludedComponents.size() != excluded
            || source < excluded
            || source - excluded != expected
            || mapped != expected
        ) {
            fail("BIM_ARTIFACT_COVERAGE_INVALID", "BIM 构件覆盖计数不一致");
        }
        String exclusionPolicy = requireText(coverage, "exclusionPolicy");
        String evidenceSource = requireText(coverage, "evidenceSource");
        return new VerifiedBimArtifactPackage.VerifiedComponentCoverage(
            true,
            source,
            expected,
            mapped,
            excluded,
            exclusionPolicy,
            evidenceSource
        );
    }

    private List<VerifiedBimArtifactPackage.VerifiedArtifact> verifyArtifacts(
        PackageDirectory directory,
        JsonNode manifest
    ) throws IOException {
        JsonNode entries = manifest.get("artifacts");
        if (entries == null || !entries.isArray() || entries.size() != ARTIFACTS.size()) {
            fail("BIM_ARTIFACT_SLOT_SET_INVALID", "BIM_VIEW 必须包含精确八个业务产物");
        }
        List<BimOutputSlot> slots = new ArrayList<>();
        List<VerifiedBimArtifactPackage.VerifiedArtifact> verified = new ArrayList<>();
        Set<String> paths = new HashSet<>();
        long totalBytes = 0;
        for (JsonNode entry : entries) {
            if (!entry.isObject()) {
                fail(
                    "BIM_ARTIFACT_MANIFEST_INVALID",
                    "artifact 必须是 JSON object"
                );
            }
            BimOutputSlot slot = parseSlot(requireText(entry, "slot"));
            ArtifactContract contract = ARTIFACTS.get(slot);
            if (contract == null) {
                fail("BIM_ARTIFACT_SLOT_SET_INVALID", "BIM_VIEW 包含未知业务产物");
            }
            String relativePath = requireSafeArtifactPath(
                requireText(entry, "path"),
                contract.path()
            );
            String mimeType = requireText(entry, "mimeType");
            if (!contract.mimeType().equals(mimeType)) {
                fail("BIM_ARTIFACT_MIME_INVALID", "BIM 产物 MIME 不符合槽位契约");
            }
            String checksum = requireSha256(entry, "checksum");
            long size = requirePositiveLong(entry, "sizeBytes");
            if (!paths.add(relativePath)) {
                fail("BIM_ARTIFACT_PATH_DUPLICATE", "BIM 产物路径重复");
            }
            slots.add(slot);
            totalBytes = addSize(totalBytes, size);
            verifyArtifactFile(
                directory,
                relativePath,
                size,
                checksum,
                contract.maxBytes()
            );
            verified.add(new VerifiedBimArtifactPackage.VerifiedArtifact(
                slot,
                relativePath,
                mimeType,
                checksum,
                size
            ));
        }
        try {
            ArtifactSetPolicy.requireReady(BimProfile.BIM_VIEW, slots);
        } catch (IllegalArgumentException error) {
            throw new BimArtifactPackageVerificationException(
                "BIM_ARTIFACT_SLOT_SET_INVALID",
                "BIM_VIEW 业务产物槽位不完整或重复",
                error
            );
        }
        return List.copyOf(verified);
    }

    private VerifiedManifest readManifest(PackageDirectory directory)
        throws IOException {
        byte[] content = readSmallFile(
            directory,
            Path.of("manifest.json"),
            MAX_MANIFEST_BYTES
        );
        try {
            JsonNode manifest = JSON.readTree(content);
            if (manifest == null) {
                fail("BIM_ARTIFACT_MANIFEST_INVALID", "BIM manifest 为空");
            }
            return new VerifiedManifest(
                manifest,
                sha256(content),
                content.length
            );
        } catch (BimArtifactPackageVerificationException error) {
            throw error;
        } catch (IOException error) {
            throw new BimArtifactPackageVerificationException(
                "BIM_ARTIFACT_MANIFEST_INVALID",
                "BIM manifest JSON 无效",
                error
            );
        }
    }

    private record VerifiedManifest(
        JsonNode document,
        String checksum,
        long sizeBytes
    ) {
    }

    private byte[] readSmallFile(
        PackageDirectory directory,
        Path relative,
        long maximum
    ) throws IOException {
        StableFile before = requireRegularFile(directory, relative);
        if (before.size() < 1 || before.size() > maximum) {
            fail("BIM_ARTIFACT_MANIFEST_LIMIT", "BIM manifest 大小超过限制");
        }
        try (SeekableByteChannel channel = openNoFollow(directory, relative)) {
            if (channel.size() != before.size()) {
                changed();
            }
            ByteArrayOutputStream output = new ByteArrayOutputStream(
                Math.toIntExact(before.size())
            );
            ByteBuffer buffer = ByteBuffer.allocate(64 * 1024);
            long read = 0;
            int count;
            while ((count = channel.read(buffer)) != -1) {
                if (count == 0) {
                    continue;
                }
                buffer.flip();
                read += buffer.remaining();
                if (read > before.size() || read > maximum) {
                    changed();
                }
                output.write(buffer.array(), 0, buffer.remaining());
                buffer.clear();
            }
            if (read != before.size() || channel.size() != before.size()) {
                changed();
            }
            requireStable(directory, relative, before);
            return output.toByteArray();
        }
    }

    private void verifyArtifactFile(
        PackageDirectory directory,
        String relativePath,
        long expectedSize,
        String expectedChecksum,
        long maximum
    ) throws IOException {
        Path relative = Path.of(relativePath);
        StableFile before = requireRegularFile(directory, relative);
        if (
            before.size() != expectedSize
            || expectedSize > maximum
            || expectedSize > MAX_TOTAL_ARTIFACT_BYTES
        ) {
            fail("BIM_ARTIFACT_SIZE_MISMATCH", "BIM 产物大小不一致或超过限制");
        }
        MessageDigest digest = sha256Digest();
        try (SeekableByteChannel channel = openNoFollow(directory, relative)) {
            if (channel.size() != expectedSize) {
                changed();
            }
            ByteBuffer buffer = ByteBuffer.allocate(64 * 1024);
            long read = 0;
            int count;
            while ((count = channel.read(buffer)) != -1) {
                if (count == 0) {
                    continue;
                }
                buffer.flip();
                read += buffer.remaining();
                if (read > expectedSize || read > maximum) {
                    changed();
                }
                digest.update(buffer);
                buffer.clear();
            }
            if (
                read != expectedSize
                || channel.size() != expectedSize
                || !expectedChecksum.equals(HexFormat.of().formatHex(digest.digest()))
            ) {
                fail("BIM_ARTIFACT_CONTENT_MISMATCH", "BIM 产物内容校验失败");
            }
            requireStable(directory, relative, before);
        }
    }

    private SeekableByteChannel openNoFollow(
        PackageDirectory directory,
        Path relative
    ) throws IOException {
        return directory.open(relative);
    }

    private StableFile requireRegularFile(
        PackageDirectory directory,
        Path relative
    ) throws IOException {
        BasicFileAttributes attributes = directory.attributes(relative);
        if (!attributes.isRegularFile() || attributes.isSymbolicLink()) {
            fail("BIM_ARTIFACT_FILE_UNSAFE", "BIM 产物必须是普通文件且不得为链接");
        }
        return StableFile.from(attributes);
    }

    private void requireStable(
        PackageDirectory directory,
        Path relative,
        StableFile expected
    ) throws IOException {
        StableFile current = requireRegularFile(directory, relative);
        if (!expected.equals(current)) {
            changed();
        }
    }

    private static Path requireRealDirectory(Path packageRoot) {
        try {
            BasicFileAttributes attributes = Files.readAttributes(
                packageRoot,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (!attributes.isDirectory() || attributes.isSymbolicLink()) {
                fail("BIM_ARTIFACT_ROOT_UNSAFE", "BIM 产物包目录不得为链接");
            }
            return packageRoot.toRealPath();
        } catch (BimArtifactPackageVerificationException error) {
            throw error;
        } catch (IOException error) {
            throw new BimArtifactPackageVerificationException(
                "BIM_ARTIFACT_ROOT_INVALID",
                "BIM 产物包目录不可读取",
                error
            );
        }
    }

    private static PackageDirectory packageDirectory(
        Path root,
        DirectoryStream<Path> opened
    ) {
        if (opened instanceof SecureDirectoryStream<?> secure) {
            @SuppressWarnings("unchecked")
            SecureDirectoryStream<Path> typed =
                (SecureDirectoryStream<Path>) secure;
            return new SecurePackageDirectory(typed);
        }
        return new RootedPackageDirectory(root);
    }

    private static String requireSafeArtifactPath(String value, String fixedPath) {
        if (
            !value.equals(fixedPath)
            || value.contains("\\")
            || value.contains("://")
            || value.contains(":")
        ) {
            fail("BIM_ARTIFACT_PATH_UNSAFE", "BIM 产物路径不符合固定相对路径契约");
        }
        Path relative;
        try {
            relative = Path.of(value);
        } catch (RuntimeException error) {
            throw new BimArtifactPackageVerificationException(
                "BIM_ARTIFACT_PATH_UNSAFE",
                "BIM 产物路径无效",
                error
            );
        }
        if (
            relative.isAbsolute()
            || relative.getNameCount() != 1
            || !relative.normalize().equals(relative)
            || "manifest.json".equals(value)
        ) {
            fail("BIM_ARTIFACT_PATH_UNSAFE", "BIM 产物路径必须是安全相对路径");
        }
        return value;
    }

    private static BimOutputSlot parseSlot(String value) {
        try {
            return BimOutputSlot.valueOf(value);
        } catch (IllegalArgumentException error) {
            throw new BimArtifactPackageVerificationException(
                "BIM_ARTIFACT_SLOT_SET_INVALID",
                "BIM_VIEW 包含未知业务产物",
                error
            );
        }
    }

    private static long addSize(long total, long size) {
        try {
            long result = Math.addExact(total, size);
            if (result > MAX_TOTAL_ARTIFACT_BYTES) {
                fail("BIM_ARTIFACT_TOTAL_LIMIT", "BIM 产物包总体积超过限制");
            }
            return result;
        } catch (ArithmeticException error) {
            throw new BimArtifactPackageVerificationException(
                "BIM_ARTIFACT_TOTAL_LIMIT",
                "BIM 产物包总体积超过限制",
                error
            );
        }
    }

    private static JsonNode requireObject(JsonNode parent, String field) {
        JsonNode value = "manifest".equals(field) ? parent : parent.get(field);
        if (value == null || !value.isObject()) {
            fail("BIM_ARTIFACT_MANIFEST_INVALID", field + " 必须是 JSON object");
        }
        return value;
    }

    private static String requireText(JsonNode parent, String field) {
        JsonNode value = parent.get(field);
        if (value == null || !value.isTextual() || value.textValue().isBlank()) {
            fail("BIM_ARTIFACT_MANIFEST_INVALID", field + " 必须是非空字符串");
        }
        return value.textValue();
    }

    private static void requireText(JsonNode parent, String field, String expected) {
        if (!expected.equals(requireText(parent, field))) {
            fail("BIM_ARTIFACT_MANIFEST_INVALID", field + " 不符合契约");
        }
    }

    private static boolean requireBoolean(JsonNode parent, String field) {
        JsonNode value = parent.get(field);
        if (value == null || !value.isBoolean()) {
            fail("BIM_ARTIFACT_MANIFEST_INVALID", field + " 必须是 boolean");
        }
        return value.booleanValue();
    }

    private static boolean requireNull(JsonNode parent, String field) {
        JsonNode value = parent.get(field);
        return value != null && value.isNull();
    }

    private static long requirePositiveLong(JsonNode parent, String field) {
        long value = requireNonNegativeLong(parent, field);
        if (value < 1) {
            fail("BIM_ARTIFACT_MANIFEST_INVALID", field + " 必须为正整数");
        }
        return value;
    }

    private static long requireNonNegativeLong(JsonNode parent, String field) {
        JsonNode value = parent.get(field);
        if (
            value == null
            || !value.isIntegralNumber()
            || !value.canConvertToLong()
            || value.longValue() < 0
        ) {
            fail("BIM_ARTIFACT_MANIFEST_INVALID", field + " 必须为非负整数");
        }
        return value.longValue();
    }

    private static String requireSha256(JsonNode parent, String field) {
        String value = requireText(parent, field);
        if (!SHA_256.matcher(value).matches()) {
            fail("BIM_ARTIFACT_MANIFEST_INVALID", field + " 必须为 SHA-256");
        }
        return value;
    }

    private static String requireSafeValue(JsonNode parent, String field) {
        String value = requireText(parent, field);
        if (!SAFE_VERSION.matcher(value).matches()) {
            fail("BIM_ARTIFACT_MANIFEST_INVALID", field + " 包含不安全字符");
        }
        return value;
    }

    private static String requireVersion(JsonNode parent, String field) {
        return requireSafeValue(parent, field);
    }

    private static byte[] canonicalJson(JsonNode node) {
        StringBuilder output = new StringBuilder();
        appendCanonicalJson(node, output, 0);
        output.append('\n');
        return output.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static void appendCanonicalJson(
        JsonNode node,
        StringBuilder output,
        int depth
    ) {
        if (node.isObject()) {
            List<Map.Entry<String, JsonNode>> fields = new ArrayList<>();
            node.fields().forEachRemaining(fields::add);
            fields.sort(Map.Entry.comparingByKey(Comparator.naturalOrder()));
            if (fields.isEmpty()) {
                output.append("{}");
                return;
            }
            output.append("{\n");
            for (int index = 0; index < fields.size(); index++) {
                Map.Entry<String, JsonNode> field = fields.get(index);
                indent(output, depth + 1);
                output.append(quote(field.getKey())).append(": ");
                appendCanonicalJson(field.getValue(), output, depth + 1);
                output.append(index + 1 == fields.size() ? '\n' : ",\n");
            }
            indent(output, depth);
            output.append('}');
            return;
        }
        if (node.isArray()) {
            if (node.isEmpty()) {
                output.append("[]");
                return;
            }
            output.append("[\n");
            for (int index = 0; index < node.size(); index++) {
                indent(output, depth + 1);
                appendCanonicalJson(node.get(index), output, depth + 1);
                output.append(index + 1 == node.size() ? '\n' : ",\n");
            }
            indent(output, depth);
            output.append(']');
            return;
        }
        output.append(node.toString());
    }

    private static String quote(String value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void indent(StringBuilder output, int depth) {
        output.append("  ".repeat(depth));
    }

    private static String sha256(byte[] content) {
        return HexFormat.of().formatHex(sha256Digest().digest(content));
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static ObjectMapper strictObjectMapper() {
        JsonFactory factory = JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder()
                .maxNestingDepth(64)
                .maxStringLength(16 * 1024)
                .maxNumberLength(64)
                .build())
            .build();
        return new ObjectMapper(factory)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    private static Map<BimOutputSlot, ArtifactContract> artifactContracts() {
        EnumMap<BimOutputSlot, ArtifactContract> contracts =
            new EnumMap<>(BimOutputSlot.class);
        contracts.put(BimOutputSlot.FRAGMENTS_MODEL, new ArtifactContract(
            "model.frag",
            "application/vnd.zhuoyu.bim.fragments",
            MAX_FRAGMENTS_BYTES
        ));
        for (BimOutputSlot slot : List.of(
            BimOutputSlot.PROPERTIES,
            BimOutputSlot.RELATIONS,
            BimOutputSlot.COMPONENT_INDEX,
            BimOutputSlot.MODEL_METADATA,
            BimOutputSlot.QUALITY_REPORT
        )) {
            contracts.put(slot, new ArtifactContract(
                switch (slot) {
                    case PROPERTIES -> "properties.json";
                    case RELATIONS -> "relations.json";
                    case COMPONENT_INDEX -> "component-index.json";
                    case MODEL_METADATA -> "model-metadata.json";
                    case QUALITY_REPORT -> "quality-report.json";
                    default -> throw new IllegalStateException();
                },
                "application/json",
                MAX_JSON_BYTES
            ));
        }
        contracts.put(BimOutputSlot.THUMBNAIL_IMAGE, new ArtifactContract(
            "thumbnail.png", "image/png", MAX_IMAGE_BYTES
        ));
        contracts.put(BimOutputSlot.PREVIEW_IMAGE, new ArtifactContract(
            "preview.png", "image/png", MAX_IMAGE_BYTES
        ));
        return Map.copyOf(contracts);
    }

    private static void changed() {
        fail("BIM_ARTIFACT_FILE_CHANGED", "BIM 产物在校验期间发生变化");
    }

    private static void fail(String code, String message) {
        throw new BimArtifactPackageVerificationException(code, message);
    }

    private record ArtifactContract(String path, String mimeType, long maxBytes) {
    }

    private interface PackageDirectory {

        BasicFileAttributes attributes(Path relative) throws IOException;

        SeekableByteChannel open(Path relative) throws IOException;
    }

    private record SecurePackageDirectory(
        SecureDirectoryStream<Path> directory
    ) implements PackageDirectory {

        @Override
        public BasicFileAttributes attributes(Path relative) throws IOException {
            BasicFileAttributeView view = directory.getFileAttributeView(
                relative,
                BasicFileAttributeView.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (view == null) {
                fail("BIM_ARTIFACT_FILE_MISSING", "BIM 产物不存在");
            }
            return view.readAttributes();
        }

        @Override
        public SeekableByteChannel open(Path relative) throws IOException {
            return directory.newByteChannel(relative, readNoFollowOptions());
        }
    }

    private record RootedPackageDirectory(Path root) implements PackageDirectory {

        @Override
        public BasicFileAttributes attributes(Path relative) throws IOException {
            return Files.readAttributes(
                resolve(relative),
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
        }

        @Override
        public SeekableByteChannel open(Path relative) throws IOException {
            return Files.newByteChannel(resolve(relative), readNoFollowOptions());
        }

        private Path resolve(Path relative) {
            if (
                relative.isAbsolute()
                || relative.getNameCount() != 1
                || !relative.normalize().equals(relative)
            ) {
                fail("BIM_ARTIFACT_PATH_UNSAFE", "BIM 产物路径必须是安全相对路径");
            }
            return root.resolve(relative);
        }
    }

    private static Set<OpenOption> readNoFollowOptions() {
        return Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
    }

    private record StableFile(
        Object fileKey,
        long size,
        FileTime lastModified
    ) {
        static StableFile from(BasicFileAttributes attributes) {
            if (attributes.fileKey() == null) {
                fail(
                    "BIM_ARTIFACT_FILE_IDENTITY_UNAVAILABLE",
                    "当前文件系统不能提供稳定文件身份"
                );
            }
            return new StableFile(
                attributes.fileKey(),
                attributes.size(),
                attributes.lastModifiedTime()
            );
        }
    }
}
