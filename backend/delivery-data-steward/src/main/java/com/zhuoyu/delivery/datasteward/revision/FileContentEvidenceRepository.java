package com.zhuoyu.delivery.datasteward.revision;

import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos.ContentSafety;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos.IntegrityState;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos.ScanState;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Repository
public class FileContentEvidenceRepository {
    private static final String CHAIN = """
        FROM data_file_resources f
        JOIN data_file_revisions r ON r.project_id=f.project_id AND r.file_id=f.id
          AND r.id=f.current_revision_id AND r.status='READY'
        JOIN data_file_revision_objects binding ON binding.project_id=r.project_id AND binding.file_id=r.file_id
          AND binding.revision_id=r.id AND binding.current_read=1 AND binding.retired_at IS NULL
        JOIN data_file_object_versions version ON version.id=binding.object_version_id AND version.file_id=f.id
          AND version.active=1 AND version.deleted=0 AND version.delete_token=0
          AND version.storage_state='OBJECT_STORED' AND version.migration_status='COMPLETED'
          AND version.size_bytes=r.size_bytes AND LOWER(version.checksum)=LOWER(r.checksum)
          AND version.last_verified_at IS NOT NULL
        JOIN data_storage_objects object ON object.id=version.storage_object_id AND object.deleted=0
          AND object.delete_token=0 AND object.storage_state='OBJECT_STORED'
          AND object.size_bytes=r.size_bytes AND LOWER(object.checksum)=LOWER(r.checksum)
          AND object.last_verified_at IS NOT NULL
        """;
    private static final String VALID = """
        f.deleted=0 AND f.delete_token=0 AND f.logical_quarantine_record_id IS NULL
        AND r.checksum REGEXP '^[0-9a-fA-F]{64}$'
        AND (SELECT COUNT(*) FROM data_file_revision_objects current_binding
             WHERE current_binding.project_id=f.project_id AND current_binding.file_id=f.id
               AND current_binding.revision_id=r.id AND current_binding.current_read=1 AND current_binding.retired_at IS NULL)=1
        AND (SELECT COUNT(*) FROM data_file_object_versions current_version
             WHERE current_version.file_id=f.id AND current_version.active=1 AND current_version.deleted=0)=1
        """;

    /** One join shared by list/detail projections; no per-file database calls or historical inference. */
    public static final String CURRENT_JOIN_SQL = "LEFT JOIN (SELECT f.project_id,f.id AS file_id,e.integrity_state,e.scan_state,e.scanned_at "
        + CHAIN + """
        JOIN data_file_content_evidence e ON e.project_id=f.project_id AND e.file_id=f.id AND e.revision_id=r.id
          AND e.revision_object_id=binding.id AND e.object_version_id=version.id AND e.storage_object_id=object.id
          AND e.checksum=LOWER(r.checksum) AND e.size_bytes=r.size_bytes
          AND EXISTS (SELECT 1 FROM data_file_source_bindings original_source WHERE original_source.id=e.source_binding_id
              AND original_source.project_id=e.project_id AND original_source.file_id=e.file_id)
        WHERE
        """ + VALID + ") content_evidence ON content_evidence.project_id=f.project_id AND content_evidence.file_id=f.id ";

    public static final String SUMMARY_COLUMNS = """
        content_evidence.integrity_state AS content_integrity_state,
        content_evidence.scan_state AS content_scan_state,
        content_evidence.scanned_at AS content_scanned_at
        """;

    private final NamedParameterJdbcTemplate jdbc;
    public FileContentEvidenceRepository(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** sourceRowVersion is the verified pre-publication snapshot; markSourceObjectified must have CAS-incremented it once. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordPublished(long project, long file, String checksum, long size, long sourceBindingId,
        long sourceRowVersion, String scanState, Instant observedAt, Instant scannedAt) {
        if (!TransactionSynchronizationManager.isActualTransactionActive() || TransactionSynchronizationManager.isCurrentTransactionReadOnly())
            throw conflict("FILE_CONTENT_EVIDENCE_TRANSACTION_REQUIRED");
        if (project<=0 || file<=0 || sourceBindingId<=0 || sourceRowVersion<0 || sourceRowVersion==Long.MAX_VALUE
            || checksum==null || !checksum.matches("[a-fA-F0-9]{64}") || size<0 || observedAt==null
            || !("SAFE".equals(scanState) && scannedAt!=null || "NOT_SCANNED".equals(scanState) && scannedAt==null))
            throw conflict("FILE_CONTENT_EVIDENCE_INVALID");
        var params = new MapSqlParameterSource("project",project).addValue("file",file)
            .addValue("checksum",checksum.toLowerCase(Locale.ROOT)).addValue("size",size)
            .addValue("source",sourceBindingId).addValue("sourceVersion",sourceRowVersion)
            .addValue("publishedSourceVersion",sourceRowVersion+1).addValue("scan",scanState)
            .addValue("observed",Timestamp.from(observedAt.truncatedTo(ChronoUnit.MICROS)))
            .addValue("scanned",scannedAt==null?null:Timestamp.from(scannedAt.truncatedTo(ChronoUnit.MICROS)));
        if (jdbc.queryForList("SELECT id FROM core_projects WHERE id=:project FOR UPDATE",params,Long.class).size()!=1)
            throw conflict("FILE_CONTENT_EVIDENCE_SOURCE_CHANGED");
        var rows=jdbc.queryForList("SELECT r.id AS revision_id,binding.id AS revision_object_id,version.id AS object_version_id,object.id AS storage_object_id "
            + CHAIN + """
            JOIN data_file_source_bindings source ON source.project_id=f.project_id AND source.file_id=f.id
              AND source.id=:source AND source.deleted=0 AND source.delete_token=0
              AND source.source_state='SOURCE_ACTIVE' AND source.authority_mode='NAS_SOURCE'
              AND source.content_state='IN_SYNC' AND source.row_version=:publishedSourceVersion
              AND source.size_bytes=:size AND source.objectified_size_bytes=:size
              AND LOWER(source.checksum)=:checksum AND LOWER(source.objectified_checksum)=:checksum
            WHERE
            """ + VALID + " AND f.project_id=:project AND f.id=:file AND LOWER(r.checksum)=:checksum AND r.size_bytes=:size FOR SHARE",params);
        if(rows.size()!=1) throw conflict("FILE_CONTENT_EVIDENCE_SOURCE_CHANGED");
        var identity=rows.getFirst();
        for(String field:List.of("revision_id","revision_object_id","object_version_id","storage_object_id")) params.addValue(field,identity.get(field));
        var existing=jdbc.queryForList("SELECT * FROM data_file_content_evidence WHERE revision_object_id=:revision_object_id FOR UPDATE",params);
        if(!existing.isEmpty()) {
            var prior=existing.getFirst();
            boolean same=number(prior,"project_id")==project && number(prior,"file_id")==file
                && number(prior,"size_bytes")==size && checksum.equalsIgnoreCase((String)prior.get("checksum"))
                && "VERIFIED".equals(prior.get("integrity_state"));
            for(String field:List.of("revision_id","revision_object_id","object_version_id","storage_object_id"))
                same &= number(prior,field)==number(identity,field);
            if(!same) throw conflict("FILE_CONTENT_EVIDENCE_CONFLICT");
            // A fresh proof of identical published bytes never rewrites/downgrades the original immutable evidence.
            return;
        }
        jdbc.update("""
            INSERT INTO data_file_content_evidence(project_id,file_id,revision_id,revision_object_id,object_version_id,
                storage_object_id,checksum,size_bytes,source_binding_id,source_row_version,integrity_state,scan_state,observed_at,scanned_at)
            VALUES (:project,:file,:revision_id,:revision_object_id,:object_version_id,:storage_object_id,
                :checksum,:size,:source,:sourceVersion,'VERIFIED',:scan,:observed,:scanned)
            """,params);
    }

    public Map<Long,ContentSafety> findCurrent(long project, Collection<Long> fileIds) {
        if(project<=0 || fileIds==null || fileIds.size()>1000 || fileIds.stream().anyMatch(id->id==null || id<=0))
            throw conflict("FILE_CONTENT_EVIDENCE_INVALID");
        var result=new LinkedHashMap<Long,ContentSafety>();
        fileIds.forEach(id->result.put(id,ContentSafety.unknown()));
        if(result.isEmpty()) return Map.of();
        jdbc.query("SELECT f.id,"+SUMMARY_COLUMNS+" FROM data_file_resources f "+CURRENT_JOIN_SQL
            +" WHERE f.project_id=:project AND f.id IN (:files)",Map.of("project",project,"files",result.keySet()),
            (rs,i)->{result.put(rs.getLong("id"),readSummary(rs));return rs.getLong("id");});
        return Map.copyOf(result);
    }

    /** Public sharing rechecks the exact frozen source, not a newer current version that might hide its NOT_SCANNED record. */
    public ContentSafety findPublished(long project,long file,long revision,long revisionObject,long objectVersion,String checksum,long size) {
        var rows=jdbc.query("""
            SELECT integrity_state AS content_integrity_state,scan_state AS content_scan_state,scanned_at AS content_scanned_at
            FROM data_file_content_evidence WHERE project_id=:project AND file_id=:file AND revision_id=:revision
              AND revision_object_id=:binding AND object_version_id=:version AND checksum=:checksum AND size_bytes=:size
            """,new MapSqlParameterSource("project",project).addValue("file",file).addValue("revision",revision)
                .addValue("binding",revisionObject).addValue("version",objectVersion)
                .addValue("checksum",checksum==null?null:checksum.toLowerCase(Locale.ROOT)).addValue("size",size),
            (rs,i)->readSummary(rs));
        return rows.size()==1?rows.getFirst():ContentSafety.unknown();
    }

    public static ContentSafety readSummary(ResultSet rs) throws SQLException {
        String integrity=rs.getString("content_integrity_state"), scan=rs.getString("content_scan_state");
        if(!"VERIFIED".equals(integrity) || scan==null) return ContentSafety.unknown();
        var at=rs.getTimestamp("content_scanned_at");
        try {return new ContentSafety(IntegrityState.VERIFIED,ScanState.valueOf(scan),at==null?null:at.toInstant().toString());}
        catch(IllegalArgumentException invalid) {return ContentSafety.unknown();}
    }

    private static long number(Map<String,Object> row,String field) {return ((Number)row.get(field)).longValue();}
    private static BusinessException conflict(String code) {return new BusinessException(code,"Published file content evidence is missing or changed",HttpStatus.CONFLICT);}
}
