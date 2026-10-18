package com.zhuoyu.delivery.visualization.bimlw.persistence;

import com.zhuoyu.delivery.visualization.bimlw.application.execution.BimLwV2LocalAttemptCleanupPort;
import com.zhuoyu.delivery.visualization.bimlw.application.recovery.BimLwV2LocalAttemptCleanupRecoveryPort;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** MySQL ledger for worker-local attempt cleanup, without storing host paths. */
public class BimLwV2LocalAttemptCleanupRepository
    implements BimLwV2LocalAttemptCleanupPort,
        BimLwV2LocalAttemptCleanupRecoveryPort {

    private static final Set<String> OWNED_ATTEMPT_STATES = Set.of(
        "RUNNING", "VALIDATING", "PUBLISHING"
    );
    private static final Pattern FAILURE_CODE = Pattern.compile(
        "[A-Z0-9_]{1,96}"
    );
    private static final Pattern SHA_256 = Pattern.compile("[a-f0-9]{64}");
    private static final SecureRandom NONCES = new SecureRandom();
    private final NamedParameterJdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final String cleanupNodeIdHash;

    public BimLwV2LocalAttemptCleanupRepository(
        NamedParameterJdbcTemplate jdbc,
        PlatformTransactionManager transactionManager,
        String cleanupNodeIdHash
    ) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.cleanupNodeIdHash = requireSha256(
            cleanupNodeIdHash,
            "cleanupNodeIdHash"
        );
        TransactionTemplate template = new TransactionTemplate(
            Objects.requireNonNull(transactionManager, "transactionManager")
        );
        template.setPropagationBehavior(
            TransactionDefinition.PROPAGATION_REQUIRES_NEW
        );
        template.setIsolationLevel(
            TransactionDefinition.ISOLATION_READ_COMMITTED
        );
        this.transactions = template;
    }

    @Override
    public Registration register(BimLwV2AttemptClaim claim) {
        BimLwV2AttemptClaim safe = requireClaim(claim);
        String nonce = newNonce();
        String nonceHash = sha256(nonce);
        return Objects.requireNonNull(transactions.execute(status -> {
            AttemptRow attempt = lockAttempt(safe.attemptId());
            if (
                attempt.jobId() != safe.jobId()
                    || attempt.leaseEpoch() != safe.leaseEpoch()
                    || !constantTimeEquals(
                        attempt.fencingToken(),
                        safe.fencingToken()
                    )
                    || !OWNED_ATTEMPT_STATES.contains(attempt.status())
                    || !attempt.leaseLive()
            ) {
                throw new IllegalStateException(
                    "BIM-LW local cleanup registration lost attempt ownership"
                );
            }
            CleanupRow existing = lockCleanup(safe.attemptId());
            if (existing == null) {
                insertCleanup(safe, nonceHash);
            } else if ("COMPLETED".equals(existing.state())) {
                resetCompletedCleanup(safe, nonceHash, existing);
            } else {
                throw new IllegalStateException(
                    "BIM-LW local cleanup obligation is already active"
                );
            }
            return new Registration(
                safe.jobId(),
                safe.attemptId(),
                safe.leaseEpoch(),
                nonce
            );
        }), "cleanup registration");
    }

    @Override
    public void complete(Registration registration) {
        Registration safe = Objects.requireNonNull(
            registration,
            "registration"
        );
        MapSqlParameterSource parameters = registrationParameters(safe)
            .addValue("cleanupNodeIdHash", cleanupNodeIdHash)
            .addValue("nonceHash", sha256(safe.markerNonce()));
        int updated = jdbc.update(
            """
            UPDATE visualization_bim_lw_local_attempt_cleanup
            SET state = 'COMPLETED', completed_at = UTC_TIMESTAMP(),
                lease_until = NULL, last_error_code = NULL
            WHERE attempt_id = :attemptId
              AND job_id = :jobId
              AND attempt_lease_epoch = :leaseEpoch
              AND cleanup_node_id_hash = :cleanupNodeIdHash
              AND cleanup_nonce_hash = :nonceHash
              AND state = 'PENDING'
              AND claim_epoch = 0
            """,
            parameters
        );
        if (updated == 0 && !isCompleted(parameters)) {
            throw new IllegalStateException(
                "BIM-LW local cleanup completion lost its fence"
            );
        }
    }

    @Override
    public void defer(Registration registration, String failureCode) {
        Registration safe = Objects.requireNonNull(
            registration,
            "registration"
        );
        String code = failureCode(failureCode);
        MapSqlParameterSource parameters = registrationParameters(safe)
            .addValue("cleanupNodeIdHash", cleanupNodeIdHash)
            .addValue("nonceHash", sha256(safe.markerNonce()))
            .addValue("failureCode", code);
        int updated = jdbc.update(
            """
            UPDATE visualization_bim_lw_local_attempt_cleanup
            SET state = 'PENDING', available_at = DATE_ADD(UTC_TIMESTAMP(), INTERVAL 60 SECOND),
                lease_until = NULL, retry_count = retry_count + 1,
                last_error_code = :failureCode
            WHERE attempt_id = :attemptId
              AND job_id = :jobId
              AND attempt_lease_epoch = :leaseEpoch
              AND cleanup_node_id_hash = :cleanupNodeIdHash
              AND cleanup_nonce_hash = :nonceHash
              AND state = 'PENDING'
              AND claim_epoch = 0
            """,
            parameters
        );
        if (updated == 0 && !isCompleted(parameters)) {
            throw new IllegalStateException(
                "BIM-LW local cleanup deferral lost its fence"
            );
        }
    }

    @Override
    public List<ClaimedCleanup> claimReady(
        int limit,
        long cleanupLeaseSeconds
    ) {
        if (limit < 1 || limit > 100 || cleanupLeaseSeconds < 10L
            || cleanupLeaseSeconds > 3600L) {
            throw new IllegalArgumentException(
                "local cleanup claim bounds are invalid"
            );
        }
        return List.copyOf(Objects.requireNonNull(
            transactions.execute(status -> claimReadyInTransaction(
                limit,
                cleanupLeaseSeconds
            )),
            "claimed cleanups"
        ));
    }

    @Override
    public void complete(ClaimedCleanup cleanup) {
        transitionClaimed(cleanup, "COMPLETED", null);
    }

    @Override
    public void retry(ClaimedCleanup cleanup, String failureCode) {
        transitionClaimed(cleanup, "PENDING", failureCode(failureCode));
    }

    @Override
    public void block(ClaimedCleanup cleanup, String failureCode) {
        transitionClaimed(cleanup, "BLOCKED", failureCode(failureCode));
    }

    private List<ClaimedCleanup> claimReadyInTransaction(
        int limit,
        long cleanupLeaseSeconds
    ) {
        List<CleanupRow> candidates = jdbc.query(
            """
            SELECT cleanup.job_id, cleanup.attempt_id,
                   cleanup.attempt_lease_epoch, cleanup.claim_epoch,
                   cleanup.cleanup_node_id_hash,
                   cleanup.cleanup_nonce_hash, cleanup.state
            FROM visualization_bim_lw_local_attempt_cleanup cleanup
            JOIN visualization_bim_lw_attempts attempt
              ON attempt.id = cleanup.attempt_id
             AND attempt.job_id = cleanup.job_id
            WHERE cleanup.cleanup_node_id_hash = :cleanupNodeIdHash
              AND (
                  (cleanup.state = 'PENDING'
                      AND cleanup.available_at <= UTC_TIMESTAMP())
                  OR (cleanup.state = 'LEASED'
                      AND cleanup.lease_until <= UTC_TIMESTAMP())
              )
              AND attempt.status IN (
                  'SUCCEEDED', 'RETRYABLE_FAILED', 'FINAL_FAILED',
                  'OUTCOME_UNKNOWN', 'CANCELED', 'SUPERSEDED'
              )
              AND (attempt.lease_expires_at IS NULL OR attempt.lease_expires_at <= UTC_TIMESTAMP())
            ORDER BY cleanup.available_at, cleanup.attempt_id
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """,
            Map.of(
                "limit", limit,
                "cleanupNodeIdHash", cleanupNodeIdHash
            ),
            (row, index) -> new CleanupRow(
                row.getLong("job_id"),
                row.getLong("attempt_id"),
                row.getLong("attempt_lease_epoch"),
                row.getLong("claim_epoch"),
                row.getString("cleanup_node_id_hash"),
                row.getString("cleanup_nonce_hash"),
                row.getString("state")
            )
        );
        List<ClaimedCleanup> claimed = new ArrayList<>(candidates.size());
        for (CleanupRow candidate : candidates) {
            long nextClaimEpoch = Math.addExact(candidate.claimEpoch(), 1L);
            int updated = jdbc.update(
                """
                UPDATE visualization_bim_lw_local_attempt_cleanup
                SET state = 'LEASED', claim_epoch = :nextClaimEpoch,
                    lease_until = DATE_ADD(UTC_TIMESTAMP(), INTERVAL :leaseSeconds SECOND)
                WHERE attempt_id = :attemptId
                  AND job_id = :jobId
                  AND attempt_lease_epoch = :leaseEpoch
                  AND cleanup_node_id_hash = :cleanupNodeIdHash
                  AND cleanup_nonce_hash = :nonceHash
                  AND claim_epoch = :claimEpoch
                  AND state IN ('PENDING', 'LEASED')
                  AND (
                      state = 'PENDING'
                      OR lease_until <= UTC_TIMESTAMP()
                  )
                """,
                new MapSqlParameterSource()
                    .addValue("nextClaimEpoch", nextClaimEpoch)
                    .addValue("leaseSeconds", cleanupLeaseSeconds)
                    .addValue("attemptId", candidate.attemptId())
                    .addValue("jobId", candidate.jobId())
                    .addValue("leaseEpoch", candidate.leaseEpoch())
                    .addValue(
                        "cleanupNodeIdHash",
                        candidate.nodeIdHash()
                    )
                    .addValue("nonceHash", candidate.nonceHash())
                    .addValue("claimEpoch", candidate.claimEpoch())
            );
            if (updated != 1) {
                throw new IllegalStateException(
                    "BIM-LW local cleanup claim lost its race"
                );
            }
            claimed.add(new ClaimedCleanup(
                candidate.jobId(),
                candidate.attemptId(),
                candidate.leaseEpoch(),
                nextClaimEpoch,
                candidate.nonceHash()
            ));
        }
        return claimed;
    }

    private void transitionClaimed(
        ClaimedCleanup cleanup,
        String targetState,
        String failureCode
    ) {
        ClaimedCleanup safe = Objects.requireNonNull(cleanup, "cleanup");
        MapSqlParameterSource parameters = new MapSqlParameterSource()
            .addValue("jobId", safe.jobId())
            .addValue("attemptId", safe.attemptId())
            .addValue("leaseEpoch", safe.leaseEpoch())
            .addValue("claimEpoch", safe.claimEpoch())
            .addValue("cleanupNodeIdHash", cleanupNodeIdHash)
            .addValue("nonceHash", safe.markerNonceHash())
            .addValue("targetState", targetState)
            .addValue("failureCode", failureCode);
        String timing = "PENDING".equals(targetState)
            ? "available_at = DATE_ADD(UTC_TIMESTAMP(), INTERVAL 60 SECOND), completed_at = NULL,"
            : "available_at = available_at, completed_at = CASE WHEN :targetState = 'COMPLETED' THEN UTC_TIMESTAMP() ELSE NULL END,";
        int updated = jdbc.update(
            "UPDATE visualization_bim_lw_local_attempt_cleanup "
                + "SET state = :targetState, " + timing + " lease_until = NULL, "
                + "retry_count = retry_count + CASE WHEN :targetState = 'PENDING' THEN 1 ELSE 0 END, "
                + "last_error_code = :failureCode "
                + "WHERE attempt_id = :attemptId AND job_id = :jobId "
                + "AND attempt_lease_epoch = :leaseEpoch "
                + "AND cleanup_node_id_hash = :cleanupNodeIdHash "
                + "AND claim_epoch = :claimEpoch "
                + "AND cleanup_nonce_hash = :nonceHash AND state = 'LEASED'",
            parameters
        );
        if (updated != 1) {
            throw new IllegalStateException(
                "BIM-LW local cleanup transition lost its lease"
            );
        }
    }

    private AttemptRow lockAttempt(long attemptId) {
        try {
            return jdbc.queryForObject(
                """
                SELECT job_id, lease_epoch, fencing_token, status,
                       CASE WHEN lease_expires_at > UTC_TIMESTAMP() THEN 1 ELSE 0 END AS lease_live
                FROM visualization_bim_lw_attempts
                WHERE id = :attemptId
                FOR UPDATE
                """,
                Map.of("attemptId", attemptId),
                (row, index) -> new AttemptRow(
                    row.getLong("job_id"),
                    row.getLong("lease_epoch"),
                    row.getString("fencing_token"),
                    row.getString("status"),
                    row.getBoolean("lease_live")
                )
            );
        } catch (EmptyResultDataAccessException missing) {
            throw new IllegalStateException(
                "BIM-LW local cleanup attempt does not exist"
            );
        }
    }

    private CleanupRow lockCleanup(long attemptId) {
        List<CleanupRow> rows = jdbc.query(
            """
            SELECT job_id, attempt_id, attempt_lease_epoch, claim_epoch,
                   cleanup_node_id_hash, cleanup_nonce_hash, state
            FROM visualization_bim_lw_local_attempt_cleanup
            WHERE attempt_id = :attemptId
            FOR UPDATE
            """,
            Map.of("attemptId", attemptId),
            (row, index) -> new CleanupRow(
                row.getLong("job_id"),
                row.getLong("attempt_id"),
                row.getLong("attempt_lease_epoch"),
                row.getLong("claim_epoch"),
                row.getString("cleanup_node_id_hash"),
                row.getString("cleanup_nonce_hash"),
                row.getString("state")
            )
        );
        if (rows.size() > 1) {
            throw new IllegalStateException(
                "BIM-LW local cleanup ledger is ambiguous"
            );
        }
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private void insertCleanup(BimLwV2AttemptClaim claim, String nonceHash) {
        int inserted = jdbc.update(
            """
            INSERT INTO visualization_bim_lw_local_attempt_cleanup (
                job_id, attempt_id, attempt_lease_epoch,
                cleanup_node_id_hash, cleanup_nonce_hash,
                state, available_at, claim_epoch, retry_count
            ) VALUES (
                :jobId, :attemptId, :leaseEpoch,
                :cleanupNodeIdHash, :nonceHash,
                'PENDING', UTC_TIMESTAMP(), 0, 0
            )
            """,
            new MapSqlParameterSource()
                .addValue("jobId", claim.jobId())
                .addValue("attemptId", claim.attemptId())
                .addValue("leaseEpoch", claim.leaseEpoch())
                .addValue("cleanupNodeIdHash", cleanupNodeIdHash)
                .addValue("nonceHash", nonceHash)
        );
        if (inserted != 1) {
            throw new IllegalStateException(
                "BIM-LW local cleanup registration was not inserted"
            );
        }
    }

    private void resetCompletedCleanup(
        BimLwV2AttemptClaim claim,
        String nonceHash,
        CleanupRow existing
    ) {
        int updated = jdbc.update(
            """
            UPDATE visualization_bim_lw_local_attempt_cleanup
            SET job_id = :jobId, attempt_lease_epoch = :leaseEpoch,
                cleanup_node_id_hash = :cleanupNodeIdHash,
                cleanup_nonce_hash = :nonceHash, state = 'PENDING',
                available_at = UTC_TIMESTAMP(), lease_until = NULL,
                claim_epoch = 0, retry_count = 0, last_error_code = NULL,
                completed_at = NULL
            WHERE attempt_id = :attemptId
              AND job_id = :previousJobId
              AND attempt_lease_epoch = :previousLeaseEpoch
              AND cleanup_node_id_hash = :previousNodeIdHash
              AND cleanup_nonce_hash = :previousNonceHash
              AND claim_epoch = :previousClaimEpoch
              AND state = 'COMPLETED'
            """,
            new MapSqlParameterSource()
                .addValue("jobId", claim.jobId())
                .addValue("attemptId", claim.attemptId())
                .addValue("leaseEpoch", claim.leaseEpoch())
                .addValue("cleanupNodeIdHash", cleanupNodeIdHash)
                .addValue("nonceHash", nonceHash)
                .addValue("previousJobId", existing.jobId())
                .addValue("previousLeaseEpoch", existing.leaseEpoch())
                .addValue("previousNodeIdHash", existing.nodeIdHash())
                .addValue("previousNonceHash", existing.nonceHash())
                .addValue("previousClaimEpoch", existing.claimEpoch())
        );
        if (updated != 1) {
            throw new IllegalStateException(
                "BIM-LW local cleanup re-registration lost its race"
            );
        }
    }

    private boolean isCompleted(MapSqlParameterSource parameters) {
        Integer count = jdbc.queryForObject(
            """
            SELECT COUNT(*)
            FROM visualization_bim_lw_local_attempt_cleanup
            WHERE attempt_id = :attemptId AND job_id = :jobId
              AND attempt_lease_epoch = :leaseEpoch
              AND cleanup_node_id_hash = :cleanupNodeIdHash
              AND cleanup_nonce_hash = :nonceHash
              AND state = 'COMPLETED'
            """,
            parameters,
            Integer.class
        );
        return count != null && count == 1;
    }

    private static MapSqlParameterSource registrationParameters(
        Registration registration
    ) {
        return new MapSqlParameterSource()
            .addValue("jobId", registration.jobId())
            .addValue("attemptId", registration.attemptId())
            .addValue("leaseEpoch", registration.leaseEpoch());
    }

    private static BimLwV2AttemptClaim requireClaim(
        BimLwV2AttemptClaim claim
    ) {
        BimLwV2AttemptClaim safe = Objects.requireNonNull(claim, "claim");
        if (
            safe.attemptId() <= 0L
                || safe.jobId() <= 0L
                || safe.leaseEpoch() <= 0L
                || safe.fencingToken() == null
                || !safe.fencingToken().matches("[a-f0-9]{64}")
        ) {
            throw new IllegalArgumentException(
                "local cleanup attempt claim is invalid"
            );
        }
        return safe;
    }

    private static String failureCode(String value) {
        String normalized = Objects.requireNonNull(
            value,
            "failureCode"
        ).trim().toUpperCase(Locale.ROOT);
        if (!FAILURE_CODE.matcher(normalized).matches()) {
            throw new IllegalArgumentException(
                "local cleanup failure code is invalid"
            );
        }
        return normalized;
    }

    private static String newNonce() {
        byte[] nonce = new byte[32];
        NONCES.nextBytes(nonce);
        return HexFormat.of().formatHex(nonce);
    }

    private static String requireSha256(String value, String field) {
        String normalized = Objects.requireNonNull(value, field).trim();
        if (!SHA_256.matcher(normalized).matches()) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return normalized;
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(
                    value.getBytes(StandardCharsets.US_ASCII)
                )
            );
        } catch (Exception impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static boolean constantTimeEquals(String left, String right) {
        if (left == null || right == null) return false;
        return MessageDigest.isEqual(
            left.getBytes(StandardCharsets.US_ASCII),
            right.getBytes(StandardCharsets.US_ASCII)
        );
    }

    private record AttemptRow(
        long jobId,
        long leaseEpoch,
        String fencingToken,
        String status,
        boolean leaseLive
    ) {}

    private record CleanupRow(
        long jobId,
        long attemptId,
        long leaseEpoch,
        long claimEpoch,
        String nodeIdHash,
        String nonceHash,
        String state
    ) {}
}
