package com.zhuoyu.delivery.integration.collaboration.officeupload;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.collaboration.file.UnifiedFileCommandGateway;
import com.zhuoyu.delivery.collaboration.membership.domain.DataScope;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectMembership.MemberType;
import com.zhuoyu.delivery.collaboration.membership.domain.ProjectPermission;
import com.zhuoyu.delivery.collaboration.session.application.BoundWorkspaceIdentityProvider;
import com.zhuoyu.delivery.collaboration.session.application.BoundWorkspaceIdentityProvider.Identity;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileCommandDtos.UploadPart;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.HttpStatus;

final class OfficeUploadService {

    private static final ProjectPermission UPLOAD = new ProjectPermission("FILE", "UPLOAD", DataScope.PROJECT);
    private static final int LIFETIME_SECONDS = 600;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final Pattern ENCODED = Pattern.compile("[A-Za-z0-9_-]{39,1024}");
    private static final byte[] PURPOSE = "collaboration-office-upload-part/v1".getBytes(StandardCharsets.US_ASCII);

    private final BoundWorkspaceIdentityProvider identity;
    private final WorkspaceAccessService workspace;
    private final UnifiedFileCommandGateway files;
    private final ObjectMapper json;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    // The ordinary cookie/CSRF route can reissue after a restart; no persistent or shared signing key is needed.
    private final SecretKeySpec key = new SecretKeySpec(random.generateSeed(32), "AES");

    OfficeUploadService(BoundWorkspaceIdentityProvider identity, WorkspaceAccessService workspace,
                        UnifiedFileCommandGateway files, ObjectMapper json, Clock clock) {
        this.identity = identity;
        this.workspace = workspace;
        this.files = files;
        this.json = json;
        this.clock = clock;
    }

    Grant issue(long project, String sessionId) {
        Identity actor = identity.current().orElseThrow(() -> new BusinessException(
            "COLLAB_SESSION_EXPIRED", "工作区会话不存在或已过期，请重新进入项目", HttpStatus.UNAUTHORIZED));
        WorkspaceAccessContext bound = requireEmployee(actor, project);
        var session = files.uploadSession(bound.userId(), project, sessionId);
        if (session == null || !sessionId.equals(session.sessionId())
            || !Long.toString(project).equals(session.projectId())) {
            throw invalid();
        }
        Instant now = clock.instant();
        Instant uploadExpiry = Instant.parse(session.expiresAt());
        if (!uploadExpiry.isAfter(now)) {
            throw new BusinessException("UPLOAD_SESSION_EXPIRED", "上传会话已过期", HttpStatus.GONE);
        }
        if (!"PREPARED".equals(session.state()) && !"UPLOADING".equals(session.state())) {
            throw new BusinessException("UPLOAD_ENTRY_NOT_WRITABLE", "当前上传会话不接收分片", HttpStatus.CONFLICT);
        }
        Instant expiry = earliest(earliest(now.plusSeconds(LIFETIME_SECONDS), uploadExpiry), bound.expiresAt());
        if (!expiry.isAfter(now)) {
            throw invalid();
        }
        return new Grant(seal(new Claims(actor.webSessionId(), actor.userId(), actor.accountAuthVersion(),
            bound.workspaceSessionId(), bound.memberAuthVersion(), project, sessionId, expiry.toEpochMilli())), expiry);
    }

    UploadPart store(String grant, long project, String sessionId, int ordinal, int number, String checksum,
                     String contentType, long length, InputStream bytes) {
        Claims claims = unseal(grant);
        if (claims.projectId() != project || !sessionId.equals(claims.uploadSessionId())) {
            throw invalid();
        }
        if (Instant.ofEpochMilli(claims.expiresAt()).compareTo(clock.instant()) <= 0) {
            throw new BusinessException("OFFICE_UPLOAD_GRANT_EXPIRED", "内网上传凭证已过期，请重新获取",
                HttpStatus.GONE);
        }
        WorkspaceAccessContext bound = requireEmployee(
            new Identity(claims.webSessionId(), claims.userId(), claims.accountAuthVersion()), project);
        if (!Objects.equals(bound.workspaceSessionId(), claims.workspaceSessionId())
            || bound.memberAuthVersion() != claims.memberAuthVersion()) {
            throw invalid();
        }
        return files.storeUploadPart(bound.userId(), project, sessionId, ordinal, number, checksum,
            contentType, length, bytes);
    }

    private WorkspaceAccessContext requireEmployee(Identity actor, long project) {
        var bound = workspace.requireBoundAccess(actor.webSessionId(), actor.userId(), actor.accountAuthVersion(),
            project, UPLOAD);
        if (bound.memberType() != MemberType.INTERNAL || bound.workspaceSessionId() == null
            || !Objects.equals(bound.projectId(), project) || !Objects.equals(bound.userId(), actor.userId())) {
            throw invalid();
        }
        return bound;
    }

    private String seal(Claims claims) {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        try {
            byte[] cipherText = cipher(Cipher.ENCRYPT_MODE, nonce).doFinal(json.writeValueAsBytes(claims));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                ByteBuffer.allocate(nonce.length + cipherText.length).put(nonce).put(cipherText).array());
        } catch (GeneralSecurityException | IOException exception) {
            throw new IllegalStateException("Could not issue an office upload grant");
        }
    }

    private Claims unseal(String grant) {
        if (grant == null || !ENCODED.matcher(grant).matches()) {
            throw invalid();
        }
        try {
            byte[] encoded = Base64.getUrlDecoder().decode(grant);
            if (!Base64.getUrlEncoder().withoutPadding().encodeToString(encoded).equals(grant)) {
                throw invalid();
            }
            ByteBuffer input = ByteBuffer.wrap(encoded);
            byte[] nonce = new byte[NONCE_BYTES];
            input.get(nonce);
            byte[] body = new byte[input.remaining()];
            input.get(body);
            return json.readValue(cipher(Cipher.DECRYPT_MODE, nonce).doFinal(body), Claims.class);
        } catch (GeneralSecurityException | IllegalArgumentException | IOException exception) {
            throw invalid();
        }
    }

    private Cipher cipher(int mode, byte[] nonce) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, nonce));
        cipher.updateAAD(PURPOSE);
        return cipher;
    }

    private static Instant earliest(Instant first, Instant second) {
        return first.isBefore(second) ? first : second;
    }

    private static BusinessException invalid() {
        return new BusinessException("OFFICE_UPLOAD_GRANT_INVALID", "内网上传凭证无效", HttpStatus.FORBIDDEN);
    }

    public record Grant(String grant, Instant expiresAt) {
        @Override
        public String toString() {
            return "OfficeUploadGrant[expiresAt=" + expiresAt + "]";
        }
    }

    private record Claims(String webSessionId, Long userId, Long accountAuthVersion, Long workspaceSessionId,
                          long memberAuthVersion, long projectId, String uploadSessionId, long expiresAt) {}
}
