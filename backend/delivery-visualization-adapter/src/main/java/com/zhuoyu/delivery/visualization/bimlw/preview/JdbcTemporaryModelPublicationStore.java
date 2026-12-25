package com.zhuoyu.delivery.visualization.bimlw.preview;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcTemporaryModelPublicationStore implements TemporaryModelPublicationStore {

    private static final String COLUMNS = """
        id, publication_handle, project_id, file_id, revision_id,
        source_object_version_id, model_id, model_name, version_label,
        bim_lw_job_id, artifact_set_id, artifact_set_digest, share_handle,
        expiry_days, generate_qr, stage, stage_message, failure_code,
        cos_object_prefix, cos_manifest_json, cos_uploaded_at, cos_cleanup_after,
        cos_cleaned_at, expected_viewer_build_id, verified_viewer_build_id,
        viewer_verified_at, viewer_url, expires_at, created_by, row_version,
        created_at, updated_at
        """;

    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public JdbcTemporaryModelPublicationStore(NamedParameterJdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @Override
    public PublicationRecord insert(NewPublication publication) {
        GeneratedKeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update("""
            INSERT INTO visualization_temp_model_publications (
                publication_handle, project_id, file_id, revision_id,
                source_object_version_id, model_id, model_name, version_label,
                bim_lw_job_id, artifact_set_id, artifact_set_digest,
                expiry_days, generate_qr, stage, stage_message,
                expected_viewer_build_id, created_by
            ) VALUES (
                :publicationHandle, :projectId, :fileId, :revisionId,
                :sourceObjectVersionId, :modelId, :modelName, :versionLabel,
                :bimLwJobId, :artifactSetId, :artifactSetDigest,
                :expiryDays, :generateQr, :stage, :stageMessage,
                :expectedViewerBuildId, :createdBy
            )
            """, new MapSqlParameterSource()
            .addValue("publicationHandle", publication.publicationHandle())
            .addValue("projectId", publication.projectId())
            .addValue("fileId", publication.fileId())
            .addValue("revisionId", publication.revisionId())
            .addValue("sourceObjectVersionId", publication.sourceObjectVersionId())
            .addValue("modelId", publication.modelId())
            .addValue("modelName", publication.modelName())
            .addValue("versionLabel", publication.versionLabel())
            .addValue("bimLwJobId", publication.bimLwJobId())
            .addValue("artifactSetId", publication.artifactSetId())
            .addValue("artifactSetDigest", publication.artifactSetDigest())
            .addValue("expiryDays", publication.expiryDays())
            .addValue("generateQr", publication.generateQr() ? 1 : 0)
            .addValue("stage", publication.stage().name())
            .addValue("stageMessage", nonNullMessage(publication.stageMessage()))
            .addValue("expectedViewerBuildId", publication.expectedViewerBuildId())
            .addValue("createdBy", publication.createdBy()), keyHolder, new String[] {"id"});
        Number key = keyHolder.getKey();
        if (key != null) {
            return findById(key.longValue()).orElseThrow();
        }
        return findByHandle(publication.projectId(), publication.publicationHandle()).orElseThrow();
    }

    @Override
    public Optional<PublicationRecord> findByHandle(long projectId, String publicationHandle) {
        return jdbc.query("SELECT " + COLUMNS + """
            FROM visualization_temp_model_publications
            WHERE project_id = :projectId AND publication_handle = :handle
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("handle", publicationHandle),
            JdbcTemporaryModelPublicationStore::mapRow).stream().findFirst();
    }

    @Override
    public Optional<PublicationRecord> findLatestForSource(long projectId, long fileId, long revisionId) {
        return jdbc.query("SELECT " + COLUMNS + """
            FROM visualization_temp_model_publications
            WHERE project_id = :projectId AND file_id = :fileId AND revision_id = :revisionId
            ORDER BY id DESC
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId)
            .addValue("revisionId", revisionId),
            JdbcTemporaryModelPublicationStore::mapRow).stream().findFirst();
    }

    @Override
    public List<PublicationRecord> listByProject(long projectId, int limit) {
        int safeLimit = Math.max(1, Math.min(200, limit));
        return jdbc.query("SELECT " + COLUMNS + """
            FROM visualization_temp_model_publications
            WHERE project_id = :projectId
            ORDER BY id DESC
            LIMIT :limit
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("limit", safeLimit),
            JdbcTemporaryModelPublicationStore::mapRow);
    }

    @Override
    public List<PublicationRecord> listAdvanceable(int limit) {
        int safeLimit = Math.max(1, Math.min(100, limit));
        return jdbc.query("SELECT " + COLUMNS + """
            FROM visualization_temp_model_publications
            WHERE stage IN ('QUEUED', 'CONVERTING', 'UPLOADING_COS', 'VERIFYING_VIEWER')
            ORDER BY updated_at ASC, id ASC
            LIMIT :limit
            """, new MapSqlParameterSource("limit", safeLimit),
            JdbcTemporaryModelPublicationStore::mapRow);
    }

    @Override
    public List<PublicationRecord> listPublishedPastExpiry(Instant now, int limit) {
        int safeLimit = Math.max(1, Math.min(100, limit));
        return jdbc.query("SELECT " + COLUMNS + """
            FROM visualization_temp_model_publications
            WHERE stage = 'PUBLISHED' AND expires_at IS NOT NULL AND expires_at <= :now
            ORDER BY expires_at ASC, id ASC
            LIMIT :limit
            """, new MapSqlParameterSource()
            .addValue("now", Timestamp.from(now))
            .addValue("limit", safeLimit),
            JdbcTemporaryModelPublicationStore::mapRow);
    }

    @Override
    public List<PublicationRecord> listExpiredReadyForCosCleanup(Instant now, int limit) {
        int safeLimit = Math.max(1, Math.min(100, limit));
        return jdbc.query("SELECT " + COLUMNS + """
            FROM visualization_temp_model_publications
            WHERE stage = 'EXPIRED'
              AND cos_cleaned_at IS NULL
              AND cos_cleanup_after IS NOT NULL
              AND cos_cleanup_after <= :now
              AND cos_manifest_json IS NOT NULL
            ORDER BY cos_cleanup_after ASC, id ASC
            LIMIT :limit
            """, new MapSqlParameterSource()
            .addValue("now", Timestamp.from(now))
            .addValue("limit", safeLimit),
            JdbcTemporaryModelPublicationStore::mapRow);
    }

    @Override
    public boolean updateConversionStage(
        long id,
        long expectedRowVersion,
        PublicationStage stage,
        String stageMessage,
        Long modelId,
        Long bimLwJobId,
        Long artifactSetId,
        String artifactSetDigest
    ) {
        int updated = jdbc.update("""
            UPDATE visualization_temp_model_publications
            SET stage = :stage,
                stage_message = :stageMessage,
                failure_code = NULL,
                model_id = COALESCE(:modelId, model_id),
                bim_lw_job_id = COALESCE(:bimLwJobId, bim_lw_job_id),
                artifact_set_id = COALESCE(:artifactSetId, artifact_set_id),
                artifact_set_digest = COALESCE(:artifactSetDigest, artifact_set_digest),
                row_version = row_version + 1,
                updated_at = CURRENT_TIMESTAMP
            WHERE id = :id AND row_version = :rowVersion
            """, new MapSqlParameterSource()
            .addValue("id", id)
            .addValue("rowVersion", expectedRowVersion)
            .addValue("stage", stage.name())
            .addValue("stageMessage", nonNullMessage(stageMessage))
            .addValue("modelId", modelId)
            .addValue("bimLwJobId", bimLwJobId)
            .addValue("artifactSetId", artifactSetId)
            .addValue("artifactSetDigest", artifactSetDigest));
        return updated == 1;
    }

    @Override
    public boolean markCosUploaded(
        long id,
        long expectedRowVersion,
        String cosObjectPrefix,
        String cosManifestJson,
        Instant cosUploadedAt,
        String stageMessage
    ) {
        int updated = jdbc.update("""
            UPDATE visualization_temp_model_publications
            SET stage = 'VERIFYING_VIEWER',
                stage_message = :stageMessage,
                failure_code = NULL,
                cos_object_prefix = :cosObjectPrefix,
                cos_manifest_json = :cosManifestJson,
                cos_uploaded_at = :cosUploadedAt,
                cos_cleaned_at = NULL,
                row_version = row_version + 1,
                updated_at = CURRENT_TIMESTAMP
            WHERE id = :id AND row_version = :rowVersion
            """, new MapSqlParameterSource()
            .addValue("id", id)
            .addValue("rowVersion", expectedRowVersion)
            .addValue("stageMessage", nonNullMessage(stageMessage))
            .addValue("cosObjectPrefix", cosObjectPrefix)
            .addValue("cosManifestJson", cosManifestJson)
            .addValue("cosUploadedAt", Timestamp.from(cosUploadedAt)));
        return updated == 1;
    }

    @Override
    public boolean markPublished(
        long id,
        long expectedRowVersion,
        String shareHandle,
        String expectedViewerBuildId,
        String verifiedViewerBuildId,
        Instant viewerVerifiedAt,
        String viewerUrl,
        Instant expiresAt,
        Instant cosCleanupAfter,
        boolean generateQr,
        int expiryDays,
        String stageMessage
    ) {
        int updated = jdbc.update("""
            UPDATE visualization_temp_model_publications
            SET stage = 'PUBLISHED',
                stage_message = :stageMessage,
                failure_code = NULL,
                share_handle = :shareHandle,
                expected_viewer_build_id = :expectedViewerBuildId,
                verified_viewer_build_id = :verifiedViewerBuildId,
                viewer_verified_at = :viewerVerifiedAt,
                viewer_url = :viewerUrl,
                expires_at = :expiresAt,
                cos_cleanup_after = :cosCleanupAfter,
                generate_qr = :generateQr,
                expiry_days = :expiryDays,
                row_version = row_version + 1,
                updated_at = CURRENT_TIMESTAMP
            WHERE id = :id AND row_version = :rowVersion
            """, new MapSqlParameterSource()
            .addValue("id", id)
            .addValue("rowVersion", expectedRowVersion)
            .addValue("stageMessage", nonNullMessage(stageMessage))
            .addValue("shareHandle", shareHandle)
            .addValue("expectedViewerBuildId", expectedViewerBuildId)
            .addValue("verifiedViewerBuildId", verifiedViewerBuildId)
            .addValue("viewerVerifiedAt", Timestamp.from(viewerVerifiedAt))
            .addValue("viewerUrl", viewerUrl)
            .addValue("expiresAt", Timestamp.from(expiresAt))
            .addValue("cosCleanupAfter", cosCleanupAfter == null ? null : Timestamp.from(cosCleanupAfter))
            .addValue("generateQr", generateQr ? 1 : 0)
            .addValue("expiryDays", expiryDays));
        return updated == 1;
    }

    @Override
    public boolean markFailed(long id, long expectedRowVersion, String failureCode, String stageMessage) {
        int updated = jdbc.update("""
            UPDATE visualization_temp_model_publications
            SET stage = 'FAILED',
                failure_code = :failureCode,
                stage_message = :stageMessage,
                row_version = row_version + 1,
                updated_at = CURRENT_TIMESTAMP
            WHERE id = :id AND row_version = :rowVersion
            """, new MapSqlParameterSource()
            .addValue("id", id)
            .addValue("rowVersion", expectedRowVersion)
            .addValue("failureCode", failureCode)
            .addValue("stageMessage", nonNullMessage(stageMessage)));
        return updated == 1;
    }

    @Override
    public boolean markExpired(long id, long expectedRowVersion, String stageMessage) {
        int updated = jdbc.update("""
            UPDATE visualization_temp_model_publications
            SET stage = 'EXPIRED',
                stage_message = :stageMessage,
                row_version = row_version + 1,
                updated_at = CURRENT_TIMESTAMP
            WHERE id = :id AND row_version = :rowVersion AND stage = 'PUBLISHED'
            """, new MapSqlParameterSource()
            .addValue("id", id)
            .addValue("rowVersion", expectedRowVersion)
            .addValue("stageMessage", nonNullMessage(stageMessage)));
        return updated == 1;
    }

    @Override
    public boolean markCosCleaned(long id, long expectedRowVersion, Instant cleanedAt) {
        int updated = jdbc.update("""
            UPDATE visualization_temp_model_publications
            SET cos_cleaned_at = :cleanedAt,
                row_version = row_version + 1,
                updated_at = CURRENT_TIMESTAMP
            WHERE id = :id AND row_version = :rowVersion AND cos_cleaned_at IS NULL
            """, new MapSqlParameterSource()
            .addValue("id", id)
            .addValue("rowVersion", expectedRowVersion)
            .addValue("cleanedAt", Timestamp.from(cleanedAt)));
        return updated == 1;
    }

    @Override
    public boolean restartForRenewOrRepublish(
        long id,
        long expectedRowVersion,
        PublicationStage nextStage,
        String stageMessage,
        int expiryDays,
        boolean generateQr,
        Long bimLwJobId,
        Long artifactSetId,
        String artifactSetDigest,
        boolean clearCosState
    ) {
        int updated = jdbc.update("""
            UPDATE visualization_temp_model_publications
            SET stage = :stage,
                stage_message = :stageMessage,
                failure_code = NULL,
                expiry_days = :expiryDays,
                generate_qr = :generateQr,
                bim_lw_job_id = COALESCE(:bimLwJobId, bim_lw_job_id),
                artifact_set_id = COALESCE(:artifactSetId, artifact_set_id),
                artifact_set_digest = COALESCE(:artifactSetDigest, artifact_set_digest),
                cos_object_prefix = CASE WHEN :clearCos = 1 THEN NULL ELSE cos_object_prefix END,
                cos_manifest_json = CASE WHEN :clearCos = 1 THEN NULL ELSE cos_manifest_json END,
                cos_uploaded_at = CASE WHEN :clearCos = 1 THEN NULL ELSE cos_uploaded_at END,
                cos_cleanup_after = CASE WHEN :clearCos = 1 THEN NULL ELSE cos_cleanup_after END,
                cos_cleaned_at = CASE WHEN :clearCos = 1 THEN NULL ELSE cos_cleaned_at END,
                row_version = row_version + 1,
                updated_at = CURRENT_TIMESTAMP
            WHERE id = :id AND row_version = :rowVersion
            """, new MapSqlParameterSource()
            .addValue("id", id)
            .addValue("rowVersion", expectedRowVersion)
            .addValue("stage", nextStage.name())
            .addValue("stageMessage", nonNullMessage(stageMessage))
            .addValue("expiryDays", expiryDays)
            .addValue("generateQr", generateQr ? 1 : 0)
            .addValue("bimLwJobId", bimLwJobId)
            .addValue("artifactSetId", artifactSetId)
            .addValue("artifactSetDigest", artifactSetDigest)
            .addValue("clearCos", clearCosState ? 1 : 0));
        return updated == 1;
    }

    @Override
    public Optional<String> findActiveCosObjectRef(
        long projectId,
        String artifactSetDigest,
        String artifactCode
    ) {
        List<String> manifests = jdbc.queryForList("""
            SELECT cos_manifest_json
            FROM visualization_temp_model_publications
            WHERE project_id = :projectId
              AND artifact_set_digest = :digest
              AND stage = 'PUBLISHED'
              AND cos_uploaded_at IS NOT NULL
              AND cos_cleaned_at IS NULL
              AND cos_manifest_json IS NOT NULL
            ORDER BY id DESC
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("digest", artifactSetDigest), String.class);
        if (manifests.isEmpty()) {
            return Optional.empty();
        }
        try {
            List<BimLwCosArtifactPublisher.CosManifestItem> items = objectMapper.readValue(
                manifests.getFirst(), new TypeReference<>() {}
            );
            return items.stream()
                .filter(item -> artifactCode.equals(item.artifactCode()) && item.objectRef() != null)
                .map(BimLwCosArtifactPublisher.CosManifestItem::objectRef)
                .findFirst();
        } catch (IOException exception) {
            return Optional.empty();
        }
    }

    @Override
    public boolean hasOtherActiveCosReference(
        long projectId,
        String artifactSetDigest,
        long excludePublicationId
    ) {
        if (artifactSetDigest == null || artifactSetDigest.isBlank()) {
            return false;
        }
        Integer count = jdbc.queryForObject("""
            SELECT COUNT(1)
            FROM visualization_temp_model_publications
            WHERE project_id = :projectId
              AND artifact_set_digest = :digest
              AND id <> :excludeId
              AND cos_uploaded_at IS NOT NULL
              AND cos_cleaned_at IS NULL
              AND cos_manifest_json IS NOT NULL
              AND stage IN ('PUBLISHED', 'VERIFYING_VIEWER', 'UPLOADING_COS', 'EXPIRED')
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("digest", artifactSetDigest)
            .addValue("excludeId", excludePublicationId), Integer.class);
        return count != null && count > 0;
    }

    @Override
    public boolean deleteById(long id, long projectId, long expectedRowVersion) {
        int deleted = jdbc.update("""
            DELETE FROM visualization_temp_model_publications
            WHERE id = :id
              AND project_id = :projectId
              AND row_version = :rowVersion
            """, new MapSqlParameterSource()
            .addValue("id", id)
            .addValue("projectId", projectId)
            .addValue("rowVersion", expectedRowVersion));
        return deleted == 1;
    }

    private Optional<PublicationRecord> findById(long id) {
        return jdbc.query("SELECT " + COLUMNS + """
            FROM visualization_temp_model_publications
            WHERE id = :id
            LIMIT 1
            """, new MapSqlParameterSource("id", id), JdbcTemporaryModelPublicationStore::mapRow)
            .stream().findFirst();
    }

    private static PublicationRecord mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new PublicationRecord(
            rs.getLong("id"),
            rs.getString("publication_handle"),
            rs.getLong("project_id"),
            rs.getLong("file_id"),
            rs.getLong("revision_id"),
            rs.getLong("source_object_version_id"),
            nullableLong(rs.getObject("model_id")),
            rs.getString("model_name"),
            rs.getString("version_label"),
            nullableLong(rs.getObject("bim_lw_job_id")),
            nullableLong(rs.getObject("artifact_set_id")),
            rs.getString("artifact_set_digest"),
            rs.getString("share_handle"),
            rs.getInt("expiry_days"),
            rs.getBoolean("generate_qr"),
            PublicationStage.valueOf(rs.getString("stage")),
            rs.getString("stage_message"),
            rs.getString("failure_code"),
            rs.getString("cos_object_prefix"),
            rs.getString("cos_manifest_json"),
            instant(rs.getTimestamp("cos_uploaded_at")),
            instant(rs.getTimestamp("cos_cleanup_after")),
            instant(rs.getTimestamp("cos_cleaned_at")),
            rs.getString("expected_viewer_build_id"),
            rs.getString("verified_viewer_build_id"),
            instant(rs.getTimestamp("viewer_verified_at")),
            rs.getString("viewer_url"),
            instant(rs.getTimestamp("expires_at")),
            rs.getLong("created_by"),
            rs.getLong("row_version"),
            instant(rs.getTimestamp("created_at")),
            instant(rs.getTimestamp("updated_at"))
        );
    }

    private static Long nullableLong(Object value) {
        return value instanceof Number number ? number.longValue() : null;
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static String nonNullMessage(String message) {
        if (message == null) {
            return "";
        }
        return message.length() > 512 ? message.substring(0, 512) : message;
    }
}
