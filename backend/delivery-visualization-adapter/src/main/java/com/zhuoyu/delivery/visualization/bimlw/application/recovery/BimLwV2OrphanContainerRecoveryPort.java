package com.zhuoyu.delivery.visualization.bimlw.application.recovery;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/** Exact daemon recovery gate which must pass before an attempt root is removed. */
public interface BimLwV2OrphanContainerRecoveryPort {

    RecoveryDecision recoverAndDelete(
        RecoveryRequest request,
        SafeDeletion deletion
    ) throws IOException;

    @FunctionalInterface
    interface SafeDeletion {
        void delete() throws IOException;
    }

    record RecoveryRequest(Path attemptRoot, String markerNonceHash) {
        private static final Pattern SHA_256 = Pattern.compile("[a-f0-9]{64}");

        public RecoveryRequest {
            attemptRoot = Objects.requireNonNull(
                attemptRoot,
                "attemptRoot"
            ).toAbsolutePath().normalize();
            markerNonceHash = Objects.requireNonNull(
                markerNonceHash,
                "markerNonceHash"
            ).trim().toLowerCase(Locale.ROOT);
            if (
                !attemptRoot.isAbsolute()
                    || !SHA_256.matcher(markerNonceHash).matches()
            ) {
                throw new IllegalArgumentException(
                    "orphan container recovery request is invalid"
                );
            }
        }
    }

    enum Disposition {
        SAFE,
        RETRY,
        BLOCK
    }

    record RecoveryDecision(Disposition disposition, String failureCode) {
        private static final Pattern FAILURE_CODE = Pattern.compile(
            "BIM_LW_[A-Z0-9_]{1,96}"
        );

        public RecoveryDecision {
            disposition = Objects.requireNonNull(
                disposition,
                "disposition"
            );
            failureCode = Objects.requireNonNull(
                failureCode,
                "failureCode"
            );
            if (
                disposition == Disposition.SAFE
                    ? !failureCode.isEmpty()
                    : !FAILURE_CODE.matcher(failureCode).matches()
            ) {
                throw new IllegalArgumentException(
                    "orphan container recovery decision is invalid"
                );
            }
        }

        public static RecoveryDecision safe() {
            return new RecoveryDecision(Disposition.SAFE, "");
        }

        public static RecoveryDecision retry(String failureCode) {
            return new RecoveryDecision(Disposition.RETRY, failureCode);
        }

        public static RecoveryDecision block(String failureCode) {
            return new RecoveryDecision(Disposition.BLOCK, failureCode);
        }

        public boolean safeToDelete() {
            return disposition == Disposition.SAFE;
        }
    }
}
