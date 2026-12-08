package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import com.zhuoyu.delivery.visualization.bimlw.runtime.MacIfcTerminalEvidence;
import com.zhuoyu.delivery.visualization.bimlw.runtime.MacIfcTerminalEvidence.State;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** One fresh, read-only observation of the persisted local IFC claim. */
public final class MacIfcJdbcTerminalStatus implements MacIfcTerminalEvidence.TerminalStatus {
    private static final Pattern FENCE = Pattern.compile("[0-9a-f]{64}");
    private static final String EXACT_TERMINAL = """
        SELECT j.status AS job_status, a.status AS attempt_status
        FROM visualization_bim_lw_jobs j
        JOIN visualization_bim_lw_attempts a ON a.job_id=j.id
        WHERE j.id=:job AND a.id=:attempt AND a.lease_epoch=:epoch
          AND SHA2(a.fencing_token,256)=:fence
          AND j.desired_profile='BIM_VIEW' AND j.package_schema_version=:schema
          AND LOWER(j.source_mime_type)='application/ifc' AND a.provider_id='IFC_OPEN_SOURCE'
          AND a.finished_at IS NOT NULL AND a.lease_owner IS NULL AND a.lease_expires_at IS NULL
          AND NOT EXISTS (
              SELECT 1 FROM visualization_bim_lw_attempts active WHERE active.active_job_id=j.id
          )
          AND NOT EXISTS (
              SELECT 1 FROM visualization_bim_lw_attempts newer
              WHERE newer.job_id=j.id AND newer.attempt_no>a.attempt_no
          )
          AND NOT EXISTS (
              SELECT 1 FROM visualization_bim_worker_attempt_bindings remote_node
              WHERE remote_node.attempt_id=a.id
          )
        """;
    private final NamedParameterJdbcTemplate jdbc;

    public MacIfcJdbcTerminalStatus(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc);
    }

    @Override
    public State read(BimLwV2AttemptClaim claim) {
        if (claim == null || claim.attemptId() <= 0 || claim.jobId() <= 0 || claim.leaseEpoch() <= 0
            || claim.fencingToken() == null || !FENCE.matcher(claim.fencingToken()).matches()
            || TransactionSynchronizationManager.isActualTransactionActive()) return State.NON_TERMINAL;
        var params = Map.of("job", claim.jobId(), "attempt", claim.attemptId(), "epoch", claim.leaseEpoch(),
            "fence", digest(claim.fencingToken()), "schema", BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION);
        try {
            var states = jdbc.query(EXACT_TERMINAL, params, (row, i) ->
                classify(row.getString("job_status"), row.getString("attempt_status")));
            return states.size() == 1 ? states.get(0) : State.NON_TERMINAL;
        } catch (DataAccessException unavailable) {
            return State.NON_TERMINAL;
        }
    }

    static State classify(String job, String attempt) {
        if (job == null || attempt == null) return State.NON_TERMINAL;
        // Superseding a job can leave its already finished attempt in its original terminal state.
        boolean superseded = "SUPERSEDED".equals(job);
        return switch (attempt) {
            case "SUCCEEDED" -> "READY".equals(job) || superseded ? State.SUCCEEDED : State.NON_TERMINAL;
            case "CANCELED", "FINAL_FAILED", "RETRYABLE_FAILED", "SUPERSEDED" ->
                attempt.equals(job) || superseded ? State.TERMINAL_FAILURE : State.NON_TERMINAL;
            default -> State.NON_TERMINAL;
        };
    }

    private static String digest(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(token.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }
}
