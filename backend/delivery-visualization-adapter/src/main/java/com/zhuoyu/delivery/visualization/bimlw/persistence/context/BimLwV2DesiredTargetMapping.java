package com.zhuoyu.delivery.visualization.bimlw.persistence.context;

import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * Maps the V68 job-owned desired target and the attempt-owned execution target independently.
 * Providers may fall back between attempts, but they may not change the desired build,
 * converter, or configuration identity.
 */
final class BimLwV2DesiredTargetMapping {

    private BimLwV2DesiredTargetMapping() {
    }

    static String selectColumns() {
        return """
            job.desired_worker_build_id AS desired_worker_build_id,
            job.desired_converter_version AS desired_converter_version,
            job.desired_config_hash AS desired_config_digest,
            attempt.provider_version AS attempt_provider_version,
            attempt.worker_build_id AS attempt_worker_build_id,
            attempt.converter_version AS attempt_converter_version,
            attempt.config_digest AS attempt_config_digest
            """;
    }

    static BimLwV2DesiredTarget mapDesired(ResultSet row) throws SQLException {
        return new BimLwV2DesiredTarget(
            row.getString("desired_worker_build_id"),
            row.getString("desired_converter_version"),
            row.getString("desired_config_digest"),
            row.getString("attempt_provider_version")
        );
    }

    static BimLwV2DesiredTarget mapAttempt(ResultSet row) throws SQLException {
        return new BimLwV2DesiredTarget(
            row.getString("attempt_worker_build_id"),
            row.getString("attempt_converter_version"),
            row.getString("attempt_config_digest"),
            row.getString("attempt_provider_version")
        );
    }
}
