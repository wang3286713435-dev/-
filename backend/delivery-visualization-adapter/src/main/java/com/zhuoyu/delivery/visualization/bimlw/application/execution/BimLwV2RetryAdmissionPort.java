package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Server-authoritative rollout admission for one exact provider-neutral target.
 * Implementations must lock and evaluate inside the caller's database
 * transaction.
 */
@FunctionalInterface
public interface BimLwV2RetryAdmissionPort {

    AdmissionSnapshot lockAndEvaluate(
        RetryTarget target,
        AdmissionFence expectedFence
    );

    default AdmissionSnapshot lockAndEvaluate(RetryTarget target) {
        return lockAndEvaluate(target, null);
    }

    enum AdmissionDecision {
        ADMITTED,
        NOT_IN_COHORT,
        ROLLOUT_PAUSED,
        PROJECT_NOT_ALLOWED,
        SCOPE_MISMATCH,
        TARGET_MISMATCH,
        STALE_FENCE
    }

    record AdmissionFence(
        long cohortId,
        long cohortVersion,
        long cohortRowVersion,
        long projectRowVersion,
        long admissionId,
        long admissionRowVersion
    ) {

        public AdmissionFence {
            if (
                cohortId <= 0L
                || cohortVersion <= 0L
                || cohortRowVersion < 0L
                || projectRowVersion < 0L
                || admissionId <= 0L
                || admissionRowVersion < 0L
            ) {
                throw new IllegalArgumentException(
                    "BIM-LW rollout admission fence is invalid"
                );
            }
        }
    }

    record AdmissionSnapshot(
        AdmissionDecision decision,
        AdmissionFence fence
    ) {

        public AdmissionSnapshot {
            decision = Objects.requireNonNull(decision, "decision");
            if (decision == AdmissionDecision.ADMITTED && fence == null) {
                throw new IllegalArgumentException(
                    "An admitted BIM-LW target requires a fence"
                );
            }
        }

        public static AdmissionSnapshot rejected(AdmissionDecision decision) {
            if (decision == AdmissionDecision.ADMITTED) {
                throw new IllegalArgumentException(
                    "Use an admitted snapshot with a fence"
                );
            }
            return new AdmissionSnapshot(decision, null);
        }
    }

    record RetryTarget(
        long jobId,
        long targetGeneration,
        long projectId,
        long modelId,
        long fileId,
        long revisionId,
        long sourceRevisionObjectId,
        long sourceObjectVersionId,
        String desiredProfile,
        String packageSchemaVersion,
        String desiredWorkerBuildId,
        String desiredConverterVersion,
        String desiredConfigHash
    ) {

        private static final Pattern SHA_256 = Pattern.compile("[0-9a-f]{64}");

        public RetryTarget {
            if (
                jobId <= 0L
                || targetGeneration <= 0L
                || projectId <= 0L
                || modelId <= 0L
                || fileId <= 0L
                || revisionId <= 0L
                || sourceRevisionObjectId <= 0L
                || sourceObjectVersionId <= 0L
                || !"BIM_VIEW".equals(desiredProfile)
            ) {
                throw new IllegalArgumentException(
                    "BIM-LW retry admission target is invalid"
                );
            }
            packageSchemaVersion = requiredText(
                packageSchemaVersion,
                64,
                "packageSchemaVersion"
            );
            desiredWorkerBuildId = requiredText(
                desiredWorkerBuildId,
                128,
                "desiredWorkerBuildId"
            );
            desiredConverterVersion = requiredText(
                desiredConverterVersion,
                128,
                "desiredConverterVersion"
            );
            if (
                desiredConfigHash == null
                || !SHA_256.matcher(desiredConfigHash).matches()
            ) {
                throw new IllegalArgumentException(
                    "BIM-LW desiredConfigHash must be lowercase SHA-256"
                );
            }
        }

        private static String requiredText(
            String value,
            int maxLength,
            String name
        ) {
            String safe = value == null ? "" : value.trim();
            if (safe.isEmpty() || safe.length() > maxLength) {
                throw new IllegalArgumentException(
                    "BIM-LW " + name + " is invalid"
                );
            }
            return safe;
        }
    }
}
