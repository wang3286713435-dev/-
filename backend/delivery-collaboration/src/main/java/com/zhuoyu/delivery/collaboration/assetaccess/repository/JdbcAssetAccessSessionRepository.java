package com.zhuoyu.delivery.collaboration.assetaccess.repository;

import com.zhuoyu.delivery.collaboration.assetaccess.domain.AssetAccessSession;
import com.zhuoyu.delivery.collaboration.session.domain.TokenDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcAssetAccessSessionRepository {

    private static final RowMapper<AssetAccessSession> ROW_MAPPER =
        JdbcAssetAccessSessionRepository::map;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public JdbcAssetAccessSessionRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void bindOfficeArtifact(Long sessionId, Long artifactId) {
        int changed = jdbcTemplate.update("""
            UPDATE collab_asset_access_sessions SET office_preview_artifact_id=:artifact
            WHERE id=:id AND action_code='PREVIEW' AND revision_id IS NOT NULL AND office_preview_artifact_id IS NULL
            """, new MapSqlParameterSource("id",sessionId).addValue("artifact",artifactId));
        if (changed != 1) throw new IllegalStateException("Office preview ticket binding failed");
    }

    public Optional<Long> findOfficeArtifact(Long sessionId) {
        var rows = jdbcTemplate.query("SELECT office_preview_artifact_id FROM collab_asset_access_sessions WHERE id=:id",
            new MapSqlParameterSource("id",sessionId), (rs,n) -> rs.getObject(1,Long.class));
        return rows.isEmpty() ? Optional.empty() : Optional.ofNullable(rows.getFirst());
    }

    public Long insert(AssetAccessSession.New session) {
        var keyHolder = new GeneratedKeyHolder();
        boolean revisionTarget = session.target() instanceof AssetAccessSession.RevisionTarget;
        AssetAccessSession.RevisionTarget revision = revisionTarget
            ? (AssetAccessSession.RevisionTarget) session.target()
            : null;
        AssetAccessSession.LegacyTarget legacy = revisionTarget
            ? null
            : (AssetAccessSession.LegacyTarget) session.target();
        jdbcTemplate.update("""
            INSERT INTO collab_asset_access_sessions (
                handle_hash, workspace_session_id, user_id, project_id,
                member_id, member_auth_version, action_code,
                selection_mode, current_revision_epoch, lifecycle_epoch,
                revision_id, revision_checksum,
                legacy_file_id, legacy_object_version_id, legacy_checksum,
                status, expires_at
            ) VALUES (
                :handleHash, :workspaceSessionId, :userId, :projectId,
                :memberId, :memberAuthVersion, :actionCode,
                :selectionMode, :currentRevisionEpoch, :lifecycleEpoch,
                :revisionId, :revisionChecksum,
                :legacyFileId, :legacyObjectVersionId, :legacyChecksum,
                'ACTIVE', :expiresAt
            )
            """, new MapSqlParameterSource()
            .addValue("handleHash", session.handleDigest().value())
            .addValue("workspaceSessionId", session.workspaceSessionId())
            .addValue("userId", session.userId())
            .addValue("projectId", session.projectId())
            .addValue("memberId", session.memberId())
            .addValue("memberAuthVersion", session.memberAuthVersion())
            .addValue("actionCode", session.action().name())
            .addValue("selectionMode", session.selectionMode().name())
            .addValue("currentRevisionEpoch", session.currentRevisionEpoch())
            .addValue("lifecycleEpoch", session.lifecycleEpoch())
            .addValue("revisionId", revision == null ? null : revision.revisionId())
            .addValue("revisionChecksum", revision == null ? null : revision.checksum())
            .addValue("legacyFileId", legacy == null ? null : legacy.fileId())
            .addValue("legacyObjectVersionId", legacy == null ? null : legacy.objectVersionId())
            .addValue("legacyChecksum", legacy == null ? null : legacy.checksum())
            .addValue("expiresAt", Timestamp.from(session.expiresAt())),
            keyHolder,
            new String[] {"id"}
        );
        return Objects.requireNonNull(keyHolder.getKey(), "asset access session id").longValue();
    }

    public Optional<AssetAccessSession> findActive(TokenDigest handleDigest, Instant now) {
        List<AssetAccessSession> rows = jdbcTemplate.query("""
            SELECT s.id, s.workspace_session_id, s.user_id, s.project_id,
                   s.member_id, s.member_auth_version, s.action_code,
                   s.selection_mode, s.current_revision_epoch, s.lifecycle_epoch,
                   s.revision_id, s.revision_checksum,
                   s.legacy_file_id, s.legacy_object_version_id, s.legacy_checksum,
                   r.file_id AS revision_file_id, s.expires_at
            FROM collab_asset_access_sessions s
            LEFT JOIN data_file_revisions r
              ON r.project_id = s.project_id AND r.id = s.revision_id
            WHERE s.handle_hash = :handleHash
              AND s.status = 'ACTIVE'
              AND s.expires_at > :now
              AND (s.revision_id IS NULL OR r.id IS NOT NULL)
            """, new MapSqlParameterSource()
            .addValue("handleHash", handleDigest.value())
            .addValue("now", Timestamp.from(now)), ROW_MAPPER);
        return rows.stream().findFirst();
    }

    public Optional<ActiveFileState> lockActiveFileState(Long projectId, Long fileId) {
        List<ActiveFileState> rows = jdbcTemplate.query("""
            SELECT current_revision_id, current_revision_epoch, lifecycle_epoch
            FROM data_file_resources
            WHERE project_id = :projectId
              AND id = :fileId
              AND deleted = 0
              AND delete_token = 0
              AND UPPER(COALESCE(process_status, 'ACTIVE')) NOT IN (
                  'QUARANTINED', 'DELETED', 'DELETE_REQUESTED', 'PENDING_DELETE'
              )
              AND logical_quarantine_record_id IS NULL
            FOR UPDATE
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("fileId", fileId), (resultSet, rowNum) -> new ActiveFileState(
                nullableLong(resultSet, "current_revision_id"),
                resultSet.getLong("current_revision_epoch"),
                resultSet.getLong("lifecycle_epoch")
            ));
        return rows.size() == 1 ? Optional.of(rows.getFirst()) : Optional.empty();
    }

    public int revokeActiveForMember(Long projectId, Long memberId, Instant now) {
        return jdbcTemplate.update("""
            UPDATE collab_asset_access_sessions
            SET status = 'REVOKED', revoked_at = :now
            WHERE project_id = :projectId
              AND member_id = :memberId
              AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("projectId", projectId)
            .addValue("memberId", memberId)
            .addValue("now", Timestamp.from(now)));
    }

    public boolean revokeById(Long sessionId, Instant now) {
        int updated = jdbcTemplate.update("""
            UPDATE collab_asset_access_sessions
            SET status = 'REVOKED', revoked_at = :now
            WHERE id = :sessionId AND status = 'ACTIVE'
            """, new MapSqlParameterSource()
            .addValue("sessionId", sessionId)
            .addValue("now", Timestamp.from(now)));
        return updated == 1;
    }

    private static AssetAccessSession map(ResultSet resultSet, int rowNum) throws SQLException {
        Long projectId = resultSet.getLong("project_id");
        Long revisionId = nullableLong(resultSet, "revision_id");
        AssetAccessSession.Target target = revisionId == null
            ? new AssetAccessSession.LegacyTarget(
                projectId,
                resultSet.getLong("legacy_file_id"),
                resultSet.getLong("legacy_object_version_id"),
                resultSet.getString("legacy_checksum")
            )
            : new AssetAccessSession.RevisionTarget(
                projectId,
                resultSet.getLong("revision_file_id"),
                revisionId,
                resultSet.getString("revision_checksum")
            );
        return new AssetAccessSession(
            resultSet.getLong("id"),
            resultSet.getLong("workspace_session_id"),
            resultSet.getLong("user_id"),
            projectId,
            resultSet.getLong("member_id"),
            resultSet.getLong("member_auth_version"),
            AssetAccessSession.Action.valueOf(resultSet.getString("action_code")),
            AssetAccessSession.SelectionMode.valueOf(resultSet.getString("selection_mode")),
            nullableLong(resultSet, "current_revision_epoch"),
            resultSet.getLong("lifecycle_epoch"),
            target,
            resultSet.getTimestamp("expires_at").toInstant()
        );
    }

    private static Long nullableLong(ResultSet resultSet, String column) throws SQLException {
        long value = resultSet.getLong(column);
        return resultSet.wasNull() ? null : value;
    }

    public record ActiveFileState(
        Long currentRevisionId,
        Long currentRevisionEpoch,
        Long lifecycleEpoch
    ) {
        public ActiveFileState {
            if (currentRevisionEpoch == null || currentRevisionEpoch < 0) {
                throw new IllegalArgumentException("currentRevisionEpoch must be non-negative");
            }
            if (lifecycleEpoch == null || lifecycleEpoch < 0) {
                throw new IllegalArgumentException("lifecycleEpoch must be non-negative");
            }
        }
    }
}
