package com.zhuoyu.delivery.visualization.bimlw.transfer.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** MySQL CAS ledger for resumable remote 8+1 artifact uploads. */
public final class JdbcBimWorkerUploadLedgerRepository
    implements BimWorkerUploadLedgerRepository {

    private final NamedParameterJdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public JdbcBimWorkerUploadLedgerRepository(
        NamedParameterJdbcTemplate jdbc,
        PlatformTransactionManager transactionManager
    ) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        TransactionTemplate template = new TransactionTemplate(
            Objects.requireNonNull(transactionManager, "transactionManager")
        );
        template.setPropagationBehavior(
            TransactionDefinition.PROPAGATION_REQUIRES_NEW
        );
        template.setIsolationLevel(
            TransactionDefinition.ISOLATION_READ_COMMITTED
        );
        this.transactions = template;
    }

    @Override
    public UploadSnapshot createOrLoad(CreateUpload command) {
        CreateUpload safe = Objects.requireNonNull(command, "command");
        try {
            return required(transactions.execute(status ->
                createOrLoadInTransaction(safe)), "upload session");
        } catch (DuplicateKeyException race) {
            UploadSnapshot existing = findByCommand(safe.commandHandle())
                .orElseThrow(() -> new LedgerConflictException(
                    "upload command conflicts with another immutable identity"
                ));
            requireSameCreate(existing, safe);
            return existing;
        }
    }

    @Override
    public Optional<UploadSnapshot> findByCommand(String commandHandle) {
        String safe = command(commandHandle);
        SessionRow row = findSessionByCommand(safe, false);
        return row == null
            ? Optional.empty()
            : Optional.of(snapshot(row, loadMembers(row.id(), false)));
    }

    @Override
    public Optional<UploadSnapshot> findBySession(String sessionHandle) {
        String safe = session(sessionHandle);
        SessionRow row = findSessionByHandle(safe, false);
        return row == null
            ? Optional.empty()
            : Optional.of(snapshot(row, loadMembers(row.id(), false)));
    }

    @Override
    public long countActive(Instant now) {
        Instant safe = Objects.requireNonNull(now, "now");
        Long count = jdbc.queryForObject(
            """
            SELECT COUNT(*)
            FROM visualization_bim_worker_upload_sessions
            WHERE state IN (
                'UPLOADING', 'VERIFYING', 'PUBLISHING', 'OUTCOME_UNKNOWN'
            ) AND expires_at > :now
            """,
            Map.of("now", safe),
            Long.class
        );
        return count == null ? 0L : count;
    }

    @Override
    public PartSnapshot reservePart(ReservePart command) {
        ReservePart safe = Objects.requireNonNull(command, "command");
        return required(transactions.execute(status ->
            reservePartInTransaction(safe)), "reserved part");
    }

    @Override
    public PartSnapshot commitPart(CommitPart command) {
        CommitPart safe = Objects.requireNonNull(command, "command");
        return required(transactions.execute(status ->
            commitPartInTransaction(safe)), "committed part");
    }

    @Override
    public UploadSnapshot markBatchVerified(
        String commandHandle,
        long expectedRowVersion
    ) {
        String safe = command(commandHandle);
        return required(transactions.execute(status -> {
            SessionRow session = requireSession(safe, true);
            requireCurrentAuthority(session);
            requireVersion(session.rowVersion(), expectedRowVersion, "session");
            if (session.state() == UploadState.VERIFYING) {
                return snapshot(session, loadMembers(session.id(), true));
            }
            requireState(session.state(), UploadState.UPLOADING, "session");
            List<MemberSnapshot> members = loadMembers(session.id(), true);
            if (members.size() != REQUIRED_SLOTS.size()
                || members.stream().anyMatch(member ->
                    member.state() != MemberState.COMPLETE)) {
                throw new LedgerConflictException(
                    "the exact 8+1 upload is not complete"
                );
            }
            int memberUpdates = jdbc.update(
                """
                UPDATE visualization_bim_worker_upload_members
                SET state = 'VERIFIED', row_version = row_version + 1
                WHERE session_id = :sessionId AND state = 'COMPLETE'
                """,
                Map.of("sessionId", session.id())
            );
            if (memberUpdates != REQUIRED_SLOTS.size()) {
                throw new LedgerConflictException(
                    "upload members changed during verification"
                );
            }
            transitionSession(
                session,
                UploadState.UPLOADING,
                UploadState.VERIFYING,
                null
            );
            return snapshot(
                requireSession(safe, true),
                loadMembers(session.id(), true)
            );
        }), "verified upload");
    }

    @Override
    public PublicationSnapshot preparePublication(PreparePublication command) {
        PreparePublication safe = Objects.requireNonNull(command, "command");
        return required(transactions.execute(status ->
            preparePublicationInTransaction(safe)), "publication");
    }

    @Override
    public PublicationSnapshot decidePublication(DecidePublication command) {
        DecidePublication safe = Objects.requireNonNull(command, "command");
        return required(transactions.execute(status ->
            decidePublicationInTransaction(safe)), "publication decision");
    }

    @Override
    public Optional<PublicationSnapshot> findPublication(
        String commandHandle
    ) {
        return Optional.ofNullable(findPublication(command(commandHandle), false));
    }

    private UploadSnapshot createOrLoadInTransaction(CreateUpload command) {
        SessionRow existing = findSessionByCommand(
            command.commandHandle(),
            true
        );
        if (existing != null) {
            UploadSnapshot snapshot = snapshot(
                existing,
                loadMembers(existing.id(), true)
            );
            requireSameCreate(snapshot, command);
            return snapshot;
        }
        BindingRow binding = lockBinding(command);
        if (binding == null || !binding.leaseExpiresAt().isAfter(Instant.now())) {
            throw new LedgerConflictException(
                "active attempt-node binding is unavailable"
            );
        }
        if (!command.expiresAt().isAfter(Instant.now())
            || command.expiresAt().isAfter(binding.leaseExpiresAt())) {
            throw new LedgerConflictException(
                "upload expiry exceeds the authoritative attempt lease"
            );
        }
        KeyHolder key = new GeneratedKeyHolder();
        int inserted = jdbc.update(
            """
            INSERT INTO visualization_bim_worker_upload_sessions (
                binding_id, job_id, attempt_id, project_id, node_id,
                session_handle, credential_hash, batch_handle,
                command_handle, inventory_digest, expected_member_count,
                state, expires_at
            ) VALUES (
                :bindingId, :jobId, :attemptId, :projectId, :nodeId,
                :sessionHandle, :credentialHash, :batchHandle,
                :commandHandle, :inventoryDigest, 9,
                'UPLOADING', :expiresAt
            )
            """,
            new MapSqlParameterSource()
                .addValue("bindingId", binding.bindingId())
                .addValue("jobId", command.jobId())
                .addValue("attemptId", command.attemptId())
                .addValue("projectId", command.projectId())
                .addValue("nodeId", binding.nodeId())
                .addValue("sessionHandle", command.sessionHandle())
                .addValue("credentialHash", command.credentialHash())
                .addValue("batchHandle", command.batchHandle())
                .addValue("commandHandle", command.commandHandle())
                .addValue("inventoryDigest", command.inventoryDigest())
                .addValue("expiresAt", command.expiresAt()),
            key,
            new String[] {"id"}
        );
        Number generated = key.getKey();
        if (inserted != 1 || generated == null) {
            throw new IllegalStateException("upload session was not inserted");
        }
        long sessionId = generated.longValue();
        MapSqlParameterSource[] members = command.members().stream()
            .sorted(Comparator.comparing(MemberDeclaration::slotCode))
            .map(member -> new MapSqlParameterSource()
                .addValue("sessionId", sessionId)
                .addValue("jobId", command.jobId())
                .addValue("attemptId", command.attemptId())
                .addValue("projectId", command.projectId())
                .addValue("commandHandle", command.commandHandle())
                .addValue("batchHandle", command.batchHandle())
                .addValue("slotCode", member.slotCode())
                .addValue("objectHandle", member.objectHandle())
                .addValue("sizeBytes", member.sizeBytes())
                .addValue("sha256", member.contentSha256())
                .addValue("mimeType", member.mimeType()))
            .toArray(MapSqlParameterSource[]::new);
        int[] counts = jdbc.batchUpdate(
            """
            INSERT INTO visualization_bim_worker_upload_members (
                session_id, job_id, attempt_id, project_id,
                command_handle, batch_handle, slot_code, object_handle,
                declared_size_bytes, declared_sha256, declared_mime_type
            ) VALUES (
                :sessionId, :jobId, :attemptId, :projectId,
                :commandHandle, :batchHandle, :slotCode, :objectHandle,
                :sizeBytes, :sha256, :mimeType
            )
            """,
            members
        );
        if (counts.length != REQUIRED_SLOTS.size()) {
            throw new IllegalStateException("upload member inventory was not inserted");
        }
        SessionRow created = requireSession(command.commandHandle(), true);
        return snapshot(created, loadMembers(created.id(), true));
    }

    private PartSnapshot reservePartInTransaction(ReservePart command) {
        SessionRow session = requireSession(command.commandHandle(), true);
        requireCurrentAuthority(session);
        requireVersion(
            session.rowVersion(),
            command.expectedSessionVersion(),
            "session"
        );
        requireState(session.state(), UploadState.UPLOADING, "session");
        requireLive(session);
        MemberSnapshot member = requireMember(
            session.id(),
            command.slotCode(),
            true
        );
        PartSnapshot existing = findPart(
            session.id(),
            command.slotCode(),
            command.partNumber(),
            true
        );
        if (existing != null) {
            requireSamePart(existing, command);
            return existing;
        }
        requireVersion(
            member.rowVersion(),
            command.expectedMemberVersion(),
            "member"
        );
        if (member.state() != MemberState.PENDING
            && member.state() != MemberState.UPLOADING) {
            throw new LedgerConflictException("upload member is not writable");
        }
        long end = Math.addExact(command.offset(), command.length());
        if (command.partNumber() != member.nextPartNumber()
            || command.offset() != member.nextOffset()
            || end > member.declaredSizeBytes()
            || command.finalPart() != (end == member.declaredSizeBytes())) {
            throw new LedgerConflictException(
                "part does not match the sequential member cursor"
            );
        }
        KeyHolder key = new GeneratedKeyHolder();
        int inserted = jdbc.update(
            """
            INSERT INTO visualization_bim_worker_upload_parts (
                session_id, slot_code, part_number, part_offset,
                part_length, content_sha256, receipt_handle,
                final_part, state
            ) VALUES (
                :sessionId, :slotCode, :partNumber, :partOffset,
                :partLength, :sha256, :receiptHandle,
                :finalPart, 'RESERVED'
            )
            """,
            new MapSqlParameterSource()
                .addValue("sessionId", session.id())
                .addValue("slotCode", command.slotCode())
                .addValue("partNumber", command.partNumber())
                .addValue("partOffset", command.offset())
                .addValue("partLength", command.length())
                .addValue("sha256", command.contentSha256())
                .addValue("receiptHandle", command.receiptHandle())
                .addValue("finalPart", command.finalPart()),
            key,
            new String[] {"id"}
        );
        Number generated = key.getKey();
        if (inserted != 1 || generated == null) {
            throw new IllegalStateException("upload part was not reserved");
        }
        return new PartSnapshot(
            generated.longValue(),
            session.id(),
            command.slotCode(),
            command.partNumber(),
            command.offset(),
            command.length(),
            command.contentSha256(),
            command.receiptHandle(),
            command.finalPart(),
            PartState.RESERVED,
            0L
        );
    }

    private PartSnapshot commitPartInTransaction(CommitPart command) {
        SessionRow session = requireSession(command.commandHandle(), true);
        requireCurrentAuthority(session);
        requireState(session.state(), UploadState.UPLOADING, "session");
        requireLive(session);
        MemberSnapshot member = requireMember(
            session.id(), command.slotCode(), true
        );
        PartSnapshot part = findPart(
            session.id(), command.slotCode(), command.partNumber(), true
        );
        if (part == null || !part.receiptHandle().equals(command.receiptHandle())) {
            throw new LedgerConflictException("reserved upload part is unavailable");
        }
        if (part.state() == PartState.COMMITTED) return part;
        requireVersion(part.rowVersion(), command.expectedPartVersion(), "part");
        requireVersion(member.rowVersion(), command.expectedMemberVersion(), "member");
        if (part.state() != PartState.RESERVED
            || member.nextPartNumber() != part.partNumber()
            || member.nextOffset() != part.offset()) {
            throw new LedgerConflictException("upload part cursor changed");
        }
        int committed = jdbc.update(
            """
            UPDATE visualization_bim_worker_upload_parts
            SET state = 'COMMITTED', committed_at = UTC_TIMESTAMP(6),
                row_version = row_version + 1
            WHERE id = :partId AND state = 'RESERVED'
              AND row_version = :rowVersion
            """,
            Map.of("partId", part.partId(), "rowVersion", part.rowVersion())
        );
        if (committed != 1) stale("part");
        long nextOffset = Math.addExact(part.offset(), part.length());
        String nextState = part.finalPart() ? "COMPLETE" : "UPLOADING";
        int advanced = jdbc.update(
            """
            UPDATE visualization_bim_worker_upload_members
            SET next_part_number = next_part_number + 1,
                next_offset = :nextOffset,
                state = :nextState,
                actual_size_bytes = CASE WHEN :finalPart THEN declared_size_bytes ELSE NULL END,
                actual_sha256 = CASE WHEN :finalPart THEN declared_sha256 ELSE NULL END,
                actual_mime_type = CASE WHEN :finalPart THEN declared_mime_type ELSE NULL END,
                completed_at = CASE WHEN :finalPart THEN UTC_TIMESTAMP(6) ELSE NULL END,
                row_version = row_version + 1
            WHERE session_id = :sessionId AND slot_code = :slotCode
              AND row_version = :rowVersion
              AND next_part_number = :partNumber
              AND next_offset = :partOffset
              AND state IN ('PENDING', 'UPLOADING')
            """,
            new MapSqlParameterSource()
                .addValue("nextOffset", nextOffset)
                .addValue("nextState", nextState)
                .addValue("finalPart", part.finalPart())
                .addValue("sessionId", session.id())
                .addValue("slotCode", command.slotCode())
                .addValue("rowVersion", member.rowVersion())
                .addValue("partNumber", part.partNumber())
                .addValue("partOffset", part.offset())
        );
        if (advanced != 1) stale("member");
        return findPart(
            session.id(), command.slotCode(), command.partNumber(), true
        );
    }

    private PublicationSnapshot preparePublicationInTransaction(
        PreparePublication command
    ) {
        SessionRow session = requireSession(command.commandHandle(), true);
        requireCurrentAuthority(session);
        requireBatch(session, command.batchHandle());
        PublicationSnapshot existing = findPublication(
            command.commandHandle(), true
        );
        if (existing != null) {
            requireSamePublication(existing, command);
            return existing;
        }
        requireVersion(
            session.rowVersion(),
            command.expectedSessionVersion(),
            "session"
        );
        requireState(session.state(), UploadState.VERIFYING, "session");
        jdbc.update(
            """
            INSERT INTO visualization_bim_worker_upload_publications (
                session_id, job_id, attempt_id, project_id,
                command_handle, batch_handle, semantic_candidate_digest,
                state
            ) VALUES (
                :sessionId, :jobId, :attemptId, :projectId,
                :commandHandle, :batchHandle, :semanticDigest,
                'PENDING'
            )
            """,
            Map.of(
                "sessionId", session.id(),
                "jobId", session.jobId(),
                "attemptId", session.attemptId(),
                "projectId", session.projectId(),
                "commandHandle", session.commandHandle(),
                "batchHandle", session.batchHandle(),
                "semanticDigest", command.semanticCandidateDigest()
            )
        );
        transitionSession(
            session,
            UploadState.VERIFYING,
            UploadState.PUBLISHING,
            null
        );
        return Objects.requireNonNull(
            findPublication(command.commandHandle(), true),
            "prepared publication"
        );
    }

    private PublicationSnapshot decidePublicationInTransaction(
        DecidePublication command
    ) {
        SessionRow session = requireSession(command.commandHandle(), true);
        requireCurrentAuthority(session);
        requireBatch(session, command.batchHandle());
        PublicationSnapshot current = findPublication(
            command.commandHandle(), true
        );
        if (current == null) {
            throw new LedgerConflictException("publication was not prepared");
        }
        requireSamePublication(current, command);
        if (current.state() == command.state()
            && Objects.equals(current.publicationHandle(), command.publicationHandle())
            && Objects.equals(current.artifactSetId(), command.artifactSetId())
            && Objects.equals(current.lastErrorCode(), command.errorCode())) {
            return current;
        }
        requireVersion(
            current.rowVersion(),
            command.expectedPublicationVersion(),
            "publication"
        );
        if (current.state() != PublicationState.PENDING
            && current.state() != PublicationState.OUTCOME_UNKNOWN) {
            throw new LedgerConflictException("publication is already terminal");
        }
        int updated = jdbc.update(
            """
            UPDATE visualization_bim_worker_upload_publications
            SET state = :state,
                publication_handle = :publicationHandle,
                artifact_set_id = :artifactSetId,
                reservation_handle = NULL,
                reservation_expires_at = NULL,
                reconcile_count = reconcile_count
                    + CASE WHEN :state = 'OUTCOME_UNKNOWN' THEN 1 ELSE 0 END,
                last_error_code = :errorCode,
                safe_reason_code = COALESCE(
                    :errorCode,
                    CASE WHEN :state = 'ACCEPTED'
                        THEN 'PUBLICATION_ACCEPTED'
                        ELSE 'PUBLICATION_OUTCOME_UNKNOWN'
                    END
                ),
                decided_at = UTC_TIMESTAMP(6),
                row_version = row_version + 1
            WHERE session_id = :sessionId
              AND command_handle = :commandHandle
              AND batch_handle = :batchHandle
              AND semantic_candidate_digest = :semanticDigest
              AND row_version = :rowVersion
              AND state IN ('PENDING', 'OUTCOME_UNKNOWN')
            """,
            new MapSqlParameterSource()
                .addValue("state", command.state().name())
                .addValue("publicationHandle", command.publicationHandle())
                .addValue("artifactSetId", command.artifactSetId())
                .addValue("errorCode", command.errorCode())
                .addValue("sessionId", session.id())
                .addValue("commandHandle", command.commandHandle())
                .addValue("batchHandle", command.batchHandle())
                .addValue("semanticDigest", command.semanticCandidateDigest())
                .addValue("rowVersion", current.rowVersion())
        );
        if (updated != 1) stale("publication");
        UploadState uploadState = switch (command.state()) {
            case ACCEPTED -> UploadState.ACCEPTED;
            case REJECTED -> UploadState.REJECTED;
            case OUTCOME_UNKNOWN -> UploadState.OUTCOME_UNKNOWN;
            case PENDING -> throw new IllegalStateException("unreachable");
        };
        transitionSession(
            session,
            session.state(),
            uploadState,
            command.errorCode()
        );
        return Objects.requireNonNull(
            findPublication(command.commandHandle(), true),
            "decided publication"
        );
    }

    private BindingRow lockBinding(CreateUpload command) {
        List<BindingRow> rows = jdbc.query(
            """
            SELECT binding.id AS binding_id, binding.node_id,
                   binding.lease_expires_at
            FROM visualization_bim_worker_attempt_bindings binding
            JOIN visualization_bim_worker_nodes node
              ON node.id = binding.node_id
            WHERE binding.job_id = :jobId
              AND binding.attempt_id = :attemptId
              AND binding.project_id = :projectId
              AND binding.attempt_handle = :attemptHandle
              AND binding.attempt_lease_epoch = :leaseEpoch
              AND binding.fencing_token_digest = :fencingTokenDigest
              AND node.node_handle = :nodeHandle
              AND binding.state = 'ACTIVE'
              AND node.status = 'ACTIVE'
              AND binding.lease_expires_at > UTC_TIMESTAMP(6)
            FOR UPDATE
            """,
            Map.of(
                "jobId", command.jobId(),
                "attemptId", command.attemptId(),
                "projectId", command.projectId(),
                "attemptHandle", command.attemptHandle(),
                "leaseEpoch", command.leaseEpoch(),
                "fencingTokenDigest", command.fencingTokenDigest(),
                "nodeHandle", command.nodeHandle()
            ),
            (row, index) -> new BindingRow(
                row.getLong("binding_id"),
                row.getLong("node_id"),
                instant(row.getTimestamp("lease_expires_at"))
            )
        );
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /**
     * Rechecks the live attempt/node/lease and exact current MinIO source
     * before every durable upload mutation. An upload session is never an
     * authorization cache.
     */
    private void requireCurrentAuthority(SessionRow session) {
        List<Long> rows = jdbc.query(
            CURRENT_AUTHORITY_SQL,
            new MapSqlParameterSource()
                .addValue("bindingId", session.bindingId())
                .addValue("jobId", session.jobId())
                .addValue("attemptId", session.attemptId())
                .addValue("projectId", session.projectId())
                .addValue("nodeHandle", session.nodeHandle())
                .addValue("attemptHandle", session.attemptHandle())
                .addValue("leaseEpoch", session.leaseEpoch())
                .addValue(
                    "fencingTokenDigest",
                    session.fencingTokenDigest()
                ),
            (row, index) -> row.getLong("attempt_id")
        );
        if (rows.size() != 1 || rows.getFirst() != session.attemptId()) {
            throw new LedgerConflictException(
                "current attempt authority is unavailable"
            );
        }
    }

    private static final String CURRENT_AUTHORITY_SQL = """
        SELECT attempt.id AS attempt_id
        FROM visualization_bim_worker_upload_sessions session
        JOIN visualization_bim_worker_attempt_bindings binding
          ON binding.id = session.binding_id
         AND binding.job_id = session.job_id
         AND binding.attempt_id = session.attempt_id
         AND binding.project_id = session.project_id
         AND binding.node_id = session.node_id
        JOIN visualization_bim_worker_nodes node
          ON node.id = binding.node_id
        JOIN visualization_bim_lw_attempts attempt
          ON attempt.id = binding.attempt_id
         AND attempt.job_id = binding.job_id
        JOIN visualization_bim_lw_jobs job
          ON job.id = attempt.job_id
         AND job.project_id = binding.project_id
        JOIN core_projects project
          ON project.id = job.project_id
        JOIN data_model_integrations model
          ON model.project_id = job.project_id
         AND model.id = job.model_id
         AND model.model_file_id = job.file_id
        JOIN data_file_resources file
          ON file.project_id = job.project_id
         AND file.id = job.file_id
        JOIN data_file_revisions revision
          ON revision.project_id = job.project_id
         AND revision.file_id = job.file_id
         AND revision.id = job.revision_id
        JOIN data_file_revision_objects source_binding
          ON source_binding.project_id = job.project_id
         AND source_binding.file_id = job.file_id
         AND source_binding.revision_id = job.revision_id
         AND source_binding.id = job.source_revision_object_id
         AND source_binding.object_version_id = job.source_object_version_id
        JOIN data_file_object_versions source_version
          ON source_version.file_id = job.file_id
         AND source_version.id = job.source_object_version_id
        JOIN data_storage_objects source_object
          ON source_object.id = source_version.storage_object_id
         AND source_object.id = job.source_storage_object_id
         AND source_object.exact_source_pin =
             job.source_physical_object_version_id
        WHERE session.binding_id = :bindingId
          AND session.job_id = :jobId
          AND session.attempt_id = :attemptId
          AND session.project_id = :projectId
          AND node.node_handle = :nodeHandle
          AND node.status = 'ACTIVE'
          AND node.revoked_at IS NULL
          AND binding.attempt_handle = :attemptHandle
          AND binding.state = 'ACTIVE'
          AND binding.revoked_at IS NULL
          AND binding.attempt_lease_epoch = :leaseEpoch
          AND binding.fencing_token_digest = :fencingTokenDigest
          AND binding.lease_expires_at > UTC_TIMESTAMP(6)
          AND attempt.status IN ('RUNNING', 'VALIDATING', 'PUBLISHING')
          AND attempt.lease_epoch = binding.attempt_lease_epoch
          AND attempt.lease_owner = binding.lease_owner
          AND attempt.lease_expires_at = binding.lease_expires_at
          AND SHA2(attempt.fencing_token, 256) =
              binding.fencing_token_digest
          AND attempt.lease_expires_at > UTC_TIMESTAMP(6)
          AND job.status = 'RUNNING'
          AND project.deleted = 0
          AND project.status = 'ACTIVE'
          AND project.asset_status = 'ACTIVE'
          AND model.deleted = 0
          AND model.delete_token = 0
          AND model.archived_at IS NULL
          AND model.published_revision_id = job.revision_id
          AND file.deleted = 0
          AND file.delete_token = 0
          AND file.logical_quarantine_record_id IS NULL
          AND file.source_state = 'SOURCE_ACTIVE'
          AND file.current_revision_id = job.revision_id
          AND revision.status = 'READY'
          AND source_binding.current_read = 1
          AND source_binding.retired_at IS NULL
          AND source_version.active = 1
          AND source_version.deleted = 0
          AND source_version.delete_token = 0
          AND source_version.storage_state = 'OBJECT_STORED'
          AND source_version.migration_status IN ('COMPLETED', 'NOT_REQUIRED')
          AND source_object.deleted = 0
          AND source_object.delete_token = 0
          AND source_object.provider = 'MINIO'
          AND source_object.storage_state = 'OBJECT_STORED'
          AND source_object.migration_status IN ('COMPLETED', 'NOT_REQUIRED')
          AND LOWER(TRIM(revision.checksum)) = job.source_checksum
          AND LOWER(TRIM(source_version.checksum)) = job.source_checksum
          AND LOWER(TRIM(source_object.checksum)) = job.source_checksum
          AND revision.size_bytes = job.source_size_bytes
          AND source_version.size_bytes = job.source_size_bytes
          AND source_object.size_bytes = job.source_size_bytes
        FOR UPDATE
        """;

    private SessionRow requireSession(String commandHandle, boolean lock) {
        SessionRow row = findSessionByCommand(commandHandle, lock);
        if (row == null) {
            throw new LedgerConflictException("upload session is unavailable");
        }
        return row;
    }

    private SessionRow findSessionByCommand(
        String commandHandle,
        boolean lock
    ) {
        return findSession(
            "session.command_handle = :identity",
            commandHandle,
            lock
        );
    }

    private SessionRow findSessionByHandle(
        String sessionHandle,
        boolean lock
    ) {
        return findSession(
            "session.session_handle = :identity",
            sessionHandle,
            lock
        );
    }

    private SessionRow findSession(
        String predicate,
        String identity,
        boolean lock
    ) {
        List<SessionRow> rows = jdbc.query(
            """
            SELECT session.id, session.job_id, session.attempt_id,
                   session.project_id, session.binding_id, node.node_handle,
                   binding.attempt_handle,
                   binding.attempt_lease_epoch,
                   binding.fencing_token_digest,
                   session.session_handle,
                   session.credential_hash, session.batch_handle,
                   session.command_handle, session.inventory_digest,
                   session.state, session.row_version, session.expires_at
            FROM visualization_bim_worker_upload_sessions session
            JOIN visualization_bim_worker_attempt_bindings binding
              ON binding.id = session.binding_id
            JOIN visualization_bim_worker_nodes node
              ON node.id = session.node_id
            WHERE """ + " " + predicate + (lock ? " FOR UPDATE" : ""),
            Map.of("identity", identity),
            (row, index) -> new SessionRow(
                row.getLong("id"),
                row.getLong("job_id"),
                row.getLong("attempt_id"),
                row.getLong("project_id"),
                row.getLong("binding_id"),
                row.getString("node_handle"),
                row.getString("attempt_handle"),
                row.getLong("attempt_lease_epoch"),
                row.getString("fencing_token_digest"),
                row.getString("session_handle"),
                row.getString("credential_hash"),
                row.getString("batch_handle"),
                row.getString("command_handle"),
                row.getString("inventory_digest"),
                UploadState.valueOf(row.getString("state")),
                row.getLong("row_version"),
                instant(row.getTimestamp("expires_at"))
            )
        );
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private List<MemberSnapshot> loadMembers(long sessionId, boolean lock) {
        return List.copyOf(jdbc.query(
            """
            SELECT slot_code, object_handle, declared_size_bytes,
                   declared_sha256, declared_mime_type,
                   next_part_number, next_offset, state, row_version
            FROM visualization_bim_worker_upload_members
            WHERE session_id = :sessionId
            ORDER BY slot_code
            """ + (lock ? " FOR UPDATE" : ""),
            Map.of("sessionId", sessionId),
            (row, index) -> new MemberSnapshot(
                row.getString("slot_code"),
                row.getString("object_handle"),
                row.getLong("declared_size_bytes"),
                row.getString("declared_sha256"),
                row.getString("declared_mime_type"),
                row.getLong("next_part_number"),
                row.getLong("next_offset"),
                MemberState.valueOf(row.getString("state")),
                row.getLong("row_version")
            )
        ));
    }

    private MemberSnapshot requireMember(
        long sessionId,
        String slotCode,
        boolean lock
    ) {
        List<MemberSnapshot> rows = jdbc.query(
            """
            SELECT slot_code, object_handle, declared_size_bytes,
                   declared_sha256, declared_mime_type,
                   next_part_number, next_offset, state, row_version
            FROM visualization_bim_worker_upload_members
            WHERE session_id = :sessionId AND slot_code = :slotCode
            """ + (lock ? " FOR UPDATE" : ""),
            Map.of("sessionId", sessionId, "slotCode", slotCode),
            (row, index) -> new MemberSnapshot(
                row.getString("slot_code"),
                row.getString("object_handle"),
                row.getLong("declared_size_bytes"),
                row.getString("declared_sha256"),
                row.getString("declared_mime_type"),
                row.getLong("next_part_number"),
                row.getLong("next_offset"),
                MemberState.valueOf(row.getString("state")),
                row.getLong("row_version")
            )
        );
        if (rows.isEmpty()) {
            throw new LedgerConflictException("upload member is unavailable");
        }
        return rows.getFirst();
    }

    private PartSnapshot findPart(
        long sessionId,
        String slotCode,
        int partNumber,
        boolean lock
    ) {
        List<PartSnapshot> rows = jdbc.query(
            """
            SELECT id, session_id, slot_code, part_number, part_offset,
                   part_length, content_sha256, receipt_handle,
                   final_part, state, row_version
            FROM visualization_bim_worker_upload_parts
            WHERE session_id = :sessionId AND slot_code = :slotCode
              AND part_number = :partNumber
            """ + (lock ? " FOR UPDATE" : ""),
            Map.of(
                "sessionId", sessionId,
                "slotCode", slotCode,
                "partNumber", partNumber
            ),
            (row, index) -> new PartSnapshot(
                row.getLong("id"),
                row.getLong("session_id"),
                row.getString("slot_code"),
                row.getInt("part_number"),
                row.getLong("part_offset"),
                row.getInt("part_length"),
                row.getString("content_sha256"),
                row.getString("receipt_handle"),
                row.getBoolean("final_part"),
                PartState.valueOf(row.getString("state")),
                row.getLong("row_version")
            )
        );
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private PublicationSnapshot findPublication(
        String commandHandle,
        boolean lock
    ) {
        List<PublicationSnapshot> rows = jdbc.query(
            """
            SELECT session_id, command_handle, batch_handle,
                   semantic_candidate_digest, state, publication_handle,
                   artifact_set_id, reconcile_count, last_error_code,
                   row_version
            FROM visualization_bim_worker_upload_publications
            WHERE command_handle = :commandHandle
            """ + (lock ? " FOR UPDATE" : ""),
            Map.of("commandHandle", commandHandle),
            (row, index) -> new PublicationSnapshot(
                row.getLong("session_id"),
                row.getString("command_handle"),
                row.getString("batch_handle"),
                row.getString("semantic_candidate_digest"),
                PublicationState.valueOf(row.getString("state")),
                row.getString("publication_handle"),
                nullableLong(row, "artifact_set_id"),
                row.getInt("reconcile_count"),
                row.getString("last_error_code"),
                row.getLong("row_version")
            )
        );
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private void transitionSession(
        SessionRow session,
        UploadState expected,
        UploadState next,
        String errorCode
    ) {
        boolean terminal = next == UploadState.ACCEPTED
            || next == UploadState.REJECTED
            || next == UploadState.ABORTED
            || next == UploadState.EXPIRED;
        int updated = jdbc.update(
            """
            UPDATE visualization_bim_worker_upload_sessions
            SET state = :nextState,
                last_error_code = :errorCode,
                completed_at = CASE WHEN :terminal
                    THEN UTC_TIMESTAMP(6) ELSE NULL END,
                row_version = row_version + 1
            WHERE id = :sessionId AND state = :expectedState
              AND row_version = :rowVersion
            """,
            new MapSqlParameterSource()
                .addValue("nextState", next.name())
                .addValue("errorCode", errorCode)
                .addValue("terminal", terminal)
                .addValue("sessionId", session.id())
                .addValue("expectedState", expected.name())
                .addValue("rowVersion", session.rowVersion())
        );
        if (updated != 1) stale("session");
    }

    private static UploadSnapshot snapshot(
        SessionRow row,
        List<MemberSnapshot> members
    ) {
        return new UploadSnapshot(
            row.id(), row.jobId(), row.attemptId(), row.projectId(),
            row.nodeHandle(), row.attemptHandle(), row.leaseEpoch(),
            row.fencingTokenDigest(), row.sessionHandle(),
            row.credentialHash(),
            row.batchHandle(), row.commandHandle(), row.inventoryDigest(),
            row.state(), row.rowVersion(), row.expiresAt(), members
        );
    }

    private static void requireSameCreate(
        UploadSnapshot existing,
        CreateUpload requested
    ) {
        List<MemberDeclaration> declarations = requested.members().stream()
            .sorted(Comparator.comparing(MemberDeclaration::slotCode))
            .toList();
        List<MemberSnapshot> members = existing.members().stream()
            .sorted(Comparator.comparing(MemberSnapshot::slotCode))
            .toList();
        boolean sameMembers = declarations.size() == members.size();
        for (int index = 0; sameMembers && index < declarations.size(); index++) {
            MemberDeclaration declared = declarations.get(index);
            MemberSnapshot actual = members.get(index);
            sameMembers = declared.slotCode().equals(actual.slotCode())
                && declared.objectHandle().equals(actual.objectHandle())
                && declared.sizeBytes() == actual.declaredSizeBytes()
                && declared.contentSha256().equals(actual.declaredSha256())
                && declared.mimeType().equals(actual.declaredMimeType());
        }
        if (existing.jobId() != requested.jobId()
            || existing.attemptId() != requested.attemptId()
            || existing.projectId() != requested.projectId()
            || !existing.nodeHandle().equals(requested.nodeHandle())
            || !existing.attemptHandle().equals(requested.attemptHandle())
            || existing.leaseEpoch() != requested.leaseEpoch()
            || !existing.fencingTokenDigest().equals(
                requested.fencingTokenDigest())
            || !existing.sessionHandle().equals(requested.sessionHandle())
            || !existing.credentialHash().equals(requested.credentialHash())
            || !existing.batchHandle().equals(requested.batchHandle())
            || !existing.inventoryDigest().equals(requested.inventoryDigest())
            || !sameMembers) {
            throw new LedgerConflictException(
                "upload command was replayed with different immutable content"
            );
        }
    }

    private static void requireSamePart(
        PartSnapshot existing,
        ReservePart requested
    ) {
        if (existing.offset() != requested.offset()
            || existing.length() != requested.length()
            || existing.finalPart() != requested.finalPart()
            || !existing.contentSha256().equals(requested.contentSha256())) {
            throw new LedgerConflictException(
                "part number was replayed with different immutable content"
            );
        }
    }

    private static void requireSamePublication(
        PublicationSnapshot existing,
        PreparePublication requested
    ) {
        if (!existing.batchHandle().equals(requested.batchHandle())
            || !existing.semanticCandidateDigest().equals(
                requested.semanticCandidateDigest())) {
            throw new LedgerConflictException(
                "publication command conflicts with its stored candidate"
            );
        }
    }

    private static void requireSamePublication(
        PublicationSnapshot existing,
        DecidePublication requested
    ) {
        if (!existing.batchHandle().equals(requested.batchHandle())
            || !existing.semanticCandidateDigest().equals(
                requested.semanticCandidateDigest())) {
            throw new LedgerConflictException(
                "publication decision conflicts with its stored candidate"
            );
        }
    }

    private static void requireBatch(SessionRow session, String batchHandle) {
        if (!session.batchHandle().equals(batchHandle)) {
            throw new LedgerConflictException("publication batch is mismatched");
        }
    }

    private static void requireState(
        UploadState actual,
        UploadState expected,
        String subject
    ) {
        if (actual != expected) {
            throw new LedgerConflictException(subject + " state changed");
        }
    }

    private static void requireVersion(
        long actual,
        long expected,
        String subject
    ) {
        if (actual != expected) stale(subject);
    }

    private static void requireLive(SessionRow session) {
        if (!session.expiresAt().isAfter(Instant.now())) {
            throw new LedgerConflictException("upload session is expired");
        }
    }

    private static void stale(String subject) {
        throw new LedgerConflictException(subject + " CAS version changed");
    }

    private static String command(String value) {
        if (value == null || !value.matches("bimcmd_[0-9a-f]{64}")) {
            throw new IllegalArgumentException("commandHandle is invalid");
        }
        return value;
    }

    private static String session(String value) {
        if (value == null || !value.matches("bimupload_[0-9a-f]{64}")) {
            throw new IllegalArgumentException("sessionHandle is invalid");
        }
        return value;
    }

    private static Instant instant(Timestamp value) {
        return Objects.requireNonNull(value, "timestamp").toInstant();
    }

    private static Long nullableLong(java.sql.ResultSet row, String column)
        throws java.sql.SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : value;
    }

    private static <T> T required(T value, String subject) {
        return Objects.requireNonNull(value, subject);
    }

    private record BindingRow(
        long bindingId,
        long nodeId,
        Instant leaseExpiresAt
    ) { }

    private record SessionRow(
        long id,
        long jobId,
        long attemptId,
        long projectId,
        long bindingId,
        String nodeHandle,
        String attemptHandle,
        long leaseEpoch,
        String fencingTokenDigest,
        String sessionHandle,
        String credentialHash,
        String batchHandle,
        String commandHandle,
        String inventoryDigest,
        UploadState state,
        long rowVersion,
        Instant expiresAt
    ) { }
}
