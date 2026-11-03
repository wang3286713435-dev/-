package com.zhuoyu.delivery.datasteward.storage.cleanup;

import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier.VerifiedContent;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Owns a fresh server-side NAS read; it never accepts a locator or a caller's verified flag. */
@Component
final class NasCopyCleanupNasProofService {
    private static final String CHANGED = "NAS_COPY_SOURCE_CHANGED";
    private static final String UNAVAILABLE = "NAS_COPY_SOURCE_PROOF_UNAVAILABLE";
    private static final String INVALID = "NAS_COPY_SOURCE_SNAPSHOT_INVALID";
    private static final String IN_TRANSACTION = "NAS_COPY_NAS_IO_IN_TRANSACTION";
    private static final String TRANSACTION_REQUIRED = "NAS_COPY_SOURCE_PROOF_TRANSACTION_REQUIRED";
    private static final Set<String> SAFE_CODES = Set.of(CHANGED, UNAVAILABLE, INVALID,
        IN_TRANSACTION, TRANSACTION_REQUIRED);
    private final NamedParameterJdbcTemplate jdbc;
    private final NasGenerationContentSafetyVerifier verifier;
    private final TransactionTemplate existingTransaction;

    NasCopyCleanupNasProofService(NamedParameterJdbcTemplate jdbc, NasGenerationContentSafetyVerifier verifier) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.verifier = Objects.requireNonNull(verifier);
        var manager = new DataSourceTransactionManager(Objects.requireNonNull(jdbc.getJdbcTemplate().getDataSource()));
        manager.setValidateExistingTransaction(true);
        this.existingTransaction = new TransactionTemplate(manager);
        this.existingTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_MANDATORY);
        this.existingTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    VerifiedNasProof prove(long projectId, long fileId, long bindingId, long rowVersion,
        long size, long mtime, String checksum) {
        requireNoTransaction();
        NasCopyCleanupPolicy.require(projectId > 0 && fileId > 0 && bindingId > 0
            && rowVersion >= 0 && size >= 0 && checksum != null
            && checksum.matches("[0-9a-fA-F]{64}"), INVALID);
        var expected = new Expected(projectId, fileId, bindingId, rowVersion, size, mtime,
            checksum.toLowerCase(Locale.ROOT));
        VerifiedContent content = null;
        boolean transferred = false;
        try {
            Snapshot snapshot = snapshot(expected);
            content = verifier.prepareForIntake(projectId, fileId);
            NasCopyCleanupPolicy.require(content != null, UNAVAILABLE);
            content.requireTarget(projectId, fileId, bindingId, rowVersion, size, mtime);
            var proof = content.proof();
            NasCopyCleanupPolicy.require(proof != null && proof.sourceBindingId() == bindingId
                && proof.sourceRowVersion() == rowVersion && proof.sizeBytes() == size
                && proof.sourceMtimeMillis() == mtime && proof.observedAt() != null
                && expected.checksum().equalsIgnoreCase(proof.checksum()), CHANGED);
            requireSnapshot(expected, snapshot);
            var result = new VerifiedNasProof(this, expected, snapshot, content, proof.observedAt(),
                digest(snapshot.locator()));
            transferred = true;
            return result;
        } catch (Exception failure) {
            throw sanitized(failure);
        } finally {
            if (!transferred) closeAfterFailure(content);
        }
    }

    private Snapshot snapshot(Expected expected) {
        var rows = jdbc.queryForList("""
            SELECT source.id, source.row_version, source.size_bytes, source.source_mtime_millis,
                   source.mapping_id, source.source_locator, source.content_state,
                   mapping.nas_path, file.checksum AS current_file_checksum
            FROM data_file_source_bindings source
            JOIN data_file_resources file ON file.id=source.file_id AND file.project_id=source.project_id
                AND file.deleted=0 AND file.logical_quarantine_record_id IS NULL
            JOIN core_projects project ON project.id=file.project_id
                AND project.deleted=0 AND project.status='ACTIVE'
            JOIN data_asset_project_path_mappings mapping ON mapping.id=source.mapping_id
                AND mapping.project_id=source.project_id AND mapping.deleted=0
                AND mapping.enabled=1 AND mapping.provider_code='NAS'
            WHERE source.project_id=:projectId AND source.file_id=:fileId AND source.deleted=0
                AND source.source_state='SOURCE_ACTIVE' AND source.authority_mode='NAS_SOURCE'
                AND source.source_provider='NAS' AND source.stable_observation_count>=2
                AND source.content_state IN ('NEW_CONTENT_READY','CONTENT_CHANGE_READY','IN_SYNC')
            LIMIT 2
            """, new MapSqlParameterSource("projectId", expected.projectId())
                .addValue("fileId", expected.fileId()));
        NasCopyCleanupPolicy.require(rows.size() == 1, CHANGED);
        Map<String, Object> row = rows.getFirst();
        NasCopyCleanupPolicy.require(number(row, "id") == expected.bindingId()
            && number(row, "row_version") == expected.rowVersion()
            && number(row, "size_bytes") == expected.size()
            && number(row, "source_mtime_millis") == expected.mtime(), CHANGED);
        Object currentChecksum = row.get("current_file_checksum");
        NasCopyCleanupPolicy.require(currentChecksum == null || currentChecksum instanceof String, CHANGED);
        return new Snapshot(number(row, "mapping_id"), text(row, "source_locator"),
            text(row, "nas_path"), text(row, "content_state"), (String) currentChecksum);
    }

    private void requireSnapshot(Expected expected, Snapshot snapshot) {
        NasCopyCleanupPolicy.require(snapshot.equals(snapshot(expected)), CHANGED);
    }

    private void lockSnapshotRows(Expected expected, Snapshot snapshot) {
        var parameters = new MapSqlParameterSource("projectId", expected.projectId())
            .addValue("fileId", expected.fileId()).addValue("mappingId", snapshot.mappingId());
        // Short SQL-only intent transaction: project -> file -> every source -> frozen mapping.
        // The file's exclusive lock also blocks new source rows through the real file FK.
        NasCopyCleanupPolicy.require(jdbc.queryForList(
            "SELECT id FROM core_projects WHERE id=:projectId FOR UPDATE", parameters, Long.class).size() == 1,
            CHANGED);
        NasCopyCleanupPolicy.require(jdbc.queryForList(
            "SELECT id FROM data_file_resources WHERE id=:fileId AND project_id=:projectId FOR UPDATE",
            parameters, Long.class).size() == 1, CHANGED);
        // Include retired and nonstandard-token rows so they cannot become active after the check.
        NasCopyCleanupPolicy.require(!jdbc.queryForList(
            "SELECT id FROM data_file_source_bindings WHERE file_id=:fileId ORDER BY id FOR UPDATE",
            parameters, Long.class).isEmpty(), CHANGED);
        NasCopyCleanupPolicy.require(jdbc.queryForList(
            "SELECT id FROM data_asset_project_path_mappings WHERE id=:mappingId FOR UPDATE",
            parameters, Long.class).size() == 1, CHANGED);
    }

    private static long number(Map<String, Object> row, String key) {
        Object value = row.get(key);
        NasCopyCleanupPolicy.require(value instanceof Number, CHANGED);
        return new BigDecimal(value.toString()).longValueExact();
    }

    private static String text(Map<String, Object> row, String key) {
        Object value = row.get(key);
        NasCopyCleanupPolicy.require(value instanceof String text && !text.isBlank(), CHANGED);
        return (String) value;
    }

    private static String digest(String locator) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
            .digest(locator.getBytes(StandardCharsets.UTF_8)));
    }

    private static void requireNoTransaction() {
        NasCopyCleanupPolicy.require(!TransactionSynchronizationManager.isActualTransactionActive(), IN_TRANSACTION);
    }

    private static BusinessException sanitized(Exception failure) {
        String code = failure instanceof BusinessException business && SAFE_CODES.contains(business.getCode())
            ? business.getCode() : UNAVAILABLE;
        return NasCopyCleanupPolicy.rejected(code);
    }

    private static void closeAfterFailure(VerifiedContent content) {
        if (content != null) {
            try { content.close(); }
            catch (Exception ignored) { /* The caller receives a stable error without source or transport details. */ }
        }
    }

    private record Expected(long projectId, long fileId, long bindingId, long rowVersion,
        long size, long mtime, String checksum) { }
    private record Snapshot(long mappingId, String locator, String mappingPath,
        String contentState, String currentChecksum) { }

    /** The private constructor prevents application callers from fabricating a successful source proof. */
    static final class VerifiedNasProof implements AutoCloseable {
        private final NasCopyCleanupNasProofService owner;
        private final Expected expected;
        private final Snapshot snapshot;
        private final VerifiedContent content;
        private final Instant observedAt;
        private final String locatorDigest;
        private boolean invalid;
        private boolean closed;

        private VerifiedNasProof(NasCopyCleanupNasProofService owner, Expected expected, Snapshot snapshot,
            VerifiedContent content, Instant observedAt, String locatorDigest) {
            this.owner = owner;
            this.expected = expected;
            this.snapshot = snapshot;
            this.content = content;
            this.observedAt = observedAt;
            this.locatorDigest = locatorDigest;
        }

        long sourceBindingId() { return expected.bindingId(); }
        long sourceRowVersion() { return expected.rowVersion(); }
        long sizeBytes() { return expected.size(); }
        long sourceMtimeMillis() { return expected.mtime(); }
        String checksum() { return expected.checksum(); }
        Instant observedAt() { return observedAt; }
        String sourceLocatorDigest() { return locatorDigest; }

        /** Rehashes the actual source; must run outside any SQL transaction. */
        synchronized void requireCurrentSource() {
            try {
                requireOpen();
                requireNoTransaction();
                owner.requireSnapshot(expected, snapshot);
                content.requireTarget(expected.projectId(), expected.fileId(), expected.bindingId(),
                    expected.rowVersion(), expected.size(), expected.mtime());
                content.requireCurrentSource();
                owner.requireSnapshot(expected, snapshot);
            } catch (Exception failure) {
                failClosed();
                throw sanitized(failure);
            }
        }

        /** SQL-only locking check in the intent transaction; acquire before object/reference fences. */
        synchronized void requireDatabaseSnapshotCurrent() {
            try {
                requireOpen();
                NasCopyCleanupPolicy.require(TransactionSynchronizationManager.isActualTransactionActive()
                    && Objects.equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel(),
                        TransactionDefinition.ISOLATION_READ_COMMITTED), TRANSACTION_REQUIRED);
                // A transaction on another DataSource leaves this repository in autocommit;
                // FOR UPDATE would then release its locks before the intent is committed.
                Object resource = TransactionSynchronizationManager.getResource(owner.jdbc.getJdbcTemplate().getDataSource());
                NasCopyCleanupPolicy.require(resource instanceof ConnectionHolder holder
                    && !holder.getConnection().getAutoCommit()
                    && holder.getConnection().getTransactionIsolation() == java.sql.Connection.TRANSACTION_READ_COMMITTED,
                    TRANSACTION_REQUIRED);
                // MANDATORY also rejects a synchronization-only holder created under another manager.
                // This participates in the caller's existing transaction and never starts or commits a new one.
                try {
                    owner.existingTransaction.executeWithoutResult(status -> { });
                } catch (IllegalTransactionStateException wrongTransaction) {
                    throw NasCopyCleanupPolicy.rejected(TRANSACTION_REQUIRED);
                }
                owner.lockSnapshotRows(expected, snapshot);
                owner.requireSnapshot(expected, snapshot);
            } catch (Exception failure) {
                failClosed();
                throw sanitized(failure);
            }
        }

        private void requireOpen() { NasCopyCleanupPolicy.require(!invalid && !closed, CHANGED); }

        private void failClosed() {
            // SQL checks may fail inside the caller's transaction. Revoke evidence immediately,
            // but leave descriptor release to the owning orchestration's post-transaction finally.
            invalid = true;
        }

        @Override
        public synchronized void close() {
            if (!closed) {
                invalid = true;
                requireNoTransaction();
                try { content.close(); closed = true; }
                catch (Exception failure) { throw sanitized(failure); }
            }
        }
    }
}
