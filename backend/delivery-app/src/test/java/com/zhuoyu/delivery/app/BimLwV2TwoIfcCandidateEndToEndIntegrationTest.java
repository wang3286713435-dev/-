package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zhuoyu.delivery.datasteward.storage.StorageProperties;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactDigestV3;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactPayloadSlot;
import com.zhuoyu.delivery.shared.contract.bimlw.BimProfile;
import com.zhuoyu.delivery.visualization.bimlw.application.binding.BimLwV2AttemptTargetMapper;
import com.zhuoyu.delivery.visualization.bimlw.application.binding.BimLwV2ManifestBinder;
import com.zhuoyu.delivery.visualization.bimlw.application.publication.BimLwV2CandidatePublicationOrchestrator;
import com.zhuoyu.delivery.visualization.bimlw.application.publication.BimLwV2OperationIdentityFactory;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator;
import com.zhuoyu.delivery.visualization.bimlw.artifact.BimArtifactExpectedSource;
import com.zhuoyu.delivery.visualization.bimlw.artifact.BimArtifactPackageReader;
import com.zhuoyu.delivery.visualization.bimlw.artifact.VerifiedBimArtifactPackage;
import com.zhuoyu.delivery.visualization.bimlw.domain.BimOutputSlot;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationPreparationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptContextRepository;
import com.zhuoyu.delivery.visualization.bimlw.platform.fragments.BimFragmentsProbeResult;
import com.zhuoyu.delivery.visualization.bimlw.platform.fragments.BimFragmentsProbeResultParser;
import com.zhuoyu.delivery.visualization.bimlw.platform.fragments.RestrictedFragmentsProbeAdapter;
import com.zhuoyu.delivery.visualization.bimlw.port.ArtifactStorePort;
import com.zhuoyu.delivery.visualization.bimlw.port.BimLwV2PublicationEvidenceGate;
import com.zhuoyu.delivery.visualization.bimlw.runtime.BimFragmentsProbeCommand;
import com.zhuoyu.delivery.visualization.bimlw.runtime.BimFragmentsProbeCommandFactory;
import com.zhuoyu.delivery.visualization.bimlw.runtime.BimFragmentsProbeHostRuntimeIdentity;
import com.zhuoyu.delivery.visualization.bimlw.runtime.BimFragmentsProbeInvocation;
import com.zhuoyu.delivery.visualization.bimlw.runtime.BimFragmentsProbeProcessRunner;
import com.zhuoyu.delivery.visualization.bimlw.runtime.BimFragmentsProbeRuntime;
import com.zhuoyu.delivery.visualization.bimlw.storage.MinioArtifactStoreAdapter;
import io.minio.BucketExistsArgs;
import io.minio.GetBucketVersioningArgs;
import io.minio.GetObjectArgs;
import io.minio.ListObjectsArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.SetBucketVersioningArgs;
import io.minio.messages.Item;
import io.minio.messages.VersioningConfiguration;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.imageio.ImageIO;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

/**
 * Destructive, opt-in CANARY-2 proof for the two fixed Main IFC candidates.
 *
 * <p>The companion shell gate creates a disposable MySQL schema and a fresh,
 * versioned MinIO artifact and source-fixture buckets. This test deliberately
 * creates only isolation-owned
 * canonical rows for formal file identities 18497 and 18498. It never calls an
 * HTTP service and never reads or writes the formal database, formal MinIO, NAS,
 * port 8080, or port 18184.</p>
 */
class BimLwV2TwoIfcCandidateEndToEndIntegrationTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final long PROJECT_ID = 9_900_027L;
    private static final String OBJECT_PREFIX = "bim-lw/v2/isolation/";
    private static final String SOURCE_OBJECT_PREFIX =
        "bim-lw/v2/isolation-source/";
    private static final String SOURCE_MIME = "application/x-step";
    private static final String EXPECTED_WORKER_BUILD_ID =
        "sha256:ce8150023897d00ddc881cf97beebf8d0c6146050bf3c40cb3bd92da047f934e";
    private static final String EXPECTED_CONFIG_HASH =
        "1c31ce91ec8dbae38e4bd8bbf6949ebd3aeb11ea595bdf6a299128d10f8436ee";
    private static final Pattern PINNED_IMAGE = Pattern.compile(
        "^[a-z0-9][a-z0-9./:_-]*@sha256:([a-f0-9]{64})$"
    );
    private static final Pattern SHA_256 = Pattern.compile("^[a-f0-9]{64}$");
    private static final Set<String> FORBIDDEN_EVIDENCE_FIELDS = Set.of(
        "bucket",
        "bucketname",
        "objectkey",
        "objectversion",
        "objectversionid",
        "storageobjectid",
        "naspath",
        "filesystempath",
        "filepath",
        "localpath",
        "accesskey",
        "secretkey",
        "secretaccesskey",
        "password",
        "credential",
        "credentials",
        "authorization",
        "sessiontoken",
        "securitytoken"
    );

    @Test
    @Timeout(value = 30, unit = TimeUnit.MINUTES)
    @EnabledIfEnvironmentVariable(
        named = "BIM_LW_CANARY2_E2E_ENABLED",
        matches = "true"
    )
    void publishesTwoRealIfcCandidatesWithExactIsolatedEvidence()
        throws Exception {
        Environment environment = Environment.fromEnvironment();
        environment.requireDisposable();
        MinioClient minio = MinioClient.builder()
            .endpoint(environment.minioEndpoint())
            .credentials(
                environment.minioAccessKey(),
                environment.minioSecretKey()
            )
            .build();
        assertFreshBucketAbsent(minio, environment.minioBucket());
        assertFreshBucketAbsent(minio, environment.minioSourceBucket());
        assertFreshSchema(environment);
        migrateExactlyToV84(environment);

        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            environment.mysqlUrl(),
            environment.mysqlUser(),
            environment.mysqlPassword()
        );
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        DataSourceTransactionManager transactions =
            new DataSourceTransactionManager(dataSource);
        NamedParameterJdbcTemplate named =
            new NamedParameterJdbcTemplate(dataSource);

        prepareFreshVersionedBucket(minio, environment.minioBucket());
        prepareFreshVersionedBucket(
            minio,
            environment.minioSourceBucket()
        );

        StorageService storage = transactionalProxy(
            new StorageService(
                storageProperties(environment),
                named,
                transactions
            ),
            transactions
        );
        ArtifactStorePort artifactStore = new MinioArtifactStoreAdapter(storage);
        BimLwV2PublicationRepository publicationRepository =
            new BimLwV2PublicationRepository(named, transactions);
        RecordingFragmentsProbe fragmentsProbe = new RecordingFragmentsProbe(
            restrictedDockerProbe(environment)
        );
        BimLwV2CandidatePublicationOrchestrator orchestrator =
            new BimLwV2CandidatePublicationOrchestrator(
                new BimLwV2AttemptContextRepository(named, transactions),
                new BimLwV2AttemptTargetMapper(),
                new BimArtifactPackageReader(),
                new BimLwV2OperationIdentityFactory(),
                artifactStore,
                new BimLwV2PublicationPreparationRepository(
                    named,
                    transactions,
                    artifactStore
                ),
                new BimLwV2ManifestBinder(),
                new BimArtifactSemanticValidator(),
                new BimLwV2PublicationEvidenceGate(),
                publicationRepository
            );

        insertIsolationProject(jdbc);
        List<PreparedCandidate> preparedCandidates = new ArrayList<>();
        for (CandidateSpec candidate : candidates(environment)) {
            VerifiedBimArtifactPackage verified = verifyExactCandidate(candidate);
            SourceFixture sourceFixture = uploadSourceFixture(
                minio,
                environment,
                candidate
            );
            CanonicalFixture canonical = insertCanonicalFixture(
                jdbc,
                candidate,
                verified,
                sourceFixture
            );
            preparedCandidates.add(new PreparedCandidate(
                candidate,
                verified,
                canonical
            ));
        }
        assertExactSourceBucketVersions(
            minio,
            environment.minioSourceBucket(),
            preparedCandidates.stream()
                .map(prepared -> prepared.canonical().sourceFixture())
                .toList()
        );
        RemoteReadSummary sourceReadsBefore = assertExactSourceFixtureReads(
            minio,
            preparedCandidates.stream()
                .map(prepared -> prepared.canonical().sourceFixture())
                .toList()
        );
        assertThat(sourceReadsBefore.fullChecksumReads()).isEqualTo(2);
        assertThat(sourceReadsBefore.rangeReads()).isEqualTo(2);

        List<PublicationRun> runs = new ArrayList<>();
        for (PreparedCandidate prepared : preparedCandidates) {
            PublicationRun run = publishCandidate(
                publicationRepository,
                orchestrator,
                fragmentsProbe,
                prepared.candidate(),
                prepared.verified(),
                prepared.canonical(),
                environment.fragmentsWorkerBuildId()
            );
            runs.add(run);
        }

        assertThat(runs).hasSize(2);
        assertThat(runs).extracting(run -> run.result().artifactSetId())
            .doesNotHaveDuplicates();
        assertThat(runs).extracting(
            run -> run.result().readyPublication().pointerId()
        ).doesNotHaveDuplicates();
        assertThat(runs).extracting(
            run -> run.result().operationIdentity().batchHandle().value()
        ).doesNotHaveDuplicates();

        assertRealFragmentsEvidence(fragmentsProbe, candidates(environment));
        assertCanonicalSourceBindings(jdbc, runs);
        assertReadyDatabaseEvidence(jdbc, runs);

        List<StoredArtifact> stored = storedArtifacts(jdbc);
        assertThat(stored).hasSize(18);
        assertExactPackageAndPublicationEvidence(
            minio,
            environment,
            runs,
            stored
        );
        RemoteReadSummary remoteReads = assertExactVersionedRemoteReads(
            minio,
            environment,
            stored
        );
        assertThat(remoteReads.fullChecksumReads()).isEqualTo(18);
        assertThat(remoteReads.rangeReads()).isEqualTo(18);
        assertThat(listExactObjectVersions(
            minio,
            environment.minioBucket(),
            OBJECT_PREFIX
        ))
            .hasSize(18);

        replayWithoutDuplicates(
            publicationRepository,
            artifactStore,
            runs
        );
        assertThat(storedArtifacts(jdbc)).containsExactlyElementsOf(stored);
        assertThat(listExactObjectVersions(
            minio,
            environment.minioBucket(),
            OBJECT_PREFIX
        ))
            .hasSize(18);
        assertExactSourceBucketVersions(
            minio,
            environment.minioSourceBucket(),
            runs.stream()
                .map(run -> run.canonical().sourceFixture())
                .toList()
        );
        RemoteReadSummary sourceReadsAfter = assertExactSourceFixtureReads(
            minio,
            runs.stream()
                .map(run -> run.canonical().sourceFixture())
                .toList()
        );
        assertThat(sourceReadsAfter.fullChecksumReads()).isEqualTo(2);
        assertThat(sourceReadsAfter.rangeReads()).isEqualTo(2);
        assertReadyDatabaseEvidence(jdbc, runs);

        Map<String, Object> safeEvidence = new LinkedHashMap<>();
        safeEvidence.put("status", "PASS");
        safeEvidence.put("scope", "DISPOSABLE_CANARY_2_ONLY");
        safeEvidence.put("migrationVersion", "70");
        safeEvidence.put("formalFileIds", List.of(18497L, 18498L));
        safeEvidence.put(
            "componentRows",
            Map.of("18497", 5667L, "18498", 5749L)
        );
        safeEvidence.put("componentProjectionRows", 11_416L);
        safeEvidence.put("readyPointers", 2);
        safeEvidence.put("artifactSets", 2);
        safeEvidence.put("outboxRows", 2);
        safeEvidence.put("exactObjectVersions", 18);
        safeEvidence.put("sourceFixtureObjectVersions", 2);
        safeEvidence.put("checksumRereads", remoteReads.fullChecksumReads());
        safeEvidence.put("rangeRereads", remoteReads.rangeReads());
        safeEvidence.put(
            "sourceChecksumRereadsBeforeAfter",
            sourceReadsBefore.fullChecksumReads()
                + sourceReadsAfter.fullChecksumReads()
        );
        safeEvidence.put(
            "sourceRangeRereadsBeforeAfter",
            sourceReadsBefore.rangeReads() + sourceReadsAfter.rangeReads()
        );
        safeEvidence.put(
            "imageEvidence",
            "thumbnail=512x512,preview=1600x900"
        );
        safeEvidence.put("replayNewObjects", 0);
        System.out.println(
            "BIM_LW_CANARY2_E2E=" + JSON.writeValueAsString(safeEvidence)
        );
    }

    private static PublicationRun publishCandidate(
        BimLwV2PublicationRepository repository,
        BimLwV2CandidatePublicationOrchestrator orchestrator,
        RecordingFragmentsProbe fragmentsProbe,
        CandidateSpec candidate,
        VerifiedBimArtifactPackage verified,
        CanonicalFixture canonical,
        String providerVersion
    ) {
        BimLwV2PublicationRepository.CreateJobCommand create =
            new BimLwV2PublicationRepository.CreateJobCommand(
                digest("canary2-job-" + candidate.formalFileId()),
                canonical.projectId(),
                canonical.modelId(),
                canonical.fileId(),
                canonical.revisionId(),
                canonical.sourceRevisionObjectId(),
                canonical.sourceObjectVersionId(),
                BimProfile.BIM_VIEW.name(),
                BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION,
                verified.converter().workerBuildId(),
                verified.converter().version(),
                verified.config().hash(),
                verified.source().checksum(),
                verified.source().sizeBytes(),
                SOURCE_MIME
            );
        long jobId = repository.createOrFindJob(create);
        assertThat(repository.createOrFindJob(create)).isEqualTo(jobId);

        String leaseOwner = "canary2-ifc-" + candidate.formalFileId();
        String fence = digest("canary2-fence-" + candidate.formalFileId());
        BimLwV2PublicationRepository.StartedAttempt started =
            repository.startAttempt(
                new BimLwV2PublicationRepository.StartAttemptCommand(
                    jobId,
                    "IFC_OPEN_SOURCE",
                    verified.converter().workerBuildId(),
                    verified.converter().version(),
                    providerVersion,
                    verified.config().hash(),
                    fence,
                    leaseOwner,
                    3600
                )
            );
        BimLwV2AttemptClaim claim = new BimLwV2AttemptClaim(
            started.attemptId(),
            jobId,
            started.leaseEpoch(),
            fence
        );
        BimLwV2CandidatePublicationOrchestrator.CandidatePublicationResult result =
            orchestrator.publish(
                new BimLwV2CandidatePublicationOrchestrator.Command(
                    claim,
                    leaseOwner,
                    candidate.packageRoot(),
                    fragmentsProbe
                )
            );
        assertThat(result.readyPublication().currentArtifactSetId())
            .isEqualTo(result.artifactSetId());
        assertThat(result.readyPublication().previousArtifactSetId()).isNull();
        assertThat(result.readyPublication().pointerEpoch()).isEqualTo(1L);
        return new PublicationRun(
            candidate,
            verified,
            canonical,
            create,
            claim,
            leaseOwner,
            result
        );
    }

    private static VerifiedBimArtifactPackage verifyExactCandidate(
        CandidateSpec candidate
    ) throws Exception {
        assertThat(candidate.packageRoot()).isDirectory();
        assertThat(candidate.sourceSnapshot()).isRegularFile();
        assertThat(Files.size(candidate.sourceSnapshot()))
            .isEqualTo(candidate.sourceSizeBytes());
        try (InputStream input = Files.newInputStream(candidate.sourceSnapshot())) {
            assertThat(sha256(input)).isEqualTo(candidate.sourceChecksum());
        }
        Path manifestPath = candidate.packageRoot().resolve("manifest.json");
        assertThat(manifestPath).isRegularFile();
        try (InputStream input = Files.newInputStream(manifestPath)) {
            assertThat(sha256(input)).isEqualTo(candidate.manifestChecksum());
        }
        VerifiedBimArtifactPackage verified = new BimArtifactPackageReader()
            .readAndVerify(
                candidate.packageRoot(),
                new BimArtifactExpectedSource(
                    candidate.sourceChecksum(),
                    candidate.sourceSizeBytes()
                )
            );
        assertThat(verified.manifestSchemaVersion())
            .isEqualTo("bim-lw-artifact-set/1");
        assertThat(verified.profile()).isEqualTo(BimProfile.BIM_VIEW);
        assertThat(verified.publicationState()).isEqualTo("CANDIDATE_UNBOUND");
        assertThat(verified.source().checksum())
            .isEqualTo(candidate.sourceChecksum());
        assertThat(verified.source().sizeBytes())
            .isEqualTo(candidate.sourceSizeBytes());
        assertThat(verified.converter().workerBuildId())
            .isEqualTo(EXPECTED_WORKER_BUILD_ID);
        assertThat(verified.config().hash()).isEqualTo(EXPECTED_CONFIG_HASH);
        assertThat(verified.componentCoverage().complete()).isTrue();
        assertThat(verified.componentCoverage().expectedGeometryComponents())
            .isEqualTo(candidate.componentCount());
        assertThat(verified.componentCoverage().mappedGeometryComponents())
            .isEqualTo(candidate.componentCount());
        assertThat(verified.artifacts()).hasSize(8);
        assertThat(verified.artifacts()).extracting(
            VerifiedBimArtifactPackage.VerifiedArtifact::slot
        ).containsExactlyElementsOf(
            BimArtifactPayloadSlot.requiredSlots().stream()
                .map(slot -> BimOutputSlot.valueOf(slot.name()))
                .toList()
        );
        return verified;
    }

    private static void assertRealFragmentsEvidence(
        RecordingFragmentsProbe probe,
        List<CandidateSpec> candidates
    ) {
        assertThat(probe.results()).hasSize(2);
        for (CandidateSpec candidate : candidates) {
            String fragmentsChecksum = candidateArtifact(
                candidate.packageRoot(),
                "FRAGMENTS_MODEL",
                "checksum"
            ).asText();
            BimArtifactSemanticValidator.FragmentsProbeResult result =
                probe.results().get(fragmentsChecksum);
            assertThat(result).isNotNull();
            assertThat(result.readChecksum()).isEqualTo(fragmentsChecksum);
            assertThat(result.readSizeBytes()).isEqualTo(
                candidateArtifact(
                    candidate.packageRoot(),
                    "FRAGMENTS_MODEL",
                    "sizeBytes"
                ).asLong()
            );
            assertThat(result.components()).hasSize(
                Math.toIntExact(candidate.componentCount())
            );
            assertThat(result.triangleCount()).isEqualTo(
                candidate.triangleCount()
            );
            assertThat(result.metadata()).containsEntry(
                "safeMetadataScanned",
                "true"
            );
            assertThat(result.bounds().minimum())
                .isNotEqualTo(result.bounds().maximum());
        }
    }

    private static JsonNode candidateArtifact(
        Path root,
        String slot,
        String field
    ) {
        try {
            for (JsonNode artifact : JSON.readTree(
                root.resolve("manifest.json").toFile()
            ).path("artifacts")) {
                if (slot.equals(artifact.path("slot").asText())) {
                    return artifact.path(field);
                }
            }
            throw new AssertionError("candidate slot is missing: " + slot);
        } catch (IOException failure) {
            throw new AssertionError(failure);
        }
    }

    private static void assertCanonicalSourceBindings(
        JdbcTemplate jdbc,
        List<PublicationRun> runs
    ) {
        List<CanonicalBindingRow> rows = jdbc.query("""
            SELECT file.id AS file_id, file.project_id, file.asset_uuid,
                   file.current_revision_id, model.id AS model_id,
                   model.published_revision_id, revision.id AS revision_id,
                   revision_object.id AS source_revision_object_id,
                   revision_object.object_version_id,
                   source_version.checksum, source_version.size_bytes,
                   source_object.provider, source_object.storage_state,
                   source_object.migration_status, source_object.bucket,
                   source_object.object_key, source_object.object_version
            FROM data_file_resources file
            JOIN data_model_integrations model
              ON model.project_id = file.project_id
             AND model.model_file_id = file.id
            JOIN data_file_revisions revision
              ON revision.project_id = file.project_id
             AND revision.file_id = file.id
             AND revision.id = file.current_revision_id
            JOIN data_file_revision_objects revision_object
              ON revision_object.project_id = file.project_id
             AND revision_object.file_id = file.id
             AND revision_object.revision_id = revision.id
             AND revision_object.current_read = 1
             AND revision_object.retired_at IS NULL
            JOIN data_file_object_versions source_version
              ON source_version.file_id = file.id
             AND source_version.id = revision_object.object_version_id
            JOIN data_storage_objects source_object
              ON source_object.id = source_version.storage_object_id
            WHERE file.project_id = ?
              AND file.id IN (18497, 18498)
            ORDER BY file.id
            """, (row, ignored) -> new CanonicalBindingRow(
                row.getLong("file_id"),
                row.getLong("project_id"),
                row.getString("asset_uuid"),
                row.getLong("current_revision_id"),
                row.getLong("model_id"),
                row.getLong("published_revision_id"),
                row.getLong("revision_id"),
                row.getLong("source_revision_object_id"),
                row.getLong("object_version_id"),
                row.getString("checksum"),
                row.getLong("size_bytes"),
                row.getString("provider"),
                row.getString("storage_state"),
                row.getString("migration_status"),
                row.getString("bucket"),
                row.getString("object_key"),
                row.getString("object_version")
            ), PROJECT_ID);
        assertThat(rows).hasSize(2);
        for (PublicationRun run : runs) {
            CanonicalBindingRow row = rows.stream()
                .filter(candidate -> candidate.fileId()
                    == run.candidate().formalFileId())
                .findFirst()
                .orElseThrow();
            assertThat(row.projectId()).isEqualTo(PROJECT_ID);
            assertThat(row.assetUuid())
                .isEqualTo(run.canonical().canonicalAssetUuid());
            assertThat(row.currentRevisionId()).isEqualTo(row.revisionId());
            assertThat(row.publishedRevisionId()).isEqualTo(row.revisionId());
            assertThat(row.modelId()).isEqualTo(run.canonical().modelId());
            assertThat(row.sourceRevisionObjectId())
                .isEqualTo(run.canonical().sourceRevisionObjectId());
            assertThat(row.sourceObjectVersionId())
                .isEqualTo(run.canonical().sourceObjectVersionId());
            assertThat(row.checksum()).isEqualTo(run.candidate().sourceChecksum());
            assertThat(row.sizeBytes()).isEqualTo(run.candidate().sourceSizeBytes());
            assertThat(row.provider()).isEqualTo("MINIO");
            assertThat(row.storageState()).isEqualTo("OBJECT_STORED");
            assertThat(row.migrationStatus()).isEqualTo("COMPLETED");
            assertThat(row.bucket()).isEqualTo(
                run.canonical().sourceFixture().bucket()
            );
            assertThat(row.objectKey()).isEqualTo(
                run.canonical().sourceFixture().objectKey()
            );
            assertThat(row.objectVersion()).isEqualTo(
                run.canonical().sourceFixture().objectVersion()
            );
        }
    }

    private static void assertReadyDatabaseEvidence(
        JdbcTemplate jdbc,
        List<PublicationRun> runs
    ) throws Exception {
        assertThat(queryLong(jdbc, """
            SELECT COUNT(*) FROM visualization_bim_lw_jobs
            WHERE project_id = ? AND status = 'READY'
            """, PROJECT_ID)).isEqualTo(2L);
        assertThat(queryLong(jdbc, """
            SELECT COUNT(*) FROM visualization_bim_lw_attempts attempt
            JOIN visualization_bim_lw_jobs job ON job.id = attempt.job_id
            WHERE job.project_id = ? AND attempt.status = 'SUCCEEDED'
            """, PROJECT_ID)).isEqualTo(2L);
        assertThat(queryLong(jdbc, """
            SELECT COUNT(*) FROM visualization_bim_lw_artifact_sets
            WHERE project_id = ? AND status = 'READY'
            """, PROJECT_ID)).isEqualTo(2L);
        assertThat(queryLong(jdbc, """
            SELECT COUNT(*) FROM visualization_bim_lw_ready_pointers
            WHERE project_id = ? AND readiness_level = 'VISUAL'
            """, PROJECT_ID)).isEqualTo(2L);
        assertThat(queryLong(jdbc, """
            SELECT COUNT(*) FROM visualization_bim_lw_outbox
            WHERE project_id = ? AND event_type = 'BIM_VISUAL_READY'
            """, PROJECT_ID)).isEqualTo(2L);
        assertThat(queryLong(jdbc, """
            SELECT COUNT(DISTINCT current_artifact_set_id)
            FROM visualization_bim_lw_ready_pointers
            WHERE project_id = ?
            """, PROJECT_ID)).isEqualTo(2L);
        assertThat(queryLong(jdbc, """
            SELECT COUNT(DISTINCT event_id)
            FROM visualization_bim_lw_outbox
            WHERE project_id = ?
            """, PROJECT_ID)).isEqualTo(2L);
        assertThat(queryLong(jdbc, """
            SELECT COUNT(DISTINCT idempotency_key)
            FROM visualization_bim_lw_outbox
            WHERE project_id = ?
            """, PROJECT_ID)).isEqualTo(2L);
        assertThat(queryLong(jdbc, """
            SELECT COUNT(*)
            FROM visualization_bim_lw_artifact_slots slot
            JOIN visualization_bim_lw_artifact_sets artifact_set
              ON artifact_set.id = slot.artifact_set_id
            WHERE artifact_set.project_id = ?
              AND slot.verification_status = 'VERIFIED'
            """, PROJECT_ID)).isEqualTo(16L);
        assertThat(queryLong(jdbc, """
            SELECT COUNT(*)
            FROM visualization_bim_lw_component_projection_rows projection
            JOIN visualization_bim_lw_artifact_sets artifact_set
              ON artifact_set.id = projection.artifact_set_id
            WHERE artifact_set.project_id = ?
            """, PROJECT_ID)).isEqualTo(11_416L);

        for (PublicationRun run : runs) {
            long artifactSetId = run.result().artifactSetId();
            assertThat(queryLong(jdbc, """
                SELECT row_count
                FROM visualization_bim_lw_component_projection_headers
                WHERE artifact_set_id = ?
                  AND projection_version = 'bim-component-projection/1'
                  AND status = 'COMPLETE'
                """, artifactSetId)).isEqualTo(
                    run.candidate().componentCount()
                );
            assertThat(queryLong(jdbc, """
                SELECT COUNT(*)
                FROM visualization_bim_lw_component_projection_rows
                WHERE artifact_set_id = ?
                  AND source_system = 'IFC_GLOBAL_ID'
                  AND source_stable_id IS NOT NULL
                  AND mapping_status = 'UNMAPPED'
                """, artifactSetId)).isEqualTo(
                    run.candidate().componentCount()
                );
            assertThat(queryLong(jdbc, """
                SELECT COUNT(DISTINCT source_stable_id)
                FROM visualization_bim_lw_component_projection_rows
                WHERE artifact_set_id = ?
                """, artifactSetId)).isEqualTo(
                    run.candidate().componentCount()
                );

            OutboxRow outbox = jdbc.queryForObject("""
                SELECT event_id, idempotency_key, event_type,
                       artifact_set_id, project_id, model_id, file_id,
                       revision_id, source_object_version_id, desired_profile,
                       payload_json, status, delivery_attempts
                FROM visualization_bim_lw_outbox
                WHERE artifact_set_id = ?
                """, (row, ignored) -> new OutboxRow(
                    row.getString("event_id"),
                    row.getString("idempotency_key"),
                    row.getString("event_type"),
                    row.getLong("artifact_set_id"),
                    row.getLong("project_id"),
                    row.getLong("model_id"),
                    row.getLong("file_id"),
                    row.getLong("revision_id"),
                    row.getLong("source_object_version_id"),
                    row.getString("desired_profile"),
                    row.getString("payload_json"),
                    row.getString("status"),
                    row.getInt("delivery_attempts")
                ), artifactSetId);
            assertThat(outbox).isNotNull();
            assertThat(outbox.eventId()).isEqualTo(
                run.result().operationIdentity().readyEventId().toString()
            );
            assertThat(outbox.idempotencyKey()).isEqualTo(
                run.result().operationIdentity().idempotencyKey().value()
            );
            assertThat(outbox.eventType()).isEqualTo("BIM_VISUAL_READY");
            assertThat(outbox.artifactSetId()).isEqualTo(artifactSetId);
            assertThat(outbox.projectId()).isEqualTo(PROJECT_ID);
            assertThat(outbox.modelId()).isEqualTo(run.canonical().modelId());
            assertThat(outbox.fileId()).isEqualTo(run.canonical().fileId());
            assertThat(outbox.revisionId()).isEqualTo(run.canonical().revisionId());
            assertThat(outbox.sourceObjectVersionId())
                .isEqualTo(run.canonical().sourceObjectVersionId());
            assertThat(outbox.desiredProfile()).isEqualTo("BIM_VIEW");
            assertThat(outbox.status()).isEqualTo("PENDING");
            assertThat(outbox.deliveryAttempts()).isZero();
            JsonNode payload = JSON.readTree(outbox.payloadJson());
            assertThat(fieldNames(payload)).containsExactlyInAnyOrder(
                "artifactSetId",
                "projectId",
                "modelId",
                "revisionId",
                "sourceObjectVersionId",
                "profile"
            );
            assertNoForbiddenEvidenceFields(payload);
        }
    }

    private static void assertExactPackageAndPublicationEvidence(
        MinioClient minio,
        Environment environment,
        List<PublicationRun> runs,
        List<StoredArtifact> stored
    ) throws Exception {
        assertThat(stored).allSatisfy(row -> {
            assertThat(row.bucket()).isEqualTo(environment.minioBucket());
            assertThat(row.objectKey()).startsWith(OBJECT_PREFIX);
            assertThat(row.objectVersion()).isNotBlank();
            assertThat(row.checksum()).matches(SHA_256);
            assertThat(row.sizeBytes()).isPositive();
            assertThat(row.migrationStatus()).isEqualTo("COMPLETED");
            assertThat(row.deleted()).isFalse();
        });
        assertThat(stored).extracting(StoredArtifact::storageObjectId)
            .doesNotHaveDuplicates();
        assertThat(stored).extracting(
            row -> row.objectKey() + "\u0000" + row.objectVersion()
        ).doesNotHaveDuplicates();

        for (PublicationRun run : runs) {
            List<StoredArtifact> artifactSetRows = stored.stream()
                .filter(row -> row.artifactSetId() == run.result().artifactSetId())
                .toList();
            assertThat(artifactSetRows).hasSize(9);
            assertThat(artifactSetRows).extracting(StoredArtifact::slotCode)
                .containsExactlyInAnyOrder(
                    "MANIFEST",
                    "FRAGMENTS_MODEL",
                    "PROPERTIES",
                    "RELATIONS",
                    "COMPONENT_INDEX",
                    "MODEL_METADATA",
                    "QUALITY_REPORT",
                    "THUMBNAIL_IMAGE",
                    "PREVIEW_IMAGE"
                );
            Map<String, VerifiedBimArtifactPackage.VerifiedArtifact> expected =
                run.verified().artifacts().stream().collect(
                    Collectors.toMap(
                        artifact -> artifact.slot().name(),
                        artifact -> artifact
                    )
                );
            artifactSetRows.stream()
                .filter(row -> !"MANIFEST".equals(row.slotCode()))
                .forEach(row -> {
                    VerifiedBimArtifactPackage.VerifiedArtifact candidate =
                        expected.get(row.slotCode());
                    assertThat(candidate).isNotNull();
                    assertThat(row.checksum()).isEqualTo(candidate.checksum());
                    assertThat(row.sizeBytes()).isEqualTo(candidate.sizeBytes());
                    assertThat(row.contentType()).isEqualTo(candidate.mimeType());
                });

            StoredArtifact manifestRow = artifactSetRows.stream()
                .filter(row -> "MANIFEST".equals(row.slotCode()))
                .findFirst()
                .orElseThrow();
            byte[] manifestBytes = readExactObject(minio, manifestRow);
            assertThat(digest(manifestBytes)).isEqualTo(manifestRow.checksum());
            BimArtifactManifestV2 manifest = JSON.readValue(
                manifestBytes,
                BimArtifactManifestV2.class
            );
            assertThat(BimArtifactDigestV3.verify(manifest).artifactSetDigest())
                .isEqualTo(manifest.artifactSetDigest());
            assertThat(manifest.binding()).isEqualTo(
                new BimArtifactManifestV2.Binding(
                    Long.toString(PROJECT_ID),
                    Long.toString(run.canonical().modelId()),
                    run.canonical().canonicalAssetUuid(),
                    Long.toString(run.canonical().fileId()),
                    Long.toString(run.canonical().revisionId())
                )
            );
            assertThat(manifest.source()).isEqualTo(
                new BimArtifactManifestV2.Source(
                    Long.toString(run.canonical().sourceObjectVersionId()),
                    Long.toString(run.canonical().sourceStorageObjectId()),
                    run.canonical().sourceFixture().objectVersion(),
                    run.candidate().sourceChecksum(),
                    run.candidate().sourceSizeBytes()
                )
            );
            assertThat(manifest.payloads()).hasSize(8);
            JsonNode manifestJson = JSON.readTree(manifestBytes);
            ObjectNode manifestWithoutExactSourceIdentity =
                ((ObjectNode) manifestJson.deepCopy());
            ObjectNode exactSource = (ObjectNode)
                manifestWithoutExactSourceIdentity.required("source");
            exactSource.remove(List.of(
                "storageObjectId",
                "physicalObjectVersionId"
            ));
            assertNoForbiddenEvidenceFields(manifestWithoutExactSourceIdentity);
            assertNoEnvironmentCoordinates(
                JSON.writeValueAsString(manifestWithoutExactSourceIdentity),
                environment,
                stored,
                runs
            );

            assertImageEvidence(minio, artifactSetRows, run.candidate());
            assertModelAndQualityEvidence(
                minio,
                artifactSetRows,
                run.candidate()
            );
        }
    }

    private static RemoteReadSummary assertExactVersionedRemoteReads(
        MinioClient minio,
        Environment environment,
        List<StoredArtifact> stored
    ) throws Exception {
        int checksumReads = 0;
        int rangeReads = 0;
        for (StoredArtifact row : stored) {
            long rangeLength = Math.min(4096L, row.sizeBytes());
            FullRead full;
            try (InputStream input = minio.getObject(
                GetObjectArgs.builder()
                    .bucket(environment.minioBucket())
                    .object(row.objectKey())
                    .versionId(row.objectVersion())
                    .build()
            )) {
                full = fullRead(input, Math.toIntExact(rangeLength));
            }
            assertThat(full.sizeBytes()).isEqualTo(row.sizeBytes());
            assertThat(full.sha256()).isEqualTo(row.checksum());
            checksumReads++;

            byte[] ranged;
            try (InputStream input = minio.getObject(
                GetObjectArgs.builder()
                    .bucket(environment.minioBucket())
                    .object(row.objectKey())
                    .versionId(row.objectVersion())
                    .offset(0L)
                    .length(rangeLength)
                    .build()
            )) {
                ranged = input.readAllBytes();
            }
            assertThat(ranged).containsExactly(full.prefix());
            rangeReads++;
        }
        return new RemoteReadSummary(checksumReads, rangeReads);
    }

    private static void assertImageEvidence(
        MinioClient minio,
        List<StoredArtifact> rows,
        CandidateSpec candidate
    ) throws Exception {
        assertPngDimensions(
            minio,
            rows,
            "THUMBNAIL_IMAGE",
            512,
            512
        );
        assertPngDimensions(
            minio,
            rows,
            "PREVIEW_IMAGE",
            1600,
            900
        );

        JsonNode quality = readJsonSlot(minio, rows, "QUALITY_REPORT");
        assertThat(quality.path("status").asText()).isEqualTo("PASS");
        assertThat(quality.path("geometry").path("triangleCount").asLong())
            .isEqualTo(candidate.triangleCount());
        JsonNode thumbnail = quality.path("images").path("thumbnail");
        assertThat(thumbnail.path("width").asInt()).isEqualTo(512);
        assertThat(thumbnail.path("height").asInt()).isEqualTo(512);
        assertThat(thumbnail.path("renderedTriangleCount").asLong())
            .isEqualTo(candidate.triangleCount());
        assertThat(thumbnail.path("visiblePixelCount").asLong()).isPositive();
        JsonNode preview = quality.path("images").path("preview");
        assertThat(preview.path("width").asInt()).isEqualTo(1600);
        assertThat(preview.path("height").asInt()).isEqualTo(900);
        assertThat(preview.path("renderedTriangleCount").asLong())
            .isEqualTo(candidate.triangleCount());
        assertThat(preview.path("visiblePixelCount").asLong()).isPositive();
        assertThat(preview.path("actualFragmentsSurfaceRender").asBoolean())
            .isTrue();
    }

    private static void assertModelAndQualityEvidence(
        MinioClient minio,
        List<StoredArtifact> rows,
        CandidateSpec candidate
    ) throws Exception {
        JsonNode metadata = readJsonSlot(minio, rows, "MODEL_METADATA");
        assertThat(metadata.path("componentCount").asLong())
            .isEqualTo(candidate.componentCount());
        assertThat(metadata.path("geometricComponentCount").asLong())
            .isEqualTo(candidate.componentCount());
        assertThat(metadata.path("triangleCount").asLong())
            .isEqualTo(candidate.triangleCount());

        JsonNode quality = readJsonSlot(minio, rows, "QUALITY_REPORT");
        assertThat(quality.path("componentCoverage")
            .path("expectedGeometryComponents").asLong())
            .isEqualTo(candidate.componentCount());
        assertThat(quality.path("componentCoverage")
            .path("mappedGeometryComponents").asLong())
            .isEqualTo(candidate.componentCount());
        assertThat(quality.path("mappingComplete").asBoolean()).isTrue();
        assertThat(quality.path("propertiesComplete").asBoolean()).isTrue();
        assertThat(quality.path("relationsComplete").asBoolean()).isTrue();
        assertNoForbiddenEvidenceFields(quality);
    }

    private static void assertPngDimensions(
        MinioClient minio,
        List<StoredArtifact> rows,
        String slot,
        int width,
        int height
    ) throws Exception {
        StoredArtifact image = rows.stream()
            .filter(row -> slot.equals(row.slotCode()))
            .findFirst()
            .orElseThrow();
        BufferedImage decoded = ImageIO.read(
            new ByteArrayInputStream(readExactObject(minio, image))
        );
        assertThat(decoded).isNotNull();
        assertThat(decoded.getWidth()).isEqualTo(width);
        assertThat(decoded.getHeight()).isEqualTo(height);
    }

    private static JsonNode readJsonSlot(
        MinioClient minio,
        List<StoredArtifact> rows,
        String slot
    ) throws Exception {
        StoredArtifact artifact = rows.stream()
            .filter(row -> slot.equals(row.slotCode()))
            .findFirst()
            .orElseThrow();
        return JSON.readTree(readExactObject(minio, artifact));
    }

    private static byte[] readExactObject(
        MinioClient minio,
        StoredArtifact artifact
    ) throws Exception {
        try (InputStream input = minio.getObject(
            GetObjectArgs.builder()
                .bucket(artifact.bucket())
                .object(artifact.objectKey())
                .versionId(artifact.objectVersion())
                .build()
        )) {
            return input.readAllBytes();
        }
    }

    private static void replayWithoutDuplicates(
        BimLwV2PublicationRepository repository,
        ArtifactStorePort store,
        List<PublicationRun> runs
    ) {
        for (PublicationRun run : runs) {
            var identity = run.result().operationIdentity();
            ArtifactStorePort.V2PayloadStageResult replayedStage =
                store.storeVerifiedBimViewV2(
                    identity.batchHandle(),
                    identity.attemptHandle(),
                    identity.idempotencyKey(),
                    run.candidate().packageRoot(),
                    run.verified()
                );
            assertThat(replayedStage.changed()).isFalse();
            assertThat(replayedStage.businessArtifacts()).hasSize(8);
            ArtifactStorePort.V2BatchResult reconciled = store.reconcileV2(
                new ArtifactStorePort.V2BatchCommand(
                    identity.batchHandle(),
                    identity.attemptHandle(),
                    identity.idempotencyKey()
                )
            );
            assertThat(reconciled.state())
                .isEqualTo(ArtifactStorePort.V2BatchState.COMPLETED);
            assertThat(reconciled.changed()).isFalse();

            BimLwV2PublicationRepository.PublicationResult readyReplay =
                repository.publishVisualReady(
                    new BimLwV2PublicationRepository.PublishReadyCommand(
                        run.result().artifactSetId(),
                        run.claim().attemptId(),
                        run.claim().leaseEpoch(),
                        run.claim().fencingToken(),
                        identity.readyEventId().toString(),
                        identity.idempotencyKey().value()
                    )
                );
            assertThat(readyReplay).isEqualTo(run.result().readyPublication());
            assertThat(repository.createOrFindJob(run.createJobCommand()))
                .isEqualTo(run.claim().jobId());
        }
    }

    private static List<StoredArtifact> storedArtifacts(JdbcTemplate jdbc) {
        return jdbc.query("""
            SELECT evidence.artifact_set_id, evidence.slot_code,
                   evidence.storage_object_id, storage.bucket,
                   storage.object_key, storage.object_version,
                   storage.checksum, storage.content_type,
                   storage.size_bytes, storage.migration_status,
                   storage.deleted
            FROM (
                SELECT artifact_set.id AS artifact_set_id,
                       'MANIFEST' AS slot_code,
                       artifact_set.manifest_storage_object_id AS storage_object_id
                FROM visualization_bim_lw_artifact_sets artifact_set
                WHERE artifact_set.project_id = ?
                UNION ALL
                SELECT slot.artifact_set_id, slot.slot_code,
                       slot.storage_object_id
                FROM visualization_bim_lw_artifact_slots slot
                JOIN visualization_bim_lw_artifact_sets artifact_set
                  ON artifact_set.id = slot.artifact_set_id
                WHERE artifact_set.project_id = ?
            ) evidence
            JOIN data_storage_objects storage
              ON storage.id = evidence.storage_object_id
            ORDER BY evidence.artifact_set_id, evidence.slot_code
            """, (row, ignored) -> new StoredArtifact(
                row.getLong("artifact_set_id"),
                row.getString("slot_code"),
                row.getLong("storage_object_id"),
                row.getString("bucket"),
                row.getString("object_key"),
                row.getString("object_version"),
                row.getString("checksum"),
                row.getString("content_type"),
                row.getLong("size_bytes"),
                row.getString("migration_status"),
                row.getBoolean("deleted")
            ), PROJECT_ID, PROJECT_ID);
    }

    private static SourceFixture uploadSourceFixture(
        MinioClient minio,
        Environment environment,
        CandidateSpec candidate
    ) throws Exception {
        String objectKey = SOURCE_OBJECT_PREFIX
            + candidate.formalFileId()
            + "/"
            + candidate.sourceChecksum()
            + ".ifc";
        try (InputStream source = Files.newInputStream(candidate.sourceSnapshot())) {
            var response = minio.putObject(
                PutObjectArgs.builder()
                    .bucket(environment.minioSourceBucket())
                    .object(objectKey)
                    .contentType(SOURCE_MIME)
                    .stream(source, candidate.sourceSizeBytes(), -1L)
                    .build()
            );
            assertThat(response.versionId()).isNotBlank();
            return new SourceFixture(
                environment.minioSourceBucket(),
                objectKey,
                response.versionId(),
                candidate.sourceChecksum(),
                candidate.sourceSizeBytes()
            );
        }
    }

    private static void assertExactSourceBucketVersions(
        MinioClient minio,
        String bucket,
        List<SourceFixture> sources
    ) throws Exception {
        Set<String> expected = sources.stream()
            .map(source -> source.objectKey() + "\u0000" + source.objectVersion())
            .collect(Collectors.toUnmodifiableSet());
        assertThat(listExactObjectVersions(
            minio,
            bucket,
            SOURCE_OBJECT_PREFIX
        )).containsExactlyInAnyOrderElementsOf(expected);
    }

    private static RemoteReadSummary assertExactSourceFixtureReads(
        MinioClient minio,
        List<SourceFixture> sources
    ) throws Exception {
        int checksumReads = 0;
        int rangeReads = 0;
        for (SourceFixture source : sources) {
            long rangeLength = Math.min(4096L, source.sizeBytes());
            FullRead full;
            try (InputStream input = minio.getObject(
                GetObjectArgs.builder()
                    .bucket(source.bucket())
                    .object(source.objectKey())
                    .versionId(source.objectVersion())
                    .build()
            )) {
                full = fullRead(input, Math.toIntExact(rangeLength));
            }
            assertThat(full.sizeBytes()).isEqualTo(source.sizeBytes());
            assertThat(full.sha256()).isEqualTo(source.checksum());
            checksumReads++;

            byte[] ranged;
            try (InputStream input = minio.getObject(
                GetObjectArgs.builder()
                    .bucket(source.bucket())
                    .object(source.objectKey())
                    .versionId(source.objectVersion())
                    .offset(0L)
                    .length(rangeLength)
                    .build()
            )) {
                ranged = input.readAllBytes();
            }
            assertThat(ranged).containsExactly(full.prefix());
            rangeReads++;
        }
        return new RemoteReadSummary(checksumReads, rangeReads);
    }

    private static Set<String> listExactObjectVersions(
        MinioClient minio,
        String bucket,
        String expectedPrefix
    ) throws Exception {
        Set<String> versions = new LinkedHashSet<>();
        for (var result : minio.listObjects(
            ListObjectsArgs.builder()
                .bucket(bucket)
                .recursive(true)
                .includeVersions(true)
                .build()
        )) {
            Item item = result.get();
            assertThat(item.isDeleteMarker()).isFalse();
            assertThat(item.versionId()).isNotBlank();
            assertThat(item.objectName()).startsWith(expectedPrefix);
            assertThat(versions.add(item.objectName() + "\u0000" + item.versionId()))
                .isTrue();
        }
        return Set.copyOf(versions);
    }

    private static void assertNoForbiddenEvidenceFields(JsonNode node) {
        if (node == null) return;
        if (node.isObject()) {
            node.fields().forEachRemaining(entry -> {
                String normalized = entry.getKey()
                    .replace("_", "")
                    .replace("-", "")
                    .toLowerCase();
                assertThat(FORBIDDEN_EVIDENCE_FIELDS)
                    .doesNotContain(normalized);
                assertNoForbiddenEvidenceFields(entry.getValue());
            });
        } else if (node.isArray()) {
            node.forEach(
                BimLwV2TwoIfcCandidateEndToEndIntegrationTest
                    ::assertNoForbiddenEvidenceFields
            );
        }
    }

    private static void assertNoEnvironmentCoordinates(
        String evidence,
        Environment environment,
        List<StoredArtifact> stored,
        List<PublicationRun> runs
    ) {
        assertThat(evidence)
            .doesNotContain(environment.mysqlUrl())
            .doesNotContain(environment.mysqlSchema())
            .doesNotContain(environment.mysqlUser())
            .doesNotContain(environment.mysqlPassword())
            .doesNotContain(environment.minioEndpoint())
            .doesNotContain(environment.minioAccessKey())
            .doesNotContain(environment.minioSecretKey())
            .doesNotContain(environment.minioBucket())
            .doesNotContain(environment.minioSourceBucket())
            .doesNotContain(environment.workRoot().toString())
            .doesNotContain(environment.package18497().toString())
            .doesNotContain(environment.package18498().toString())
            .doesNotContain(environment.source18497().toString())
            .doesNotContain(environment.source18498().toString());
        stored.forEach(row -> assertThat(evidence)
            .doesNotContain(row.objectKey())
            .doesNotContain(row.objectVersion()));
        runs.forEach(run -> assertThat(evidence)
            .doesNotContain(run.canonical().sourceFixture().objectKey())
            .doesNotContain(run.canonical().sourceFixture().objectVersion()));
    }

    private static List<String> fieldNames(JsonNode object) {
        List<String> fields = new ArrayList<>();
        object.fieldNames().forEachRemaining(fields::add);
        return fields;
    }

    private static CanonicalFixture insertCanonicalFixture(
        JdbcTemplate jdbc,
        CandidateSpec candidate,
        VerifiedBimArtifactPackage verified,
        SourceFixture sourceFixture
    ) {
        long fileId = candidate.formalFileId();
        long sourceStorageObjectId = 300_000L + fileId;
        long sourceObjectVersionId = 400_000L + fileId;
        long revisionId = 500_000L + fileId;
        long sourceRevisionObjectId = 600_000L + fileId;
        long modelId = 700_000L + fileId;
        String assetUuid = UUID.nameUUIDFromBytes(
            ("bim-lw-canary2-file-" + fileId)
                .getBytes(StandardCharsets.UTF_8)
        ).toString();
        String originalName = "formal-file-" + fileId + ".ifc";

        jdbc.update("""
            INSERT INTO data_file_resources (
                id, asset_uuid, project_id, original_name, file_kind,
                mime_type, size_bytes, storage_uri, checksum,
                process_status, processed_at, source_state
            ) VALUES (?, ?, ?, ?, 'MODEL', ?, ?, ?, ?, 'READY', NOW(),
                      'SOURCE_ACTIVE')
            """,
            fileId,
            assetUuid,
            PROJECT_ID,
            originalName,
            SOURCE_MIME,
            verified.source().sizeBytes(),
            "canary2://source-identity/" + fileId,
            verified.source().checksum()
        );

        // The source fixture is a byte-exact copy in a separate disposable,
        // versioned bucket. It proves the canonical binding without mixing
        // source versions into the 18-version artifact bucket.
        jdbc.update("""
            INSERT INTO data_storage_objects (
                id, provider, bucket, object_key, object_version,
                checksum, content_type, size_bytes,
                storage_state, migration_status, last_verified_at
            ) VALUES (?, 'MINIO', ?, ?, ?, ?, ?, ?,
                      'OBJECT_STORED', 'COMPLETED', NOW())
            """,
            sourceStorageObjectId,
            sourceFixture.bucket(),
            sourceFixture.objectKey(),
            sourceFixture.objectVersion(),
            verified.source().checksum(),
            SOURCE_MIME,
            verified.source().sizeBytes()
        );
        jdbc.update("""
            INSERT INTO data_file_object_versions (
                id, file_id, storage_object_id, version_no, active,
                storage_state, migration_status, checksum,
                content_type, size_bytes, last_verified_at
            ) VALUES (?, ?, ?, '1', 1, 'OBJECT_STORED', 'COMPLETED',
                      ?, ?, ?, NOW())
            """,
            sourceObjectVersionId,
            fileId,
            sourceStorageObjectId,
            verified.source().checksum(),
            SOURCE_MIME,
            verified.source().sizeBytes()
        );
        jdbc.update("""
            INSERT INTO data_file_revisions (
                id, project_id, file_id, revision_no, version_label,
                source_upload_session_id, original_name, mime_type,
                size_bytes, checksum, status, processed_at
            ) VALUES (?, ?, ?, 1, 'CANARY2-V1', ?, ?, ?, ?, ?, 'READY', NOW())
            """,
            revisionId,
            PROJECT_ID,
            fileId,
            "canary2-source-session-" + fileId,
            originalName,
            SOURCE_MIME,
            verified.source().sizeBytes(),
            verified.source().checksum()
        );
        jdbc.update("""
            INSERT INTO data_file_revision_objects (
                id, project_id, file_id, revision_id, object_version_id,
                binding_type, current_read
            ) VALUES (?, ?, ?, ?, ?, 'UPLOAD_SOURCE', 1)
            """,
            sourceRevisionObjectId,
            PROJECT_ID,
            fileId,
            revisionId,
            sourceObjectVersionId
        );
        jdbc.update("""
            INSERT INTO data_model_integrations (
                id, project_id, name, model_file_id, published_revision_id,
                version_no, status
            ) VALUES (?, ?, ?, ?, ?, 'CANARY2-V1', 'PUBLISHED')
            """,
            modelId,
            PROJECT_ID,
            "canary2-model-" + fileId,
            fileId,
            revisionId
        );
        assertThat(jdbc.update("""
            UPDATE data_file_resources
            SET current_revision_id = ?
            WHERE project_id = ? AND id = ?
            """, revisionId, PROJECT_ID, fileId)).isEqualTo(1);
        return new CanonicalFixture(
            PROJECT_ID,
            fileId,
            modelId,
            revisionId,
            sourceRevisionObjectId,
            sourceObjectVersionId,
            sourceStorageObjectId,
            assetUuid,
            sourceFixture
        );
    }

    private static void insertIsolationProject(JdbcTemplate jdbc) {
        jdbc.update("""
            INSERT INTO core_projects (
                id, code, name, industry_type, status, asset_status
            ) VALUES (?, 'BIM-LW-CANARY2-ISOLATED',
                      'BIM-LW CANARY-2 isolated test project',
                      'BUILDING', 'ACTIVE', 'ACTIVE')
            """, PROJECT_ID);
    }

    private static void migrateExactlyToV84(Environment environment) {
        Flyway.configure()
            .dataSource(
                environment.mysqlUrl(),
                environment.mysqlUser(),
                environment.mysqlPassword()
            )
            .locations("classpath:db/migration")
            .target("84")
            .cleanDisabled(true)
            .load()
            .migrate();
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            environment.mysqlUrl(),
            environment.mysqlUser(),
            environment.mysqlPassword()
        );
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        assertThat(jdbc.queryForObject("""
            SELECT version
            FROM flyway_schema_history
            WHERE success = 1 AND version IS NOT NULL
            ORDER BY installed_rank DESC
            LIMIT 1
            """, String.class)).isEqualTo("84");
        assertThat(queryLong(jdbc, """
            SELECT COUNT(*)
            FROM flyway_schema_history
            WHERE success = 1 AND CAST(version AS UNSIGNED) > 84
            """)).isZero();
    }

    private static void assertFreshSchema(Environment environment) {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
            environment.mysqlUrl(),
            environment.mysqlUser(),
            environment.mysqlPassword()
        );
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        assertThat(queryLong(jdbc, """
            SELECT COUNT(*)
            FROM information_schema.tables
            WHERE table_schema = ?
            """, environment.mysqlSchema()))
            .as("CANARY-2 must start from an empty disposable schema")
            .isZero();
    }

    private static void assertFreshBucketAbsent(
        MinioClient minio,
        String bucket
    ) throws Exception {
        assertThat(minio.bucketExists(
            BucketExistsArgs.builder().bucket(bucket).build()
        )).as("CANARY-2 must start from a fresh bucket").isFalse();
    }

    private static void prepareFreshVersionedBucket(
        MinioClient minio,
        String bucket
    ) throws Exception {
        assertThat(minio.bucketExists(
            BucketExistsArgs.builder().bucket(bucket).build()
        )).as("CANARY-2 must start from a fresh bucket").isFalse();
        minio.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
        minio.setBucketVersioning(
            SetBucketVersioningArgs.builder()
                .bucket(bucket)
                .config(new VersioningConfiguration(
                    VersioningConfiguration.Status.ENABLED,
                    false
                ))
                .build()
        );
        assertThat(minio.getBucketVersioning(
            GetBucketVersioningArgs.builder().bucket(bucket).build()
        ).status()).isEqualTo(VersioningConfiguration.Status.ENABLED);
    }

    private static StorageProperties storageProperties(
        Environment environment
    ) {
        StorageProperties properties = new StorageProperties();
        StorageProperties.ObjectStorageProvider minio =
            new StorageProperties.ObjectStorageProvider();
        minio.setEnabled(true);
        minio.setEndpoint(environment.minioEndpoint());
        minio.setAccessKey(environment.minioAccessKey());
        minio.setSecretKey(environment.minioSecretKey());
        // The explicit bucket already has the production "-bim-lw" suffix,
        // so StorageService cannot derive or touch any neighbouring bucket.
        minio.setDefaultBucket(environment.minioBucket());
        properties.setMinio(minio);
        return properties;
    }

    private static StorageService transactionalProxy(
        StorageService target,
        DataSourceTransactionManager transactionManager
    ) {
        ProxyFactory proxy = new ProxyFactory(target);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(
            transactionManager,
            new AnnotationTransactionAttributeSource()
        ));
        return (StorageService) proxy.getProxy();
    }

    private static BimArtifactSemanticValidator.FragmentsProbe
    restrictedDockerProbe(Environment environment) {
        BimFragmentsProbeHostRuntimeIdentity host =
            new BimFragmentsProbeHostRuntimeIdentity(
                environment.hostUid(),
                environment.hostGid(),
                environment.hostHome(),
                environment.xdgRuntimeDirectory()
            );
        BimFragmentsProbeCommandFactory commandFactory = invocation ->
            dockerProbeCommand(environment, invocation);
        BimFragmentsProbeRuntime runtime = new BimFragmentsProbeRuntime(
            commandFactory,
            new BimFragmentsProbeProcessRunner(
                host,
                Duration.ofMinutes(10)
            ),
            new BimFragmentsProbeResultParser()
        );
        return new RestrictedFragmentsProbeAdapter(
            runtime,
            environment.probeWorkRoot()
        );
    }

    private static BimFragmentsProbeCommand dockerProbeCommand(
        Environment environment,
        BimFragmentsProbeInvocation invocation
    ) {
        try {
            Path inputRoot = invocation.inputRoot().toRealPath();
            Path snapshot = invocation.snapshotPath().toRealPath();
            Path outputRoot = invocation.outputRoot().toRealPath();
            BasicFileAttributes attributes = Files.readAttributes(
                invocation.snapshotPath(),
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (
                !attributes.isRegularFile()
                    || attributes.isSymbolicLink()
                    || !snapshot.startsWith(inputRoot)
                    || !snapshot.getFileName().toString().endsWith(".frag")
                    || attributes.size() != invocation.expectedSizeBytes()
                    || !SHA_256.matcher(invocation.expectedSha256()).matches()
                    || unsafePath(snapshot)
                    || unsafePath(outputRoot)
            ) {
                throw new IllegalStateException("unsafe fragments probe input");
            }
            Path result = outputRoot.resolve("result.json");
            if (Files.exists(result, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalStateException("fragments probe result exists");
            }
            String containerName = "bim-lw-canary2-probe-"
                + environment.runId()
                + "-"
                + UUID.randomUUID().toString().replace("-", "");
            Path cidFile = environment.workRoot()
                .resolve("probe-cids")
                .resolve(containerName + ".cid");
            if (
                !Files.isDirectory(cidFile.getParent())
                    || Files.exists(cidFile, LinkOption.NOFOLLOW_LINKS)
                    || unsafePath(cidFile)
            ) {
                throw new IllegalStateException("unsafe fragments probe cidfile");
            }
            List<String> command = new ArrayList<>();
            command.add(environment.dockerBinary().toString());
            command.addAll(List.of(
                "run",
                "--rm",
                "--name=" + containerName,
                "--cidfile=" + cidFile,
                "--label=com.zhuoyu.bim-lw.canary2=" + environment.runId(),
                "--label=com.zhuoyu.bim-lw.role=probe",
                "--pull=never",
                "--network=none",
                "--read-only",
                "--cap-drop=ALL",
                "--security-opt=no-new-privileges",
                "--user=" + environment.hostUid() + ":" + environment.hostGid(),
                "--pids-limit=128",
                "--cpus=2",
                "--memory=3072m",
                "--memory-swap=3072m",
                "--tmpfs=/tmp:rw,noexec,nosuid,nodev,size=64m",
                "--env=HOME=/tmp",
                "--env=TMPDIR=/tmp",
                "--env=NODE_OPTIONS=--max-old-space-size=2304",
                "--mount=type=bind,src=" + snapshot
                    + ",dst=/input/model.frag,readonly",
                "--mount=type=bind,src=" + outputRoot
                    + ",dst=/output",
                environment.fragmentsImage(),
                "/app/dist/src/fragments-probe-cli.js",
                "--input-root",
                "/input",
                "--input",
                "/input/model.frag",
                "--output-root",
                "/output",
                "--output",
                "/output/result.json",
                "--expected-sha256",
                invocation.expectedSha256(),
                "--expected-size",
                Long.toString(invocation.expectedSizeBytes()),
                "--worker-build-id",
                environment.fragmentsWorkerBuildId()
            ));
            return new BimFragmentsProbeCommand(
                command,
                List.of(
                    "/usr/bin/true"
                ),
                result,
                invocation.expectedSha256(),
                invocation.expectedSizeBytes(),
                environment.fragmentsWorkerBuildId()
            );
        } catch (RuntimeException known) {
            throw known;
        } catch (Exception failure) {
            throw new IllegalStateException("unsafe fragments probe input", failure);
        }
    }

    private static boolean unsafePath(Path path) {
        String value = path.toString();
        return value.indexOf('\0') >= 0
            || value.indexOf('\n') >= 0
            || value.indexOf('\r') >= 0
            || value.contains(",");
    }

    private static List<CandidateSpec> candidates(Environment environment) {
        return List.of(
            new CandidateSpec(
                18_497L,
                environment.package18497(),
                environment.source18497(),
                "77d1872ecc1def057afc3c73e873d65eb8429d8b64b272fa96094cbb3dc3acf1",
                "244a72a8a6a6363a62bb6d6f3767a554eb4fed3595ee37e30394b0f5caa66333",
                34_639_036L,
                5_667L,
                1_572_662L
            ),
            new CandidateSpec(
                18_498L,
                environment.package18498(),
                environment.source18498(),
                "c6a4ead6127e60df880434907865dda11441e03565645f0f9c9d3e99d1e25de9",
                "b038aaa5482f0fc3fdd8c16bc08097a5bcdc92144e080c44b8e669cee6dec0ab",
                35_589_609L,
                5_749L,
                1_626_892L
            )
        );
    }

    private static FullRead fullRead(InputStream input, int prefixLength)
        throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        ByteArrayOutputStream prefix = new ByteArrayOutputStream(prefixLength);
        byte[] buffer = new byte[1024 * 1024];
        long total = 0L;
        int read;
        while ((read = input.read(buffer)) != -1) {
            digest.update(buffer, 0, read);
            int remaining = prefixLength - prefix.size();
            if (remaining > 0) {
                prefix.write(buffer, 0, Math.min(read, remaining));
            }
            total += read;
        }
        return new FullRead(
            HexFormat.of().formatHex(digest.digest()),
            total,
            prefix.toByteArray()
        );
    }

    private static String sha256(InputStream input) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[1024 * 1024];
        int read;
        while ((read = input.read(buffer)) != -1) {
            digest.update(buffer, 0, read);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(bytes)
            );
        } catch (Exception impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String digest(String value) {
        return digest(value.getBytes(StandardCharsets.UTF_8));
    }

    private static long queryLong(
        JdbcTemplate jdbc,
        String sql,
        Object... parameters
    ) {
        Long value = jdbc.queryForObject(sql, Long.class, parameters);
        return value == null ? 0L : value;
    }

    private record CandidateSpec(
        long formalFileId,
        Path packageRoot,
        Path sourceSnapshot,
        String sourceChecksum,
        String manifestChecksum,
        long sourceSizeBytes,
        long componentCount,
        long triangleCount
    ) {
    }

    private record SourceFixture(
        String bucket,
        String objectKey,
        String objectVersion,
        String checksum,
        long sizeBytes
    ) {
    }

    private record PreparedCandidate(
        CandidateSpec candidate,
        VerifiedBimArtifactPackage verified,
        CanonicalFixture canonical
    ) {
    }

    private record CanonicalFixture(
        long projectId,
        long fileId,
        long modelId,
        long revisionId,
        long sourceRevisionObjectId,
        long sourceObjectVersionId,
        long sourceStorageObjectId,
        String canonicalAssetUuid,
        SourceFixture sourceFixture
    ) {
    }

    private record PublicationRun(
        CandidateSpec candidate,
        VerifiedBimArtifactPackage verified,
        CanonicalFixture canonical,
        BimLwV2PublicationRepository.CreateJobCommand createJobCommand,
        BimLwV2AttemptClaim claim,
        String leaseOwner,
        BimLwV2CandidatePublicationOrchestrator.CandidatePublicationResult result
    ) {
    }

    private record CanonicalBindingRow(
        long fileId,
        long projectId,
        String assetUuid,
        long currentRevisionId,
        long modelId,
        long publishedRevisionId,
        long revisionId,
        long sourceRevisionObjectId,
        long sourceObjectVersionId,
        String checksum,
        long sizeBytes,
        String provider,
        String storageState,
        String migrationStatus,
        String bucket,
        String objectKey,
        String objectVersion
    ) {
    }

    private record OutboxRow(
        String eventId,
        String idempotencyKey,
        String eventType,
        long artifactSetId,
        long projectId,
        long modelId,
        long fileId,
        long revisionId,
        long sourceObjectVersionId,
        String desiredProfile,
        String payloadJson,
        String status,
        int deliveryAttempts
    ) {
    }

    private record StoredArtifact(
        long artifactSetId,
        String slotCode,
        long storageObjectId,
        String bucket,
        String objectKey,
        String objectVersion,
        String checksum,
        String contentType,
        long sizeBytes,
        String migrationStatus,
        boolean deleted
    ) {
    }

    private record FullRead(String sha256, long sizeBytes, byte[] prefix) {
        private FullRead {
            prefix = prefix.clone();
        }

        @Override
        public byte[] prefix() {
            return prefix.clone();
        }
    }

    private record RemoteReadSummary(int fullChecksumReads, int rangeReads) {
    }

    private static final class RecordingFragmentsProbe
        implements BimArtifactSemanticValidator.FragmentsProbe {

        private final BimArtifactSemanticValidator.FragmentsProbe delegate;
        private final Map<
            String,
            BimArtifactSemanticValidator.FragmentsProbeResult
        > results = new LinkedHashMap<>();

        private RecordingFragmentsProbe(
            BimArtifactSemanticValidator.FragmentsProbe delegate
        ) {
            this.delegate = Objects.requireNonNull(delegate, "delegate");
        }

        @Override
        public synchronized BimArtifactSemanticValidator.FragmentsProbeResult
        inspect(BimArtifactSemanticValidator.FragmentsSnapshot snapshot)
            throws Exception {
            BimArtifactSemanticValidator.FragmentsProbeResult result =
                delegate.inspect(snapshot);
            assertThat(results.putIfAbsent(snapshot.checksum(), result)).isNull();
            return result;
        }

        private synchronized Map<
            String,
            BimArtifactSemanticValidator.FragmentsProbeResult
        > results() {
            return Map.copyOf(results);
        }
    }

    private record Environment(
        String runId,
        String mysqlUrl,
        String mysqlSchema,
        String mysqlUser,
        String mysqlPassword,
        String minioEndpoint,
        String minioAccessKey,
        String minioSecretKey,
        String minioBucket,
        String minioSourceBucket,
        Path inputRoot,
        Path package18497,
        Path package18498,
        Path source18497,
        Path source18498,
        Path workRoot,
        Path probeWorkRoot,
        Path dockerBinary,
        String fragmentsImage,
        String fragmentsWorkerBuildId,
        long hostUid,
        long hostGid,
        Path hostHome,
        Path xdgRuntimeDirectory
    ) {

        private static Environment fromEnvironment() throws Exception {
            Map<String, String> values = System.getenv();
            String image = required(values, "BIM_LW_CANARY2_FRAGMENTS_IMAGE");
            Matcher pinned = PINNED_IMAGE.matcher(image);
            if (!pinned.matches()) {
                throw new IllegalStateException(
                    "BIM_LW_CANARY2_FRAGMENTS_IMAGE must be digest pinned"
                );
            }
            Path workRoot = Path.of(required(
                values,
                "BIM_LW_CANARY2_WORK_ROOT"
            )).toRealPath();
            Path probeWorkRoot = Path.of(required(
                values,
                "BIM_LW_CANARY2_PROBE_WORK_ROOT"
            )).toRealPath();
            return new Environment(
                required(values, "BIM_LW_CANARY2_RUN_ID"),
                required(values, "BIM_LW_CANARY2_MYSQL_URL"),
                required(values, "BIM_LW_CANARY2_MYSQL_SCHEMA"),
                required(values, "BIM_LW_CANARY2_MYSQL_USER"),
                required(values, "BIM_LW_CANARY2_MYSQL_PASSWORD"),
                required(values, "BIM_LW_CANARY2_MINIO_ENDPOINT"),
                required(values, "BIM_LW_CANARY2_MINIO_ACCESS_KEY"),
                required(values, "BIM_LW_CANARY2_MINIO_SECRET_KEY"),
                required(values, "BIM_LW_CANARY2_MINIO_BUCKET"),
                required(values, "BIM_LW_CANARY2_MINIO_SOURCE_BUCKET"),
                exactExistingPath(values, "BIM_LW_CANARY2_INPUT_ROOT"),
                exactExistingPath(values, "BIM_LW_CANARY2_PACKAGE_18497"),
                exactExistingPath(values, "BIM_LW_CANARY2_PACKAGE_18498"),
                exactExistingPath(values, "BIM_LW_CANARY2_SOURCE_18497"),
                exactExistingPath(values, "BIM_LW_CANARY2_SOURCE_18498"),
                workRoot,
                probeWorkRoot,
                Path.of(required(values, "BIM_LW_CANARY2_DOCKER_BIN"))
                    .toRealPath(),
                image,
                "sha256:" + pinned.group(1),
                positiveLong(values, "BIM_LW_CANARY2_HOST_UID"),
                positiveLong(values, "BIM_LW_CANARY2_HOST_GID"),
                Path.of(required(values, "BIM_LW_CANARY2_HOST_HOME"))
                    .toRealPath(),
                Path.of(required(values, "BIM_LW_CANARY2_XDG_RUNTIME_DIR"))
                    .toRealPath()
            );
        }

        private void requireDisposable() throws Exception {
            if (!runId.matches("[a-z0-9]{6,12}")) {
                failClosed("run ID is not a disposable token");
            }
            String expectedSchema = "bim_lw_canary2_" + runId;
            String expectedUser = expectedSchema;
            String expectedBucket = "bim-lw-canary2-" + runId + "-bim-lw";
            String expectedSourceBucket =
                "bim-lw-canary2-" + runId + "-source";
            Path expectedWorkRoot = Path.of(
                "/tmp/bim-lw-canary2-" + runId
            ).toRealPath();
            requireRunOwnedInputs();
            if (!mysqlSchema.equals(expectedSchema)) {
                failClosed("MySQL schema is not disposable");
            }
            Pattern mysqlPattern = Pattern.compile(
                "^jdbc:mysql://127\\.0\\.0\\.1:([0-9]{4,5})/"
                    + Pattern.quote(mysqlSchema)
                    + "\\?allowPublicKeyRetrieval=true&serverTimezone=UTC"
                    + "&useSSL=false$"
            );
            Matcher mysql = mysqlPattern.matcher(mysqlUrl);
            if (!mysql.matches()) {
                failClosed("MySQL URL is not the exact isolated URL");
            }
            int mysqlPort = Integer.parseInt(mysql.group(1));
            requireIsolatedPort(mysqlPort, "MySQL");
            if (
                !mysqlUser.equals(expectedUser)
                    || mysqlPassword.length() < 16
            ) {
                failClosed("MySQL credentials are not test-scoped");
            }

            Matcher endpoint = Pattern.compile(
                "^http://127\\.0\\.0\\.1:([0-9]{4,5})$"
            ).matcher(minioEndpoint);
            if (!endpoint.matches()) {
                failClosed("MinIO endpoint is not isolated loopback");
            }
            int minioPort = Integer.parseInt(endpoint.group(1));
            requireIsolatedPort(minioPort, "MinIO");
            if (
                !minioAccessKey.matches("canary2-[a-z0-9]{8,24}")
                    || minioSecretKey.length() < 16
                    || !minioBucket.equals(expectedBucket)
                    || !minioSourceBucket.equals(expectedSourceBucket)
                    || minioBucket.length() > 63
                    || minioSourceBucket.length() > 63
            ) {
                failClosed("MinIO identity is not test-scoped");
            }

            if (
                !workRoot.equals(expectedWorkRoot)
                    || !probeWorkRoot.equals(workRoot.resolve("probe"))
                    || !Files.isDirectory(probeWorkRoot)
                    || !Files.isExecutable(dockerBinary)
                    || hostUid <= 0
                    || hostGid <= 0
                    || !Files.isDirectory(hostHome)
                    || !xdgRuntimeDirectory.equals(workRoot.resolve("xdg"))
                    || mysqlPort == minioPort
            ) {
                failClosed("local runtime paths are not disposable and explicit");
            }
            if (!PINNED_IMAGE.matcher(fragmentsImage).matches()) {
                failClosed("fragments image is not digest pinned");
            }
        }

        private void requireRunOwnedInputs() throws Exception {
            Path expectedRoot = Path.of("/tmp")
                .toRealPath()
                .resolve("bim-lw2-e1-" + runId);
            if (
                !inputRoot.equals(expectedRoot)
                    || !Files.isDirectory(inputRoot, LinkOption.NOFOLLOW_LINKS)
                    || !Files.getPosixFilePermissions(inputRoot).equals(Set.of(
                        PosixFilePermission.OWNER_READ,
                        PosixFilePermission.OWNER_WRITE,
                        PosixFilePermission.OWNER_EXECUTE
                    ))
                    || !package18497.equals(expectedRoot.resolve(
                        "attempts/18497/output/fragments-candidate-stage/"
                            + "candidate-package"
                    ))
                    || !package18498.equals(expectedRoot.resolve(
                        "attempts/18498/output/fragments-candidate-stage/"
                            + "candidate-package"
                    ))
                    || !source18497.equals(expectedRoot.resolve(
                        "attempts/18497/input/source.ifc"
                    ))
                    || !source18498.equals(expectedRoot.resolve(
                        "attempts/18498/input/source.ifc"
                    ))
            ) {
                failClosed("source/package paths are not current-run inputs");
            }
        }

        private static Path exactExistingPath(
            Map<String, String> values,
            String name
        ) throws Exception {
            Path supplied = Path.of(required(values, name));
            if (
                !supplied.isAbsolute()
                    || !supplied.normalize().equals(supplied)
                    || Files.isSymbolicLink(supplied)
            ) {
                failClosed(name + " must be an exact absolute non-link path");
            }
            Path real = supplied.toRealPath();
            if (!real.equals(supplied)) {
                failClosed(name + " may not traverse symbolic links");
            }
            return real;
        }

        private static void requireIsolatedPort(int port, String service) {
            if (
                port < 20_000
                    || port > 60_999
                    || Set.of(3306, 8080, 9000, 18184).contains(port)
            ) {
                failClosed(service + " port is not disposable");
            }
        }

        private static String required(
            Map<String, String> values,
            String name
        ) {
            String value = values.get(name);
            if (value == null || value.isBlank()) {
                throw new IllegalStateException(name + " must be explicit");
            }
            return value.trim();
        }

        private static long positiveLong(
            Map<String, String> values,
            String name
        ) {
            try {
                long value = Long.parseLong(required(values, name));
                if (value <= 0L) throw new NumberFormatException();
                return value;
            } catch (NumberFormatException failure) {
                throw new IllegalStateException(name + " must be positive");
            }
        }

        private static void failClosed(String message) {
            throw new IllegalStateException("CANARY-2 refused: " + message);
        }
    }
}
