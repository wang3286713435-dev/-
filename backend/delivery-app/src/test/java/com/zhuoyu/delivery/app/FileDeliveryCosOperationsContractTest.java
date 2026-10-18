package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileDeliveryCosOperationsContractTest {

    @Test
    void addsExtractCodeKeyAtomicallyWithoutRewritingExistingConfiguration(
        @TempDir Path directory
    ) throws Exception {
        Path root = Path.of("..").toAbsolutePath().normalize().getParent();
        Path config = directory.resolve("file-delivery-cos.properties");
        String original = """
            delivery.file-delivery.enabled=true
            delivery.file-delivery.worker-enabled=true
            delivery.file-delivery.cos.enabled=true
            delivery.file-delivery.public-base-url=https://download.zhuoyusmart.top
            delivery.file-delivery.share-secret=existing-share-secret
            delivery.file-delivery.cos.region=ap-guangzhou
            delivery.file-delivery.cos.bucket=private-example-123456
            delivery.file-delivery.cos.prefix=datahub-file-delivery
            delivery.file-delivery.cos.secret-id=existing-secret-id
            delivery.file-delivery.cos.secret-key=existing-secret-key
            """;
        Files.writeString(config, original);
        Files.setPosixFilePermissions(config, PosixFilePermissions.fromString("rw-------"));

        ProcessBuilder builder = new ProcessBuilder(
            "bash",
            root.resolve("scripts/dev/configure-file-delivery-cos.sh").toString(),
            "--ensure-extract-code-key",
            "v1"
        ).redirectErrorStream(true);
        builder.environment().put("FILE_DELIVERY_COS_CONFIG", config.toString());
        Process process = builder.start();
        process.getOutputStream().close();
        String output = new String(process.getInputStream().readAllBytes());
        assertThat(process.waitFor()).isZero();
        String once = Files.readString(config);
        assertThat(once)
            .startsWith(original)
            .contains("delivery.file-delivery.extract-code-encryption.active-key-version=v1")
            .containsPattern("delivery\\.file-delivery\\.extract-code-encryption\\.keys\\.v1=[0-9a-f]{64}")
            .contains("delivery.file-delivery.share-secret=existing-share-secret")
            .contains("delivery.file-delivery.cos.secret-key=existing-secret-key");
        assertThat(output)
            .contains("EXTRACT_CODE_ENCRYPTION=READY")
            .doesNotContainPattern("[0-9a-f]{64}");
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(config)))
            .isEqualTo("rw-------");

        ProcessBuilder secondBuilder = new ProcessBuilder(
            "bash",
            root.resolve("scripts/dev/configure-file-delivery-cos.sh").toString(),
            "--ensure-extract-code-key",
            "v1"
        ).redirectErrorStream(true);
        secondBuilder.environment().put("FILE_DELIVERY_COS_CONFIG", config.toString());
        Process second = secondBuilder.start();
        second.getOutputStream().close();
        assertThat(second.waitFor()).isZero();
        assertThat(Files.readString(config)).isEqualTo(once);

        String partial = original
            + "delivery.file-delivery.extract-code-encryption.active-key-version=v1\n";
        Files.writeString(config, partial);
        Process inconsistent = secondBuilder.start();
        inconsistent.getOutputStream().close();
        assertThat(inconsistent.waitFor()).isEqualTo(2);
        assertThat(Files.readString(config)).isEqualTo(partial);
    }

    @Test
    void keepsHeadBucketOutsidePrefixConditionsAndGrantsHeadObject() throws Exception {
        Path root = Path.of("..").toAbsolutePath().normalize().getParent();
        Process process = new ProcessBuilder(
            "bash",
            root.resolve("scripts/dev/render-file-delivery-cos-cam-policy.sh").toString(),
            "ap-guangzhou",
            "cos-datahub-1410265976",
            "datahub-file-delivery"
        ).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes());
        assertThat(process.waitFor()).isZero();
        Map<String, Object> policy = new ObjectMapper().readValue(
            output,
            new TypeReference<>() { }
        );
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> statements = (List<Map<String, Object>>) policy.get("statement");

        Map<String, Object> headBucket = statements.stream()
            .filter(statement -> ((List<?>) statement.get("action"))
                .contains("name/cos:HeadBucket"))
            .findFirst()
            .orElseThrow();
        assertThat(headBucket).doesNotContainKey("condition");
        @SuppressWarnings("unchecked")
        List<String> headBucketActions = (List<String>) headBucket.get("action");
        assertThat(headBucketActions)
            .containsExactly("name/cos:HeadBucket");
        List<String> allActions = statements.stream()
            .flatMap(statement -> ((List<?>) statement.get("action")).stream())
            .map(String::valueOf)
            .toList();
        assertThat(allActions)
            .contains("name/cos:HeadObject");
    }

    @Test
    void freezesSdkOnlyLeastPrivilegeAndPrivateConfigurationRunbook() throws Exception {
        Path root = Path.of("..").toAbsolutePath().normalize().getParent();
        String configure = Files.readString(root.resolve(
            "scripts/dev/configure-file-delivery-cos.sh"
        ));
        String cam = Files.readString(root.resolve(
            "scripts/dev/render-file-delivery-cos-cam-policy.sh"
        ));
        String example = Files.readString(root.resolve(
            "config/file-delivery-cos.properties.example"
        ));
        String runbook = Files.readString(root.resolve(
            "docs/operations/file-delivery-cos-cache.md"
        ));

        assertThat(configure)
            .contains("chmod 600")
            .contains("read -r -s")
            .contains("delivery.file-delivery.max-concurrent-files=1")
            .contains("delivery.file-delivery.max-concurrent-parts=2")
            .contains("delivery.file-delivery.max-in-flight-bytes=67108864")
            .contains("delivery.file-delivery.max-bytes-per-second=0")
            .contains("delivery.file-delivery.extract-code-encryption.active-key-version=v1")
            .contains("delivery.file-delivery.extract-code-encryption.keys.v1=")
            .doesNotContain("SecretKey=")
            .doesNotContain("QcloudCOSFullAccess");
        assertThat(cam)
            .contains("name/cos:GetObject")
            .contains("name/cos:DeleteObject")
            .contains("name/cos:InitiateMultipartUpload")
            .contains("name/cos:UploadPart")
            .contains("name/cos:ListParts")
            .contains("name/cos:CompleteMultipartUpload")
            .contains("name/cos:AbortMultipartUpload")
            .doesNotContain("name/cos:PutObject")
            .doesNotContain("QcloudCOSFullAccess")
            .doesNotContain("resource\": \"*\"");
        assertThat(example)
            .contains("delivery.file-delivery.enabled=false")
            .contains("delivery.file-delivery.cos.enabled=false")
            .contains("delivery.file-delivery.max-concurrent-files=1")
            .contains("delivery.file-delivery.max-concurrent-parts=2")
            .contains("delivery.file-delivery.extract-code-encryption.active-key-version=v1")
            .doesNotContain("cosfs");
        assertThat(runbook)
            .contains("spring.config.additional-location")
            .contains("TencentCosCacheGateway")
            .contains("max-concurrent-parts")
            .contains("max-in-flight-bytes")
            .contains("HEAD", "Range", "abort", "delete")
            .contains("AES-GCM")
            .doesNotContain("QcloudCOSFullAccess");
    }
}
