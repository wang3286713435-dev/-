package com.zhuoyu.delivery.visualization.bimlw.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactDigestV3;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactPayloadSlot;
import com.zhuoyu.delivery.visualization.bimlw.application.projection.ComponentProjectionSeed;
import com.zhuoyu.delivery.visualization.bimlw.domain.BimOutputSlot;
import com.zhuoyu.delivery.visualization.bimlw.domain.ComponentSourceSystem;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2DesiredTarget;
import com.zhuoyu.delivery.visualization.bimlw.port.ArtifactStorePort;
import com.zhuoyu.delivery.visualization.bimlw.port.BimLwV2PublicationEvidenceGate;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Owns the transaction that binds one leased attempt to one immutable V2
 * artifact batch before semantic validation or publication can proceed.
 */
@Repository
public class BimLwV2PublicationPreparationRepository {

    private static final ObjectMapper MANIFEST_JSON = new ObjectMapper();
    private static final String PROJECTION_VERSION =
        "bim-component-projection/1";
    private static final String COMPONENT_SOURCE_SYSTEM =
        ComponentSourceSystem.IFC_GLOBAL_ID.name();

    private final Ledger ledger;
    private final TransactionRunner transactions;
    private final ArtifactStorePort artifactStore;

    @Autowired
    public BimLwV2PublicationPreparationRepository(
        NamedParameterJdbcTemplate jdbcTemplate,
        PlatformTransactionManager transactionManager,
        ArtifactStorePort artifactStore
    ) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(
            TransactionDefinition.PROPAGATION_REQUIRES_NEW
        );
        template.setIsolationLevel(
            TransactionDefinition.ISOLATION_READ_COMMITTED
        );
        this.ledger = new JdbcLedger(jdbcTemplate);
        this.transactions = work -> template.execute(status -> work.get());
        this.artifactStore = Objects.requireNonNull(artifactStore, "artifactStore");
    }

    BimLwV2PublicationPreparationRepository(
        Ledger ledger,
        TransactionRunner transactions,
        ArtifactStorePort artifactStore
    ) {
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.artifactStore = Objects.requireNonNull(artifactStore, "artifactStore");
    }

    public BeginValidationResult beginValidation(BeginValidationCommand command) {
        BeginValidationCommand safe = Objects.requireNonNull(command, "command");
        return inTransaction(() -> beginValidationInTransaction(safe));
    }

    public PreparationResult prepareVisualPublication(
        PrepareVisualPublicationCommand command
    ) {
        PrepareVisualPublicationCommand safe = Objects.requireNonNull(
            command,
            "command"
        );
        validatePublicationEvidence(safe);
        return inTransaction(() -> prepareVisualPublicationInTransaction(safe));
    }

    private BeginValidationResult beginValidationInTransaction(
        BeginValidationCommand command
    ) {
        long jobId = command.claim().jobId();
        long attemptId = command.claim().attemptId();
        TargetScope unlockedScope = ledger.readTargetScope(jobId);
        ledger.lockCanonicalTarget(unlockedScope);
        JobState job = ledger.lockJob(jobId);
        if (!unlockedScope.equals(job.scope())) {
            throw new IllegalStateException(
                "BIM-LW target scope changed while acquiring its canonical lock"
            );
        }
        verifyCurrentJob(job);
        if (ledger.newestTargetGeneration(job.scope()) != job.targetGeneration()) {
            throw new IllegalStateException("BIM-LW attempt target was superseded");
        }
        AttemptState attempt = ledger.lockAttempt(jobId, attemptId);
        verifyOwnedAttempt(command, job, attempt, true);

        BatchBinding expected = BatchBinding.from(command);
        BatchBinding persisted = ledger.lockBatch(jobId, attemptId);
        if (persisted == null) {
            ledger.insertBatch(expected);
            persisted = ledger.lockBatch(jobId, attemptId);
        }
        if (!expected.equals(persisted)) {
            throw new IllegalStateException(
                "BIM-LW attempt is already bound to another artifact batch"
            );
        }
        if ("VALIDATING".equals(attempt.status())) {
            BeginValidationResult result = new BeginValidationResult(
                persisted,
                false
            );
            ledger.assertFenceStillLive(attempt, "VALIDATING");
            return result;
        }
        if (!ledger.compareAndSetAttemptStatus(
            attempt,
            "RUNNING",
            "VALIDATING"
        )) {
            throw new IllegalStateException(
                "BIM-LW attempt lost its validation state race"
            );
        }
        return new BeginValidationResult(persisted, true);
    }

    private PreparationResult prepareVisualPublicationInTransaction(
        PrepareVisualPublicationCommand command
    ) {
        long jobId = command.claim().jobId();
        long attemptId = command.claim().attemptId();
        TargetScope unlockedScope = ledger.readTargetScope(jobId);
        ledger.lockCanonicalTarget(unlockedScope);
        JobState job = ledger.lockJob(jobId);
        if (!unlockedScope.equals(job.scope())) {
            throw new IllegalStateException(
                "BIM-LW target scope changed while acquiring its canonical lock"
            );
        }
        verifyCurrentJob(job);
        if (ledger.newestTargetGeneration(job.scope()) != job.targetGeneration()) {
            throw new IllegalStateException("BIM-LW attempt target was superseded");
        }
        AttemptState attempt = ledger.lockAttempt(jobId, attemptId);
        verifyOwnedAttempt(
            command.claim(),
            command.leaseOwner(),
            command.desiredTarget(),
            job,
            attempt,
            false
        );
        BatchBinding expected = BatchBinding.from(command);
        BatchBinding persisted = ledger.lockBatch(jobId, attemptId);
        if (!expected.equals(persisted)) {
            throw new IllegalStateException(
                "BIM-LW publication command does not match its persisted batch"
            );
        }
        verifyManifestBinding(command, job, attempt);
        PreparedArtifactSetSnapshot existing = ledger.lockPreparedArtifactSet(
            jobId,
            attemptId,
            job.scope()
        );
        if (existing != null) {
            List<PreparedStorageEvidence> storageEvidence =
                ledger.lockPreparedStorageEvidence(
                    persisted,
                    preparedStorageObjectIds(existing)
                );
            verifyPreparedReplay(
                existing,
                command,
                job,
                persisted,
                storageEvidence
            );
            if (!"PUBLISHING".equals(attempt.status())) {
                throw new IllegalStateException(
                    "BIM-LW prepared publication has an inconsistent attempt state"
                );
            }
            PreparationResult result = new PreparationResult(
                existing.artifactSetId(),
                existing.artifactSetDigest(),
                false
            );
            ledger.assertFenceStillLive(attempt, "PUBLISHING");
            return result;
        }
        if (!"VALIDATING".equals(attempt.status())) {
            throw new IllegalStateException("BIM-LW attempt is not ready for preparation");
        }
        List<ArtifactStorePort.V2ResolvedPublicationArtifact> resolved =
            List.copyOf(artifactStore.resolveV2Publication(
                command.resolverCommand()
            ));
        verifyResolvedArtifacts(command.resolverCommand(), resolved);
        NewArtifactSet newSet = NewArtifactSet.from(
            job,
            attempt,
            command,
            resolved
        );
        long artifactSetId = ledger.insertArtifactSet(newSet);
        ledger.insertArtifactSlots(artifactSetId, resolved);
        ledger.insertCompleteProjection(
            artifactSetId,
            job.scope(),
            command.projectionVersion(),
            command.sourceSystem(),
            command.projectionSeed()
        );
        if (!ledger.compareAndSetAttemptStatus(
            attempt,
            "VALIDATING",
            "PUBLISHING"
        )) {
            throw new IllegalStateException(
                "BIM-LW attempt lost its publication preparation race"
            );
        }
        return new PreparationResult(
            artifactSetId,
            command.manifest().artifactSetDigest(),
            true
        );
    }

    private void verifyCurrentJob(JobState job) {
        if (!"RUNNING".equals(job.status()) || job.targetGeneration() < 1L) {
            throw new IllegalStateException("BIM-LW job is not the current running target");
        }
    }

    private void verifyOwnedAttempt(
        BeginValidationCommand command,
        JobState job,
        AttemptState attempt,
        boolean allowRunning
    ) {
        verifyOwnedAttempt(
            command.claim(),
            command.leaseOwner(),
            command.desiredTarget(),
            job,
            attempt,
            allowRunning
        );
    }

    private void verifyOwnedAttempt(
        BimLwV2AttemptClaim claim,
        String leaseOwner,
        BimLwV2DesiredTarget desiredTarget,
        JobState job,
        AttemptState attempt,
        boolean allowRunning
    ) {
        boolean statusValid = allowRunning
            ? List.of("RUNNING", "VALIDATING").contains(attempt.status())
            : List.of("VALIDATING", "PUBLISHING").contains(attempt.status());
        boolean exact = attempt.attemptId() == claim.attemptId()
            && attempt.jobId() == claim.jobId()
            && attempt.leaseEpoch() == claim.leaseEpoch()
            && Objects.equals(attempt.fencingToken(), claim.fencingToken())
            && Objects.equals(attempt.leaseOwner(), leaseOwner)
            && attempt.leaseValid()
            && statusValid;
        if (!exact) {
            throw new IllegalStateException(
                "BIM-LW attempt lease, owner, fence or state is no longer valid"
            );
        }
        if (!matchesJobDesiredTarget(job.desiredTarget(), desiredTarget)
            || !matchesJobDesiredTarget(
                desiredTarget,
                attempt.executionTarget()
            )) {
            throw new IllegalStateException(
                "BIM-LW attempt execution target differs from the current desired target"
            );
        }
    }

    private static boolean matchesJobDesiredTarget(
        BimLwV2DesiredTarget jobTarget,
        BimLwV2DesiredTarget attemptTarget
    ) {
        return jobTarget != null
            && attemptTarget != null
            && Objects.equals(jobTarget.workerBuildId(), attemptTarget.workerBuildId())
            && Objects.equals(jobTarget.converterVersion(), attemptTarget.converterVersion())
            && Objects.equals(jobTarget.configDigest(), attemptTarget.configDigest());
    }

    private void verifyManifestBinding(
        PrepareVisualPublicationCommand command,
        JobState job,
        AttemptState attempt
    ) {
        TargetScope scope = job.scope();
        BimArtifactManifestV2 manifest = command.manifest();
        BimArtifactManifestV2.Binding binding = manifest.binding();
        BimArtifactManifestV2.Source source = manifest.source();
        BimArtifactManifestV2.Converter converter = manifest.converter();
        boolean exact = Long.toString(scope.projectId()).equals(binding.projectId())
            && Long.toString(scope.modelId()).equals(binding.modelId())
            && Objects.equals(scope.canonicalAssetUuid(), binding.canonicalAssetUuid())
            && Long.toString(scope.fileId()).equals(binding.fileId())
            && Long.toString(scope.revisionId()).equals(binding.revisionId())
            && Long.toString(scope.sourceObjectVersionId()).equals(
                source.sourceObjectVersionId()
            )
            && Long.toString(scope.sourceStorageObjectId()).equals(
                source.storageObjectId()
            )
            && Objects.equals(
                scope.sourcePhysicalObjectVersionId(),
                source.physicalObjectVersionId()
            )
            && Objects.equals(scope.sourceChecksum(), source.checksum())
            && scope.sourceSizeBytes() == source.sizeBytes()
            && Objects.equals(scope.packageSchemaVersion(), manifest.manifestSchemaVersion())
            && Objects.equals(
                expectedConverterName(attempt.providerId()),
                converter.name()
            )
            && Objects.equals(job.desiredTarget().converterVersion(), converter.version())
            && Objects.equals(job.desiredTarget().workerBuildId(), converter.workerBuildId())
            && Objects.equals(job.desiredTarget().configDigest(), manifest.configHash());
        if (!exact) {
            throw new IllegalStateException(
                "BIM-LW manifest is bound to another project, source or desired target"
            );
        }
    }

    private static String expectedConverterName(String providerId) {
        return switch (providerId) {
            case "IFC_OPEN_SOURCE" -> "THAT_OPEN_FRAGMENTS";
            default -> null;
        };
    }

    private static void validatePublicationEvidence(
        PrepareVisualPublicationCommand command
    ) {
        BimArtifactDigestV3.verify(command.manifest());
        verifySealedBatch(command);
        if (!Objects.equals(
            command.manifest().artifactSetDigest(),
            command.projectionSeed().artifactSetDigest()
        )) {
            throw new IllegalArgumentException(
                "BIM-LW projection is bound to another artifact set"
            );
        }
        Map<BimArtifactPayloadSlot, BimArtifactManifestV2.Payload> payloads =
            command.manifest().payloads().stream().collect(
                java.util.stream.Collectors.toUnmodifiableMap(
                    BimArtifactManifestV2.Payload::slot,
                    payload -> payload
                )
            );
        ComponentProjectionSeed.PayloadDigests digests =
            command.projectionSeed().payloadDigests();
        if (!Objects.equals(
            payloads.get(BimArtifactPayloadSlot.COMPONENT_INDEX).checksum(),
            digests.componentIndex()
        ) || !Objects.equals(
            payloads.get(BimArtifactPayloadSlot.PROPERTIES).checksum(),
            digests.properties()
        ) || !Objects.equals(
            payloads.get(BimArtifactPayloadSlot.RELATIONS).checksum(),
            digests.relations()
        )) {
            throw new IllegalArgumentException(
                "BIM-LW projection digests do not match the validated manifest"
            );
        }
        Map<BimOutputSlot, ArtifactStorePort.V2PublicationArtifactEvidence> evidence =
            command.resolverCommand().artifacts().stream().collect(
                java.util.stream.Collectors.toUnmodifiableMap(
                    ArtifactStorePort.V2PublicationArtifactEvidence::slot,
                    artifact -> artifact
                )
            );
        for (BimArtifactManifestV2.Payload payload : command.manifest().payloads()) {
            ArtifactStorePort.V2PublicationArtifactEvidence artifact = evidence.get(
                BimOutputSlot.valueOf(payload.slot().name())
            );
            if (artifact == null
                || !Objects.equals(artifact.artifactHandle().value(), payload.artifactRef())
                || !Objects.equals(artifact.checksum(), payload.checksum())
                || !Objects.equals(artifact.mimeType(), payload.mimeType())
                || artifact.sizeBytes() != payload.sizeBytes()) {
                throw new IllegalArgumentException(
                    "BIM-LW resolver evidence differs from the validated manifest"
                );
            }
        }
    }

    private static void verifySealedBatch(
        PrepareVisualPublicationCommand command
    ) {
        ArtifactStorePort.V2ManifestSealCommand seal = command
            .validatedManifest()
            .sealCommand();
        ArtifactStorePort.V2ArtifactBatch batch = command.sealedBatch();
        if (!Objects.equals(batch.batchHandle(), seal.batchHandle())
            || !Objects.equals(batch.attemptHandle(), seal.attemptHandle())) {
            throw new IllegalArgumentException(
                "BIM-LW sealed batch differs from the validated manifest"
            );
        }
        byte[] bytes;
        try {
            bytes = MANIFEST_JSON.writeValueAsBytes(command.manifest());
        } catch (JsonProcessingException failure) {
            throw new IllegalArgumentException(
                "BIM-LW validated manifest cannot be serialized safely",
                failure
            );
        }
        ArtifactStorePort.V2StagedArtifact manifest = batch.manifestEvidence();
        if (!"application/json".equals(manifest.mimeType())
            || manifest.sizeBytes() != bytes.length
            || !Objects.equals(manifest.checksum(), sha256(bytes))) {
            throw new IllegalArgumentException(
                "BIM-LW sealed manifest evidence does not match the validated manifest"
            );
        }
        Map<BimOutputSlot, ArtifactStorePort.V2StagedArtifact> staged =
            seal.payloadStage().businessArtifacts();
        if (!batch.businessArtifactEvidence().equals(staged)) {
            throw new IllegalArgumentException(
                "BIM-LW sealed batch payloads differ from the validated manifest"
            );
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(bytes)
            );
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static void verifyResolvedArtifacts(
        ArtifactStorePort.V2PublicationResolveCommand command,
        List<ArtifactStorePort.V2ResolvedPublicationArtifact> resolved
    ) {
        Map<BimOutputSlot, ArtifactStorePort.V2PublicationArtifactEvidence> expected =
            command.artifacts().stream().collect(
                java.util.stream.Collectors.toUnmodifiableMap(
                    ArtifactStorePort.V2PublicationArtifactEvidence::slot,
                    artifact -> artifact
                )
            );
        EnumMap<BimOutputSlot, ArtifactStorePort.V2ResolvedPublicationArtifact> actual =
            new EnumMap<>(BimOutputSlot.class);
        HashSet<Long> storageIds = new HashSet<>();
        for (ArtifactStorePort.V2ResolvedPublicationArtifact artifact : resolved) {
            ArtifactStorePort.V2PublicationArtifactEvidence evidence = expected.get(
                artifact.slot()
            );
            if (evidence == null
                || actual.put(artifact.slot(), artifact) != null
                || !storageIds.add(artifact.internalStorageObjectId())
                || !Objects.equals(evidence.artifactHandle(), artifact.artifactHandle())
                || !Objects.equals(evidence.checksum(), artifact.checksum())
                || !Objects.equals(evidence.mimeType(), artifact.mimeType())
                || evidence.sizeBytes() != artifact.sizeBytes()) {
                throw new IllegalStateException(
                    "BIM-LW storage resolver returned another artifact batch"
                );
            }
        }
        Set<BimOutputSlot> required = Set.copyOf(
            ArtifactStorePort.v2PublicationSlots()
        );
        if (actual.size() != required.size()
            || !actual.keySet().containsAll(required)) {
            throw new IllegalStateException(
                "BIM-LW storage resolver must return the exact 8+1 object set"
            );
        }
    }

    private static void verifyPreparedReplay(
        PreparedArtifactSetSnapshot existing,
        PrepareVisualPublicationCommand command,
        JobState job,
        BatchBinding batch,
        List<PreparedStorageEvidence> persistedStorage
    ) {
        boolean headerMatches = existing.jobId() == job.jobId()
            && existing.attemptId() == command.claim().attemptId()
            && Objects.equals(existing.scope(), job.scope())
            && Objects.equals(
                existing.artifactSetDigest(),
                command.manifest().artifactSetDigest()
            )
            && "VALIDATING".equals(existing.status());
        Map<BimOutputSlot, ArtifactStorePort.V2PublicationArtifactEvidence> evidence =
            command.resolverCommand().artifacts().stream().collect(
                java.util.stream.Collectors.toUnmodifiableMap(
                    ArtifactStorePort.V2PublicationArtifactEvidence::slot,
                    artifact -> artifact
                )
            );
        boolean manifestMatches = storedMatches(
            existing.manifest(),
            evidence.get(BimOutputSlot.MANIFEST)
        );
        boolean slotsMatch = existing.slots().keySet().equals(
            ArtifactStorePort.v2BusinessSlots()
        );
        HashSet<Long> storageIds = new HashSet<>();
        storageIds.add(existing.manifest().storageObjectId());
        for (BimOutputSlot slot : ArtifactStorePort.v2BusinessSlots()) {
            StoredArtifact stored = existing.slots().get(slot);
            slotsMatch = slotsMatch
                && storedMatches(stored, evidence.get(slot))
                && "VERIFIED".equals(stored.verificationStatus())
                && storageIds.add(stored.storageObjectId());
        }
        boolean storageMatches = preparedStorageMatches(
            batch,
            evidence,
            existing,
            storageIds,
            persistedStorage
        );
        StoredProjection projection = existing.projection();
        List<StoredProjectionRow> expectedRows = command.projectionSeed()
            .components().stream()
            .map(component -> new StoredProjectionRow(
                component.localId(),
                command.sourceSystem(),
                component.sourceStableId(),
                component.name(),
                component.category(),
                component.type(),
                component.floor(),
                "UNMAPPED",
                null
            ))
            .toList();
        boolean projectionMatches = projection != null
            && "COMPLETE".equals(projection.status())
            && Objects.equals(
                projection.projectionVersion(),
                command.projectionVersion()
            )
            && Objects.equals(
                projection.artifactSetDigest(),
                command.projectionSeed().artifactSetDigest()
            )
            && Objects.equals(
                projection.payloadDigests(),
                command.projectionSeed().payloadDigests()
            )
            && Objects.equals(projection.rows(), expectedRows);
        if (!headerMatches
            || !manifestMatches
            || !slotsMatch
            || !storageMatches
            || !projectionMatches) {
            throw new IllegalStateException(
                "BIM-LW existing publication differs from the requested artifact set"
            );
        }
    }

    private static Set<Long> preparedStorageObjectIds(
        PreparedArtifactSetSnapshot existing
    ) {
        HashSet<Long> ids = new HashSet<>();
        ids.add(existing.manifest().storageObjectId());
        existing.slots().values().forEach(slot -> ids.add(slot.storageObjectId()));
        return Set.copyOf(ids);
    }

    private static boolean preparedStorageMatches(
        BatchBinding batch,
        Map<BimOutputSlot, ArtifactStorePort.V2PublicationArtifactEvidence> expected,
        PreparedArtifactSetSnapshot existing,
        Set<Long> storedIds,
        List<PreparedStorageEvidence> persistedStorage
    ) {
        if (storedIds.size() != ArtifactStorePort.v2PublicationSlots().size()
            || persistedStorage == null
            || persistedStorage.size()
                != ArtifactStorePort.v2PublicationSlots().size()) {
            return false;
        }
        Map<Long, PreparedStorageEvidence> byId = persistedStorage.stream()
            .collect(java.util.stream.Collectors.toUnmodifiableMap(
                PreparedStorageEvidence::storageObjectId,
                row -> row
            ));
        if (!byId.keySet().equals(storedIds)) return false;
        for (BimOutputSlot slot : ArtifactStorePort.v2PublicationSlots()) {
            StoredArtifact stored = slot == BimOutputSlot.MANIFEST
                ? existing.manifest()
                : existing.slots().get(slot);
            ArtifactStorePort.V2PublicationArtifactEvidence requested =
                expected.get(slot);
            PreparedStorageEvidence row = stored == null
                ? null
                : byId.get(stored.storageObjectId());
            String operationDigest = operationDigest(batch, slot);
            if (row == null
                || requested == null
                || !Objects.equals(
                    requested.artifactHandle().value(),
                    "bimart_" + operationDigest
                )
                || !Objects.equals(row.operationDigest(), operationDigest)
                || !Objects.equals(row.batchDigest(), batch.batchDigest())
                || !"MINIO".equals(row.provider())
                || !"BIM_LW_ARTIFACT".equals(row.sourceProvider())
                || row.objectVersion() == null
                || row.objectVersion().isBlank()
                || row.deleted()
                || !"OBJECT_STORED".equals(row.storageState())
                || !"STAGED".equals(row.migrationState())
                || !row.verified()
                || !Objects.equals(row.checksum(), stored.checksum())
                || !Objects.equals(row.contentType(), stored.contentType())
                || row.sizeBytes() != stored.sizeBytes()) {
                return false;
            }
        }
        return true;
    }

    private static String operationDigest(
        BatchBinding batch,
        BimOutputSlot slot
    ) {
        return sha256((
            "BIM_LW_ARTIFACT_V2_SLOT\u0000"
                + batch.batchHandle() + "\u0000"
                + batch.attemptHandle() + "\u0000"
                + slot.name() + "\u0000"
                + batch.idempotencyKey()
        ).getBytes(StandardCharsets.UTF_8));
    }

    private static boolean storedMatches(
        StoredArtifact stored,
        ArtifactStorePort.V2PublicationArtifactEvidence evidence
    ) {
        return stored != null
            && evidence != null
            && stored.storageObjectId() > 0L
            && Objects.equals(stored.checksum(), evidence.checksum())
            && Objects.equals(stored.contentType(), evidence.mimeType())
            && stored.sizeBytes() == evidence.sizeBytes();
    }

    @SuppressWarnings("unchecked")
    private <T> T inTransaction(Supplier<T> work) {
        T value = (T) transactions.required(work);
        if (value == null) {
            throw new IllegalStateException("BIM-LW preparation transaction returned no result");
        }
        return value;
    }

    @FunctionalInterface
    interface TransactionRunner {
        Object required(Supplier<?> work);
    }

    interface Ledger {
        TargetScope readTargetScope(long jobId);

        void lockCanonicalTarget(TargetScope scope);

        JobState lockJob(long jobId);

        long newestTargetGeneration(TargetScope scope);

        AttemptState lockAttempt(long jobId, long attemptId);

        BatchBinding lockBatch(long jobId, long attemptId);

        void insertBatch(BatchBinding binding);

        boolean compareAndSetAttemptStatus(
            AttemptState attempt,
            String expectedStatus,
            String targetStatus
        );

        default void assertFenceStillLive(
            AttemptState attempt,
            String requiredStatus
        ) {
            throw new UnsupportedOperationException();
        }

        default PreparedArtifactSetSnapshot lockPreparedArtifactSet(
            long jobId,
            long attemptId,
            TargetScope authoritativeScope
        ) {
            throw new UnsupportedOperationException();
        }

        default List<PreparedStorageEvidence> lockPreparedStorageEvidence(
            BatchBinding binding,
            Set<Long> storageObjectIds
        ) {
            throw new UnsupportedOperationException();
        }

        default long insertArtifactSet(NewArtifactSet artifactSet) {
            throw new UnsupportedOperationException();
        }

        default void insertArtifactSlots(
            long artifactSetId,
            List<ArtifactStorePort.V2ResolvedPublicationArtifact> artifacts
        ) {
            throw new UnsupportedOperationException();
        }

        default void insertCompleteProjection(
            long artifactSetId,
            TargetScope scope,
            String projectionVersion,
            String sourceSystem,
            ComponentProjectionSeed projection
        ) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class JdbcLedger implements Ledger {

        private final NamedParameterJdbcTemplate jdbc;
        private final BimLwV2CanonicalSourceFence canonicalSourceFence;

        private JdbcLedger(NamedParameterJdbcTemplate jdbc) {
            this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
            this.canonicalSourceFence = new BimLwV2CanonicalSourceFence(jdbc);
        }

        @Override
        public TargetScope readTargetScope(long jobId) {
            try {
                return jdbc.queryForObject(targetScopeSql(false), Map.of(
                    "jobId", jobId
                ), JdbcLedger::mapTargetScope);
            } catch (EmptyResultDataAccessException error) {
                throw new IllegalStateException("BIM-LW job does not exist", error);
            }
        }

        @Override
        public void lockCanonicalTarget(TargetScope scope) {
            canonicalSourceFence.lockAndVerify(canonicalTarget(scope));
        }

        @Override
        public JobState lockJob(long jobId) {
            try {
                return jdbc.queryForObject("""
                    SELECT job.id, job.status, job.target_generation,
                           job.project_id, job.model_id, job.file_id,
                           file.asset_uuid AS canonical_asset_uuid,
                           job.revision_id, job.source_revision_object_id,
                           job.source_object_version_id,
                           job.source_storage_object_id,
                           job.source_physical_object_version_id,
                           job.desired_profile,
                           job.package_schema_version, job.source_checksum,
                           job.source_size_bytes, job.source_mime_type,
                           job.desired_worker_build_id,
                           job.desired_converter_version,
                           job.desired_config_hash
                    FROM visualization_bim_lw_jobs job
                    JOIN data_file_resources file
                      ON file.project_id = job.project_id
                     AND file.id = job.file_id
                    WHERE job.id = :jobId
                    FOR UPDATE OF job
                    """, Map.of("jobId", jobId), (row, rowNumber) ->
                    new JobState(
                        row.getLong("id"),
                        row.getString("status"),
                        row.getLong("target_generation"),
                        mapTargetScope(row, rowNumber),
                        new BimLwV2DesiredTarget(
                            row.getString("desired_worker_build_id"),
                            row.getString("desired_converter_version"),
                            row.getString("desired_config_hash")
                        )
                    ));
            } catch (EmptyResultDataAccessException error) {
                throw new IllegalStateException("BIM-LW job does not exist", error);
            }
        }

        @Override
        public long newestTargetGeneration(TargetScope scope) {
            Long generation = jdbc.queryForObject("""
                SELECT MAX(target_generation)
                FROM visualization_bim_lw_jobs
                WHERE project_id = :projectId
                  AND model_id = :modelId
                  AND revision_id = :revisionId
                  AND source_object_version_id = :sourceObjectVersionId
                  AND desired_profile = :desiredProfile
                """, scopeParameters(scope), Long.class);
            if (generation == null || generation < 1L) {
                throw new IllegalStateException("BIM-LW current target generation is missing");
            }
            return generation;
        }

        @Override
        public AttemptState lockAttempt(long jobId, long attemptId) {
            try {
                return jdbc.queryForObject("""
                    SELECT id, job_id, status, lease_epoch, fencing_token,
                           lease_owner,
                           CASE WHEN lease_expires_at > NOW() THEN 1 ELSE 0 END
                               AS lease_valid,
                           provider_id, worker_build_id, converter_version,
                           provider_version, config_digest
                    FROM visualization_bim_lw_attempts
                    WHERE id = :attemptId AND job_id = :jobId
                    FOR UPDATE
                    """, Map.of(
                        "jobId", jobId,
                        "attemptId", attemptId
                    ), (row, rowNumber) -> new AttemptState(
                        row.getLong("id"),
                        row.getLong("job_id"),
                        row.getString("status"),
                        row.getLong("lease_epoch"),
                        row.getString("fencing_token"),
                        row.getString("lease_owner"),
                        row.getInt("lease_valid") == 1,
                        row.getString("provider_id"),
                        new BimLwV2DesiredTarget(
                            row.getString("worker_build_id"),
                            row.getString("converter_version"),
                            row.getString("config_digest"),
                            row.getString("provider_version")
                        )
                    ));
            } catch (EmptyResultDataAccessException error) {
                throw new IllegalStateException("BIM-LW attempt does not exist", error);
            }
        }

        @Override
        public BatchBinding lockBatch(long jobId, long attemptId) {
            List<BatchBinding> rows = jdbc.query("""
                SELECT attempt_id, job_id, batch_handle, attempt_handle,
                       idempotency_key, batch_digest
                FROM visualization_bim_lw_attempt_artifact_batches
                WHERE job_id = :jobId AND attempt_id = :attemptId
                FOR UPDATE
                """, Map.of(
                    "jobId", jobId,
                    "attemptId", attemptId
                ), (row, rowNumber) -> new BatchBinding(
                    row.getLong("attempt_id"),
                    row.getLong("job_id"),
                    row.getString("batch_handle"),
                    row.getString("attempt_handle"),
                    row.getString("idempotency_key"),
                    row.getString("batch_digest")
                ));
            if (rows.size() > 1) {
                throw new IllegalStateException("BIM-LW attempt has multiple batches");
            }
            return rows.isEmpty() ? null : rows.getFirst();
        }

        @Override
        public void insertBatch(BatchBinding binding) {
            jdbc.update("""
                INSERT INTO visualization_bim_lw_attempt_artifact_batches (
                    attempt_id, job_id, batch_handle, attempt_handle,
                    idempotency_key, batch_digest
                ) VALUES (
                    :attemptId, :jobId, :batchHandle, :attemptHandle,
                    :idempotencyKey, :batchDigest
                )
                """, new MapSqlParameterSource()
                .addValue("attemptId", binding.attemptId())
                .addValue("jobId", binding.jobId())
                .addValue("batchHandle", binding.batchHandle())
                .addValue("attemptHandle", binding.attemptHandle())
                .addValue("idempotencyKey", binding.idempotencyKey())
                .addValue("batchDigest", binding.batchDigest()));
        }

        @Override
        public boolean compareAndSetAttemptStatus(
            AttemptState attempt,
            String expectedStatus,
            String targetStatus
        ) {
            return jdbc.update("""
                UPDATE visualization_bim_lw_attempts
                SET status = :targetStatus
                WHERE id = :attemptId
                  AND job_id = :jobId
                  AND status = :expectedStatus
                  AND lease_epoch = :leaseEpoch
                  AND fencing_token = :fencingToken
                  AND lease_owner = :leaseOwner
                  AND lease_expires_at > NOW()
                """, new MapSqlParameterSource()
                .addValue("targetStatus", targetStatus)
                .addValue("expectedStatus", expectedStatus)
                .addValue("attemptId", attempt.attemptId())
                .addValue("jobId", attempt.jobId())
                .addValue("leaseEpoch", attempt.leaseEpoch())
                .addValue("fencingToken", attempt.fencingToken())
                .addValue("leaseOwner", attempt.leaseOwner())) == 1;
        }

        @Override
        public void assertFenceStillLive(
            AttemptState attempt,
            String requiredStatus
        ) {
            String safeStatus = requireText(requiredStatus, "requiredStatus");
            List<Long> rows = jdbc.queryForList("""
                SELECT attempt.id
                FROM visualization_bim_lw_attempts attempt
                JOIN visualization_bim_lw_jobs job ON job.id = attempt.job_id
                WHERE attempt.id = :attemptId
                  AND attempt.job_id = :jobId
                  AND attempt.status = :requiredStatus
                  AND job.status = 'RUNNING'
                  AND attempt.lease_epoch = :leaseEpoch
                  AND attempt.fencing_token = :fencingToken
                  AND attempt.lease_owner = :leaseOwner
                  AND attempt.lease_expires_at > NOW()
                FOR UPDATE OF attempt
                """, new MapSqlParameterSource()
                .addValue("attemptId", attempt.attemptId())
                .addValue("jobId", attempt.jobId())
                .addValue("requiredStatus", safeStatus)
                .addValue("leaseEpoch", attempt.leaseEpoch())
                .addValue("fencingToken", attempt.fencingToken())
                .addValue("leaseOwner", attempt.leaseOwner()), Long.class);
            if (rows.size() != 1) {
                throw new IllegalStateException(
                    "BIM-LW attempt lease, owner, fence or state expired before replay"
                );
            }
        }

        @Override
        public PreparedArtifactSetSnapshot lockPreparedArtifactSet(
            long jobId,
            long attemptId,
            TargetScope authoritativeScope
        ) {
            List<PreparedArtifactSetHeader> rows = jdbc.query("""
                SELECT artifact.id, artifact.job_id, artifact.attempt_id,
                       artifact.project_id, artifact.model_id, artifact.file_id,
                       artifact.revision_id,
                       artifact.source_object_version_id,
                       artifact.source_storage_object_id,
                       artifact.source_physical_object_version_id,
                       artifact.desired_profile,
                       artifact.artifact_set_digest,
                       artifact.status, artifact.manifest_storage_object_id,
                       artifact.manifest_checksum,
                       artifact.manifest_content_type,
                       artifact.manifest_size_bytes
                FROM visualization_bim_lw_artifact_sets artifact
                WHERE artifact.job_id = :jobId
                  AND artifact.attempt_id = :attemptId
                FOR UPDATE
                """, Map.of(
                    "jobId", jobId,
                    "attemptId", attemptId
                ), (row, rowNumber) -> {
                    boolean scopeMatches =
                        row.getLong("project_id") == authoritativeScope.projectId()
                        && row.getLong("model_id") == authoritativeScope.modelId()
                        && row.getLong("file_id") == authoritativeScope.fileId()
                        && row.getLong("revision_id") == authoritativeScope.revisionId()
                        && row.getLong("source_object_version_id")
                            == authoritativeScope.sourceObjectVersionId()
                        && row.getLong("source_storage_object_id")
                            == authoritativeScope.sourceStorageObjectId()
                        && Objects.equals(
                            row.getString("source_physical_object_version_id"),
                            authoritativeScope.sourcePhysicalObjectVersionId()
                        )
                        && Objects.equals(
                            row.getString("desired_profile"),
                            authoritativeScope.desiredProfile()
                        );
                    if (!scopeMatches) {
                        throw new IllegalStateException(
                            "BIM-LW prepared artifact set crossed its canonical scope"
                        );
                    }
                    return new PreparedArtifactSetHeader(
                        row.getLong("id"),
                        row.getLong("job_id"),
                        row.getLong("attempt_id"),
                        authoritativeScope,
                        row.getString("artifact_set_digest"),
                        row.getString("status"),
                        new StoredArtifact(
                            row.getLong("manifest_storage_object_id"),
                            row.getString("manifest_checksum"),
                            row.getString("manifest_content_type"),
                            row.getLong("manifest_size_bytes"),
                            "VERIFIED"
                        )
                    );
                });
            if (rows.size() > 1) {
                throw new IllegalStateException(
                    "BIM-LW attempt has multiple prepared artifact sets"
                );
            }
            if (rows.isEmpty()) {
                return null;
            }
            PreparedArtifactSetHeader header = rows.getFirst();
            EnumMap<BimOutputSlot, StoredArtifact> slots = new EnumMap<>(
                BimOutputSlot.class
            );
            jdbc.query("""
                SELECT slot_code, storage_object_id, checksum,
                       content_type, size_bytes, verification_status
                FROM visualization_bim_lw_artifact_slots
                WHERE artifact_set_id = :artifactSetId
                ORDER BY slot_code
                FOR UPDATE
                """, Map.of("artifactSetId", header.artifactSetId()), row -> {
                    BimOutputSlot slot = BimOutputSlot.valueOf(
                        row.getString("slot_code")
                    );
                    if (slots.put(slot, new StoredArtifact(
                        row.getLong("storage_object_id"),
                        row.getString("checksum"),
                        row.getString("content_type"),
                        row.getLong("size_bytes"),
                        row.getString("verification_status")
                    )) != null) {
                        throw new IllegalStateException(
                            "BIM-LW artifact set contains duplicate slots"
                        );
                    }
                });
            StoredProjection projection = readProjection(header.artifactSetId());
            return new PreparedArtifactSetSnapshot(
                header.artifactSetId(),
                header.jobId(),
                header.attemptId(),
                header.scope(),
                header.artifactSetDigest(),
                header.status(),
                header.manifest(),
                Map.copyOf(slots),
                projection
            );
        }

        @Override
        public List<PreparedStorageEvidence> lockPreparedStorageEvidence(
            BatchBinding binding,
            Set<Long> storageObjectIds
        ) {
            if (storageObjectIds == null
                || storageObjectIds.size()
                    != ArtifactStorePort.v2PublicationSlots().size()
                || storageObjectIds.stream().anyMatch(id -> id == null || id < 1L)) {
                throw new IllegalStateException(
                    "BIM-LW prepared publication has invalid storage references"
                );
            }
            return jdbc.query("""
                SELECT id, provider, source_provider, object_version,
                       checksum, content_type, size_bytes,
                       source_uri_digest, source_path_digest,
                       storage_state, migration_status, deleted,
                       last_verified_at
                FROM data_storage_objects
                WHERE source_uri_digest = :batchDigest
                ORDER BY id
                FOR UPDATE
                """, Map.of("batchDigest", binding.batchDigest()),
                (row, rowNumber) -> new PreparedStorageEvidence(
                    row.getLong("id"),
                    row.getString("provider"),
                    row.getString("source_provider"),
                    row.getString("object_version"),
                    row.getString("checksum"),
                    row.getString("content_type"),
                    row.getLong("size_bytes"),
                    row.getString("source_uri_digest"),
                    row.getString("source_path_digest"),
                    row.getString("storage_state"),
                    row.getString("migration_status"),
                    row.getBoolean("deleted"),
                    row.getTimestamp("last_verified_at") != null
                ));
        }

        @Override
        public long insertArtifactSet(NewArtifactSet artifactSet) {
            var keyHolder = new GeneratedKeyHolder();
            TargetScope scope = artifactSet.scope();
            ArtifactStorePort.V2ResolvedPublicationArtifact manifest =
                artifactSet.manifest();
            jdbc.update("""
                INSERT INTO visualization_bim_lw_artifact_sets (
                    job_id, attempt_id, project_id, model_id, file_id,
                    revision_id, source_object_version_id, desired_profile,
                    source_storage_object_id, source_physical_object_version_id,
                    artifact_set_digest, manifest_storage_object_id,
                    manifest_checksum, manifest_size_bytes,
                    manifest_content_type, status
                ) VALUES (
                    :jobId, :attemptId, :projectId, :modelId, :fileId,
                    :revisionId, :sourceObjectVersionId, :desiredProfile,
                    :sourceStorageObjectId, :sourcePhysicalObjectVersionId,
                    :artifactSetDigest, :manifestStorageObjectId,
                    :manifestChecksum, :manifestSizeBytes,
                    :manifestContentType, 'VALIDATING'
                )
                """, scopeParameters(scope)
                .addValue("jobId", artifactSet.jobId())
                .addValue("attemptId", artifactSet.attemptId())
                .addValue("artifactSetDigest", artifactSet.artifactSetDigest())
                .addValue(
                    "manifestStorageObjectId",
                    manifest.internalStorageObjectId()
                )
                .addValue("manifestChecksum", manifest.checksum())
                .addValue("manifestSizeBytes", manifest.sizeBytes())
                .addValue("manifestContentType", manifest.mimeType()),
                keyHolder,
                new String[] {"id"});
            Number key = keyHolder.getKey();
            if (key == null || key.longValue() < 1L) {
                throw new IllegalStateException("BIM-LW artifact set ID was not returned");
            }
            return key.longValue();
        }

        @Override
        public void insertArtifactSlots(
            long artifactSetId,
            List<ArtifactStorePort.V2ResolvedPublicationArtifact> artifacts
        ) {
            List<MapSqlParameterSource> parameters = artifacts.stream()
                .filter(artifact -> artifact.slot() != BimOutputSlot.MANIFEST)
                .map(artifact -> new MapSqlParameterSource()
                    .addValue("artifactSetId", artifactSetId)
                    .addValue("slotCode", artifact.slot().name())
                    .addValue(
                        "storageObjectId",
                        artifact.internalStorageObjectId()
                    )
                    .addValue("checksum", artifact.checksum())
                    .addValue("sizeBytes", artifact.sizeBytes())
                    .addValue("contentType", artifact.mimeType()))
                .toList();
            if (parameters.size() != ArtifactStorePort.v2BusinessSlots().size()) {
                throw new IllegalStateException(
                    "BIM-LW prepared set must contain exactly eight business slots"
                );
            }
            int[] inserted = jdbc.batchUpdate("""
                INSERT INTO visualization_bim_lw_artifact_slots (
                    artifact_set_id, slot_code, storage_object_id,
                    checksum, size_bytes, content_type,
                    verification_status, verified_at
                ) VALUES (
                    :artifactSetId, :slotCode, :storageObjectId,
                    :checksum, :sizeBytes, :contentType,
                    'VERIFIED', NOW()
                )
                """, parameters.toArray(MapSqlParameterSource[]::new));
            if (inserted.length != parameters.size()) {
                throw new IllegalStateException("BIM-LW artifact slots were not inserted");
            }
        }

        @Override
        public void insertCompleteProjection(
            long artifactSetId,
            TargetScope scope,
            String projectionVersion,
            String sourceSystem,
            ComponentProjectionSeed projection
        ) {
            jdbc.update("""
                INSERT INTO visualization_bim_lw_component_projection_headers (
                    artifact_set_id, projection_version, artifact_set_digest,
                    row_count, component_index_digest, properties_digest,
                    relations_digest, status, completed_at
                ) VALUES (
                    :artifactSetId, :projectionVersion, :artifactSetDigest,
                    :rowCount, :componentIndexDigest, :propertiesDigest,
                    :relationsDigest, 'COMPLETE', NOW()
                )
                """, new MapSqlParameterSource()
                .addValue("artifactSetId", artifactSetId)
                .addValue("projectionVersion", projectionVersion)
                .addValue("artifactSetDigest", projection.artifactSetDigest())
                .addValue("rowCount", projection.components().size())
                .addValue(
                    "componentIndexDigest",
                    projection.payloadDigests().componentIndex()
                )
                .addValue("propertiesDigest", projection.payloadDigests().properties())
                .addValue("relationsDigest", projection.payloadDigests().relations()));
            List<MapSqlParameterSource> parameters = projection.components().stream()
                .map(component -> new MapSqlParameterSource()
                    .addValue("artifactSetId", artifactSetId)
                    .addValue("projectId", scope.projectId())
                    .addValue("modelId", scope.modelId())
                    .addValue("fileId", scope.fileId())
                    .addValue("componentLocalId", Long.toString(component.localId()))
                    .addValue("sourceSystem", sourceSystem)
                    .addValue("sourceStableId", component.sourceStableId())
                    .addValue("componentName", component.name())
                    .addValue("componentCategory", component.category())
                    .addValue("componentType", component.type())
                    .addValue("floorName", component.floor())
                    .addValue(
                        "parentComponentLocalId",
                        component.parentLocalId() == null
                            ? null
                            : Long.toString(component.parentLocalId())
                    )
                    .addValue("componentExternalId", component.sourceStableId()))
                .toList();
            int[] inserted = jdbc.batchUpdate("""
                INSERT INTO visualization_bim_lw_component_projection_rows (
                    artifact_set_id, project_id, model_id, file_id,
                    component_local_id, source_system, source_stable_id,
                    component_identity_id, mapping_status,
                    component_name, component_category, component_type, floor_name,
                    parent_component_local_id, component_external_id
                ) VALUES (
                    :artifactSetId, :projectId, :modelId, :fileId,
                    :componentLocalId, :sourceSystem, :sourceStableId,
                    NULL, 'UNMAPPED',
                    :componentName, :componentCategory, :componentType, :floorName,
                    :parentComponentLocalId, :componentExternalId
                )
                """, parameters.toArray(MapSqlParameterSource[]::new));
            if (inserted.length != parameters.size()) {
                throw new IllegalStateException(
                    "BIM-LW component projection was not inserted"
                );
            }
        }

        private StoredProjection readProjection(long artifactSetId) {
            List<StoredProjectionHeader> headers = jdbc.query("""
                SELECT projection_version, artifact_set_digest, row_count,
                       component_index_digest, properties_digest,
                       relations_digest, status
                FROM visualization_bim_lw_component_projection_headers
                WHERE artifact_set_id = :artifactSetId
                FOR UPDATE
                """, Map.of("artifactSetId", artifactSetId), (row, rowNumber) ->
                new StoredProjectionHeader(
                    row.getString("projection_version"),
                    row.getString("artifact_set_digest"),
                    row.getLong("row_count"),
                    new ComponentProjectionSeed.PayloadDigests(
                        row.getString("component_index_digest"),
                        row.getString("properties_digest"),
                        row.getString("relations_digest")
                    ),
                    row.getString("status")
                ));
            if (headers.size() != 1) {
                throw new IllegalStateException(
                    "BIM-LW prepared projection header is missing or duplicated"
                );
            }
            List<StoredProjectionRow> rows = jdbc.query("""
                SELECT component_local_id, source_system, source_stable_id,
                       component_name, component_category, component_type,
                       floor_name, mapping_status, component_identity_id
                FROM visualization_bim_lw_component_projection_rows
                WHERE artifact_set_id = :artifactSetId
                ORDER BY CAST(component_local_id AS UNSIGNED), component_local_id
                FOR UPDATE
                """, Map.of("artifactSetId", artifactSetId), (row, rowNumber) ->
                new StoredProjectionRow(
                    Long.parseLong(row.getString("component_local_id")),
                    row.getString("source_system"),
                    row.getString("source_stable_id"),
                    row.getString("component_name"),
                    row.getString("component_category"),
                    row.getString("component_type"),
                    row.getString("floor_name"),
                    row.getString("mapping_status"),
                    nullableLong(row.getObject("component_identity_id"))
                ));
            StoredProjectionHeader header = headers.getFirst();
            if (header.rowCount() != rows.size()) {
                throw new IllegalStateException(
                    "BIM-LW prepared projection row count differs"
                );
            }
            return new StoredProjection(
                header.projectionVersion(),
                header.artifactSetDigest(),
                header.payloadDigests(),
                rows,
                header.status()
            );
        }

        private static String targetScopeSql(boolean lock) {
            return """
                SELECT job.project_id, job.model_id, job.file_id,
                       file.asset_uuid AS canonical_asset_uuid,
                       job.revision_id, job.source_revision_object_id,
                       job.source_object_version_id,
                       job.source_storage_object_id,
                       job.source_physical_object_version_id,
                       job.desired_profile,
                       job.package_schema_version, job.source_checksum,
                       job.source_size_bytes, job.source_mime_type
                FROM visualization_bim_lw_jobs job
                JOIN data_file_resources file
                  ON file.project_id = job.project_id
                 AND file.id = job.file_id
                WHERE job.id = :jobId
                """ + (lock ? " FOR UPDATE" : "");
        }

        private static TargetScope mapTargetScope(
            java.sql.ResultSet row,
            int rowNumber
        ) throws java.sql.SQLException {
            return new TargetScope(
                row.getLong("project_id"),
                row.getLong("model_id"),
                row.getLong("file_id"),
                row.getString("canonical_asset_uuid"),
                row.getLong("revision_id"),
                row.getLong("source_revision_object_id"),
                row.getLong("source_object_version_id"),
                row.getLong("source_storage_object_id"),
                row.getString("source_physical_object_version_id"),
                row.getString("desired_profile"),
                row.getString("package_schema_version"),
                row.getString("source_checksum"),
                row.getLong("source_size_bytes"),
                row.getString("source_mime_type")
            );
        }

        private static MapSqlParameterSource scopeParameters(TargetScope scope) {
            return new MapSqlParameterSource()
                .addValue("projectId", scope.projectId())
                .addValue("modelId", scope.modelId())
                .addValue("fileId", scope.fileId())
                .addValue("revisionId", scope.revisionId())
                .addValue("sourceRevisionObjectId", scope.sourceRevisionObjectId())
                .addValue("sourceObjectVersionId", scope.sourceObjectVersionId())
                .addValue("sourceStorageObjectId", scope.sourceStorageObjectId())
                .addValue(
                    "sourcePhysicalObjectVersionId",
                    scope.sourcePhysicalObjectVersionId()
                )
                .addValue("desiredProfile", scope.desiredProfile());
        }

        private static BimLwV2CanonicalSourceFence.Target canonicalTarget(
            TargetScope scope
        ) {
            return new BimLwV2CanonicalSourceFence.Target(
                scope.projectId(),
                scope.modelId(),
                scope.fileId(),
                scope.revisionId(),
                scope.sourceRevisionObjectId(),
                scope.sourceObjectVersionId(),
                scope.sourceStorageObjectId(),
                scope.sourcePhysicalObjectVersionId(),
                scope.sourceChecksum(),
                scope.sourceSizeBytes(),
                scope.sourceMimeType()
            );
        }
    }

    public record BeginValidationCommand(
        BimLwV2AttemptClaim claim,
        String leaseOwner,
        BimLwV2DesiredTarget desiredTarget,
        ArtifactStorePort.V2BatchHandle batchHandle,
        ArtifactStorePort.V2AttemptHandle attemptHandle,
        ArtifactStorePort.V2IdempotencyKey idempotencyKey
    ) {
        public BeginValidationCommand {
            claim = Objects.requireNonNull(claim, "claim");
            leaseOwner = requireText(leaseOwner, "leaseOwner");
            desiredTarget = Objects.requireNonNull(desiredTarget, "desiredTarget");
            batchHandle = Objects.requireNonNull(batchHandle, "batchHandle");
            attemptHandle = Objects.requireNonNull(attemptHandle, "attemptHandle");
            idempotencyKey = Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        }
    }

    public record BeginValidationResult(
        BatchBinding batchBinding,
        boolean changed
    ) {
    }

    public static final class PrepareVisualPublicationCommand {

        private final BimLwV2AttemptClaim claim;
        private final String leaseOwner;
        private final BimLwV2DesiredTarget desiredTarget;
        private final BimLwV2PublicationEvidenceGate.ValidatedManifest
            validatedManifest;
        private final ArtifactStorePort.V2ArtifactBatch sealedBatch;
        private final ArtifactStorePort.V2PublicationResolveCommand resolverCommand;
        private final BimArtifactManifestV2 manifest;
        private final ComponentProjectionSeed projectionSeed;
        private final String projectionVersion;
        private final String sourceSystem;

        public PrepareVisualPublicationCommand(
            BimLwV2AttemptClaim claim,
            String leaseOwner,
            BimLwV2DesiredTarget desiredTarget,
            BimLwV2PublicationEvidenceGate.ValidatedManifest validatedManifest,
            ArtifactStorePort.V2ArtifactBatch sealedBatch
        ) {
            this.claim = Objects.requireNonNull(claim, "claim");
            this.leaseOwner = requireText(leaseOwner, "leaseOwner");
            this.desiredTarget = Objects.requireNonNull(
                desiredTarget,
                "desiredTarget"
            );
            this.validatedManifest = Objects.requireNonNull(
                validatedManifest,
                "validatedManifest"
            );
            this.sealedBatch = Objects.requireNonNull(
                sealedBatch,
                "sealedBatch"
            );
            this.projectionVersion = PROJECTION_VERSION;
            this.sourceSystem = COMPONENT_SOURCE_SYSTEM;
            ArtifactStorePort.V2ManifestSealCommand seal = this
                .validatedManifest
                .sealCommand();
            this.manifest = seal.manifest();
            this.projectionSeed = this.validatedManifest.projectionSeed();
            this.resolverCommand = this.sealedBatch.publicationResolveCommand(
                seal.idempotencyKey()
            );
        }

        public BimLwV2AttemptClaim claim() {
            return claim;
        }

        public String leaseOwner() {
            return leaseOwner;
        }

        public BimLwV2DesiredTarget desiredTarget() {
            return desiredTarget;
        }

        public BimLwV2PublicationEvidenceGate.ValidatedManifest
        validatedManifest() {
            return validatedManifest;
        }

        public ArtifactStorePort.V2ArtifactBatch sealedBatch() {
            return sealedBatch;
        }

        public String projectionVersion() {
            return projectionVersion;
        }

        public String sourceSystem() {
            return sourceSystem;
        }

        public BimArtifactManifestV2 manifest() {
            return manifest;
        }

        public ComponentProjectionSeed projectionSeed() {
            return projectionSeed;
        }

        public ArtifactStorePort.V2PublicationResolveCommand resolverCommand() {
            return resolverCommand;
        }
    }

    public record PreparationResult(
        long artifactSetId,
        String artifactSetDigest,
        boolean changed
    ) {
    }

    record NewArtifactSet(
        long jobId,
        long attemptId,
        TargetScope scope,
        String artifactSetDigest,
        ArtifactStorePort.V2ResolvedPublicationArtifact manifest
    ) {
        static NewArtifactSet from(
            JobState job,
            AttemptState attempt,
            PrepareVisualPublicationCommand command,
            List<ArtifactStorePort.V2ResolvedPublicationArtifact> artifacts
        ) {
            ArtifactStorePort.V2ResolvedPublicationArtifact manifest = artifacts.stream()
                .filter(artifact -> artifact.slot() == BimOutputSlot.MANIFEST)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                    "BIM-LW resolved manifest is missing"
                ));
            return new NewArtifactSet(
                job.jobId(),
                attempt.attemptId(),
                job.scope(),
                command.manifest().artifactSetDigest(),
                manifest
            );
        }
    }

    record PreparedArtifactSetSnapshot(
        long artifactSetId,
        long jobId,
        long attemptId,
        TargetScope scope,
        String artifactSetDigest,
        String status,
        StoredArtifact manifest,
        Map<BimOutputSlot, StoredArtifact> slots,
        StoredProjection projection
    ) {
    }

    private record PreparedArtifactSetHeader(
        long artifactSetId,
        long jobId,
        long attemptId,
        TargetScope scope,
        String artifactSetDigest,
        String status,
        StoredArtifact manifest
    ) {
    }

    record StoredArtifact(
        long storageObjectId,
        String checksum,
        String contentType,
        long sizeBytes,
        String verificationStatus
    ) {
    }

    record PreparedStorageEvidence(
        long storageObjectId,
        String provider,
        String sourceProvider,
        String objectVersion,
        String checksum,
        String contentType,
        long sizeBytes,
        String batchDigest,
        String operationDigest,
        String storageState,
        String migrationState,
        boolean deleted,
        boolean verified
    ) {
    }

    record StoredProjection(
        String projectionVersion,
        String artifactSetDigest,
        ComponentProjectionSeed.PayloadDigests payloadDigests,
        List<StoredProjectionRow> rows,
        String status
    ) {
    }

    record StoredProjectionRow(
        long localId,
        String sourceSystem,
        String sourceStableId,
        String name,
        String category,
        String type,
        String floor,
        String mappingStatus,
        Long componentIdentityId
    ) {
    }

    private record StoredProjectionHeader(
        String projectionVersion,
        String artifactSetDigest,
        long rowCount,
        ComponentProjectionSeed.PayloadDigests payloadDigests,
        String status
    ) {
    }

    record TargetScope(
        long projectId,
        long modelId,
        long fileId,
        String canonicalAssetUuid,
        long revisionId,
        long sourceRevisionObjectId,
        long sourceObjectVersionId,
        long sourceStorageObjectId,
        String sourcePhysicalObjectVersionId,
        String desiredProfile,
        String packageSchemaVersion,
        String sourceChecksum,
        long sourceSizeBytes,
        String sourceMimeType
    ) {
        TargetScope {
            if (sourceStorageObjectId <= 0L
                || sourcePhysicalObjectVersionId == null
                || sourcePhysicalObjectVersionId.isBlank()
                || sourceMimeType == null
                || sourceMimeType.isBlank()) {
                throw new IllegalStateException(
                    "BIM-LW target has no frozen physical MinIO source binding"
                );
            }
        }
    }

    record JobState(
        long jobId,
        String status,
        long targetGeneration,
        TargetScope scope,
        BimLwV2DesiredTarget desiredTarget
    ) {
    }

    record AttemptState(
        long attemptId,
        long jobId,
        String status,
        long leaseEpoch,
        String fencingToken,
        String leaseOwner,
        boolean leaseValid,
        String providerId,
        BimLwV2DesiredTarget executionTarget
    ) {
    }

    record BatchBinding(
        long attemptId,
        long jobId,
        String batchHandle,
        String attemptHandle,
        String idempotencyKey,
        String batchDigest
    ) {
        static BatchBinding from(BeginValidationCommand command) {
            String batch = command.batchHandle().value();
            return new BatchBinding(
                command.claim().attemptId(),
                command.claim().jobId(),
                batch,
                command.attemptHandle().value(),
                command.idempotencyKey().value(),
                batch.substring("bimbatch_".length())
            );
        }

        static BatchBinding from(PrepareVisualPublicationCommand command) {
            String batch = command.resolverCommand().batchHandle().value();
            return new BatchBinding(
                command.claim().attemptId(),
                command.claim().jobId(),
                batch,
                command.resolverCommand().attemptHandle().value(),
                command.resolverCommand().idempotencyKey().value(),
                batch.substring("bimbatch_".length())
            );
        }
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.trim();
    }

    private static Long nullableLong(Object value) {
        return value == null ? null : ((Number) value).longValue();
    }
}
