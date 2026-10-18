package com.zhuoyu.delivery.visualization.bimlw.runtime;

import com.zhuoyu.delivery.visualization.bimlw.platform.fragments.BimFragmentsProbeResultParser;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

/** Strictly binds process success to the fixed stage protocol and manifest. */
final class BimLwRestrictedContainerResultVerifier {

    static final int MAX_MANIFEST_BYTES = 4 * 1024 * 1024;
    private static final Set<String> IFC_STDOUT_FIELDS = Set.of(
        "status",
        "profile",
        "manifest"
    );
    private static final Set<String> FRAGMENTS_STDOUT_FIELDS = Set.of(
        "manifestPath",
        "publicationState",
        "readyForBimView"
    );
    private static final Set<String> FAILURE_STDOUT_FIELDS = Set.of(
        "status",
        "errorCode",
        "message"
    );
    private static final Set<String> IFC_TYPED_FAILURE_CODES = Set.of(
        "ARTIFACT_SET_EXISTS",
        "IFC_EXTERNAL_REFERENCE_FORBIDDEN",
        "IFC_EXTERNAL_SCAN_FAILED",
        "IFC_GEOMETRY_EMPTY",
        "IFC_GEOMETRY_INVALID",
        "IFC_GEOMETRY_LIMIT_EXCEEDED",
        "IFC_GLOBAL_ID_DUPLICATE",
        "IFC_GLOBAL_ID_INVALID",
        "IFC_HEADER_INVALID",
        "IFC_PARSE_FAILED",
        "IFC_PRODUCT_LIMIT_EXCEEDED",
        "IFC_PROJECT_INVALID",
        "IFC_SNAPSHOT_ANALYSIS_MISMATCH",
        "IFC_SNAPSHOT_CHANGED",
        "IFC_SNAPSHOT_DIRECTORY_INVALID",
        "IFC_SNAPSHOT_SOURCE_CHANGED",
        "IFC_SNAPSHOT_SOURCE_INVALID",
        "IFC_SNAPSHOT_SOURCE_LIMIT",
        "IFC_SNAPSHOT_WRITE_FAILED",
        "IFC_SOURCE_CHANGED",
        "IFC_SOURCE_TOO_LARGE",
        "IFC_SOURCE_UNSAFE",
        "IFC_UNITS_INVALID",
        "WORKER_BUILD_ID_MISMATCH",
        "WORKER_BUILD_NOT_IMMUTABLE",
        "WORKER_CREDENTIALS_FORBIDDEN",
        "WORKER_IMAGE_BUILD_ID_MISSING",
        "WORKER_INPUT_REJECTED"
    );
    private static final Set<String> FRAGMENTS_TYPED_FAILURE_CODES = Set.of(
        "WORKER_INPUT_REJECTED",
        "CANDIDATE_INTEGRITY_REJECTED",
        "CANDIDATE_OUTPUT_REJECTED"
    );
    private static final ObjectMapper JSON = strictMapper();

    private BimLwRestrictedContainerResultVerifier() {
    }

    static void verify(
        BimLwRestrictedContainerCommand command,
        byte[] stdout
    ) {
        try {
            if (
                command.stage()
                    == BimLwRestrictedContainerStage.FRAGMENTS_PROBE
            ) {
                if (stdout.length != 0) throw invalidFailure(command);
                verifyProbeResult(command);
                return;
            }
            JsonNode result = JSON.readTree(stdout);
            if (command.stage() == BimLwRestrictedContainerStage.IFC_EVIDENCE) {
                requireExactFields(result, IFC_STDOUT_FIELDS, command);
                if (
                    !"SUCCEEDED".equals(exactText(result.get("status")))
                        || !"IFC_OPEN_SHELL_ANALYSIS_V1".equals(
                            exactText(result.get("profile"))
                        )
                        || !command.expectedStdoutManifest().equals(
                            exactText(result.get("manifest"))
                        )
                ) {
                    throw integrityFailure(command);
                }
            } else {
                requireExactFields(result, FRAGMENTS_STDOUT_FIELDS, command);
                JsonNode ready = result.get("readyForBimView");
                if (
                    !command.expectedStdoutManifest().equals(
                        exactText(result.get("manifestPath"))
                    )
                        || !"CANDIDATE_UNBOUND".equals(
                            exactText(result.get("publicationState"))
                        )
                        || ready == null
                        || !ready.isBoolean()
                        || ready.booleanValue()
                ) {
                    throw integrityFailure(command);
                }
            }
            verifyManifest(command);
        } catch (BimLwRestrictedContainerRuntimeException known) {
            throw known;
        } catch (Exception ignored) {
            throw invalidFailure(command);
        }
    }

    static BimLwRestrictedContainerRuntimeException classifyFailure(
        BimLwRestrictedContainerCommand command,
        int exitCode,
        byte[] stdout
    ) {
        if (exitCode != 2) {
            return processFailure(command);
        }
        try {
            JsonNode result = JSON.readTree(stdout);
            if (result == null || !result.isObject()) {
                return processFailure(command);
            }
            Set<String> fields = new HashSet<>();
            Iterator<String> names = result.fieldNames();
            while (names.hasNext()) fields.add(names.next());
            String status = exactText(result.get("status"));
            String errorCode = exactText(result.get("errorCode"));
            String message = exactText(result.get("message"));
            Set<String> allowedCodes =
                command.stage() == BimLwRestrictedContainerStage.IFC_EVIDENCE
                    ? IFC_TYPED_FAILURE_CODES
                    : FRAGMENTS_TYPED_FAILURE_CODES;
            if (
                !fields.equals(FAILURE_STDOUT_FIELDS)
                    || !"FAILED".equals(status)
                    || !allowedCodes.contains(errorCode)
                    || message == null
            ) {
                return processFailure(command);
            }
            return new BimLwRestrictedContainerRuntimeException(
                command.stage().errorCode(errorCode)
            );
        } catch (Exception ignored) {
            return processFailure(command);
        }
    }

    private static void verifyManifest(
        BimLwRestrictedContainerCommand command
    ) {
        try {
            BasicFileAttributes before = Files.readAttributes(
                command.manifestPath(),
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (
                !before.isRegularFile()
                    || before.isSymbolicLink()
                    || before.size() <= 0L
                    || before.size() > MAX_MANIFEST_BYTES
            ) {
                throw invalidFailure(command);
            }
            byte[] bytes;
            try (InputStream input = Files.newInputStream(
                command.manifestPath(),
                StandardOpenOption.READ,
                LinkOption.NOFOLLOW_LINKS
            )) {
                bytes = readBounded(input, command);
            }
            BasicFileAttributes after = Files.readAttributes(
                command.manifestPath(),
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (
                !after.isRegularFile()
                    || after.isSymbolicLink()
                    || before.size() != after.size()
                    || !java.util.Objects.equals(
                        before.fileKey(),
                        after.fileKey()
                    )
            ) {
                throw invalidFailure(command);
            }
            JsonNode manifest = JSON.readTree(bytes);
            JsonNode converter = manifest == null
                ? null
                : manifest.get("converter");
            JsonNode ready = manifest == null
                ? null
                : manifest.get("readyForBimView");
            if (command.stage() == BimLwRestrictedContainerStage.IFC_EVIDENCE) {
                if (
                    manifest == null
                        || !manifest.isObject()
                        || !"bim-lw-ifc-analysis/1".equals(
                            exactText(manifest.get("manifestSchemaVersion"))
                        )
                        || !"IFC_OPEN_SHELL_ANALYSIS_V1".equals(
                            exactText(manifest.get("profile"))
                        )
                        || !"IFC_ANALYSIS".equals(
                            exactText(manifest.get("stage"))
                        )
                        || !"CANDIDATE_UNBOUND".equals(
                            exactText(manifest.get("publicationState"))
                        )
                        || ready == null
                        || !ready.isBoolean()
                        || ready.booleanValue()
                        || converter == null
                        || !converter.isObject()
                        || !command.workerIdentity().bakedWorkerBuildId().equals(
                            exactText(converter.get("workerBuildId"))
                        )
                ) {
                    throw integrityFailure(command);
                }
                return;
            }
            if (
                manifest == null
                    || !manifest.isObject()
                    || !"bim-lw-artifact-set/1".equals(
                        exactText(manifest.get("manifestSchemaVersion"))
                    )
                    || !"BIM_VIEW".equals(
                        exactText(manifest.get("profile"))
                    )
                    || !"CANDIDATE_UNBOUND".equals(
                        exactText(manifest.get("publicationState"))
                    )
                    || ready == null
                    || !ready.isBoolean()
                    || ready.booleanValue()
                    || converter == null
                    || !converter.isObject()
                    || !command.workerIdentity().bakedWorkerBuildId().equals(
                        exactText(converter.get("workerBuildId"))
                    )
            ) {
                throw integrityFailure(command);
            }
        } catch (BimLwRestrictedContainerRuntimeException known) {
            throw known;
        } catch (Exception ignored) {
            throw invalidFailure(command);
        }
    }

    private static void verifyProbeResult(
        BimLwRestrictedContainerCommand command
    ) {
        try {
            BasicFileAttributes before = Files.readAttributes(
                command.manifestPath(),
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (
                !before.isRegularFile()
                    || before.isSymbolicLink()
                    || before.size() <= 0L
                    || before.size() > BimFragmentsProbeResultParser.MAX_RESULT_BYTES
            ) throw invalidFailure(command);
            BasicFileAttributes after = Files.readAttributes(
                command.manifestPath(),
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (
                before.size() != after.size()
                    || !java.util.Objects.equals(before.fileKey(), after.fileKey())
            ) throw invalidFailure(command);
        } catch (BimLwRestrictedContainerRuntimeException known) {
            throw known;
        } catch (Exception ignored) {
            throw invalidFailure(command);
        }
    }

    private static byte[] readBounded(
        InputStream input,
        BimLwRestrictedContainerCommand command
    ) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        int total = 0;
        while ((read = input.read(buffer)) != -1) {
            total = Math.addExact(total, read);
            if (total > MAX_MANIFEST_BYTES) {
                throw invalidFailure(command);
            }
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }

    private static void requireExactFields(
        JsonNode object,
        Set<String> expected,
        BimLwRestrictedContainerCommand command
    ) {
        if (object == null || !object.isObject()) {
            throw invalidFailure(command);
        }
        Set<String> fields = new HashSet<>();
        Iterator<String> names = object.fieldNames();
        while (names.hasNext()) fields.add(names.next());
        if (!fields.equals(expected)) throw invalidFailure(command);
    }

    private static String exactText(JsonNode node) {
        if (node == null || !node.isTextual()) return null;
        String value = node.textValue();
        if (
            value == null
                || value.isBlank()
                || !value.equals(value.trim())
                || value.indexOf('\0') >= 0
                || value.indexOf('\n') >= 0
                || value.indexOf('\r') >= 0
        ) return null;
        return value;
    }

    private static ObjectMapper strictMapper() {
        JsonFactory factory = JsonFactory.builder()
            .streamReadConstraints(
                StreamReadConstraints.builder()
                    .maxNestingDepth(32)
                    .maxStringLength(MAX_MANIFEST_BYTES)
                    .maxNumberLength(128)
                    .build()
            )
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();
        return new ObjectMapper(factory)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    private static BimLwRestrictedContainerRuntimeException invalidFailure(
        BimLwRestrictedContainerCommand command
    ) {
        return new BimLwRestrictedContainerRuntimeException(
            command.stage().errorCode("RESULT_INVALID")
        );
    }

    private static BimLwRestrictedContainerRuntimeException integrityFailure(
        BimLwRestrictedContainerCommand command
    ) {
        return new BimLwRestrictedContainerRuntimeException(
            command.stage().errorCode("INTEGRITY_MISMATCH")
        );
    }

    private static BimLwRestrictedContainerRuntimeException processFailure(
        BimLwRestrictedContainerCommand command
    ) {
        return new BimLwRestrictedContainerRuntimeException(
            command.stage().errorCode("PROCESS_FAILED")
        );
    }
}
