package com.zhuoyu.delivery.datasteward.storage;

import java.util.Set;

final class StorageObjectificationAutopilotPolicy {

    private static final Set<String> BLOCKED_SOURCE_STATES = Set.of(
        "SOURCE_UNREADABLE",
        "SOURCE_MISSING_PENDING",
        "SOURCE_MISSING_CONFIRMED",
        "SOURCE_RELOCATED_CANDIDATE",
        "SOURCE_RETIRED"
    );

    CandidateDecision evaluate(CandidateFacts facts) {
        if (!facts.ledgerActive()) {
            return blocked("LEDGER_INACTIVE");
        }
        if (!facts.projectActive()) {
            return blocked("PROJECT_ARCHIVED");
        }
        if (!"SOURCE_ACTIVE".equals(facts.sourceState())
            || BLOCKED_SOURCE_STATES.contains(facts.sourceState())) {
            return blocked("SOURCE_NOT_ACTIVE");
        }
        if (!facts.nasOnly() && !facts.sourceRefreshAllowed()) {
            return blocked("NOT_NAS_ONLY");
        }
        if (facts.activeObjectVersion() && !facts.sourceRefreshAllowed()) {
            return blocked("ACTIVE_OBJECT_VERSION_EXISTS");
        }
        if (facts.terminalGovernanceFailure()) {
            return blocked("TERMINAL_GOVERNANCE_FAILURE");
        }
        if (facts.ambiguousGovernanceItem()) {
            return blocked("AMBIGUOUS_GOVERNANCE_ITEM");
        }
        if (!facts.completeMappingScanEvidence()) {
            return blocked("SCAN_EVIDENCE_INCOMPLETE");
        }
        if (!facts.sourceStateGateApplied()) {
            return blocked("SOURCE_STATE_GATE_NOT_APPLIED");
        }
        if (!facts.stableScanEvidence()) {
            return blocked("SCAN_EVIDENCE_UNSTABLE");
        }
        if (facts.sizeBytes() < 0 || facts.sizeBytes() > facts.maxFileSizeBytes()) {
            return blocked("FILE_SIZE_LIMIT_EXCEEDED");
        }
        return new CandidateDecision(true, "AUTO_ENQUEUE_ELIGIBLE");
    }

    private CandidateDecision blocked(String reason) {
        return new CandidateDecision(false, reason);
    }

    record CandidateFacts(
        boolean ledgerActive,
        boolean projectActive,
        String sourceState,
        boolean nasOnly,
        boolean activeObjectVersion,
        boolean sourceRefreshAllowed,
        boolean terminalGovernanceFailure,
        boolean ambiguousGovernanceItem,
        boolean stableScanEvidence,
        boolean completeMappingScanEvidence,
        boolean sourceStateGateApplied,
        long sizeBytes,
        long maxFileSizeBytes
    ) {
    }

    record CandidateDecision(boolean eligible, String reason) {
    }
}
