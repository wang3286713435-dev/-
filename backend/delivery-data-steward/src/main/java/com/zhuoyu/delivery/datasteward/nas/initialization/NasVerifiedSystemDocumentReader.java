package com.zhuoyu.delivery.datasteward.nas.initialization;

import com.zhuoyu.delivery.datasteward.nas.metadata.MetadataFailure;
import com.zhuoyu.delivery.datasteward.nas.metadata.ProjectMetadataBoundary;
import com.zhuoyu.delivery.datasteward.nas.metadata.ProjectMetadataDocument;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/** A read-time proof, never a filename exclusion. Failed/changed documents remain visible. */
@Component
public final class NasVerifiedSystemDocumentReader {
    private final NamedParameterJdbcTemplate jdbc;
    private final NasProjectRootScanner scanner;
    private final ProjectMetadataBoundary boundary;

    public NasVerifiedSystemDocumentReader(NamedParameterJdbcTemplate jdbc, NasProjectRootScanner scanner,
        ProjectMetadataBoundary boundary) {
        this.jdbc=jdbc;this.scanner=scanner;this.boundary=boundary;
    }

    public boolean isVerified(long projectId,long mappingId,Path file) {
        if (!ProjectMetadataDocument.FILE_NAME.equals(file.getFileName().toString())) return false;
        try {
            Snapshot before=snapshot(projectId,mappingId);
            if(before==null || !file.equals(Path.of(before.path()).resolve(ProjectMetadataDocument.FILE_NAME))
                || !before.pathDigest().equals(NasInitializationApplicationService.digest(before.path()))) return false;
            var root=scanner.admitWorkerRoot(Path.of(before.path()),before.rootIdentity(),before.operation());
            var current=boundary.store().read(root,projectId,before.operation());
            var doc=current.document();
            return before.sha().equals(current.sha256()) && before.fileIdentity().equals(current.fileIdentity())
                && before.size()==current.sizeBytes() && before.projectCode().equals(doc.projectCode())
                && before.version()==doc.version() && before.updated().equals(doc.updatedAt())
                && before.equals(snapshot(projectId,mappingId));
        } catch(MetadataFailure | RuntimeException unavailable) {
            // No hidden file on an uncertain proof, changed source, missing configuration or closed gate.
            return false;
        }
    }

    private Snapshot snapshot(long projectId,long mappingId) {
        var rows=jdbc.query("""
            SELECT m.nas_path,r.mapping_path_digest,r.root_identity_digest,r.row_version AS root_version,
                i.operation_id,i.document_sha256,i.file_identity,i.size_bytes,i.document_version,
                i.document_updated_at,i.row_version AS intent_version,p.code
            FROM data_nas_project_metadata_intents i
            JOIN data_nas_initialization_roots r ON r.project_id=i.project_id
              AND r.root_identity_digest=i.root_identity_digest
            JOIN data_asset_project_path_mappings m ON m.id=r.mapping_id AND m.project_id=r.project_id
            JOIN core_projects p ON p.id=r.project_id
            WHERE i.project_id=:project AND m.id=:mapping AND i.state='VERIFIED'
              AND i.file_identity IS NOT NULL AND i.size_bytes IS NOT NULL
              AND m.provider_code='NAS' AND m.enabled=TRUE AND m.deleted=0
              AND p.deleted=0 AND p.status='ACTIVE'
            """,Map.of("project",projectId,"mapping",mappingId),(rs,n)->new Snapshot(rs.getString("nas_path"),
                rs.getString("mapping_path_digest"),rs.getString("root_identity_digest"),rs.getLong("root_version"),
                rs.getString("operation_id"),rs.getString("document_sha256"),rs.getString("file_identity"),rs.getLong("size_bytes"),
                rs.getLong("document_version"),rs.getTimestamp("document_updated_at").toInstant(),rs.getLong("intent_version"),rs.getString("code")));
        return rows.size()==1?rows.getFirst():null;
    }
    private record Snapshot(String path,String pathDigest,String rootIdentity,long rootVersion,String operation,
        String sha,String fileIdentity,long size,long version,Instant updated,long intentVersion,String projectCode) {}
}
