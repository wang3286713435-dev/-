package com.zhuoyu.delivery.visualization.bimlw.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerAttemptContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerErrorCode;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerUploadContracts;
import com.zhuoyu.delivery.visualization.bimlw.transfer.persistence.BimWorkerUploadLedgerRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class DurableBimWorkerArtifactUploadServiceTest {

    private static final Instant NOW = Instant.parse("2026-08-08T00:00:00Z");

    @Test
    void acceptedFinalizeStillReauthorizesTheCurrentWorkerBeforeReplying() {
        BimWorkerAttemptAccessPort authority = mock(
            BimWorkerAttemptAccessPort.class
        );
        when(authority.authorize(org.mockito.ArgumentMatchers.any()))
            .thenThrow(new IllegalStateException("node binding was revoked"));
        BimWorkerUploadLedgerRepository ledger = mock(
            BimWorkerUploadLedgerRepository.class
        );
        when(ledger.findBySession(sessionHandle()))
            .thenReturn(Optional.of(acceptedSession()));
        DurableBimWorkerArtifactUploadService service = service(
            authority,
            ledger
        );

        assertThatThrownBy(() -> service.finalizeUpload(
            finalizeRequest(),
            binding().nodeId()
        )).isInstanceOf(BimWorkerArtifactUploadException.class)
            .extracting(error ->
                ((BimWorkerArtifactUploadException) error).code())
            .isEqualTo(BimWorkerErrorCode.ATTEMPT_CREDENTIAL_INVALID);
    }

    @Test
    void reconcilesDurableReadyEvidenceAfterTheAttemptTurnsTerminal() {
        BimWorkerAttemptAccessPort authority = mock(
            BimWorkerAttemptAccessPort.class
        );
        when(authority.authorize(any())).thenThrow(
            new IllegalStateException("attempt is already terminal")
        );
        BimWorkerUploadLedgerRepository ledger = mock(
            BimWorkerUploadLedgerRepository.class
        );
        when(ledger.findBySession(sessionHandle())).thenReturn(
            Optional.of(outcomeUnknownSession())
        );
        BimWorkerArtifactPublicationHandoffPort publication = mock(
            BimWorkerArtifactPublicationHandoffPort.class
        );
        when(publication.resolve(any())).thenReturn(Optional.of(
            new BimWorkerArtifactPublicationHandoffPort.PublicationDecision(
                commandHandle(),
                batchHandle(),
                BimWorkerArtifactPublicationHandoffPort.PublicationState
                    .ACCEPTED
            )
        ));
        DurableBimWorkerArtifactUploadService service = service(
            authority,
            ledger,
            publication
        );

        assertThat(service.finalizeUpload(
            finalizeRequest(),
            binding().nodeId()
        ).state()).isEqualTo(
            BimWorkerUploadContracts.FinalizeState.UPLOAD_COMPLETE
        );
        verifyNoInteractions(authority);
    }

    @Test
    void aRestartReconstructsTheExactExistingUploadSessionWithoutRestaging() {
        byte[] tokenKey = "r".repeat(32).getBytes(StandardCharsets.UTF_8);
        BimWorkerOpaqueTokenDeriver tokens = new BimWorkerOpaqueTokenDeriver(
            tokenKey
        );
        BimWorkerUploadContracts.MultipartCreateRequest firstRequest =
            createRequest('a');
        BimWorkerUploadContracts.MultipartCreateRequest retryRequest =
            createRequest('b');
        BimWorkerAttemptAccessPort.AuthorizedAttempt authorized =
            authorizedAttempt();
        BimWorkerUploadLedgerRepository.UploadSnapshot durable =
            uploadSnapshot(firstRequest, authorized, tokens);
        BimWorkerAttemptAccessPort authority = mock(
            BimWorkerAttemptAccessPort.class
        );
        when(authority.authorize(any())).thenReturn(authorized);
        BimWorkerUploadLedgerRepository ledger = mock(
            BimWorkerUploadLedgerRepository.class
        );
        when(ledger.findByCommand(firstRequest.commandHandle()))
            .thenReturn(Optional.of(durable));
        BimWorkerRequestReplayPort firstReplay = mock(
            BimWorkerRequestReplayPort.class
        );
        BimWorkerRequestReplayPort retryReplay = mock(
            BimWorkerRequestReplayPort.class
        );
        when(firstReplay.consume(any())).thenReturn(true);
        when(retryReplay.consume(any())).thenReturn(true);
        BimWorkerArtifactStagingPort firstStaging = mock(
            BimWorkerArtifactStagingPort.class
        );
        BimWorkerArtifactStagingPort retryStaging = mock(
            BimWorkerArtifactStagingPort.class
        );

        BimWorkerUploadContracts.MultipartCreateResponse first = service(
            authority,
            firstStaging,
            firstReplay,
            ledger,
            tokens
        ).create(firstRequest, restartBinding().nodeId());
        BimWorkerUploadContracts.MultipartCreateResponse recovered = service(
            authority,
            retryStaging,
            retryReplay,
            ledger,
            new BimWorkerOpaqueTokenDeriver(tokenKey)
        ).create(retryRequest, restartBinding().nodeId());

        assertThat(recovered.sessionHandle()).isEqualTo(first.sessionHandle());
        assertThat(recovered.batchHandle()).isEqualTo(first.batchHandle());
        assertThat(recovered.uploadCredential()).isEqualTo(
            first.uploadCredential()
        );
        assertThat(recovered.targets()).isEqualTo(first.targets());
        assertThat(recovered.expiresAt()).isEqualTo(first.expiresAt());
        assertThat(first.requiresUpload()).isTrue();
        assertThat(recovered.requiresUpload()).isTrue();
        verifyNoInteractions(firstStaging, retryStaging);
    }

    @Test
    void anExpiredOutcomeUnknownSessionCanReconcileItsExactCompletedUpload() {
        byte[] tokenKey = "r".repeat(32).getBytes(StandardCharsets.UTF_8);
        BimWorkerOpaqueTokenDeriver tokens = new BimWorkerOpaqueTokenDeriver(
            tokenKey
        );
        BimWorkerUploadContracts.MultipartCreateRequest request =
            createRequest('c');
        BimWorkerAttemptAccessPort.AuthorizedAttempt authorized =
            authorizedAttempt();
        BimWorkerUploadLedgerRepository.UploadSnapshot uploading =
            uploadSnapshot(request, authorized, tokens);
        List<BimWorkerUploadLedgerRepository.MemberSnapshot> verified =
            uploading.members().stream()
                .map(member -> new BimWorkerUploadLedgerRepository.MemberSnapshot(
                    member.slotCode(),
                    member.objectHandle(),
                    member.declaredSizeBytes(),
                    member.declaredSha256(),
                    member.declaredMimeType(),
                    2L,
                    member.declaredSizeBytes(),
                    BimWorkerUploadLedgerRepository.MemberState.VERIFIED,
                    1L
                ))
                .toList();
        BimWorkerUploadLedgerRepository.UploadSnapshot outcomeUnknown =
            copySnapshot(
                uploading,
                BimWorkerUploadLedgerRepository.UploadState.OUTCOME_UNKNOWN,
                NOW.minusSeconds(1),
                verified
            );
        BimWorkerAttemptAccessPort authority = mock(
            BimWorkerAttemptAccessPort.class
        );
        when(authority.authorize(any())).thenReturn(authorized);
        BimWorkerUploadLedgerRepository ledger = mock(
            BimWorkerUploadLedgerRepository.class
        );
        when(ledger.findByCommand(request.commandHandle()))
            .thenReturn(Optional.of(outcomeUnknown));
        BimWorkerRequestReplayPort replay = mock(
            BimWorkerRequestReplayPort.class
        );
        when(replay.consume(any())).thenReturn(true);
        BimWorkerArtifactStagingPort staging = mock(
            BimWorkerArtifactStagingPort.class
        );

        BimWorkerUploadContracts.MultipartCreateResponse recovered = service(
            authority,
            staging,
            replay,
            ledger,
            tokens
        ).create(request, authorized.binding().nodeId());

        assertThat(recovered.requiresUpload()).isFalse();
        assertThat(recovered.expiresAt()).isEqualTo(outcomeUnknown.expiresAt());
        verifyNoInteractions(staging);
    }

    private static DurableBimWorkerArtifactUploadService service(
        BimWorkerAttemptAccessPort authority,
        BimWorkerUploadLedgerRepository ledger
    ) {
        return service(
            authority,
            ledger,
            mock(BimWorkerArtifactPublicationHandoffPort.class)
        );
    }

    private static DurableBimWorkerArtifactUploadService service(
        BimWorkerAttemptAccessPort authority,
        BimWorkerUploadLedgerRepository ledger,
        BimWorkerArtifactPublicationHandoffPort publication
    ) {
        return service(
            authority,
            mock(BimWorkerArtifactStagingPort.class),
            mock(BimWorkerRequestReplayPort.class),
            ledger,
            new BimWorkerOpaqueTokenDeriver(
                "k".repeat(32).getBytes(StandardCharsets.UTF_8)
            ),
            publication
        );
    }

    private static DurableBimWorkerArtifactUploadService service(
        BimWorkerAttemptAccessPort authority,
        BimWorkerArtifactStagingPort staging,
        BimWorkerRequestReplayPort replay,
        BimWorkerUploadLedgerRepository ledger,
        BimWorkerOpaqueTokenDeriver tokens
    ) {
        return service(
            authority,
            staging,
            replay,
            ledger,
            tokens,
            mock(BimWorkerArtifactPublicationHandoffPort.class)
        );
    }

    private static DurableBimWorkerArtifactUploadService service(
        BimWorkerAttemptAccessPort authority,
        BimWorkerArtifactStagingPort staging,
        BimWorkerRequestReplayPort replay,
        BimWorkerUploadLedgerRepository ledger,
        BimWorkerOpaqueTokenDeriver tokens,
        BimWorkerArtifactPublicationHandoffPort publication
    ) {
        return new DurableBimWorkerArtifactUploadService(
            authority,
            staging,
            publication,
            replay,
            ledger,
            Clock.fixed(NOW, ZoneOffset.UTC),
            limits(),
            tokens
        );
    }

    private static BimWorkerUploadContracts.MultipartCreateRequest
        createRequest(char requestId) {
        return new BimWorkerUploadContracts.MultipartCreateRequest(
            new BimWorkerProtocolV1.Metadata(
                BimWorkerProtocolV1.VERSION,
                handle("bimrequest_", requestId),
                NOW
            ),
            restartBinding(),
            handle("bimcred_", '8'),
            commandHandle(),
            BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION,
            Arrays.stream(BimWorkerUploadContracts.UploadSlot.values())
                .map(slot -> new BimWorkerUploadContracts.UploadMember(
                    slot,
                    1L,
                    digest(slot.name()),
                    slot.mimeType()
                ))
                .toList(),
            digest("inventory")
        );
    }

    private static BimWorkerAttemptAccessPort.AuthorizedAttempt
        authorizedAttempt() {
        String fencingToken = digest("fencing-token");
        return new BimWorkerAttemptAccessPort.AuthorizedAttempt(
            41L,
            43L,
            503L,
            fencingToken,
            "lease-owner-test",
            restartBinding(),
            new BimWorkerAttemptContracts.SourceDescriptor(
                handle("bimsource_", '1'),
                handle("bimproject_", '2'),
                handle("bimmodel_", '3'),
                handle("bimfile_", '4'),
                handle("bimrevision_", '5'),
                digest("source-binding"),
                BimWorkerAttemptContracts.SourceFormat.IFC,
                128L,
                digest("source-content"),
                "application/ifc"
            ),
            NOW.plus(Duration.ofMinutes(30))
        );
    }

    private static BimWorkerUploadLedgerRepository.UploadSnapshot
        uploadSnapshot(
            BimWorkerUploadContracts.MultipartCreateRequest request,
            BimWorkerAttemptAccessPort.AuthorizedAttempt authorized,
            BimWorkerOpaqueTokenDeriver tokens
        ) {
        String commandIdentity = request.commandHandle();
        String uploadCredential = tokens.derive(
            "bimuploadcred_",
            "upload-credential",
            commandIdentity
        );
        List<BimWorkerUploadLedgerRepository.MemberSnapshot> members =
            request.members().stream()
                .map(member ->
                    new BimWorkerUploadLedgerRepository.MemberSnapshot(
                        member.slot().name(),
                        tokens.derive(
                            "bimuploadobject_",
                            "upload-object-" + member.slot().name(),
                            commandIdentity
                        ),
                        member.sizeBytes(),
                        member.contentSha256(),
                        member.mimeType(),
                        1L,
                        0L,
                        BimWorkerUploadLedgerRepository.MemberState.PENDING,
                        0L
                    )
                )
                .toList();
        return new BimWorkerUploadLedgerRepository.UploadSnapshot(
            1L,
            authorized.jobId(),
            authorized.attemptId(),
            authorized.projectId(),
            authorized.binding().nodeId(),
            authorized.binding().attemptHandle(),
            authorized.binding().leaseEpoch(),
            authorized.binding().fencingTokenDigest(),
            tokens.derive("bimupload_", "upload-session", commandIdentity),
            sha256(uploadCredential),
            tokens.derive("bimbatch_", "upload-batch", commandIdentity),
            commandIdentity,
            request.inventoryDigest(),
            BimWorkerUploadLedgerRepository.UploadState.UPLOADING,
            0L,
            NOW.plus(Duration.ofMinutes(20)),
            members
        );
    }

    private static BimWorkerUploadLedgerRepository.UploadSnapshot copySnapshot(
        BimWorkerUploadLedgerRepository.UploadSnapshot snapshot,
        BimWorkerUploadLedgerRepository.UploadState state,
        Instant expiresAt,
        List<BimWorkerUploadLedgerRepository.MemberSnapshot> members
    ) {
        return new BimWorkerUploadLedgerRepository.UploadSnapshot(
            snapshot.sessionId(),
            snapshot.jobId(),
            snapshot.attemptId(),
            snapshot.projectId(),
            snapshot.nodeHandle(),
            snapshot.attemptHandle(),
            snapshot.leaseEpoch(),
            snapshot.fencingTokenDigest(),
            snapshot.sessionHandle(),
            snapshot.credentialHash(),
            snapshot.batchHandle(),
            snapshot.commandHandle(),
            snapshot.inventoryDigest(),
            state,
            snapshot.rowVersion(),
            expiresAt,
            members
        );
    }

    private static BimWorkerArtifactUploadService.Limits limits() {
        EnumMap<BimWorkerUploadContracts.UploadSlot, Long> slotLimits =
            new EnumMap<>(BimWorkerUploadContracts.UploadSlot.class);
        Arrays.stream(BimWorkerUploadContracts.UploadSlot.values())
            .forEach(slot -> slotLimits.put(slot, 1024L));
        return new BimWorkerArtifactUploadService.Limits(
            Duration.ofMinutes(30),
            Duration.ofMinutes(5),
            5 * 1024 * 1024,
            16,
            4,
            2,
            Map.copyOf(slotLimits),
            BimWorkerUploadContracts.UploadSlot.values().length * 1024L
        );
    }

    private static BimWorkerUploadContracts.MultipartFinalizeRequest
        finalizeRequest() {
        return new BimWorkerUploadContracts.MultipartFinalizeRequest(
            new BimWorkerProtocolV1.Metadata(
                BimWorkerProtocolV1.VERSION,
                handle("bimrequest_", '9'),
                NOW
            ),
            binding(),
            handle("bimcred_", '8'),
            sessionHandle(),
            uploadCredential(),
            batchHandle(),
            commandHandle(),
            digest("inventory")
        );
    }

    private static BimWorkerUploadLedgerRepository.UploadSnapshot
        acceptedSession() {
        List<BimWorkerUploadLedgerRepository.MemberSnapshot> members =
            Arrays.stream(BimWorkerUploadContracts.UploadSlot.values())
                .map(slot ->
                    new BimWorkerUploadLedgerRepository.MemberSnapshot(
                        slot.name(),
                        handle("bimuploadobject_", slot.ordinal() + 1),
                        1L,
                        digest(slot.name()),
                        slot.mimeType(),
                        2L,
                        1L,
                        BimWorkerUploadLedgerRepository.MemberState.VERIFIED,
                        1L
                    ))
                .toList();
        return new BimWorkerUploadLedgerRepository.UploadSnapshot(
            1L,
            41L,
            43L,
            503L,
            binding().nodeId(),
            binding().attemptHandle(),
            binding().leaseEpoch(),
            binding().fencingTokenDigest(),
            sessionHandle(),
            sha256(uploadCredential()),
            batchHandle(),
            commandHandle(),
            digest("inventory"),
            BimWorkerUploadLedgerRepository.UploadState.ACCEPTED,
            9L,
            NOW.plus(Duration.ofMinutes(30)),
            members
        );
    }

    private static BimWorkerUploadLedgerRepository.UploadSnapshot
        outcomeUnknownSession() {
        BimWorkerUploadLedgerRepository.UploadSnapshot accepted =
            acceptedSession();
        return copySnapshot(
            accepted,
            BimWorkerUploadLedgerRepository.UploadState.OUTCOME_UNKNOWN,
            NOW.minus(Duration.ofMinutes(1)),
            accepted.members()
        );
    }

    private static BimWorkerProtocolV1.WorkerBinding binding() {
        return new BimWorkerProtocolV1.WorkerBinding(
            handle("bimnode_", '1'),
            handle("bimattempt_", '2'),
            7L,
            digest("fence")
        );
    }

    private static BimWorkerProtocolV1.WorkerBinding restartBinding() {
        return new BimWorkerProtocolV1.WorkerBinding(
            handle("bimnode_", '1'),
            handle("bimattempt_", '2'),
            7L,
            sha256(digest("fencing-token"))
        );
    }

    private static String sessionHandle() {
        return handle("bimupload_", '3');
    }

    private static String uploadCredential() {
        return handle("bimuploadcred_", '4');
    }

    private static String batchHandle() {
        return handle("bimbatch_", '5');
    }

    private static String commandHandle() {
        return handle("bimcmd_", '6');
    }

    private static String handle(String prefix, char digit) {
        return prefix + String.valueOf(digit).repeat(64);
    }

    private static String handle(String prefix, int value) {
        return prefix + "%064x".formatted(value);
    }

    private static String digest(String value) {
        return sha256(value);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(
                    value.getBytes(StandardCharsets.UTF_8)
                )
            );
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
