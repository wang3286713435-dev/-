package com.zhuoyu.delivery.datasteward.storage.port;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class InProcessExactSourceGrantAuthorityTest {

    private static final Instant NOW = Instant.parse("2026-08-05T12:00:00Z");
    private static final ExactSourceBinding BINDING = new ExactSourceBinding(
        503L,
        3813L,
        9001L,
        9101L,
        3026L,
        4026L,
        "physical-v1",
        "a".repeat(64),
        1024L,
        "application/x-step",
        "IFC"
    );
    private static final ExactSourceExecutionScope SCOPE =
        new ExactSourceExecutionScope(
            7001L,
            6001L,
            3L,
            "b".repeat(64),
            "bim-lw-v2-source-materialization"
        );
    private static final ExactSourceGrantRequest REQUEST =
        new ExactSourceGrantRequest(BINDING, SCOPE);

    @Test
    void exactSourceBindingIncludesImmutablePhysicalObjectIdentity() {
        assertThat(java.util.Arrays.stream(
            ExactSourceBinding.class.getRecordComponents()
        ).map(java.lang.reflect.RecordComponent::getName))
            .containsSubsequence(
                "sourceObjectVersionId",
                "storageObjectId",
                "physicalObjectVersionId"
            );
        assertThat(java.util.Arrays.stream(
            ExactSourceGrant.class.getDeclaredMethods()
        ).map(java.lang.reflect.Method::getName))
            .contains("storageObjectId", "physicalObjectVersionId");
    }

    @Test
    void issuesACompleteShortLivedGrantWithoutPrintableTicketMaterial() {
        InProcessExactSourceGrantAuthority authority =
            new InProcessExactSourceGrantAuthority(
                "candidate-secret-that-is-at-least-32b".getBytes(),
                Clock.fixed(NOW, ZoneOffset.UTC),
                Duration.ofMinutes(2)
            );

        ExactSourceGrant grant = authority.issue(REQUEST);

        assertThat(grant.projectId()).isEqualTo(503L);
        assertThat(grant.fileId()).isEqualTo(3813L);
        assertThat(grant.revisionId()).isEqualTo(9001L);
        assertThat(grant.sourceRevisionObjectId()).isEqualTo(9101L);
        assertThat(grant.sourceObjectVersionId()).isEqualTo(3026L);
        assertThat(grant.checksum()).isEqualTo("a".repeat(64));
        assertThat(grant.sizeBytes()).isEqualTo(1024L);
        assertThat(grant.mimeType()).isEqualTo("application/x-step");
        assertThat(grant.sourceFormat()).isEqualTo("IFC");
        assertThat(grant.issuedAt()).isEqualTo(NOW);
        assertThat(grant.expiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(2)));

        String rawTicket = grant.ticket().encodedForValidation();
        assertThat(rawTicket).isNotBlank();
        assertThat(grant.ticket().toString())
            .contains("<redacted>")
            .doesNotContain(rawTicket);
        assertThat(grant.toString())
            .contains("<redacted>")
            .doesNotContain(rawTicket, grant.checksum(), grant.mimeType());
    }

    @Test
    void createsIndependentProcessLocalCapabilityPairs() {
        ExactSourceGrantCapabilities.Pair first =
            ExactSourceGrantCapabilities.create(Duration.ofMinutes(30));
        ExactSourceGrantCapabilities.Pair second =
            ExactSourceGrantCapabilities.create(Duration.ofMinutes(30));
        ExactSourceGrant grant = first.issuer().issue(REQUEST);

        assertThat(first.issuer()).isNotSameAs(second.issuer());
        assertThat(first.validator()).isNotSameAs(second.validator());
        assertThat(first.toString()).contains("<redacted>");
        assertThatThrownBy(() -> second.validator().validateDescribe(grant))
            .isInstanceOfSatisfying(
                ExactSourceGrantRejectedException.class,
                error -> assertThat(error.code())
                    .isEqualTo("OBJECTIFIED_SOURCE_GRANT_INVALID")
            );
    }

    @Test
    void rejectsAnExpiredGrantBeforeDescription() {
        MutableClock clock = new MutableClock(NOW);
        InProcessExactSourceGrantAuthority authority =
            new InProcessExactSourceGrantAuthority(
                "candidate-secret-that-is-at-least-32b".getBytes(),
                clock,
                Duration.ofSeconds(30)
            );
        ExactSourceGrant grant = authority.issue(REQUEST);
        clock.set(NOW.plusSeconds(30));

        assertThatThrownBy(() -> authority.validateDescribe(grant))
            .isInstanceOfSatisfying(
                ExactSourceGrantRejectedException.class,
                error -> assertThat(error.code())
                    .isEqualTo("OBJECTIFIED_SOURCE_GRANT_EXPIRED")
            );
    }

    @Test
    void rejectsCrossProjectTamperingAgainstTheHmacBinding() {
        InProcessExactSourceGrantAuthority authority =
            new InProcessExactSourceGrantAuthority(
                "candidate-secret-that-is-at-least-32b".getBytes(),
                Clock.fixed(NOW, ZoneOffset.UTC),
                Duration.ofMinutes(2)
            );
        ExactSourceGrant issued = authority.issue(REQUEST);
        ExactSourceGrant tampered = new ExactSourceGrant(
            new ExactSourceGrantRequest(
                new ExactSourceBinding(
                    504L,
                    BINDING.fileId(),
                    BINDING.revisionId(),
                    BINDING.sourceRevisionObjectId(),
                    BINDING.sourceObjectVersionId(),
                    BINDING.storageObjectId(),
                    BINDING.physicalObjectVersionId(),
                    BINDING.checksum(),
                    BINDING.sizeBytes(),
                    BINDING.mimeType(),
                    BINDING.sourceFormat()
                ),
                SCOPE
            ),
            issued.ticket(),
            issued.issuedAt(),
            issued.expiresAt()
        );

        assertThatThrownBy(() -> authority.validateDescribe(tampered))
            .isInstanceOfSatisfying(
                ExactSourceGrantRejectedException.class,
                error -> assertThat(error.code())
                    .isEqualTo("OBJECTIFIED_SOURCE_GRANT_INVALID")
            );
    }

    @Test
    void rejectsPhysicalObjectIdentityTamperingAgainstTheHmacBinding() {
        InProcessExactSourceGrantAuthority authority =
            new InProcessExactSourceGrantAuthority(
                "candidate-secret-that-is-at-least-32b".getBytes(),
                Clock.fixed(NOW, ZoneOffset.UTC),
                Duration.ofMinutes(2)
            );
        ExactSourceGrant issued = authority.issue(REQUEST);

        for (ExactSourceBinding tamperedBinding : java.util.List.of(
            new ExactSourceBinding(
                BINDING.projectId(),
                BINDING.fileId(),
                BINDING.revisionId(),
                BINDING.sourceRevisionObjectId(),
                BINDING.sourceObjectVersionId(),
                BINDING.storageObjectId() + 1L,
                BINDING.physicalObjectVersionId(),
                BINDING.checksum(),
                BINDING.sizeBytes(),
                BINDING.mimeType(),
                BINDING.sourceFormat()
            ),
            new ExactSourceBinding(
                BINDING.projectId(),
                BINDING.fileId(),
                BINDING.revisionId(),
                BINDING.sourceRevisionObjectId(),
                BINDING.sourceObjectVersionId(),
                BINDING.storageObjectId(),
                "physical-v2",
                BINDING.checksum(),
                BINDING.sizeBytes(),
                BINDING.mimeType(),
                BINDING.sourceFormat()
            )
        )) {
            ExactSourceGrant tampered = new ExactSourceGrant(
                new ExactSourceGrantRequest(tamperedBinding, SCOPE),
                issued.ticket(),
                issued.issuedAt(),
                issued.expiresAt()
            );
            assertThatThrownBy(() -> authority.validateDescribe(tampered))
                .isInstanceOfSatisfying(
                    ExactSourceGrantRejectedException.class,
                    error -> assertThat(error.code())
                        .isEqualTo("OBJECTIFIED_SOURCE_GRANT_INVALID")
                );
        }
    }

    @Test
    void rejectsEveryOwnedExecutionScopeTamperAgainstTheHmacBinding() {
        InProcessExactSourceGrantAuthority authority =
            new InProcessExactSourceGrantAuthority(
                "candidate-secret-that-is-at-least-32b".getBytes(),
                Clock.fixed(NOW, ZoneOffset.UTC),
                Duration.ofMinutes(30)
            );
        ExactSourceGrant issued = authority.issue(REQUEST);
        for (ExactSourceExecutionScope scope : java.util.List.of(
            new ExactSourceExecutionScope(
                SCOPE.attemptId() + 1L,
                SCOPE.jobId(),
                SCOPE.leaseEpoch(),
                SCOPE.fencingTokenDigest(),
                SCOPE.audience()
            ),
            new ExactSourceExecutionScope(
                SCOPE.attemptId(),
                SCOPE.jobId() + 1L,
                SCOPE.leaseEpoch(),
                SCOPE.fencingTokenDigest(),
                SCOPE.audience()
            ),
            new ExactSourceExecutionScope(
                SCOPE.attemptId(),
                SCOPE.jobId(),
                SCOPE.leaseEpoch() + 1L,
                SCOPE.fencingTokenDigest(),
                SCOPE.audience()
            ),
            new ExactSourceExecutionScope(
                SCOPE.attemptId(),
                SCOPE.jobId(),
                SCOPE.leaseEpoch(),
                "c".repeat(64),
                SCOPE.audience()
            ),
            new ExactSourceExecutionScope(
                SCOPE.attemptId(),
                SCOPE.jobId(),
                SCOPE.leaseEpoch(),
                SCOPE.fencingTokenDigest(),
                "different-audience"
            )
        )) {
            ExactSourceGrant tampered = new ExactSourceGrant(
                new ExactSourceGrantRequest(BINDING, scope),
                issued.ticket(),
                issued.issuedAt(),
                issued.expiresAt()
            );
            assertThatThrownBy(() -> authority.validateDescribe(tampered))
                .isInstanceOfSatisfying(
                    ExactSourceGrantRejectedException.class,
                    error -> assertThat(error.code())
                        .isEqualTo("OBJECTIFIED_SOURCE_GRANT_INVALID")
                );
        }
    }

    @Test
    void consumesTheGrantDescriptionExactlyOnce() {
        InProcessExactSourceGrantAuthority authority =
            new InProcessExactSourceGrantAuthority(
                "candidate-secret-that-is-at-least-32b".getBytes(),
                Clock.fixed(NOW, ZoneOffset.UTC),
                Duration.ofMinutes(2)
            );
        ExactSourceGrant grant = authority.issue(REQUEST);

        authority.validateDescribe(grant);

        assertThatThrownBy(() -> authority.validateDescribe(grant))
            .isInstanceOfSatisfying(
                ExactSourceGrantRejectedException.class,
                error -> assertThat(error.code())
                    .isEqualTo("OBJECTIFIED_SOURCE_GRANT_REPLAYED")
            );
    }

    @Test
    void consumesOneSequentialRangeStreamAndRejectsReplay() {
        InProcessExactSourceGrantAuthority authority =
            new InProcessExactSourceGrantAuthority(
                "candidate-secret-that-is-at-least-32b".getBytes(),
                Clock.fixed(NOW, ZoneOffset.UTC),
                Duration.ofMinutes(2)
            );
        ExactSourceGrant grant = authority.issue(REQUEST);
        authority.validateDescribe(grant);

        authority.validateRange(grant, 0L, 512L);
        authority.validateRange(grant, 512L, 512L);

        assertThatThrownBy(() -> authority.validateRange(grant, 0L, 512L))
            .isInstanceOfSatisfying(
                ExactSourceGrantRejectedException.class,
                error -> assertThat(error.code())
                    .isEqualTo("OBJECTIFIED_SOURCE_GRANT_REPLAYED")
            );
    }

    @Test
    void refusesRangeReadsBeforeTheGrantIsActivatedByDescribe() {
        InProcessExactSourceGrantAuthority authority =
            new InProcessExactSourceGrantAuthority(
                "candidate-secret-that-is-at-least-32b".getBytes(),
                Clock.fixed(NOW, ZoneOffset.UTC),
                Duration.ofMinutes(2)
            );
        ExactSourceGrant grant = authority.issue(REQUEST);

        assertThatThrownBy(() -> authority.validateRange(grant, 0L, 512L))
            .isInstanceOfSatisfying(
                ExactSourceGrantRejectedException.class,
                error -> assertThat(error.code())
                    .isEqualTo("OBJECTIFIED_SOURCE_GRANT_NOT_ACTIVATED")
            );
    }

    @Test
    void rejectsAndInvalidatesANonZeroFirstRange() {
        InProcessExactSourceGrantAuthority authority =
            new InProcessExactSourceGrantAuthority(
                "candidate-secret-that-is-at-least-32b".getBytes(),
                Clock.fixed(NOW, ZoneOffset.UTC),
                Duration.ofMinutes(2)
            );
        ExactSourceGrant grant = authority.issue(REQUEST);
        authority.validateDescribe(grant);

        assertThatThrownBy(() -> authority.authorizeRange(
            grant,
            512L,
            512L
        )).isInstanceOfSatisfying(
            ExactSourceGrantRejectedException.class,
            error -> assertThat(error.code())
                .isEqualTo("OBJECTIFIED_SOURCE_GRANT_SEQUENCE_INVALID")
        );

        assertThatThrownBy(() -> authority.authorizeRange(
            grant,
            0L,
            512L
        )).isInstanceOfSatisfying(
            ExactSourceGrantRejectedException.class,
            error -> assertThat(error.code())
                .isEqualTo("OBJECTIFIED_SOURCE_GRANT_INVALIDATED")
        );
    }

    @Test
    void evictsExpiredReplayEntriesWhenIssuingTheNextGrant() {
        MutableClock clock = new MutableClock(NOW);
        InProcessExactSourceGrantAuthority authority =
            new InProcessExactSourceGrantAuthority(
                "candidate-secret-that-is-at-least-32b".getBytes(),
                clock,
                Duration.ofSeconds(30)
            );
        for (int index = 0; index < 100; index++) {
            authority.issue(REQUEST);
        }
        assertThat(authority.trackedGrantCount()).isEqualTo(100);

        clock.set(NOW.plusSeconds(31));
        authority.issue(REQUEST);

        assertThat(authority.trackedGrantCount()).isEqualTo(1);
    }

    @Test
    void failsClosedAtTheConfiguredReplayCacheCapacity() {
        InProcessExactSourceGrantAuthority authority =
            new InProcessExactSourceGrantAuthority(
                "candidate-secret-that-is-at-least-32b".getBytes(),
                Clock.fixed(NOW, ZoneOffset.UTC),
                Duration.ofMinutes(2),
                2
            );
        authority.issue(REQUEST);
        authority.issue(REQUEST);

        assertThatThrownBy(() -> authority.issue(REQUEST))
            .isInstanceOfSatisfying(
                ExactSourceGrantRejectedException.class,
                error -> assertThat(error.code())
                    .isEqualTo(
                        "OBJECTIFIED_SOURCE_GRANT_CAPACITY_EXHAUSTED"
                    )
            );
    }

    @Test
    void anUncompletedRangePermanentlyInvalidatesThatGrant() {
        InProcessExactSourceGrantAuthority authority =
            new InProcessExactSourceGrantAuthority(
                "candidate-secret-that-is-at-least-32b".getBytes(),
                Clock.fixed(NOW, ZoneOffset.UTC),
                Duration.ofMinutes(2)
            );
        ExactSourceGrant grant = authority.issue(REQUEST);
        authority.validateDescribe(grant);

        ExactSourceRangePermit permit = authority.authorizeRange(
            grant,
            0L,
            512L
        );
        permit.close();

        assertThatThrownBy(() -> authority.authorizeRange(
            grant,
            0L,
            512L
        )).isInstanceOfSatisfying(
            ExactSourceGrantRejectedException.class,
            error -> assertThat(error.code())
                .isEqualTo("OBJECTIFIED_SOURCE_GRANT_INVALIDATED")
        );
    }

    @Test
    void aRejectedRangePermanentlyInvalidatesThatGrant() {
        InProcessExactSourceGrantAuthority authority =
            new InProcessExactSourceGrantAuthority(
                "candidate-secret-that-is-at-least-32b".getBytes(),
                Clock.fixed(NOW, ZoneOffset.UTC),
                Duration.ofMinutes(30)
            );
        ExactSourceGrant grant = authority.issue(REQUEST);
        authority.validateDescribe(grant);

        assertThatThrownBy(() -> authority.authorizeRange(
            grant,
            BINDING.sizeBytes() - 1L,
            2L
        )).isInstanceOfSatisfying(
            ExactSourceGrantRejectedException.class,
            error -> assertThat(error.code())
                .isEqualTo("OBJECTIFIED_SOURCE_RANGE_NOT_SATISFIABLE")
        );

        assertThatThrownBy(() -> authority.authorizeRange(
            grant,
            0L,
            1L
        )).isInstanceOfSatisfying(
            ExactSourceGrantRejectedException.class,
            error -> assertThat(error.code())
                .isEqualTo("OBJECTIFIED_SOURCE_GRANT_INVALIDATED")
        );
    }

    @Test
    void aNonSequentialRangePermanentlyInvalidatesThatGrant() {
        InProcessExactSourceGrantAuthority authority =
            new InProcessExactSourceGrantAuthority(
                "candidate-secret-that-is-at-least-32b".getBytes(),
                Clock.fixed(NOW, ZoneOffset.UTC),
                Duration.ofMinutes(30)
            );
        ExactSourceGrant grant = authority.issue(REQUEST);
        authority.validateDescribe(grant);
        authority.validateRange(grant, 0L, 256L);

        assertThatThrownBy(() -> authority.authorizeRange(
            grant,
            512L,
            256L
        )).isInstanceOfSatisfying(
            ExactSourceGrantRejectedException.class,
            error -> assertThat(error.code())
                .isEqualTo("OBJECTIFIED_SOURCE_GRANT_SEQUENCE_INVALID")
        );

        assertThatThrownBy(() -> authority.authorizeRange(
            grant,
            256L,
            256L
        )).isInstanceOfSatisfying(
            ExactSourceGrantRejectedException.class,
            error -> assertThat(error.code())
                .isEqualTo("OBJECTIFIED_SOURCE_GRANT_INVALIDATED")
        );
    }

    @Test
    void largeSequentialReadCanContinueBeyondTwoMinutesWithinReviewedTtl() {
        MutableClock clock = new MutableClock(NOW);
        InProcessExactSourceGrantAuthority authority =
            new InProcessExactSourceGrantAuthority(
                "candidate-secret-that-is-at-least-32b".getBytes(),
                clock,
                Duration.ofMinutes(30)
            );
        ExactSourceGrant grant = authority.issue(REQUEST);
        authority.validateDescribe(grant);

        for (int part = 0; part < 4; part++) {
            clock.set(NOW.plus(Duration.ofMinutes(part + 1L)));
            authority.validateRange(grant, part * 256L, 256L);
        }

        assertThat(clock.instant()).isAfter(NOW.plus(Duration.ofMinutes(2)));
        assertThatThrownBy(() -> authority.validateRange(grant, 0L, 1L))
            .isInstanceOfSatisfying(
                ExactSourceGrantRejectedException.class,
                error -> assertThat(error.code())
                    .isEqualTo("OBJECTIFIED_SOURCE_GRANT_REPLAYED")
            );
    }

    @Test
    void refusesAConfiguredLifetimeThatIsNotShortLived() {
        assertThatThrownBy(() -> new InProcessExactSourceGrantAuthority(
            "candidate-secret-that-is-at-least-32b".getBytes(),
            Clock.fixed(NOW, ZoneOffset.UTC),
            Duration.ofHours(2).plusSeconds(1)
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("short-lived");
    }

    @Test
    void rejectsControlCharactersEvenWhenMimeParametersArePresent() {
        assertThatThrownBy(() -> new ExactSourceBinding(
            BINDING.projectId(),
            BINDING.fileId(),
            BINDING.revisionId(),
            BINDING.sourceRevisionObjectId(),
            BINDING.sourceObjectVersionId(),
            BINDING.storageObjectId(),
            BINDING.physicalObjectVersionId(),
            BINDING.checksum(),
            BINDING.sizeBytes(),
            "application/x-step; charset=utf-8\r\nX-Injected: yes",
            BINDING.sourceFormat()
        )).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("mimeType");
    }

    private static final class MutableClock extends Clock {

        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        private void set(Instant instant) {
            this.instant = instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
