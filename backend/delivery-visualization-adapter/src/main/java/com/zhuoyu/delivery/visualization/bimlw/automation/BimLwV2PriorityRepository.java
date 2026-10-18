package com.zhuoyu.delivery.visualization.bimlw.automation;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Repository
public class BimLwV2PriorityRepository {

    private final NamedParameterJdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public BimLwV2PriorityRepository(
        NamedParameterJdbcTemplate jdbc,
        PlatformTransactionManager transactionManager
    ) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    public PromotionResult promotePending(
        long jobId,
        long actorUserId,
        String idempotencyKey,
        String reason
    ) {
        if (jobId <= 0L || actorUserId <= 0L || idempotencyKey == null
            || idempotencyKey.isBlank() || reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("BIM-LW promotion command is invalid");
        }
        String key = digest(jobId, actorUserId, idempotencyKey);
        PromotionResult result = transactions.execute(status -> {
            List<JobPriority> rows = jdbc.query("""
                SELECT priority_class, request_origin, status
                FROM visualization_bim_lw_jobs
                WHERE id = :jobId
                FOR UPDATE
                """, Map.of("jobId", jobId), (row, ignored) -> new JobPriority(
                    row.getString("priority_class"),
                    row.getString("request_origin"),
                    row.getString("status")
                ));
            if (rows.size() != 1) {
                throw new IllegalStateException("BIM-LW job does not exist");
            }
            JobPriority current = rows.getFirst();
            if (!"PENDING".equals(current.status())
                || "MANUAL_HIGH".equals(current.priorityClass())) {
                return new PromotionResult(false, current.priorityClass(), current.status());
            }
            int updated = jdbc.update("""
                UPDATE visualization_bim_lw_jobs
                SET priority_class = 'MANUAL_HIGH',
                    request_origin = 'MANUAL',
                    requested_by_user_id = :actor,
                    priority_boosted_at = NOW(),
                    row_version = row_version + 1
                WHERE id = :jobId
                  AND status = 'PENDING'
                  AND priority_class = :previous
                """, new MapSqlParameterSource()
                .addValue("jobId", jobId)
                .addValue("actor", actorUserId)
                .addValue("previous", current.priorityClass()));
            if (updated != 1) {
                throw new IllegalStateException("BIM-LW priority changed concurrently");
            }
            try {
                jdbc.update("""
                    INSERT INTO visualization_bim_lw_priority_decisions (
                        idempotency_key, job_id, previous_priority,
                        resulting_priority, actor_user_id, reason
                    ) VALUES (
                        :key, :jobId, :previous, 'MANUAL_HIGH', :actor, :reason
                    )
                    """, new MapSqlParameterSource()
                    .addValue("key", key)
                    .addValue("jobId", jobId)
                    .addValue("previous", current.priorityClass())
                    .addValue("actor", actorUserId)
                    .addValue("reason", reason.substring(0, Math.min(512, reason.length()))));
            } catch (DuplicateKeyException duplicate) {
                // The same request already committed; the locked job is already high.
            }
            return new PromotionResult(true, "MANUAL_HIGH", "PENDING");
        });
        if (result == null) throw new IllegalStateException("promotion transaction failed");
        return result;
    }

    private static String digest(long jobId, long actor, String key) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                ("bim-lw-priority-v1|" + jobId + "|" + actor + "|" + key.trim())
                    .getBytes(StandardCharsets.UTF_8)
            ));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private record JobPriority(String priorityClass, String requestOrigin, String status) { }

    public record PromotionResult(boolean promoted, String priorityClass, String jobStatus) { }
}
