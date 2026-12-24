package com.zhuoyu.delivery.visualization.bimlw.preview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.user.domain.UserAccount;
import com.zhuoyu.delivery.core.user.domain.UserAccountType;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.shared.contract.bimlw.BimLwPreviewDtos.ReadinessLevel;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwPreviewShareService.SessionAccess;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwPreviewShareStore.FixedReadyTarget;
import com.zhuoyu.delivery.visualization.bimlw.preview.BimLwPreviewShareStore.ShareRecord;
import com.zhuoyu.delivery.visualization.bimlw.preview.PublicBimLwPreviewReviewService.CreateViewpointRequest;
import com.zhuoyu.delivery.visualization.bimlw.preview.PublicBimLwPreviewReviewStore.GuestAccountRecord;
import com.zhuoyu.delivery.visualization.bimlw.preview.PublicBimLwPreviewReviewStore.ReviewSessionRecord;
import com.zhuoyu.delivery.visualization.bimlw.preview.PublicBimLwPreviewReviewStore.ViewpointRecord;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;

class PublicBimLwPreviewReviewServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");
    private static final String FRAG_SHA = "a".repeat(64);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private BimLwPreviewShareService shareService;
    private InMemoryReviewStore store;
    private UserAccountRepository coreUsers;
    private PasswordEncoder passwordEncoder;
    private PublicBimLwPreviewReviewService service;

    @BeforeEach
    void setUp() throws Exception {
        shareService = mock(BimLwPreviewShareService.class);
        store = new InMemoryReviewStore();
        coreUsers = mock(UserAccountRepository.class);
        passwordEncoder = PasswordEncoderFactories.createDelegatingPasswordEncoder();
        AuditLogApplicationService audit = mock(AuditLogApplicationService.class);

        FixedReadyTarget target = new FixedReadyTarget(
            844L, 10L, 149880L, 20L, 30L, 40L, "b".repeat(64),
            "IFC", "S(6).ifc", "V1", ReadinessLevel.INTERACTIVE_READY, NOW.minusSeconds(60), 1L
        );
        ShareRecord share = new ShareRecord(
            99L, "bmshare_" + "c".repeat(64), "d".repeat(64),
            target, "ACTIVE", 1L, NOW.plusSeconds(86400 * 7), NOW.minusSeconds(30), 1L
        );
        SessionAccess access = new SessionAccess(1L, share, target);
        when(shareService.requireActiveSession("preview-tok")).thenReturn(access);
        when(shareService.requireFragmentChecksum(access)).thenReturn(FRAG_SHA);

        byte[] salt = HexFormat.of().parseHex("0102030405060708090a0b0c0d0e0f10");
        PBEKeySpec spec = new PBEKeySpec("guest-pass-123".toCharArray(), salt, 10_000, 256);
        byte[] hash = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        store.guests.put("zhuoyu-01", new GuestAccountRecord(
            1L, "zhuoyu-01", "卓羽 01", "PBKDF2_SHA256",
            HexFormat.of().formatHex(salt), HexFormat.of().formatHex(hash), 10_000, true
        ));

        when(coreUsers.findByUsername("admin")).thenReturn(Optional.of(new UserAccount(
            1L, "admin", passwordEncoder.encode("admin-pass"), "系统管理员",
            "ACTIVE", UserAccountType.COMPANY, null, null, NOW, 1L
        )));

        service = new PublicBimLwPreviewReviewService(
            shareService, store, coreUsers, passwordEncoder, audit, MAPPER, Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    @Test
    void supportsGuestPbkdf2LoginAndSyncsViewpointsAcrossUsersOnSameShare() throws Exception {
        // Guest zhuoyu-01 logs in
        var guestLogin = service.login("preview-tok", null, "zhuoyu-01", "guest-pass-123");
        assertThat(guestLogin.state().user().username()).isEqualTo("zhuoyu-01");
        assertThat(guestLogin.state().user().displayName()).isEqualTo("卓羽 01");
        assertThat(guestLogin.state().user().accountSource()).isEqualTo("GUEST_ACCOUNT");

        JsonNode binding = MAPPER.readTree("""
            {
              "projectId": "844",
              "sources": [{
                "modelId": "sample-1",
                "revisionId": "rev-1",
                "fragmentSha256": "%s",
                "placement": [1,0,0,0, 0,1,0,0, 0,0,1,0, 0,0,0,1],
                "geometryScale": 1
              }]
            }
            """.formatted(FRAG_SHA));
        var auth = service.authorize("preview-tok", guestLogin.sessionToken(), binding);
        assertThat(auth.projectId()).isEqualTo("844");
        assertThat(auth.principalKind()).isEqualTo("EXTERNAL");
        assertThat(auth.capabilities().read()).isTrue();
        assertThat(auth.capabilities().create()).isTrue();

        JsonNode payload = MAPPER.readTree("""
            {
              "schemaVersion": "bim-viewer-viewpoint/1",
              "binding": %s,
              "camera": {"position": [1,2,3], "target": [0,0,0], "up": [0,1,0], "fov": 45, "zoom": 1}
            }
            """.formatted(binding.toString()));

        var created = service.createViewpoint(
            "preview-tok",
            guestLogin.sessionToken(),
            new CreateViewpointRequest("viewpoint", "屋面检查点", binding, payload),
            "idem-key-1"
        );
        assertThat(created.created()).isTrue();
        assertThat(created.record().name()).isEqualTo("屋面检查点");
        assertThat(created.record().createdBy()).isEqualTo("zhuoyu-01");

        // Idempotent replay returns same record without duplicating
        var replay = service.createViewpoint(
            "preview-tok",
            guestLogin.sessionToken(),
            new CreateViewpointRequest("viewpoint", "屋面检查点", binding, payload),
            "idem-key-1"
        );
        assertThat(replay.created()).isFalse();
        assertThat(replay.record().id()).isEqualTo(created.record().id());

        // Platform user admin logs in and sees zhuoyu-01's shared viewpoint immediately
        var adminLogin = service.login("preview-tok", null, "admin", "admin-pass");
        assertThat(adminLogin.state().user().accountSource()).isEqualTo("CORE_USER");
        var listed = service.listViewpoints("preview-tok", adminLogin.sessionToken(), auth.bindingDigest(), false, 0, 10);
        assertThat(listed.records()).hasSize(1);
        assertThat(listed.records().getFirst().name()).isEqualTo("屋面检查点");

        // Deleting viewpoint marks deletedAt and increments version
        var deleted = service.deleteViewpoint("preview-tok", guestLogin.sessionToken(), created.record().id(), "1");
        assertThat(deleted.deletedAt()).isNotNull();
        assertThat(deleted.version()).isEqualTo(2L);
    }

    @Test
    void rejectsWrongPasswordAndUnauthenticatedViewpointAccess() {
        assertThatThrownBy(() -> service.login("preview-tok", null, "zhuoyu-01", "wrong-pass"))
            .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.listViewpoints("preview-tok", null, "a".repeat(64), false, 0, 5))
            .isInstanceOf(BusinessException.class);
    }

    @Test
    void issuesAndConsumesSingleUseCollabHandoffForAutoLogin() {
        when(coreUsers.findById(1L)).thenReturn(Optional.of(new UserAccount(
            1L, "admin", passwordEncoder.encode("admin-pass"), "系统管理员",
            "ACTIVE", UserAccountType.COMPANY, null, null, NOW, 1L
        )));

        var handoff = service.issueCollabHandoff(1L, 844L);
        assertThat(handoff.handoffToken()).isNotBlank();
        assertThat(handoff.expiresInSeconds()).isEqualTo(60L);

        var loggedIn = service.consumeCollabHandoff("preview-tok", null, handoff.handoffToken());
        assertThat(loggedIn.state().user().username()).isEqualTo("admin");
        assertThat(loggedIn.state().user().displayName()).isEqualTo("系统管理员");
        assertThat(loggedIn.state().user().accountSource()).isEqualTo("CORE_USER");

        // Single-use: replay must fail
        assertThatThrownBy(() -> service.consumeCollabHandoff("preview-tok", null, handoff.handoffToken()))
            .isInstanceOf(BusinessException.class);

        // Wrong project handoff must fail
        var otherProjectHandoff = service.issueCollabHandoff(1L, 999L);
        assertThatThrownBy(() -> service.consumeCollabHandoff("preview-tok", null, otherProjectHandoff.handoffToken()))
            .isInstanceOf(BusinessException.class);
    }

    private static final class InMemoryReviewStore implements PublicBimLwPreviewReviewStore {
        final Map<String, GuestAccountRecord> guests = new LinkedHashMap<>();
        final Map<String, ReviewSessionRecord> sessions = new LinkedHashMap<>();
        final Map<String, ViewpointRecord> viewpoints = new LinkedHashMap<>();

        @Override
        public Optional<GuestAccountRecord> findGuestAccountByUsername(String username) {
            return Optional.ofNullable(guests.get(username));
        }

        @Override
        public void insertSession(ReviewSessionRecord session) {
            sessions.put(session.sessionTokenHash(), session);
        }

        @Override
        public Optional<ReviewSessionRecord> findActiveSession(String sessionTokenHash, Instant now) {
            ReviewSessionRecord rec = sessions.get(sessionTokenHash);
            return rec != null && rec.expiresAt().isAfter(now) ? Optional.of(rec) : Optional.empty();
        }

        @Override
        public void deleteSession(String sessionTokenHash) {
            sessions.remove(sessionTokenHash);
        }

        @Override
        public void deleteExpiredSessions(Instant now) {
            sessions.values().removeIf(s -> !s.expiresAt().isAfter(now));
        }

        @Override
        public List<ViewpointRecord> listViewpoints(long shareId, String bindingDigest, boolean includeDeleted, int offset, int limit) {
            List<ViewpointRecord> matched = new ArrayList<>();
            for (ViewpointRecord rec : viewpoints.values()) {
                if (rec.shareId() == shareId && rec.bindingDigest().equals(bindingDigest)
                    && (includeDeleted || rec.deletedAt() == null)) {
                    matched.add(rec);
                }
            }
            return matched.subList(Math.min(offset, matched.size()), Math.min(offset + limit, matched.size()));
        }

        @Override
        public Optional<ViewpointRecord> findViewpoint(long shareId, String id) {
            ViewpointRecord rec = viewpoints.get(id);
            return rec != null && rec.shareId() == shareId ? Optional.of(rec) : Optional.empty();
        }

        @Override
        public Optional<ViewpointRecord> findViewpointByIdempotencyKey(long shareId, String createdByUsername, String idempotencyKey) {
            return viewpoints.values().stream()
                .filter(r -> r.shareId() == shareId
                    && r.createdByUsername().equals(createdByUsername)
                    && idempotencyKey.equals(r.idempotencyKey()))
                .findFirst();
        }

        @Override
        public long countActiveViewpoints(long shareId) {
            return viewpoints.values().stream()
                .filter(r -> r.shareId() == shareId && r.deletedAt() == null)
                .count();
        }

        @Override
        public void insertViewpoint(ViewpointRecord record) {
            viewpoints.put(record.id(), record);
        }

        @Override
        public boolean softDeleteViewpoint(long shareId, String id, long expectedVersion, String updatedByUsername, Instant now) {
            ViewpointRecord cur = viewpoints.get(id);
            if (cur == null || cur.shareId() != shareId || cur.version() != expectedVersion || cur.deletedAt() != null) {
                return false;
            }
            viewpoints.put(id, new ViewpointRecord(
                cur.id(), cur.shareId(), cur.projectId(), cur.bindingDigest(), cur.kind(), cur.name(),
                cur.version() + 1, cur.createdByUsername(), cur.createdByDisplayName(), updatedByUsername,
                cur.bindingJson(), cur.payloadJson(), cur.idempotencyKey(), cur.createdAt(), now, now
            ));
            return true;
        }
    }
}
