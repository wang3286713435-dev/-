package com.zhuoyu.delivery.visualization.bimlw.transfer.persistence;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/** MySQL lookup used by the mTLS boundary; invalid or revoked identities fail closed. */
public final class JdbcBimWorkerNodeCertificateRepository
    implements BimWorkerNodeCertificateRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcBimWorkerNodeCertificateRepository(
        NamedParameterJdbcTemplate jdbc
    ) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    @Override
    public Optional<ActiveNodeCertificate> resolveActiveNodeByFingerprint(
        String sha256Fingerprint,
        Instant authenticatedAt
    ) {
        String fingerprint = normalizeFingerprint(sha256Fingerprint);
        Instant checkedAt = Objects.requireNonNull(
            authenticatedAt,
            "authenticatedAt"
        );
        List<ActiveNodeCertificate> rows = jdbc.query(
            """
            SELECT certificate.id AS certificate_id,
                   node.id AS node_id,
                   node.node_handle,
                   node.max_concurrency
            FROM visualization_bim_worker_node_certificates certificate
            JOIN visualization_bim_worker_nodes node
              ON node.id = certificate.node_id
            WHERE certificate.certificate_fingerprint_sha256 = :fingerprint
              AND certificate.state = 'ACTIVE'
              AND certificate.retired_at IS NULL
              AND certificate.revoked_at IS NULL
              AND certificate.activated_at <= :authenticatedAt
              AND certificate.valid_from <= :authenticatedAt
              AND certificate.valid_until > :authenticatedAt
              AND node.status IN ('ACTIVE', 'PAUSED')
              AND node.revoked_at IS NULL
            """,
            Map.of(
                "fingerprint", fingerprint,
                "authenticatedAt", checkedAt
            ),
            (result, rowNumber) -> new ActiveNodeCertificate(
                result.getLong("certificate_id"),
                result.getLong("node_id"),
                result.getString("node_handle"),
                result.getInt("max_concurrency")
            )
        );
        if (rows.size() > 1) {
            throw new IllegalStateException(
                "certificate fingerprint resolved to multiple worker nodes"
            );
        }
        return rows.stream().findFirst();
    }

    private static String normalizeFingerprint(String value) {
        String normalized = Objects.requireNonNull(value, "sha256Fingerprint")
            .trim()
            .replace(":", "")
            .toLowerCase(Locale.ROOT);
        if (!normalized.matches("^[0-9a-f]{64}$")) {
            throw new IllegalArgumentException(
                "certificate fingerprint must be SHA-256 hex"
            );
        }
        return normalized;
    }
}
