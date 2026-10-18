package com.zhuoyu.delivery.visualization.bimlw.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerAttemptContracts;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerUploadContracts;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class BimWorkerArtifactUploadServiceTest {

    private static final Instant NOW = Instant.parse("2026-08-08T00:00:00Z");

    @Test
    void createsOneExactNineSlotSessionBoundToTheAuthorizedAttempt() {
        Fixture fixture = fixture();
        BimWorkerUploadContracts.MultipartCreateRequest request =
            createRequest();

        BimWorkerUploadContracts.MultipartCreateResponse response =
            fixture.service().create(request, binding().nodeId());

        assertThat(response.metadata()).isEqualTo(request.metadata());
        assertThat(response.binding()).isEqualTo(request.binding());
        assertThat(response.batchHandle()).startsWith("bimbatch_");
        assertThat(response.sessionHandle()).startsWith("bimupload_");
        assertThat(response.uploadCredential()).startsWith("bimuploadcred_");
        assertThat(response.targets())
            .extracting(BimWorkerUploadContracts.UploadObjectTarget::slot)
            .containsExactly(BimWorkerUploadContracts.UploadSlot.values());
        assertThat(response.targets())
            .extracting(BimWorkerUploadContracts.UploadObjectTarget::objectHandle)
            .doesNotHaveDuplicates();
        assertThat(fixture.authority().authorizationCount()).isEqualTo(1);
        assertThat(fixture.staging().created()).hasSize(1);
        assertThat(fixture.staging().created().getFirst().members())
            .extracting(BimWorkerArtifactStagingPort.StagingMember::member)
            .containsExactlyElementsOf(request.members());
        assertThat(response.toString())
            .doesNotContain(request.attemptCredential())
            .doesNotContain(response.uploadCredential())
            .doesNotContain("bucket", "objectKey");
    }

    @Test
    void createRejectsAnAuthorityResponseBoundToAnotherNode() {
        Fixture fixture = fixture();
        fixture.authority().returnAnotherNode();

        assertThatThrownBy(() -> fixture.service().create(
            createRequest(),
            binding().nodeId()
        )).isInstanceOf(BimWorkerArtifactUploadException.class)
            .extracting(error -> ((BimWorkerArtifactUploadException) error).code())
            .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                .BimWorkerErrorCode.ATTEMPT_BINDING_MISMATCH);

        assertThat(fixture.staging().created()).isEmpty();
    }

    @Test
    void writesOneExactPartAndReauthorizesBeforeCompletingItsSlot() {
        Fixture fixture = fixture();
        BimWorkerUploadContracts.MultipartCreateResponse session =
            fixture.service().create(createRequest(), binding().nodeId());
        BimWorkerUploadContracts.UploadSlot slot =
            BimWorkerUploadContracts.UploadSlot.PROPERTIES;
        byte[] content = bytes(slot);
        String objectHandle = session.targets().stream()
            .filter(target -> target.slot() == slot)
            .findFirst()
            .orElseThrow()
            .objectHandle();

        BimWorkerUploadContracts.PartUploadResponse response =
            fixture.service().uploadPart(
                new BimWorkerUploadContracts.PartUploadRequest(
                    metadata(),
                    binding(),
                    session.sessionHandle(),
                    session.uploadCredential(),
                    slot,
                    objectHandle,
                    1,
                    0L,
                    content.length,
                    sha256(content),
                    true
                ),
                binding().nodeId(),
                new ByteArrayInputStream(content)
            );

        assertThat(response.slot()).isEqualTo(slot);
        assertThat(response.partNumber()).isEqualTo(1);
        assertThat(response.nextOffset()).isEqualTo(content.length);
        assertThat(response.partReceiptHandle()).startsWith("bimpart_");
        assertThat(fixture.staging().writtenContent().get(slot))
            .containsExactly(content);
        assertThat(fixture.staging().completed())
            .singleElement()
            .satisfies(completed -> {
                assertThat(completed.slot()).isEqualTo(slot);
                assertThat(completed.sizeBytes()).isEqualTo(content.length);
                assertThat(completed.contentSha256()).isEqualTo(sha256(content));
            });
        assertThat(fixture.authority().authorizationCount()).isEqualTo(3);
    }

    @Test
    void exactPartReplayReturnsTheOriginalReceiptWithoutWritingTwice() {
        Fixture fixture = fixture();
        BimWorkerUploadContracts.MultipartCreateResponse session =
            fixture.service().create(createRequest(), binding().nodeId());
        BimWorkerUploadContracts.UploadSlot slot =
            BimWorkerUploadContracts.UploadSlot.RELATIONS;
        byte[] content = bytes(slot);
        BimWorkerUploadContracts.PartUploadRequest request = partRequest(
            session,
            slot,
            content
        );

        BimWorkerUploadContracts.PartUploadResponse first =
            fixture.service().uploadPart(
                request,
                binding().nodeId(),
                new ByteArrayInputStream(content)
            );
        BimWorkerUploadContracts.PartUploadResponse replay =
            fixture.service().uploadPart(
                request,
                binding().nodeId(),
                new ByteArrayInputStream(content)
            );

        assertThat(replay.partReceiptHandle())
            .isEqualTo(first.partReceiptHandle());
        assertThat(replay.nextOffset()).isEqualTo(first.nextOffset());
        assertThat(fixture.staging().appendCount()).isEqualTo(1);
        assertThat(fixture.staging().completed()).hasSize(1);
        assertThat(fixture.authority().authorizationCount()).isEqualTo(4);
    }

    @Test
    void anOutOfOrderPartInvalidatesTheWholeNineSlotSession() {
        Fixture fixture = fixture();
        BimWorkerUploadContracts.MultipartCreateResponse session =
            fixture.service().create(createRequest(), binding().nodeId());
        BimWorkerUploadContracts.UploadSlot slot =
            BimWorkerUploadContracts.UploadSlot.MODEL_METADATA;
        byte[] content = bytes(slot);
        BimWorkerUploadContracts.PartUploadRequest valid = partRequest(
            session,
            slot,
            content
        );
        BimWorkerUploadContracts.PartUploadRequest outOfOrder =
            new BimWorkerUploadContracts.PartUploadRequest(
                valid.metadata(),
                valid.binding(),
                valid.sessionHandle(),
                valid.uploadCredential(),
                valid.slot(),
                valid.objectHandle(),
                2,
                0L,
                valid.length(),
                valid.contentSha256(),
                valid.finalPart()
            );

        assertThatThrownBy(() -> fixture.service().uploadPart(
            outOfOrder,
            binding().nodeId(),
            new ByteArrayInputStream(content)
        )).isInstanceOf(BimWorkerArtifactUploadException.class)
            .hasMessageContaining("sequential");

        assertThatThrownBy(() -> fixture.service().uploadPart(
            valid,
            binding().nodeId(),
            new ByteArrayInputStream(content)
        )).isInstanceOf(BimWorkerArtifactUploadException.class)
            .hasMessageContaining("invalid");
        assertThat(fixture.staging().aborted()).hasSize(1);
    }

    @Test
    void finalizesOnlyAfterAllNineObjectsAreRereadAndVerifiedServerSide() {
        Fixture fixture = fixture();
        BimWorkerUploadContracts.MultipartCreateRequest create = createRequest();
        BimWorkerUploadContracts.MultipartCreateResponse session =
            fixture.service().create(create, binding().nodeId());
        uploadAll(fixture, session);

        BimWorkerUploadContracts.MultipartFinalizeResponse response =
            fixture.service().finalizeUpload(
                finalizeRequest(create, session),
                binding().nodeId()
            );

        assertThat(response.state()).isEqualTo(
            BimWorkerUploadContracts.FinalizeState.UPLOAD_COMPLETE
        );
        assertThat(response.idempotentReplay()).isFalse();
        assertThat(response.batchHandle()).isEqualTo(session.batchHandle());
        assertThat(fixture.staging().verifyCount()).isEqualTo(1);
        assertThat(fixture.publication().candidates())
            .singleElement()
            .satisfies(candidate -> {
                assertThat(candidate.batchHandle())
                    .isEqualTo(session.batchHandle());
                assertThat(candidate.verifiedBatch().members())
                    .hasSize(BimWorkerUploadContracts.UploadSlot.values().length);
                assertThat(candidate.source()).isEqualTo(source());
            });
        assertThat(fixture.authority().authorizationCount()).isEqualTo(21);
    }

    @Test
    void aConflictingFinalizeBindingInvalidatesTheCandidatePackage() {
        Fixture fixture = fixture();
        BimWorkerUploadContracts.MultipartCreateRequest create = createRequest();
        BimWorkerUploadContracts.MultipartCreateResponse session =
            fixture.service().create(create, binding().nodeId());
        uploadAll(fixture, session);
        BimWorkerUploadContracts.MultipartFinalizeRequest valid =
            finalizeRequest(create, session);
        BimWorkerUploadContracts.MultipartFinalizeRequest conflict =
            new BimWorkerUploadContracts.MultipartFinalizeRequest(
                valid.metadata(),
                valid.binding(),
                valid.attemptCredential(),
                valid.sessionHandle(),
                valid.uploadCredential(),
                credential("bimbatch_", 'f'),
                valid.commandHandle(),
                valid.inventoryDigest()
            );

        assertThatThrownBy(() -> fixture.service().finalizeUpload(
            conflict,
            binding().nodeId()
        )).isInstanceOf(BimWorkerArtifactUploadException.class)
            .hasMessageContaining("binding");

        assertThatThrownBy(() -> fixture.service().finalizeUpload(
            valid,
            binding().nodeId()
        )).isInstanceOf(BimWorkerArtifactUploadException.class)
            .hasMessageContaining("invalid");
        assertThat(fixture.staging().aborted()).hasSize(1);
    }

    @Test
    void anIncompletePackageIsRejectedAndCannotResume() {
        Fixture fixture = fixture();
        BimWorkerUploadContracts.MultipartCreateRequest create = createRequest();
        BimWorkerUploadContracts.MultipartCreateResponse session =
            fixture.service().create(create, binding().nodeId());
        byte[] first = bytes(BimWorkerUploadContracts.UploadSlot.FRAGMENTS_MODEL);
        fixture.service().uploadPart(
            partRequest(
                session,
                BimWorkerUploadContracts.UploadSlot.FRAGMENTS_MODEL,
                first
            ),
            binding().nodeId(),
            new ByteArrayInputStream(first)
        );

        assertThatThrownBy(() -> fixture.service().finalizeUpload(
            finalizeRequest(create, session),
            binding().nodeId()
        )).isInstanceOf(BimWorkerArtifactUploadException.class)
            .extracting(error -> ((BimWorkerArtifactUploadException) error).code())
            .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                .BimWorkerErrorCode.UPLOAD_INCOMPLETE);
        assertThat(fixture.publication().candidates()).isEmpty();
        assertThat(fixture.staging().aborted()).hasSize(1);
    }

    @Test
    void aServerRereadDigestMismatchRejectsTheWholePackage() {
        Fixture fixture = fixture();
        BimWorkerUploadContracts.MultipartCreateRequest create = createRequest();
        BimWorkerUploadContracts.MultipartCreateResponse session =
            fixture.service().create(create, binding().nodeId());
        uploadAll(fixture, session);
        fixture.staging().corruptVerification();

        assertThatThrownBy(() -> fixture.service().finalizeUpload(
            finalizeRequest(create, session),
            binding().nodeId()
        )).isInstanceOf(BimWorkerArtifactUploadException.class)
            .extracting(error -> ((BimWorkerArtifactUploadException) error).code())
            .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                .BimWorkerErrorCode.ARTIFACT_SET_DIGEST_MISMATCH);
        assertThat(fixture.publication().candidates()).isEmpty();
        assertThat(fixture.staging().aborted()).hasSize(1);
    }

    @Test
    void losingAttemptAuthorityDuringServerRereadPreventsHandoff() {
        Fixture fixture = fixture();
        BimWorkerUploadContracts.MultipartCreateRequest create = createRequest();
        BimWorkerUploadContracts.MultipartCreateResponse session =
            fixture.service().create(create, binding().nodeId());
        uploadAll(fixture, session);
        fixture.staging().afterVerify(fixture.authority()::deny);

        assertThatThrownBy(() -> fixture.service().finalizeUpload(
            finalizeRequest(create, session),
            binding().nodeId()
        )).isInstanceOf(BimWorkerArtifactUploadException.class)
            .extracting(error -> ((BimWorkerArtifactUploadException) error).code())
            .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                .BimWorkerErrorCode.ATTEMPT_CREDENTIAL_INVALID);
        assertThat(fixture.publication().candidates()).isEmpty();
        assertThat(fixture.staging().aborted()).hasSize(1);
    }

    @Test
    void exactFinalizeReplayDoesNotVerifyOrHandOffTwice() {
        Fixture fixture = fixture();
        BimWorkerUploadContracts.MultipartCreateRequest create = createRequest();
        BimWorkerUploadContracts.MultipartCreateResponse session =
            fixture.service().create(create, binding().nodeId());
        uploadAll(fixture, session);
        BimWorkerUploadContracts.MultipartFinalizeRequest finalize =
            finalizeRequest(create, session);

        BimWorkerUploadContracts.MultipartFinalizeResponse first =
            fixture.service().finalizeUpload(finalize, binding().nodeId());
        BimWorkerUploadContracts.MultipartFinalizeResponse replay =
            fixture.service().finalizeUpload(finalize, binding().nodeId());
        BimWorkerUploadContracts.MultipartCreateResponse recovered =
            fixture.service().create(
                withMetadata(create, metadata('9')),
                binding().nodeId()
            );

        assertThat(first.idempotentReplay()).isFalse();
        assertThat(replay.idempotentReplay()).isTrue();
        assertThat(recovered.requiresUpload()).isFalse();
        assertThat(fixture.staging().verifyCount()).isEqualTo(1);
        assertThat(fixture.publication().candidates()).hasSize(1);
    }

    @Test
    void semanticPublicationIdentityExcludesRenewableLeaseAndAcceptanceTimes() {
        Fixture fixture = fixture();
        BimWorkerUploadContracts.MultipartCreateRequest create = createRequest();
        BimWorkerUploadContracts.MultipartCreateResponse session =
            fixture.service().create(create, binding().nodeId());
        uploadAll(fixture, session);
        fixture.service().finalizeUpload(
            finalizeRequest(create, session),
            binding().nodeId()
        );
        BimWorkerArtifactPublicationHandoffPort.Candidate first =
            fixture.publication().candidates().getFirst();
        BimWorkerAttemptAccessPort.AuthorizedAttempt previous =
            first.authorization();
        BimWorkerAttemptAccessPort.AuthorizedAttempt renewed =
            new BimWorkerAttemptAccessPort.AuthorizedAttempt(
                previous.attemptId(),
                previous.jobId(),
                previous.projectId(),
                previous.fencingToken(),
                previous.leaseOwner(),
                previous.binding(),
                previous.source(),
                previous.leaseExpiresAt().plusSeconds(30)
            );
        BimWorkerArtifactPublicationHandoffPort.Candidate retry =
            new BimWorkerArtifactPublicationHandoffPort.Candidate(
                renewed,
                first.batchHandle(),
                first.commandHandle(),
                first.inventoryDigest(),
                first.verifiedBatch(),
                first.acceptedAt().plusSeconds(30)
            );

        assertThat(retry).isNotEqualTo(first);
        assertThat(retry.semanticCandidateDigest()).isEqualTo(
            first.semanticCandidateDigest()
        );
    }

    @Test
    void anUnknownPublicationOutcomeNeverAbortsTheVerifiedCandidate() {
        Fixture fixture = fixture();
        BimWorkerUploadContracts.MultipartCreateRequest create = createRequest();
        BimWorkerUploadContracts.MultipartCreateResponse session =
            fixture.service().create(create, binding().nodeId());
        uploadAll(fixture, session);
        fixture.publication().failNextAfterAccept();

        assertThatThrownBy(() -> fixture.service().finalizeUpload(
            finalizeRequest(create, session),
            binding().nodeId()
        )).isInstanceOf(BimWorkerArtifactUploadException.class)
            .extracting(error ->
                ((BimWorkerArtifactUploadException) error).code())
            .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                .BimWorkerErrorCode.PUBLICATION_OUTCOME_UNKNOWN);

        assertThat(fixture.staging().aborted()).isEmpty();
        assertThat(fixture.service().finalizeUpload(
            finalizeRequest(create, session),
            binding().nodeId()
        ).state()).isEqualTo(
            BimWorkerUploadContracts.FinalizeState.UPLOAD_COMPLETE
        );
        assertThat(fixture.publication().acceptCount()).isEqualTo(1);
        assertThat(fixture.publication().candidates()).hasSize(1);
        assertThat(fixture.staging().verifyCount()).isEqualTo(1);
        assertThat(fixture.staging().aborted()).isEmpty();
    }

    @Test
    void aDefinitivePublicationRejectionAbortsTheVerifiedCandidate() {
        Fixture fixture = fixture();
        BimWorkerUploadContracts.MultipartCreateRequest create = createRequest();
        BimWorkerUploadContracts.MultipartCreateResponse session =
            fixture.service().create(create, binding().nodeId());
        uploadAll(fixture, session);
        fixture.publication().rejectNext();

        assertThatThrownBy(() -> fixture.service().finalizeUpload(
            finalizeRequest(create, session),
            binding().nodeId()
        )).isInstanceOf(BimWorkerArtifactUploadException.class)
            .extracting(error ->
                ((BimWorkerArtifactUploadException) error).code())
            .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                .BimWorkerErrorCode.PUBLICATION_REJECTED);
        assertThat(fixture.publication().candidates()).isEmpty();
        assertThat(fixture.staging().aborted()).hasSize(1);
    }

    @Test
    void aTypedDefinitivePublicationRejectionAlsoAbortsTheCandidate() {
        Fixture fixture = fixture();
        BimWorkerUploadContracts.MultipartCreateRequest create = createRequest();
        BimWorkerUploadContracts.MultipartCreateResponse session =
            fixture.service().create(create, binding().nodeId());
        uploadAll(fixture, session);
        fixture.publication().throwRejectedNext();

        assertThatThrownBy(() -> fixture.service().finalizeUpload(
            finalizeRequest(create, session),
            binding().nodeId()
        )).isInstanceOf(BimWorkerArtifactUploadException.class)
            .extracting(error ->
                ((BimWorkerArtifactUploadException) error).code())
            .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                .BimWorkerErrorCode.PUBLICATION_REJECTED);
        assertThat(fixture.staging().aborted()).hasSize(1);
    }

    @Test
    void anExplicitUnknownPublicationDecisionKeepsTheCandidateRetryable() {
        Fixture fixture = fixture();
        BimWorkerUploadContracts.MultipartCreateRequest create = createRequest();
        BimWorkerUploadContracts.MultipartCreateResponse session =
            fixture.service().create(create, binding().nodeId());
        uploadAll(fixture, session);
        fixture.publication().returnUnknownNext();

        assertThatThrownBy(() -> fixture.service().finalizeUpload(
            finalizeRequest(create, session),
            binding().nodeId()
        )).isInstanceOf(BimWorkerArtifactUploadException.class)
            .extracting(error ->
                ((BimWorkerArtifactUploadException) error).code())
            .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                .BimWorkerErrorCode.PUBLICATION_OUTCOME_UNKNOWN);
        assertThat(fixture.staging().aborted()).isEmpty();

        assertThat(fixture.service().finalizeUpload(
            finalizeRequest(create, session),
            binding().nodeId()
        ).state()).isEqualTo(
            BimWorkerUploadContracts.FinalizeState.UPLOAD_COMPLETE
        );
    }

    @Test
    void aPublicationDecisionForAnotherCommandInvalidatesTheSession() {
        Fixture fixture = fixture();
        BimWorkerUploadContracts.MultipartCreateRequest create = createRequest();
        BimWorkerUploadContracts.MultipartCreateResponse session =
            fixture.service().create(create, binding().nodeId());
        uploadAll(fixture, session);
        fixture.publication().returnMismatchedNext();

        assertThatThrownBy(() -> fixture.service().finalizeUpload(
            finalizeRequest(create, session),
            binding().nodeId()
        )).isInstanceOf(BimWorkerArtifactUploadException.class)
            .extracting(error ->
                ((BimWorkerArtifactUploadException) error).code())
            .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                .BimWorkerErrorCode.ARTIFACT_SET_INVALID);
        assertThat(fixture.staging().aborted()).hasSize(1);
    }

    @Test
    void aBodyDigestMismatchInvalidatesTheSessionBeforeObjectCompletion() {
        Fixture fixture = fixture();
        BimWorkerUploadContracts.MultipartCreateResponse session =
            fixture.service().create(createRequest(), binding().nodeId());
        BimWorkerUploadContracts.UploadSlot slot =
            BimWorkerUploadContracts.UploadSlot.QUALITY_REPORT;
        byte[] declared = bytes(slot);
        byte[] altered = declared.clone();
        altered[0] ^= 1;
        BimWorkerUploadContracts.PartUploadRequest request = partRequest(
            session,
            slot,
            declared
        );

        assertThatThrownBy(() -> fixture.service().uploadPart(
            request,
            binding().nodeId(),
            new ByteArrayInputStream(altered)
        )).isInstanceOf(BimWorkerArtifactUploadException.class)
            .extracting(error -> ((BimWorkerArtifactUploadException) error).code())
            .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                .BimWorkerErrorCode.UPLOAD_PART_MISMATCH);
        assertThat(fixture.staging().completed()).isEmpty();
        assertThat(fixture.staging().aborted()).hasSize(1);
    }

    @Test
    void globalAndPerSessionBackpressureRejectExtraConcurrentParts()
        throws Exception {
        Fixture global = fixture(1, 1);
        BimWorkerUploadContracts.MultipartCreateResponse first =
            global.service().create(createRequest('2'), binding().nodeId());
        BimWorkerUploadContracts.MultipartCreateResponse second =
            global.service().create(createRequest('3'), binding().nodeId());
        global.staging().blockNextAppend();
        CompletableFuture<BimWorkerUploadContracts.PartUploadResponse> active =
            CompletableFuture.supplyAsync(() -> {
                byte[] content = bytes(
                    BimWorkerUploadContracts.UploadSlot.PROPERTIES
                );
                return global.service().uploadPart(
                    partRequest(
                        first,
                        BimWorkerUploadContracts.UploadSlot.PROPERTIES,
                        content
                    ),
                    binding().nodeId(),
                    new ByteArrayInputStream(content)
                );
            });
        global.staging().awaitAppendStarted();
        byte[] other = bytes(BimWorkerUploadContracts.UploadSlot.RELATIONS);
        assertThatThrownBy(() -> global.service().uploadPart(
            partRequest(
                second,
                BimWorkerUploadContracts.UploadSlot.RELATIONS,
                other
            ),
            binding().nodeId(),
            new ByteArrayInputStream(other)
        )).isInstanceOf(BimWorkerArtifactUploadException.class)
            .extracting(error -> ((BimWorkerArtifactUploadException) error).code())
            .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                .BimWorkerErrorCode.UPLOAD_BACKPRESSURE);
        global.staging().releaseBlockedAppend();
        active.get(5, TimeUnit.SECONDS);

        Fixture perSession = fixture(2, 1);
        BimWorkerUploadContracts.MultipartCreateResponse session =
            perSession.service().create(createRequest('4'), binding().nodeId());
        perSession.staging().blockNextAppend();
        CompletableFuture<BimWorkerUploadContracts.PartUploadResponse> one =
            CompletableFuture.supplyAsync(() -> {
                byte[] content = bytes(
                    BimWorkerUploadContracts.UploadSlot.PROPERTIES
                );
                return perSession.service().uploadPart(
                    partRequest(
                        session,
                        BimWorkerUploadContracts.UploadSlot.PROPERTIES,
                        content
                    ),
                    binding().nodeId(),
                    new ByteArrayInputStream(content)
                );
            });
        perSession.staging().awaitAppendStarted();
        assertThatThrownBy(() -> perSession.service().uploadPart(
            partRequest(
                session,
                BimWorkerUploadContracts.UploadSlot.RELATIONS,
                other
            ),
            binding().nodeId(),
            new ByteArrayInputStream(other)
        )).isInstanceOf(BimWorkerArtifactUploadException.class)
            .extracting(error -> ((BimWorkerArtifactUploadException) error).code())
            .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                .BimWorkerErrorCode.UPLOAD_BACKPRESSURE);
        perSession.staging().releaseBlockedAppend();
        one.get(5, TimeUnit.SECONDS);
    }

    @Test
    void losingAuthorityBeforeAWritePermanentlyInvalidatesTheSession() {
        Fixture fixture = fixture();
        BimWorkerUploadContracts.MultipartCreateResponse session =
            fixture.service().create(createRequest(), binding().nodeId());
        BimWorkerUploadContracts.UploadSlot slot =
            BimWorkerUploadContracts.UploadSlot.PREVIEW_IMAGE;
        byte[] content = bytes(slot);
        BimWorkerUploadContracts.PartUploadRequest request = partRequest(
            session,
            slot,
            content
        );
        fixture.authority().deny();

        assertThatThrownBy(() -> fixture.service().uploadPart(
            request,
            binding().nodeId(),
            new ByteArrayInputStream(content)
        )).isInstanceOf(BimWorkerArtifactUploadException.class);
        fixture.authority().allow();

        assertThatThrownBy(() -> fixture.service().uploadPart(
            request,
            binding().nodeId(),
            new ByteArrayInputStream(content)
        )).isInstanceOf(BimWorkerArtifactUploadException.class)
            .hasMessageContaining("invalid");
        assertThat(fixture.staging().aborted()).hasSize(1);
    }

    @Test
    void aLargeObjectUsesStrictSequentialMultipartBoundaries() {
        Fixture fixture = fixture();
        int partSize = 5 * 1024 * 1024;
        byte[] whole = new byte[partSize + 7];
        for (int index = 0; index < whole.length; index++) {
            whole[index] = (byte) (index % 251);
        }
        BimWorkerUploadContracts.UploadSlot slot =
            BimWorkerUploadContracts.UploadSlot.FRAGMENTS_MODEL;
        BimWorkerUploadContracts.MultipartCreateRequest create =
            createRequestWithMember(slot, whole);
        BimWorkerUploadContracts.MultipartCreateResponse session =
            fixture.service().create(create, binding().nodeId());
        String objectHandle = session.targets().getFirst().objectHandle();
        byte[] first = Arrays.copyOfRange(whole, 0, partSize);
        byte[] second = Arrays.copyOfRange(whole, partSize, whole.length);

        fixture.service().uploadPart(
            new BimWorkerUploadContracts.PartUploadRequest(
                metadata(), binding(), session.sessionHandle(),
                session.uploadCredential(), slot, objectHandle, 1, 0L,
                first.length, sha256(first), false
            ),
            binding().nodeId(),
            new ByteArrayInputStream(first)
        );
        fixture.service().uploadPart(
            new BimWorkerUploadContracts.PartUploadRequest(
                metadata(), binding(), session.sessionHandle(),
                session.uploadCredential(), slot, objectHandle, 2, partSize,
                second.length, sha256(second), true
            ),
            binding().nodeId(),
            new ByteArrayInputStream(second)
        );

        assertThat(fixture.staging().writes())
            .extracting(
                BimWorkerArtifactStagingPort.WritePart::partNumber,
                BimWorkerArtifactStagingPort.WritePart::offset,
                BimWorkerArtifactStagingPort.WritePart::finalPart
            )
            .containsExactly(
                org.assertj.core.groups.Tuple.tuple(1, 0L, false),
                org.assertj.core.groups.Tuple.tuple(2, (long) partSize, true)
            );
        assertThat(fixture.staging().completed())
            .singleElement()
            .satisfies(completed -> {
                assertThat(completed.sizeBytes()).isEqualTo(whole.length);
                assertThat(completed.contentSha256()).isEqualTo(sha256(whole));
            });
    }

    @Test
    void aStagingCreateFailureIsSanitizedAndSchedulesWholeBatchCleanup() {
        Fixture fixture = fixture();
        fixture.staging().failCreate();

        assertThatThrownBy(() -> fixture.service().create(
            createRequest(),
            binding().nodeId()
        )).isInstanceOf(BimWorkerArtifactUploadException.class)
            .hasMessageNotContaining("bucket")
            .hasMessageNotContaining("objectKey")
            .hasMessageNotContaining("secret")
            .extracting(error -> ((BimWorkerArtifactUploadException) error).code())
            .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                .BimWorkerErrorCode.ARTIFACT_SET_INVALID);
        assertThat(fixture.staging().aborted()).hasSize(1);
    }

    @Test
    void createRequestIdentityIsAtomicallyConsumedOnlyOnce() {
        Fixture fixture = fixture();
        BimWorkerUploadContracts.MultipartCreateRequest request =
            createRequest();

        fixture.service().create(request, binding().nodeId());

        assertThatThrownBy(() -> fixture.service().create(
            request,
            binding().nodeId()
        )).isInstanceOf(BimWorkerArtifactUploadException.class)
            .extracting(error ->
                ((BimWorkerArtifactUploadException) error).code())
            .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                .BimWorkerErrorCode.REQUEST_REPLAYED);
        assertThat(fixture.replay().consumeCount()).isEqualTo(2);
        assertThat(fixture.staging().created()).hasSize(1);
    }

    @Test
    void sameCreateCommandWithFreshRequestMetadataReturnsTheSameSession() {
        Fixture fixture = fixture();
        BimWorkerUploadContracts.MultipartCreateRequest firstRequest =
            createRequest();
        BimWorkerUploadContracts.MultipartCreateResponse first =
            fixture.service().create(firstRequest, binding().nodeId());
        BimWorkerUploadContracts.MultipartCreateRequest retryRequest =
            withMetadata(firstRequest, metadata('9'));

        BimWorkerUploadContracts.MultipartCreateResponse retry =
            fixture.service().create(retryRequest, binding().nodeId());

        assertThat(retry.metadata()).isEqualTo(retryRequest.metadata());
        assertThat(retry.batchHandle()).isEqualTo(first.batchHandle());
        assertThat(retry.sessionHandle()).isEqualTo(first.sessionHandle());
        assertThat(retry.uploadCredential()).isEqualTo(first.uploadCredential());
        assertThat(first.requiresUpload()).isTrue();
        assertThat(retry.requiresUpload()).isTrue();
        assertThat(fixture.replay().consumeCount()).isEqualTo(2);
        assertThat(fixture.staging().created()).hasSize(1);
    }

    @Test
    void createRejectsADeclaredArtifactAboveItsSemanticSizeLimit() {
        Fixture fixture = fixture();
        BimWorkerUploadContracts.MultipartCreateRequest base = createRequest();
        BimWorkerUploadContracts.UploadSlot slot =
            BimWorkerUploadContracts.UploadSlot.FRAGMENTS_MODEL;
        List<BimWorkerUploadContracts.UploadMember> oversized =
            base.members().stream()
                .map(member -> member.slot() == slot
                    ? new BimWorkerUploadContracts.UploadMember(
                        slot,
                        768L * 1024 * 1024 + 1L,
                        member.contentSha256(),
                        member.mimeType()
                    )
                    : member)
                .toList();
        BimWorkerUploadContracts.MultipartCreateRequest request =
            new BimWorkerUploadContracts.MultipartCreateRequest(
                base.metadata(),
                base.binding(),
                base.attemptCredential(),
                base.commandHandle(),
                base.packageSchemaVersion(),
                oversized,
                base.inventoryDigest()
            );

        assertThatThrownBy(() -> fixture.service().create(
            request,
            binding().nodeId()
        )).isInstanceOf(BimWorkerArtifactUploadException.class)
            .extracting(error ->
                ((BimWorkerArtifactUploadException) error).code())
            .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                .BimWorkerErrorCode.ARTIFACT_SET_INVALID);
        assertThat(fixture.staging().created()).isEmpty();
        assertThat(fixture.replay().consumeCount()).isZero();
    }

    @Test
    void createRejectsAnAggregateAboveThePackageLimitBeforeAuthOrReplay() {
        Map<BimWorkerUploadContracts.UploadSlot, Long> slotLimits =
            artifactSizeLimits();
        Fixture fixture = fixture(limits(slotLimits, 100L));

        assertThatThrownBy(() -> fixture.service().create(
            createRequest(),
            binding().nodeId()
        )).isInstanceOf(BimWorkerArtifactUploadException.class)
            .extracting(error ->
                ((BimWorkerArtifactUploadException) error).code())
            .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                .BimWorkerErrorCode.ARTIFACT_SET_INVALID);
        assertThat(fixture.authority().authorizationCount()).isZero();
        assertThat(fixture.replay().consumeCount()).isZero();
        assertThat(fixture.staging().created()).isEmpty();
    }

    @Test
    void exactDeclaredSizeBoundariesAreAccepted() {
        BimWorkerUploadContracts.MultipartCreateRequest request =
            createRequest();
        EnumMap<BimWorkerUploadContracts.UploadSlot, Long> exactLimits =
            new EnumMap<>(BimWorkerUploadContracts.UploadSlot.class);
        long total = 0L;
        for (BimWorkerUploadContracts.UploadMember member
            : request.members()) {
            exactLimits.put(member.slot(), member.sizeBytes());
            total += member.sizeBytes();
        }
        Fixture fixture = fixture(limits(exactLimits, total));

        assertThat(fixture.service().create(request, binding().nodeId()))
            .isNotNull();
        assertThat(fixture.staging().created()).hasSize(1);
    }

    @Test
    void uploadSizeLimitConfigurationMustCoverNinePositiveSafeSlots() {
        EnumMap<BimWorkerUploadContracts.UploadSlot, Long> missing =
            new EnumMap<>(artifactSizeLimits());
        missing.remove(BimWorkerUploadContracts.UploadSlot.PREVIEW_IMAGE);
        assertThatThrownBy(() -> limits(missing, 1L))
            .isInstanceOf(IllegalArgumentException.class);

        EnumMap<BimWorkerUploadContracts.UploadSlot, Long> negative =
            new EnumMap<>(artifactSizeLimits());
        negative.put(BimWorkerUploadContracts.UploadSlot.PREVIEW_IMAGE, -1L);
        assertThatThrownBy(() -> limits(negative, 1L))
            .isInstanceOf(IllegalArgumentException.class);

        EnumMap<BimWorkerUploadContracts.UploadSlot, Long> overflowing =
            new EnumMap<>(BimWorkerUploadContracts.UploadSlot.class);
        for (BimWorkerUploadContracts.UploadSlot slot
            : BimWorkerUploadContracts.UploadSlot.values()) {
            overflowing.put(slot, Long.MAX_VALUE);
        }
        assertThatThrownBy(() -> limits(overflowing, Long.MAX_VALUE))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void staleAndFutureCreateMetadataAreRejectedBeforeReplayConsumption() {
        Fixture fixture = fixture();
        BimWorkerUploadContracts.MultipartCreateRequest base = createRequest();
        BimWorkerUploadContracts.MultipartCreateRequest stale = withMetadata(
            base,
            new BimWorkerProtocolV1.Metadata(
                BimWorkerProtocolV1.VERSION,
                credential("bimrequest_", '6'),
                NOW.minus(Duration.ofMinutes(6))
            )
        );
        BimWorkerUploadContracts.MultipartCreateRequest future = withMetadata(
            base,
            new BimWorkerProtocolV1.Metadata(
                BimWorkerProtocolV1.VERSION,
                credential("bimrequest_", '7'),
                NOW.plus(Duration.ofMinutes(6))
            )
        );

        for (BimWorkerUploadContracts.MultipartCreateRequest request
            : List.of(stale, future)) {
            assertThatThrownBy(() -> fixture.service().create(
                request,
                binding().nodeId()
            )).isInstanceOf(BimWorkerArtifactUploadException.class)
                .extracting(error -> ((BimWorkerArtifactUploadException) error).code())
                .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                    .BimWorkerErrorCode.CLOCK_SKEW_TOO_LARGE);
        }
        assertThat(fixture.replay().consumeCount()).isZero();
        assertThat(fixture.staging().created()).isEmpty();
    }

    @Test
    void aLateConflictingPartCannotRollBackAnAcceptedCandidate() {
        Fixture fixture = fixture();
        BimWorkerUploadContracts.MultipartCreateRequest create = createRequest();
        BimWorkerUploadContracts.MultipartCreateResponse session =
            fixture.service().create(create, binding().nodeId());
        uploadAll(fixture, session);
        BimWorkerUploadContracts.MultipartFinalizeRequest finalize =
            finalizeRequest(create, session);
        fixture.service().finalizeUpload(finalize, binding().nodeId());
        BimWorkerUploadContracts.UploadSlot slot =
            BimWorkerUploadContracts.UploadSlot.PROPERTIES;
        byte[] content = bytes(slot);
        BimWorkerUploadContracts.PartUploadRequest original = partRequest(
            session,
            slot,
            content
        );
        BimWorkerUploadContracts.PartUploadRequest conflict =
            new BimWorkerUploadContracts.PartUploadRequest(
                original.metadata(), original.binding(),
                original.sessionHandle(), original.uploadCredential(),
                original.slot(), original.objectHandle(), original.partNumber(),
                original.offset(), original.length(), digest("late-conflict"),
                original.finalPart()
            );

        assertThatThrownBy(() -> fixture.service().uploadPart(
            conflict,
            binding().nodeId(),
            new ByteArrayInputStream(content)
        )).isInstanceOf(BimWorkerArtifactUploadException.class);

        assertThat(fixture.staging().aborted()).isEmpty();
        assertThat(fixture.service().finalizeUpload(
            finalize,
            binding().nodeId()
        ).idempotentReplay()).isTrue();
        assertThat(fixture.publication().candidates()).hasSize(1);
    }

    @Test
    void partsAreBackpressuredWhileCandidateHandoffIsInFlight()
        throws Exception {
        Fixture fixture = fixture();
        BimWorkerUploadContracts.MultipartCreateRequest create = createRequest();
        BimWorkerUploadContracts.MultipartCreateResponse session =
            fixture.service().create(create, binding().nodeId());
        uploadAll(fixture, session);
        BimWorkerUploadContracts.MultipartFinalizeRequest finalize =
            finalizeRequest(create, session);
        fixture.publication().blockNextHandoff();
        CompletableFuture<BimWorkerUploadContracts.MultipartFinalizeResponse>
            finalizing = CompletableFuture.supplyAsync(() ->
                fixture.service().finalizeUpload(finalize, binding().nodeId())
            );
        fixture.publication().awaitHandoffStarted();
        BimWorkerUploadContracts.UploadSlot slot =
            BimWorkerUploadContracts.UploadSlot.PROPERTIES;
        byte[] content = bytes(slot);

        assertThatThrownBy(() -> fixture.service().uploadPart(
            partRequest(session, slot, content),
            binding().nodeId(),
            new ByteArrayInputStream(content)
        )).isInstanceOf(BimWorkerArtifactUploadException.class)
            .extracting(error -> ((BimWorkerArtifactUploadException) error).code())
            .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                .BimWorkerErrorCode.UPLOAD_BACKPRESSURE);
        assertThat(fixture.staging().aborted()).isEmpty();

        fixture.publication().releaseHandoff();
        assertThat(finalizing.get(5, TimeUnit.SECONDS).state()).isEqualTo(
            BimWorkerUploadContracts.FinalizeState.UPLOAD_COMPLETE
        );
    }

    @Test
    void finalizeWaitsForTheLastInFlightPartWithoutInvalidatingTheSession()
        throws Exception {
        Fixture fixture = fixture();
        BimWorkerUploadContracts.MultipartCreateRequest create = createRequest();
        BimWorkerUploadContracts.MultipartCreateResponse session =
            fixture.service().create(create, binding().nodeId());
        BimWorkerUploadContracts.UploadSlot last =
            BimWorkerUploadContracts.UploadSlot.CANDIDATE_MANIFEST;
        for (BimWorkerUploadContracts.UploadSlot slot
            : BimWorkerUploadContracts.UploadSlot.values()) {
            if (slot == last) continue;
            byte[] content = bytes(slot);
            fixture.service().uploadPart(
                partRequest(session, slot, content),
                binding().nodeId(),
                new ByteArrayInputStream(content)
            );
        }
        byte[] lastContent = bytes(last);
        fixture.staging().blockNextAppend();
        CompletableFuture<BimWorkerUploadContracts.PartUploadResponse>
            uploading = CompletableFuture.supplyAsync(() ->
                fixture.service().uploadPart(
                    partRequest(session, last, lastContent),
                    binding().nodeId(),
                    new ByteArrayInputStream(lastContent)
                )
            );
        fixture.staging().awaitAppendStarted();

        try {
            assertThatThrownBy(() -> fixture.service().finalizeUpload(
                finalizeRequest(create, session),
                binding().nodeId()
            )).isInstanceOf(BimWorkerArtifactUploadException.class)
                .extracting(error ->
                    ((BimWorkerArtifactUploadException) error).code())
                .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                    .BimWorkerErrorCode.UPLOAD_BACKPRESSURE);
        } finally {
            fixture.staging().releaseBlockedAppend();
        }

        assertThat(uploading.get(5, TimeUnit.SECONDS).slot()).isEqualTo(last);
        assertThat(fixture.service().finalizeUpload(
            finalizeRequest(create, session),
            binding().nodeId()
        ).state()).isEqualTo(
            BimWorkerUploadContracts.FinalizeState.UPLOAD_COMPLETE
        );
    }

    @Test
    void protocolInvalidationDefersAbortUntilAnActiveAppendHasReturned()
        throws Exception {
        Fixture fixture = fixture();
        BimWorkerUploadContracts.MultipartCreateResponse session =
            fixture.service().create(createRequest(), binding().nodeId());
        BimWorkerUploadContracts.UploadSlot activeSlot =
            BimWorkerUploadContracts.UploadSlot.PROPERTIES;
        byte[] activeContent = bytes(activeSlot);
        fixture.staging().blockNextAppend();
        CompletableFuture<BimWorkerUploadContracts.PartUploadResponse>
            activeUpload = CompletableFuture.supplyAsync(() ->
                fixture.service().uploadPart(
                    partRequest(session, activeSlot, activeContent),
                    binding().nodeId(),
                    new ByteArrayInputStream(activeContent)
                )
            );
        fixture.staging().awaitAppendStarted();

        BimWorkerUploadContracts.UploadSlot conflictingSlot =
            BimWorkerUploadContracts.UploadSlot.RELATIONS;
        byte[] conflictingContent = bytes(conflictingSlot);
        BimWorkerUploadContracts.PartUploadRequest valid = partRequest(
            session,
            conflictingSlot,
            conflictingContent
        );
        BimWorkerUploadContracts.PartUploadRequest outOfOrder =
            new BimWorkerUploadContracts.PartUploadRequest(
                valid.metadata(), valid.binding(), valid.sessionHandle(),
                valid.uploadCredential(), valid.slot(), valid.objectHandle(),
                2, valid.offset(), valid.length(), valid.contentSha256(),
                valid.finalPart()
            );

        assertThatThrownBy(() -> fixture.service().uploadPart(
            outOfOrder,
            binding().nodeId(),
            new ByteArrayInputStream(conflictingContent)
        )).isInstanceOf(BimWorkerArtifactUploadException.class)
            .extracting(error ->
                ((BimWorkerArtifactUploadException) error).code())
            .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                .BimWorkerErrorCode.UPLOAD_PART_OUT_OF_ORDER);
        assertThat(fixture.staging().aborted()).isEmpty();

        fixture.staging().releaseBlockedAppend();
        assertThatThrownBy(() -> activeUpload.get(5, TimeUnit.SECONDS))
            .hasCauseInstanceOf(BimWorkerArtifactUploadException.class);
        assertThat(fixture.staging().aborted()).hasSize(1);
        assertThat(fixture.staging().appendCount()).isEqualTo(1);
    }

    @Test
    void aPartPausedBeforeAdmissionCannotWriteAfterFinalizeAbortsTheBatch()
        throws Exception {
        CountDownLatch admissionReached = new CountDownLatch(1);
        CountDownLatch admissionRelease = new CountDownLatch(1);
        Fixture fixture = fixture(
            limits(artifactSizeLimits(), 1_600L * 1024 * 1024),
            () -> {
                admissionReached.countDown();
                try {
                    if (!admissionRelease.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException(
                            "part admission timed out"
                        );
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
            }
        );
        BimWorkerUploadContracts.MultipartCreateRequest create = createRequest();
        BimWorkerUploadContracts.MultipartCreateResponse session =
            fixture.service().create(create, binding().nodeId());
        BimWorkerUploadContracts.UploadSlot slot =
            BimWorkerUploadContracts.UploadSlot.PROPERTIES;
        byte[] content = bytes(slot);
        CompletableFuture<BimWorkerUploadContracts.PartUploadResponse> late =
            CompletableFuture.supplyAsync(() -> fixture.service().uploadPart(
                partRequest(session, slot, content),
                binding().nodeId(),
                new ByteArrayInputStream(content)
            ));
        assertThat(admissionReached.await(5, TimeUnit.SECONDS)).isTrue();

        assertThatThrownBy(() -> fixture.service().finalizeUpload(
            finalizeRequest(create, session),
            binding().nodeId()
        )).isInstanceOf(BimWorkerArtifactUploadException.class)
            .extracting(error ->
                ((BimWorkerArtifactUploadException) error).code())
            .isEqualTo(com.zhuoyu.delivery.shared.contract.bimlw.worker
                .BimWorkerErrorCode.UPLOAD_INCOMPLETE);
        assertThat(fixture.staging().aborted()).hasSize(1);

        admissionRelease.countDown();
        assertThatThrownBy(() -> late.get(5, TimeUnit.SECONDS))
            .hasCauseInstanceOf(BimWorkerArtifactUploadException.class);
        assertThat(fixture.staging().appendCount()).isZero();
        assertThat(fixture.staging().aborted()).hasSize(1);
    }

    private static Fixture fixture() {
        return fixture(4, 2);
    }

    private static Fixture fixture(
        int maxConcurrentParts,
        int maxConcurrentPartsPerSession
    ) {
        return fixture(new BimWorkerArtifactUploadService.Limits(
            Duration.ofMinutes(30),
            Duration.ofMinutes(5),
            5 * 1024 * 1024,
            16,
            maxConcurrentParts,
            maxConcurrentPartsPerSession,
            artifactSizeLimits(),
            1_600L * 1024 * 1024
        ));
    }

    private static Fixture fixture(
        BimWorkerArtifactUploadService.Limits limits
    ) {
        return fixture(limits, () -> { });
    }

    private static Fixture fixture(
        BimWorkerArtifactUploadService.Limits limits,
        Runnable beforePartClaim
    ) {
        FakeAttemptAuthority authority = new FakeAttemptAuthority();
        FakeStagingPort staging = new FakeStagingPort();
        FakePublicationHandoff publication = new FakePublicationHandoff();
        FakeRequestReplayPort replay = new FakeRequestReplayPort();
        AtomicInteger sequence = new AtomicInteger();
        BimWorkerArtifactUploadService service =
            new BimWorkerArtifactUploadService(
                authority,
                staging,
                publication,
                replay,
                Clock.fixed(NOW, ZoneOffset.UTC),
                limits,
                prefix -> prefix + hexDigit(sequence.incrementAndGet()),
                beforePartClaim
            );
        return new Fixture(service, authority, staging, publication, replay);
    }

    private static BimWorkerArtifactUploadService.Limits limits(
        Map<BimWorkerUploadContracts.UploadSlot, Long> slotLimits,
        long packageLimit
    ) {
        return new BimWorkerArtifactUploadService.Limits(
            Duration.ofMinutes(30),
            Duration.ofMinutes(5),
            5 * 1024 * 1024,
            16,
            4,
            2,
            slotLimits,
            packageLimit
        );
    }

    private static BimWorkerUploadContracts.MultipartCreateRequest createRequest() {
        return createRequest('2');
    }

    private static BimWorkerUploadContracts.MultipartCreateRequest createRequest(
        char commandDigit
    ) {
        return new BimWorkerUploadContracts.MultipartCreateRequest(
            metadata(commandDigit),
            binding(),
            credential("bimcred_", '1'),
            credential("bimcmd_", commandDigit),
            BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION,
            members(),
            digest("inventory")
        );
    }

    private static BimWorkerUploadContracts.MultipartCreateRequest
        createRequestWithMember(
            BimWorkerUploadContracts.UploadSlot replacementSlot,
            byte[] replacement
        ) {
        List<BimWorkerUploadContracts.UploadMember> customized =
            members().stream()
                .map(member -> member.slot() == replacementSlot
                    ? new BimWorkerUploadContracts.UploadMember(
                        replacementSlot,
                        replacement.length,
                        sha256(replacement),
                        replacementSlot.mimeType()
                    )
                    : member)
                .toList();
        return new BimWorkerUploadContracts.MultipartCreateRequest(
            metadata(),
            binding(),
            credential("bimcred_", '1'),
            credential("bimcmd_", '2'),
            BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION,
            customized,
            digest("inventory-large")
        );
    }

    private static BimWorkerUploadContracts.MultipartCreateRequest withMetadata(
        BimWorkerUploadContracts.MultipartCreateRequest request,
        BimWorkerProtocolV1.Metadata metadata
    ) {
        return new BimWorkerUploadContracts.MultipartCreateRequest(
            metadata,
            request.binding(),
            request.attemptCredential(),
            request.commandHandle(),
            request.packageSchemaVersion(),
            request.members(),
            request.inventoryDigest()
        );
    }

    private static List<BimWorkerUploadContracts.UploadMember> members() {
        return Arrays.stream(BimWorkerUploadContracts.UploadSlot.values())
            .map(slot -> {
                byte[] bytes = bytes(slot);
                return new BimWorkerUploadContracts.UploadMember(
                    slot,
                    bytes.length,
                    sha256(bytes),
                    slot.mimeType()
                );
            })
            .toList();
    }

    private static Map<BimWorkerUploadContracts.UploadSlot, Long>
        artifactSizeLimits() {
        EnumMap<BimWorkerUploadContracts.UploadSlot, Long> limits =
            new EnumMap<>(BimWorkerUploadContracts.UploadSlot.class);
        for (BimWorkerUploadContracts.UploadSlot slot
            : BimWorkerUploadContracts.UploadSlot.values()) {
            long maximum = switch (slot) {
                case FRAGMENTS_MODEL -> 768L * 1024 * 1024;
                case THUMBNAIL_IMAGE, PREVIEW_IMAGE -> 32L * 1024 * 1024;
                default -> 128L * 1024 * 1024;
            };
            limits.put(slot, maximum);
        }
        return Map.copyOf(limits);
    }

    private static BimWorkerUploadContracts.PartUploadRequest partRequest(
        BimWorkerUploadContracts.MultipartCreateResponse session,
        BimWorkerUploadContracts.UploadSlot slot,
        byte[] content
    ) {
        String objectHandle = session.targets().stream()
            .filter(target -> target.slot() == slot)
            .findFirst()
            .orElseThrow()
            .objectHandle();
        return new BimWorkerUploadContracts.PartUploadRequest(
            metadata(),
            binding(),
            session.sessionHandle(),
            session.uploadCredential(),
            slot,
            objectHandle,
            1,
            0L,
            content.length,
            sha256(content),
            true
        );
    }

    private static void uploadAll(
        Fixture fixture,
        BimWorkerUploadContracts.MultipartCreateResponse session
    ) {
        for (BimWorkerUploadContracts.UploadSlot slot
            : BimWorkerUploadContracts.UploadSlot.values()) {
            byte[] content = bytes(slot);
            fixture.service().uploadPart(
                partRequest(session, slot, content),
                binding().nodeId(),
                new ByteArrayInputStream(content)
            );
        }
    }

    private static BimWorkerUploadContracts.MultipartFinalizeRequest
        finalizeRequest(
            BimWorkerUploadContracts.MultipartCreateRequest create,
            BimWorkerUploadContracts.MultipartCreateResponse session
        ) {
        return new BimWorkerUploadContracts.MultipartFinalizeRequest(
            metadata(),
            binding(),
            create.attemptCredential(),
            session.sessionHandle(),
            session.uploadCredential(),
            session.batchHandle(),
            create.commandHandle(),
            create.inventoryDigest()
        );
    }

    private static byte[] bytes(BimWorkerUploadContracts.UploadSlot slot) {
        return ("payload:" + slot.name()).getBytes(StandardCharsets.UTF_8);
    }

    private static BimWorkerProtocolV1.Metadata metadata() {
        return metadata('a');
    }

    private static BimWorkerProtocolV1.Metadata metadata(char requestDigit) {
        return new BimWorkerProtocolV1.Metadata(
            BimWorkerProtocolV1.VERSION,
            credential("bimrequest_", requestDigit),
            NOW
        );
    }

    private static BimWorkerProtocolV1.WorkerBinding binding() {
        return new BimWorkerProtocolV1.WorkerBinding(
            credential("bimnode_", 'b'),
            credential("bimattempt_", 'c'),
            7L,
            sha256("9".repeat(64).getBytes(StandardCharsets.UTF_8))
        );
    }

    private static BimWorkerAttemptContracts.SourceDescriptor source() {
        return new BimWorkerAttemptContracts.SourceDescriptor(
            credential("bimsource_", 'd'),
            credential("bimproject_", 'e'),
            credential("bimmodel_", 'f'),
            credential("bimfile_", '1'),
            credential("bimrevision_", '2'),
            digest("source-binding"),
            BimWorkerAttemptContracts.SourceFormat.IFC,
            128L,
            digest("source-content"),
            "application/ifc"
        );
    }

    private static String credential(String prefix, char value) {
        return prefix + String.valueOf(value).repeat(64);
    }

    private static String digest(String value) {
        return sha256(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(byte[] value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(value)
            );
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String hexDigit(int sequence) {
        return "%064x".formatted(sequence);
    }

    private record Fixture(
        BimWorkerArtifactUploadService service,
        FakeAttemptAuthority authority,
        FakeStagingPort staging,
        FakePublicationHandoff publication,
        FakeRequestReplayPort replay
    ) {
    }

    private static final class FakeRequestReplayPort
        implements BimWorkerRequestReplayPort {

        private final java.util.Set<String> consumed =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
        private final AtomicInteger consumeCount = new AtomicInteger();

        @Override
        public boolean consume(Request request) {
            consumeCount.incrementAndGet();
            return consumed.add(
                request.nodeId()
                    + "|"
                    + request.requestId()
                    + "|"
                    + request.operation()
            );
        }

        int consumeCount() {
            return consumeCount.get();
        }
    }

    private static final class FakeAttemptAuthority
        implements BimWorkerAttemptAccessPort {

        private final AtomicInteger authorizationCount = new AtomicInteger();
        private volatile boolean denied;
        private volatile boolean anotherNode;

        @Override
        public AuthorizedAttempt authorize(AuthorizationRequest request) {
            authorizationCount.incrementAndGet();
            if (denied) {
                throw new IllegalStateException("attempt lease was revoked");
            }
            BimWorkerProtocolV1.WorkerBinding authorizedBinding = anotherNode
                ? new BimWorkerProtocolV1.WorkerBinding(
                    credential("bimnode_", 'f'),
                    binding().attemptHandle(),
                    binding().leaseEpoch(),
                    binding().fencingTokenDigest()
                )
                : binding();
            return new AuthorizedAttempt(
                41L,
                43L,
                503L,
                "9".repeat(64),
                "remote-worker-node-b",
                authorizedBinding,
                source(),
                NOW.plus(Duration.ofHours(1))
            );
        }

        int authorizationCount() {
            return authorizationCount.get();
        }

        void deny() {
            denied = true;
        }

        void allow() {
            denied = false;
        }

        void returnAnotherNode() {
            anotherNode = true;
        }
    }

    private static final class FakeStagingPort
        implements BimWorkerArtifactStagingPort {

        private final java.util.ArrayList<CreateBatch> created =
            new java.util.ArrayList<>();
        private final Map<BimWorkerUploadContracts.UploadSlot, byte[]>
            writtenContent = new EnumMap<>(
                BimWorkerUploadContracts.UploadSlot.class
            );
        private final java.util.ArrayList<CompleteObject> completed =
            new java.util.ArrayList<>();
        private final AtomicInteger appendCount = new AtomicInteger();
        private final java.util.ArrayList<WritePart> writes =
            new java.util.ArrayList<>();
        private final java.util.ArrayList<AbortBatch> aborted =
            new java.util.ArrayList<>();
        private final AtomicInteger verifyCount = new AtomicInteger();
        private volatile boolean corruptVerification;
        private volatile Runnable afterVerify = () -> { };
        private volatile CountDownLatch appendStarted = new CountDownLatch(0);
        private volatile CountDownLatch appendRelease = new CountDownLatch(0);
        private volatile boolean failCreate;

        @Override
        public void create(CreateBatch command) {
            created.add(command);
            if (failCreate) {
                throw new IllegalStateException(
                    "secret bucket/objectKey create failed"
                );
            }
        }

        @Override
        public void append(WritePart command, InputStream content) {
            appendCount.incrementAndGet();
            writes.add(command);
            appendStarted.countDown();
            try {
                if (!appendRelease.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("blocked append timed out");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
            try {
                writtenContent.put(command.slot(), content.readAllBytes());
            } catch (java.io.IOException error) {
                throw new IllegalStateException(error);
            }
        }

        @Override
        public void complete(CompleteObject command) {
            completed.add(command);
        }

        @Override
        public VerifiedBatch verify(VerifyBatch command) {
            verifyCount.incrementAndGet();
            List<VerifiedMember> members = command.expectedMembers().stream()
                .map(member -> new VerifiedMember(
                    member.member().slot(),
                    member.objectHandle(),
                    member.member().sizeBytes(),
                    member.member().contentSha256(),
                    member.member().mimeType()
                ))
                .toList();
            if (corruptVerification) {
                java.util.ArrayList<VerifiedMember> corrupted =
                    new java.util.ArrayList<>(members);
                VerifiedMember first = corrupted.getFirst();
                corrupted.set(0, new VerifiedMember(
                    first.slot(),
                    first.objectHandle(),
                    first.sizeBytes(),
                    digest("corrupted-server-reread"),
                    first.mimeType()
                ));
                members = List.copyOf(corrupted);
            }
            VerifiedBatch verified = new VerifiedBatch(
                command.batchHandle(),
                members,
                NOW
            );
            afterVerify.run();
            return verified;
        }

        @Override
        public VerifiedMemberContent openVerified(OpenVerifiedMember command) {
            VerifiedMember member = command.member();
            byte[] content = writtenContent.get(member.slot());
            if (content == null) {
                throw new IllegalStateException("verified content is absent");
            }
            return new VerifiedMemberContent(
                command.batchHandle(),
                member.slot(),
                member.objectHandle(),
                member.sizeBytes(),
                member.contentSha256(),
                member.mimeType(),
                new java.io.ByteArrayInputStream(content)
            );
        }

        @Override
        public void abort(AbortBatch command) {
            aborted.add(command);
        }

        List<CreateBatch> created() {
            return List.copyOf(created);
        }

        Map<BimWorkerUploadContracts.UploadSlot, byte[]> writtenContent() {
            return Map.copyOf(writtenContent);
        }

        List<CompleteObject> completed() {
            return List.copyOf(completed);
        }

        int appendCount() {
            return appendCount.get();
        }

        List<WritePart> writes() {
            return List.copyOf(writes);
        }

        List<AbortBatch> aborted() {
            return List.copyOf(aborted);
        }

        int verifyCount() {
            return verifyCount.get();
        }

        void corruptVerification() {
            corruptVerification = true;
        }

        void afterVerify(Runnable action) {
            afterVerify = action;
        }

        void blockNextAppend() {
            appendStarted = new CountDownLatch(1);
            appendRelease = new CountDownLatch(1);
        }

        void awaitAppendStarted() throws InterruptedException {
            if (!appendStarted.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("append did not start");
            }
        }

        void releaseBlockedAppend() {
            appendRelease.countDown();
        }

        void failCreate() {
            failCreate = true;
        }
    }

    private static final class FakePublicationHandoff
        implements BimWorkerArtifactPublicationHandoffPort {

        private final Map<String, Candidate> candidates =
            new java.util.concurrent.ConcurrentHashMap<>();
        private final AtomicInteger acceptCount = new AtomicInteger();
        private volatile CountDownLatch handoffStarted = new CountDownLatch(0);
        private volatile CountDownLatch handoffRelease = new CountDownLatch(0);
        private volatile boolean failNextAfterAccept;
        private volatile boolean rejectNext;
        private volatile boolean throwRejectedNext;
        private volatile boolean unknownNext;
        private volatile boolean mismatchedNext;

        @Override
        public PublicationDecision accept(Candidate candidate) {
            acceptCount.incrementAndGet();
            if (throwRejectedNext) {
                throwRejectedNext = false;
                throw new BimWorkerArtifactUploadException(
                    com.zhuoyu.delivery.shared.contract.bimlw.worker
                        .BimWorkerErrorCode.PUBLICATION_REJECTED,
                    "publication rejected"
                );
            }
            if (rejectNext) {
                rejectNext = false;
                return new PublicationDecision(
                    candidate.commandHandle(),
                    candidate.batchHandle(),
                    PublicationState.REJECTED
                );
            }
            if (unknownNext) {
                unknownNext = false;
                return new PublicationDecision(
                    candidate.commandHandle(),
                    candidate.batchHandle(),
                    PublicationState.OUTCOME_UNKNOWN
                );
            }
            if (mismatchedNext) {
                mismatchedNext = false;
                return new PublicationDecision(
                    credential("bimcmd_", '9'),
                    candidate.batchHandle(),
                    PublicationState.ACCEPTED
                );
            }
            Candidate existing = candidates.putIfAbsent(
                candidate.commandHandle(),
                candidate
            );
            if (existing != null && !existing.semanticCandidateDigest().equals(
                candidate.semanticCandidateDigest()
            )) {
                return new PublicationDecision(
                    candidate.commandHandle(),
                    candidate.batchHandle(),
                    PublicationState.REJECTED
                );
            }
            if (failNextAfterAccept) {
                failNextAfterAccept = false;
                throw new IllegalStateException(
                    "publication response was lost after accept"
                );
            }
            handoffStarted.countDown();
            try {
                if (!handoffRelease.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("handoff timed out");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
            return new PublicationDecision(
                candidate.commandHandle(),
                candidate.batchHandle(),
                existing == null
                    ? PublicationState.ACCEPTED
                    : PublicationState.ALREADY_ACCEPTED
            );
        }

        @Override
        public java.util.Optional<PublicationDecision> resolve(
            PublicationQuery query
        ) {
            Candidate existing = candidates.get(query.commandHandle());
            if (existing == null) return java.util.Optional.empty();
            if (!existing.batchHandle().equals(query.batchHandle())) {
                return java.util.Optional.of(new PublicationDecision(
                    query.commandHandle(),
                    query.batchHandle(),
                    PublicationState.REJECTED
                ));
            }
            return java.util.Optional.of(new PublicationDecision(
                query.commandHandle(),
                query.batchHandle(),
                PublicationState.ALREADY_ACCEPTED
            ));
        }

        List<Candidate> candidates() {
            return List.copyOf(candidates.values());
        }

        int acceptCount() {
            return acceptCount.get();
        }

        void failNextAfterAccept() {
            failNextAfterAccept = true;
        }

        void rejectNext() {
            rejectNext = true;
        }

        void throwRejectedNext() {
            throwRejectedNext = true;
        }

        void returnUnknownNext() {
            unknownNext = true;
        }

        void returnMismatchedNext() {
            mismatchedNext = true;
        }

        void blockNextHandoff() {
            handoffStarted = new CountDownLatch(1);
            handoffRelease = new CountDownLatch(1);
        }

        void awaitHandoffStarted() throws InterruptedException {
            if (!handoffStarted.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("handoff did not start");
            }
        }

        void releaseHandoff() {
            handoffRelease.countDown();
        }
    }
}
