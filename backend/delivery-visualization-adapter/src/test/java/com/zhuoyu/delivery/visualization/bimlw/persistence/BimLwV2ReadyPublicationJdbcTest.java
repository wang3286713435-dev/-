package com.zhuoyu.delivery.visualization.bimlw.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

class BimLwV2ReadyPublicationJdbcTest {

    private static final String EVENT_ID = "550e8400-e29b-41d4-a716-446655440000";
    private static final String IDEMPOTENCY_KEY = "ready-publication-500";

    @Test
    void temporaryPublicationRechecksActorAndExactRemoteBindingBeforeAnyReadyWrite() {
        RecordingJdbc jdbc = new RecordingJdbc(Fixture.initial());
        var repository = repository(jdbc);
        var temporary = mock(BimLwV2TemporaryPreviewPolicy.class);
        when(temporary.isTemporaryProject(any(Long.class))).thenReturn(true);
        when(temporary.assessAttempt(org.mockito.ArgumentMatchers.anyLong(),
            org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.eq(true)))
            .thenReturn(BimLwV2TemporaryPreviewPolicy.Decision.FORBIDDEN);
        repository.setTemporaryPreview(temporary);

        assertThatThrownBy(() -> repository.publishVisualReady(command()))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("Temporary preview");
        assertThat(jdbc.stateUpdateOrder).isEmpty();
    }

    @Test
    void exactTemporaryReadyReplayDoesNotReopenPublicationAuthority() {
        RecordingJdbc jdbc = new RecordingJdbc(Fixture.replay());
        var repository = repository(jdbc);
        var temporary = mock(BimLwV2TemporaryPreviewPolicy.class);
        when(temporary.isTemporaryProject(any(Long.class))).thenReturn(true);
        repository.setTemporaryPreview(temporary);

        assertThat(repository.publishVisualReady(command()).currentArtifactSetId()).isEqualTo(500L);
        assertThat(jdbc.stateUpdateOrder).isEmpty();
        org.mockito.Mockito.verify(temporary, org.mockito.Mockito.never()).assessAttempt(
            org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void initialPublicationLocksInGlobalOrderAndComparesJobAttemptArtifactInOrder() {
        RecordingJdbc jdbc = new RecordingJdbc(Fixture.initial());
        BimLwV2PublicationRepository repository = repository(jdbc);

        BimLwV2PublicationRepository.PublicationResult result = repository.publishVisualReady(
            command()
        );

        assertThat(result.currentArtifactSetId()).isEqualTo(500L);
        assertThat(jdbc.lockOrder).containsExactly(
            "canonical",
            "job",
            "newest-target",
            "attempt",
            "batch",
            "artifact-set",
            "canonical-source",
            "artifact-slots",
            "artifact-storage",
            "projection-header",
            "projection-rows",
            "ready-pointer",
            "pointer-identity",
            "outbox"
        );
        assertThat(jdbc.stateUpdateOrder).containsExactly(
            "job",
            "attempt",
            "artifact-set",
            "ready-pointer",
            "outbox"
        );
    }

    @Test
    void publicationUsesANewReadCommittedTransactionInsteadOfJoiningAnOuterSnapshot() {
        RecordingJdbc jdbc = new RecordingJdbc(Fixture.initial());
        CapturingTransactionManager transactions = new CapturingTransactionManager();

        new BimLwV2PublicationRepository(jdbc, transactions)
            .publishVisualReady(command());

        assertThat(transactions.isolationLevel)
            .isEqualTo(TransactionDefinition.ISOLATION_READ_COMMITTED);
        assertThat(transactions.propagationBehavior)
            .isEqualTo(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Test
    void projectionHeaderAndRowsAreLockedBeforeTheReadyPointer() {
        RecordingJdbc jdbc = new RecordingJdbc(Fixture.initial());

        repository(jdbc).publishVisualReady(command());

        assertThat(jdbc.lockOrder).containsSubsequence(
            "artifact-storage",
            "projection-header",
            "projection-rows",
            "ready-pointer"
        );
    }

    @Test
    void readyPointerTargetIdentityUsesACurrentLockingRead() {
        RecordingJdbc jdbc = new RecordingJdbc(Fixture.initial());

        repository(jdbc).publishVisualReady(command());

        assertThat(jdbc.lockOrder).containsSubsequence(
            "ready-pointer",
            "pointer-identity",
            "outbox"
        );
    }

    @Test
    void stagingArtifactCannotBecomeReady() {
        Fixture fixture = Fixture.initial();
        fixture.artifactStatus = "STAGING";
        RecordingJdbc jdbc = new RecordingJdbc(fixture);

        assertThatThrownBy(() -> repository(jdbc).publishVisualReady(command()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("validated state");
        assertThat(jdbc.stateUpdateOrder).isEmpty();
    }

    @Test
    void publicationRejectsARetiredCanonicalSourceBinding() {
        Fixture fixture = Fixture.initial();
        fixture.sourceBindingCurrentRead = 0;
        fixture.sourceBindingRetired = true;
        RecordingJdbc jdbc = new RecordingJdbc(fixture);

        assertThatThrownBy(() -> repository(jdbc).publishVisualReady(command()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("canonical source binding");
        assertThat(jdbc.stateUpdateOrder).isEmpty();
    }

    @Test
    void recoveredPublicationRevalidatesTheCurrentFileRevision() {
        Fixture fixture = Fixture.recovered();
        fixture.fileCurrentRevisionId = 51L;
        RecordingJdbc jdbc = new RecordingJdbc(fixture);

        assertThatThrownBy(() -> repository(jdbc).publishVisualReady(
            command(fixture)
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("canonical file revision");
        assertThat(jdbc.stateUpdateOrder).isEmpty();
    }

    @Test
    void historicalJobWithoutAFrozenPhysicalSourceFailsClosed() {
        Fixture fixture = Fixture.initial();
        fixture.jobSourceStorageObjectId = null;
        fixture.jobPhysicalObjectVersion = null;
        RecordingJdbc jdbc = new RecordingJdbc(fixture);

        assertThatThrownBy(() -> repository(jdbc).publishVisualReady(
            command(fixture)
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("no frozen physical source binding");
        assertThat(jdbc.stateUpdateOrder).isEmpty();
    }

    @Test
    void publicationRejectsPhysicalMinioVersionDriftWithIdenticalMetadata() {
        Fixture fixture = Fixture.initial();
        fixture.sourceObjectVersion = "source-version-400-replaced";
        RecordingJdbc jdbc = new RecordingJdbc(fixture);

        assertThatThrownBy(() -> repository(jdbc).publishVisualReady(
            command(fixture)
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("physical source binding drifted");
        assertThat(jdbc.stateUpdateOrder).isEmpty();
    }

    @Test
    void recoveredPublicationRejectsArtifactSetPhysicalBindingDrift() {
        Fixture fixture = Fixture.recovered();
        fixture.artifactPhysicalObjectVersion = "source-version-400-other";
        RecordingJdbc jdbc = new RecordingJdbc(fixture);

        assertThatThrownBy(() -> repository(jdbc).publishVisualReady(
            command(fixture)
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("publication identity changed");
        assertThat(jdbc.stateUpdateOrder).isEmpty();
    }

    @Test
    void publicationRejectsAJobSupersededByANewerTargetGeneration() {
        Fixture fixture = Fixture.initial();
        fixture.newestTargetJobId = 101L;
        fixture.newestTargetGeneration = 3L;
        RecordingJdbc jdbc = new RecordingJdbc(fixture);

        assertThatThrownBy(() -> repository(jdbc).publishVisualReady(command()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("superseded");
        assertThat(jdbc.stateUpdateOrder).isEmpty();
    }

    @Test
    void publicationRejectsAProjectThatIsNoLongerActive() {
        Fixture fixture = Fixture.initial();
        fixture.projectStatus = "SUSPENDED";
        RecordingJdbc jdbc = new RecordingJdbc(fixture);

        assertThatThrownBy(() -> repository(jdbc).publishVisualReady(command()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("canonical project");
        assertThat(jdbc.stateUpdateOrder).isEmpty();
    }

    @Test
    void publicationRejectsADeletedProjectEvenWhenItsStatusIsActive() {
        Fixture fixture = Fixture.initial();
        fixture.projectDeleted = 1;
        RecordingJdbc jdbc = new RecordingJdbc(fixture);

        assertThatThrownBy(() -> repository(jdbc).publishVisualReady(command()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("canonical project");
        assertThat(jdbc.stateUpdateOrder).isEmpty();
    }

    @Test
    void publicationRejectsAnInactiveProjectAsset() {
        Fixture fixture = Fixture.initial();
        fixture.projectAssetStatus = "ARCHIVED";
        RecordingJdbc jdbc = new RecordingJdbc(fixture);

        assertThatThrownBy(() -> repository(jdbc).publishVisualReady(command()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("canonical project");
        assertThat(jdbc.stateUpdateOrder).isEmpty();
    }

    @Test
    void publicationRejectsEveryRemainingCanonicalTargetDrift() {
        List<Consumer<Fixture>> drifts = List.of(
            fixture -> fixture.modelStatus = "DRAFT",
            fixture -> fixture.modelDeleted = 1,
            fixture -> fixture.modelDeleteToken = 73L,
            fixture -> fixture.modelArchived = true,
            fixture -> fixture.modelPublishedRevisionId = 49L,
            fixture -> fixture.fileDeleted = 1,
            fixture -> fixture.fileDeleteToken = 79L,
            fixture -> fixture.fileQuarantined = true,
            fixture -> fixture.fileProcessStatus = "ARCHIVED",
            fixture -> fixture.fileSourceState = "SOURCE_MISSING",
            fixture -> fixture.revisionStatus = "PROCESSING",
            fixture -> fixture.sourceVersionActive = 0,
            fixture -> fixture.sourceVersionDeleted = 1,
            fixture -> fixture.sourceVersionDeleteToken = 83L,
            fixture -> fixture.sourceVersionStorageState = "OBJECT_REPAIR_REQUIRED",
            fixture -> fixture.sourceVersionMigrationStatus = "PENDING",
            fixture -> fixture.sourceObjectProvider = "NAS",
            fixture -> fixture.sourceObjectVersion = " ",
            fixture -> fixture.sourceObjectDeleted = 1,
            fixture -> fixture.sourceObjectDeleteToken = 89L,
            fixture -> fixture.sourceObjectStorageState = "OBJECT_UNREADABLE",
            fixture -> fixture.sourceObjectMigrationStatus = "PENDING",
            fixture -> fixture.revisionChecksum = checksum(91),
            fixture -> fixture.revisionSize = 4097L,
            fixture -> fixture.revisionMimeType = "application/octet-stream",
            fixture -> fixture.sourceVersionChecksum = checksum(92),
            fixture -> fixture.sourceVersionSize = 4097L,
            fixture -> fixture.sourceVersionMimeType = "application/octet-stream",
            fixture -> fixture.sourceObjectChecksum = checksum(93),
            fixture -> fixture.sourceObjectSize = 4097L,
            fixture -> fixture.sourceObjectMimeType = "application/octet-stream"
        );

        for (Consumer<Fixture> drift : drifts) {
            Fixture fixture = Fixture.initial();
            drift.accept(fixture);
            RecordingJdbc jdbc = new RecordingJdbc(fixture);

            assertThatThrownBy(() -> repository(jdbc).publishVisualReady(
                command(fixture)
            ))
                .as("canonical drift %s", drift)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("canonical");
            assertThat(jdbc.stateUpdateOrder).isEmpty();
        }
    }

    @Test
    void publicationWithoutTheV70AttemptBatchFailsBeforeArtifactLock() {
        Fixture fixture = Fixture.initial();
        fixture.batchPresent = false;
        RecordingJdbc jdbc = new RecordingJdbc(fixture);

        assertThatThrownBy(() -> repository(jdbc).publishVisualReady(command()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("batch is missing");
        assertThat(jdbc.lockOrder).containsExactly(
            "canonical", "job", "newest-target", "attempt", "batch"
        );
        assertThat(jdbc.stateUpdateOrder).isEmpty();
    }

    @Test
    void publicationRejectsABatchBoundToAnotherJob() {
        Fixture fixture = Fixture.initial();
        fixture.batchJobId = 101L;
        RecordingJdbc jdbc = new RecordingJdbc(fixture);

        assertThatThrownBy(() -> repository(jdbc).publishVisualReady(command()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("batch binding differs");
        assertThat(jdbc.stateUpdateOrder).isEmpty();
    }

    @Test
    void publicationRejectsAnArtifactWhoseSlotDigestDoesNotMatchItsBatchSlot() {
        Fixture fixture = Fixture.initial();
        fixture.wrongSlotPathDigest = true;
        RecordingJdbc jdbc = new RecordingJdbc(fixture);

        assertThatThrownBy(() -> repository(jdbc).publishVisualReady(command()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("storage evidence is not exact");
        assertThat(jdbc.stateUpdateOrder).isEmpty();
    }

    @Test
    void publicationRejectsAnArtifactWithoutAnObjectVersion() {
        Fixture fixture = Fixture.initial();
        fixture.blankObjectVersion = true;
        RecordingJdbc jdbc = new RecordingJdbc(fixture);

        assertThatThrownBy(() -> repository(jdbc).publishVisualReady(command()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("storage evidence is not exact");
        assertThat(jdbc.stateUpdateOrder).isEmpty();
    }

    @Test
    void publicationRejectsAnArtifactOutsideTheAttemptBatch() {
        Fixture fixture = Fixture.initial();
        fixture.wrongBatchSourceDigest = true;
        RecordingJdbc jdbc = new RecordingJdbc(fixture);

        assertThatThrownBy(() -> repository(jdbc).publishVisualReady(command()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("storage evidence is not exact");
        assertThat(jdbc.stateUpdateOrder).isEmpty();
    }

    @Test
    void publicationRequiresNineDistinctStorageObjects() {
        Fixture fixture = Fixture.initial();
        fixture.duplicateSlotStorageId = true;
        RecordingJdbc jdbc = new RecordingJdbc(fixture);

        assertThatThrownBy(() -> repository(jdbc).publishVisualReady(command()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("nine distinct objects");
        assertThat(jdbc.stateUpdateOrder).isEmpty();
    }

    @Test
    void exactReadyReplayRequiresEventIdAndIdempotencyKeyOnTheSameRow() {
        Fixture fixture = Fixture.replay();
        fixture.outboxEventId = "550e8400-e29b-41d4-a716-446655440099";
        RecordingJdbc jdbc = new RecordingJdbc(fixture);

        assertThatThrownBy(() -> repository(jdbc).publishVisualReady(command()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("idempotency key is bound to another publication");
        assertThat(jdbc.stateUpdateOrder).isEmpty();
    }

    @Test
    void firstPublicationRejectsEvenAnExactlyMatchingPreexistingOutboxRow() {
        Fixture fixture = Fixture.initial();
        fixture.outboxPresent = true;
        RecordingJdbc jdbc = new RecordingJdbc(fixture);

        assertThatThrownBy(() -> repository(jdbc).publishVisualReady(command()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("already exists before READY publication");
        assertThat(jdbc.stateUpdateOrder).isEmpty();
    }

    @Test
    void exactReadyReplayReturnsWithoutMutatingState() {
        RecordingJdbc jdbc = new RecordingJdbc(Fixture.replay());

        BimLwV2PublicationRepository.PublicationResult result = repository(jdbc)
            .publishVisualReady(command());

        assertThat(result.currentArtifactSetId()).isEqualTo(500L);
        assertThat(jdbc.stateUpdateOrder).isEmpty();
    }

    @Test
    void simultaneousExactReadyReplaysReturnTheSamePointerWithoutMutatingState()
        throws Exception {
        Fixture fixture = Fixture.replay();
        fixture.identityProbeBarrier = new CyclicBarrier(2);
        RecordingJdbc jdbc = new RecordingJdbc(fixture);
        BimLwV2PublicationRepository repository = repository(jdbc);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<BimLwV2PublicationRepository.PublicationResult> first =
                executor.submit(() -> repository.publishVisualReady(command()));
            Future<BimLwV2PublicationRepository.PublicationResult> second =
                executor.submit(() -> repository.publishVisualReady(command()));

            assertThat(first.get(5, TimeUnit.SECONDS).currentArtifactSetId())
                .isEqualTo(500L);
            assertThat(second.get(5, TimeUnit.SECONDS).currentArtifactSetId())
                .isEqualTo(500L);
            assertThat(jdbc.stateUpdateOrder).isEmpty();
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void replayRejectsAnOutboxPayloadWithAnyAdditionalPhysicalField() {
        Fixture fixture = Fixture.replay();
        fixture.extraOutboxPayloadField = true;
        RecordingJdbc jdbc = new RecordingJdbc(fixture);

        assertThatThrownBy(() -> repository(jdbc).publishVisualReady(command()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("idempotency key is bound to another publication");
        assertThat(jdbc.stateUpdateOrder).isEmpty();
    }

    private static BimLwV2PublicationRepository repository(RecordingJdbc jdbc) {
        PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
        when(transactionManager.getTransaction(any()))
            .thenAnswer(ignored -> new SimpleTransactionStatus());
        return new BimLwV2PublicationRepository(jdbc, transactionManager);
    }

    private static final class CapturingTransactionManager
        implements PlatformTransactionManager {

        private int isolationLevel = TransactionDefinition.ISOLATION_DEFAULT;
        private int propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRED;

        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            isolationLevel = definition.getIsolationLevel();
            propagationBehavior = definition.getPropagationBehavior();
            return new SimpleTransactionStatus();
        }

        @Override
        public void commit(TransactionStatus status) {
        }

        @Override
        public void rollback(TransactionStatus status) {
        }
    }

    private static BimLwV2PublicationRepository.PublishReadyCommand command() {
        return command(Fixture.initial());
    }

    private static BimLwV2PublicationRepository.PublishReadyCommand command(
        Fixture fixture
    ) {
        return new BimLwV2PublicationRepository.PublishReadyCommand(
            500L,
            200L,
            fixture.attemptLeaseEpoch,
            fixture.fencingToken,
            EVENT_ID,
            IDEMPOTENCY_KEY
        );
    }

    private static final class Fixture {
        String jobStatus = "RUNNING";
        String attemptStatus = "PUBLISHING";
        String artifactStatus = "VALIDATING";
        boolean batchPresent = true;
        long batchJobId = 100L;
        boolean pointerTargetsArtifact = false;
        boolean outboxPresent = false;
        String outboxEventId = EVENT_ID;
        String outboxIdempotencyKey = IDEMPOTENCY_KEY;
        boolean wrongSlotPathDigest;
        boolean blankObjectVersion;
        boolean wrongBatchSourceDigest;
        boolean duplicateSlotStorageId;
        boolean extraOutboxPayloadField;
        int sourceBindingCurrentRead = 1;
        boolean sourceBindingRetired;
        long fileCurrentRevisionId = 50L;
        long attemptLeaseEpoch = 7L;
        String fencingToken = "f".repeat(64);
        long newestTargetJobId = 100L;
        long newestTargetGeneration = 2L;
        String projectStatus = "ACTIVE";
        int projectDeleted;
        String projectAssetStatus = "ACTIVE";
        String modelStatus = "PUBLISHED";
        int modelDeleted;
        long modelDeleteToken;
        boolean modelArchived;
        long modelPublishedRevisionId = 50L;
        int fileDeleted;
        long fileDeleteToken;
        boolean fileQuarantined;
        String fileProcessStatus = "READY";
        String fileSourceState = "SOURCE_ACTIVE";
        String revisionStatus = "READY";
        String revisionChecksum = checksum(1);
        long revisionSize = 4096L;
        String revisionMimeType = "application/x-step";
        int sourceVersionActive = 1;
        int sourceVersionDeleted;
        long sourceVersionDeleteToken;
        String sourceVersionStorageState = "OBJECT_STORED";
        String sourceVersionMigrationStatus = "COMPLETED";
        String sourceVersionChecksum = checksum(1);
        long sourceVersionSize = 4096L;
        String sourceVersionMimeType = "application/x-step";
        String sourceObjectProvider = "MINIO";
        String sourceObjectVersion = "source-version-400";
        Long jobSourceStorageObjectId = 600L;
        String jobPhysicalObjectVersion = "source-version-400";
        Long artifactSourceStorageObjectId = 600L;
        String artifactPhysicalObjectVersion = "source-version-400";
        int sourceObjectDeleted;
        long sourceObjectDeleteToken;
        String sourceObjectStorageState = "OBJECT_STORED";
        String sourceObjectMigrationStatus = "COMPLETED";
        String sourceObjectChecksum = checksum(1);
        long sourceObjectSize = 4096L;
        String sourceObjectMimeType = "application/x-step";
        CyclicBarrier identityProbeBarrier;

        static Fixture initial() {
            return new Fixture();
        }

        static Fixture replay() {
            Fixture fixture = new Fixture();
            fixture.jobStatus = "READY";
            fixture.attemptStatus = "SUCCEEDED";
            fixture.artifactStatus = "READY";
            fixture.pointerTargetsArtifact = true;
            fixture.outboxPresent = true;
            return fixture;
        }

        static Fixture recovered() {
            Fixture fixture = initial();
            fixture.attemptLeaseEpoch = 8L;
            fixture.fencingToken = "e".repeat(64);
            return fixture;
        }
    }

    private static final class RecordingJdbc extends NamedParameterJdbcTemplate {
        private static final String BATCH = "bimbatch_" + "a".repeat(64);
        private static final String ATTEMPT = "bimattempt_" + "b".repeat(64);
        private static final String BATCH_SOURCE_DIGEST = sha256(
            "BIM_LW_ARTIFACT_V2_BATCH\u0000" + BATCH + "\u0000" + ATTEMPT
        );
        private static final List<String> SLOTS = List.of(
            "COMPONENT_INDEX",
            "FRAGMENTS_MODEL",
            "MODEL_METADATA",
            "PREVIEW_IMAGE",
            "PROPERTIES",
            "QUALITY_REPORT",
            "RELATIONS",
            "THUMBNAIL_IMAGE"
        );

        private final Fixture fixture;
        private final List<String> lockOrder = new CopyOnWriteArrayList<>();
        private final List<String> stateUpdateOrder = new CopyOnWriteArrayList<>();
        private boolean outboxInserted;

        RecordingJdbc(Fixture fixture) {
            super(mock(DataSource.class));
            this.fixture = fixture;
        }

        @Override
        public <T> T queryForObject(
            String sql,
            Map<String, ?> parameters,
            RowMapper<T> rowMapper
        ) {
            return map(rowMapper, singleRow(sql));
        }

        @Override
        public <T> T queryForObject(
            String sql,
            Map<String, ?> parameters,
            Class<T> requiredType
        ) {
            if (sql.contains("FROM visualization_bim_lw_artifact_sets artifact")
                && sql.contains("JOIN visualization_bim_lw_ready_pointers pointer")) {
                boolean ready = fixture.pointerTargetsArtifact && fixture.jobStatus.equals("READY")
                    && fixture.attemptStatus.equals("SUCCEEDED") && fixture.artifactStatus.equals("READY");
                return requiredType.cast(ready ? 1 : 0);
            }
            if (sql.contains("visualization_bim_lw_component_projection_rows")) {
                return requiredType.cast(2L);
            }
            throw new AssertionError("Unexpected scalar SQL: " + sql);
        }

        @Override
        public <T> List<T> query(
            String sql,
            Map<String, ?> parameters,
            RowMapper<T> rowMapper
        ) {
            return rows(sql).stream().map(row -> map(rowMapper, row)).toList();
        }

        @Override
        public <T> List<T> query(
            String sql,
            SqlParameterSource parameters,
            RowMapper<T> rowMapper
        ) {
            return rows(sql).stream().map(row -> map(rowMapper, row)).toList();
        }

        @Override
        public <T> List<T> queryForList(
            String sql,
            Map<String, ?> parameters,
            Class<T> elementType
        ) {
            if (sql.equals("SELECT id FROM core_projects WHERE id=:projectId AND asset_source='TEMPORARY'")) {
                return List.of(); // All ordinary fixtures use the authoritative non-TEMP branch.
            }
            if (sql.contains("data_file_revision_objects")) {
                lockOrder.add("canonical");
                return List.of(elementType.cast(300L));
            }
            if (sql.contains("FROM (\n") && sql.contains("visualization_bim_lw_outbox")) {
                if (fixture.outboxPresent || outboxInserted) {
                    return List.of(elementType.cast(900L));
                }
                return List.of();
            }
            throw new AssertionError("Unexpected list SQL: " + sql);
        }

        @Override
        public int update(String sql, Map<String, ?> parameters) {
            recordUpdate(sql);
            return 1;
        }

        @Override
        public int update(String sql, SqlParameterSource parameters) {
            recordUpdate(sql);
            return 1;
        }

        @Override
        public int update(
            String sql,
            SqlParameterSource parameters,
            KeyHolder keyHolder,
            String[] keyColumnNames
        ) {
            throw new AssertionError("The fixture always advances an existing READY pointer");
        }

        private Map<String, Object> singleRow(String sql) {
            if (sql.contains("AS artifact_set_id") && !sql.contains("FOR UPDATE")) {
                awaitIdentityProbeBarrier();
                return row(
                    "artifact_set_id", 500L, "job_id", 100L, "attempt_id", 200L,
                    "project_id", 503L, "model_id", 30L, "file_id", 40L,
                    "revision_id", 50L, "source_revision_object_id", 300L,
                    "source_object_version_id", 400L, "desired_profile", "BIM_VIEW"
                );
            }
            if (sql.contains("AS source_binding_current_read")) {
                lockOrder.add("canonical");
                return row(
                    "project_status", fixture.projectStatus,
                    "project_asset_status", fixture.projectAssetStatus,
                    "project_deleted", fixture.projectDeleted,
                    "model_status", fixture.modelStatus,
                    "model_deleted", fixture.modelDeleted,
                    "model_delete_token", fixture.modelDeleteToken,
                    "model_archived", fixture.modelArchived ? 1 : 0,
                    "model_published_revision_id", fixture.modelPublishedRevisionId,
                    "file_deleted", fixture.fileDeleted,
                    "file_delete_token", fixture.fileDeleteToken,
                    "file_quarantined", fixture.fileQuarantined ? 1 : 0,
                    "file_process_status", fixture.fileProcessStatus,
                    "file_source_state", fixture.fileSourceState,
                    "file_current_revision_id", fixture.fileCurrentRevisionId,
                    "revision_status", fixture.revisionStatus,
                    "revision_checksum", fixture.revisionChecksum,
                    "revision_size_bytes", fixture.revisionSize,
                    "revision_mime_type", fixture.revisionMimeType,
                    "source_binding_current_read", fixture.sourceBindingCurrentRead,
                    "source_binding_retired", fixture.sourceBindingRetired ? 1 : 0,
                    "source_version_active", fixture.sourceVersionActive,
                    "source_version_deleted", fixture.sourceVersionDeleted,
                    "source_version_delete_token", fixture.sourceVersionDeleteToken,
                    "source_version_storage_state", fixture.sourceVersionStorageState,
                    "source_version_migration_status",
                    fixture.sourceVersionMigrationStatus,
                    "source_version_checksum", fixture.sourceVersionChecksum,
                    "source_version_size_bytes", fixture.sourceVersionSize,
                    "source_version_mime_type", fixture.sourceVersionMimeType,
                    "source_storage_object_id", 600L,
                    "source_object_provider", fixture.sourceObjectProvider,
                    "source_object_version", fixture.sourceObjectVersion,
                    "source_object_deleted", fixture.sourceObjectDeleted,
                    "source_object_delete_token", fixture.sourceObjectDeleteToken,
                    "source_object_storage_state", fixture.sourceObjectStorageState,
                    "source_object_migration_status",
                    fixture.sourceObjectMigrationStatus,
                    "source_object_checksum", fixture.sourceObjectChecksum,
                    "source_object_size_bytes", fixture.sourceObjectSize,
                    "source_object_mime_type", fixture.sourceObjectMimeType
                );
            }
            if (sql.contains("FROM visualization_bim_lw_jobs") && sql.contains("FOR UPDATE")) {
                lockOrder.add("job");
                return row(
                    "id", 100L, "status", fixture.jobStatus, "target_generation", 2L,
                    "project_id", 503L, "model_id", 30L, "file_id", 40L,
                    "revision_id", 50L, "source_revision_object_id", 300L,
                    "source_object_version_id", 400L,
                    "source_storage_object_id", fixture.jobSourceStorageObjectId,
                    "source_physical_object_version_id",
                    fixture.jobPhysicalObjectVersion,
                    "desired_profile", "BIM_VIEW",
                    "source_checksum", checksum(1), "source_size_bytes", 4096L,
                    "source_mime_type", "application/x-step",
                    "desired_worker_build_id", "worker-1",
                    "desired_converter_version", "converter-1",
                    "desired_config_hash", checksum(2)
                );
            }
            if (sql.contains("FROM visualization_bim_lw_attempts") && sql.contains("FOR UPDATE")) {
                lockOrder.add("attempt");
                return row(
                    "id", 200L, "job_id", 100L, "attempt_no", 2,
                    "status", fixture.attemptStatus,
                    "worker_build_id", "worker-1",
                    "converter_version", "converter-1",
                    "config_digest", checksum(2),
                    "lease_epoch", fixture.attemptLeaseEpoch,
                    "fencing_token", fixture.fencingToken, "lease_valid", 1
                );
            }
            if (sql.contains("FROM visualization_bim_lw_artifact_sets")
                && sql.contains("manifest_storage_object_id")) {
                lockOrder.add("artifact-set");
                return row(
                    "id", 500L, "job_id", 100L, "attempt_id", 200L,
                    "project_id", 503L, "model_id", 30L, "file_id", 40L,
                    "revision_id", 50L, "source_object_version_id", 400L,
                    "source_storage_object_id", fixture.artifactSourceStorageObjectId,
                    "source_physical_object_version_id",
                    fixture.artifactPhysicalObjectVersion,
                    "desired_profile", "BIM_VIEW", "artifact_set_digest", checksum(3),
                    "artifact_status", fixture.artifactStatus,
                    "manifest_storage_object_id", 700L,
                    "manifest_checksum", checksum(10), "manifest_size_bytes", 1010L,
                    "manifest_content_type", "application/json"
                );
            }
            if (sql.contains("FROM data_file_object_versions source_version")) {
                lockOrder.add("canonical-source");
                return row(
                    "source_active", 1, "source_version_deleted", 0,
                    "source_version_state", "OBJECT_STORED",
                    "source_version_migration_status", "COMPLETED",
                    "source_version_checksum", checksum(1), "source_version_size", 4096L,
                    "source_storage_object_id", 600L,
                    "source_physical_object_version_id", fixture.sourceObjectVersion,
                    "source_provider", "MINIO",
                    "source_object_deleted", 0, "source_object_state", "OBJECT_STORED",
                    "source_object_migration_status", "COMPLETED",
                    "source_object_checksum", checksum(1), "source_object_size", 4096L
                );
            }
            if (sql.contains("visualization_bim_lw_component_projection_headers")) {
                if (sql.contains("FOR UPDATE")) lockOrder.add("projection-header");
                return row(
                    "artifact_set_digest", checksum(3), "row_count", 2L,
                    "component_index_digest", checksum(11),
                    "properties_digest", checksum(15),
                    "relations_digest", checksum(17), "status", "COMPLETE"
                );
            }
            if (sql.contains("SELECT job.target_generation, attempt.attempt_no")) {
                if (sql.contains("FOR SHARE")) lockOrder.add("pointer-identity");
                return row("target_generation", fixture.pointerTargetsArtifact ? 2L : 1L,
                    "attempt_no", fixture.pointerTargetsArtifact ? 2 : 1);
            }
            throw new AssertionError("Unexpected mapped SQL: " + sql);
        }

        private void awaitIdentityProbeBarrier() {
            if (fixture.identityProbeBarrier == null) return;
            try {
                fixture.identityProbeBarrier.await(5, TimeUnit.SECONDS);
            } catch (Exception error) {
                throw new AssertionError("Concurrent READY replay did not rendezvous", error);
            }
        }

        private List<Map<String, Object>> rows(String sql) {
            if (sql.contains("ORDER BY target_generation DESC, id DESC")) {
                lockOrder.add("newest-target");
                return List.of(row(
                    "id", fixture.newestTargetJobId,
                    "target_generation", fixture.newestTargetGeneration
                ));
            }
            if (sql.contains("visualization_bim_lw_attempt_artifact_batches")) {
                lockOrder.add("batch");
                if (!fixture.batchPresent) return List.of();
                return List.of(row(
                    "attempt_id", 200L, "job_id", fixture.batchJobId,
                    "batch_handle", BATCH, "attempt_handle", ATTEMPT,
                    "idempotency_key", "bimcmd_" + "c".repeat(64),
                    "batch_digest", "a".repeat(64)
                ));
            }
            if (sql.contains("FROM visualization_bim_lw_artifact_slots")) {
                lockOrder.add("artifact-slots");
                ArrayList<Map<String, Object>> rows = new ArrayList<>();
                for (int index = 0; index < SLOTS.size(); index++) {
                    rows.add(row(
                        "id", 800L + index, "slot_code", SLOTS.get(index),
                        "storage_object_id",
                        fixture.duplicateSlotStorageId && index == 1
                            ? 701L
                            : 701L + index,
                        "checksum", checksum(11 + index), "size_bytes", 2011L + index,
                        "content_type", contentType(SLOTS.get(index)),
                        "verification_status", "VERIFIED"
                    ));
                }
                return rows;
            }
            if (sql.contains("FROM data_storage_objects")) {
                lockOrder.add("artifact-storage");
                ArrayList<Map<String, Object>> rows = new ArrayList<>();
                rows.add(storageRow(700L, checksum(10), 1010L, "application/json"));
                for (int index = 0; index < SLOTS.size(); index++) {
                    rows.add(storageRow(
                        701L + index,
                        checksum(11 + index),
                        2011L + index,
                        contentType(SLOTS.get(index))
                    ));
                }
                return rows;
            }
            if (sql.contains("FROM visualization_bim_lw_ready_pointers")) {
                lockOrder.add("ready-pointer");
                return List.of(row(
                    "id", 800L,
                    "current_artifact_set_id", fixture.pointerTargetsArtifact ? 500L : 499L,
                    "previous_artifact_set_id", null,
                    "pointer_epoch", 1L, "row_version", 0L,
                    "current_target_generation", fixture.pointerTargetsArtifact ? 2L : 1L
                ));
            }
            if (sql.contains("visualization_bim_lw_component_projection_rows")) {
                if (sql.contains("FOR UPDATE")) lockOrder.add("projection-rows");
                return List.of(row("id", 1001L), row("id", 1002L));
            }
            if (sql.contains("FROM visualization_bim_lw_outbox")) {
                lockOrder.add("outbox");
                return List.of(outboxRow());
            }
            throw new AssertionError("Unexpected query SQL: " + sql);
        }

        private Map<String, Object> storageRow(
            long id,
            String checksum,
            long size,
            String contentType
        ) {
            return row(
                "id", id, "provider", "MINIO", "source_provider", "BIM_LW_ARTIFACT",
                "source_uri_digest", fixture.wrongBatchSourceDigest && id == 701L
                    ? checksum(62)
                    : BATCH_SOURCE_DIGEST,
                "deleted", 0,
                "object_version", fixture.blankObjectVersion && id == 701L
                    ? " "
                    : "version-" + id,
                "source_path_digest", fixture.wrongSlotPathDigest && id == 701L
                    ? checksum(63)
                    : slotPathDigest(id),
                "storage_state", "OBJECT_STORED", "migration_status", "COMPLETED",
                "checksum", checksum, "content_type", contentType, "size_bytes", size
            );
        }

        private static String slotPathDigest(long id) {
            String slot = id == 700L ? "MANIFEST" : SLOTS.get((int) (id - 701L));
            return sha256(
                "BIM_LW_ARTIFACT_V2_SLOT\u0000" + BATCH + "\u0000" + ATTEMPT
                    + "\u0000" + slot + "\u0000" + "bimcmd_" + "c".repeat(64)
            );
        }

        private Map<String, Object> outboxRow() {
            String payload = "{\"artifactSetId\":500,\"projectId\":503,\"modelId\":30,"
                + "\"revisionId\":50,\"sourceObjectVersionId\":400,"
                + "\"profile\":\"BIM_VIEW\""
                + (fixture.extraOutboxPayloadField
                    ? ",\"objectKey\":\"must-not-leak\"}"
                    : "}");
            return row(
                "event_id", fixture.outboxEventId,
                "idempotency_key", fixture.outboxIdempotencyKey,
                "event_type", "BIM_VISUAL_READY", "artifact_set_id", 500L,
                "project_id", 503L, "model_id", 30L, "file_id", 40L,
                "revision_id", 50L, "source_object_version_id", 400L,
                "desired_profile", "BIM_VIEW", "payload_artifact_set_id", 500L,
                "payload_project_id", 503L, "payload_model_id", 30L,
                "payload_revision_id", 50L, "payload_source_object_version_id", 400L,
                "payload_profile", "BIM_VIEW", "payload_json", payload
            );
        }

        private void recordUpdate(String sql) {
            if (sql.contains("UPDATE visualization_bim_lw_jobs")) {
                stateUpdateOrder.add("job");
            } else if (sql.contains("UPDATE visualization_bim_lw_attempts")) {
                stateUpdateOrder.add("attempt");
            } else if (sql.contains("UPDATE visualization_bim_lw_artifact_sets")) {
                stateUpdateOrder.add("artifact-set");
            } else if (sql.contains("UPDATE visualization_bim_lw_ready_pointers")) {
                stateUpdateOrder.add("ready-pointer");
            } else if (sql.contains("INSERT INTO visualization_bim_lw_outbox")) {
                stateUpdateOrder.add("outbox");
                outboxInserted = true;
            } else {
                throw new AssertionError("Unexpected update SQL: " + sql);
            }
        }

        private static <T> T map(RowMapper<T> mapper, Map<String, Object> values) {
            try {
                ResultSet row = mock(ResultSet.class);
                when(row.getString(any(String.class))).thenAnswer(invocation -> {
                    Object value = values.get(invocation.getArgument(0, String.class));
                    return value == null ? null : value.toString();
                });
                when(row.getLong(any(String.class))).thenAnswer(invocation -> {
                    Object value = values.get(invocation.getArgument(0, String.class));
                    return value == null ? 0L : ((Number) value).longValue();
                });
                when(row.getInt(any(String.class))).thenAnswer(invocation -> {
                    Object value = values.get(invocation.getArgument(0, String.class));
                    return value == null ? 0 : ((Number) value).intValue();
                });
                when(row.getObject(any(String.class))).thenAnswer(invocation ->
                    values.get(invocation.getArgument(0, String.class))
                );
                return mapper.mapRow(row, 0);
            } catch (Exception error) {
                throw new AssertionError(error);
            }
        }

        private static Map<String, Object> row(Object... values) {
            LinkedHashMap<String, Object> row = new LinkedHashMap<>();
            for (int index = 0; index < values.length; index += 2) {
                row.put((String) values[index], values[index + 1]);
            }
            return row;
        }

        private static String contentType(String slot) {
            return switch (slot) {
                case "FRAGMENTS_MODEL" -> "application/vnd.zhuoyu.bim-fragments+json";
                case "PROPERTIES" -> "application/vnd.zhuoyu.bim-properties+json";
                case "RELATIONS" -> "application/vnd.zhuoyu.bim-relations+json";
                case "COMPONENT_INDEX" -> "application/vnd.zhuoyu.bim-component-index+json";
                case "MODEL_METADATA" -> "application/vnd.zhuoyu.bim-model-metadata+json";
                case "QUALITY_REPORT" -> "application/vnd.zhuoyu.bim-quality-report+json";
                case "THUMBNAIL_IMAGE", "PREVIEW_IMAGE" -> "image/png";
                default -> throw new IllegalArgumentException(slot);
            };
        }
    }

    private static String checksum(int seed) {
        return "%064x".formatted(seed);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8))
            );
        } catch (Exception error) {
            throw new AssertionError(error);
        }
    }
}
