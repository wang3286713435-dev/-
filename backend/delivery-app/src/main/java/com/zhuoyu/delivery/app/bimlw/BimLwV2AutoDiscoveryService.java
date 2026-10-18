package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.visualization.bimlw.automation.BimLwV2AutoDiscoveryRepository;
import com.zhuoyu.delivery.visualization.bimlw.automation.BimLwV2AutoDiscoveryRepository.DiscoveryCandidate;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class BimLwV2AutoDiscoveryService {

    private static final Logger log = LoggerFactory.getLogger(
        BimLwV2AutoDiscoveryService.class
    );

    private final BimLwV2AutoDiscoveryProperties properties;
    private final BimLwV2AutomationPolicyService policies;
    private final BimLwV2AutoDiscoveryRepository discovery;
    private final BimLwV2FileSubmissionService submissions;
    private final Supplier<BimLwV2LegacyIfcContentProbe> contentProbe;

    @Autowired
    public BimLwV2AutoDiscoveryService(
        BimLwV2AutoDiscoveryProperties properties,
        BimLwV2AutomationPolicyService policies,
        BimLwV2AutoDiscoveryRepository discovery,
        BimLwV2FileSubmissionService submissions,
        ObjectProvider<BimLwV2LegacyIfcContentProbe> contentProbe
    ) {
        this(
            properties, policies, discovery, submissions,
            Objects.requireNonNull(contentProbe, "contentProbe")::getIfAvailable
        );
    }

    BimLwV2AutoDiscoveryService(
        BimLwV2AutoDiscoveryProperties properties,
        BimLwV2AutomationPolicyService policies,
        BimLwV2AutoDiscoveryRepository discovery,
        BimLwV2FileSubmissionService submissions,
        BimLwV2LegacyIfcContentProbe contentProbe
    ) {
        this(properties, policies, discovery, submissions, () -> contentProbe);
    }

    private BimLwV2AutoDiscoveryService(
        BimLwV2AutoDiscoveryProperties properties,
        BimLwV2AutomationPolicyService policies,
        BimLwV2AutoDiscoveryRepository discovery,
        BimLwV2FileSubmissionService submissions,
        Supplier<BimLwV2LegacyIfcContentProbe> contentProbe
    ) {
        this.properties = properties;
        this.policies = policies;
        this.discovery = discovery;
        this.submissions = submissions;
        this.contentProbe = contentProbe;
    }

    public boolean discover(long projectId, long fileId) {
        if (!properties.isDiscoveryEnabled()
            || !policies.autoSubmissionAllowed(projectId)) {
            return false;
        }
        long actor = properties.requireServiceUserId();
        if (!discovery.activeServiceUser(actor)) {
            throw new IllegalStateException("BIM-LW discovery service user is inactive");
        }
        DiscoveryCandidate candidate = discovery.candidate(projectId, fileId);
        if (candidate == null) {
            return false;
        }
        return submit(actor, candidate);
    }

    public int reconcileProject(long projectId) {
        if (!properties.isDiscoveryEnabled()
            || !policies.autoSubmissionAllowed(projectId)) {
            return 0;
        }
        long actor = properties.requireServiceUserId();
        if (!discovery.activeServiceUser(actor)) {
            throw new IllegalStateException("BIM-LW discovery service user is inactive");
        }
        long cursor = discovery.cursor(projectId);
        var candidates = discovery.candidates(
            projectId, cursor, properties.getPageSize()
        );
        int submitted = 0;
        for (DiscoveryCandidate candidate : candidates) {
            if (submit(actor, candidate)) submitted++;
            discovery.saveCursor(projectId, candidate.fileId());
        }
        if (candidates.size() < properties.getPageSize()) {
            discovery.restartCursor(projectId);
        }
        return submitted;
    }

    public int reconcileAll() {
        if (!properties.isDiscoveryEnabled()) {
            return 0;
        }
        int total = 0;
        for (Long projectId : discovery.enabledProjects()) {
            total += reconcileProject(projectId);
        }
        return total;
    }

    private boolean submit(long actor, DiscoveryCandidate candidate) {
        String eventKey = eventKey(candidate);
        if (!discovery.begin(eventKey, candidate)) {
            return false;
        }
        try {
            if (candidate.legacyMime()) {
                requireContentProbe().requireIfc(
                    eventKey,
                    new BimLwV2LegacyIfcContentProbe.ProbeSource(
                        discovery.eventId(eventKey),
                        candidate.projectId(), candidate.fileId(),
                        candidate.revisionId(), candidate.revisionObjectId(),
                        candidate.objectVersionId(), candidate.checksum(),
                        candidate.sizeBytes()
                    )
                );
            }
            var result = submissions.submitAutomaticExact(
                actor,
                new BimLwV2FileSubmissionService.ExpectedSubmissionSource(
                    candidate.projectId(), candidate.fileId(),
                    candidate.revisionId(), candidate.revisionObjectId(),
                    candidate.objectVersionId(), candidate.checksum(),
                    candidate.sizeBytes()
                )
            );
            discovery.complete(eventKey, result.jobId());
            return true;
        } catch (RuntimeException failure) {
            discovery.fail(eventKey, reasonCode(failure));
            log.warn(
                "BIM-LW auto discovery failed projectId={} fileId={} traceReason={}",
                candidate.projectId(), candidate.fileId(), reasonCode(failure)
            );
            return false;
        }
    }

    private BimLwV2LegacyIfcContentProbe requireContentProbe() {
        BimLwV2LegacyIfcContentProbe probe = contentProbe.get();
        if (probe == null) {
            throw new com.zhuoyu.delivery.shared.exception.BusinessException(
                "BIM_LW_SOURCE_PROBE_UNAVAILABLE",
                "IFC 文件内容校验能力未就绪",
                org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE
            );
        }
        return probe;
    }

    private static String eventKey(DiscoveryCandidate candidate) {
        String canonical = "bim-lw-auto-v2|%d|%d|%d|%d|%d|%s|%d".formatted(
            candidate.projectId(), candidate.fileId(), candidate.revisionId(),
            candidate.revisionObjectId(), candidate.objectVersionId(),
            candidate.checksum(), candidate.sizeBytes()
        );
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static String reasonCode(RuntimeException failure) {
        if (failure instanceof com.zhuoyu.delivery.shared.exception.BusinessException business
            && business.getCode() != null
            && business.getCode().matches("[A-Z0-9_]{3,64}")) {
            return business.getCode();
        }
        return "BIM_LW_AUTO_DISCOVERY_FAILED";
    }
}
