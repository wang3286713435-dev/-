package com.zhuoyu.delivery.visualization.bimlw.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class BimLwV2PublicationRepositoryContractTest {

    @Test
    void productionArtifactSetHasExactlyEightBusinessSlotsAndNoManifestSlot() {
        assertThat(BimLwV2PublicationRepository.requiredArtifactSlots())
            .containsExactlyInAnyOrder(
                "FRAGMENTS_MODEL",
                "PROPERTIES",
                "RELATIONS",
                "COMPONENT_INDEX",
                "MODEL_METADATA",
                "QUALITY_REPORT",
                "THUMBNAIL_IMAGE",
                "PREVIEW_IMAGE"
            )
            .doesNotContain("MANIFEST");
    }

    @Test
    void jobAndAttemptContractsSeparateDesiredTargetFromProviderFallback() {
        assertThat(recordComponentNames(BimLwV2PublicationRepository.CreateJobCommand.class))
            .contains(
                "packageSchemaVersion",
                "desiredWorkerBuildId",
                "desiredConverterVersion",
                "desiredConfigHash"
            )
            .doesNotContain("providerId");
        assertThat(recordComponentNames(BimLwV2PublicationRepository.StartAttemptCommand.class))
            .contains(
                "providerId",
                "workerBuildId",
                "converterVersion",
                "providerVersion",
                "configDigest"
            );
    }

    @Test
    void automaticWorkerHasAnExactPendingOnlyAttemptEntrypoint() throws Exception {
        String source = repositorySource();

        assertThat(source)
            .contains("public Optional<StartedAttempt> startPendingAttempt(")
            .contains("AdmissionFence expectedFence")
            .contains("rolloutAdmission.lockAndEvaluate(")
            .contains("expectedFence")
            .contains("StartPolicy.PENDING_ONLY")
            .contains("AND status = 'PENDING'");
    }

    @Test
    void enqueueAndAttemptStartReuseTheFullCanonicalLifecycleFence()
        throws Exception {
        String source = repositorySource();
        String create = source.substring(
            source.indexOf("private long createOrFindJobInTransaction"),
            source.indexOf("public StartedAttempt startAttempt")
        );
        String start = source.substring(
            source.indexOf("private Optional<StartedAttempt> startAttempt"),
            source.indexOf("private int updateStartedJob")
        );

        assertThat(create)
            .contains("lockCanonicalTargetScopeForPublication")
            .contains("verifyCanonicalPublicationTarget");
        assertThat(start)
            .contains("lockCanonicalTargetScopeForPublication")
            .contains("verifyCanonicalPublicationTarget");
        assertThat(create).doesNotContain("lockCanonicalTargetScope(");
        assertThat(start).doesNotContain("lockCanonicalTargetScope(");
    }

    @Test
    void attemptCommandDoesNotExposeFenceOrLeaseOwner() {
        String fence = "a".repeat(64);
        String owner = "candidate-worker-secret-owner";
        String rendered = new BimLwV2PublicationRepository.StartAttemptCommand(
            41L,
            "IFC_OPEN_SOURCE",
            "worker-build",
            "converter-version",
            "provider-version",
            "b".repeat(64),
            fence,
            owner,
            300
        ).toString();

        assertThat(rendered)
            .contains("fencingToken=<redacted>")
            .contains("leaseOwner=<redacted>")
            .doesNotContain(fence, owner);
    }

    @Test
    void firstReadyPublicationAcceptsOnlyTheValidatedStateTriplet() throws Exception {
        String source = repositorySource();

        assertThat(source)
            .contains("isInitialReadyPublicationState")
            .contains("\"RUNNING\".equals(jobStatus)")
            .contains("\"PUBLISHING\".equals(attemptStatus)")
            .contains("\"VALIDATING\".equals(artifactStatus)")
            .doesNotContain("Set.of(\"STAGING\", \"VALIDATING\")");
    }

    @Test
    void readyPublicationUsesOneExplicitGlobalLockOrder() throws Exception {
        String source = repositorySource();
        String body = source.substring(
            source.indexOf("private PublicationResult publishVisualReadyInTransaction"),
            source.indexOf("private DesiredTargetState lockJob")
        );
        String entrypoint = source.substring(
            source.indexOf("public PublicationResult publishVisualReady"),
            source.indexOf("private PublicationResult publishVisualReadyInTransaction")
        );

        assertThat(entrypoint).containsSubsequence(
            "transactionTemplate.execute",
            "readPublicationIdentity",
            "publishVisualReadyInTransaction"
        );
        assertThat(body).containsSubsequence(
            "lockCanonicalTargetScope",
            "lockPublicationJob",
            "lockPublicationAttempt",
            "lockPublicationBatch",
            "lockPublicationArtifactSet",
            "lockArtifactSlotsAndStorageEvidence",
            "lockReadyPointer",
            "lockOutboxBindings"
        );
    }

    @Test
    void successfulPublicationIsTheOnlyPathThatPersistsFullProgress()
        throws Exception {
        String source = repositorySource();
        String body = source.substring(
            source.indexOf("SET status = 'SUCCEEDED', finished_at = NOW()"),
            source.indexOf("if (attemptUpdated != 1)")
        );

        assertThat(body).contains(
            "detail_phase = 'PUBLISHING'",
            "progress_basis_points = 10000",
            "progress_row_version = progress_row_version + 1",
            "progress_updated_at = NOW(6)"
        );
    }

    private static String repositorySource() throws Exception {
        return Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/visualization/bimlw/persistence/"
                + "BimLwV2PublicationRepository.java"
        ));
    }

    private static String[] recordComponentNames(Class<?> recordType) {
        return Arrays.stream(recordType.getRecordComponents())
            .map(component -> component.getName())
            .toArray(String[]::new);
    }
}
