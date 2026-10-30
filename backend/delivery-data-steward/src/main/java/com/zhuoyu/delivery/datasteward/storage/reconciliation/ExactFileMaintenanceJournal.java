package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

/** The existing command unique key anchors snapshots by audit primary key, not a JSON table scan. */
@Repository
class ExactFileMaintenanceJournal {

    private static final String MODULE = "file-maintenance";
    private static final String AUDIT_POINTER = "maintenance-audit:";
    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper mapper;

    ExactFileMaintenanceJournal(NamedParameterJdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    Optional<Receipt> find(long projectId, long actorId, String operation, String requestId, boolean lock) {
        var params = parameters(projectId, actorId, operation, requestId);
        var rows = jdbc.query("""
            SELECT id, file_id, status, message, command_request_hash
            FROM data_nas_operation_records
            WHERE project_id=:projectId AND created_by=:actorId AND operation_type=:operation
              AND command_idempotency_key=:requestId
            """ + (lock ? " FOR UPDATE" : ""), params, (rs, number) -> new Pointer(rs.getLong("id"),
                rs.getLong("file_id"), rs.getString("status"), rs.getString("message"), rs.getString("command_request_hash")));
        if (rows.isEmpty()) return Optional.empty();
        SameContentReadRepairPolicy.require(rows.size() == 1, "FILE_MAINTENANCE_RECEIPT_INVALID");
        Pointer pointer = rows.getFirst();
        if (pointer.message() == null || !pointer.message().startsWith(AUDIT_POINTER)) {
            throw SameContentReadRepairPolicy.rejected("FILE_MAINTENANCE_RECEIPT_INVALID");
        }
        long auditId;
        try {
            auditId = Long.parseLong(pointer.message().substring(AUDIT_POINTER.length()));
        } catch (NumberFormatException exception) {
            throw SameContentReadRepairPolicy.rejected("FILE_MAINTENANCE_RECEIPT_INVALID");
        }
        params.addValue("auditId", auditId).addValue("fileIdText", Long.toString(pointer.fileId()));
        // Finish the first query before borrowing a connection for the audit lookup.
        var snapshots = jdbc.queryForList("""
            SELECT details_json FROM core_audit_logs
            WHERE id=:auditId AND project_id=:projectId AND operator_id=:actorId
              AND module_code='file-maintenance' AND action_code=:operation
              AND target_type='FILE' AND target_id=:fileIdText
            """, params, String.class);
        SameContentReadRepairPolicy.require(snapshots.size() == 1, "FILE_MAINTENANCE_RECEIPT_INVALID");
        try {
            JsonNode details = mapper.readTree(snapshots.getFirst());
            SameContentReadRepairPolicy.require(details != null && details.isObject(), "FILE_MAINTENANCE_RECEIPT_INVALID");
            return Optional.of(new Receipt(pointer.id(), pointer.fileId(), pointer.status(), pointer.requestHash(), details));
        } catch (JsonProcessingException exception) {
            throw SameContentReadRepairPolicy.rejected("FILE_MAINTENANCE_RECEIPT_INVALID");
        }
    }

    Receipt record(long projectId, long actorId, long fileId, String operation, String requestId,
                   String requestHash, JsonNode details) {
        String json;
        try {
            json = mapper.writeValueAsString(details);
        } catch (JsonProcessingException exception) {
            throw SameContentReadRepairPolicy.rejected("FILE_MAINTENANCE_SNAPSHOT_INVALID");
        }
        var params = parameters(projectId, actorId, operation, requestId)
            .addValue("module", MODULE).addValue("fileId", fileId)
            .addValue("requestHash", requestHash).addValue("details", json);
        var auditKey = new GeneratedKeyHolder();
        jdbc.update("""
            INSERT INTO core_audit_logs(project_id,module_code,action_code,target_type,target_id,
              operator_id,trace_id,details_json)
            VALUES(:projectId,:module,:operation,'FILE',:fileId,:actorId,:requestId,:details)
            """, params, auditKey);
        params.addValue("message", AUDIT_POINTER + auditKey.getKey().longValue());
        var operationKey = new GeneratedKeyHolder();
        jdbc.update("""
            INSERT INTO data_nas_operation_records(project_id,operation_type,target_type,target_id,file_id,
              status,message,trace_id,created_by,command_idempotency_key,command_request_hash)
            VALUES(:projectId,:operation,'FILE_MAINTENANCE',:fileId,:fileId,'SUCCEEDED',:message,
              :requestId,:actorId,:requestId,:requestHash)
            """, params, operationKey);
        return new Receipt(operationKey.getKey().longValue(), fileId, "SUCCEEDED", requestHash, details);
    }

    void markRolledBack(long operationId) {
        int changed = jdbc.update("""
            UPDATE data_nas_operation_records SET status='ROLLED_BACK'
            WHERE id=:id AND status='SUCCEEDED' AND target_type='FILE_MAINTENANCE'
            """, new MapSqlParameterSource("id", operationId));
        SameContentReadRepairPolicy.require(changed == 1, "FILE_MAINTENANCE_ROLLBACK_CONFLICT");
    }

    private static MapSqlParameterSource parameters(long projectId, long actorId, String operation,
                                                    String requestId) {
        try {
            if (!UUID.fromString(requestId).toString().equals(requestId)) {
                throw new IllegalArgumentException("non-canonical UUID");
            }
        } catch (RuntimeException exception) {
            throw SameContentReadRepairPolicy.rejected("FILE_MAINTENANCE_REQUEST_ID_REQUIRED");
        }
        return new MapSqlParameterSource().addValue("projectId", projectId)
            .addValue("actorId", actorId).addValue("operation", operation).addValue("requestId", requestId);
    }

    record Receipt(long operationId, long fileId, String status, String requestHash, JsonNode details) { }
    private record Pointer(long id, long fileId, String status, String message, String requestHash) { }
}
