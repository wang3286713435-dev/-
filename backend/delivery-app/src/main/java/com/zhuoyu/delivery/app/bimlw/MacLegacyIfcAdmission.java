package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.app.bimlw.BimLwV2FileSubmissionService.ExpectedSubmissionSource;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.datasteward.storage.port.ExactSourceBinding;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwMacManualRoute;
import com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Decision;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@ConditionalOnProperty(name = "delivery.bim-lw.mac-manual-route.legacy-plain-ifc-enabled", havingValue = "true")
class MacLegacyIfcAdmission {
    private final BimLwMacManualRoute route;
    private final StorageService storage;
    private final MacLegacyIfcAdmissionStore store;
    private final BimLwV2FileSubmissionService submissions;
    private final TransactionTemplate transaction;

    MacLegacyIfcAdmission(BimLwMacManualRoute route, StorageService storage,
        NamedParameterJdbcTemplate jdbc, BimLwV2FileSubmissionService submissions, PlatformTransactionManager tx) {
        this.route = route;
        this.storage = storage;
        this.store = new MacLegacyIfcAdmissionStore(jdbc);
        this.submissions = submissions;
        this.transaction = new TransactionTemplate(tx);
    }

    boolean eligible(long userId, ExpectedSubmissionSource source, long storageId) {
        return route.legacyCandidate(userId, source.policySource(), false)
            .filter(pin -> pin.storageObjectId() == storageId).isPresent();
    }

    void submit(long userId, ExpectedSubmissionSource source, long storageId) {
        submit(userId, source, storageId, "text/plain");
    }

    void submit(long userId, ExpectedSubmissionSource source, long storageId, String expectedMime) {
        var pin = route.legacyCandidate(userId, source.policySource(), false)
            .filter(candidate -> candidate.storageObjectId() == storageId).orElseThrow(MacLegacyIfcAdmission::changed);
        var binding = new ExactSourceBinding(source.projectId(), source.fileId(), source.revisionId(),
            source.sourceRevisionObjectId(), source.sourceObjectVersionId(), storageId, pin.physicalVersion(),
            source.sourceChecksum(), source.sourceSizeBytes(), expectedMime, "IFC");
        var proof = MacLegacyIfcAdmissionStore.qualify(binding, storage.readPinnedLegacyIfcPrefix(binding));
        transaction.executeWithoutResult(status -> {
            var recheck = route.legacyCandidate(userId, source.policySource(), true);
            if (recheck.isPresent() ? !recheck.get().equals(pin)
                : route.assess(userId, source.policySource(), true).decision() != Decision.ALLOWED) {
                throw changed();
            }
            // The canonical recheck above can be a concurrent identical commit. The store only
            // accepts that case with its exact existing receipt; unrelated normalization fails.
            store.normalize(userId, proof);
            submissions.submitQualifiedMacLegacy(userId, source);
        });
    }

    private static BusinessException changed() {
        return new BusinessException("BIM_LW_SOURCE_CHANGED", "所选 IFC 版本已变化或当前不具备准入条件", HttpStatus.CONFLICT);
    }
}
