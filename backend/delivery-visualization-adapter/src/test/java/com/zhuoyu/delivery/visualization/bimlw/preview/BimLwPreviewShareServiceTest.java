package com.zhuoyu.delivery.visualization.bimlw.preview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwDtos.ViewerArtifactCode;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.ReadinessLevel;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwPreviewShareStore.ComponentRecord;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwPreviewShareStore.FixedReadyTarget;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwPreviewShareStore.ShareRecord;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwPreviewShareStore.SessionBinding;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwPreviewShareStore.SessionRecord;
import com.zhuoyu.delivery.visualization.bimlw.viewer.BimLwV2ViewerStore;
import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.InputStreamResource;
import org.springframework.transaction.annotation.Transactional;

class BimLwPreviewShareServiceTest {

    @Test
    void timelineUsesWritableTransactionBecauseItRecordsAudit() throws Exception {
        Method method = BimLwPreviewShareService.class.getMethod(
            "timeline", long.class, long.class, String.class
        );

        Transactional transactional = method.getAnnotation(Transactional.class);

        assertThat(transactional).isNotNull();
        assertThat(transactional.readOnly()).isFalse();
    }

    private static final Instant NOW = Instant.parse("2026-08-27T08:00:00Z");
    private static final long USER = 7L;
    private static final long LEADER = 8L;
    private static final long PROJECT = 505L;
    private static final long MODEL = 74L;
    private static final long FILE = 18497L;
    private static final long REVISION = 73341L;
    private static final long OBJECT_VERSION = 11458L;
    private static final long ARTIFACT_SET = 91L;
    private static final String DIGEST = "a".repeat(64);
    private static final byte[] TOKEN_KEY = new byte[32];

    private final UserAccountRepository accounts = mock(UserAccountRepository.class);
    private final ProjectAccessApplicationService projects = mock(ProjectAccessApplicationService.class);
    private final AuthorizationGateway authorization = mock(AuthorizationGateway.class);
    private final BimLwPreviewShareStore shares = mock(BimLwPreviewShareStore.class);
    private final BimLwV2ViewerStore viewerStore = mock(BimLwV2ViewerStore.class);
    private final StorageService storage = mock(StorageService.class);
    private final AuditLogApplicationService audit = mock(AuditLogApplicationService.class);
    private final BimLwPreviewTokens tokens = new BimLwPreviewTokens(TOKEN_KEY);
    private BimLwPreviewShareService service;

    @BeforeEach
    void setUp() {
        service = new BimLwPreviewShareService(
            accounts, projects, authorization, shares, viewerStore, storage, audit,
            tokens, new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC),
            "https://viewer.zhuoyusmart.top"
        );
        when(accounts.findById(USER)).thenReturn(Optional.of(account(USER)));
        when(accounts.findById(LEADER)).thenReturn(Optional.of(account(LEADER)));
        when(shares.requireFixedReady(
            PROJECT, MODEL, REVISION, ReadinessLevel.INTERACTIVE_READY, true
        )).thenReturn(target("IFC", ARTIFACT_SET, DIGEST));
        when(shares.requireFixedReady(
            PROJECT, MODEL, REVISION, ReadinessLevel.INTERACTIVE_READY, false
        )).thenReturn(target("IFC", ARTIFACT_SET, DIGEST));
    }

    @Test
    void createsOneFixedVersionShareWhoseTokenIsStoredOnlyAsADigest() {
        when(shares.findActiveForUpdate(any())).thenReturn(Optional.empty());
        when(shares.insertShare(any(), anyString(), anyString(), eq(USER), any()))
            .thenAnswer(invocation -> {
                FixedReadyTarget target = invocation.getArgument(0);
                String handle = invocation.getArgument(1);
                String hash = invocation.getArgument(2);
                return share(11L, handle, hash, target, USER, NOW.plusSeconds(3600));
            });

        var result = service.createOrReuse(
            USER, PROJECT, MODEL, REVISION, NOW.plusSeconds(3600)
        );

        assertThat(result.publicUrl())
            .startsWith("https://viewer.zhuoyusmart.top/public/model-preview#")
            .containsOnlyOnce("/public/model-preview");
        String rawToken = result.publicUrl().substring(result.publicUrl().indexOf('#') + 1);
        verify(shares).insertShare(
            any(), eq(result.shareId()), eq(tokens.digest(rawToken)), eq(USER), any()
        );
        assertThat(result.toString()).doesNotContain("projectId", "artifactSetId", "tokenHash");
    }

    @Test
    void resolvesOpaqueModelAndRevisionReferencesInsideTheAuthorizedProject() {
        String modelHandle = "bmm_" + "1".repeat(64);
        String revisionHandle = "bmr_" + "2".repeat(64);
        when(shares.resolveModelId(PROJECT, modelHandle)).thenReturn(MODEL);
        when(shares.resolveRevisionId(PROJECT, MODEL, revisionHandle))
            .thenReturn(REVISION);
        when(shares.findActiveForUpdate(any())).thenReturn(Optional.empty());
        when(shares.insertShare(any(), anyString(), anyString(), eq(USER), any()))
            .thenAnswer(invocation -> share(
                11L, invocation.getArgument(1), invocation.getArgument(2),
                invocation.getArgument(0), USER, NOW.plusSeconds(3600)
            ));

        var result = service.createOrReuse(
            USER, PROJECT, modelHandle, revisionHandle, NOW.plusSeconds(3600)
        );

        assertThat(result.versionLabel()).isEqualTo("V1");
        verify(shares).resolveModelId(PROJECT, modelHandle);
        verify(shares).resolveRevisionId(PROJECT, MODEL, revisionHandle);
    }

    @Test
    void reusesTheSingleActiveShareForTheSameFixedReadyVersion() {
        FixedReadyTarget target = target("IFC", ARTIFACT_SET, DIGEST);
        String handle = "bmshare_" + "b".repeat(64);
        String token = tokens.shareToken(handle, target);
        ShareRecord existing = share(
            11L, handle, tokens.digest(token), target, USER, NOW.plusSeconds(3600)
        );
        when(shares.findActiveForUpdate(target)).thenReturn(Optional.of(existing));

        var result = service.createOrReuse(
            USER, PROJECT, MODEL, REVISION, NOW.plusSeconds(1800)
        );

        assertThat(result.shareId()).isEqualTo(handle);
        assertThat(result.publicUrl()).endsWith("#" + token);
        verify(shares, never()).insertShare(any(), anyString(), anyString(), anyLong(), any());
    }

    @Test
    void expiresAStaleArtifactBindingBeforeCreatingANewLinkForTheSameRevision() {
        FixedReadyTarget stale = target("IFC", ARTIFACT_SET - 1, "c".repeat(64));
        String handle = "bmshare_" + "c".repeat(64);
        ShareRecord previous = share(
            10L, handle, tokens.digest(tokens.shareToken(handle, stale)), stale,
            USER, NOW.plusSeconds(3600)
        );
        when(shares.findActiveForUpdate(any())).thenReturn(Optional.of(previous));
        when(shares.insertShare(any(), anyString(), anyString(), eq(USER), any()))
            .thenAnswer(invocation -> share(
                12L, invocation.getArgument(1), invocation.getArgument(2),
                invocation.getArgument(0), USER, NOW.plusSeconds(3600)
            ));

        service.createOrReuse(USER, PROJECT, MODEL, REVISION, NOW.plusSeconds(3600));

        verify(shares).expire(10L);
        verify(shares).insertShare(any(), anyString(), anyString(), eq(USER), any());
    }

    @Test
    void refusesPublicSharingForRvtEvenWhenGeometryExists() {
        when(shares.requireFixedReady(
            PROJECT, MODEL, REVISION, ReadinessLevel.INTERACTIVE_READY, true
        )).thenReturn(target("RVT", ARTIFACT_SET, DIGEST));

        assertThatThrownBy(() -> service.createOrReuse(
            USER, PROJECT, MODEL, REVISION, NOW.plusSeconds(3600)
        )).isInstanceOf(BusinessException.class)
            .extracting("code").isEqualTo("BIM_LW_PUBLIC_SHARE_UNSUPPORTED");

        verify(shares, never()).insertShare(any(), anyString(), anyString(), anyLong(), any());
    }

    @Test
    void removedEmployeeCannotManageButPreviouslyDeliveredPublicLinkStillExchanges() {
        FixedReadyTarget target = target("IFC", ARTIFACT_SET, DIGEST);
        String handle = "bmshare_" + "d".repeat(64);
        String token = tokens.shareToken(handle, target);
        ShareRecord delivered = share(
            11L, handle, tokens.digest(token), target, USER, NOW.plusSeconds(3600)
        );
        when(accounts.findById(USER)).thenReturn(Optional.empty());
        when(shares.findByTokenHash(tokens.digest(token))).thenReturn(Optional.of(delivered));
        when(shares.insertSession(eq(11L), anyString(), any()))
            .thenReturn(new SessionRecord(21L, 11L, NOW.plusSeconds(900)));

        assertThatThrownBy(() -> service.extend(
            USER, PROJECT, handle, NOW.plusSeconds(7200)
        )).isInstanceOf(BusinessException.class)
            .extracting("code").isEqualTo("CORE_AUTH_UNAUTHORIZED");

        assertThat(service.exchange(token).context().versionLabel()).isEqualTo("V1");
        verify(projects, never()).requireAccessibleProject(USER, PROJECT);
        verify(audit).record(
            PROJECT, "visualization-adapter", "bim_lw.preview.public.exchange",
            "BIM_PREVIEW_SHARE", handle, null, Map.of()
        );
    }

    @Test
    void naturallyExpiredShareIsClosedAndAuditedBeforePublicExchange() {
        FixedReadyTarget target = target("IFC", ARTIFACT_SET, DIGEST);
        String handle = "bmshare_" + "8".repeat(64);
        String token = tokens.shareToken(handle, target);
        ShareRecord expired = share(
            11L, handle, tokens.digest(token), target, USER, NOW.minusSeconds(1)
        );
        when(shares.findByTokenHash(tokens.digest(token))).thenReturn(Optional.of(expired));

        assertThatThrownBy(() -> service.exchange(token))
            .isInstanceOf(BusinessException.class)
            .extracting("code").isEqualTo("BIM_LW_PREVIEW_SHARE_NOT_FOUND");

        verify(shares).expire(11L);
        verify(audit).record(
            PROJECT, "visualization-adapter", "bim_lw.preview.share.expire",
            "BIM_PREVIEW_SHARE", handle, null,
            Map.of("expiredAt", expired.expiresAt().toString())
        );
        verify(shares, never()).insertSession(anyLong(), anyString(), any());
    }

    @Test
    void projectLeaderCanRevokeAnotherEmployeesShareAndItsSessions() {
        ShareRecord delivered = share(
            11L, "bmshare_" + "e".repeat(64), "f".repeat(64),
            target("IFC", ARTIFACT_SET, DIGEST), USER, NOW.plusSeconds(3600)
        );
        when(shares.findByHandle(PROJECT, delivered.shareHandle()))
            .thenReturn(Optional.of(delivered));
        when(authorization.isAllowed(
            LEADER, PROJECT, "TEAM:MANAGE:PROJECT", "PROJECT"
        )).thenReturn(true);
        when(shares.revoke(11L, 0L, LEADER, "MANUAL")).thenReturn(true);

        service.revoke(LEADER, PROJECT, delivered.shareHandle());

        verify(shares).revoke(11L, 0L, LEADER, "MANUAL");
    }

    @Test
    void fixedVersionDriftInvalidatesEveryPublicRead() {
        FixedReadyTarget original = target("IFC", ARTIFACT_SET, DIGEST);
        ShareRecord delivered = share(
            11L, "bmshare_" + "1".repeat(64), "2".repeat(64),
            original, USER, NOW.plusSeconds(3600)
        );
        String sessionToken = "session-token";
        when(shares.findSession(tokens.digest(sessionToken))).thenReturn(Optional.of(
            new SessionBinding(21L, "ACTIVE", NOW.plusSeconds(900), delivered)
        ));
        when(shares.requireFixedReady(
            PROJECT, MODEL, REVISION, ReadinessLevel.INTERACTIVE_READY, false
        )).thenReturn(target("IFC", ARTIFACT_SET + 1, "9".repeat(64)));

        assertThatThrownBy(() -> service.context(sessionToken))
            .isInstanceOf(BusinessException.class)
            .extracting("code").isEqualTo("BIM_LW_PREVIEW_SHARE_SOURCE_INVALID");

        verify(shares, never()).touchSession(anyLong());
    }

    @Test
    void publicArtifactRangeUsesTheExactStoredVersionWithoutExposingCoordinates() {
        FixedReadyTarget target = target("IFC", ARTIFACT_SET, DIGEST);
        ShareRecord delivered = share(
            11L, "bmshare_" + "3".repeat(64), "4".repeat(64),
            target, USER, NOW.plusSeconds(3600)
        );
        String sessionToken = "session-token";
        when(shares.findSession(tokens.digest(sessionToken))).thenReturn(Optional.of(
            new SessionBinding(21L, "ACTIVE", NOW.plusSeconds(900), delivered)
        ));
        var artifact = new BimLwV2ViewerStore.ArtifactRecord(
            71L, "opaque-version", ViewerArtifactCode.FRAGMENTS_MODEL,
            "application/octet-stream", 1_000L, "5".repeat(64)
        );
        when(viewerStore.listArtifacts(ARTIFACT_SET)).thenReturn(List.of(artifact));
        String resourceHandle = tokens.resourceHandle(DIGEST, "FRAGMENTS_MODEL");
        when(storage.openExactStoredObjectRange(
            71L, "application/octet-stream", 1_000L, "5".repeat(64), 100L, 100L
        )).thenReturn(new StorageService.StoredRangeResource(
            new ByteArrayResource(new byte[100]), "application/octet-stream",
            1_000L, 100L, 100L
        ));

        var opened = service.openResource(sessionToken, resourceHandle, "bytes=100-199");

        assertThat(opened.partial()).isTrue();
        assertThat(opened.resource().offset()).isEqualTo(100L);
        verify(storage).openExactStoredObjectRange(
            71L, "application/octet-stream", 1_000L, "5".repeat(64), 100L, 100L
        );
        verify(audit).record(
            PROJECT, "visualization-adapter", "bim_lw.preview.public.resource.read",
            "BIM_PREVIEW_SHARE", delivered.shareHandle(), null,
            Map.of("artifactCode", "FRAGMENTS_MODEL", "partial", true)
        );
    }

    @Test
    void publicResourcesExposeOnlyViewerSafeArtifacts() {
        FixedReadyTarget target = target("IFC", ARTIFACT_SET, DIGEST);
        ShareRecord delivered = share(
            11L, "bmshare_" + "3".repeat(64), "4".repeat(64),
            target, USER, NOW.plusSeconds(3600)
        );
        String sessionToken = "session-token";
        when(shares.findSession(tokens.digest(sessionToken))).thenReturn(Optional.of(
            new SessionBinding(21L, "ACTIVE", NOW.plusSeconds(900), delivered)
        ));
        var fragments = new BimLwV2ViewerStore.ArtifactRecord(
            71L, "opaque-version", ViewerArtifactCode.FRAGMENTS_MODEL,
            "application/octet-stream", 1_000L, "5".repeat(64)
        );
        var manifest = new BimLwV2ViewerStore.ArtifactRecord(
            72L, "opaque-version", ViewerArtifactCode.MANIFEST,
            "application/json", 2_000L, "6".repeat(64)
        );
        when(viewerStore.listArtifacts(ARTIFACT_SET)).thenReturn(List.of(fragments, manifest));

        var catalog = service.resources(sessionToken);

        assertThat(catalog.resources()).singleElement()
            .extracting("artifactCode")
            .isEqualTo(ViewerArtifactCode.FRAGMENTS_MODEL);
        String hiddenHandle = tokens.resourceHandle(DIGEST, ViewerArtifactCode.MANIFEST.name());
        assertThatThrownBy(() -> service.openResource(sessionToken, hiddenHandle, null))
            .isInstanceOf(BusinessException.class)
            .extracting("code").isEqualTo("BIM_LW_VIEWER_RESOURCE_NOT_FOUND");
        verify(storage, never()).openExactStoredObjectRange(
            eq(72L), anyString(), anyLong(), anyString(), anyLong(), anyLong()
        );
    }

    @Test
    void readsTheMatchingPropertyRecordWithoutMaterializingTheRemainingArtifact() {
        String componentRef = "bimcmp_" + "9".repeat(64);
        FixedReadyTarget target = target("IFC", ARTIFACT_SET, DIGEST);
        ShareRecord delivered = share(
            11L, "bmshare_" + "7".repeat(64), "8".repeat(64),
            target, USER, NOW.plusSeconds(3600)
        );
        String sessionToken = "session-token";
        when(shares.findSession(tokens.digest(sessionToken))).thenReturn(Optional.of(
            new SessionBinding(21L, "ACTIVE", NOW.plusSeconds(900), delivered)
        ));
        when(shares.findComponent(ARTIFACT_SET, componentRef)).thenReturn(Optional.of(
            new ComponentRecord(
                1L, componentRef, null, "target", "Target", "IfcWall",
                null, null, null, null, null, null, null, null, null, false
            )
        ));
        byte[] body = ("""
            {"schemaVersion":"bim-lw-properties/1","records":[
              {"localId":"target","attributes":{"Name":"Target wall"},"propertySets":[
                {"name":"Identity","properties":[{"name":"Editor","value":""}]}
              ]},
            """ + " ".repeat(128 * 1024) + """
              {"localId":"unrelated","attributes":{"Name":"Tail"},"propertySets":[]}
            ]}
            """).getBytes(StandardCharsets.UTF_8);
        var artifact = new BimLwV2ViewerStore.ArtifactRecord(
            72L, "opaque-version", ViewerArtifactCode.PROPERTIES,
            "application/json", (long) body.length, "6".repeat(64)
        );
        when(viewerStore.listArtifacts(ARTIFACT_SET)).thenReturn(List.of(artifact));
        when(storage.openExactStoredObjectRange(
            72L, "application/json", (long) body.length, "6".repeat(64),
            0L, (long) body.length
        )).thenReturn(new StorageService.StoredRangeResource(
            new InputStreamResource(new FailAfterInputStream(body, 32 * 1024)),
            "application/json", body.length, 0L, body.length
        ));

        var result = service.properties(sessionToken, componentRef);

        assertThat(result.groups()).element(0)
            .satisfies(group -> assertThat(group.items()).singleElement()
                .satisfies(item -> assertThat(item.value()).isEqualTo("Target wall")));
        assertThat(result.groups()).element(1)
            .satisfies(group -> assertThat(group.items()).singleElement()
                .satisfies(item -> {
                    assertThat(item.name()).isEqualTo("Editor");
                    assertThat(item.value()).isEqualTo("-");
                }));
    }

    @Test
    void openResourcePrefersCosMirrorAndFallsBackToMinioWhenCosUnavailable() throws Exception {
        byte[] cosBytes = "cos-fragments".getBytes(StandardCharsets.UTF_8);
        byte[] minioBytes = "minio-fragments".getBytes(StandardCharsets.UTF_8);
        BimLwCosArtifactMirror mirror = mock(BimLwCosArtifactMirror.class);
        service.setCosArtifactMirror(mirror);

        FixedReadyTarget fixed = target("IFC", ARTIFACT_SET, DIGEST);
        ShareRecord delivered = share(
            11L, "bmshare_" + "3".repeat(64), "4".repeat(64), fixed, USER, NOW.plusSeconds(3600)
        );
        String sessionToken = "session-token";
        when(shares.findSession(tokens.digest(sessionToken))).thenReturn(Optional.of(
            new SessionBinding(21L, "ACTIVE", NOW.plusSeconds(900), delivered)
        ));
        var artifact = new BimLwV2ViewerStore.ArtifactRecord(
            71L, "v1", ViewerArtifactCode.FRAGMENTS_MODEL,
            "application/octet-stream", (long) cosBytes.length, "5".repeat(64)
        );
        when(viewerStore.listArtifacts(ARTIFACT_SET)).thenReturn(List.of(artifact));
        String handle = tokens.resourceHandle(DIGEST, ViewerArtifactCode.FRAGMENTS_MODEL.name());
        String cosRef = "collab/v1/temp-bim/505/" + DIGEST + "/FRAGMENTS_MODEL";
        when(mirror.resolveCosObjectRef(PROJECT, DIGEST, ViewerArtifactCode.FRAGMENTS_MODEL))
            .thenReturn(Optional.of(cosRef));
        when(mirror.openRange(cosRef, "application/octet-stream", (long) cosBytes.length, 0L, (long) cosBytes.length))
            .thenReturn(Optional.of(new StorageService.StoredRangeResource(
                new ByteArrayResource(cosBytes), "application/octet-stream", cosBytes.length, 0L, cosBytes.length
            )));

        var fromCos = service.openResource(sessionToken, handle, null);
        assertThat(fromCos.resource().resource().getContentAsByteArray()).isEqualTo(cosBytes);
        verify(storage, never()).openExactStoredObjectRange(anyLong(), anyString(), anyLong(), anyString(), anyLong(), anyLong());

        when(mirror.openRange(cosRef, "application/octet-stream", (long) cosBytes.length, 0L, (long) cosBytes.length))
            .thenReturn(Optional.empty());
        when(storage.openExactStoredObjectRange(
            71L, "application/octet-stream", (long) cosBytes.length, "5".repeat(64), 0L, (long) cosBytes.length
        )).thenReturn(new StorageService.StoredRangeResource(
            new ByteArrayResource(minioBytes), "application/octet-stream", minioBytes.length, 0L, minioBytes.length
        ));

        var fromMinioFallback = service.openResource(sessionToken, handle, null);
        assertThat(fromMinioFallback.resource().resource().getContentAsByteArray()).isEqualTo(minioBytes);

        // delivery=local explicit bypass skips COS mirror even when COS mirror is available
        service.openResource(sessionToken, handle, null, false);
        verify(storage, org.mockito.Mockito.times(2)).openExactStoredObjectRange(
            71L, "application/octet-stream", (long) cosBytes.length, "5".repeat(64), 0L, (long) cosBytes.length
        );
    }

    @Test
    void resolveCosRedirectSignsHttpsUrlClampedToFiveMinutesAndAuditsRedirect() {
        BimLwCosArtifactMirror mirror = mock(BimLwCosArtifactMirror.class);
        service.setCosArtifactMirror(mirror);

        FixedReadyTarget fixed = target("IFC", ARTIFACT_SET, DIGEST);
        ShareRecord delivered = share(
            11L, "bmshare_" + "3".repeat(64), "4".repeat(64), fixed, USER, NOW.plusSeconds(3600)
        );
        String sessionToken = "session-token";
        when(shares.findSession(tokens.digest(sessionToken))).thenReturn(Optional.of(
            new SessionBinding(21L, "ACTIVE", NOW.plusSeconds(900), delivered)
        ));
        var artifact = new BimLwV2ViewerStore.ArtifactRecord(
            71L, "v1", ViewerArtifactCode.FRAGMENTS_MODEL,
            "application/octet-stream", 1024L, "5".repeat(64)
        );
        when(viewerStore.listArtifacts(ARTIFACT_SET)).thenReturn(List.of(artifact));
        String handle = tokens.resourceHandle(DIGEST, ViewerArtifactCode.FRAGMENTS_MODEL.name());
        String cosRef = "collab/v1/temp-bim/505/" + DIGEST + "/FRAGMENTS_MODEL";
        URI signed = URI.create("https://bucket-123.cos.ap-guangzhou.myqcloud.com/" + cosRef + "?q-sign-time=1;2");
        when(mirror.resolveCosObjectRef(PROJECT, DIGEST, ViewerArtifactCode.FRAGMENTS_MODEL))
            .thenReturn(Optional.of(cosRef));
        when(mirror.signGet(cosRef, Duration.ofMinutes(5))).thenReturn(Optional.of(signed));

        Optional<URI> resolved = service.resolveCosRedirect(sessionToken, handle);

        assertThat(resolved).contains(signed);
        verify(mirror).signGet(cosRef, Duration.ofMinutes(5));
        verify(audit).record(
            PROJECT, "visualization-adapter", "bim_lw.preview.public.resource.redirect",
            "BIM_PREVIEW_SHARE", delivered.shareHandle(), null,
            Map.of("artifactCode", "FRAGMENTS_MODEL", "source", "cos")
        );
    }

    private static final class FailAfterInputStream extends FilterInputStream {
        private final int limit;
        private int consumed;

        private FailAfterInputStream(byte[] body, int limit) {
            super(new ByteArrayInputStream(body));
            this.limit = limit;
        }

        @Override
        public int read() throws IOException {
            requireWithinLimit(1);
            int value = super.read();
            if (value >= 0) consumed++;
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            requireWithinLimit(length);
            int read = super.read(buffer, offset, length);
            if (read > 0) consumed += read;
            return read;
        }

        private void requireWithinLimit(int requested) throws IOException {
            if (consumed + requested > limit) {
                throw new IOException("property reader consumed the unrelated tail");
            }
        }
    }

    private static UserAccount account(long id) {
        return new UserAccount(
            id, "employee-" + id, "{noop}unused", "Employee", "ACTIVE",
            UserAccountType.COMPANY, null, null, NOW, 1L
        );
    }

    private static FixedReadyTarget target(
        String sourceFormat,
        long artifactSetId,
        String digest
    ) {
        return new FixedReadyTarget(
            PROJECT, MODEL, FILE, REVISION, OBJECT_VERSION, artifactSetId, digest,
            "C塔模型", "V1", sourceFormat, ReadinessLevel.INTERACTIVE_READY, NOW, 3L
        );
    }

    private static ShareRecord share(
        long id,
        String handle,
        String hash,
        FixedReadyTarget target,
        long createdBy,
        Instant expiresAt
    ) {
        return new ShareRecord(
            id, handle, hash, target, "ACTIVE", createdBy, expiresAt, NOW, 0L
        );
    }
}
