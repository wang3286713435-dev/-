package com.zhuoyu.delivery.datasteward.asset.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class DynamicNasSourceBindingPolicyTest {

    private final DynamicNasSourceBindingPolicy policy = new DynamicNasSourceBindingPolicy();

    @Test
    void requiresTwoEqualSizeAndMtimeObservationsForNewContent() {
        assertThat(policy.contentState("NAS_SOURCE", 1, 10L, 20L, null, null))
            .isEqualTo("AWAITING_STABILITY");
        assertThat(policy.contentState("NAS_SOURCE", 2, 10L, 20L, null, null))
            .isEqualTo("NEW_CONTENT_READY");
    }

    @Test
    void resetsStabilityWhenEitherSizeOrMtimeChanges() {
        assertThat(policy.nextStableObservationCount(10L, 20L, 4, 10L, 20L))
            .isEqualTo(5);
        assertThat(policy.nextStableObservationCount(10L, 20L, 4, 11L, 20L))
            .isEqualTo(1);
        assertThat(policy.nextStableObservationCount(10L, 20L, 4, 10L, 21L))
            .isEqualTo(1);
    }

    @Test
    void routesStableNasContentChangesToObjectification() {
        assertThat(policy.contentState("NAS_SOURCE", 1, 11L, 21L, 10L, 20L))
            .isEqualTo("CONTENT_CHANGE_PENDING");
        assertThat(policy.contentState("NAS_SOURCE", 2, 11L, 21L, 10L, 20L))
            .isEqualTo("CONTENT_CHANGE_READY");
    }

    @Test
    void routesPlatformPrimaryNasChangesToGovernance() {
        assertThat(policy.contentState("PLATFORM_PRIMARY", 2, 11L, 21L, 10L, 20L))
            .isEqualTo("EXTERNAL_VERSION_CANDIDATE");
        assertThat(policy.contentState("PLATFORM_PRIMARY", 5, 10L, 20L, 10L, 20L))
            .isEqualTo("IN_SYNC");
    }

    @Test
    void relocationFailsClosedUntilEveryPostScanGatePasses() {
        DynamicNasSourceBindingPolicy.RelocationEvidence eligible =
            new DynamicNasSourceBindingPolicy.RelocationEvidence(
                true, true, 2, true, true, true, true, true, false, false);

        assertThat(policy.canApplyRelocation(eligible)).isTrue();
        assertThat(policy.canApplyRelocation(new DynamicNasSourceBindingPolicy.RelocationEvidence(
            false, true, 2, true, true, true, true, true, false, false))).isFalse();
        assertThat(policy.canApplyRelocation(new DynamicNasSourceBindingPolicy.RelocationEvidence(
            true, false, 2, true, true, true, true, true, false, false))).isFalse();
        assertThat(policy.canApplyRelocation(new DynamicNasSourceBindingPolicy.RelocationEvidence(
            true, true, 1, true, true, true, true, true, false, false))).isFalse();
        assertThat(policy.canApplyRelocation(new DynamicNasSourceBindingPolicy.RelocationEvidence(
            true, true, 2, false, true, true, true, true, false, false))).isFalse();
        assertThat(policy.canApplyRelocation(new DynamicNasSourceBindingPolicy.RelocationEvidence(
            true, true, 2, true, false, true, true, true, false, false))).isFalse();
        assertThat(policy.canApplyRelocation(new DynamicNasSourceBindingPolicy.RelocationEvidence(
            true, true, 2, true, true, false, true, true, false, false))).isFalse();
        assertThat(policy.canApplyRelocation(new DynamicNasSourceBindingPolicy.RelocationEvidence(
            true, true, 2, true, true, true, false, true, false, false))).isFalse();
        assertThat(policy.canApplyRelocation(new DynamicNasSourceBindingPolicy.RelocationEvidence(
            true, true, 2, true, true, true, true, false, false, false))).isFalse();
        assertThat(policy.canApplyRelocation(new DynamicNasSourceBindingPolicy.RelocationEvidence(
            true, true, 2, true, true, true, true, true, true, false))).isFalse();
        assertThat(policy.canApplyRelocation(new DynamicNasSourceBindingPolicy.RelocationEvidence(
            true, true, 2, true, true, true, true, true, false, true))).isFalse();
    }
}
