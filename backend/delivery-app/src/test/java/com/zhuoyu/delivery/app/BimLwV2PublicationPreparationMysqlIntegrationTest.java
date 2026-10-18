package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactPayloadSlot;
import com.zhuoyu.delivery.shared.contract.bimlw.BimProfile;
import com.zhuoyu.delivery.visualization.bimlw.application.binding.BimLwV2ManifestBinder;
import com.zhuoyu.delivery.visualization.bimlw.application.projection.ComponentProjectionSeed;
import com.zhuoyu.delivery.visualization.bimlw.application.validation.BimArtifactSemanticValidator;
import com.zhuoyu.delivery.visualization.bimlw.artifact.VerifiedBimArtifactPackage;
import com.zhuoyu.delivery.visualization.bimlw.domain.BimOutputSlot;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationPreparationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2PublicationRepository;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2DesiredTarget;
import com.zhuoyu.delivery.visualization.bimlw.port.ArtifactStorePort;
import com.zhuoyu.delivery.visualization.bimlw.port.BimLwV2PublicationEvidenceGate;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * Real MySQL 8.4 evidence for the transaction that prepares one validated
 * BIM-LW V2 8+1 artifact batch for READY publication.
 */
class BimLwV2PublicationPreparationMysqlIntegrationTest {

    private static final String PACKAGE_SCHEMA_VERSION =
        BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION;
    private static final String WORKER_BUILD_ID = "worker-build-mysql-test";
    private static final String CONVERTER_VERSION = "converter-mysql-test";
    private static final String CONFIG_DIGEST = digest("mysql-config");
    private static final String PROVIDER_ID = "IFC_OPEN_SOURCE";
    private static final String CONVERTER_NAME = "THAT_OPEN_FRAGMENTS";
    private static final String LEASE_OWNER = "mysql-preparation-worker";

    @Test
    @EnabledIfEnvironmentVariable(
        named = "BIM_LW_V2_PREPARATION_SUCCESS_URL",
        matches = ".+"
    )
    void preparesOneExactSnapshotAndReplaysWithoutResolvingStorageAgain()
        throws Exception {
        String url = requiredEnvironment("BIM_LW_V2_PREPARATION_SUCCESS_URL");
        migrate(url);
        RecordingArtifactStore store = new RecordingArtifactStore();
        PreparationScenario scenario = createScenario(url, "prepare-success", store);

        var first = scenario.repository().prepareVisualPublication(
            scenario.prepareCommand()
        );
        var replay = scenario.repository().prepareVisualPublication(
            scenario.prepareCommand()
        );

        assertThat(first.changed()).isTrue();
        assertThat(replay.changed()).isFalse();
        assertThat(replay.artifactSetId()).isEqualTo(first.artifactSetId());
        assertThat(replay.artifactSetDigest()).isEqualTo(first.artifactSetDigest());
        assertThat(store.resolveCalls()).isEqualTo(1);
        assertPreparedSnapshot(url, scenario.attemptId(), 1, "PUBLISHING");
    }

    @Test
    @EnabledIfEnvironmentVariable(
        named = "BIM_LW_V2_PREPARATION_ROLLBACK_URL",
        matches = ".+"
    )
    void projectionFailureRollsBackArtifactSetSlotsAndProjection()
        throws Exception {
        String url = requiredEnvironment("BIM_LW_V2_PREPARATION_ROLLBACK_URL");
        migrate(url);
        RecordingArtifactStore store = new RecordingArtifactStore();
        PreparationScenario scenario = createScenario(url, "projection-rollback", store);
        String trigger = "bim_lw_test_reject_projection";
        try (Connection connection = connection(url)) {
            dropTrigger(connection, trigger);
            execute(connection, """
                CREATE TRIGGER %s
                BEFORE INSERT ON visualization_bim_lw_component_projection_headers
                FOR EACH ROW
                SIGNAL SQLSTATE '45000'
                  SET MESSAGE_TEXT = 'forced projection failure'
                """.formatted(trigger));
        }

        try {
            assertThatThrownBy(() -> scenario.repository().prepareVisualPublication(
                scenario.prepareCommand()
            )).isInstanceOf(RuntimeException.class);
            assertPreparedSnapshot(url, scenario.attemptId(), 0, "VALIDATING");
        } finally {
            try (Connection connection = connection(url)) {
                dropTrigger(connection, trigger);
            }
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(
        named = "BIM_LW_V2_PREPARATION_ROLLBACK_URL",
        matches = ".+"
    )
    void finalAttemptCompareAndSetFailureRollsBackTheWholePreparation()
        throws Exception {
        String url = requiredEnvironment("BIM_LW_V2_PREPARATION_ROLLBACK_URL");
        migrate(url);
        RecordingArtifactStore store = new RecordingArtifactStore();
        PreparationScenario scenario = createScenario(url, "cas-rollback", store);
        String trigger = "bim_lw_test_reject_publishing";
        try (Connection connection = connection(url)) {
            dropTrigger(connection, trigger);
            execute(connection, """
                CREATE TRIGGER %s
                BEFORE UPDATE ON visualization_bim_lw_attempts
                FOR EACH ROW
                SIGNAL SQLSTATE '45000'
                  SET MESSAGE_TEXT = 'forced final CAS failure'
                """.formatted(trigger));
        }

        try {
            assertThatThrownBy(() -> scenario.repository().prepareVisualPublication(
                scenario.prepareCommand()
            )).isInstanceOf(RuntimeException.class);
            assertPreparedSnapshot(url, scenario.attemptId(), 0, "VALIDATING");
        } finally {
            try (Connection connection = connection(url)) {
                dropTrigger(connection, trigger);
            }
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(
        named = "BIM_LW_V2_PREPARATION_CONCURRENCY_URL",
        matches = ".+"
    )
    void concurrentFirstPreparationAndReplayReadOneCurrentSnapshot()
        throws Exception {
        String url = requiredEnvironment("BIM_LW_V2_PREPARATION_CONCURRENCY_URL");
        migrate(url);
        CountDownLatch resolverEntered = new CountDownLatch(1);
        CountDownLatch releaseResolver = new CountDownLatch(1);
        RecordingArtifactStore store = new RecordingArtifactStore(
            resolverEntered,
            releaseResolver
        );
        PreparationScenario scenario = createScenario(url, "prepare-race", store);
        BimLwV2PublicationPreparationRepository secondRepository =
            preparationRepository(url, store);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> scenario.repository()
                .prepareVisualPublication(scenario.prepareCommand()));
            assertThat(resolverEntered.await(10, TimeUnit.SECONDS)).isTrue();

            CountDownLatch secondStarted = new CountDownLatch(1);
            var second = executor.submit(() -> {
                secondStarted.countDown();
                return secondRepository.prepareVisualPublication(
                    scenario.prepareCommand()
                );
            });
            assertThat(secondStarted.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(second.isDone()).isFalse();
            releaseResolver.countDown();

            var results = List.of(
                first.get(20, TimeUnit.SECONDS),
                second.get(20, TimeUnit.SECONDS)
            );
            assertThat(results).extracting(
                BimLwV2PublicationPreparationRepository.PreparationResult::changed
            ).containsExactlyInAnyOrder(true, false);
            assertThat(results).extracting(
                BimLwV2PublicationPreparationRepository
                    .PreparationResult::artifactSetId
            ).containsOnly(results.getFirst().artifactSetId());
            assertThat(store.resolveCalls()).isEqualTo(1);
            assertPreparedSnapshot(url, scenario.attemptId(), 1, "PUBLISHING");
        } finally {
            releaseResolver.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private static PreparationScenario createScenario(
        String url,
        String seed,
        RecordingArtifactStore store
    ) throws Exception {
        CanonicalFixture canonical;
        String canonicalAssetUuid;
        try (Connection connection = connection(url)) {
            canonical = insertCanonicalFixture(connection, seed);
            canonicalAssetUuid = queryString(connection, """
                SELECT asset_uuid
                FROM data_file_resources
                WHERE id = %d
                """.formatted(canonical.fileId()));
        }

        BimLwV2PublicationRepository publicationRepository = publicationRepository(url);
        long jobId = publicationRepository.createOrFindJob(
            new BimLwV2PublicationRepository.CreateJobCommand(
                digest(seed + "-job"),
                canonical.projectId(),
                canonical.modelId(),
                canonical.fileId(),
                canonical.revisionId(),
                canonical.revisionObjectId(),
                canonical.sourceObjectVersionId(),
                "BIM_VIEW",
                PACKAGE_SCHEMA_VERSION,
                WORKER_BUILD_ID,
                CONVERTER_VERSION,
                CONFIG_DIGEST,
                canonical.sourceChecksum(),
                canonical.sourceSize(),
                "application/x-step"
            )
        );
        String fencingToken = digest(seed + "-fence");
        var started = publicationRepository.startAttempt(
            new BimLwV2PublicationRepository.StartAttemptCommand(
                jobId,
                PROVIDER_ID,
                WORKER_BUILD_ID,
                CONVERTER_VERSION,
                "provider-mysql-test",
                CONFIG_DIGEST,
                fencingToken,
                LEASE_OWNER,
                300
            )
        );
        BimLwV2AttemptClaim claim = new BimLwV2AttemptClaim(
            started.attemptId(),
            jobId,
            started.leaseEpoch(),
            fencingToken
        );
        BimLwV2DesiredTarget desiredTarget = new BimLwV2DesiredTarget(
            WORKER_BUILD_ID,
            CONVERTER_VERSION,
            CONFIG_DIGEST
        );
        PreparedEvidence evidence = preparedEvidence(
            canonical,
            canonicalAssetUuid,
            claim,
            desiredTarget,
            seed
        );
        BimLwV2PublicationPreparationRepository repository =
            preparationRepository(url, store);
        var beginResult = repository.beginValidation(
            new BimLwV2PublicationPreparationRepository.BeginValidationCommand(
                claim,
                LEASE_OWNER,
                desiredTarget,
                evidence.batchHandle(),
                evidence.attemptHandle(),
                evidence.idempotencyKey()
            )
        );
        assertThat(beginResult.changed()).isTrue();
        List<ArtifactStorePort.V2ResolvedPublicationArtifact> resolved;
        try (Connection connection = connection(url)) {
            resolved = insertStagedPublicationObjects(
                connection,
                seed,
                evidence.prepareCommand().resolverCommand()
            );
        }
        store.resolveWith(resolved);
        return new PreparationScenario(
            repository,
            evidence.prepareCommand(),
            started.attemptId()
        );
    }

    private static PreparedEvidence preparedEvidence(
        CanonicalFixture canonical,
        String canonicalAssetUuid,
        BimLwV2AttemptClaim claim,
        BimLwV2DesiredTarget desiredTarget,
        String seed
    ) {
        ArtifactStorePort.V2BatchHandle batchHandle =
            new ArtifactStorePort.V2BatchHandle(
                "bimbatch_" + digest(seed + "-batch")
            );
        ArtifactStorePort.V2AttemptHandle attemptHandle =
            new ArtifactStorePort.V2AttemptHandle(
                "bimattempt_" + digest(seed + "-attempt")
            );
        ArtifactStorePort.V2IdempotencyKey idempotencyKey =
            new ArtifactStorePort.V2IdempotencyKey(
                "bimcmd_" + digest(seed + "-command")
            );
        ArtifactStorePort.V2PayloadStageResult stage = payloadStage(
            batchHandle,
            attemptHandle,
            idempotencyKey
        );
        BimLwV2ManifestBinder.BoundUnvalidatedManifest bound =
            new BimLwV2ManifestBinder().bind(
                new BimLwV2ManifestBinder.CanonicalTarget(
                    Long.toString(canonical.projectId()),
                    Long.toString(canonical.modelId()),
                    canonicalAssetUuid,
                    Long.toString(canonical.fileId()),
                    Long.toString(canonical.revisionId()),
                    Long.toString(canonical.sourceObjectVersionId()),
                    Long.toString(canonical.sourceStorageObjectId()),
                    canonical.sourcePhysicalObjectVersionId(),
                    canonical.sourceChecksum(),
                    canonical.sourceSize()
                ),
                new BimLwV2ManifestBinder.DesiredTarget(
                    BimProfile.BIM_VIEW,
                    PACKAGE_SCHEMA_VERSION,
                    CONVERTER_NAME,
                    CONVERTER_VERSION,
                    WORKER_BUILD_ID,
                    CONFIG_DIGEST
                ),
                verifiedCandidate(canonical),
                stage
            );
        BimArtifactSemanticValidator.ValidationResult semantic = mock(
            BimArtifactSemanticValidator.ValidationResult.class
        );
        EnumMap<
            BimArtifactPayloadSlot,
            BimArtifactSemanticValidator.PayloadEvidence
        > payloads = new EnumMap<>(BimArtifactPayloadSlot.class);
        bound.manifest().payloads().forEach(payload -> payloads.put(
            payload.slot(),
            new BimArtifactSemanticValidator.PayloadEvidence(
                payload.checksum(),
                payload.sizeBytes(),
                payload.mimeType()
            )
        ));
        ComponentProjectionSeed projection = new ComponentProjectionSeed(
            bound.manifest().artifactSetDigest(),
            new ComponentProjectionSeed.PayloadDigests(
                payload(bound.manifest(), BimArtifactPayloadSlot.COMPONENT_INDEX)
                    .checksum(),
                payload(bound.manifest(), BimArtifactPayloadSlot.PROPERTIES)
                    .checksum(),
                payload(bound.manifest(), BimArtifactPayloadSlot.RELATIONS)
                    .checksum()
            ),
            List.of(new ComponentProjectionSeed.Component(
                1L,
                seed + "-ifc-guid",
                "外墙",
                "IfcWall",
                "200mm",
                "1F"
            ))
        );
        when(semantic.artifactSetDigest()).thenReturn(
            bound.manifest().artifactSetDigest()
        );
        when(semantic.componentCount()).thenReturn(1);
        when(semantic.payloads()).thenReturn(Map.copyOf(payloads));
        when(semantic.projectionSeed()).thenReturn(projection);
        BimLwV2PublicationEvidenceGate.ValidatedManifest validated =
            new BimLwV2PublicationEvidenceGate().accept(bound, semantic);
        ArtifactStorePort.V2ManifestSealCommand seal = validated.sealCommand();
        ArtifactStorePort.V2ArtifactBatch sealedBatch =
            new ArtifactStorePort.V2ArtifactBatch(
                seal.batchHandle(),
                seal.attemptHandle(),
                manifestEvidence(validated.manifest(), seal),
                seal.payloadStage().businessArtifacts()
            );
        var prepare = new BimLwV2PublicationPreparationRepository
            .PrepareVisualPublicationCommand(
                claim,
                LEASE_OWNER,
                desiredTarget,
                validated,
                sealedBatch
            );
        return new PreparedEvidence(
            batchHandle,
            attemptHandle,
            idempotencyKey,
            prepare
        );
    }

    private static ArtifactStorePort.V2PayloadStageResult payloadStage(
        ArtifactStorePort.V2BatchHandle batchHandle,
        ArtifactStorePort.V2AttemptHandle attemptHandle,
        ArtifactStorePort.V2IdempotencyKey idempotencyKey
    ) {
        EnumMap<BimOutputSlot, ArtifactStorePort.V2StagedArtifact> artifacts =
            new EnumMap<>(BimOutputSlot.class);
        for (BimArtifactPayloadSlot slot : BimArtifactPayloadSlot.requiredSlots()) {
            BimOutputSlot outputSlot = BimOutputSlot.valueOf(slot.name());
            artifacts.put(outputSlot, new ArtifactStorePort.V2StagedArtifact(
                new ArtifactStorePort.V2ArtifactHandle(
                    "bimart_" + operationDigest(
                        batchHandle,
                        attemptHandle,
                        idempotencyKey,
                        outputSlot
                    )
                ),
                digest("payload-" + outputSlot.name()),
                slot.defaultMimeType(),
                1_000L + slot.ordinal()
            ));
        }
        return new ArtifactStorePort.V2PayloadStageResult(
            batchHandle,
            attemptHandle,
            idempotencyKey,
            true,
            Map.copyOf(artifacts)
        );
    }

    private static ArtifactStorePort.V2StagedArtifact manifestEvidence(
        BimArtifactManifestV2 manifest,
        ArtifactStorePort.V2ManifestSealCommand seal
    ) {
        byte[] bytes;
        try {
            bytes = new ObjectMapper().writeValueAsBytes(manifest);
        } catch (JsonProcessingException failure) {
            throw new AssertionError(failure);
        }
        return new ArtifactStorePort.V2StagedArtifact(
            new ArtifactStorePort.V2ArtifactHandle(
                "bimart_" + operationDigest(
                    seal.batchHandle(),
                    seal.attemptHandle(),
                    seal.idempotencyKey(),
                    BimOutputSlot.MANIFEST
                )
            ),
            sha256(bytes),
            "application/json",
            bytes.length
        );
    }

    private static VerifiedBimArtifactPackage verifiedCandidate(
        CanonicalFixture canonical
    ) {
        return new VerifiedBimArtifactPackage(
            "bim-lw-artifact-set/1",
            BimProfile.BIM_VIEW,
            "CANDIDATE_UNBOUND",
            new VerifiedBimArtifactPackage.VerifiedManifest(
                digest("candidate-manifest"),
                900L
            ),
            new VerifiedBimArtifactPackage.VerifiedSource(
                "IFC",
                "IFC4",
                canonical.sourceChecksum(),
                canonical.sourceSize()
            ),
            new VerifiedBimArtifactPackage.VerifiedConverter(
                CONVERTER_NAME,
                CONVERTER_VERSION,
                "provider-mysql-test",
                WORKER_BUILD_ID
            ),
            new VerifiedBimArtifactPackage.VerifiedConfig(CONFIG_DIGEST),
            new VerifiedBimArtifactPackage.VerifiedComponentCoverage(
                true,
                1L,
                1L,
                1L,
                0L,
                "NONE",
                "COMPONENT_INDEX"
            ),
            BimArtifactPayloadSlot.requiredSlots().stream()
                .map(slot -> new VerifiedBimArtifactPackage.VerifiedArtifact(
                    BimOutputSlot.valueOf(slot.name()),
                    slot.defaultFileName(),
                    slot.defaultMimeType(),
                    digest("payload-" + slot.name()),
                    1_000L + slot.ordinal()
                ))
                .toList()
        );
    }

    private static List<ArtifactStorePort.V2ResolvedPublicationArtifact>
    insertStagedPublicationObjects(
        Connection connection,
        String seed,
        ArtifactStorePort.V2PublicationResolveCommand command
    ) throws SQLException {
        String batchDigest = command.batchHandle().value().substring(
            "bimbatch_".length()
        );
        return command.artifacts().stream().map(evidence -> {
            try {
                long storageObjectId = insertStagedPublicationObject(
                    connection,
                    seed,
                    batchDigest,
                    evidence
                );
                return new ArtifactStorePort.V2ResolvedPublicationArtifact(
                    evidence.slot(),
                    evidence.artifactHandle(),
                    storageObjectId,
                    evidence.checksum(),
                    evidence.mimeType(),
                    evidence.sizeBytes()
                );
            } catch (SQLException failure) {
                throw new StorageFixtureException(failure);
            }
        }).toList();
    }

    private static long insertStagedPublicationObject(
        Connection connection,
        String seed,
        String batchDigest,
        ArtifactStorePort.V2PublicationArtifactEvidence evidence
    ) throws SQLException {
        String operationDigest = evidence.artifactHandle().value().substring(
            "bimart_".length()
        );
        execute(connection, """
            INSERT INTO data_storage_objects (
                provider, bucket, object_key, object_version,
                checksum, content_type, size_bytes,
                source_provider, source_uri_digest, source_path_digest,
                storage_state, migration_status, last_verified_at
            ) VALUES (
                'MINIO', 'isolated-bim-lw', '%s/%s/%s', '%s',
                '%s', '%s', %d,
                'BIM_LW_ARTIFACT', '%s', '%s',
                'OBJECT_STORED', 'STAGED', NOW()
            )
            """.formatted(
                seed,
                evidence.slot().name(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                evidence.checksum(),
                evidence.mimeType(),
                evidence.sizeBytes(),
                batchDigest,
                operationDigest
            ));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static void assertPreparedSnapshot(
        String url,
        long attemptId,
        int expectedArtifactSetCount,
        String expectedAttemptStatus
    ) throws SQLException {
        try (Connection connection = connection(url)) {
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM visualization_bim_lw_artifact_sets
                WHERE attempt_id = %d
                """.formatted(attemptId))).isEqualTo(expectedArtifactSetCount);
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM visualization_bim_lw_artifact_slots slot
                JOIN visualization_bim_lw_artifact_sets artifact
                  ON artifact.id = slot.artifact_set_id
                WHERE artifact.attempt_id = %d
                """.formatted(attemptId))).isEqualTo(
                    expectedArtifactSetCount == 0 ? 0 : 8
                );
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM visualization_bim_lw_component_projection_headers header
                JOIN visualization_bim_lw_artifact_sets artifact
                  ON artifact.id = header.artifact_set_id
                WHERE artifact.attempt_id = %d
                """.formatted(attemptId))).isEqualTo(expectedArtifactSetCount);
            assertThat(queryInt(connection, """
                SELECT COUNT(*)
                FROM visualization_bim_lw_component_projection_rows projection
                JOIN visualization_bim_lw_artifact_sets artifact
                  ON artifact.id = projection.artifact_set_id
                WHERE artifact.attempt_id = %d
                """.formatted(attemptId))).isEqualTo(expectedArtifactSetCount);
            if (expectedArtifactSetCount > 0) {
                assertThat(queryString(connection, """
                    SELECT projection_version
                    FROM visualization_bim_lw_component_projection_headers header
                    JOIN visualization_bim_lw_artifact_sets artifact
                      ON artifact.id = header.artifact_set_id
                    WHERE artifact.attempt_id = %d
                    """.formatted(attemptId)))
                    .isEqualTo("bim-component-projection/1");
                assertThat(queryString(connection, """
                    SELECT source_system
                    FROM visualization_bim_lw_component_projection_rows projection
                    JOIN visualization_bim_lw_artifact_sets artifact
                      ON artifact.id = projection.artifact_set_id
                    WHERE artifact.attempt_id = %d
                    """.formatted(attemptId)))
                    .isEqualTo("IFC_GLOBAL_ID");
            }
            assertThat(queryString(connection, """
                SELECT status
                FROM visualization_bim_lw_attempts
                WHERE id = %d
                """.formatted(attemptId))).isEqualTo(expectedAttemptStatus);
        }
    }

    private static BimLwV2PublicationRepository publicationRepository(String url) {
        DriverManagerDataSource dataSource = dataSource(url);
        return new BimLwV2PublicationRepository(
            new NamedParameterJdbcTemplate(dataSource),
            new DataSourceTransactionManager(dataSource)
        );
    }

    private static BimLwV2PublicationPreparationRepository preparationRepository(
        String url,
        ArtifactStorePort store
    ) {
        DriverManagerDataSource dataSource = dataSource(url);
        return new BimLwV2PublicationPreparationRepository(
            new NamedParameterJdbcTemplate(dataSource),
            new DataSourceTransactionManager(dataSource),
            store
        );
    }

    private static DriverManagerDataSource dataSource(String url) {
        return new DriverManagerDataSource(
            url,
            requiredEnvironment("BIM_LW_V2_TEST_USERNAME"),
            requiredEnvironment("BIM_LW_V2_TEST_PASSWORD")
        );
    }

    private static CanonicalFixture insertCanonicalFixture(
        Connection connection,
        String seed
    ) throws SQLException {
        String sourceChecksum = digest(seed + "-source");
        long sourceSize = 4096L;
        long fileId = insertFile(connection, seed, sourceChecksum, sourceSize);
        long modelId = insertModel(connection, fileId, seed);
        String sourcePhysicalObjectVersionId =
            "source-" + digest(seed + "-physical");
        long sourceStorageObjectId = insertStorageObject(
            connection,
            seed + "-source",
            sourcePhysicalObjectVersionId,
            sourceChecksum,
            sourceSize
        );
        long sourceObjectVersionId = insertObjectVersion(
            connection,
            fileId,
            sourceStorageObjectId,
            sourceChecksum,
            sourceSize
        );
        long revisionId = insertRevision(
            connection,
            fileId,
            seed,
            sourceChecksum,
            sourceSize
        );
        long revisionObjectId = insertRevisionObject(
            connection,
            fileId,
            revisionId,
            sourceObjectVersionId
        );
        execute(connection, """
            UPDATE data_file_resources
            SET current_revision_id = %d
            WHERE id = %d
            """.formatted(revisionId, fileId));
        return new CanonicalFixture(
            1L,
            fileId,
            modelId,
            revisionId,
            sourceObjectVersionId,
            revisionObjectId,
            sourceStorageObjectId,
            sourcePhysicalObjectVersionId,
            sourceChecksum,
            sourceSize
        );
    }

    private static long insertFile(
        Connection connection,
        String seed,
        String checksum,
        long size
    ) throws SQLException {
        execute(connection, """
            INSERT INTO data_file_resources (
                project_id, original_name, file_kind, mime_type,
                size_bytes, storage_uri, checksum, process_status
            ) VALUES (
                1, '%s.ifc', 'MODEL', 'application/x-step',
                %d, 'bim-lw-mysql://%s', '%s', 'READY'
            )
            """.formatted(seed, size, UUID.randomUUID(), checksum));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static long insertModel(
        Connection connection,
        long fileId,
        String seed
    ) throws SQLException {
        execute(connection, """
            INSERT INTO data_model_integrations (
                project_id, name, model_file_id, status
            ) VALUES (1, '%s-model-%s', %d, 'DRAFT')
            """.formatted(seed, UUID.randomUUID(), fileId));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static long insertStorageObject(
        Connection connection,
        String seed,
        String physicalObjectVersionId,
        String checksum,
        long size
    ) throws SQLException {
        execute(connection, """
            INSERT INTO data_storage_objects (
                provider, bucket, object_key, object_version, checksum, size_bytes,
                storage_state, migration_status, last_verified_at
            ) VALUES (
                'MINIO', 'isolated-test', '%s/%s', '%s', '%s', %d,
                'OBJECT_STORED', 'NOT_REQUIRED', NOW()
            )
            """.formatted(
                seed,
                UUID.randomUUID(),
                physicalObjectVersionId,
                checksum,
                size
            ));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static long insertObjectVersion(
        Connection connection,
        long fileId,
        long storageObjectId,
        String checksum,
        long size
    ) throws SQLException {
        execute(connection, """
            INSERT INTO data_file_object_versions (
                file_id, storage_object_id, version_no, active,
                storage_state, migration_status, checksum,
                content_type, size_bytes, last_verified_at
            ) VALUES (
                %d, %d, '1', 1,
                'OBJECT_STORED', 'COMPLETED', '%s',
                'application/x-step', %d, NOW()
            )
            """.formatted(fileId, storageObjectId, checksum, size));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static long insertRevision(
        Connection connection,
        long fileId,
        String seed,
        String checksum,
        long size
    ) throws SQLException {
        execute(connection, """
            INSERT INTO data_file_revisions (
                project_id, file_id, revision_no, version_label,
                source_upload_session_id, original_name, mime_type,
                size_bytes, checksum, status, processed_at
            ) VALUES (
                1, %d, 1, 'V1', '%s', '%s.ifc', 'application/x-step',
                %d, '%s', 'READY', NOW()
            )
            """.formatted(fileId, UUID.randomUUID(), seed, size, checksum));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static long insertRevisionObject(
        Connection connection,
        long fileId,
        long revisionId,
        long sourceObjectVersionId
    ) throws SQLException {
        execute(connection, """
            INSERT INTO data_file_revision_objects (
                project_id, file_id, revision_id, object_version_id,
                binding_type, current_read
            ) VALUES (1, %d, %d, %d, 'UPLOAD_SOURCE', 1)
            """.formatted(fileId, revisionId, sourceObjectVersionId));
        return queryLong(connection, "SELECT LAST_INSERT_ID()");
    }

    private static BimArtifactManifestV2.Payload payload(
        BimArtifactManifestV2 manifest,
        BimArtifactPayloadSlot slot
    ) {
        return manifest.payloads().stream()
            .filter(candidate -> candidate.slot() == slot)
            .findFirst()
            .orElseThrow();
    }

    private static String operationDigest(
        ArtifactStorePort.V2BatchHandle batchHandle,
        ArtifactStorePort.V2AttemptHandle attemptHandle,
        ArtifactStorePort.V2IdempotencyKey idempotencyKey,
        BimOutputSlot slot
    ) {
        return sha256((
            "BIM_LW_ARTIFACT_V2_SLOT\u0000"
                + batchHandle.value() + "\u0000"
                + attemptHandle.value() + "\u0000"
                + slot.name() + "\u0000"
                + idempotencyKey.value()
        ).getBytes(StandardCharsets.UTF_8));
    }

    private static void migrate(String url) {
        Flyway.configure()
            .dataSource(
                url,
                requiredEnvironment("BIM_LW_V2_TEST_USERNAME"),
                requiredEnvironment("BIM_LW_V2_TEST_PASSWORD")
            )
            .locations("classpath:db/migration")
            .target("84")
            .cleanDisabled(true)
            .load()
            .migrate();
    }

    private static Connection connection(String url) throws SQLException {
        return DriverManager.getConnection(
            url,
            requiredEnvironment("BIM_LW_V2_TEST_USERNAME"),
            requiredEnvironment("BIM_LW_V2_TEST_PASSWORD")
        );
    }

    private static void dropTrigger(Connection connection, String trigger)
        throws SQLException {
        execute(connection, "DROP TRIGGER IF EXISTS " + trigger);
    }

    private static void execute(Connection connection, String sql)
        throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static int queryInt(Connection connection, String sql)
        throws SQLException {
        return (int) queryLong(connection, sql);
    }

    private static long queryLong(Connection connection, String sql)
        throws SQLException {
        try (
            Statement statement = connection.createStatement();
            ResultSet resultSet = statement.executeQuery(sql)
        ) {
            assertThat(resultSet.next()).isTrue();
            return resultSet.getLong(1);
        }
    }

    private static String queryString(Connection connection, String sql)
        throws SQLException {
        try (
            Statement statement = connection.createStatement();
            ResultSet resultSet = statement.executeQuery(sql)
        ) {
            assertThat(resultSet.next()).isTrue();
            return resultSet.getString(1);
        }
    }

    private static String digest(String value) {
        return sha256(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(bytes)
            );
        } catch (Exception impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }

    private static final class RecordingArtifactStore implements ArtifactStorePort {

        private final AtomicInteger resolveCalls = new AtomicInteger();
        private final CountDownLatch resolverEntered;
        private final CountDownLatch releaseResolver;
        private volatile List<V2ResolvedPublicationArtifact> resolved = List.of();

        private RecordingArtifactStore() {
            this(null, null);
        }

        private RecordingArtifactStore(
            CountDownLatch resolverEntered,
            CountDownLatch releaseResolver
        ) {
            this.resolverEntered = resolverEntered;
            this.releaseResolver = releaseResolver;
        }

        private void resolveWith(List<V2ResolvedPublicationArtifact> artifacts) {
            resolved = List.copyOf(artifacts);
        }

        private int resolveCalls() {
            return resolveCalls.get();
        }

        @Override
        public StagedArtifactSet storeVerifiedBimView(
            Path packageRoot,
            VerifiedBimArtifactPackage verifiedPackage
        ) {
            throw new UnsupportedOperationException("Legacy staging is not used");
        }

        @Override
        public List<V2ResolvedPublicationArtifact> resolveV2Publication(
            V2PublicationResolveCommand command
        ) {
            resolveCalls.incrementAndGet();
            if (resolverEntered != null) resolverEntered.countDown();
            if (releaseResolver != null) {
                try {
                    if (!releaseResolver.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException(
                            "Timed out waiting to release the publication resolver"
                        );
                    }
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(
                        "Interrupted while resolving the publication batch",
                        failure
                    );
                }
            }
            return resolved;
        }
    }

    private static final class StorageFixtureException extends RuntimeException {

        private StorageFixtureException(SQLException cause) {
            super(cause);
        }
    }

    private record PreparationScenario(
        BimLwV2PublicationPreparationRepository repository,
        BimLwV2PublicationPreparationRepository.PrepareVisualPublicationCommand
            prepareCommand,
        long attemptId
    ) {
    }

    private record PreparedEvidence(
        ArtifactStorePort.V2BatchHandle batchHandle,
        ArtifactStorePort.V2AttemptHandle attemptHandle,
        ArtifactStorePort.V2IdempotencyKey idempotencyKey,
        BimLwV2PublicationPreparationRepository.PrepareVisualPublicationCommand
            prepareCommand
    ) {
    }

    private record CanonicalFixture(
        long projectId,
        long fileId,
        long modelId,
        long revisionId,
        long sourceObjectVersionId,
        long revisionObjectId,
        long sourceStorageObjectId,
        String sourcePhysicalObjectVersionId,
        String sourceChecksum,
        long sourceSize
    ) {
    }
}
