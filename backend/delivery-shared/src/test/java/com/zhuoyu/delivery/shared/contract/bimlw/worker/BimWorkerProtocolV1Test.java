package com.zhuoyu.delivery.shared.contract.bimlw.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactPayloadSlot;
import com.zhuoyu.delivery.shared.contract.bimlw.BimProfile;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class BimWorkerProtocolV1Test {

    @Test
    void metadataFreezesTheVersionAndOpaqueRequestIdentity() {
        Instant sentAt = Instant.parse("2026-08-08T00:00:00Z");

        BimWorkerProtocolV1.Metadata metadata =
            new BimWorkerProtocolV1.Metadata(
                BimWorkerProtocolV1.VERSION,
                opaque("bimrequest_", 'a'),
                sentAt
            );

        assertThat(metadata.contractVersion())
            .isEqualTo("bim-worker-control/1");
        assertThat(metadata.sentAt()).isEqualTo(sentAt);
        assertThatIllegalArgumentException().isThrownBy(
            () -> new BimWorkerProtocolV1.Metadata(
                "bim-worker-control/2",
                opaque("bimrequest_", 'a'),
                sentAt
            )
        );
    }

    @Test
    void errorEnvelopeKeepsUnknownCodesReadableAndRetryPolicyExplicit() {
        BimWorkerErrorContracts.ErrorEnvelope error =
            new BimWorkerErrorContracts.ErrorEnvelope(
                metadata(),
                "SERVER_ADDED_FUTURE_CODE",
                "The request cannot continue.",
                true,
                30L,
                "a".repeat(32),
                BimWorkerErrorContracts.RequiredAction.RECLAIM_ATTEMPT,
                Instant.parse("2026-08-08T00:00:01Z")
            );

        assertThat(error.knownCode()).isEqualTo(Optional.empty());
        assertThat(error.retryAfterSeconds()).isEqualTo(30L);
        assertThat(error.requiredAction())
            .isEqualTo(BimWorkerErrorContracts.RequiredAction.RECLAIM_ATTEMPT);
        assertThatIllegalArgumentException().isThrownBy(
            () -> new BimWorkerErrorContracts.ErrorEnvelope(
                metadata(),
                "BAD\r\nHEADER",
                "unsafe",
                false,
                null,
                "a".repeat(32),
                BimWorkerErrorContracts.RequiredAction.NONE,
                Instant.parse("2026-08-08T00:00:01Z")
            )
        );
    }

    @Test
    void stableErrorsCoverControlUploadPublicationAndCleanupBoundaries() {
        assertThat(BimWorkerErrorCode.values()).contains(
            BimWorkerErrorCode.PROTOCOL_VERSION_UNSUPPORTED,
            BimWorkerErrorCode.NODE_NOT_REGISTERED,
            BimWorkerErrorCode.LEASE_EXPIRED,
            BimWorkerErrorCode.UPLOAD_SESSION_EXPIRED,
            BimWorkerErrorCode.UPLOAD_PART_MISMATCH,
            BimWorkerErrorCode.ARTIFACT_SET_INVALID,
            BimWorkerErrorCode.PUBLICATION_OUTCOME_UNKNOWN,
            BimWorkerErrorCode.CLEANUP_AUTHORIZATION_EXPIRED,
            BimWorkerErrorCode.CLEANUP_ACK_REPLAYED
        );
    }

    @Test
    void registrationCarriesVersionedCapabilityEvidenceWithoutCredentials() {
        BimWorkerControlContracts.NodeRegistrationRequest request =
            new BimWorkerControlContracts.NodeRegistrationRequest(
                metadata(),
                capabilityReport()
            );

        assertThat(request.report().nodeId())
            .isEqualTo(opaque("bimnode_", 'b'));
        assertThat(request.toString()).doesNotContain("credential", "secret");
    }

    @Test
    void heartbeatReportsOnlyBoundAttemptProgressAndDrainState() {
        BimWorkerProtocolV1.WorkerBinding binding =
            new BimWorkerProtocolV1.WorkerBinding(
                opaque("bimnode_", 'b'),
                opaque("bimattempt_", 'e'),
                7L,
                "f".repeat(64)
            );
        BimWorkerControlContracts.NodeHeartbeatRequest request =
            new BimWorkerControlContracts.NodeHeartbeatRequest(
                metadata(),
                opaque("bimnode_", 'b'),
                BimWorkerControlContracts.NodeRuntimeState.DRAINING,
                List.of(new BimWorkerControlContracts.ActiveAttemptHeartbeat(
                    binding,
                    BimWorkerControlContracts.LocalAttemptPhase.CONVERTING,
                    4_500,
                    Instant.parse("2026-08-08T00:00:01Z")
                )),
                capabilityReport().resources()
            );

        assertThat(request.attempts()).hasSize(1);
        assertThat(request.attempts().getFirst().progressBasisPoints())
            .isEqualTo(4_500);
        assertThat(request.toString()).doesNotContain("bimcred_");
    }

    @Test
    void drainRequestUsesAClosedReasonSetInsteadOfFreeFormCommands() {
        BimWorkerControlContracts.NodeDrainRequest request =
            new BimWorkerControlContracts.NodeDrainRequest(
                metadata(),
                opaque("bimnode_", 'b'),
                BimWorkerControlContracts.DrainMode.GRACEFUL,
                BimWorkerControlContracts.DrainReason.LOW_WORK_DISK
            );

        assertThat(request.mode())
            .isEqualTo(BimWorkerControlContracts.DrainMode.GRACEFUL);
        assertThat(request.reason())
            .isEqualTo(BimWorkerControlContracts.DrainReason.LOW_WORK_DISK);
    }

    @Test
    void executionDescriptorFreezesTheEightSlotPackageWithoutDatabaseIds() {
        BimWorkerControlContracts.ArtifactPackagePlan plan =
            new BimWorkerControlContracts.ArtifactPackagePlan(
                BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION,
                BimArtifactPayloadSlot.requiredSlots(),
                "a".repeat(64)
            );
        BimWorkerControlContracts.AttemptExecutionDescriptor execution =
            new BimWorkerControlContracts.AttemptExecutionDescriptor(
                2,
                BimProfile.BIM_VIEW,
                "IFC_OPEN_SOURCE",
                "b".repeat(64),
                plan
            );

        assertThat(execution.packagePlan().requiredSlots())
            .containsExactly(BimArtifactPayloadSlot.values());
        assertThat(execution.toString())
            .doesNotContain("storageObjectId", "physicalObjectVersionId");
    }

    @Test
    void claimResponseBindsExecutionPlanToTheClaimedNodeAndAttempt() {
        BimWorkerControlContracts.AttemptClaimResponse response =
            new BimWorkerControlContracts.AttemptClaimResponse(
                metadata(),
                BimWorkerControlContracts.ClaimDisposition.CLAIMED,
                claimedAttempt(),
                executionDescriptor(),
                null
            );

        assertThat(response.claimedAttempt().nodeId())
            .isEqualTo(opaque("bimnode_", 'b'));
        assertThat(response.toString()).contains("<redacted>");
        assertThatIllegalArgumentException().isThrownBy(
            () -> new BimWorkerControlContracts.AttemptClaimResponse(
                metadata(),
                BimWorkerControlContracts.ClaimDisposition.NO_WORK,
                claimedAttempt(),
                executionDescriptor(),
                Instant.parse("2026-08-08T00:01:00Z")
            )
        );
    }

    @Test
    void claimRequestUsesCanonicalCapabilitiesAndAvailableSlots() {
        BimWorkerControlContracts.AttemptClaimRequest request =
            new BimWorkerControlContracts.AttemptClaimRequest(
                metadata(),
                opaque("bimnode_", 'b'),
                "c".repeat(64),
                List.of(
                    BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE,
                    BimWorkerNodeContracts.NodeCapability.REVIT_BRIDGE
                ),
                1,
                1
            );

        assertThat(request.capabilities()).containsExactly(
            BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE,
            BimWorkerNodeContracts.NodeCapability.REVIT_BRIDGE
        );
        assertThatIllegalArgumentException().isThrownBy(
            () -> new BimWorkerControlContracts.AttemptClaimRequest(
                metadata(),
                opaque("bimnode_", 'b'),
                "c".repeat(64),
                List.of(BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE),
                0,
                0
            )
        );
    }

    @Test
    void leaseRenewalKeepsCredentialsRedactedAndCancellationExplicit() {
        BimWorkerControlContracts.AttemptLeaseRenewRequest request =
            new BimWorkerControlContracts.AttemptLeaseRenewRequest(
                metadata(),
                binding(),
                opaque("bimcred_", '1'),
                BimWorkerControlContracts.LocalAttemptPhase.DOWNLOADING,
                1_000,
                Instant.parse("2026-08-08T00:00:01Z")
            );
        BimWorkerControlContracts.AttemptLeaseRenewResponse response =
            new BimWorkerControlContracts.AttemptLeaseRenewResponse(
                metadata(),
                BimWorkerControlContracts.LeaseDirective.CANCEL,
                binding(),
                Instant.parse("2026-08-08T00:10:00Z"),
                BimWorkerControlContracts.CancellationReason.SOURCE_SUPERSEDED
            );

        assertThat(request.toString()).contains("<redacted>");
        assertThat(request.toString()).doesNotContain(opaque("bimcred_", '1'));
        assertThat(response.cancellationReason())
            .isEqualTo(
                BimWorkerControlContracts.CancellationReason.SOURCE_SUPERSEDED
            );
    }

    @Test
    void leaseRenewalAcceptsOptionalDetailedProgressWithoutBreakingLegacyWorkers() {
        BimWorkerControlContracts.AttemptLeaseRenewRequest legacy =
            new BimWorkerControlContracts.AttemptLeaseRenewRequest(
                metadata(),
                binding(),
                opaque("bimcred_", '1'),
                BimWorkerControlContracts.LocalAttemptPhase.CONVERTING,
                4_000,
                Instant.parse("2026-08-08T00:00:01Z")
            );
        BimWorkerControlContracts.AttemptLeaseRenewRequest detailed =
            new BimWorkerControlContracts.AttemptLeaseRenewRequest(
                metadata(),
                binding(),
                opaque("bimcred_", '1'),
                BimWorkerControlContracts.LocalAttemptPhase.CONVERTING,
                4_000,
                Instant.parse("2026-08-08T00:00:01Z"),
                BimWorkerControlContracts.AttemptDetailPhase.FRAGMENTS,
                287L,
                5667L,
                32_000_000L,
                96_000_000L
            );

        assertThat(legacy.detailPhase()).isNull();
        assertThat(legacy.completedUnits()).isNull();
        assertThat(detailed.detailPhase())
            .isEqualTo(BimWorkerControlContracts.AttemptDetailPhase.FRAGMENTS);
        assertThat(detailed.completedUnits()).isEqualTo(287L);
        assertThat(detailed.totalUnits()).isEqualTo(5667L);
        assertThat(detailed.loadedBytes()).isEqualTo(32_000_000L);
        assertThat(detailed.totalBytes()).isEqualTo(96_000_000L);
    }

    @Test
    void finalReportUsesTheExistingServerAttemptStatesExactly() {
        assertThat(BimWorkerControlContracts.ServerAttemptStatus.values())
            .containsExactly(
                BimWorkerControlContracts.ServerAttemptStatus.QUEUED,
                BimWorkerControlContracts.ServerAttemptStatus.RUNNING,
                BimWorkerControlContracts.ServerAttemptStatus.VALIDATING,
                BimWorkerControlContracts.ServerAttemptStatus.PUBLISHING,
                BimWorkerControlContracts.ServerAttemptStatus.SUCCEEDED,
                BimWorkerControlContracts.ServerAttemptStatus.RETRYABLE_FAILED,
                BimWorkerControlContracts.ServerAttemptStatus.FINAL_FAILED,
                BimWorkerControlContracts.ServerAttemptStatus.OUTCOME_UNKNOWN,
                BimWorkerControlContracts.ServerAttemptStatus.CANCELED,
                BimWorkerControlContracts.ServerAttemptStatus.SUPERSEDED
            );
        BimWorkerControlContracts.AttemptFinalReport report =
            new BimWorkerControlContracts.AttemptFinalReport(
                metadata(),
                binding(),
                opaque("bimcred_", '1'),
                BimWorkerControlContracts.ServerAttemptStatus.CANCELED,
                "OPERATOR_CANCELED",
                "The server canceled this attempt.",
                "a".repeat(64),
                Instant.parse("2026-08-08T00:00:02Z")
            );

        assertThat(report.status())
            .isEqualTo(BimWorkerControlContracts.ServerAttemptStatus.CANCELED);
        assertThat(report.toString()).doesNotContain(opaque("bimcred_", '1'));
        assertThatIllegalArgumentException().isThrownBy(
            () -> new BimWorkerControlContracts.AttemptFinalReport(
                metadata(),
                binding(),
                opaque("bimcred_", '1'),
                BimWorkerControlContracts.ServerAttemptStatus.RUNNING,
                null,
                null,
                "a".repeat(64),
                Instant.parse("2026-08-08T00:00:02Z")
            )
        );
    }

    @Test
    void cancellationAcknowledgementIsBoundBeforeFinalCanceledReport() {
        BimWorkerControlContracts.AttemptCancelAcknowledgement request =
            new BimWorkerControlContracts.AttemptCancelAcknowledgement(
                metadata(),
                binding(),
                opaque("bimcred_", '1'),
                BimWorkerControlContracts.CancellationReason.LEASE_LOST,
                BimWorkerControlContracts.LocalAttemptPhase.CONVERTING,
                Instant.parse("2026-08-08T00:00:02Z")
            );

        assertThat(request.reason())
            .isEqualTo(BimWorkerControlContracts.CancellationReason.LEASE_LOST);
        assertThat(request.toString()).doesNotContain(opaque("bimcred_", '1'));

        var response = new BimWorkerControlContracts
            .AttemptCancelAcknowledgementResponse(
                metadata(),
                binding(),
                opaque("bimcancelack_", '2'),
                BimWorkerControlContracts.ServerAttemptStatus.CANCELED,
                true,
                Instant.parse("2026-08-08T00:00:03Z")
            );
        assertThat(response.binding()).isEqualTo(binding());
        assertThat(response.receiptHandle())
            .isEqualTo(opaque("bimcancelack_", '2'));
    }

    @Test
    void failedAttemptCleanupUsesIndependentAuthorizationAndAcknowledgement() {
        Instant issuedAt = Instant.parse("2026-08-08T00:00:03Z");
        var authorization = new BimWorkerControlContracts
            .AttemptTerminalCleanupAuthorizationResponse(
                metadata(),
                binding(),
                opaque("bimattemptcleanupauth_", '3'),
                opaque("bimattemptcleanup_", '4'),
                BimWorkerControlContracts.ServerAttemptStatus.CANCELED,
                issuedAt,
                issuedAt.plusSeconds(600)
            );
        var acknowledgement = new BimWorkerControlContracts
            .AttemptTerminalCleanupAcknowledgement(
                metadata(),
                binding(),
                authorization.authorizationHandle(),
                authorization.cleanupCredential(),
                BimWorkerControlContracts.AttemptCleanupResult.DELETED,
                null,
                null,
                "5".repeat(64),
                issuedAt.plusSeconds(1)
            );
        var response = new BimWorkerControlContracts
            .AttemptTerminalCleanupAcknowledgementResponse(
                metadata(),
                binding(),
                authorization.authorizationHandle(),
                opaque("bimattemptcleanupack_", '6'),
                BimWorkerControlContracts.AttemptCleanupResult.DELETED,
                true,
                issuedAt.plusSeconds(2)
            );

        assertThat(authorization.toString())
            .doesNotContain(authorization.cleanupCredential());
        assertThat(acknowledgement.toString())
            .doesNotContain(authorization.cleanupCredential());
        assertThat(response.receiptHandle())
            .startsWith("bimattemptcleanupack_");
        assertThatIllegalArgumentException().isThrownBy(() ->
            new BimWorkerControlContracts
                .AttemptTerminalCleanupAuthorizationResponse(
                    metadata(),
                    binding(),
                    opaque("bimattemptcleanupauth_", '3'),
                    opaque("bimattemptcleanup_", '4'),
                    BimWorkerControlContracts.ServerAttemptStatus.SUCCEEDED,
                    issuedAt,
                    issuedAt.plusSeconds(600)
                )
        ).withMessageContaining("failed or canceled");
    }

    @Test
    void restartRecoveryNeverTreatsLocalSuccessAsServerAuthority() {
        BimWorkerControlContracts.AttemptRecoveryRequest request =
            new BimWorkerControlContracts.AttemptRecoveryRequest(
                metadata(),
                opaque("bimnode_", 'b'),
                List.of(new BimWorkerControlContracts.RecoveryCandidate(
                    binding(),
                    BimWorkerControlContracts.LocalAttemptPhase
                        .AWAITING_PUBLICATION,
                    "a".repeat(64),
                    Instant.parse("2026-08-08T00:00:03Z")
                ))
            );
        BimWorkerControlContracts.RecoveryDecision decision =
            new BimWorkerControlContracts.RecoveryDecision(
                opaque("bimattempt_", 'e'),
                BimWorkerControlContracts.RecoveryAction
                    .REQUEST_CLEANUP_AUTHORIZATION,
                null,
                null,
                new BimWorkerControlContracts.RecoveryCleanupAuthorization(
                    binding(),
                    opaque("bimcleanupauth_", '1'),
                    opaque("bimcleanup_", '2'),
                    BimWorkerControlContracts.ServerAttemptStatus.SUCCEEDED,
                    opaque("bimpublication_", '3'),
                    opaque("bimbatch_", '4'),
                    "5".repeat(64),
                    Instant.parse("2026-08-08T00:00:03Z"),
                    Instant.parse("2026-08-08T00:10:03Z")
                )
            );

        assertThat(request.candidates()).hasSize(1);
        assertThat(decision.action()).isEqualTo(
            BimWorkerControlContracts.RecoveryAction
                .REQUEST_CLEANUP_AUTHORIZATION
        );
        assertThat(decision.refreshedAttempt()).isNull();
        assertThat(decision.execution()).isNull();
        assertThat(decision.cleanupAuthorization()).isNotNull();
    }

    @Test
    void restartRecoveryCarriesShortLivedServerCleanupAuthorization() {
        Instant issuedAt = Instant.parse("2026-08-08T00:00:04Z");
        var authorization = new BimWorkerControlContracts
            .RecoveryCleanupAuthorization(
                binding(),
                opaque("bimattemptcleanupauth_", '3'),
                opaque("bimattemptcleanup_", '4'),
                BimWorkerControlContracts.ServerAttemptStatus.CANCELED,
                null,
                null,
                null,
                issuedAt,
                issuedAt.plusSeconds(600)
            );
        var decision = new BimWorkerControlContracts.RecoveryDecision(
            binding().attemptHandle(),
            BimWorkerControlContracts.RecoveryAction.STOP_AND_QUARANTINE,
            null,
            null,
            authorization
        );

        assertThat(decision.cleanupAuthorization()).isEqualTo(authorization);
        assertThat(authorization.toString())
            .doesNotContain(authorization.cleanupCredential());
    }

    @Test
    void resumedRecoveryRequiresTheCompleteExecutionDescriptor() {
        var resumed = new BimWorkerControlContracts.RecoveryDecision(
            opaque("bimattempt_", 'e'),
            BimWorkerControlContracts.RecoveryAction.RESUME,
            claimedAttempt(),
            executionDescriptor()
        );

        assertThat(resumed.execution()).isEqualTo(executionDescriptor());
        assertThatIllegalArgumentException().isThrownBy(
            () -> new BimWorkerControlContracts.RecoveryDecision(
                opaque("bimattempt_", 'e'),
                BimWorkerControlContracts.RecoveryAction.RESUME,
                claimedAttempt(),
                null
            )
        ).withMessageContaining("execution descriptor");
    }

    @Test
    void nodeResponsesUseClosedServerDirectivesAndServerTime() {
        Instant serverTime = Instant.parse("2026-08-08T00:00:01Z");
        BimWorkerControlContracts.NodeRegistrationResponse registration =
            new BimWorkerControlContracts.NodeRegistrationResponse(
                metadata(),
                opaque("bimnode_", 'b'),
                BimWorkerControlContracts.RegistrationDecision.ACCEPTED,
                Instant.parse("2026-08-08T00:00:31Z"),
                serverTime
            );
        BimWorkerControlContracts.NodeHeartbeatResponse heartbeat =
            new BimWorkerControlContracts.NodeHeartbeatResponse(
                metadata(),
                opaque("bimnode_", 'b'),
                BimWorkerControlContracts.HeartbeatDirective.DRAIN,
                Instant.parse("2026-08-08T00:00:31Z"),
                serverTime
            );
        BimWorkerControlContracts.NodeDrainResponse drain =
            new BimWorkerControlContracts.NodeDrainResponse(
                metadata(),
                opaque("bimnode_", 'b'),
                true,
                serverTime
            );

        assertThat(registration.decision())
            .isEqualTo(BimWorkerControlContracts.RegistrationDecision.ACCEPTED);
        assertThat(heartbeat.directive())
            .isEqualTo(BimWorkerControlContracts.HeartbeatDirective.DRAIN);
        assertThat(drain.accepted()).isTrue();
    }

    @Test
    void attemptResponsesEchoTheAuthoritativeServerState() {
        BimWorkerControlContracts.AttemptFinalResponse finalResponse =
            new BimWorkerControlContracts.AttemptFinalResponse(
                metadata(),
                opaque("bimattempt_", 'e'),
                BimWorkerControlContracts.ServerAttemptStatus.CANCELED,
                true,
                Instant.parse("2026-08-08T00:00:03Z")
            );
        BimWorkerControlContracts.AttemptRecoveryResponse recoveryResponse =
            new BimWorkerControlContracts.AttemptRecoveryResponse(
                metadata(),
                opaque("bimnode_", 'b'),
                List.of(new BimWorkerControlContracts.RecoveryDecision(
                    opaque("bimattempt_", 'e'),
                    BimWorkerControlContracts.RecoveryAction
                        .STOP_AND_QUARANTINE,
                    null,
                    null
                )),
                Instant.parse("2026-08-08T00:00:03Z")
            );

        assertThat(finalResponse.serverStatus())
            .isEqualTo(BimWorkerControlContracts.ServerAttemptStatus.CANCELED);
        assertThat(recoveryResponse.decisions()).hasSize(1);
    }

    @Test
    void publicationReadyAndCleanupAuthorizationRemainSeparateAuthorities() {
        Instant serverTime = Instant.parse("2026-08-08T00:00:04Z");
        BimWorkerPublicationContracts.CleanupAuthorization authorization =
            new BimWorkerPublicationContracts.CleanupAuthorization(
                opaque("bimcleanupauth_", '9'),
                opaque("bimcleanup_", '8'),
                binding(),
                opaque("bimpublication_", '7'),
                opaque("bimbatch_", '6'),
                "5".repeat(64),
                serverTime,
                Instant.parse("2026-08-08T00:05:04Z")
            );
        BimWorkerPublicationContracts.PublicationStatusResponse response =
            new BimWorkerPublicationContracts.PublicationStatusResponse(
                metadata(),
                binding(),
                BimWorkerPublicationContracts.PublicationState.READY_PUBLISHED,
                opaque("bimpublication_", '7'),
                opaque("bimbatch_", '6'),
                "5".repeat(64),
                null,
                authorization,
                serverTime
            );

        assertThat(response.cleanupAuthorization()).isSameAs(authorization);
        assertThat(response.toString()).doesNotContain(opaque("bimcleanup_", '8'));
        BimWorkerPublicationContracts.PublicationStatusResponse verifying =
            new BimWorkerPublicationContracts.PublicationStatusResponse(
                metadata(),
                binding(),
                BimWorkerPublicationContracts.PublicationState.VERIFYING,
                null,
                opaque("bimbatch_", '6'),
                "5".repeat(64),
                null,
                null,
                serverTime
            );
        assertThat(verifying.publicationHandle()).isNull();
        assertThatIllegalArgumentException().isThrownBy(
            () -> new BimWorkerPublicationContracts.PublicationStatusResponse(
                metadata(),
                binding(),
                BimWorkerPublicationContracts.PublicationState.VERIFYING,
                opaque("bimpublication_", '7'),
                opaque("bimbatch_", '6'),
                "5".repeat(64),
                null,
                authorization,
                serverTime
            )
        );
    }

    @Test
    void publicationStatesRepresentPublishingAndUncertainOutcome() {
        BimWorkerPublicationContracts.PublicationProblem uncertain =
            new BimWorkerPublicationContracts.PublicationProblem(
                "PUBLICATION_OUTCOME_UNKNOWN",
                "The server will reconcile the exact publication operation.",
                BimWorkerPublicationContracts.PublicationDisposition.RECONCILE,
                false,
                true
            );
        BimWorkerPublicationContracts.PublicationStatusResponse response =
            new BimWorkerPublicationContracts.PublicationStatusResponse(
                metadata(),
                binding(),
                BimWorkerPublicationContracts.PublicationState.OUTCOME_UNKNOWN,
                opaque("bimpublication_", '7'),
                opaque("bimbatch_", '6'),
                "5".repeat(64),
                uncertain,
                null,
                Instant.parse("2026-08-08T00:00:04Z")
            );

        assertThat(response.problem().outcomeUnknown()).isTrue();
        assertThatIllegalArgumentException().isThrownBy(
            () -> new BimWorkerPublicationContracts.PublicationStatusResponse(
                metadata(),
                binding(),
                BimWorkerPublicationContracts.PublicationState.OUTCOME_UNKNOWN,
                opaque("bimpublication_", '7'),
                opaque("bimbatch_", '6'),
                "5".repeat(64),
                null,
                null,
                Instant.parse("2026-08-08T00:00:04Z")
            )
        );
    }

    @Test
    void cleanupResultIsAcknowledgedAgainstTheExactPublishedArtifactSet() {
        Instant completedAt = Instant.parse("2026-08-08T00:00:05Z");
        BimWorkerPublicationContracts.PublicationStatusRequest statusRequest =
            new BimWorkerPublicationContracts.PublicationStatusRequest(
                metadata(),
                binding()
            );
        BimWorkerPublicationContracts.CleanupAcknowledgementRequest request =
            new BimWorkerPublicationContracts.CleanupAcknowledgementRequest(
                metadata(),
                binding(),
                opaque("bimcleanupauth_", '9'),
                opaque("bimcleanup_", '8'),
                opaque("bimpublication_", '7'),
                opaque("bimbatch_", '6'),
                "5".repeat(64),
                BimWorkerPublicationContracts.CleanupResult.DELETED,
                null,
                null,
                "4".repeat(64),
                completedAt
            );
        BimWorkerPublicationContracts.CleanupAcknowledgementResponse response =
            new BimWorkerPublicationContracts.CleanupAcknowledgementResponse(
                metadata(),
                opaque("bimcleanupauth_", '9'),
                opaque("bimcleanupack_", '3'),
                BimWorkerPublicationContracts.CleanupResult.DELETED,
                Instant.parse("2026-08-08T00:00:06Z")
            );

        assertThat(statusRequest.toString())
            .doesNotContain("credential", "employee", "token");
        assertThat(request.toString())
            .doesNotContain(opaque("bimcleanup_", '8'));
        assertThat(response.result())
            .isEqualTo(BimWorkerPublicationContracts.CleanupResult.DELETED);
        assertThatIllegalArgumentException().isThrownBy(
            () -> new BimWorkerPublicationContracts.CleanupAcknowledgementRequest(
                metadata(),
                binding(),
                opaque("bimcleanupauth_", '9'),
                opaque("bimcleanup_", '8'),
                opaque("bimpublication_", '7'),
                opaque("bimbatch_", '6'),
                "5".repeat(64),
                BimWorkerPublicationContracts.CleanupResult.FAILED,
                null,
                null,
                "4".repeat(64),
                completedAt
            )
        );
    }

    @Test
    void multipartUploadKeepsTheNineLocalMembersBehindOneBoundSession() {
        BimWorkerUploadContracts.MultipartCreateRequest request =
            new BimWorkerUploadContracts.MultipartCreateRequest(
                metadata(),
                binding(),
                opaque("bimcred_", '1'),
                opaque("bimcmd_", '2'),
                BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION,
                uploadInventory(),
                "3".repeat(64)
            );
        BimWorkerUploadContracts.MultipartCreateResponse response =
            new BimWorkerUploadContracts.MultipartCreateResponse(
                metadata(),
                binding(),
                opaque("bimbatch_", '4'),
                opaque("bimupload_", '5'),
                opaque("bimuploadcred_", '6'),
                8 * 1024 * 1024,
                uploadTargets(),
                Instant.parse("2026-08-08T00:10:00Z")
            );

        assertThat(request.members())
            .extracting(BimWorkerUploadContracts.UploadMember::slot)
            .containsExactly(BimWorkerUploadContracts.UploadSlot.values());
        assertThat(response.toString())
            .doesNotContain(opaque("bimuploadcred_", '6'));
        assertThatIllegalArgumentException().isThrownBy(
            () -> new BimWorkerUploadContracts.MultipartCreateRequest(
                metadata(),
                binding(),
                opaque("bimcred_", '1'),
                opaque("bimcmd_", '2'),
                BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION,
                uploadInventory().subList(0, 8),
                "3".repeat(64)
            )
        );
    }

    @Test
    void multipartPartAndFinalizeReceiptsAreBoundAndIdempotent() {
        BimWorkerUploadContracts.PartUploadRequest part =
            new BimWorkerUploadContracts.PartUploadRequest(
                metadata(),
                binding(),
                opaque("bimupload_", '5'),
                opaque("bimuploadcred_", '6'),
                BimWorkerUploadContracts.UploadSlot.FRAGMENTS_MODEL,
                opaque("bimuploadobject_", '0'),
                1,
                0L,
                8 * 1024 * 1024,
                "7".repeat(64),
                false
            );
        BimWorkerUploadContracts.PartUploadResponse partReceipt =
            new BimWorkerUploadContracts.PartUploadResponse(
                metadata(),
                binding(),
                opaque("bimupload_", '5'),
                BimWorkerUploadContracts.UploadSlot.FRAGMENTS_MODEL,
                opaque("bimuploadobject_", '0'),
                1,
                opaque("bimpart_", '8'),
                8L * 1024 * 1024,
                Instant.parse("2026-08-08T00:00:01Z")
            );
        BimWorkerUploadContracts.MultipartFinalizeRequest finalizeRequest =
            new BimWorkerUploadContracts.MultipartFinalizeRequest(
                metadata(),
                binding(),
                opaque("bimcred_", '1'),
                opaque("bimupload_", '5'),
                opaque("bimuploadcred_", '6'),
                opaque("bimbatch_", '4'),
                opaque("bimcmd_", '2'),
                "3".repeat(64)
            );
        BimWorkerUploadContracts.MultipartFinalizeResponse finalizeResponse =
            new BimWorkerUploadContracts.MultipartFinalizeResponse(
                metadata(),
                binding(),
                opaque("bimbatch_", '4'),
                opaque("bimcmd_", '2'),
                BimWorkerUploadContracts.FinalizeState.UPLOAD_COMPLETE,
                "3".repeat(64),
                false,
                Instant.parse("2026-08-08T00:00:02Z")
            );

        assertThat(part.toString())
            .doesNotContain(opaque("bimuploadcred_", '6'));
        assertThat(partReceipt.nextOffset()).isEqualTo(8L * 1024 * 1024);
        assertThat(finalizeRequest.toString())
            .doesNotContain(
                opaque("bimcred_", '1'),
                opaque("bimuploadcred_", '6')
            );
        assertThat(finalizeResponse.state())
            .isEqualTo(BimWorkerUploadContracts.FinalizeState.UPLOAD_COMPLETE);
    }

    private static BimWorkerProtocolV1.Metadata metadata() {
        return new BimWorkerProtocolV1.Metadata(
            BimWorkerProtocolV1.VERSION,
            opaque("bimrequest_", 'a'),
            Instant.parse("2026-08-08T00:00:00Z")
        );
    }

    private static BimWorkerNodeContracts.CapabilityReport capabilityReport() {
        return new BimWorkerNodeContracts.CapabilityReport(
            opaque("bimnode_", 'b'),
            "1.0.0",
            "c".repeat(64),
            "Windows 11 Pro",
            "26100",
            Set.of(BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE),
            List.of(new BimWorkerNodeContracts.ToolIdentity(
                BimWorkerNodeContracts.ToolKind.IFC_OPEN_SHELL,
                "0.8.3",
                "d".repeat(64)
            )),
            new BimWorkerNodeContracts.ResourceCapacity(
                16,
                24,
                64L * 1024 * 1024 * 1024,
                48L * 1024 * 1024 * 1024,
                1_000_000_000_000L,
                800_000_000_000L,
                0,
                1,
                2,
                2
            ),
            Instant.parse("2026-08-08T00:00:00Z")
        );
    }

    private static BimWorkerControlContracts.AttemptExecutionDescriptor
    executionDescriptor() {
        return new BimWorkerControlContracts.AttemptExecutionDescriptor(
            2,
            BimProfile.BIM_VIEW,
            "IFC_OPEN_SOURCE",
            "b".repeat(64),
            new BimWorkerControlContracts.ArtifactPackagePlan(
                BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION,
                BimArtifactPayloadSlot.requiredSlots(),
                "a".repeat(64)
            )
        );
    }

    private static BimWorkerProtocolV1.WorkerBinding binding() {
        return new BimWorkerProtocolV1.WorkerBinding(
            opaque("bimnode_", 'b'),
            opaque("bimattempt_", 'e'),
            7L,
            "f".repeat(64)
        );
    }

    private static BimWorkerAttemptContracts.ClaimedAttempt claimedAttempt() {
        return new BimWorkerAttemptContracts.ClaimedAttempt(
            opaque("bimcred_", '1'),
            opaque("bimnode_", 'b'),
            opaque("bimjob_", 'c'),
            opaque("bimattempt_", 'e'),
            BimWorkerNodeContracts.NodeCapability.IFC_OPEN_SOURCE,
            7L,
            "f".repeat(64),
            Instant.parse("2026-08-08T00:00:00Z"),
            Instant.parse("2026-08-08T00:10:00Z"),
            new BimWorkerAttemptContracts.SourceDescriptor(
                opaque("bimsource_", '2'),
                opaque("bimproject_", '3'),
                opaque("bimmodel_", '4'),
                opaque("bimfile_", '5'),
                opaque("bimrevision_", '6'),
                "7".repeat(64),
                BimWorkerAttemptContracts.SourceFormat.IFC,
                1_024L,
                "8".repeat(64),
                "application/ifc"
            )
        );
    }

    private static List<BimWorkerUploadContracts.UploadMember>
    uploadInventory() {
        return java.util.stream.IntStream.range(
            0,
            BimWorkerUploadContracts.UploadSlot.values().length
        ).mapToObj(index -> {
            BimWorkerUploadContracts.UploadSlot slot =
                BimWorkerUploadContracts.UploadSlot.values()[index];
            return new BimWorkerUploadContracts.UploadMember(
                slot,
                1_024L + index,
                Integer.toHexString(index).repeat(64),
                slot.mimeType()
            );
        }).toList();
    }

    private static List<BimWorkerUploadContracts.UploadObjectTarget>
    uploadTargets() {
        return java.util.stream.IntStream.range(
            0,
            BimWorkerUploadContracts.UploadSlot.values().length
        ).mapToObj(index -> new BimWorkerUploadContracts.UploadObjectTarget(
            BimWorkerUploadContracts.UploadSlot.values()[index],
            opaque(
                "bimuploadobject_",
                "012345678".charAt(index)
            )
        )).toList();
    }

    private static String opaque(String prefix, char value) {
        return prefix + String.valueOf(value).repeat(64);
    }
}
