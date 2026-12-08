package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceBinding;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Called after locked admission has rechecked the employee, project and exact source. */
final class MacLegacyIfcAdmissionStore {
    private final NamedParameterJdbcTemplate jdbc;

    MacLegacyIfcAdmissionStore(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    static Proof qualify(ExactSourceBinding source, StorageService.LegacyIfcPrefix prefix) {
        byte[] bytes = prefix.bytes();
        boolean mimeMatches = "text/plain".equals(source.mimeType())
            ? Set.of("text/plain", "application/octet-stream", "binary/octet-stream").contains(prefix.physicalMime())
            : "application/ifc".equals(source.mimeType()) && "application/ifc".equals(prefix.physicalMime());
        if (!mimeMatches || !"IFC".equals(source.sourceFormat())
            || bytes.length != Math.min(source.sizeBytes(), BimLwMacLegacyIfcHeader.LIMIT_BYTES)
            || !BimLwMacLegacyIfcHeader.matches(bytes)) {
            throw new BusinessException("BIM_LW_SOURCE_CONTENT_MISMATCH", "IFC 文件头校验失败", HttpStatus.UNPROCESSABLE_ENTITY);
        }
        return new Proof(source, prefix.physicalMime(), digest(bytes));
    }

    void normalize(long user, Proof proof) {
        if (user <= 0 || !TransactionSynchronizationManager.isActualTransactionActive()
            || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new IllegalStateException("Legacy IFC qualification requires its admission write transaction");
        }
        var source = proof.source;
        String pinDigest = digest(source.physicalObjectVersionId().getBytes(StandardCharsets.UTF_8));
        var args = new MapSqlParameterSource("project", source.projectId()).addValue("file", source.fileId())
            .addValue("revision", source.revisionId()).addValue("binding", source.sourceRevisionObjectId())
            .addValue("version", source.sourceObjectVersionId()).addValue("object", source.storageObjectId())
            .addValue("pin", source.physicalObjectVersionId()).addValue("pinDigest", pinDigest)
            .addValue("checksum", source.checksum()).addValue("size", source.sizeBytes())
            .addValue("physicalMime", proof.physicalMime).addValue("prefix", proof.prefixChecksum)
            .addValue("actor", user);
        var states = jdbc.query("""
            SELECT f.file_kind, f.mime_type AS file_mime, r.mime_type AS revision_mime,
                v.content_type AS version_mime, o.content_type AS object_mime
            FROM core_projects p
            JOIN data_file_resources f ON f.project_id=p.id
            JOIN data_file_revisions r ON r.project_id=p.id AND r.file_id=f.id AND r.id=f.current_revision_id
            JOIN data_file_revision_objects b ON b.project_id=p.id AND b.file_id=f.id AND b.revision_id=r.id
            JOIN data_file_object_versions v ON v.file_id=f.id AND v.id=b.object_version_id
            JOIN data_storage_objects o ON o.id=v.storage_object_id
            WHERE p.id=:project AND p.deleted=0
              AND p.status='ACTIVE' AND p.asset_status='ACTIVE'
              AND f.id=:file AND r.id=:revision AND b.id=:binding AND v.id=:version AND o.id=:object
              AND f.file_kind IN ('MODEL','DOCUMENT')
              AND LOWER(COALESCE(NULLIF(r.original_name,''),f.original_name)) LIKE '%.ifc'
              AND f.deleted=0 AND f.delete_token=0 AND f.process_status='PROCESSED'
              AND f.source_state='SOURCE_ACTIVE' AND f.logical_quarantine_record_id IS NULL
              AND r.status='READY' AND b.current_read=1 AND b.retired_at IS NULL
              AND v.active=1 AND v.deleted=0 AND v.delete_token=0 AND v.storage_state='OBJECT_STORED'
              AND v.migration_status IN ('COMPLETED','NOT_REQUIRED')
              AND o.provider='MINIO' AND o.deleted=0 AND o.delete_token=0 AND o.storage_state='OBJECT_STORED'
              AND o.migration_status IN ('COMPLETED','NOT_REQUIRED') AND BINARY o.exact_source_pin=BINARY :pin
              AND LOWER(TRIM(r.checksum))=:checksum AND LOWER(TRIM(v.checksum))=:checksum AND LOWER(TRIM(o.checksum))=:checksum
              AND r.size_bytes=:size AND v.size_bytes=:size AND o.size_bytes=:size
            FOR UPDATE OF f,r,b,v,o
            """, args, (row, n) -> new Mimes(row.getString("file_kind"), row.getString("file_mime"), row.getString("revision_mime"),
                row.getString("version_mime"), row.getString("object_mime")));
        requireOne(states.size());
        // The FK parent storage row is locked before counting version references.
        var versions = jdbc.queryForList("""
            SELECT id FROM data_file_object_versions WHERE storage_object_id=:object LIMIT 2 FOR UPDATE
            """, args, Long.class);
        if (versions.size() != 1 || versions.getFirst() != source.sourceObjectVersionId()) throw changed();
        if ("MODEL".equals(states.getFirst().kind()) && states.getFirst().all("application/ifc")) {
            requireOne(jdbc.queryForList("""
                SELECT revision_object_id FROM visualization_bim_lw_mac_legacy_ifc_evidence
                WHERE revision_object_id=:binding AND project_id=:project AND file_id=:file AND revision_id=:revision
                  AND object_version_id=:version AND storage_object_id=:object AND physical_pin_digest=:pinDigest
                  AND source_checksum=:checksum AND source_size=:size AND physical_mime=:physicalMime
                  AND prefix_checksum=:prefix
                """, args, Long.class).size());
            return;
        }
        var mime = states.getFirst();
        if ("application/ifc".equals(source.mimeType())) {
            if (!"DOCUMENT".equals(mime.kind()) || !mime.all("application/ifc")) throw changed();
            requireOne(jdbc.update("""
                UPDATE data_file_resources SET file_kind='MODEL', row_version=row_version+1
                WHERE project_id=:project AND id=:file AND current_revision_id=:revision AND file_kind='DOCUMENT'
                  AND mime_type='application/ifc'
                """, args));
        } else {
        if (!mime.all("text/plain")) throw changed();
        requireOne(jdbc.update("""
            UPDATE data_file_resources SET file_kind='MODEL', mime_type='application/ifc', row_version=row_version+1
            WHERE project_id=:project AND id=:file AND current_revision_id=:revision AND mime_type='text/plain'
              AND file_kind IN ('MODEL','DOCUMENT')
            """, args));
        requireOne(jdbc.update("""
            UPDATE data_file_revisions SET mime_type='application/ifc'
            WHERE project_id=:project AND file_id=:file AND id=:revision AND mime_type='text/plain'
            """, args));
        requireOne(jdbc.update("""
            UPDATE data_file_object_versions SET content_type='application/ifc'
            WHERE file_id=:file AND id=:version AND content_type='text/plain'
            """, args));
        requireOne(jdbc.update("""
            UPDATE data_storage_objects SET content_type='application/ifc'
            WHERE id=:object AND BINARY exact_source_pin=BINARY :pin AND content_type='text/plain'
            """, args));
        }
        requireOne(jdbc.update("""
            INSERT INTO visualization_bim_lw_mac_legacy_ifc_evidence (
                revision_object_id, project_id, file_id, revision_id, object_version_id, storage_object_id,
                physical_pin_digest, source_checksum, source_size, physical_mime, prefix_checksum, verified_by
            ) VALUES (:binding,:project,:file,:revision,:version,:object,:pinDigest,:checksum,:size,:physicalMime,:prefix,:actor)
            """, args));
    }

    private static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void requireOne(int count) {
        if (count != 1) throw changed();
    }

    private static BusinessException changed() {
        return new BusinessException("BIM_LW_SOURCE_CHANGED", "所选 IFC 版本的对象证据已变化", HttpStatus.CONFLICT);
    }

    static final class Proof {
        private final ExactSourceBinding source;
        private final String physicalMime;
        private final String prefixChecksum;

        private Proof(ExactSourceBinding source, String physicalMime, String prefixChecksum) {
            this.source = source;
            this.physicalMime = physicalMime;
            this.prefixChecksum = prefixChecksum;
        }
    }

    private record Mimes(String kind, String file, String revision, String version, String object) {
        boolean all(String mime) {
            return mime.equals(file) && mime.equals(revision) && mime.equals(version) && mime.equals(object);
        }
    }
}
