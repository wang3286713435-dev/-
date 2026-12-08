package com.zhuoyu.delivery.datasteward.nas.initialization;

import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadScannerProperties;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.Kind;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.ResumableNasInventoryReader.Entry;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasPinnedAttachment;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier.VerifiedContent;
import com.zhuoyu.delivery.shared.contract.nas.CurrentNasFileReadPort;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Semaphore;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public final class NasCurrentFileReader implements CurrentNasFileReadPort {
    private final NamedParameterJdbcTemplate jdbc;
    private final NasProjectRootScanner roots;
    private final NasGenerationContentSafetyVerifier verifier;
    private final FieldUploadScannerProperties settings;
    private final FileWorkGate gate;
    // No wait queue on request threads. Cover both slow preparation and the lifetime of an open response.
    private final Semaphore requests = new Semaphore(2);
    private static final long MiB = 1024L * 1024;
    private static final long MAX_SPOOL = 100 * MiB;
    private static final long DISK_RESERVE = 256 * MiB;

    public NasCurrentFileReader(NamedParameterJdbcTemplate jdbc, NasProjectRootScanner roots,
            NasGenerationContentSafetyVerifier verifier, FieldUploadScannerProperties settings, FileWorkGate gate) {
        this.jdbc = jdbc;
        this.roots = roots;
        this.verifier = verifier;
        this.settings = settings;
        this.gate = gate;
    }

    @Override public Prepared prepare(long projectId, long fileId, Runnable requireFileReadAccess) {
        return prepare(projectId,fileId,requireFileReadAccess,false);
    }
    @Override public Prepared prepareDownload(long projectId,long fileId,Runnable requireFileReadAccess) {
        return prepare(projectId,fileId,requireFileReadAccess,true);
    }
    private Prepared prepare(long projectId,long fileId,Runnable requireFileReadAccess,boolean attachment) {
        requireNoTransaction();
        Objects.requireNonNull(requireFileReadAccess).run();
        if (!requests.tryAcquire()) throw unavailable("NAS_SOURCE_READ_BUSY", "其他文件正在读取，请稍后重试。");
        FileWorkGate.Permit permit = null;
        VerifiedContent content = null;
        NasPinnedAttachment pinned = null;
        boolean transferred = false;
        try {
            permit = gate.enter(FileWorkGate.Kind.SOURCE_IO);
            try (var ignored = gate.bind(permit)) {
                var before = current(projectId, fileId);
                if (!before.mappingDigest().equals(NasInitializationApplicationService.digest(before.rootPath()))) throw changed();
                var root = roots.admitWorkerRoot(Path.of(before.rootPath()), before.rootIdentity(), before.run());
                if (!root.root().resolve(before.entry().relativePath()).toString().equals(before.locator())) throw changed();
                if (attachment && verifier.supportsImmediateAttachment(before.entry().sizeBytes())) {
                    if (before.inSync() && before.checksum()==null) throw changed();
                    pinned=verifier.prepareImmediateAttachment(root,before.entry(),before.checksum());
                } else {
                    checkSpoolSpace(before.entry().sizeBytes(),root.authority());
                    content = verifier.prepareForIntake(projectId, fileId, root, before.entry());
                    content.requireTarget(projectId, fileId, before.binding(), before.bindingVersion(), before.entry().sizeBytes(),
                        before.entry().modifiedAt().toEpochMilli());
                }
                // The verifier just checked source identity after reading: recheck access and database evidence in autocommit.
                verifyRecord(projectId, fileId, before, requireFileReadAccess);
                var result = new Read(projectId, fileId, before, requireFileReadAccess, content, pinned, permit);
                transferred = true;
                return result;
            }
        } finally {
            if (!transferred) {
                try { if (content != null) content.close(); else if (pinned != null) pinned.close(); }
                catch (IOException ignored) { /* Preserve the original verification/authorization failure. */ }
                finally { try { if (permit != null) permit.close(); } finally { requests.release(); } }
            }
        }
    }

    private void verifyRecord(long project, long file, Record expected, Runnable access) {
        requireNoTransaction();
        if (!expected.equals(current(project, file))) throw changed();
        access.run();
    }

    private void checkSpoolSpace(long size, Path authority) {
        if (size > MAX_SPOOL) return; // The verified-content implementation streams these regardless of scanner settings.
        try {
            Path target = settings.getTemporaryDirectory().toAbsolutePath().normalize();
            Path directory=target;
            while (directory != null && !Files.exists(directory)) directory = directory.getParent();
            // Reserve space for both admitted requests even when their free-space checks overlap.
            if (directory==null) throw unavailable("NAS_SOURCE_TEMP_UNAVAILABLE","暂时不能准备文件，请稍后重试。");
            Path physical=directory.toRealPath().resolve(directory.relativize(target));
            var store=Files.getFileStore(directory);
            if (physical.startsWith(authority) || java.util.Set.of("smbfs","nfs","nfs4","cifs","afpfs")
                    .contains(store.type().toLowerCase(java.util.Locale.ROOT)))
                throw unavailable("NAS_SOURCE_TEMP_NOT_LOCAL","暂时不能准备文件，请稍后重试。");
            if (store.getUsableSpace() < DISK_RESERVE + 2 * MAX_SPOOL)
                throw unavailable("NAS_SOURCE_TEMP_SPACE_LOW", "临时空间不足，请稍后重试。");
        } catch (IOException ex) { throw unavailable("NAS_SOURCE_TEMP_UNAVAILABLE", "暂时不能准备文件，请稍后重试。"); }
    }

    private Record current(long project, long file) {
        var rows = jdbc.query("""
            SELECT f.original_name,nm.nas_path,nr.mapping_path_digest,nr.root_identity_digest,
                   run.run_handle,ni.scan_epoch,ne.relative_path,ne.source_identity,ne.size_bytes,
                   ne.modified_epoch_second,ne.modified_nano,nb.id AS binding_id,nb.row_version,nb.source_locator,
                   nb.content_state,f.checksum AS current_checksum
            """ + CurrentNasFileEligibility.SOURCES + " CROSS JOIN data_file_resources f WHERE f.id=:file AND f.project_id=:project AND "
            + CurrentNasFileEligibility.MATCH + " LIMIT 2", Map.of("file", file, "project", project), (r, n) ->
                new Record(r.getString("original_name"), r.getString("nas_path"), r.getString("mapping_path_digest"),
                    r.getString("root_identity_digest"), r.getString("run_handle"), r.getLong("scan_epoch"),
                    new Entry(r.getString("relative_path"), Kind.FILE, r.getLong("size_bytes"),
                        Instant.ofEpochSecond(r.getLong("modified_epoch_second"), r.getInt("modified_nano")),
                        r.getString("source_identity"), null), r.getLong("binding_id"), r.getLong("row_version"),
                    r.getString("source_locator"), "IN_SYNC".equals(r.getString("content_state")),
                    "IN_SYNC".equals(r.getString("content_state")) ? r.getString("current_checksum") : null));
        if (rows.size() != 1) throw changed();
        return rows.getFirst();
    }

    private record Record(String name, String rootPath, String mappingDigest, String rootIdentity, String run,
            long epoch, Entry entry, long binding, long bindingVersion, String locator, boolean inSync, String checksum) {
        @Override public String toString() { return "NasReadRecord[private]"; }
    }

    private final class Read implements Prepared {
        private final long project, file;
        private final Record record;
        private final Runnable access;
        private final VerifiedContent content;
        private final NasPinnedAttachment pinned;
        private final FileWorkGate.Permit permit;
        private boolean closed;
        Read(long project, long file, Record record, Runnable access, VerifiedContent content, NasPinnedAttachment pinned, FileWorkGate.Permit permit) {
            this.project=project; this.file=file; this.record=record; this.access=access; this.content=content; this.pinned=pinned; this.permit=permit;
        }
        @Override public String fileName() { return record.name(); }
        @Override public long sizeBytes() { return record.entry().sizeBytes(); }
        @Override public String sha256() { return pinned==null ? content.proof().checksum() : record.checksum(); }
        @Override public boolean archiveOnly() { return pinned!=null || content.archiveOnly(); }
        @Override public String contentType() { return pinned==null ? content.contentType() : "application/octet-stream"; }
        @Override public synchronized void requireCurrent() {
            if (closed) throw changed();
            requireNoTransaction();
            access.run();
            try (var ignored = gate.bind(permit)) {
                if (pinned==null) content.requireCurrentSource();
                else try { pinned.requireCurrent(); } catch(IOException failure) { throw changed(); }
                verifyRecord(project, file, record, access);
            }
        }
        @Override public synchronized InputStream openStream() throws IOException {
            if (closed) throw changed();
            requireNoTransaction();
            try (var ignored = gate.bind(permit)) {
                // The small replay is immutable and has no path. Catch replacement between prepare and transfer.
                // A large response reopens the original pinned source and verifies its digest while streaming.
                if (pinned!=null) return pinned.open(()->verifyRecord(project,file,record,access));
                if (sizeBytes() <= MAX_SPOOL) requireCurrent();
                else verifyRecord(project, file, record, access);
                return content.openUploadStream();
            }
        }
        @Override public synchronized void close() throws IOException {
            if (!closed) {
                closed = true;
                try { if (pinned!=null) pinned.close(); else content.close(); }
                finally { try { permit.close(); } finally { requests.release(); } }
            }
        }
    }

    private static void requireNoTransaction() {
        if (TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("NAS source I/O must be outside a database transaction");
    }
    private static BusinessException changed() {
        return new BusinessException("NAS_CURRENT_SOURCE_CHANGED", "文件来源或版本已变化，请刷新后重试。", HttpStatus.CONFLICT);
    }
    private static BusinessException unavailable(String code, String message) {
        return new BusinessException(code, message, HttpStatus.SERVICE_UNAVAILABLE);
    }
}
