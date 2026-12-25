package com.zhuoyu.delivery.visualization.bimlw.overlay;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcBimOverlayStore implements BimOverlayStore {

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcBimOverlayStore(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public OverlayRecord insertOverlay(NewOverlay overlay, List<NewOverlayMember> members) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update("""
            INSERT INTO visualization_model_overlays (
                overlay_handle, project_id, name, storey_label, workspace_mode, status,
                share_handle, share_token_hash, viewer_url, expiry_days, generate_qr,
                expires_at, created_by, updated_by
            ) VALUES (
                :overlayHandle, :projectId, :name, :storeyLabel, :workspaceMode, 'ACTIVE',
                :shareHandle, :shareTokenHash, :viewerUrl, :expiryDays, :generateQr,
                :expiresAt, :createdBy, :createdBy
            )
            """, new MapSqlParameterSource()
            .addValue("overlayHandle", overlay.overlayHandle())
            .addValue("projectId", overlay.projectId())
            .addValue("name", overlay.name())
            .addValue("storeyLabel", overlay.storeyLabel())
            .addValue("workspaceMode", overlay.workspaceMode())
            .addValue("shareHandle", overlay.shareHandle())
            .addValue("shareTokenHash", overlay.shareTokenHash())
            .addValue("viewerUrl", overlay.viewerUrl())
            .addValue("expiryDays", overlay.expiryDays())
            .addValue("generateQr", overlay.generateQr() ? 1 : 0)
            .addValue("expiresAt", Timestamp.from(overlay.expiresAt()))
            .addValue("createdBy", overlay.createdBy()), keyHolder);
        long overlayId = keyHolder.getKey().longValue();

        for (NewOverlayMember member : members) {
            jdbc.update("""
                INSERT INTO visualization_model_overlay_members (
                    overlay_id, member_key, file_id, revision_id, model_id,
                    artifact_set_id, artifact_set_digest, display_name,
                    discipline_code, discipline_name, file_name,
                    is_reference, visible_default, sort_order,
                    alignment_mode, auto_transform_json, diagnostic_json
                ) VALUES (
                    :overlayId, :memberKey, :fileId, :revisionId, :modelId,
                    :artifactSetId, :artifactSetDigest, :displayName,
                    :disciplineCode, :disciplineName, :fileName,
                    :isReference, :visibleDefault, :sortOrder,
                    :alignmentMode, :autoTransformJson, :diagnosticJson
                )
                """, new MapSqlParameterSource()
                .addValue("overlayId", overlayId)
                .addValue("memberKey", member.memberKey())
                .addValue("fileId", member.fileId())
                .addValue("revisionId", member.revisionId())
                .addValue("modelId", member.modelId())
                .addValue("artifactSetId", member.artifactSetId())
                .addValue("artifactSetDigest", member.artifactSetDigest())
                .addValue("displayName", member.displayName())
                .addValue("disciplineCode", member.disciplineCode())
                .addValue("disciplineName", member.disciplineName())
                .addValue("fileName", member.fileName())
                .addValue("isReference", member.isReference() ? 1 : 0)
                .addValue("visibleDefault", member.visibleDefault() ? 1 : 0)
                .addValue("sortOrder", member.sortOrder())
                .addValue("alignmentMode", member.alignmentMode())
                .addValue("autoTransformJson", member.autoTransformJson())
                .addValue("diagnosticJson", member.diagnosticJson()));
        }
        return findOverlayByHandle(overlay.projectId(), overlay.overlayHandle()).orElseThrow();
    }

    @Override
    public Optional<OverlayRecord> findOverlayByHandle(long projectId, String overlayHandle) {
        List<OverlayRecord> rows = jdbc.query("""
            SELECT * FROM visualization_model_overlays
            WHERE project_id = :projectId
              AND overlay_handle = :overlayHandle
              AND status <> 'ARCHIVED'
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("overlayHandle", overlayHandle), JdbcBimOverlayStore::mapOverlay);
        return rows.stream().findFirst();
    }

    public Optional<OverlayRecord> findOverlayById(long overlayId) {
        List<OverlayRecord> rows = jdbc.query("""
            SELECT * FROM visualization_model_overlays
            WHERE id = :overlayId
              AND status <> 'ARCHIVED'
            LIMIT 1
            """, new MapSqlParameterSource("overlayId", overlayId), JdbcBimOverlayStore::mapOverlay);
        return rows.stream().findFirst();
    }

    @Override
    public Optional<OverlayRecord> findOverlayByTokenHash(String tokenHash) {
        List<OverlayRecord> rows = jdbc.query("""
            SELECT * FROM visualization_model_overlays
            WHERE share_token_hash = :tokenHash
              AND status <> 'ARCHIVED'
            LIMIT 1
            """, new MapSqlParameterSource("tokenHash", tokenHash), JdbcBimOverlayStore::mapOverlay);
        return rows.stream().findFirst();
    }

    @Override
    public List<OverlayRecord> listOverlaysByProject(long projectId, int limit) {
        return jdbc.query("""
            SELECT * FROM visualization_model_overlays
            WHERE project_id = :projectId
              AND status <> 'ARCHIVED'
            ORDER BY updated_at DESC, id DESC
            LIMIT :limit
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("limit", Math.max(1, Math.min(200, limit))), JdbcBimOverlayStore::mapOverlay);
    }

    @Override
    public List<OverlayMemberRecord> listMembers(long overlayId) {
        return jdbc.query("""
            SELECT * FROM visualization_model_overlay_members
            WHERE overlay_id = :overlayId
            ORDER BY sort_order ASC, id ASC
            """, new MapSqlParameterSource("overlayId", overlayId), JdbcBimOverlayStore::mapMember);
    }

    @Override
    public boolean updateMemberAlignment(
        long overlayId,
        String memberKey,
        String alignmentMode,
        String manualTransformJson,
        String updatedByLabel
    ) {
        int rows = jdbc.update("""
            UPDATE visualization_model_overlay_members
            SET alignment_mode = :alignmentMode,
                manual_transform_json = :manualTransformJson,
                updated_by_label = :updatedByLabel
            WHERE overlay_id = :overlayId
              AND member_key = :memberKey
            """, new MapSqlParameterSource()
            .addValue("alignmentMode", alignmentMode)
            .addValue("manualTransformJson", manualTransformJson)
            .addValue("updatedByLabel", updatedByLabel)
            .addValue("overlayId", overlayId)
            .addValue("memberKey", memberKey));
        if (rows > 0) {
            jdbc.update("""
                UPDATE visualization_model_overlays
                SET updated_at = CURRENT_TIMESTAMP
                WHERE id = :overlayId
                """, new MapSqlParameterSource("overlayId", overlayId));
        }
        return rows > 0;
    }

    @Override
    public boolean extendOverlay(
        long overlayId,
        long expectedRowVersion,
        int expiryDays,
        boolean generateQr,
        Instant expiresAt,
        long updatedBy
    ) {
        return jdbc.update("""
            UPDATE visualization_model_overlays
            SET expiry_days = :expiryDays,
                generate_qr = :generateQr,
                expires_at = :expiresAt,
                status = 'ACTIVE',
                updated_by = :updatedBy,
                row_version = row_version + 1
            WHERE id = :overlayId
              AND row_version = :expectedRowVersion
            """, new MapSqlParameterSource()
            .addValue("expiryDays", expiryDays)
            .addValue("generateQr", generateQr ? 1 : 0)
            .addValue("expiresAt", Timestamp.from(expiresAt))
            .addValue("updatedBy", updatedBy)
            .addValue("overlayId", overlayId)
            .addValue("expectedRowVersion", expectedRowVersion)) > 0;
    }

    @Override
    public boolean archiveOverlay(long overlayId, long projectId, long updatedBy) {
        return jdbc.update("""
            UPDATE visualization_model_overlays
            SET status = 'ARCHIVED',
                updated_by = :updatedBy,
                row_version = row_version + 1
            WHERE id = :overlayId
              AND project_id = :projectId
              AND status <> 'ARCHIVED'
            """, new MapSqlParameterSource()
            .addValue("overlayId", overlayId)
            .addValue("projectId", projectId)
            .addValue("updatedBy", updatedBy)) > 0;
    }

    @Override
    public void insertSession(long overlayId, String sessionTokenHash, Instant expiresAt) {
        jdbc.update("""
            INSERT INTO visualization_model_overlay_sessions (overlay_id, session_token_hash, expires_at)
            VALUES (:overlayId, :tokenHash, :expiresAt)
            """, new MapSqlParameterSource()
            .addValue("overlayId", overlayId)
            .addValue("tokenHash", sessionTokenHash)
            .addValue("expiresAt", Timestamp.from(expiresAt)));
    }

    @Override
    public Optional<OverlaySessionRecord> findActiveSession(String sessionTokenHash, Instant now) {
        List<OverlaySessionRecord> rows = jdbc.query("""
            SELECT id, overlay_id, session_token_hash, expires_at
            FROM visualization_model_overlay_sessions
            WHERE session_token_hash = :tokenHash
              AND expires_at > :now
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("tokenHash", sessionTokenHash)
            .addValue("now", Timestamp.from(now)), (rs, i) -> new OverlaySessionRecord(
            rs.getLong("id"),
            rs.getLong("overlay_id"),
            rs.getString("session_token_hash"),
            toInstant(rs.getTimestamp("expires_at"))
        ));
        return rows.stream().findFirst();
    }

    @Override
    public void deleteExpiredSessions(Instant now) {
        jdbc.update("""
            DELETE FROM visualization_model_overlay_sessions WHERE expires_at <= :now
            """, new MapSqlParameterSource("now", Timestamp.from(now)));
    }

    @Override
    public void insertViewpoint(OverlayViewpointRecord record) {
        jdbc.update("""
            INSERT INTO visualization_model_overlay_viewpoints (
                id, overlay_id, project_id, binding_digest, kind, name, version,
                created_by_username, created_by_display_name, updated_by_username,
                binding_json, payload_json, idempotency_key, created_at, updated_at, deleted_at
            ) VALUES (
                :id, :overlayId, :projectId, :bindingDigest, :kind, :name, :version,
                :createdByUsername, :createdByDisplayName, :updatedByUsername,
                :bindingJson, :payloadJson, :idempotencyKey, :createdAt, :updatedAt, :deletedAt
            )
            """, new MapSqlParameterSource()
            .addValue("id", record.id())
            .addValue("overlayId", record.overlayId())
            .addValue("projectId", record.projectId())
            .addValue("bindingDigest", record.bindingDigest())
            .addValue("kind", record.kind())
            .addValue("name", record.name())
            .addValue("version", record.version())
            .addValue("createdByUsername", record.createdByUsername())
            .addValue("createdByDisplayName", record.createdByDisplayName())
            .addValue("updatedByUsername", record.updatedByUsername())
            .addValue("bindingJson", record.bindingJson())
            .addValue("payloadJson", record.payloadJson())
            .addValue("idempotencyKey", record.idempotencyKey())
            .addValue("createdAt", Timestamp.from(record.createdAt()))
            .addValue("updatedAt", Timestamp.from(record.updatedAt()))
            .addValue("deletedAt", record.deletedAt() == null ? null : Timestamp.from(record.deletedAt())));
    }

    @Override
    public Optional<OverlayViewpointRecord> findViewpoint(long overlayId, String id) {
        List<OverlayViewpointRecord> rows = jdbc.query("""
            SELECT * FROM visualization_model_overlay_viewpoints
            WHERE overlay_id = :overlayId AND id = :id
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("overlayId", overlayId)
            .addValue("id", id), JdbcBimOverlayStore::mapViewpoint);
        return rows.stream().findFirst();
    }

    @Override
    public Optional<OverlayViewpointRecord> findViewpointByIdempotencyKey(
        long overlayId,
        String createdByUsername,
        String idempotencyKey
    ) {
        List<OverlayViewpointRecord> rows = jdbc.query("""
            SELECT * FROM visualization_model_overlay_viewpoints
            WHERE overlay_id = :overlayId
              AND created_by_username = :username
              AND idempotency_key = :idempotencyKey
            LIMIT 1
            """, new MapSqlParameterSource()
            .addValue("overlayId", overlayId)
            .addValue("username", createdByUsername)
            .addValue("idempotencyKey", idempotencyKey), JdbcBimOverlayStore::mapViewpoint);
        return rows.stream().findFirst();
    }

    @Override
    public List<OverlayViewpointRecord> listViewpoints(
        long overlayId,
        String bindingDigest,
        boolean includeDeleted,
        int offset,
        int limit
    ) {
        String sql = includeDeleted
            ? """
                SELECT * FROM visualization_model_overlay_viewpoints
                WHERE overlay_id = :overlayId AND binding_digest = :bindingDigest
                ORDER BY updated_at DESC, id DESC
                LIMIT :limit OFFSET :offset
                """
            : """
                SELECT * FROM visualization_model_overlay_viewpoints
                WHERE overlay_id = :overlayId AND binding_digest = :bindingDigest AND deleted_at IS NULL
                ORDER BY updated_at DESC, id DESC
                LIMIT :limit OFFSET :offset
                """;
        return jdbc.query(sql, new MapSqlParameterSource()
            .addValue("overlayId", overlayId)
            .addValue("bindingDigest", bindingDigest)
            .addValue("limit", limit)
            .addValue("offset", offset), JdbcBimOverlayStore::mapViewpoint);
    }

    @Override
    public int countActiveViewpoints(long overlayId) {
        Integer count = jdbc.queryForObject("""
            SELECT COUNT(1) FROM visualization_model_overlay_viewpoints
            WHERE overlay_id = :overlayId AND deleted_at IS NULL
            """, new MapSqlParameterSource("overlayId", overlayId), Integer.class);
        return count == null ? 0 : count;
    }

    @Override
    public boolean softDeleteViewpoint(
        long overlayId,
        String id,
        long expectedVersion,
        String updatedByUsername,
        Instant deletedAt
    ) {
        return jdbc.update("""
            UPDATE visualization_model_overlay_viewpoints
            SET deleted_at = :deletedAt,
                updated_at = :deletedAt,
                updated_by_username = :updatedByUsername,
                version = version + 1
            WHERE overlay_id = :overlayId
              AND id = :id
              AND version = :expectedVersion
              AND deleted_at IS NULL
            """, new MapSqlParameterSource()
            .addValue("overlayId", overlayId)
            .addValue("id", id)
            .addValue("expectedVersion", expectedVersion)
            .addValue("updatedByUsername", updatedByUsername)
            .addValue("deletedAt", Timestamp.from(deletedAt))) > 0;
    }

    private static OverlayRecord mapOverlay(ResultSet rs, int rowNum) throws SQLException {
        return new OverlayRecord(
            rs.getLong("id"),
            rs.getString("overlay_handle"),
            rs.getLong("project_id"),
            rs.getString("name"),
            rs.getString("storey_label"),
            rs.getString("workspace_mode"),
            rs.getString("status"),
            rs.getString("share_handle"),
            rs.getString("share_token_hash"),
            rs.getString("viewer_url"),
            rs.getInt("expiry_days"),
            rs.getBoolean("generate_qr"),
            toInstant(rs.getTimestamp("expires_at")),
            rs.getLong("created_by"),
            rs.getLong("updated_by"),
            rs.getLong("row_version"),
            toInstant(rs.getTimestamp("created_at")),
            toInstant(rs.getTimestamp("updated_at"))
        );
    }

    private static OverlayMemberRecord mapMember(ResultSet rs, int rowNum) throws SQLException {
        return new OverlayMemberRecord(
            rs.getLong("id"),
            rs.getLong("overlay_id"),
            rs.getString("member_key"),
            rs.getLong("file_id"),
            rs.getLong("revision_id"),
            rs.getLong("model_id"),
            rs.getLong("artifact_set_id"),
            rs.getString("artifact_set_digest"),
            rs.getString("display_name"),
            rs.getString("discipline_code"),
            rs.getString("discipline_name"),
            rs.getString("file_name"),
            rs.getBoolean("is_reference"),
            rs.getBoolean("visible_default"),
            rs.getInt("sort_order"),
            rs.getString("alignment_mode"),
            rs.getString("auto_transform_json"),
            rs.getString("manual_transform_json"),
            rs.getString("diagnostic_json"),
            rs.getString("updated_by_label"),
            toInstant(rs.getTimestamp("created_at")),
            toInstant(rs.getTimestamp("updated_at"))
        );
    }

    private static OverlayViewpointRecord mapViewpoint(ResultSet rs, int rowNum) throws SQLException {
        return new OverlayViewpointRecord(
            rs.getString("id"),
            rs.getLong("overlay_id"),
            rs.getLong("project_id"),
            rs.getString("binding_digest"),
            rs.getString("kind"),
            rs.getString("name"),
            rs.getLong("version"),
            rs.getString("created_by_username"),
            rs.getString("created_by_display_name"),
            rs.getString("updated_by_username"),
            rs.getString("binding_json"),
            rs.getString("payload_json"),
            rs.getString("idempotency_key"),
            toInstant(rs.getTimestamp("created_at")),
            toInstant(rs.getTimestamp("updated_at")),
            toInstant(rs.getTimestamp("deleted_at"))
        );
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
