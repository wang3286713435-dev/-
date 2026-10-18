package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.datasteward.storage.StorageService;
import java.util.Objects;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs BIM-LW artifact compensation only while the BIM-LW worker is explicitly enabled.
 *
 * <p>The storage service deliberately owns no scheduler of its own. This keeps a normal
 * application start with the worker disabled from touching the BIM-LW artifact ledger or
 * MinIO.</p>
 */
@Component
@ConditionalOnProperty(
    prefix = "delivery.bim-lw.activation",
    name = "worker",
    havingValue = "true",
    matchIfMissing = false
)
public class BimLwV2ArtifactWriteRecoveryScheduler {

    private final StorageService storageService;

    public BimLwV2ArtifactWriteRecoveryScheduler(
        StorageService storageService
    ) {
        this.storageService = Objects.requireNonNull(
            storageService,
            "storageService"
        );
    }

    @Scheduled(
        initialDelayString =
            "${delivery.storage.bim-artifact-recovery-initial-delay-ms:60000}",
        fixedDelayString =
            "${delivery.storage.bim-artifact-recovery-interval-ms:60000}"
    )
    public void reconcile() {
        storageService.reconcileStaleVerifiedBimArtifactWrites();
    }
}
