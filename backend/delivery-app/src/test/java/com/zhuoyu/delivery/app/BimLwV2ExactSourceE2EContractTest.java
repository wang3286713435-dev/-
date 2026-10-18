package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class BimLwV2ExactSourceE2EContractTest {

    @Test
    void realMysqlAndTwoIfcGatesUseOnlyTheExactSourceV3Manifest()
        throws Exception {
        assertExactSourceV3(
            "BimLwV2PersistenceMysqlIntegrationTest.java"
        );
        assertExactSourceV3(
            "BimLwV2PublicationPreparationMysqlIntegrationTest.java"
        );
        assertExactSourceV3(
            "BimLwV2ReadyPublicationMysqlIntegrationTest.java"
        );

        String twoIfc = read("BimLwV2TwoIfcCandidateEndToEndIntegrationTest.java");
        assertThat(twoIfc)
            .contains(
                "BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION",
                "BimArtifactDigestV3.verify(manifest)"
            )
            .doesNotContain(
                "BimArtifactManifestV2.SCHEMA_VERSION",
                "BimArtifactDigestV2.verify(manifest)",
                "assertNoForbiddenEvidenceFields(manifestJson)",
                "new String(manifestBytes, StandardCharsets.UTF_8)"
            );
        assertThat(twoIfc).contains("manifestWithoutExactSourceIdentity");

        String persistence = read("BimLwV2PersistenceMysqlIntegrationTest.java");
        assertThat(count(persistence, "migrate(url, \"84\")"))
            .isGreaterThanOrEqualTo(count(persistence, "repository(url)"));
        String concurrentStart = persistence.substring(
            persistence.indexOf(
                "void v69SerializesAttemptStartAndConcurrentGenerationAllocation"
            ),
            persistence.indexOf(
                "void v68ToV69BackfillsGenerationsAndSupersedesOnlyOldTargetActiveAttempts"
            )
        );
        assertThat(concurrentStart).contains("migrate(url, \"84\")");
    }

    private static void assertExactSourceV3(String fileName) throws Exception {
        String source = read(fileName);
        assertThat(source)
            .containsAnyOf(
                "bim-lw-artifact-set/3",
                "BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION"
            )
            .doesNotContain("private static final String PACKAGE_SCHEMA_VERSION = \"bim-lw-artifact-set/2\"");
    }

    private static String read(String fileName) throws Exception {
        return Files.readString(Path.of(
            "src", "test", "java", "com", "zhuoyu", "delivery", "app",
            fileName
        ));
    }

    private static int count(String source, String needle) {
        return (source.length() - source.replace(needle, "").length())
            / needle.length();
    }
}
